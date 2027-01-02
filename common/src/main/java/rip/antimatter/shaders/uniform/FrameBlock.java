package rip.antimatter.shaders.uniform;

import rip.antimatter.shaders.Log;
import rip.antimatter.shaders.glsl.UniformLayout;
import rip.antimatter.shaders.pack.Cpp;
import rip.antimatter.shaders.pack.ShaderPack;
import org.lwjgl.system.MemoryUtil;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The pack's uniforms in one std140 block. Places are given while programs are translated and never move; the values are
 * written once a frame. A value goes into its place in the type the program declared: a pack that declares isEyeInWater
 * as float gets a float.
 */
public final class FrameBlock implements UniformLayout {
    /** GLSL type: components in a column, columns, float (or integers). */
    private record Type(int rows, int columns, boolean real) {
        /** std140's alignment and size of one of them. */
        int align() {
            return columns > 1 || rows > 2 ? 16 : rows * 4;
        }

        int size() {
            return columns > 1 ? columns * 16 : rows * 4;
        }
    }

    /** {@code text}: the initializer as it stands in the program, on one line. */
    private record Member(int offset, Type type, int array, Uniforms.Source source, double[] init, String text) {
    }

    private static final Type UNKNOWN = new Type(4, 1, true);
    private static final Pattern NUMBERS = Pattern.compile("(?<![\\w.])[-+]?(?:\\d+\\.?\\d*|\\.\\d+)(?:[eE][-+]?\\d+)?|\\btrue\\b");
    private final ShaderPack pack;
    private final FrameState state;
    private final Uniforms uniforms;
    private final Map<String, Member> places = new HashMap<>();
    /** In the order of their offsets; replaced, never changed, so a frame can be written while programs are still translated. */
    private volatile Member[] members = {};
    private int size;
    private final List<String> unknown = new ArrayList<>();
    /** Names programs asked for, and names the pack's own uniforms are made of. */
    private final java.util.Set<String> asked = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private final Map<String, Boolean> inExpressions = new java.util.concurrent.ConcurrentHashMap<>();

    public FrameBlock(ShaderPack pack, FrameState state) {
        this(pack, state, null);
    }

    /**
     * @param file where the places of the last time are kept. Threads ask in another order every time, so without it every
     *             program would read its values from other places in every session, and what the graphics driver has kept of the
     *             finished programs would fit nothing any more.
     */
    public FrameBlock(ShaderPack pack, FrameState state, Path file) {
        this.pack = pack;
        this.state = state;
        this.file = file;
        uniforms = new Uniforms(pack, state);
        if (file != null) remember();
        remembered = true;
    }

    private static final String HEAD = "antimatter shaders places 1";
    /** More than this is not kept: a pack that was changed again and again leaves places nobody asks for. */
    private static final int MOST = 24 << 10;
    private final Path file;
    /** Something is not in the file yet. */
    private boolean fresh;
    /** The file is read: from here on it is programs that ask. */
    private boolean remembered;
    /** Initializers of places from the file, until a program of this session asks for them. */
    private final java.util.Set<String> old = new java.util.HashSet<>();

    /** A line each: name, type, elements, initializer. Whatever does not look like that is where reading ends. */
    private void remember() {
        try {
            if (!Files.isRegularFile(file) || Files.size(file) > 1 << 20) return;
            List<String> lines = Files.readAllLines(file);
            if (lines.isEmpty() || !lines.get(0).equals(HEAD)) return;
            for (String l : lines.subList(1, lines.size())) {
                String[] w = l.split("\t", 4);
                if (w.length != 4 || !w[0].matches("[A-Za-z_]\\w{0,127}") || !w[1].matches("[a-z]+[234]?(?:x[234])?") || !w[2].matches("\\d{1,4}") || size > MOST) break;
                place(w[0], w[1], Integer.parseInt(w[2]), w[3].isEmpty() ? null : w[3]);
                old.add(w[0] + ' ' + w[1] + ' ' + w[2]);
            }
        } catch (IOException | RuntimeException e) {
            Log.warn("The places of this pack's values are given anew: " + e);
        }
        fresh = false;
    }

    /** Writes the places down for the next session when there are new ones. Any thread. */
    public synchronized void keep() {
        if (file == null || !fresh || size > MOST) return;
        fresh = false;
        StringBuilder s = new StringBuilder(HEAD).append('\n');
        places.entrySet().stream().sorted(java.util.Comparator.comparingInt(e -> e.getValue().offset)).forEach(e -> s.append(e.getKey().replace(' ', '\t')).append('\t').append(e.getValue().text).append('\n'));
        try {
            Files.createDirectories(file.getParent());
            Path t = Files.createTempFile(file.getParent(), "new", null);
            Files.writeString(t, s);
            Files.move(t, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException | RuntimeException e) {
            Log.warn("The places of this pack's values were not kept: " + e);
        }
    }

    @Override
    public synchronized int offset(String name, String type, int array, String init) {
        String key = name + ' ' + type + ' ' + array;
        if (old.remove(key)) {
            Member m = places.get(key);
            asked.add(name);
            if (m.source == null) {
                unknown.add(type + " " + name + (array > 0 ? "[" + array + "]" : ""));
                String now = text(init);
                if (!now.equals(m.text)) { // an option may stand in it
                    Member n = new Member(m.offset, m.type, m.array, null, numbers(init), now);
                    places.put(key, n);
                    Member[] all = members.clone();
                    for (int i = 0; i < all.length; i++) if (all[i] == m) all[i] = n;
                    members = all;
                    fresh = true;
                }
            }
            return m.offset;
        }
        return place(name, type, array, init).offset;
    }

    private static String text(String init) {
        return init == null ? "" : init.replaceAll("\\s+", " ");
    }

    private Member place(String name, String type, int array, String init) {
        String key = name + ' ' + type + ' ' + array;
        Member m = places.get(key);
        if (m == null) {
            fresh = true;
            Type t = type(type);
            int align = array > 0 ? 16 : t.align(), at = (size + align - 1) / align * align;
            Uniforms.Source source = array > 0 ? null : uniforms.find(name);
            if (source == null && remembered) unknown.add(type + " " + name + (array > 0 ? "[" + array + "]" : ""));
            m = new Member(at, t, array, source, source == null ? numbers(init) : null, text(init));
            size = at + (array > 0 ? array * ((t.size() + 15) / 16 * 16) : t.size());
            places.put(key, m);
            if (remembered) asked.add(name);
            Member[] all = Arrays.copyOf(members, members.length + 1);
            all[all.length - 1] = m;
            members = all;
        }
        return m;
    }

    /** Bytes so far, a whole number of vec4. */
    @Override
    public synchronized int size() {
        return (size + 15) / 16 * 16;
    }

    /** Some program or custom uniform asks for this name (centerDepthSmooth decides whether the depth is read back). */
    public boolean reads(String name) {
        return asked.contains(name) || inExpressions.computeIfAbsent(name, n -> {
            Pattern word = Pattern.compile("\\b" + n + "\\b");
            return pack.custom.stream().anyMatch(c -> word.matcher(c.source()).find());
        });
    }

    /** What programs declare and nobody gives a value: they read 0 or their initializer. For the log. */
    public synchronized List<String> unknown() {
        return List.copyOf(unknown);
    }

    /** The value of a uniform in this frame, for tests and the log; null for an unknown name. */
    public float[] value(String name) {
        Uniforms.Source s = uniforms.find(name);
        if (s == null) return null;
        s.read(state, f, i);
        float[] out = new float[s.size()];
        for (int k = 0; k < out.length; k++) out[k] = s.kind() == 0 ? f[k] : i[k];
        return out;
    }

    /** Every value of this frame with its place, one a line, for debugging. */
    public synchronized String list() {
        StringBuilder s = new StringBuilder();
        places.entrySet().stream().sorted(java.util.Comparator.comparingInt(e -> e.getValue().offset)).forEach(e -> {
            Member m = e.getValue();
            s.append(m.offset).append(' ').append(e.getKey()).append(" = ");
            if (m.source == null) s.append("nobody knows it, ").append(java.util.Arrays.toString(m.init));
            else {
                m.source.read(state, f, i);
                for (int k = 0; k < m.source.size(); k++) s.append(m.source.kind() == 1 ? String.valueOf(i[k]) : String.valueOf(f[k])).append(' ');
            }
            s.append('\n');
        });
        return s.toString();
    }

    // ---------------------------------------------------------------- writing

    private final float[] f = new float[16];
    private final int[] i = new int[16];

    /** The pack's own variables and uniforms for this frame. Once a frame, before {@link #write}. */
    public void evaluate() {
        if (state.seen) uniforms.evaluate();
    }

    /** All values of this frame to memory the graphics card reads (write only, in order, {@link #size} bytes). Render thread. */
    public void write(long address) {
        evaluate();
        for (Member m : members) {
            long at = address + m.offset;
            if (m.source == null) {
                constant(m, at);
                continue;
            }
            m.source.read(state, f, i);
            int have = m.source.size();
            boolean ints = m.source.kind() == 1;
            Type t = m.type;
            if (t.columns > 1) {
                matrix(at, t, have, ints);
                continue;
            }
            for (int k = 0; k < t.rows; k++) {
                if (t.real) MemoryUtil.memPutFloat(at + 4L * k, k >= have ? 0f : ints ? i[k] : f[k]);
                else MemoryUtil.memPutInt(at + 4L * k, k >= have ? 0 : ints ? i[k] : (int) f[k]);
            }
        }
    }

    /** From a 4 by 4 source: the upper left part, each column on its own vec4. */
    private void matrix(long at, Type t, int have, boolean ints) {
        for (int c = 0; c < t.columns; c++) {
            for (int r = 0; r < 4; r++) {
                float v = have == 16 && r < t.rows && !ints ? f[c * 4 + r] : 0f;
                MemoryUtil.memPutFloat(at + 16L * c + 4L * r, v);
            }
        }
    }

    /** Nobody knows it: its initializer (one number for all parts, or one each), or 0. */
    private void constant(Member m, long at) {
        Type t = m.type;
        int parts = t.rows * t.columns, each = m.array > 0 ? (t.size() + 15) / 16 * 16 : 0, n = 0;
        for (int e = 0; e < Math.max(1, m.array); e++) {
            for (int c = 0; c < t.columns; c++) {
                for (int r = 0; r < t.rows; r++, n++) {
                    double[] v = m.init;
                    double x = v == null || v.length == 0 ? 0 : v.length == 1 && (t.columns == 1 || r == c) ? v[0] : n < v.length && v.length >= parts ? v[n] : 0;
                    long to = at + (long) e * each + 16L * c + 4L * r;
                    if (t.real) MemoryUtil.memPutFloat(to, (float) x);
                    else MemoryUtil.memPutInt(to, (int) x);
                }
            }
        }
    }

    private static Type type(String name) {
        String n = name.trim();
        return switch (n) {
            case "float", "double" -> new Type(1, 1, true);
            case "int", "uint", "bool" -> new Type(1, 1, false);
            default -> {
                Matcher m = Pattern.compile("([biud]?)vec([234])").matcher(n);
                if (m.matches()) yield new Type(m.group(2).charAt(0) - '0', 1, m.group(1).isEmpty() || m.group(1).equals("d"));
                m = Pattern.compile("mat([234])(?:x([234]))?").matcher(n);
                yield m.matches() ? new Type(m.group(2) == null ? m.group(1).charAt(0) - '0' : m.group(2).charAt(0) - '0', m.group(1).charAt(0) - '0', true) : UNKNOWN;
            }
        };
    }

    private static double[] numbers(String init) {
        if (init == null) return null;
        List<Double> out = new ArrayList<>();
        Matcher m = NUMBERS.matcher(init);
        while (m.find()) out.add(m.group().equals("true") ? 1 : Cpp.number(m.group()));
        return out.stream().mapToDouble(Double::doubleValue).toArray();
    }
}
