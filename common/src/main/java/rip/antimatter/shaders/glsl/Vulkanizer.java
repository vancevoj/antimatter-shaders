package rip.antimatter.shaders.glsl;

import rip.antimatter.shaders.glsl.Unit.Item;
import rip.antimatter.shaders.glsl.Unit.Kind;

import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * One program from pack GLSL to Vulkan GLSL 4.60, as text. The preprocessor runs first ({@link Preprocessor}), the rest
 * works on global statements ({@link Unit}): only what {@code main} reaches is written out, which keeps the compiler
 * quick and the interface honest. Uniforms go into one block with places of our own (sorted by name; the real places
 * are put into the finished SPIR-V, so the text never depends on them), samplers, images and buffers get bindings,
 * varyings get locations.
 */
final class Vulkanizer {
    /** A loose uniform the program uses. {@code offset}: its place in our own order, as the text has it. */
    record Uniform(String name, String type, int array, String init, int offset) {
    }

    private static final class Resource {
        Translated.Type type;
        String name, text, glsl, format;
        int binding, index = -1, stages;
        boolean writes;
    }

    /** A value one stage hands to the next that the pack did not declare as a varying itself. */
    private static final class HandOff {
        final String name, type;
        final boolean flat;
        /** Array size, 0: none. */
        final int count;
        int location;

        HandOff(String name, String type, boolean flat, int count) {
            this.name = name;
            this.type = type;
            this.flat = flat;
            this.count = count;
        }
    }

    /** Generated text with the source line behind every line of it. */
    static final class Writer {
        final StringBuilder sb = new StringBuilder(1 << 15);
        int[] map = new int[1024];
        int lines = 1;
        /** Source line of the text being written on the current line, 0 for ours. */
        private int cur;
        private boolean blank = true;

        void newline() {
            if (blank) {
                return;
            }
            sb.append('\n');
            if (++lines >= map.length) {
                map = java.util.Arrays.copyOf(map, lines * 2);
            }
            map[lines] = 0;
            blank = true;
        }

        /** Text of ours on lines of its own. */
        void own(String s) {
            newline();
            for (int i = 0; i < s.length(); ) {
                int e = s.indexOf('\n', i);
                if (e < 0) {
                    e = s.length();
                }
                if (e > i) {
                    sb.append(s, i, e);
                    blank = false;
                    newline();
                }
                i = e + 1;
            }
            cur = 0;
        }

        /** Our text on the line of a pack statement. */
        void at(int line, String s) {
            if (line != cur || blank) {
                newline();
                cur = line;
                map[lines] = line;
            }
            sb.append(s);
            blank = false;
        }

        /** Text of ours behind tokens of the pack, by token. */
        Map<Integer, String> after = Map.of();

        void tokens(Toks t, int from, int to) {
            boolean first = true;
            for (int i = from; i < to; i++) {
                String s = t.text[i];
                int l = t.line[i];
                if (l != cur || blank) {
                    newline();
                    cur = l;
                    map[lines] = l;
                } else if (!first && Toks.gap(t, i - 1, i)) {
                    sb.append(' ');
                }
                sb.append(s);
                if (!after.isEmpty()) {
                    String more = after.get(i);
                    if (more != null) {
                        sb.append(more);
                    }
                }
                blank = false;
                first = false;
            }
        }
    }

    private final class Work {
        final Stage stage;
        final Preprocessor pp;
        final Unit u;
        final Toks t;
        /** Names of the pack that are written differently (canonical uniforms and attributes). */
        final Map<String, String> rename = new HashMap<>();
        final Set<String> needed = new TreeSet<>(), defines = new HashSet<>(), emulated = new TreeSet<>();
        /** Names with a value only after am_fetch(). */
        final Set<String> late = new HashSet<>();
        /** Statements for the start of main. */
        final List<String> start = new ArrayList<>();
        final List<Item> moved = new ArrayList<>();
        final List<Item> uniforms = new ArrayList<>();
        final Map<Item, Resource> resources = new HashMap<>();
        final List<HandOff> receives = new ArrayList<>(), gives = new ArrayList<>();
        final Set<Integer> frags = new TreeSet<>();
        final List<Item> outs = new ArrayList<>();
        final Map<Item, Integer> attachment = new HashMap<>();
        /** {@code gone}: the pictures of distant land ask for their holes at the end ({@link LandSkins#GONE}). */
        boolean discards, imageWrites, depth, gone;
        int texCoords;

        Work(Stage stage, String source) {
            this.stage = stage;
            Map<String, String> macros = spec.macros;
            try {
                pp = Preprocessor.run(source, macros, extensionMacros);
            } catch (Unit.ParseError e) {
                throw new Failure(stage, "ERROR: 0:" + e.line + ": " + e.getMessage());
            }
            Preprocessor.clean(pp.out);
            if (pp.error != null) {
                throw new Failure(stage, "ERROR: 0:" + pp.errorLine + ": " + pp.error);
            }
            for (String w : pp.warnings) {
                warnings.add(stage.ending.substring(1) + " " + w);
            }
            Toks all = names(known(pp.out));
            t = fixes.contains(stage + " choice") ? choices(all) : all;
            steps = pp.extensions.keySet().stream().noneMatch(e -> e.contains("16") || e.contains("arithmetic_types"));
            try {
                u = new Unit(stage, t);
            } catch (Unit.ParseError e) {
                throw new Failure(stage, "ERROR: 0:" + e.line + ": " + e.getMessage());
            }
        }

        /** Declarations in front for well-known uniforms the pack uses without one. */
        private Toks known(Toks in) {
            Toks o = null;
            for (Map.Entry<String, String> e : Names.KNOWN.entrySet()) {
                if (fixes.contains(stage + " uniform " + e.getKey())) {
                    o = o == null ? new Toks(in.n + 16) : o;
                    o.add("uniform", Toks.IDENT, 0);
                    o.add(e.getValue(), Toks.IDENT, 0);
                    o.add(e.getKey(), Toks.IDENT, 0);
                    o.add(";", Toks.PUNCT, 0);
                }
            }
            // a value the next stage takes and this one sets without ever having declared it (Iris adds the line)
            for (String f : new TreeSet<>(fixes)) {
                if (f.startsWith(stage + " out ")) {
                    o = o == null ? new Toks(in.n + 16) : o;
                    for (String w : f.substring(stage.toString().length() + 1).split(" ")) {
                        o.add(w, Toks.IDENT, 0);
                    }
                    o.add(";", Toks.PUNCT, 0);
                }
            }
            if (o == null) {
                return in;
            }
            for (int i = 0; i < in.n; i++) {
                o.add(in.text[i], in.kind[i], in.line[i]);
            }
            return o;
        }

        // -------------------------------------------------------------- old names

        /** Old built-in names and functions, and words that are taken now, to today's. */
        private Toks names(Toks in) {
            Toks o = new Toks(in.n + 64);
            boolean arrayFrag = false;
            if (stage == Stage.FRAGMENT) {
                for (int i = 0; i < in.n; i++) {
                    if (in.text[i].equals("gl_FragData") && !(in.is(i + 1, "[") && in.is(i + 3, "]") && in.kind[i + 2] == Toks.NUM)) {
                        arrayFrag = true;
                    }
                }
            }
            for (int i = 0; i < in.n; i++) {
                String s = in.text[i];
                if (in.kind[i] != Toks.IDENT) {
                    o.add(s, in.kind[i], in.line[i]);
                    continue;
                }
                boolean call = in.is(i + 1, "("), field = i > 0 && in.is(i - 1, ".");
                if (s.startsWith("gl_") && !field) {
                    if (s.equals("gl_TextureMatrix") && index(in, i) >= 0) {
                        int k = index(in, i);
                        s = k == 0 ? "am_TextureMatrix" : k <= 2 && spec.kind != ProgramSpec.Kind.FULLSCREEN ? "am_LightMatrix" : "am_Identity";
                        o.add(s, Toks.IDENT, in.line[i]);
                        i += 3;
                        continue;
                    }
                    if (s.equals("gl_TexCoord")) {
                        int k = index(in, i);
                        texCoords = Math.max(texCoords, k < 0 ? 8 : k + 1);
                    }
                    if (s.equals("gl_FragData") && stage == Stage.FRAGMENT) {
                        if (!arrayFrag) {
                            o.add("am_Frag" + index(in, i), Toks.IDENT, in.line[i]);
                            i += 3;
                        } else {
                            o.add("am_FragData", Toks.IDENT, in.line[i]);
                        }
                        continue;
                    }
                    if (s.equals("gl_FragColor") && arrayFrag) {
                        o.add("am_FragData", Toks.IDENT, in.line[i]);
                        o.add("[", Toks.PUNCT, in.line[i]);
                        o.add("0", Toks.NUM, in.line[i]);
                        o.add("]", Toks.PUNCT, in.line[i]);
                        continue;
                    }
                    String r = GL(s);
                    o.add(r == null ? s : r, Toks.IDENT, in.line[i]);
                    continue;
                }
                if (call && !field) {
                    if (s.equals("ftransform") && in.is(i + 2, ")")) {
                        o.add("am_ftransform", Toks.IDENT, in.line[i]);
                        i += 2;
                        continue;
                    }
                    String f = Names.FUNCTIONS.get(s);
                    if (f != null) {
                        o.add(f, Toks.IDENT, in.line[i]);
                        continue;
                    }
                }
                if (s.equals("highp") || s.equals("mediump") || s.equals("lowp")) {
                    continue; // OpenGL on a desktop ignores them, Vulkan would calculate with 16 bits
                }
                if (!call && Names.TAKEN.contains(s) || Names.RESERVED.contains(s)
                        || Names.SOFT.contains(s) && !(i + 1 < in.n && in.kind[i + 1] == Toks.IDENT) && !in.is(i + 1, "layout")) {
                    s = "am_n_" + s;
                }
                o.add(s, Toks.IDENT, in.line[i]);
            }
            return o;
        }

        private String GL(String s) {
            String r = stage == Stage.VERTEX ? Names.GL_VERTEX.get(s) : stage == Stage.FRAGMENT ? Names.GL_FRAGMENT.get(s)
                    : s.equals("gl_FrontColor") ? "am_FrontColor" : s.equals("gl_BackColor") ? "am_Unused" : null;
            if (r == null) {
                r = Names.GL.get(s);
            }
            if (r == null && s.equals("gl_InstanceID")) {
                r = "am_InstanceID";
            }
            return r;
        }

        /** The constant index after a name ({@code name [ 3 ]}), or -1. */
        private int index(Toks in, int i) {
            if (in.is(i + 1, "[") && in.is(i + 3, "]") && in.kind[i + 2] == Toks.NUM) {
                try {
                    return (int) Eval.number(in.text[i + 2]);
                } catch (NumberFormatException e) {
                    return -1;
                }
            }
            return -1;
        }

        // -------------------------------------------------------------- what the surroundings give

        /** Uniforms, attributes and samplers that have a canonical name lose their declaration. */
        void canonical() {
            // OptiFine and Iris declare these themselves when a pack only uses them
            for (Map<String, String> m : stage == Stage.VERTEX ? List.of(Names.UNIFORMS, Names.ATTRIBUTES) : List.of(Names.UNIFORMS)) {
                for (Map.Entry<String, String> e : m.entrySet()) {
                    if (!u.byName.containsKey(e.getKey())) {
                        rename.put(e.getKey(), e.getValue());
                    }
                }
            }
            // but a parameter or a local variable of that name is the pack's own
            for (int i = 1; i < t.n; i++) {
                if (t.kind[i] == Toks.IDENT && t.kind[i - 1] == Toks.IDENT && rename.containsKey(t.text[i]) && !t.text[i - 1].equals("return")
                        && !t.text[i - 1].equals("else")) {
                    rename.remove(t.text[i]);
                }
            }
            for (Item it : u.items) {
                if (it.kind == Kind.BLOCK && it.name.equals("gl_PerVertex")) {
                    it.dropped = true; // the built-in one is there anyway
                }
                if (it.kind != Kind.VAR || it.dropped) {
                    continue;
                }
                String orig = Names.original(it.name);
                if (it.name.startsWith("gl_") || it.name.startsWith("am_") && orig == it.name) {
                    // gl_FragCoord, gl_FragDepth and the like declared again
                    it.dropped = !(it.name.equals("gl_FragDepth") && it.layout != null);
                    it.reached = !it.dropped;
                    continue;
                }
                if (it.storage.equals("uniform")) {
                    if (Types.opaque(it.type)) {
                        String c = Names.SAMPLERS.get(orig);
                        if (c == null && !Names.IN_WORLD.matcher(orig).matches() && !spec.textures.contains(orig)) {
                            c = "am_Albedo";
                        }
                        if (c != null && it.type.equals("sampler2D") && !it.array() && has.contains(c)) {
                            rename.put(it.name, c);
                            it.dropped = true;
                        }
                        continue;
                    }
                    String c = Names.UNIFORMS.get(orig);
                    if (c == null && orig.equals("gtextureSize") && has.contains("am_Albedo")) {
                        c = "am_AlbedoSize";
                    }
                    if (c != null && !it.array()) {
                        stand(it, c, switch (c) {
                            case "am_Zero3" -> "vec3";
                            case "am_One4" -> "vec4";
                            case "am_AlphaTest" -> "float";
                            case "am_AlbedoSize" -> "ivec2";
                            default -> Names.CANONICAL.get(c).type();
                        });
                    }
                } else if (stage == Stage.VERTEX && (it.storage.equals("attribute") || it.storage.equals("in"))) {
                    String c = Names.ATTRIBUTES.get(orig);
                    if (c != null && !it.array()) {
                        stand(it, c, Names.CANONICAL.get(c).type());
                    } else {
                        // nobody fills it: 0
                        it.storage = "";
                        it.layout = null;
                        it.quals = List.of();
                        Types.Type ty = Types.of(it.type);
                        if (ty != null && !it.array()) {
                            zero(it, ty);
                        }
                        warnings.add("vsh line " + it.line + ": nothing fills the attribute " + orig);
                    }
                }
            }
        }

        private final Map<Item, String> values = new HashMap<>();

        /** {@code it} is the canonical name {@code c}: by name when the types agree, else a global filled by conversion. */
        private void stand(Item it, String c, String type) {
            if (type.equals(it.type)) {
                rename.put(it.name, c);
                it.dropped = true;
                return;
            }
            Types.Type from = Types.of(type), to = Types.of(it.type);
            if (from == null || to == null) {
                return;
            }
            it.storage = "";
            it.layout = null;
            it.quals = List.of();
            values.put(it, Types.convert(c, from, to));
            if (stage == Stage.VERTEX && Names.CANONICAL.containsKey(c) && Names.CANONICAL.get(c).scope() != Names.Scope.ALL) {
                late.add(it.name);
            }
        }

        private void zero(Item it, Types.Type ty) {
            values.put(it, Types.zero(ty));
        }

        // -------------------------------------------------------------- what main reaches

        /** {@code f(c ? a : b, x)} with samplers a and b becomes {@code (c ? f(a, x) : f(b, x))}: some drivers let packs choose between samplers. */
        private Toks choices(Toks in) {
            Toks o = in;
            for (int i = in.n - 1; i >= 0; i--) {
                if (o.kind[i] != Toks.IDENT || !o.is(i + 1, "(") || !o.text[i].startsWith("texture") && !o.text[i].startsWith("texel")) {
                    continue;
                }
                int end = o.close(i + 1), ask = -1, or = -1, comma = -1, d = 0;
                for (int k = i + 2; k < end; k++) {
                    String s = o.text[k];
                    switch (s) {
                        case "(", "[", "{" -> d++;
                        case ")", "]", "}" -> d--;
                        default -> {
                            if (d == 0 && comma < 0) {
                                ask = s.equals("?") && ask < 0 ? k : ask;
                                or = s.equals(":") && ask >= 0 ? k : or;
                                comma = s.equals(",") ? k : comma;
                            }
                        }
                    }
                }
                if (ask < 0 || or < 0 || comma < 0) {
                    continue;
                }
                Toks r = new Toks(o.n + 32);
                int[][] parts = {{0, i}, null, {i + 2, ask + 1}, {i, i + 2}, {ask + 1, or}, {comma, end + 1}, {or, or + 1}, {i, i + 2}, {or + 1, comma}, {comma, end + 1}, null, {end + 1, o.n}};
                for (int k = 0; k < parts.length; k++) {
                    if (parts[k] == null) {
                        r.add(k == 1 ? "(" : ")", Toks.PUNCT, o.line[i]);
                        continue;
                    }
                    for (int q = parts[k][0]; q < parts[k][1]; q++) {
                        r.add(o.text[q], o.kind[q], o.line[q]);
                    }
                }
                o = r;
            }
            return o;
        }

        /** Our own last word of a pixel ({@link Rebuild#NOTE}): called when it is certain that there is one. */
        private boolean notes;

        void reach() {
            List<Item> main = u.byName.getOrDefault("main", List.of());
            boolean found = false;
            for (Item it : main) {
                if (it.kind == Kind.FUNC && it.body) {
                    found = true;
                    reach(it);
                }
            }
            for (Item it : u.byName.getOrDefault("amNote", List.of())) if (it.kind == Kind.FUNC && it.body) {
                notes = true;
                reach(it);
            }
            if (!found) {
                throw new Failure(stage, "ERROR: 0:1: the " + stage.ending.substring(1) + " file has no main()");
            }
            for (Item it : u.items) {
                if (it.kind == Kind.LAYOUT || it.kind == Kind.QUAL) {
                    it.reached = true;
                }
            }
        }

        /** step() and normalize() go through our own. Not where halves are about: there is no way back from float without a word. */
        private boolean steps;
        private final java.util.ArrayDeque<Item> todo = new java.util.ArrayDeque<>();
        private boolean draining;

        void reach(Item it) {
            if (it.reached || it.dropped) {
                return;
            }
            it.reached = true;
            todo.add(it);
            if (draining) {
                return;
            }
            draining = true;
            for (Item x; (x = todo.poll()) != null; ) {
                scan(x);
            }
            draining = false;
        }

        private void scan(Item it) {
            switch (it.kind) {
                case FUNC, STRUCT -> scan(it.from, it.to);
                case BLOCK -> {
                    scan(it.from, it.to);
                    scan(it.a0, it.a1);
                }
                case VAR -> {
                    use(it.type, -1);
                    boolean before = steps;
                    steps &= !it.storage.equals("const"); // a function of ours is no constant
                    scan(it.t0, it.t1);
                    scan(it.a0, it.a1);
                    scan(it.i0, it.i1);
                    steps = before;
                    String v = values.get(it);
                    if (v != null) {
                        words(v);
                    }
                }
                default -> {
                }
            }
        }

        private void words(String s) {
            for (String w : s.split("\\W+")) {
                if (w.startsWith("am_")) {
                    note(w);
                }
            }
        }

        /** The pack's own version of a function the language has: its own name for it. */
        private boolean owns(String function) {
            return fixes.contains(stage + " own " + function) && u.first(function, Kind.FUNC) != null;
        }

        private void scan(int from, int to) {
            for (int i = from; i < to; i++) {
                if (t.kind[i] != Toks.IDENT || i > 0 && t.text[i - 1].equals(".")) {
                    continue;
                }
                String s = t.text[i];
                if (steps && t.is(i + 1, "(") && (s.equals("step") || safeNormalize && s.equals("normalize")) && !u.byName.containsKey(s)) {
                    t.text[i] = "am_" + s;
                    note("am_" + s);
                    continue;
                }
                if (!fixes.isEmpty() && t.is(i + 1, "(")) {
                    if (owns(s)) {
                        use(s, i);
                        t.text[i] = "am_f_" + s;
                        continue;
                    }
                    if ((s.equals("min3") || s.equals("max3") || s.equals("mid3")) && fixes.contains(stage + " three") && !u.byName.containsKey(s)) {
                        t.text[i] = "am_" + s;
                        defines.add("am_" + s + "(a, b, c)");
                        continue;
                    }
                    if (s.endsWith("Offset") && Names.HELPERS.containsKey("am_" + s) && fixes.contains(stage + " offset")) {
                        t.text[i] = "am_" + s;
                        note("am_" + s);
                        continue;
                    }
                }
                if (!t.is(i + 1, "(")) {
                    String r = rename.get(s);
                    if (r != null) {
                        t.text[i] = r;
                        note(r);
                        continue;
                    }
                } else if (s.startsWith("image") && (s.equals("imageStore") || s.startsWith("imageAtomic"))) {
                    imageWrites = true;
                } else if (Names.HELPERS.containsKey(s) && !u.byName.containsKey(s)) {
                    emulated.add(s);
                    continue;
                }
                if (s.equals("gl_FragDepth")) {
                    depth = true;
                }
                if (s.startsWith("am_") && !s.startsWith("am_n_") && !s.startsWith("am_f_")) {
                    note(s);
                } else if (s.equals(LandSkins.GONE)) {
                    discards = gone = true;
                    use(s, i);
                } else if (s.equals("discard") || s.equals("gl_FragDepth")) {
                    discards = true;
                } else {
                    use(s, i);
                }
            }
        }

        /** The name at token {@code at} (-1: a type) means these global statements. */
        private void use(String name, int at) {
            List<Item> l = u.byName.get(name);
            if (l == null) {
                return;
            }
            int arguments = at >= 0 && t.is(at + 1, "(") ? u.arguments(at + 1) : -1;
            for (Item x : l) {
                if (x.kind != Kind.FUNC || x.params == arguments) {
                    reach(x);
                }
            }
        }

        /** One of our own names is used. */
        void note(String s) {
            Names.Canonical c = Names.CANONICAL.get(s);
            if (c != null) {
                if (needed.add(s) && !has.contains(s)) {
                    for (String n : c.needs()) {
                        note(n);
                    }
                }
                return;
            }
            Names.Define d = Names.DEFINES.get(s);
            if (d != null) {
                if (defines.add(s)) {
                    for (String n : d.needs()) {
                        note(n);
                    }
                }
                return;
            }
            if (s.startsWith("am_Frag") && stage == Stage.FRAGMENT && !s.equals("am_FragData")) {
                frags.add(Integer.parseInt(s.substring(7)));
                return;
            }
            if (emulated.add(s)) {
                if (s.equals("am_TexMats")) {
                    note("am_TextureMatrix");
                    note("am_LightMatrix");
                } else if (s.equals("am_FrontColor") && stage == Stage.VERTEX) {
                    note("am_Color");
                }
            }
        }

        // -------------------------------------------------------------- constants and values that come late

        /** Constants whose value is none for the compiler, and globals that read the vertex before it is fetched. */
        void initializers() {
            Set<String> open = new HashSet<>();
            for (Item it : u.items) {
                if (it.kind == Kind.FUNC) {
                    open.add(it.name);
                }
            }
            for (Item it : u.items) {
                if (it.kind != Kind.VAR || !it.reached || it.dropped) {
                    continue;
                }
                if (it.storage.equals("const")) {
                    boolean plain = !fixes.contains(stage + " const " + it.name);
                    for (int i = it.i0; i < it.i1 && plain; i++) {
                        if (t.kind[i] == Toks.IDENT && !t.is(i - 1, ".")) {
                            String s = t.text[i];
                            plain = !open.contains(s) && !s.startsWith("texture") && !s.startsWith("texel")
                                    && (!s.startsWith("gl_") || s.startsWith("gl_Max") || s.equals("gl_WorkGroupSize"))
                                    && !(s.startsWith("am_") && !s.startsWith("am_n_") && !constant(s));
                        }
                    }
                    if (!plain) {
                        it.storage = "";
                        open.add(it.name);
                    }
                } else {
                    open.add(it.name);
                }
                if (stage == Stage.VERTEX && it.storage.isEmpty() && it.i1 > it.i0 && isLate(it.i0, it.i1, new HashSet<>())
                        && !(it.a1 > it.a0 && it.a1 - it.a0 == 2)) {
                    late.add(it.name);
                    moved.add(it);
                }
            }
        }

        private boolean constant(String s) {
            Names.Define d = Names.DEFINES.get(s);
            return d != null && d.needs().length == 0 && !s.equals("am_InstanceID");
        }

        private boolean isLate(int from, int to, Set<String> seen) {
            for (int i = from; i < to; i++) {
                if (t.kind[i] != Toks.IDENT || t.is(i - 1, ".")) {
                    continue;
                }
                String s = t.text[i];
                if (late.contains(s) || late(s)) {
                    return true;
                }
                if (t.is(i + 1, "(") && seen.add(s)) {
                    for (Item f : u.byName.getOrDefault(s, List.of())) {
                        if (f.kind == Kind.FUNC && f.body && isLate(f.from, f.to, seen)) {
                            return true;
                        }
                    }
                }
            }
            return false;
        }

        private boolean late(String s) {
            Names.Canonical c = Names.CANONICAL.get(s);
            if (c != null) {
                return c.scope() == Names.Scope.VERTEX || c.scope() == Names.Scope.FLAT;
            }
            Names.Define d = Names.DEFINES.get(s);
            if (d != null) {
                for (String n : d.needs()) {
                    if (late(n)) {
                        return true;
                    }
                }
            }
            return s.equals("am_FrontColor");
        }

        /**
         * Local variables without a value start at 0. Reading one before it is written gives anything; OpenGL drivers mostly
         * give 0 and packs have come to rely on it.
         */
        private Map<Integer, String> zeros() {
            Map<Integer, String> m = new HashMap<>();
            for (Item f : u.items) {
                if (f.kind != Kind.FUNC || !f.body || !f.reached || f.dropped) {
                    continue;
                }
                for (int i = t.close(f.at + 1) + 2; i < f.to - 2; i++) {
                    if (t.is(i, "struct")) {   // one that is declared inside the function: what it holds are no variables
                        int b = t.ident(i + 1) ? i + 2 : i + 1;
                        if (t.is(b, "{")) {
                            i = t.close(b);
                        }
                        continue;
                    }
                    if (t.kind[i] != Toks.IDENT || t.kind[i + 1] != Toks.IDENT || t.kind[i - 1] != Toks.PUNCT) {
                        continue;
                    }
                    String before = t.text[i - 1];
                    if (!before.equals(";") && !before.equals("{") && !before.equals("}") && !before.equals(":")) {
                        continue;
                    }
                    String zero = zero(t.text[i], 0);
                    if (zero == null) {
                        continue;
                    }
                    int p = i + 1;
                    while (t.ident(p)) {
                        if (t.is(p + 1, ";") || t.is(p + 1, ",")) {
                            m.put(p, " = " + zero);
                        }
                        int d = 0;
                        for (p++; p < f.to; p++) {
                            String s = t.text[p];
                            if (t.kind[p] == Toks.PUNCT) {
                                if (d == 0 && (s.equals(";") || s.equals(","))) {
                                    break;
                                }
                                d += s.equals("(") || s.equals("[") || s.equals("{") ? 1 : s.equals(")") || s.equals("]") || s.equals("}") ? -1 : 0;
                            }
                        }
                        if (!t.is(p, ",")) {
                            break;
                        }
                        p++;
                    }
                    i = p;
                }
            }
            return m;
        }

        /** Zero of a type, structs with plain members included; null when it has none we can write. */
        private String zero(String type, int depth) {
            Types.Type ty = Types.of(type);
            if (ty != null) {
                return Types.zero(ty);
            }
            Item s = depth > 4 ? null : u.first(type, Kind.STRUCT);
            if (s == null) {
                return null;
            }
            StringBuilder sb = new StringBuilder(type).append('(');
            for (int i = s.from + 1; i < s.to - 1; ) {
                String z = t.ident(i + 1) ? zero(t.text[i], depth + 1) : null;
                if (z == null) {
                    return null;
                }
                for (i++; ; i += 2) {
                    if (!t.is(i + 1, ";") && !t.is(i + 1, ",")) {
                        return null; // an array
                    }
                    sb.append(sb.charAt(sb.length() - 1) == '(' && sb.length() == type.length() + 1 ? "" : ", ").append(z);
                    if (t.is(i + 1, ";")) {
                        break;
                    }
                }
                i += 2;
            }
            return sb.append(')').toString();
        }

        /** Every lookup that compares goes through am_ref: the depth it asks about stays between 0 and 1. */
        private void compared(Map<Integer, String> after) {
            Set<String> names = new HashSet<>();
            for (int i = 0; i < t.n; i++) {
                if (t.is(i, "sampler2DShadow")) {
                    for (int k = i + 1; t.ident(k); k += 2) {
                        names.add(t.text[k]);
                        if (!t.is(k + 1, ",") || !t.is(k + 3, ",") && !t.is(k + 3, ";")) {
                            break;
                        }
                    }
                }
            }
            for (int i = 0; !names.isEmpty() && i < t.n; i++) {
                String s = t.text[i];
                if (t.kind[i] != Toks.IDENT || !s.startsWith("texture") || s.startsWith("textureSize") || s.startsWith("textureQuery") || s.startsWith("textureProj") || !t.is(i + 1, "(") || !t.ident(i + 2)
                        || !names.contains(t.text[i + 2]) || !t.is(i + 3, ",")) {
                    continue;
                }
                int end = t.close(i + 1), from = i + 3, d = 0, to = end;
                for (int k = i + 4, n = s.startsWith("textureGather") ? 1 : 0; k < end; k++) {
                    String x = t.text[k];
                    if (t.kind[k] != Toks.PUNCT) {
                        continue;
                    }
                    if (d == 0 && x.equals(",")) {
                        if (n-- == 0) {
                            to = k;
                            break;
                        }
                        from = k;
                    }
                    d += x.equals("(") || x.equals("[") ? 1 : x.equals(")") || x.equals("]") ? -1 : 0;
                }
                after.merge(from, " am_ref(", (x, y) -> y + x);
                after.merge(to - 1, ")", String::concat);
                emulated.add("am_ref");
            }
        }

        // -------------------------------------------------------------- text

        Writer write() {
            Writer w = new Writer();
            Map<Integer, String> after = zeros();
            compared(after);
            w.after = after;
            boolean last = stage == lastBeforeRaster;
            w.own("#version 460");
            boolean formatted = false;
            for (Map.Entry<Item, Resource> e : resources.entrySet()) {
                Resource r = e.getValue();
                formatted |= r.type == Translated.Type.IMAGE && r.format == null && !e.getKey().quals.contains("writeonly");
            }
            for (String e : pp.extensions.keySet()) {
                if (Names.EXTENSIONS.contains(e) && !pp.extensions.get(e).equals("disable")) {
                    w.own("#extension " + e + " : enable");
                }
            }
            if (formatted) {
                w.own("#extension GL_EXT_shader_image_load_formatted : enable");
            }
            // a pack that reads alphaTestRef tests by itself, and what it writes into the fourth channel may be something else
            boolean alpha = stage == Stage.FRAGMENT && spec.alphaTest && !emulated.contains("am_AlphaTest") && alphaOutput() != null;
            if (emulated.contains("am_AlphaTest") || alpha) {
                w.own("layout(constant_id = 0) const float am_AlphaTest = 0.1;");
            }
            // the surroundings, then what they do not have
            Set<String> ask = new TreeSet<>();
            for (String n : needed) {
                Names.Canonical c = Names.CANONICAL.get(n);
                boolean vertex = c.scope() == Names.Scope.VERTEX || c.scope() == Names.Scope.FLAT;
                if (has.contains(n) && (stage == Stage.VERTEX || !vertex)) {
                    ask.add(n);
                }
            }
            if (spec.around != null && (!ask.isEmpty() || stage == Stage.VERTEX)) {
                w.own(spec.around.glsl(stage, ask));
            }
            for (Map.Entry<String, Names.Canonical> e : Names.CANONICAL.entrySet()) {
                Names.Canonical c = e.getValue();
                if (needed.contains(e.getKey()) && !has.contains(e.getKey()) && c.fallback() != null) {
                    w.own(c.needs().length > 0 ? "#define " + e.getKey() + " " + c.fallback() : "const " + c.type() + " " + e.getKey() + " = " + c.fallback() + ";");
                }
            }
            for (Map.Entry<String, Names.Define> e : Names.DEFINES.entrySet()) {
                if (defines.contains(e.getKey()) && !has.contains(e.getKey())) {
                    // the shine of enchanted things is drawn by another program where the depth is equal: in the order in which
                    // packs that write it out calculate, to the last bit. Shadows and screens take the shorter way.
                    boolean exact = e.getKey().equals("am_ftransform") && spec.kind == ProgramSpec.Kind.GBUFFERS;
                    w.own("#define " + e.getKey() + " " + (exact ? "(am_Projection * am_ModelView * vec4(am_Position, 1.0))" : e.getValue().text()));
                }
            }
            block(w);
            resources(w);
            emulation(w);
            // handed over by our own hand
            boolean arrays = stage == Stage.GEOMETRY || stage == Stage.TESS_CONTROL;
            for (HandOff h : receives) {
                String n = h.count > 0 ? "[" + h.count + "]" : "";
                w.own("layout(location = " + h.location + ") " + (stage == Stage.TESS_EVAL ? "patch " : h.flat ? "flat " : "") + "in " + h.type
                        + (arrays ? " am_i" : " ") + h.name + (arrays ? "[]" : "") + n + ";");
                if (arrays) {
                    w.own(h.type + " " + h.name + (h.count > 0 ? "[" + h.count + "]" : "") + ";");
                    start.add(h.name + " = am_i" + h.name + "[0];");
                }
            }
            for (HandOff h : gives) {
                w.own("layout(location = " + h.location + ") " + (stage == Stage.TESS_CONTROL ? "patch " : h.flat ? "flat " : "") + "out " + h.type + " am_o" + h.name
                        + (h.count > 0 ? "[" + h.count + "]" : "") + ";");
            }
            if (last && spec.kind == ProgramSpec.Kind.GBUFFERS) {
                w.own("invariant gl_Position;"); // enchanted things are drawn twice, the second time where the depth is equal
            }
            if (stage == Stage.GEOMETRY) {
                StringBuilder s = new StringBuilder("void am_EmitVertex() {");
                for (HandOff h : gives) {
                    s.append(" am_o").append(h.name).append(" = ").append(source(h)).append(";");
                }
                w.own(s.append(last ? DEPTH : "").append(" EmitVertex(); }").toString());
            }
            Set<String> printed = new HashSet<>();
            for (Item it : u.items) {
                if (it.reached && !it.dropped) {
                    item(w, it, printed);
                }
            }
            main(w, last, alpha);
            w.newline();
            return w;
        }

        /** Where the value of a hand-off comes from in this stage. */
        private String source(HandOff h) {
            return h.name.equals("am_InColor") ? (stage == Stage.VERTEX || emulated.contains("am_FrontColor") ? "am_FrontColor" : "am_InColor") : h.name;
        }

        private void block(Writer w) {
            if (uniforms.isEmpty() && !emulated.contains("am_Fog")) {
                return;
            }
            TreeMap<Integer, String> lines = new TreeMap<>();
            for (Item it : uniforms) {
                Uniform f = place(it, this);
                lines.put(f.offset, "    layout(offset = " + f.offset + ") " + f.type + " " + it.name + (f.array > 0 ? "[" + f.array + "]" : "") + ";");
            }
            if (emulated.contains("am_Fog")) {
                for (String[] f : FOG) {
                    Uniform x = places.get(f[0] + " " + f[1] + " 0");
                    String had = lines.get(x.offset);
                    if (had == null) {
                        lines.put(x.offset, "    layout(offset = " + x.offset + ") " + x.type + " am_u" + x.name + ";");
                    } else {
                        w.own("#define am_u" + x.name + " " + x.name);
                    }
                }
            }
            w.own("layout(std140, set = 0, binding = 0) uniform am_Frame {\n" + String.join("\n", lines.values()) + "\n};");
        }

        private void resources(Writer w) {
            List<Map.Entry<Item, Resource>> l = new ArrayList<>(resources.entrySet());
            l.sort(java.util.Comparator.comparingInt(e -> e.getValue().binding));
            for (Map.Entry<Item, Resource> e : l) {
                Item it = e.getKey();
                Resource r = e.getValue();
                if (it.kind != Kind.VAR) {
                    continue; // blocks stay where they are: they may need structs
                }
                StringBuilder s = new StringBuilder("layout(set = 0, binding = ").append(r.binding);
                if (r.format != null) {
                    s.append(", ").append(r.format);
                }
                s.append(") uniform ");
                for (String q : it.quals) {
                    if (!q.equals("flat") && !q.equals("smooth") && !q.equals("precise")) {
                        s.append(q).append(' ');
                    }
                }
                w.at(it.line, s.append(it.type).append(' ').append(it.name).append(dims(it)).append(';').toString());
                w.newline();
            }
        }

        private String dims(Item it) {
            StringBuilder s = new StringBuilder();
            for (int d : u.dims(it)) {
                s.append('[').append(d == 0 ? "" : String.valueOf(d)).append(']');
            }
            return s.toString();
        }

        private void emulation(Writer w) {
            for (Map.Entry<String, String> h : new TreeMap<>(Names.HELPERS).entrySet()) {
                if (emulated.contains(h.getKey()) || fixes.contains(stage + " helper " + h.getKey())) {
                    w.own(h.getValue());
                }
            }
            forwards(w);
            if (emulated.contains("am_Fog")) {
                w.own("struct am_FogParameters { vec4 color; float density; float start; float end; float scale; };\n"
                        + "am_FogParameters am_Fog = am_FogParameters(vec4(am_ufogColor, 1.0), am_ufogDensity, am_ufogStart, am_ufogEnd, 1.0 / max(am_ufogEnd - am_ufogStart, 0.0001));");
            }
            if (emulated.contains("am_DepthRange")) {
                w.own("struct am_DepthRangeParameters { float near; float far; float diff; };\nconst am_DepthRangeParameters am_DepthRange = am_DepthRangeParameters(0.0, 1.0, 1.0);");
            }
            if (emulated.contains("am_TexMats")) {
                w.own("mat4 am_TexMats[8] = mat4[8](am_TextureMatrix, " + (spec.kind == ProgramSpec.Kind.FULLSCREEN ? "mat4(1.0), mat4(1.0)" : "am_LightMatrix, am_LightMatrix") + ", mat4(1.0), mat4(1.0), mat4(1.0), mat4(1.0), mat4(1.0));");
            }
            if (stage != Stage.FRAGMENT) {
                if (emulated.contains("am_FrontColor")) {
                    w.own("vec4 am_FrontColor = vec4(0);");
                }
                if (emulated.contains("am_Unused")) {
                    w.own("vec4 am_Unused = vec4(0);");
                }
                if (emulated.contains("am_TexCoord") && !received("am_TexCoord")) {
                    w.own("vec4 am_TexCoord[" + allTexCoords + "];");
                }
                if (emulated.contains("am_FogFragCoord") && !received("am_FogFragCoord")) {
                    w.own("float am_FogFragCoord;");
                }
            }
            for (int k : frags) {
                int a = map(k);
                w.own(a < 0 ? "vec4 am_Frag" + k + " = vec4(0);" : "layout(location = " + a + ") out vec4 am_Frag" + k + ";");
            }
            if (emulated.contains("am_FragData")) {
                w.own("vec4 am_FragData[8] = vec4[8](vec4(0), vec4(0), vec4(0), vec4(0), vec4(0), vec4(0), vec4(0), vec4(0));");
                for (int k = 0; k < 8; k++) {
                    if (map(k) >= 0 && (spec.attachments != null || k == 0)) {
                        w.own("layout(location = " + map(k) + ") out vec4 am_Frag" + k + ";");
                    }
                }
            }
        }

        /** Where the pack has its own round(float), round(vec3) still means the language's. */
        private void forwards(Writer w) {
            for (String f : fixes) {
                String head = stage + " forward ";
                if (!f.startsWith(head)) {
                    continue;
                }
                String name = f.substring(head.length());
                Set<String> own = new HashSet<>();
                int params = 1;
                for (Item it : u.byName.getOrDefault(name, List.of())) {
                    if (it.kind != Kind.FUNC) {
                        continue;
                    }
                    int e = t.close(it.at + 1);
                    StringBuilder types = new StringBuilder();
                    int n = 0;
                    for (int i = it.at + 2; i < e; i++) {
                        if (Types.of(t.text[i]) != null) {
                            types.append(t.text[i]).append(' ');
                            n++;
                        }
                    }
                    own.add(types.toString());
                    params = Math.max(1, n);
                }
                for (String ty : new String[]{"float", "vec2", "vec3", "vec4"}) {
                    for (boolean mixed : params > 1 && !ty.equals("float") && Names.MIXED.contains(name) ? new boolean[]{false, true} : new boolean[]{false}) {
                        StringBuilder types = new StringBuilder(), decl = new StringBuilder(), call = new StringBuilder();
                        for (int k = 0; k < params; k++) {
                            String p = mixed && k > 0 ? "float" : ty;
                            types.append(p).append(' ');
                            decl.append(k > 0 ? ", " : "").append(p).append(" a").append(k);
                            call.append(k > 0 ? ", " : "").append('a').append(k);
                        }
                        if (!own.contains(types.toString())) {
                            w.own(ty + " am_f_" + name + "(" + decl + ") { return " + name + "(" + call + "); }");
                        }
                    }
                }
            }
        }

        private boolean received(String name) {
            for (HandOff h : receives) {
                if (h.name.equals(name)) {
                    return true;
                }
            }
            return false;
        }

        private void item(Writer w, Item it, Set<String> printed) {
            switch (it.kind) {
                case FUNC -> {
                    if (it.name.equals("main") && it.body) {
                        t.text[it.at] = "am_main";
                    } else if (it.name.equals("main")) {
                        return;
                    }
                    if (it.body && fixes.contains(stage + " return " + it.name) && Types.of(it.type) != null) {
                        w.tokens(t, it.from, it.to - 1);
                        w.at(t.line[it.to - 1], " return " + Types.zero(Types.of(it.type)) + "; }");
                    } else {
                        w.tokens(t, it.from, it.to);
                    }
                    w.newline();
                }
                case STRUCT -> {
                    w.at(it.line, "struct " + it.name + " ");
                    w.tokens(t, it.from, it.to);
                    w.at(t.line[it.to - 1], ";");
                    w.newline();
                }
                case QUAL -> {
                }
                case LAYOUT -> layout(w, it);
                case BLOCK -> blockItem(w, it);
                case VAR -> {
                    boolean face = it.storage.equals("in") || it.storage.equals("out") || it.storage.equals("varying");
                    if (it.storage.equals("uniform") || face && !printed.add(it.storage + it.name)) {
                        return;
                    }
                    variable(w, it);
                }
            }
        }

        private void layout(Writer w, Item it) {
            if (it.layout == null || !it.storage.equals("in") && !it.storage.equals("out")) {
                return;
            }
            StringBuilder s = new StringBuilder("layout(");
            for (Map.Entry<String, String> e : it.layout.entrySet()) {
                String v = e.getValue();
                if (e.getKey().startsWith("local_size") && !v.isEmpty()) {
                    v = String.valueOf(size(e.getKey(), v));
                }
                s.append(s.length() > 7 ? ", " : "").append(e.getKey()).append(v.isEmpty() ? "" : " = " + v);
            }
            w.at(it.line, s.append(") ").append(it.storage).append(';').toString());
            w.newline();
        }

        int size(String key, String v) {
            try {
                return Integer.parseInt(v);
            } catch (NumberFormatException e) {
                Toks x = new Toks(4);
                x.add(v, Toks.IDENT, 0);
                try {
                    Item c = u.first(v, Kind.VAR);
                    return (int) u.eval(c.i0, c.i1);
                } catch (RuntimeException ex) {
                    throw new Failure(stage, "ERROR: 0:1: " + key + " is not a constant: " + v);
                }
            }
        }

        private void blockItem(Writer w, Item it) {
            Resource r = resources.get(it);
            StringBuilder s = new StringBuilder();
            if (r != null) {
                boolean storage = it.storage.equals("buffer");
                String pack = storage ? "std430" : "std140";
                if (it.layout != null) {
                    for (String k : it.layout.keySet()) {
                        if (k.equals("std140") || k.equals("std430") || k.equals("scalar")) {
                            pack = k;
                        }
                    }
                }
                s.append("layout(").append(pack).append(", set = 0, binding = ").append(r.binding);
                if (it.layout != null && it.layout.containsKey("row_major")) {
                    s.append(", row_major");
                }
                s.append(") ");
            } else if (it.location >= 0) {
                s.append("layout(location = ").append(it.location).append(") ");
            }
            for (String q : it.quals) {
                s.append(q).append(' ');
            }
            w.at(it.line, s.append(it.storage).append(' ').append(it.name).append(' ').toString());
            w.tokens(t, it.from, it.to);
            if (it.instance != null) {
                w.at(t.line[it.to - 1], " " + it.instance);
                w.tokens(t, it.a0, it.a1);
            }
            w.at(t.line[it.to - 1], ";");
            w.newline();
        }

        private void variable(Writer w, Item it) {
            StringBuilder s = new StringBuilder();
            String storage = it.storage;
            boolean face = storage.equals("in") || storage.equals("out") || storage.equals("varying");
            Integer attach = attachment.get(it);
            if (attach != null) {
                if (attach >= 0) {
                    s.append("layout(location = ").append(attach);
                    if (it.layout != null && it.layout.containsKey("index")) {
                        s.append(", index = ").append(it.layout.get("index"));
                    }
                    s.append(") out ");
                }
            } else if (it.name.equals("gl_FragDepth")) {
                s.append("layout(").append(it.layout.keySet().iterator().next()).append(") out ");
            } else if (face) {
                if (it.location >= 0) {
                    boolean in = storage.equals("in") || storage.equals("varying") && stage == Stage.FRAGMENT;
                    s.append("layout(location = ").append(it.location).append(") ");
                    if (it.interpolation != null && !it.interpolation.isEmpty()) {
                        s.append(it.interpolation).append(' ');
                    }
                    if (it.quals.contains("patch")) {
                        s.append("patch ");
                    }
                    s.append(in ? "in " : "out ");
                }
            } else {
                for (String q : it.quals) {
                    if (q.equals("precise") || storage.equals("shared")) {
                        s.append(q).append(' ');
                    }
                }
                if (!storage.isEmpty()) {
                    s.append(storage).append(' ');
                }
            }
            String linked = links.get(it);
            s.append(linked != null ? linked.substring(0, linked.indexOf(' ')) : it.type);
            String name = linked != null ? "am_l_" + it.name : it.name;
            w.at(it.line, s.toString());
            w.tokens(t, it.t0, it.t1);
            w.at(it.line, " " + name);
            w.tokens(t, it.a0, it.a1);
            String v = values.get(it);
            boolean go = v != null && !late.contains(it.name);
            if (it.i1 > it.i0 && !moved.contains(it) && !face) {
                w.at(t.line[it.i0], " = ");
                w.tokens(t, it.i0, it.i1);
            } else if (go) {
                w.at(it.line, " = " + v);
            } else if (v != null) {
                start.add(it.name + " = " + v + ";");
            } else if (storage.isEmpty() && !it.array() && !face && attach == null && zero(it.type, 0) != null) {
                w.at(it.line, " = " + zero(it.type, 0)); // as with local ones
            }
            w.sb.append(';');
            if (linked != null) {
                // the stage before writes another type
                w.sb.append(' ').append(it.type).append(' ').append(it.name).append(" = ")
                        .append(Types.convert(name, Types.of(linked.substring(0, linked.indexOf(' '))), Types.of(it.type))).append(';');
            }
            w.newline();
        }

        /** What the fixed alpha test looks at: gl_FragColor or gl_FragData[0]. Null for a program with outputs of its own: there Iris leaves the test to the pack, and some write 0 for water. */
        private String alphaOutput() {
            if (frags.contains(0)) {
                return "am_Frag0";
            }
            if (emulated.contains("am_FragData")) {
                return "am_FragData[0]";
            }
            return null;
        }

        /** Outputs start at 0 like every other variable: packs read them before they write them, or leave them out on some ways. */
        private List<String> zeroOutputs() {
            List<String> l = new ArrayList<>();
            if (stage != Stage.VERTEX && stage != Stage.FRAGMENT) {
                return l;
            }
            for (int k : frags) {
                if (map(k) >= 0) {
                    l.add("am_Frag" + k + " = vec4(0);");
                }
            }
            for (Item it : u.items) {
                Integer a = attachment.get(it);
                boolean out = a != null ? a >= 0 : it.location >= 0 && output(this, it);
                if (it.kind != Kind.VAR || !it.reached || it.dropped || !out || it.name.startsWith("gl_")) {
                    continue;
                }
                String z = zero(it.type, 0);
                int[] d = it.array() ? u.dims(it) : new int[0];
                if (z != null && d.length == 0) {
                    l.add(it.name + " = " + z + ";");
                } else if (z != null && d.length == 1 && d[0] > 0) {
                    l.add("for (int i = 0; i < " + d[0] + "; i++) " + it.name + "[i] = " + z + ";");
                }
            }
            return l;
        }

        private void main(Writer w, boolean last, boolean alpha) {
            String body = "    am_main();\n";
            if (stage == Stage.VERTEX) {
                w.own("void am_inputs() {");
                for (String s : zeroOutputs()) {
                    w.own("    " + s);
                }
                for (String s : start) {
                    w.own("    " + s);
                }
                for (Item it : moved) {
                    w.at(it.line, "    " + it.name + " = ");
                    w.tokens(t, it.i0, it.i1);
                    w.sb.append(';');
                    w.newline();
                }
                if (emulated.contains("am_FrontColor")) {
                    w.own("    am_FrontColor = am_Color;");
                }
                if (emulated.contains("am_TexCoord")) {
                    w.own("    for (int i = 0; i < " + allTexCoords + "; i++) am_TexCoord[i] = vec4(0.0, 0.0, 0.0, 1.0);");
                }
                if (emulated.contains("am_FogFragCoord")) {
                    w.own("    am_FogFragCoord = 0.0;");
                }
                w.own("}");
                body = spec.around == null ? "    am_inputs();\n" + body : spec.around.mainBody();
            }
            w.own("void main() {");
            if (stage != Stage.VERTEX) {
                for (String s : start) {
                    w.own("    " + s);
                }
                for (String s : zeroOutputs()) {
                    w.own("    " + s);
                }
            }
            if (depth) {
                w.own("    gl_FragDepth = gl_FragCoord.z;"); // for the ways through the program that do not set it
            }
            w.own(body);
            if (stage == Stage.FRAGMENT && gone) w.own("    if (" + LandSkins.GONE + ") discard;");
            if (stage == Stage.TESS_CONTROL && !gives.isEmpty()) {
                w.own("    if (gl_InvocationID == 0) {");
            }
            if (stage != Stage.GEOMETRY) {
                for (HandOff h : gives) {
                    w.own("    am_o" + h.name + " = " + source(h) + ";");
                }
            }
            if (stage == Stage.TESS_CONTROL && !gives.isEmpty()) {
                w.own("    }");
            }
            if (last && stage != Stage.GEOMETRY) {
                w.own("   " + DEPTH);
            }
            if (alpha) {
                // below 0: not tested, and the driver sees at pipeline creation that nothing is thrown away
                w.own("    if (am_AlphaTest >= 0.0 && " + alphaOutput() + ".a < am_AlphaTest) discard;");
            }
            if (notes) {
                w.own("    amNote();");
            }
            if (emulated.contains("am_FragData")) {
                for (int k = 0; k < 8; k++) {
                    if (map(k) >= 0 && (spec.attachments != null || k == 0)) {
                        w.own("    am_Frag" + k + " = am_FragData[" + k + "];");
                    }
                }
            }
            w.own("}");
        }
    }

    private static final String DEPTH = " gl_Position.z = (gl_Position.z + gl_Position.w) * 0.5;";
    private static final String[][] FOG = {{"fogColor", "vec3"}, {"fogDensity", "float"}, {"fogStart", "float"}, {"fogEnd", "float"}};

    /** A stage that does not translate; {@code log} in the form {@link rip.antimatter.shaders.pack.ProgramError} reads. */
    static final class Failure extends RuntimeException {
        final Stage stage;

        Failure(Stage stage, String log) {
            super(log);
            this.stage = stage;
        }
    }

    private final ProgramSpec spec;
    private final Set<String> has;
    private final Set<String> extensionMacros;
    /**
     * normalize(vec3(0)) gives 0. NVIDIA's OpenGL and Vulkan calculate alike, so there a pack behaves as its author saw it
     * anyway; with Mesa a Chocapic13 edit was black on Vulkan alone.
     */
    private final boolean safeNormalize;
    /** What earlier tries taught us ("FRAGMENT const x"). */
    private final Set<String> fixes;
    final List<String> warnings = new ArrayList<>();
    private final Map<Stage, Work> work = new EnumMap<>(Stage.class);
    private Stage lastBeforeRaster;
    private int allTexCoords;
    private final Map<String, Uniform> places = new TreeMap<>();
    private final Map<Item, Integer> slots = new HashMap<>();
    /** Inputs whose type the stage before has differently: "type name" there. */
    private final Map<Item, String> links = new HashMap<>();

    // result
    final Map<Stage, Writer> text = new EnumMap<>(Stage.class);
    final Translated result = new Translated();
    /** By place. */
    final List<Uniform> uniforms = new ArrayList<>();

    Vulkanizer(ProgramSpec spec, Set<String> fixes) {
        this.spec = spec;
        this.fixes = fixes;
        has = spec.around == null ? Set.of() : spec.around.has();
        safeNormalize = !spec.macros.containsKey("MC_GL_VENDOR_NVIDIA");
        extensionMacros = new TreeSet<>(Names.EXTENSION_MACROS);
        for (String m : spec.macros.keySet()) {
            if (m.startsWith("MC_GL_") && Names.EXTENSIONS.contains(m.substring(3))) {
                extensionMacros.add(m.substring(3));
            }
        }
        for (Stage s : Stage.values()) {
            String src = spec.sources.get(s);
            if (src != null) {
                work.put(s, new Work(s, src));
            }
        }
        for (Stage s : new Stage[]{Stage.VERTEX, Stage.TESS_EVAL, Stage.GEOMETRY}) {
            if (work.containsKey(s)) {
                lastBeforeRaster = s;
            }
        }
        for (Work w : work.values()) {
            geometry(w);
            w.canonical();
            w.reach();
            allTexCoords = Math.max(allTexCoords, w.texCoords);
        }
        allTexCoords = Math.max(allTexCoords, 1);
        outputs();
        varyings();
        for (Work w : work.values()) {
            w.initializers();
        }
        interfaces();
        for (Work w : work.values()) {
            text.put(w.stage, w.write());
            result.glsl.put(w.stage, text.get(w.stage).sb.toString());
            result.needed.addAll(w.needed);
            result.needed.retainAll(has);
        }
        result.warnings.addAll(warnings);
        Work f = work.get(Stage.FRAGMENT);
        result.discards = f != null && (f.discards || spec.alphaTest);
        Work c = work.get(Stage.COMPUTE);
        if (c != null) {
            result.workGroup = new int[]{1, 1, 1};
            for (Item it : c.u.items) {
                if (it.kind == Kind.LAYOUT && it.layout != null) {
                    it.layout.forEach((k, v) -> {
                        if (k.startsWith("local_size_") && k.length() == 12 && !v.isEmpty()) {
                            result.workGroup[k.charAt(11) - 'x'] = c.size(k, v);
                        }
                    });
                }
            }
        }
    }

    /** Inputs nobody writes, as the stage before would have to declare them: "VERTEX name" to "out vec3 name". */
    private final Map<String, String> unwritten = new HashMap<>();

    /** How the stage after this one declares an input of this name that nothing writes, as an output, or null. */
    String handed(Stage stage, String name) {
        return unwritten.get(stage + " " + name);
    }

    /** EmitVertex goes through ours; old geometry shaders say their primitives by constants. */
    private void geometry(Work w) {
        if (w.stage != Stage.GEOMETRY) {
            return;
        }
        for (int i = 0; i < w.t.n; i++) {
            if (w.t.text[i].equals("EmitVertex")) {
                w.t.text[i] = "am_EmitVertex";
            }
        }
        boolean in = false, out = false;
        for (Item it : w.u.items) {
            if (it.kind == Kind.LAYOUT && it.layout != null) {
                in |= it.storage.equals("in");
                out |= it.storage.equals("out");
            }
        }
        if (!in) {
            Item l = new Item();
            l.kind = Kind.LAYOUT;
            l.storage = "in";
            l.layout = new LinkedHashMap<>(Map.of("triangles", ""));
            w.u.items.add(0, l);
        }
        if (!out) {
            Item l = new Item();
            l.kind = Kind.LAYOUT;
            l.storage = "out";
            l.layout = new LinkedHashMap<>();
            l.layout.put("triangle_strip", "");
            String max = "3";
            Item m = w.u.first("maxVerticesOut", Kind.VAR);
            if (m != null) {
                try {
                    max = String.valueOf((int) w.u.eval(m.i0, m.i1));
                } catch (RuntimeException e) {
                    warnings.add("gsh: maxVerticesOut is not a constant");
                }
            }
            l.layout.put("max_vertices", max);
            w.u.items.add(0, l);
        }
    }

    // ------------------------------------------------------------------ fragment outputs

    private int map(int slot) {
        return spec.attachments == null ? slot : slot < spec.attachments.length ? spec.attachments[slot] : -1;
    }

    private void outputs() {
        Work f = work.get(Stage.FRAGMENT);
        if (f == null) {
            return;
        }
        Set<Integer> used = new HashSet<>();
        List<Item> open = new ArrayList<>();
        for (Item it : f.u.items) {
            if (it.kind != Kind.VAR || !it.storage.equals("out") || it.dropped || it.name.startsWith("gl_")) {
                continue;
            }
            f.outs.add(it);
            int at = -1;
            if (it.layout != null && it.layout.get("location") != null) {
                at = f.size("location", it.layout.get("location"));
            } else if (it.name.matches("outColor\\d+")) {
                at = Integer.parseInt(it.name.substring(8));
            }
            if (at < 0) {
                open.add(it);
            } else {
                slots.put(it, at);
                used.add(at);
            }
        }
        int next = 0;
        for (Item it : open) {
            while (used.contains(next)) {
                next++;
            }
            slots.put(it, next);
            used.add(next);
        }
        for (Item it : f.outs) {
            int slot = slots.get(it), n = 1;
            for (int d : it.array() ? f.u.dims(it) : new int[0]) {
                n *= Math.max(1, d);
            }
            int a = map(slot);
            for (int k = 1; k < n && a >= 0; k++) {
                if (map(slot + k) != a + k) {
                    throw new Failure(Stage.FRAGMENT, "ERROR: 0:" + it.line + ": the outputs of the array " + it.name + " do not go to neighbouring buffers");
                }
            }
            f.attachment.put(it, a);
            result.outputs = Math.max(result.outputs, slot + n);
            if (a < 0) {
                it.storage = "";
            } else if (it.reached) {
                for (int k = 0; k < n; k++) {
                    result.written |= 1 << a + k;
                }
            }
        }
        if (f.emulated.contains("am_FragData")) {
            for (int k = 0; k < 8; k++) {
                if (map(k) >= 0 && (spec.attachments != null || k == 0)) {
                    result.written |= 1 << map(k);
                    result.outputs = Math.max(result.outputs, k + 1);
                }
            }
        }
        for (int k : f.frags) {
            result.outputs = Math.max(result.outputs, k + 1);
            if (map(k) >= 0) {
                result.written |= 1 << map(k);
            }
        }
    }

    // ------------------------------------------------------------------ varyings

    private static boolean input(Work w, Item it) {
        return it.storage.equals("in") || it.storage.equals("varying") && w.stage == Stage.FRAGMENT;
    }

    private static boolean output(Work w, Item it) {
        return it.storage.equals("out") || it.storage.equals("varying") && w.stage != Stage.FRAGMENT;
    }

    private static String location(Item it) {
        return it.layout == null ? null : it.layout.get("location");
    }

    private static final Set<String> INTERPOLATION = Set.of("flat", "smooth", "noperspective", "centroid", "sample");

    private void varyings() {
        List<Work> chain = new ArrayList<>(work.values());
        chain.removeIf(w -> w.stage == Stage.COMPUTE);
        for (int k = chain.size() - 1; k >= 0; k--) {
            Work c = chain.get(k), p = k > 0 ? chain.get(k - 1) : null;
            if (c.stage == Stage.VERTEX) {
                continue; // its inputs were attributes
            }
            int[] next = {0};
            Set<Item> kept = new LinkedHashSet<>();
            boolean arrays = c.stage != Stage.FRAGMENT;
            for (Item it : new ArrayList<>(c.u.items)) {
                if (!it.reached || it.dropped || !input(c, it) || it.name == null || it.name.startsWith("gl_") || it.kind != Kind.VAR && it.kind != Kind.BLOCK) {
                    continue;
                }
                Item q = p == null ? null : match(p, it);
                boolean patch = it.quals.contains("patch");
                if (q == null) {
                    if (it.kind == Kind.BLOCK) {
                        it.location = next[0];
                        next[0] += Math.max(1, c.u.members(it.from, it.to));
                        warnings.add(c.stage.ending.substring(1) + " line " + it.line + ": nothing writes the block " + it.name);
                        continue;
                    }
                    // nobody writes it: 0
                    Types.Type ty = Types.of(it.type);
                    if (p != null && ty != null && !it.array()) {
                        unwritten.put(p.stage + " " + it.name, "out " + (it.quals.contains("flat") ? "flat " : "") + it.type + " " + it.name);
                    }
                    it.storage = "";
                    it.layout = null;
                    it.quals = List.of();
                    if (ty != null && !it.array()) {
                        c.zero(it, ty);
                    } else if (arrays && !patch) {
                        throw new Failure(c.stage, "ERROR: 0:" + it.line + ": '" + it.name + "' : nothing writes this input");
                    }
                    warnings.add(c.stage.ending.substring(1) + " line " + it.line + ": nothing writes the varying " + it.name);
                    continue;
                }
                p.reach(q);
                kept.add(q);
                if (q.location >= 0 && it.kind == Kind.VAR) { // two inputs fed by one output
                    it.location = q.location;
                    it.interpolation = q.interpolation;
                    continue;
                }
                it.location = q.location = next[0];
                int size;
                if (it.kind == Kind.BLOCK) {
                    size = p.u.members(q.from, q.to);
                } else {
                    size = p.u.locations(q.type);
                    int[] d = p.u.dims(q);
                    for (int x = p.stage == Stage.TESS_CONTROL && !patch ? 1 : 0; x < d.length; x++) {
                        size *= Math.max(1, d[x]);
                    }
                    List<String> l = new ArrayList<>();
                    for (Item x : it.quals.stream().anyMatch(INTERPOLATION::contains) ? List.of(it) : List.of(q)) {
                        for (String s : x.quals) {
                            if (INTERPOLATION.contains(s)) {
                                l.add(s);
                            }
                        }
                    }
                    Types.Type a = Types.of(q.type), b = Types.of(it.type);
                    if (a != null && a.base() != 'f' && !l.contains("flat")) {
                        l.clear();
                        l.add("flat"); // whole numbers cannot be interpolated; drivers let packs forget the word
                    }
                    it.interpolation = q.interpolation = String.join(" ", l);
                    if (a != b && a != null && b != null) {
                        if (it.array() || q.array() || arrays) {
                            throw new Failure(c.stage, "ERROR: 0:" + it.line + ": '" + it.name + "' : " + it.type + " here, " + q.type + " in the stage before");
                        }
                        links.put(it, q.type + " " + q.name);
                        warnings.add(c.stage.ending.substring(1) + " line " + it.line + ": " + it.name + " is " + it.type + " here, " + q.type + " in the stage before");
                    }
                }
                next[0] += Math.max(1, size);
            }
            if (p == null) {
                continue;
            }
            // outputs nobody reads are plain variables
            for (Item q : p.u.items) {
                if (output(p, q) && !kept.contains(q) && q.name != null && !q.name.startsWith("gl_")) {
                    if (q.kind == Kind.VAR && p.stage != Stage.TESS_CONTROL) {
                        q.storage = "";
                        q.layout = null;
                        q.quals = List.of();
                    } else if (q.reached) {
                        q.location = next[0];
                        if (q.kind == Kind.BLOCK) {
                            next[0] += Math.max(1, p.u.members(q.from, q.to));
                        } else {
                            next[0] += p.u.locations(q.type);
                            q.interpolation = "";
                        }
                    }
                }
            }
            handOffs(c, p, next);
            if (next[0] > 32) {
                warnings.add(c.stage.ending.substring(1) + ": " + next[0] + " varying locations");
            }
        }
        // a program without a fragment stage: nobody reads anything
        Work end = chain.isEmpty() ? null : chain.get(chain.size() - 1);
        if (end != null && end.stage != Stage.FRAGMENT) {
            for (Item q : end.u.items) {
                if (q.kind == Kind.VAR && output(end, q)) {
                    q.storage = "";
                    q.layout = null;
                    q.quals = List.of();
                }
            }
        }
    }

    private static Item match(Work p, Item it) {
        String loc = it.kind == Kind.VAR ? location(it) : null;
        Item byName = null;
        for (Item q : p.u.items) {
            if (q.kind != it.kind || q.dropped || !output(p, q) || q.name == null) {
                continue;
            }
            if (loc != null && loc.equals(location(q)) && q.quals.contains("patch") == it.quals.contains("patch")) {
                return q;
            }
            if (q.name.equals(it.name) && byName == null) {
                byName = q;
            }
        }
        return byName;
    }

    /** Colour, texture coordinates, fog and the flat values of a draw on their way from the vertex stage. */
    private void handOffs(Work c, Work p, int[] next) {
        List<HandOff> l = new ArrayList<>();
        if (c.emulated.contains("am_InColor")) {
            l.add(new HandOff("am_InColor", "vec4", false, 0));
        }
        if (c.stage == Stage.FRAGMENT && c.emulated.contains("am_TexCoord")) {
            l.add(new HandOff("am_TexCoord", "vec4", false, allTexCoords));
        }
        if (c.stage == Stage.FRAGMENT && c.emulated.contains("am_FogFragCoord")) {
            l.add(new HandOff("am_FogFragCoord", "float", false, 0));
        }
        for (Map.Entry<String, Names.Canonical> e : Names.CANONICAL.entrySet()) {
            if (e.getValue().scope() == Names.Scope.FLAT && c.needed.contains(e.getKey()) && has.contains(e.getKey())) {
                l.add(new HandOff(e.getKey(), e.getValue().type(), true, 0));
            }
        }
        for (HandOff h : l) {
            h.location = next[0];
            next[0] += Math.max(1, h.count);
            c.receives.add(h);
            p.gives.add(h);
            String n = h.name.equals("am_InColor") && (p.stage == Stage.VERTEX || p.emulated.contains("am_FrontColor")) ? "am_FrontColor" : h.name;
            p.note(n);
        }
    }

    // ------------------------------------------------------------------ uniforms and resources

    private Uniform place(Item it, Work w) {
        return places.get(Names.original(it.name) + " " + it.type + " " + count(it, w));
    }

    private static int count(Item it, Work w) {
        int n = it.array() ? 1 : 0;
        for (int d : it.array() ? w.u.dims(it) : new int[0]) {
            n *= d;
        }
        return n;
    }

    private void interfaces() {
        Map<String, Resource> resources = new LinkedHashMap<>();
        Map<String, String[]> loose = new TreeMap<>();
        for (Work w : work.values()) {
            Set<String> seen = new HashSet<>();
            for (Item it : w.u.items) {
                if (!it.reached || it.dropped) {
                    continue;
                }
                if (it.kind == Kind.BLOCK && (it.storage.equals("uniform") || it.storage.equals("buffer"))) {
                    boolean storage = it.storage.equals("buffer");
                    Resource r = new Resource();
                    r.type = storage ? Translated.Type.STORAGE : Translated.Type.UNIFORMS;
                    r.name = it.name;
                    r.glsl = "";
                    if (storage && it.layout != null && it.layout.get("binding") != null) {
                        r.index = w.size("binding", it.layout.get("binding"));
                    }
                    r.writes = storage && !it.quals.contains("readonly");
                    r = merge(resources, storage && r.index >= 0 ? "buffer " + r.index : it.storage + " " + it.name, r);
                    r.stages |= w.stage.vulkan;
                    w.resources.put(it, r);
                    continue;
                }
                if (it.kind != Kind.VAR || !it.storage.equals("uniform")) {
                    continue;
                }
                if (!seen.add(it.name)) {
                    it.dropped = true; // declared twice: drivers do not mind
                    continue;
                }
                if (Types.opaque(it.type)) {
                    Resource r = new Resource();
                    boolean image = Types.image(it.type);
                    r.type = image ? Translated.Type.IMAGE : Translated.Type.SAMPLER;
                    r.name = Names.original(it.name);
                    r.glsl = it.type;
                    if (image && it.layout != null) {
                        for (Map.Entry<String, String> e : it.layout.entrySet()) {
                            if (e.getValue().isEmpty() && !e.getKey().startsWith("std")) {
                                r.format = e.getKey();
                            }
                        }
                    }
                    r.writes = image && !it.quals.contains("readonly") && w.imageWrites;
                    r = merge(resources, r.name + " " + r.glsl, r);
                    r.stages |= w.stage.vulkan;
                    w.resources.put(it, r);
                    continue;
                }
                if (Types.of(it.type) == null) {
                    throw new Failure(w.stage, "ERROR: 0:" + it.line + ": '" + it.name + "' : a uniform of the type " + it.type + " is not possible here");
                }
                w.uniforms.add(it);
                String orig = Names.original(it.name);
                int n = count(it, w);
                String key = orig + " " + it.type + " " + n, init = it.i1 > it.i0 ? w.t.text(it.i0, it.i1) : null;
                String[] had = loose.get(key);
                if (had == null || had[3] == null) {
                    loose.put(key, new String[]{orig, it.type, String.valueOf(n), init});
                }
            }
            if (w.emulated.contains("am_Fog")) {
                for (String[] f : FOG) {
                    loose.putIfAbsent(f[0] + " " + f[1] + " 0", new String[]{f[0], f[1], "0", null});
                }
            }
        }
        int binding = 1;
        for (Resource r : resources.values()) {
            r.binding = binding++;
            result.resources.add(new Translated.Resource(r.type, r.binding, r.name, r.glsl, r.format, r.index, r.stages, r.writes));
        }
        int at = 0;
        for (Map.Entry<String, String[]> e : loose.entrySet()) {
            String[] v = e.getValue();
            Types.Type ty = Types.of(v[1]);
            int n = Integer.parseInt(v[2]);
            int align = n > 0 ? Math.max(16, ty.align()) : ty.align();
            at = at + align - 1 & -align;
            Uniform f = new Uniform(v[0], v[1], n, v[3], at);
            at += n > 0 ? n * Math.max(16, ty.size() + align - 1 & -align) : ty.size();
            places.put(e.getKey(), f);
            uniforms.add(f);
        }
    }

    private static Resource merge(Map<String, Resource> all, String key, Resource r) {
        Resource had = all.putIfAbsent(key, r);
        if (had == null) {
            return r;
        }
        had.writes |= r.writes;
        if (had.format == null) {
            had.format = r.format;
        }
        return had;
    }

    Collection<Stage> stages() {
        return work.keySet();
    }
}
