package rip.antimatter.shaders.glsl;

import rip.antimatter.shaders.glsl.Lexer.Tok;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * A second try for a program the driver refuses although Iris runs it. Functions nobody calls are left out: packs include
 * whole libraries, and some of what they never call would not even compile (Arc's lightning names a variable that does not
 * exist). Numbers get the f they do not have: NVIDIA's compiler cannot decide which clamp(isEyeInWater, 0.0, 1.0) means
 * (OPAL). Works on a translated stage: no macro and no conditional is left.
 */
public final class Mend {
    private record Function(String name, int from, int to, Set<String> names) {
    }

    private Mend() {
    }

    /** {@code text} itself when there is nothing to do. Line numbers stay. */
    public static String text(String text) {
        if (text == null) {
            return null;
        }
        String t = strip(text);
        List<Tok> toks = Lexer.lex(t);
        return floats(toks) ? Lexer.join(toks) : t;
    }

    /** A float written without its f. */
    private static final Pattern FRACTION = Pattern.compile("(?:\\d+\\.\\d*|\\.\\d+)(?:[eE][-+]?\\d+)?|\\d+[eE][-+]?\\d+");

    /** True when a number got its f. */
    static boolean floats(List<Tok> toks) {
        boolean any = false;
        for (Tok k : toks) {
            if (k.kind == Lexer.NUM && !k.pp && FRACTION.matcher(k.text).matches()) {
                k.text += "f";
                any = true;
            }
        }
        return any;
    }

    /** {@code text} itself when every function is called. */
    static String strip(String text) {
        List<Tok> toks = Lexer.lex(text);
        List<Function> all = new ArrayList<>();
        Set<String> reached = new HashSet<>(Set.of("main"));
        int start = -1; // first token of the statement at the outermost level
        List<String> statement = new ArrayList<>(); // its names, which count when it is no function
        for (int i = 0; i < toks.size(); i++) {
            Tok k = toks.get(i);
            if (blank(k)) {
                if (k.pp && k.kind == Lexer.IDENT) {
                    reached.add(k.text); // the translator's own macros
                }
                continue;
            }
            if (start < 0) {
                start = i;
            }
            if (k.is("(") && name(toks, start, i) != null) {
                String n = name(toks, start, i);
                int close = match(toks, i, "(", ")"), next = close < 0 ? -1 : Lexer.next(toks, close);
                if (next >= 0 && (toks.get(next).is("{") || toks.get(next).is(";"))) {
                    int end = toks.get(next).is(";") ? next : match(toks, next, "{", "}");
                    if (end < 0) {
                        return text;
                    }
                    all.add(new Function(n, start, end, names(toks, i, end)));
                    i = end;
                    start = -1;
                    statement.clear();
                    continue;
                }
            }
            if (k.is("{")) { // a block or struct
                int end = match(toks, i, "{", "}");
                if (end < 0) {
                    return text;
                }
                reached.addAll(names(toks, i, end));
                i = end;
                continue;
            }
            if (k.kind == Lexer.IDENT) {
                statement.add(k.text);
            }
            if (k.is(";")) {
                reached.addAll(statement);
                statement.clear();
                start = -1;
            }
        }
        Map<String, Set<String>> calls = new HashMap<>();
        for (Function f : all) {
            calls.computeIfAbsent(f.name, n -> new HashSet<>()).addAll(f.names);
        }
        List<String> todo = new ArrayList<>(reached);
        while (!todo.isEmpty()) {
            for (String n : calls.getOrDefault(todo.remove(todo.size() - 1), Set.of())) {
                if (reached.add(n)) {
                    todo.add(n);
                }
            }
        }
        boolean any = false;
        for (Function f : all) {
            if (reached.contains(f.name)) {
                continue;
            }
            any = true;
            for (int i = f.from; i <= f.to; i++) {
                Tok k = toks.get(i);
                if (!blank(k)) {
                    k.text = "";
                }
            }
        }
        return any ? Lexer.join(toks) : text;
    }

    private static boolean blank(Tok k) {
        return k.pp || k.kind == Lexer.WS || k.kind == Lexer.COMMENT;
    }

    /** The word before the bracket at {@code open} when the statement so far is a type and a name (and qualifiers), else null. */
    private static String name(List<Tok> toks, int start, int open) {
        int n = Lexer.prev(toks, open);
        if (n <= start || toks.get(n).kind != Lexer.IDENT) {
            return null;
        }
        for (int i = start; i < n; i++) {
            Tok k = toks.get(i);
            if (!blank(k) && k.kind != Lexer.IDENT && k.kind != Lexer.NUM && !k.is("[") && !k.is("]")) {
                return null;
            }
        }
        return toks.get(n).text;
    }

    private static int match(List<Tok> toks, int at, String open, String close) {
        int d = 0;
        for (int i = at; i < toks.size(); i++) {
            Tok k = toks.get(i);
            if (blank(k)) {
                continue;
            }
            if (k.is(open)) {
                d++;
            } else if (k.is(close) && --d == 0) {
                return i;
            }
        }
        return -1;
    }

    private static Set<String> names(List<Tok> toks, int from, int to) {
        Set<String> s = new HashSet<>();
        for (int i = from; i <= to; i++) {
            if (toks.get(i).kind == Lexer.IDENT && !toks.get(i).pp) {
                s.add(toks.get(i).text);
            }
        }
        return s;
    }
}
