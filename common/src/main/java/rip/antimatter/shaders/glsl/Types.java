package rip.antimatter.shaders.glsl;

import java.util.HashMap;
import java.util.Map;

/** GLSL's plain types: components, std140 places, interface locations. */
final class Types {
    /** {@code base}: f, i, u, b or d. A matrix has more than one column. */
    record Type(String name, char base, int cols, int rows) {
        int components() {
            return cols * rows;
        }

        /** std140 alignment and size of one, not in an array. */
        int align() {
            int unit = base == 'd' ? 8 : 4;
            return cols > 1 ? Math.max(16, unit * (rows == 3 ? 4 : rows)) : unit * (rows == 3 ? 4 : rows);
        }

        int size() {
            return cols > 1 ? cols * align() : (base == 'd' ? 8 : 4) * rows;
        }

        /** Interface locations. */
        int locations() {
            return cols * (base == 'd' && rows > 2 ? 2 : 1);
        }
    }

    private static final Map<String, Type> ALL = new HashMap<>();

    static {
        String[][] scalars = {{"float", "f", "vec"}, {"int", "i", "ivec"}, {"uint", "u", "uvec"}, {"bool", "b", "bvec"}, {"double", "d", "dvec"}};
        for (String[] s : scalars) {
            char b = s[1].charAt(0);
            put(s[0], b, 1, 1);
            for (int r = 2; r <= 4; r++) {
                put(s[2] + r, b, 1, r);
            }
        }
        for (String p : new String[]{"", "d"}) {
            char b = p.isEmpty() ? 'f' : 'd';
            for (int c = 2; c <= 4; c++) {
                put(p + "mat" + c, b, c, c);
                for (int r = 2; r <= 4; r++) {
                    put(p + "mat" + c + "x" + r, b, c, r);
                }
            }
        }
    }

    private static void put(String n, char b, int c, int r) {
        ALL.put(n, new Type(n, b, c, r));
    }

    private Types() {
    }

    /** Null: a struct, a sampler or nothing GLSL knows. */
    static Type of(String name) {
        return ALL.get(name);
    }

    static boolean sampler(String type) {
        return type.startsWith("sampler") || type.startsWith("isampler") || type.startsWith("usampler");
    }

    static boolean image(String type) {
        return type.startsWith("image") || type.startsWith("iimage") || type.startsWith("uimage");
    }

    /** Samplers, images and Vulkan's separate textures: cannot live in a block. */
    static boolean opaque(String type) {
        return sampler(type) || image(type) || type.startsWith("texture") || type.startsWith("utexture") || type.startsWith("itexture")
                || type.startsWith("atomic_") || type.startsWith("subpass");
    }

    /** An expression of type {@code from} as {@code to}: missing components are 0. */
    static String convert(String expr, Type from, Type to) {
        if (from == to) {
            return expr;
        }
        if (to.cols > 1 || from.cols > 1 || to.rows <= from.rows) {
            return to.name + "(" + expr + ")";
        }
        StringBuilder sb = new StringBuilder(to.name).append('(').append(expr);
        for (int i = from.rows; i < to.rows; i++) {
            sb.append(", 0");
        }
        return sb.append(')').toString();
    }

    /** Zero of a type (plain types only). */
    static String zero(Type t) {
        return t.base == 'b' ? t.name + "(false)" : t.name + "(0)";
    }
}
