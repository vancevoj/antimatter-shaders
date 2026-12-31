package ee.vance.amshaders.pack;

import java.util.concurrent.CompletableFuture;

/**
 * A volume of noise for native packs that ask for it ({@code "noise": true}): 64 x 64 x 64, four bytes a cell, and it goes on at its rims from the other side.
 * Red: soft lumps, drawn from smooth noise in four sizes that round cells have swollen. Green, blue, alpha: round cells, 4, 8 and 16 of them a side, bright in the middle.
 * Always the same. Made on a helper thread while the pack is read; no game in here.
 */
public final class NoiseVolume {
    public static final int SIDE = 64, BYTES = SIDE * SIDE * SIDE * 4;
    /** The names the packs' programs know it by. */
    public static final String SAMPLER = "nativeNoise";
    public static final String GLSL = "uniform sampler3D nativeNoise;\n#define am_noise(p) textureLod(nativeNoise,p,0.0)\n";

    private static CompletableFuture<byte[]> made;

    private NoiseVolume() {
    }

    /** Begins to make it, if nobody has yet. */
    public static synchronized CompletableFuture<byte[]> start() {
        if (made == null) made = CompletableFuture.supplyAsync(NoiseVolume::make);
        return made;
    }

    private static float hash(int x, int y, int z, int seed) {
        int k = x * 73856093 ^ y * 19349663 ^ z * 83492791 ^ seed * 0x9E3779B1;
        k = (k ^ k >>> 15) * 0x85EBCA77;
        k = (k ^ k >>> 13) * 0xC2B2AE3D;
        return ((k ^ k >>> 16) >>> 8) * (1f / (1 << 24));
    }

    /** One minus the distance to the nearest of the points that lie one to a cell, {@code cells} of them a side. */
    private static float[] round(int cells, int seed) {
        float[] px = new float[cells * cells * cells], py = new float[px.length], pz = new float[px.length], out = new float[SIDE * SIDE * SIDE];
        for (int z = 0, i = 0; z < cells; z++) for (int y = 0; y < cells; y++) for (int x = 0; x < cells; x++, i++) {
            px[i] = hash(x, y, z, seed);
            py[i] = hash(x, y, z, seed + 1);
            pz[i] = hash(x, y, z, seed + 2);
        }
        float step = (float) cells / SIDE;
        for (int z = 0, o = 0; z < SIDE; z++) for (int y = 0; y < SIDE; y++) for (int x = 0; x < SIDE; x++, o++) {
            float fx = (x + 0.5f) * step, fy = (y + 0.5f) * step, fz = (z + 0.5f) * step, near = 9;
            int ix = (int) fx, iy = (int) fy, iz = (int) fz;
            for (int c = iz - 1; c <= iz + 1; c++) for (int b = iy - 1; b <= iy + 1; b++) for (int a = ix - 1; a <= ix + 1; a++) {
                int i = (Math.floorMod(c, cells) * cells + Math.floorMod(b, cells)) * cells + Math.floorMod(a, cells);
                float dx = a + px[i] - fx, dy = b + py[i] - fy, dz = c + pz[i] - fz;
                near = Math.min(near, dx * dx + dy * dy + dz * dz);
            }
            out[o] = ee.vance.antimatter.plain.Old.clamp(1 - (float) Math.sqrt(near), 0f, 1f);
        }
        return out;
    }

    private static float ease(float t) {
        return t * t * t * (t * (t * 6 - 15) + 10);
    }

    /** Adds smooth noise with {@code cells} slopes a side. */
    private static void smooth(float[] to, int cells, int seed, float share) {
        float[] sx = new float[cells * cells * cells], sy = new float[sx.length], sz = new float[sx.length];
        for (int z = 0, i = 0; z < cells; z++) for (int y = 0; y < cells; y++) for (int x = 0; x < cells; x++, i++) {
            double turn = hash(x, y, z, seed) * 2 * Math.PI, v = hash(x, y, z, seed + 1) * 2 - 1, q = Math.sqrt(1 - v * v);
            sx[i] = (float) (Math.cos(turn) * q);
            sy[i] = (float) (Math.sin(turn) * q);
            sz[i] = (float) v;
        }
        float step = (float) cells / SIDE;
        for (int z = 0, o = 0; z < SIDE; z++) for (int y = 0; y < SIDE; y++) for (int x = 0; x < SIDE; x++, o++) {
            float fx = (x + 0.5f) * step, fy = (y + 0.5f) * step, fz = (z + 0.5f) * step, sum = 0;
            int ix = (int) fx, iy = (int) fy, iz = (int) fz;
            fx -= ix;
            fy -= iy;
            fz -= iz;
            float wx = ease(fx), wy = ease(fy), wz = ease(fz);
            for (int k = 0; k < 8; k++) {
                int a = k & 1, b = k >> 1 & 1, c = k >> 2;
                int i = ((iz + c) % cells * cells + (iy + b) % cells) * cells + (ix + a) % cells;
                sum += (sx[i] * (fx - a) + sy[i] * (fy - b) + sz[i] * (fz - c)) * (a == 1 ? wx : 1 - wx) * (b == 1 ? wy : 1 - wy) * (c == 1 ? wz : 1 - wz);
            }
            to[o] += sum * share;
        }
    }

    static byte[] make() {
        float[] soft = new float[SIDE * SIDE * SIDE], large = round(4, 101), middle = round(8, 131), small = round(16, 171);
        for (int i = 0; i < 4; i++) smooth(soft, 4 << i, 10 + 7 * i, 1f / (1 << i));
        float low = 1, high = 0;
        for (int i = 0; i < soft.length; i++) {
            float cells = large[i] * 0.625f + middle[i] * 0.25f + small[i] * 0.125f;
            float v = soft[i] = ee.vance.antimatter.plain.Old.clamp((ee.vance.antimatter.plain.Old.clamp(soft[i] * 0.85f + 0.5f, 0f, 1f) - cells + 1) / (2 - cells), 0f, 1f);
            low = Math.min(low, v);
            high = Math.max(high, v);
        }
        byte[] out = new byte[BYTES];
        for (int i = 0; i < soft.length; i++) {
            out[i * 4] = (byte) ((soft[i] - low) / (high - low) * 255 + 0.5f);
            out[i * 4 + 1] = (byte) (large[i] * 255 + 0.5f);
            out[i * 4 + 2] = (byte) (middle[i] * 255 + 0.5f);
            out[i * 4 + 3] = (byte) (small[i] * 255 + 0.5f);
        }
        return out;
    }
}
