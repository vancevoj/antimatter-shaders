package rip.antimatter.shaders.vk;

import rip.antimatter.shaders.glsl.Stage;
import rip.antimatter.shaders.pack.PackInfo;

/** Our own plain programs, written as a pack would write them, for geometry a pack has no working program for. */
final class Simple {
    private Simple() {
    }

    private static final String VERTEX = """
            #version 120
            varying vec4 tint;
            varying vec2 uv, light;
            varying vec3 place;
            void main() {
                gl_Position = ftransform();
                tint = gl_Color;
                uv = (gl_TextureMatrix[0] * gl_MultiTexCoord0).xy;
                light = (gl_TextureMatrix[1] * gl_MultiTexCoord1).xy;
                place = (gl_ModelViewMatrix * gl_Vertex).xyz;
            }
            """;

    /** The game's own fog: the one of the place, a sphere, and the one at the end of the render distance, a cylinder. */
    private static final String FOG = """
            uniform mat4 gbufferModelViewInverse;
            uniform vec3 fogColor;
            uniform float fogStart, fogEnd, far;
            varying vec3 place;
            vec3 fogged(vec3 c) {
                vec3 p = mat3(gbufferModelViewInverse) * place;
                float edge = clamp(far / 10.0, 4.0, 64.0);
                float here = clamp((length(p) - fogStart) / max(fogEnd - fogStart, 0.001), 0.0, 1.0);
                return mix(c, fogColor, max(here, clamp((max(length(p.xz), abs(p.y)) - far + edge) / edge, 0.0, 1.0)));
            }
            """;

    /** The light of coloured lamps: what the lamps add to the light here has their colour. Not by its own names: what begins with am_ is the translator's here. */
    private static final String LAMPS = """
            uniform ivec3 cameraPositionInt;
            uniform vec3 cameraPositionFract;
            #define lampCamera (vec3(cameraPositionInt & ivec3(1023, -1, 1023)) + cameraPositionFract)
            """ + rip.antimatter.shaders.lamps.PlacedLamps.GLSL.replace("am_lamp", "lamp") + """
            vec3 lit(vec2 l) {
                vec3 all = texture2D(lightmap, l).rgb;
                if (nativeHue < 0.5 || l.x < 0.05) return all;
                vec3 lamps = texture2D(lightmap, vec2(l.x, 0.03125)).rgb - texture2D(lightmap, vec2(0.03125)).rgb;
                return max(all + lamps * (lampTint(mat3(gbufferModelViewInverse) * place, vec3(0.0), vec3(1.0)) - 1.0), vec3(0.0));
            }
            """;

    /** {@code lamps}: the pack gives placed lamps a colour. */
    static PackInfo.Program program(Role r, boolean lamps) {
        boolean lit = switch (r) {
            case SKY, SKY_TEXTURED, EYES, BEACON, LIGHTNING, GLINT, LINES, BASIC, CLOUDS, BORDER, DAMAGED, SHADOW_SOLID, SHADOW_CUTOUT, SHADOW_WATER, SHADOW_ENTITIES, SHADOW_BLOCK -> false;
            default -> true;
        }, textured = switch (r) {
            case SKY, LIGHTNING, LINES, BASIC, CLOUDS -> false;
            default -> true;
        };
        boolean fog = lit || r == Role.LINES || r == Role.BASIC || r == Role.BEACON;
        PackInfo.Program p = new PackInfo.Program();
        lamps &= lit && fog;
        p.name = "antimatter_" + (lamps ? "lamps_" : "") + (textured ? "textured" : "coloured") + (lit ? "_lit" : "") + (fog ? "_fog" : "") + (r.shadow() ? "_shadow" : "");
        p.folder = "";
        p.drawBuffers = new int[]{0};
        p.sources.put(Stage.VERTEX, VERTEX);
        p.sources.put(Stage.FRAGMENT, (lamps ? "#version 130" : "#version 120") + "\nuniform sampler2D texture;\nuniform sampler2D lightmap;\nuniform vec4 entityColor;\nvarying vec4 tint;\nvarying vec2 uv, light;\n" + (fog ? FOG : "") + (lamps ? LAMPS : "") + "void main() {\n    vec4 c = tint;\n"
                + (textured ? "    c *= texture2D(texture, uv);\n" : "") + (lit ? "    c.rgb = mix(c.rgb, entityColor.rgb, entityColor.a);\n" + (lamps ? "    c.rgb *= lit(light);\n" : "    c *= texture2D(lightmap, light);\n") : "") + (fog ? "    c.rgb = fogged(c.rgb);\n" : "") + "    gl_FragData[0] = c;\n}\n");
        return p;
    }
}
