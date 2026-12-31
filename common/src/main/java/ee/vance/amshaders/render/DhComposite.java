package ee.vance.amshaders.render;

import ee.vance.antimatter.gpu.PortableGlsl;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;

/** One frame's pair of textures. Never reuse a stale layer after an early return. */
final class DhComposite {
    private int color;
    private int depth;

    void clear() {
        color = depth = 0;
    }

    boolean receive(int color, int depth) {
        clear();
        if (color <= 0 || depth <= 0 || color == depth) return false;
        this.color = color;
        this.depth = depth;
        return true;
    }

    boolean ready(int mainDepth) {
        return color > 0 && mainDepth > 0 && depth != mainDepth && color != mainDepth;
    }

    int texture(int unit) {
        return unit == 0 ? color : depth;
    }

    static boolean marker(long nanos) {
        return ((nanos / 1_000_000_000L) & 1L) == 0L;
    }

    static String source(PortableGlsl.Stage stage) {
        String name = "/assets/antimatter/shaders/gpu/pack_dh_color" + stage.extension;
        try (InputStream in = DhComposite.class.getResourceAsStream(name)) {
            if (in == null) throw new IllegalStateException("Missing " + name);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException(name, e);
        }
    }

    static String translate(PortableGlsl.Stage stage, boolean glsl330, boolean coverage) {
        String shader = PortableGlsl.toGl(source(stage), stage, glsl330, new ArrayList<>());
        // The existing pack uniform plan binds these values by name. Keep the
        // portable source in std140 form for backends with a frame buffer.
        String block = "layout(std140) uniform DhFrame {";
        int start = shader.indexOf(block);
        int end = shader.indexOf("};", start);
        if (start < 0 || end < 0) throw new IllegalStateException("Missing DH frame parameters");
        String parameters = shader.substring(start + block.length(), end).strip().lines()
                .map(line -> "uniform " + line.strip())
                .collect(java.util.stream.Collectors.joining("\n"));
        shader = shader.substring(0, start) + parameters + shader.substring(end + 2);
        if (!coverage || stage != PortableGlsl.Stage.FRAGMENT) return shader;
        int afterVersion = shader.indexOf('\n') + 1;
        return shader.substring(0, afterVersion) + "#define AM_LOD_COVERAGE\n" + shader.substring(afterVersion);
    }
}
