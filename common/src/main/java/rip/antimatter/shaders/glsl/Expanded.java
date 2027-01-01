package rip.antimatter.shaders.glsl;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;

/**
 * A stage's text after the whole preprocessor: no conditional and no macro is left, every token stands on the line it came
 * from. Drivers are strict where packs are not ({@code #if RENDER_SCALE < 1.0}, a condition built from macros, text after
 * {@code #endif}), and what the translator reads (names, samplers, declarations) is what really gets compiled.
 */
final class Expanded {
    private Expanded() {
    }

    /**
     * {@code macros}: the standard ones; {@code MC_GL_x} for every extension of the context also stands for {@code GL_x},
     * which a driver defines itself. Text the preprocessor cannot read, and a live {@code #error}, are left to the driver.
     */
    static String of(String src, Map<String, String> macros) {
        try {
            Map<String, String> all = new HashMap<>(macros);
            macros.forEach((k, v) -> {
                if (k.startsWith("MC_GL_") && !k.startsWith("MC_GL_VE") && !k.startsWith("MC_GL_RENDERER_")) all.putIfAbsent(k.substring(3), "1");
            });
            Preprocessor p = Preprocessor.run(src, all, Set.of());
            if (p.error != null) return src;
            Preprocessor.clean(p.out);
            return text(p);
        } catch (RuntimeException e) {
            return src;
        }
    }

    private static String text(Preprocessor p) {
        Toks t = p.out;
        StringBuilder sb = new StringBuilder(t.n * 6 + 64);
        sb.append("#version ").append(p.version);
        if (!p.profile.isEmpty()) sb.append(' ').append(p.profile);
        sb.append('\n');
        int line = 2;
        for (Map.Entry<String, String> e : p.extensions.entrySet()) {
            sb.append("#extension ").append(e.getKey()).append(" : ").append(e.getValue()).append('\n');
            line++;
        }
        for (Map.Entry<String, String> e : missing(t).entrySet()) {
            sb.append("uniform ").append(e.getValue()).append(' ').append(e.getKey()).append(";\n");
            line++;
        }
        boolean first = true;
        for (int i = 0; i < t.n; i++) {
            if (t.line[i] > line) {
                for (; line < t.line[i]; line++) sb.append('\n');
                first = true;
            }
            if (!first && Toks.gap(t, i - 1, i)) sb.append(' ');
            sb.append(t.text[i]);
            first = false;
        }
        return sb.append('\n').toString();
    }

    /** Uniforms every pack may use, by type. */
    private static final Map<String, String> KNOWN = new HashMap<>();

    private static void known(String type, String names) {
        for (String n : names.split(" ")) KNOWN.put(n, type);
    }

    static {
        known("mat4", "gbufferModelView gbufferModelViewInverse gbufferPreviousModelView gbufferProjection gbufferProjectionInverse gbufferPreviousProjection "
                + "shadowModelView shadowModelViewInverse shadowProjection shadowProjectionInverse");
        known("vec3", "cameraPosition previousCameraPosition sunPosition moonPosition shadowLightPosition upPosition fogColor skyColor");
        known("float", "viewWidth viewHeight aspectRatio near far frameTime frameTimeCounter rainStrength wetness sunAngle shadowAngle eyeAltitude screenBrightness "
                + "nightVision blindness darknessFactor darknessLightFactor playerMood centerDepthSmooth");
        known("int", "worldTime worldDay moonPhase frameCounter isEyeInWater hideGUI heldItemId heldItemId2 heldBlockLightValue heldBlockLightValue2 entityId blockEntityId currentRenderedItemId renderStage");
        known("ivec2", "eyeBrightness eyeBrightnessSmooth");
        StringBuilder s = new StringBuilder("depthtex0 depthtex1 depthtex2 shadowtex0 shadowtex1 shadowcolor0 shadowcolor1 noisetex gaux1 gaux2 gaux3 gaux4");
        for (int i = 0; i < 16; i++) s.append(" colortex").append(i);
        known("sampler2D", s.toString());
    }

    /**
     * Well-known uniforms the text uses and nowhere declares, as Iris adds them (Arc: colortex5). A name that is declared as
     * anything at all, a variable or a parameter in some function included, is left alone.
     */
    static Map<String, String> missing(Toks t) {
        Map<String, String> out = new java.util.TreeMap<>();
        Set<String> declared = new java.util.HashSet<>();
        int depth = 0;
        boolean declaration = false; // since the last ; { or }: "type name" was seen, so names after a comma are declared too
        for (int i = 0; i < t.n; i++) {
            String x = t.text[i];
            if (t.kind[i] == Toks.PUNCT) {
                if (x.equals("(") || x.equals("[")) depth++;
                else if (x.equals(")") || x.equals("]")) depth--;
                else if (x.equals(";") || x.equals("{") || x.equals("}")) {
                    depth = 0;
                    declaration = false;
                }
                continue;
            }
            if (t.kind[i] != Toks.IDENT) continue;
            boolean pair = t.ident(i - 1) && !t.is(i - 1, "return") && !t.is(i - 1, "else");
            if (pair && depth == 0) declaration = true;
            if (pair || declaration && depth == 0 && t.is(i - 1, ",")) declared.add(x);
            else if (KNOWN.containsKey(x) && !t.is(i - 1, ".")) out.put(x, KNOWN.get(x));
        }
        out.keySet().removeAll(declared);
        return out;
    }
}
