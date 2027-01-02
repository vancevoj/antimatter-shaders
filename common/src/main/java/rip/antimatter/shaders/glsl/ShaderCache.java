package rip.antimatter.shaders.glsl;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;

/**
 * Finished programs on disk, in two steps. A program is found by everything that goes into its translation; it names the
 * SPIR-V of its stages, found by the Vulkan GLSL they were made from. So the same pack loads without translating, and
 * after a changed option only the stages whose live code really changed are compiled again. Files are written whole or
 * not at all; one that cannot be read counts as missing.
 */
final class ShaderCache {
    private static final long KEEP_BYTES = 512L << 20;
    private static final long DAY = 24L * 3600 * 1000;

    final Path dir;

    ShaderCache(Path dir) {
        this.dir = dir;
    }

    /** A program as it is kept: the uniforms still have their own places. */
    record Entry(Translated program, List<Vulkanizer.Uniform> uniforms) {
    }

    // ------------------------------------------------------------------ keys

    private static MessageDigest digest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void put(MessageDigest d, String s) {
        byte[] b = s == null ? new byte[0] : s.getBytes(StandardCharsets.UTF_8);
        d.update(ByteBuffer.allocate(4).putInt(s == null ? -1 : b.length).array());
        d.update(b);
    }

    /** The code of a class and everything inside it, as a short name: what a changed translator made before is not used again. */
    static final ClassValue<String> CODE = new ClassValue<>() {
        @Override
        protected String computeValue(Class<?> c) {
            MessageDigest d = digest();
            Class<?>[] all = c.getNestMembers();
            Arrays.sort(all, Comparator.comparing(Class::getName));
            for (Class<?> x : all) {
                try (java.io.InputStream in = x.getResourceAsStream(x.getName().substring(x.getName().lastIndexOf('.') + 1) + ".class")) {
                    if (in != null) {
                        d.update(in.readAllBytes());
                    }
                } catch (IOException e) {
                    // the version number in the key has to do
                }
            }
            return HexFormat.of().formatHex(d.digest(), 0, 8);
        }
    };

    static String program(ProgramSpec p, String compiler) {
        MessageDigest d = digest();
        put(d, compiler);
        put(d, p.kind + " " + p.alphaTest + (p.bare ? " bare" : "") + " " + Arrays.toString(p.attachments));
        put(d, p.around == null ? null : p.around.key());
        put(d, p.around == null ? null : CODE.get(p.around.getClass()));
        put(d, String.join(" ", new java.util.TreeSet<>(p.textures)));
        for (Map.Entry<Stage, String> e : p.sources.entrySet()) {
            put(d, e.getKey().name());
            put(d, e.getValue());
        }
        for (Map.Entry<String, String> e : new TreeMap<>(p.macros).entrySet()) {
            put(d, e.getKey());
            put(d, e.getValue());
        }
        return HexFormat.of().formatHex(d.digest(), 0, 20);
    }

    static String stage(Stage s, String text, String compiler) {
        MessageDigest d = digest();
        put(d, compiler);
        put(d, s.name());
        put(d, text);
        return HexFormat.of().formatHex(d.digest(), 0, 20);
    }

    // ------------------------------------------------------------------ files

    private Path file(String key, String ending) {
        return dir.resolve(key.substring(0, 2)).resolve(key + ending);
    }

    /** Null: not there, or not as it was written (a power cut, a full disk): half a program would crash the driver. */
    private byte[] read(Path f) {
        byte[] b;
        try {
            b = Files.readAllBytes(f);
        } catch (IOException e) {
            return null;
        }
        int n = b.length - 4;
        if (n < 0 || ByteBuffer.wrap(b).getInt(n) != sum(b, n)) {
            return null;
        }
        try {
            long now = System.currentTimeMillis();
            if (now - Files.getLastModifiedTime(f).toMillis() > DAY) {
                Files.setLastModifiedTime(f, FileTime.fromMillis(now));
            }
        } catch (IOException e) {
            // a read-only folder: it only looks older than it is
        }
        return Arrays.copyOf(b, n);
    }

    private static int sum(byte[] b, int n) {
        java.util.zip.CRC32C c = new java.util.zip.CRC32C();
        c.update(b, 0, n);
        return (int) c.getValue();
    }

    private void write(Path f, byte[] b) {
        try {
            Files.createDirectories(f.getParent());
            Path t = Files.createTempFile(f.getParent(), "new", null);
            try {
                byte[] whole = Arrays.copyOf(b, b.length + 4);
                ByteBuffer.wrap(whole).putInt(b.length, sum(b, b.length));
                Files.write(t, whole);
                Files.move(t, f, StandardCopyOption.REPLACE_EXISTING);
            } finally {
                Files.deleteIfExists(t);
            }
        } catch (IOException e) {
            // a full or read-only disk: compiled again next time
        }
    }

    int[] spirv(String key) {
        byte[] b = read(file(key, ".spv"));
        if (b == null || b.length < 20 || (b.length & 3) != 0) {
            return null;
        }
        int[] w = new int[b.length / 4];
        ByteBuffer.wrap(b).order(java.nio.ByteOrder.LITTLE_ENDIAN).asIntBuffer().get(w);
        return w[0] == 0x07230203 ? w : null;
    }

    void spirv(String key, int[] w) {
        ByteBuffer b = ByteBuffer.allocate(w.length * 4).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        b.asIntBuffer().put(w);
        write(file(key, ".spv"), b.array());
    }

    Entry program(String key) {
        byte[] b = read(file(key, ".prog"));
        if (b == null) {
            return null;
        }
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(b))) {
            Translated t = new Translated();
            for (int n = in.readInt(); n > 0; n--) {
                Stage s = Stage.values()[in.readInt()];
                int[] w = spirv(in.readUTF());
                if (w == null) {
                    return null;
                }
                t.spirv.put(s, w);
            }
            for (int n = in.readInt(); n > 0; n--) {
                t.resources.add(new Translated.Resource(Translated.Type.values()[in.readInt()], in.readInt(), in.readUTF(), in.readUTF(), text(in), in.readInt(),
                        in.readInt(), in.readBoolean()));
            }
            for (int n = in.readInt(); n > 0; n--) {
                t.needed.add(in.readUTF());
            }
            t.written = in.readInt();
            t.outputs = in.readInt();
            t.discards = in.readBoolean();
            if (in.readBoolean()) {
                t.workGroup = new int[]{in.readInt(), in.readInt(), in.readInt()};
            }
            for (int n = in.readInt(); n > 0; n--) {
                t.capabilities.add(in.readInt());
            }
            for (int n = in.readInt(); n > 0; n--) {
                t.warnings.add(in.readUTF());
            }
            List<Vulkanizer.Uniform> u = new ArrayList<>();
            for (int n = in.readInt(); n > 0; n--) {
                u.add(new Vulkanizer.Uniform(in.readUTF(), in.readUTF(), in.readInt(), text(in), in.readInt()));
            }
            String bare = text(in);
            if (bare != null && (t.bare = spirv(bare)) == null) {
                return null;
            }
            return in.readInt() == 0x616d ? new Entry(t, u) : null;
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    void program(String key, Entry e, Map<Stage, String> stages, String bare) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(bytes)) {
            Translated t = e.program;
            out.writeInt(stages.size());
            for (Map.Entry<Stage, String> s : stages.entrySet()) {
                out.writeInt(s.getKey().ordinal());
                out.writeUTF(s.getValue());
            }
            out.writeInt(t.resources.size());
            for (Translated.Resource r : t.resources) {
                out.writeInt(r.type().ordinal());
                out.writeInt(r.binding());
                out.writeUTF(r.name());
                out.writeUTF(r.glsl());
                text(out, r.format());
                out.writeInt(r.index());
                out.writeInt(r.stages());
                out.writeBoolean(r.writes());
            }
            out.writeInt(t.needed.size());
            for (String n : t.needed) {
                out.writeUTF(n);
            }
            out.writeInt(t.written);
            out.writeInt(t.outputs);
            out.writeBoolean(t.discards);
            out.writeBoolean(t.workGroup != null);
            if (t.workGroup != null) {
                for (int g : t.workGroup) {
                    out.writeInt(g);
                }
            }
            out.writeInt(t.capabilities.size());
            for (int c : t.capabilities) {
                out.writeInt(c);
            }
            out.writeInt(t.warnings.size());
            for (String w : t.warnings) {
                out.writeUTF(w.length() > 2000 ? w.substring(0, 2000) : w);
            }
            out.writeInt(e.uniforms.size());
            for (Vulkanizer.Uniform u : e.uniforms) {
                out.writeUTF(u.name());
                out.writeUTF(u.type());
                out.writeInt(u.array());
                text(out, u.init());
                out.writeInt(u.offset());
            }
            text(out, bare);
            out.writeInt(0x616d);
        } catch (IOException x) {
            return;
        }
        write(file(key, ".prog"), bytes.toByteArray());
    }

    private static String text(DataInputStream in) throws IOException {
        return in.readBoolean() ? in.readUTF() : null;
    }

    private static void text(DataOutputStream out, String s) throws IOException {
        out.writeBoolean(s != null);
        if (s != null) {
            out.writeUTF(s);
        }
    }

    /** Lets go of what was not used for the longest time when the folder gets too big. */
    void prune() {
        record Old(Path file, long time, long size) {
        }
        List<Old> all = new ArrayList<>();
        try (Stream<Path> s = Files.walk(dir)) {
            for (Path f : (Iterable<Path>) s.filter(f -> f.toString().endsWith(".spv") || f.toString().endsWith(".prog") || f.toString().endsWith(".tmp"))::iterator) {
                if (f.toString().endsWith(".tmp")) { // the game ended while it was written
                    if (System.currentTimeMillis() - Files.getLastModifiedTime(f).toMillis() > DAY) {
                        Files.deleteIfExists(f);
                    }
                    continue;
                }
                all.add(new Old(f, Files.getLastModifiedTime(f).toMillis(), Files.size(f)));
            }
        } catch (IOException | java.io.UncheckedIOException e) {
            return;
        }
        long sum = all.stream().mapToLong(Old::size).sum();
        if (sum <= KEEP_BYTES) {
            return;
        }
        all.sort(Comparator.comparingLong(Old::time));
        for (Old o : all) {
            if (sum <= KEEP_BYTES * 3 / 4) {
                return;
            }
            try {
                Files.deleteIfExists(o.file);
                sum -= o.size;
            } catch (IOException e) {
                // in use: next time
            }
        }
    }
}
