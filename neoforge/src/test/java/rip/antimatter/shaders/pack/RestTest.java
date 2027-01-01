package rip.antimatter.shaders.pack;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

/** Who keeps the buffers for the next key press, and when the memory goes back. */
class RestTest {
    private static final long MB = 1 << 20, NOW = Long.MIN_VALUE + 5; // nanoTime may run over

    private static boolean[] gives(long may, long... mb) {
        long[] bytes = new long[mb.length], since = new long[mb.length];
        for (int i = 0; i < mb.length; i++) {
            bytes[i] = mb[i] * MB;
            since[i] = NOW - 1_000_000_000L * (i + 1);
        }
        return Rest.gives(bytes, since, NOW, may * MB);
    }

    @Test
    void whatFitsStays() {
        assertArrayEquals(new boolean[]{false, false, false}, gives(512, 200, 200, 100));
        assertArrayEquals(new boolean[]{}, gives(512));
    }

    @Test
    void theOldestGoesFirst() {
        assertArrayEquals(new boolean[]{false, false, true}, gives(512, 300, 200, 100));
        assertArrayEquals(new boolean[]{false, true, false}, gives(512, 300, 400, 100)); // a small one behind a large one still fits
    }

    @Test
    void littleMemoryTakesAll() {
        assertArrayEquals(new boolean[]{true, true, false}, gives(0, 20, 1, 0)); // the last has given it back already
    }

    @Test
    void nobodyComesBack() {
        assertArrayEquals(new boolean[]{false, true}, Rest.gives(new long[]{MB, MB}, new long[]{NOW - Rest.LONG, NOW - Rest.LONG - 1}, NOW, 100 * MB));
    }

    @Test
    void aPartOfTheCard() {
        assertEquals(512 * MB, Rest.may(8L << 20)); // 8 GB
        assertEquals(768 * MB, Rest.may(24L << 20));
        assertEquals(64 * MB, Rest.may(512 << 10));
        assertEquals(128 * MB, Rest.may(-1));
    }
}
