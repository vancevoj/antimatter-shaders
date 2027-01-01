package rip.antimatter.shaders.lamps;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

/** The hue of placed lamps: one lamp alone, two that meet, a wall between them, and the same after the camera has moved. */
class LampVolumeTest {
    private static final float[] SOUL = {0.07f, 0.79f, 1}, RED = {1, 0.05f, 0.03f};
    private static final int WARM = 0, SOULS = 1, REDS = 2;

    /** A world of air with some blocks in it. */
    private static final class World implements LampVolume.Blocks {
        final Map<Long, short[]> sections = new HashMap<>();

        void set(int x, int y, int z, short block) {
            sections.computeIfAbsent(key(x >> 4, y >> 4, z >> 4), k -> new short[4096])[((y & 15) << 4 | z & 15) << 4 | x & 15] = block;
        }

        void wall(int x, int y1, int y2, int z1, int z2) {
            for (int y = y1; y <= y2; y++) for (int z = z1; z <= z2; z++) set(x, y, z, LampVolume.block(15, 0, 0));
        }

        static long key(int x, int y, int z) {
            return (long) (x + 5000) << 40 | (long) (y + 5000) << 20 | z + 5000;
        }

        @Override
        public short[] section(int x, int y, int z) {
            return sections.get(key(x, y, z));
        }
    }

    private final byte[] out = new byte[LampVolume.BYTES];

    /** Red, green, blue and share of the cell this block lies in. */
    private float[] cell(int x, int y, int z) {
        int i = ((Math.floorMod(z >> 1, 64) * 32 + Math.floorMod(y >> 1, 32)) * 64 + Math.floorMod(x >> 1, 64)) * 4;
        return new float[]{(out[i] & 255) / 255f, (out[i + 1] & 255) / 255f, (out[i + 2] & 255) / 255f, (out[i + 3] & 255) / 255f};
    }

    private static LampVolume volume() {
        return new LampVolume(new float[][]{null, SOUL, RED});
    }

    private boolean fill(World w, int x, int y, int z) {
        return volume().fill(w, x, y, z, out);
    }

    @Test
    void withoutColouredLampsThereIsNothingToDo() {
        World w = new World();
        assertFalse(fill(w, 0, 64, 0));
        w.set(3, 64, 3, LampVolume.block(0, 14, WARM));
        w.set(4, 64, 3, LampVolume.block(15, 0, 0));
        assertFalse(fill(w, 0, 64, 0));
    }

    @Test
    void aLampAloneColoursAllItLightsAndNothingElse() {
        World w = new World();
        w.set(0, 64, 0, LampVolume.block(0, 10, SOULS));
        assertTrue(fill(w, 0, 64, 0));
        for (int d : new int[]{0, 2, 4, 8}) assertArrayEquals(new float[]{SOUL[0], SOUL[1], SOUL[2], 1}, cell(d, 64, 0), 0.005f, d + " blocks away");
        assertArrayEquals(new float[4], cell(14, 64, 0));
    }

    @Test
    void besideAPlainTorchTheColourFadesSoftly() {
        World w = new World();
        w.set(-8, 64, 0, LampVolume.block(0, 14, SOULS));
        w.set(8, 64, 0, LampVolume.block(0, 14, WARM));
        assertTrue(fill(w, 0, 64, 0));
        float before = 1.01f;
        for (int x = -8; x <= 8; x += 2) {
            float share = cell(x, 64, 0)[3];
            assertTrue(share <= before, "at " + x);
            assertTrue(before - share < 0.45f, "a hard edge at " + x);
            before = share;
        }
        assertTrue(cell(-8, 64, 0)[3] > 0.95f && cell(8, 64, 0)[3] < 0.05f);
    }

    @Test
    void aWallKeepsTheOtherRoomsColourOut() {
        World w = new World();
        w.set(-4, 64, 0, LampVolume.block(0, 10, SOULS));
        w.set(5, 64, 0, LampVolume.block(0, 10, REDS));
        w.wall(0, 40, 90, -40, 40);
        assertTrue(fill(w, 0, 64, 0));
        assertArrayEquals(new float[]{SOUL[0], SOUL[1], SOUL[2], 1}, cell(-2, 64, 0), 0.005f);
        assertArrayEquals(new float[]{RED[0], RED[1], RED[2], 1}, cell(2, 64, 0), 0.005f);
    }

    @Test
    void theBlocksOfAWallShowTheLightBesideThem() {
        World w = new World();
        w.set(0, 64, 0, LampVolume.block(0, 10, SOULS));
        for (int x = 4; x < 12; x++) w.wall(x, 40, 90, -40, 40);
        assertTrue(fill(w, 0, 64, 0));
        assertArrayEquals(new float[]{SOUL[0], SOUL[1], SOUL[2], 1}, cell(4, 64, 0), 0.005f);
        assertArrayEquals(new float[4], cell(8, 64, 0));
    }

    /** A cell that both can see has the same bytes, wherever the camera stands: nothing jumps when the volume moves on. */
    @Test
    void movingOnChangesNothingInView() {
        World w = new World();
        Random r = new Random(7);
        for (int i = 0; i < 60; i++) w.set(r.nextInt(120) - 60, 50 + r.nextInt(30), r.nextInt(120) - 60, LampVolume.block(0, 6 + r.nextInt(9), r.nextInt(3)));
        for (int i = 0; i < 4000; i++) w.set(r.nextInt(120) - 60, 50 + r.nextInt(30), r.nextInt(120) - 60, LampVolume.block(15, 0, 0));
        assertTrue(fill(w, 0, 64, 0));
        byte[] first = out.clone();
        assertTrue(fill(w, 9, 70, -7));
        int looked = 0;
        for (int x = -38; x < 38; x += 2) for (int y = 56; y < 76; y += 2) for (int z = -38; z < 38; z += 2) {
            int i = ((Math.floorMod(z >> 1, 64) * 32 + Math.floorMod(y >> 1, 32)) * 64 + Math.floorMod(x >> 1, 64)) * 4;
            for (int k = 0; k < 4; k++) assertEquals(first[i + k], out[i + k], x + " " + y + " " + z);
            if (out[i + 3] != 0) looked++;
        }
        assertTrue(looked > 500);
    }

    /** What it costs in the worst case: a cave full of lava with a soul torch here and there. On the helper's thread, never in a picture. */
    @Test
    void aLakeOfLavaIsDoneInTime() {
        World w = new World();
        for (int x = -60; x < 60; x++) for (int z = -60; z < 60; z++) {
            w.set(x, 60, z, LampVolume.block(1, 15, REDS));
            if (x % 12 == 0 && z % 12 == 0) w.set(x, 66, z, LampVolume.block(0, 10, SOULS));
        }
        LampVolume v = volume();
        long best = Long.MAX_VALUE;
        for (int i = 0; i < 12; i++) {
            long t = System.nanoTime();
            assertTrue(v.fill(w, 0, 64, 0, out));
            best = Math.min(best, System.nanoTime() - t);
        }
        System.out.println("lava lake: " + best / 1_000_000 + " ms");
        assertTrue(best < 400_000_000L, best / 1_000_000 + " ms");
        assertTrue(cell(0, 60, 0)[0] > 0.9f);
        assertTrue(cell(0, 66, 0)[2] > 0.4f, "the torch is seen beside the lava");
    }
}
