package rip.antimatter.shaders.fast;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import rip.antimatter.shaders.pack.PackSource;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * An Antimatter native shader pack: {@code shaders/antimatter.json} and the GLSL files it names (docs/FORMAT.md).
 * Parsed and checked once at load; no GL here. The engine ({@link Plan}, {@link Codegen}, {@link FastPipeline}) turns
 * it into the cheapest frame that shows the same picture.
 */
public final class FastPack {
    public static final String FILE = "shaders/antimatter.json";
    public static final int VERSION = 1;

    /**
     * Values every frame has without a pass: the world's color, Minecraft's depth, the depth before translucent terrain
     * (a copy, made only while a pass reads it), the two optional G-buffer channels, and the sun's shadow map.
     */
    public static final Set<String> BUILTIN = Set.of("color", "depth", "depth_opaque", "normal", "material", "shadow", "shadow_opaque", "shadow_color");
    /** Built-in values that hold depth (reads give it in every channel). */
    public static final Set<String> DEPTHS = Set.of("depth", "depth_opaque", "shadow", "shadow_opaque");
    /** The sink: the pass that writes it draws into Minecraft's main target. */
    public static final String SCREEN = "screen";
    /** Per-frame conditions a pass can run under (bit = index). */
    public static final List<String> CONDITIONS = List.of("sky_visible", "sun_visible", "day", "night", "underwater", "in_lava", "raining", "thunder");

    public final String name;
    public final List<String> levels;
    /** Fixed level index, or -1: the frame governor picks (auto). */
    public final int defaultLevel;
    /** In auto, the share of the target frame interval the pack's passes may take at most. */
    public final double budget;
    /** The material file (shaders/ relative path) for the generated gbuffers programs, or null: vanilla's shading. */
    public final String material;
    /** The material's vertex stage file (defines vec4 vertexStage(AmVertex v)), or null. */
    public final String materialVertex;
    public final Map<String, String> defines;
    public final List<Pass> passes;
    /** The shadow map the pack asks for (size, reach, from which level), or null: none. */
    public ShadowSpec shadow;
    /** Block id groups ("id": ["minecraft:water", ...]) for s.blockId; read from the vertex once Antimatter's mesher writes ids. */
    public final Map<Integer, List<String>> blocks = new LinkedHashMap<>();
    /**
     * The colours of the lamps among them ("lamps": {"12": [0.07, 0.79, 1.0], ...}): the packs' own functions get them as {@code vec3 lampColor(int id)} from
     * {@code /lib/lamps.glsl}, and the light of placed lamps has them too (lamps/PlacedLamps). A block that is in no such group shines like a torch.
     */
    public final Map<Integer, float[]> lamps = new java.util.TreeMap<>();
    /** {@code "noise": true}: the pack reads {@code am_noise(vec3)}, a volume of noise that the loader makes (pack/NoiseVolume). */
    public boolean noise;
    private static final String LAMPS = "lib/lamps.glsl";
    /** The material calls am_shadow (the shadow map is then needed at every level the pack's shadow spec allows). */
    public boolean materialShadows;
    /**
     * The frame program ("frame": {"file": ..., "size": [w, h]}): vec4 frameValue(ivec2 p) runs once per frame into a
     * small RGBA16F texture before the world draws; the material and every pass read it (am_frame, am_frameSample).
     * Per-frame constants and lookup tables of a pack cost one fetch per pixel instead of their math. Null: none.
     */
    public FrameSpec frame;
    /**
     * The sky file ("sky": "sky.glsl", defines vec4 sky(vec3 dir)): the engine draws vanilla's sky disc, the lower sky
     * and the void with it, so the pack's sky shows at every level (no pass needed) and the sunrise fan is left out.
     * Vanilla's sun, moon and stars draw on top as before. Null: vanilla's sky.
     */
    public String sky;
    /**
     * The clouds file ("clouds": "clouds.glsl", defines vec4 clouds(vec3 pos, vec3 normal, vec4 color)): the engine
     * draws vanilla's cloud mesh with it at every level. Null: vanilla's clouds.
     */
    public String clouds;
    /** The file with {@code vec4 weather(AmDrop)}: how a column of rain or snow looks, or null: as the game draws it. Native packs only. */
    public String weather;
    /** {@code "shadow": {"glass": true}}: what is see-through throws its color. {@code shadow_opaque} is the sun map without it, {@code shadow_color} the color. */
    public boolean glass;

    public record FrameSpec(String file, int width, int height) {
    }

    /** {@code level}: lowest level that draws the map. */
    public record ShadowSpec(int resolution, float distance, int level) {
    }
    /** Every GLSL file the pack can include, by shaders/ relative path. */
    final Map<String, String> files;
    public final List<String> warnings = new ArrayList<>();

    /**
     * One input of a pass. {@code prev}: last frame's value of a history output. {@code alias}: the name the pass's
     * GLSL uses instead ("src=bloom_q"), so one file serves passes that read different values.
     */
    public record Input(String value, boolean optional, boolean prev, String alias) {
        /** The value as the engine binds it (one texture per key). */
        public String key() {
            return prev ? value + "_prev" : value;
        }

        /** The identifier the pass's GLSL uses for it. */
        public String glsl() {
            return alias != null ? alias : key();
        }
    }

    public static final class Pass {
        public final int index;
        public final String name;
        /** shaders/ relative paths. */
        public final String fragment;
        public final String compute;
        public final int[] workgroup;
        public final List<Input> inputs;
        public final String out;
        public final String format;
        /** Resolution relative to the screen, or 0 with a fixed {@link #width} x {@link #height}. */
        public final float scale;
        public final int width;
        public final int height;
        public final boolean history;
        public final float[] clear;
        public final int minLevel;
        public final int maxLevel;
        /** Condition bits that must be on, and bits that must be off. */
        public final int whenOn;
        public final int whenOff;
        public final Map<String, String> defines;
        public final boolean nearest;
        /** Per input: read only at the pass's own pixel (AM_LOAD), so the producer may be fused into this pass. */
        final Map<String, Boolean> pointwise = new HashMap<>();

        Pass(int index, String name, String fragment, String compute, int[] workgroup, List<Input> inputs, String out, String format,
             float scale, int width, int height, boolean history, float[] clear, int minLevel, int maxLevel, int whenOn, int whenOff,
             Map<String, String> defines, boolean nearest) {
            this.index = index;
            this.name = name;
            this.fragment = fragment;
            this.compute = compute;
            this.workgroup = workgroup;
            this.inputs = inputs;
            this.out = out;
            this.format = format;
            this.scale = scale;
            this.width = width;
            this.height = height;
            this.history = history;
            this.clear = clear;
            this.minLevel = minLevel;
            this.maxLevel = maxLevel;
            this.whenOn = whenOn;
            this.whenOff = whenOff;
            this.defines = defines;
            this.nearest = nearest;
        }

        public boolean screen() {
            return SCREEN.equals(out);
        }

        /** Same output size as another pass (fusion needs it). */
        boolean sameSize(Pass o) {
            return scale == o.scale && width == o.width && height == o.height;
        }

        public boolean pointwise(String glslName) {
            return pointwise.getOrDefault(glslName, true);
        }

        @Override
        public String toString() {
            return name;
        }
    }

    private FastPack(String name, List<String> levels, int defaultLevel, double budget, String material, String materialVertex,
                     Map<String, String> defines, List<Pass> passes, Map<String, String> files) {
        this.name = name;
        this.levels = levels;
        this.defaultLevel = defaultLevel;
        this.budget = budget;
        this.material = material;
        this.materialVertex = materialVertex;
        this.defines = defines;
        this.passes = passes;
        this.files = files;
    }

    /** True when the pack holds an antimatter.json (the native format wins over OptiFine programs in the same pack). */
    public static boolean isNative(PackSource src) {
        return src.exists(FILE);
    }

    public static FastPack load(PackSource src) throws IOException {
        FastPack pack = tryLoad(src);
        if (pack == null) throw new IOException("no " + FILE);
        return pack;
    }

    /** Probe once. Only a missing manifest allows the standard reader to take over. */
    public static FastPack tryLoad(PackSource src) throws IOException {
        String text = src.text(FILE);
        if (text == null) return null;
        try {
            return read(src, text);
        } catch (RuntimeException e) {
            throw new IOException(FILE + ": " + e.getMessage(), e);
        }
    }

    private static FastPack read(PackSource src, String text) throws IOException {
        Map<String, String> files = new LinkedHashMap<>();
        return parse(text, path -> {
            String t = files.get(path);
            if (t == null) {
                t = src.text("shaders/" + path);
                if (t != null) {
                    files.put(path, t.replace("\r", ""));
                }
            }
            return t;
        }, files, src.name);
    }

    /** A file reader by shaders/ relative path (null: missing). */
    public interface Files {
        String read(String path) throws IOException;
    }

    private static final Set<String> FORMATS = Set.of("RGBA8", "RGB10_A2", "RGBA16F", "RGBA16", "R11F_G11F_B10F", "RG16F", "RG16", "RG8",
            "R8", "R16F", "R32F", "RG32F", "RGBA32F");

    static FastPack parse(String json, Files reader, Map<String, String> files, String fallbackName) throws IOException {
        JsonObject root;
        try {
            root = JsonParser.parseString(json).getAsJsonObject();
        } catch (RuntimeException e) {
            throw new IOException("antimatter.json: " + e.getMessage());
        }
        int version = root.has("antimatter") ? root.get("antimatter").getAsInt() : VERSION;
        if (version > VERSION) {
            throw new IOException("antimatter.json format " + version + " is newer than this loader (" + VERSION + ")");
        }
        String name = str(root, "name", fallbackName);
        List<String> levels = new ArrayList<>();
        if (root.has("levels")) {
            for (JsonElement e : root.getAsJsonArray("levels")) {
                levels.add(e.getAsString());
            }
        }
        if (levels.isEmpty()) {
            levels.add("default");
        }
        String def = str(root, "level", "auto");
        int defaultLevel = def.equals("auto") ? -1 : levelIndex(levels, def, "level");
        double budget = root.has("budget") ? root.get("budget").getAsDouble() : 0.15;
        Map<String, String> defines = defines(root.get("define"));
        String material = str(root, "material", null);
        String materialVertex = str(root, "material_vertex", null);
        if (materialVertex != null && material == null) {
            throw new IOException("material_vertex needs a material");
        }
        FastPack pack = new FastPack(name, List.copyOf(levels), defaultLevel, budget, material, materialVertex, defines, new ArrayList<>(), files);
        Set<String> needed = new LinkedHashSet<>();
        if (material != null) {
            needed.add(material);
        }
        if (materialVertex != null) {
            needed.add(materialVertex);
        }

        pack.noise = root.has("noise") && root.get("noise").getAsBoolean();
        if (root.has("frame")) {
            JsonObject fr = root.getAsJsonObject("frame");
            String file = str(fr, "file", null);
            if (file == null) {
                throw new IOException("frame needs a file");
            }
            int fw = 1;
            int fh = 1;
            if (fr.has("size")) {
                JsonArray sz = fr.getAsJsonArray("size");
                fw = sz.get(0).getAsInt();
                fh = sz.size() > 1 ? sz.get(1).getAsInt() : 1;
            }
            if (fw < 1 || fh < 1 || fw * fh > 4096) {
                throw new IOException("frame.size must be at least 1x1 and at most 4096 values");
            }
            pack.frame = new FrameSpec(file, fw, fh);
            needed.add(file);
        }
        if (root.has("sky")) {
            pack.sky = str(root, "sky", null);
            needed.add(pack.sky);
        }
        if (root.has("clouds")) {
            pack.clouds = str(root, "clouds", null);
            needed.add(pack.clouds);
        }
        if (root.has("weather")) {
            pack.weather = str(root, "weather", null);
            needed.add(pack.weather);
        }
        if (root.has("shadow")) {
            JsonObject sh = root.getAsJsonObject("shadow");
            pack.glass = sh.has("glass") && sh.get("glass").getAsBoolean();
            int res = sh.has("resolution") ? sh.get("resolution").getAsInt() : 1024;
            if (res < 128 || res > 8192 || Integer.bitCount(res) != 1) {
                throw new IOException("shadow.resolution must be a power of two from 128 to 8192");
            }
            float dist = sh.has("distance") ? sh.get("distance").getAsFloat() : 96f;
            int lvl = sh.has("level") ? levelIndex(levels, sh.get("level").getAsString(), "shadow.level") : 0;
            pack.shadow = new ShadowSpec(res, dist, lvl);
        }
        if (root.has("blocks")) {
            for (Map.Entry<String, JsonElement> e : root.getAsJsonObject("blocks").entrySet()) {
                int id;
                try {
                    id = Integer.parseInt(e.getKey());
                } catch (NumberFormatException ex) {
                    throw new IOException("blocks: key " + e.getKey() + " is not a number");
                }
                if (id < 1 || id > 65535) {
                    throw new IOException("blocks: id " + id + " out of 1..65535");
                }
                List<String> list = new ArrayList<>();
                for (JsonElement b : e.getValue().getAsJsonArray()) {
                    list.add(b.getAsString());
                }
                pack.blocks.put(id, List.copyOf(list));
            }
        }
        if (root.has("lamps")) {
            for (Map.Entry<String, JsonElement> e : root.getAsJsonObject("lamps").entrySet()) {
                JsonArray c = e.getValue().getAsJsonArray();
                float[] rgb = new float[3];
                for (int i = 0; i < 3; i++) rgb[i] = rip.antimatter.plain.Old.clamp(c.get(i).getAsFloat(), 0f, 1f);
                int id = Integer.parseInt(e.getKey());
                if (id < 1 || id > 255 || pack.lamps.size() >= 15) throw new IOException("lamps: at most 15 groups, from 1 to 255");
                pack.lamps.put(id, rgb);
            }
            files.put(LAMPS, lampSource(pack.lamps));
        } else if (reader.read(LAMPS) == null) {
            files.put(LAMPS, lampSource(pack.lamps)); // no colours: all shine alike
        }
        Set<String> written = new java.util.HashSet<>(BUILTIN);
        Set<String> historyValues = new java.util.HashSet<>();
        Map<String, String> valueFormat = new HashMap<>();
        Set<String> names = new java.util.HashSet<>();
        JsonArray arr = root.has("passes") ? root.getAsJsonArray("passes") : new JsonArray();
        // history outputs first: a pass may read last frame's value of an output written later in the list
        for (JsonElement e : arr) {
            JsonObject o = e.getAsJsonObject();
            if (o.has("history") && o.get("history").getAsBoolean()) {
                historyValues.add(str(o, "out", ""));
            }
        }
        int index = 0;
        for (JsonElement e : arr) {
            JsonObject o = e.getAsJsonObject();
            String pn = str(o, "name", "pass" + index);
            if (!names.add(pn)) {
                throw new IOException("two passes named " + pn);
            }
            String frag = str(o, "fragment", null);
            String comp = str(o, "compute", null);
            if (frag == null && comp == null) {
                throw new IOException(pn + ": needs a fragment or a compute file");
            }
            int[] wg = {8, 8};
            if (o.has("workgroup")) {
                JsonArray w = o.getAsJsonArray("workgroup");
                wg = new int[]{w.get(0).getAsInt(), w.size() > 1 ? w.get(1).getAsInt() : 1};
            }
            String out = str(o, "out", null);
            if (out == null || !out.matches("[A-Za-z_][A-Za-z0-9_]*")) {
                throw new IOException(pn + ": out must be a value name (letters, digits, _) or screen");
            }
            if (BUILTIN.contains(out)) {
                throw new IOException(pn + ": " + out + " is written by the world, not by a pass");
            }
            boolean screen = out.equals(SCREEN);
            String format = str(o, "format", "RGBA8").toUpperCase(Locale.ROOT);
            if (!FORMATS.contains(format)) {
                throw new IOException(pn + ": format " + format + " (use one of " + FORMATS + ")");
            }
            String prevFormat = valueFormat.putIfAbsent(out, format);
            if (prevFormat != null && !prevFormat.equals(format) && !screen) {
                throw new IOException(pn + ": " + out + " is " + prevFormat + " elsewhere");
            }
            float scale = 1f;
            int w = 0;
            int h = 0;
            if (o.has("size")) {
                JsonArray s = o.getAsJsonArray("size");
                w = s.get(0).getAsInt();
                h = s.get(1).getAsInt();
                scale = 0f;
                if (w < 1 || h < 1 || w > 4096 || h > 4096) {
                    throw new IOException(pn + ": size out of range");
                }
            } else if (o.has("scale")) {
                scale = o.get("scale").getAsFloat();
                if (!(scale > 0f && scale <= 1f)) {
                    throw new IOException(pn + ": scale must be in (0, 1]");
                }
            }
            if (screen && (scale != 1f || comp != null)) {
                throw new IOException(pn + ": the screen pass is a full resolution fragment pass");
            }
            boolean history = o.has("history") && o.get("history").getAsBoolean();
            if (history && screen) {
                throw new IOException(pn + ": screen cannot keep history");
            }
            float[] clear = new float[4];
            if (o.has("clear")) {
                JsonArray c = o.getAsJsonArray("clear");
                for (int k = 0; k < 4; k++) {
                    clear[k] = k < c.size() ? c.get(k).getAsFloat() : (c.size() == 1 ? c.get(0).getAsFloat() : 0f);
                }
            }
            int minLevel = o.has("level") ? levelIndex(levels, o.get("level").getAsString(), pn + ".level") : 0;
            int maxLevel = o.has("max_level") ? levelIndex(levels, o.get("max_level").getAsString(), pn + ".max_level") : levels.size() - 1;
            if (minLevel > maxLevel) {
                throw new IOException(pn + ": level above max_level");
            }
            int on = 0;
            int off = 0;
            if (o.has("when")) {
                List<String> conds = new ArrayList<>();
                JsonElement we = o.get("when");
                if (we.isJsonArray()) {
                    for (JsonElement c : we.getAsJsonArray()) {
                        conds.add(c.getAsString());
                    }
                } else {
                    conds.add(we.getAsString());
                }
                for (String c : conds) {
                    boolean neg = c.startsWith("!");
                    String cn = neg ? c.substring(1) : c;
                    if (cn.equals("always")) {
                        continue;
                    }
                    int bit = CONDITIONS.indexOf(cn);
                    if (bit < 0) {
                        throw new IOException(pn + ": unknown condition " + cn + " (known: " + CONDITIONS + ")");
                    }
                    if (neg) {
                        off |= 1 << bit;
                    } else {
                        on |= 1 << bit;
                    }
                }
            }
            List<Input> inputs = new ArrayList<>();
            if (o.has("in")) {
                for (JsonElement ie : o.getAsJsonArray("in")) {
                    String s = ie.getAsString().trim();
                    String alias = null;
                    int eq = s.indexOf('=');
                    if (eq > 0) {
                        alias = s.substring(0, eq).trim();
                        s = s.substring(eq + 1).trim();
                        if (!alias.matches("[A-Za-z_][A-Za-z0-9_]*")) {
                            throw new IOException(pn + ": bad input alias " + alias);
                        }
                    }
                    boolean opt = s.endsWith("?");
                    if (opt) {
                        s = s.substring(0, s.length() - 1);
                    }
                    boolean prev = s.endsWith(".prev");
                    if (prev) {
                        s = s.substring(0, s.length() - 5);
                        if (!historyValues.contains(s)) {
                            throw new IOException(pn + ": " + s + ".prev needs a pass with \"history\": true writing " + s);
                        }
                    } else if (!written.contains(s)) {
                        throw new IOException(pn + ": input " + s + " is not written by an earlier pass (passes run in list order)");
                    }
                    if (s.equals(SCREEN)) {
                        throw new IOException(pn + ": screen is not readable");
                    }
                    inputs.add(new Input(s, opt, prev, alias));
                }
            }
            Map<String, String> pdef = defines(o.get("define"));
            boolean nearest = "nearest".equals(str(o, "filter", "linear"));
            Pass p = new Pass(index, pn, frag, comp, wg, List.copyOf(inputs), out, format, scale, w, h, history, clear, minLevel, maxLevel,
                    on, off, pdef, nearest);
            pack.passes.add(p);
            if (frag != null) {
                needed.add(frag);
            }
            if (comp != null) {
                needed.add(comp);
            }
            written.add(out);
            index++;
        }
        // read every file the pack names, with its includes, so a missing one fails at load and not mid-frame
        for (String f : needed) {
            readTree(reader, f, 0);
        }
        for (Pass p : pack.passes) {
            String body = p.fragment != null ? files.get(p.fragment) : files.get(p.compute);
            for (Input in : p.inputs) {
                p.pointwise.put(in.glsl(), Codegen.pointwise(pack.expandForScan(p.fragment != null ? p.fragment : p.compute), in.glsl()));
            }
            if (body != null && p.fragment != null && !Codegen.declaresRun(pack.expandForScan(p.fragment))) {
                throw new IOException(p.name + ": " + p.fragment + " defines no vec4 run()");
            }
            String scan = pack.expandForScan(p.fragment != null ? p.fragment : p.compute);
            if (scan.matches("(?s).*\\bAM_UPSAMPLE\\s*\\(.*") && p.inputs.stream().noneMatch(i -> i.value().equals("depth") && !i.prev())) {
                throw new IOException(p.name + ": AM_UPSAMPLE compares depths, add depth to in");
            }
            if (p.fragment != null && p.compute != null) {
                String other = pack.expandForScan(p.compute);
                for (Input in : p.inputs) {
                    if (!Codegen.pointwise(other, in.glsl())) {
                        p.pointwise.put(in.glsl(), false);
                    }
                }
            }
        }
        if (material != null) {
            pack.materialShadows = pack.expandForScan(material).matches("(?s).*\\bam_shadow\\s*\\(.*");
        }
        if (pack.frame != null && !pack.expandForScan(pack.frame.file()).matches("(?s).*\\bvec4\\s+frameValue\\s*\\(\\s*ivec2\\b.*")) {
            throw new IOException("frame: " + pack.frame.file() + " defines no vec4 frameValue(ivec2 p)");
        }
        if (pack.passes.stream().noneMatch(Pass::screen) && !pack.passes.isEmpty()) {
            pack.warnings.add("no pass writes screen: the passes never run (material only)");
        }
        return pack;
    }

    private static String lampSource(Map<Integer, float[]> lamps) {
        StringBuilder s = new StringBuilder("vec3 lampColor(int id) {\n");
        lamps.forEach((id, c) -> s.append(String.format(Locale.ROOT, "    if (id == %d) return vec3(%.3f,%.3f,%.3f);\n", id, c[0], c[1], c[2])));
        return s.append("    return vec3(1.00,0.49,0.15);\n}\n").toString();
    }

    static final Pattern INCLUDE = Pattern.compile("^\\s*#\\s*include\\s+\"([^\"]+)\"", Pattern.MULTILINE);

    private static void readTree(Files reader, String path, int depth) throws IOException {
        if (depth > 16) {
            throw new IOException("include too deep at " + path);
        }
        String t = reader.read(path);
        if (t == null) {
            throw new IOException("missing file shaders/" + path);
        }
        Matcher m = INCLUDE.matcher(t);
        while (m.find()) {
            readTree(reader, resolve(path, m.group(1)), depth + 1);
        }
    }

    /** An include path relative to the including file (a leading / means shaders/). */
    static String resolve(String from, String inc) {
        String dir = from.contains("/") ? from.substring(0, from.lastIndexOf('/')) : "";
        String p = inc.startsWith("/") ? inc.substring(1) : (dir.isEmpty() ? inc : dir + "/" + inc);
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

    /** A file with its includes inlined, each file at most once (a fused program includes a shared file once). */
    String expand(String path, Set<String> seen) {
        if (!seen.add(path)) {
            return "";
        }
        String t = files.get(path);
        if (t == null) {
            return "// missing " + path + "\n";
        }
        StringBuilder sb = new StringBuilder();
        Matcher m = INCLUDE.matcher(t);
        int last = 0;
        while (m.find()) {
            sb.append(t, last, m.start());
            sb.append(expand(resolve(path, m.group(1)), seen));
            last = m.end();
        }
        sb.append(t.substring(last));
        if (sb.length() > 0 && sb.charAt(sb.length() - 1) != '\n') {
            sb.append('\n');
        }
        return sb.toString();
    }

    private String expandForScan(String path) {
        return expand(path, new java.util.HashSet<>());
    }

    /**
     * True when the pack reads block ids or block light emission: Antimatter's mesher then appends its extended data to
     * each terrain vertex (56 bytes instead of 28 to 32). Packs that need neither keep the compact vertices.
     */
    public boolean wantsExtended() {
        if (!blocks.isEmpty()) {
            return true;
        }
        String m = material == null ? "" : expand(material, new java.util.HashSet<>());
        String v = materialVertex == null ? "" : vertexSource();
        return (m + v).matches("(?s).*\\b(blockId|vertexEmission)\\b.*");
    }

    /** The frame program's source with its includes, or null. */
    public String frameSource() {
        return frame == null ? null : expand(frame.file(), new java.util.HashSet<>());
    }

    /** The sky file's source with its includes, or null. */
    public String skySource() {
        return sky == null ? null : expand(sky, new java.util.HashSet<>());
    }

    /** The clouds file's source with its includes, or null. */
    public String cloudsSource() {
        return clouds == null ? null : expand(clouds, new java.util.HashSet<>());
    }

    /** The material's vertex stage with its includes, or null. */
    public String vertexSource() {
        return materialVertex == null ? null : expand(materialVertex, new java.util.HashSet<>());
    }

    public int level(String name) {
        return levels.indexOf(name);
    }

    private static int levelIndex(List<String> levels, String name, String what) throws IOException {
        int i = levels.indexOf(name);
        if (i < 0) {
            throw new IOException(what + ": unknown level " + name + " (levels: " + levels + ")");
        }
        return i;
    }

    private static Map<String, String> defines(JsonElement e) throws IOException {
        Map<String, String> m = new LinkedHashMap<>();
        if (e == null) {
            return m;
        }
        for (Map.Entry<String, JsonElement> d : e.getAsJsonObject().entrySet()) {
            if (!d.getKey().matches("[A-Za-z_][A-Za-z0-9_]*")) {
                throw new IOException("bad define name " + d.getKey());
            }
            m.put(d.getKey(), d.getValue().getAsString());
        }
        return m;
    }

    private static String str(JsonObject o, String k, String def) {
        return o.has(k) && !o.get(k).isJsonNull() ? o.get(k).getAsString() : def;
    }
}
