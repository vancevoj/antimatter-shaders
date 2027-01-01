package rip.antimatter.shaders.vk;

import rip.antimatter.shaders.Log;
import rip.antimatter.shaders.glsl.ProgramSpec;
import rip.antimatter.shaders.glsl.Stage;
import rip.antimatter.shaders.pack.PackInfo;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.KHRSynchronization2;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkWriteDescriptorSet;

import java.util.Arrays;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;

/**
 * Where on the shadow map something ends up. Packs bend the map so that the middle gets more of it, each in its own
 * way, and only their shadow program knows how. So the program is asked: with every new map it also gets a grid of
 * points, writes down where it puts them, and a few frames later the answers are here. With them the tiles an entity
 * can touch are known, and only those have to be put back before the next frame's entities. Render thread.
 */
final class ShadowShape {
    /** Points a side; they lie closer together towards the middle. */
    static final int GRID = 65;
    /** Debug: all of the map is put back in every frame. */
    static boolean off = Boolean.getBoolean("antimatter_shaders.fullShadowCopies");

    private final Renderer r;
    private final ShadowMap map;
    private Future<Program> making;
    private Program program;
    private Program.State state;
    private final Gpu.Buffer[] answers = new Gpu.Buffer[3];
    private final long[] asked = {-1, -1, -1};
    private int at;
    private final float[] found = new float[GRID * GRID * 2];
    private boolean known;

    ShadowShape(Renderer r, ShadowMap map) {
        this.r = r;
        this.map = map;
    }

    void start(ExecutorService pool) {
        PackInfo.Program p = r.info.geometry.get(Role.SHADOW_ENTITIES.program);
        if (p == null || !Gpu.vertexStores || p.sources.containsKey(Stage.GEOMETRY) || p.sources.containsKey(Stage.TESS_CONTROL)) return;
        Geometry points = new Geometry(Geometry.Kind.PROBE, null, false, r.colour);
        making = pool.submit(() -> {
            Program made = new Program(p.name + " (shape)", r.compiler.compile(r.spec(p.name, ProgramSpec.Kind.SHADOW, p.sources, points, map.slots(p))), Geometry.layout());
            Program.State s = map.state(made, p, points, VK12.VK_PRIMITIVE_TOPOLOGY_POINT_LIST, -1, false);
            state = new Program.State(s.pass(), s.vertices(), s.topology(), false, 0, 0, 0, s.blend(), 0, -1, false, false); // nothing is drawn
            made.pipeline(state);
            return made;
        });
    }

    void done() {
        if (making == null) return;
        try {
            program = making.get();
        } catch (Exception e) {
            Log.info("The shape of the shadow map stays unknown: " + e.getMessage());
        }
        making = null;
    }

    /** Inside the pass the map is drawn in. */
    void ask() {
        if (program == null) return;
        long now = Gpu.submit();
        int i = (at + 1) % answers.length;
        if (asked[i] > now - 3 && asked[i] >= 0) return; // still on its way
        at = i;
        if (answers[i] == null) answers[i] = new Gpu.Buffer(GRID * GRID * 16, VK12.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT, true, true);
        VkCommandBuffer c = r.commands;
        VK12.vkCmdBindPipeline(c, VK12.VK_PIPELINE_BIND_POINT_GRAPHICS, program.pipeline(state));
        r.screens.bindWorld(program);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            long set = Sets.once(Geometry.layout());
            var w = VkWriteDescriptorSet.calloc(8, stack);
            int n = map.common(stack, w, 0, set);
            ShadowMap.buffer(stack, w.get(n++), set, Geometry.B_VERTICES, answers[i].handle, VK12.VK_WHOLE_SIZE);
            VK12.vkUpdateDescriptorSets(Gpu.dev, w.limit(n), null);
            VK12.vkCmdBindDescriptorSets(c, VK12.VK_PIPELINE_BIND_POINT_GRAPHICS, program.layout, 1, stack.longs(set), stack.ints((int) r.plainOffset, r.passOffset));
            VK12.vkCmdPushConstants(c, program.layout, VK12.VK_SHADER_STAGE_ALL_GRAPHICS, 0, stack.calloc(Program.PUSH));
        }
        VK12.vkCmdDraw(c, GRID * GRID, 1, 0, 0);
        asked[i] = now;
    }

    /** After that pass. */
    void asked() {
        if (program != null && asked[at] == Gpu.submit())
            Gpu.barrier(r.commands, Gpu.STAGE_VERTEX, Gpu.WRITE, KHRSynchronization2.VK_PIPELINE_STAGE_2_HOST_BIT_KHR, KHRSynchronization2.VK_ACCESS_2_HOST_READ_BIT_KHR);
    }

    /** Takes in the newest answer that is there. */
    void look() {
        if (program == null) return;
        long now = Gpu.submit();
        int best = -1;
        for (int i = 0; i < asked.length; i++) if (asked[i] >= 0 && asked[i] <= now - 3 && (best < 0 || asked[i] > asked[best])) best = i;
        if (best < 0) return;
        long from = answers[best].address;
        boolean good = true;
        for (int i = 0; i < GRID * GRID; i++) {
            float w = MemoryUtil.memGetFloat(from + i * 16L + 12), x = MemoryUtil.memGetFloat(from + i * 16L) / w, y = MemoryUtil.memGetFloat(from + i * 16L + 4) / w;
            good &= Math.abs(x) < 64 && Math.abs(y) < 64; // also false for what is no number
            found[i * 2] = x;
            found[i * 2 + 1] = y;
        }
        if (good && !known) Log.info(String.format(java.util.Locale.ROOT, "Shape of the shadow map known: a tenth of the way out is at %.2f", found[(GRID / 2 * GRID + line(0.1f, false)) * 2]));
        known = good;
        for (int i = 0; i < asked.length; i++) if (asked[i] <= asked[best]) asked[i] = -1;
    }

    /** The grid line before or after a place from -1 to 1. */
    private static int line(float x, boolean after) {
        double t = (Math.copySign(Math.sqrt(Math.min(1, Math.abs(x))), x) + 1) * 0.5 * (GRID - 1);
        return Math.clamp((int) (after ? Math.ceil(t) : Math.floor(t)), 0, GRID - 1);
    }

    /** Marks the tiles things inside this part of the unbent map can touch: a bit for each, a row an int. */
    void mark(int[] tiles, float x0, float y0, float x1, float y1) {
        if (x1 < -1 || y1 < -1 || x0 > 1 || y0 > 1) return;
        if (!known || off) {
            Arrays.fill(tiles, -1);
            return;
        }
        float u0 = Float.MAX_VALUE, v0 = Float.MAX_VALUE, u1 = -Float.MAX_VALUE, v1 = -Float.MAX_VALUE;
        int a = line(x0, false), b = line(x1, true), c = line(y0, false), d = line(y1, true);
        for (int y = c; y <= d; y++) for (int x = a; x <= b; x++) {
            int i = (y * GRID + x) * 2;
            u0 = Math.min(u0, found[i]);
            u1 = Math.max(u1, found[i]);
            v0 = Math.min(v0, found[i + 1]);
            v1 = Math.max(v1, found[i + 1]);
        }
        int n = tiles.length;
        int left = tile(u0, n, -0.25f), right = tile(u1, n, 0.25f), low = tile(v0, n, -0.25f), high = tile(v1, n, 0.25f);
        if (right < 0 || high < 0 || left >= n || low >= n) return;
        int row = -1 << Math.max(0, left) & -1 >>> 31 - Math.min(n - 1, right);
        for (int y = Math.max(0, low); y <= Math.min(n - 1, high); y++) tiles[y] |= row;
    }

    private static int tile(float x, int n, float more) {
        return (int) Math.floor((x * 0.5f + 0.5f) * n + more);
    }

    void close() {
        // Loading may have ended early: what still waited for a thread then never runs, and nobody may wait for it.
        if (making != null) {
            if (making.isDone()) done();
            else making.cancel(true);
            making = null;
        }
        if (program != null) program.close();
        for (Gpu.Buffer b : answers) if (b != null) b.close();
        program = null;
        Arrays.fill(answers, null);
        Arrays.fill(asked, -1);
        known = false;
    }
}
