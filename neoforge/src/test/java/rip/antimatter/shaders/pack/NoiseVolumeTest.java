package rip.antimatter.shaders.pack;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class NoiseVolumeTest {
    private static int at(byte[] v, int x, int y, int z, int channel) {
        int n = NoiseVolume.SIDE - 1;
        return v[(((z & n) * NoiseVolume.SIDE + (y & n)) * NoiseVolume.SIDE + (x & n)) * 4 + channel] & 255;
    }

    /** Every channel fills its range, is smooth, and goes on across the rim as if there were none. */
    @Test
    void fillsItsRangeAndHasNoSeam() throws Exception {
        byte[] v = NoiseVolume.start().get();
        assertEquals(NoiseVolume.BYTES, v.length);
        String out = System.getProperty("noise.out");
        if (out != null) Files.write(Path.of(out), v);
        int n = NoiseVolume.SIDE;
        for (int c = 0; c < 4; c++) {
            int low = 255, high = 0;
            long sum = 0, inside = 0, rim = 0;
            for (int z = 0; z < n; z++) for (int y = 0; y < n; y++) for (int x = 0; x < n; x++) {
                int a = at(v, x, y, z, c);
                low = Math.min(low, a);
                high = Math.max(high, a);
                sum += a;
                int step = Math.abs(a - at(v, x + 1, y, z, c)) + Math.abs(a - at(v, y, x + 1, z, c) + at(v, y, x, z, c) - a) + Math.abs(at(v, y, z, x, c) - at(v, y, z, x + 1, c));
                if (x == n - 1) rim += step;
                else inside += step;
            }
            assertTrue(low < 12 && high > 243, "channel " + c + ": " + low + " to " + high);
            long mean = sum / (n * n * n);
            assertTrue(mean > 95 && mean < 175, "channel " + c + " mean " + mean);
            double r = rim / (double) (n * n), i = inside / (double) (n * n * (n - 1));
            assertTrue(r < i * 1.12 && r > i * 0.88, "channel " + c + ": " + r + " at the rim, " + i + " inside");
        }
    }

    @Test
    void isMadeOnce() throws Exception {
        assertSame(NoiseVolume.start().get(), NoiseVolume.start().get());
        assertArrayEquals(NoiseVolume.make(), NoiseVolume.start().get());
    }
}
