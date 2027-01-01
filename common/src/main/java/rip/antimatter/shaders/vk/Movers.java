package rip.antimatter.shaders.vk;

import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.entity.state.LivingEntityRenderState;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VK12;

import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * How every entity moved since the last frame, for {@link rip.antimatter.shaders.glsl.Rebuild}: a mob that walks past is looked for
 * where it was, not where the land behind it was. It is moved and turned as a whole; what its legs do is left to the
 * comparison with the new picture. Entities are noted down by several threads at once.
 */
final class Movers {
    static final int MOST = 1024, PLACES = 8;
    private static final int GONE = 600;

    private static final class Mover {
        final int number;
        volatile double x, y, z;
        volatile float turn;
        double x0, y0, z0;
        float turn0;
        volatile int seen;
        int drawn = Integer.MIN_VALUE;

        Mover(int number) {
            this.number = number;
        }
    }

    private final Map<Integer, Mover> all = new ConcurrentHashMap<>();
    private final java.util.ArrayDeque<Integer> free = new java.util.ArrayDeque<>();
    private volatile int frame;
    final Gpu.Buffer buffer = new Gpu.Buffer(MOST * 32L * PLACES, VK12.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT, true, false);

    Movers() {
        for (int i = 1; i < MOST; i++) free.add(i);
        MemoryUtil.memSet(buffer.address, 0, buffer.size);
    }

    /** Its number, 0 when there are too many. */
    int note(EntityRenderState s) {
        int id = ((MoverAccess) s).antimatterShaders$who();
        if (id == 0) return 0;
        Mover m = all.get(id);
        if (m == null) m = all.computeIfAbsent(id, i -> {
            Integer n;
            synchronized (free) {
                n = free.poll();
            }
            return n == null ? null : new Mover(n);
        });
        if (m == null) return 0;
        m.x = s.x;
        m.y = s.y;
        m.z = s.z;
        m.turn = s instanceof LivingEntityRenderState l ? l.bodyRot : 0;
        m.seen = frame;
        return m.number;
    }

    /** Everybody is noted down: writes what they did since the last picture. Returns where in the buffer, in vec4. Render thread. */
    int write(double camX, double camY, double camZ, double lastX, double lastY, double lastZ) {
        int place = Math.floorMod(frame, PLACES) * MOST * 2;
        for (Iterator<Mover> i = all.values().iterator(); i.hasNext(); ) {
            Mover m = i.next();
            if (m.seen != frame) {
                if (frame - m.seen > GONE) {
                    i.remove();
                    synchronized (free) {
                        free.add(m.number);
                    }
                }
                continue;
            }
            boolean known = m.drawn == frame - 1;
            double x = m.x, y = m.y, z = m.z, dx = x - m.x0, dy = y - m.y0, dz = z - m.z0;
            float turn = m.turn;
            known &= dx * dx + dy * dy + dz * dz < 64;
            double a = known ? Math.toRadians(turn - m.turn0) : 0;
            long at = buffer.address + (place + m.number * 2L) * 16;
            MemoryUtil.memPutFloat(at, (float) (x - camX));
            MemoryUtil.memPutFloat(at + 4, (float) (y - camY));
            MemoryUtil.memPutFloat(at + 8, (float) (z - camZ));
            MemoryUtil.memPutFloat(at + 12, (float) Math.cos(a));
            MemoryUtil.memPutFloat(at + 16, (float) ((known ? m.x0 : x) - lastX));
            MemoryUtil.memPutFloat(at + 20, (float) ((known ? m.y0 : y) - lastY));
            MemoryUtil.memPutFloat(at + 24, (float) ((known ? m.z0 : z) - lastZ));
            MemoryUtil.memPutFloat(at + 28, (float) Math.sin(a));
            m.x0 = x;
            m.y0 = y;
            m.z0 = z;
            m.turn0 = turn;
            m.drawn = frame;
        }
        frame++;
        return place;
    }

    void close() {
        buffer.close();
    }
}
