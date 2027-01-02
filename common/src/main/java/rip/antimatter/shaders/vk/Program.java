package rip.antimatter.shaders.vk;

import rip.antimatter.shaders.CrashGuard;
import rip.antimatter.shaders.Log;
import rip.antimatter.shaders.glsl.Stage;
import rip.antimatter.shaders.glsl.Translated;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkComputePipelineCreateInfo;
import org.lwjgl.vulkan.VkDescriptorSetLayoutBinding;
import org.lwjgl.vulkan.VkDescriptorSetLayoutCreateInfo;
import org.lwjgl.vulkan.VkGraphicsPipelineCreateInfo;
import org.lwjgl.vulkan.VkPipelineCacheCreateInfo;
import org.lwjgl.vulkan.VkPipelineColorBlendAttachmentState;
import org.lwjgl.vulkan.VkPipelineColorBlendStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineDepthStencilStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineDynamicStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineInputAssemblyStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineLayoutCreateInfo;
import org.lwjgl.vulkan.VkPipelineMultisampleStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineRasterizationStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineShaderStageCreateInfo;
import org.lwjgl.vulkan.VkPipelineVertexInputDivisorStateCreateInfoEXT;
import org.lwjgl.vulkan.VkPipelineVertexInputStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineViewportStateCreateInfo;
import org.lwjgl.vulkan.VkPushConstantRange;
import org.lwjgl.vulkan.VkShaderModuleCreateInfo;
import org.lwjgl.vulkan.VkSpecializationInfo;
import org.lwjgl.vulkan.VkSpecializationMapEntry;
import org.lwjgl.vulkan.VkVertexInputAttributeDescription;
import org.lwjgl.vulkan.VkVertexInputBindingDescription;
import org.lwjgl.vulkan.VkVertexInputBindingDivisorDescriptionEXT;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.nio.LongBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/** A translated pack program on the graphics card: its shader modules, layouts and the pipelines made of it so far. Any thread may make pipelines. */
final class Program {
    static final int PUSH = 64;

    /** How vertices arrive: attribute at i has location i; format 0 leaves it out. */
    record Vertices(int stride, int divisor, int[] locations, int[] formats, int[] offsets) {
        static final Vertices NONE = new Vertices(0, 0, new int[0], new int[0], new int[0]);

        @Override
        public boolean equals(Object o) {
            return o instanceof Vertices v && v.stride == stride && v.divisor == divisor && Arrays.equals(v.locations, locations) && Arrays.equals(v.formats, formats) && Arrays.equals(v.offsets, offsets);
        }

        @Override
        public int hashCode() {
            return stride * 31 + Arrays.hashCode(formats) * 7 + Arrays.hashCode(offsets) + divisor;
        }
    }

    /** As {@link State#alpha}: only the depth is wanted and every texel counts, so the pipeline has no fragment stage at all. */
    static final float DEPTH_ONLY = -2;

    /**
     * Everything of a pipeline that is not the program. Blend: per attachment -1 none, else src | dst &lt;&lt; 5 | srcAlpha &lt;&lt; 10 | dstAlpha &lt;&lt; 15 | op &lt;&lt; 20 | opAlpha &lt;&lt; 23.
     * Mask: four bits per attachment. depth: 0 off, else 1 | write &lt;&lt; 1 | compare &lt;&lt; 2.
     */
    record State(long pass, Vertices vertices, int topology, boolean cull, int depth, float bias, float slope, List<Integer> blend, long mask, float alpha, boolean lines, boolean clamp) {
    }

    /** In {@link State#depth}: only where nothing has been drawn yet. */
    static final int FREE = 1 << 5;
    /** In {@link State#depth}: the fragment program without its colours ({@link #bare}). */
    static final int BARE = 1 << 6;

    final String name;
    final Translated t;
    final long set, layout;
    private final Map<Stage, Long> modules = new EnumMap<>(Stage.class);
    private final Map<State, CompletableFuture<Long>> pipelines = new ConcurrentHashMap<>();
    private long compute;
    private volatile boolean closed;
    static volatile long made, madeNs;

    /** {@code drawSet}: layout of set 1, or 0 for programs without one. */
    Program(String name, Translated t, long drawSet) {
        this.name = name;
        this.t = t;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            var b = VkDescriptorSetLayoutBinding.calloc(t.resources.size(), stack);
            for (int i = 0; i < t.resources.size(); i++) {
                Translated.Resource r = t.resources.get(i);
                b.get(i).binding(r.binding()).descriptorCount(1).stageFlags(r.stages()).descriptorType(type(r));
            }
            LongBuffer out = stack.callocLong(1);
            Gpu.check(VK12.vkCreateDescriptorSetLayout(Gpu.dev, VkDescriptorSetLayoutCreateInfo.calloc(stack).sType$Default().pBindings(b), null, out));
            set = out.get(0);
            var push = VkPushConstantRange.calloc(1, stack).stageFlags(VK12.VK_SHADER_STAGE_ALL_GRAPHICS).size(PUSH);
            VkPipelineLayoutCreateInfo l = VkPipelineLayoutCreateInfo.calloc(stack).sType$Default().pSetLayouts(drawSet != 0 ? stack.longs(set, drawSet) : stack.longs(set));
            if (drawSet != 0) l.pPushConstantRanges(push);
            Gpu.check(VK12.vkCreatePipelineLayout(Gpu.dev, l, null, out));
            layout = out.get(0);
            for (var e : t.spirv.entrySet()) {
                ByteBuffer code = MemoryUtil.memAlloc(e.getValue().length * 4);
                try {
                    code.asIntBuffer().put(e.getValue());
                    Gpu.check(VK12.vkCreateShaderModule(Gpu.dev, VkShaderModuleCreateInfo.calloc(stack).sType$Default().pCode(code), null, out));
                    modules.put(e.getKey(), out.get(0));
                } finally {
                    MemoryUtil.memFree(code);
                }
            }
        }
    }

    private long bare = -1;

    /** Whether this program can say where it draws without saying what: then the land's depth is drawn first and every pixel is worked out once. */
    synchronized boolean bare() {
        if (bare != -1) return bare != 0;
        bare = 0;
        int[] less = t.bare;
        if (less == null) return false;
        ByteBuffer b = MemoryUtil.memAlloc(less.length * 4);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            b.asIntBuffer().put(less);
            LongBuffer out = stack.callocLong(1);
            Gpu.check(VK12.vkCreateShaderModule(Gpu.dev, VkShaderModuleCreateInfo.calloc(stack).sType$Default().pCode(b), null, out));
            bare = out.get(0);
        } finally {
            MemoryUtil.memFree(b);
        }
        return true;
    }

    static int type(Translated.Resource r) {
        return switch (r.type()) {
            case UNIFORMS -> own(r) ? VK12.VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER : VK12.VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER_DYNAMIC;
            case SAMPLER -> VK12.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER;
            case IMAGE -> VK12.VK_DESCRIPTOR_TYPE_STORAGE_IMAGE;
            case STORAGE -> VK12.VK_DESCRIPTOR_TYPE_STORAGE_BUFFER;
        };
    }

    /** A uniform block the pack declares itself. In OpenGL nobody fills it, so it reads zeros here ({@link Screens}). */
    static boolean own(Translated.Resource r) {
        return r.type() == Translated.Type.UNIFORMS && !r.name().isEmpty();
    }

    /** It reads the frame's uniforms, so its set wants their place. */
    boolean framed() {
        for (Translated.Resource r : t.resources) if (r.type() == Translated.Type.UNIFORMS && !own(r)) return true;
        return false;
    }

    boolean computes() {
        return modules.containsKey(Stage.COMPUTE);
    }

    long computePipeline() {
        if (compute == 0) {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                var i = VkComputePipelineCreateInfo.calloc(1, stack).sType$Default().layout(layout);
                i.get(0).stage().sType$Default().stage(VK12.VK_SHADER_STAGE_COMPUTE_BIT).module(modules.get(Stage.COMPUTE)).pName(stack.UTF8("main"));
                LongBuffer out = stack.callocLong(1);
                long t0 = System.nanoTime();
                Gpu.check(VK12.vkCreateComputePipelines(Gpu.dev, cache(), i, null, out));
                count(t0);
                compute = out.get(0);
            }
        }
        return compute;
    }

    private static synchronized void count(long t0) {
        made++;
        madeNs += System.nanoTime() - t0;
    }

    long pipeline(State s) {
        CompletableFuture<Long> f = pipelines.get(s);
        if (f != null) return f.join(); // there, or somebody is at it
        CompletableFuture<Long> mine = new CompletableFuture<>();
        f = pipelines.putIfAbsent(s, mine);
        if (f != null) return f.join();
        try {
            long p = make(s);
            mine.complete(p);
            return p;
        } catch (Throwable e) {
            pipelines.remove(s, mine);
            mine.completeExceptionally(e);
            throw e;
        }
    }

    private long make(State s) {
        long t0 = System.nanoTime();
        MemoryStack stack = MemoryStack.stackPush();
        try {
            ByteBuffer main = stack.UTF8("main");
            var stages = VkPipelineShaderStageCreateInfo.calloc(modules.size(), stack);
            int n = 0;
            for (var e : modules.entrySet()) {
                if (e.getKey() == Stage.FRAGMENT && (s.alpha == DEPTH_ONLY || (s.depth & BARE) != 0 && Dump.lab("nofs"))) continue;
                var st = stages.get(n++).sType$Default().stage(e.getKey().vulkan).module(e.getKey() == Stage.FRAGMENT && (s.depth & BARE) != 0 ? bare : e.getValue()).pName(main);
                if (e.getKey() == Stage.FRAGMENT) {
                    st.pSpecializationInfo(VkSpecializationInfo.calloc(stack).pMapEntries(VkSpecializationMapEntry.calloc(1, stack).constantID(0).offset(0).size(4)).pData(stack.malloc(4).putFloat(0, Math.max(0, s.alpha))));
                }
            }
            Vertices v = s.vertices;
            var input = VkPipelineVertexInputStateCreateInfo.calloc(stack).sType$Default();
            if (v.stride > 0) {
                input.pVertexBindingDescriptions(VkVertexInputBindingDescription.calloc(1, stack).binding(0).stride(v.stride).inputRate(v.divisor > 0 ? 1 : 0));
                var a = VkVertexInputAttributeDescription.calloc(v.locations.length, stack);
                for (int i = 0; i < v.locations.length; i++) a.get(i).location(v.locations[i]).binding(0).format(v.formats[i]).offset(v.offsets[i]);
                input.pVertexAttributeDescriptions(a);
                if (v.divisor > 1) input.pNext(VkPipelineVertexInputDivisorStateCreateInfoEXT.calloc(stack).sType$Default().pVertexBindingDivisors(VkVertexInputBindingDivisorDescriptionEXT.calloc(1, stack).binding(0).divisor(v.divisor)));
            }
            var assembly = VkPipelineInputAssemblyStateCreateInfo.calloc(stack).sType$Default().topology(s.topology);
            var raster = VkPipelineRasterizationStateCreateInfo.calloc(stack).sType$Default().polygonMode(s.lines ? 1 : 0).cullMode(s.cull ? VK12.VK_CULL_MODE_BACK_BIT : 0)
                    .frontFace(VK12.VK_FRONT_FACE_CLOCKWISE).lineWidth(1).depthBiasEnable(s.bias != 0 || s.slope != 0).depthBiasConstantFactor(s.bias).depthBiasSlopeFactor(s.slope)
                    .depthClampEnable(s.clamp && Gpu.depthClamp);
            var depth = VkPipelineDepthStencilStateCreateInfo.calloc(stack).sType$Default().depthTestEnable((s.depth & 1) != 0).depthWriteEnable((s.depth & 2) != 0).depthCompareOp(s.depth >> 2 & 7);
            if ((s.depth & FREE) != 0) depth.depthBoundsTestEnable(true).minDepthBounds(1).maxDepthBounds(1);
            int count = s.blend.size();
            var blend = VkPipelineColorBlendAttachmentState.calloc(count, stack);
            for (int i = 0; i < count; i++) {
                int b = s.blend.get(i);
                blend.get(i).colorWriteMask((int) (s.mask >> i * 4 & 15));
                if (b != -1) blend.get(i).blendEnable(true).srcColorBlendFactor(b & 31).dstColorBlendFactor(b >> 5 & 31).srcAlphaBlendFactor(b >> 10 & 31).dstAlphaBlendFactor(b >> 15 & 31)
                        .colorBlendOp(b >> 20 & 7).alphaBlendOp(b >> 23 & 7);
            }
            var info = VkGraphicsPipelineCreateInfo.calloc(1, stack).sType$Default().pStages(stages.limit(n)).pVertexInputState(input).pInputAssemblyState(assembly)
                    .pRasterizationState(raster).pDepthStencilState(depth).pColorBlendState(VkPipelineColorBlendStateCreateInfo.calloc(stack).sType$Default().pAttachments(blend))
                    .pViewportState(VkPipelineViewportStateCreateInfo.calloc(stack).sType$Default().viewportCount(1).scissorCount(1))
                    .pMultisampleState(VkPipelineMultisampleStateCreateInfo.calloc(stack).sType$Default().rasterizationSamples(1))
                    .pDynamicState(VkPipelineDynamicStateCreateInfo.calloc(stack).sType$Default().pDynamicStates(stack.ints(VK12.VK_DYNAMIC_STATE_VIEWPORT, VK12.VK_DYNAMIC_STATE_SCISSOR)))
                    .layout(layout).renderPass(s.pass);
            if (modules.containsKey(Stage.TESS_CONTROL)) {
                info.pTessellationState(org.lwjgl.vulkan.VkPipelineTessellationStateCreateInfo.calloc(stack).sType$Default().patchControlPoints(3)
                        // OpenGL's patches begin at the lower left: the other way round every triangle would show its back
                        .pNext(org.lwjgl.vulkan.VkPipelineTessellationDomainOriginStateCreateInfo.calloc(stack).sType$Default().domainOrigin(org.lwjgl.vulkan.VK11.VK_TESSELLATION_DOMAIN_ORIGIN_LOWER_LEFT)));
                assembly.topology(VK12.VK_PRIMITIVE_TOPOLOGY_PATCH_LIST);
            }
            LongBuffer out = stack.callocLong(1);
            Gpu.check(VK12.vkCreateGraphicsPipelines(Gpu.dev, cache(), info, null, out));
            count(t0);
            if (Dump.EVERY > 0) Dump.PIPELINES.add(name + " written " + Integer.toBinaryString(this.t.written) + " outputs " + this.t.outputs + " mask " + Long.toHexString(s.mask) + " blend " + s.blend + " alpha " + s.alpha + " depth " + s.depth + " pass " + Long.toHexString(s.pass) + " cull " + s.cull);
            return out.get(0);
        } finally {
            stack.pop();
        }
    }

    /** Goes away once the graphics card is done with it. Render thread, when nobody makes a pipeline of it any more ({@link World#close}). */
    void close() {
        if (closed) return;
        closed = true;
        Gpu.later(this::free);
    }

    /** Goes away now: nothing was ever drawn with it. Any thread. */
    void discard() {
        if (closed) return;
        closed = true;
        free();
    }

    private void free() {
        for (var p : pipelines.values()) if (!p.isCompletedExceptionally()) VK12.vkDestroyPipeline(Gpu.dev, p.getNow(0L), null);
        pipelines.clear();
        if (compute != 0) VK12.vkDestroyPipeline(Gpu.dev, compute, null);
        for (long m : modules.values()) VK12.vkDestroyShaderModule(Gpu.dev, m, null);
        if (bare > 0) VK12.vkDestroyShaderModule(Gpu.dev, bare, null);
        VK12.vkDestroyPipelineLayout(Gpu.dev, layout, null);
        VK12.vkDestroyDescriptorSetLayout(Gpu.dev, set, null);
    }

    // ---- the driver's compiled pipelines, kept on disk

    private static volatile long cache;
    private static Path file;
    private static long savedAt;
    private static final Object SAVING = new Object();

    static synchronized long cache() {
        if (cache == 0) {
            file = CrashGuard.pipelines();
            ByteBuffer old = null;
            try {
                if (!CrashGuard.plain() && Files.isRegularFile(file) && Files.size(file) < 512L << 20) {
                    byte[] b = Files.readAllBytes(file);
                    old = MemoryUtil.memAlloc(b.length);
                    old.put(b).flip();
                }
            } catch (IOException | RuntimeException e) {
                Log.warn("Pipelines on disk: " + e);
            }
            try (MemoryStack stack = MemoryStack.stackPush()) {
                LongBuffer out = stack.callocLong(1);
                VkPipelineCacheCreateInfo i = VkPipelineCacheCreateInfo.calloc(stack).sType$Default();
                if (old != null) i.pInitialData(old); // the driver looks at the header and drops what is not its own
                if (VK12.vkCreatePipelineCache(Gpu.dev, i, null, out) != 0) Gpu.check(VK12.vkCreatePipelineCache(Gpu.dev, VkPipelineCacheCreateInfo.calloc(stack).sType$Default(), null, out));
                cache = out.get(0);
            } finally {
                if (old != null) MemoryUtil.memFree(old);
            }
        }
        return cache;
    }

    static synchronized void end() {
        save();
        long c = cache;
        cache = 0;
        if (c != 0) Gpu.later(() -> VK12.vkDestroyPipelineCache(Gpu.dev, c, null));
    }

    /** Writes the cache when pipelines were made since the last time. Any thread. */
    static void save() {
        synchronized (SAVING) { // the warm up and the render thread may both be done just now
            write();
        }
    }

    private static void write() {
        long now = made;
        if (cache == 0 || now == savedAt) return;
        savedAt = now;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            var size = stack.callocPointer(1);
            if (VK12.vkGetPipelineCacheData(Gpu.dev, cache, size, null) != 0 || size.get(0) == 0) return;
            ByteBuffer data = MemoryUtil.memAlloc((int) size.get(0));
            try {
                if (VK12.vkGetPipelineCacheData(Gpu.dev, cache, size, data) != 0) return;
                byte[] b = new byte[(int) size.get(0)];
                data.get(0, b);
                Files.createDirectories(file.getParent());
                Path t = file.resolveSibling(file.getFileName() + ".new");
                Files.write(t, b);
                Files.move(t, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            } finally {
                MemoryUtil.memFree(data);
            }
        } catch (IOException | RuntimeException e) {
            Log.warn("Pipelines were not saved: " + e);
        }
    }
}
