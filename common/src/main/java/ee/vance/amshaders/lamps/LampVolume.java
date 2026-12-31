package ee.vance.amshaders.lamps;

import java.util.Arrays;

/**
 * The colours of placed lamps around the camera. The game's light says how bright a place is, but not whose light it is; this adds the hue. The light of each group of
 * lamps is spread from block to block the way the game does it, so a wall keeps it out, and every cell of two blocks gets the mean colour of what reaches it,
 * light that is two steps brighter counting twice as much. What stands in a cell is the share of coloured light and its colour; the rest is the plain
 * warm light of a torch, which nothing is kept for.
 *
 * A cell's place in the picture is its place in the world, wrapped around: moving on changes only what comes into reach, and nothing in view jumps.
 * No game in here, and no thread of its own.
 */
public final class LampVolume {
    /** Blocks a side. */
    public static final int WIDTH = 128, HEIGHT = 64;
    /** Cells a side. */
    public static final int ACROSS = WIDTH / 2, UP = HEIGHT / 2;
    public static final int BYTES = ACROSS * UP * ACROSS * 4;
    /** How a block is told in one number: what it takes from the light that enters it, the light it gives, and its lamp's group (0: warm). */
    private static final int TAKES = 15, GIVES = 4, GROUP = 8;

    /** Where the blocks come from: the 4096 of a section (y, then z, then x), or null where there is only air. */
    public interface Blocks {
        short[] section(int x, int y, int z);
    }

    public static short block(int takes, int gives, int group) {
        return (short) (ee.vance.antimatter.plain.Old.clamp(takes, 0, 15) | ee.vance.antimatter.plain.Old.clamp(gives, 0, 15) << GIVES | group << GROUP);
    }

    public static boolean coloured(short block) {
        return block >> GROUP != 0 && (block >> GIVES & 15) != 0;
    }

    private static final int SX = WIDTH / 16 + 1, SY = HEIGHT / 16 + 1;
    private static final float[] COUNTS = new float[16];

    static {
        for (int l = 1; l < 16; l++) COUNTS[l] = (float) Math.pow(2, l / 2.0);
    }

    private final float[][] colours;
    private final short[] blocks = new short[WIDTH * HEIGHT * WIDTH];
    private final byte[] level = new byte[blocks.length];
    private final float[] red = new float[ACROSS * UP * ACROSS], green = new float[red.length], blue = new float[red.length], own = new float[red.length], all = new float[red.length];
    private final int[][] waiting = new int[16][1024];
    private final int[] count = new int[16];
    private int[] seen = new int[1 << 14];
    private int seenCount;
    /** The first block of the region. */
    private int x0, y0, z0;

    /** @param colours red, green and blue by group; 0 stands for the warm light and is not read */
    public LampVolume(float[][] colours) {
        this.colours = colours;
    }

    private static int at(int x, int y, int z) {
        return (y * WIDTH + z) * WIDTH + x;
    }

    /**
     * Everything within reach of this block. {@code out}: {@link #BYTES} bytes, red, green, blue and share, x first, then y, then z.
     *
     * @return whether there is any coloured light; {@code out} is untouched if not
     */
    public boolean fill(Blocks from, int cx, int cy, int cz, byte[] out) {
        x0 = Math.floorDiv(cx, 2) * 2 - WIDTH / 2;
        y0 = Math.floorDiv(cy, 2) * 2 - HEIGHT / 2;
        z0 = Math.floorDiv(cz, 2) * 2 - WIDTH / 2;
        int sx = x0 >> 4, sy = y0 >> 4, sz = z0 >> 4;
        short[][] sections = new short[SX * SY * SX][];
        boolean[] near = new boolean[sections.length];
        boolean any = false;
        for (int y = 0; y < SY; y++) for (int z = 0; z < SX; z++) for (int x = 0; x < SX; x++) {
            short[] s = sections[(y * SX + z) * SX + x] = from.section(sx + x, sy + y, sz + z);
            if (s == null || !hasColour(s)) continue;
            any = true;
            // light goes 14 blocks at most: only here can anything become coloured
            for (int b = Math.max(0, y - 1); b <= Math.min(SY - 1, y + 1); b++) for (int c = Math.max(0, z - 1); c <= Math.min(SX - 1, z + 1); c++)
                for (int a = Math.max(0, x - 1); a <= Math.min(SX - 1, x + 1); a++) near[(b * SX + c) * SX + a] = true;
        }
        if (!any) return false;
        int groups = gather(sections, near, sx, sy, sz);
        Arrays.fill(red, 0);
        Arrays.fill(green, 0);
        Arrays.fill(blue, 0);
        Arrays.fill(own, 0);
        Arrays.fill(all, 0);
        for (int g = 0; g < colours.length; g++) if ((groups & 1 << g) != 0) spread(g);
        write(out);
        return true;
    }

    private static boolean hasColour(short[] s) {
        // the last number of a section tells it, if whoever made it has put it there
        if (s.length > 4096) return s[4096] != 0;
        for (short b : s) if (coloured(b)) return true;
        return false;
    }

    /** The blocks of the region in one piece; what is too far from any coloured lamp is a wall. Returns the groups that are there. */
    private int gather(short[][] sections, boolean[] near, int sx, int sy, int sz) {
        int groups = 0;
        for (int y = 0; y < HEIGHT; y++) for (int z = 0; z < WIDTH; z++) {
            int wy = y0 + y, wz = z0 + z, row = ((wy >> 4) - sy) * SX + (wz >> 4) - sz, inner = ((wy & 15) << 4 | wz & 15) << 4;
            for (int x = 0; x < WIDTH; ) {
                int wx = x0 + x, n = Math.min(16 - (wx & 15), WIDTH - x), i = row * SX + (wx >> 4) - sx, to = at(x, y, z);
                short[] s = sections[i];
                if (!near[i]) Arrays.fill(blocks, to, to + n, (short) TAKES);
                else if (s == null) Arrays.fill(blocks, to, to + n, (short) 0);
                else {
                    System.arraycopy(s, inner + (wx & 15), blocks, to, n);
                    for (int k = to; k < to + n; k++) {
                        int b = blocks[k];
                        if ((b >> GIVES & 15) == 0) continue;
                        groups |= 1 << (b >> GROUP);
                        push(b >> GIVES & 15, k);
                    }
                }
                x += n;
            }
        }
        // all lamps in one row: each group takes out its own
        int n = 0;
        for (int l = 1; l < 16; l++) n += count[l];
        lamps = new int[n];
        n = 0;
        for (int l = 1; l < 16; l++) {
            System.arraycopy(waiting[l], 0, lamps, n, count[l]);
            n += count[l];
            count[l] = 0;
        }
        return groups;
    }

    private int[] lamps = {};

    private void push(int l, int k) {
        int[] w = waiting[l];
        if (count[l] == w.length) w = waiting[l] = Arrays.copyOf(w, w.length * 2);
        w[count[l]++] = k;
    }

    private void lit(int k, int l) {
        if (level[k] == 0) {
            if (seenCount == seen.length) seen = Arrays.copyOf(seen, seen.length * 2);
            seen[seenCount++] = k;
        }
        level[k] = (byte) l;
        push(l, k);
    }

    /** The light of one group, the brightest first, so that every block is done once at its final level. */
    private void spread(int group) {
        seenCount = 0;
        for (int k : lamps) if (blocks[k] >> GROUP == group) lit(k, blocks[k] >> GIVES & 15);
        for (int l = 15; l > 1; l--) {
            for (int i = 0; i < count[l]; i++) { // it never grows while it is read: a step takes one at least
                int k = waiting[l][i];
                if (level[k] != l) continue;
                int x = k % WIDTH, z = k / WIDTH % WIDTH, y = k / (WIDTH * WIDTH);
                if (x > 0) step(k - 1, l);
                if (x < WIDTH - 1) step(k + 1, l);
                if (z > 0) step(k - WIDTH, l);
                if (z < WIDTH - 1) step(k + WIDTH, l);
                if (y > 0) step(k - WIDTH * WIDTH, l);
                if (y < HEIGHT - 1) step(k + WIDTH * WIDTH, l);
            }
            count[l] = 0;
        }
        count[1] = 0;
        float[] c = colours[group];
        for (int i = 0; i < seenCount; i++) {
            int k = seen[i], cell = ((k / (WIDTH * WIDTH) >> 1) * ACROSS + (k / WIDTH % WIDTH >> 1)) * ACROSS + (k % WIDTH >> 1);
            float w = COUNTS[level[k]];
            level[k] = 0;
            all[cell] += w;
            if (group == 0) continue;
            own[cell] += w;
            red[cell] += w * c[0];
            green[cell] += w * c[1];
            blue[cell] += w * c[2];
        }
    }

    private void step(int k, int l) {
        int n = l - Math.max(1, blocks[k] & TAKES);
        if (n > level[k]) lit(k, n);
    }

    /** Cells inside of walls take the colour of those beside them: what is drawn lies on a wall, and between two cells their values are mixed. */
    private void write(byte[] out) {
        int cx = x0 >> 1, cy = y0 >> 1, cz = z0 >> 1;
        for (int y = 0; y < UP; y++) for (int z = 0; z < ACROSS; z++) for (int x = 0; x < ACROSS; x++) {
            int i = (y * ACROSS + z) * ACROSS + x;
            float r = red[i], g = green[i], b = blue[i], o = own[i], a = all[i];
            if (a == 0) {
                for (int dy = Math.max(0, y - 1); dy <= Math.min(UP - 1, y + 1); dy++) for (int dz = Math.max(0, z - 1); dz <= Math.min(ACROSS - 1, z + 1); dz++) {
                    for (int dx = Math.max(0, x - 1), k = (dy * ACROSS + dz) * ACROSS + dx; dx <= Math.min(ACROSS - 1, x + 1); dx++, k++) {
                        if (all[k] == 0) continue;
                        r += red[k];
                        g += green[k];
                        b += blue[k];
                        o += own[k];
                        a += all[k];
                    }
                }
            }
            int to = (((cz + z & ACROSS - 1) * UP + (cy + y & UP - 1)) * ACROSS + (cx + x & ACROSS - 1)) * 4;
            float s = a == 0 ? 0 : 255 / a;
            out[to] = (byte) (r * s + .5f);
            out[to + 1] = (byte) (g * s + .5f);
            out[to + 2] = (byte) (b * s + .5f);
            out[to + 3] = (byte) (o * s + .5f);
        }
    }
}
