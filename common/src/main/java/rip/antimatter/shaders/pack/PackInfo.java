package rip.antimatter.shaders.pack;

import rip.antimatter.shaders.glsl.Stage;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Everything the runtime needs to know about a pack in one dimension folder, read once from its programs' directives and
 * shaders.properties. Plain data, no Minecraft, no Vulkan. Fields keep OptiFine's and Iris's meaning; defaults are theirs.
 */
public final class PackInfo {
    /** A program after fallbacks. {@code name}: the one whose files are used (gbuffers_terrain for gbuffers_terrain_solid). */
    public static final class Program {
        public String name, folder;
        /** Includes expanded, options applied; only stages the pack has. Empty for a pass of compute programs alone. */
        public final Map<Stage, String> sources = new EnumMap<>(Stage.class);
        /** DRAWBUFFERS or RENDERTARGETS of the live fragment text, null when there is none. */
        public int[] drawBuffers;
        /** colortexN whose mipmaps are made before this program runs ({@code const bool colortexNMipmapEnabled}), as bits. */
        public int mipmaps;
        /** flip.PROGRAM.colortexN: buffers forced to flip, or not to. */
        public int flipOn, flipOff;
        /** scale.PROGRAM: size and offset of the viewport, 1 0 0. */
        public float scale = 1, offsetX, offsetY;
        /** blend.PROGRAM and blend.PROGRAM.colortexN: null when the pack says nothing; key -1 for all buffers. */
        public Map<Integer, Blend> blend;
        /** alphaTest.PROGRAM: NaN unset, below 0 off, else the reference of GREATER or GEQUAL. */
        public float alphaTest = Float.NaN;
        /** Compute programs that belong to it (composite.csh, composite_a.csh ...), in order. */
        public final List<Compute> computes = new ArrayList<>();

        @Override
        public String toString() {
            return folder + "/" + name;
        }
    }

    /** {@code off}: no blending; factors as OpenGL numbers. */
    public record Blend(boolean off, int src, int dst, int srcAlpha, int dstAlpha) {
    }

    /** workGroups absolute, or workGroupsRender relative to the screen ({@code relative} is null then). */
    public static final class Compute {
        public String name, source;
        public int[] groups = {1, 1, 1};
        public float[] relative;
        /** indirect.NAME = buffer offset: the number of groups is read from there (a uvec3); -1 without. */
        public int indirectBuffer = -1;
        public long indirectOffset;
        /** Mipmaps of colortexN made before it. */
        public int mipmaps;
    }

    /** colortexN. */
    public static final class Target {
        public boolean used;
        /** GL internal format name (RGBA16F, R11F_G11F_B10F ...); RGBA8 when the pack says nothing. */
        public String format = "RGBA8";
        public boolean clear = true;
        /** Null: OptiFine's default (0: fog colour with alpha 1, 1: white, others 0; shadowcolor: white). */
        public float[] clearColor;
        /** size.buffer.colortexN: absolute pixels when written as integers, else relative to the screen. 0: screen. */
        public float width, height;
        public boolean absolute;
    }

    public static final class Shadow {
        /** The pack has a shadow program (or gets the built-in one, for packs that only read the depth), some program reads what it draws, and shadow.enabled is not false; or shadow.enabled is true. */
        public boolean on;
        public int resolution = 1024;
        /** {@code fov}: 0 for the usual orthographic camera. {@code voxelDistance}: inside it shadow.culling=reversed leaves nothing out. */
        public float distance = 160, distanceRenderMul = -1, fov, interval = 2, near = -100.05f, far = 156, entityDistanceMul = 1, voxelDistance;
        /** shadowHardwareFiltering, shadowHardwareFiltering0 and 1. */
        public final boolean[] compare = new boolean[2], mipmap = new boolean[2], nearest = new boolean[2];
        /** shadowcolor0 to 7: format, clear, mipmap, nearest. */
        public final Target[] colors = new Target[8];
        public final boolean[] colorMipmap = new boolean[8], colorNearest = new boolean[8];
        /** shadowtex0 and 1 are read somewhere (watershadow and shadow count as what they stand for). */
        public final boolean[] depthRead = new boolean[2];
        /** shadowTerrain, shadowTranslucent, shadowEntities, shadowBlockEntities, shadowPlayer (always with entities), shadowLightBlockEntities. */
        public boolean terrain = true, translucent = true, entities = true, blockEntities = true, player, lightBlockEntities;
        /**
         * Native packs: at most this many entities cast, and half as many block entities near by ({@link ShadowPick}); all of them are drawn in every frame over the
         * land's map, which stays as it is. 0: everything casts, and block entities belong to the land's map.
         */
        public int most;
        /** shadow.culling: "true", "false", "reversed", or null. */
        public String culling;

        /** Who casts among the entities, null: everybody in reach. */
        public <T> ShadowPick<T> entityPick() {
            return most <= 0 ? null : new ShadowPick<>(most, entityReach(), 0.012f);
        }

        public <T> ShadowPick<T> blockPick() {
            return most <= 0 ? null : new ShadowPick<>(most / 2, Math.min(BLOCKS, entityReach()), 0.03f);
        }

        /** entityId of the player who looks, in native packs: in first person their shadow has a place of its own in the map, the right eighth. */
        public static final int SELF = 1;
        /** Chests and their kind cast as near as this. */
        public static final int BLOCKS = 24;

        /** How far entities cast shadows, on the ground (entityShadowDistanceMul). */
        public double entityReach() {
            return distance * Math.min(1, entityDistanceMul > 0 ? entityDistanceMul : 1);
        }
    }

    /**
     * texture.STAGE.NAME, customTexture.NAME, texture.noise. {@code stage}: gbuffers (shadow programs too), deferred,
     * composite (final too), prepare, shadowcomp, begin, setup, or null for all. Several may share stage and name: the
     * sampler's type in the program decides (sampler2D takes the TEXTURE_2D one, sampler3D the TEXTURE_3D one).
     */
    public static final class Texture {
        public String stage, name;
        /** A texture of the game (minecraft:textures/..., minecraft:dynamic/lightmap_1), or null. */
        public String resource;
        /** PNG, JPG or raw bytes of the pack. */
        public byte[] data;
        public boolean raw;
        /** Raw only. target TEXTURE_1D 2D 3D RECTANGLE. */
        public String target = "TEXTURE_2D", internal = "RGBA8", pixelFormat = "RGBA", pixelType = "UNSIGNED_BYTE";
        public int width, height = 1, depth = 1;
        public boolean blur, clamp;

        @Override
        public String toString() {
            return (stage == null ? "" : stage + ".") + name + " " + target + (raw ? " " + internal + " " + width + "x" + height + "x" + depth : "") + (resource != null ? " " + resource : "");
        }
    }

    /** image.NAME = sampler format internalFormat type clear relative x y (z). {@code sampler} null: only an image. */
    public static final class Image {
        public String name, sampler, format, internal, type;
        public boolean clear, relative;
        /** Sizes; a dimension the pack leaves out is 0 (a 1D or 2D image). */
        public float x, y, z;
    }

    /** bufferObject.N = bytes, or bytes true x y (bytes for each pixel of a screen scaled by x and y). {@code content}: a file's bytes, or null. */
    public static final class Buffer {
        public int index;
        public long size;
        public boolean relative;
        public float x, y;
        public byte[] content;
    }

    public ShaderPack pack;
    public String folder;
    public final Target[] targets = new Target[16];
    public final Shadow shadow = new Shadow();
    public final List<Texture> textures = new ArrayList<>();
    public final List<Image> images = new ArrayList<>();
    public final List<Buffer> buffers = new ArrayList<>();
    /** gbuffers_*, shadow* by name asked for (each name of {@link #GEOMETRY}), after fallbacks; missing: the pack has none. With Distant Horizons dh_terrain and dh_water too. */
    public final Map<String, Program> geometry = new HashMap<>();
    /** dh_terrain and dh_water are the pack's programs for near land: it has none for distant land. */
    public boolean joined;
    /** setup, begin, shadow (compute only), shadowcomp, prepare, deferred, composite: programs in order. final alone under "final". */
    public final Map<String, List<Program>> passes = new LinkedHashMap<>();
    /** flip.composite_pre.colortexN (deferred_pre ...): buffers flipped before the first pass of a group, as bits by group. */
    public final Map<String, Integer> flipBefore = new HashMap<>();
    /** All const directives of live code (sunPathRotation, wetnessHalflife, ambientOcclusionLevel ...). */
    public final Map<String, String> consts = new LinkedHashMap<>();
    /** {@code weatherParticles}: the splashes of rain. {@code rainDepth}, {@code beaconDepth}: they write depth like solid things. */
    public boolean sun = true, moon = true, stars = true, sky = true, weather = true, weatherParticles = true, rainDepth, beaconDepth, vignette = true, underwaterOverlay = true;
    /** clouds: "fast", "fancy", "off", or null for the player's setting. */
    public String clouds;
    /** {@code backFace*}: the back sides of these layers are drawn too. */
    public boolean oldLighting, separateAo, backFaceSolid, backFaceCutout, backFaceTranslucent, frustumCulling = true, occlusionCulling = true;
    /** oldHandLight (on by default: heldBlockLightValue is the brighter hand's), dynamicHandLight, and Iris's switches of these names. */
    public boolean oldHandLight = true, dynamicHandLight = true, voxelizeLightBlocks, skipAllRendering, concurrentCompute, endFlashShadows, colorCorrection;
    public float aoLevel = 1, sunPathRotation;
    /** particles.ordering: "before", "mixed", "after" (default as Iris: mixed without deferred passes, after with them). */
    public String particles = "mixed";
    public final List<String> warnings = new ArrayList<>();

    /** Every geometry program there is. */
    public static final List<String> GEOMETRY;
    /** The full screen groups in the order they run. */
    public static final List<String> GROUPS = List.of("setup", "begin", "shadow", "shadowcomp", "prepare", "deferred", "composite", "final");

    static {
        Set<String> names = new java.util.TreeSet<>(ShaderPack.FALLBACK.keySet());
        names.addAll(ShaderPack.FALLBACK.values());
        GEOMETRY = List.copyOf(names);
    }

    // ---------------------------------------------------------------- reading

    /** Reads it all; the programs on several threads (includes, options and the preprocessor over every file). */
    public static PackInfo read(ShaderPack pack, String folder) throws IOException {
        if (pack.nativeReader != null) return pack.nativeReader.graph(folder).info;
        PackInfo info = new PackInfo();
        info.pack = pack;
        info.folder = folder;
        try {
            info.new Reader().read();
        } catch (java.io.UncheckedIOException e) {
            throw e.getCause();
        }
        return info;
    }

    /** One stage's text, its live lines and what its own #defines make of numbers. */
    private record Text(String source, List<String> live, Cpp macros, Map<String, String> consts) {
    }

    /** Shadow maps for packs that read them without a program that draws them (as Iris does: the terrain's depth). */
    private static final String SHADOW_VSH = "#version 120\nvarying vec2 texcoord;\nvoid main() {\n    gl_Position = ftransform();\n    texcoord = (gl_TextureMatrix[0] * gl_MultiTexCoord0).xy;\n}\n";
    private static final String SHADOW_FSH = "#version 120\nuniform sampler2D tex;\nvarying vec2 texcoord;\nvoid main() {\n    vec4 color = texture2D(tex, texcoord);\n    if (color.a < 0.1) {\n        discard;\n    }\n    gl_FragData[0] = color;\n}\n";
    /** A full screen pass without a vertex shader. */
    private static final String PASS_VSH = "#version 120\nvarying vec2 texcoord;\nvoid main() {\n    texcoord = gl_MultiTexCoord0.xy;\n    gl_Position = ftransform();\n}\n";

    private static final Pattern BUFFER_NAME = Pattern.compile("\\b(?:colortex\\d+|colorimg\\d+|gcolor|gdepth|gnormal|composite|gaux[1-4])\\b");
    private static final Pattern SHADOW_NAME = Pattern.compile("\\b(shadowtex0(?:HW)?|shadowtex1(?:HW)?|watershadow|shadow|shadowcolor\\d?|shadowcolorimg\\d)\\b");
    private static final Pattern GROUPS_ABSOLUTE = Pattern.compile("const\\s+[iu]vec3\\s+workGroups\\s*=\\s*[iu]vec3\\s*\\((.*)\\)\\s*;");
    private static final Pattern GROUPS_RELATIVE = Pattern.compile("const\\s+vec2\\s+workGroupsRender\\s*=\\s*vec2\\s*\\((.*)\\)\\s*;");
    /** RGBA16F, R11F_G11F_B10F, SRGB8 ... */
    private static final Pattern FORMAT_NAME = Pattern.compile("S?R(?:G(?:BA?)?)?\\d+\\w*");
    private static final Pattern NUMBER = Pattern.compile("-?[0-9]*\\.?[0-9]+(?:[eE][-+]?[0-9]+)?");
    private static final Pattern COMMENT_VALUE = Pattern.compile("/\\*\\s*(SHADOWRES|SHADOWFOV|SHADOWHPL|WETNESSHL|DRYNESSHL|EYEBRIGHTNESSHL|CENTERDEPTHHL)\\s*:\\s*([0-9.]+)\\s*\\*/");
    private static final Map<String, String> COMMENT_NAMES = Map.of("SHADOWRES", "shadowMapResolution", "SHADOWFOV", "shadowMapFov", "SHADOWHPL", "shadowDistance",
            "WETNESSHL", "wetnessHalflife", "DRYNESSHL", "drynessHalflife", "EYEBRIGHTNESSHL", "eyeBrightnessHalflife", "CENTERDEPTHHL", "centerDepthHalflife");

    private final class Reader {
        final Set<String> files = new HashSet<>(pack.src.list());
        final Cpp settings = new Cpp(pack.settings);
        /** !program.NAME of the profile that is set: these are off, by name or by world folder and name. */
        final Set<String> off = new HashSet<>();

        Reader() {
            OptionMenu menu = OptionMenu.build(pack.props, pack.options, Map.of());
            OptionMenu.Profile p = menu.profiles.get(menu.currentProfile());
            if (p != null) off.addAll(p.programsOff());
        }

        boolean enabled(String name) {
            return !off.contains(name) && !off.contains(folder.substring(folder.indexOf('/') + 1) + "/" + name) && pack.enabled(folder, name);
        }

        void read() throws IOException {
            for (int i = 0; i < 16; i++) targets[i] = new Target();
            for (int i = 0; i < 8; i++) shadow.colors[i] = new Target();
            // which files: the names of everything this folder has
            Map<String, String> geometryFile = new LinkedHashMap<>();
            for (String asked : GEOMETRY) {
                String n = asked;
                for (int guard = 0; n != null && guard < 16 && !drawn(n); guard++) n = ShaderPack.FALLBACK.get(n);
                if (n != null) geometryFile.put(asked, n);
            }
            if (pack.standard().containsKey("DISTANT_HORIZONS") && drawn("dh_terrain")) {
                geometryFile.put("dh_terrain", "dh_terrain");
                geometryFile.put("dh_water", drawn("dh_water") ? "dh_water" : "dh_terrain");
            } else if (rip.antimatter.shaders.compat.DistantHorizons.own() && rip.antimatter.shaders.compat.DistantHorizons.active()) {
                // The pack knows nothing of distant land: it is more of the land it does know. A pack that leaves the land to the game gets our own plain programs for both.
                joined = true;
                if (geometryFile.containsKey("gbuffers_terrain_solid")) {
                    geometryFile.put("dh_terrain", geometryFile.get("gbuffers_terrain_solid"));
                    geometryFile.put("dh_water", geometryFile.getOrDefault("gbuffers_water", geometryFile.get("gbuffers_terrain_solid")));
                }
            }
            Map<String, List<String>> passNames = new LinkedHashMap<>();
            for (String g : GROUPS) {
                List<String> names = new ArrayList<>();
                for (int i = 0; i < (g.equals("shadow") || g.equals("final") ? 1 : 100); i++) {
                    String n = i == 0 ? g : g + i;
                    if (!g.equals("shadow") && !g.equals("setup") && fullscreen(n) || !computes(n).isEmpty()) names.add(n);
                }
                passNames.put(g, names);
            }
            // their texts, each once, on several threads
            Set<String> paths = new LinkedHashSet<>();
            for (String n : new LinkedHashSet<>(geometryFile.values())) stages(n).values().forEach(paths::add);
            for (Map.Entry<String, List<String>> e : passNames.entrySet()) {
                for (String n : e.getValue()) {
                    if (!e.getKey().equals("shadow") && !e.getKey().equals("setup") && fullscreen(n)) paths.addAll(stages(n).values());
                    for (String c : computes(n)) paths.add(folder + "/" + c + ".csh");
                }
            }
            Map<String, Text> texts = new java.util.concurrent.ConcurrentHashMap<>();
            paths.parallelStream().forEach(p -> {
                try {
                    texts.put(p, text(pack.expand(p)));
                } catch (IOException e) {
                    throw new java.io.UncheckedIOException(e);
                }
            });
            for (String p : paths) directives(texts.get(p), p.substring(p.lastIndexOf('/') + 1).startsWith("shadow") && !p.contains("/shadowcomp"));
            // the programs
            Map<String, Program> byFile = new HashMap<>();
            for (Map.Entry<String, String> e : geometryFile.entrySet()) {
                Program p = byFile.computeIfAbsent(e.getValue(), n -> program(n, n, texts, false));
                // rules written for the name asked for win over those of the program that stands in for it
                geometry.put(e.getKey(), e.getKey().equals(e.getValue()) || !ruled(e.getKey()) ? p : program(e.getKey(), e.getValue(), texts, false));
            }
            for (Map.Entry<String, List<String>> e : passNames.entrySet()) {
                List<Program> list = new ArrayList<>();
                boolean drawn = !e.getKey().equals("shadow") && !e.getKey().equals("setup");
                for (String n : e.getValue()) {
                    Program p = drawn && fullscreen(n) ? program(n, n, texts, true) : new Program();
                    p.name = n;
                    p.folder = folder;
                    if (p.sources.isEmpty()) rules(p, n);
                    for (String c : computes(n)) p.computes.add(compute(c, texts.get(folder + "/" + c + ".csh")));
                    list.add(p);
                }
                passes.put(e.getKey(), list);
                int before = 0;
                for (int i = 0; i < 16; i++) if ("true".equals(prop("flip." + e.getKey() + "_pre." + "colortex" + i))) before |= 1 << i;
                if (before != 0) flipBefore.put(e.getKey(), before);
            }
            buffersOfPrograms();
            shadow();
            switches();
            resources();
        }

        // ------------------------------------------------------------ files

        /** A geometry program: both stages there and not switched off. */
        boolean drawn(String name) {
            return files.contains(folder + "/" + name + ".vsh") && files.contains(folder + "/" + name + ".fsh") && enabled(name);
        }

        boolean fullscreen(String name) {
            return files.contains(folder + "/" + name + ".fsh") && enabled(name);
        }

        List<String> computes(String name) {
            List<String> out = new ArrayList<>();
            if (files.contains(folder + "/" + name + ".csh") && enabled(name)) out.add(name);
            for (char c = 'a'; c <= 'z'; c++) if (files.contains(folder + "/" + name + "_" + c + ".csh") && enabled(name + "_" + c)) out.add(name + "_" + c);
            return out;
        }

        Map<Stage, String> stages(String name) {
            Map<Stage, String> out = new EnumMap<>(Stage.class);
            for (Stage s : Stage.values()) if (s != Stage.COMPUTE && files.contains(folder + "/" + name + s.ending)) out.put(s, folder + "/" + name + s.ending);
            return out;
        }

        Text text(String source) {
            Cpp cpp = new Cpp(pack.standard());
            List<String> live = cpp.run(Arrays.asList(source.split("\n", -1)), false);
            Map<String, String> consts = ShaderPack.constDirectives(live);
            // a const can be a macro of its own file (const float shadowDistance = SHADOW_DISTANCE): its number is meant
            // (but not behind a format: packs give the names of formats numbers, so that the line compiles)
            consts.replaceAll((k, v) -> cpp.macros.containsKey(v) && !FORMAT_NAME.matcher(v).matches() ? resolved(v, cpp) : v);
            for (String line : live) {
                Matcher m = COMMENT_VALUE.matcher(line);
                while (m.find()) consts.put(COMMENT_NAMES.get(m.group(1)), m.group(2));
            }
            return new Text(source, live, cpp, consts);
        }

        // ------------------------------------------------------------ programs

        Program program(String rules, String file, Map<String, Text> texts, boolean pass) {
            Program p = new Program();
            p.name = file;
            p.folder = folder;
            for (Map.Entry<Stage, String> e : stages(file).entrySet()) p.sources.put(e.getKey(), texts.get(e.getValue()).source);
            if (pass) p.sources.putIfAbsent(Stage.VERTEX, PASS_VSH);
            Text f = texts.get(folder + "/" + file + ".fsh");
            p.drawBuffers = ShaderPack.drawBuffers(f.live);
            p.mipmaps = mipmaps(f);
            rules(p, file);
            if (!rules.equals(file)) rules(p, rules);
            return p;
        }

        /** shaders.properties says something about a program of this name. */
        boolean ruled(String name) {
            return prop("blend." + name) != null || prop("alphaTest." + name) != null || pack.props.keySet().stream().anyMatch(k -> k.startsWith("blend." + name + "."));
        }

        void rules(Program p, String name) {
            for (int i = 0; i < 16; i++) {
                String v = buffer("flip." + name + ".", i, "");
                if ("true".equals(v)) p.flipOn |= 1 << i;
                if ("false".equals(v)) p.flipOff |= 1 << i;
            }
            String s = prop("scale." + name);
            if (s != null) {
                String[] t = s.split("\\s+");
                p.scale = (float) number(t[0], 1);
                p.offsetX = t.length > 1 ? (float) number(t[1], 0) : 0;
                p.offsetY = t.length > 2 ? (float) number(t[2], 0) : 0;
            }
            Map<Integer, Blend> blend = blends(pack, name);
            if (blend != null) p.blend = blend; // else what the program standing in for it says
            String a = prop("alphaTest." + name);
            if (a != null) {
                String[] t = a.split("\\s+");
                String fn = t[0].toUpperCase(Locale.ROOT);
                p.alphaTest = t.length > 1 && (fn.equals("GREATER") || fn.equals("GEQUAL")) ? (float) number(t[1], 0.1) : fn.equals("NEVER") ? 2f : -1f;
            }
        }

        Compute compute(String name, Text t) {
            Compute c = new Compute();
            c.name = name;
            c.source = t.source;
            c.mipmaps = mipmaps(t);
            boolean said = false;
            for (String line : t.live) {
                Matcher m = GROUPS_ABSOLUTE.matcher(line);
                if (m.find()) {
                    double[] v = list(m.group(1), t, 3, 1);
                    c.groups = new int[]{(int) v[0], (int) v[1], (int) v[2]};
                    c.relative = null;
                    said = true;
                }
                m = GROUPS_RELATIVE.matcher(line);
                if (m.find()) {
                    double[] v = list(m.group(1), t, 2, 1);
                    c.relative = new float[]{(float) v[0], (float) v[1]};
                    said = true;
                }
            }
            if (!said) c.relative = new float[]{1, 1};
            String in = prop("indirect." + name);
            if (in != null) {
                String[] v = in.split("\\s+");
                c.indirectBuffer = (int) number(v[0], -1);
                c.indirectOffset = v.length > 1 ? (long) number(v[1], 0) : 0;
            }
            return c;
        }

        /** Comma separated numbers of a constructor, with the file's macros and consts; one number stands for all. */
        double[] list(String text, Text t, int n, double fallback) {
            double[] out = new double[n];
            Arrays.fill(out, fallback);
            Cpp cpp = new Cpp(t.macros.macros);
            for (Map.Entry<String, String> e : t.consts.entrySet()) cpp.macros.putIfAbsent(e.getKey(), "(" + e.getValue() + ")");
            List<String> parts = split(text);
            for (int i = 0; i < n && i < parts.size(); i++) out[i] = cpp.eval(parts.get(i).trim());
            if (parts.size() == 1) Arrays.fill(out, out[0]);
            return out;
        }

        int mipmaps(Text t) {
            int bits = 0;
            for (Map.Entry<String, String> e : t.consts.entrySet()) {
                if (!e.getKey().endsWith("MipmapEnabled") || !e.getValue().equals("true")) continue;
                int i = ShaderPack.bufferIndex(e.getKey().substring(0, e.getKey().length() - "MipmapEnabled".length()));
                if (i >= 0) bits |= 1 << i;
            }
            return bits;
        }

        void directives(Text t, boolean castsShadows) {
            consts.putAll(t.consts);
            for (String line : t.live) {
                Matcher m = BUFFER_NAME.matcher(line);
                while (m.find()) {
                    String n = m.group();
                    int i = ShaderPack.bufferIndex(n.startsWith("colorimg") ? "colortex" + n.substring(8) : n);
                    if (i >= 0) targets[i].used = true;
                }
                if (castsShadows || !line.contains("uniform")) continue;
                m = SHADOW_NAME.matcher(line);
                while (m.find()) {
                    String n = m.group();
                    if (n.startsWith("shadowcolor")) shadow.colors[Character.isDigit(n.charAt(n.length() - 1)) ? n.charAt(n.length() - 1) & 7 : 0].used = true;
                    else if (n.startsWith("shadowtex1")) shadow.depthRead[1] = true;
                    else shadow.depthRead[0] = true;
                    // "shadow" is the depth without water when the pack reads watershadow too
                    if (n.equals("watershadow")) shadow.depthRead[1] = true;
                }
            }
        }

        // ------------------------------------------------------------ buffers

        void buffersOfPrograms() {
            targets[0].used = true;
            for (List<Program> l : List.of(List.copyOf(geometry.values()), passes.values().stream().flatMap(List::stream).toList())) {
                for (Program p : l) {
                    if (p.drawBuffers == null || p.name.startsWith("shadow")) continue;
                    for (int i : p.drawBuffers) if (i >= 0 && i < 16) targets[i].used = true;
                }
            }
            for (int i = 0; i < 16; i++) {
                Target t = targets[i];
                String f = constant(i, "Format");
                if (f != null) t.format = f;
                else if (i == 1) t.format = "RGBA32F"; // gdepth: higher precision (shaders.txt)
                t.clear = !"false".equals(constant(i, "Clear"));
                String c = constant(i, "ClearColor");
                if (c != null) t.clearColor = vec4(c);
                String s = buffer("size.buffer.", i, "");
                if (s == null) continue;
                String[] v = s.split("\\s+");
                String x = plain(v[0]), y = plain(v.length > 1 ? v[1] : v[0]);
                t.width = (float) number(x, 0);
                t.height = (float) number(y, 0);
                t.absolute = !x.contains(".") && !y.contains(".");
                if (t.width <= 0 || t.height <= 0) {
                    warnings.add("size.buffer.colortex" + i + " = " + s + " is not a size");
                    t.width = t.height = 0;
                    t.absolute = false;
                }
            }
        }

        String constant(int i, String suffix) {
            for (String n : names(i)) {
                String v = consts.get(n + suffix);
                if (v != null) return v.trim();
            }
            return null;
        }

        /** A property by any name of a buffer: prefix + colortexN (or gaux1 ...) + suffix. */
        String buffer(String prefix, int i, String suffix) {
            for (String n : names(i)) {
                String v = prop(prefix + n + suffix);
                if (v != null) return v;
            }
            return null;
        }

        void shadow() {
            Shadow s = shadow;
            boolean depth = s.depthRead[0] || s.depthRead[1], color = Arrays.stream(s.colors).anyMatch(t -> t.used);
            boolean program = geometry.containsKey("shadow") || geometry.containsKey("shadow_solid");
            String enabled = prop("shadow.enabled");
            if (!program && depth && !"false".equals(enabled)) {
                Program p = new Program();
                p.name = "shadow";
                p.folder = folder;
                p.sources.put(Stage.VERTEX, SHADOW_VSH);
                p.sources.put(Stage.FRAGMENT, SHADOW_FSH);
                p.drawBuffers = new int[]{0};
                for (String n : GEOMETRY) if (n.startsWith("shadow")) geometry.put(n, p);
                program = true;
            }
            s.on = enabled != null ? enabled.equals("true") && program : program && (depth || color);
            s.resolution = rip.antimatter.plain.Old.clamp((int) constNumber("shadowMapResolution", 1024), 16, 16384);
            s.distance = (float) constNumber("shadowDistance", 160);
            // a const in the pack is capped in its source already (ShadowLimit); without one its programs never see the distance
            if (!consts.containsKey("shadowDistance")) s.distance = pack.shadowLimit.distance(s.distance);
            s.distanceRenderMul = (float) constNumber("shadowDistanceRenderMul", -1);
            s.entityDistanceMul = (float) constNumber("entityShadowDistanceMul", 1);
            s.voxelDistance = (float) constNumber("voxelDistance", 0);
            s.fov = (float) constNumber("shadowMapFov", 0);
            s.interval = (float) constNumber("shadowIntervalSize", 2);
            s.near = (float) constNumber("shadowNearPlane", s.near);
            s.far = (float) constNumber("shadowFarPlane", s.far);
            for (int i = 0; i < 2; i++) {
                s.compare[i] = constTrue("shadowHardwareFiltering" + i, "shadowHardwareFiltering");
                s.mipmap[i] = constTrue("shadowtex" + i + "Mipmap", "shadowtexMipmap", "generateShadowMipmap");
                s.nearest[i] = constTrue("shadowtex" + i + "Nearest", "shadowtexNearest", "shadow" + i + "MinMagNearest");
            }
            for (int i = 0; i < 8; i++) {
                String f = consts.get("shadowcolor" + i + "Format");
                if (f == null && i == 0) f = consts.get("shadowcolorFormat");
                if (f != null) s.colors[i].format = f.trim();
                s.colors[i].clear = !"false".equals(consts.getOrDefault("shadowcolor" + i + "Clear", "true").trim());
                String c = consts.get("shadowcolor" + i + "ClearColor");
                if (c != null) s.colors[i].clearColor = vec4(c);
                s.colorMipmap[i] = constTrue("shadowcolor" + i + "Mipmap", "shadowColor" + i + "Mipmap", "generateShadowColorMipmap");
                s.colorNearest[i] = constTrue("shadowcolor" + i + "Nearest", "shadowColor" + i + "Nearest", "shadowColor" + i + "MinMagNearest");
            }
            for (Program p : geometry.values()) {
                if (!p.name.startsWith("shadow") || p.drawBuffers == null) continue;
                for (int i : p.drawBuffers) if (i >= 0 && i < 8 && Arrays.stream(s.colors).anyMatch(t -> t.used)) s.colors[i].used = true;
            }
            for (Program p : passes.get("shadowcomp")) if (p.drawBuffers != null) for (int i : p.drawBuffers) if (i >= 0 && i < 8) s.colors[i].used = true;
            s.terrain = !off("shadowTerrain");
            s.translucent = !off("shadowTranslucent");
            s.entities = !off("shadowEntities");
            s.blockEntities = !off("shadowBlockEntities");
            s.player = s.entities || on("shadowPlayer");
            s.lightBlockEntities = s.blockEntities ? !off("shadowLightBlockEntities") : on("shadowLightBlockEntities");
            s.culling = prop("shadow.culling");
        }

        void switches() {
            sun = !off("sun");
            moon = !off("moon");
            stars = !off("stars");
            sky = !off("sky");
            vignette = !off("vignette");
            underwaterOverlay = !off("underwaterOverlay");
            String w = prop("weather");
            if (w != null) {
                String[] t = w.split("\\s+");
                weather = !t[0].equals("false");
                weatherParticles = t.length < 2 || !t[1].equals("false");
            }
            rainDepth = on("rain.depth");
            beaconDepth = on("beacon.beam.depth");
            clouds = prop("clouds");
            oldLighting = on("oldLighting");
            separateAo = on("separateAo");
            oldHandLight = !off("oldHandLight");
            dynamicHandLight = !off("dynamicHandLight");
            backFaceSolid = on("backFace.solid");
            backFaceCutout = on("backFace.cutout") || on("backFace.cutoutMipped");
            backFaceTranslucent = on("backFace.translucent");
            frustumCulling = !off("frustum.culling");
            occlusionCulling = !off("occlusion.culling");
            voxelizeLightBlocks = on("voxelizeLightBlocks");
            skipAllRendering = on("skipAllRendering");
            concurrentCompute = on("allowConcurrentCompute");
            endFlashShadows = on("endFlashShadows");
            colorCorrection = on("supportsColorCorrection");
            aoLevel = (float) constNumber("ambientOcclusionLevel", 1);
            sunPathRotation = (float) constNumber("sunPathRotation", 0);
            String order = prop("particles.ordering"), before = prop("particles.before.deferred");
            boolean deferred = !passes.get("deferred").isEmpty();
            particles = order != null ? switch (order) {
                case "before", "after" -> order;
                default -> "mixed";
            } : before != null ? before.equals("true") ? "before" : "after" : deferred ? "after" : "mixed";
        }

        // ------------------------------------------------------------ textures, images, buffers

        void resources() throws IOException {
            for (Map.Entry<String, String> e : pack.props.entrySet()) {
                String k = e.getKey(), v = e.getValue().trim();
                try {
                    if (k.equals("texture.noise")) texture(null, "noisetex", v);
                    else if (k.startsWith("customTexture.")) texture(null, k.substring("customTexture.".length()), v);
                    else if (k.startsWith("texture.")) {
                        String[] p = k.split("\\.");
                        if (p.length >= 3) texture(p[1], p[2], v);
                    } else if (k.startsWith("image.")) image(k.substring("image.".length()), v);
                    else if (k.startsWith("bufferObject.")) buffer(k.substring("bufferObject.".length()), v);
                } catch (RuntimeException ex) {
                    warnings.add(k + " = " + v + ": " + ex);
                }
            }
            if (textures.stream().noneMatch(t -> t.stage == null && t.name.equals("noisetex"))) textures.add(noise(rip.antimatter.plain.Old.clamp((int) constNumber("noiseTextureResolution", 256), 16, 2048)));
        }

        void texture(String stage, String name, String value) throws IOException {
            String[] v = value.split("\\s+");
            Texture t = new Texture();
            t.stage = stage;
            t.name = name;
            if (v[0].contains(":")) {
                t.resource = v[0].replace("minecraft:dynamic/light_map_1", "minecraft:dynamic/lightmap_1");
                textures.add(t);
                return;
            }
            String path = ShaderPack.normalize("shaders/" + v[0]);
            t.data = pack.src.read(path);
            if (t.data == null) {
                warnings.add("texture " + (stage == null ? "" : stage + ".") + name + ": " + path + " is missing");
                return;
            }
            if (v.length > 1) {
                t.raw = true;
                t.target = v[1];
                t.internal = v[2];
                int dims = switch (t.target) {
                    case "TEXTURE_1D" -> 1;
                    case "TEXTURE_3D" -> 3;
                    default -> 2;
                };
                t.width = (int) number(v[3], 0);
                if (dims > 1) t.height = (int) number(v[4], 1);
                if (dims > 2) t.depth = (int) number(v[5], 1);
                t.pixelFormat = v[3 + dims];
                t.pixelType = v[4 + dims];
                if (t.width <= 0 || t.height <= 0 || t.depth <= 0) return; // switched off by an option
                t.blur = t.clamp = true; // raw data is smooth and ends at its edges unless its .mcmeta says otherwise
            }
            String meta = pack.src.text(path + ".mcmeta");
            if (meta != null) {
                String m = meta.replaceAll("\\s", "");
                if (m.contains("\"blur\":")) t.blur = m.contains("\"blur\":true");
                if (m.contains("\"clamp\":")) t.clamp = m.contains("\"clamp\":true");
            }
            textures.add(t);
        }

        void image(String name, String value) {
            String[] v = value.split("\\s+");
            Image i = new Image();
            i.name = name;
            i.sampler = v[0].equals("none") ? null : v[0];
            i.format = v[1];
            i.internal = v[2];
            i.type = v[3];
            i.clear = plain(v[4]).equals("true");
            i.relative = plain(v[5]).equals("true");
            i.x = (float) number(v[6], 1);
            i.y = v.length > 7 ? (float) number(v[7], 1) : 0;
            i.z = v.length > 8 ? (float) number(v[8], 1) : 0;
            images.add(i);
        }

        void buffer(String index, String value) throws IOException {
            String[] v = value.split("\\s+");
            Buffer b = new Buffer();
            b.index = Integer.parseInt(index.trim());
            b.size = (long) number(v[0], 0);
            if (b.size <= 0) return; // switched off
            if (v.length >= 4 && plain(v[1]).equals("true")) {
                b.relative = true;
                b.x = (float) number(v[2], 1);
                b.y = (float) number(v[3], 1);
            } else if (v.length >= 2 && !v[1].equals("false")) {
                b.content = pack.src.read(ShaderPack.normalize("shaders/" + v[1]));
                if (b.content == null) warnings.add("bufferObject." + index + ": " + v[1] + " is missing");
            }
            buffers.add(b);
        }

        // ------------------------------------------------------------ values

        String prop(String key) {
            String v = pack.props.get(key);
            return v == null ? null : v.trim();
        }

        boolean on(String key) {
            return "true".equals(prop(key));
        }

        boolean off(String key) {
            return "false".equals(prop(key));
        }

        /** A word of shaders.properties, or what a macro or option of this name stands for. */
        String plain(String word) {
            String w = word;
            for (int i = 0; i < 8 && settings.macros.get(w) != null && !settings.macros.get(w).isEmpty(); i++) w = settings.macros.get(w).trim();
            return w;
        }

        double number(String word, double fallback) {
            String w = plain(word);
            try {
                return Cpp.number(w);
            } catch (RuntimeException notPlain) {
                double v = settings.eval(w);
                if (v == 0 && !w.matches("[\\d\\s()+*/.-]+")) {
                    warnings.add("shaders.properties: \"" + word + "\" is not a number");
                    return fallback;
                }
                return v;
            }
        }

        double constNumber(String name, double fallback) {
            String v = consts.get(name);
            if (v == null) return fallback;
            try {
                return Cpp.number(v.trim());
            } catch (RuntimeException e) {
                double n = settings.eval(v);
                return n == 0 ? fallback : n;
            }
        }

        boolean constTrue(String... names) {
            for (String n : names) if (consts.containsKey(n)) return consts.get(n).trim().equals("true");
            return false;
        }
    }

    /** The names of a colour buffer, today's first. */
    static String[] names(int i) {
        return switch (i) {
            case 0 -> new String[]{"colortex0", "gcolor"};
            case 1 -> new String[]{"colortex1", "gdepth"};
            case 2 -> new String[]{"colortex2", "gnormal"};
            case 3 -> new String[]{"colortex3", "composite"};
            case 4, 5, 6, 7 -> new String[]{"colortex" + i, "gaux" + (i - 3)};
            default -> new String[]{"colortex" + i};
        };
    }

    /** What a macro stands for in the end, or its name when that is nothing plain. */
    private static String resolved(String name, Cpp cpp) {
        String m = cpp.macros.get(name);
        for (int i = 0; i < 8 && cpp.macros.containsKey(m) && !FORMAT_NAME.matcher(m).matches(); i++) m = cpp.macros.get(m);
        return m == null || m.isEmpty() || m.startsWith(Cpp.FUNCTION) ? name : m;
    }

    static float[] vec4(String text) {
        Matcher m = NUMBER.matcher(text.replaceFirst("^\\s*vec\\d\\s*\\(", ""));
        float[] v = new float[4];
        int n = 0;
        while (m.find() && n < 4) v[n++] = Float.parseFloat(m.group());
        if (n == 1) v[1] = v[2] = v[3] = v[0];
        return v;
    }

    /** Splits at the commas outside parentheses. */
    static List<String> split(String text) {
        List<String> out = new ArrayList<>();
        int depth = 0, from = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '(') depth++;
            else if (c == ')') depth--;
            else if (c == ',' && depth == 0) {
                out.add(text.substring(from, i));
                from = i + 1;
            }
        }
        out.add(text.substring(from));
        return out;
    }

    /** blend.PROGRAM and blend.PROGRAM.colortexN by buffer, -1 for all of them; null when the pack says nothing. */
    public static Map<Integer, Blend> blends(ShaderPack pack, String program) {
        if (pack.nativeReader != null) {
            Program nativeProgram = pack.nativeReader.binding(program);
            return nativeProgram == null ? null : nativeProgram.blend;
        }
        Map<Integer, Blend> out = new HashMap<>();
        Blend all = blend(pack.props.get("blend." + program));
        if (all != null) out.put(-1, all);
        for (int i = 0; i < 16; i++) {
            for (String n : names(i)) {
                Blend b = blend(pack.props.get("blend." + program + "." + n));
                if (b == null) continue;
                out.put(i, b);
                break;
            }
        }
        return out.isEmpty() ? null : out;
    }

    static Blend blend(String v) {
        if (v == null) return null;
        String[] t = v.trim().split("\\s+");
        if (t[0].equalsIgnoreCase("off")) return new Blend(true, 1, 0, 1, 0);
        if (t.length < 2) return null;
        int src = factor(t[0]), dst = factor(t[1]);
        return new Blend(false, src, dst, t.length > 2 ? factor(t[2]) : src, t.length > 3 ? factor(t[3]) : dst);
    }

    private static int factor(String name) {
        return switch (name.toUpperCase(Locale.ROOT)) {
            case "ZERO" -> 0;
            case "ONE" -> 1;
            case "SRC_COLOR" -> 0x300;
            case "ONE_MINUS_SRC_COLOR" -> 0x301;
            case "SRC_ALPHA" -> 0x302;
            case "ONE_MINUS_SRC_ALPHA" -> 0x303;
            case "DST_ALPHA" -> 0x304;
            case "ONE_MINUS_DST_ALPHA" -> 0x305;
            case "DST_COLOR" -> 0x306;
            case "ONE_MINUS_DST_COLOR" -> 0x307;
            case "SRC_ALPHA_SATURATE" -> 0x308;
            default -> 1;
        };
    }

    /** noisetex for packs that bring none: random bytes, smooth and repeating. */
    static Texture noise(int size) {
        Texture t = new Texture();
        t.name = "noisetex";
        t.raw = true;
        t.width = t.height = size;
        t.blur = true;
        t.data = new byte[size * size * 4];
        java.util.Random r = new java.util.Random(0x5EED);
        for (int i = 0; i < t.data.length; i++) t.data[i] = (byte) r.nextInt(256);
        return t;
    }
}
