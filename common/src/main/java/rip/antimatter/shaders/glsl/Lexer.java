package rip.antimatter.shaders.glsl;

import java.util.ArrayList;
import java.util.List;

/** A GLSL tokenizer that keeps every character (whitespace and comments are tokens), so text can be rebuilt exactly. */
public final class Lexer {
    public static final int WS = 0;
    public static final int COMMENT = 1;
    public static final int IDENT = 2;
    public static final int NUM = 3;
    public static final int PUNCT = 4;

    public static final class Tok {
        public final int kind;
        public String text;
        /** Part of a preprocessor directive line. */
        public final boolean pp;

        Tok(int kind, String text, boolean pp) {
            this.kind = kind;
            this.text = text;
            this.pp = pp;
        }

        public boolean is(String s) {
            return text.equals(s);
        }

        @Override
        public String toString() {
            return text;
        }
    }

    private Lexer() {
    }

    public static List<Tok> lex(String s) {
        List<Tok> out = new ArrayList<>();
        int i = 0;
        int n = s.length();
        boolean lineStart = true;
        boolean pp = false;
        while (i < n) {
            char c = s.charAt(i);
            if (c == '\n') {
                // a backslash before the newline continues a directive
                boolean cont = pp && i > 0 && s.charAt(i - 1) == '\\';
                out.add(new Tok(WS, "\n", pp));
                i++;
                lineStart = true;
                if (!cont) {
                    pp = false;
                }
                continue;
            }
            if (c == ' ' || c == '\t' || c == '\r' || c == '\f') {
                int st = i;
                while (i < n && (s.charAt(i) == ' ' || s.charAt(i) == '\t' || s.charAt(i) == '\r' || s.charAt(i) == '\f')) {
                    i++;
                }
                out.add(new Tok(WS, s.substring(st, i), pp));
                continue;
            }
            if (c == '/' && i + 1 < n && s.charAt(i + 1) == '/') {
                int st = i;
                while (i < n && s.charAt(i) != '\n') {
                    i++;
                }
                out.add(new Tok(COMMENT, s.substring(st, i), pp));
                continue;
            }
            if (c == '/' && i + 1 < n && s.charAt(i + 1) == '*') {
                int e = s.indexOf("*/", i + 2);
                int end = e < 0 ? n : e + 2;
                out.add(new Tok(COMMENT, s.substring(i, end), pp));
                i = end;
                continue;
            }
            if (c == '#' && lineStart) {
                pp = true;
            }
            lineStart = false;
            if (Character.isLetter(c) || c == '_') {
                int st = i;
                while (i < n && (Character.isLetterOrDigit(s.charAt(i)) || s.charAt(i) == '_')) {
                    i++;
                }
                out.add(new Tok(IDENT, s.substring(st, i), pp));
                continue;
            }
            if (Character.isDigit(c) || (c == '.' && i + 1 < n && Character.isDigit(s.charAt(i + 1)))) {
                int st = i;
                while (i < n) {
                    char d = s.charAt(i);
                    if (Character.isLetterOrDigit(d) || d == '.' || ((d == '+' || d == '-') && (s.charAt(i - 1) == 'e' || s.charAt(i - 1) == 'E')
                            && !s.substring(st, i).startsWith("0x"))) {
                        i++;
                    } else {
                        break;
                    }
                }
                out.add(new Tok(NUM, s.substring(st, i), pp));
                continue;
            }
            out.add(new Tok(PUNCT, String.valueOf(c), pp));
            i++;
        }
        return out;
    }

    public static String join(List<Tok> toks) {
        StringBuilder sb = new StringBuilder();
        for (Tok t : toks) {
            sb.append(t.text);
        }
        return sb.toString();
    }

    /** Index of the next token after {@code i} that is not whitespace or a comment, or -1. */
    public static int next(List<Tok> t, int i) {
        for (int k = i + 1; k < t.size(); k++) {
            int kind = t.get(k).kind;
            if (kind != WS && kind != COMMENT) {
                return k;
            }
        }
        return -1;
    }

    /** Index of the previous token before {@code i} that is not whitespace or a comment, or -1. */
    public static int prev(List<Tok> t, int i) {
        for (int k = i - 1; k >= 0; k--) {
            int kind = t.get(k).kind;
            if (kind != WS && kind != COMMENT) {
                return k;
            }
        }
        return -1;
    }
}
