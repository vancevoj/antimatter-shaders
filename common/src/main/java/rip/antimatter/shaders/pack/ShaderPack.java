package rip.antimatter.shaders.pack;

import rip.antimatter.shaders.glsl.Rebuild;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A loaded shader pack: its files, options, shaders.properties (after the preprocessor), custom uniforms, and the
 * program lookup with fallbacks and dimension folders. Pure data: no GL, no Minecraft, so it is unit tested.
 */
public final class ShaderPack {
    NativeReader nativeReader;

    public boolean nativeFormat() {
        return nativeReader != null;
    }

    public boolean nativeLighting() {
        return nativeReader != null && nativeReader.lights;
    }

    /** Red, green and blue of the lamps of a native pack by the number of their group. */
    public Map<Integer, float[]> lampColours() {
        return nativeReader == null ? Map.of() : nativeReader.spec.lamps;
    }
    /** Whether a native pack reads the volume of noise ({@link NoiseVolume}). */
    public boolean noise() {
        return nativeReader != null && nativeReader.spec.noise;
    }
    public final PackSource src;
    public final Options options;
    /** Macros every pack file sees: the standard macros (MC_VERSION, MC_GL_VERSION, ...) and the option macros. */
    public final Map<String, String> macros;
    /** shaders.properties after the preprocessor, continuation lines joined; the last value of a key wins. */
    public final Map<String, String> props;
    /** The macros at the end of shaders.properties: standard ones, options, and its own #defines. */
    public Map<String, String> settings = Map.of();
    /** Custom variables and uniforms in file order. */
    public final List<Custom> custom = new ArrayList<>();
    /** dimension.properties: folder name to dimension ids (Iris format), or empty. */
    public final Map<String, List<String>> dimensions = new LinkedHashMap<>();
    public final List<String> warnings = java.util.Collections.synchronizedList(new ArrayList<>()); // programs load on several threads
    private final Map<String, String> standard;
    /**
     * The shared Shadow quality applied to this pack's shadowMapResolution and shadowDistance consts when its sources
     * are read ({@link ShadowLimit#NONE}: the pack's values). Set before the pipeline reads any program.
     */
    public volatile ShadowLimit shadowLimit = ShadowLimit.NONE;
    /** The full size is put together from smaller pictures of several frames, and the part of the width and height it draws then, 0: the usual one ({@link SmallPicture}). */
    public boolean joins;
    public float size;

    public record Custom(boolean uniform, String type, String name, Expr.Node expr, String source) {
    }

    /** One program's sources, includes expanded and options applied. */
    public record Program(String name, String folder, String vsh, String gsh, String fsh) {
    }

    private ShaderPack(PackSource src, Map<String, String> standard, Options options) {
        this.src = src;
        this.standard = standard;
        this.options = options;
        this.macros = new LinkedHashMap<>(standard);
        this.macros.putAll(options.macros());
        this.props = new LinkedHashMap<>();
    }

    /**
     * Loads a pack. {@code standard}: the standard macros; {@code optionFile}: the per-pack option file text, or null.
     */
    public static ShaderPack load(PackSource src, Map<String, String> standard, String optionFile) throws IOException {
        long ts = rip.antimatter.shaders.render.StallProbe.ON ? rip.antimatter.shaders.render.StallProbe.start() : 0;
        ShaderPack pack = load0(src, standard, optionFile);
        if (rip.antimatter.shaders.render.StallProbe.ON) rip.antimatter.shaders.render.StallProbe.program("pack_load", src.name, ts);
        return pack;
    }

    private static ShaderPack load0(PackSource src, Map<String, String> standard, String optionFile) throws IOException {
        var nativePack = rip.antimatter.shaders.fast.FastPack.tryLoad(src);
        if (nativePack != null) {
            ShaderPack host = new ShaderPack(src, new LinkedHashMap<>(standard), new Options());
            host.nativeReader = new NativeReader(host, nativePack, optionFile);
            return host;
        }
        Map<String, String> glsl = new LinkedHashMap<>();
        for (String p : src.list()) {
            String l = p.toLowerCase(Locale.ROOT);
            if (p.startsWith("shaders/") && (l.endsWith(".vsh") || l.endsWith(".fsh") || l.endsWith(".gsh") || l.endsWith(".csh")
                    || l.endsWith(".glsl") || l.endsWith(".inc"))) {
                glsl.put(p, src.text(p));
            }
        }
        // files included under other names (Sildur's shaders.settings) hold options too
        List<String> todo = new ArrayList<>(glsl.keySet());
        while (!todo.isEmpty()) {
            String p = todo.remove(todo.size() - 1);
            String dir = p.contains("/") ? p.substring(0, p.lastIndexOf('/')) : "";
            for (String line : glsl.get(p).split("\n")) {
                Matcher m = INCLUDE.matcher(line);
                if (m.find()) {
                    String inc = m.group(1).trim();
                    String target = normalize(inc.startsWith("/") ? "shaders" + inc : (dir.isEmpty() ? inc : dir + "/" + inc));
                    if (!glsl.containsKey(target)) {
                        String text = src.text(target);
                        if (text != null) {
                            glsl.put(target, text);
                            todo.add(target);
                        }
                    }
                }
            }
        }
        Options o = Options.discover(glsl);
        o.load(optionFile);
        if (withoutCompute) {
            computeOnly(src.text("shaders/shaders.properties"), glsl.keySet(), o);
        }
        ShaderPack pack = new ShaderPack(src, new LinkedHashMap<>(standard), o);
        PackFlags.define(pack);
        pack.readProperties();
        pack.readDimensions();
        for (String name : o.off) {
            pack.warnings.add(name + " needs compute programs: off");
        }
        return pack;
    }

    /** Set by a version of the add-on that does not run compute programs (1.21.1). */
    public static volatile boolean withoutCompute;

    private static final Pattern ENABLED = Pattern.compile("(?m)^\\s*program\\.((?:[\\w.-]+/)?\\w+)\\.enabled\\s*[=:]\\s*([A-Za-z_]\\w*)\\s*$");

    /** Finds the switches of programs that only exist as compute programs (Photon: deferred4_a = SH_SKYLIGHT). */
    static void computeOnly(String properties, java.util.Set<String> files, Options o) {
        if (properties == null) {
            return;
        }
        Matcher m = ENABLED.matcher(properties);
        while (m.find()) {
            String program = "shaders/" + m.group(1);
            Options.Option option = o.all.get(m.group(2));
            if (option != null && option.toggle && files.contains(program + ".csh") && !files.contains(program + ".fsh")) {
                o.off.add(option.name);
            }
        }
    }

    // ---------------------------------------------------------------- properties

    /** A property file of the pack run through the preprocessor and split into keys (continuation lines joined). */
    public Map<String, String> propertyFile(String path) throws IOException {
        return propertyFile(path, new Cpp(macros));
    }

    /** {@code cpp}: afterwards it knows the macros the file defines itself. */
    private Map<String, String> propertyFile(String path, Cpp cpp) throws IOException {
        String text = src.text(path);
        Map<String, String> out = new LinkedHashMap<>();
        if (text == null) {
            return out;
        }
        List<String> live = cpp.run(Arrays.asList(text.replace("\r", "").split("\n", -1)), false);
        StringBuilder cur = new StringBuilder();
        for (String line : live) {
            String t = line.trim();
            if (cur.isEmpty() && (t.isEmpty() || t.startsWith("#") || t.startsWith("!"))) {
                continue;
            }
            if (t.endsWith("\\")) {
                cur.append(t, 0, t.length() - 1).append(' ');
                continue;
            }
            cur.append(t);
            String entry = cur.toString();
            cur.setLength(0);
            int eq = entry.indexOf('=');
            if (eq <= 0) {
                continue;
            }
            out.remove(entry.substring(0, eq).trim()); // keep file order of the last value
            out.put(entry.substring(0, eq).trim(), entry.substring(eq + 1).trim());
        }
        return out;
    }

    private void readProperties() throws IOException {
        Cpp cpp = new Cpp(macros);
        props.putAll(propertyFile("shaders/shaders.properties", cpp));
        settings = cpp.macros;
        java.util.Set<String> own = new java.util.HashSet<>();
        for (String k : props.keySet()) {
            String[] parts = k.split("\\.", 3);
            if (parts.length == 3 && (parts[0].equals("uniform") || parts[0].equals("variable"))) {
                own.add(parts[2]);
            }
        }
        for (Map.Entry<String, String> e : props.entrySet()) {
            String k = e.getKey();
            boolean uni = k.startsWith("uniform.");
            if (!uni && !k.startsWith("variable.")) {
                continue;
            }
            String[] parts = k.split("\\.", 3);
            if (parts.length != 3) {
                continue;
            }
            try {
                String text = withMacros(e.getValue(), cpp.macros, own);
                custom.add(new Custom(uni, parts[1], parts[2], Expr.parse(text), text));
            } catch (RuntimeException ex) {
                warnings.add("custom " + k + ": " + ex.getMessage());
            }
        }
    }

    private static final Pattern NAME = Pattern.compile("(?<![\\w.])[A-Za-z_]\\w*");

    /** A value of shaders.properties with the options' values in place of their names. */
    public String withOptions(String value) {
        if (nativeReader != null) return value;
        return withMacros(value, settings, java.util.Set.of()).replace("(", "").replace(")", "").trim(); // plain numbers and words, no expressions
    }

    /** An expression with the values of options and macros in place of their names (10.0 / FOG); the pack's own uniforms keep theirs. */
    static String withMacros(String expr, Map<String, String> macros, java.util.Set<String> own) {
        Matcher m = NAME.matcher(expr);
        StringBuilder out = new StringBuilder();
        while (m.find()) {
            String v = own.contains(m.group()) ? null : macros.get(m.group());
            for (int i = 0; i < 8 && v != null && macros.get(v) != null; i++) {
                v = macros.get(v);
            }
            m.appendReplacement(out, Matcher.quoteReplacement(v == null || v.isBlank() || v.startsWith(Cpp.FUNCTION) ? m.group() : "(" + v.trim() + ")"));
        }
        return m.appendTail(out).toString();
    }

    private void readDimensions() throws IOException {
        Map<String, String> d = propertyFile("shaders/dimension.properties");
        for (Map.Entry<String, String> e : d.entrySet()) {
            if (e.getKey().startsWith("dimension.")) {
                dimensions.put(e.getKey().substring("dimension.".length()), List.of(e.getValue().trim().split("\\s+")));
            }
        }
    }

    // ---------------------------------------------------------------- dimensions and programs

    /**
     * The folder whose programs render this dimension: a dimension.properties folder (Iris), else world0 (overworld),
     * world-1 (nether), world1 (the end) when present (OptiFine), else "shaders".
     */
    public String folderFor(String dimensionId) {
        if (nativeReader != null) return nativeReader.folderFor(dimensionId);
        if (!dimensions.isEmpty()) {
            String star = null;
            for (Map.Entry<String, List<String>> e : dimensions.entrySet()) {
                for (String id : e.getValue()) {
                    if (id.equals(dimensionId)) {
                        return "shaders/" + e.getKey();
                    }
                    if (id.equals("*")) {
                        star = e.getKey();
                    }
                }
            }
            return star != null ? "shaders/" + star : "shaders";
        }
        String legacy = switch (dimensionId) {
            case "minecraft:overworld" -> "world0";
            case "minecraft:the_nether" -> "world-1";
            case "minecraft:the_end" -> "world1";
            default -> null;
        };
        if (legacy != null && src.isDir("shaders/" + legacy)) {
            return "shaders/" + legacy;
        }
        return "shaders";
    }

    /** Fallback chains of the gbuffers and shadow programs (published shaders.txt table plus Iris's newer programs). */
    public static final Map<String, String> FALLBACK = new HashMap<>();

    static {
        String[][] f = {
                {"gbuffers_line", "gbuffers_basic"}, {"gbuffers_textured", "gbuffers_basic"},
                {"gbuffers_textured_lit", "gbuffers_textured"}, {"gbuffers_skybasic", "gbuffers_basic"},
                {"gbuffers_skytextured", "gbuffers_textured"}, {"gbuffers_clouds", "gbuffers_textured"},
                {"gbuffers_terrain", "gbuffers_textured_lit"}, {"gbuffers_terrain_solid", "gbuffers_terrain"},
                {"gbuffers_terrain_cutout", "gbuffers_terrain"}, {"gbuffers_damagedblock", "gbuffers_terrain"},
                {"gbuffers_block", "gbuffers_terrain"}, {"gbuffers_block_translucent", "gbuffers_block"},
                {"gbuffers_beaconbeam", "gbuffers_textured"}, {"gbuffers_item", "gbuffers_textured_lit"},
                {"gbuffers_entities", "gbuffers_textured_lit"}, {"gbuffers_entities_translucent", "gbuffers_entities"},
                {"gbuffers_entities_glowing", "gbuffers_entities"}, {"gbuffers_armor_glint", "gbuffers_textured"},
                {"gbuffers_spidereyes", "gbuffers_textured"}, {"gbuffers_hand", "gbuffers_textured_lit"},
                {"gbuffers_hand_water", "gbuffers_hand"}, {"gbuffers_weather", "gbuffers_textured_lit"},
                {"gbuffers_water", "gbuffers_terrain"}, {"gbuffers_particles", "gbuffers_textured_lit"},
                {"gbuffers_particles_translucent", "gbuffers_particles"}, {"gbuffers_lightning", "gbuffers_entities"},
                {"shadow_solid", "shadow"}, {"shadow_cutout", "shadow"}, {"shadow_water", "shadow"},
                {"shadow_entities", "shadow"}, {"shadow_block", "shadow"},
        };
        for (String[] p : f) {
            FALLBACK.put(p[0], p[1]);
        }
    }

    /** True when the program has both stages in the folder and shaders.properties does not disable it. */
    public boolean has(String folder, String name) {
        if (nativeReader != null) return nativeReader.has(folder, name);
        if (!enabled(folder, name)) {
            return false;
        }
        return src.exists(folder + "/" + name + ".vsh") && src.exists(folder + "/" + name + ".fsh");
    }

    public boolean enabled(String folder, String name) {
        if (nativeReader != null) return nativeReader.enabled(folder, name);
        String dimKey = folder.equals("shaders") ? null : folder.substring("shaders/".length()) + "/" + name;
        String expr = dimKey != null ? props.get("program." + dimKey + ".enabled") : null;
        // shadow.enabled=true asks for the shadow pass whatever the program's own switch says: packs that draw no
        // shadows still write the land into their voxels there (Just Colored Lighting)
        boolean asked = (name.equals("shadow") || name.startsWith("shadow_")) && "true".equals(props.get("shadow.enabled"));
        if (expr == null && !asked) {
            expr = props.get("program." + name + ".enabled");
        }
        return expr == null || new Cpp(settings).evalBool(expr);
    }

    /** The program that renders {@code name} in this folder, following fallbacks, or null (vanilla rendering). */
    public Program resolve(String folder, String name) throws IOException {
        if (nativeReader != null) return nativeReader.program(folder, name);
        String n = name;
        int guard = 0;
        while (n != null && guard++ < 16) {
            if (has(folder, n)) {
                return program(folder, n);
            }
            n = FALLBACK.get(n);
        }
        return null;
    }

    /** The deferred, composite (and similar) passes present in this folder, in order: name, name1, ... name99. */
    public List<String> passes(String folder, String prefix) {
        if (nativeReader != null) return nativeReader.passes(folder, prefix);
        List<String> out = new ArrayList<>();
        for (int i = 0; i < 100; i++) {
            String n = i == 0 ? prefix : prefix + i;
            if (has(folder, n)) {
                out.add(n);
            }
        }
        return out;
    }

    /**
     * What was read already. One program is asked for by several roles, chunk layers and checks, and its text costs tens of milliseconds each time
     * (Complementary's took seconds of the game's own thread when shaders were switched on). Any thread; what two make at once is equal, one of them stays.
     */
    private record Kept(java.util.function.UnaryOperator<Program> changes, ShadowLimit limit, boolean joins, Map<String, String> chosen, Map<String, Program> programs, Map<String, List<String>> live, Map<String, List<Piece>> files) {
    }

    /** Part of a file as programs get it: lines, or a file that is included there. */
    private record Piece(String lines, String include) {
    }

    private volatile java.lang.ref.SoftReference<Kept> kept = new java.lang.ref.SoftReference<>(null);

    private Kept kept() {
        Kept k = kept.get();
        if (k == null || k.changes != changes || k.limit != shadowLimit || k.joins != joins || !k.chosen.equals(options.chosen)) {
            k = new Kept(changes, shadowLimit, joins, new HashMap<>(options.chosen), new java.util.concurrent.ConcurrentHashMap<>(), new java.util.concurrent.ConcurrentHashMap<>(),
                    new java.util.concurrent.ConcurrentHashMap<>());
            kept = new java.lang.ref.SoftReference<>(k);
        }
        return k;
    }

    /** All programs are made: the texts go, tens of megabytes. Whoever asks again gets them made again. */
    public void forget() {
        kept = new java.lang.ref.SoftReference<>(null);
    }

    public Program program(String folder, String name) throws IOException {
        if (nativeReader != null) return nativeReader.program(folder, name);
        Kept k = kept();
        String key = folder + "/" + name;
        Program p = k.programs.get(key);
        if (p != null) return p;
        p = read(folder, name);
        Program other = k.programs.putIfAbsent(key, p);
        return other != null ? other : p;
    }

    private Program read(String folder, String name) throws IOException {
        String v = expand(folder + "/" + name + ".vsh");
        String g = src.exists(folder + "/" + name + ".gsh") ? expand(folder + "/" + name + ".gsh") : null;
        String f = expand(folder + "/" + name + ".fsh");
        Program p = new Program(name, folder, v, g, f);
        return changes == null ? p : changes.apply(p);
    }

    /** What is changed in every program before anything reads it (1.21.1, {@link rip.antimatter.shaders.glsl.Rebuild}); null: nothing. */
    public java.util.function.UnaryOperator<Program> changes;

    // ---------------------------------------------------------------- includes

    /** The path in quotes or angle brackets; Phoxel writes it without either. */
    private static final Pattern INCLUDE = Pattern.compile("^\\s*#\\s*include\\s+(?:[\"<](?=[^\">]+[\">]))?((?<=[\"<])[^\">]+|[^\\s\"<>]+)");

    /** Characters of one expanded source: files that include each other twice double with every level. */
    private static final int MOST = 1 << 25;

    /** A source file with its #include lines replaced by the included files (options applied to each). */
    public String expand(String path) throws IOException {
        if (nativeReader != null) throw new IOException("Native graphs have no file stages");
        StringBuilder sb = new StringBuilder();
        expand(kept(), path, sb, 0);
        return sb.toString();
    }

    private void expand(Kept k, String path, StringBuilder out, int depth) throws IOException {
        List<Piece> pieces = k.files.get(path);
        if (pieces == null) {
            pieces = pieces(k, path);
            if (pieces == null) {
                out.append("// antimatter_shaders: missing include ").append(path).append('\n');
                warnings.add("missing file " + path);
                return;
            }
            k.files.put(path, pieces);
        }
        if (out.length() > MOST) throw new IOException(path + ": the includes of this pack never end");
        for (Piece p : pieces) {
            if (p.include == null) {
                out.append(p.lines);
            } else if (depth >= 32) {
                out.append("// antimatter_shaders: include too deep\n");
            } else {
                expand(k, p.include, out, depth + 1);
            }
        }
    }

    /** A file with the options applied, cut at its #include lines; null: there is none. Every program that includes it gets the same. */
    private List<Piece> pieces(Kept k, String path) throws IOException {
        String text = src.text(path);
        if (text == null) return null;
        text = k.limit.apply(options.apply(text.replace("\r", "")));
        if (k.joins) text = Rebuild.complete(text);
        String dir = path.contains("/") ? path.substring(0, path.lastIndexOf('/')) : "";
        List<Piece> out = new ArrayList<>();
        StringBuilder lines = new StringBuilder();
        for (String line : text.split("\n", -1)) {
            Matcher m = line.indexOf('#') < 0 ? null : INCLUDE.matcher(line);
            if (m == null || !m.find()) {
                lines.append(line).append('\n');
                continue;
            }
            if (!lines.isEmpty()) out.add(new Piece(lines.toString(), null));
            lines.setLength(0);
            String inc = m.group(1).trim();
            out.add(new Piece(null, normalize(inc.startsWith("/") ? "shaders" + inc : (dir.isEmpty() ? inc : dir + "/" + inc))));
        }
        if (!lines.isEmpty()) out.add(new Piece(lines.toString(), null));
        return out;
    }

    /** A line of an expanded source: the pack file it comes from and its 1-based line there (0: a generated line). */
    public record Origin(String file, int line) {
    }

    /** Where each line of {@link #expand}'s output comes from, in output order (the same walk, without the text). */
    public List<Origin> origins(String path) throws IOException {
        if (nativeReader != null) return List.of();
        List<Origin> out = new ArrayList<>();
        origins(path, out, 0);
        return out;
    }

    private void origins(String path, List<Origin> out, int depth) throws IOException {
        String text = src.text(path);
        if (text == null) {
            out.add(new Origin(path, 0));
            return;
        }
        text = options.apply(text.replace("\r", ""));
        String dir = path.contains("/") ? path.substring(0, path.lastIndexOf('/')) : "";
        String[] lines = text.split("\n", -1);
        for (int i = 0; i < lines.length; i++) {
            Matcher m = INCLUDE.matcher(lines[i]);
            if (m.find()) {
                if (depth >= 32) {
                    out.add(new Origin(path, i + 1));
                    continue;
                }
                String inc = m.group(1).trim();
                String target = inc.startsWith("/") ? "shaders" + inc : (dir.isEmpty() ? inc : dir + "/" + inc);
                origins(normalize(target), out, depth + 1);
                continue;
            }
            out.add(new Origin(path, i + 1));
        }
    }

    static String normalize(String p) {
        List<String> parts = new ArrayList<>();
        for (String s : p.split("/")) {
            if (s.isEmpty() || s.equals(".")) {
                continue;
            }
            if (s.equals("..")) {
                if (!parts.isEmpty()) {
                    parts.remove(parts.size() - 1);
                }
                continue;
            }
            parts.add(s);
        }
        return String.join("/", parts);
    }

    // ---------------------------------------------------------------- directives

    /** The live lines of a program stage's source under the pack's macros (for directives hidden behind #if). */
    public List<String> live(String source) {
        if (nativeReader != null) return nativeReader.live(source);
        Kept k = kept();
        List<String> l = k.live.get(source);
        if (l == null) k.live.put(source, l = java.util.Collections.unmodifiableList(new Cpp(standard).run(Arrays.asList(source.split("\n", -1)), false)));
        return l;
    }

    private static final Pattern DRAWBUFFERS = Pattern.compile("/\\*\\s*DRAWBUFFERS\\s*:\\s*([0-9]+)\\s*\\*/");
    private static final Pattern RENDERTARGETS = Pattern.compile("/\\*\\s*RENDERTARGETS\\s*:\\s*([0-9,\\s]+?)\\s*\\*/");

    /** The buffers a fragment stage writes ({@code DRAWBUFFERS} or {@code RENDERTARGETS}, the last live one), or null. */
    public static int[] drawBuffers(List<String> liveFsh) {
        if (liveFsh instanceof NativeReader.Lines n) return n.targets;
        int[] found = null;
        for (String line : liveFsh) {
            Matcher m = DRAWBUFFERS.matcher(line);
            while (m.find()) {
                String d = m.group(1);
                found = new int[d.length()];
                for (int i = 0; i < d.length(); i++) {
                    found[i] = d.charAt(i) - '0';
                }
            }
            m = RENDERTARGETS.matcher(line);
            while (m.find()) {
                String[] parts = m.group(1).split(",");
                List<Integer> l = new ArrayList<>();
                for (String s : parts) {
                    if (!s.isBlank()) {
                        l.add(Integer.parseInt(s.trim()));
                    }
                }
                found = l.stream().mapToInt(Integer::intValue).toArray();
            }
        }
        return found;
    }

    /** Buffer index of a colortex name or legacy alias (gcolor 0, gdepth 1, gnormal 2, composite 3, gaux1-4 4-7), or -1. */
    public static int bufferIndex(String name) {
        switch (name) {
            case "gcolor":
                return 0;
            case "gdepth":
                return 1;
            case "gnormal":
                return 2;
            case "composite":
                return 3;
            case "gaux1":
                return 4;
            case "gaux2":
                return 5;
            case "gaux3":
                return 6;
            case "gaux4":
                return 7;
            default:
                if (name.startsWith("colortex")) {
                    try {
                        int i = Integer.parseInt(name, 8, name.length(), 10);
                        return i >= 0 && i < 16 ? i : -1;
                    } catch (NumberFormatException e) {
                        return -1;
                    }
                }
                return -1;
        }
    }

    private static final Pattern CONST_DIRECTIVE = Pattern.compile("^\\s*const\\s+(int|float|bool|vec4)\\s+(\\w+)\\s*=\\s*([^;]+);");
    /** The same for a format in a comment of one line, where one or more stand. Only formats: around anything else such a comment means "not this". */
    private static final Pattern LINE_COMMENT = Pattern.compile("^\\s*/\\*(.*?)\\*/");
    private static final Pattern FORMAT_IN_COMMENT = Pattern.compile("\\bconst\\s+int\\s+(\\w+Format)\\s*=\\s*(\\w+)\\s*;");
    private static final Pattern LEGACY_FORMAT = Pattern.compile("/\\*\\s*(\\w+)FORMAT\\s*:\\s*(\\w+)\\s*\\*/");

    /**
     * Const directives found on live lines (buffer formats, clears, shadow settings): name to value text. A line has to
     * begin with const; inside of a block comment it counts, as packs hide formats from the compiler there, behind two
     * slashes it does not (OptiFine and Iris read them so). A format is also read from a line that is a comment of its own.
     */
    public static Map<String, String> constDirectives(List<String> live) {
        if (live instanceof NativeReader.Lines n) return n.constants;
        Map<String, String> out = new LinkedHashMap<>();
        for (String line : live) {
            Matcher m = CONST_DIRECTIVE.matcher(line);
            while (m.find()) {
                out.put(m.group(2), m.group(3).trim());
            }
            Matcher c = LINE_COMMENT.matcher(line);
            if (c.find()) {
                Matcher f = FORMAT_IN_COMMENT.matcher(c.group(1));
                while (f.find()) {
                    out.put(f.group(1), f.group(2));
                }
            }
            Matcher l = LEGACY_FORMAT.matcher(line);
            while (l.find()) {
                String key = l.group(1).toLowerCase(Locale.ROOT);
                out.put(key + "Format", l.group(2));
            }
        }
        return out;
    }

    /** Standard macros for a GL context (shaders.txt, Standard Macros A to J). */
    public static Map<String, String> standardMacros(int glVersion, int glslVersion, String vendor, String renderer,
                                                     java.util.Set<String> extensions) {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("MC_VERSION", "12101");
        m.put("MC_GL_VERSION", String.valueOf(glVersion));
        m.put("MC_GLSL_VERSION", String.valueOf(glslVersion));
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        m.put(os.contains("win") ? "MC_OS_WINDOWS" : os.contains("mac") ? "MC_OS_MAC" : os.contains("linux") ? "MC_OS_LINUX" : "MC_OS_OTHER", "");
        String v = vendor == null ? "" : vendor.toLowerCase(Locale.ROOT);
        String r = renderer == null ? "" : renderer.toLowerCase(Locale.ROOT);
        m.put(v.contains("nvidia") ? "MC_GL_VENDOR_NVIDIA" : v.contains("ati") || v.contains("amd") ? "MC_GL_VENDOR_AMD"
                : v.contains("intel") ? "MC_GL_VENDOR_INTEL" : v.contains("mesa") ? "MC_GL_VENDOR_MESA"
                : v.contains("x.org") ? "MC_GL_VENDOR_XORG" : "MC_GL_VENDOR_OTHER", "");
        m.put(r.contains("geforce") ? "MC_GL_RENDERER_GEFORCE" : r.contains("quadro") ? "MC_GL_RENDERER_QUADRO"
                : r.contains("radeon") ? "MC_GL_RENDERER_RADEON" : r.contains("intel") ? "MC_GL_RENDERER_INTEL"
                : r.contains("gallium") || r.contains("llvmpipe") ? "MC_GL_RENDERER_GALLIUM" : r.contains("mesa") ? "MC_GL_RENDERER_MESA"
                : "MC_GL_RENDERER_OTHER", "");
        for (String e : new java.util.TreeSet<>(extensions)) { // a fixed order: the same source text every session
            if (e.startsWith("GL_")) {
                m.put("MC_" + e, "");
            }
        }
        m.put("MC_RENDER_QUALITY", "1.0");
        m.put("MC_SHADOW_QUALITY", "1.0");
        m.put("MC_HAND_DEPTH", "0.125");
        m.put("IS_IRIS", "");
        // the material maps are always there (neutral ones where no resource pack has any): Bliss declares what it needs behind these
        m.put("MC_NORMAL_MAP", "");
        m.put("MC_SPECULAR_MAP", "");
        m.put("ANTIMATTER_SHADERS", "1");
        PackFlags.distant(m);
        String[] stages = {"NONE", "SKY", "SUNSET", "CUSTOM_SKY", "SUN", "MOON", "STARS", "VOID", "TERRAIN_SOLID",
                "TERRAIN_CUTOUT_MIPPED", "TERRAIN_CUTOUT", "ENTITIES", "BLOCK_ENTITIES", "DESTROY", "OUTLINE", "DEBUG",
                "HAND_SOLID", "TERRAIN_TRANSLUCENT", "TRIPWIRE", "PARTICLES", "CLOUDS", "RAIN_SNOW", "WORLD_BORDER",
                "HAND_TRANSLUCENT"};
        for (int i = 0; i < stages.length; i++) {
            m.put("MC_RENDER_STAGE_" + stages[i], String.valueOf(i));
        }
        return m;
    }

    public Map<String, String> standard() {
        return standard;
    }
}
