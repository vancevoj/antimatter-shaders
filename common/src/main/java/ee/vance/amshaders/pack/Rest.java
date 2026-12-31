package ee.vance.amshaders.pack;

/** Packs that rest keep their buffers for a quick return. Which of them give them back is decided here; the programs always stay. */
public final class Rest {
    /** Nobody has come back to it for so long (ns). */
    static final long LONG = 600_000_000_000L;

    private Rest() {
    }

    /**
     * True for each that gives its buffers back. The one that was put away last comes first and is the last to go.
     *
     * @param bytes graphics memory each takes, 0: it has none any more
     * @param since System.nanoTime() when each was put away
     * @param may   so much all of them may take together
     */
    public static boolean[] gives(long[] bytes, long[] since, long now, long may) {
        boolean[] out = new boolean[bytes.length];
        for (int i = 0; i < bytes.length; i++) {
            if (bytes[i] <= 0) continue;
            out[i] = bytes[i] > may || now - since[i] > LONG;
            if (!out[i]) may -= bytes[i];
        }
        return out;
    }

    /** What rests may take: a sixteenth of the card's memory, within limits. {@code kb}: 0 or less when it is not known. */
    public static long may(long kb) {
        return kb <= 0 ? 128L << 20 : ee.vance.antimatter.plain.Old.clamp(kb * 1024 / 16, 64L << 20, 768L << 20);
    }
}
