package rip.antimatter.shaders;

import rip.antimatter.core.Config;
import rip.antimatter.early.HardwareDefaults;
import rip.antimatter.shading.Pack;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import static org.lwjgl.opengl.GL11.*;
import static org.lwjgl.opengl.GL12.*;
import static org.lwjgl.opengl.GL13.*;
import static org.lwjgl.opengl.GL14.*;
import static org.lwjgl.opengl.GL20.*;
import static org.lwjgl.opengl.GL30.*;

/** Depth from the active light direction. All coordinates stay relative to the eye to preserve distant precision. */
final class Shadow {
    private final FloatBuffer projection = Buffers.floats(16);
    private int framebuffer, texture, size, reach, previous;
    private int frame = -1;
    private long config = -1;
    private Program caster;
    private boolean valid, bound;
    private long rendered, reused, updated;
    private int revision, distantRevision = -1;
    private boolean reuse;
    private double sx, sy, sz, angle;
    // Fractional offset of the last completed map in light space.
    private double phaseX, phaseY;

    private void settings(String quality) {
        if (config == Config.revision()) return;
        config = Config.revision();
        reuse = Boolean.parseBoolean(Config.text(HardwareDefaults.SHADOW_REUSE_KEY, "true"));
        String requested = Config.text(HardwareDefaults.SHADOW_KEY, "auto");
        int[] choice = HardwareDefaults.autoShadow(HardwareDefaults.previewClass());
        int scale = 100, distance = 128;
        if ("auto".equals(requested)) {
            scale = choice[0];
            if (choice[1] > 0) distance = choice[1];
        } else if ("75".equals(requested)) {
            scale = 75;
            distance = HardwareDefaults.SHADOW_75_DISTANCE;
        } else if ("50".equals(requested)) {
            scale = 50;
            distance = HardwareDefaults.SHADOW_50_DISTANCE;
        }
        int base = "High".equals(quality) ? 2048 : "Low".equals(quality) ? 768 : 1536;
        int side = Math.min(glGetInteger(GL_MAX_TEXTURE_SIZE), base * scale / 100);
        if (side != size) release();
        size = side;
        reach = distance;
        valid = false;
    }

    private void allocate() {
        texture = glGenTextures();
        glBindTexture(GL_TEXTURE_2D, texture);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_COMPARE_MODE, GL_COMPARE_REF_TO_TEXTURE);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_COMPARE_FUNC, GL_LEQUAL);
        glTexImage2D(GL_TEXTURE_2D, 0, GL_DEPTH_COMPONENT24, size, size, 0, GL_DEPTH_COMPONENT, GL_UNSIGNED_INT, (ByteBuffer) null);
        framebuffer = glGenFramebuffers();
        glBindFramebuffer(GL_FRAMEBUFFER, framebuffer);
        glFramebufferTexture2D(GL_FRAMEBUFFER, GL_DEPTH_ATTACHMENT, GL_TEXTURE_2D, texture, 0);
        glReadBuffer(GL_NONE);
        glDrawBuffer(GL_NONE);
        if (glCheckFramebufferStatus(GL_FRAMEBUFFER) != GL_FRAMEBUFFER_COMPLETE)
            throw new IllegalStateException("Unsupported shadow depth buffer");
    }

    private void aim(double turn) {
        float dx = -(float) Math.sin(turn), dy = (float) Math.cos(turn);
        if (dy < 0) { dx = -dx; dy = -dy; }
        float span = reach + 4;
        projection.clear();
        projection.put(dy / span).put(0).put(-dx / 320).put(0);
        projection.put(-dx / span).put(0).put(-dy / 320).put(0);
        projection.put(0).put(1 / span).put(0).put(0);
        projection.put(0).put(0).put(0).put(1);
        projection.flip();
    }

    /** Advance from the last camera origin by whole texels. The light can rotate
     * smoothly without multiplying a large absolute world coordinate by its angle. */
    private void stabilize(double dx, double dy, double dz) {
        double pixel = 2.0 / size;
        if (valid) {
            phaseX += dx * projection.get(0) + dy * projection.get(4) + dz * projection.get(8);
            phaseY += dx * projection.get(1) + dy * projection.get(5) + dz * projection.get(9);
            phaseX -= Math.rint(phaseX / pixel) * pixel;
            phaseY -= Math.rint(phaseY / pixel) * pixel;
        } else {
            phaseX = phaseY = 0;
        }
        projection.put(12, (float) phaseX);
        projection.put(13, (float) phaseY);
    }

    boolean current(int index) { return frame == index; }

    void draw(Pack.Device device, Camera camera, Pack pack, int index) {
        draw(device, camera, pack, index, null, -1);
    }

    void draw(Pack.Device device, Camera camera, Pack pack, int index,
              java.util.function.IntBinaryOperator backdrop, int landRevision) {
        if (frame == index) return;
        frame = index;
        settings(pack.quality());
        double turn = pack.sunAngle * (2 * Math.PI);
        if (Math.abs(Math.cos(turn)) < .03) { valid = false; return; }
        long now = System.nanoTime();
        double dx = camera.pos[0] - sx, dy = camera.pos[1] - sy, dz = camera.pos[2] - sz;
        if (valid && reuse && landRevision == distantRevision && device.terrainRevision() == revision && now - updated < 85000000L
                && Math.abs(turn - angle) < .0015 && Math.abs(dx) + Math.abs(dy) + Math.abs(dz) < 1.5) {
            // The reused depth texture keeps its old origin. Shift the receiver into that light space.
            for (int axis = 0; axis < 3; axis++) {
                double phase = axis == 0 ? phaseX : axis == 1 ? phaseY : 0;
                projection.put(12 + axis, (float) (phase + dx * projection.get(axis) + dy * projection.get(axis + 4)
                        + dz * projection.get(axis + 8)));
            }
            reused++;
            return;
        }
        sx = camera.pos[0]; sy = camera.pos[1]; sz = camera.pos[2];
        angle = turn;
        updated = now;
        revision = device.terrainRevision();
        distantRevision = landRevision;
        aim(turn);
        stabilize(dx, dy, dz);
        int old = glGetInteger(GL_FRAMEBUFFER_BINDING), active = glGetInteger(GL_ACTIVE_TEXTURE);
        int program = glGetInteger(GL_CURRENT_PROGRAM);
        glPushAttrib(GL_ENABLE_BIT | GL_DEPTH_BUFFER_BIT | GL_COLOR_BUFFER_BIT | GL_VIEWPORT_BIT | GL_POLYGON_BIT);
        glActiveTexture(GL_TEXTURE7);
        int saved = glGetInteger(GL_TEXTURE_BINDING_2D);
        try {
            if (caster == null) caster = new Program("", "caster");
            if (framebuffer == 0) allocate();
            glBindFramebuffer(GL_FRAMEBUFFER, framebuffer);
            glActiveTexture(GL_TEXTURE0);
            glViewport(0, 0, size, size);
            glDisable(GL_SCISSOR_TEST);
            glDisable(GL_CULL_FACE);
            glDisable(GL_ALPHA_TEST);
            glEnable(GL_DEPTH_TEST);
            glDepthMask(true);
            glDepthFunc(GL_LEQUAL);
            glEnable(GL_POLYGON_OFFSET_FILL);
            glPolygonOffset(1.2f, 2f);
            glClearDepth(1);
            glClear(GL_DEPTH_BUFFER_BIT);
            device.program(caster.id);
            caster.i("blocks", 0);
            glUniformMatrix4(caster.find("cameraInverse"), false, camera.inverse);
            glUniformMatrix4(caster.find("sunProjection"), false, projection);
            if (backdrop != null) {
                int origin = caster.find("farOrigin");
                if (origin >= 0) glUniform4f(origin, 0, 0, 0, 0);
            }
            valid = device.cast(pack.x, pack.y, pack.z, reach);
            if (backdrop != null) {
                // The local pass ends with its last section's translation on the GPU.
                // Far vertices already include their offset from the eye.
                device.sync();
                valid |= backdrop.applyAsInt(caster.find("farOrigin"), reach) > 0;
            }
            rendered++;
        } catch (IOException e) { throw new IllegalStateException("Shadow program", e); }
        finally {
            device.program(program);
            glBindFramebuffer(GL_FRAMEBUFFER, old);
            glActiveTexture(GL_TEXTURE7);
            glBindTexture(GL_TEXTURE_2D, saved);
            glActiveTexture(active);
            glPopAttrib();
        }
    }

    void bind(Program program) {
        int active = glGetInteger(GL_ACTIVE_TEXTURE);
        glActiveTexture(GL_TEXTURE7);
        previous = glGetInteger(GL_TEXTURE_BINDING_2D);
        glBindTexture(GL_TEXTURE_2D, texture);
        glActiveTexture(active);
        bound = true;
        program.i("nativeShadows", 7);
        glUniform4f(program.find("am_shadowInfo"), valid ? 1 : 0, 1f / Math.max(size, 1), valid ? reach : 0, 0);
        if (valid) glUniformMatrix4(program.find("nativeShadowMatrix"), false, projection);
    }

    void unbind() {
        if (!bound) return;
        bound = false;
        int active = glGetInteger(GL_ACTIVE_TEXTURE);
        glActiveTexture(GL_TEXTURE7);
        glBindTexture(GL_TEXTURE_2D, previous);
        glActiveTexture(active);
    }

    private void release() {
        if (texture != 0) glDeleteTextures(texture);
        if (framebuffer != 0) glDeleteFramebuffers(framebuffer);
        texture = framebuffer = 0;
        valid = false;
    }

    void close() {
        unbind();
        release();
        if (caster != null) caster.close();
        caster = null;
        frame = -1;
        config = -1;
    }
}
