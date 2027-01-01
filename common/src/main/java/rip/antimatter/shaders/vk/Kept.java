package rip.antimatter.shaders.vk;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Descriptor sets of draws that stay from frame to frame: a frame draws with the same textures and buffers as the one
 * before, so nearly nothing has to be written. A set names images and buffers by number, and a number may come back for
 * another thing once its owner is destroyed; so whoever destroys one says so ({@link #gone}), and if a set named it, all
 * sets are written anew.
 */
final class Kept {
    private static final Set<Long> NAMED = ConcurrentHashMap.newKeySet();
    private static final AtomicInteger GONE = new AtomicInteger();
    private static final int MOST = 6000;
    private final Map<Object, Long> sets = new HashMap<>();
    private Sets pools = new Sets();
    private int seen;

    /** This number is free from now on (mixin/vk/DestroyedMixin and our own images and buffers). Any thread. */
    static void gone(long handle) {
        if (NAMED.contains(handle)) GONE.incrementAndGet();
    }

    /** 0: there is none. */
    long find(Object key) {
        if (seen != GONE.get() || sets.size() >= MOST) drop();
        Long s = sets.get(key);
        return s == null ? 0 : s;
    }

    /** A new set for this key, still to be written, that will name these. */
    long make(Object key, long layout, long... names) {
        if (NAMED.size() > MOST * 4) { // what is long gone is in there too
            NAMED.clear();
            GONE.incrementAndGet();
            drop();
        }
        for (long n : names) if (n != 0) NAMED.add(n);
        long s = pools.allocate(layout);
        sets.put(key, s);
        return s;
    }

    private void drop() {
        seen = GONE.get();
        if (sets.isEmpty()) return;
        sets.clear();
        pools.close(); // once the card is done with them
        pools = new Sets();
    }

    void close() {
        sets.clear();
        pools.close();
    }
}
