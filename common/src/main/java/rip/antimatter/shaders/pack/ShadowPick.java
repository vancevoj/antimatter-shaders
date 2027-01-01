package rip.antimatter.shaders.pack;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Who casts a shadow where not everything may ({@link PackInfo.Shadow#most}): what looks largest from the eye, up to a number, within a reach.
 * What cast a moment ago goes on a little farther and a little smaller, so that a shadow does not come and go at the limit. Chosen some twenty times a
 * second on the render thread; {@link #has} may be asked from any thread.
 */
public final class ShadowPick<T> {
    private static final long EVERY = 45_000_000L;

    private final int most;
    private final double reach;
    private final float least;
    private final List<T> offered = new ArrayList<>();
    private long[] keys = new long[64];
    private float[] sizes = new float[64];
    private volatile LongOpenHashSet chosen = new LongOpenHashSet(0);
    private List<T> things = List.of();
    private long next;
    private boolean asked;

    /** {@code reach}: in blocks. {@code least}: the smallest a thing may look, its size over its distance. */
    public ShadowPick(int most, double reach, float least) {
        this.most = most;
        this.reach = reach;
        this.least = least;
    }

    /** Whether it is time to choose again; then everything there is has to be offered, and {@link #end} called. */
    public boolean begin(long now) {
        if (asked && now - next < 0) return false;
        asked = true;
        next = now + EVERY;
        offered.clear();
        return true;
    }

    /** {@code always}: it casts however far or small it is (the player). */
    public void offer(T thing, long key, double distanceSquared, double size, boolean always) {
        double far = Math.sqrt(distanceSquared);
        boolean was = chosen.contains(key);
        float looks = always ? Float.POSITIVE_INFINITY : (float) (size / Math.max(1, far) * (was ? 1.25 : 1));
        if (!always && (!(far <= reach * (was ? 1.06 : 1)) || looks < least)) return;
        int n = offered.size();
        if (n == keys.length) {
            keys = Arrays.copyOf(keys, n * 2);
            sizes = Arrays.copyOf(sizes, n * 2);
        }
        offered.add(thing);
        keys[n] = key;
        sizes[n] = looks;
    }

    public void end() {
        int n = offered.size();
        float limit = 0;
        if (n > most) {
            float[] sorted = Arrays.copyOf(sizes, n);
            Arrays.sort(sorted);
            limit = sorted[n - most];
        }
        LongOpenHashSet now = new LongOpenHashSet(Math.min(n, most));
        List<T> list = new ArrayList<>(Math.min(n, most));
        // those above the limit first: some may look exactly as large as it
        for (int round = 0; round < 2; round++) for (int i = 0; i < n && list.size() < most; i++) {
            if (round == 0 ? sizes[i] <= limit : sizes[i] != limit) continue;
            if (now.add(keys[i])) list.add(offered.get(i));
        }
        offered.clear();
        chosen = now;
        things = list;
    }

    public boolean has(long key) {
        return chosen.contains(key);
    }

    /** The chosen ones. Render thread. */
    public List<T> things() {
        return things;
    }
}
