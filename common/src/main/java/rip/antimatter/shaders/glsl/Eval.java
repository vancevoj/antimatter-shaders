package rip.antimatter.shaders.glsl;

import java.util.function.ToDoubleFunction;

/**
 * Value of a constant expression in tokens: {@code #if} lines, array sizes. Whole numbers divide as whole numbers;
 * {@code int()}, {@code uint()}, {@code float()} and a few functions are known. Throws on anything else.
 */
final class Eval {
    private final Toks t;
    private final int end;
    private final ToDoubleFunction<String> names;
    private int p;
    /** The last value was a float (3.0 / 2 is 1.5, 3 / 2 is 1). */
    private boolean real;

    /** {@code names}: value of an identifier (may throw). */
    Eval(Toks t, int from, int to, ToDoubleFunction<String> names) {
        this.t = t;
        this.p = from;
        this.end = to;
        this.names = names;
    }

    double value() {
        double v = ternary();
        if (p < end) {
            throw new IllegalArgumentException("unexpected " + t.text[p]);
        }
        return v;
    }

    private boolean eat(String s) {
        if (p < end && t.text[p].equals(s)) {
            p++;
            return true;
        }
        return false;
    }

    private double ternary() {
        double c = binary(0);
        if (eat("?")) {
            double a = ternary();
            boolean ra = real;
            if (!eat(":")) {
                throw new IllegalArgumentException("missing :");
            }
            double b = ternary();
            if (c != 0) {
                real = ra;
                return a;
            }
            return b;
        }
        return c;
    }

    private static int level(String op) {
        return switch (op) {
            case "||" -> 1;
            case "^^" -> 2;
            case "&&" -> 3;
            case "|" -> 4;
            case "^" -> 5;
            case "&" -> 6;
            case "==", "!=" -> 7;
            case "<", ">", "<=", ">=" -> 8;
            case "<<", ">>" -> 9;
            case "+", "-" -> 10;
            case "*", "/", "%" -> 11;
            default -> 0;
        };
    }

    private double binary(int min) {
        double a = unary();
        while (p < end) {
            String op = t.text[p];
            int l = level(op);
            if (l == 0 || l <= min) {
                return a;
            }
            p++;
            boolean ra = real;
            double b = binary(l);
            boolean r = ra || real;
            real = false;
            switch (op) {
                case "||" -> a = a != 0 || b != 0 ? 1 : 0;
                case "&&" -> a = a != 0 && b != 0 ? 1 : 0;
                case "^^" -> a = a != 0 ^ b != 0 ? 1 : 0;
                case "|" -> a = (long) a | (long) b;
                case "^" -> a = (long) a ^ (long) b;
                case "&" -> a = (long) a & (long) b;
                case "==" -> a = a == b ? 1 : 0;
                case "!=" -> a = a != b ? 1 : 0;
                case "<" -> a = a < b ? 1 : 0;
                case ">" -> a = a > b ? 1 : 0;
                case "<=" -> a = a <= b ? 1 : 0;
                case ">=" -> a = a >= b ? 1 : 0;
                case "<<" -> a = (long) a << (long) b;
                case ">>" -> a = (long) a >> (long) b;
                default -> {
                    real = r;
                    a = switch (op) {
                        case "+" -> a + b;
                        case "-" -> a - b;
                        case "*" -> a * b;
                        case "%" -> b == 0 ? 0 : a % b;
                        default -> b == 0 ? 0 : r ? a / b : (double) ((long) a / (long) b);
                    };
                }
            }
        }
        return a;
    }

    private double unary() {
        if (p >= end) {
            throw new IllegalArgumentException("the expression ends early");
        }
        String s = t.text[p++];
        switch (s) {
            case "!" -> {
                double v = unary();
                real = false;
                return v == 0 ? 1 : 0;
            }
            case "-" -> {
                return -unary();
            }
            case "+" -> {
                return unary();
            }
            case "~" -> {
                return ~(long) unary();
            }
            case "(" -> {
                double v = ternary();
                if (!eat(")")) {
                    throw new IllegalArgumentException("missing )");
                }
                return v;
            }
            default -> {
            }
        }
        if ((t.kind[p - 1] & 3) == Toks.NUM) {
            real = !s.startsWith("0x") && !s.startsWith("0X") && (s.indexOf('.') >= 0 || s.indexOf('e') >= 0 || s.indexOf('E') >= 0 || s.endsWith("f") || s.endsWith("F"));
            return number(s);
        }
        if ((t.kind[p - 1] & 3) != Toks.IDENT) {
            throw new IllegalArgumentException("unexpected " + s);
        }
        if (p < end && t.text[p].equals("(")) {
            p++;
            double a = ternary(), b = 0, c = 0;
            if (eat(",")) {
                b = ternary();
            }
            if (eat(",")) {
                c = ternary();
            }
            if (!eat(")")) {
                throw new IllegalArgumentException("missing )");
            }
            real = !s.equals("int") && !s.equals("uint") && (real || s.equals("float") || s.equals("sqrt"));
            return switch (s) {
                case "int", "uint" -> a < 0 ? Math.ceil(a) : Math.floor(a);
                case "float" -> a;
                case "bool" -> a != 0 ? 1 : 0;
                case "min" -> Math.min(a, b);
                case "max" -> Math.max(a, b);
                case "clamp" -> Math.min(Math.max(a, b), c);
                case "abs" -> Math.abs(a);
                case "floor" -> Math.floor(a);
                case "ceil" -> Math.ceil(a);
                case "round" -> Math.rint(a);
                case "sqrt" -> Math.sqrt(a);
                case "pow" -> Math.pow(a, b);
                case "exp2" -> Math.pow(2, a);
                case "log2" -> Math.log(a) / Math.log(2);
                case "mod" -> a - b * Math.floor(a / b);
                default -> throw new IllegalArgumentException("unknown function " + s);
            };
        }
        real = false;
        if (s.equals("true")) {
            return 1;
        }
        if (s.equals("false")) {
            return 0;
        }
        if (p + 1 < end && t.text[p].equals(".")) {
            s += "." + t.text[p + 1];
            p += 2;
        }
        return names.applyAsDouble(s);
    }

    /** A number as GLSL writes it: 12, 017, 0x1F, 3u, 1.5, 1.5f, 2e-3, .5, 1.0lf. */
    static double number(String s) {
        int e = s.length();
        if (s.startsWith("0x") || s.startsWith("0X")) {
            while (e > 2 && (s.charAt(e - 1) == 'u' || s.charAt(e - 1) == 'U' || s.charAt(e - 1) == 'l' || s.charAt(e - 1) == 'L')) {
                e--;
            }
            return Long.parseLong(s.substring(2, e), 16);
        }
        while (e > 1 && "uUlLfF".indexOf(s.charAt(e - 1)) >= 0) {
            e--;
        }
        String x = s.substring(0, e);
        if (x.length() > 1 && x.charAt(0) == '0' && x.chars().allMatch(c -> c >= '0' && c <= '7')) {
            return Long.parseLong(x, 8);
        }
        return Double.parseDouble(x);
    }
}
