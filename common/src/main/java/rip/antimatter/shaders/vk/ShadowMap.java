package rip.antimatter.shaders.vk;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.pipeline.IndexType;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuBuffer;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuTextureView;
import rip.antimatter.shaders.Log;
import rip.antimatter.shaders.glsl.ProgramSpec;
import rip.antimatter.shaders.glsl.Stage;
import rip.antimatter.shaders.glsl.Translated;
import rip.antimatter.shaders.glsl.UniformLayout;
import rip.antimatter.shaders.pack.PackInfo;
import rip.antimatter.shaders.uniform.FrameState;
import rip.antimatter.modern.SectionDraws;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.texture.TextureAtlas;
import org.joml.Matrix4f;
import org.joml.Vector4f;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkBufferViewCreateInfo;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkDescriptorBufferInfo;
import org.lwjgl.vulkan.VkDescriptorImageInfo;
import org.lwjgl.vulkan.VkWriteDescriptorSet;

import java.nio.ByteBuffer;
import java.nio.LongBuffer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentSkipListSet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.regex.Pattern;

/**
 * The world as the light sees it: shadowtex0 (everything), shadowtex1 (without what light goes through), shadowcolor0
 * to 7, the shadow programs and the shadowcomp passes. The land comes from the buffers the game draws it from, with a
 * list of its own: every section that has a mesh, in view or not.
 *
 * <p>The land's part is drawn again only when it can look different: the light turned or a shadow program reads values
 * that move, the camera went to another cell of shadowIntervalSize (inside a cell only the matrices slide), all that at
 * most every second game tick, or a section in the box changed. With Shadow Reuse off in Video Settings all of it is drawn in every frame. Entities come on top of it in every frame
 * ({@link Casters}). Packs whose shadow programs or shadowcomp store something (voxels, floodfill) get all of it in
 * every frame, as they expect. Render thread.
 */
final class ShadowMap {
    /** Debug: all of the map in every frame; the map stays as it is; no entities on top. The probe also turns them while it measures. */
    static boolean every = Boolean.getBoolean("antimatter_shaders.shadowEveryFrame"), still, landOnly;
    private static final boolean OFF = Boolean.getBoolean("antimatter_shaders.noShadow"),
            STATS = Boolean.getBoolean("antimatter_shaders.shadowStats");
    /** Changes of the land this near (blocks) are seen at once, farther ones wait until the map is this old. */
    private static final double NEAR = 48;
    private static final long FAR = 250_000_000L;
    private static final int SOLID = 0, CUTOUT = 1, WATER = 2;
    private static final Role[] ROLES = {Role.SHADOW_SOLID, Role.SHADOW_CUTOUT, Role.SHADOW_WATER};

    private final Renderer r;
    private final Screens screens;
    private final PackInfo.Shadow about;
    boolean on;
    int resolution;
    /** shadowcolor 0 to 7. */
    final Targets.Buffer[] colors = new Targets.Buffer[8];
    /** Buffers the shadow programs write, in the order of the pass's attachments. */
    int[] attachments = {};
    /** The land and block entities as last drawn. */
    private Image depth0, depth1;
    /** The same with this frame's entities on top, when there are any; colours by shadowcolor number. */
    private Image live0, live1;
    private final Image[] liveColors = new Image[8];
    /** Readers get the live ones. */
    private boolean live;
    /** The live ones hold the last map except in these tiles; false: all of it has to be copied. */
    private boolean seeded;
    /** There was something translucent in the last map. */
    private boolean water;
    private final int[] touched = new int[Casters.TILES];
    private final Map<String, Future<Program>> making = new HashMap<>();
    private final Program[] programs = new Program[3];
    private final PackInfo.Program[] sources = new PackInfo.Program[3];
    private Geometry land;
    /** How the pack bends the map. */
    final ShadowShape shape;

    /** Something is stored while the map is drawn: it has to be drawn every frame. */
    private boolean stores;
    /** All of it in every frame, also because Shadow Reuse is off in Video Settings. */
    private boolean each;
    /** Values that move with time are read: once a tick. */
    private boolean clock;
    private final Set<String> moving = new ConcurrentSkipListSet<>();
    private boolean valid;
    private long turn, tick, drawnAt;
    private double cellX, cellY, cellZ;
    private float angle;
    private int version;
    private final SectionDraws.Cast cast = new SectionDraws.Cast();
    private long frames, maps, sections, faces, cpu, said;

    ShadowMap(Renderer r, Screens screens) {
        this.r = r;
        this.screens = screens;
        about = r.info.shadow;
        shape = new ShadowShape(r, this);
    }

    // ---- setting up

    void plan() {
        on = about.on && !OFF;
        resolution = Math.clamp(about.resolution, 16, 16384);
        int written = 0, paired = 0, stored = 0;
        for (Role x : ROLES) {
            PackInfo.Program p = r.info.geometry.get(x.program);
            if (p != null) written |= outputs(p);
        }
        for (Role x : new Role[]{Role.SHADOW_ENTITIES, Role.SHADOW_BLOCK}) {
            PackInfo.Program p = r.info.geometry.get(x.program);
            if (p != null) written |= outputs(p);
        }
        for (PackInfo.Program p : r.info.passes.getOrDefault("shadowcomp", List.of())) {
            if (p.sources.containsKey(Stage.FRAGMENT)) paired |= outputs(p);
            paired |= p.flipOn;
        }
        for (PackInfo.Program p : r.info.geometry.values()) stored |= Screens.numbers(p, IMAGES);
        for (var l : r.info.passes.values()) for (PackInfo.Program p : l) stored |= Screens.numbers(p, IMAGES);
        List<Integer> a = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            PackInfo.Target t = about.colors[i];
            boolean used = t != null && t.used || ((paired | stored) & 1 << i) != 0;
            if (!on || !used) continue; // written by a program, but nobody looks at it: it is not even made
            if (t == null) t = about.colors[i] = new PackInfo.Target();
            colors[i] = new Targets.Buffer(i, t, (paired & 1 << i) != 0, about.colorMipmap[i], (stored & 1 << i) != 0);
            if ((written & 1 << i) != 0 && a.size() < Gpu.maxAttachments) a.add(i);
        }
        attachments = a.stream().mapToInt(i -> i).toArray();
        land = new Geometry(Geometry.Kind.LAND, null, true, r.colour);
    }

    private static final Pattern IMAGES = Pattern.compile("\\bshadowcolorimg(\\d+)\\b");

    private static int outputs(PackInfo.Program p) {
        int m = 0;
        for (int b : p.drawBuffers == null ? new int[]{0, 1} : p.drawBuffers) if (b >= 0 && b < 8) m |= 1 << b;
        return m;
    }

    /** Output slot of a shadow program to attachment of the shadow pass, -1 where nobody reads it. */
    int[] slots(PackInfo.Program p) {
        int n = p.drawBuffers == null ? 8 : p.drawBuffers.length;
        int[] s = new int[n];
        for (int i = 0; i < n; i++) {
            s[i] = -1;
            for (int k = 0; k < attachments.length; k++) if (attachments[k] == (p.drawBuffers == null ? i : p.drawBuffers[i])) s[i] = k;
        }
        return s;
    }

    void start(ExecutorService pool) {
        if (!on) return;
        if (Casters.any(about)) shape.start(pool);
        if (!about.terrain) return;
        for (int i = 0; i < 3; i++) {
            PackInfo.Program p = sources[i] = r.info.geometry.get(ROLES[i].program);
            int which = i;
            if (p == null || i == WATER && !about.translucent) {
                sources[i] = null;
            }
        }
        for (PackInfo.Program p : sources) {
            if (p == null) continue;
            making.computeIfAbsent(p.name, k -> pool.submit(() -> {
                ProgramSpec spec = r.spec(p.name, ProgramSpec.Kind.SHADOW, p.sources, land, slots(p));
                UniformLayout all = spec.uniforms;
                spec.uniforms = new UniformLayout() {
                    @Override
                    public int offset(String name, String type, int array, String init) {
                        if (!STILL.contains(name)) moving.add(name);
                        return all.offset(name, type, array, init);
                    }

                    @Override
                    public int size() {
                        return all.size();
                    }
                };
                Program made = new Program(p.name, r.compiler.compile(spec), Geometry.layout());
                for (int i = 0; i < 3; i++) if (sources[i] == p) made.pipeline(state(made, i));
                return made;
            }));
        }
    }

    void done() throws Exception {
        for (int i = 0; i < 3; i++) {
            if (sources[i] == null) continue;
            try {
                programs[i] = making.get(sources[i].name).get();
                rules(programs[i]);
            } catch (java.util.concurrent.ExecutionException e) {
                r.problem(sources[i].name, e.getCause());
                sources[i] = null;
            }
        }
        for (Screen s : screens.group("shadowcomp")) {
            stores |= !s.computes.isEmpty();
            if (s.program != null) rules(s.program);
        }
        clock = !moving.isEmpty();
        stores |= !screens.group("shadow").isEmpty() || !screens.group("shadowcomp").isEmpty();
        if (!on) return;
        shape.done();
        StringBuilder reads = new StringBuilder();
        for (Targets.Buffer b : colors) if (b != null) reads.append(" shadowcolor").append(b.index).append('(').append(b.about.format).append(')');
        Log.info("Shadow map " + resolution + ", distance " + about.distance + (about.depthRead[1] ? ", with shadowtex1" : "") + reads + ", drawn "
                + (stores || every ? "every frame (the pack stores something with it)" : !rip.antimatter.shaders.ShaderTrials.shadowReuse() ? "every frame (Shadow Reuse is off)" : clock ? "once a tick (reads " + moving + ")" : "when light, place or land change"));
    }

    /** What only changes with the light, the camera's place or never. */
    private static final Set<String> STILL = Set.of("sunAngle", "shadowAngle", "gbufferModelView", "gbufferModelViewInverse", "gbufferProjection", "gbufferProjectionInverse",
            "gbufferPreviousModelView", "gbufferPreviousProjection", "shadowModelView", "shadowModelViewInverse", "shadowProjection", "shadowProjectionInverse", "cameraPosition", "previousCameraPosition",
            "cameraPositionInt", "cameraPositionFract", "previousCameraPositionInt", "previousCameraPositionFract", "eyePosition", "relativeEyePosition", "eyeAltitude", "sunPosition", "moonPosition",
            "shadowLightPosition", "upPosition", "playerLookVector", "playerBodyVector", "viewWidth", "viewHeight", "aspectRatio", "near", "far", "bedrockLevel", "heightLimit", "logicalHeightLimit",
            "hasCeiling", "hasSkylight", "ambientLight", "atlasSize", "renderStage", "fogMode", "fogShape", "alphaTestRef", "blendFunc");

    /** When this program's part of the map has to be drawn again. */
    private void rules(Program p) {
        for (Translated.Resource x : p.t.resources) {
            stores |= x.type() == Translated.Type.STORAGE || x.type() == Translated.Type.IMAGE;
            if (x.type() == Translated.Type.SAMPLER && rip.antimatter.shaders.pack.ShaderPack.bufferIndex(x.name()) >= 0) moving.add(x.name());
        }
    }

    // ---- what others see of it

    /** shadowtex0 or 1. */
    Image depth(int i) {
        if (!on || depth0 == null) return screens.noShadow;
        return i == 1 && apart() ? live ? live1 : depth1 : live ? live0 : depth0;
    }

    /** shadowtex1 is another picture than shadowtex0: there is something in the map that light goes through. */
    private boolean apart() {
        return depth1 != null && (water || about.mipmap[0] != about.mipmap[1]);
    }

    Image color(int i) {
        Targets.Buffer b = on && i >= 0 && i < 8 ? colors[i] : null;
        return b == null || b.a == null ? null : live ? liveColors[i] : b.main();
    }

    int depthFlags(int i, boolean compare) {
        return (about.nearest[i] ? Gpu.NEAREST : Gpu.LINEAR) | Gpu.CLAMP | (about.mipmap[i] ? Gpu.MIPMAP : 0) | (compare ? Gpu.COMPARE : 0);
    }

    int colorFlags(int i) {
        Targets.Buffer b = i >= 0 && i < 8 ? colors[i] : null;
        boolean near = i < 0 || i > 7 || about.colorNearest[i] || b != null && (b.format.integer() || !Gpu.supports(b.format.vk(), Gpu.FILTERED));
        return (near ? Gpu.NEAREST : Gpu.LINEAR) | Gpu.CLAMP | (b != null && b.mips ? Gpu.MIPMAP : 0);
    }

    // ---- a frame

    private void images() {
        if (depth0 != null) return;
        depth0 = depthImage(0, "shadowtex0");
        if (about.depthRead[1]) depth1 = depthImage(1, "shadowtex1");
        VkCommandBuffer c = r.commands;
        for (Targets.Buffer b : colors) {
            if (b == null) continue;
            int levels = b.mips ? Image.levels(resolution, resolution) : 1;
            b.a = Image.color("shadowcolor" + b.index, b.format, resolution, resolution, levels, b.storage);
            b.b = b.paired ? Image.color("shadowcolor" + b.index + " (other side)", b.format, resolution, resolution, levels, b.storage) : null;
            b.mainIsA = true;
            float[] v = clear(b);
            b.a.clear(c, v[0], v[1], v[2], v[3]);
            if (b.b != null) b.b.clear(c, v[0], v[1], v[2], v[3]);
        }
        Gpu.full(c);
        screens.changed();
        valid = seeded = live = false;
    }

    private Image depthImage(int i, String name) {
        return Image.depth(name, resolution, resolution, about.mipmap[i] ? Image.levels(resolution, resolution) : 1);
    }

    private void liveImages() {
        if (live0 != null) return;
        live0 = depthImage(0, "shadowtex0 with entities");
        if (depth1 != null) live1 = depthImage(1, "shadowtex1 with entities");
        for (Targets.Buffer b : colors) if (b != null) liveColors[b.index] = Image.color("shadowcolor" + b.index + " with entities", b.format, resolution, resolution, b.mips ? Image.levels(resolution, resolution) : 1, b.storage);
        screens.changed();
        seeded = false;
    }

    private static float[] clear(Targets.Buffer b) {
        return b.about.clearColor != null ? b.about.clearColor : new float[]{1, 1, 1, 1};
    }

    /** The land's part has to be drawn this frame, all of it. */
    boolean due;

    // ---- the next map, a slice a frame

    /**
     * The map for a light that turned or a camera that went on, made while the last one is still in use: all of the land in one
     * frame made that frame half as long again, ten times a second. It is cut by the distance to the light, nearest first (what is
     * below then mostly fails the depth test), into slices with about as many faces each, one a frame. When the last one is there the maps
     * change places. What is built or broken near by is still seen in the next frame: then the whole map is drawn at once, as ever.
     */
    private static final class Job {
        long turn, tick, began;
        float angle;
        double x, y, z;
        int version, listed, slices, at;
        /** A slice is what lies in front of cuts[at + 1] and not in front of cuts[at], towards the light. */
        float[] cuts;
        boolean done;
    }

    private static final int SLICE = 160_000, MOST = 10;
    private Job job;
    private Image next0, next1;
    private final Image[] nextColors = new Image[8];
    /** The maps changed places since the last frame. */
    private boolean fresh;
    private long lastFrame;
    private double frameNs = 8e6;

    /** Whether this pack's map can be made in slices: nothing looks at it or adds to it on the way. */
    private boolean slices() {
        if (each || about.fov > 0 || !screens.group("shadow").isEmpty() || !screens.group("shadowcomp").isEmpty() || Watch.off("slices")) return false;
        for (Targets.Buffer b : colors) if (b != null && (b.paired || !b.about.clear)) return false;
        return true;
    }

    /** Block entities belong to the land's map, which is drawn again every tick for them. In native packs they come on top like entities. */
    private boolean blocks() {
        return Casters.blocks(about) && about.most <= 0;
    }

    /** The slice of this frame is the job's last: block entities go in with it. */
    boolean last() {
        return job != null && job.slices > 0 && job.at == job.slices - 1;
    }

    private void take() {
        Image i = depth0;
        depth0 = next0;
        next0 = i;
        i = depth1;
        depth1 = next1;
        next1 = i;
        for (Targets.Buffer b : colors) {
            if (b == null) continue;
            i = b.a;
            b.a = nextColors[b.index];
            nextColors[b.index] = i;
        }
        turn = job.turn;
        angle = job.angle;
        cellX = job.x;
        cellY = job.y;
        cellZ = job.z;
        tick = job.tick;
        drawnAt = job.began;
        version = job.version;
        job = null;
        fresh = true;
        seeded = false;
        maps++;
    }

    private void nextImages() {
        if (next0 != null) return;
        next0 = depthImage(0, "shadowtex0, the next");
        if (depth1 != null) next1 = depthImage(1, "shadowtex1, the next");
        for (Targets.Buffer b : colors) if (b != null) nextColors[b.index] = Image.color("shadowcolor" + b.index + ", the next", b.format, resolution, resolution, b.mips ? Image.levels(resolution, resolution) : 1, b.storage);
        Gpu.full(r.commands);
    }

    /** Draws the next slice, with the matrices and the values of the map it belongs to. */
    private void slice(FrameState s) {
        nextImages();
        s.pinShadow(job.angle, job.x, job.y, job.z);
        int at = r.uniformAt;
        r.secondUniforms();
        try {
            draw(s, last() && blocks() ? World.LIGHT_BLOCKS : 0);
        } finally {
            r.uniformAt = at;
            s.pinShadow(angle, cellX, cellY, cellZ);
        }
    }

    /** Where to cut, by the faces the land has at each distance from the light. */
    private void cut(float lx, float ly, float lz) {
        float low = Float.MAX_VALUE, high = -Float.MAX_VALUE;
        for (int p = 0; p < cast.placeCount; p++) {
            float d = height(p, lx, ly, lz);
            low = Math.min(low, d);
            high = Math.max(high, d);
        }
        int n = 512;
        long[] faces = new long[n];
        long all = 0;
        for (SectionDraws.Piece x : cast.pieces) {
            if (x.layer() == ChunkSectionLayer.TRANSLUCENT) continue;
            for (int i = x.from(); i < x.from() + x.count(); i++) {
                int f = cast.commands[i * 5] / 6;
                faces[Math.clamp((int) ((high - height(cast.commands[i * 5 + 4], lx, ly, lz)) / Math.max(1, high - low) * n), 0, n - 1)] += f;
                all += f;
            }
        }
        // there have to be frames for all of them until the next map is wanted
        job.slices = Math.clamp(all / SLICE + 1, 2, Math.clamp((long) (60e6 / frameNs), 2, MOST));
        job.cuts = new float[job.slices + 1];
        job.cuts[0] = Float.POSITIVE_INFINITY;
        long sum = 0;
        int k = 1;
        for (int i = 0; i < n && k < job.slices; i++) {
            sum += faces[i];
            while (k < job.slices && sum >= all * k / job.slices) job.cuts[k++] = high - (i + 1) * Math.max(1, high - low) / n;
        }
        while (k <= job.slices) job.cuts[k++] = Float.NEGATIVE_INFINITY;
    }

    private float height(int place, float lx, float ly, float lz) {
        return cast.places[place * 6] * lx + cast.places[place * 6 + 1] * ly + cast.places[place * 6 + 2] * lz;
    }

    /** Leaves only this slice's commands in the list for the graphics card (the last slice has the water too). Returns how many. */
    private int only(java.nio.IntBuffer to, List<SectionDraws.Piece> pieces, float lx, float ly, float lz) {
        float over = job.cuts[job.at + 1], under = job.cuts[job.at];
        boolean last = last();
        int n = 0;
        for (SectionDraws.Piece x : cast.pieces) {
            int from = n;
            boolean wet = x.layer() == ChunkSectionLayer.TRANSLUCENT;
            if (wet && !last) continue;
            for (int i = x.from(); i < x.from() + x.count(); i++) {
                float d = wet ? 0 : height(cast.commands[i * 5 + 4], lx, ly, lz);
                if (!wet && !(d > over && d <= under)) continue;
                to.put(n++ * 5, cast.commands, i * 5, 5);
            }
            if (n > from) pieces.add(new SectionDraws.Piece(x.layer(), x.vertices(), x.index(), x.type(), from, n - from));
        }
        return n;
    }

    /** Whether this frame draws the land's part again. Called once a frame, when the frame's values are known and before anything is noted down for the light. */
    void decide(long ticks) {
        FrameState s = r.state;
        long now = System.nanoTime();
        if (lastFrame != 0) frameNs += (Math.min(1e8, now - lastFrame) - frameNs) * 0.05;
        lastFrame = now;
        fresh = false;
        if (job != null && job.done) take();
        boolean all = stores || every || !rip.antimatter.shaders.ShaderTrials.shadowReuse();
        if (all != each) {   // what the map holds is another thing now (with entities or without)
            each = all;
            valid = false;
        }
        long age = ticks - tick;
        boolean turned = s.shadowTurn != turn, moved = s.shadowCellX != cellX || s.shadowCellY != cellY || s.shadowCellZ != cellZ;
        boolean time = turned || age != 0 && (clock || blocks());
        // What the clock or a few steps of the camera ask for can wait one tick, while the light turned less than half a
        // texel at the map's edge and it is still the same one (sun or moon): readers get the matrices the map was drawn
        // with, and a map a few blocks off the middle shows the same shadows.
        boolean wait = age >= 0 && age <= 1 && now - drawnAt < 55_000_000L && ((s.shadowTurn ^ turn) & 1) == 0 && Math.abs(s.shadowCameraAngle() - angle) * Math.PI * resolution <= 0.4
                && Math.abs(s.shadowCellX - cellX) <= 8 && Math.abs(s.shadowCellY - cellY) <= 8 && Math.abs(s.shadowCellZ - cellZ) <= 8;
        boolean at = !valid || each, later = (moved || time) && !wait;
        if (!at) {
            double d = SectionDraws.changedSince(version, s.camX, s.camZ);
            at = d < NEAR;
            later |= d <= about.distance * 1.5 && now - drawnAt >= FAR;
        }
        // another light, or so far on that the old map would show the wrong shadows for the frames it takes
        at |= later && (((s.shadowTurn ^ turn) & 1) != 0 || Math.abs(s.shadowCameraAngle() - angle) * Math.PI * resolution > 4
                || Math.abs(s.shadowCellX - cellX) > 24 || Math.abs(s.shadowCellY - cellY) > 24 || Math.abs(s.shadowCellZ - cellZ) > 24 || !slices());
        due = at;
        if (due) job = null;
        else if (later && job == null) {
            job = new Job();
            job.turn = s.shadowTurn;
            job.angle = s.shadowCameraAngle();
            job.x = s.shadowCellX;
            job.y = s.shadowCellY;
            job.z = s.shadowCellZ;
            job.tick = ticks;
            job.began = now;
        }
        if (!due && (turned || moved)) s.pinShadow(angle, cellX, cellY, cellZ);
        else s.unpinShadow();
        if (!due) return;
        turn = s.shadowTurn;
        angle = s.shadowCameraAngle();
        cellX = s.shadowCellX;
        cellY = s.shadowCellY;
        cellZ = s.shadowCellZ;
        tick = ticks;
        drawnAt = now;
    }

    /** Before the world is drawn: brings the map up to date and runs what the pack does with it. The world's matrices have to be set after this. */
    void render() {
        if (!on || still) return;
        long t0 = System.nanoTime();
        frames++;
        FrameState s = r.state;
        if (depth0 == null) due = true;
        images();
        boolean any = Casters.any(about);
        if (due) {
            screens.steps("shadow");
            draw(s, any ? each ? World.LIGHT : blocks() ? World.LIGHT_BLOCKS : 0 : 0);
            screens.steps("shadowcomp");
            mipmaps(depth0, apart() ? depth1 : null, null);
            maps++;
            seeded = false;
        } else if (fresh) {
            mipmaps(depth0, apart() ? depth1 : null, null);
        }
        if (job != null) slice(s);
        live = any && !each && Casters.things > 0 && !landOnly;
        if (live) {
            matrices(s);
            entities();
            lives++;
        }
        Casters.done();
        due = false;
        cpu += System.nanoTime() - t0;
        if (STATS && t0 - said > 5_000_000_000L) {
            if (said != 0) Log.info(String.format(Locale.ROOT, "Shadow map: %d frames, land drawn %d times (%.0f sections, %.0f faces each), entities on top %d times (%.1f copies of tiles each); %.3f ms of the render thread per frame",
                    frames, maps, (double) sections / Math.max(1, maps), (double) faces / Math.max(1, maps), lives, (double) copies / Math.max(1, lives), cpu / 1e6 / Math.max(1, frames)));
            said = t0;
            frames = maps = sections = faces = cpu = lives = copies = 0;
        }
    }

    private long lives, copies;

    /** The last map with this frame's entities: only the tiles entities were in the time before are put back first. */
    private void entities() {
        liveImages();
        VkCommandBuffer c = r.commands;
        boolean dirty = !seeded;
        for (int i = 0; !dirty && i < touched.length; i++) dirty = touched[i] != 0;
        if (dirty) {
            put(c, depth0, live0);
            if (apart()) put(c, depth1, live1);
            for (Targets.Buffer b : colors) if (b != null) put(c, b.main(), liveColors[b.index]);
            Gpu.barrier(c, Gpu.STAGE_COPY, Gpu.WRITE, Gpu.STAGE_ALL, Gpu.READ | Gpu.WRITE);
        }
        seeded = true;
        System.arraycopy(Casters.tiles, 0, touched, 0, touched.length);
        enter(false, true, live0);
        Casters.draw(r, about.most > 0 ? World.LIGHT : World.LIGHT_THINGS, resolution);
        leave();
        if (apart()) {
            enter(false, false, live1);
            Casters.draw(r, World.LIGHT_DEPTH, resolution);
            leave();
        }
        mipmaps(live0, apart() ? live1 : null, liveColors);
    }

    private void put(VkCommandBuffer c, Image from, Image to) {
        to.mipped = false;
        if (!seeded) {
            to.copyFrom(c, from);
            return;
        }
        int size = Math.ceilDiv(resolution, Casters.TILES);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            var regions = org.lwjgl.vulkan.VkImageCopy.calloc(touched.length * 16, stack);
            int n = 0;
            for (int y = 0; y < touched.length; y++) {
                int row = touched[y];
                // rows alike go together
                int high = 1;
                if (row != 0) while (y + high < touched.length && touched[y + high] == row) high++;
                while (row != 0) {
                    int x = Integer.numberOfTrailingZeros(row), end = x;
                    while (end < 32 && (row & 1 << end) != 0) row &= ~(1 << end++);
                    int px = x * size, py = y * size;
                    if (px >= resolution || py >= resolution) continue;
                    var g = regions.get(n++);
                    g.srcSubresource().aspectMask(from.aspect).layerCount(1);
                    g.dstSubresource().aspectMask(from.aspect).layerCount(1);
                    g.srcOffset().set(px, py, 0);
                    g.dstOffset().set(px, py, 0);
                    g.extent().set(Math.min(resolution, end * size) - px, Math.min(resolution, (y + high) * size) - py, 1);
                }
                y += high - 1;
            }
            copies += n;
            if (n > 0) VK12.vkCmdCopyImage(c, from.image, Image.GENERAL, to.image, Image.GENERAL, regions.limit(n));
        }
    }

    /** {@code of}: the colours, null for the last map's own. */
    private void mipmaps(Image d0, Image d1, Image[] of) {
        VkCommandBuffer c = r.commands;
        boolean any = false;
        for (Image i : new Image[]{d0, d1}) if (i != null && i.mips > 1) any |= mips(c, i, any);
        for (Targets.Buffer b : colors) if (b != null && b.mips) any |= mips(c, of == null ? b.main() : of[b.index], any);
        if (any) Gpu.barrier(c, Levels.STAGES, Gpu.WRITE, Gpu.STAGE_ALL, Gpu.READ | Gpu.WRITE);
    }

    private boolean mips(VkCommandBuffer c, Image i, boolean waited) {
        if (!waited) Gpu.barrier(c, Gpu.STAGE_ALL, Gpu.WRITE, Levels.STAGES | Gpu.STAGE_FRAGMENT, Gpu.READ | Gpu.WRITE);
        screens.levels(i);
        return true;
    }

    /** The box around what the light can put into the map, as planes that point in, relative to the camera. */
    private static float[] planes(Matrix4f m) {
        float[] p = new float[24];
        Vector4f v = new Vector4f();
        for (int i = 0; i < 6; i++) {
            m.frustumPlane(i, v);
            float l = (float) Math.sqrt(v.x * v.x + v.y * v.y + v.z * v.z);
            p[i * 4] = v.x / l;
            p[i * 4 + 1] = v.y / l;
            p[i * 4 + 2] = v.z / l;
            p[i * 4 + 3] = v.w / l;
        }
        return p;
    }

    /** The colour formats all of the map is drawn with. */
    private int[] formats() {
        int[] f = new int[attachments.length];
        for (int i = 0; i < f.length; i++) f[i] = colors[attachments[i]].format.vk();
        return f;
    }

    private long coloured, bare;

    /** What the pipelines of shadow programs are made for: the pass with the colours, or the one with depth only. */
    private synchronized long pass(boolean depthOnly) {
        if (depthOnly) return bare != 0 ? bare : (bare = Passes.pass(new int[0], VK12.VK_FORMAT_D32_SFLOAT, 0));
        return coloured != 0 ? coloured : (coloured = Passes.pass(formats(), VK12.VK_FORMAT_D32_SFLOAT, 0));
    }

    /** Begins drawing into the map, or into the one with entities. {@code first}: everything is cleared. */
    private void enter(boolean first, boolean colour, Image depth) {
        VkCommandBuffer c = r.commands;
        int n = colour ? attachments.length : 0;
        long[] views = new long[n + 1];
        long loads = first ? 1L << 62 : 0;
        float[] clear = new float[n * 4 + 1];
        for (int i = 0; i < n; i++) {
            Targets.Buffer b = colors[attachments[i]];
            Image to = depth == live0 && live0 != null ? liveColors[b.index] : depth == next0 && next0 != null ? nextColors[b.index] : b.main();
            views[i] = to.target;
            to.mipped = false;
            if (first && b.about.clear) {
                loads |= (long) Passes.CLEAR << i * 2;
                System.arraycopy(clear(b), 0, clear, i * 4, 4);
            }
        }
        views[n] = depth.target;
        depth.mipped = false;
        clear[n * 4] = 1;
        long like = pass(!colour);
        Passes.begin(c, first ? Passes.pass(colour ? formats() : new int[0], depth.format, loads) : like, Passes.frame(like, resolution, resolution, views), 0, 0, resolution, resolution, n, first ? clear : null, true);
        Passes.view(c, 0, 0, resolution, resolution, 0, 1);
        Passes.scissor(c, 0, 0, resolution, resolution);
    }

    private void matrices(FrameState s) {
        // every draw of the game brings the eye's view with it: that is taken out before the light's is put in
        r.matrices(s.shadowProjection, s.shadowModelView.mul(Renderer.VIEW.invert(new Matrix4f()), new Matrix4f()), Renderer.VIEW, s.camX, s.camY, s.camZ, resolution, resolution);
    }

    /** All of the map from the beginning. {@code casters}: which go in with the land, 0 none. */
    private void draw(FrameState s, int casters) {
        VkCommandBuffer c = r.commands;
        matrices(s);
        Matrix4f both = s.shadowProjection.mul(s.shadowModelView, new Matrix4f());
        // where the light is, seen from the land: the way the map's depth gets smaller
        float lx = s.shadowModelView.m02(), ly = s.shadowModelView.m12(), lz = s.shadowModelView.m22();
        // A program that writes blocks into an image wants every side of them, not only what the light sees. A low sun too: the sides of a hill that look
        // towards it may lie beyond the reach or not be built yet, and without the ones on this side only its thin skin would cast.
        boolean seen = about.fov <= 0 && !stores && ly > 0.5f, inside = !"false".equals(about.culling) && !"reversed".equals(about.culling);
        double limit = about.distanceRenderMul > 0 ? about.distance * about.distanceRenderMul : inside ? 0 : Math.max(about.distance, about.voxelDistance);
        // Only the four sides of the light's box count, not its two ends: packs squeeze the depth into the map (by five in most of them), so that at
        // sunset a hill far towards the sun still casts, and lies in the shade itself.
        boolean listed = job != null && job.at > 0 && job.listed == SectionDraws.version();
        boolean lists = about.terrain && (listed || SectionDraws.cast(Minecraft.getInstance().levelRenderer, cast, planes(both), inside ? 4 : 0, s.camX, s.camY, s.camZ,
                seen ? lx : 0, seen ? ly : 0, seen ? lz : 0, limit, programs[WATER] != null, about.distance));
        if (job == null) version = SectionDraws.version();
        else job.listed = SectionDraws.version();
        List<SectionDraws.Piece> pieces = cast.pieces;
        boolean first = job == null || job.at == 0, last = true;
        if (job != null) {
            if (!lists || cast.commandCount == 0) { // there is no land now: the usual way knows what to do
                job = null;
                valid = false;
                return;
            }
            if (first) {
                job.version = job.listed;
                cut(lx, ly, lz);
            }
            last = last();
            pieces = new ArrayList<>();
        }
        Gpu.Buffer ring = null;
        long commandsAt = 0, placesAt = 0;
        GpuBuffer quads = null;
        IndexType quadType = null;
        if (lists && cast.commandCount > 0) {
            if (first) {
                sections += cast.sections;
                faces += cast.faces;
            }
            long bytes = cast.commandCount * 20L, room = bytes + cast.placeCount * 24L;
            ring = Gpu.RING.take(room, 16);
            commandsAt = Gpu.RING.offset;
            placesAt = commandsAt + bytes;
            var to = MemoryUtil.memIntBuffer(Gpu.RING.address, cast.commandCount * 5);
            if (job == null) to.put(cast.commands, 0, cast.commandCount * 5);
            else only(to, pieces, lx, ly, lz);
            MemoryUtil.memIntBuffer(Gpu.RING.address + bytes, cast.placeCount * 6).put(cast.places, 0, cast.placeCount * 6);
            if (cast.largest > 0) {
                RenderSystem.AutoStorageIndexBuffer q = RenderSystem.getSequentialBuffer(PrimitiveTopology.QUADS);
                quads = q.getBuffer(cast.largest);
                quadType = q.type();
            }
            c = r.commands = Gpu.cmd(); // the game may have had to make the index buffer bigger
        }
        if (job == null) valid = lists;
        Image to0 = job == null ? depth0 : next0, to1 = job == null ? depth1 : next1;
        enter(first, true, to0);
        if (casters != World.LIGHT && first) shape.ask();
        if (ring != null) {
            layer(c, pieces, SOLID, ChunkSectionLayer.SOLID, ring, commandsAt, placesAt, quads, quadType);
            layer(c, pieces, CUTOUT, ChunkSectionLayer.CUTOUT, ring, commandsAt, placesAt, quads, quadType);
        }
        if (casters != 0) Casters.draw(r, casters, resolution);
        if (!last) {
            leave();
            shape.asked();
            job.at++;
            return;
        }
        water = ring != null && programs[WATER] != null && cast.pieces.stream().anyMatch(p -> p.layer() == ChunkSectionLayer.TRANSLUCENT);
        boolean two = apart();
        if (two) {
            leave();
            to1.copyFrom(c, to0);
            Gpu.barrier(c, Gpu.STAGE_COPY, Gpu.WRITE, Gpu.STAGE_ALL, Gpu.READ | Gpu.WRITE);
            if (water) enter(false, true, to0);
        }
        if (water) layer(c, pieces, WATER, ChunkSectionLayer.TRANSLUCENT, ring, commandsAt, placesAt, quads, quadType);
        if (water || !two) leave();
        shape.asked();
        if (job != null) job.done = true;
    }

    private void leave() {
        VK12.vkCmdEndRenderPass(r.commands);
        Gpu.barrier(r.commands, stores ? Gpu.STAGE_ALL : Gpu.STAGE_COLOR | Gpu.STAGE_DEPTH, Gpu.WRITE, Gpu.STAGE_ALL, Gpu.READ | Gpu.WRITE);
    }

    private void layer(VkCommandBuffer c, List<SectionDraws.Piece> pieces, int which, ChunkSectionLayer layer, Gpu.Buffer ring, long commandsAt, long placesAt, GpuBuffer quads, IndexType quadType) {
        Program p = programs[which];
        if (p == null) return;
        boolean ready = false;
        long heap = 0, index = 0;
        for (SectionDraws.Piece x : pieces) {
            if (x.layer() != layer) continue;
            if (!ready) {
                ready = true;
                VK12.vkCmdBindPipeline(c, VK12.VK_PIPELINE_BIND_POINT_GRAPHICS, p.pipeline(state(p, which)));
                screens.bindWorld(p);
                try (MemoryStack stack = MemoryStack.stackPush()) {
                    VK12.vkCmdBindVertexBuffers(c, 0, stack.longs(ring.handle), stack.longs(placesAt));
                    GpuBufferSize size = atlas();
                    ByteBuffer push = stack.calloc(Program.PUSH);
                    push.putInt(0, ROLES[which].stage).putInt(8, size.width).putInt(12, size.height);
                    push.putFloat(32, 1).putFloat(36, 1).putFloat(40, 1).putFloat(44, 1);
                    VK12.vkCmdPushConstants(c, p.layout, VK12.VK_SHADER_STAGE_ALL_GRAPHICS, 0, push);
                }
            }
            long h = ((VulkanGpuBuffer) x.vertices()).vkBuffer();
            if (h != heap) {
                heap = h;
                try (MemoryStack stack = MemoryStack.stackPush()) {
                    VK12.vkCmdBindDescriptorSets(c, VK12.VK_PIPELINE_BIND_POINT_GRAPHICS, p.layout, 1, stack.longs(set(stack, x.vertices())), stack.ints((int) r.plainOffset, r.passOffset));
                }
            }
            GpuBuffer i = x.index() == null ? quads : x.index();
            long ih = ((VulkanGpuBuffer) i).vkBuffer();
            if (ih != index) {
                index = ih;
                VK12.vkCmdBindIndexBuffer(c, ih, 0, (x.index() == null ? quadType : x.type()) == IndexType.SHORT ? VK12.VK_INDEX_TYPE_UINT16 : VK12.VK_INDEX_TYPE_UINT32);
            }
            VK12.vkCmdDrawIndexedIndirect(c, ring.handle, commandsAt + x.from() * 20L, x.count(), 20);
        }
    }

    /** Nobody looks at the colours it writes, and it does nothing else: solid blocks only need their depth. */
    private boolean bare(Program p) {
        if (attachments.length > 0) return false;
        for (Translated.Resource x : p.t.resources) if (x.type() == Translated.Type.IMAGE || x.type() == Translated.Type.STORAGE) return false;
        for (PackInfo.Program s : sources) if (s != null && s.sources.getOrDefault(Stage.FRAGMENT, "").contains("gl_FragDepth")) return false;
        return !p.t.spirv.containsKey(Stage.GEOMETRY);
    }

    private Program.State state(Program p, int which) {
        return state(p, sources[which], land, VK12.VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST, which == CUTOUT ? 0.1f : which == SOLID && bare(p) ? Program.DEPTH_ONLY : -1, false);
    }

    /** The pipeline of a shadow program: nothing is culled (the light sees the sides the player does not), nothing blended unless the pack says so. */
    Program.State state(Program p, PackInfo.Program about, Geometry g, int topology, float cut, boolean bare) {
        int n = bare ? 0 : attachments.length;
        List<Integer> blend = new ArrayList<>(Collections.nCopies(n, -1));
        long mask = 0;
        for (int i = 0; i < n; i++) {
            if (about.blend != null) {
                PackInfo.Blend b = about.blend.getOrDefault(attachments[i], about.blend.get(-1));
                if (b != null && !b.off()) blend.set(i, World.blend(b));
            }
            if ((p.t.written & 1 << i) != 0) mask |= 15L << i * 4;
        }
        float alpha = cut == Program.DEPTH_ONLY || Float.isNaN(about.alphaTest) ? cut : about.alphaTest;
        return new Program.State(pass(bare), g.vertices(), topology, false, 3 | VK12.VK_COMPARE_OP_LESS_OR_EQUAL << 2, 0, 0, blend, mask, alpha, false, false);
    }

    private record GpuBufferSize(int width, int height, long view) {
    }

    private static GpuBufferSize atlas() {
        var v = (VulkanGpuTextureView) Minecraft.getInstance().getTextureManager().getTexture(TextureAtlas.LOCATION_BLOCKS).textureView();
        return new GpuBufferSize(v.getWidth(0), v.getHeight(0), v.vkImageView());
    }

    /** Set 1 for land out of one of the game's buffers. */
    private long set(MemoryStack stack, GpuBuffer vertices) {
        LongBuffer out = stack.callocLong(1);
        Gpu.check(VK12.vkCreateBufferView(Gpu.dev, VkBufferViewCreateInfo.calloc(stack).sType$Default().buffer(((VulkanGpuBuffer) vertices).vkBuffer()).range(VK12.VK_WHOLE_SIZE)
                .format(VK12.VK_FORMAT_R32G32B32A32_UINT), null, out));
        long view = out.get(0), s = Sets.once(Geometry.layout());
        Gpu.later(() -> VK12.vkDestroyBufferView(Gpu.dev, view, null));
        var w = VkWriteDescriptorSet.calloc(8, stack);
        int n = common(stack, w, 0, s);
        w.get(n++).sType$Default().dstSet(s).dstBinding(Geometry.B_TEXELS).descriptorCount(1).descriptorType(Geometry.TYPES[Geometry.B_TEXELS]).pTexelBufferView(stack.longs(view));
        VK12.vkUpdateDescriptorSets(Gpu.dev, w, null);
        return s;
    }

    /** What every draw into the map has in set 1. Answers with the next free place in {@code w}. */
    int common(MemoryStack stack, VkWriteDescriptorSet.Buffer w, int n, long set) {
        return common(stack, w, n, set, atlas().view);
    }

    int common(MemoryStack stack, VkWriteDescriptorSet.Buffer w, int n, long set, long albedo) {
        long near = Gpu.sampler(Gpu.ATLAS);
        buffer(stack, w.get(n++), set, Geometry.B_TRANSFORMS, r.plainBuffer, 160);
        buffer(stack, w.get(n++), set, Geometry.B_PASS, r.passBuffer, Geometry.PASS_SIZE);
        image(stack, w.get(n++), set, Geometry.B_ALBEDO, albedo, near);
        image(stack, w.get(n++), set, Geometry.B_LIGHT, r.lightmap, Gpu.sampler(Gpu.LINEAR | Gpu.CLAMP));
        image(stack, w.get(n++), set, Geometry.B_NORMALS, r.world.normals(albedo), near);
        image(stack, w.get(n++), set, Geometry.B_SPECULAR, r.world.specular(albedo), near);
        buffer(stack, w.get(n++), set, Geometry.B_STATES, r.world.statesBuffer, VK12.VK_WHOLE_SIZE);
        return n;
    }

    static void buffer(MemoryStack stack, VkWriteDescriptorSet w, long set, int binding, long buffer, long range) {
        w.sType$Default().dstSet(set).dstBinding(binding).descriptorCount(1).descriptorType(Geometry.TYPES[binding]).pBufferInfo(VkDescriptorBufferInfo.calloc(1, stack).buffer(buffer).range(range));
    }

    private static void image(MemoryStack stack, VkWriteDescriptorSet w, long set, int binding, long view, long sampler) {
        w.sType$Default().dstSet(set).dstBinding(binding).descriptorCount(1).descriptorType(Geometry.TYPES[binding]).pImageInfo(VkDescriptorImageInfo.calloc(1, stack).imageView(view).sampler(sampler).imageLayout(Image.GENERAL));
    }

    // ---- the end

    /** The maps go (shaders off, the pack stays); the next frame makes them again. */
    void release() {
        for (Image i : new Image[]{depth0, depth1, live0, live1, next0, next1}) if (i != null) i.close();
        depth0 = depth1 = live0 = live1 = next0 = next1 = null;
        job = null;
        for (int i = 0; i < 8; i++) {
            if (nextColors[i] != null) nextColors[i].close();
            nextColors[i] = null;
            if (liveColors[i] != null) liveColors[i].close();
            liveColors[i] = null;
        }
        live = seeded = false;
        for (Targets.Buffer b : colors) {
            if (b == null) continue;
            if (b.a != null) b.a.close();
            if (b.b != null) b.b.close();
            b.a = b.b = null;
        }
        valid = false;
        Passes.forget(); // a new image may get the number of an old one
        screens.changed();
        SectionDraws.castEnd();
    }

    void close() {
        release();
        shape.close();
        Set<Program> all = new java.util.HashSet<>(java.util.Arrays.asList(programs));
        for (Future<Program> f : making.values()) if (f.isDone() && f.state() == Future.State.SUCCESS) all.add(f.resultNow()); // loading ended before anybody took it
        for (Program p : all) if (p != null) p.close();
    }
}
