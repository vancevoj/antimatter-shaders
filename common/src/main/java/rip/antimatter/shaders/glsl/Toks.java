package rip.antimatter.shaders.glsl;

import java.util.Arrays;

/** A run of GLSL tokens (no white space, no comments): text, kind and line in the pack's expanded source, side by side. */
final class Toks {
    static final byte IDENT = 1, NUM = 2, PUNCT = 3;

    String[] text;
    byte[] kind;
    int[] line;
    int n;

    Toks(int capacity) {
        text = new String[capacity];
        kind = new byte[capacity];
        line = new int[capacity];
    }

    void add(String t, byte k, int l) {
        if (n == text.length) {
            int c = Math.max(16, n * 2);
            text = Arrays.copyOf(text, c);
            kind = Arrays.copyOf(kind, c);
            line = Arrays.copyOf(line, c);
        }
        text[n] = t;
        kind[n] = k;
        line[n++] = l;
    }

    boolean is(int i, String s) {
        return i >= 0 && i < n && text[i].equals(s);
    }

    boolean ident(int i) {
        return i >= 0 && i < n && kind[i] == IDENT;
    }

    /** The bracket that closes the one at {@code open}, or n when none does. */
    int close(int open) {
        String o = text[open], c = o.equals("(") ? ")" : o.equals("[") ? "]" : "}";
        int d = 0;
        for (int i = open; i < n; i++) {
            if (kind[i] == PUNCT) {
                if (text[i].equals(o)) {
                    d++;
                } else if (text[i].equals(c) && --d == 0) {
                    return i;
                }
            }
        }
        return n;
    }

    /** The tokens from (inclusive) to (exclusive) as text on one line. */
    String text(int from, int to) {
        StringBuilder sb = new StringBuilder();
        for (int i = from; i < to; i++) {
            if (i > from && gap(this, i - 1, i)) {
                sb.append(' ');
            }
            sb.append(text[i]);
        }
        return sb.toString();
    }

    /** White space is needed between two neighbours (or makes the text nicer). */
    static boolean gap(Toks t, int a, int b) {
        return gap(t.text[a], t.kind[a], t.text[b], t.kind[b]);
    }

    static boolean gap(String a, byte ka, String b, byte kb) {
        if (ka == PUNCT) {
            char c = a.charAt(0);
            if (c == '(' || c == '[' || c == '.') {
                return false;
            }
        }
        if (kb == PUNCT) {
            char c = b.charAt(0);
            if (c == ')' || c == ']' || c == ';' || c == ',' || c == '[') {
                return false;
            }
            if (c == '.') {
                return ka == NUM;
            }
            if (c == '(') {
                return ka != IDENT;
            }
        }
        return true;
    }
}
