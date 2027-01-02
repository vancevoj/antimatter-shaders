package rip.antimatter.shaders.pack;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * The option pages of a pack as its shaders.properties lays them out (the published shaders.properties doc):
 * <ul>
 *   <li>{@code screen=} the main page, {@code screen.<NAME>=} sub pages; items are option names, {@code [NAME]} links,
 *   {@code <profile>}, {@code <empty>} and {@code *} (every option on no other page). No {@code screen}: every option.</li>
 *   <li>{@code screen.columns=} and {@code screen.<NAME>.columns=} (default 2).</li>
 *   <li>{@code sliders=} value options shown as sliders.</li>
 *   <li>{@code profile.<NAME>=} presets: {@code OPTION}, {@code !OPTION}, {@code OPTION=value}, {@code OPTION:value},
 *   {@code profile.<OTHER>} (included first), {@code !program.<name>} (kept, not applied).</li>
 * </ul>
 * Labels and tooltips come from the pack's lang files ({@code shaders/lang/<locale>.lang}, English underneath):
 * {@code option.X}, {@code option.X.comment}, {@code value.X.<value>}, {@code prefix.X}, {@code suffix.X},
 * {@code screen.X}, {@code screen.X.comment}, {@code profile.X}, {@code profile.X.comment}, {@code profile.comment}.
 * Without a lang comment the option's own {@code //} comment is the tooltip. Pure data, unit tested.
 */
public final class OptionMenu {
    public enum Kind { OPTION, LINK, PROFILE, EMPTY }

    public static final class Item {
        public final Kind kind;
        public final String name;

        public Item(Kind kind, String name) {
            this.kind = kind;
            this.name = name;
        }

        public Kind kind() { return kind; }
        public String name() { return name; }
    }

    /** A page: {@code name} is "" for the main page. */
    public static final class Page {
        public final String name;
        public final int columns;
        public final List<Item> items;

        public Page(String name, int columns, List<Item> items) {
            this.name = name;
            this.columns = columns;
            this.items = items;
        }

        public String name() { return name; }
        public int columns() { return columns; }
        public List<Item> items() { return items; }
    }

    /** A profile, resolved: option values in apply order, and the programs it turns off (not applied). */
    public static final class Profile {
        public final String name;
        public final Map<String, String> values;
        public final List<String> programsOff;

        public Profile(String name, Map<String, String> values, List<String> programsOff) {
            this.name = name;
            this.values = values;
            this.programsOff = programsOff;
        }

        public String name() { return name; }
        public Map<String, String> values() { return values; }
        public List<String> programsOff() { return programsOff; }
    }

    public static final String MAIN = "";

    public final Options options;
    public final Map<String, Page> pages = new LinkedHashMap<>();
    public final Set<String> sliders = new LinkedHashSet<>();
    public final Map<String, Profile> profiles = new LinkedHashMap<>();
    public final Map<String, String> lang;

    private OptionMenu(Options options, Map<String, String> lang) {
        this.options = options;
        this.lang = lang;
    }

    /** The menu of a loaded pack, labels in {@code locale} (Minecraft's code, such as en_us) over English. */
    public static OptionMenu load(ShaderPack pack, String locale) throws IOException {
        return build(pack.props, pack.options, langFor(pack.src, locale));
    }

    public static OptionMenu build(Map<String, String> props, Options options, Map<String, String> lang) {
        OptionMenu m = new OptionMenu(options, lang);
        String sl = props.get("sliders");
        if (sl != null) {
            m.sliders.addAll(tokens(sl));
        }
        m.readProfiles(props);
        m.readPages(props);
        return m;
    }

    // ---------------------------------------------------------------- pages

    private void readPages(Map<String, String> props) {
        String main = props.get("screen");
        if (main == null) {
            List<Item> all = new ArrayList<>();
            if (!profiles.isEmpty()) {
                all.add(new Item(Kind.PROFILE, null));
            }
            for (String n : options.all.keySet()) {
                all.add(new Item(Kind.OPTION, n));
            }
            pages.put(MAIN, new Page(MAIN, columns(props.get("screen.columns")), all));
            return;
        }
        Map<String, String> raw = new LinkedHashMap<>();
        raw.put(MAIN, main);
        for (Map.Entry<String, String> e : props.entrySet()) {
            String k = e.getKey();
            if (k.startsWith("screen.") && !k.endsWith(".columns")) {
                raw.put(k.substring("screen.".length()), e.getValue());
            }
        }
        Set<String> placed = new HashSet<>();
        for (String v : raw.values()) {
            for (String t : tokens(v)) {
                if (isOptionToken(t)) {
                    placed.add(t);
                }
            }
        }
        List<String> rest = new ArrayList<>();
        for (String n : options.all.keySet()) {
            if (!placed.contains(n)) {
                rest.add(n);
            }
        }
        for (Map.Entry<String, String> e : raw.entrySet()) {
            String name = e.getKey();
            List<Item> items = new ArrayList<>();
            for (String t : tokens(e.getValue())) {
                if (t.equals("<empty>")) {
                    items.add(new Item(Kind.EMPTY, null));
                } else if (t.equals("<profile>")) {
                    items.add(new Item(Kind.PROFILE, null));
                } else if (t.equals("*")) {
                    for (String n : rest) {
                        items.add(new Item(Kind.OPTION, n));
                    }
                } else if (t.startsWith("[") && t.endsWith("]") && t.length() > 2) {
                    items.add(new Item(Kind.LINK, t.substring(1, t.length() - 1)));
                } else {
                    items.add(new Item(Kind.OPTION, t));
                }
            }
            String colKey = name.isEmpty() ? "screen.columns" : "screen." + name + ".columns";
            pages.put(name, new Page(name, columns(props.get(colKey)), Collections.unmodifiableList(items)));
        }
    }

    private static boolean isOptionToken(String t) {
        return !t.equals("<empty>") && !t.equals("<profile>") && !t.equals("*") && !t.startsWith("[");
    }

    private static int columns(String v) {
        if (v == null) {
            return 2;
        }
        try {
            return Math.max(1, Math.min(6, Integer.parseInt(v.trim())));
        } catch (NumberFormatException e) {
            return 2;
        }
    }

    public Page main() {
        return pages.get(MAIN);
    }

    public Page page(String name) {
        return pages.get(name);
    }

    /** Every option on this page and the pages it links to (each page once). */
    public Set<String> optionsUnder(String page) {
        Set<String> out = new LinkedHashSet<>();
        collect(page, out, new HashSet<>());
        return out;
    }

    private void collect(String page, Set<String> out, Set<String> seen) {
        Page p = pages.get(page);
        if (p == null || !seen.add(page)) {
            return;
        }
        for (Item i : p.items()) {
            if (i.kind() == Kind.OPTION && options.all.containsKey(i.name())) {
                out.add(i.name());
            } else if (i.kind() == Kind.LINK) {
                collect(i.name(), out, seen);
            }
        }
    }

    // ---------------------------------------------------------------- profiles

    private void readProfiles(Map<String, String> props) {
        Map<String, String> raw = new LinkedHashMap<>();
        for (Map.Entry<String, String> e : props.entrySet()) {
            if (e.getKey().startsWith("profile.") && e.getKey().length() > "profile.".length()) {
                raw.put(e.getKey().substring("profile.".length()), e.getValue());
            }
        }
        for (String name : raw.keySet()) {
            Map<String, String> values = new LinkedHashMap<>();
            List<String> off = new ArrayList<>();
            resolveProfile(name, raw, values, off, new HashSet<>());
            profiles.put(name, new Profile(name, Collections.unmodifiableMap(values), Collections.unmodifiableList(off)));
        }
    }

    private void resolveProfile(String name, Map<String, String> raw, Map<String, String> values, List<String> off, Set<String> seen) {
        String body = raw.get(name);
        if (body == null || !seen.add(name)) {
            return;
        }
        for (String t : tokens(body)) {
            if (t.startsWith("profile.")) {
                resolveProfile(t.substring("profile.".length()), raw, values, off, seen);
            } else if (t.startsWith("!program.")) {
                off.add(t.substring("!program.".length()));
            } else if (t.startsWith("program.")) {
                off.remove(t.substring("program.".length()));
            } else if (t.startsWith("!")) {
                put(values, t.substring(1), "false");
            } else {
                int eq = t.indexOf('=');
                int colon = t.indexOf(':');
                int at = eq < 0 ? colon : colon < 0 ? eq : Math.min(eq, colon);
                if (at > 0) {
                    put(values, t.substring(0, at), t.substring(at + 1));
                } else {
                    put(values, t, "true");
                }
            }
        }
    }

    private static void put(Map<String, String> values, String k, String v) {
        values.remove(k); // later wins, and moves to the end
        values.put(k, v);
    }

    /** The first profile whose every known option has its value now, or null ("Custom"). */
    public String currentProfile() {
        for (Profile p : profiles.values()) {
            boolean all = true;
            for (Map.Entry<String, String> e : p.values().entrySet()) {
                Options.Option o = options.all.get(e.getKey());
                if (o != null && !sameValue(options.value(o.name), e.getValue())) {
                    all = false;
                    break;
                }
            }
            if (all) {
                return p.name();
            }
        }
        return null;
    }

    /** Sets every option the profile names (options the pack does not have are skipped). */
    public void applyProfile(String name) {
        Profile p = profiles.get(name);
        if (p == null) {
            return;
        }
        for (Map.Entry<String, String> e : p.values().entrySet()) {
            Options.Option o = options.all.get(e.getKey());
            if (o != null && !o.ambiguous) {
                options.set(o.name, canonical(o, e.getValue()));
            }
        }
    }

    /** The value as the option spells it ("64" for a list that holds "64.0" stays "64.0"). */
    private static String canonical(Options.Option o, String v) {
        for (String s : o.values) {
            if (sameValue(s, v)) {
                return s;
            }
        }
        return sameValue(o.defaultValue, v) ? o.defaultValue : v;
    }

    /** Equal as text, or as numbers ("64" and "64.0"). */
    public static boolean sameValue(String a, String b) {
        if (a == null || b == null) {
            return a == b;
        }
        if (a.equals(b)) {
            return true;
        }
        try {
            return Double.parseDouble(a) == Double.parseDouble(b);
        } catch (NumberFormatException e) {
            return false;
        }
    }

    /** The next (or previous) profile after the current one; from "Custom" the first (or last). */
    public String cycleProfile(boolean back) {
        List<String> names = new ArrayList<>(profiles.keySet());
        if (names.isEmpty()) {
            return null;
        }
        String cur = currentProfile();
        int i = cur == null ? (back ? 0 : -1) : names.indexOf(cur);
        int n = names.size();
        return names.get(((back ? i - 1 : i + 1) % n + n) % n);
    }

    // ---------------------------------------------------------------- labels

    public String optionLabel(String name) {
        return lang.getOrDefault("option." + name, name);
    }

    /** The tooltip text: the lang comment, else the option's own comment, else "". */
    public String optionComment(String name) {
        String c = lang.get("option." + name + ".comment");
        if (c != null) {
            return c;
        }
        Options.Option o = options.all.get(name);
        return o == null ? "" : o.comment;
    }

    /** A value's label: {@code value.X.v} when the lang has it (it may be empty), else prefix + value + suffix. */
    public String valueLabel(String name, String value) {
        String l = lang.get("value." + name + "." + value);
        if (l != null) {
            return l;
        }
        return lang.getOrDefault("prefix." + name, "") + value + lang.getOrDefault("suffix." + name, "");
    }

    public String screenLabel(String name) {
        return lang.getOrDefault("screen." + name, name);
    }

    public String screenComment(String name) {
        return lang.getOrDefault("screen." + name + ".comment", "");
    }

    public String profileLabel(String name) {
        return lang.getOrDefault("profile." + name, name);
    }

    public String profileComment(String name) {
        String c = name == null ? null : lang.get("profile." + name + ".comment");
        return c != null ? c : lang.getOrDefault("profile.comment", "");
    }

    /** A slider for this option: listed in {@code sliders} and it has more than one value. */
    public boolean isSlider(String name) {
        Options.Option o = options.all.get(name);
        return o != null && !o.toggle && o.values.size() > 1 && sliders.contains(name);
    }

    /**
     * Tooltip lines of a comment: the published format breaks lines after a sentence (". "); a line ending in "!" is a
     * warning (shown red). A stray "." after ":" (a forced break) is dropped.
     */
    public static List<Line> tooltipLines(String comment) {
        List<Line> out = new ArrayList<>();
        if (comment == null || comment.trim().isEmpty()) {
            return out;
        }
        for (String s : comment.trim().split("(?<=\\.) +")) {
            String t = s.trim();
            if (t.endsWith(":.")) {
                t = t.substring(0, t.length() - 1);
            }
            if (!t.isEmpty()) {
                out.add(new Line(t, t.endsWith("!")));
            }
        }
        return out;
    }

    public static final class Line {
        public final String text;
        public final boolean warning;

        public Line(String text, boolean warning) {
            this.text = text;
            this.warning = warning;
        }

        public String text() { return text; }
        public boolean warning() { return warning; }
    }

    // ---------------------------------------------------------------- lang files

    /** The pack's lang keys for a locale, English underneath; file names match without case (en_US.lang). */
    public static Map<String, String> langFor(PackSource src, String locale) throws IOException {
        Map<String, String> files = new LinkedHashMap<>();
        for (String p : src.list()) {
            String l = p.toLowerCase(Locale.ROOT);
            if (l.startsWith("shaders/lang/") && l.endsWith(".lang")) {
                files.put(l.substring("shaders/lang/".length(), l.length() - ".lang".length()), p);
            }
        }
        Map<String, String> out = new LinkedHashMap<>();
        String en = files.get("en_us");
        if (en != null) {
            out.putAll(parseLang(src.text(en)));
        }
        String loc = locale == null ? null : files.get(locale.toLowerCase(Locale.ROOT));
        if (loc != null && !loc.equals(en)) {
            out.putAll(parseLang(src.text(loc)));
        }
        return out;
    }

    /** {@code key=value} lines (UTF-8, CRLF or LF, {@code #} comments, {@code \\uXXXX} escapes); values are trimmed. */
    public static Map<String, String> parseLang(String text) {
        Map<String, String> out = new LinkedHashMap<>();
        if (text == null) {
            return out;
        }
        if (text.startsWith("﻿")) {
            text = text.substring(1);
        }
        for (String line : text.split("\r?\n|\r")) {
            String t = line.trim();
            if (t.isEmpty() || t.startsWith("#") || t.startsWith("!")) {
                continue;
            }
            int eq = t.indexOf('=');
            if (eq <= 0) {
                continue;
            }
            out.put(t.substring(0, eq).trim(), unescape(t.substring(eq + 1).trim()));
        }
        return out;
    }

    private static String unescape(String s) {
        if (s.indexOf('\\') < 0) {
            return s;
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\' && i + 6 <= s.length() && s.charAt(i + 1) == 'u') {
                try {
                    sb.append((char) Integer.parseInt(s.substring(i + 2, i + 6), 16));
                    i += 5;
                    continue;
                } catch (NumberFormatException e) {
                    // not an escape
                }
            }
            sb.append(c);
        }
        return sb.toString();
    }

    static List<String> tokens(String v) {
        List<String> out = new ArrayList<>();
        for (String s : v.trim().split("\\s+")) {
            if (!s.isEmpty()) {
                out.add(s);
            }
        }
        return out;
    }
}
