package rip.antimatter.shaders.pack;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Shader options, as packs declare them in their GLSL files (the published shaders.properties documentation):
 * <ul>
 *   <li>{@code #define NAME // comment} with an {@code #ifdef NAME} somewhere: a switch, on; {@code //#define NAME}: off.</li>
 *   <li>{@code #define NAME 0.10 // comment [0.05 0.10 0.20]}: a value with its allowed values.</li>
 *   <li>{@code const int shadowMapResolution = 2048; // [1024 2048 4096]} for the recognized const names.</li>
 * </ul>
 * Values the player chose are applied by rewriting those lines when sources are read, exactly like the pack would be
 * edited by hand. The same option in several files changes everywhere; one with different defaults is locked.
 */
public final class Options {
    public static final class Option {
        public final String name;
        public final boolean toggle;
        public final String defaultValue;
        public final List<String> values;
        public final String comment;
        public boolean ambiguous;
        /**
         * Only asked for by #if defined(NAME). OptiFine and Iris take a switch for an option when an #ifdef or #ifndef
         * names it; the others we offer in the menu too, but the property files only hear of them when the player chose.
         */
        public boolean quiet;

        Option(String name, boolean toggle, String defaultValue, List<String> values, String comment) {
            this.name = name;
            this.toggle = toggle;
            this.defaultValue = defaultValue;
            this.values = values;
            this.comment = comment;
        }
    }

    private static final Pattern DEFINE = Pattern.compile("^\\s*(//)?\\s*#define\\s+([A-Za-z_]\\w*)(?:\\s+([^\\s/][^/]*?))?\\s*(?://(.*))?$");
    private static final Pattern CONST = Pattern.compile("^\\s*const\\s+(int|float|bool)\\s+(\\w+)\\s*=\\s*([^;\\s]+)\\s*;\\s*(?://(.*))?$");
    private static final Pattern LIST = Pattern.compile("\\[([^\\]]*)\\]");
    private static final Pattern IFDEF = Pattern.compile("#\\s*(?:ifdef|ifndef|elif|if)\\b(.*)");
    private static final Pattern PLAIN = Pattern.compile("^#\\s*ifn?def\\s+(\\w+)");
    private static final Set<String> CONST_NAMES = new java.util.HashSet<>(java.util.Arrays.asList("shadowMapResolution", "shadowDistance", "shadowDistanceRenderMul",
            "shadowIntervalSize", "generateShadowMipmap", "generateShadowColorMipmap", "shadowHardwareFiltering",
            "shadowHardwareFiltering0", "shadowHardwareFiltering1", "shadowtex0Mipmap", "shadowtexMipmap", "shadowtex1Mipmap",
            "shadowcolor0Mipmap", "shadowColor0Mipmap", "shadowcolor1Mipmap", "shadowColor1Mipmap", "shadowtex0Nearest",
            "shadowtexNearest", "shadow0MinMagNearest", "shadowtex1Nearest", "shadow1MinMagNearest", "shadowcolor0Nearest",
            "shadowColor0Nearest", "shadowColor0MinMagNearest", "shadowcolor1Nearest", "shadowColor1Nearest",
            "shadowColor1MinMagNearest", "wetnessHalflife", "drynessHalflife", "eyeBrightnessHalflife", "centerDepthHalflife",
            "sunPathRotation", "ambientOcclusionLevel", "superSamplingLevel", "noiseTextureResolution"));

    public final Map<String, Option> all = new LinkedHashMap<>();
    /** The player's values (from shaderpacks/&lt;pack&gt;.txt), only those that differ from the default. */
    public final Map<String, String> chosen = new LinkedHashMap<>();
    /** Keys of the option file that name no option of this pack (kept when the file is written again). */
    public final Map<String, String> unknown = new LinkedHashMap<>();

    /**
     * Switches of things that run in compute programs, which this version does not have: they are off whatever the pack
     * or the player says, so the pack takes its other way. Never written to the option file, which Iris reads too.
     */
    public final Set<String> off = new java.util.HashSet<>();

    /** Finds the options in every GLSL file of the pack ({@code files}: path to text). */
    public static Options discover(Map<String, String> files) {
        Options o = new Options();
        Set<String> tested = new HashSet<>(), loud = new HashSet<>();
        List<String> texts = new ArrayList<>();
        for (String text : files.values()) {
            texts.add(text.replace("\r", "")); // CRLF files (most real packs): the line patterns end at \n
        }
        for (String text : texts) {
            for (String line : text.split("\n", -1)) {
                Matcher m = IFDEF.matcher(line.trim());
                if (m.find()) {
                    Matcher d = PLAIN.matcher(line.trim());
                    if (d.find()) {
                        loud.add(d.group(1));
                    }
                    Matcher w = Pattern.compile("[A-Za-z_]\\w*").matcher(m.group(1));
                    while (w.find()) {
                        tested.add(w.group());
                    }
                }
            }
        }
        for (String text : texts) {
            for (String line : text.split("\n", -1)) {
                o.scan(line, tested);
            }
        }
        for (Option x : o.all.values()) {
            x.quiet = x.toggle && tested.contains(x.name) && !loud.contains(x.name);
        }
        return o;
    }

    private void scan(String line, Set<String> tested) {
        Matcher m = DEFINE.matcher(line);
        if (m.matches()) {
            boolean off = m.group(1) != null;
            String name = m.group(2);
            String value = m.group(3) == null ? null : m.group(3).trim();
            String comment = m.group(4) == null ? "" : m.group(4).trim();
            if (value == null) {
                if (tested.contains(name)) {
                    add(new Option(name, true, off ? "false" : "true", java.util.Arrays.asList("true", "false"), comment));
                }
                return;
            }
            if (off) {
                return; // a commented value define is not an option
            }
            Matcher l = LIST.matcher(comment);
            if (l.find()) {
                add(new Option(name, false, value, values(l.group(1), value), LIST.matcher(comment).replaceAll("").trim()));
            }
            return;
        }
        Matcher c = CONST.matcher(line);
        if (c.matches() && CONST_NAMES.contains(c.group(2))) {
            String comment = c.group(4) == null ? "" : c.group(4).trim();
            Matcher l = LIST.matcher(comment);
            boolean isBool = c.group(1).equals("bool");
            List<String> vals = isBool ? java.util.Arrays.asList("true", "false") : l.find() ? values(l.group(1), c.group(3)) : java.util.Arrays.asList(c.group(3));
            add(new Option(c.group(2), isBool, c.group(3), vals, LIST.matcher(comment).replaceAll("").trim()));
        }
    }

    private static List<String> values(String list, String def) {
        List<String> v = new ArrayList<>();
        for (String s : list.trim().split("\\s+")) {
            if (!s.isEmpty()) {
                v.add(s);
            }
        }
        if (!v.contains(def)) {
            v.add(0, def);
        }
        return Collections.unmodifiableList(v);
    }

    private void add(Option o) {
        Option prev = all.get(o.name);
        if (prev == null) {
            all.put(o.name, o);
        } else if (!prev.defaultValue.equals(o.defaultValue)) {
            prev.ambiguous = true;
        }
    }

    /** The current value of an option (chosen or default), or null when there is no such option. */
    public String value(String name) {
        Option o = all.get(name);
        if (o == null) {
            return null;
        }
        String v = off.contains(name) ? "false" : chosen.get(name);
        return v != null && !o.ambiguous ? v : o.defaultValue;
    }

    /** Option macros for property files: a switch that is on is defined (empty), off is absent; a value is its value. */
    public Map<String, String> macros() {
        Map<String, String> m = new LinkedHashMap<>();
        for (Option o : all.values()) {
            String v = value(o.name);
            if (o.quiet && !chosen.containsKey(o.name)) {
                continue;
            }
            if (o.toggle) {
                if ("true".equals(v)) {
                    m.put(o.name, "");
                }
            } else {
                m.put(o.name, v);
            }
        }
        return m;
    }

    /** Rewrites option lines of one source file to the chosen values. */
    public String apply(String text) {
        if (chosen.isEmpty() && off.isEmpty()) {
            return text;
        }
        String[] lines = text.split("\n", -1);
        boolean changed = false;
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            Matcher m = DEFINE.matcher(line);
            if (m.matches()) {
                Option o = all.get(m.group(2));
                if (o == null || o.ambiguous || !chosen.containsKey(o.name) && !off.contains(o.name)) {
                    continue;
                }
                String v = off.contains(o.name) ? "false" : chosen.get(o.name);
                if (o.toggle && m.group(3) == null) {
                    boolean on = "true".equals(v);
                    String body = line.replaceFirst("^(\\s*)(//)?\\s*#define", "$1#define");
                    lines[i] = on ? body : body.replaceFirst("^(\\s*)#define", "$1//#define");
                    changed = true;
                } else if (!o.toggle && m.group(1) == null && m.group(3) != null) {
                    int at = m.start(3);
                    lines[i] = line.substring(0, at) + v + line.substring(m.end(3));
                    changed = true;
                }
                continue;
            }
            Matcher c = CONST.matcher(line);
            if (c.matches()) {
                Option o = all.get(c.group(2));
                if (o != null && !o.ambiguous && chosen.containsKey(o.name)) {
                    lines[i] = line.substring(0, c.start(3)) + chosen.get(o.name) + line.substring(c.end(3));
                    changed = true;
                }
            }
        }
        return changed ? String.join("\n", lines) : text;
    }

    /** Reads a per-pack option file ({@code NAME=value} lines, {@code #} comments, as OptiFine and Iris write them). */
    public void load(String fileText) {
        chosen.clear();
        unknown.clear();
        if (fileText == null) {
            return;
        }
        for (String line : fileText.split("\r?\n|\r")) {
            line = line.trim();
            if (line.isEmpty() || line.startsWith("#") || line.startsWith("!")) {
                continue;
            }
            int eq = line.indexOf('=');
            if (eq > 0) {
                String k = line.substring(0, eq).trim();
                String v = line.substring(eq + 1).trim();
                Option o = all.get(k);
                if (o == null) {
                    unknown.put(k, v);
                } else if (!v.equals(o.defaultValue)) {
                    chosen.put(k, v);
                }
            }
        }
    }

    /** Sets an option's value; its default removes it from the chosen values. Unknown names are ignored. */
    public void set(String name, String value) {
        Option o = all.get(name);
        if (o == null) {
            return;
        }
        if (value == null || value.equals(o.defaultValue)) {
            chosen.remove(name);
        } else {
            chosen.put(name, value);
        }
    }

    /**
     * The per-pack option file text: changed values only, one {@code NAME=value} line each in the order the pack
     * declares the options, then the kept unknown keys. Empty when everything is at its default.
     */
    public String save() {
        StringBuilder sb = new StringBuilder();
        for (Option o : all.values()) {
            String v = chosen.get(o.name);
            if (v != null) {
                sb.append(o.name).append('=').append(v).append('\n');
            }
        }
        unknown.forEach((k, v) -> sb.append(k).append('=').append(v).append('\n'));
        return sb.toString();
    }
}
