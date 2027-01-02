package rip.antimatter.shaders.fast;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Writes the GLSL the engine runs for a native pack: one program per plan step (the pass functions of a fused chain
 * stitched into one main) and the gbuffers programs of the terrain roles around the pack's material function. Pure
 * strings, no GL. docs/FORMAT.md describes what a pack sees.
 */
public final class Codegen {
    private Codegen() {
    }

    /** The per-frame values every native program reads, one std140 block (uploaded once per frame, bound once). */
    public static final String FRAME_BLOCK = """
            layout(std140) uniform AmFrame {
                mat4 am_proj;
                mat4 am_projInv;
                mat4 am_view;
                mat4 am_viewInv;
                mat4 am_prevViewProj;
                mat4 am_shadowMatrix;
                vec4 am_sunDir;
                vec4 am_sunView;
                vec4 am_sunScreen;
                vec4 am_fogColor;
                vec4 am_skyColor;
                vec4 am_screen;
                vec4 am_time;
                vec4 am_weather;
                vec4 am_camera;
                vec4 am_cameraDelta;
                vec4 am_eye;
                vec4 am_sunColor;
                vec4 am_shadowInfo;
                ivec4 am_state;
            };
            """;
    /** Bytes of {@link #FRAME_BLOCK}: 6 mat4, 13 vec4, 1 ivec4. */
    public static final int FRAME_BYTES = 6 * 64 + 13 * 16 + 16;

    static final String HELPERS = """
            #define AM_SOLID 0
            #define AM_CUTOUT 1
            #define AM_TRANSLUCENT 2
            #define AM_TRIPWIRE 3
            float am_luma(vec3 c) { return dot(c, vec3(0.2126, 0.7152, 0.0722)); }
            vec3 am_viewPos(vec2 uv, float depth) {
                vec4 p = am_projInv * vec4(vec3(uv, depth) * 2.0 - 1.0, 1.0);
                return p.xyz / p.w;
            }
            vec3 am_playerPos(vec2 uv, float depth) { return (am_viewInv * vec4(am_viewPos(uv, depth), 1.0)).xyz; }
            float am_linearDepth(float depth) {
                float z = depth * 2.0 - 1.0;
                return -(am_projInv[2][2] * z + am_projInv[3][2]) / (am_projInv[2][3] * z + am_projInv[3][3]);
            }
            vec3 am_viewDir(vec2 uv) {
                return normalize(vec3((uv * 2.0 - 1.0) * vec2(am_projInv[0][0], am_projInv[1][1]), -1.0));
            }
            vec2 am_octEncode(vec3 n) {
                n /= abs(n.x) + abs(n.y) + abs(n.z);
                vec2 e = n.z >= 0.0 ? n.xy : (1.0 - abs(n.yx)) * vec2(n.x >= 0.0 ? 1.0 : -1.0, n.y >= 0.0 ? 1.0 : -1.0);
                return e * 0.5 + 0.5;
            }
            vec3 am_octDecode(vec2 e) {
                e = e * 2.0 - 1.0;
                vec3 n = vec3(e, 1.0 - abs(e.x) - abs(e.y));
                float t = max(-n.z, 0.0);
                n.xy += vec2(n.x >= 0.0 ? -t : t, n.y >= 0.0 ? -t : t);
                return normalize(n);
            }
            """;

    private static final Pattern RUN = Pattern.compile("\\bvec4\\s+run\\s*\\(\\s*(void\\s*)?\\)");
    private static final Pattern RUN_COMPUTE = Pattern.compile("\\bvoid\\s+run\\s*\\(\\s*(void\\s*)?\\)");

    static boolean declaresRun(String src) {
        return RUN.matcher(src).find();
    }

    /** True unless the source reads this input anywhere but at its own pixel (AM_SAMPLE, AM_FETCH). */
    static boolean pointwise(String src, String glslName) {
        Pattern p = Pattern.compile("\\bAM_(SAMPLE|FETCH|UPSAMPLE)\\s*\\(\\s*" + Pattern.quote(glslName) + "\\s*[,)]");
        return !p.matcher(src).find();
    }

    // ------------------------------------------------------------------------------------------ AM_ macro calls

    /** One AM_XXX(name, args...) call in a source. */
    record Call(String macro, String name, String rest) {
    }

    interface Rewriter {
        String apply(Call c);
    }

    private static final Pattern MACRO = Pattern.compile("\\bAM_(LOAD|SAMPLE|FETCH|SIZE|HAS|STORE|UPSAMPLE)\\s*\\(");

    /** Replaces every AM_LOAD / AM_SAMPLE / AM_FETCH / AM_SIZE / AM_HAS / AM_STORE call (nesting allowed in the arguments). */
    static String rewrite(String src, Rewriter f) {
        StringBuilder out = new StringBuilder();
        int pos = 0;
        Matcher m = MACRO.matcher(src);
        while (m.find(pos)) {
            out.append(src, pos, m.start());
            int open = m.end() - 1;
            int depth = 0;
            int close = -1;
            for (int i = open; i < src.length(); i++) {
                char c = src.charAt(i);
                if (c == '(') {
                    depth++;
                } else if (c == ')') {
                    if (--depth == 0) {
                        close = i;
                        break;
                    }
                }
            }
            if (close < 0) {
                out.append(src.substring(m.start()));
                return out.toString();
            }
            String args = src.substring(open + 1, close);
            // first top level argument is the value name
            int comma = topLevelComma(args);
            String name = (comma < 0 ? args : args.substring(0, comma)).trim();
            String rest = comma < 0 ? "" : rewrite(args.substring(comma + 1), f).trim();
            out.append(f.apply(new Call(m.group(1), name, rest)));
            pos = close + 1;
        }
        out.append(src.substring(pos));
        return out.toString();
    }

    private static int topLevelComma(String s) {
        int depth = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '(' || c == '[') {
                depth++;
            } else if (c == ')' || c == ']') {
                depth--;
            } else if (c == ',' && depth == 0) {
                return i;
            }
        }
        return -1;
    }

    // ------------------------------------------------------------------------------------------ pass programs

    /** A generated pass program: sources, and the sampler names it declares (in unit order). */
    public record Program(String vsh, String fsh, String csh, List<String> samplers, List<String> samplerValues) {
    }

    /**
     * What the material and the passes declare to read the pack's frame texture: am_frame(ivec2) exact, and
     * am_frameSample(vec2) filtered (lookup tables). AM_FRAME is defined when the pack has a frame program.
     */
    static String frameReader(FastPack pack) {
        if (pack.frame == null) {
            return "";
        }
        return "#define AM_FRAME 1\nuniform sampler2D am_packFrame;\n"
                + "vec4 am_frame(ivec2 p) { return texelFetch(am_packFrame, p, 0); }\n"
                + "vec4 am_frameSample(vec2 uv) { return texture(am_packFrame, uv); }\n";
    }

    /** The frame program: frameValue(ivec2) for each texel of the frame texture (AM_FRAME_PROGRAM defined). */
    public static String frameFsh(FastPack pack, String version) {
        StringBuilder sb = new StringBuilder(version).append('\n');
        sb.append("#define AM_FRAME_PROGRAM 1\n");
        for (Map.Entry<String, String> d : pack.defines.entrySet()) {
            sb.append("#define ").append(d.getKey()).append(' ').append(d.getValue()).append('\n');
        }
        sb.append(FRAME_BLOCK).append(HELPERS);
        sb.append("#line 1\n").append(pack.frameSource());
        sb.append(version.contains("330") ? "layout(location = 0) out vec4 am_out;\n" : "out vec4 am_out;\n");
        sb.append("void main() {\n    am_out = frameValue(ivec2(gl_FragCoord.xy));\n}\n");
        return sb.toString();
    }

    /**
     * The sky program's vertex stage: vanilla's sky geometry (position only) with vanilla's matrices; the fragment
     * stage gets the direction in view space.
     */
    public static String skyVsh(String version) {
        return version + "\n" + """
                in vec3 Position;
                uniform mat4 ModelViewMat;
                uniform mat4 ProjMat;
                out vec3 am_vDir;
                void main() {
                    vec4 v = ModelViewMat * vec4(Position, 1.0);
                    gl_Position = ProjMat * v;
                    am_vDir = v.xyz;
                }
                """;
    }

    /** The sky program: the pack's {@code vec4 sky(vec3 dir)} with the player space view direction (AM_SKY defined). */
    public static String skyFsh(FastPack pack, String version) {
        StringBuilder sb = new StringBuilder(version).append('\n');
        sb.append("#define AM_SKY 1\n");
        for (Map.Entry<String, String> d : pack.defines.entrySet()) {
            sb.append("#define ").append(d.getKey()).append(' ').append(d.getValue()).append('\n');
        }
        sb.append("uniform vec4 FogColor;\n");
        sb.append(FRAME_BLOCK).append(frameReader(pack)).append(HELPERS);
        sb.append("in vec3 am_vDir;\n");
        sb.append(version.contains("330") ? "layout(location = 0) out vec4 am_out;\n" : "out vec4 am_out;\n");
        sb.append("#line 1\n").append(pack.skySource());
        sb.append("void main() {\n    am_out = sky(normalize(mat3(am_viewInv) * am_vDir));\n}\n");
        return sb.toString();
    }

    /** The clouds program's vertex stage: vanilla's cloud mesh (position, texture, colour, normal). */
    public static String cloudsVsh(String version) {
        return version + "\n" + """
                in vec3 Position;
                in vec2 UV0;
                in vec4 Color;
                in vec3 Normal;
                uniform mat4 ModelViewMat;
                uniform mat4 ProjMat;
                out vec3 am_vView;
                out vec2 am_vUv;
                out vec4 am_vColor;
                out vec3 am_vNormal;
                void main() {
                    vec4 v = ModelViewMat * vec4(Position, 1.0);
                    gl_Position = ProjMat * v;
                    am_vView = v.xyz;
                    am_vUv = UV0;
                    am_vColor = Color;
                    am_vNormal = Normal;
                }
                """;
    }

    /**
     * The clouds program: vanilla's texel and alpha test, then the pack's {@code vec4 clouds(vec3 pos, vec3 normal,
     * vec4 color)} with the player space position, the face normal and vanilla's colour (AM_CLOUDS defined).
     */
    public static String cloudsFsh(FastPack pack, String version) {
        StringBuilder sb = new StringBuilder(version).append('\n');
        sb.append("#define AM_CLOUDS 1\n");
        for (Map.Entry<String, String> d : pack.defines.entrySet()) {
            sb.append("#define ").append(d.getKey()).append(' ').append(d.getValue()).append('\n');
        }
        sb.append("uniform sampler2D Sampler0;\nuniform vec4 ColorModulator;\nuniform vec4 FogColor;\n");
        sb.append(FRAME_BLOCK).append(frameReader(pack)).append(HELPERS);
        sb.append("in vec3 am_vView;\nin vec2 am_vUv;\nin vec4 am_vColor;\nin vec3 am_vNormal;\n");
        sb.append(version.contains("330") ? "layout(location = 0) out vec4 am_out;\n" : "out vec4 am_out;\n");
        sb.append("#line 1\n").append(pack.cloudsSource());
        sb.append("""
                void main() {
                    vec4 c = texture(Sampler0, am_vUv) * am_vColor * ColorModulator;
                    if (c.a < 0.1) discard;
                    am_out = clouds(mat3(am_viewInv) * am_vView, normalize(am_vNormal), c);
                }
                """);
        return sb.toString();
    }

    /** The full screen triangle every fragment pass uses (no vertex buffer: gl_VertexID). */
    public static String fullscreenVsh(String version) {
        return version + "\n"
                + "void main() {\n"
                + "    vec2 p = vec2(float((gl_VertexID << 1) & 2), float(gl_VertexID & 2));\n"
                + "    gl_Position = vec4(p * 2.0 - 1.0, 0.0, 1.0);\n"
                + "}\n";
    }

    /**
     * The program of one plan step. {@code version}: "#version 330 core" or "#version 150" for fragment steps.
     */
    public static Program step(FastPack pack, Plan plan, Plan.Step st, String version) {
        StringBuilder head = new StringBuilder();
        boolean compute = st.compute();
        FastPack.Pass first = st.members.get(0);
        head.append(compute ? "#version 430 core\n" : version + "\n");
        head.append("#define AM_LEVEL ").append(plan.level).append('\n');
        head.append(compute ? "#define AM_COMPUTE 1\n" : "#define AM_FRAGMENT 1\n");
        for (int c = 0; c < FastPack.CONDITIONS.size(); c++) {
            head.append("#define AM_").append(FastPack.CONDITIONS.get(c).toUpperCase(Locale.ROOT)).append(' ')
                    .append((plan.conditions >> c) & 1).append('\n');
        }
        for (Map.Entry<String, String> d : pack.defines.entrySet()) {
            head.append("#define ").append(d.getKey()).append(' ').append(d.getValue()).append('\n');
        }
        if (compute) {
            head.append("layout(local_size_x = ").append(first.workgroup[0]).append(", local_size_y = ").append(first.workgroup[1]).append(") in;\n");
        }
        head.append(FRAME_BLOCK);
        head.append("uniform vec4 am_target;\nuniform float am_reset;\n");
        List<String> samplers = new ArrayList<>();
        List<String> values = new ArrayList<>();
        for (Map.Entry<String, Plan.Binding> e : st.inputs.entrySet()) {
            head.append("uniform sampler2D am_t_").append(e.getKey()).append(";\n");
            samplers.add("am_t_" + e.getKey());
            values.add(e.getKey());
        }
        if (compute) {
            head.append("layout(").append(imageFormat(first.format)).append(") uniform writeonly image2D am_image;\n");
        }
        if (pack.frame != null && !compute) {
            samplers.add("am_packFrame");
            values.add("am_packFrame");
        }
        head.append(compute ? "" : frameReader(pack));
        head.append(HELPERS);
        head.append("vec2 am_uv;\n");
        for (String v : st.internal) {
            head.append("vec4 am_v_").append(v).append(";\n");
        }
        Set<String> seen = new HashSet<>();
        Set<String> upsample = new java.util.LinkedHashSet<>();
        StringBuilder body = new StringBuilder();
        Set<String> inside = new HashSet<>();
        StringBuilder main = new StringBuilder();
        for (int k = 0; k < st.members.size(); k++) {
            FastPack.Pass p = st.members.get(k);
            for (Map.Entry<String, String> d : p.defines.entrySet()) {
                body.append("#define ").append(d.getKey()).append(' ').append(d.getValue()).append('\n');
            }
            String src = pack.expand(compute ? p.compute : p.fragment, seen);
            Set<String> insideNow = new HashSet<>(inside);
            final boolean comp = compute;
            src = rewrite(src, c -> expandCall(c, p, st, plan, insideNow, comp, upsample));
            if (compute) {
                src = RUN_COMPUTE.matcher(src).replaceFirst("void am_run_0()");
            } else {
                src = RUN.matcher(src).replaceFirst("vec4 am_run_" + k + "()");
            }
            body.append("#line 1\n").append(src);
            for (String d : p.defines.keySet()) {
                body.append("#undef ").append(d).append('\n');
            }
            if (compute) {
                main.append("    am_run_0();\n");
            } else if (k < st.members.size() - 1) {
                main.append("    am_v_").append(p.out).append(" = am_run_").append(k).append("();\n");
            } else {
                main.append("    am_out = am_run_").append(k).append("();\n");
            }
            inside.add(p.out);
        }
        StringBuilder full = new StringBuilder(head);
        for (String key : upsample) {
            full.append(upsampleHelper(key, compute));
        }
        full.append(body);
        if (compute) {
            // every invocation runs run(), also past the edge: passes with shared memory need all of them at barriers
            full.append("void main() {\n    am_uv = (vec2(gl_GlobalInvocationID.xy) + 0.5) * am_target.zw;\n").append(main).append("}\n");
            return new Program(null, null, full.toString(), samplers, values);
        }
        full.append(version.contains("330") ? "layout(location = 0) out vec4 am_out;\n" : "out vec4 am_out;\n");
        full.append("void main() {\n    am_uv = gl_FragCoord.xy * am_target.zw;\n").append(main).append("}\n");
        return new Program(fullscreenVsh(version), full.toString(), null, samplers, values);
    }

    /**
     * Depth aware upsample of a lower resolution value: the four texels around this pixel, each weighted by the
     * bilinear weight and by how close the depth it was computed at (the full resolution depth at its center, what
     * AM_LOAD(depth) gave the low resolution pass) is to this pixel's depth. Edges keep the side they belong to.
     */
    static String upsampleHelper(String key, boolean compute) {
        String pixel = compute ? "ivec2(gl_GlobalInvocationID.xy)" : "ivec2(gl_FragCoord.xy)";
        return "vec4 am_up_" + key + "() {\n"
                + "    ivec2 lsz = textureSize(am_t_" + key + ", 0);\n"
                + "    vec2 p = am_uv * vec2(lsz) - 0.5;\n"
                + "    ivec2 i0 = ivec2(floor(p));\n"
                + "    vec2 f = p - vec2(i0);\n"
                + "    float dc = am_linearDepth(texelFetch(am_t_depth, " + pixel + ", 0).r);\n"
                + "    vec4 acc = vec4(0.0);\n"
                + "    float wsum = 0.0;\n"
                + "    for (int k = 0; k < 4; k++) {\n"
                + "        ivec2 o = ivec2(k & 1, k >> 1);\n"
                + "        ivec2 q = clamp(i0 + o, ivec2(0), lsz - 1);\n"
                + "        vec2 uq = (vec2(q) + 0.5) / vec2(lsz);\n"
                + "        float dq = am_linearDepth(texelFetch(am_t_depth, ivec2(uq * am_screen.xy), 0).r);\n"
                + "        float wb = (o.x == 1 ? f.x : 1.0 - f.x) * (o.y == 1 ? f.y : 1.0 - f.y);\n"
                + "        float w = wb / (1e-3 + abs(dq - dc) / max(dc, 0.05));\n"
                + "        acc += texelFetch(am_t_" + key + ", q, 0) * w;\n"
                + "        wsum += w;\n"
                + "    }\n"
                + "    return wsum > 1e-6 ? acc / wsum : texture(am_t_" + key + ", am_uv);\n"
                + "}\n";
    }

    private static String expandCall(Call c, FastPack.Pass p, Plan.Step st, Plan plan, Set<String> inside, boolean compute, Set<String> upsample) {
        String n = c.name();
        if (c.macro().equals("STORE")) {
            return "imageStore(am_image, " + n + (c.rest().isEmpty() ? "" : ", " + c.rest()) + ")";
        }
        FastPack.Input input = null;
        for (FastPack.Input in : p.inputs) {
            if (in.glsl().equals(n)) {
                input = in;
                break;
            }
        }
        if (input == null) {
            // not an input of this pass: leave a readable compile error
            return "am_not_an_input_" + n;
        }
        String key = input.key();
        if (c.macro().equals("HAS")) {
            return st.absent.contains(key) ? "0" : "1";
        }
        if (st.absent.contains(key)) {
            return c.macro().equals("SIZE") ? "vec2(1.0)" : "vec4(0.0)";
        }
        if (!input.prev() && inside.contains(key)) {
            return "am_v_" + key; // fused: computed by an earlier member of this step (AM_LOAD only, the planner made sure)
        }
        Plan.Binding b = st.inputs.get(key);
        String t = "am_t_" + key;
        if (c.macro().equals("UPSAMPLE")) {
            upsample.add(key);
            return "am_up_" + key + "()";
        }
        boolean depth = b.builtin() != null && FastPack.DEPTHS.contains(b.builtin());
        boolean same = sameSize(b, plan, p);
        String pixel = compute ? "ivec2(gl_GlobalInvocationID.xy)" : "ivec2(gl_FragCoord.xy)";
        String px = depth ? ".rrrr" : "";
        return switch (c.macro()) {
            case "LOAD" -> same && !ofSun(b) ? "texelFetch(" + t + ", " + pixel + ", 0)" + px
                    : ofSun(b) ? "texture(" + t + ", am_uv).rrrr"
                    : depth ? "texelFetch(" + t + ", ivec2(am_uv * am_screen.xy), 0).rrrr" : "texture(" + t + ", am_uv)";
            case "SAMPLE" -> "texture(" + t + ", " + c.rest() + ")" + px;
            case "FETCH" -> "texelFetch(" + t + ", " + c.rest() + ", 0)" + px;
            case "SIZE" -> "vec2(textureSize(" + t + ", 0))";
            default -> throw new IllegalStateException(c.macro());
        };
    }

    private static boolean ofSun(Plan.Binding b) {
        return b.builtin() != null && b.builtin().startsWith("shadow");
    }

    private static boolean sameSize(Plan.Binding b, Plan plan, FastPack.Pass p) {
        if (ofSun(b)) {
            return false;
        }
        if (b.builtin() != null) {
            return p.scale == 1f && p.width == 0;
        }
        Plan.Slot s = plan.slots.get(b.slot());
        return s.scale() == p.scale && s.width() == p.width && s.height() == p.height;
    }

    static String imageFormat(String f) {
        return switch (f) {
            case "RGBA8" -> "rgba8";
            case "RGB10_A2" -> "rgb10_a2";
            case "RGBA16F" -> "rgba16f";
            case "RGBA16" -> "rgba16";
            case "R11F_G11F_B10F" -> "r11f_g11f_b10f";
            case "RG16F" -> "rg16f";
            case "RG16" -> "rg16";
            case "RG8" -> "rg8";
            case "R8" -> "r8";
            case "R16F" -> "r16f";
            case "R32F" -> "r32f";
            case "RG32F" -> "rg32f";
            case "RGBA32F" -> "rgba32f";
            default -> throw new IllegalArgumentException("no image format for " + f);
        };
    }

    // ------------------------------------------------------------------------------------------ gbuffers programs

    /** A terrain role: its alpha test (vanilla's cutoffs) and role id. */
    public record Role(String name, int id, float alphaRef) {
    }

    public static final List<Role> ROLES = List.of(
            new Role("solid", 0, -1f),
            new Role("cutout_mipped", 1, 0.5f),
            new Role("cutout", 1, 0.1f),
            new Role("translucent", 2, -1f),
            new Role("tripwire", 3, 0.1f));

    /**
     * The vertex shader of a terrain role. It reads no Normal and reads UV2 only through minecraft_sample_lightmap with
     * vanilla's clamp, so Antimatter keeps its compact 28 byte vertices (the face normal comes from derivatives).
     * Exactly one plain {@code uniform vec3 ChunkOffset;}: the line Antimatter's terrain store patches.
     */
    public static String gbuffersVsh(String version) {
        return gbuffersVsh(version, null);
    }

    /**
     * As above, with the pack's vertex stage ({@code vertexSource} defines {@code vec4 vertexStage(AmVertex v)}): its
     * result reaches the material as {@code s.vary}, interpolated. Work that only depends on the vertex (fog amount,
     * light strengths) runs once per vertex instead of once per pixel.
     */
    public static String gbuffersVsh(String version, String vertexSource) {
        return gbuffersVsh(version, vertexSource, false);
    }

    /**
     * {@code ext}: the pack reads block ids or light emission, which Antimatter's extended terrain vertex carries at
     * fixed locations (ShaderBridge.EXT_ENTITY, EXT_MID_BLOCK; read as the GL default 0 where a draw has none).
     */
    public static String gbuffersVsh(String version, String vertexSource, boolean ext) {
        String extIn = !ext ? "" : "layout(location = 9) in vec2 am_extEntity;\nlayout(location = 12) in vec4 am_extMidBlock;\n"
                + "flat out int am_vBlockId;\nout float am_vEmission;\n";
        String extMain = !ext ? "" : "    am_vBlockId = max(int(am_extEntity.x + 0.5) - 1, 0);\n    am_vEmission = am_extMidBlock.w / 15.0;\n";
        String stage = vertexSource == null ? "" : "uniform float FogStart;\nuniform float FogEnd;\nuniform vec4 FogColor;\nuniform int FogShape;\n"
                + FRAME_BLOCK + HELPERS + """
                struct AmVertex {
                    vec3 pos;
                    vec4 color;
                    vec4 lightmap;
                    vec2 light;
                    float dist;
                };
                out vec4 am_vVary;
                """ + "#line 1\n" + vertexSource;
        String call = vertexSource == null ? "" : """
                    AmVertex v;
                    v.pos = pos;
                    v.color = Color;
                    v.lightmap = am_vLight;
                    v.light = am_vLm;
                    v.dist = FogShape == 0 ? length(pos) : max(length(pos.xz), abs(pos.y));
                    am_vVary = vertexStage(v);
                """;
        return version + "\n" + """
                in vec3 Position;
                in vec4 Color;
                in vec2 UV0;
                in ivec2 UV2;
                uniform sampler2D Sampler2;
                uniform mat4 ModelViewMat;
                uniform mat4 ProjMat;
                uniform vec3 ChunkOffset;
                out vec4 am_vColor;
                out vec4 am_vLight;
                out vec2 am_vUv;
                out vec2 am_vLm;
                out vec3 am_vPos;
                vec2 am_lightCoord;
                vec4 minecraft_sample_lightmap(sampler2D lightMap, ivec2 uv) {
                    am_lightCoord = clamp(uv / 256.0, vec2(0.5 / 16.0), vec2(15.5 / 16.0));
                    return texture(lightMap, am_lightCoord);
                }
                """ + extIn + stage + """
                void main() {
                    vec3 pos = Position + ChunkOffset;
                    gl_Position = ProjMat * ModelViewMat * vec4(pos, 1.0);
                    am_vLight = minecraft_sample_lightmap(Sampler2, UV2);
                    am_vLm = clamp((am_lightCoord - 0.5 / 16.0) * (16.0 / 15.0), 0.0, 1.0);
                    am_vColor = Color;
                    am_vUv = UV0;
                    am_vPos = pos;
                """ + call + extMain + "}\n";
    }

    /**
     * A native pack's shadow map: position only, UV0 for the alpha test. It never reads UV2; vanilla's light clamp is
     * there (unused, dropped by the compiler) because Antimatter's compact vertex check looks for it in every live
     * vertex source before it keeps 28 byte vertices.
     */
    public static String shadowVsh(String version) {
        return version + "\n" + """
                in vec3 Position;
                in vec2 UV0;
                vec2 am_lightCoord(ivec2 uv) {
                    return clamp(uv / 256.0, vec2(0.5 / 16.0), vec2(15.5 / 16.0));
                }
                uniform mat4 ModelViewMat;
                uniform mat4 ProjMat;
                uniform vec3 ChunkOffset;
                out vec2 am_vUv;
                void main() {
                    gl_Position = ProjMat * ModelViewMat * vec4(Position + ChunkOffset, 1.0);
                    am_vUv = UV0;
                }
                """;
    }

    /** Depth only; {@code alpha} at or above 0: cutout texels under it cast no shadow. */
    public static String shadowFsh(String version, float alpha) {
        String test = alpha < 0 ? "" : "    if (texture(Sampler0, am_vUv).a < " + alpha + ") discard;\n";
        return version + "\n" + "uniform sampler2D Sampler0;\nin vec2 am_vUv;\nvoid main() {\n" + test + "}\n";
    }

    private static final Pattern SHADE_SIGNATURE = Pattern.compile("\\bvec4\\s+shade\\s*\\(\\s*(in\\s+|inout\\s+)?AmSurface\\b");

    /** Vanilla's look (lightmap times color, linear fog): the material of a pack that names none. */
    static final String VANILLA_MATERIAL = """
            vec4 shade(AmSurface s) {
                vec4 c = s.albedo * s.lightmap;
                return am_vanillaFog(c, s.dist);
            }
            """;

    /** The fragment shader of a terrain role around the pack's material (or vanilla's). */
    public static String gbuffersFsh(FastPack pack, Role role, String version, boolean mrt) {
        return gbuffersFsh(pack, role, version, mrt, true);
    }

    /** {@code material} false: vanilla's look through the same program shape (to compare a material's cost). */
    public static String gbuffersFsh(FastPack pack, Role role, String version, boolean mrt, boolean material) {
        return gbuffersFsh(pack, role, version, mrt, material, material && pack.materialVertex != null);
    }

    /** {@code vary}: the material's vertex stage runs (AM_VARY), so the fragment reads s.vary from it. */
    public static String gbuffersFsh(FastPack pack, Role role, String version, boolean mrt, boolean material, boolean vary) {
        return gbuffersFsh(pack, role, version, mrt, material, vary, false);
    }

    /** {@code ext}: block id and emission come from the vertex (see {@link #gbuffersVsh(String, String, boolean)}). */
    public static String gbuffersFsh(FastPack pack, Role role, String version, boolean mrt, boolean material, boolean vary, boolean ext) {
        StringBuilder sb = new StringBuilder();
        sb.append(version).append('\n');
        sb.append("#define AM_ROLE ").append(role.id()).append('\n');
        sb.append("#define AM_GBUFFERS 1\n");
        if (vary) {
            sb.append("#define AM_VARY 1\n");
        }
        if (ext) {
            sb.append("#define AM_EXT 1\n");
        }
        for (Map.Entry<String, String> d : pack.defines.entrySet()) {
            sb.append("#define ").append(d.getKey()).append(' ').append(d.getValue()).append('\n');
        }
        sb.append("""
                uniform sampler2D Sampler0;
                uniform vec4 ColorModulator;
                uniform float FogStart;
                uniform float FogEnd;
                uniform vec4 FogColor;
                uniform int FogShape;
                uniform sampler2D am_normals;
                uniform sampler2D am_specular;
                uniform sampler2DShadow am_shadowMap;
                """);
        sb.append(FRAME_BLOCK);
        sb.append(frameReader(pack));
        sb.append(HELPERS);
        sb.append("""
                in vec4 am_vColor;
                in vec4 am_vLight;
                in vec2 am_vUv;
                in vec2 am_vLm;
                in vec3 am_vPos;
                #ifdef AM_VARY
                in vec4 am_vVary;
                #endif
                #ifdef AM_EXT
                flat in int am_vBlockId;
                in float am_vEmission;
                #endif
                struct AmSurface {
                    vec4 albedo;
                    vec4 tint;
                    vec4 lightmap;
                    vec2 light;
                    vec3 pos;
                    vec3 normal;
                    float dist;
                    int role;
                    float emission;
                    vec4 vary;
                    vec3 tangent;
                    vec3 bitangent;
                    vec2 uv;
                    int id;
                    int blockId;
                    float vertexEmission;
                    float grain;
                };
                // the resource pack's normal and specular maps at this texel (labPBR layout; flat and zero without them)
                vec4 am_normalMap(AmSurface s) { return texture(am_normals, s.uv); }
                vec4 am_specularMap(AmSurface s) { return texture(am_specular, s.uv); }
                // a normal map texel to a player space normal through the surface's tangent frame
                vec3 am_mapNormal(AmSurface s, vec4 texel) {
                    vec2 xy = texel.xy * 2.0 - 1.0;
                    vec3 t = vec3(xy, sqrt(max(1.0 - dot(xy, xy), 0.0)));
                    return normalize(s.tangent * t.x + s.bitangent * t.y + s.normal * t.z);
                }
                // sunlight visibility 0..1 at a player space point from the sun's shadow map: 4 hardware compare taps
                // `spread` texels from the point (wider is softer); 1 without a map. No acne at any light angle: the point
                // moves off its face by about a texel (more where the face turns from the light and where one screen pixel
                // covers more of the map), each tap compares against the face's own depth there (the receiver plane's
                // slope across the map, from the face normal), less the slope inside one bilinear footprint.
                // `normal` is the geometric face normal (not a normal mapped one).
                float am_shadow(vec3 pos, vec3 normal, float spread) {
                    if (am_shadowInfo.x < 0.5) return 1.0;
                    // the map's axes in player space (rows of its linear part); the light looks along +z
                    vec3 ax = vec3(am_shadowMatrix[0].x, am_shadowMatrix[1].x, am_shadowMatrix[2].x);
                    vec3 ay = vec3(am_shadowMatrix[0].y, am_shadowMatrix[1].y, am_shadowMatrix[2].y);
                    vec3 az = vec3(am_shadowMatrix[0].z, am_shadowMatrix[1].z, am_shadowMatrix[2].z);
                    float xx = dot(ax, ax);
                    float zz = dot(az, az);
                    float texel = 2.0 * am_shadowInfo.y * am_shadowInfo.z;
                    float cosT = -dot(normal, az) * inversesqrt(zz);
                    float sinT = sqrt(max(1.0 - cosT * cosT, 0.0));
                    float off = texel * (0.4 + 0.25 * spread + 0.5 * sinT) + 0.0012 * length(pos);
                    vec4 c = am_shadowMatrix * vec4(pos + normal * off, 1.0);
                    vec3 q = c.xyz / c.w * 0.5 + 0.5;
                    if (any(lessThan(q, vec3(0.0))) || any(greaterThan(q, vec3(1.0)))) return 1.0;
                    // depth change per uv along the face (map space normal: the inverse transpose of the map's rows)
                    vec3 nq = vec3(dot(ax, normal) / xx, dot(ay, normal) / dot(ay, ay), dot(az, normal) / zz);
                    float lim = 6.0 * sqrt(zz / xx); // slopes up to 80 degrees from the light
                    vec2 slope = clamp(-nq.xy / (abs(nq.z) > 1e-9 ? nq.z : 1e-9), vec2(-lim), vec2(lim));
                    float t = am_shadowInfo.y * spread;
                    float z = q.z - (abs(slope.x) + abs(slope.y)) * am_shadowInfo.y - 4e-5;
                    vec2 a = vec2(t, t);
                    vec2 b = vec2(t, -t);
                    return 0.25 * (texture(am_shadowMap, vec3(q.xy - a, z - dot(slope, a))) + texture(am_shadowMap, vec3(q.xy + a, z + dot(slope, a)))
                                 + texture(am_shadowMap, vec3(q.xy - b, z - dot(slope, b))) + texture(am_shadowMap, vec3(q.xy + b, z + dot(slope, b))));
                }
                float am_shadow(vec3 pos, vec3 normal) {
                    return am_shadow(pos, normal, 0.75);
                }
                vec4 am_vanillaFog(vec4 c, float dist) {
                    if (dist <= FogStart) return c;
                    float f = dist < FogEnd ? smoothstep(FogStart, FogEnd, dist) : 1.0;
                    return vec4(mix(c.rgb, FogColor.rgb, f * FogColor.a), c.a);
                }
                """);
        sb.append(mrt ? "layout(location = 0) out vec4 am_color;\nlayout(location = 1) out vec4 am_normal;\nlayout(location = 2) out vec4 am_material;\n"
                : "out vec4 am_color;\n");
        sb.append("#line 1\n");
        String mat = pack.material != null && material ? pack.expand(pack.material, new HashSet<>()) : VANILLA_MATERIAL;
        // the material gets the surface by reference: what it sets (id, emission, a mapped normal) reaches the G-buffer
        sb.append(SHADE_SIGNATURE.matcher(mat).replaceAll("vec4 shade(inout AmSurface"));
        sb.append("void main() {\n");
        sb.append("    AmSurface s;\n");
        sb.append("    s.tint = am_vColor;\n");
        sb.append("    s.albedo = texture(Sampler0, am_vUv);\n    s.grain = s.albedo.g;\n    s.albedo *= am_vColor * ColorModulator;\n");
        if (role.alphaRef() > 0) {
            sb.append("    if (s.albedo.a < ").append(role.alphaRef()).append(") discard;\n");
        }
        sb.append("""
                    s.lightmap = am_vLight;
                    s.light = clamp(am_vLm, 0.0, 1.0);
                    s.pos = am_vPos;
                    vec3 n = cross(dFdx(am_vPos), dFdy(am_vPos));
                    n = n * inversesqrt(max(dot(n, n), 1e-20));
                    s.normal = dot(n, am_vPos) > 0.0 ? -n : n;
                    s.dist = FogShape == 0 ? length(am_vPos) : max(length(am_vPos.xz), abs(am_vPos.y));
                    s.role = AM_ROLE;
                    s.emission = 0.0;
                    s.uv = am_vUv;
                    s.id = AM_ROLE;
                #ifdef AM_EXT
                    s.blockId = am_vBlockId;
                    s.vertexEmission = am_vEmission;
                #else
                    s.blockId = 0;
                    s.vertexEmission = 0.0;
                #endif
                    {
                        // cotangent frame from derivatives: exact for planar faces, no tangent attribute needed
                        vec3 dp1 = dFdx(am_vPos);
                        vec3 dp2 = dFdy(am_vPos);
                        vec2 du1 = dFdx(am_vUv);
                        vec2 du2 = dFdy(am_vUv);
                        vec3 p2 = cross(dp2, s.normal);
                        vec3 p1 = cross(s.normal, dp1);
                        vec3 tt = p2 * du1.x + p1 * du2.x;
                        vec3 bb = p2 * du1.y + p1 * du2.y;
                        float inv = inversesqrt(max(max(dot(tt, tt), dot(bb, bb)), 1e-30));
                        s.tangent = tt * inv;
                        s.bitangent = bb * inv;
                    }
                #ifdef AM_VARY
                    s.vary = am_vVary;
                #else
                    s.vary = vec4(0.0);
                #endif
                    am_color = shade(s);
                """);
        if (mrt) {
            sb.append("""
                        if ((am_state.z & 1) != 0) am_normal = vec4(am_octEncode(s.normal), 0.0, 1.0);
                        if ((am_state.z & 2) != 0) am_material = vec4(s.light, float(s.id) / 255.0, s.emission);
                    """);
        }
        sb.append("}\n");
        return sb.toString();
    }
}
