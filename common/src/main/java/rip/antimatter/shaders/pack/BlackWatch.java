package rip.antimatter.shaders.pack;

import java.nio.ByteBuffer;

/**
 * Notices a picture that turns black again and again. Some packs keep something in their own last frame that Fast Rendering takes from them, and then every second
 * picture is black. A few points of the finished pictures are enough to see that; what is only dark, or black for a while, does not count.
 * <p>Where asking the graphics card costs the processor time (OpenGL), not every picture is asked for: {@link #LOOK} in a row are one look, there are a few of
 * them in the first seconds and one every five seconds later. Within a look everything counts as if every picture were seen.
 */
public final class BlackWatch {
    /** Points across and down. */
    public static final int WIDE = 8, HIGH = 4;
    private static final int LATELY = 40, TURNS = 6;
    private static final int UNKNOWN = 0, BLACK = 1, BRIGHT = 2;
    private int last = UNKNOWN;
    /** One bit for each of the last pictures, set where it turned from black to bright or back. */
    private long turns;

    /** Pictures in a row in one look: all that counts as lately, and some more. */
    public static final int LOOK = LATELY + 8;
    private static final int FIRST = 5;
    private static final long SOON = 1_000_000_000L, LATER = 5_000_000_000L;
    private int looks;
    private long again;

    /** Whether the next look may begin. {@code now}: System.nanoTime(). */
    public boolean due(long now) {
        return looks == 0 || now - again >= 0;
    }

    /** A look is complete. {@code points}: its pictures one after the other, red, green, blue and one more byte for each point. True: they turn black again and again. */
    public boolean look(ByteBuffer points, long now) {
        last = UNKNOWN;
        turns = 0;
        float[] brightest = new float[WIDE * HIGH];
        boolean said = false, turned = false;
        for (int n = 0; n < LOOK && !said; n++) {
            for (int k = 0; k < brightest.length; k++) {
                int at = (n * brightest.length + k) * 4;
                brightest[k] = Math.max(points.get(at) & 255, Math.max(points.get(at + 1) & 255, points.get(at + 2) & 255)) / 255f;
            }
            said = next(brightest);
            turned |= turns != 0;
        }
        looks++;
        // it did turn, but not often enough to say so: the next look follows at once
        again = now + (turned ? 0 : looks < FIRST ? SOON : LATER);
        return said;
    }

    /**
     * The next picture. {@code brightest}: the largest of red, green and blue at each point, 0 to 1. True once, when it has turned too often.
     * A picture between black and bright, as at night, is taken for the same as the one before.
     */
    public boolean next(float[] brightest) {
        int black = 0, bright = 0;
        for (float b : brightest) {
            if (!(b > 0.5f / 255)) black++; // also what is no number
            else if (b > 8f / 255) bright++;
        }
        int now = black * 2 > brightest.length ? BLACK : bright * 2 > brightest.length ? BRIGHT : last;
        turns = turns << 1 & (1L << LATELY) - 1;
        if (last != UNKNOWN && now != last) turns |= 1;
        last = now;
        if (Long.bitCount(turns) < TURNS) return false;
        turns = 0;
        last = UNKNOWN;
        return true;
    }
}
