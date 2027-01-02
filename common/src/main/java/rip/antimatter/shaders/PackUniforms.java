package rip.antimatter.shaders;

import rip.antimatter.shading.Pack;
import rip.antimatter.shaders.pack.Expr;
import rip.antimatter.shaders.pack.PackInfo;
import rip.antimatter.shaders.pack.ShaderPack;
import java.nio.FloatBuffer;
import java.util.HashMap;
import java.util.Map;
import static org.lwjgl.opengl.GL20.*;

/** One snapshot per rendered frame, including the pack's ordered custom expressions. */
final class PackUniforms implements Expr.Ctx {
    private final PackInfo info;
    private final Camera camera;
    private final Map<String, float[]> values = new HashMap<>();
    private final Map<String, FloatBuffer> matrices = new HashMap<>();
    final FloatBuffer sunView = Buffers.floats(16), sunProjection = Buffers.floats(16);
    private final FloatBuffer sunInverse = Buffers.floats(16), sunClip = Buffers.floats(16);
    private final FloatBuffer customMatrix = Buffers.floats(16);
    private final float[] eye = new float[2];
    private long previous;
    private boolean positioned;
    private double baseX, baseY, baseZ, offsetX, offsetY;
    private float dt, time, wetness;
    private int count;

    PackUniforms(PackInfo info, Camera camera) {
        this.info = info;
        this.camera = camera;
        matrices.put("gbufferModelView", camera.view);
        matrices.put("gbufferProjection", camera.projection);
        matrices.put("gbufferModelViewInverse", camera.inverse);
        matrices.put("gbufferProjectionInverse", camera.clip);
        matrices.put("gbufferPreviousModelView", camera.lastView);
        matrices.put("gbufferPreviousProjection", camera.lastProjection);
        matrices.put("shadowModelView", sunView);
        matrices.put("shadowModelViewInverse", sunInverse);
        matrices.put("shadowProjection", sunProjection);
        matrices.put("shadowProjectionInverse", sunClip);
        matrices.put("dhProjection", camera.projection);
        matrices.put("dhProjectionInverse", camera.clip);
        matrices.put("dhPreviousProjection", camera.lastProjection);
        matrices.put("projectionMatrix", camera.projection);
        matrices.put("modelViewMatrix", camera.view);
        for (Map.Entry<String, String> m : info.pack.standard().entrySet()) {
            try { set(m.getKey(), Float.parseFloat(m.getValue())); }
            catch (NumberFormatException notNumber) { /* Flag macros have no numeric value. */ }
        }
        PackBiomes.constants(this, Integer.parseInt(info.pack.standard().get("ANTIMATTER_GAME_VERSION")));
        set("centerDepthSmooth", 1);
        values.put("entityColor", new float[4]);
        set("entityId", -1);
        set("blockEntityId", -1);
        set("heldItemId2", -1);
        set("cloudHeight", 128);
        set("isAlive", 1);
        set("isLiving", 1);
        set("isOnGround", 1);
        set("PI", Math.PI);
    }

    @Override public float frameTime() { return dt; }
    private static final float[] UNKNOWN = {-1};

    @Override public float[] lookup(String name) {
        float[] found = values.get(name);
        // Zero is the ocean. Missing biome names must never match it.
        if (found == null && (name.startsWith("BIOME_") || name.startsWith("CAT_"))) return UNKNOWN;
        return found;
    }

    private float[] at(String key, int size) {
        float[] a = values.get(key);
        if (a == null || a.length != size) values.put(key, a = new float[size]);
        return a;
    }

    void set(String key, double x) { at(key, 1)[0] = (float)x; }
    void set(String key, double x, double y) {
        float[] a = at(key, 2);
        a[0] = (float)x;
        a[1] = (float)y;
    }
    void set(String key, double x, double y, double z) {
        float[] a = at(key, 3);
        a[0] = (float)x;
        a[1] = (float)y;
        a[2] = (float)z;
    }

    private void position(String key, double[] p) { set(key, p[0], p[1], p[2]); }

    void frame(Pack p, int w, int h, int dim, int held, FloatBuffer fog) {
        long now = System.nanoTime();
        dt = previous == 0 ? 1f / 60 : Math.min(.25f, (now - previous) * 1.e-9f);
        previous = now;
        time = (time + dt) % 3600;
        wetness += (p.rain - wetness) * (count == 0 ? 1 : 1 - Math.exp(-dt * (p.rain > wetness ? .6 : .1)));
        float amount = count == 0 ? 1 : 1 - (float)Math.exp(-dt * 2);
        eye[0] += (p.blockLight - eye[0]) * amount;
        eye[1] += (p.skyLight - eye[1]) * amount;
        set("frameTime", dt);
        set("frameTimeCounter", time);
        set("frameCounter", count);
        set("viewWidth", w);
        set("viewHeight", h);
        set("viewSize", w, h);
        set("aspectRatio", (double)w / h);
        set("near", camera.projection.get(14) / (camera.projection.get(10) - 1));
        set("far", p.distance);
        set("dhFarPlane", p.distance);
        set("dhRenderDistance", p.distance);
        set("renderDistance", p.distance);
        set("dimension", dim);
        set("worldTime", Math.floorMod(p.dayTime, 24000L));
        set("worldDay", Math.floorDiv(p.dayTime, 24000L));
        set("moonPhase", Math.floorMod(Math.floorDiv(p.dayTime, 24000L), 8L));
        set("rainStrength", p.rain);
        set("thunderStrength", p.thunder);
        set("wetness", wetness);
        set("eyeAltitude", camera.pos[1]);
        set("eyeBrightness", p.blockLight, p.skyLight);
        set("eyeBrightnessSmooth", Math.round(eye[0]), Math.round(eye[1]));
        set("isEyeInWater", p.medium);
        set("isInWater", p.medium == 1 ? 1 : 0);
        set("isInLava", p.medium == 2 ? 1 : 0);
        set("nightVision", p.nightVision);
        set("blindness", p.blindness);
        set("darknessFactor", 0);
        set("darknessLightFactor", 0);
        set("screenBrightness", p.brightness);
        set("heldItemId", held);
        set("heldBlockLightValue", p.heldLight);
        set("heldBlockLightValue2", 0);
        set("currentRenderedItemId", held);
        set("atlasSize", p.atlasWidth, p.atlasHeight);
        set("textureSize", p.atlasWidth, p.atlasHeight);
        set("biome", p.biome);
        set("biome_category", PackBiomes.category(p.biome));
        set("heavyFog", dim == -1 ? 1 : 0);
        set("temperature", p.temperature);
        set("rainfall", p.rainfall);
        set("biome_precipitation", p.rainfall <= 0 ? 0 : p.temperature < .15 ? 2 : 1);
        set("isSneaking", p.sneaking ? 1 : 0);
        set("isSprinting", p.sprinting ? 1 : 0);
        set("isOnGround", p.grounded ? 1 : 0);
        set("fogColor", fog.get(0), fog.get(1), fog.get(2));
        set("skyColor", p.skyRed, p.skyGreen, p.skyBlue);
        position("cameraPosition", camera.pos);
        position("previousCameraPosition", camera.last);
        set("relativeEyePosition", camera.pos[0] - p.x, camera.pos[1] - p.y, camera.pos[2] - p.z);
        set("playerPosition", p.x, p.y, p.z);
        set("renderStage", 0);
        set("alphaTestRef", .1);
        sun(p.sunAngle);

        for (ShaderPack.Custom custom : info.pack.custom) {
            if (custom.expr == null) continue;
            try { values.put(custom.name, custom.expr.eval(this)); }
            catch (ArithmeticException | IndexOutOfBoundsException ignored) { values.remove(custom.name); }
        }
        count = (count + 1) % 720720;
    }

    private void sun(float celestial) {
        float sun = (celestial + .25f) % 1, turn = sun > .5f ? sun - .5f : sun;
        set("sunAngle", sun);
        set("shadowAngle", turn);
        double a = celestial * 2 * Math.PI, tilt = Math.toRadians(info.sunPathRotation);
        double ct = Math.cos(tilt), st = Math.sin(tilt);
        double x = -Math.sin(a), y = Math.cos(a) * ct, z = -Math.cos(a) * st;
        FloatBuffer m = camera.view;
        double u = 100 * (m.get(0) * x + m.get(4) * y + m.get(8) * z);
        double v = 100 * (m.get(1) * x + m.get(5) * y + m.get(9) * z);
        double w = 100 * (m.get(2) * x + m.get(6) * y + m.get(10) * z);
        set("sunPosition", u, v, w);
        set("moonPosition", -u, -v, -w);
        double sign = sun > .5f ? -1 : 1;
        set("shadowLightPosition", u * sign, v * sign, w * sign);
        set("upPosition", 100 * m.get(4), 100 * m.get(5), 100 * m.get(6));

        // Rx(90) Rz(90 - day angle) Rx(sun path), centred on the pack's shadow interval.
        double angle = (.25 - turn) * 2 * Math.PI, c = Math.cos(angle), s = Math.sin(angle);
        double interval = Math.max(.0001, info.shadow.interval);
        double bx = (Math.floor(camera.pos[0] / interval) + .5) * interval;
        double by = (Math.floor(camera.pos[1] / interval) + .5) * interval;
        double bz = (Math.floor(camera.pos[2] / interval) + .5) * interval;
        double dx = camera.pos[0] - bx, dy = camera.pos[1] - by, dz = camera.pos[2] - bz;
        sunView.clear();
        sunView.put((float)c).put(0).put((float)s).put(0);
        sunView.put((float)(-s * ct)).put((float)-st).put((float)(c * ct)).put(0);
        sunView.put((float)(s * st)).put((float)-ct).put((float)(-c * st)).put(0);
        float reach = Math.max(1, info.shadow.distance);
        // A pack can move its shadow origin several blocks at a time. Advance
        // by whole map pixels in the light's plane, also across negative cells.
        if (positioned && (baseX != bx || baseY != by || baseZ != bz)) {
            double step = 2.0 * reach / Math.max(1, info.shadow.resolution);
            offsetX += (bx - baseX)*sunView.get(0) + (by - baseY)*sunView.get(4) + (bz - baseZ)*sunView.get(8);
            offsetY += (bx - baseX)*sunView.get(1) + (by - baseY)*sunView.get(5) + (bz - baseZ)*sunView.get(9);
            offsetX -= step * Math.rint(offsetX / step);
            offsetY -= step * Math.rint(offsetY / step);
        }
        baseX = bx;
        baseY = by;
        baseZ = bz;
        positioned = true;
        for (int i = 0; i < 3; i++) {
            double offset = i == 0 ? offsetX : i == 1 ? offsetY : 0;
            sunView.put((float)(sunView.get(i)*dx + sunView.get(4+i)*dy + sunView.get(8+i)*dz + offset));
        }
        sunView.put(1).flip();
        float n = info.shadow.near, f = info.shadow.far;
        if (!(f > n)) { n = -100.05f; f = 156; }
        for (int i = 0; i < 16; i++) sunProjection.put(i, 0);
        sunProjection.put(0, 1/reach).put(5, 1/reach).put(10, -2/(f-n)).put(14, -(f+n)/(f-n)).put(15, 1);
        camera.invert(sunView, sunInverse);
        camera.invert(sunProjection, sunClip);
    }

    void apply(PackProgram program) {
        for (PackProgram.Input v : program.values) {
            int i = v.location;
            if (v.type == GL_FLOAT_MAT4) {
                FloatBuffer m = matrices.get(v.name);
                if (m == null) {
                    float[] a = values.get(v.name);
                    if (a == null || a.length < 16) continue;
                    customMatrix.clear();
                    customMatrix.put(a, 0, 16).flip();
                    m = customMatrix;
                }
                glUniformMatrix4(i, false, m);
                continue;
            }
            float[] a = values.get(v.name);
            if (a == null || a.length == 0) continue;
            float x = a[0], y = a.length > 1 ? a[1] : 0, z = a.length > 2 ? a[2] : 0, w = a.length > 3 ? a[3] : 0;
            switch (v.type) {
                case 0x1406: glUniform1f(i, x); break;
                case GL_FLOAT_VEC2: glUniform2f(i, x, y); break;
                case GL_FLOAT_VEC3: glUniform3f(i, x, y, z); break;
                case GL_FLOAT_VEC4: glUniform4f(i, x, y, z, w); break;
                case 0x1404: case GL_BOOL: glUniform1i(i, (int)x); break;
                case GL_INT_VEC2: case GL_BOOL_VEC2: glUniform2i(i, (int)x, (int)y); break;
                case GL_INT_VEC3: case GL_BOOL_VEC3: glUniform3i(i, (int)x, (int)y, (int)z); break;
                case GL_INT_VEC4: case GL_BOOL_VEC4: glUniform4i(i, (int)x, (int)y, (int)z, (int)w); break;
                default: break;
            }
        }
    }
}
