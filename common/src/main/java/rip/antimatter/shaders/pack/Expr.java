package rip.antimatter.shaders.pack;

import java.util.ArrayList;
import java.util.List;

/**
 * Custom uniform and variable expressions from shaders.properties ({@code uniform.float.x = ...}). Values are float
 * vectors (1 to 4 components, 16 for a matrix); booleans are 0 and 1. Operators, constants and functions follow the
 * published shaders.properties documentation. Unknown identifiers read as 0.
 */
public final class Expr {
    /** Supplies the value of a parameter (built-in uniform, earlier variable, constant), or null when unknown. */
    public interface Ctx {
        float[] lookup(String name);

        /** Seconds since the last evaluation round (for smooth()). */
        float frameTime();
    }

    @FunctionalInterface
    public interface Node {
        float[] eval(Ctx c);
    }

    private final String src;
    private final List<Tok> toks = new ArrayList<>();
    private int p;

    private static final class Tok {
        final char kind;
        final String text;

        Tok(char kind, String text) {
            this.kind = kind;
            this.text = text;
        }
        // kinds: n number, i identifier, o operator, d member dot, ( ) ,
    }

    private Expr(String src) {
        this.src = src;
    }

    /** Parses an expression; throws IllegalArgumentException on bad syntax. */
    public static Node parse(String s) {
        Expr e = new Expr(s);
        e.lex();
        Node n = e.or();
        if (e.p < e.toks.size()) {
            throw new IllegalArgumentException("unexpected '" + e.toks.get(e.p).text + "' in " + s);
        }
        return n;
    }

    private void lex() {
        int i = 0;
        String s = src;
        while (i < s.length()) {
            char c = s.charAt(i);
            if (Character.isWhitespace(c)) {
                i++;
                continue;
            }
            Tok prev = toks.isEmpty() ? null : toks.get(toks.size() - 1);
            boolean member = prev != null && (prev.kind == 'i' || prev.kind == ')');
            if (c == '.' && member) {
                toks.add(new Tok('d', "."));
                i++;
                // a member is a name (x, r) or an index (0)
                int st = i;
                while (i < s.length() && Cpp.ident(s.charAt(i))) {
                    i++;
                }
                toks.add(new Tok('i', s.substring(st, i)));
                continue;
            }
            if (Character.isDigit(c) || (c == '.' && i + 1 < s.length() && Character.isDigit(s.charAt(i + 1)))) {
                int st = i;
                while (i < s.length() && (Character.isDigit(s.charAt(i)) || s.charAt(i) == '.'
                        || s.charAt(i) == 'e' || s.charAt(i) == 'E' || s.charAt(i) == 'f' || s.charAt(i) == 'F'
                        || ((s.charAt(i) == '-' || s.charAt(i) == '+') && (s.charAt(i - 1) == 'e' || s.charAt(i - 1) == 'E')))) {
                    i++;
                }
                toks.add(new Tok('n', s.substring(st, i)));
                continue;
            }
            if (Character.isLetter(c) || c == '_') {
                int st = i;
                while (i < s.length() && Cpp.ident(s.charAt(i))) {
                    i++;
                }
                toks.add(new Tok('i', s.substring(st, i)));
                continue;
            }
            if (c == '(' || c == ')' || c == ',') {
                toks.add(new Tok(c, String.valueOf(c)));
                i++;
                continue;
            }
            String two = i + 1 < s.length() ? s.substring(i, i + 2) : "";
            if (two.equals("&&") || two.equals("||") || two.equals("==") || two.equals("!=") || two.equals("<=") || two.equals(">=")) {
                toks.add(new Tok('o', two));
                i += 2;
                continue;
            }
            if ("+-*/%!<>".indexOf(c) >= 0) {
                toks.add(new Tok('o', String.valueOf(c)));
                i++;
                continue;
            }
            throw new IllegalArgumentException("bad character '" + c + "' in " + s);
        }
    }

    private boolean op(String o) {
        if (p < toks.size() && toks.get(p).kind == 'o' && toks.get(p).text.equals(o)) {
            p++;
            return true;
        }
        return false;
    }

    private boolean kind(char k) {
        if (p < toks.size() && toks.get(p).kind == k) {
            p++;
            return true;
        }
        return false;
    }

    private Node or() {
        Node l = and();
        while (op("||")) {
            Node a = l;
            Node b = and();
            Out o = new Out();
            l = c -> o.s(truth(a.eval(c)) || truth(b.eval(c)) ? 1 : 0);
        }
        return l;
    }

    private Node and() {
        Node l = eq();
        while (op("&&")) {
            Node a = l;
            Node b = eq();
            Out o = new Out();
            l = c -> o.s(truth(a.eval(c)) && truth(b.eval(c)) ? 1 : 0);
        }
        return l;
    }

    private Node eq() {
        Node l = rel();
        while (true) {
            if (op("==")) {
                Node a = l, b = rel();
                Out o = new Out();
                l = c -> o.s(a.eval(c)[0] == b.eval(c)[0] ? 1 : 0);
            } else if (op("!=")) {
                Node a = l, b = rel();
                Out o = new Out();
                l = c -> o.s(a.eval(c)[0] != b.eval(c)[0] ? 1 : 0);
            } else {
                return l;
            }
        }
    }

    private Node rel() {
        Node l = add();
        while (true) {
            if (op("<=")) {
                Node a = l, b = add();
                Out o = new Out();
                l = c -> o.s(a.eval(c)[0] <= b.eval(c)[0] ? 1 : 0);
            } else if (op(">=")) {
                Node a = l, b = add();
                Out o = new Out();
                l = c -> o.s(a.eval(c)[0] >= b.eval(c)[0] ? 1 : 0);
            } else if (op("<")) {
                Node a = l, b = add();
                Out o = new Out();
                l = c -> o.s(a.eval(c)[0] < b.eval(c)[0] ? 1 : 0);
            } else if (op(">")) {
                Node a = l, b = add();
                Out o = new Out();
                l = c -> o.s(a.eval(c)[0] > b.eval(c)[0] ? 1 : 0);
            } else {
                return l;
            }
        }
    }

    private Node add() {
        Node l = mul();
        while (true) {
            if (op("+")) {
                Node a = l, b = mul();
                Out o = new Out();
                l = c -> zip(o, a.eval(c), b.eval(c), '+');
            } else if (op("-")) {
                Node a = l, b = mul();
                Out o = new Out();
                l = c -> zip(o, a.eval(c), b.eval(c), '-');
            } else {
                return l;
            }
        }
    }

    private Node mul() {
        Node l = unary();
        while (true) {
            if (op("*")) {
                Node a = l, b = unary();
                Out o = new Out();
                l = c -> zip(o, a.eval(c), b.eval(c), '*');
            } else if (op("/")) {
                Node a = l, b = unary();
                Out o = new Out();
                l = c -> zip(o, a.eval(c), b.eval(c), '/');
            } else if (op("%")) {
                Node a = l, b = unary();
                Out o = new Out();
                l = c -> zip(o, a.eval(c), b.eval(c), '%');
            } else {
                return l;
            }
        }
    }

    private Node unary() {
        if (op("!")) {
            Node a = unary();
            Out o = new Out();
            return c -> o.s(truth(a.eval(c)) ? 0 : 1);
        }
        if (op("-")) {
            Node a = unary();
            Out o = new Out();
            return c -> {
                float[] x = a.eval(c);
                float[] v = o.of(x.length);
                for (int i = 0; i < v.length; i++) {
                    v[i] = -x[i];
                }
                return v;
            };
        }
        if (op("+")) {
            return unary();
        }
        return postfix();
    }

    private Node postfix() {
        Node n = primary();
        while (kind('d')) {
            String m = toks.get(p++).text;
            Node base = n;
            int idx = component(m);
            if (idx >= 0) {
                // Vector component, or a matrix element. The documentations say matrix.row.column, but all packs that use it
                // (24 of 99) write GLSL's order, matrix.column.row: gbufferModelViewInverse.3.0 is the x of the camera's offset,
                // the sun's x in the world is M.0.0 * x + M.1.0 * y + M.2.0 * z. They are right where they were made, so that is what it does.
                if (p < toks.size() && toks.get(p).kind == 'd' && p + 1 < toks.size() && component(toks.get(p + 1).text) >= 0) {
                    p++;
                    int row = component(toks.get(p++).text); // a number or a letter: M.1.0 or M.1.x (RenderPearl)
                    int col = idx;
                    Out o = new Out();
                    n = c -> {
                        float[] v = base.eval(c);
                        int k = col * 4 + row; // column-major 4x4
                        return o.s(k < v.length ? v[k] : 0);
                    };
                } else {
                    Out o = new Out();
                    n = c -> {
                        float[] v = base.eval(c);
                        return o.s(idx < v.length ? v[idx] : 0);
                    };
                }
            }
        }
        return n;
    }

    private static int component(String m) {
        switch (m) {
            case "x": case "r": case "s": case "0": return 0;
            case "y": case "g": case "t": case "1": return 1;
            case "z": case "b": case "p": case "2": return 2;
            case "w": case "a": case "q": case "3": return 3;
            default: return -1;
        }
    }

    private Node primary() {
        if (p >= toks.size()) {
            throw new IllegalArgumentException("unexpected end of " + src);
        }
        Tok t = toks.get(p);
        if (kind('(')) {
            Node n = or();
            if (!kind(')')) {
                throw new IllegalArgumentException("missing ) in " + src);
            }
            return n;
        }
        if (t.kind == 'n') {
            p++;
            return new Const(new float[]{(float) Cpp.number(t.text)});
        }
        if (t.kind == 'i') {
            p++;
            String name = t.text;
            if (p < toks.size() && toks.get(p).kind == '(') {
                p++;
                List<Node> args = new ArrayList<>();
                if (!kind(')')) {
                    do {
                        args.add(or());
                    } while (kind(','));
                    if (!kind(')')) {
                        throw new IllegalArgumentException("missing ) after " + name + " in " + src);
                    }
                }
                return call(name, args);
            }
            switch (name) {
                case "pi": return new Const(new float[]{(float) Math.PI});
                case "true": return new Const(new float[]{1});
                case "false": return new Const(new float[]{0});
                default: return c -> {
                    float[] v = c.lookup(name);
                    return v != null ? v : ZERO;
                };
            }
        }
        throw new IllegalArgumentException("unexpected '" + t.text + "' in " + src);
    }

    private static final float[] ZERO = {0};

    private Node call(String f, List<Node> a) {
        int n = a.size();
        switch (f) {
            case "sin": return map(a, Math::sin);
            case "cos": return map(a, Math::cos);
            case "asin": return map(a, Math::asin);
            case "acos": return map(a, Math::acos);
            case "tan": return map(a, Math::tan);
            case "atan": case "atan2": {
                if (n == 1) return map(a, Math::atan);
                Out o = new Out();
                return c -> o.s((float) Math.atan2(a.get(0).eval(c)[0], a.get(1).eval(c)[0]));
            }
            case "torad": case "radians": return map(a, Math::toRadians);
            case "todeg": case "degrees": return map(a, Math::toDegrees);
            case "abs": return map(a, Math::abs);
            case "floor": return map(a, Math::floor);
            case "ceil": return map(a, Math::ceil);
            case "exp": return map(a, Math::exp);
            case "exp2": return map(a, x -> Math.pow(2, x));
            case "exp10": return map(a, x -> Math.pow(10, x));
            case "log2": return map(a, x -> Math.log(x) / Math.log(2));
            case "log10": return map(a, Math::log10);
            case "log": {
                if (n == 1) return map(a, Math::log);
                Out o = new Out();
                return c -> o.s((float) (Math.log(a.get(1).eval(c)[0]) / Math.log(a.get(0).eval(c)[0]))); // log(base, value)
            }
            case "sqrt": return map(a, Math::sqrt);
            case "round": return map(a, x -> (double) Math.round(x));
            case "signum": case "sign": return map(a, Math::signum);
            case "frac": return map(a, x -> x - Math.floor(x));
            case "pow": {
                Out o = new Out();
                return c -> zip(o, a.get(0).eval(c), a.get(1).eval(c), '^');
            }
            case "fmod": {
                Out o = new Out();
                return c -> {
                    float x = a.get(0).eval(c)[0];
                    float y = a.get(1).eval(c)[0];
                    return o.s(y == 0 ? 0 : (float) (x - Math.floor(x / y) * y));
                };
            }
            case "min": case "max": {
                Out o = new Out();
                return c -> {
                float[] r = o.copy(a.get(0).eval(c));
                for (int i = 1; i < n; i++) {
                    float[] v = a.get(i).eval(c);
                    for (int k = 0; k < r.length; k++) {
                        float x = v[Math.min(k, v.length - 1)];
                        r[k] = f.equals("min") ? Math.min(r[k], x) : Math.max(r[k], x);
                    }
                }
                return r;
                };
            }
            case "clamp": {
                Out o = new Out();
                return c -> {
                float[] r = o.copy(a.get(0).eval(c));
                float lo = a.get(1).eval(c)[0];
                float hi = a.get(2).eval(c)[0];
                for (int k = 0; k < r.length; k++) {
                    r[k] = Math.max(lo, Math.min(hi, r[k]));
                }
                return r;
                };
            }
            case "edge": { // edge(k, x): 0 below k, 1 from there on
                Out o = new Out();
                return c -> {
                    float k = a.get(0).eval(c)[0];
                    return o.s(a.get(1).eval(c)[0] < k ? 0 : 1);
                };
            }
            case "lerp": case "mix": { // lerp(k, x, y) as OptiFine has it, mix(x, y, k) as GLSL and Iris have it
                int at = f.equals("mix") ? 0 : 1;
                Out o = new Out();
                return c -> {
                float k = a.get(at == 0 ? 2 : 0).eval(c)[0];
                float[] x = a.get(at).eval(c);
                float[] y = a.get(at + 1).eval(c);
                float[] r = o.of(Math.max(x.length, y.length));
                for (int i = 0; i < r.length; i++) {
                    float xi = x[Math.min(i, x.length - 1)];
                    float yi = y[Math.min(i, y.length - 1)];
                    r[i] = xi + (yi - xi) * k;
                }
                return r;
                };
            }
            case "random": {
                Out o = new Out();
                return c -> {
                    if (n < 2) return o.s((float) Math.random());
                    float lo = a.get(0).eval(c)[0];
                    return o.s(lo + (float) Math.random() * (a.get(1).eval(c)[0] - lo));
                };
            }
            case "randomInt": {
                Out o = new Out();
                java.util.Random random = new java.util.Random();
                return c -> {
                    if (n < 2) return o.s(random.nextInt());
                    int lo = (int) a.get(0).eval(c)[0];
                    return o.s(lo + random.nextInt(Math.max(1, (int) a.get(1).eval(c)[0] - lo)));
                };
            }
            case "if": case "ifb": return c -> {
                int i = 0;
                for (; i + 1 < n; i += 2) {
                    if (truth(a.get(i).eval(c))) {
                        return a.get(i + 1).eval(c);
                    }
                }
                return i < n ? a.get(i).eval(c) : ZERO;
            };
            case "between": {
                Out o = new Out();
                return c -> {
                    float x = a.get(0).eval(c)[0];
                    return o.s(x >= a.get(1).eval(c)[0] && x <= a.get(2).eval(c)[0] ? 1 : 0);
                };
            }
            case "equals": {
                Out o = new Out();
                return c -> o.s(Math.abs(a.get(0).eval(c)[0] - a.get(1).eval(c)[0]) <= a.get(2).eval(c)[0] ? 1 : 0);
            }
            case "in": {
                Out o = new Out();
                return c -> {
                    float x = a.get(0).eval(c)[0];
                    for (int i = 1; i < n; i++) {
                        if (a.get(i).eval(c)[0] == x) {
                            return o.s(1);
                        }
                    }
                    return o.s(0);
                };
            }
            case "vec2": case "vec3": case "vec4": {
                int size = f.charAt(3) - '0';
                Out o = new Out();
                return c -> {
                    float[] r = o.of(size);
                    java.util.Arrays.fill(r, 0f);
                    int k = 0;
                    for (Node arg : a) {
                        for (float v : arg.eval(c)) {
                            if (k < size) {
                                r[k++] = v;
                            }
                        }
                    }
                    if (n == 1) {
                        java.util.Arrays.fill(r, r[0]);
                    }
                    return r;
                };
            }
            case "smooth": return smooth(a);
            case "print": return n >= 3 ? a.get(2) : c -> ZERO;
            default: throw new IllegalArgumentException("unknown function " + f + " in " + src);
        }
    }

    /** smooth([id], value, [fadeIn, [fadeOut]]): eases toward the value, about 99% of the way after the fade time. */
    private Node smooth(List<Node> a) {
        int n = a.size();
        // The id is a plain number in front; packs often leave it out: smooth(if(hurt, 1, 0), 0.5, 3.0)
        int vi = n > 1 && a.get(0) instanceof Const ? 1 : 0;
        Node value = a.get(vi);
        Node in = vi + 1 < n ? a.get(vi + 1) : null;
        Node out = vi + 2 < n ? a.get(vi + 2) : in;
        float[][] state = {null};
        return c -> {
            float[] target = value.eval(c);
            float[] cur = state[0];
            if (cur == null || cur.length != target.length) {
                state[0] = target.clone();
                return state[0];
            }
            float dt = c.frameTime();
            for (int i = 0; i < cur.length; i++) {
                Node fadeNode = target[i] > cur[i] ? in : out;
                float fade = fadeNode == null ? 1f : fadeNode.eval(c)[0];
                float k = fade <= 0 ? 1f : (float) (1.0 - Math.exp(-dt * 4.6 / fade));
                cur[i] += (target[i] - cur[i]) * k;
            }
            return cur;
        };
    }

    /** A literal number (smooth() tells an id from a value by it). */
    private static final class Const implements Node {
        final float[] v;

        Const(float[] v) {
            this.v = v;
        }

        public float[] v() { return v; }
        @Override
        public float[] eval(Ctx c) {
            return v;
        }
    }

    private static Node map(List<Node> a, java.util.function.DoubleUnaryOperator f) {
        Node x = a.get(0);
        Out o = new Out();
        return c -> {
            float[] in = x.eval(c);
            float[] v = o.of(in.length);
            for (int i = 0; i < v.length; i++) {
                v[i] = (float) f.applyAsDouble(in[i]);
            }
            return v;
        };
    }

    /**
     * A node's own result array, written again at every evaluation (custom uniforms are evaluated every frame: no
     * allocation there). A result is valid until its node is evaluated again; values kept across frames are copied.
     */
    static final class Out {
        private float[] v;

        float[] of(int n) {
            float[] r = v;
            if (r == null || r.length != n) {
                r = new float[n];
                v = r;
            }
            return r;
        }

        float[] s(float x) {
            float[] r = of(1);
            r[0] = x;
            return r;
        }

        float[] copy(float[] src) {
            float[] r = of(src.length);
            System.arraycopy(src, 0, r, 0, src.length);
            return r;
        }
    }

    static boolean truth(float[] v) {
        return v[0] != 0;
    }

    static float[] zip(Out o, float[] a, float[] b, char op) {
        int n = Math.max(a.length, b.length);
        float[] r = o.of(n);
        for (int i = 0; i < n; i++) {
            float x = a[a.length == 1 ? 0 : Math.min(i, a.length - 1)];
            float y = b[b.length == 1 ? 0 : Math.min(i, b.length - 1)];
            switch (op) {
                case '+': r[i] = x + y; break;
                case '-': r[i] = x - y; break;
                case '*': r[i] = x * y; break;
                case '/': r[i] = y == 0 ? 0 : x / y; break;
                case '%': r[i] = y == 0 ? 0 : x % y; break;
                default: r[i] = (float) Math.pow(x, y); break;
            }
        }
        return r;
    }
}
