package rip.antimatter.shaders.vk;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkAttachmentDescription;
import org.lwjgl.vulkan.VkAttachmentReference;
import org.lwjgl.vulkan.VkClearValue;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkFramebufferCreateInfo;
import org.lwjgl.vulkan.VkRect2D;
import org.lwjgl.vulkan.VkRenderPassBeginInfo;
import org.lwjgl.vulkan.VkRenderPassCreateInfo;
import org.lwjgl.vulkan.VkSubpassDescription;
import org.lwjgl.vulkan.VkViewport;

import java.nio.LongBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Render passes by formats and framebuffers by images, each made once. All images stay in GENERAL; barriers are the caller's. */
final class Passes {
    static final int LOAD = 0, CLEAR = 1, DROP = 2;

    private record Key(List<Integer> formats, int depth, long loads) {
    }

    private record Frame(long pass, int w, int h, List<Long> views) {
    }

    private static final Map<Key, Long> PASSES = new HashMap<>();
    private static final Map<Frame, Long> FRAMES = new HashMap<>();

    private Passes() {
    }

    /**
     * A render pass; two with the same formats fit the same pipelines. {@code depth}: format or 0.
     * {@code loads}: two bits per colour attachment, then two for the depth at bit 62.
     */
    static synchronized long pass(int[] formats, int depth, long loads) {
        Key k = new Key(Arrays.stream(formats).boxed().toList(), depth, loads);
        Long p = PASSES.get(k);
        if (p != null) return p;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            int n = formats.length;
            var all = VkAttachmentDescription.calloc(n + (depth != 0 ? 1 : 0), stack);
            var refs = VkAttachmentReference.calloc(n, stack);
            for (int i = 0; i < n; i++) {
                int op = (int) (loads >> i * 2 & 3);
                all.get(i).format(formats[i]).samples(1).loadOp(op).storeOp(VK12.VK_ATTACHMENT_STORE_OP_STORE).stencilLoadOp(2).stencilStoreOp(1).initialLayout(Image.GENERAL).finalLayout(Image.GENERAL);
                refs.get(i).attachment(i).layout(Image.GENERAL);
            }
            VkSubpassDescription.Buffer sub = VkSubpassDescription.calloc(1, stack).pipelineBindPoint(VK12.VK_PIPELINE_BIND_POINT_GRAPHICS).colorAttachmentCount(n).pColorAttachments(refs);
            if (depth != 0) {
                all.get(n).format(depth).samples(1).loadOp((int) (loads >>> 62)).storeOp(VK12.VK_ATTACHMENT_STORE_OP_STORE).stencilLoadOp(2).stencilStoreOp(1).initialLayout(Image.GENERAL).finalLayout(Image.GENERAL);
                sub.pDepthStencilAttachment(VkAttachmentReference.calloc(stack).attachment(n).layout(Image.GENERAL));
            }
            LongBuffer out = stack.callocLong(1);
            Gpu.check(VK12.vkCreateRenderPass(Gpu.dev, VkRenderPassCreateInfo.calloc(stack).sType$Default().pAttachments(all).pSubpasses(sub), null, out));
            PASSES.put(k, out.get(0));
            return out.get(0);
        }
    }

    static long frame(long pass, int w, int h, long... views) {
        List<Long> v = new ArrayList<>(views.length);
        for (long x : views) v.add(x);
        Frame k = new Frame(pass, w, h, v);
        Long f = FRAMES.get(k);
        if (f != null) return f;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            LongBuffer out = stack.callocLong(1);
            Gpu.check(VK12.vkCreateFramebuffer(Gpu.dev, VkFramebufferCreateInfo.calloc(stack).sType$Default().renderPass(pass).pAttachments(stack.longs(views)).width(w).height(h).layers(1), null, out));
            FRAMES.put(k, out.get(0));
            return out.get(0);
        }
    }

    /** Images went away: so do the framebuffers. */
    static void forget() {
        for (long f : FRAMES.values()) Gpu.later(() -> VK12.vkDestroyFramebuffer(Gpu.dev, f, null));
        FRAMES.clear();
    }

    static synchronized void end() {
        forget();
        for (long p : PASSES.values()) Gpu.later(() -> VK12.vkDestroyRenderPass(Gpu.dev, p, null));
        PASSES.clear();
    }

    /** Begins a pass; {@code clears}: four floats per attachment with CLEAR, or null. */
    static void begin(VkCommandBuffer c, long pass, long frame, int x, int y, int w, int h, int attachments, float[] clears, boolean depth) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkRenderPassBeginInfo b = VkRenderPassBeginInfo.calloc(stack).sType$Default().renderPass(pass).framebuffer(frame);
            b.renderArea().offset().set(x, y);
            b.renderArea().extent().set(w, h);
            if (clears != null) {
                var v = VkClearValue.calloc(attachments + (depth ? 1 : 0), stack);
                for (int i = 0; i < attachments; i++) for (int k = 0; k < 4; k++) v.get(i).color().float32(k, clears[i * 4 + k]);
                if (depth) v.get(attachments).depthStencil().depth(clears[attachments * 4]);
                b.pClearValues(v);
            }
            VK12.vkCmdBeginRenderPass(c, b, VK12.VK_SUBPASS_CONTENTS_INLINE);
        }
    }

    static void view(VkCommandBuffer c, float x, float y, float w, float h, float near, float far) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VK12.vkCmdSetViewport(c, 0, VkViewport.calloc(1, stack).x(x).y(y).width(w).height(h).minDepth(near).maxDepth(far));
        }
    }

    static void scissor(VkCommandBuffer c, int x, int y, int w, int h) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            var r = VkRect2D.calloc(1, stack);
            r.offset().set(x, y);
            r.extent().set(w, h);
            VK12.vkCmdSetScissor(c, 0, r);
        }
    }
}
