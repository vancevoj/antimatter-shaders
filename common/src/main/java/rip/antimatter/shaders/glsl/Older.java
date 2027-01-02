package rip.antimatter.shaders.glsl;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Minecraft asks for OpenGL 3.2. Most drivers answer with the newest they have, some (NVIDIA's on a few systems) with exactly that, and then a shader
 * may not call itself newer than 1.50. What it uses beyond that is there all the same, as extensions, but a strict compiler wants them named.
 */
public final class Older {
    private static final Pattern VERSION = Pattern.compile("(?m)^[ \t]*#[ \t]*version[ \t]+(\\d+)[^\\n]*\\n");
    private static final Map<String, Pattern> NAMES = new LinkedHashMap<>();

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

    private Older() {
    }

    private static void name(String extension, String sign) {
        NAMES.put(extension, Pattern.compile(sign));
    }

    /** The same text for a compiler that knows GLSL up to {@code most}. Nothing changes from 3.30 on. */
    public static String fit(String text, int most) {
        if (most >= 330) return text;
        Matcher m = VERSION.matcher(text);
        if (!m.find()) return text;
        StringBuilder b = new StringBuilder(text.length() + 400).append(text, 0, m.start());
        b.append(Integer.parseInt(m.group(1)) > most ? "#version " + most + (most >= 150 ? " core\n" : "\n") : m.group());
        for (Map.Entry<String, Pattern> e : NAMES.entrySet()) if (!text.contains(e.getKey() + " ") && e.getValue().matcher(text).find()) b.append("#extension ").append(e.getKey()).append(" : enable\n");
        return b.append(text, m.end(), text.length()).toString();
    }
}
