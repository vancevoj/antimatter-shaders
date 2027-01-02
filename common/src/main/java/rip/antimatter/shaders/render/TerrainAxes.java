package rip.antimatter.shaders.render;

import java.util.List;
import java.util.regex.Pattern;

/** Flat directions that are constant for the entire draw need no vertex payload. */
final class TerrainAxes {
    private TerrainAxes() {}

    private static final String VECTORS = "vec3 upVec, sunVec, northVec, eastVec;";
    private static final String INPUT = "flat in " + VECTORS;
    private static final String VIEW = "uniform mat4 gbufferModelView;";
    private static final String AXES = "(?:upVec|eastVec|northVec)";
    private static final Pattern NAME = Pattern.compile("\\b" + AXES + "\\b");
    private static final Pattern ALIAS = Pattern.compile(
            "#\\h*(?:define|undef)\\h+(?:" + AXES + "|gbufferModelView|normalize)\\b");
    private static final Pattern CONFLICT = Pattern.compile(
            "(?:\\bvec3\\s+|\\.)" + AXES + "\\b|\\bmat4\\s+gbufferModelView\\b");
    private static final List<String> EXPECTED = List.of("flat out " + VECTORS,
            "upVec = normalize(gbufferModelView[1].xyz);",
            "eastVec = normalize(gbufferModelView[0].xyz);",
            "northVec = normalize(gbufferModelView[2].xyz);");

    static String transform(String vertex, String fragment, List<String> liveVertex, List<String> liveFragment) {
        int input = fragment.indexOf(INPUT);
        if (input < 0 || input != fragment.lastIndexOf(INPUT)
                || ALIAS.matcher(vertex).find() || ALIAS.matcher(fragment).find()) return fragment;
        int found = 0;
        boolean view = false;
        for (String line : liveVertex) {
            String token = line.trim();
            if (token.equals(VIEW)) view = true;
            if (NAME.matcher(line).find() && (found == EXPECTED.size() || !token.equals(EXPECTED.get(found++)))) {
                return fragment;
            }
        }
        if (!view || found != EXPECTED.size()) return fragment;
        view = false;
        boolean active = false;
        for (String line : liveFragment) {
            String token = line.trim();
            if (token.equals(VIEW)) view = true;
            else if (token.equals(INPUT)) active = view;
            else if (CONFLICT.matcher(line).find()) return fragment;
        }
        if (!active) return fragment;
        // Keep the pack's sun calculation. The linker can discard all three
        // unused vertex outputs. No CPU approximation of GLSL normalize.
        return fragment.replace(INPUT, """
                flat in vec3 sunVec;
                #define upVec (normalize(gbufferModelView[1].xyz))
                #define eastVec (normalize(gbufferModelView[0].xyz))
                #define northVec (normalize(gbufferModelView[2].xyz))
                """);
    }
}
