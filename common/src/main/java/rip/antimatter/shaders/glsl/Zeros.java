package rip.antimatter.shaders.glsl;

import rip.antimatter.shaders.glsl.Lexer.Tok;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Variables nobody has given a value begin with 0. GLSL leaves open what is in them. With NVIDIA's driver it is nothing, so packs add
 * to them without noticing, hand them to a function that only sets them on some ways, or add up right in what the next stage gets.
 * Other drivers leave there whatever was in the register: Bliss had a black sky and black shadows on AMD's cards with Mesa. Works on a translated stage: no macro and no conditional
 * is left. Every line stays where it is.
 */
public final class Zeros {
    /** The driver of this computer needs it (set once, before the first program). */
    public static volatile boolean needed;
    /** A table with more places than this stays as it is: filling it costs time in every pixel, and whoever makes one fills it. */
    private static final int LONGEST = 16;
    private static final Pattern PLAIN = Pattern.compile("float|int|uint|bool|[iub]?vec[234]|mat[234](?:x[234])?");
    private static final Set<String> PRECISION = Set.of("highp", "mediump", "lowp", "precise");
    /** Before a declaration at the outermost level: it belongs to a stage, a block or is no variable. */
    private static final Set<String> NOT_OURS = Set.of("in", "out", "inout", "uniform", "varying", "attribute", "const", "shared", "buffer", "layout", "flat",
            "smooth", "noperspective", "centroid", "sample", "patch", "invariant", "coherent", "volatile", "restrict", "readonly", "writeonly", "precision",
            "struct", "return", "subroutine");

    private final List<Tok> all;
    /** Those that mean something: no white space, no comments, no directives. */
    private final List<Tok> t = new ArrayList<>();
    /** A structure's zero, null for one that has none. */
    private final Map<String, String> structures = new HashMap<>();
    /** The start of the program: what it hands to the next stage begins with 0 too, null where that is not wanted. */
    private final StringBuilder outputs;
    private boolean any;

    private Zeros(String text, boolean outputs) {
        this.outputs = outputs ? new StringBuilder() : null;
        all = Lexer.lex(text);
        for (Tok k : all) if (!k.pp && k.kind != Lexer.WS && k.kind != Lexer.COMMENT) t.add(k);
    }

    /** {@code text} itself when there is nothing to do. {@code outputs}: also what the stage writes; not for one that writes it again and again. */
    public static String text(String text, boolean outputs) {
        if (text == null) return null;
        Zeros z = new Zeros(text, outputs);
        z.outermost();
        return z.any ? Lexer.join(z.all) : text;
    }

    private String at(int i) {
        return i >= 0 && i < t.size() ? t.get(i).text : "";
    }

    private boolean name(int i) {
        return i >= 0 && i < t.size() && t.get(i).kind == Lexer.IDENT;
    }

    /** The bracket that closes the one at {@code i}. */
    private int close(int i) {
        String open = at(i), shut = open.equals("(") ? ")" : open.equals("[") ? "]" : "}";
        int d = 0;
        for (int k = i; k < t.size(); k++) {
            if (at(k).equals(open)) d++;
            else if (at(k).equals(shut) && --d == 0) return k;
        }
        return t.size();
    }

    private void outermost() {
        for (int i = 0; i < t.size(); ) {
            int end = i; // of this statement: its ; or its {
            while (end < t.size() && !at(end).equals(";") && !at(end).equals("{")) end = at(end).equals("(") || at(end).equals("[") ? close(end) + 1 : end + 1;
            if (at(end).equals("{")) {
                int shut = close(end);
                if (at(i).equals("struct") && name(i + 1)) structure(at(i + 1), end + 1, shut);
                else if (at(end - 1).equals(")")) function(i, end, shut);
                i = shut + 1;
                if (!at(end - 1).equals(")")) while (i < t.size() && !at(i - 1).equals(";")) i++; // the names behind a structure or a block
            } else {
                declaration(i, true);
                i = end + 1;
            }
        }
    }

    private void structure(String name, int from, int to) {
        StringBuilder s = new StringBuilder(name).append('(');
        boolean first = true;
        for (int i = from; i < to; i++) {
            while (PRECISION.contains(at(i))) i++;
            String type = at(i++);
            String shared = "";
            if (at(i).equals("[")) {
                int c = close(i);
                shared = words(i, c + 1);
                i = c + 1;
            }
            for (; i < to; i++) { // names with a comma between them
                i++;
                String own = shared;
                if (at(i).equals("[")) {
                    int c = close(i);
                    own = words(i, c + 1);
                    i = c + 1;
                }
                String z = zero(type, own);
                if (z == null) {
                    structures.put(name, null);
                    return;
                }
                s.append(first ? "" : ", ").append(z);
                first = false;
                if (at(i).equals(";")) break;
            }
        }
        structures.put(name, first ? null : s.append(')').toString());
    }

    private String words(int from, int to) {
        StringBuilder s = new StringBuilder();
        for (int i = from; i < to; i++) s.append(at(i));
        return s.toString();
    }

    /** What a variable of this type begins with, null when it is left alone. {@code table}: "" or "[4]". */
    private String zero(String type, String table) {
        String one = type.equals("bool") ? "false" : PLAIN.matcher(type).matches() ? type + (type.startsWith("bvec") ? "(false)" : "(0)") : structures.get(type);
        if (one == null || table.isEmpty()) return one;
        int n;
        try {
            n = Integer.parseInt(table.substring(1, table.length() - 1));
        } catch (NumberFormatException e) {
            return null; // counted elsewhere, or a table of tables
        }
        if (n < 1 || n > LONGEST) return null;
        return type + table + "(" + String.join(", ", java.util.Collections.nCopies(n, one)) + ")";
    }

    private boolean type(int i) {
        return name(i) && (PLAIN.matcher(at(i)).matches() || structures.containsKey(at(i)));
    }

    /** From the type on, if a declaration begins here. */
    private void declaration(int i, boolean outside) {
        while (PRECISION.contains(at(i))) i++;
        if (outside && NOT_OURS.contains(at(i))) output(i);
        if (outside && NOT_OURS.contains(at(i)) || !type(i)) return;
        String type = at(i++), shared = "";
        if (at(i).equals("[")) {
            int c = close(i);
            shared = words(i, c + 1);
            i = c + 1;
        }
        while (name(i)) {
            int last = i++;
            String own = shared;
            if (at(i).equals("[")) {
                last = close(i);
                own = words(i, last + 1) + shared;
                i = last + 1;
            }
            if (at(i).equals("(")) return; // a function's first line
            if (at(i).equals(",") || at(i).equals(";")) {
                String z = zero(type, own);
                if (z != null) {
                    t.get(last).text += " = " + z;
                    any = true;
                }
            } else {
                while (i < t.size() && !at(i).equals(",") && !at(i).equals(";")) i = at(i).equals("(") || at(i).equals("[") || at(i).equals("{") ? close(i) + 1 : i + 1;
            }
            if (!at(i).equals(",")) return;
            i++;
        }
    }

    /** A variable of the stage, from its first word on. */
    private void output(int i) {
        boolean out = false;
        for (; NOT_OURS.contains(at(i)) || PRECISION.contains(at(i)); i++) {
            if (at(i).equals("layout")) i = close(i + 1);
            else if (at(i).equals("out")) out = true;
            else if (!at(i).equals("flat") && !at(i).equals("smooth") && !at(i).equals("noperspective") && !at(i).equals("centroid") && !PRECISION.contains(at(i))) return;
        }
        if (!out || outputs == null || !type(i)) return;
        String type = at(i++), shared = "";
        if (at(i).equals("[")) {
            int c = close(i);
            shared = words(i, c + 1);
            i = c + 1;
        }
        for (; name(i); i++) {
            String name = at(i++), own = shared;
            if (at(i).equals("[")) {
                int c = close(i);
                own = words(i, c + 1) + shared;
                i = c + 1;
            }
            String z = zero(type, own);
            if (z != null) outputs.append(' ').append(name).append(" = ").append(z).append(';');
            if (!at(i).equals(",")) return;
        }
    }

    private void function(int from, int open, int shut) {
        int p = from;
        while (p < open && !at(p).equals("(")) p++;
        StringBuilder start = new StringBuilder();
        if (outputs != null && at(p - 1).equals("main")) start.append(outputs);
        for (int i = p + 1; i < open - 1; i++) {
            boolean out = false;
            while (at(i).equals("out") || PRECISION.contains(at(i))) out |= at(i++).equals("out");
            if (out) {
                String type = at(i++), table = "";
                if (at(i).equals("[")) {
                    int c = close(i);
                    table = words(i, c + 1);
                    i = c + 1;
                }
                String name = at(i++);
                if (at(i).equals("[")) {
                    int c = close(i);
                    table = words(i, c + 1);
                    i = c + 1;
                }
                String z = zero(type, table);
                if (z != null) start.append(' ').append(name).append(" = ").append(z).append(';');
            }
            while (i < open - 1 && !at(i).equals(",")) i = at(i).equals("(") || at(i).equals("[") ? close(i) + 1 : i + 1;
        }
        for (int i = open + 1; i < shut; i++) {
            if (at(i).equals("struct") && name(i + 1) && at(i + 2).equals("{")) { // declared inside the function: what it holds are no variables
                int end = close(i + 2);
                structure(at(i + 1), i + 3, end);
                i = end;
                continue;
            }
            String before = at(i - 1);
            if (before.equals("{") || before.equals("}") || before.equals(";") || before.equals(":") || before.equals("(") && at(i - 2).equals("for")) declaration(i, false);
        }
        if (start.length() > 0) {
            t.get(open).text += start;
            any = true;
        }
    }
}
