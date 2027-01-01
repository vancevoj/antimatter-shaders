package rip.antimatter.shaders.glsl;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * dh_water and the depth it is being drawn over. A pack that reads dhDepthTex0 there at its own pixel means the water itself: with Distant Horizons the
 * texture is the one drawn into. What it finds here is the ground, and where nothing lies behind the water it took the place for sky and left the water
 * without any light (Sildur's, shining at night). So at its own pixel it is never told more than the water's own depth.
 */
public final class FarWater {
    /** Width and height of the picture. */
    public static final String SIZE = "amFarSize";
    private static final Pattern DECLARED = Pattern.compile("\\buniform\\s+(?:\\w+\\s+)?sampler2D\\b[^;]*\\bdhDepthTex0?\\b[^;]*;");
    private static final Pattern READ = Pattern.compile("\\b(texture2D|texture|texture2DLod|textureLod)(\\s*\\(\\s*dhDepthTex0?\\s*,)");

    private FarWater() {
    }

    /** The fragment stage of dh_water as the pack wrote it. */
    public static String own(String source) {
        Matcher d = DECLARED.matcher(source), r = READ.matcher(source);
        if (!d.find() || !r.find()) return source;
        String read = r.group(1), name = d.group().contains("dhDepthTex0") ? "dhDepthTex0" : "dhDepthTex", level = read.endsWith("Lod") ? ", 0.0" : "";
        // the depth has one level only, so which one is asked for makes no difference
        String own = "\nuniform vec2 " + SIZE + ";\nvec4 amfFarWater(vec2 p) { vec4 d = " + read + "(" + name + ", p" + level + "); vec2 o = abs(p * " + SIZE
                + " - gl_FragCoord.xy); if (max(o.x, o.y) < 1.0) d.x = min(d.x, gl_FragCoord.z); return d; }\n"
                + "vec4 amfFarWaterLevel(vec2 p, float l) { return amfFarWater(p); }\n";
        int at = d.end();
        return source.substring(0, at) + own + READ.matcher(source.substring(at)).replaceAll(m -> m.group(1).endsWith("Lod") ? "amfFarWaterLevel(" : "amfFarWater(");
    }
}
