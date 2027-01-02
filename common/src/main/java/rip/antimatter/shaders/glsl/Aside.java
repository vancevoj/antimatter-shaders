package rip.antimatter.shaders.glsl;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.ToIntFunction;

/**
 * Takes the dear, soft parts out of a pack's full screen program and lets them be worked out for every fourth pixel only.
 *
 * <p>Packs walk along rays for light in the air, clouds, and the darkness in corners: loops that read depth, shadow or noise
 * many times for every pixel, for a result that hardly differs from one pixel to the next. Such a place is found by what
 * it does, never by the name of a pack. The program is then made twice: once as it is, drawn into small images at half the width
 * and height, which only keep what the place came to ({@link Cut#side}); and once with the place replaced by a look into those images
 * ({@link Cut#fragment}). A pixel takes from its small neighbours only those that lie at the same depth as it does itself. Where
 * none does (edges, leaves, a hand in the picture) it works the place out itself, as the pack wrote it. So edges stay as sharp as they were.
 *
 * <p>A place qualifies when it is reached once for a pixel, gives a few numbers, writes nothing else, and does not carry the picture
 * itself: what is read from a buffer this program also writes is the picture, and nothing made of that is ever taken aside.
 */
public final class Aside {
    /**
     * @param vertex   vertex stage of the small program
     * @param side     its fragment stage: writes {@code images} colours
     * @param fragment the program itself, reading {@link #IMAGE}0 ...
     * @param what     the places, for the log
     * @param share    part of the program's work that is in them, estimated
     */
    public record Cut(String vertex, String side, String fragment, int images, List<String> what, double share) {
    }

    /** Names of the small images in the program that reads them. */
    public static final String IMAGE = "amAside";
    public static final int MOST_IMAGES = 3;
    /** Reads a place needs at least to be worth it, and its share of the whole program. */
    private static final double LEAST = 6, SHARE = .04;

    private static final Set<String> VALUES = Set.of("float", "vec2", "vec3", "vec4");
    private static final Set<String> TYPES = Set.of("float", "int", "uint", "bool", "vec2", "vec3", "vec4", "ivec2", "ivec3", "ivec4", "uvec2", "uvec3", "uvec4", "bvec2", "bvec3", "bvec4", "mat2", "mat3", "mat4", "mat2x2",
            "mat2x3", "mat2x4", "mat3x2", "mat3x3", "mat3x4", "mat4x2", "mat4x3", "mat4x4", "double");
    private static final Set<String> SETS = Set.of("=", "+=", "-=", "*=", "/=", "%=", "&=", "|=", "^=", "<<=", ">>=");
    private static final Set<String> STOPS = Set.of("discard", "imageStore", "imageAtomicAdd", "imageAtomicMin", "imageAtomicMax", "imageAtomicOr", "imageAtomicAnd", "imageAtomicExchange", "imageAtomicCompSwap", "imageAtomicXor",
            "atomicAdd", "atomicMax", "atomicMin", "atomicOr", "atomicExchange", "atomicCompSwap", "atomicCounterIncrement", "gl_FragDepth", "buffer", "demote", "EmitVertex");

    private static final class Func {
        String name, type;
        int start, at, b0, b1;
        final List<String[]> params = new ArrayList<>(); // qualifier, type, name
        List<Stmt> body;
        double cost = -1;
        boolean busy;
        Set<String> writes, reads;
        final Set<Func> calls = new LinkedHashSet<>();
        /** Places it is called from, in code that main reaches; a call in a loop counts as two. */
        int called;
    }

    /** k: S simple, I if, L loop, B block, J jump (return, break ...), W switch. */
    private static final class Stmt {
        char k;
        int a, b, c0, c1;
        List<Stmt> body = List.of(), other = List.of();
    }

    private record Region(Func in, Stmt s, int call, int callEnd, List<String[]> out, double cost, String name) {
    }

    private final Toks t;
    private final ToIntFunction<String> buffer;
    private final int written;
    private final Set<String> textures;
    private final Map<String, List<Func>> functions = new LinkedHashMap<>();
    private final Map<String, String> globals = new HashMap<>(), storage = new HashMap<>();
    private final Map<String, Double> constants = new HashMap<>();
    private final Set<String> structs = new HashSet<>();
    private final List<int[]> declarations = new ArrayList<>();
    private final Set<Func> reached = new LinkedHashSet<>();

    private Aside(Toks t, ToIntFunction<String> buffer, int written, Set<String> textures) {
        this.t = t;
        this.textures = textures;
        this.buffer = buffer;
        this.written = written;
    }

    /**
     * @param vsh     the vertex stage, the preprocessor's work done
     * @param fsh     and the fragment stage
     * @param buffer  the number of a buffer by the name of a sampler, or below 0
     * @param written bits of the buffers this program writes
     * @param textures names of samplers behind which the pack puts images of its own (noise, clouds)
     * @return null when there is nothing to take aside
     */
    public static Cut cut(String vsh, String fsh, ToIntFunction<String> buffer, int written, Set<String> textures) {
        Preprocessor f = Preprocessor.run(fsh, Map.of(), Set.of()), v = Preprocessor.run(vsh, Map.of(), Set.of());
        if (f.error != null || v.error != null) return null;
        for (int i = 0; i < f.out.n; i++) if (STOPS.contains(f.out.text[i])) return null;
        Aside a = new Aside(f.out, buffer, written, textures);
        return a.scan() ? a.cut(v, f) : null;
    }

    /** A stage's text with the preprocessor's work done, as {@link #cut} wants it. */
    public static String expanded(String source, Map<String, String> macros) {
        return Expanded.of(source, macros);
    }

    // ------------------------------------------------------------------ reading the program

    private boolean scan() {
        int i = 0;
        while (i < t.n) {
            int s = i, d = 0;
            boolean paren = false, set = false;
            int name = -1;
            for (; i < t.n; i++) {
                String x = t.text[i];
                if (t.kind[i] != Toks.PUNCT) continue;
                if (x.equals("(") || x.equals("[")) {
                    if (d == 0 && x.equals("(") && !paren && !set && t.ident(i - 1) && !t.is(i - 1, "layout")) {
                        paren = true;
                        name = i - 1;
                    }
                    d++;
                } else if (x.equals(")") || x.equals("]")) d--;
                else if (x.equals("=") && d == 0) set = true;
                else if (x.equals("{") && d == 0 && !set) break;
                else if (x.equals("{") || x.equals("}")) d += x.equals("{") ? 1 : -1;
                else if (x.equals(";") && d == 0) break;
            }
            if (i >= t.n) break;
            if (t.is(i, ";")) {
                if (!paren) declare(s, i);
                i++;
                continue;
            }
            int end = t.close(i);
            if (end >= t.n) return false;
            if (paren) {
                Func f = new Func();
                f.start = s;
                f.at = name;
                f.name = t.text[name];
                f.type = t.text[name - 1];
                f.b0 = i;
                f.b1 = end;
                params(f, name + 2, t.close(name + 1));
                functions.computeIfAbsent(f.name, k -> new ArrayList<>()).add(f);
                i = end + 1;
            } else { // a struct or a block of uniforms, with what may stand behind it
                for (int k = s; k < i; k++) if (t.is(k, "struct") && t.ident(k + 1)) structs.add(t.text[k + 1]);
                i = end + 1;
                while (i < t.n && !t.is(i, ";")) i++;
                i++;
            }
        }
        for (List<Func> l : functions.values()) for (Func f : l) f.body = block(f.b0 + 1, f.b1);
        Func main = only("main");
        if (main == null) return false;
        reach(main);
        return true;
    }

    private Func only(String name) {
        List<Func> l = functions.get(name);
        return l != null && l.size() == 1 ? l.getFirst() : null;
    }

    private static final Set<String> STORES = Set.of("uniform", "in", "out", "varying", "const", "attribute", "shared", "buffer");
    private static final Set<String> QUALIFIERS = Set.of("flat", "smooth", "noperspective", "centroid", "invariant", "precise", "highp", "mediump", "lowp", "readonly", "writeonly", "coherent", "volatile", "restrict", "sample");

    /** A global declaration from s to the semicolon at e. */
    private void declare(int s, int e) {
        int p = s;
        String store = "";
        while (p < e) {
            String x = t.text[p];
            if (x.equals("layout")) p = t.close(p + 1) + 1;
            else if (STORES.contains(x)) {
                store = x;
                p++;
            } else if (QUALIFIERS.contains(x)) p++;
            else break;
        }
        if (!t.ident(p) || t.is(p, "precision")) return;
        String type = t.text[p++];
        boolean array = t.is(p, "[");
        if (array) p = t.close(p) + 1;
        declarations.add(new int[]{s, e, store.equals("out") ? 1 : 0});
        while (p < e && t.ident(p)) {
            String n = t.text[p++];
            boolean many = array;
            if (t.is(p, "[")) {
                many = true;
                p = t.close(p) + 1;
            }
            globals.put(n, many ? type + "[]" : type);
            storage.put(n, store);
            if (t.is(p, "=")) {
                int from = ++p;
                p = comma(p, e);
                if (store.equals("const") && !many) {
                    Double v = value(from, p, Map.of());
                    if (v != null) constants.put(n, type.equals("int") ? Math.rint(v) : v);
                }
            }
            if (!t.is(p, ",")) break;
            p++;
        }
    }

    /** The next comma outside of brackets, or e. */
    private int comma(int p, int e) {
        for (int d = 0; p < e; p++) {
            if (t.kind[p] != Toks.PUNCT) continue;
            String x = t.text[p];
            if (x.equals("(") || x.equals("[") || x.equals("{")) d++;
            else if (x.equals(")") || x.equals("]") || x.equals("}")) d--;
            else if (x.equals(",") && d == 0) break;
        }
        return p;
    }

    private void params(Func f, int p, int e) {
        while (p < e) {
            int to = comma(p, e);
            String q = "in";
            for (; p < to; p++) {
                String x = t.text[p];
                if (x.equals("inout") || x.equals("out")) q = x;
                else if (!x.equals("in") && !x.equals("const") && !QUALIFIERS.contains(x)) break;
            }
            if (p < to && !t.is(p, "void")) {
                String type = t.text[p++];
                boolean many = false;
                if (t.is(p, "[")) {
                    many = true;
                    p = t.close(p) + 1;
                }
                String n = p < to && t.ident(p) ? t.text[p++] : "";
                if (t.is(p, "[") && p < to) many = true;
                f.params.add(new String[]{q, many ? type + "[]" : type, n});
            }
            p = to + 1;
        }
    }

    private List<Stmt> block(int i, int e) {
        List<Stmt> l = new ArrayList<>();
        while (i < e) {
            if (t.is(i, ";")) {
                i++;
                continue;
            }
            Stmt s = statement(i, e);
            l.add(s);
            i = s.b;
        }
        return l;
    }

    private Stmt statement(int i, int e) {
        Stmt s = new Stmt();
        s.a = i;
        switch (t.text[i]) {
            case "{" -> {
                s.k = 'B';
                int c = Math.min(e, t.close(i));
                s.body = block(i + 1, c);
                s.b = c + 1;
            }
            case "if" -> {
                s.k = 'I';
                s.c0 = i + 2;
                s.c1 = t.close(i + 1);
                Stmt x = statement(Math.min(s.c1 + 1, t.n - 1), e);
                s.body = List.of(x);
                s.b = x.b;
                if (x.b < e && t.is(x.b, "else")) {
                    Stmt y = statement(Math.min(x.b + 1, t.n - 1), e);
                    s.other = List.of(y);
                    s.b = y.b;
                }
            }
            case "for", "while" -> {
                s.k = 'L';
                s.c0 = i + 2;
                s.c1 = t.close(i + 1);
                Stmt x = statement(Math.min(s.c1 + 1, t.n - 1), e);
                s.body = List.of(x);
                s.b = x.b;
            }
            case "do" -> {
                s.k = 'L';
                Stmt x = statement(i + 1, e);
                s.body = List.of(x);
                int o = Math.min(x.b + 1, t.n - 1); // while (
                s.c0 = o + 1;
                s.c1 = t.close(o);
                s.b = s.c1 + 2;
            }
            case "switch" -> {
                s.k = 'W';
                s.b = t.close(Math.min(t.close(i + 1) + 1, t.n - 1)) + 1;
            }
            default -> {
                s.k = t.text[i].equals("return") || t.text[i].equals("break") || t.text[i].equals("continue") || t.text[i].equals("discard") ? 'J' : 'S';
                int d = 0;
                for (; i < e; i++) {
                    if (t.kind[i] != Toks.PUNCT) continue;
                    String x = t.text[i];
                    if (x.equals("(") || x.equals("[") || x.equals("{")) d++;
                    else if (x.equals(")") || x.equals("]") || x.equals("}")) d--;
                    else if (x.equals(";") && d == 0) break;
                }
                s.b = Math.min(e, i + 1);
            }
        }
        if (s.b <= s.a) s.b = s.a + 1;
        return s;
    }

    /** The functions a call may mean. */
    private List<Func> meant(int at) {
        if (t.kind[at] != Toks.IDENT || !t.is(at + 1, "(")) return List.of();
        List<Func> l = functions.get(t.text[at]);
        if (l == null) return List.of();
        if (l.size() == 1) return l;
        int n = arguments(at + 1).size();
        List<Func> fit = l.stream().filter(f -> f.params.size() == n).toList();
        return fit.isEmpty() ? l : fit;
    }

    private List<int[]> arguments(int open) {
        List<int[]> l = new ArrayList<>();
        int e = t.close(open), p = open + 1;
        while (p < e) {
            int to = comma(p, e);
            l.add(new int[]{p, to});
            p = to + 1;
        }
        return l;
    }

    private void reach(Func main) {
        main.called = 1;
        List<Func> todo = new ArrayList<>(List.of(main));
        reached.add(main);
        while (!todo.isEmpty()) {
            Func f = todo.removeFirst();
            calls(f, f.body, false, todo);
        }
    }

    private void calls(Func f, List<Stmt> l, boolean loop, List<Func> todo) {
        for (Stmt s : l) {
            boolean in = loop || s.k == 'L';
            if (s.k == 'S' || s.k == 'J' || s.k == 'W') calls(f, s.a, s.b, loop, todo);
            else if (s.k != 'B') calls(f, s.c0, s.c1, in, todo);
            calls(f, s.body, in, todo);
            calls(f, s.other, in, todo);
        }
    }

    private void calls(Func f, int a, int b, boolean loop, List<Func> todo) {
        for (int i = a; i < b; i++) for (Func g : meant(i)) {
            f.calls.add(g);
            g.called += loop || f.called > 1 ? 2 : 1;
            if (reached.add(g)) todo.add(g);
        }
    }

    // ------------------------------------------------------------------ what things cost

    /** A sampler that is depth, shadow or noise. Anything else is a picture of some kind. */
    private static boolean plain(String sampler) {
        String s = sampler.toLowerCase(Locale.ROOT);
        return s.contains("depth") || s.contains("shadow") || s.contains("noise");
    }

    static boolean reads(String f) {
        return f.startsWith("texture") && !f.startsWith("textureSize") && !f.startsWith("textureQuery") || f.startsWith("texelFetch") || f.startsWith("shadow2D") || f.equals("imageLoad");
    }

    private double cost(Func f) {
        if (f.busy) return 0;
        if (f.cost < 0) {
            f.busy = true;
            f.cost = cost(f.body, locals(f.body));
            f.busy = false;
        }
        return f.cost;
    }

    private double cost(List<Stmt> l, Map<String, Double> known) {
        double c = 0;
        for (Stmt s : l) c += cost(s, known);
        return c;
    }

    private double cost(Stmt s, Map<String, Double> known) {
        return switch (s.k) {
            case 'I' -> cost(s.c0, s.c1) + .75 * (cost(s.body, known) + cost(s.other, known));
            case 'L' -> rounds(s, known) * (cost(s.body, known) + cost(s.c0, s.c1));
            case 'B' -> cost(s.body, known);
            default -> cost(s.a, s.b);
        };
    }

    private double cost(int a, int b) {
        double c = 0;
        for (int i = a; i < b; i++) {
            c += .012;
            if (t.kind[i] != Toks.IDENT || !t.is(i + 1, "(")) continue;
            if (reads(t.text[i])) c += 1;
            double most = 0;
            for (Func g : meant(i)) most = Math.max(most, cost(g));
            c += most;
        }
        return c;
    }

    /** Numbers a function gives itself at its beginning: {@code int steps = 12;}. */
    private Map<String, Double> locals(List<Stmt> l) {
        Map<String, Double> m = new HashMap<>();
        for (Stmt s : l) {
            if (s.k != 'S') continue;
            int p = t.is(s.a, "const") ? s.a + 1 : s.a;
            if (!(t.is(p, "int") || t.is(p, "float")) || !t.ident(p + 1) || !t.is(p + 2, "=")) continue;
            Double v = value(p + 3, comma(p + 3, s.b - 1), m);
            if (v != null) m.put(t.text[p + 1], t.is(p, "int") ? Math.rint(v) : v);
        }
        return m;
    }

    /** How often a loop goes round, 8 when nobody can say. */
    private double rounds(Stmt s, Map<String, Double> known) {
        if (!t.is(s.a, "for")) return 8;
        int one = s.c0, two = one;
        while (two < s.c1 && !t.is(two, ";")) two++;
        int three = two + 1;
        while (three < s.c1 && !t.is(three, ";")) three++;
        String name = null;
        double from = 0, step = 1;
        for (int i = one; i < two; i++) if (t.is(i, "=") && t.ident(i - 1)) {
            name = t.text[i - 1];
            Double v = value(i + 1, comma(i + 1, two), known);
            from = v == null ? 0 : v;
            break;
        }
        if (name == null) return 8;
        for (int i = three; i < s.c1; i++) {
            if (t.is(i, "+=") && t.is(i - 1, name)) {
                Double v = value(i + 1, comma(i + 1, s.c1), known);
                if (v != null && v > 0) step = v;
            } else if (t.is(i, "*=") || t.is(i, "<<=")) return 6;
        }
        for (int i = two + 1; i < three; i++) if ((t.is(i, "<") || t.is(i, "<=")) && t.is(i - 1, name)) {
            int e = i + 1;
            while (e < three && !t.is(e, "&&") && !t.is(e, "||")) e++;
            Double v = value(i + 1, e, known);
            return v == null ? 8 : Math.clamp(Math.ceil((v - from + (t.is(i, "<=") ? 1 : 0)) / step), 1, 256);
        }
        return 8;
    }

    private int vp;

    /** A constant of numbers and named constants, or null. */
    private Double value(int a, int b, Map<String, Double> known) {
        vp = a;
        try {
            double v = sum(b, known);
            return vp == b ? v : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private double sum(int b, Map<String, Double> known) {
        double v = product(b, known);
        while (vp < b && (t.is(vp, "+") || t.is(vp, "-"))) v += (t.text[vp++].equals("+") ? 1 : -1) * product(b, known);
        return v;
    }

    private double product(int b, Map<String, Double> known) {
        double v = single(b, known);
        while (vp < b && (t.is(vp, "*") || t.is(vp, "/"))) {
            boolean times = t.text[vp++].equals("*");
            double w = single(b, known);
            v = times ? v * w : v / w;
        }
        return v;
    }

    private double single(int b, Map<String, Double> known) {
        if (vp >= b) throw new NumberFormatException();
        if (t.is(vp, "-") || t.is(vp, "+")) return (t.text[vp++].equals("-") ? -1 : 1) * single(b, known);
        if (t.is(vp, "(") || (t.is(vp, "int") || t.is(vp, "float")) && t.is(vp + 1, "(")) {
            boolean whole = t.is(vp, "int");
            vp += t.is(vp, "(") ? 1 : 2;
            double v = sum(b, known);
            if (!t.is(vp++, ")")) throw new NumberFormatException();
            return whole ? (long) v : v;
        }
        if (t.kind[vp] == Toks.NUM) return Eval.number(t.text[vp++]);
        Double v = known.get(t.text[vp]);
        if (v == null) v = constants.get(t.text[vp]);
        if (v == null) throw new NumberFormatException();
        vp++;
        return v;
    }

    // ------------------------------------------------------------------ who writes and reads what

    /** The variable an assignment or argument ends in: {@code a[i].xy} is a. */
    private int base(int last) {
        int i = last;
        while (i > 0) {
            if (t.is(i, "]")) {
                int d = 0;
                for (; i >= 0; i--) {
                    if (t.is(i, "]")) d++;
                    else if (t.is(i, "[") && --d == 0) break;
                }
                i--;
            } else if (t.ident(i) && t.is(i - 1, ".")) i -= 2;
            else break;
        }
        return Math.max(0, i);
    }

    /** Names that are declared between a and b (locals, loop counters), with their types. */
    private Map<String, String> declared(int a, int b) {
        Map<String, String> m = new LinkedHashMap<>();
        for (int i = a; i < b; i++) {
            if (t.kind[i] != Toks.IDENT || !(TYPES.contains(t.text[i]) || structs.contains(t.text[i])) || t.is(i + 1, "(")) continue;
            int p = i + 1;
            boolean many = t.is(p, "[");
            if (many) p = t.close(p) + 1;
            if (!t.ident(p) || p >= b) continue;
            String type = t.text[i];
            int e = p;
            for (int d = 0; e < b; e++) {
                String x = t.text[e];
                if (t.kind[e] != Toks.PUNCT) continue;
                if (x.equals("(") || x.equals("[") || x.equals("{")) d++;
                else if (x.equals(")") || x.equals("]") || x.equals("}")) {
                    if (--d < 0) break;
                } else if (x.equals(";") && d == 0) break;
            }
            while (p < e && t.ident(p)) {
                m.put(t.text[p], many || t.is(p + 1, "[") ? type + "[]" : type);
                p = comma(p, e) + 1;
            }
            i = Math.max(i, Math.min(e, b) - 1);
        }
        return m;
    }

    /** Names written between a and b: assigned, counted up, or handed to a function that writes its parameter. */
    private Set<String> writes(int a, int b) {
        Set<String> w = new LinkedHashSet<>();
        for (int i = a; i < b; i++) {
            if (t.kind[i] == Toks.PUNCT) {
                String x = t.text[i];
                if (SETS.contains(x) && i > a) {
                    int v = base(i - 1);
                    if (t.ident(v)) w.add(t.text[v]);
                } else if (x.equals("++") || x.equals("--")) {
                    int v = i > a && (t.ident(i - 1) || t.is(i - 1, "]")) ? base(i - 1) : i + 1;
                    if (t.ident(v)) w.add(t.text[v]);
                }
                continue;
            }
            if (t.kind[i] != Toks.IDENT || !t.is(i + 1, "(")) continue;
            if (t.is(i, "modf") || t.is(i, "frexp")) {
                List<int[]> args = arguments(i + 1);
                if (args.size() == 2) w.add(t.text[base(args.get(1)[1] - 1)]);
            }
            for (Func g : meant(i)) {
                about(g);
                List<int[]> args = arguments(i + 1);
                for (int k = 0; k < Math.min(args.size(), g.params.size()); k++) {
                    String[] p = g.params.get(k);
                    if (!p[0].equals("in") && g.writes.contains(p[2])) w.add(t.text[base(args.get(k)[1] - 1)]);
                }
                for (String n : g.writes) if (g.params.stream().noneMatch(p -> p[2].equals(n))) w.add(n);
            }
        }
        return w;
    }

    /** Fills in which parameters and globals a function writes and reads, itself or by others. */
    private void about(Func f) {
        if (f.writes != null) return;
        f.writes = new HashSet<>();
        f.reads = new HashSet<>();
        Set<String> own = declared(f.b0 + 1, f.b1).keySet();
        for (String n : writes(f.b0 + 1, f.b1)) if (!own.contains(n)) f.writes.add(n);
        for (int i = f.b0 + 1; i < f.b1; i++) if (t.ident(i) && !t.is(i - 1, ".") && !own.contains(t.text[i])) f.reads.add(t.text[i]);
        for (Func g : closure(f.b0 + 1, f.b1)) {
            about(g);
            for (String n : g.reads) if (g.params.stream().noneMatch(p -> p[2].equals(n))) f.reads.add(n);
        }
    }

    private final Map<Long, Set<Func>> closures = new HashMap<>();
    private final Map<Func, List<Func>> direct = new HashMap<>();

    /** Every function that is reached from between a and b. */
    private Set<Func> closure(int a, int b) {
        Set<Func> had = closures.get((long) a << 32 | b);
        if (had != null) return had;
        Set<Func> all = new LinkedHashSet<>();
        List<Func> todo = new ArrayList<>();
        for (int i = a; i < b; i++) for (Func g : meant(i)) if (all.add(g)) todo.add(g);
        while (!todo.isEmpty()) {
            Func f = todo.removeFirst();
            List<Func> l = direct.get(f);
            if (l == null) {
                Set<Func> s = new LinkedHashSet<>();
                for (int i = f.b0 + 1; i < f.b1; i++) s.addAll(meant(i));
                direct.put(f, l = List.copyOf(s));
            }
            for (Func g : l) if (all.add(g)) todo.add(g);
        }
        closures.put((long) a << 32 | b, all);
        return all;
    }

    /** Reads the picture itself: a buffer this program also writes. */
    private boolean picture(int a, int b) {
        for (int i = a; i < b; i++) if (own(i)) return true;
        for (Func g : closure(a, b)) for (int i = g.b0; i < g.b1; i++) if (own(i)) return true;
        return false;
    }

    private boolean own(int i) {
        if (t.kind[i] != Toks.IDENT || !"uniform".equals(storage.get(t.text[i]))) return false;
        int k = buffer.applyAsInt(t.text[i]);
        return k >= 0 && k < 32 && (written & 1 << k) != 0;
    }

    /** There is a loop in it, or in what it calls, that reads images. */
    private boolean marches(Stmt s) {
        if (loops(s)) return true;
        for (Func g : closure(s.a, s.b)) for (Stmt x : g.body) if (loops(x)) return true;
        return false;
    }

    private boolean loops(Stmt s) {
        if (s.k == 'L' && samples(s.a, s.b)) return true;
        for (Stmt x : s.body) if (loops(x)) return true;
        for (Stmt x : s.other) if (loops(x)) return true;
        return false;
    }

    private boolean samples(int a, int b) {
        for (int i = a; i < b; i++) if (t.ident(i) && t.is(i + 1, "(") && reads(t.text[i])) return true;
        for (Func g : closure(a, b)) for (int i = g.b0; i < g.b1; i++) if (t.ident(i) && t.is(i + 1, "(") && reads(t.text[i])) return true;
        return false;
    }

    // ------------------------------------------------------------------ finding the places

    private final List<Region> found = new ArrayList<>();
    /** Why the dear places that were looked at stayed where they are (for the checks). */
    private final List<String> refused = new ArrayList<>();
    private double all;

    /**
     * @param picture names in this function that carry the picture
     * @param sharp   names that come from any other image: they may be read, but not handed on
     */
    private void walk(Func f, List<Stmt> l, Set<String> picture, Set<String> sharp, Map<String, Double> known, int depth) {
        for (Stmt s : l) {
            double c = cost(s, known);
            if (c >= LEAST && c >= SHARE * all && marches(s)) {
                Region r = region(f, s, picture, sharp, c, known);
                if (r != null) found.add(r);
                else if (s.k == 'I' || s.k == 'B') {
                    walk(f, s.body, new HashSet<>(picture), new HashSet<>(sharp), known, depth);
                    walk(f, s.other, new HashSet<>(picture), new HashSet<>(sharp), known, depth);
                } else if (s.k == 'S') calls(f, s, picture, sharp, depth);
            }
            follow(s, picture, sharp);
        }
    }

    /** Statement by statement, also in branches and loops: that something stands next to the picture does not make it one. */
    private void follow(Stmt s, Set<String> picture, Set<String> sharp) {
        if (s.body.isEmpty() && s.other.isEmpty()) {
            follow(s.a, s.b, picture, sharp);
            return;
        }
        if (s.k == 'L') follow(s.c0, s.c1, picture, sharp);
        for (int n = s.k == 'L' ? 2 : 1; n > 0; n--) { // what the first round leaves behind the second one reads
            for (Stmt x : s.body) follow(x, picture, sharp);
            for (Stmt x : s.other) follow(x, picture, sharp);
        }
    }

    /** Between a and b something of these names, or made of them, says where an image is read. Such a place would be hit or missed, never nearly right. */
    private boolean leads(int a, int b, Set<String> names, int depth) {
        Set<String> all = new HashSet<>(names);
        for (int i = a; i < b; i++) {
            if (t.kind[i] == Toks.PUNCT && SETS.contains(t.text[i])) {
                int e = i + 1;
                for (int d = 0; e < b; e++) {
                    if (t.kind[e] != Toks.PUNCT) continue;
                    String x = t.text[e];
                    if (x.equals("(") || x.equals("[") || x.equals("{")) d++;
                    else if ((x.equals(")") || x.equals("]") || x.equals("}")) && --d < 0) break;
                    else if (d == 0 && (x.equals(";") || x.equals(","))) break;
                }
                int v = base(i - 1);
                // only positions are handed on, not every number that has once met one
                if (t.ident(v) && direct(i + 1, e, all)) all.add(t.text[v]);
                continue;
            }
            if (!t.ident(i) || !t.is(i + 1, "(")) continue;
            List<int[]> args = arguments(i + 1);
            if (reads(t.text[i])) {
                if (args.size() > 1 && mentions(args.get(1)[0], args.get(1)[1], all)) return true;
                continue;
            }
            if (depth > 4) continue;
            for (Func g : meant(i)) {
                Set<String> in = new HashSet<>();
                for (int k = 0; k < Math.min(args.size(), g.params.size()); k++) if (mentions(args.get(k)[0], args.get(k)[1], all)) in.add(g.params.get(k)[2]);
                if (!in.isEmpty() && leads(g.b0 + 1, g.b1, in, depth + 1)) return true;
            }
        }
        return false;
    }

    /** The statement around a call uses what comes out of it as a place, or gives it to a name that is. */
    private boolean leads(Stmt s, int call, Func f) {
        for (int i = s.a; i < call; i++) if (t.ident(i) && t.is(i + 1, "(") && t.close(i + 1) > call && (reads(t.text[i]) || !meant(i).isEmpty())) return true;
        Set<String> w = writes(s.a, s.b);
        w.addAll(declared(s.a, s.b).keySet());
        return leads(s.b, f.b1, w, 0);
    }

    private boolean direct(int a, int b, Set<String> names) {
        return b - a < 24 && mentions(a, b, names);
    }

    // ---- what kind of images a place reads, and how often

    private static final int DEPTH = 1, SHADOW = 2, NOISE = 4, PICTURE = 8;

    /** The kind of image behind a name inside a function: depth, shadow, noise (and what else the pack brings along), or a picture. */
    private int kind(Func f, String n, int deep) {
        if ("uniform".equals(storage.get(n))) {
            String s = n.toLowerCase(Locale.ROOT);
            if (textures.contains(n) || s.contains("noise") || globals.getOrDefault(n, "").contains("3D")) return NOISE;
            return s.contains("shadow") ? SHADOW : s.contains("depth") ? DEPTH : PICTURE;
        }
        int k = 0;
        while (f != null && k < f.params.size() && !f.params.get(k)[2].equals(n)) k++;
        if (f == null || k == f.params.size() || deep > 5) return PICTURE;
        int all = 0;
        for (Func g : reached) for (int i = g.b0; i < g.b1; i++) if (t.is(i, f.name) && meant(i).contains(f)) {
            List<int[]> args = arguments(i + 1);
            if (k < args.size() && t.ident(args.get(k)[0])) all |= kind(g, t.text[args.get(k)[0]], deep + 1);
        }
        return all == 0 ? PICTURE : all;
    }

    private Func around(int i) {
        for (List<Func> l : functions.values()) for (Func f : l) if (f.b0 <= i && i < f.b1) return f;
        return null;
    }

    private int kinds(int a, int b) {
        int all = 0;
        Func f = around(a);
        for (int i = a; i < b; i++) if (t.ident(i) && t.is(i + 1, "(") && reads(t.text[i]) && t.ident(i + 2)) all |= kind(f, t.text[i + 2], 0);
        for (Func g : closure(a, b)) for (int i = g.b0; i < g.b1; i++) if (t.ident(i) && t.is(i + 1, "(") && reads(t.text[i]) && t.ident(i + 2)) all |= kind(g, t.text[i + 2], 0);
        return all;
    }

    /** How often a picture is read there. One or two times (a normal, a material) is fine; more is a blur or a mirror, and those are about sharp things. */
    private double pictures(Stmt s, Map<String, Double> known, int deep) {
        double c = 0;
        for (Stmt x : s.body) c += pictures(x, known, deep);
        for (Stmt x : s.other) c += pictures(x, known, deep);
        if (s.body.isEmpty() && s.other.isEmpty()) c += pictures(s.a, s.b, deep);
        else if (s.k != 'B') c += pictures(s.c0, s.c1, deep);
        return s.k == 'L' ? c * rounds(s, known) : c;
    }

    private double pictures(int a, int b, int deep) {
        double c = 0;
        Func f = around(a);
        for (int i = a; i < b; i++) {
            if (!t.ident(i) || !t.is(i + 1, "(")) continue;
            if (reads(t.text[i]) && t.ident(i + 2) && (kind(f, t.text[i + 2], 0) & PICTURE) != 0) c++;
            double most = 0;
            if (deep < 8) for (Func g : meant(i)) {
                double d = 0;
                Map<String, Double> known = locals(g.body);
                for (Stmt x : g.body) d += pictures(x, known, deep + 1);
                most = Math.max(most, d);
            }
            c += most;
        }
        return c;
    }

    /** A loop that goes along a line: a place of three numbers is moved on in it, or worked out in it anew. A loop that looks around one place (a soft shadow's edge) is none. */
    private boolean goesOn(Stmt s) {
        if (s.k == 'L') {
            Map<String, String> in = declared(s.a, s.b);
            for (String n : in.values()) if (n.equals("vec3") || n.equals("vec4")) return true;
            Func f = around(s.a);
            Map<String, String> all = declared(f.b0 + 1, s.a);
            for (int i = s.a; i < s.b; i++) if (t.is(i, "+=") || t.is(i, "=")) {
                String type = all.get(t.text[base(i - 1)]);
                if (type != null && (type.equals("vec3") || type.equals("vec4")) && !t.is(i - 2, ".")) return true;
            }
        }
        for (Stmt x : s.body) if (goesOn(x)) return true;
        for (Stmt x : s.other) if (goesOn(x)) return true;
        return false;
    }

    /** Why a place that reads these images must stay where it is, or null. */
    private String sharp(Stmt s, int a, int b, List<String[]> out, Map<String, Double> known) {
        if ((s != null ? pictures(s, known, 0) : pictures(a, b, 0)) > 2.5) return "goes over a picture";
        int k = kinds(a, b);
        if ((k & (SHADOW | NOISE)) == SHADOW) {
            boolean on = s != null && goesOn(s);
            for (Func g : closure(a, b)) for (Stmt x : g.body) on |= goesOn(x);
            if (!on) return "is the edge of a shadow";
        }
        if ((k & (SHADOW | NOISE)) == 0) for (String[] o : out) if (o[0].equals("vec3") || o[0].equals("vec4") || o[0].equals("vec2") && out.size() > 1) return "looks for a place";
        return null;
    }

    /** A dear call in the middle of a statement: its result alone can be taken aside, or a place inside the function. */
    private void calls(Func f, Stmt s, Set<String> picture, Set<String> sharp, int depth) {
        for (int i = s.a; i < s.b; i++) {
            List<Func> l = meant(i);
            if (l.size() != 1) continue;
            Func g = l.getFirst();
            double c = cost(g);
            if (c < LEAST || c < SHARE * all) continue;
            int end = t.close(i + 1) + 1;
            Set<String> w = writes(i, end);
            String blur = VALUES.contains(g.type) ? sharp(null, i, end, List.<String[]>of(new String[]{g.type, ""}), Map.of()) : null;
            if (VALUES.contains(g.type) && w.isEmpty() && !dirty(i, end, picture) && !picture(i, end) && blur == null && !leads(s, i, f)) {
                found.add(new Region(f, s, i, end, List.<String[]>of(new String[]{g.type, "aside_h" + i}), c, g.name));
                i = end - 1;
                continue;
            }
            refused.add(g.name + "(): " + (!VALUES.contains(g.type) ? "gives " + g.type : !w.isEmpty() ? "writes " + w : blur != null ? blur : "has the picture in it"));
            if (g.called != 1 || depth > 5) continue;
            Set<String> p = new HashSet<>(), q = new HashSet<>();
            List<int[]> args = arguments(i + 1);
            for (int k = 0; k < Math.min(args.size(), g.params.size()); k++) {
                if (mentions(args.get(k)[0], args.get(k)[1], picture)) p.add(g.params.get(k)[2]);
                if (mentions(args.get(k)[0], args.get(k)[1], sharp)) q.add(g.params.get(k)[2]);
            }
            for (String n : globals.keySet()) {
                if (picture.contains(n)) p.add(n);
                if (sharp.contains(n)) q.add(n);
            }
            walk(g, g.body, p, q, locals(g.body), depth + 1);
            i = end - 1;
        }
    }

    private boolean mentions(int a, int b, Set<String> names) {
        for (int i = a; i < b; i++) if (t.ident(i) && !t.is(i - 1, ".") && names.contains(t.text[i])) return true;
        return false;
    }

    /** Something between a and b really uses one of these names: an argument a function never looks at does not count. */
    private boolean dirty(int a, int b, Set<String> names) {
        if (names.isEmpty()) return false;
        for (int i = a; i < b; i++) {
            if (!t.ident(i)) continue;
            List<Func> l = meant(i);
            if (l.size() == 1) {
                Func g = l.getFirst();
                about(g);
                List<int[]> args = arguments(i + 1);
                for (int k = 0; k < Math.min(args.size(), g.params.size()); k++) if (g.reads.contains(g.params.get(k)[2]) && dirty(args.get(k)[0], args.get(k)[1], names)) return true;
                for (String n : names) if (globals.containsKey(n) && g.reads.contains(n)) {
                    stained = n;
                    return true;
                }
                i = t.close(i + 1);
                continue;
            }
            if (!t.is(i - 1, ".") && names.contains(t.text[i])) {
                stained = t.text[i];
                return true;
            }
        }
        return false;
    }

    private String stained;
    private int following;

    /** After a statement: what it wrote carries what it read. */
    private void follow(int a, int b, Set<String> picture, Set<String> sharp) {
        boolean p = dirty(a, b, picture), q = mentions(a, b, sharp);
        List<int[]> ranges = new ArrayList<>(List.of(new int[]{a, b}));
        for (Func g : closure(a, b)) ranges.add(new int[]{g.b0, g.b1});
        for (int[] r : ranges) for (int i = r[0]; i < r[1]; i++) {
            if (!t.ident(i) || !"uniform".equals(storage.get(t.text[i])) || !globals.getOrDefault(t.text[i], "").contains("sampler") || plain(t.text[i])) continue;
            q = true;
            p |= own(i);
        }
        if (!p && !q) return;
        Func g = t.is(a + 1, "(") && t.close(a + 1) + 2 >= b && meant(a).size() == 1 ? meant(a).getFirst() : null;
        if (g != null && following < 6) { // a call and nothing else: only what the function really makes of the picture
            List<int[]> args = arguments(a + 1);
            Set<String> in = new HashSet<>(), at = new HashSet<>();
            int n = Math.min(args.size(), g.params.size());
            for (int k = 0; k < n; k++) {
                if (mentions(args.get(k)[0], args.get(k)[1], picture)) in.add(g.params.get(k)[2]);
                if (mentions(args.get(k)[0], args.get(k)[1], sharp)) at.add(g.params.get(k)[2]);
            }
            for (String x : globals.keySet()) {
                if (picture.contains(x)) in.add(x);
                if (sharp.contains(x)) at.add(x);
            }
            following++;
            for (Stmt s : g.body) follow(s, in, at);
            following--;
            about(g);
            for (int k = 0; k < n; k++) {
                String[] x = g.params.get(k);
                if (x[0].equals("in") || !g.writes.contains(x[2])) continue;
                String to = t.text[base(args.get(k)[1] - 1)];
                if (in.contains(x[2])) picture.add(to);
                if (at.contains(x[2])) sharp.add(to);
            }
            for (String x : g.writes) if (globals.containsKey(x) && g.params.stream().noneMatch(y -> y[2].equals(x))) {
                if (in.contains(x)) picture.add(x);
                if (at.contains(x)) sharp.add(x);
            }
            return;
        }
        Set<String> w = writes(a, b);
        w.addAll(declared(a, b).keySet());
        if (p) picture.addAll(w);
        sharp.addAll(w);
    }

    private Region region(Func f, Stmt s, Set<String> picture, Set<String> sharp, double cost, Map<String, Double> known) {
        String why = null, name = null;
        double most = 0;
        for (int i = s.a; i < s.b; i++) for (Func g : meant(i)) if (cost(g) > most) {
            most = cost(g);
            name = g.name;
        }
        if (name == null) name = "a loop of " + f.name;
        for (int i = s.a; i < s.b; i++) if (t.is(i, "return") || t.is(i, "const") && s.k == 'S') why = "ends or is constant";
        Map<String, String> inside = declared(s.a, s.b), here = Map.of();
        Set<String> w = writes(s.a, s.b);
        List<String[]> out = new ArrayList<>();
        if (why == null && s.k == 'S' && (TYPES.contains(t.text[s.a]) || structs.contains(t.text[s.a])) && !t.is(s.a + 1, "(")) {
            here = inside;
            inside = Map.of();
            if (here.size() != 1 || !t.is(s.a + 2, "=")) why = "declares several things";
            else if (live(f, s, t.text[s.a + 1])) out.add(new String[]{t.text[s.a], t.text[s.a + 1]});
            else why = "declares what nobody reads";
        }
        if (why == null) {
            Map<String, String> local = declared(f.b0 + 1, s.a);
            for (String v : w) {
                if (inside.containsKey(v) || here.containsKey(v) || !live(f, s, v)) continue;
                String type = local.get(v);
                if (type == null) for (String[] p : f.params) if (p[2].equals(v)) type = p[1];
                if (type == null) type = globals.get(v);
                if (type == null || !VALUES.contains(type)) why = "writes " + v + " (" + type + ")";
                else if (picture.contains(v) || sharp.contains(v)) why = v + " has a sharp picture in it";
                else out.add(new String[]{type, v});
            }
        }
        if (why == null && !out.isEmpty() && !VALUES.contains(out.getFirst()[0])) why = "gives " + out.getFirst()[0];
        int size = 1;
        if (why == null) for (String[] o : out) size += size(o[0]);
        if (why == null && (out.isEmpty() || size > 4 * MOST_IMAGES)) why = "gives " + (size - 1) + " numbers";
        if (why == null && dirty(s.a, s.b, picture)) why = "uses the picture (" + stained + ")";
        if (why == null && picture(s.a, s.b)) why = "reads the picture";
        if (why == null) why = sharp(s, s.a, s.b, out, known);
        if (why == null) {
            Set<String> names = new HashSet<>();
            for (String[] o : out) names.add(o[1]);
            if (leads(s.b, f.b1, names, 0)) why = "says where to look";
        }
        if (why != null) {
            refused.add(name + ": " + why);
            return null;
        }
        return new Region(f, s, -1, -1, out, cost, name);
    }

    static int size(String type) {
        return type.equals("float") ? 1 : type.charAt(3) - '0';
    }

    /** Somebody still wants to know this name after the statement. */
    private boolean live(Func f, Stmt s, String v) {
        for (int i = s.b; i < f.b1; i++) if (t.ident(i) && t.text[i].equals(v) && !t.is(i - 1, ".")) return true;
        for (String[] p : f.params) if (p[2].equals(v)) return !p[0].equals("in");
        if (!globals.containsKey(v) || declared(f.b0 + 1, s.a).containsKey(v)) return false;
        if (storage.get(v).equals("out")) return true;
        Set<Func> own = closure(s.a, s.b);
        for (Func g : reached) if (g != f && (!own.contains(g) || g.called > 1)) for (int i = g.b0; i < g.b1; i++) if (t.ident(i) && t.text[i].equals(v) && !t.is(i - 1, ".")) return true;
        return false;
    }

    // ------------------------------------------------------------------ writing the two programs

    private Cut cut(Preprocessor v, Preprocessor f) {
        Func main = only("main");
        all = cost(main);
        walk(main, main.body, new HashSet<>(), new HashSet<>(), locals(main.body), 0);
        found.sort((x, y) -> Double.compare(y.cost, x.cost));
        List<Region> take = new ArrayList<>();
        int room = 4 * MOST_IMAGES;
        for (Region r : found) {
            int size = 1;
            for (String[] o : r.out) size += size(o[0]);
            if (size > room || take.stream().anyMatch(x -> x.s == r.s)) continue; // two calls in one statement: the dearer one
            room -= size;
            take.add(r);
        }
        if (take.isEmpty()) return null;
        int images = (4 * MOST_IMAGES - room + 3) / 4;
        List<String> depths = new ArrayList<>();
        for (String d : List.of("depthtex0", "gdepthtex", "depthtex1", "depthtex2")) if ("uniform".equals(storage.get(d)) && used(d) && depth(d) && depths.size() < 2) depths.add(d);
        if (depths.isEmpty() && !depth("depthtex0")) return null;

        TreeMap<Integer, Object[]> side = new TreeMap<>(), here = new TreeMap<>(); // from: to, text instead
        int at = 0;
        double share = 0;
        List<String> what = new ArrayList<>();
        for (Region r : take) {
            share += r.cost / all;
            what.add(r.name);
            int valid = at++;
            StringBuilder keep = new StringBuilder(" " + place(valid) + " = 1.0;"), get = new StringBuilder();
            for (String[] o : r.out) {
                int n = size(o[0]);
                for (int k = 0; k < n; k++, at++) {
                    String c = o[1] + (n == 1 ? "" : "." + "xyzw".charAt(k));
                    keep.append(' ').append(place(at)).append(" = ").append(c).append(';');
                    get.append(' ').append(c).append(" = aside_q").append(at / 4).append('.').append("xyzw".charAt(at % 4)).append(';');
                }
            }
            String ask = "if (aside_beside(" + valid / 4 + ", " + valid % 4 + ")) {" + get + " } else ";
            Stmt s = r.s;
            if (r.call >= 0) { // the call alone
                String h = r.out.getFirst()[1], call = t.text(r.call, r.callEnd), rest = t.text(s.a, r.call) + " " + h + " " + t.text(r.callEnd, s.b), first = r.out.getFirst()[0] + " " + h;
                String one = first + " = " + call + ";" + keep + " " + rest, two = first + "; " + ask + "{ " + h + " = " + call + "; } " + rest;
                boolean bare = t.is(s.a - 1, ")") || t.is(s.a - 1, "else"); // a single statement behind an if has no braces around it
                instead(side, s.a, s.b, bare ? "{ " + one + " }" : one);
                instead(here, s.a, s.b, bare ? "{ " + two + " }" : two);
            } else if (s.k == 'S' && r.out.getFirst()[1].equals(t.text[s.a + 1]) && VALUES.contains(t.text[s.a])) {
                put(side, s.b, keep.toString());
                instead(here, s.a, s.b, t.text[s.a] + " " + t.text[s.a + 1] + "; " + ask + "{ " + t.text(s.a + 1, s.b) + " }");
            } else {
                put(here, s.a, "{ " + ask + "{");
                put(here, s.b, "} }");
                put(side, s.a, "{");
                put(side, s.b, keep + " }");
            }
        }

        StringBuilder top = new StringBuilder();
        boolean old = f.version < 130;
        if (!old) for (int i = 0; i < images; i++) top.append("layout(location = ").append(i).append(") out vec4 aside_side").append(i).append(";\n");
        for (int[] d : declarations) if (d[2] == 1) for (int i = d[0]; i < d[1]; i++) {
            if (t.is(i, "layout")) {
                side.put(i, new Object[]{t.close(i + 1) + 1, ""});
                i = t.close(i + 1);
            } else if (t.is(i, "out")) side.put(i, new Object[]{i + 1, ""});
        }
        boolean data = false;
        for (int i = 0; i < t.n; i++) {
            if (t.kind[i] != Toks.IDENT || inside(side, i)) continue;
            String with = switch (t.text[i]) {
                case "gl_FragCoord" -> "vec4(gl_FragCoord.xy * 2.0 - 0.5, gl_FragCoord.zw)";
                case "gl_FragData" -> "aside_data";
                case "gl_FragColor" -> "aside_data[0]";
                default -> null;
            };
            if (with == null) continue;
            data |= with.startsWith("aside_data");
            Object[] e = side.get(i);
            side.put(i, new Object[]{i + 1, e == null ? with : e[1] + " " + with});
        }
        for (Object[] e : side.values()) e[1] = coordinates((String) e[1]);
        for (Object[] e : side.values()) data |= ((String) e[1]).contains("aside_data");
        if (data) top.append("vec4 aside_data[8];\n");
        StringBuilder zero = new StringBuilder();
        for (int i = 0; i < images; i++) zero.append(" aside_side").append(i).append(" = vec4(0.0);");
        first(side, main.b0 + 1, zero.toString());
        int first = Integer.MAX_VALUE;
        for (Region r : take) first = Math.min(first, r.in.start);
        first(here, first, beside(images, depths, globals.containsKey("depthtex0")));
        String text = write(side, f, top.toString());
        if (old) for (int i = 0; i < images; i++) text = text.replaceAll("\\baside_side" + i + "\\b", "gl_FragData[" + i + "]");
        String vertex = vertex(v);
        return vertex == null ? null : new Cut(vertex, text, write(here, f, ""), images, what, Math.min(1, share));
    }

    /** The name still means the depth of the picture: some packs put an image of their own behind it. */
    private boolean depth(String name) {
        return !textures.contains(name) && globals.getOrDefault(name, "sampler2D").equals("sampler2D");
    }

    /** Text that was cut out and written again knows nothing of the smaller picture yet. */
    private static String coordinates(String s) {
        return s.contains("* 2.0 - 0.5, gl_FragCoord.zw)") ? s : s.replaceAll("\\bgl_FragCoord\\b", "vec4(gl_FragCoord.xy * 2.0 - 0.5, gl_FragCoord.zw)").replaceAll("\\bgl_FragData\\b", "aside_data").replaceAll("\\bgl_FragColor\\b", "aside_data[0]");
    }

    /** Something to stand before token {@code at}, behind what is there already. */
    private static void put(TreeMap<Integer, Object[]> m, int at, String s) {
        Object[] e = m.get(at);
        if (e == null) m.put(at, new Object[]{at, s});
        else if ((Integer) e[0] == at) e[1] = e[1] + " " + s;
        else e[1] = s + " " + e[1]; // the end of one place is where the next one begins
    }

    /** Something in place of the tokens from a to b, behind what already stands before a. */
    private static void instead(TreeMap<Integer, Object[]> m, int a, int b, String s) {
        Object[] e = m.get(a);
        m.put(a, new Object[]{b, e == null ? s : e[1] + " " + s});
    }

    private static void first(TreeMap<Integer, Object[]> m, int at, String s) {
        Object[] e = m.get(at);
        if (e == null) m.put(at, new Object[]{at, s});
        else e[1] = s + " " + e[1];
    }

    private boolean used(String name) {
        for (Func g : reached) for (int i = g.b0; i < g.b1; i++) if (t.ident(i) && t.text[i].equals(name)) return true;
        return false;
    }

    private static boolean inside(TreeMap<Integer, Object[]> m, int i) {
        var e = m.floorEntry(i);
        return e != null && (Integer) e.getValue()[0] > i;
    }

    private static String place(int at) {
        return "aside_side" + at / 4 + "." + "xyzw".charAt(at % 4);
    }

    /**
     * The look into the small images. Pixel i of them stands for pixel 2 i of the picture. 1 - depth goes in a straight line over a flat surface, so four
     * neighbours that predict this pixel's depth lie on the same surface as it does; otherwise only those count that are nearly as far away.
     */
    private static String beside(int images, List<String> depths, boolean there) {
        StringBuilder s = new StringBuilder("\n");
        for (int i = 0; i < images; i++) s.append("uniform sampler2D ").append(IMAGE).append(i).append(";\n");
        if (depths.isEmpty()) {
            if (!there) s.append("uniform sampler2D depthtex0;\n");
            depths = List.of("depthtex0");
        }
        for (int i = 0; i < images; i++) s.append("vec4 aside_q").append(i).append(";\n");
        s.append("bool aside_beside(int image, int part) {\n    ivec2 p = ivec2(gl_FragCoord.xy), last = textureSize(").append(IMAGE).append("0, 0) - 1, a = min(p >> 1, last), b = min(a + 1, last);\n")
                .append("    vec2 f = vec2(p & 1) * 0.5, g = f + 0.25 * (1.0 - f * 2.0);\n")
                .append("    vec4 w = vec4((1.0 - g.x) * (1.0 - g.y), g.x * (1.0 - g.y), (1.0 - g.x) * g.y, g.x * g.y);\n");
        for (String d : depths) {
            s.append("    {\n        float z = 1.0 - texelFetch(").append(d).append(", p, 0).r;\n        vec4 n = 1.0 - vec4(texelFetch(").append(d).append(", a * 2, 0).r, texelFetch(").append(d).append(", ivec2(b.x, a.y) * 2, 0).r, texelFetch(")
                    .append(d).append(", ivec2(a.x, b.y) * 2, 0).r, texelFetch(").append(d).append(", b * 2, 0).r);\n")
                    .append("        float flatly = mix(mix(n.x, n.y, f.x), mix(n.z, n.w, f.x), f.y);\n")
                    .append("        if (abs(flatly - z) > z * 0.004 + 1e-7) w *= vec4(lessThan(abs(n - z), vec4(z * 0.04 + 1e-7)));\n    }\n");
        }
        s.append("    ivec2 c = ivec2(b.x, a.y), d = ivec2(a.x, b.y);\n");
        for (int i = 0; i < images; i++) for (String[] x : new String[][]{{"a", "a"}, {"b", "c"}, {"c", "d"}, {"d", "b"}}) s.append("    vec4 s").append(i).append(x[0]).append(" = texelFetch(").append(IMAGE).append(i).append(", ").append(x[1]).append(", 0);\n");
        s.append("    vec4 v = ");
        for (int i = 0; i < images; i++) s.append(i < images - 1 ? "image == " + i + " ? " : "").append("vec4(s").append(i).append("a[part], s").append(i).append("b[part], s").append(i).append("c[part], s").append(i).append("d[part])").append(i < images - 1 ? " : " : ";\n");
        s.append("    w *= v;\n    float sum = w.x + w.y + w.z + w.w;\n    if (sum < 0.05) return false;\n    w /= sum;\n");
        for (int i = 0; i < images; i++) s.append("    aside_q").append(i).append(" = s").append(i).append("a * w.x + s").append(i).append("b * w.y + s").append(i).append("c * w.z + s").append(i).append("d * w.w;\n");
        return s.append("    return true;\n}\n").toString();
    }

    private String write(TreeMap<Integer, Object[]> edits, Preprocessor p, String top) {
        StringBuilder s = head(p).append(top);
        int line = 0;
        boolean first = true;
        for (int i = 0; i <= t.n; i++) {
            Object[] e = edits.get(i);
            if (e != null) {
                s.append(' ').append(e[1]).append(' ');
                first = true;
                if ((Integer) e[0] > i) {
                    i = (Integer) e[0] - 1;
                    continue;
                }
            }
            if (i == t.n) break;
            if (t.line[i] != line) {
                s.append('\n');
                line = t.line[i];
                first = true;
            }
            if (!first && Toks.gap(t, i - 1, i)) s.append(' ');
            s.append(t.text[i]);
            first = false;
        }
        return s.append('\n').toString();
    }

    private static StringBuilder head(Preprocessor p) {
        StringBuilder s = new StringBuilder("#version ").append(p.version);
        if (!p.profile.isEmpty()) s.append(' ').append(p.profile);
        s.append('\n');
        p.extensions.forEach((k, v) -> s.append("#extension ").append(k).append(" : ").append(v).append('\n'));
        return s;
    }

    /** The same corners, moved so that the middle of the small image's pixel i lies on the middle of the picture's pixel 2 i. */
    private static String vertex(Preprocessor v) {
        Toks t = v.out;
        int main = -1;
        boolean wide = false, high = false;
        for (int i = 0; i < t.n; i++) {
            if (t.is(i, "main") && t.is(i + 1, "(") && t.is(t.close(i + 1) + 1, "{")) {
                int from = t.close(i + 1) + 1;
                main = t.close(from);
                for (int k = from; k < main; k++) if (t.is(k, "return")) return null; // the end might never be reached
            }
            wide |= t.is(i, "viewWidth");
            high |= t.is(i, "viewHeight");
        }
        if (main < 0 || main >= t.n) return null;
        StringBuilder s = head(v);
        if (!wide) s.append("uniform float viewWidth;\n");
        if (!high) s.append("uniform float viewHeight;\n");
        s.append(t.text(0, main)).append("\n    { vec2 aside_full = vec2(viewWidth, viewHeight), aside_small = floor((aside_full + 1.0) * 0.5);\n")
                .append("    gl_Position.xy = ((((gl_Position.xy / gl_Position.w) * 0.5 + 0.5) * aside_full * 0.5 + 0.25) / aside_small * 2.0 - 1.0) * gl_Position.w; }\n");
        return s.append(t.text(main, t.n)).append('\n').toString();
    }

    /** For the checks: the places that were taken, and those that were not, with the reason. */
    public static String about(String fsh, ToIntFunction<String> buffer, int written, Set<String> textures) {
        Preprocessor f = Preprocessor.run(fsh, Map.of(), Set.of());
        if (f.error != null) return "error " + f.error;
        for (int i = 0; i < f.out.n; i++) if (STOPS.contains(f.out.text[i])) return "has " + f.out.text[i];
        Aside a = new Aside(f.out, buffer, written, textures);
        if (!a.scan()) return "not understood";
        Func main = a.only("main");
        a.all = a.cost(main);
        a.walk(main, main.body, new HashSet<>(), new HashSet<>(), a.locals(main.body), 0);
        StringBuilder s = new StringBuilder(String.format(Locale.ROOT, "%.0f", a.all));
        for (Region r : a.found) s.append(String.format(Locale.ROOT, " | %s %.0f%%%s", r.name, 100 * r.cost / a.all, r.call >= 0 ? " (call)" : "")).append(r.out.stream().map(o -> o[0] + " " + o[1]).toList());
        for (String r : a.refused) s.append(" | not ").append(r);
        return s.toString();
    }
}
