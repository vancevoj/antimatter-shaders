package rip.antimatter.shaders.glsl;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The whole GLSL preprocessor: conditionals, macros with and without arguments, token pasting. Takes a stage's source
 * with its includes already in place and gives the live tokens with every macro expanded, so what comes after never
 * meets a directive. Tokens keep the line they came from (for a macro: the line that used it).
 *
 * <p>More lenient than the specification where OpenGL drivers are: unknown names in {@code #if} are 0, numbers there may
 * be floats, a macro may be defined twice, text after {@code #ifdef NAME} and {@code #endif} is ignored.
 */
final class Preprocessor {
    static final class Macro {
        final String name;
        /** Null: an object-like macro. */
        final String[] params;
        final Toks body;
        boolean active;

        Macro(String name, String[] params, Toks body) {
            this.name = name;
            this.params = params;
            this.body = body;
        }
    }

    private static final class Frame {
        Toks t;
        int i, end;
        Macro m;
    }

    private static final byte NO_EXPAND = 64;
    private static final Toks EMPTY = new Toks(0);

    /** Thread-local pool of token texts: the same few thousand names come back in every program. */
    private static final class Pool {
        private String[] tab = new String[1 << 15];
        private int size;

        String get(char[] s, int from, int to) {
            int h = 0;
            for (int i = from; i < to; i++) {
                h = h * 31 + s[i];
            }
            int mask = tab.length - 1, at = (h ^ h >>> 15) & mask, len = to - from;
            outer:
            for (String e; (e = tab[at]) != null; at = at + 1 & mask) {
                if (e.hashCode() != h || e.length() != len) {
                    continue;
                }
                for (int i = 0; i < len; i++) {
                    if (e.charAt(i) != s[from + i]) {
                        continue outer;
                    }
                }
                return e;
            }
            String e = new String(s, from, len).intern();
            tab[at] = e;
            if (++size > tab.length / 2) {
                grow();
            }
            return e;
        }

        private void grow() {
            String[] old = tab;
            tab = new String[old.length * 2];
            int mask = tab.length - 1;
            for (String e : old) {
                if (e != null) {
                    int h = e.hashCode(), at = (h ^ h >>> 15) & mask;
                    while (tab[at] != null) {
                        at = at + 1 & mask;
                    }
                    tab[at] = e;
                }
            }
        }
    }

    private static final ThreadLocal<Pool> POOL = ThreadLocal.withInitial(Pool::new);
    private static final String[] ASCII = new String[128];

    static {
        for (char c = 0; c < 128; c++) {
            ASCII[c] = String.valueOf(c).intern();
        }
    }

    // result
    final Toks out;
    /** 110 when the source names none. */
    int version = 110;
    /** core, compatibility, es or empty. */
    String profile = "";
    /** Live #extension lines: name to behaviour, in order. */
    final Map<String, String> extensions = new java.util.LinkedHashMap<>();
    /** The makers' own extensions for numbers of 8 and 16 bits, and what Vulkan has for the same. */
    private static final Map<String, String> SMALL = Map.of("GL_NV_gpu_shader5", "GL_EXT_shader_explicit_arithmetic_types", "GL_AMD_gpu_shader_half_float", "GL_EXT_shader_explicit_arithmetic_types_float16",
            "GL_AMD_gpu_shader_int16", "GL_EXT_shader_explicit_arithmetic_types_int16");
    /** The text of a live #error, or null. */
    String error;
    int errorLine;
    final List<String> warnings = new ArrayList<>();

    private final Map<String, Macro> macros = new HashMap<>(512);
    private final Pool pool = POOL.get();
    private final char[] s;
    private final int n;
    private int p;
    private int line = 1;
    private boolean lineStart = true;
    // conditionals
    private boolean[] live = new boolean[64], taken = new boolean[64];
    private int depth;
    // current token
    private String ct;
    private byte ck;
    private int cl;
    // macro input
    private Frame[] stack = new Frame[32];
    private int top = -1, base = -1;
    private boolean isolated;
    /** Tokens looked at. Macros that name each other twice double at every level: thirty lines of that are a billion tokens. */
    private int steps;
    private static final int MOST = 8_000_000;
    /** The tokens belong to an #if. */
    private boolean asking;
    private String pt;
    private byte pk;
    private int pl;
    private boolean pending;
    private int useLine;

    private Preprocessor(String src, Map<String, String> defs, Set<String> extensionMacros) {
        s = src.toCharArray();
        n = s.length;
        out = new Toks(Math.max(64, n / 8));
        live[0] = true;
        for (String e : extensionMacros) {
            define(e, null, one());
        }
        defs.forEach((k, v) -> define(k, null, lex(v)));
    }

    private static Toks one() {
        Toks t = new Toks(1);
        t.add("1", Toks.NUM, 0);
        return t;
    }

    static Preprocessor run(String src, Map<String, String> defs, Set<String> extensionMacros) {
        Preprocessor q = new Preprocessor(src, defs, extensionMacros);
        q.expand(q.out);
        return q;
    }

    private void define(String name, String[] params, Toks body) {
        macros.put(name, new Macro(name, params, body));
    }

    // ------------------------------------------------------------------ characters to tokens

    /** Lexes one token at p (not white space, not a comment) into ct and ck. */
    private void lexOne() {
        char c = s[p];
        int st = p;
        if (letter(c)) {
            do {
                p++;
            } while (p < n && (letter(s[p]) || digit(s[p])));
            ct = pool.get(s, st, p);
            ck = Toks.IDENT;
        } else if (digit(c) || c == '.' && p + 1 < n && digit(s[p + 1])) {
            boolean hex = c == '0' && p + 1 < n && (s[p + 1] == 'x' || s[p + 1] == 'X');
            while (p < n) {
                char d = s[p];
                if (letter(d) || digit(d) || d == '.' || (d == '+' || d == '-') && !hex && (s[p - 1] == 'e' || s[p - 1] == 'E')) {
                    p++;
                } else {
                    break;
                }
            }
            ct = pool.get(s, st, p);
            ck = Toks.NUM;
        } else {
            p++;
            char d = p < n ? s[p] : 0;
            boolean two = switch (c) {
                case '+', '-', '&', '|', '^' -> d == '=' || d == c;
                case '<', '>' -> {
                    if (d == c) {
                        if (p + 1 < n && s[p + 1] == '=') {
                            p++;
                        }
                        yield true;
                    }
                    yield d == '=';
                }
                case '*', '/', '%', '=', '!' -> d == '=';
                case '#' -> d == '#';
                default -> false;
            };
            if (two) {
                p++;
                ct = pool.get(s, st, p);
            } else {
                ct = c < 128 ? ASCII[c] : String.valueOf(c);
            }
            ck = Toks.PUNCT;
        }
    }

    private static boolean letter(char c) {
        return c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' || c == '_';
    }

    private static boolean digit(char c) {
        return c >= '0' && c <= '9';
    }

    /** A text (macro value) as tokens. */
    private Toks lex(String v) {
        if (v == null || v.isEmpty()) {
            return EMPTY;
        }
        Preprocessor q = new Preprocessor(v);
        Toks t = new Toks(4);
        while (true) {
            while (q.p < q.n && q.s[q.p] <= ' ') {
                q.p++;
            }
            if (q.p >= q.n) {
                return t;
            }
            if (q.s[q.p] == '/' && q.p + 1 < q.n && q.s[q.p + 1] == '/') {
                return t;
            }
            q.lexOne();
            t.add(q.ct, q.ck, 0);
        }
    }

    private Preprocessor(String v) {
        s = v.toCharArray();
        n = s.length;
        out = EMPTY;
    }

    /** Skips white space, comments and continued lines; false when the line (or, for code, the file) ends first. */
    private boolean skip(boolean directive) {
        while (p < n) {
            char c = s[p];
            if (c == '\n') {
                if (directive) {
                    return false;
                }
                p++;
                line++;
                lineStart = true;
            } else if (c <= ' ') {
                p++;
            } else if (c == '/' && p + 1 < n && s[p + 1] == '/') {
                while (p < n && s[p] != '\n') {
                    p++;
                }
            } else if (c == '/' && p + 1 < n && s[p + 1] == '*') {
                p += 2;
                while (p < n && !(s[p] == '*' && p + 1 < n && s[p + 1] == '/')) {
                    if (s[p++] == '\n') {
                        line++;
                    }
                }
                p = Math.min(n, p + 2);
            } else if (c == '\\') {
                int q = p + 1;
                while (q < n && (s[q] == ' ' || s[q] == '\t' || s[q] == '\r')) {
                    q++;
                }
                if (q < n && s[q] == '\n') {
                    line++;
                    p = q + 1;
                } else {
                    p++; // a stray backslash
                }
            } else if (c >= 127) {
                p++; // a byte order mark, a non-breaking space
            } else {
                return true;
            }
        }
        return false;
    }

    /** Next token of the live code, running the directives on the way. */
    private boolean fetch() {
        while (skip(false)) {
            if (lineStart && s[p] == '#') {
                p++;
                directive();
                while (!live[depth] && p < n) {
                    dead();
                }
                continue;
            }
            lineStart = false;
            lexOne();
            cl = line;
            return true;
        }
        return false;
    }

    /** One line of a dead branch: only its directives matter. */
    private void dead() {
        // p is at a line start or somewhere on a line whose rest does not matter
        boolean start = lineStart;
        while (p < n) {
            char c = s[p];
            if (c == '\n') {
                p++;
                line++;
                start = true;
            } else if (c <= ' ') {
                p++;
            } else if (c == '#' && start) {
                p++;
                directive();
                return;
            } else if (c == '/' && p + 1 < n && s[p + 1] == '*') {
                p += 2;
                while (p < n && !(s[p] == '*' && p + 1 < n && s[p + 1] == '/')) {
                    if (s[p++] == '\n') {
                        line++;
                    }
                }
                p = Math.min(n, p + 2);
            } else if (c == '/' && p + 1 < n && s[p + 1] == '/') {
                while (p < n && s[p] != '\n') {
                    p++;
                }
            } else {
                start = false;
                p++;
            }
        }
    }

    private void endLine() {
        while (skip(true)) {
            p++;
        }
        lineStart = true;
    }

    /** The rest of the directive's line as tokens. */
    private Toks rest() {
        Toks t = new Toks(8);
        while (skip(true)) {
            lexOne();
            t.add(ct, ck, line);
        }
        lineStart = true;
        return t;
    }

    private void directive() {
        // keep the token in flight (a directive inside the arguments of a macro)
        String st = ct;
        byte sk = ck;
        int sl = cl;
        directive0();
        ct = st;
        ck = sk;
        cl = sl;
    }

    private void directive0() {
        if (!skip(true)) {
            lineStart = true;
            return;
        }
        int from = p;
        while (p < n && letter(s[p])) {
            p++;
        }
        String word = pool.get(s, from, p);
        boolean on = live[depth];
        switch (word) {
            case "if", "ifdef", "ifndef" -> {
                boolean cond = false;
                if (on) {
                    if (word.equals("if")) {
                        cond = condition();
                    } else {
                        Toks t = rest();
                        cond = t.n > 0 && macros.containsKey(t.text[0]) == word.equals("ifdef");
                    }
                } else {
                    endLine();
                }
                if (++depth == live.length) {
                    live = java.util.Arrays.copyOf(live, depth * 2);
                    taken = java.util.Arrays.copyOf(taken, depth * 2);
                }
                live[depth] = on && cond;
                taken[depth] = cond || !on;
            }
            case "elif" -> {
                if (depth == 0) {
                    endLine();
                    return;
                }
                if (taken[depth] || !live[depth - 1]) {
                    live[depth] = false;
                    endLine();
                } else {
                    boolean cond = condition();
                    live[depth] = cond;
                    taken[depth] = cond;
                }
            }
            case "else" -> {
                endLine();
                if (depth > 0) {
                    live[depth] = live[depth - 1] && !taken[depth];
                    taken[depth] = true;
                }
            }
            case "endif" -> {
                endLine();
                if (depth > 0) {
                    depth--;
                }
            }
            case "define" -> {
                if (on) {
                    define();
                } else {
                    endLine();
                }
            }
            case "undef" -> {
                if (on) {
                    Toks t = rest();
                    if (t.n > 0) {
                        macros.remove(t.text[0]);
                    }
                } else {
                    endLine();
                }
            }
            case "version" -> {
                Toks t = rest();
                if (on && t.n > 0) {
                    try {
                        version = Integer.parseInt(t.text[0]);
                    } catch (NumberFormatException e) {
                        warnings.add("line " + line + ": #version " + t.text(0, t.n));
                    }
                    profile = t.n > 1 ? t.text[1] : "";
                    macros.put("__VERSION__", new Macro("__VERSION__", null, lex(String.valueOf(version))));
                    String known = profile.equals("core") || profile.isEmpty() && version >= 150 ? "GL_core_profile" : "GL_compatibility_profile";
                    macros.put(known, new Macro(known, null, one()));
                }
            }
            case "extension" -> {
                Toks t = rest();
                if (on && t.n > 0) {
                    extensions.put(SMALL.getOrDefault(t.text[0], t.text[0]), t.n > 2 ? t.text[2] : "enable");
                }
            }
            case "error" -> {
                int at = line;
                Toks t = rest();
                if (on && error == null) {
                    error = "#error " + t.text(0, t.n);
                    errorLine = at;
                }
            }
            case "include" -> {
                int at = line;
                Toks t = rest();
                if (on) {
                    warnings.add("line " + at + ": include left in the text: " + t.text(0, t.n));
                }
            }
            default -> endLine(); // pragma, line and what drivers ignore
        }
    }

    private void define() {
        if (!skip(true) || !letter(s[p])) {
            endLine();
            return;
        }
        lexOne();
        String name = ct;
        String[] params = null;
        if (p < n && s[p] == '(') {
            p++;
            List<String> l = new ArrayList<>();
            while (skip(true)) {
                lexOne();
                if (ct.equals(")")) {
                    break;
                }
                if (ck == Toks.IDENT) {
                    l.add(ct);
                }
            }
            params = l.toArray(new String[0]);
        }
        define(name, params, rest());
    }

    // ------------------------------------------------------------------ macros

    private boolean next() {
        if (pending) {
            pending = false;
            ct = pt;
            ck = pk;
            cl = pl;
            return true;
        }
        while (top > base) {
            Frame f = stack[top];
            if (f.i < f.end) {
                ct = f.t.text[f.i];
                ck = f.t.kind[f.i++];
                cl = useLine;
                return true;
            }
            if (f.m != null) {
                f.m.active = false;
            }
            top--;
        }
        return !isolated && fetch();
    }

    private void push(Toks t, Macro m) {
        if (++top == stack.length) {
            stack = java.util.Arrays.copyOf(stack, top * 2);
        }
        Frame f = stack[top];
        if (f == null) {
            f = stack[top] = new Frame();
        }
        f.t = t;
        f.i = 0;
        f.end = t.n;
        f.m = m;
        if (m != null) {
            m.active = true;
        }
    }

    /** Expands everything that comes from {@link #next} into {@code to}. */
    private void expand(Toks to) {
        while (next()) {
            if (++steps > MOST) {
                throw new Unit.ParseError(cl, "the macros of this program never end");
            }
            if (ck != Toks.IDENT) {
                to.add(ct, ck, cl);
                continue;
            }
            if (asking && ct.equals("defined")) { // brought along by a macro: its name is not expanded
                boolean paren = next() && ct.equals("(");
                if (paren) {
                    next();
                }
                to.add(macros.containsKey(ct) ? "1" : "0", Toks.NUM, 0);
                if (paren) {
                    next();
                }
                continue;
            }
            Macro m = macros.get(ct);
            if (m == null) {
                if (ct.charAt(0) == '_' && ct.equals("__LINE__")) {
                    to.add(String.valueOf(cl), Toks.NUM, cl);
                } else if (ct.charAt(0) == '_' && ct.equals("__FILE__")) {
                    to.add("0", Toks.NUM, cl);
                } else {
                    to.add(ct, ck, cl);
                }
                continue;
            }
            if (m.active) {
                to.add(ct, (byte) (Toks.IDENT | NO_EXPAND), cl);
                continue;
            }
            int at = cl;
            if (m.params == null) {
                useLine = at;
                push(m.body, m);
                continue;
            }
            String name = ct;
            if (!next()) {
                to.add(name, Toks.IDENT, at);
                return;
            }
            if (!ct.equals("(")) {
                pending = true;
                pt = ct;
                pk = ck;
                pl = cl;
                to.add(name, Toks.IDENT, at);
                continue;
            }
            List<Toks> args = new ArrayList<>(4);
            Toks a = new Toks(8);
            int d = 1;
            while (next()) {
                if (ck == Toks.PUNCT) {
                    if (ct.equals("(")) {
                        d++;
                    } else if (ct.equals(")")) {
                        if (--d == 0) {
                            break;
                        }
                    } else if (d == 1 && ct.equals(",")) {
                        args.add(a);
                        a = new Toks(8);
                        continue;
                    }
                }
                a.add(ct, ck, cl);
            }
            args.add(a);
            useLine = at;
            push(substitute(m, args), m);
        }
    }

    private Toks substitute(Macro m, List<Toks> args) {
        Toks b = m.body, r = new Toks(b.n + 16);
        Toks[] full = new Toks[args.size()];
        for (int i = 0; i < b.n; i++) {
            String t = b.text[i];
            boolean pasteNext = i + 1 < b.n && b.text[i + 1].equals("##"), pasted = i > 0 && b.text[i - 1].equals("##");
            if (t.equals("##")) {
                continue;
            }
            int at = b.kind[i] == Toks.IDENT ? param(m, t) : -1;
            int from = r.n;
            if (at < 0) {
                r.add(t, b.kind[i], 0);
            } else if (at < args.size()) {
                Toks a = args.get(at);
                if (!pasteNext && !pasted) {
                    if (full[at] == null) {
                        full[at] = isolated(a);
                    }
                    a = full[at];
                }
                for (int k = 0; k < a.n; k++) {
                    r.add(a.text[k], a.kind[k], 0);
                }
            }
            if (pasted && from > 0 && r.n > from && r.kind[from - 1] != Toks.PUNCT == (r.kind[from] != Toks.PUNCT)) {
                // glue the two neighbours into one token
                String g = (r.text[from - 1] + r.text[from]).intern();
                char c = g.charAt(0);
                r.text[from - 1] = g;
                r.kind[from - 1] = letter(c) ? Toks.IDENT : digit(c) || c == '.' && g.length() > 1 ? Toks.NUM : Toks.PUNCT;
                for (int k = from + 1; k < r.n; k++) {
                    r.text[k - 1] = r.text[k];
                    r.kind[k - 1] = r.kind[k];
                }
                r.n--;
            }
        }
        return r;
    }

    private static int param(Macro m, String t) {
        for (int i = 0; i < m.params.length; i++) {
            if (m.params[i].equals(t)) {
                return i;
            }
        }
        return -1;
    }

    /** Expands a token list on its own (an argument, an #if line). */
    private Toks isolated(Toks t) {
        boolean plain = true;
        for (int i = 0; i < t.n && plain; i++) {
            plain = t.kind[i] != Toks.IDENT || !macros.containsKey(t.text[i]);
        }
        if (plain) {
            return t;
        }
        int sb = base, su = useLine;
        boolean si = isolated, sp = pending;
        String spt = pt;
        byte spk = pk;
        int spl = pl;
        base = top;
        isolated = true;
        pending = false;
        push(t, null);
        Toks r = new Toks(t.n + 16);
        expand(r);
        base = sb;
        isolated = si;
        pending = sp;
        pt = spt;
        pk = spk;
        pl = spl;
        useLine = su;
        return r;
    }

    // ------------------------------------------------------------------ #if

    private boolean condition() {
        int at = line;
        Toks t = rest(), d = new Toks(t.n);
        for (int i = 0; i < t.n; i++) {
            if (t.is(i, "defined")) {
                boolean paren = t.is(i + 1, "(");
                int w = paren ? i + 2 : i + 1;
                d.add(w < t.n && macros.containsKey(t.text[w]) ? "1" : "0", Toks.NUM, 0);
                i = paren && t.is(w + 1, ")") ? w + 1 : Math.min(w, t.n);
            } else {
                d.add(t.text[i], t.kind[i], 0);
            }
        }
        asking = true;
        Toks e = isolated(d);
        asking = false;
        try {
            return new Eval(e, 0, e.n, name -> 0.0).value() != 0;
        } catch (RuntimeException ex) {
            warnings.add("line " + at + ": #if " + t.text(0, t.n) + ": " + ex.getMessage());
            return false;
        }
    }

    /** Clears the marks the expansion left in token kinds. */
    static void clean(Toks t) {
        for (int i = 0; i < t.n; i++) {
            t.kind[i] &= ~NO_EXPAND;
        }
    }
}
