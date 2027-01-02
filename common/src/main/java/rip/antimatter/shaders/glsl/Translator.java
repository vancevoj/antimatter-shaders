package rip.antimatter.shaders.glsl;

import rip.antimatter.shaders.glsl.Lexer.Tok;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Turns a pack program (OptiFine / Iris GLSL: legacy built-ins such as gl_Vertex, gl_FragData and texture2D, or the
 * 1.17+ core names such as vaPosition) into core-profile GLSL that speaks Minecraft's own vertex formats and uniform
 * names (Position, UV0, ModelViewMat, ChunkOffset, Sampler0, ...). A gbuffers program translated this way is an
 * ordinary {@code ShaderInstance}: every vanilla and Antimatter draw path can run it, and Antimatter's terrain store
 * patches its {@code uniform vec3 ChunkOffset;} into the multi-draw lookup like any vanilla chunk shader.
 *
 * <p>Text level, token by token: renames, declaration rewrites (attribute and varying to in and out, declarations of
 * names the prelude provides removed, fragment outputs given locations), the pack's {@code main} wrapped by one that
 * sets up emulated state and the alpha test. The driver does the real preprocessing and compiling.
 */
public final class Translator {
    public enum Kind { GBUFFERS, COMPOSITE, SHADOW }

    public static final int VERTEX = 0;
    public static final int GEOMETRY = 1;
    public static final int FRAGMENT = 2;
    public static final int COMPUTE = 3;

    /** How the program will be used. */
    public static final class Target {
        /** What nobody has given a value begins with 0 ({@link Zeros}). */
        public boolean zeros = Zeros.needed;
        public Kind kind = Kind.GBUFFERS;
        /** Positions are chunk relative: add ChunkOffset (vanilla terrain). */
        public boolean terrain;
        /** Element names of the vertex format the program draws (Position, Color, UV0, UV1, UV2, Normal). */
        public Set<String> attributes = Set.of("Position", "Color", "UV0", "UV1", "UV2", "Normal");
        /** Fragments whose output 0 alpha is below this are discarded (the alpha test); negative: none. */
        public float alphaRef = -1;
        /** Standard macros (MC_VERSION, ...). Extension macros are emitted only when the source names them. */
        public Map<String, String> macros = Map.of();
        /** Highest GLSL version the context compiles. */
        public int maxGlsl = 450;
        /**
         * A program that draws the world: the names of pictures the pack brings itself for it. A sampler with nothing
         * behind it reads the texture of the draw there. Null: not such a program, or one with other rules.
         */
        public Set<String> worldTextures;
        /** Optional GPU coverage marker for the live entity shadow pass. */
        public String shadowMark;
        /**
         * The alpha test reference is the uniform {@code am_AlphaRef}, set per draw (one program serves render types with
         * different vanilla alpha tests); {@link #alphaRef} is ignored.
         */
        public boolean alphaUniform;
        /**
         * {@code entityColor} comes from the vertex's overlay coordinate (UV1, vanilla's hurt and flash overlay), exact per
         * vertex, so batches of several entities keep each one's color. Only with a format that has UV1.
         */
        public boolean overlay;
        /**
         * A program with outputs of its own makes its alpha test itself, as with Iris: what it writes into the fourth channel
         * may be something else (RenderPearl: the light of blocks).
         */
        public boolean ownTest;
        /**
         * Things whose vertices do not have the middle of their face's picture (entities, the hand): the program reads all
         * four corners out of the vertex buffer itself, which is bound as this storage buffer (-1: it is not, and the corner
         * stands for the middle, which leaves a picture without a size: Arc divides by it). {@code am_quadAt}: the first
         * float of UV0 in there and the floats from one vertex to the next, 0 when this draw has no such buffer.
         */
        public int quads = -1;
        /**
         * Lines, in the game's format: every corner lies on its line, and the normal says where the line goes. The pack's main runs for both ends of a piece, and
         * only then the corner is moved aside by half the line's width, so whatever the pack does with its picture is in it (Bliss draws into a corner of it and enlarges that).
         */
        public boolean lines;
        /** {@code gl_Color} is the vertex color times ColorModulator (vanilla's shader color: sky, stars, clouds, fades). */
        public boolean modulate;
        /**
         * The vertices may carry the extended terrain data (Antimatter's extended store format): mc_Entity,
         * mc_midTexCoord, at_tangent, at_midBlock and the pack's own vertex colour are read from explicit locations;
         * a draw without them (EXT_ENTITY.y reads 0) falls back to vanilla's colour and the defaults.
         */
        public boolean extended;
        /**
         * With {@link #extended}: the pack draws some blocks in another chunk layer (block.properties layer.*). Their
         * quads in the block's own layer carry at_midBlock.w + 16 and are hidden (corners moved onto the block centre),
         * their copies in the pack's layer carry + 32 and hold the block centre in vanilla's position (no area for
         * vanilla's shaders): the corner is put back as centre minus at_midBlock / 64.
         */
        public boolean layerMoves;
        /**
         * With {@link #extended}: the store keeps mc_midTexCoord times 2^16 (Antimatter's compact pack vertices, exact
         * unsigned shorts or floats): the program reads it times 2^-16, which gives back the exact mean UV.
         */
        public boolean packedMid;
        /** shaders.properties oldLighting=true: the vertex colour keeps vanilla's fixed face shade. */
        public boolean oldLighting;
        /** shaders.properties separateAo=true: smooth lighting goes to the colour's alpha, not its rgb. */
        public boolean separateAo;
        /**
         * const float ambientOcclusionLevel (0 to 1): F(x) = 1 - level * (1 - x) on vanilla's smooth lighting
         * (ShaderDoc: applied to each corner's shade brightness; F is linear, so applying it to their weighted mean is
         * the same).
         */
        public float aoLevel = 1f;
        /**
         * A Distant Horizons LOD program (dh_terrain, dh_water, dh_shadow): the vertex comes from DH's packed terrain
         * buffer (EDhApiTerrainVertexFormat: ushort x, y, z and meta, ubyte rgba, material id, normal index, texture tile,
         * optionally the sub-block offset), read at fixed locations ({@link #DH_POS} ...). gl_Vertex, gl_Color,
         * gl_Normal, gl_MultiTexCoord1 (vanilla's light coordinates) and {@code int dhMaterialId} are made from it.
         */
        public boolean dh;
        /** With {@link #dh}: it is the pack's program for near land, and mc_Entity comes from the number of what the corner is made of. */
        public boolean farBlocks;
        /** With {@link #dh}: Antimatter's own land, whose corners name a picture ({@link LandSkins}) where others say which way a corner moves. */
        public boolean landSkins;
    }

    /** Distant Horizons vertex locations (bound by the add-on's DH program when DH hands it a buffer). */
    public static final int DH_POS = 0, DH_COLOR = 1, DH_DATA = 2, DH_OFFSET = 3, DH_UV = 4;

    /**
     * The extended terrain attributes: name, location (Antimatter's ShaderBridge.EXT_*), and how the pack's variable is
     * made from the raw vec4 when the draw has them (mc_Entity is stored as id + 1 and render type + 2).
     */
    public static final Map<String, Object[]> EXT_ATTRIBUTES; // fixed order: it is iterated into the output

    static {
        Map<String, Object[]> m = new LinkedHashMap<>();
        m.put("mc_Entity", new Object[]{9, "vec4(am_ext_mc_Entity.x - 1.0, am_ext_mc_Entity.y - 2.0, 0.0, 1.0)"});
        m.put("mc_midTexCoord", new Object[]{10, "am_ext_mc_midTexCoord"});
        m.put("at_tangent", new Object[]{11, "am_ext_at_tangent"});
        m.put("at_midBlock", new Object[]{12, "vec4(am_ext_at_midBlock.xyz, mod(am_ext_at_midBlock.w, 16.0))"}); // w: emission, + 16 or 32 for layer moves
        EXT_ATTRIBUTES = java.util.Collections.unmodifiableMap(m);
    }
    /**
     * Samplers with something behind them in a program that draws the world. Any other name is the first unit's there,
     * the texture of the draw: colortex0 to 3 and their old names too.
     */
    private static final java.util.regex.Pattern IN_WORLD = java.util.regex.Pattern.compile(
            "gaux[1-4]|colortex(?:[4-9]|1\\d)|g?depthtex\\d?|shadow\\w*|watershadow|noisetex|dh[A-Z]\\w*|normals|specular|lightmap|am_\\w*|Sampler\\d");
    /** Location of the pack's vertex colour (rgb without face shade and smooth lighting, a the smooth lighting). */
    public static final int EXT_COLOR = 13;

    public static final class Result {
        public String vsh;
        public String gsh;
        public String fsh;
        /** Pack samplers the program declares (after renames), name to GLSL type. */
        public final Map<String, String> samplers = new LinkedHashMap<>();
        /** Vanilla uniforms the program uses (for the shader instance's json). */
        public final Set<String> vanillaUniforms = new LinkedHashSet<>();
        /** Vanilla samplers the program uses (Sampler0, Sampler1, Sampler2). */
        public final Set<String> vanillaSamplers = new LinkedHashSet<>();
        /** Fragment outputs (locations 0 to outputs - 1). */
        public int outputs;
        public final List<String> warnings = new ArrayList<>();
        /**
         * The extended attributes the vertex stage declares, as Antimatter's {@code ShaderBridge.ATTR_*} bits
         * ({@link #ATTR_MID_TEX} ...): what a compact pack stream must keep for this program.
         */
        public int extAttributes;
    }

    /** {@link Result#extAttributes} bits (Antimatter's ShaderBridge.ATTR_* values). */
    public static final int ATTR_MID_TEX = 1, ATTR_TANGENT = 2, ATTR_MID_BLOCK = 4, ATTR_COLOR = 8;

    private static int attrBit(String name) {
        return switch (name) {
            case "mc_midTexCoord" -> ATTR_MID_TEX;
            case "at_tangent" -> ATTR_TANGENT;
            case "at_midBlock" -> ATTR_MID_BLOCK;
            default -> 0;
        };
    }

    private static final Pattern VERSION = Pattern.compile("(?m)^[ \\t]*#[ \\t]*version[ \\t]+(\\d+)[^\\n]*");
    private static final Pattern EXTENSION = Pattern.compile("^\\s*#\\s*extension\\s+(\\w+)\\s*:\\s*\\w+.*$");
    private static final Set<String> DROPPED_EXTENSIONS = Set.of("GL_ARB_shader_texture_lod", "GL_EXT_gpu_shader4",
            "GL_EXT_gpu_shader4_1", "GL_ARB_geometry_shader4", "GL_EXT_geometry_shader4", "GL_ARB_explicit_attrib_location",
            "GL_ARB_separate_shader_objects");
    private static final Set<String> STORAGE = Set.of("attribute", "varying", "in", "out", "uniform", "buffer");
    private static final Set<String> QUALIFIERS = Set.of("flat", "smooth", "noperspective", "centroid", "invariant", "highp",
            "mediump", "lowp", "const", "precise", "sample", "patch", "readonly", "writeonly", "coherent", "volatile", "restrict");
    // Iterated into the output: fixed order (Set.of and Map.of iterate in a different order every JVM start, which made
    // the same pack give different source text each session and missed every source-keyed cache, the driver's too).
    private static final Set<String> VANILLA_UNIFORMS = ordered("ModelViewMat", "ProjMat", "TextureMat", "ChunkOffset",
            "ColorModulator", "FogStart", "FogEnd", "FogColor", "FogShape", "GameTime", "ScreenSize", "Light0_Direction",
            "Light1_Direction", "LineWidth", "GlintAlpha");
    private static final Map<String, String> ATTRIBUTE_TYPES = orderedMap("Position", "vec3", "Color", "vec4", "UV0", "vec2",
            "UV1", "ivec2", "UV2", "ivec2", "Normal", "vec3");
    private static final Map<String, String> ATTRIBUTE_DEFAULTS = orderedMap("Position", "vec3(0.0)", "Color", "vec4(1.0)",
            "UV0", "vec2(0.0)", "UV1", "ivec2(0, 10)", "UV2", "ivec2(240, 240)", "Normal", "vec3(0.0, 1.0, 0.0)");

    private static Set<String> ordered(String... names) {
        return java.util.Collections.unmodifiableSet(new LinkedHashSet<>(java.util.Arrays.asList(names)));
    }

    private static Map<String, String> orderedMap(String... kv) {
        Map<String, String> m = new java.util.LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put(kv[i], kv[i + 1]);
        }
        return java.util.Collections.unmodifiableMap(m);
    }
    /** Function renames (only where the name is called). */
    private static final Map<String, String> FUNCTIONS = new HashMap<>();
    /** Names of the 1.17+ OptiFine core interface, renamed to Minecraft's. */
    private static final Map<String, String> CORE_NAMES = new HashMap<>();

    static {
        String[][] f = {{"texture2D", "texture"}, {"texture3D", "texture"}, {"texture1D", "texture"}, {"textureCube", "texture"},
                {"texture2DRect", "texture"}, {"texture2DLod", "textureLod"}, {"texture3DLod", "textureLod"},
                {"textureCubeLod", "textureLod"}, {"texture1DLod", "textureLod"}, {"texture2DProj", "textureProj"},
                {"texture2DProjLod", "textureProjLod"}, {"texture2DGrad", "textureGrad"}, {"texture2DGradARB", "textureGrad"},
                {"texture2DGradEXT", "textureGrad"}, {"texture3DGrad", "textureGrad"}, {"texture2DLodEXT", "textureLod"},
                {"texture2DLodARB", "textureLod"}, {"texelFetch2D", "texelFetch"}, {"texelFetch3D", "texelFetch"},
                {"textureSize2D", "textureSize"}, {"shadow2D", "am_shadow2D"}, {"shadow2DLod", "am_shadow2DLod"},
                {"ftransform", "am_ftransform"}};
        for (String[] p : f) {
            FUNCTIONS.put(p[0], p[1]);
        }
        String[][] c = {{"vaPosition", "Position"}, {"vaColor", "Color"}, {"vaUV0", "UV0"}, {"vaUV1", "UV1"}, {"vaUV2", "UV2"},
                {"vaNormal", "Normal"}, {"modelViewMatrix", "ModelViewMat"}, {"projectionMatrix", "ProjMat"},
                {"modelViewMatrixInverse", "am_MVInv"}, {"projectionMatrixInverse", "am_PInv"}, {"textureMatrix", "TextureMat"},
                {"normalMatrix", "am_NormalMatrix"}, {"chunkOffset", "ChunkOffset"}, {"modelOffset", "ChunkOffset"},
                {"colorModulator", "ColorModulator"}};
        for (String[] p : c) {
            CORE_NAMES.put(p[0], p[1]);
        }
    }

    private final Target t;
    private final Result r = new Result();
    private boolean[] live;
    /** Uniforms of this stage with their type. Packs declare one again in every file that needs it, and not every driver takes the same one twice. */
    private final Map<String, String> uniforms = new java.util.HashMap<>();
    private int[] lineOf;
    private final int[] drawBuffers;
    // shared between stages
    private boolean fragColor;
    private int texCoords;
    private boolean fragFog;
    private boolean fragEntityColor;

    private Translator(Target t, int[] drawBuffers) {
        this.t = t;
        this.drawBuffers = drawBuffers;
    }

    /** Translates a program's stages ({@code gsh} may be null). {@code drawBuffers}: the fragment directive, or null. */
    public static Result translate(String vsh, String gsh, String fsh, int[] drawBuffers, Target target) {
        Translator tr = new Translator(target, drawBuffers);
        if (fsh == null) { // a compute program: one stage, in the place of the first
            tr.texCoords = -1;
            tr.r.vsh = tr.stage(tr.prepare(vsh, COMPUTE), COMPUTE);
            return tr.finished();
        }
        vsh = tr.prepare(vsh, VERTEX);
        gsh = gsh == null ? null : tr.prepare(gsh, GEOMETRY);
        fsh = tr.prepare(fsh, FRAGMENT);
        // what the fragment stage reads decides which emulated varyings exist
        List<Tok> fragToks = Lexer.lex(fsh);
        List<Tok> vertToks = Lexer.lex(vsh);
        tr.fragColor = uses(fragToks, "gl_Color");
        tr.fragDataMax = Math.max(maxIndex(fragToks, "gl_FragData"), uses(fragToks, "gl_FragColor") ? 0 : -1);
        tr.fragFog = uses(fragToks, "gl_FogFragCoord");
        if (gsh != null) {
            target.overlay = false; // the emulated varying would have to pass a geometry stage: entityColor stays a uniform
        }
        tr.fragEntityColor = target.overlay && uses(fragToks, "entityColor");
        tr.texCoords = Math.max(maxIndex(fragToks, "gl_TexCoord"), maxIndex(vertToks, "gl_TexCoord")) + 1;
        if (!uses(fragToks, "gl_TexCoord")) {
            tr.texCoords = -tr.texCoords; // vertex only: a plain global array
        }
        tr.r.vsh = tr.stage(vsh, VERTEX);
        tr.r.gsh = gsh == null ? null : tr.stage(gsh, GEOMETRY);
        tr.r.fsh = tr.stage(fsh, FRAGMENT);
        return tr.finished();
    }

    private Result finished() {
        if (t.zeros) {
            r.vsh = Zeros.text(r.vsh, true);
            r.gsh = Zeros.text(r.gsh, false);
            r.fsh = Zeros.text(r.fsh, true);
        }
        return r;
    }

    /**
     * The text without its long gaps. What the preprocessor leaves out stays as empty lines, so a line keeps its number in the driver's messages, and a pack with many
     * settings becomes a hundred thousand lines with nothing in them (ARTShade). Another mod may search the text of every program, and one that looks for the start of a
     * line behind any space then needs minutes for one. A directive says the number of the next line instead. The first line of a gap stays: it may end a macro.
     */
    static void gaps(StringBuilder out, String text) {
        int line = 1, n = text.length();
        for (int at = 0; at < n; ) {
            int end = at, lines = 0, p = at; // the gap that begins here: behind its last empty line, and how many
            for (; p < n; p++) {
                char c = text.charAt(p);
                if (c == '\n') {
                    lines++;
                    end = p + 1;
                } else if (c > ' ') {
                    break;
                }
            }
            if (lines > 3) {
                line += lines;
                out.append("\n#line ").append(line).append('\n');
                at = end;
                continue;
            }
            int stop = text.indexOf('\n', p);
            stop = stop < 0 ? n : stop + 1;
            out.append(text, at, stop);
            line += lines + 1;
            at = stop;
        }
    }

    static boolean uses(List<Tok> toks, String name) {
        for (Tok k : toks) {
            if (k.kind == Lexer.IDENT && k.text.equals(name)) {
                return true;
            }
        }
        return false;
    }

    /** Highest constant index used with {@code name[...]} (7 when an index is not a constant), or -1 when unused. */
    static int maxIndex(List<Tok> toks, String name) {
        int max = -1;
        for (int i = 0; i < toks.size(); i++) {
            Tok k = toks.get(i);
            if (k.kind == Lexer.IDENT && k.text.equals(name)) {
                int a = Lexer.next(toks, i);
                if (a >= 0 && toks.get(a).is("[")) {
                    int b = Lexer.next(toks, a);
                    int c = b >= 0 ? Lexer.next(toks, b) : -1;
                    if (b >= 0 && toks.get(b).kind == Lexer.NUM && c >= 0 && toks.get(c).is("]")) {
                        try {
                            max = Math.max(max, (int) Double.parseDouble(toks.get(b).text.replaceAll("[uU]$", "")));
                        } catch (NumberFormatException e) {
                            max = Math.max(max, 7);
                        }
                    } else {
                        max = Math.max(max, 7);
                    }
                } else {
                    max = Math.max(max, 0);
                }
            }
        }
        return max;
    }

    // ------------------------------------------------------------------------------------------------ one stage

    // Use a pack's own distinction between view distance and the near depth plane.
    // Enabling its entire DH branch would also require pack-native depth and materials.
    // Only accept a simple distance alias with a matching name in both branches.
    private static final Pattern VIEW_RANGE = Pattern.compile(
            "(?m)^\\h*#\\h*ifndef\\h+DISTANT_HORIZONS\\s+float\\s+(\\w+)\\s*=\\s*(far)\\s*;\\s*"
            + "#\\h*else\\s+float\\s+\\1\\s*=\\s*float\\s*\\(\\s*dhRenderDistance\\s*\\)\\s*;\\s*"
            + "#\\h*endif\\b");

    // Some packs apply a final, optional DH depth correction to the light
    // shafts before returning them. Enable only that self-contained filter.
    // Do not switch on branches that require native materials or pack gbuffers.
    private static final Pattern LIGHT_END = Pattern.compile(
            "(?m)^\\h*#\\h*endif\\s+return\\s+volumetricLight\\s*;");
    private static final Pattern LIGHT_START = Pattern.compile(
            "(?m)^\\h*#\\h*ifdef\\h+DISTANT_HORIZONS\\h*$");

    static String lightDepth(String text) {
        Matcher end = LIGHT_END.matcher(text);
        if (!end.find()) return text;
        Matcher start = LIGHT_START.matcher(text).region(0, end.start());
        int from = -1, body = -1;
        while (start.find()) {
            from = start.start();
            body = start.end();
        }
        if (from < 0) return text;
        String code = text.substring(body, end.start());
        if (!code.contains("volumetricLight *=") || !code.contains("texelFetch(dhDepthTex,")
                || !code.contains("dhProjectionInverse") || code.contains("dhDepthTex1")) return text;
        int nesting = 0;
        for (String row : code.lines().toList()) {
            String line = row.stripLeading();
            if (line.startsWith("#if")) nesting++;
            else if (line.startsWith("#endif")) nesting--;
            else if (line.startsWith("#") && (nesting == 0 || !line.startsWith("#el"))) return text;
            if (nesting < 0) return text;
        }
        if (nesting != 0) return text;
        return text.substring(0, from) + "if (am_DhViewRange > far && textureSize(am_DhLightDepth, 0).x > 1) {"
                + code.replace("dhDepthTex", "am_DhLightDepth").replace("dhProjectionInverse", "am_DhLightInverse")
                + "}" + text.substring(text.indexOf('\n', end.start()));
    }

    /** This stage reads the corners of its face ({@link Target#quads}). */
    private boolean quads;

    /** What {@link #prepare} found, by stage. */
    private final boolean[] viewRange = new boolean[4], lightDepth = new boolean[4];

    /** The corrections that look for a pack's own words, then the preprocessor: from here on there is neither condition nor macro. */
    private String prepare(String src, int stage) {
        String text = src.replace("\r", "");
        if (!t.dh && !t.macros.containsKey("DISTANT_HORIZONS") && text.contains("dhRenderDistance")
                && !text.contains("am_DhViewRange")) {
            Matcher range = VIEW_RANGE.matcher(text);
            if (range.find()) {
                text = text.substring(0, range.start(2)) + "am_DhViewRange" + text.substring(range.end(2));
                viewRange[stage] = true;
            }
        }
        if (viewRange[stage] && stage == FRAGMENT && t.kind == Kind.COMPOSITE && text.contains("volumetricLight")) {
            String corrected = lightDepth(text);
            lightDepth[stage] = corrected != text;
            text = corrected;
        }
        return Expanded.of(text, t.macros);
    }

    private String stage(String text, int stage) {
        boolean hasViewRange = viewRange[stage], light = lightDepth[stage];
        int version = 110;
        Matcher vm = VERSION.matcher(text);
        if (vm.find()) {
            version = Integer.parseInt(vm.group(1));
            text = text.substring(0, vm.start()) + text.substring(vm.end());
        }
        // extensions: drop the ones core GLSL makes useless, hoist the unconditional rest above the prelude
        StringBuilder body = new StringBuilder();
        List<String> hoisted = new ArrayList<>();
        int depth = 0;
        String[] srcLines = text.split("\n", -1);
        boolean[] extLive = new rip.antimatter.shaders.pack.Cpp(t.macros).liveMask(java.util.Arrays.asList(srcLines));
        int lineNo = -1;
        for (String line : srcLines) {
            lineNo++;
            String tl = line.trim();
            if (tl.startsWith("#")) {
                String d = tl.substring(1).trim();
                if (d.startsWith("if")) {
                    depth++;
                } else if (d.startsWith("endif")) {
                    depth = Math.max(0, depth - 1);
                }
            }
            Matcher em = EXTENSION.matcher(line);
            if (em.matches()) {
                if (DROPPED_EXTENSIONS.contains(em.group(1))) {
                    body.append('\n');
                    continue;
                }
                // core GLSL wants every #extension before the first declaration: hoist the ones the preprocessor keeps
                if (depth == 0 || extLive[lineNo]) {
                    hoisted.add(line.trim());
                }
                body.append('\n');
                continue;
            }
            body.append(line).append('\n');
        }
        List<Tok> toks = Lexer.lex(body.toString());
        // which lines the driver's preprocessor will keep (declarations are rewritten only there)
        boolean[] live = new rip.antimatter.shaders.pack.Cpp(t.macros).liveMask(java.util.Arrays.asList(body.toString().split("\n", -1)));
        int[] lineOf = new int[toks.size()];
        int ln = 0;
        for (int i = 0; i < toks.size(); i++) {
            lineOf[i] = ln;
            String tx = toks.get(i).text;
            for (int c = 0; c < tx.length(); c++) {
                if (tx.charAt(c) == '\n') {
                    ln++;
                }
            }
        }
        this.live = live;
        this.lineOf = lineOf;

        // samplers the pack names like Minecraft's own (gbuffers albedo and light map)
        Map<String, String> declaredSamplers = declaredSamplers(toks, live, lineOf);
        Map<String, String> rename = new HashMap<>(CORE_NAMES);
        rename.keySet().removeIf(n -> variable(toks, n, stage)); // rethinking-voxels works out a projectionMatrix of its own
        boolean gb = t.kind != Kind.COMPOSITE;
        if (gb) {
            for (String n : new String[]{"texture", "gtexture", "tex"}) {
                if (declaredSamplers.containsKey(n) && declaredSamplers.get(n).equals("sampler2D")) {
                    rename.put(n, "Sampler0");
                }
            }
            if (t.worldTextures != null) {
                for (Map.Entry<String, String> s : declaredSamplers.entrySet()) {
                    String n = s.getKey();
                    if (s.getValue().equals("sampler2D") && !IN_WORLD.matcher(n).matches() && !t.worldTextures.contains(n) && !n.equals(LandSkins.SAMPLER) && !n.equals(LandSkins.ATLAS)) {
                        rename.put(n, "Sampler0");
                    }
                }
            }
            if ("sampler2D".equals(declaredSamplers.get("lightmap"))) {
                rename.put("lightmap", "Sampler2");
            }
        }
        if (!rename.containsKey("texture") && declares(toks, declaredSamplers, "texture")) {
            rename.put("texture", "am_texture_"); // "#define FILTER texture" means the function where nothing has that name
        }
        for (String own : VANILLA_INPUTS) {
            if (declares(toks, Map.of(), own)) {
                rename.put(own, OWN + own); // Mellow has a varying called Normal, beside the game's vertex input
            }
        }
        for (String own : VANILLA_UNIFORMS) {
            if (declares(toks, Map.of(), own)) {
                rename.put(own, OWN + own); // and Phoxel a uniform ScreenSize and a variable FogColor
            }
        }
        builtins(rename, stage);
        if (t.overlay) {
            rename.put("entityColor", stage == FRAGMENT ? "am_EntityColor" : "am_EntityColorV");
        }

        // renames
        for (int i = 0; i < toks.size(); i++) {
            Tok k = toks.get(i);
            if (k.kind != Lexer.IDENT) {
                continue;
            }
            int nx = Lexer.next(toks, i);
            boolean call = nx >= 0 && toks.get(nx).is("(");
            if (call) {
                String fn = FUNCTIONS.get(k.text);
                if (fn != null) {
                    k.text = fn;
                }
                continue; // texture(...) stays the function
            }
            String to = rename.get(k.text);
            if (to != null) {
                k.text = to;
            }
        }

        if (version >= 400) {
            // From 4.00 on there are functions for double too, and NVIDIA's compiler cannot decide in smoothstep(-1, -0.3, x)
            Mend.floats(toks);
        }

        // declarations
        Set<String> provided = provided(stage);
        List<String[]> converted = new ArrayList<>();
        Map<String, Integer> outLocations = new LinkedHashMap<>();
        declarations(toks, stage, provided, converted, outLocations);
        for (Map.Entry<String, String> e : declaredSamplers(toks, live, lineOf).entrySet()) {
            String n = e.getKey();
            if (n.startsWith("Sampler") && n.length() <= 8) {
                r.vanillaSamplers.add(n);
            } else {
                r.samplers.put(n, e.getValue());
            }
        }
        // the pack's main becomes am_main, called by ours
        boolean hasMain = false;
        for (int i = 0; i < toks.size(); i++) {
            Tok k = toks.get(i);
            if (k.kind == Lexer.IDENT && k.is("main") && !k.pp) {
                int p = Lexer.prev(toks, i);
                int n = Lexer.next(toks, i);
                if (p >= 0 && toks.get(p).is("void") && n >= 0 && toks.get(n).is("(")) {
                    k.text = "am_main";
                    hasMain = true;
                }
            }
        }
        if (!hasMain) {
            r.warnings.add("no main() in " + stageName(stage));
        }

        String bodyText = Lexer.join(toks);
        Set<String> used = identifiers(toks);
        StringBuilder out = new StringBuilder();
        int glsl = Math.min(Math.max(330, version), t.maxGlsl);
        if (stage == GEOMETRY) {
            glsl = Math.max(glsl, Math.min(t.maxGlsl, 330));
        }
        if (stage == COMPUTE) {
            glsl = Math.max(glsl, Math.min(t.maxGlsl, 430));
        }
        out.append("#version ").append(glsl).append(" core\n");
        if (stage == FRAGMENT && t.shadowMark != null && glsl < 430) {
            out.append("#extension GL_ARB_shader_storage_buffer_object : require\n")
                    .append("#extension GL_ARB_shading_language_420pack : require\n");
        }
        for (String h : hoisted) {
            out.append(h).append('\n');
        }
        quads = stage == VERTEX && t.quads >= 0 && !t.terrain && t.attributes.contains("UV0") && converted.stream().anyMatch(c -> c[1].equals("mc_midTexCoord"));
        boolean first = quads && t.macros.containsKey("MC_GL_ARB_shader_draw_parameters");
        if (quads && glsl < 430) {
            out.append("#extension GL_ARB_shader_storage_buffer_object : require\n");
        }
        if (first) {
            out.append("#extension GL_ARB_shader_draw_parameters : require\n");
        }
        macros(out, used, body.toString());
        Set<String> convertedNames = new java.util.HashSet<>();
        for (String[] c : converted) {
            convertedNames.add(c[1]);
        }
        prelude(out, stage, used, convertedNames);
        if (quads) {
            out.append("layout(std430, binding = ").append(t.quads).append(") readonly buffer am_QuadBlock { float am_quad[]; };\n")
                    .append("uniform ivec2 am_quadAt;\n")
                    .append("vec4 am_quadMiddle() {\n    if (am_quadAt.y == 0) return vec4(UV0, 0.0, 1.0);\n")
                    .append("    int f = gl_VertexID - ((gl_VertexID").append(first ? " - gl_BaseVertexARB" : "").append(") & 3);\n    vec2 m = vec2(0.0);\n")
                    .append("    for (int i = f; i < f + 4; i++) m += vec2(am_quad[am_quadAt.x + i * am_quadAt.y], am_quad[am_quadAt.x + i * am_quadAt.y + 1]);\n")
                    .append("    return vec4(m * 0.25, 0.0, 1.0);\n}\n");
        }
        if (hasViewRange) out.append("uniform float am_DhViewRange;\n");
        if (light) out.append("uniform sampler2D am_DhLightDepth;\nuniform mat4 am_DhLightInverse;\n");
        out.append("#line 1\n");
        gaps(out, bodyText);
        if (hasMain) {
            wrapper(out, stage, used, converted, outLocations);
        }
        return Older.fit(out.toString(), t.maxGlsl);
    }

    private static String stageName(int stage) {
        return stage == VERTEX ? "vertex" : stage == GEOMETRY ? "geometry" : stage == COMPUTE ? "compute" : "fragment";
    }

    private void builtins(Map<String, String> rename, int stage) {
        String[][] common = {{"gl_ModelViewMatrix", "ModelViewMat"}, {"gl_ProjectionMatrix", "ProjMat"},
                {"gl_ModelViewProjectionMatrix", "am_MVP"}, {"gl_ModelViewMatrixInverse", "am_MVInv"},
                {"gl_ProjectionMatrixInverse", "am_PInv"}, {"gl_NormalMatrix", "am_NormalMatrix"},
                {"gl_TextureMatrix", "am_TextureMatrix"}, {"gl_Fog", "am_Fog"}, {"gl_TexCoord", "am_TexCoord"},
                {"gl_FogFragCoord", "am_FogFragCoord"}};
        for (String[] p : common) {
            rename.put(p[0], p[1]);
        }
        if (stage == VERTEX) {
            rename.put("gl_Vertex", "am_Vertex");
            if (moves()) {
                rename.put("vaPosition", "am_Pos");
            }
            rename.put("gl_Color", t.extended ? "am_PackColor" : t.modulate ? "am_VColor" : "Color");
            if (t.extended) {
                rename.put("vaColor", "am_PackColor");
            }
            rename.put("gl_Normal", "Normal");
            rename.put("gl_MultiTexCoord0", "am_MultiTexCoord0");
            rename.put("gl_MultiTexCoord1", "am_MultiTexCoord1");
            rename.put("gl_MultiTexCoord2", "am_MultiTexCoord1");
            rename.put("gl_MultiTexCoord3", "am_MultiTexCoord3");
            for (int i = 4; i < 8; i++) {
                rename.put("gl_MultiTexCoord" + i, "am_MultiTexCoordZ");
            }
            rename.put("gl_FrontColor", "am_Color");
            rename.put("gl_BackColor", "am_Unused4");
            rename.put("gl_FrontSecondaryColor", "am_Unused4");
            rename.put("gl_BackSecondaryColor", "am_Unused4");
        } else if (stage == FRAGMENT) {
            rename.put("gl_Color", "am_Color");
            rename.put("gl_FragColor", "am_FragData[0]");
            rename.put("gl_FragData", "am_FragData");
        }
    }

    /** Names the prelude declares for this stage: the pack's own declarations of them are removed. */
    private Set<String> provided(int stage) {
        Set<String> p = new LinkedHashSet<>(VANILLA_UNIFORMS);
        p.add("Sampler0");
        p.add("Sampler1");
        p.add("Sampler2");
        p.add("am_MVInv");
        p.add("am_PInv");
        p.add("am_NormalMatrix");
        if (stage == VERTEX) {
            p.addAll(ATTRIBUTE_TYPES.keySet());
            if (t.dh) {
                p.add("dhMaterialId");
            }
            if (t.extended) {
                p.add("am_PackColor");
            }
            if (moves()) {
                p.add("am_Pos");
            }
        }
        if (t.overlay) {
            p.add("am_EntityColor");
            p.add("am_EntityColorV");
        }
        return p;
    }

    /** A token on a line the driver's preprocessor drops (its braces and statements do not exist for the driver). */
    private static boolean dead(boolean[] live, int[] lineOf, int i) {
        return live != null && i < lineOf.length && lineOf[i] < live.length && !live[lineOf[i]];
    }

    /** Outputs of the fragment stage with fewer than four channels: there is no alpha to test. */
    private final Set<String> withoutAlpha = new java.util.HashSet<>();

    /** In front of a name of the pack's that is also one of the game's. */
    public static final String OWN = "am_own_";

    private static final String[] VANILLA_INPUTS = {"Position", "Color", "UV0", "UV1", "UV2", "Normal"};

    /** Something of the pack's own has this name: a sampler, or a variable behind its type. */
    private static boolean declares(List<Tok> toks, Map<String, String> samplers, String name) {
        if (samplers.containsKey(name)) {
            return true;
        }
        for (int i = 0; i < toks.size(); i++) {
            Tok k = toks.get(i);
            if (k.kind != Lexer.IDENT || k.pp || !k.is(name)) {
                continue;
            }
            int n = Lexer.next(toks, i);
            int p = Lexer.prev(toks, i);
            if ((n < 0 || !toks.get(n).is("(")) && p >= 0 && toks.get(p).kind == Lexer.IDENT && !toks.get(p).is("return") && !toks.get(p).is("else")) {
                return true;
            }
        }
        return false;
    }

    /** The pack declares a variable of this name itself, one that is not given to the program from outside. */
    private static boolean variable(List<Tok> toks, String name, int stage) {
        for (int i = 0; i < toks.size(); i++) {
            if (toks.get(i).kind != Lexer.IDENT || toks.get(i).pp || !toks.get(i).is(name)) {
                continue;
            }
            // back to the beginning of its statement, or of its parameter
            int depth = 0, first = i;
            for (int j = Lexer.prev(toks, i); j >= 0; j = Lexer.prev(toks, j)) {
                Tok k = toks.get(j);
                if (k.pp || k.is(";") || k.is("{") || k.is("}")) {
                    break;
                }
                depth += k.is(")") || k.is("]") ? 1 : k.is("(") || k.is("[") ? -1 : 0;
                if (depth < 0) {
                    break;
                }
                first = j;
            }
            boolean outside = false;
            int j = first;
            for (; j < i && (QUALIFIERS.contains(toks.get(j).text) || STORAGE.contains(toks.get(j).text)); j = Lexer.next(toks, j)) {
                outside |= toks.get(j).is("uniform") || stage == VERTEX && (toks.get(j).is("in") || toks.get(j).is("attribute"));
            }
            if (outside || j >= i || !TYPE.matcher(toks.get(j).text).matches() || toks.get(Lexer.next(toks, j)).kind != Lexer.IDENT) {
                continue;
            }
            int before = Lexer.prev(toks, i);
            if (before == j || toks.get(before).is(",")) {
                return true;
            }
        }
        return false;
    }

    private static final Pattern TYPE = Pattern.compile("float|int|uint|bool|[iub]?vec[234]|mat[234](?:x[234])?");

    /** Global uniform sampler declarations in live code: name to type. */
    private static Map<String, String> declaredSamplers(List<Tok> toks, boolean[] live, int[] lineOf) {
        Map<String, String> out = new LinkedHashMap<>();
        int depth = 0;
        for (int i = 0; i < toks.size(); i++) {
            Tok k = toks.get(i);
            if (k.pp || k.kind == Lexer.WS || k.kind == Lexer.COMMENT || dead(live, lineOf, i)) {
                continue;
            }
            if (k.is("{")) {
                depth++;
            } else if (k.is("}")) {
                depth--;
            } else if (depth == 0 && k.is("uniform")) {
                int a = Lexer.next(toks, i);
                while (a >= 0 && QUALIFIERS.contains(toks.get(a).text)) {
                    a = Lexer.next(toks, a);
                }
                if (a < 0) {
                    continue;
                }
                String type = toks.get(a).text;
                if (!type.contains("sampler") && !type.startsWith("image") && !type.startsWith("iimage") && !type.startsWith("uimage")) {
                    continue;
                }
                int b = Lexer.next(toks, a);
                while (b >= 0 && toks.get(b).kind == Lexer.IDENT) {
                    out.put(toks.get(b).text, type);
                    int c = Lexer.next(toks, b);
                    if (c >= 0 && toks.get(c).is(",")) {
                        b = Lexer.next(toks, c);
                    } else {
                        break;
                    }
                }
            }
        }
        return out;
    }

    private static Set<String> identifiers(List<Tok> toks) {
        Set<String> s = new java.util.HashSet<>();
        for (Tok k : toks) {
            if (k.kind == Lexer.IDENT) {
                int b = k.text.indexOf('[');
                s.add(b > 0 ? k.text.substring(0, b) : k.text);
            }
        }
        return s;
    }

    // ------------------------------------------------------------------------------------------------ declarations

    /**
     * Rewrites global declarations: storage keywords to core ones, declarations of provided names removed, vertex inputs
     * the format lacks turned into globals (with a default set in main), fragment outputs given locations.
     */
    private void declarations(List<Tok> toks, int stage, Set<String> provided, List<String[]> converted,
                              Map<String, Integer> outLocations) {
        uniforms.clear();
        int depth = 0;
        int paren = 0;
        int start = -1;
        String passed = null;
        List<int[]> statements = new ArrayList<>();
        for (int i = 0; i < toks.size(); i++) {
            Tok k = toks.get(i);
            // dead branches (#if false, the other stage of a shared file) can leave braces unbalanced: skip them
            if (k.pp || k.kind == Lexer.WS || k.kind == Lexer.COMMENT || dead(live, lineOf, i)) {
                continue;
            }
            if (k.is("{")) {
                if (depth == 0 && start >= 0) {
                    passed = passedStruct(toks, start, i, stage);
                }
                depth++;
                start = -1;
                continue;
            }
            if (k.is("}")) {
                depth--;
                start = -1;
                if (depth == 0 && passed != null) {
                    k.text = "}; " + passed;
                    passed = null;
                }
                continue;
            }
            if (depth != 0) {
                continue;
            }
            if (k.is("(")) {
                paren++;
            } else if (k.is(")")) {
                paren--;
            }
            if (start < 0) {
                start = i;
            }
            if (k.is(";") && paren == 0) {
                statements.add(new int[]{start, i});
                start = -1;
            }
        }
        for (int[] st : statements) {
            rewrite(toks, st[0], st[1], stage, provided, converted, outLocations);
        }
        if (stage == FRAGMENT && !outLocations.isEmpty()) {
            // declared outputs: locations 0..max (legacy gl_FragData outputs are counted in the prelude)
            r.outputs = Math.max(r.outputs, outLocations.values().stream().mapToInt(Integer::intValue).max().getAsInt() + 1);
        }
    }

    /**
     * "flat varying struct Name { ... } value;": the structure is declared first and by itself, as not every driver takes both in one. Returns what
     * stands between it and the value's name then ("flat out Name"), or null: something else begins here.
     */
    private static String passedStruct(List<Tok> toks, int from, int brace, int stage) {
        List<Tok> sig = new ArrayList<>();
        for (int i = from; i < brace; i++) {
            Tok k = toks.get(i);
            if (!k.pp && k.kind != Lexer.WS && k.kind != Lexer.COMMENT) {
                sig.add(k);
            }
        }
        int n = sig.size();
        if (n < 3 || !sig.get(n - 2).is("struct") || sig.get(n - 1).kind != Lexer.IDENT) {
            return null;
        }
        StringBuilder before = new StringBuilder();
        boolean handed = false;
        for (Tok k : sig.subList(0, n - 2)) {
            boolean varying = k.is("varying");
            handed |= varying || k.is("in") || k.is("out");
            if (!varying && !k.is("in") && !k.is("out") && !QUALIFIERS.contains(k.text)) {
                return null;
            }
            before.append(varying ? stage == FRAGMENT ? "in" : "out" : k.text).append(' ');
        }
        if (!handed) {
            return null;
        }
        for (Tok k : sig.subList(0, n - 2)) {
            k.text = "";
        }
        return before + sig.get(n - 1).text;
    }

    private void rewrite(List<Tok> toks, int from, int to, int stage, Set<String> provided, List<String[]> converted,
                         Map<String, Integer> outLocations) {
        if (live != null && lineOf[from] < live.length && !live[lineOf[from]]) {
            return; // a declaration the preprocessor drops in this stage (shared vertex and fragment files)
        }
        // significant tokens of the statement
        List<Integer> sig = new ArrayList<>();
        for (int i = from; i <= to; i++) {
            Tok k = toks.get(i);
            if (!k.pp && k.kind != Lexer.WS && k.kind != Lexer.COMMENT) {
                sig.add(i);
            }
        }
        int p = 0;
        String layout = null;
        if (p < sig.size() && toks.get(sig.get(p)).is("layout")) {
            int d = 0;
            StringBuilder lb = new StringBuilder();
            for (; p < sig.size(); p++) {
                Tok k = toks.get(sig.get(p));
                lb.append(k.text);
                if (k.is("(")) {
                    d++;
                } else if (k.is(")")) {
                    d--;
                    if (d == 0) {
                        p++;
                        break;
                    }
                }
            }
            layout = lb.toString();
        }
        String storage = null;
        List<String> quals = new ArrayList<>();
        for (; p < sig.size(); p++) {
            String s = toks.get(sig.get(p)).text;
            if (STORAGE.contains(s)) {
                if (storage == null || storage.equals("varying")) {
                    // "varying in" / "varying out" in old geometry shaders: the second word wins
                    storage = s;
                }
                continue;
            }
            if (QUALIFIERS.contains(s)) {
                quals.add(s);
                continue;
            }
            break;
        }
        if (storage == null || p >= sig.size()) {
            return;
        }
        if (storage.equals("buffer") || toks.get(sig.get(p)).is("{") ) {
            return;
        }
        // interface blocks (uniform Name { ... }) are not declarations of variables we rewrite
        int typeAt = p;
        String type = toks.get(sig.get(typeAt)).text;
        if (typeAt + 1 < sig.size() && toks.get(sig.get(typeAt + 1)).is("{")) {
            return;
        }
        // declarators: name [array] (= init) , ...
        List<String[]> decls = new ArrayList<>(); // name, array suffix text, initializer text
        int q = typeAt + 1;
        // an array type (vec4[2] name)
        StringBuilder typeSuffix = new StringBuilder();
        while (q < sig.size() && toks.get(sig.get(q)).is("[")) {
            while (q < sig.size()) {
                String s = toks.get(sig.get(q)).text;
                typeSuffix.append(s);
                q++;
                if (s.equals("]")) {
                    break;
                }
            }
        }
        while (q < sig.size()) {
            Tok nameTok = toks.get(sig.get(q));
            if (nameTok.kind != Lexer.IDENT) {
                return;
            }
            q++;
            StringBuilder arr = new StringBuilder();
            StringBuilder init = new StringBuilder();
            int d = 0;
            boolean inInit = false;
            while (q < sig.size()) {
                Tok k = toks.get(sig.get(q));
                if (d == 0 && (k.is(",") || k.is(";"))) {
                    break;
                }
                if (k.is("(") || k.is("[")) {
                    d++;
                } else if (k.is(")") || k.is("]")) {
                    d--;
                }
                if (k.is("=") && d == 0) {
                    inInit = true;
                }
                (inInit ? init : arr).append(k.text);
                if (inInit && k.kind == Lexer.IDENT) {
                    init.append(' ');
                }
                q++;
            }
            decls.add(new String[]{nameTok.text, arr.toString(), init.toString()});
            if (q < sig.size() && toks.get(sig.get(q)).is(",")) {
                q++;
                continue;
            }
            break;
        }
        if (decls.isEmpty()) {
            return;
        }
        String coreStorage = storage;
        if (storage.equals("attribute")) {
            coreStorage = "in";
        } else if (storage.equals("varying")) {
            coreStorage = stage == FRAGMENT ? "in" : "out";
        }
        List<String> kept = new ArrayList<>();
        List<String> convertedHere = new ArrayList<>();
        boolean changed = !coreStorage.equals(storage);
        for (String[] d : decls) {
            String name = d[0];
            if (provided.contains(name) && (storage.equals("uniform") || storage.equals("in") || storage.equals("attribute"))) {
                changed = true;
                continue;
            }
            if (storage.equals("uniform") && live != null && layout == null && d[2].isEmpty()) {
                String whole = type + typeSuffix + d[1];
                if (whole.equals(uniforms.putIfAbsent(name, whole))) {
                    changed = true;
                    continue;
                }
            }
            if (stage == VERTEX && coreStorage.equals("in")) {
                // a vertex input the format does not have: a global in place, its default set in main. The first value is for Mesa, which looks at the
                // pack's main before that and says in the log that it is read without one; it costs nothing, main writes over it
                converted.add(new String[]{type + typeSuffix, name, d[1]});
                convertedHere.add(name + d[1] + (d[1].isEmpty() && typeSuffix.isEmpty() ? " = " + type + "(0)" : ""));
                changed = true;
                continue;
            }
            if (stage == FRAGMENT && coreStorage.equals("out") && !name.startsWith("gl_")) { // layout(depth_unchanged) out float gl_FragDepth
                if (type.matches("float|int|uint|[iu]?vec[23]")) {
                    withoutAlpha.add(name);
                }
                int loc = explicitLocation(layout);
                if (loc < 0) {
                    loc = name.matches("outColor\\d+") ? Integer.parseInt(name.substring(8)) : nextFree(outLocations);
                    outLocations.put(name, loc);
                    kept.add("layout(location = " + loc + ") " + d[0] + d[1] + d[2]);
                    changed = true;
                    continue;
                }
                outLocations.put(name, loc);
            }
            kept.add(d[0] + d[1] + d[2]);
        }
        if (!changed) {
            return;
        }
        StringBuilder sb = new StringBuilder();
        if (!kept.isEmpty()) {
            boolean outLayoutInline = stage == FRAGMENT && coreStorage.equals("out") && layout == null;
            if (outLayoutInline) {
                // each output carries its own layout: one declaration per output
                for (String k : kept) {
                    int sp = k.indexOf(") ");
                    String lay = k.startsWith("layout(") ? k.substring(0, sp + 2) : "";
                    String rest = k.startsWith("layout(") ? k.substring(sp + 2) : k;
                    sb.append(lay);
                    for (String qu : quals) {
                        sb.append(qu).append(' ');
                    }
                    sb.append(coreStorage).append(' ').append(type).append(typeSuffix).append(' ').append(rest).append("; ");
                }
            } else {
                if (layout != null) {
                    sb.append(layout).append(' ');
                }
                for (String qu : quals) {
                    sb.append(qu).append(' ');
                }
                sb.append(coreStorage).append(' ').append(type).append(typeSuffix).append(' ').append(String.join(", ", kept)).append(';');
            }
        } else if (convertedHere.isEmpty()) {
            sb.append("/* provided by antimatter_shaders */");
        }
        if (!convertedHere.isEmpty()) {
            sb.append(type).append(typeSuffix).append(' ').append(String.join(", ", convertedHere)).append(';');
        }
        // replace the statement's significant tokens (keep comments and line breaks in place)
        boolean first = true;
        for (int i = from; i <= to; i++) {
            Tok k = toks.get(i);
            if (k.pp || k.kind == Lexer.WS || k.kind == Lexer.COMMENT) {
                continue;
            }
            k.text = first ? sb.toString() : "";
            first = false;
        }
    }

    private static int nextFree(Map<String, Integer> used) {
        int l = 0;
        while (used.containsValue(l)) {
            l++;
        }
        return l;
    }

    private static int explicitLocation(String layout) {
        if (layout == null) {
            return -1;
        }
        Matcher m = Pattern.compile("location\\s*=\\s*(\\d+)").matcher(layout);
        return m.find() ? Integer.parseInt(m.group(1)) : -1;
    }

    // ------------------------------------------------------------------------------------------------ prelude

    private void macros(StringBuilder out, Set<String> used, String body) {
        for (Map.Entry<String, String> e : t.macros.entrySet()) {
            String k = e.getKey();
            if (k.startsWith("MC_GL_") && !k.startsWith("MC_GL_VERSION") && !k.startsWith("MC_GL_VENDOR") && !k.startsWith("MC_GL_RENDERER")
                    && !body.contains(k)) {
                continue; // extension macros only where the source asks (shaders.txt, Standard Macros G)
            }
            out.append("#define ").append(k);
            if (!e.getValue().isEmpty()) {
                out.append(' ').append(e.getValue());
            }
            out.append('\n');
        }
    }

    private void prelude(StringBuilder out, int stage, Set<String> used, Set<String> converted) {
        boolean composite = t.kind == Kind.COMPOSITE;
        if (stage == VERTEX && t.extended) {
            boolean packColor = packColor(used);
            boolean any = packColor || moves();
            for (String n : EXT_ATTRIBUTES.keySet()) {
                any |= converted.contains(n);
            }
            if (any) {
                // always read: its y says whether the draw carries the extended data at all
                out.append("layout(location = 9) in vec4 am_ext_mc_Entity;\n");
            }
            for (Map.Entry<String, Object[]> e : EXT_ATTRIBUTES.entrySet()) {
                if ((converted.contains(e.getKey()) || moves() && e.getKey().equals("at_midBlock")) && !e.getKey().equals("mc_Entity")) {
                    out.append("layout(location = ").append(e.getValue()[0]).append(") in vec4 am_ext_").append(e.getKey()).append(";\n");
                    r.extAttributes |= attrBit(e.getKey());
                }
            }
            if (packColor) {
                if (!packColorExpr().equals("Color")) { // vanilla's colour as it is needs no pack colour
                    out.append("layout(location = ").append(EXT_COLOR).append(") in vec4 am_ext_color;\n");
                    r.extAttributes |= ATTR_COLOR;
                }
                out.append("vec4 am_PackColor = vec4(0);\n");
            }
            if (moves()) {
                out.append("vec3 am_Pos = vec3(0);\n");
            }
        }
        if (stage == VERTEX && t.dh) {
            // Distant Horizons: DH's packed vertex, decoded into the names the rest of the translation uses
            out.append("layout(location = ").append(DH_POS).append(") in uvec4 am_dhPos;\n");
            out.append("layout(location = ").append(DH_COLOR).append(") in vec4 am_dhColor;\n");
            out.append("layout(location = ").append(DH_DATA).append(") in uvec4 am_dhData;\n");
            out.append("layout(location = ").append(DH_OFFSET).append(") in uvec4 am_dhOffset;\n");
            if (t.landSkins) out.append("layout(location = ").append(DH_UV).append(") in vec2 am_dhUv;\n");
            out.append("uniform int am_dhHasOffset;\n");
            out.append("uniform float am_dhMicro;\n");
            if (t.farBlocks) out.append("uniform float am_farBlock[16];\n");
            for (Map.Entry<String, String> a : ATTRIBUTE_TYPES.entrySet()) {
                out.append(a.getValue()).append(' ').append(a.getKey()).append(" = ").append(a.getValue()).append("(0);\n");
            }
            out.append("int dhMaterialId = 0;\n");
            r.vanillaUniforms.add("am_dhHasOffset");
            r.vanillaUniforms.add("am_dhMicro");
            if (t.farBlocks) r.vanillaUniforms.add("am_farBlock");
        } else if (stage == VERTEX) {
            for (Map.Entry<String, String> a : ATTRIBUTE_TYPES.entrySet()) {
                String n = a.getKey();
                boolean need = used.contains(n) || n.equals("Position") || (n.equals("UV0") && used.contains("am_MultiTexCoord0"))
                        || (n.equals("UV2") && used.contains("am_MultiTexCoord1")) || (n.equals("UV1") && used.contains("am_MultiTexCoord3"))
                        || (n.equals("Color") && (used.contains("am_Color") || used.contains("am_VColor") || fragColor || used.contains("am_PackColor")))
                        || (n.equals("UV1") && (fragEntityColor || used.contains("am_EntityColorV")))
                        || (n.equals("Normal") && (t.lines || converted.contains("at_tangent"))) || (n.equals("UV0") && converted.contains("mc_midTexCoord"));
                if (!need) {
                    continue;
                }
                if (t.attributes.contains(n)) {
                    out.append("in ").append(a.getValue()).append(' ').append(n).append(";\n");
                } else {
                    out.append("const ").append(a.getValue()).append(' ').append(n).append(" = ").append(ATTRIBUTE_DEFAULTS.get(n)).append(";\n");
                }
            }
        }
        // vanilla uniforms
        boolean mvp = used.contains("am_MVP") || used.contains("am_MVInv") || used.contains("am_NormalMatrix") || used.contains("am_ftransform");
        uniform(out, used, "mat4", "ModelViewMat", mvp || stage == VERTEX && t.kind != Kind.COMPOSITE);
        uniform(out, used, "mat4", "ProjMat", mvp || used.contains("am_PInv") || stage == VERTEX && t.kind != Kind.COMPOSITE);
        boolean texMat = used.contains("am_TextureMatrix");
        uniform(out, used, "mat4", "TextureMat", texMat);
        boolean fog = used.contains("am_Fog");
        uniform(out, used, "float", "FogStart", fog);
        uniform(out, used, "float", "FogEnd", fog);
        uniform(out, used, "vec4", "FogColor", fog);
        uniform(out, used, "vec4", "ColorModulator", t.modulate && stage == VERTEX && (used.contains("am_VColor") || used.contains("am_Color") || fragColor));
        uniform(out, used, "float", "GameTime", false);
        if (stage == VERTEX && t.terrain) {
            // exactly one plain declaration: Antimatter's terrain store patches it into its multi-draw offset lookup
            out.append("uniform vec3 ChunkOffset;\n");
            r.vanillaUniforms.add("ChunkOffset");
        } else if (stage == VERTEX || used.contains("ChunkOffset")) {
            out.append("const vec3 ChunkOffset = vec3(0.0);\n");
        }
        for (String s : new String[]{"Sampler0", "Sampler1", "Sampler2"}) {
            if (used.contains(s)) {
                out.append("uniform sampler2D ").append(s).append(";\n");
                r.vanillaSamplers.add(s);
            }
        }
        if (t.dh && used.contains("dh_hasTexture")) {
            out.append("bool dh_hasTexture() { return false; }\nvec4 dh_sampleTexture() { return vec4(1.0); }\n"); // Distant Horizons' textures: there are none (Noble)
        }
        // emulated fixed-function state
        if (stage == VERTEX) {
            if (t.modulate) {
                out.append("#define am_VColor (Color * ColorModulator)\n");
            }
            if (fragEntityColor || used.contains("am_EntityColorV")) {
                // vanilla's overlay texture, computed: rows 0 to 7 hurt red (alpha 178), rows 8 to 15 white flash fading by column
                out.append("vec4 am_overlay(ivec2 o) { if (o.y < 8) return vec4(1.0, 0.0, 0.0, 1.0 - 178.0 / 255.0);"
                        + " float k = floor((1.0 - float(clamp(o.x, 0, 15)) / 15.0 * 0.75) * 255.0); return vec4(1.0, 1.0, 1.0, 1.0 - k / 255.0); }\n");
            }
            if (fragEntityColor) {
                out.append("flat out vec4 am_EntityColor;\n");
            }
            if (used.contains("am_EntityColorV")) {
                out.append("vec4 am_EntityColorV = vec4(0);\n");
            }
            if (t.lines) {
                out.append("vec3 am_LineAt;\n");
                uniform(out, used, "vec2", "ScreenSize", true);
                uniform(out, used, "float", "LineWidth", true);
            }
            out.append("#define am_Vertex vec4(").append(t.lines ? "am_LineAt" : moves() ? "am_Pos" : "Position").append(" + ChunkOffset, 1.0)\n");
            out.append("#define am_MultiTexCoord0 vec4(UV0, 0.0, 1.0)\n");
            out.append("#define am_MultiTexCoord1 vec4(vec2(UV2), 0.0, 1.0)\n");
            out.append("#define am_MultiTexCoord3 vec4(vec2(UV1), 0.0, 1.0)\n");
            out.append("#define am_MultiTexCoordZ vec4(0.0, 0.0, 0.0, 1.0)\n");
        }
        out.append("#define am_MVP (ProjMat * ModelViewMat)\n");
        out.append("#define am_MVInv inverse(ModelViewMat)\n");
        out.append("#define am_PInv inverse(ProjMat)\n");
        out.append("#define am_NormalMatrix mat3(ModelViewMat)\n");
        if (texMat) {
            out.append("mat4 am_TextureMatrix[4];\n");
        }
        if (fog) {
            out.append("struct am_FogParameters { vec4 color; float density; float start; float end; float scale; };\n");
            out.append("am_FogParameters am_Fog = am_FogParameters(vec4(0), 0.0, 0.0, 0.0, 0.0);\n");
        }
        // emulated varyings
        if (stage == VERTEX) {
            if (used.contains("am_Color") || fragColor) {
                out.append(fragColor ? "out vec4 am_Color;\n" : "vec4 am_Color = vec4(0);\n");
            }
            if (used.contains("am_TexCoord") || texCoords > 0) {
                out.append(texCoords > 0 ? "out " : "").append("vec4 am_TexCoord[").append(Math.max(1, Math.abs(texCoords))).append("];\n");
            }
            if (used.contains("am_FogFragCoord") || fragFog) {
                out.append(fragFog ? "out float am_FogFragCoord;\n" : "float am_FogFragCoord = 0.0;\n");
            }
            if (used.contains("am_Unused4")) {
                out.append("vec4 am_Unused4;\n");
            }
            if (used.contains("am_ftransform")) {
                out.append("vec4 am_ftransform() { return ProjMat * ModelViewMat * am_Vertex; }\n");
            }
        } else if (stage == FRAGMENT) {
            if (fragColor) {
                out.append("in vec4 am_Color;\n");
            }
            if (fragEntityColor) {
                out.append("flat in vec4 am_EntityColor;\n");
            }
            if (t.alphaUniform) {
                out.append("uniform float am_AlphaRef;\n");
            }
            if (texCoords > 0) {
                out.append("in vec4 am_TexCoord[").append(texCoords).append("];\n");
            }
            if (fragFog) {
                out.append("in float am_FogFragCoord;\n");
            }
            if (used.contains("am_FragData")) {
                int n = Math.max(1, Math.max(drawBuffers == null ? 0 : drawBuffers.length, fragDataMax + 1));
                out.append("layout(location = 0) out vec4 am_FragData[").append(n).append("];\n");
                r.outputs = Math.max(r.outputs, n);
            }
        }
        if (used.contains("am_shadow2D")) {
            out.append("vec4 am_shadow2D(sampler2DShadow s, vec3 c) { return vec4(texture(s, c)); }\n");
            out.append("vec4 am_shadow2D(sampler2D s, vec3 c) { return vec4(step(c.z, texture(s, c.xy).r)); }\n");
        }
        if (used.contains("am_shadow2DLod")) {
            out.append("vec4 am_shadow2DLod(sampler2DShadow s, vec3 c, float l) { return vec4(textureLod(s, c, l)); }\n");
        }
    }

    /** Highest gl_FragData index the fragment stage writes (0 for gl_FragColor), or -1. */
    private int fragDataMax = -1;

    /** Vertex positions go through the layer-move fix-up (an extended target of a pack that moves layers). */
    private boolean moves() {
        return t.extended && t.layerMoves;
    }

    private void uniform(StringBuilder out, Set<String> used, String type, String name, boolean force) {
        if (force || used.contains(name)) {
            out.append("uniform ").append(type).append(' ').append(name).append(";\n");
            r.vanillaUniforms.add(name);
        }
    }

    private void wrapper(StringBuilder out, int stage, Set<String> used, List<String[]> converted, Map<String, Integer> outLocations) {
        boolean mark = stage == FRAGMENT && t.shadowMark != null;
        if (mark) out.append('\n').append(t.shadowMark);
        out.append("\nvoid main() {\n");
        if (mark) out.append("    amMarkShadow();\n");
        if (used.contains("am_TextureMatrix")) {
            out.append("    am_TextureMatrix[0] = TextureMat;\n");
            String lm = "mat4(vec4(0.00390625, 0.0, 0.0, 0.0), vec4(0.0, 0.00390625, 0.0, 0.0), vec4(0.0, 0.0, 0.00390625, 0.0), vec4(0.03125, 0.03125, 0.03125, 1.0))";
            out.append("    am_TextureMatrix[1] = ").append(lm).append(";\n");
            out.append("    am_TextureMatrix[2] = am_TextureMatrix[1];\n");
            out.append("    am_TextureMatrix[3] = mat4(1.0);\n");
        }
        if (used.contains("am_Fog")) {
            out.append("    am_Fog = am_FogParameters(FogColor, 0.0, FogStart, FogEnd, 1.0 / max(FogEnd - FogStart, 0.0001));\n");
        }
        if (stage == VERTEX && t.dh) {
            // DH's vertex: whole block positions (plus the sub-block offset of the 24 byte format), sky and block light
            // in the low byte of meta, the micro offset (2 bits per axis, cracks between LODs) in its high byte
            out.append("    vec3 am_p = vec3(am_dhPos.xyz);\n");
            out.append("    if (am_dhHasOffset != 0) {\n");
            out.append("        am_p += vec3(am_dhOffset.xyz) / 256.0;\n");
            out.append("        if ((am_dhOffset.w & 1u) != 0u) am_p -= vec3(greaterThan(am_dhPos.xyz, uvec3(32767u))) * 65536.0;\n");
            out.append("    }\n");
            out.append("    uint am_m = ").append(t.landSkins ? "0u" : "(am_dhPos.w >> 8u) & 255u").append(";\n");
            out.append("    am_p.x += (am_m & 1u) != 0u ? ((am_m & 2u) != 0u ? -am_dhMicro : am_dhMicro) : 0.0;\n");
            out.append("    am_p.z += (am_m & 16u) != 0u ? ((am_m & 32u) != 0u ? -am_dhMicro : am_dhMicro) : 0.0;\n");
            // the game's water ends a ninth of a block below the block's edge: without this a thin line of the ground shows where the two meet
            if (t.farBlocks) out.append("    if (am_dhData.x == 12u && am_dhHasOffset == 0) am_p.y -= 1.0 / 9.0;\n"); // a real chunk far away has its water where it is
            out.append("    Position = am_p;\n");
            out.append("    Color = am_dhColor;\n");
            out.append("    uint am_l = am_dhPos.w & 255u;\n");
            out.append("    UV2 = ivec2(int(am_l & 15u) * 16, int(am_l >> 4u) * 16);\n");
            out.append("    UV1 = ivec2(0, 10);\n");
            out.append("    UV0 = vec2(0.0);\n");
            out.append("    uint am_n = min(am_dhData.y, 5u);\n");
            out.append("    Normal = am_n == 0u ? vec3(0.0, -1.0, 0.0) : am_n == 1u ? vec3(0.0, 1.0, 0.0) : am_n == 2u ? vec3(0.0, 0.0, -1.0)\n");
            out.append("        : am_n == 3u ? vec3(0.0, 0.0, 1.0) : am_n == 4u ? vec3(-1.0, 0.0, 0.0) : vec3(1.0, 0.0, 0.0);\n");
            out.append("    dhMaterialId = int(am_dhData.x);\n");
        }
        if (stage == VERTEX) {
            if (moves()) {
                // layer moves: hide the block's quads in its own layer, put the copy's corners back in the pack's layer
                out.append("    am_Pos = Position;\n");
                out.append("    if (am_ext_mc_Entity.y > 0.5 && am_ext_at_midBlock.w > 15.5) am_Pos += (am_ext_at_midBlock.w < 31.5 ? 1.0 : -1.0) * am_ext_at_midBlock.xyz / 64.0;\n");
            }
            if (t.extended && packColor(used)) {
                out.append("    am_PackColor = ").append(packColorExpr()).append(";\n");
            }
            if (used.contains("am_Color") || fragColor) {
                out.append("    am_Color = ").append(t.extended ? "am_PackColor" : t.modulate ? "am_VColor" : "Color").append(";\n");
            }
            if (fragEntityColor) {
                out.append("    am_EntityColor = am_overlay(UV1);\n");
            }
            if (used.contains("am_EntityColorV")) {
                out.append("    am_EntityColorV = am_overlay(UV1);\n");
            }
            if (used.contains("am_TexCoord") || texCoords > 0) {
                for (int i = 0; i < Math.max(1, Math.abs(texCoords)); i++) {
                    out.append("    am_TexCoord[").append(i).append("] = vec4(0.0, 0.0, 0.0, 1.0);\n");
                }
            }
            if (used.contains("am_FogFragCoord") || fragFog) {
                out.append("    am_FogFragCoord = 0.0;\n");
            }
            for (String[] c : converted) {
                Object[] ext = t.extended && c[2].isEmpty() ? EXT_ATTRIBUTES.get(c[1]) : null;
                String raw = ext == null ? null : t.packedMid && c[1].equals("mc_midTexCoord")
                        ? "vec4(am_ext_mc_midTexCoord.xy * (1.0 / 65536.0), am_ext_mc_midTexCoord.zw)" : (String) ext[1];
                String value = ext != null
                        ? "am_ext_mc_Entity.y > 0.5 ? " + c[0] + "(" + raw + ") : " + defaultFor(c[0], c[1])
                        : t.farBlocks && c[1].equals("mc_Entity") ? c[0] + "(vec4(am_farBlock[min(am_dhData.x, 15u)], am_dhData.x == 12u ? 1.0 : 0.0, 2.0, 1.0))"
                        : defaultFor(c[0], c[1]);
                out.append("    ").append(c[1]).append(" = ").append(value).append(";\n");
            }
        }
        if (stage == VERTEX && t.lines) {
            // A little towards the eye, as the game has it: a line along the edge of a block must not sink into it.
            out.append("    am_LineAt = (Position + Normal) * (255.0 / 256.0);\n    am_main();\n    vec4 am_far = gl_Position;\n    am_LineAt = Position * (255.0 / 256.0);\n    am_main();\n");
            out.append("    vec3 am_n1 = gl_Position.xyz / gl_Position.w, am_n2 = am_far.xyz / am_far.w;\n    vec2 am_d = (am_n2.xy - am_n1.xy) * ScreenSize;\n");
            out.append("    am_d = dot(am_d, am_d) > 0.0 ? normalize(am_d) : vec2(1.0, 0.0);\n    vec2 am_o = vec2(-am_d.y, am_d.x) * LineWidth / ScreenSize;\n    if (am_o.x < 0.0) am_o = -am_o;\n");
            out.append("    gl_Position = vec4((am_n1 + vec3((gl_VertexID & 1) == 0 ? am_o : -am_o, 0.0)) * gl_Position.w, gl_Position.w);\n");
        } else out.append("    am_main();\n");
        if (stage == FRAGMENT && t.landSkins) out.append("    if (").append(LandSkins.GONE).append(") discard;\n");
        if (stage == FRAGMENT && (t.alphaRef >= 0 || t.alphaUniform)) {
            String o0 = null;
            if (used.contains("am_FragData")) {
                o0 = "am_FragData[0]";
            } else if (!t.ownTest) {
                for (Map.Entry<String, Integer> e : outLocations.entrySet()) {
                    if (e.getValue() == 0) {
                        o0 = e.getKey();
                    }
                }
            }
            if (o0 != null && !withoutAlpha.contains(o0)) {
                out.append("    if (").append(o0).append(".a < ").append(t.alphaUniform ? "am_AlphaRef" : String.valueOf(t.alphaRef)).append(") discard;\n");
            }
        }
        out.append("}\n");
    }

    /** The vertex stage reads the pack's view of the vertex colour (gl_Color, vaColor, or the default front colour). */
    private boolean packColor(Set<String> used) {
        return used.contains("am_PackColor") || used.contains("am_Color") || fragColor;
    }

    /**
     * The vertex colour the pack expects, from the extended data (rgb without face shade and smooth lighting, a the
     * smooth lighting) and its oldLighting and separateAo settings; vanilla's colour where the draw has no extended data
     * and for oldLighting without separateAo (vanilla's colour is exactly that).
     */
    private String packColorExpr() {
        String e = "am_ext_color";
        float level = Math.max(0f, Math.min(1f, t.aoLevel));
        if (t.oldLighting && !t.separateAo && level == 1f) {
            return "Color"; // vanilla's colour is exactly that
        }
        // the colour without smooth lighting: the pack's own (no face shade), or vanilla's with the smooth lighting divided out
        String rgb = t.oldLighting ? "min(Color.rgb / max(" + e + ".a, 1.0 / 255.0), vec3(1.0))" : e + ".rgb";
        String ao = level == 1f ? e + ".a" : "(1.0 - " + level + " * (1.0 - " + e + ".a))";
        String v = t.separateAo ? "vec4(" + rgb + ", " + ao + ")" : "vec4(" + rgb + " * " + ao + ", Color.a)";
        return "am_ext_mc_Entity.y > 0.5 ? " + v + " : Color";
    }

    /** Defaults for vertex inputs the format lacks (Antimatter's extended terrain vertex will fill them later). */
    private String defaultFor(String type, String name) {
        String v = switch (name) {
            case "mc_Entity" -> "vec4(0.0, 0.0, 0.0, 1.0)"; // what is no block has the id 0
            case "mc_midTexCoord" -> quads ? "am_quadMiddle()" : "vec4(UV0, 0.0, 1.0)";
            case "at_tangent" -> "vec4(normalize(abs(Normal.y) > 0.9 ? vec3(1.0, 0.0, 0.0) : cross(vec3(0.0, 1.0, 0.0), Normal)), 1.0)";
            case "blockEntityId", "entityId" -> "vec4(-1.0)";
            default -> "vec4(0.0)";
        };
        if (type.contains("[")) {
            return type + "(" + ")"; // arrays keep their zero value
        }
        return type + "(" + v + ")";
    }
}
