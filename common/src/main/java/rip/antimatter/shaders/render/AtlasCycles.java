package rip.antimatter.shaders.render;

import com.mojang.blaze3d.platform.NativeImage;
import rip.antimatter.shaders.mixin.ImagePixels;
import net.minecraft.client.renderer.texture.SpriteContents;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;
import java.util.IdentityHashMap;

/** Reuse vanilla's exact RGBA results across animation periods on the render thread. */
public final class AtlasCycles {
    private final IdentityHashMap<SpriteContents, Sheet> sheets = new IdentityHashMap<>();
    private int remaining = 26 << 20;
    private int entries = 16384;

    private static long address(NativeImage image) {
        return ((ImagePixels) (Object) image).antimatterShaders$address();
    }

    static final class Level {
        final ByteBuffer source, original, result;
        final int bytes;

        Level(ByteBuffer source, ByteBuffer result) {
            this.source = source;
            this.result = result;
            this.bytes = result.capacity();
            this.original = ByteBuffer.allocate(source.capacity()).put(0, source, 0, source.capacity());
        }

        boolean unchanged(int row) {
            int offset = row * bytes;
            source.clear().limit(offset + bytes).position(offset);
            original.clear().limit(offset + bytes).position(offset);
            return source.equals(original);
        }

        boolean live(NativeImage input, NativeImage output) {
            return input != null && output != null
                    && address(input) == MemoryUtil.memAddress(source, 0)
                    && address(output) == MemoryUtil.memAddress(result, 0);
        }
    }

    private record Sample(int next, double weight, byte[] rgba, Sample older) {}

    private record Sheet(NativeImage[] src, NativeImage[] dst, Level[] levels, Sample[] rows, int bytes) {
        boolean valid(NativeImage[] input, NativeImage[] output, int first, int next) {
            if (input.length != src.length || output.length != dst.length || first < 0 || next < 0
                    || first >= rows.length || next >= rows.length || first == next) return false;
            // Never read a view after an image has been closed or replaced.
            for (int i = 0; i < levels.length; i++) {
                if (input[i] != src[i] || output[i] != dst[i] || !levels[i].live(input[i], output[i])
                        || !levels[i].unchanged(first) || !levels[i].unchanged(next)) return false;
            }
            return true;
        }
    }

    private Sheet open(SpriteContents sprite, NativeImage[] out) {
        if (sprite.getClass() != SpriteContents.class) return null;
        NativeImage[] in = sprite.byMipLevel;
        int w = sprite.width(), h = sprite.height();
        if (w <= 0 || h <= 0 || w > 64 || h > 64 || in.length == 0 || in.length > 7
                || in.length != out.length || in[0] == null) return null;
        int rows = in[0].getHeight() / h;
        if (rows < 2 || rows > 256) return null;
        int bytes = 0;
        for (int i = 0; i < in.length; i++) {
            NativeImage a = in[i], b = out[i];
            int x = w >> i, y = h >> i;
            if (x == 0 || y == 0 || (y << i) != h || a == null || b == null || a == b
                    || a.getClass() != NativeImage.class || b.getClass() != NativeImage.class
                    || a.format() != NativeImage.Format.RGBA || b.format() != NativeImage.Format.RGBA
                    || a.getWidth() != x || b.getWidth() != x || a.getHeight() != y * rows
                    || b.getHeight() != y || address(a) == 0 || address(b) == 0) return null;
            bytes += x * y * 4;
        }
        if (remaining < bytes * (rows + 1)) return null;
        remaining -= bytes * rows;
        Level[] levels = new Level[in.length];
        for (int i = 0; i < in.length; i++) {
            int n = out[i].getWidth() * out[i].getHeight() * 4;
            levels[i] = new Level(MemoryUtil.memByteBuffer(address(in[i]), n * rows),
                    MemoryUtil.memByteBuffer(address(out[i]), n));
        }
        return new Sheet(in.clone(), out.clone(), levels, new Sample[rows], bytes);
    }

    public boolean restore(SpriteContents sprite, NativeImage[] out, int first, int next, double weight) {
        Sheet sheet = sheets.get(sprite);
        if (sheet == null) {
            if (sheets.size() >= 1024 || entries == 0 || sheets.containsKey(sprite)) return false;
            sheet = open(sprite, out);
            sheets.put(sprite, sheet);
            if (sheet == null) return false;
        }
        if (!sheet.valid(sprite.byMipLevel, out, first, next)) {
            sheets.put(sprite, null);
            return false;
        }
        for (Sample s = sheet.rows[first]; s != null; s = s.older) {
            if (s.next != next || s.weight != weight) continue;
            int offset = 0;
            for (Level level : sheet.levels) {
                level.result.put(0, s.rgba, offset, level.bytes);
                offset += level.bytes;
            }
            return true;
        }
        return false;
    }

    public void store(SpriteContents sprite, NativeImage[] out, int first, int next, double weight) {
        Sheet sheet = sheets.get(sprite);
        if (sheet == null || entries == 0 || remaining < sheet.bytes
                || !sheet.valid(sprite.byMipLevel, out, first, next)) return;
        byte[] pixels = new byte[sheet.bytes];
        int offset = 0;
        for (Level level : sheet.levels) {
            level.result.get(0, pixels, offset, level.bytes);
            offset += level.bytes;
        }
        sheet.rows[first] = new Sample(next, weight, pixels, sheet.rows[first]);
        remaining -= sheet.bytes;
        entries--;
    }
}
