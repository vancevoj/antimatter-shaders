package rip.antimatter.shaders.pack;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The conditional part of a C preprocessor, as shader packs use it outside the GLSL compiler: which lines are live
 * under a set of macros. Packs put their configuration in comments and properties files behind {@code #if} blocks
 * (render targets, buffer formats, custom textures), so those are read only from live lines. Macro expansion is done
 * only inside {@code #if} expressions; the GLSL itself is expanded by the driver.
 */
public final class Cpp {
    /** Macros by name ("" when defined without a value). Function-like ones: {@link #FUNCTION}, then "(a, b) body". */
    public final Map<String, String> macros;
    public static final String FUNCTION = "\u0000fn";

    public Cpp(Map<String, String> initial) {
        this.macros = new HashMap<>(initial);
    }

    /**
     * Live lines of {@code lines}. Directive lines that steer the preprocessor (define, undef, if, else, endif) are
     * kept when {@code keepDirectives} is true and live; other directives (version, extension, include) always are.
     */
    public List<String> run(List<String> lines, boolean keepDirectives) {
        return run(lines, keepDirectives, null);
    }

    /** Which lines are live (directive lines count as live when their block is). */
    public boolean[] liveMask(List<String> lines) {
        boolean[] mask = new boolean[lines.size()];
        run(lines, true, mask);
        return mask;
    }

    private List<String> run(List<String> lines, boolean keepDirectives, boolean[] mask) {
        List<String> out = new ArrayList<>(lines.size());
        int lineNo = -1;
        // stack of frames: live (this branch emits), taken (some branch of this if was taken), parentLive
        boolean[] live = new boolean[64];
        boolean[] taken = new boolean[64];
        int depth = 0;
        live[0] = true;
        boolean inComment = false;
        for (String raw : lines) {
            lineNo++;
            if (mask != null) {
                mask[lineNo] = live[depth];
            }
            String line = raw;
            boolean directive = !inComment && isDirective(line);
            inComment = commentState(line, inComment);
            if (!directive) {
                if (live[depth]) {
                    out.add(raw);
                }
                continue;
            }
            String d = line.trim().substring(1).trim();
            String word = word(d);
            String rest = d.substring(word.length()).trim();
            switch (word) {
                case "if": case "ifdef": case "ifndef": {
                    boolean parent = live[depth];
                    boolean cond = false;
                    if (parent) {
                        switch (word) {
                            case "ifdef": cond = macros.containsKey(word(stripComments(rest))); break;
                            case "ifndef": cond = !macros.containsKey(word(stripComments(rest))); break;
                            default: cond = eval(rest) != 0; break;
                        }
                    }
                    depth = Math.min(depth + 1, live.length - 1);
                    live[depth] = parent && cond;
                    taken[depth] = cond || !parent;
                    if (keepDirectives && parent) {
                        out.add(raw);
                    }
                    break;
                }
                case "elif": {
                    boolean parent = depth > 0 && live[depth - 1];
                    if (taken[depth] || !parent) {
                        live[depth] = false;
                    } else {
                        boolean cond = eval(rest) != 0;
                        live[depth] = cond;
                        taken[depth] = cond;
                    }
                    if (keepDirectives && parent) {
                        out.add(raw);
                    }
                    break;
                }
                case "else": {
                    boolean parent = depth > 0 && live[depth - 1];
                    live[depth] = parent && !taken[depth];
                    taken[depth] = true;
                    if (keepDirectives && parent) {
                        out.add(raw);
                    }
                    break;
                }
                case "endif": {
                    boolean parent = depth > 0 && live[depth - 1];
                    if (depth > 0) {
                        depth--;
                    }
                    if (keepDirectives && parent) {
                        out.add(raw);
                    }
                    break;
                }
                case "define": {
                    if (live[depth]) {
                        define(rest);
                        if (keepDirectives) {
                            out.add(raw);
                        }
                    }
                    break;
                }
                case "undef": {
                    if (live[depth]) {
                        macros.remove(word(rest));
                        if (keepDirectives) {
                            out.add(raw);
                        }
                    }
                    break;
                }
                default: {
                    if (live[depth]) {
                        out.add(raw);
                    }
                }
            }
        }
        return out;
    }

    private void define(String rest) {
        String name = word(rest);
        if (name.isEmpty()) {
            return;
        }
        String after = rest.substring(name.length());
        if (after.startsWith("(")) {
            macros.put(name, FUNCTION + stripComments(after).trim());
            return;
        }
        macros.put(name, stripComments(after).trim());
    }

    static boolean isDirective(String line) {
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == '#') {
                return true;
            }
            if (c != ' ' && c != '\t') {
                return false;
            }
        }
        return false;
    }

    /** Block comment state after this line (a line comment ends at the line end). */
    static boolean commentState(String line, boolean in) {
        int i = 0;
        int n = line.length();
        while (i < n) {
            if (in) {
                int e = line.indexOf("*/", i);
                if (e < 0) {
                    return true;
                }
                in = false;
                i = e + 2;
            } else {
                int s = line.indexOf("/*", i);
                int l = line.indexOf("//", i);
                if (s < 0 || (l >= 0 && l < s)) {
                    return false;
                }
                in = true;
                i = s + 2;
            }
        }
        return in;
    }

    static String word(String s) {
        int i = 0;
        while (i < s.length() && (Character.isLetterOrDigit(s.charAt(i)) || s.charAt(i) == '_')) {
            i++;
        }
        return s.substring(0, i);
    }

    static String stripComments(String s) {
        StringBuilder sb = new StringBuilder(s.length());
        int i = 0;
        while (i < s.length()) {
            if (s.startsWith("//", i)) {
                break;
            }
            if (s.startsWith("/*", i)) {
                int e = s.indexOf("*/", i + 2);
                if (e < 0) {
                    break;
                }
                sb.append(' ');
                i = e + 2;
                continue;
            }
            sb.append(s.charAt(i++));
        }
        return sb.toString();
    }

    // ------------------------------------------------------------------ #if expressions

    /** Value of an {@code #if} expression under the current macros (C rules: unknown identifiers are 0). */
    public double eval(String expr) {
        try {
            String e = expandDefined(stripComments(expr));
            e = expand(e, 0);
            return new Eval(e, false).parse();
        } catch (RuntimeException ex) {
            return 0;
        }
    }

    /**
     * Value of a boolean option expression ({@code program.X.enabled=(A || B) && !C}): a defined macro without a numeric
     * value counts as 1, an undefined one as 0.
     */
    public boolean evalBool(String expr) {
        try {
            String e = expandDefined(stripComments(expr));
            return new Eval(e, true).parse() != 0;
        } catch (RuntimeException ex) {
            return false;
        }
    }

    private String expandDefined(String e) {
        StringBuilder sb = new StringBuilder();
        int i = 0;
        while (i < e.length()) {
            if (e.startsWith("defined", i) && (i == 0 || !ident(e.charAt(i - 1)))
                    && (i + 7 >= e.length() || !ident(e.charAt(i + 7)))) {
                int j = i + 7;
                while (j < e.length() && Character.isWhitespace(e.charAt(j))) {
                    j++;
                }
                boolean paren = j < e.length() && e.charAt(j) == '(';
                if (paren) {
                    j++;
                    while (j < e.length() && Character.isWhitespace(e.charAt(j))) {
                        j++;
                    }
                }
                int s = j;
                while (j < e.length() && ident(e.charAt(j))) {
                    j++;
                }
                String name = e.substring(s, j);
                if (paren) {
                    while (j < e.length() && e.charAt(j) != ')') {
                        j++;
                    }
                    j++;
                }
                sb.append(macros.containsKey(name) ? " 1 " : " 0 ");
                i = j;
                continue;
            }
            sb.append(e.charAt(i++));
        }
        return sb.toString();
    }

    private String expand(String e, int level) {
        if (level > 32) {
            return e;
        }
        StringBuilder sb = new StringBuilder();
        boolean changed = false;
        int i = 0;
        while (i < e.length()) {
            char c = e.charAt(i);
            if (Character.isLetter(c) || c == '_') {
                int s = i;
                while (i < e.length() && ident(e.charAt(i))) {
                    i++;
                }
                String name = e.substring(s, i);
                String v = macros.get(name);
                if (v != null && v.startsWith(FUNCTION)) {
                    int open = i;
                    while (open < e.length() && Character.isWhitespace(e.charAt(open))) {
                        open++;
                    }
                    int close = open < e.length() && e.charAt(open) == '(' ? closing(e, open) : -1;
                    if (close < 0) {
                        sb.append(name);
                    } else {
                        sb.append(' ').append(call(v.substring(FUNCTION.length()), e.substring(open + 1, close), level)).append(' ');
                        i = close + 1;
                        changed = true;
                    }
                } else if (v != null && !v.isEmpty()) {
                    sb.append(' ').append(v).append(' ');
                    changed = true;
                } else {
                    sb.append(name);
                }
                continue;
            }
            if (Character.isDigit(c) || c == '.') {
                // numbers pass through whole (a suffix like 1.0f is not an identifier)
                int s = i;
                while (i < e.length() && (ident(e.charAt(i)) || e.charAt(i) == '.')) {
                    i++;
                }
                sb.append(e, s, i);
                continue;
            }
            sb.append(c);
            i++;
        }
        return changed ? expand(sb.toString(), level + 1) : sb.toString();
    }

    /** Where the bracket opened at {@code open} closes, or -1. */
    private static int closing(String s, int open) {
        int depth = 0;
        for (int i = open; i < s.length(); i++) {
            if (s.charAt(i) == '(') {
                depth++;
            } else if (s.charAt(i) == ')' && --depth == 0) {
                return i;
            }
        }
        return -1;
    }

    /** The text of one use of a function-like macro {@code (a, b) body}: arguments put in, pieces around ## joined. */
    private String call(String macro, String arguments, int level) {
        int end = macro.indexOf(')');
        if (end < 0) {
            return "0";
        }
        String[] names = macro.substring(1, end).split(",");
        List<String> values = new ArrayList<>();
        int depth = 0;
        int from = 0;
        for (int i = 0; i <= arguments.length(); i++) {
            char c = i < arguments.length() ? arguments.charAt(i) : ',';
            if (c == '(') {
                depth++;
            } else if (c == ')') {
                depth--;
            } else if (c == ',' && (depth == 0 || i == arguments.length())) {
                values.add(arguments.substring(from, i).trim());
                from = i + 1;
            }
        }
        String body = macro.substring(end + 1).trim();
        StringBuilder sb = new StringBuilder();
        int i = 0;
        while (i < body.length()) {
            if (body.startsWith("##", i)) {
                while (sb.length() != 0 && Character.isWhitespace(sb.charAt(sb.length() - 1))) {
                    sb.setLength(sb.length() - 1);
                }
                i += 2;
                while (i < body.length() && Character.isWhitespace(body.charAt(i))) {
                    i++;
                }
                continue;
            }
            if (!ident(body.charAt(i))) {
                sb.append(body.charAt(i++));
                continue;
            }
            int s = i;
            while (i < body.length() && ident(body.charAt(i))) {
                i++;
            }
            String word = body.substring(s, i);
            int at = -1;
            for (int k = 0; k < names.length && k < values.size(); k++) {
                if (names[k].trim().equals(word)) {
                    at = k;
                }
            }
            if (at < 0) {
                sb.append(word);
                continue;
            }
            // an argument next to ## goes in as it is written, any other with its macros already replaced
            boolean joined = body.substring(i).trim().startsWith("##") || body.substring(0, s).trim().endsWith("##");
            sb.append(joined ? values.get(at) : expand(values.get(at), level + 1).trim());
        }
        return sb.toString();
    }

    static boolean ident(char c) {
        return Character.isLetterOrDigit(c) || c == '_';
    }

    /** Precedence climbing over doubles: ?:, ||, &&, |, ^, &, == !=, < > <= >=, << >>, + -, * / %, unary. */
    private final class Eval {
        private final String s;
        private final boolean bools;
        private int p;

        Eval(String s, boolean bools) {
            this.s = s;
            this.bools = bools;
        }

        double parse() {
            double v = ternary();
            skip();
            if (p < s.length()) {
                throw new IllegalArgumentException("trailing " + s.substring(p));
            }
            return v;
        }

        private void skip() {
            while (p < s.length() && Character.isWhitespace(s.charAt(p))) {
                p++;
            }
        }

        private boolean eat(String op) {
            skip();
            if (s.startsWith(op, p)) {
                // do not split "<=" into "<" and "=", or "&&" into "&"
                if (op.length() == 1 && p + 1 < s.length()) {
                    char n = s.charAt(p + 1);
                    char c = op.charAt(0);
                    if ((c == '<' || c == '>' || c == '=' || c == '!') && n == '=') {
                        return false;
                    }
                    if ((c == '&' && n == '&') || (c == '|' && n == '|') || (c == '<' && n == '<') || (c == '>' && n == '>')) {
                        return false;
                    }
                }
                p += op.length();
                return true;
            }
            return false;
        }

        private double ternary() {
            double c = or();
            if (eat("?")) {
                double a = ternary();
                if (!eat(":")) {
                    throw new IllegalArgumentException("missing :");
                }
                double b = ternary();
                return c != 0 ? a : b;
            }
            return c;
        }

        private double or() {
            double v = and();
            while (eat("||")) {
                double r = and();
                v = (v != 0 || r != 0) ? 1 : 0;
            }
            return v;
        }

        private double and() {
            double v = bitOr();
            while (eat("&&")) {
                double r = bitOr();
                v = (v != 0 && r != 0) ? 1 : 0;
            }
            return v;
        }

        private double bitOr() {
            double v = bitXor();
            while (eat("|")) {
                v = (long) v | (long) bitXor();
            }
            return v;
        }

        private double bitXor() {
            double v = bitAnd();
            while (eat("^")) {
                v = (long) v ^ (long) bitAnd();
            }
            return v;
        }

        private double bitAnd() {
            double v = eq();
            while (eat("&")) {
                v = (long) v & (long) eq();
            }
            return v;
        }

        private double eq() {
            double v = rel();
            while (true) {
                if (eat("==")) {
                    v = v == rel() ? 1 : 0;
                } else if (eat("!=")) {
                    v = v != rel() ? 1 : 0;
                } else {
                    return v;
                }
            }
        }

        private double rel() {
            double v = shift();
            while (true) {
                if (eat("<=")) {
                    v = v <= shift() ? 1 : 0;
                } else if (eat(">=")) {
                    v = v >= shift() ? 1 : 0;
                } else if (eat("<")) {
                    v = v < shift() ? 1 : 0;
                } else if (eat(">")) {
                    v = v > shift() ? 1 : 0;
                } else {
                    return v;
                }
            }
        }

        private double shift() {
            double v = add();
            while (true) {
                if (eat("<<")) {
                    v = (long) v << (long) add();
                } else if (eat(">>")) {
                    v = (long) v >> (long) add();
                } else {
                    return v;
                }
            }
        }

        private double add() {
            double v = mul();
            while (true) {
                if (eat("+")) {
                    v += mul();
                } else if (eat("-")) {
                    v -= mul();
                } else {
                    return v;
                }
            }
        }

        private double mul() {
            double v = unary();
            while (true) {
                if (eat("*")) {
                    v *= unary();
                } else if (eat("/")) {
                    double r = unary();
                    v = r == 0 ? 0 : (isInt(v) && isInt(r) ? (double) ((long) v / (long) r) : v / r);
                } else if (eat("%")) {
                    double r = unary();
                    v = r == 0 ? 0 : v % r;
                } else {
                    return v;
                }
            }
        }

        private boolean isInt(double d) {
            return d == Math.rint(d);
        }

        private double unary() {
            if (eat("!")) {
                return unary() == 0 ? 1 : 0;
            }
            if (eat("-")) {
                return -unary();
            }
            if (eat("+")) {
                return unary();
            }
            if (eat("~")) {
                return ~(long) unary();
            }
            return primary();
        }

        private double primary() {
            skip();
            if (eat("(")) {
                double v = ternary();
                eat(")");
                return v;
            }
            int st = p;
            if (p < s.length() && (Character.isDigit(s.charAt(p)) || s.charAt(p) == '.')) {
                while (p < s.length() && (ident(s.charAt(p)) || s.charAt(p) == '.'
                        || ((s.charAt(p) == '-' || s.charAt(p) == '+') && (s.charAt(p - 1) == 'e' || s.charAt(p - 1) == 'E')
                        && !s.substring(st, p).startsWith("0x")))) {
                    p++;
                }
                return number(s.substring(st, p));
            }
            if (p < s.length() && (Character.isLetter(s.charAt(p)) || s.charAt(p) == '_')) {
                while (p < s.length() && ident(s.charAt(p))) {
                    p++;
                }
                String name = s.substring(st, p);
                if (bools) {
                    String v = macros.get(name);
                    if (v == null) {
                        return name.equals("true") ? 1 : 0; // program.NAME.enabled=true
                    }
                    if (v.isEmpty() || v.startsWith(FUNCTION)) {
                        return 1;
                    }
                    try {
                        return number(v.trim());
                    } catch (RuntimeException e) {
                        return 1;
                    }
                }
                return 0; // an identifier left after expansion: 0, as in C
            }
            throw new IllegalArgumentException("unexpected at " + p + " in " + s);
        }
    }

    /** A C or GLSL number literal: 12, 0x1F, 3u, 1.5, 1.5f, 2e-3, .5. */
    public static double number(String t) {
        String x = t.trim();
        if (x.startsWith("0x") || x.startsWith("0X")) {
            String h = x.substring(2).replaceAll("[uUlL]+$", "");
            return Long.parseLong(h, 16);
        }
        x = x.replaceAll("[uUlL]+$", "");
        if (x.endsWith("f") || x.endsWith("F")) {
            x = x.substring(0, x.length() - 1);
        }
        if (x.endsWith("lf") || x.endsWith("LF")) {
            x = x.substring(0, x.length() - 2);
        }
        return Double.parseDouble(x);
    }
}
