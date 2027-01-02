package rip.antimatter.shaders.vk;

import rip.antimatter.shaders.Log;
import rip.antimatter.shaders.glsl.ProgramSpec;
import rip.antimatter.shaders.glsl.Stage;
import rip.antimatter.shaders.glsl.Translated;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkImageBlit;

import java.util.List;
import java.util.Map;

/**
 * The smaller levels of an image. Where a side is even, copying at half the size is an exact mean of two texels. Where
 * it is odd (900 becomes 225, then 112, 56, 28, 14, 7, 3, 1) such a copy leaves whole rows out, in the last levels most
 * of the picture, and packs take the brightness of the screen from just those. There a small program weighs three
 * texels so that every one counts the same, as OpenGL drivers do. Render thread.
 */
final class Levels {
    private static final String VERTEX = """
            #version 330 compatibility
            void main() {
                gl_Position = ftransform();
            }
            """;
    /** Side n with n = 2m + 1 goes to m texels: texel i gets m - i, m and 1 + i parts of the three below it. */
    private static final String FRAGMENT = """
            #version 330 compatibility
            uniform sampler2D finer;
            layout(location = 0) out vec4 coarser;
            vec3 parts(int size, int i) {
                if (size == 1) return vec3(1.0, 0.0, 0.0);
                int m = size / 2;
                return size % 2 == 0 ? vec3(0.5, 0.5, 0.0) : vec3(m - i, m, 1 + i) / float(size);
            }
            void main() {
                ivec2 size = textureSize(finer, 0), at = ivec2(gl_FragCoord.xy);
                vec3 x = parts(size.x, at.x), y = parts(size.y, at.y);
                vec4 sum = vec4(0.0);
                for (int j = 0; j < 3; j++) for (int i = 0; i < 3; i++) if (x[i] * y[j] > 0.0) sum += texelFetch(finer, at * 2 + ivec2(i, j), 0) * (x[i] * y[j]);
                coarser = sum;
            }
            """;

    private final Renderer r;
    private Program program;
    /** The level that is read now. */
    private long finer;

    private final Screen.Images from = new Screen.Images() {
        @Override
        public Image sampler(Translated.Resource x, long[] out) {
            out[0] = finer;
            out[1] = Gpu.sampler(Gpu.NEAREST | Gpu.CLAMP);
            return null;
        }

        @Override
        public Image image(Translated.Resource x, long[] out) {
            return null;
        }

        @Override
        public Gpu.Buffer storage(Translated.Resource x) {
            return null;
        }

        @Override
        public long uniforms() {
            return r.uniformBuffer.handle;
        }

        @Override
        public long zeros() {
            return r.uniformBuffer.handle;
        }
    };

    Levels(Renderer r) {
        this.r = r;
    }

    /** While the pack loads, on any thread. */
    void start(Geometry screen) {
        if (program != null) return;
        try {
            program = new Program("smaller levels", r.compiler.compile(r.spec("antimatter_levels", ProgramSpec.Kind.FULLSCREEN, Map.of(Stage.VERTEX, VERTEX, Stage.FRAGMENT, FRAGMENT), screen, new int[]{0})), 0);
        } catch (RuntimeException e) {
            Log.error("Smaller levels are made by copying", e);
        }
    }

    /** The driver's part of the work for images of this format, on any thread: otherwise the first picture does it. */
    void ready(int format) {
        if (program == null || Image.integer(format)) return;
        try {
            program.pipeline(state(Passes.pass(new int[]{format}, 0, Passes.DROP)));
        } catch (RuntimeException e) {
            Log.warn("Smaller levels are made ready later: " + e.getMessage());
        }
    }

    private static Program.State state(long pass) {
        return new Program.State(pass, Program.Vertices.NONE, VK12.VK_PRIMITIVE_TOPOLOGY_TRIANGLE_STRIP, false, 0, 0, 0, List.of(-1), 15, -1, false, false);
    }

    static final long STAGES = Gpu.STAGE_COPY | Gpu.STAGE_COLOR;

    /** All levels from the first. Whoever wrote the first has been waited for; the caller waits for {@link #STAGES}. */
    void make(VkCommandBuffer c, Image i, Map<Program, Screen.Kept> kept, Sets sets) {
        boolean depth = i.aspect == VK12.VK_IMAGE_ASPECT_DEPTH_BIT, exact = depth || Image.integer(i.format);
        boolean copies = Gpu.supports(i.format, VK12.VK_FORMAT_FEATURE_BLIT_SRC_BIT | VK12.VK_FORMAT_FEATURE_BLIT_DST_BIT | (exact ? 0 : Gpu.FILTERED));
        int w = i.width, h = i.height;
        i.mipped = true;
        for (int l = 1; l < i.mips; l++) {
            int nw = Math.max(1, w / 2), nh = Math.max(1, h / 2);
            boolean even = (w == 1 || w % 2 == 0) && (h == 1 || h % 2 == 0);
            if (exact || program == null || copies && even) copy(c, i, l, w, h, nw, nh, exact);
            else draw(c, i, l, nw, nh, kept, sets);
            Gpu.barrier(c, STAGES, Gpu.WRITE, STAGES | Gpu.STAGE_FRAGMENT, Gpu.READ | Gpu.WRITE);
            w = nw;
            h = nh;
        }
    }

    private static void copy(VkCommandBuffer c, Image i, int l, int w, int h, int nw, int nh, boolean nearest) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            var b = VkImageBlit.calloc(1, stack);
            b.srcSubresource().aspectMask(i.aspect).mipLevel(l - 1).layerCount(1);
            b.dstSubresource().aspectMask(i.aspect).mipLevel(l).layerCount(1);
            b.srcOffsets(1).set(w, h, 1);
            b.dstOffsets(1).set(nw, nh, 1);
            VK12.vkCmdBlitImage(c, i.image, Image.GENERAL, i.image, Image.GENERAL, b, nearest ? VK12.VK_FILTER_NEAREST : VK12.VK_FILTER_LINEAR);
        }
    }

    private void draw(VkCommandBuffer c, Image i, int l, int w, int h, Map<Program, Screen.Kept> kept, Sets sets) {
        finer = i.level(l - 1);
        long pass = Passes.pass(new int[]{i.format}, 0, Passes.DROP);
        long set = Screen.set(program, kept.computeIfAbsent(program, k -> new Screen.Kept()), sets, from, r.uniformRoom).handle;
        Passes.begin(c, pass, Passes.frame(pass, w, h, i.level(l)), 0, 0, w, h, 1, null, false);
        Passes.view(c, 0, 0, w, h, 0, 1);
        Passes.scissor(c, 0, 0, w, h);
        VK12.vkCmdBindPipeline(c, VK12.VK_PIPELINE_BIND_POINT_GRAPHICS, program.pipeline(state(pass)));
        Screen.bind(c, VK12.VK_PIPELINE_BIND_POINT_GRAPHICS, program, set, r.uniformAt);
        VK12.vkCmdDraw(c, 4, 1, 0, 0);
        VK12.vkCmdEndRenderPass(c);
    }

    void close() {
        if (program != null) program.close();
        program = null;
    }
}
