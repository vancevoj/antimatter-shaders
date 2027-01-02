package rip.antimatter.shaders;

import rip.antimatter.shaders.glsl.Stage;
import rip.antimatter.shaders.pack.PackInfo;
import java.nio.FloatBuffer;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import static org.lwjgl.opengl.GL20.*;

/**
 * Let the same vertex and fragment programs shade the compact far mesh.
 * Decode the sixteen bytes on the GPU so a second set of expanded meshes
 * never has to be kept or uploaded, even while the player changes packs.
 */
final class PackLand {
    private static final Pattern ATTRIBUTE = Pattern.compile(
            "\\b(?:attribute|in)\\s+(?:(?:lowp|mediump|highp)\\s+)?([iu]?vec[234]|float|int|uint)\\s+"
          + "(mc_Entity|mc_midTexCoord|at_tangent|at_midBlock|at_velocity)\\s*;");
    private static final Pattern ENTRY = Pattern.compile("\\bvoid\\s+main\\s*\\(");
    private static final String DECODE =
              "uniform vec4 am_farOrigin;\n"
            + "uniform vec4 am_realOrigin;\n"
            + "uniform vec4 am_plant[24];\n"
            + "uniform vec4 stillTile;\n"
            + "uniform vec4 stillMean;\n"
            + "uniform float am_farMaterial[40];\n"
            + "uniform vec2 am_white;\n"
            + "uniform float am_directional;\n"
            + "vec4 am_point, am_base, am_uv, am_light, am_block, am_mid, am_axis, am_offset;\n"
            + "vec3 am_normal;\n"
            + "void amDecodeReal() {\n"
            + "    int kind = int(gl_MultiTexCoord1.z), face = int(gl_MultiTexCoord1.w);\n"
            + "    am_normal = kind == 16 ? vec3(0,1,0) : face == 0 ? vec3(0,-1,0) : face == 1 ? vec3(0,1,0)\n"
            + "              : face == 2 ? vec3(0,0,-1) : face == 3 ? vec3(0,0,1)\n"
            + "              : face == 4 ? vec3(-1,0,0) : vec3(1,0,0);\n"
            + "    am_point = vec4(gl_Vertex.xyz + am_realOrigin.xyz, 1.0);\n"
            + "    am_base = gl_Color;\n"
            + "    am_mid = am_uv = vec4(gl_MultiTexCoord0.xy, 0.0, 1.0);\n"
            + "    if (kind == 12) am_mid.xy = am_uv.xy = (stillTile.xy + stillTile.zw) * 0.5;\n"
            + "    am_block = vec4(am_farMaterial[kind], kind == 12 || kind == 11 ? 1.0 : 0.0, 0.0, 1.0);\n"
            + "    am_offset = vec4(0.0);\n"
            + "    float shade = kind == 16 ? 1.0 : face == 0 ? 0.5 : face == 1 ? 1.0 : face < 4 ? 0.8 : 0.6;\n"
            + "    am_base.rgb = min(vec3(1.0), am_base.rgb / mix(1.0, shade, am_directional));\n"
            + "    am_axis = abs(am_normal.x) > 0.5 ? vec4(0,0,1,1) : vec4(1,0,0,1);\n"
            + "    am_light = vec4(gl_MultiTexCoord1.xy, 0.0, 1.0);\n"
            + "}\n"
            + "void amDecodeLand() {\n"
            + "    if (am_realOrigin.w != 0.0) { amDecodeReal(); return; }\n"
            + "    float side = floor(gl_MultiTexCoord0.w / 256.0);\n"
            + "    int kind = int(mod(gl_MultiTexCoord0.w, 256.0));\n"
            + "    int face = int(mod(side, 8.0));\n"
            + "    am_normal = face == 0 ? vec3(0,-1,0) : face == 1 ? vec3(0,1,0)\n"
            + "              : face == 2 ? vec3(0,0,-1) : face == 3 ? vec3(0,0,1)\n"
            + "              : face == 4 ? vec3(-1,0,0) : vec3(1,0,0);\n"
            + "    am_point = vec4(gl_Vertex.xyz + am_farOrigin.xyz, 1.0);\n"
            + "    am_base = gl_Color;\n"
            + "    am_mid = am_uv = vec4(am_white,0.0,1.0);\n"
            + "    am_block = vec4(am_farMaterial[kind], kind == 12 || kind == 11 ? 1.0 : 0.0, 0.0, 1.0);\n"
            + "    am_offset = vec4(0.0);\n"
            + "    if (kind >= 16) {\n"
            + "        int sprite = kind - 16;\n"
            + "        float corner = mod(side, 4.0);\n"
            + "        float right = step(2.0, corner);\n"
            + "        float bottom = step(1.0, abs(corner - 1.5));\n"
            + "        float shift = mod(floor(gl_MultiTexCoord0.x / 256.0), 256.0);\n"
            + "        vec2 offsets = vec2(floor(side / 8.0), floor(shift / 16.0)) / 15.0 - 0.5;\n"
            + "        if (sprite < 2) am_point.y += (mod(shift,16.0) / 15.0 - 1.0) * 0.2;\n"
            + "        float across = mix(-0.45, 0.45, right);\n"
            + "        am_point.xz += 0.5 + offsets * (sprite >= 12 ? 0.3 : 0.5)\n"
            + "                      + vec2(across, mod(side,8.0) < 4.0 ? across : -across);\n"
            + "        vec4 tile = am_plant[sprite];\n"
            + "        am_uv.xy = mix(tile.xy, tile.zw, vec2(right, bottom));\n"
            + "        am_mid.xy = (tile.xy + tile.zw) * 0.5;\n"
            + "        am_normal = vec3(0,1,0);\n"
            + "        am_offset.y = 64.0 * (bottom - 0.5);\n"
            + "    } else if (kind == 12) {\n"
            + "        am_point.y -= 1.0 / 9.0 + 0.001;\n"
            + "        am_mid.xy = am_uv.xy = (stillTile.xy + stillTile.zw) * 0.5;\n"
            + "        am_base = vec4(min(vec3(1.0), am_base.rgb / max(stillMean.rgb, vec3(1.0/255.0))), 1.0);\n"
            + "        am_normal = vec3(0,1,0);\n"
            + "    } else {\n"
            + "        float shade = face == 0 ? 0.5 : face == 1 ? 1.0 : face < 4 ? 0.8 : 0.64;\n"
            + "        am_base.rgb = min(vec3(1.0), am_base.rgb / mix(1.0, shade, am_directional));\n"
            + "    }\n"
            + "    am_axis = abs(am_normal.x) > 0.5 ? vec4(0,0,1,1) : vec4(1,0,0,1);\n"
            + "    float lights = gl_MultiTexCoord0.x;\n"
            + "    am_light = vec4(16.0 * mod(vec2(lights,floor(lights/16.0)),16.0),0.0,1.0);\n"
            + "}\n";

    // A whole sea tile is a single quad. Repeating its sprite in the fragment
    // shader keeps the same animation as real water without per-block vertices.
    private static final Pattern ATLAS = Pattern.compile("\\b(?:texture2D|texture)\\s*\\(\\s*(texture|tex|gtexture)\\s*,");
    private static final String LAKE =
              "varying vec2 am_lakePosition;\n"
            + "uniform vec4 am_lakeSprite, stillMean;\n"
            + "vec4 am_readWater(sampler2D source, vec2 uv, float bias){\n"
            + "    vec2 d = am_lakeSprite.zw - am_lakeSprite.xy;\n"
            + "    vec2 f = fract(am_lakePosition) - 0.5;\n"
            + "    vec2 st = uv + f * d;\n"
            + "    float footprint = max(length(dFdx(am_lakePosition)),length(dFdy(am_lakePosition)));\n"
            + "    float fade = smoothstep(0.65, 1.5, footprint);\n"
            + "#if __VERSION__ >= 130\n"
            + "    vec2 u = uv + am_lakePosition * d;\n"
            + "    vec4 texel = textureGrad(source, st, dFdx(u)*exp2(bias), dFdy(u)*exp2(bias));\n"
            + "#else\n"
            + "    vec4 texel = texture2D(source, st, bias - 8.0);\n"
            + "#endif\n"
            + "    return mix(texel,stillMean,fade);\n"
            + "}\n"
            + "vec4 am_readWater(sampler2D source, vec2 uv){return am_readWater(source,uv,0.0);}\n";

    static String source(String text, Stage stage, boolean water, boolean tile) {
        if (stage != Stage.VERTEX && (!water || stage != Stage.FRAGMENT)) return text;
        int version = text.indexOf('\n') + 1;
        String top = text.substring(0, version);
        String body = ENTRY.matcher(text.substring(version)).replaceAll("void amPackMain(");
        if (stage == Stage.FRAGMENT) {
            if (tile) body = LAKE + ATLAS.matcher(body).replaceAll("am_readWater($1,");
            return top + body + "\nuniform vec4 am_farOrigin;\nuniform float am_realClip;\n"
                    + "void main() { if (am_farOrigin.w < 0.0 && gl_FragCoord.w * (am_realClip - 0.025) > 1.0) discard; amPackMain(); }\n";
        }
        body = body.replaceAll("\\bftransform\\s*\\(\\s*\\)", "(gl_ModelViewProjectionMatrix * am_point)")
                .replaceAll("\\bgl_Vertex\\b", "am_point").replaceAll("\\bgl_Normal\\b", "am_normal")
                .replaceAll("\\bgl_Color\\b", "am_base").replaceAll("\\bgl_MultiTexCoord0\\b", "am_uv")
                .replaceAll("\\bgl_MultiTexCoord1\\b", "am_light");
        Matcher m = ATTRIBUTE.matcher(body);
        StringBuffer result = new StringBuffer(body.length() + 1024);
        while (m.find()) {
            String type = m.group(1), name = m.group(2);
            String value = name.equals("mc_Entity") ? "am_block" : name.equals("mc_midTexCoord") ? "am_mid"
                    : name.equals("at_tangent") ? "am_axis" : name.equals("at_midBlock") ? "am_offset" : "vec4(0.0)";
            m.appendReplacement(result, Matcher.quoteReplacement("\n#define " + name + " " + type + "(" + value + ")\n"));
        }
        m.appendTail(result);
        return top + (tile ? "varying vec2 am_lakePosition;\n" : "") + DECODE + result
                + "\nvoid main(){ amDecodeLand(); " + (tile ? "am_lakePosition=gl_Vertex.xz; " : "") + "amPackMain(); }\n";
    }

    static PackProgram merge(PackInfo info) throws java.io.IOException {
        PackInfo.Program p = new PackInfo.Program();
        p.name = "landDepth";
        p.sources.put(Stage.VERTEX, "#version 120\n"
                + "void main(){ gl_TexCoord[0]=gl_MultiTexCoord0; gl_Position=vec4(gl_Vertex.xy*2.-1.,0.,1.); }\n");
        p.sources.put(Stage.FRAGMENT, "#version 120\n"
                + "uniform sampler2D amNear,amFar;\n"
                + "void main(){ vec2 uv=gl_TexCoord[0].xy; if(texture2D(amNear,uv).r<1.)discard;"
                + "gl_FragDepth=texture2D(amFar,uv).r; gl_FragColor=vec4(0.); }\n");
        return new PackProgram(info.pack, p);
    }

    private final FloatBuffer ids = Buffers.floats(40);
    private float u, v;
    private float[] lake;

    void stitch(Map<String,float[]> regions, PackMaterials materials) {
        float[] snow = null;
        lake = null;
        for (Map.Entry<String,float[]> e : regions.entrySet()) {
            String key = e.getKey();
            if (key.equals("snow") || key.equals("minecraft:blocks/snow") || key.equals("blocks/snow")) {
                snow = e.getValue();
            } else if (key.equals("water_still") || key.endsWith("/water_still")) {
                lake = e.getValue();
            }
        }
        if (snow != null) {
            u = (snow[0] + snow[2]) * .5f;
            v = (snow[1] + snow[3]) * .5f;
        }
        ids.clear();
        for (String block : new String[]{"stone", "leaves_oak", "stone", "log_oak", "stone", "dirt", "stone", "stone",
                "snow", "sand", "hardened_clay", "lava_still", "water_still", "grass_top", "stone", "glowstone",
                "tallgrass", "fern", "flower_rose", "flower_blue_orchid", "flower_allium", "flower_houstonia",
                "flower_tulip_red", "flower_tulip_orange", "flower_tulip_white", "flower_tulip_pink", "flower_oxeye_daisy", "flower_dandelion"})
            ids.put(materials.resolve(block) & 65535);
        while (ids.hasRemaining()) ids.put(materials.resolve("double_plant") & 65535);
        ids.flip();
    }

    int bind(PackProgram p, float originalFar, PackInfo info) {
        int origin = glGetUniformLocation(p.id, "am_farOrigin");
        if (origin < 0) throw new IllegalStateException("No distant origin for " + p.name);
        glUniform1(glGetUniformLocation(p.id, "am_farMaterial[0]"), ids);
        glUniform2f(glGetUniformLocation(p.id, "am_white"), u, v);
        if (lake != null) glUniform4f(glGetUniformLocation(p.id, "am_lakeSprite"), lake[0], lake[1], lake[2], lake[3]);
        glUniform1f(glGetUniformLocation(p.id, "am_realClip"), originalFar);
        glUniform1f(glGetUniformLocation(p.id, "am_directional"), info.oldLighting ? 0 : 1);
        return origin;
    }
}
