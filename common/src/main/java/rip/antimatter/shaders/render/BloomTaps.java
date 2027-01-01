package rip.antimatter.shaders.render;

import java.util.List;
import java.util.regex.Pattern;

/** Combine neighboring bloom taps only where the grid lands on texel centers. */
final class BloomTaps {
    private BloomTaps() {}

    private static final String START = "float weight[7]";
    private static final String END = "gl_FragData[0] = vec4(blur";
    private static final String LOOP = "for (int i = -3; i <= 3; i++) {";
    private static final String RAW = "57720b312c120ad0f3ccd724dfb9b625f788e16198389a545a8e25f994c71015";
    private static final String ACTIVE = "d3f45aa0adc5c827c99d37353f8226436cc2dedce0f3582daf1b8f48588f887a";
    private static final Pattern ALIAS = Pattern.compile(
            "#\\h*(?:define|undef)\\h+(?:texCoord|scaledCoord|colortex0|view|viewWidth|viewHeight|texture2D"
            + "|texture2DLod|textureSize|weight|scale|coord|offset|mod|am\\w+)\\b");

    // Split the center weight equally between the inner two samples.
    // Bilinear interpolation then supplies [1, 6], [15, 10], [10, 15],
    // [6, 1] along each axis. The shader's normalization stays unchanged.
    // Its first tile uses 1/4 scale up to 1920 by 1080. Outside that
    // domain, or with fractional tile offsets, keep the original loop.
    // Stop at whole two-pixel groups so padding retains its original derivatives.
    private static final String FILTER = """
            if (lod == 2.0 && offset == vec2(0.0) && view.x <= 1920.0 && view.y <= 1080.0
                    && all(lessThan(gl_FragCoord.xy, 2.0 * floor(view / 8.0)))
                    && mod(view, 4.0) == vec2(0.0) && textureSize(colortex0, 0) == ivec2(view)) {
                const vec4 amShift = vec4(-15.0/7.0, -0.6, 0.6, 15.0/7.0);
                const vec4 amWeight = vec4(7.0, 25.0, 25.0, 7.0);
                for (int amU = 0; amU < 4; ++amU) {
                    for (int amV = 0; amV < 4; ++amV) {
                        vec2 amCoord = coord + vec2(amShift[amU], amShift[amV]) * (4.0 / view);
                        bloom += texture2DLod(colortex0, amCoord, 2.0).rgb * (amWeight[amU] * amWeight[amV]);
                    }
                }
            } else """;

    static String transform(String vertex, String fragment, List<String> live) {
        if (!fragment.contains(START) || !fragment.contains("vec3 BloomTile(")
                || !vertex.contains("texCoord = gl_MultiTexCoord0.xy;")
                || ALIAS.matcher(fragment).find() || ALIAS.matcher(vertex).find()
                || live.stream().noneMatch(l -> l.trim().equals("const bool colortex0MipmapEnabled = true;"))) {
            return fragment;
        }
        String source = fragment.replace("\r", "");
        if (!verified(source, RAW) || !verified(String.join("\n", live), ACTIVE)) return fragment;
        int loop = source.indexOf(LOOP, source.indexOf(START));
        if (loop < 0 || loop > source.indexOf(END)) return fragment;
        return source.substring(0, loop) + FILTER + " " + source.substring(loop);
    }

    private static boolean verified(String source, String hash) {
        int start = source.indexOf(START);
        int last = source.indexOf(END, start);
        return start >= 0 && start == source.lastIndexOf(START) && last > start
                && RayLoops.matches(source, start, source.indexOf('}', last) + 1, hash);
    }
}
