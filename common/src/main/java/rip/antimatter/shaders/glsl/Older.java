package rip.antimatter.shaders.glsl;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Shaders for a compiler older than what they are written for.
 *
 * Minecraft asks for OpenGL 3.2. Most drivers answer with the newest they have, some (NVIDIA's on a few systems) with exactly that, and then a shader
 * may not call itself newer than 1.50. What it uses beyond that is there all the same, as extensions, but a strict compiler wants them named.
 * Old cards end at OpenGL 3.3 for good: what packs take from 4.0 and can be said in other words is said so.
 */
public final class Older {
    private static final Pattern VERSION = Pattern.compile("(?m)^[ \t]*#[ \t]*version[ \t]+(\\d+)[^\\n]*\\n");
    private static final Map<String, Pattern> NAMES = new LinkedHashMap<>();
    private static final Pattern FMA = Pattern.compile("\\bfma\\s*\\("), OWN_FMA = Pattern.compile("#[ \t]*define[ \t]+fma\\b|\\b(?:float|double|[d]?vec[234])\\s+fma\\s*\\(");
    /** Functions that only know fractions: a whole number in them is turned into one anyway, but with nothing else to go by an old compiler does not know which of its variants is meant. */
    private static final Pattern FRACTIONS = Pattern.compile("\\b(?:step|smoothstep|pow|mod)\\s*\\(");
    /** The cases of a switch had to be of its very kind before 4.00. */
    private static final Pattern SWITCH = Pattern.compile("\\bswitch\\s*\\(\\s*uint\\s*\\("), UNSIGNED = Pattern.compile("\\bcase\\s+\\w+[uU]\\s*:");
    private static final Pattern WHOLE = Pattern.compile("\\s*-?\\d+\\s*");

    static {
        name("GL_ARB_explicit_attrib_location", "layout\\s*\\([^)]*\\blocation\\b");
        name("GL_ARB_explicit_uniform_location", "layout\\s*\\([^)]*\\blocation\\b[^)]*\\)\\s*uniform\\b");
        name("GL_ARB_shading_language_420pack", "layout\\s*\\([^)]*\\bbinding\\b");
        name("GL_ARB_shader_storage_buffer_object", "\\bstd430\\b");
        name("GL_ARB_shader_image_load_store", "\\b[iu]?image(?:1D|2D|3D|Load|Store|Atomic)");
        name("GL_ARB_shader_image_size", "\\bimageSize\\b");
        name("GL_ARB_shader_bit_encoding", "\\b(?:floatBitsTo|(?:u?int)BitsToFloat)");
        name("GL_ARB_texture_gather", "\\btextureGather");
        name("GL_ARB_gpu_shader5", "\\b(?:textureGather|bitfield(?:Extract|Insert|Reverse)|bitCount|find[LM]SB|fma|ldexp|frexp|u?mulExtended)");
        name("GL_ARB_texture_query_lod", "\\btextureQueryLod\\b");
        name("GL_ARB_texture_query_levels", "\\btextureQueryLevels\\b");
        name("GL_ARB_shading_language_packing", "\\b(?:un)?pack(?:Half|Unorm|Snorm)");
    }

    private static final java.util.Set<String> SINCE_330 = java.util.Set.of("GL_ARB_explicit_attrib_location", "GL_ARB_shader_bit_encoding");

    private Older() {
    }

    private static void name(String extension, String sign) {
        NAMES.put(extension, Pattern.compile(sign));
    }

    /** The same text for a compiler that knows GLSL up to {@code most}. Nothing changes from 4.00 on. */
    public static String fit(String text, int most) {
        if (most >= 400) return text;
        text = fractions(text);
        if (!UNSIGNED.matcher(text).find()) text = SWITCH.matcher(text).replaceAll("switch (int(");
        Matcher m = VERSION.matcher(text);
        if (!m.find()) return text;
        StringBuilder b = new StringBuilder(text.length() + 400).append(text, 0, m.start());
        b.append(Integer.parseInt(m.group(1)) > most ? "#version " + most + (most >= 150 ? " core\n" : "\n") : m.group());
        for (Map.Entry<String, Pattern> e : NAMES.entrySet()) if ((most < 330 || !SINCE_330.contains(e.getKey())) && !text.contains(e.getKey() + " ") && e.getValue().matcher(text).find()) b.append("#extension ").append(e.getKey()).append(" : enable\n");
        if (FMA.matcher(text).find() && !OWN_FMA.matcher(text).find()) b.append("#define fma(a, b, c) ((a) * (b) + (c))\n");
        return b.append(text, m.end(), text.length()).toString();
    }

    private static String fractions(String text) {
        Matcher m = FRACTIONS.matcher(text);
        StringBuilder b = null;
        int done = 0;
        for (int from = 0; m.find(from); from = m.end()) {
            int start = m.end(), depth = 0;
            for (int i = start; i < text.length(); i++) {
                char c = text.charAt(i);
                if (c == '(' || c == '[') depth++;
                else if (c == ';' || c == '{') break;
                else if ((c == ')' || c == ',') && depth == 0) {
                    if (WHOLE.matcher(text).region(start, i).matches()) {
                        int end = i;
                        while (Character.isWhitespace(text.charAt(end - 1))) end--;
                        if (b == null) b = new StringBuilder(text.length() + 64);
                        b.append(text, done, end).append(".0");
                        done = end;
                    }
                    if (c == ')') break;
                    start = i + 1;
                } else if (c == ')' || c == ']') depth--;
            }
        }
        return b == null ? text : b.append(text, done, text.length()).toString();
    }
}
