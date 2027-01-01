package rip.antimatter.shaders.pack;

import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What counts as a picture that turns black again and again, and what does not. */
class BlackWatchTest {
    private static float[] all(double v) {
        float[] f = new float[BlackWatch.WIDE * BlackWatch.HIGH];
        Arrays.fill(f, (float) v);
        return f;
    }

    /** After how many pictures it says so, or -1. */
    private static int said(int pictures, java.util.function.IntToDoubleFunction brightness) {
        BlackWatch w = new BlackWatch();
        for (int i = 0; i < pictures; i++) if (w.next(all(brightness.applyAsDouble(i)))) return i + 1;
        return -1;
    }

    @Test
    void everySecondPictureBlack() {
        assertEquals(7, said(60, i -> i % 2 == 0 ? 0.4 : 0));
        assertTrue(said(60, i -> i % 7 < 2 ? 0.1 : 0) > 0); // mostly black, as under water with photon
        assertEquals(7, said(60, i -> i % 2 == 0 ? 0.4 : Float.NaN));
    }

    @Test
    void whatIsNoFault() {
        assertEquals(-1, said(400, i -> 0));
        assertEquals(-1, said(400, i -> 0.5));
        assertEquals(-1, said(400, i -> i % 50 == 0 ? 0.9 : 0)); // lightning over a black night
        assertEquals(-1, said(400, i -> i % 2 == 0 ? 0.001 : 0.02)); // noise in the dark
        assertEquals(-1, said(400, i -> i < 100 || i > 200 ? 0.5 : 0)); // a black screen for a while
        assertEquals(-1, said(400, i -> i % 2 == 0 ? 0.5 : 0.1)); // brighter and darker, never black
    }

    @Test
    void aBlackSpotIsNotABlackPicture() {
        BlackWatch w = new BlackWatch();
        for (int i = 0; i < 200; i++) {
            float[] f = all(0.4);
            if (i % 2 == 0) for (int k = 0; k < f.length / 2; k++) f[k] = 0;
            assertFalse(w.next(f));
        }
    }

    @Test
    void itSaysSoOnceAndStartsAnew() {
        BlackWatch w = new BlackWatch();
        int times = 0;
        for (int i = 0; i < 14; i++) if (w.next(all(i % 2 == 0 ? 0.4 : 0))) times++;
        assertEquals(2, times);
    }

    /** A game at {@code fps} pictures a second that looks as render/BlackProbe does. Returns the seconds until it says so, or -1, and how many pictures it asked for. */
    private static double[] played(double fps, double seconds, java.util.function.IntToDoubleFunction brightness) {
        BlackWatch w = new BlackWatch();
        ByteBuffer b = ByteBuffer.allocate(BlackWatch.LOOK * BlackWatch.WIDE * BlackWatch.HIGH * 4);
        long start = Long.MAX_VALUE - 7_000_000_000L; // nanoTime may run over
        int taken = 0, asked = 0;
        for (int i = 0; i < fps * seconds; i++) {
            long now = start + (long) (i / fps * 1e9);
            if (taken == 0 && !w.due(now)) continue;
            byte v = (byte) Math.round(brightness.applyAsDouble(i) * 255);
            for (int k = 0; k < BlackWatch.WIDE * BlackWatch.HIGH; k++) b.put(v).put((byte) 0).put(v).put((byte) 255);
            asked++;
            if (++taken < BlackWatch.LOOK) continue;
            taken = 0;
            b.clear();
            i += 7; // the answer comes some pictures later
            if (w.look(b, start + (long) (i / fps * 1e9))) return new double[]{i / fps, asked};
        }
        return new double[]{-1, asked};
    }

    @Test
    void aFaultFromTheStartIsFoundInTheFirstLook() {
        for (double fps : new double[]{30, 60, 200, 1000}) {
            assertEquals(54 / fps, played(fps, 60, i -> i % 2 == 0 ? 0.4 : 0)[0], 1e-6);
            assertEquals(54 / fps, played(fps, 60, i -> i % 7 < 2 ? 0.1 : 0)[0], 1e-6); // mostly black, as under water with photon
        }
    }

    @Test
    void aFaultThatComesLaterIsFoundInTheNextLook() {
        for (double fps : new double[]{30, 60, 200, 1000}) for (double from : new double[]{0.5, 3, 61.3, 600.7}) {
            double said = played(fps, 700, i -> i >= from * fps && i % 2 == 0 ? 0 : 0.4)[0];
            assertTrue(said > from && said < from + 5 + 2 * 56 / fps, fps + " from " + from + ": " + said);
        }
    }

    @Test
    void whatIsNoFaultIsNoneInLooksEither() {
        for (double fps : new double[]{30, 60, 200, 1000}) {
            assertEquals(-1, played(fps, 60, i -> 0)[0]);
            assertEquals(-1, played(fps, 60, i -> 0.5)[0]);
            assertEquals(-1, played(fps, 60, i -> i % 50 == 0 ? 0.9 : 0)[0]); // lightning over a black night
            assertEquals(-1, played(fps, 60, i -> i > 100 && i < 200 ? 0 : 0.5)[0]); // a black screen for a while
        }
    }

    @Test
    void whenAllIsWellItLooksSeldom() {
        double asked = played(200, 60, i -> 0.5)[1];
        assertTrue(asked <= 16 * BlackWatch.LOOK, "" + asked); // of 12000 pictures, with one question for each look
    }
}
