package rip.antimatter.shaders.glsl;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.IntUnaryOperator;

/** The little we need to read and change in finished SPIR-V words. */
final class Spirv {
    private static final int NAME_POINTER = 32, TYPE_STRUCT = 30, VARIABLE = 59, FUNCTION = 54, DECORATE = 71, MEMBER_DECORATE = 72, CAPABILITY = 17;
    private static final int BINDING = 33, SET = 34, OFFSET = 35;

    private Spirv() {
    }

    interface Visitor {
        void op(int code, int at, int length);
    }

    static void walk(int[] w, Visitor v) {
        for (int i = 5; i < w.length; ) {
            int len = w[i] >>> 16;
            if (len == 0) {
                throw new IllegalArgumentException("broken SPIR-V");
            }
            v.op(w[i] & 0xffff, i, len);
            i += len;
        }
    }

    /** Capability numbers the module declares. */
    static Set<Integer> capabilities(int[] w) {
        Set<Integer> s = new java.util.TreeSet<>();
        walk(w, (op, i, len) -> {
            if (op == CAPABILITY) {
                s.add(w[i + 1]);
            }
        });
        return s;
    }

    /** Bindings of descriptor set 0 that some instruction really touches, and all others the module declares. */
    record Bindings(Set<Integer> used, Set<Integer> declared) {
    }

    static Bindings bindings(int[] w) {
        Map<Integer, Integer> binding = new HashMap<>(), set = new HashMap<>();
        // what each function touches and calls: only the ones main leads to count
        Map<Integer, Set<Integer>> touches = new HashMap<>(), calls = new HashMap<>();
        int[] entry = {0};
        List<Set<Integer>> in = new java.util.ArrayList<>(List.of(Set.of(), Set.of()));
        walk(w, (op, i, len) -> {
            switch (op) {
                case DECORATE -> {
                    if (w[i + 2] == BINDING) {
                        binding.put(w[i + 1], w[i + 3]);
                    } else if (w[i + 2] == SET) {
                        set.put(w[i + 1], w[i + 3]);
                    }
                }
                case 15 -> entry[0] = w[i + 2]; // entry point
                case FUNCTION -> {
                    in.set(0, touches.computeIfAbsent(w[i + 2], k -> new HashSet<>()));
                    in.set(1, calls.computeIfAbsent(w[i + 2], k -> new HashSet<>()));
                }
                default -> {
                    Set<Integer> used = in.get(0);
                    if (touches.isEmpty()) {
                        return;
                    }
                    switch (op) {
                        case 61, 65, 66, 60, 68 -> used.add(w[i + 3]); // load, access chains, texel pointer, array length
                        case 62, 63, 64 -> { // store, copy
                            used.add(w[i + 1]);
                            used.add(w[i + 2]);
                        }
                        case 57 -> { // call
                            in.get(1).add(w[i + 3]);
                            for (int k = 4; k < len; k++) {
                                used.add(w[i + k]);
                            }
                        }
                        default -> {
                        }
                    }
                }
            }
        });
        Set<Integer> u = new HashSet<>(), d = new HashSet<>(), used = new HashSet<>(), seen = new HashSet<>();
        java.util.ArrayDeque<Integer> todo = new java.util.ArrayDeque<>(List.of(entry[0]));
        for (Integer f; (f = todo.poll()) != null; ) {
            if (seen.add(f)) {
                used.addAll(touches.getOrDefault(f, Set.of()));
                todo.addAll(calls.getOrDefault(f, Set.of()));
            }
        }
        binding.forEach((id, b) -> {
            if (set.getOrDefault(id, 0) == 0) {
                (used.contains(id) ? u : d).add(b);
            }
        });
        d.removeAll(u);
        return new Bindings(u, d);
    }

    /** New offsets for the members of the block at set 0, binding 0. */
    static void offsets(int[] w, IntUnaryOperator place) {
        Map<Integer, Integer> binding = new HashMap<>(), set = new HashMap<>(), pointer = new HashMap<>(), type = new HashMap<>();
        walk(w, (op, i, len) -> {
            switch (op) {
                case DECORATE -> {
                    if (w[i + 2] == BINDING) {
                        binding.put(w[i + 1], w[i + 3]);
                    } else if (w[i + 2] == SET) {
                        set.put(w[i + 1], w[i + 3]);
                    }
                }
                case NAME_POINTER -> pointer.put(w[i + 1], w[i + 3]);
                case VARIABLE -> type.put(w[i + 2], w[i + 1]);
                default -> {
                }
            }
        });
        for (Map.Entry<Integer, Integer> e : binding.entrySet()) {
            if (e.getValue() == 0 && set.getOrDefault(e.getKey(), 0) == 0 && type.containsKey(e.getKey())) {
                int struct = pointer.get(type.get(e.getKey()));
                walk(w, (op, i, len) -> {
                    if (op == MEMBER_DECORATE && w[i + 1] == struct && w[i + 3] == OFFSET) {
                        w[i + 4] = place.applyAsInt(w[i + 4]);
                    }
                });
            }
        }
    }

    /**
     * Variables nobody has given a value begin with 0. GLSL leaves open what is in them, and with OpenGL it is nothing on
     * nearly every card, so packs add to them without noticing (an out parameter that is only ever added to). With Vulkan
     * it is whatever was there, another thing on every card. The driver drops the zero where it is written over anyway.
     */
    static int[] zeroed(int[] w) {
        boolean[] inside = {false};
        walk(w, (op, i, len) -> {
            inside[0] |= op == FUNCTION;
            if (op == 1 && len == 3 && !inside[0]) w[i] = 3 << 16 | 46; // what the optimizer has made of such a variable: OpUndef becomes OpConstantNull
        });
        Map<Integer, Integer> points = new HashMap<>(); // a pointer's type: what it points to
        Set<Integer> arrays = new HashSet<>(), plain = new HashSet<>(), seen = new HashSet<>(), whole = new HashSet<>();
        int[] at = {0, 0}; // the first function, how many variables
        walk(w, (op, i, len) -> {
            switch (op) {
                case NAME_POINTER -> points.put(w[i + 1], w[i + 3]);
                case 28 -> arrays.add(w[i + 1]);
                case FUNCTION -> {
                    if (at[0] == 0) at[0] = i;
                }
                case VARIABLE -> {
                    if (len == 4 && (w[i + 3] == 6 || w[i + 3] == 7)) {
                        at[1]++;
                        if (w[i + 3] == 7) plain.add(w[i + 2]);
                    }
                }
                default -> {
                    if (at[0] == 0) return;
                    // a table that is filled as a whole before anything else happens to it needs no zeros
                    for (int k = 1; k < len; k++) {
                        if (plain.contains(w[i + k]) && seen.add(w[i + k]) && op == 62 && k == 1) whole.add(w[i + 1]);
                    }
                }
            }
        });
        if (at[1] == 0) return w;
        Map<Integer, Integer> zeros = new HashMap<>();
        int[] out = new int[w.length + at[1] * 4], n = {5, w[3]};
        System.arraycopy(w, 0, out, 0, 5);
        Set<Integer> wanted = new java.util.LinkedHashSet<>();
        walk(w, (op, i, len) -> {
            if (op == VARIABLE && len == 4 && w[i + 3] == 7 && !(whole.contains(w[i + 2]) && arrays.contains(points.get(w[i + 1])))) wanted.add(points.get(w[i + 1]));
        });
        walk(w, (op, i, len) -> {
            boolean own = op == VARIABLE && len == 4 && w[i + 3] == 6;
            if (i == at[0]) {
                for (int type : wanted) zero(out, n, zeros, type);
            }
            if (own) zero(out, n, zeros, points.get(w[i + 1]));
            if (own || op == VARIABLE && len == 4 && w[i + 3] == 7 && !(whole.contains(w[i + 2]) && arrays.contains(points.get(w[i + 1])))) {
                out[n[0]++] = 5 << 16 | VARIABLE;
                System.arraycopy(w, i + 1, out, n[0], 3);
                n[0] += 3;
                out[n[0]++] = zeros.get(points.get(w[i + 1]));
            } else {
                System.arraycopy(w, i, out, n[0], len);
                n[0] += len;
            }
        });
        out[3] = n[1];
        return java.util.Arrays.copyOf(out, n[0]);
    }

    private static void zero(int[] out, int[] n, Map<Integer, Integer> zeros, int type) {
        if (zeros.containsKey(type)) return;
        zeros.put(type, n[1]);
        out[n[0]++] = 3 << 16 | 46; // OpConstantNull
        out[n[0]++] = type;
        out[n[0]++] = n[1]++;
    }

    /** A fragment stage that does nothing but colour its pixel or discard it: no depth of its own, nothing written to images or memory. */
    static boolean pure(int[] w) {
        boolean[] no = {false};
        Set<Integer> memory = new HashSet<>(); // pointer types to storage buffers
        walk(w, (op, i, len) -> {
            switch (op) {
                case DECORATE -> no[0] |= w[i + 2] == 11 && w[i + 3] == 22; // FragDepth
                case NAME_POINTER -> {
                    if (w[i + 2] == 12) memory.add(w[i + 1]);
                }
                case VARIABLE -> no[0] |= memory.contains(w[i + 1]) && w[i + 3] == 12 && writes(w, w[i + 2]);
                case 99, 228, 229, 230, 231, 232, 233, 234, 235, 236, 237, 238, 239, 240, 241, 242 -> no[0] = true; // image writes, atomics
                default -> {
                }
            }
        });
        return !no[0];
    }

    /** Something is stored through a pointer into this buffer. */
    private static boolean writes(int[] w, int buffer) {
        Set<Integer> into = new HashSet<>(Set.of(buffer));
        boolean[] yes = {false};
        walk(w, (op, i, len) -> {
            if ((op == 65 || op == 66 || op == 83) && into.contains(w[i + 3])) into.add(w[i + 2]);
            if (op == 62 && into.contains(w[i + 1])) yes[0] = true;
        });
        return yes[0];
    }

    /** The module asks the card to compute with infinity and "not a number" as they are (32 bits), not as if there were none. */
    static int[] exact(int[] w) {
        int[] out = new int[w.length + 6], n = {7}, main = {-1};
        System.arraycopy(w, 0, out, 0, 5);
        out[5] = 2 << 16 | CAPABILITY;
        out[6] = 4466; // SignedZeroInfNanPreserve
        walk(w, (op, i, len) -> {
            System.arraycopy(w, i, out, n[0], len);
            n[0] += len;
            if (op == 15 && main[0] < 0) {
                main[0] = w[i + 2];
                out[n[0]++] = 4 << 16 | 16; // execution mode
                out[n[0]++] = main[0];
                out[n[0]++] = 4461; // SignedZeroInfNanPreserve
                out[n[0]++] = 32;
            }
        });
        return out;
    }
}
