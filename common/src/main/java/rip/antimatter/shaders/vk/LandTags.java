package rip.antimatter.shaders.vk;

import com.mojang.renderpearl.api.buffers.GpuBuffer;
import java.util.Arrays;
import java.util.BitSet;
import java.util.IdentityHashMap;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VK12;

/** The two extra words of each face, separate from Minecraft's four 28-byte corners.
 * The same allocation may start at any whole vertex. Index both arrays from
 * the first corner of the face, never by rounding an arbitrary corner down. */
public final class LandTags {
    public interface Layers {
        long[] antimatterShaders$tags(ChunkSectionLayer layer);
    }

    private static final int SHIFT = 9;
    private static final IdentityHashMap<GpuBuffer, LandTags> ALL = new IdentityHashMap<>();
    private static volatile long collected = Long.MIN_VALUE;

    private final long[] faces;
    private final BitSet[] pending = {new BitSet(), new BitSet(), new BitSet()};
    private final Gpu.Buffer[] buffers = new Gpu.Buffer[3];
    private LandTags retired;
    private int index;
    private long last = Long.MIN_VALUE;

    private LandTags(GpuBuffer vertices) {
        faces = new long[Math.max(1, Math.toIntExact(vertices.size() / 112))];
    }

    public static synchronized void install(GpuBuffer vertices, long offset, long[] tags) {
        if (offset < 0 || offset % 28 != 0 || offset > vertices.size()
                || tags.length == 0 || tags.length > (vertices.size() - offset) / 112) return;
        LandTags set = ALL.computeIfAbsent(vertices, LandTags::new);
        int first = Math.toIntExact(offset / 112), end = first + tags.length;
        if (Arrays.equals(set.faces, first, end, tags, 0, tags.length)) return;
        System.arraycopy(tags, 0, set.faces, first, tags.length);
        for (BitSet dirty : set.pending) dirty.set(first >> SHIFT, ((end - 1) >> SHIFT) + 1);
    }

    /** Render thread. Use the same three submissions as the pack's other host buffers.
     * Each slot receives just the pages changed since its previous submission. */
    static long buffer(GpuBuffer vertices) {
        long now = Gpu.submit();
        if (now != collected) {
            collected = now;
            releaseClosed();
        }
        synchronized (LandTags.class) {
            return upload(ALL.computeIfAbsent(vertices, LandTags::new), now);
        }
    }

    public static void releaseClosed() {
        LandTags retired = null;
        synchronized (LandTags.class) {
            for (var it = ALL.entrySet().iterator(); it.hasNext();) {
                var entry = it.next();
                if (entry.getKey().isClosed()) {
                    LandTags old = entry.getValue();
                    old.retired = retired;
                    retired = old;
                    it.remove();
                }
            }
        }
        // Releasing a buffer can wait for the drawing thread, which can need this lock.
        for (; retired != null; retired = retired.retired) retired.free();
    }

    private static long upload(LandTags t, long now) {
        if (now == t.last) return t.buffers[t.index].handle;
        int i = t.index = (t.index + 1) % t.buffers.length;
        BitSet dirty = t.pending[i];
        Gpu.Buffer b = t.buffers[i];
        if (b == null) {
            b = t.buffers[i] = new Gpu.Buffer(8L * t.faces.length, VK12.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT, true, false);
            dirty.set(0, ((t.faces.length - 1) >> SHIFT) + 1);
        }
        for (int from = dirty.nextSetBit(0); from >= 0;) {
            int end = dirty.nextClearBit(from);
            int first = from << SHIFT, n = Math.min(t.faces.length, end << SHIFT) - first;
            MemoryUtil.memLongBuffer(b.address + first * 8L, n).put(t.faces, first, n);
            from = dirty.nextSetBit(end);
        }
        dirty.clear();
        t.last = now;
        return b.handle;
    }

    private void free() {
        for (Gpu.Buffer b : buffers) if (b != null) b.close();
    }

    static void clear() {
        LandTags[] old;
        synchronized (LandTags.class) {
            old = ALL.values().toArray(LandTags[]::new);
            ALL.clear();
            collected = Long.MIN_VALUE;
        }
        for (LandTags tags : old) tags.free();
    }
}
