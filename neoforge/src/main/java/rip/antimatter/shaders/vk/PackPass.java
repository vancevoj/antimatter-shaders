package rip.antimatter.shaders.vk;

import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.backend.api.BackendRenderPipeline;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuBuffer;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuSampler;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuTextureView;
import com.mojang.renderpearl.backend.vulkan.VulkanRenderPass;
import com.mojang.renderpearl.backend.vulkan.VulkanRenderPipeline;
import com.mojang.renderpearl.backend.vulkan.checkpoints.CheckpointExtension;
import com.mojang.renderpearl.util.TextureViewAndSampler;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.EXTMultiDraw;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkBufferViewCreateInfo;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkDescriptorBufferInfo;
import org.lwjgl.vulkan.VkDescriptorImageInfo;
import org.lwjgl.vulkan.VkDrawIndexedIndirectCommand;
import org.lwjgl.vulkan.VkDrawIndirectCommand;
import org.lwjgl.vulkan.VkMultiDrawIndexedInfoEXT;
import org.lwjgl.vulkan.VkMultiDrawInfoEXT;
import org.lwjgl.vulkan.VkWriteDescriptorSet;

import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.nio.LongBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * The game's render pass while a pack draws the world. Whoever draws (the game, Antimatter's land lists and crowd) uses
 * it as always; here every pipeline is answered with the pack's program for that kind of geometry, and the pack's own
 * images are drawn into. The real Vulkan pass behind it may end and begin again without anyone noticing.
 */
public final class PackPass extends VulkanRenderPass {
    /** What a draw is done with: one or, for things with the enchanted shine in one draw, two programs. */
    static final class Choice {
        Program program;
        long pipeline;
        int stage, transforms = -1, albedo = -1, light = -1, texels = -1, clouds = -1, glint = -1, flags;
        Geometry geometry;
        /** The buffers it goes to ({@link World#open}), -1: the shadow map's. */
        int group;
        /** Drawn right after with the same vertices, or null. */
        Choice then;
        /** This one waits for the end of everything solid ({@link PackPass#shines}). */
        boolean waits;
        /** Nothing is drawn. */
        boolean skip;
        /** A mod draws with a shader of its own: nothing of the pack answers for it ({@link PackPass#guest}). */
        boolean guest;
        /** Sky: only where nothing is ({@link Program#FREE}), and it may wait until everything solid is there. */
        boolean free, sky;
        /** Land: only its depth, and then its light where that depth is still the one in front. Null: both in one. */
        Choice depth, shade;
        /** Buffers it writes and buffers it replaces completely, a bit each. */
        long colours, covers;
        /** The program looks at all four corners of a quad. */
        boolean corners;
        /** Before the sky disc: the rest of the sky down to the feet ({@link Horizon}). */
        boolean horizon;
        long triangles;
        float line = 1;

        /** The same with another pipeline. */
        Choice with(long pipeline) {
            Choice c = new Choice();
            c.program = program;
            c.pipeline = pipeline;
            c.stage = stage;
            c.transforms = transforms;
            c.albedo = albedo;
            c.light = light;
            c.texels = texels;
            c.clouds = clouds;
            c.glint = glint;
            c.flags = flags;
            c.geometry = geometry;
            c.group = group;
            c.corners = corners;
            return c;
        }
    }

    /** Everything set 1 points to. */
    private record Bound(long transforms, long pass, long albedo, long albedoSampler, long light, long normals, long specular, long texels, long vertices, long states, long tags, long clouds, long cloudsAt, boolean terrain) {
    }

    private final Renderer renderer;
    private final int width, height;
    private Choice choice, bound;
    private GpuBufferSlice vertexBuffer, sectionBuffer;
    private Bound lastSet;
    private long set;
    private int transformsAt, passAt;
    private record Texels(long buffer, long offset) {
    }

    private final Map<Texels, Long> texelViews = new HashMap<>();
    private final ByteBuffer push = MemoryUtil.memCalloc(Program.PUSH);
    private boolean pushed;
    private int sx, sy, sw, sh;

    PackPass(Renderer renderer, VkCommandBuffer c, int w, int h, Supplier<String> label) {
        super(Gpu.game, Gpu.encoder, c, null, new RenderPass.RenderArea(0, 0, w, h), w, h, true, false, label);
        this.renderer = renderer;
        width = w;
        height = h;
        disableScissor();
    }

    private VkCommandBuffer c() {
        return renderer.commands;
    }

    /** The real pass was begun again: nothing is bound any more as far as we know. */
    void restarted() {
        bound = null;
        lastSet = null;
        pushed = false;
        Passes.scissor(c(), sx, sy, sw, sh);
    }

    /** Debug, -Dantimatter_shaders.count=true: what a frame asks for, on average of 256. */
    private static final boolean COUNT = Boolean.getBoolean("antimatter_shaders.count");
    private static final int[] counted = new int[6];
    private static int countedFrames;

    private static void count(int what) {
        counted[what]++;
    }

    void free() {
        if (COUNT && ++countedFrames == 256) {
            rip.antimatter.shaders.Log.info(String.format(java.util.Locale.ROOT, "A frame: %.1f pipelines set, %.1f draws, %.1f programs, %.1f sets bound, %.1f of them new, %.1f turns", counted[0] / 256f, counted[1] / 256f, counted[2] / 256f,
                    counted[3] / 256f, counted[4] / 256f, counted[5] / 256f));
            java.util.Arrays.fill(counted, 0);
            countedFrames = 0;
        }
        for (; waiting > 0; waiting--) SHINES.get(waiting - 1).clear();
        for (Queue q : new Queue[]{SKY, LAND}) for (; q.n > 0; q.n--) q.all.get(q.n - 1).clear(); // a frame that was given up
        MemoryUtil.memFree(push);
    }

    @Override
    public void pushDebugGroup(Supplier<String> label) {
        renderer.world.group(label);
    }

    @Override
    public void popDebugGroup() {
        renderer.world.groupEnd();
    }

    @Override
    public void setPipeline(BackendRenderPipeline pipeline) {
        this.pipeline = (VulkanRenderPipeline) pipeline;
        constants = null;
        uniforms.clear();
        uniforms.size(this.pipeline.uniforms().size());
        try {
            if (COUNT) count(0);
            choice = renderer.world.choose(this.pipeline);
            if (renderer.distance != null && renderer.distance.due && !choice.skip && choice.stage >= 8) distance();
        } catch (Throwable t) {
            Level.trouble(t);
        }
    }

    @Override
    public void setUniform(int index, Object value) {
        give(index, value);
    }

    /** What the world had bound when somebody else begins to draw into this pass. */
    record Kept(VulkanRenderPipeline pipeline, Choice choice, Object[] uniforms, GpuBufferSlice vertices, GpuBufferSlice sections, GpuBuffer indices, com.mojang.renderpearl.api.pipeline.IndexType type) {
    }

    /**
     * The hand is drawn into the same pass with a front of its own. The world's front knows nothing of that: it gives its next values to the pipeline it has set last, and that one may have
     * more of them than an item in the hand. An enchanted armor in view, and the game ended. So everything is put back as it was ({@link #back}).
     */
    Kept keep() {
        return new Kept(pipeline, choice, uniforms.toArray(), vertexBuffer, sectionBuffer, indexBuffer, indexType);
    }

    void back(Kept k) {
        pipeline = k.pipeline;
        choice = k.choice;
        uniforms.clear();
        java.util.Collections.addAll(uniforms, k.uniforms);
        vertexBuffer = k.vertices;
        if (k.vertices != null) setVertexBuffer(0, k.vertices);
        setVertexBuffer(1, k.sections);
        indexBuffer = k.indices;
        indexType = k.type;
        if (k.indices != null) setIndexBuffer(k.indices, k.type);
    }

    @Override
    public void pushConstants(ByteBuffer value) {
        if (choice == null || !choice.guest) return; // the pack's programs have their own
        constants = new byte[value.remaining()];
        value.get(value.position(), constants);
    }

    /** What a mod has given its own pipeline. */
    private byte[] constants;

    @Override
    public void enableScissor(int x, int y, int w, int h) {
        sx = x;
        sy = y;
        sw = w;
        sh = h;
        if (renderer != null) Passes.scissor(c(), x, y, w, h);
    }

    @Override
    public void disableScissor() {
        enableScissor(0, 0, width, height);
    }

    @Override
    public void setVertexBuffer(int slot, GpuBufferSlice b) {
        if (slot == 0) vertexBuffer = b;
        else if (slot == 1) sectionBuffer = b;
        if (b == null) return;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VK12.vkCmdBindVertexBuffers(c(), slot, stack.longs(((VulkanGpuBuffer) b.buffer()).vkBuffer()), stack.longs(b.offset()));
        }
    }

    @Override
    public void setIndexBuffer(GpuBuffer b, com.mojang.renderpearl.api.pipeline.IndexType type) {
        indexBuffer = b;
        indexType = type;
        VK12.vkCmdBindIndexBuffer(c(), ((VulkanGpuBuffer) b).vkBuffer(), 0, type == com.mojang.renderpearl.api.pipeline.IndexType.SHORT ? 0 : 1);
    }

    /** The first thing near is about to be drawn. */
    private void distance() {
        renderer.distance.solid();
        if (vertexBuffer != null) setVertexBuffer(0, vertexBuffer);
        if (indexBuffer != null) setIndexBuffer(indexBuffer, indexType);
    }

    // ---- the enchanted shine

    /**
     * A shine that goes to a buffer of its own has to wait until everything solid is there: an arm that is drawn later
     * covers the sword in its hand, but not what the sword's shine has left in the other buffer. Its depth has to be
     * exactly the one in the picture, so at the end only the shine of what is really seen passes.
     */
    private static final class Shine {
        Choice choice;
        Object transforms, albedo, light, texels, clouds;
        GpuBufferSlice vertices;
        GpuBuffer indices;
        com.mojang.renderpearl.api.pipeline.IndexType type;
        int tag, count, instances, first, vertexOffset, firstInstance;

        void keep(PackPass p, Choice c, int count, int instances, int first, int vertexOffset, int firstInstance) {
            choice = c;
            transforms = p.uniform(c.transforms);
            albedo = p.uniform(c.albedo);
            light = p.uniform(c.light);
            texels = p.uniform(c.texels);
            clouds = p.uniform(c.clouds);
            vertices = p.vertexBuffer;
            indices = p.indexBuffer;
            type = p.indexType;
            tag = p.renderer.world.drawTag;
            this.count = count;
            this.instances = instances;
            this.first = first;
            this.vertexOffset = vertexOffset;
            this.firstInstance = firstInstance;
        }

        void clear() {
            choice = null;
            transforms = albedo = light = texels = clouds = null;
            vertices = null;
            indices = null;
        }
    }

    /** Used again every frame. */
    private static final List<Shine> SHINES = new ArrayList<>();
    private int waiting;
    private GpuBuffer indexBuffer;
    private com.mojang.renderpearl.api.pipeline.IndexType indexType;

    private void give(int at, Object value) {
        if (at < 0) return;
        if (uniforms.size() <= at) uniforms.size(at + 1);
        uniforms.set(at, value);
    }

    /** Everything solid is in the picture: the shines that waited for it. */
    void shines() {
        land();
        sky();
        if (waiting == 0) return;
        int tag = renderer.world.drawTag;
        Choice before = choice;
        try {
            for (int i = 0; i < waiting; i++) {
                Shine s = SHINES.get(i);
                Choice c = s.choice;
                give(c.transforms, s.transforms);
                give(c.albedo, s.albedo);
                give(c.light, s.light);
                give(c.texels, s.texels);
                give(c.clouds, s.clouds);
                renderer.world.drawTag = s.tag;
                setVertexBuffer(0, s.vertices);
                setIndexBuffer(s.indices, s.type);
                if (c.group != renderer.world.open && c.group >= 0) renderer.turn(c.group);
                ready(c);
                VK12.vkCmdDrawIndexed(c(), s.count, s.instances, s.first, s.vertexOffset, s.firstInstance);
                renderer.draws++;
            }
        } catch (Throwable t) {
            Level.trouble(t);
        } finally {
            for (int i = 0; i < waiting; i++) SHINES.get(i).clear();
            waiting = 0;
            renderer.world.drawTag = tag;
            choice = before;
        }
    }

    // ---- what waits: the sky for the land, the land's light for its depth

    /** A draw that is done later, with everything it needs. */
    private static final class Later {
        Choice choice;
        Draw draw;
        Object transforms, albedo, light, texels, clouds;
        GpuBufferSlice vertices;
        GpuBuffer indices;
        com.mojang.renderpearl.api.pipeline.IndexType type;
        GpuBufferSlice sections;
        int tag;
        boolean moon;

        void clear() {
            choice = null;
            sections = null;
            draw = null;
            transforms = albedo = light = texels = clouds = null;
            vertices = null;
            indices = null;
        }
    }

    /** Used again every frame. */
    private static final class Queue {
        final List<Later> all = new ArrayList<>();
        int n;
    }

    /**
     * The sky is the first thing the game draws and most of it disappears behind the land, after a program for every pixel of the screen.
     * It waits here until everything solid is in the picture and is then drawn where nothing is: the same picture for less. What does not
     * cover it completely (something blended, a program that leaves one of its buffers alone) calls it before.
     */
    private static final Queue SKY = new Queue();
    private long skyColours;
    /**
     * Land: its depth is drawn at once, with a program that only knows where there are holes. Its light, the dearest thing a pack works out
     * for a pixel, follows when all of the land's depth is there, and only for what is seen: leaves behind leaves cost next to nothing.
     */
    private static final Queue LAND = new Queue();

    private void later(Queue q, Choice c, Draw d) {
        if (q.n == q.all.size()) q.all.add(new Later());
        Later l = q.all.get(q.n++);
        l.choice = c;
        l.draw = d;
        l.transforms = uniform(c.transforms);
        l.albedo = uniform(c.albedo);
        l.light = uniform(c.light);
        l.texels = uniform(c.texels);
        l.clouds = uniform(c.clouds);
        l.vertices = vertexBuffer;
        l.sections = sectionBuffer;
        l.indices = indexBuffer;
        l.type = indexType;
        l.tag = renderer.world.drawTag;
        l.moon = Moon.now;
    }

    /** Draws what waits; then everything is as it was. */
    private void play(Queue q) {
        if (q.n == 0) return;
        int n = q.n, tag = renderer.world.drawTag;
        q.n = 0;
        boolean moon = Moon.now;
        Choice before = choice;
        List<Object> given = new ArrayList<>(uniforms);
        GpuBufferSlice vertices = vertexBuffer, sections = sectionBuffer;
        GpuBuffer indices = indexBuffer;
        var type = indexType;
        try {
            for (int i = 0; i < n; i++) {
                Later l = q.all.get(i);
                Choice c = l.choice;
                give(c.transforms, l.transforms);
                give(c.albedo, l.albedo);
                give(c.light, l.light);
                give(c.texels, l.texels);
                give(c.clouds, l.clouds);
                renderer.world.drawTag = l.tag;
                Moon.now = l.moon;
                sectionBuffer = l.sections;
                if (l.vertices != null) setVertexBuffer(0, l.vertices);
                if (l.indices != null) setIndexBuffer(l.indices, l.type);
                ready(c);
                if (c.horizon) horizon(c);
                l.draw.go(c());
                renderer.draws++;
            }
        } catch (Throwable t) {
            Level.trouble(t);
        } finally {
            for (int i = 0; i < n; i++) q.all.get(i).clear();
            Moon.now = moon;
            renderer.world.drawTag = tag;
            choice = before;
            uniforms.clear();
            uniforms.addAll(given);
            sectionBuffer = sections;
            vertexBuffer = vertices;
            if (vertices != null) setVertexBuffer(0, vertices);
            if (indices != null) setIndexBuffer(indices, type);
        }
    }

    private void land() {
        if (LAND.n > 0) light();
        renderer.first.end(c());
    }

    private void light() {
        if (Watch.ON) {
            Watch.mark(c(), "world: light of the land");
            Watch.count(c(), "light of the land");
        }
        play(LAND);
        if (Watch.ON) Watch.mark(c(), "world: after the land");
    }

    /** Whether this draw is over for now. */
    private boolean waits(Choice c, Draw d) {
        if (c.depth != null) renderer.first.begin(c());
        if (c.depth != null && (renderer.first.on || Watch.compares("depth")) && !Watch.off("depth")) {
            ready(c.depth);
            d.go(c());
            renderer.draws++;
            later(LAND, c.shade, d);
            if (SKY.n > 0 && (skyColours & ~c.covers) != 0) sky();
            return true;
        }
        if (c.depth == null) land();
        if (c.sky && !Watch.off("sky")) {
            later(SKY, c, d);
            skyColours |= c.colours;
            return true;
        }
        if (SKY.n > 0 && (skyColours & ~c.covers) != 0) sky();
        return false;
    }

    /** Now the sky, where it is still empty. */
    private void sky() {
        play(SKY);
        skyColours = 0;
    }

    // ---- draws

    private interface Draw {
        void go(VkCommandBuffer c);
    }

    private void draw(Draw d) {
        draw(d, false, 0, 0, 0, 0, 0);
    }

    /**
     * Gets everything ready for a draw with the mod's own pipeline, as the game itself would do it, into a picture for such things. True: the parent draws it. It costs two
     * turns of the pass for everything that follows each other, whatever the number of draws.
     */
    private boolean guest() {
        if (choice == null || !choice.guest || Level.broken()) return false;
        try {
            if (!renderer.screens.guesting) {
                land();
                if (SKY.n > 0) sky();
            }
            if (!renderer.guests()) return false;
            Object[] all = uniforms.toArray();
            super.setPipeline(pipeline);
            for (int i = 0; i < all.length; i++) if (all[i] != null) super.setUniform(i, all[i]);
            if (constants != null) try (MemoryStack stack = MemoryStack.stackPush()) {
                super.pushConstants(stack.malloc(4, constants.length).put(0, constants));
            }
            Passes.scissor(c(), sx, sy, sw, sh);
            renderer.draws++;
            return true;
        } catch (Throwable t) {
            Level.trouble(t);
            return false;
        }
    }

    private void draw(Draw d, boolean indexed, int count, int instances, int first, int vertexOffset, int firstInstance) {
        if (Level.broken() || choice == null || choice.skip && choice.then == null) return;
        try {
            renderer.guestsGone();
            for (Choice c = choice; c != null; c = c.then) {
                if (c.skip) continue;
                if (c.waits && indexed && !renderer.late) {
                    if (waiting == SHINES.size()) SHINES.add(new Shine());
                    SHINES.get(waiting++).keep(this, c, count, instances, first, vertexOffset, firstInstance);
                    continue;
                }
                if (c.group != renderer.world.open && c.group >= 0) {
                    if (COUNT) count(5);
                    renderer.turn(c.group);
                }
                if (!renderer.late && renderer.world.hand == 0 && waits(c, d)) continue;
                if (COUNT) count(1);
                ready(c);
                if (c.horizon) horizon(c);
                d.go(c());
                renderer.draws++;
            }
        } catch (Throwable t) {
            Level.trouble(t); // the game goes on as if it were drawn
        }
    }

    @Override
    public void drawIndexed(int count, int instances, int first, int vertexOffset, int firstInstance) {
        if (guest()) {
            super.drawIndexed(count, instances, first, vertexOffset, firstInstance);
            return;
        }
        draw(c -> VK12.vkCmdDrawIndexed(c, count, instances, first, vertexOffset, firstInstance), true, count, instances, first, vertexOffset, firstInstance);
    }

    @Override
    public void multiDrawIndexed(IntBuffer p, int instances, int firstInstance, int draws) {
        if (guest()) {
            super.multiDrawIndexed(p, instances, firstInstance, draws);
            return;
        }
        draw(c -> EXTMultiDraw.nvkCmdDrawMultiIndexedEXT(c, draws, MemoryUtil.memAddress(p), instances, firstInstance, VkMultiDrawIndexedInfoEXT.SIZEOF, 0L));
    }

    @Override
    public void multiDrawIndexed(PointerBuffer a, IntBuffer b, IntBuffer d, int draws) {
        throw new UnsupportedOperationException();
    }

    @Override
    public void drawIndexedIndirect(GpuBufferSlice commands, int draws) {
        if (guest()) {
            super.drawIndexedIndirect(commands, draws);
            return;
        }
        draw(c -> VK12.vkCmdDrawIndexedIndirect(c, ((VulkanGpuBuffer) commands.buffer()).vkBuffer(), commands.offset(), draws, VkDrawIndexedIndirectCommand.SIZEOF));
    }

    @Override
    public void draw(int count, int instances, int first, int firstInstance) {
        if (guest()) {
            super.draw(count, instances, first, firstInstance);
            return;
        }
        draw(c -> VK12.vkCmdDraw(c, count, instances, first, firstInstance));
    }

    @Override
    public void multiDraw(IntBuffer p, int instances, int firstInstance, int draws) {
        if (guest()) {
            super.multiDraw(p, instances, firstInstance, draws);
            return;
        }
        draw(c -> EXTMultiDraw.nvkCmdDrawMultiEXT(c, draws, MemoryUtil.memAddress(p), instances, firstInstance, VkMultiDrawInfoEXT.SIZEOF));
    }

    @Override
    public void multiDraw(IntBuffer a, IntBuffer b, int draws) {
        throw new UnsupportedOperationException();
    }

    @Override
    public void drawIndirect(GpuBufferSlice commands, int draws) {
        if (guest()) {
            super.drawIndirect(commands, draws);
            return;
        }
        draw(c -> VK12.vkCmdDrawIndirect(c, ((VulkanGpuBuffer) commands.buffer()).vkBuffer(), commands.offset(), draws, VkDrawIndirectCommand.SIZEOF));
    }

    /** In the fog's colour, as the game leaves it there; then all is again as the disc needs it. */
    private void horizon(Choice c) {
        var fog = renderer.state.fogColor;
        push.putFloat(32, fog.x).putFloat(36, fog.y).putFloat(40, fog.z).putInt(56, c.flags | 32);
        VK12.vkCmdPushConstants(c(), c.program.layout, VK12.VK_SHADER_STAGE_ALL_GRAPHICS, 0, push);
        renderer.world.horizon.draw(c(), c);
        push.putFloat(32, 1).putFloat(36, 1).putFloat(40, 1).putInt(56, c.flags);
        VK12.vkCmdPushConstants(c(), c.program.layout, VK12.VK_SHADER_STAGE_ALL_GRAPHICS, 0, push);
        setVertexBuffer(0, vertexBuffer);
    }

    // ---- what a draw needs

    private Object uniform(int i) {
        return i < 0 || i >= uniforms.size() ? null : uniforms.get(i);
    }

    private void ready(Choice c) {
        VkCommandBuffer cmd = c();
        boolean terrain = c.geometry != null && c.geometry.kind == Geometry.Kind.LAND;
        if (terrain && c.geometry.format == null) {
            if (sectionBuffer == null) throw new IllegalStateException("No section positions for indirect terrain");
            try (MemoryStack stack = MemoryStack.stackPush()) {
                VK12.vkCmdBindVertexBuffers(cmd, 0, stack.longs(((VulkanGpuBuffer) sectionBuffer.buffer()).vkBuffer()), stack.longs(sectionBuffer.offset()));
            }
        }
        boolean program = bound == null || bound.program != c.program;
        if (bound == null || bound.pipeline != c.pipeline) VK12.vkCmdBindPipeline(cmd, 0, c.pipeline);
        if (program) {
            if (Watch.ON) {
                Watch.mark(cmd, "world: " + c.program.name);
                Watch.count(cmd, c.program.name);
            }
            if (COUNT) count(2);
            renderer.screens.bindWorld(c.program);
        }
        // set 1
        long transforms, transformsOffset, albedo, albedoSampler, light, normals, specular, texels = 0, vertices = 0, clouds = 0, cloudsAt = 0;
        if (uniform(c.transforms) instanceof GpuBufferSlice s) {
            transforms = ((VulkanGpuBuffer) s.buffer()).vkBuffer();
            transformsOffset = s.offset();
        } else {
            transforms = renderer.plainBuffer;
            transformsOffset = renderer.plainOffset;
        }
        Object a = uniform(c.albedo);
        VulkanGpuTextureView texture = null;
        int aw = 0, ah = 0;
        if (a instanceof TextureViewAndSampler t) {
            texture = (VulkanGpuTextureView) t.view();
            albedo = (c.flags & 16) != 0 ? renderer.world.grey(texture) : texture.vkImageView();
            albedoSampler = ((VulkanGpuSampler) t.sampler()).vkSampler();
            if (renderer.world.atlas(texture)) {
                albedoSampler = Gpu.sampler(Gpu.ATLAS, renderer.finer); // the game's own is soft near by, its shader makes the pixels hard again
                aw = t.view().getWidth(0);
                ah = t.view().getHeight(0);
            }
        } else {
            albedo = renderer.screens.white.view;
            albedoSampler = Gpu.sampler(Gpu.NEAREST);
        }
        light = uniform(c.light) instanceof TextureViewAndSampler t ? ((VulkanGpuTextureView) t.view()).vkImageView() : renderer.lightmap;
        normals = renderer.world.normals(texture);
        specular = renderer.world.specular(texture);
        if (uniform(c.texels) instanceof GpuBufferSlice s) texels = texelView(s, c.geometry.kind == Geometry.Kind.CLOUDS ? VK12.VK_FORMAT_R8_SINT : VK12.VK_FORMAT_R32G32B32A32_UINT);
        if (uniform(c.clouds) instanceof GpuBufferSlice s) {
            clouds = ((VulkanGpuBuffer) s.buffer()).vkBuffer();
            cloudsAt = s.offset();
        }
        int word = 0;
        if (c.corners && vertexBuffer != null) { // every vertex buffer can be read (mixin/vk/StorageMixin)
            vertices = ((VulkanGpuBuffer) vertexBuffer.buffer()).vkBuffer();
            word = (int) (vertexBuffer.offset() / 4);
        }
        Bound b = new Bound(transforms, renderer.passBuffer, albedo, albedoSampler, light, normals, specular, texels, vertices, renderer.world.statesBuffer,
                terrain ? LandTags.buffer(vertexBuffer.buffer()) : renderer.world.tagsBuffer, clouds, cloudsAt, terrain);
        boolean other = lastSet == null || !lastSet.equals(b);
        if (other) {
            long known = b.texels != 0 ? 0 : renderer.world.kept.find(b); // the view of the land's buffer is a new one every frame
            if (known == 0) {
                if (COUNT) count(4);
                known = write(b);
            }
            set = known;
            lastSet = b;
        }
        int at = (int) transformsOffset, pa = renderer.passOffset;
        if (other || program || at != transformsAt || pa != passAt) {
            if (COUNT) count(3);
            transformsAt = at;
            passAt = pa;
            try (MemoryStack stack = MemoryStack.stackPush()) {
                VK12.vkCmdBindDescriptorSets(cmd, 0, c.program.layout, 1, stack.longs(set), stack.ints(at, pa));
            }
        }
        // push constants
        if ((c.flags & 4) != 0) c.line = renderer.state.frameTimeCounter * 0.01f % 1;
        boolean changed = !pushed || program;
        changed |= put(0, Moon.now ? 5 : c.stage) | put(4, word) | put(8, aw) | put(12, ah) | put(48, renderer.world.drawTag) | put(56, c.flags) | put(60, Float.floatToRawIntBits(c.line));
        if (!pushed) {
            push.putInt(16, 770).putInt(20, 771).putInt(24, 1).putInt(28, 771);
            push.putFloat(32, 1).putFloat(36, 1).putFloat(40, 1).putFloat(44, 1);
        }
        if (changed) VK12.vkCmdPushConstants(cmd, c.program.layout, VK12.VK_SHADER_STAGE_ALL_GRAPHICS, 0, push);
        pushed = true;
        bound = c;
    }

    private boolean put(int at, int v) {
        if (push.getInt(at) == v) return false;
        push.putInt(at, v);
        return true;
    }

    private long texelView(GpuBufferSlice s, int format) {
        long buffer = ((VulkanGpuBuffer) s.buffer()).vkBuffer();
        Texels key = new Texels(buffer, s.offset());
        Long v = texelViews.get(key);
        if (v != null) return v;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            LongBuffer out = stack.callocLong(1);
            Gpu.check(VK12.vkCreateBufferView(Gpu.dev, VkBufferViewCreateInfo.calloc(stack).sType$Default().buffer(buffer).offset(s.offset()).range(s.length()).format(format), null, out));
            long made = out.get(0);
            Gpu.later(() -> VK12.vkDestroyBufferView(Gpu.dev, made, null));
            texelViews.put(key, made);
            return made;
        }
    }

    private long write(Bound b) {
        long s = b.texels != 0 ? Sets.once(Geometry.layout()) : renderer.world.kept.make(b, Geometry.layout(), b.transforms, b.pass, b.albedo, b.light, b.normals, b.specular, b.vertices, b.states, b.tags, b.clouds);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            var w = VkWriteDescriptorSet.calloc(Geometry.BINDINGS, stack);
            int n = 0;
            n = buffer(stack, w, n, s, Geometry.B_TRANSFORMS, b.transforms, 0, b.terrain ? 16 : 160);
            n = buffer(stack, w, n, s, Geometry.B_PASS, b.pass, 0, Geometry.PASS_SIZE);
            n = image(stack, w, n, s, Geometry.B_ALBEDO, b.albedo, b.albedoSampler);
            n = image(stack, w, n, s, Geometry.B_LIGHT, b.light, Gpu.sampler(Gpu.LINEAR | Gpu.CLAMP));
            n = image(stack, w, n, s, Geometry.B_NORMALS, b.normals, b.albedoSampler);
            n = image(stack, w, n, s, Geometry.B_SPECULAR, b.specular, b.albedoSampler);
            if (b.texels != 0) w.get(n++).sType$Default().dstSet(s).dstBinding(Geometry.B_TEXELS).descriptorCount(1).descriptorType(Geometry.TYPES[Geometry.B_TEXELS]).pTexelBufferView(stack.longs(b.texels));
            if (b.states != 0) n = buffer(stack, w, n, s, Geometry.B_STATES, b.states, 0, VK12.VK_WHOLE_SIZE);
            if (b.tags != 0) n = buffer(stack, w, n, s, Geometry.B_TAGS, b.tags, b.terrain ? 0 : renderer.world.tagsOffset, b.terrain ? VK12.VK_WHOLE_SIZE : renderer.world.tagsSize);
            if (b.vertices != 0) n = buffer(stack, w, n, s, Geometry.B_VERTICES, b.vertices, 0, VK12.VK_WHOLE_SIZE);
            if (b.clouds != 0) n = buffer(stack, w, n, s, Geometry.B_CLOUDS, b.clouds, b.cloudsAt, VK12.VK_WHOLE_SIZE);
            VK12.vkUpdateDescriptorSets(Gpu.dev, w.limit(n), null);
        }
        return s;
    }

    private static int buffer(MemoryStack stack, VkWriteDescriptorSet.Buffer w, int n, long set, int binding, long buffer, long offset, long range) {
        var i = VkDescriptorBufferInfo.calloc(1, stack).buffer(buffer).offset(offset).range(range);
        w.get(n).sType$Default().dstSet(set).dstBinding(binding).descriptorCount(1).descriptorType(Geometry.TYPES[binding]).pBufferInfo(i);
        return n + 1;
    }

    private static int image(MemoryStack stack, VkWriteDescriptorSet.Buffer w, int n, long set, int binding, long view, long sampler) {
        var i = VkDescriptorImageInfo.calloc(1, stack).imageView(view).sampler(sampler).imageLayout(Image.GENERAL);
        w.get(n).sType$Default().dstSet(set).dstBinding(binding).descriptorCount(1).descriptorType(Geometry.TYPES[binding]).pImageInfo(i);
        return n + 1;
    }
}
