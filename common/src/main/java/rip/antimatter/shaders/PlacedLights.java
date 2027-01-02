package rip.antimatter.shaders;

import rip.antimatter.shading.Pack;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.concurrent.CompletableFuture;
import static org.lwjgl.opengl.GL11.*;
import static org.lwjgl.opengl.GL12.*;
import static org.lwjgl.opengl.GL13.*;

/** Read a bounded part of the client view at a time. Only the immutable light arrays go to a worker. */
final class PlacedLights {
    static final String SOURCE = "uniform sampler3D nativeHues;\nuniform float nativeHue, nativeTint;\nvec3 am_lampTint(vec3 pos, vec3 normal, vec3 warm) {\nfloat edge = max(max(abs(pos.x), abs(pos.z)), 2.0 * abs(pos.y));\nif (nativeHue < 0.5 || edge >= 50.0) return warm;\nvec4 hue = texture(nativeHues, (pos + am_camera.xyz + normal * 0.9) * vec3(1.0 / 128.0, 1.0 / 64.0, 1.0 / 128.0));\nhue *= nativeTint * (1.0 - smoothstep(38.0, 50.0, edge));\nreturn warm * (1.0 - hue.a) + hue.rgb;\n}\n";
    private static final float[][] COLOURS = { {}, {1f,.28f,.06f}, {.07f,.79f,1f}, {.46f,1f,.91f},
            {1f,.048f,.027f}, {.66f,.22f,1f}, {1f,.70f,.26f}, {.88f,.81f,1f} };
    private final short[][] sections = new short[9 * 5 * 9][];
    private short[][] previous;
    private int x, y, z, cursor, texture, old;
    private long next;
    private boolean visible, bound, unsupported;
    private CompletableFuture<byte[]> result;
    private LampVolume volume;
    private ByteBuffer pixels;

    private byte[] build(int cx, int cy, int cz, short[][] parts) {
        if (volume == null) volume = new LampVolume(COLOURS);
        byte[] data = new byte[LampVolume.BYTES];
        int l = (cx - 64) >> 4, b = (cy - 32) >> 4, n = (cz - 64) >> 4;
        return volume.fill((i,j,k) -> parts[((j - b) * 9 + k - n) * 9 + i - l], cx, cy, cz, data) ? data : null;
    }

    void tick(Pack.Device device, Pack pack, float strength) {
        if (unsupported || strength == 0 || pack.world == null) return;
        long now = System.nanoTime();
        if (result != null) {
            if (!result.isDone()) return;
            byte[] data = result.join();
            result = null;
            visible = data != null;
            if (visible) upload(data);
        }
        if (now < next) return;
        if (previous == null && cursor == 0 || Math.abs(pack.x - x) > 6 || Math.abs(pack.z - z) > 6 || Math.abs(pack.y - y) > 4) {
            x = (int) Math.floor(pack.x) & ~1;
            y = (int) Math.floor(pack.y) & ~1;
            z = (int) Math.floor(pack.z) & ~1;
            cursor = 0;
            previous = null;
            visible = false;
        }
        long stop = now + 450000;
        int budget = 48;
        do {
            int i = cursor++;
            try {
                sections[i] = device.lamps(pack.world, ((x - 64) >> 4) + i % 9,
                        ((y - 32) >> 4) + i / 81, ((z - 64) >> 4) + i / 9 % 9);
            } catch (NoSuchMethodError oldCore) {
                unsupported = true;
                return;
            }
        } while (cursor < sections.length && --budget > 0 && System.nanoTime() < stop);
        if (cursor < sections.length) return;
        cursor = 0;
        next = now + 100000000L;
        if (Arrays.equals(previous, sections)) return;
        short[][] copy = sections.clone();
        previous = copy;
        boolean any = false;
        for (short[] section : copy) if (section != null && section[4096] != 0) { any = true; break; }
        if (!any) { visible = false; return; }
        int cx = x, cy = y, cz = z;
        result = CompletableFuture.supplyAsync(() -> build(cx, cy, cz, copy));
    }

    private void upload(byte[] data) {
        if (pixels == null) pixels = Buffers.bytes(data.length);
        pixels.clear();
        pixels.put(data);
        pixels.flip();
        int unit = glGetInteger(GL_ACTIVE_TEXTURE);
        glActiveTexture(GL_TEXTURE10);
        int saved = glGetInteger(GL_TEXTURE_BINDING_3D);
        int w = LampVolume.ACROSS, h = LampVolume.UP;
        try (Unpack layout = new Unpack()) {
            if (texture == 0) {
                texture = glGenTextures();
                glBindTexture(GL_TEXTURE_3D, texture);
                glTexParameteri(GL_TEXTURE_3D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
                glTexParameteri(GL_TEXTURE_3D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
                glTexImage3D(GL_TEXTURE_3D, 0, GL_RGBA8, w, h, w, 0, GL_RGBA, GL_UNSIGNED_BYTE, pixels);
            } else {
                glBindTexture(GL_TEXTURE_3D, texture);
                glTexSubImage3D(GL_TEXTURE_3D, 0, 0, 0, 0, w, h, w, GL_RGBA, GL_UNSIGNED_BYTE, pixels);
            }
        } finally {
            glBindTexture(GL_TEXTURE_3D, saved);
            glActiveTexture(unit);
        }
    }

    void bind(Program program, float strength) {
        boolean use = visible && strength > 0;
        program.f("nativeHue", use ? 1 : 0);
        program.f("nativeTint", strength);
        if (!use) return;
        int unit = glGetInteger(GL_ACTIVE_TEXTURE);
        glActiveTexture(GL_TEXTURE10);
        old = glGetInteger(GL_TEXTURE_BINDING_3D);
        glBindTexture(GL_TEXTURE_3D, texture);
        glActiveTexture(unit);
        bound = true;
    }

    void release() {
        if (!bound) return;
        bound = false;
        int unit = glGetInteger(GL_ACTIVE_TEXTURE);
        glActiveTexture(GL_TEXTURE10);
        glBindTexture(GL_TEXTURE_3D, old);
        glActiveTexture(unit);
    }

    void close() {
        release();
        if (texture != 0) glDeleteTextures(texture);
        texture = 0;
    }
}
