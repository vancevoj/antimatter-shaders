package rip.antimatter.shaders;

import rip.antimatter.shading.Pack;
import rip.antimatter.shaders.PackSettings.Setting;
import rip.antimatter.shaders.gui.Notice;
import java.io.IOException;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.lwjgl.opengl.GL11.*;
import static org.lwjgl.opengl.GL20.*;
import static org.lwjgl.opengl.GL30.*;

/** The original native material and post passes running between the old game's sky and hand draws. */
public final class LegacyRenderer extends Pack {
    private final List<String[]> queue = new ArrayList<>();
    @Override public String notice() { return Notice.line(); }
    @Override public void notice(rip.antimatter.early.Glow.Canvas pen, int width) { Notice.draw(pen, width); }
    private void switched() {
        if (!settings.enabled()) Notice.say("Shaders off");
    }

    private final List<Program> programs = new ArrayList<Program>();
    private final List<Pass> passes = new ArrayList<Pass>();
    private PlacedLights lights;
    private final Shadow shadow = new Shadow();
    private final SurfaceIds surfaces = new SurfaceIds();
    private final Camera camera = new Camera();
    private final FloatBuffer fog = Buffers.floats(16);
    private final IntBuffer viewport = Buffers.bytes(16 * 4).asIntBuffer();
    private PackSettings settings;
    private FilePack file;
    private java.util.Map<String,float[]> regions = java.util.Collections.emptyMap();

    int lightmap() { return lightmap; }
    @Override public boolean external() { return settings != null && settings.external(); }
    @Override public boolean sharedDepth() { return file != null && file.sharedDepth(); }
    @Override public boolean vertexData() { return file != null && file.ready(); }
    @Override public boolean oldLighting() { return file == null || file.oldLighting(); }
    @Override public boolean separateAo() { return file != null && file.separateAo(); }
    @Override public void sprites(java.util.Map<String,float[]> values) {
        regions = values;
        if (file != null) file.stitch(values);
    }
    @Override public int material(float u, float v) { return file == null ? 0 : file.material(u, v); }
    @Override public void stage(String name, int stage) { if (file != null) file.stage(name, stage); }
    @Override public void terrain(boolean water, int layer) {
        if (file != null) file.terrain(water, layer);
        else terrain(water);
    }
    private Device device;
    private Images images;
    private Screen screen;
    private Program table, sky, land, water;
    private Object lastWorld;
    private int dimension, lightmap;
    private boolean cavern;

    @Override public boolean environment(int dimension, int lightmap) {
        if (dimension != 0 && lightmap == 0) return false;
        if ((images != null || file != null) && this.dimension != dimension) close();
        this.dimension = dimension;
        this.lightmap = lightmap;
        cavern = dimension != 0;
        return true;
    }

    // Nether and End use the pack's enclosed lighting. Keep the game's sky
    // and develop the color in the material stage without sun or cloud passes.
    private boolean direct() { return cavern || settings.direct(); }
    private int stages() { return queue.size() + (cavern ? 3 : 4); }
    private long epoch, previous;
    private int count, before;
    private float clock, interval, wet;
    private boolean drawing, copied, depth, behind, tag, riverbed;

    private static final class Pass {
        final Program program;
        final int slot;

        Pass(Program program, int slot) { this.program = program; this.slot = slot; }
    }

    @Override public void setup(Path config, Device host) {
        device = host;
        screen = new Screen(device);
        settings = new PackSettings(config);
    }

    @Override public Object screen(Object parent) {
        return new rip.antimatter.shaders.gui.PackScreen(parent, settings);
    }

    @Override public String name() { return settings.name(); }
    @Override public boolean enabled() { return settings.enabled(); }
    @Override public boolean clouds() { return file != null ? file.clouds() : !cavern && !settings.vanillaClouds(); }
    private boolean ownClouds() { return !cavern && settings.clouds(); }
    @Override public String quality() { return settings.quality(); }
    @Override public void toggle() {
        settings.select(settings.enabled() ? 0 : Math.max(1, settings.recent()));
        switched();
    }
    @Override public void reload() { settings.reload(); switched(); }
    @Override public void next() { settings.next(); switched(); }
    @Override public void nextQuality() { settings.nextQuality(); }

    private Program link(String name) throws IOException {
        Program shader = new Program(settings.folder(), name, cavern, ownClouds() ? settings.defines() : settings.defines().replace("#define OWN_CLOUDS 1\n", ""));
        programs.add(shader);
        device.program(shader.id);
        shader.i("gtexture", 0);
        for (int i = 0; i < 16; i++) shader.i("colortex" + i, i);
        shader.i("depthtex0", 3);
        shader.i("depthtex1", 4);
        shader.i("nativeNoise", 5);
        shader.i("nativeHues", 10);
        shader.i("nativeMaterials", 8);
        if (cavern) shader.i("nativeLightmap", 11);
        return shader;
    }

    private static int format(String name) throws IOException {
        if ("RGBA8".equals(name)) return GL_RGBA8;
        if ("RGBA16F".equals(name)) return GL_RGBA16F;
        throw new IOException("Unknown pack image format " + name);
    }

    private void make(int w, int h) throws IOException {
        images = new Images(w, h);
        images.create(ownClouds(), direct());
        boolean graphDirect = cavern;
        for (String row : Buffers.read(settings.folder() + "/graph.txt").split("\n")) {
            if (row.startsWith("clouds ")) {
                if (!ownClouds()) continue;
                row = row.substring(7);
            }
            String[] v = row.split(" ");
            if ("table".equals(v[0])) {
                if (Integer.parseInt(v[1]) != 6) throw new IOException("Unknown lighting table");
                images.create(6, Integer.parseInt(v[2]), Integer.parseInt(v[3]), GL_RGBA16F, false);
            } else if (cavern) {
                continue;
            } else if ("direct".equals(row)) {
                graphDirect = true;
            } else if ("slot".equals(v[0])) {
                float scale = Float.parseFloat(v[3]);
                images.create(Integer.parseInt(v[1]), Math.max(1, Math.round(w * scale)), Math.max(1, Math.round(h * scale)),
                        format(v[2]), Boolean.parseBoolean(v[4]));
            } else if ("pass".equals(v[0])) {
                queue.add(v);
            } else throw new IOException("Unknown native pass " + row);
        }
        if (images.textures[6] == 0 || graphDirect != direct() || graphDirect != queue.isEmpty()
                || !graphDirect && !"-1".equals(queue.get(queue.size() - 1)[2]))
            throw new IOException("Incomplete shader graph");
        Notice.building(name(), 0, stages());
    }

    /** Compile at least one program, then return to the game as soon as the frame budget is used. */
    private boolean advance() throws IOException {
        long deadline = System.nanoTime() + 2500000L;
        int total = stages();
        do {
            int index = programs.size();
            if (index < queue.size()) {
                String[] pass = queue.get(index);
                passes.add(new Pass(link(pass[1]), Integer.parseInt(pass[2])));
            } else switch (index - queue.size() + (cavern ? 1 : 0)) {
                case 0: sky = link("sky"); break;
                case 1: table = link("table"); break;
                case 2: land = link("land"); break;
                case 3: water = link("water"); break;
                default: throw new IllegalStateException("Unexpected shader stage");
            }
            Notice.building(name(), programs.size(), total);
        } while (programs.size() < total && System.nanoTime() < deadline);
        if (programs.size() < total) return false;
        depth = behind = tag = !rip.antimatter.core.Feature.PACK_INPUTS.on();
        for (Pass stage : passes) {
            depth |= stage.program.find("depthtex0") >= 0;
            behind |= stage.program.find("depthtex1") >= 0;
            tag |= stage.program.find("colortex2") >= 0;
        }
        Notice.say(name() + " on");
        System.out.println("[Antimatter Shaders] " + name() + " linked " + programs.size() + " programs at " + images.w + "x" + images.h + " " + quality());
        return true;
    }

    private void uniforms(Program p) {
        device.program(p.id);
        glUniformMatrix4(p.find("gbufferProjection"), false, camera.projection);
        glUniformMatrix4(p.find("gbufferProjectionInverse"), false, camera.clip);
        glUniformMatrix4(p.find("gbufferModelView"), false, camera.view);
        glUniformMatrix4(p.find("gbufferModelViewInverse"), false, camera.inverse);
        glUniformMatrix4(p.find("gbufferPreviousProjection"), false, camera.lastProjection);
        glUniformMatrix4(p.find("gbufferPreviousModelView"), false, camera.lastView);
        p.position("cameraPositionInt", "cameraPositionFract", camera.pos);
        p.position("previousCameraPositionInt", "previousCameraPositionFract", camera.last);
        double turn = sunAngle * (2.0 * Math.PI);
        float up = (float) Math.cos(turn);
        glUniform4f(p.find("nativeSunDir"), -(float) Math.sin(turn), up, 0, up);
        glUniform4f(p.find("nativeControls"), settings.value(Setting.EXPOSURE), settings.value(Setting.WATER_CLARITY),
                settings.cinema() ? settings.value(Setting.SOFTNESS) : .4f, settings.value(Setting.HAZE));
        glUniform3f(p.find("fogColor"), fog.get(0), fog.get(1), fog.get(2));
        glUniform3f(p.find("skyColor"), fog.get(0), fog.get(1), fog.get(2));
        glUniform2i(p.find("eyeBrightnessSmooth"), blockLight, skyLight);
        glUniform4f(p.find("waterStill"), still[0], still[1], still[2], still[3]);
        glUniform4f(p.find("waterFlow"), flow[0], flow[1], flow[2], flow[3]);
        p.f("eyeAltitude", (float) camera.pos[1]);
        p.f("viewWidth", images.w);
        p.f("viewHeight", images.h);
        p.f("near", 0.05f);
        p.f("far", distance);
        p.f("fogStart", distance * 0.75f);
        p.f("fogEnd", distance);
        p.f("frameTimeCounter", clock);
        p.f("frameTime", interval);
        p.f("rainStrength", rain);
        p.f("wetness", wet);
        p.f("nightVision", nightVision);
        p.f("blindness", blindness);
        p.i("frameCounter", count);
        p.i("isEyeInWater", medium);
        p.i("hasSkylight", cavern ? 0 : 1);
        p.i("hasCeiling", dimension == -1 ? 1 : 0);
        p.i("dhRenderDistance", 0);
    }

    @Override public boolean begin() {
        device.sync();
        if (glGetInteger(GL_CURRENT_PROGRAM) != 0) return false;
        glGetInteger(GL_VIEWPORT, viewport);
        int w = viewport.get(2), h = viewport.get(3);
        if (w <= 0 || h <= 0 || viewport.get(0) != 0 || viewport.get(1) != 0) return false;
        if (external()) {
            if (file != null && (lastWorld != world || file.changed())) close();
            lastWorld = world;
            glGetFloat(GL_COLOR_CLEAR_VALUE, fog);
            glGetFloat(GL_MODELVIEW_MATRIX, camera.view);
            glGetFloat(GL_PROJECTION_MATRIX, camera.projection);
            if (!camera.fixed(x, y, z, file == null)) return false;
            try {
                if (file == null) file = new FilePack(this, settings, device, screen, camera, dimension);
                return file.begin(w, h, fog, regions);
            } catch (IOException ex) { throw new IllegalStateException(ex.getMessage(), ex); }
        }
        if (images != null && (w != images.w || h != images.h || world != lastWorld)) close();
        long now = System.nanoTime();
        if (images == null) {
            epoch = previous = now;
            count = 0;
            wet = rain;
        }
        clock = (now - epoch) / 1.0e9f;
        interval = Math.min(0.25f, (now - previous) / 1.0e9f);
        previous = now;
        wet += (rain - wet) * (1 - (float) Math.exp(-interval * (rain > wet ? 0.6 : 0.1)));
        glGetFloat(GL_COLOR_CLEAR_VALUE, fog);
        glGetFloat(GL_MODELVIEW_MATRIX, camera.view);
        glGetFloat(GL_PROJECTION_MATRIX, camera.projection);
        if (!camera.fixed(x, y, z, count == 0)) {
            close();
            return false;
        }
        lastWorld = world;
        copied = riverbed = false;
        try {
            screen.begin();
            if (images == null) {
                try (Unpack layout = new Unpack()) { make(w, h); }
            }
            if (water == null && !advance()) return false;
            if (lights == null) lights = new PlacedLights();
            lights.tick(device, this, settings.value(Setting.LAMP_STRENGTH));
            if (tag && !direct()) images.clearWater();
            images.target(6);
            uniforms(table);
            glDrawArrays(GL_TRIANGLES, 0, 3);
        } catch (IOException e) {
            throw new IllegalStateException("Cannot open " + name(), e);
        } finally { screen.end(); }
        return true;
    }

    @Override public void sky() {
        try {
            screen.begin();
            images.bindAll();
            uniforms(sky);
            glDrawArrays(GL_TRIANGLES, 0, 3);
        } finally { screen.end(); }
    }

    private int distantOrigin = -1;

    @Override public void distantShadows(java.util.function.IntBinaryOperator caster, int revision) {
        if (file != null) return;
        device.sync();
        if (glGetInteger(GL_CURRENT_PROGRAM) == 0)
            shadow.draw(device, camera, this, count, caster, revision);
    }

    /** Same atmosphere, sun, lamps and water as the real chunks. The backdrop
     * has its own depth range so it must not write the near water mask. */
    public int distant(boolean wet) {
        if (file != null) return file.distant(wet);
        Program p = wet ? water : land;
        int origin = p.find("am_farOrigin");
        if (origin < 0) return -1;
        device.sync();
        before = glGetInteger(GL_CURRENT_PROGRAM);
        if (before != 0) return -1;
        drawing = true;
        images.terrain(false, false, false, lightmap);
        if (wet && !direct()) {
            images.riverbed(true);
            riverbed = true;
        }
        uniforms(p);
        if (wet) p.f("amRiverRange", 0);
        if (!cavern) {
            shadow.bind(p);
            if (!shadow.current(count)) glUniform4f(p.find("am_shadowInfo"), 0, 0, 0, 0);
        }
        lights.bind(p, settings.value(Setting.LAMP_STRENGTH));
        distantOrigin = origin;
        return origin;
    }

    @Override public void materials(int width, int height, byte[] ids) {
        surfaces.atlas(width, height, ids);
    }

    @Override public void terrain(boolean translucent) {
        device.sync();
        before = glGetInteger(GL_CURRENT_PROGRAM);
        if (before != 0) return;
        if (!cavern && !translucent) shadow.draw(device, camera, this, count);
        drawing = true;
        images.terrain(translucent, behind, tag, lightmap);
        if (translucent) copied = true;
        uniforms(translucent ? water : land);
        if (translucent) {
            boolean edge = riverbed && behind;
            if (edge) images.riverbed(false);
            water.f("amRiverRange", edge ? 1.5f * distance + 512 : 0);
        }
        surfaces.bind(translucent ? water : land);
        if (!cavern) shadow.bind(translucent ? water : land);
        lights.bind(translucent ? water : land, settings.value(Setting.LAMP_STRENGTH));
    }

    @Override public void endTerrain() {
        if (file != null) { file.end(); return; }
        if (!drawing) return;
        drawing = false;
        try {
            if (distantOrigin >= 0) {
                glUniform4f(distantOrigin, 0, 0, 0, 0);
                distantOrigin = -1;
            }
            device.program(before);
        }
        finally {
            surfaces.release();
            if (lights != null) lights.release();
            shadow.unbind();
            images.endTerrain();
        }
    }

    @Override public void finish() {
        if (file != null) { file.finish(); return; }
        if (direct()) {
            count++;
            camera.keep();
            return;
        }
        try {
            screen.begin();
            images.copy(0);
            if (depth) images.copy(3);
            if (!copied && behind) images.copy(4);
            images.bindAll();
            for (int i = 0; i < passes.size(); i++) {
                Pass pass = passes.get(i);
                if (pass.slot < 0) screen.destination(images.w, images.h);
                else images.target(pass.slot);
                uniforms(pass.program);
                glDrawArrays(GL_TRIANGLES, 0, 3);
                if (pass.slot >= 0) images.publish(pass.slot);
            }
            count++;
            camera.keep();
        } finally { screen.end(); }
    }

    @Override public void close() {
        if (file != null) { file.close(); file = null; }
        endTerrain();
        shadow.close();
        surfaces.close();
        if (lights != null) lights.close();
        lights = null;
        if (screen != null) screen.close();
        if (images != null) images.close();
        images = null;
        lastWorld = null;
        for (Program p : programs) p.close();
        Notice.cancel();
        queue.clear();
        passes.clear();
        programs.clear();
        table = sky = land = water = null;
    }
}
