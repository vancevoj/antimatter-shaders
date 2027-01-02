package rip.antimatter.shaders.pack;

import rip.antimatter.shaders.Log;
import rip.antimatter.shaders.fast.Codegen;
import rip.antimatter.shaders.fast.FastPack;
import rip.antimatter.shaders.fast.Plan;
import rip.antimatter.shaders.glsl.Stage;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/** Lower the live v1 graph directly into the renderer's typed resource and program descriptions. */
final class NativeGraph {
    static final int FRAME = 6, FIRST_SLOT = 7;
    final PackInfo info = new PackInfo();
    final Map<String, PackInfo.Program> bindings = new HashMap<>();
    final Map<String, int[]> outputs = new HashMap<>();
    final Map<String, List<String>> lines = new ConcurrentHashMap<>();
    final Plan plan;

    NativeGraph(NativeReader pack, String folder) throws IOException {
        long start = System.nanoTime();
        info.pack = pack.host;
        Arrays.setAll(info.targets, i -> new PackInfo.Target());
        Arrays.setAll(info.shadow.colors, i -> new PackInfo.Target());
        info.shadow.translucent = info.shadow.entities = info.shadow.blockEntities = false;
        info.underwaterOverlay = info.vignette = false;
        info.folder = folder;
        FastPack spec = pack.spec;
        boolean outside = !folder.equals("cavern");
        boolean local = pack.lights;
        Set<String> omit = new HashSet<>();
        if (spec.defines.containsKey("CINEMA")) {
            omit.add("sources");
            omit.add("diffuse");
        }
        if (!outside) {
            omit.add("radiance");
            omit.add("shafts");
        }
        if (!pack.clouds.equals("shader")) omit.addAll(List.of("cumulus", "gather", "cumulus_high", "gather_high", "veil"));
        if (local) {
            spec.defines.put("AM_LOCAL_LIGHTS", "1");
        }
        info.oldHandLight = false;
        pack.host.props.put("oldHandLight", "false");
        spec.defines.put("AM_HELD_LIGHT", "1");
        plan = Plan.build(spec, pack.level, outside ? 7 : 0, false, true, Set.of(), omit);
        if (plan.slots.size() > 16 - FIRST_SLOT || plan.steps.stream().anyMatch(s -> s.compute())) {
            throw new IOException("This native loader supports fragment passes with up to nine images.");
        }
        if (spec.materialVertex != null || spec.frame == null || spec.material == null || spec.sky == null) {
            throw new IOException("The native material, frame table and sky are required.");
        }
        boolean mrt = plan.builtins.contains("material");
        if (plan.builtins.contains("normal")) throw new IOException("This native renderer has no normal attachment.");
        for (String group : PackInfo.GROUPS) info.passes.put(group, new ArrayList<>());
        target(0, plan.direct() ? "RGBA8" : "R11F_G11F_B10F", 0, 0, 0, true);
        if (mrt) {
            // No lighting pass reads opaque material data. Preserve just two
            // channels of water lighting, with zero reserved for dry pixels.
            spec.defines.put("AM_WATER_MASK","1");
            // Two more where it rains or snows: how much falls in front of the water, for the finish to put back on top of it.
            boolean falls = outside && spec.weather != null;
            if (falls) spec.defines.put("AM_FALL_MASK","1");
            // The third one also says how much of the water a see-through block in the hand hides. Nothing of the hand lies where rain does.
            target(2, "RGBA8", 0, 0, 0, true);
        }
        target(FRAME, "RGBA16F", 0, spec.frame.width(), spec.frame.height(), false);
        for (int i = 0; i < plan.slots.size(); i++) {
            Plan.Slot s = plan.slots.get(i);
            target(i + FIRST_SLOT, s.format(), s.scale(), s.width(), s.height(), false);
        }
        PackInfo.Shadow shadow = info.shadow;
        shadow.on = outside && spec.shadow != null && pack.level >= spec.shadow.level();
        if (shadow.on) {
            shadow.resolution = pack.host.shadowLimit.resolution(spec.shadow.resolution());
            shadow.distance = pack.host.shadowLimit.distance(spec.shadow.distance());
            shadow.player = shadow.depthRead[0] = shadow.compare[0] = true;
            shadow.entities = shadow.blockEntities = true;
            shadow.most = pack.level > 1 ? 160 : 64;
            shadow.entityDistanceMul = pack.level > 1 ? 0.6f : 0.5f;
            info.consts.put("shadowMapResolution", Integer.toString(shadow.resolution));
            info.consts.put("shadowDistance", Float.toString(shadow.distance));
            info.consts.put("shadowHardwareFiltering", "true");
            info.consts.put("entityShadowDistanceMul", Float.toString(shadow.entityDistanceMul));
            info.consts.put("shadowIntervalSize", Float.toString(shadow.interval));
            pack.host.props.put("shadowPlayer", "true");
            pack.host.props.put("shadowEntities", Boolean.toString(shadow.entities));
            pack.host.props.put("shadowBlockEntities", Boolean.toString(shadow.blockEntities));
            pack.host.props.put("shadow.casters", Integer.toString(shadow.most));
            pack.host.props.put("shadowTranslucent", Boolean.toString(spec.glass));
            if (spec.glass) {
                shadow.translucent = shadow.depthRead[1] = shadow.compare[1] = true;
                shadow.colors[0].used = true;
                shadow.colors[0].clearColor = new float[]{1, 1, 1, 1};
                info.consts.put("shadowcolor0Format", "RGBA8");
                info.consts.put("shadowcolor0ClearColor", "vec4(1.0, 1.0, 1.0, 1.0)");
            }
            String still = NativeSun.separate(NativeSun.CASTER,shadow.distance);
            geometry(program("shadow_solid", still, NativeSun.SOLID), "shadow_solid");
            geometry(program("shadow", still, NativeSun.COVERAGE), "shadow", "shadow_cutout", "shadow_block");
            if (spec.glass) geometry(program("shadow_water", NativeSun.separate(NativeSun.PANE,shadow.distance), NativeSun.STAIN, 0), "shadow_water");
            geometry(program("shadow_entities", NativeSun.separate(NativeSun.PLAYER,shadow.distance), NativeSun.COVERAGE), "shadow_entities");
        }
        pack.host.props.put("shadow.enabled", Boolean.toString(shadow.on));
        NativeStages stages = new NativeStages(spec, plan, shadow, folder);
        screen("prepare", "prepare", stages.frame(), FRAME);
        int[] color = mrt ? new int[]{0, 2} : new int[]{0};
        PackInfo.Program stone = program("gbuffers_terrain", stages.surface(), stages.material(false), 0);
        PackInfo.Program fluid = program("gbuffers_water", stages.surface(), stages.material(true), color);
        Map<Integer, PackInfo.Blend> replace = Map.of(2, new PackInfo.Blend(true, 1, 0, 1, 0));
        if (mrt) fluid.blend = replace;
        geometry(stone, "gbuffers_terrain", "gbuffers_terrain_solid", "gbuffers_terrain_cutout");
        geometry(fluid, "gbuffers_water");
        // The core supplies native far vertices to the same materials, with no second depth hierarchy.
        info.joined = true;
        geometry(stone, "dh_terrain");
        geometry(fluid, "dh_water");
        // Animals, players, dropped things, chests and the hand stand in the same light as the land.
        PackInfo.Program figure = program("gbuffers_entities", NativeStages.FIGURE, stages.figure(false), 0);
        geometry(figure, "gbuffers_entities", "gbuffers_entities_translucent", "gbuffers_entities_glowing", "gbuffers_block", "gbuffers_block_translucent",
                "gbuffers_hand");
        if (mrt) {
            PackInfo.Program held = program("gbuffers_hand_water", NativeStages.FIGURE, stages.figure(true), color);
            held.blend = Map.of(2, new PackInfo.Blend(false, 0x307, 1, 0x307, 1)); // two layers of glass hide what both of them do
            geometry(held, "gbuffers_hand_water");
        } else geometry(figure, "gbuffers_hand_water");
        // What is drawn after the water and hides it takes the mark of water away, or the finish would shade water in its place.
        PackInfo.Program dust = program("gbuffers_particles", NativeStages.FIGURE, stages.particle(mrt), color);
        if (mrt) dust.blend = replace;
        geometry(dust, "gbuffers_particles", "gbuffers_particles_translucent");
        if (outside && spec.weather != null) {
            PackInfo.Program fall = program("gbuffers_weather", NativeStages.FALL, stages.weather(mrt), color);
            if (mrt) fall.blend = Map.of(2, new PackInfo.Blend(false, 1, 1, 1, 1)); // added to what is there
            geometry(fall, "gbuffers_weather");
        }
        if (outside) {
            geometry(program("gbuffers_skybasic", NativeStages.SKY, stages.sky(), 0), "gbuffers_skybasic");
            if (!pack.clouds.equals("vanilla")) {
                info.clouds = "off";
                pack.host.props.put("clouds", "off");
            } else if (NativeGraph.class.getResource("/rip/antimatter/shaders/vk/World.class") != null) {
                PackInfo.Program puffs = program("gbuffers_clouds", NativeStages.CLOUD_VERTEX, mrt ? NativeStages.CLOUD_PIXEL_DRY : NativeStages.CLOUD_PIXEL, color);
                if (mrt) puffs.blend = replace;
                geometry(puffs, "gbuffers_clouds");
            } else if (mrt) {
                PackInfo.Program puffs = program("gbuffers_clouds", NativeStages.PUFF_VERTEX, spec.defines.containsKey("CINEMA") ? NativeStages.PUFF_PIXEL_THIN : NativeStages.PUFF_PIXEL, color);
                puffs.blend = replace;
                geometry(puffs, "gbuffers_clouds");
            }
        }
        int index = 0;
        for (Plan.Step step : plan.steps) {
            boolean screen = step.slot < 0;
            String name = screen ? "final" : "composite" + (index++);
            String fragment = stages.fragment(step);
            screen(screen ? "final" : "composite", name, fragment, screen ? 0 : step.slot + FIRST_SLOT);
        }
        Log.info("Native v1 " + spec.name + " " + spec.levels.get(plan.level) + " / " + plan.describe()
                + " / " + plan.slots.size() + " images" + (plan.history.isEmpty() ? "" : ", kept: " + plan.history.keySet()) + " / " + ((System.nanoTime() - start) / 1000) + " us");
    }

    private void target(int i, String format, float scale, int w, int h, boolean clear) {
        PackInfo.Target t = info.targets[i];
        t.used = true;
        t.clear = clear;
        t.format = format;
        String key = "colortex" + i;
        info.consts.put(key + "Format", format);
        info.consts.put(key + "Clear", Boolean.toString(clear));
        if (w > 0 && h > 0) {
            t.width = w;
            t.height = h;
            t.absolute = true;
            info.pack.props.put("size.buffer." + key, w + " " + h);
        } else if (scale > 0 && scale != 1) {
            t.width = t.height = scale;
            info.pack.props.put("size.buffer." + key, scale + " " + scale);
        }
    }

    private PackInfo.Program program(String name, String vertex, String fragment, int... attachments) {
        PackInfo.Program p = new PackInfo.Program();
        p.folder = info.folder;
        p.name = name;
        // The Vulkan binder owns the am_ namespace. Give the native functions a
        // separate namespace at the GPU boundary, after v1 has resolved its calls.
        vertex = vertex.replace("am_", "v1_");
        fragment = fragment.replace("am_", "v1_");
        p.sources.put(Stage.VERTEX, vertex);
        p.sources.put(Stage.FRAGMENT, fragment);
        p.drawBuffers = attachments;
        outputs.put(fragment, attachments);
        bindings.put(name, p);
        return p;
    }

    private void geometry(PackInfo.Program program, String... roles) {
        for (String role : roles) {
            info.geometry.put(role, program);
            bindings.put(role, program);
        }
    }

    private void screen(String group, String name, String fragment, int attachment) {
        PackInfo.Program p = program(name, NativeStages.QUAD, fragment, attachment);
        info.passes.get(group).add(p);
    }
}
