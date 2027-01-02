package rip.antimatter.shaders.vk;

import com.mojang.blaze3d.systems.RenderSystem;
import rip.antimatter.shaders.Shaders;
import rip.antimatter.shaders.compat.DistantHorizons;
import net.minecraft.client.Minecraft;
import org.joml.Matrix4f;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkBufferCopy;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkWriteDescriptorSet;

import java.nio.ByteBuffer;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * The land behind the game's own, drawn with a pack's dh_terrain and dh_water into the same buffers as the world but
 * over a depth of its own (dhDepthTex0; dhDepthTex1 is that depth without what light goes through). It comes after the
 * sky and before everything near, so near things simply cover it. Whose meshes these are is said nowhere here
 * ({@link DistantHorizons}). Only a pack with these programs has one.
 */
public final class Distance {
    // ---------------------------------------------------------------- meshes

    private record Upload(Mesh to, Gpu.Buffer from, int vertices) {
    }

    private static final Queue<Upload> UPLOADS = new ConcurrentLinkedQueue<>();
    private static final Set<Mesh> MESHES = ConcurrentHashMap.newKeySet();
    /** Corners of a quad as two triangles, for as many vertices as the largest mesh has. */
    private static Gpu.Buffer indices;
    private static int indexed, most;
    private static boolean ended;

    /** Quads of distant land on the graphics card. Any thread may fill and close one; the copy goes with the next frame that draws it. */
    public static final class Mesh {
        private Gpu.Buffer buffer;
        private int ready;
        private volatile int vertices, stride = 16;
        private volatile boolean closed;

        public Mesh() {
            MESHES.add(this);
        }

        public int vertices() {
            return vertices;
        }

        public void upload(ByteBuffer data, int count) {
            if (closed || ended || !data.hasRemaining()) return;
            Gpu.Buffer from = new Gpu.Buffer(data.remaining(), VK12.VK_BUFFER_USAGE_TRANSFER_SRC_BIT, true, false);
            Gpu.copy(data, from.address);
            vertices = count;
            stride = data.remaining() / count;
            UPLOADS.add(new Upload(this, from, count));
        }

        public void close() {
            if (closed) return;
            closed = true;
            if (RenderSystem.isOnRenderThread()) free();
            else Minecraft.getInstance().execute(this::free);
        }

        private void free() {
            if (!MESHES.remove(this) || buffer == null) return;
            buffer.close();
            buffer = null;
        }
    }

    /** The game gives the graphics card back. */
    static void end() {
        ended = true;
        for (Upload u; (u = UPLOADS.poll()) != null; ) u.from.close();
        for (Mesh m : MESHES) m.free();
        if (indices != null) indices.close();
        indices = null;
        indexed = 0;
        LandPictures.close();
    }

    /** Copies what came since the last time. Outside of a pass. */
    private static void copy(VkCommandBuffer c) {
        if (UPLOADS.isEmpty()) return;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            var part = VkBufferCopy.calloc(1, stack);
            for (Upload u; (u = UPLOADS.poll()) != null; ) {
                Mesh m = u.to;
                if (!m.closed) {
                    if (m.buffer != null) m.buffer.close();
                    m.buffer = new Gpu.Buffer(u.from.size, VK12.VK_BUFFER_USAGE_VERTEX_BUFFER_BIT | VK12.VK_BUFFER_USAGE_TRANSFER_DST_BIT, false, false);
                    m.ready = u.vertices;
                    most = Math.max(most, u.vertices);
                    VK12.vkCmdCopyBuffer(c, u.from.handle, m.buffer.handle, part.size(u.from.size));
                }
                u.from.close();
            }
            if (most > indexed) {
                int quads = Integer.highestOneBit(Math.max(most, 1 << 14) / 4 - 1) << 1;
                Gpu.Buffer from = new Gpu.Buffer(quads * 24L, VK12.VK_BUFFER_USAGE_TRANSFER_SRC_BIT, true, false);
                for (int q = 0; q < quads; q++) {
                    long at = from.address + q * 24L;
                    int v = q * 4;
                    MemoryUtil.memPutInt(at, v);
                    MemoryUtil.memPutInt(at + 4, v + 1);
                    MemoryUtil.memPutInt(at + 8, v + 2);
                    MemoryUtil.memPutInt(at + 12, v + 2);
                    MemoryUtil.memPutInt(at + 16, v + 3);
                    MemoryUtil.memPutInt(at + 20, v);
                }
                if (indices != null) indices.close();
                indices = new Gpu.Buffer(from.size, VK12.VK_BUFFER_USAGE_INDEX_BUFFER_BIT | VK12.VK_BUFFER_USAGE_TRANSFER_DST_BIT, false, false);
                VK12.vkCmdCopyBuffer(c, from.handle, indices.handle, part.size(from.size));
                from.close();
                indexed = quads * 4;
            }
        }
        Gpu.barrier(c, Gpu.STAGE_COPY, Gpu.WRITE, Gpu.STAGE_ALL, Gpu.READ);
    }

    // ---------------------------------------------------------------- one pack's

    private final Renderer r;
    /** The pack has no programs for distant land: its programs for land draw it, into the depth of everything else. */
    public final boolean joined;
    /** dhDepthTex0 and dhDepthTex1. */
    Image depth, depth1;
    /** Nothing near was drawn yet this frame, so the distance comes first. */
    boolean due;
    /** One of the two programs is being given its images: the depth is what they draw into, so they get the other one. */
    boolean drawing;
    private World.Far program;
    private boolean real;
    private boolean blended;
    private final ByteBuffer push = MemoryUtil.memCalloc(Program.PUSH);

    Distance(Renderer r) {
        this.r = r;
        joined = r.info.joined;
        push.putInt(16, 770).putInt(20, 771).putInt(24, 1).putInt(28, 771).putFloat(44, 1);
    }

    /** Images of this size. True when they are new. */
    boolean ensure(int w, int h) {
        if (joined) return false;
        if (depth != null && depth.width == w && depth.height == h) return false;
        release();
        depth = Image.depth("dhDepthTex0", w, h, 1);
        depth1 = Image.depth("dhDepthTex1", w, h, 1);
        return true;
    }

    /** Before anything of the frame: a pass that looks sees no land from the frame before. */
    void clear(VkCommandBuffer c) {
        if (!joined) {
            depth.clear(c, 1, 0, 0, 0);
            depth1.clear(c, 1, 0, 0, 0);
        }
        due = false; // the light draws things of its own first
    }

    /** Everything light does not go through. The world's pass is open before and after. */
    void solid() {
        due = false;
        r.leave();
        draw(false);
        r.enter(false, false);
    }

    /** Distant water and the like, behind the deferred passes. The world's pass is closed. */
    void blended() {
        VkCommandBuffer c = r.commands;
        if (!joined) {
            depth1.copyFrom(c, depth);
            Gpu.barrier(c, Gpu.STAGE_COPY, Gpu.WRITE, Gpu.STAGE_ALL, Gpu.READ | Gpu.WRITE);
        }
        draw(true);
    }

    private void draw(boolean blended) {
        this.blended = blended;
        long buffer = r.passBuffer;
        int offset = r.passOffset;
        if (!joined) r.matrices(r.state.dhProjection, Renderer.CLEAN.invert(new Matrix4f()).mul(Renderer.PROJECTION), Renderer.VIEW, r.state.camX, r.state.camY, r.state.camZ, r.targets.width, r.targets.height);
        try {
            DistantHorizons.draw(blended, Level.partial());
        } finally {
            if (program != null) done();
            r.passBuffer = buffer;
            r.passOffset = offset;
        }
    }

    /** The one whose turn it is, or null: no pack draws distant land right now. */
    public static Distance now() {
        Renderer x = Renderer.drawing;
        return x == null ? null : x.distance;
    }

    /** What the pack that is ready does with distant land, also between frames. Null: nothing. */
    public static Distance current() {
        return Shaders.current() instanceof Renderer x ? x.distance : null;
    }

    /** Meshes follow. */
    public void begin() {
        VkCommandBuffer c = r.commands;
        copy(c);
        if (indices == null) return;
        if (DistantHorizons.own()) LandPictures.ready();
        World.Far p = r.world.far(blended);
        if (p == null) return; // it did not compile, and the pack has said so
        if (blended && p.reads()) r.world.copies(c);
        r.world.begin(p, joined ? r.targets.depth : depth);
        Passes.scissor(c, 0, 0, r.targets.width, r.targets.height); // the last deferred pass may have filled only a part
        program = p;
        real = false;
        VK12.vkCmdBindPipeline(c, 0, p.pipeline());
        drawing = true;
        r.screens.bindWorld(p.program());
        drawing = false;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            long set = Sets.once(Geometry.layout());
            var w = VkWriteDescriptorSet.calloc(8, stack);
            VK12.vkUpdateDescriptorSets(Gpu.dev, w.limit(r.screens.shadow.common(stack, w, 0, set, r.screens.white.view)), null);
            VK12.vkCmdBindDescriptorSets(c, 0, p.program().layout, 1, stack.longs(set), stack.ints((int) r.plainOffset, r.passOffset));
        }
        VK12.vkCmdBindIndexBuffer(c, indices.handle, 0, VK12.VK_INDEX_TYPE_UINT32);
        push.putInt(0, blended ? Role.FAR_BLENDED.stage : Role.FAR_SOLID.stage);
        VK12.vkCmdPushConstants(c, p.program().layout, VK12.VK_SHADER_STAGE_ALL_GRAPHICS, 0, push);
    }

    /** Its program for land has the pictures of blocks ({@link rip.antimatter.shaders.glsl.LandSkins}). */
    public boolean pictured() {
        World.Far p = r.world.far(false);
        return p != null && p.pictured();
    }

    /** Whether {@link #begin} found everything it needs. */
    public boolean open() {
        return program != null;
    }

    /** The mesh's corner in the world. */
    public void at(int x, int y, int z) {
        var s = r.state;
        push.putFloat(32, (float) (x - s.camX)).putFloat(36, (float) (y - s.camY)).putFloat(40, (float) (z - s.camZ)).position(32).limit(44);
        VK12.vkCmdPushConstants(r.commands, program.program().layout, VK12.VK_SHADER_STAGE_ALL_GRAPHICS, 32, push);
        push.clear();
    }

    public void mesh(Mesh m) {
        if (m.buffer == null) return;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VK12.vkCmdBindVertexBuffers(r.commands, 0, stack.longs(m.buffer.handle), stack.longs(0));
        }
        VK12.vkCmdDrawIndexed(r.commands, m.ready / 4 * 6, 1, 0, 0, 0);
        r.draws++;
    }

    /** Only some of its corners. */
    public void mesh(Mesh m, int first, int count) {
        if (m.buffer == null || first + count > m.ready) return;
        // The corners of a real chunk are longer: where in its block they are, and where in the picture of all blocks.
        if (m.stride > 16 != real) {
            real = !real;
            VK12.vkCmdBindPipeline(r.commands, 0, real ? program.real() : program.pipeline());
        }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VK12.vkCmdBindVertexBuffers(r.commands, 0, stack.longs(m.buffer.handle), stack.longs(0));
        }
        VK12.vkCmdDrawIndexed(r.commands, count / 4 * 6, 1, first / 4 * 6, 0, 0);
        r.draws++;
    }

    public void done() {
        program = null;
        VK12.vkCmdEndRenderPass(r.commands);
        Gpu.barrier(r.commands, Gpu.STAGE_COLOR | Gpu.STAGE_DEPTH, Gpu.WRITE, Gpu.STAGE_ALL, Gpu.READ | Gpu.WRITE);
    }

    void release() {
        if (depth != null) depth.close();
        if (depth1 != null) depth1.close();
        depth = depth1 = null;
    }

    void close() {
        release();
        MemoryUtil.memFree(push);
    }
}
