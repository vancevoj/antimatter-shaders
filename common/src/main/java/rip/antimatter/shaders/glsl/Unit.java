package rip.antimatter.shaders.glsl;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** One stage's live tokens split into its global statements. */
final class Unit {
    enum Kind { VAR, FUNC, STRUCT, BLOCK, LAYOUT, QUAL }

    /** A global statement. Declarations of several variables are split into one item each. */
    static final class Item {
        Kind kind;
        /** Variable, function, struct or block name. */
        String name;
        int line;
        /** layout(...) entries, null for none; values as text, "" for plain words. */
        Map<String, String> layout;
        /** const, in, out, uniform, buffer, shared, attribute, varying or "". */
        String storage = "";
        /** The other qualifiers in order (flat, centroid, readonly ...). */
        List<String> quals = List.of();
        String type;
        /** Token ranges: array part of the type, array part after the name, initializer without '=', all from == to when absent. */
        int t0, t1, a0, a1, i0, i1;
        /** Functions: from the return type to the last token. Structs and blocks: the braces with what is between. */
        int from, to;
        /** Functions: where the name is. Has a body. */
        int at;
        boolean body;
        /** Functions: number of parameters. */
        int params;
        /** Blocks: the instance name, or null. */
        String instance;

        // what the translation decides
        boolean reached, dropped;
        /** Interface location, or -1. */
        int location = -1;
        String interpolation;

        boolean array() {
            return t1 > t0 || a1 > a0;
        }
    }

    static final Set<String> STORAGE = Set.of("const", "in", "out", "inout", "uniform", "buffer", "shared", "attribute", "varying");
    static final Set<String> QUALIFIERS = Set.of("flat", "smooth", "noperspective", "centroid", "invariant", "precise", "sample", "patch",
            "readonly", "writeonly", "coherent", "volatile", "restrict");

    static final class ParseError extends RuntimeException {
        final int line;

        ParseError(int line, String text) {
            super(text);
            this.line = line;
        }
    }

    final Stage stage;
    final Toks t;
    final List<Item> items = new ArrayList<>();
    final Map<String, List<Item>> byName = new HashMap<>();
    /** Values of whole-number and float constants already worked out. */
    private final Map<String, Double> constants = new HashMap<>();

    Unit(Stage stage, Toks t) {
        this.stage = stage;
        this.t = t;
        int i = 0;
        while (i < t.n) {
            i = statement(i);
        }
        for (Item it : items) {
            index(it);
        }
    }

    private void index(Item it) {
        if (it.name != null) {
            byName.computeIfAbsent(it.name, k -> new ArrayList<>(1)).add(it);
        }
        if (it.kind == Kind.BLOCK) {
            if (it.instance != null) {
                byName.computeIfAbsent(it.instance, k -> new ArrayList<>(1)).add(it);
            } else {
                // members are global names
                for (int i = it.from + 1; i < it.to - 1; i++) {
                    if (t.kind[i] == Toks.IDENT && (t.is(i + 1, ";") || t.is(i + 1, "[") || t.is(i + 1, ","))) {
                        List<Item> l = byName.computeIfAbsent(t.text[i], k -> new ArrayList<>(1));
                        if (!l.contains(it)) {
                            l.add(it);
                        }
                    }
                }
            }
        }
    }

    /** Number of parameters or arguments between the bracket at {@code open} and its end. */
    int arguments(int open) {
        int d = 0, n = 0;
        for (int i = open; i < t.n; i++) {
            if (t.kind[i] != Toks.PUNCT) {
                continue;
            }
            switch (t.text[i]) {
                case "(", "[", "{" -> d++;
                case ")", "]", "}" -> {
                    if (--d == 0) {
                        return i == open + 1 || i == open + 2 && t.is(open + 1, "void") ? 0 : n + 1;
                    }
                }
                case "," -> {
                    if (d == 1) {
                        n++;
                    }
                }
                default -> {
                }
            }
        }
        return n;
    }

    Item first(String name, Kind kind) {
        for (Item it : byName.getOrDefault(name, List.of())) {
            if (it.kind == kind) {
                return it;
            }
        }
        return null;
    }

    private ParseError error(int i, String text) {
        return new ParseError(t.n == 0 ? 0 : t.line[Math.min(i, t.n - 1)], text);
    }

    private int statement(int i) {
        if (t.is(i, ";")) {
            return i + 1;
        }
        if (t.is(i, "precision")) {
            while (i < t.n && !t.is(i, ";")) {
                i++;
            }
            return i + 1;
        }
        Item q = new Item();
        q.line = t.line[i];
        int p = i;
        List<String> quals = new ArrayList<>(2);
        while (p < t.n) {
            String s = t.text[p];
            if (s.equals("layout") && t.is(p + 1, "(")) {
                int e = t.close(p + 1);
                if (q.layout == null) {
                    q.layout = new LinkedHashMap<>();
                }
                layout(q.layout, p + 2, e);
                p = e + 1;
            } else if (STORAGE.contains(s)) {
                // "varying in", "varying out" of old geometry shaders, "const in": the second word wins
                q.storage = s;
                p++;
            } else if (QUALIFIERS.contains(s)) {
                quals.add(s);
                p++;
            } else {
                break;
            }
        }
        q.quals = quals;
        if (p >= t.n) {
            throw error(p, "syntax error: the source ends in the middle of a declaration");
        }
        if (t.is(p, ";")) {
            q.kind = Kind.LAYOUT;
            items.add(q);
            return p + 1;
        }
        if (!t.ident(p)) {
            throw error(p, "syntax error: unexpected '" + t.text[p] + "'");
        }
        if (t.is(p, "struct")) {
            Item s = new Item();
            s.kind = Kind.STRUCT;
            s.line = t.line[p];
            p++;
            if (t.ident(p)) {
                s.name = t.text[p++];
            } else {
                s.name = "am_Struct" + items.size();
            }
            if (!t.is(p, "{")) {
                throw error(p, "syntax error: struct without {");
            }
            int e = t.close(p);
            s.from = p;
            s.to = Math.min(e + 1, t.n);
            items.add(s);
            p = e + 1;
            if (t.is(p, ";")) {
                return p + 1;
            }
            q.type = s.name;
            q.t0 = q.t1 = p;
            return declarators(q, p);
        }
        if (t.is(p + 1, "{")) {
            // an interface block
            q.kind = Kind.BLOCK;
            q.name = t.text[p];
            int e = t.close(p + 1);
            q.from = p + 1;
            q.to = Math.min(e + 1, t.n);
            p = e + 1;
            q.a0 = q.a1 = p;
            if (t.ident(p)) {
                q.instance = t.text[p++];
                q.a0 = p;
                while (p < t.n && !t.is(p, ";")) {
                    p++;
                }
                q.a1 = p;
            }
            items.add(q);
            return p + 1;
        }
        if (!q.quals.isEmpty() && q.storage.isEmpty() && (t.is(p + 1, ";") || t.is(p + 1, ","))) {
            q.kind = Kind.QUAL; // invariant gl_Position;
            q.name = null;
            while (p < t.n && !t.is(p, ";")) {
                p++;
            }
            items.add(q);
            return p + 1;
        }
        q.from = p;
        q.type = t.text[p++];
        q.t0 = p;
        while (t.is(p, "[")) {
            p = t.close(p) + 1;
        }
        q.t1 = p;
        if (t.is(p, ";")) {
            return p + 1; // "float;" declares nothing
        }
        if (!t.ident(p)) {
            throw error(p, "syntax error: unexpected '" + (p < t.n ? t.text[p] : "end of file") + "' after '" + q.type + "'");
        }
        if (t.is(p + 1, "(")) {
            q.kind = Kind.FUNC;
            q.name = t.text[p];
            q.at = p;
            int e = t.close(p + 1) + 1;
            q.params = arguments(p + 1);
            if (t.is(e, "{")) {
                int b = t.close(e);
                if (b >= t.n) {
                    throw error(p, "syntax error: function '" + q.name + "' is never closed");
                }
                q.body = true;
                q.to = b + 1;
            } else if (t.is(e, ";")) {
                q.to = e + 1;
            } else {
                throw error(e, "syntax error: unexpected '" + (e < t.n ? t.text[e] : "end of file") + "' after the head of function '" + q.name + "'");
            }
            items.add(q);
            return q.to;
        }
        return declarators(q, p);
    }

    /** Variables from p on, with the qualifiers and the type of {@code q}. */
    private int declarators(Item q, int p) {
        while (true) {
            if (!t.ident(p)) {
                throw error(p, "syntax error: unexpected '" + (p < t.n ? t.text[p] : "end of file") + "', a name was expected");
            }
            Item v = new Item();
            v.kind = Kind.VAR;
            v.layout = q.layout;
            v.storage = q.storage;
            v.quals = q.quals;
            v.type = q.type;
            v.t0 = q.t0;
            v.t1 = q.t1;
            v.line = t.line[p];
            v.name = t.text[p++];
            v.a0 = p;
            while (t.is(p, "[")) {
                p = t.close(p) + 1;
            }
            v.a1 = p;
            v.i0 = v.i1 = p;
            if (t.is(p, "=")) {
                v.i0 = ++p;
                int d = 0;
                while (p < t.n) {
                    if (t.kind[p] == Toks.PUNCT) {
                        String s = t.text[p];
                        if (d == 0 && (s.equals(",") || s.equals(";"))) {
                            break;
                        }
                        switch (s) {
                            case "(", "[", "{" -> d++;
                            case ")", "]", "}" -> d--;
                            default -> {
                            }
                        }
                    }
                    p++;
                }
                v.i1 = p;
            }
            items.add(v);
            if (t.is(p, ",")) {
                p++;
                continue;
            }
            if (t.is(p, ";")) {
                return p + 1;
            }
            throw error(p, "syntax error: unexpected '" + (p < t.n ? t.text[p] : "end of file") + "' after '" + v.name + "'");
        }
    }

    private void layout(Map<String, String> m, int from, int to) {
        int i = from;
        while (i < to) {
            int e = i, d = 0;
            while (e < to && !(d == 0 && t.is(e, ","))) {
                if (t.is(e, "(")) {
                    d++;
                } else if (t.is(e, ")")) {
                    d--;
                }
                e++;
            }
            if (i < e) {
                m.put(t.text[i], t.is(i + 1, "=") ? t.text(i + 2, e) : "");
                if (t.is(i + 1, "=") && e - i > 3 && !t.text[i + 2].isEmpty()) {
                    try {
                        m.put(t.text[i], String.valueOf((long) eval(i + 2, e)));
                    } catch (RuntimeException ex) {
                        // stays as text: a constant declared later, or the compiler's to judge
                    }
                }
            }
            i = e + 1;
        }
    }

    // ------------------------------------------------------------------ constants

    /** Value of a constant expression that may name the pack's constants. Throws when it is none. */
    double eval(int from, int to) {
        return new Eval(t, from, to, this::constant).value();
    }

    private double constant(String name) {
        Double v = constants.get(name);
        if (v == null) {
            if (name.startsWith("gl_MaxComputeWorkGroupSize.")) {
                return name.endsWith("z") || name.endsWith("b") ? 64 : 1024; // the compiler's own limits
            }
            Item it = null;
            for (Item x : byName.isEmpty() ? items : byName.getOrDefault(name, List.of())) {
                if (x.kind == Kind.VAR && name.equals(x.name)) {
                    it = x;
                }
            }
            if (it == null || !it.storage.equals("const") || it.i1 <= it.i0 || it.array()) {
                throw new IllegalArgumentException(name + " is not a constant");
            }
            constants.put(name, Double.NaN); // a circle ends here
            boolean known = false;
            try {
                v = eval(it.i0, it.i1);
                known = true;
            } finally {
                if (!known) {
                    constants.remove(name);
                }
            }
            if (it.type.equals("int") || it.type.equals("uint")) {
                v = v < 0 ? Math.ceil(v) : Math.floor(v);
            }
            constants.put(name, v);
        }
        if (v.isNaN()) {
            throw new IllegalArgumentException(name + " is made from itself");
        }
        return v;
    }

    /** Array sizes of a variable, outer first; 0 for []. */
    int[] dims(Item it) {
        List<Integer> l = new ArrayList<>(2);
        for (int[] r : new int[][]{{it.a0, it.a1}, {it.t0, it.t1}}) {
            for (int i = r[0]; i < r[1]; ) {
                int e = t.close(i);
                l.add(e == i + 1 ? 0 : (int) eval(i + 1, e));
                i = e + 1;
            }
        }
        return l.stream().mapToInt(Integer::intValue).toArray();
    }

    /** Interface locations one element of this type takes (structs: their members). */
    int locations(String type) {
        Types.Type b = Types.of(type);
        if (b != null) {
            return b.locations();
        }
        Item s = first(type, Kind.STRUCT);
        return s == null ? 1 : members(s.from, s.to);
    }

    /** Interface locations of the members between two braces: how far they reach when they name their own (layout(location = N) of a member). */
    int members(int from, int to) {
        int next = 0, most = 0;
        for (int i = from + 1; i < to - 1; ) {
            while (i < to && (QUALIFIERS.contains(t.text[i]) || STORAGE.contains(t.text[i]) || t.is(i, "layout"))) {
                if (t.is(i, "layout")) {
                    int e = t.close(i + 1);
                    for (int k = i + 2; k < e; k++) {
                        if (t.is(k, "location") && t.is(k + 1, "=")) {
                            int z = k + 2;
                            while (z < e && !t.is(z, ",")) z = t.is(z, "(") ? t.close(z) + 1 : z + 1;
                            next = (int) eval(k + 2, z);
                        }
                    }
                    i = e + 1;
                } else {
                    i++;
                }
            }
            int each = locations(t.text[i++]);
            while (t.is(i, "[")) {
                int e = t.close(i);
                each *= Math.max(1, (int) eval(i + 1, e));
                i = e + 1;
            }
            while (i < to - 1) {
                int k = each;
                i++; // the name
                while (t.is(i, "[")) {
                    int e = t.close(i);
                    k *= Math.max(1, (int) eval(i + 1, e));
                    i = e + 1;
                }
                next += k;
                most = Math.max(most, next);
                if (!t.is(i++, ",")) {
                    break;
                }
            }
        }
        return most;
    }
}
