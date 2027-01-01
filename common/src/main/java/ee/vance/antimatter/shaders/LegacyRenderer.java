package ee.vance.antimatter.shaders;

import ee.vance.antimatter.shading.Pack;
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
    private final List<Program> programs = new ArrayList<Program>();
    private final List<Pass> passes = new ArrayList<Pass>();
    private final Camera camera = new Camera();
    private final FloatBuffer fog = Buffers.floats(16);
    private final IntBuffer viewport = Buffers.bytes(16 * 4).asIntBuffer();
    private PackSettings settings;
    private Device device;
    private Images images;
    private Screen screen;
    private Program table, sky, land, water;
    private Object lastWorld;
    private long epoch, previous;
    private int count, before;
    private float clock, interval, wet;
    private boolean drawing, copied;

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

    @Override public String name() { return settings.name(); }
    @Override public boolean enabled() { return settings.enabled(); }
    @Override public boolean clouds() { return settings.clouds(); }
    @Override public String quality() { return settings.quality(); }
    @Override public void reload() { settings.reload(); }
    @Override public void next() { settings.next(); }
    @Override public void nextQuality() { settings.nextQuality(); }

    private Program link(String name) throws IOException {
        Program shader = new Program(settings.folder(), name);
        programs.add(shader);
        device.program(shader.id);
        shader.i("gtexture", 0);
        for (int i = 0; i < 16; i++) shader.i("colortex" + i, i);
        shader.i("depthtex0", 3);
        shader.i("depthtex1", 4);
        shader.i("nativeNoise", 5);
        return shader;
    }

    private static int format(String name) throws IOException {
        if ("RGBA8".equals(name)) return GL_RGBA8;
        if ("RGBA16F".equals(name)) return GL_RGBA16F;
        throw new IOException("Unknown pack image format " + name);
    }

    private void make(int w, int h) throws IOException {
        images = new Images(w, h);
        images.create(clouds(), settings.direct());
        boolean direct = false;
        for (String row : Buffers.read(settings.folder() + "/graph.txt").split("\n")) {
            String[] v = row.split(" ");
            if ("table".equals(v[0])) {
                if (Integer.parseInt(v[1]) != 6) throw new IOException("Unknown lighting table");
                images.create(6, Integer.parseInt(v[2]), Integer.parseInt(v[3]), GL_RGBA16F, false);
            } else if ("direct".equals(row)) {
                direct = true;
            } else if ("slot".equals(v[0])) {
                float scale = Float.parseFloat(v[3]);
                images.create(Integer.parseInt(v[1]), Math.max(1, Math.round(w * scale)), Math.max(1, Math.round(h * scale)),
                        format(v[2]), Boolean.parseBoolean(v[4]));
            } else if ("pass".equals(v[0])) {
                passes.add(new Pass(link(v[1]), Integer.parseInt(v[2])));
            } else throw new IOException("Unknown native pass " + row);
        }
        if (images.textures[6] == 0 || direct != settings.direct() || direct != passes.isEmpty()
                || !direct && passes.get(passes.size() - 1).slot != -1)
            throw new IOException("Incomplete shader graph");
        table = link("table");
        sky = link("sky");
        land = link("land");
        water = link("water");
        System.out.println("[Antimatter Shaders] " + name() + " linked " + programs.size() + " programs at " + w + "x" + h + " " + quality());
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
        p.i("hasSkylight", 1);
        p.i("hasCeiling", 0);
        p.i("dhRenderDistance", 0);
    }

    @Override public boolean begin() {
        device.sync();
        if (glGetInteger(GL_CURRENT_PROGRAM) != 0) return false;
        glGetInteger(GL_VIEWPORT, viewport);
        int w = viewport.get(2), h = viewport.get(3);
        if (w <= 0 || h <= 0 || viewport.get(0) != 0 || viewport.get(1) != 0) return false;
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
        copied = false;
        try {
            screen.begin();
            if (images == null) {
                try (Unpack layout = new Unpack()) { make(w, h); }
            }
            if (!settings.direct()) images.clearWater();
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

    @Override public void terrain(boolean translucent) {
        device.sync();
        before = glGetInteger(GL_CURRENT_PROGRAM);
        if (before != 0) return;
        drawing = true;
        images.terrain(translucent);
        if (translucent) copied = true;
        uniforms(translucent ? water : land);
    }

    @Override public void endTerrain() {
        if (!drawing) return;
        drawing = false;
        try { device.program(before); }
        finally { images.endTerrain(); }
    }

    @Override public void finish() {
        if (settings.direct()) {
            // Low completes color grading in the sky and terrain stages.
            count++;
            camera.keep();
            return;
        }
        try {
            screen.begin();
            images.copy(0);
            images.copy(3);
            if (!copied) images.copy(4);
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
        endTerrain();
        if (screen != null) screen.close();
        if (images != null) images.close();
        images = null;
        lastWorld = null;
        for (Program p : programs) p.close();
        passes.clear();
        programs.clear();
        table = sky = land = water = null;
    }
}
