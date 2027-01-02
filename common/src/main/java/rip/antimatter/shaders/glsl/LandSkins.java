package rip.antimatter.shaders.glsl;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The pictures of blocks on Antimatter's distant land. A pack knows that land as plain colours, which is enough from far away. With the zoom or a spyglass one stands
 * right before it: then every block has the grain of its picture, and grass and snow hang over the sides, as on the real chunks beside it.
 *
 * <p>Where somebody looks closely the real chunks stand in the land's place ({@code LandClose}). Their corners name no picture of the sheet but a place in the game's own picture of all blocks.
 *
 * <p>The pack's own program stays as it is. It takes the colour of a corner, hands it on, and reads that again for every pixel: in between the picture is laid over it. A program that
 * does it in a way not known here gets no pictures.
 *
 * <p>The corners also grow by half a pixel: large and small rectangles meet without sharing corners, and between them fine lines of whatever lies behind would show.
 */
public final class LandSkins {
    /** The sheet of pictures ({@code LandBridge.Skins}). */
    /** True in the fragment stage at the end of the pack's main: nothing is there. */
    public static final String GONE = "amLandGone";
    public static final String SAMPLER = "amLandSkins", ATLAS = "amLandAtlas";
    private static final Pattern GIVES = Pattern.compile("\\b(\\w+)\\s*(?:\\.\\s*(?:rgba?|xyzw?))?\\s*=\\s*(?:vec4\\s*\\(\\s*)?(?:gl_Color|vaColor)\\b");
    private static final Pattern MAIN = Pattern.compile("\\bvoid\\s+main\\s*\\(\\s*(?:void)?\\s*\\)\\s*\\{");

    /** How a version of the game names what comes from a corner. */
    public record Names(String place, String kind, String picture, String position, String view, String projection, String vertex) {
    }

    public record Both(String vertex, String fragment) {
    }

    private LandSkins() {
    }

    /**
     * Many packs keep both programs in one file and choose with a condition, so a text may have several mains and declare the colour more than once. Only one of each counts: what is added
     * stands beside all of them, and the second one the compiler meets is empty.
     *
     * @return null: this pack's colour goes another way
     */
    public static Both lay(String vertex, String fragment, Names n) {
        for (Matcher m = GIVES.matcher(vertex); m.find(); ) {
            String name = m.group(1);
            if (!Pattern.compile("\\b(?:out|varying)\\s+(?:\\w+\\s+)*vec[34]\\s+[^;(]*\\b" + name + "\\b").matcher(vertex).find()) continue;
            Matcher in = Pattern.compile("(?:\\b(?:flat|smooth|noperspective|centroid)\\s+)*\\b(?:in|varying)\\s+(?:\\w+\\s+)*(vec[34])\\s+[^;(]*\\b" + name + "\\b[^;]*;").matcher(fragment);
            Pattern use = Pattern.compile("\\b" + name + "\\b");
            StringBuilder f = new StringBuilder();
            int at = 0;
            while (in.find()) {
                f.append(use.matcher(fragment.substring(at, in.start())).replaceAll("amLandTint")).append(in.group()).append(once("AM_LAND_TINT", IN + in.group(1) + " amLandTint;\nvoid amLandBegin() { amLandTint = "
                        + name + "; amLandTint.rgb = amLandColor(" + name + ".rgb); }\n"));
                at = in.end();
            }
            if (at == 0) continue;
            f.append(use.matcher(fragment.substring(at)).replaceAll("amLandTint"));
            return new Both(MAIN.matcher(vertex).replaceAll(x -> Matcher.quoteReplacement(once("AM_LAND_CORNER", out(n)) + x.group() + " amLandCorner();")), MAIN.matcher(f).replaceAll("$0 amLandBegin();"));
        }
        return null;
    }

    private static String once(String name, String what) {
        return "\n#ifndef " + name + "\n#define " + name + "\n" + what + "#endif\n";
    }

    // The eye is at the corner of a mesh plus an offset, so the corner's own numbers are whole blocks. Sides: below, top, north, south, west, east.
    private static String out(Names n) {
        return """
                out vec3 amLandAt;
                flat out uvec2 amLandHow;
                out float amLandDown;
                out vec2 amLandUv;
                void amLandCorner() {
                    amLandUv = PICTURE;
                    uint am_s = min(KIND.y, 5u);
                    int am_c = VERTEX & 3;
                    float am_u = am_c >= 2 ? 1.0 : -1.0;
                    amLandDown = am_c == 1 || am_c == 2 ? 1.0 : 0.0;
                    amLandAt = vec3(PLACE.xyz);
                    amLandHow = uvec2(((PLACE.w >> 8u) & 63u) | (am_s << 6u), KIND.z | (KIND.w << 8u));
                    if ((amLandHow.x & 63u) == 63u) {
                        return;
                    }
                    vec3 am_g = am_s == 1u ? vec3(am_u, 0.0, amLandDown * 2.0 - 1.0) : am_s == 0u ? vec3(-am_u, 0.0, amLandDown * 2.0 - 1.0) : am_s == 2u ? vec3(-am_u, -amLandDown, 0.0)
                        : am_s == 3u ? vec3(am_u, -amLandDown, 0.0) : am_s == 4u ? vec3(0.0, -amLandDown, am_u) : vec3(0.0, -amLandDown, -am_u);
                    POSITION += am_g * (length((VIEW * vec4(POSITION, 1.0)).xyz) * 0.0011 / abs(PROJECTION[1][1]));
                }
                """.replace("PICTURE", n.picture).replace("KIND", n.kind).replace("PLACE", n.place).replace("VERTEX", n.vertex).replace("POSITION", n.position).replace("VIEW", n.view).replace("PROJECTION", n.projection);
    }

    /** The same pictures in the same places as without a pack (land.fsh), and the numbers of LandSkin. */
    private static final String IN = """
            uniform sampler2D amLandSkins;
            uniform sampler2D amLandAtlas;
            in vec3 amLandAt;
            flat in uvec2 amLandHow;
            in float amLandDown;
            in vec2 amLandUv;
            float amLandGrain;
            bool amLandGone = false;
            #define AM_LAND_GRAIN amLandGrain
            vec4 amLandPicture(int am_which, vec2 am_uv, float am_lod) {
                vec2 am_sheet = vec2(textureSize(amLandSkins, 0));
                return textureLod(amLandSkins, vec2(fract(am_uv.x), (float(am_which) + fract(am_uv.y)) * am_sheet.x / am_sheet.y), am_lod) * vec4(vec3(255.0 / 128.0), 1.0);
            }
            vec3 amLandColor(vec3 am_own) {
                amLandGrain = 0.69;
                int am_skin = int(amLandHow.x & 63u), am_side = int(amLandHow.x >> 6u);
                vec4 am_real = texture(amLandAtlas, amLandUv);
                if (am_skin == 63) {
                    // A hole in the picture. It is left out at the very end: once a pixel is gone, its neighbours can no longer tell which way their surface looks.
                    amLandGone = am_real.a < 0.1;
                    amLandGrain = am_real.g;
                    return am_own * am_real.rgb;
                }
                vec2 am_uv = am_side < 2 ? amLandAt.xz : am_side < 4 ? vec2(amLandAt.x, -amLandAt.y) : vec2(amLandAt.z, -amLandAt.y);
                vec2 am_a = dFdx(am_uv), am_b = dFdy(am_uv);
                float am_wide = sqrt(max(dot(am_a, am_a), dot(am_b, am_b)));
                float am_down = amLandDown * fwidth(amLandAt.y) / max(fwidth(amLandDown), 0.0000001);
                float am_size = float(textureSize(amLandSkins, 0).x);
                float am_lod = clamp(log2(max(am_wide * am_size, 1.0)), 0.0, log2(am_size));
                bool am_layers = am_side > 1 && (am_skin == 17 || am_skin == 18 || am_skin == 22 || am_skin == 28 || am_skin == 31);
                int am_which = am_skin == 31 ? 20 : am_layers ? 19 : am_side < 2 && ((am_skin >= 8 && am_skin < 16) || (am_skin >= 22 && am_skin <= 25)) ? 24 : am_skin == 23 ? 20 : am_skin;
                vec3 am_far = am_own * amLandPicture(am_which, am_uv, am_lod).rgb;
                if (!am_layers || am_wide > 0.7) {
                    return am_far;
                }
                // The uppermost block: grass and snow hang over it as far as they do in the game. Below it is earth.
                bool am_deep = am_skin == 31 && am_down >= 4.0;
                vec3 am_near = (am_deep ? vec3(0.494) : am_skin == 28 ? vec3(0.516, 0.411, 0.331) : vec3(0.525, 0.376, 0.263)) * amLandPicture(am_deep ? 20 : 19, am_uv, am_lod).rgb;
                if (am_down < 1.0) {
                    vec3 am_rim = vec3(float((amLandHow.y >> 11u) & 31u) / 31.0, float((amLandHow.y >> 5u) & 63u) / 63.0, float(amLandHow.y & 31u) / 31.0);
                    vec4 am_over = amLandPicture(29, am_uv, am_lod);
                    am_near = mix(am_near, am_skin == 22 ? am_rim : am_rim * am_over.rgb, am_over.a);
                }
                return mix(am_near, am_far, smoothstep(0.25, 0.7, am_wide));
            }
            """;
}
