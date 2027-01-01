package rip.antimatter.shaders.glsl;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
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
import java.util.Collection;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

/**
 * Translated programs on disk: the same pack with the same options on the same card is not translated again each time a
 * world is entered. A translation is found by everything that goes into it (both or all three sources, the draw buffers,
 * every field of the target, the code of the translator itself). Files are written whole or not at all; one that cannot
 * be read counts as missing. Any thread.
 */
public final class Translations {
    private static final long KEEP_BYTES = 64L << 20;
    private static final long DAY = 24L * 3600 * 1000;
    private static volatile Path dir;
    private static volatile boolean pruned;
    /** Since the start of the game: read from disk, and translated. */
    public static final AtomicInteger READ = new AtomicInteger(), MADE = new AtomicInteger();

    private Translations() {
    }

    /** Where they are kept; null: every program is translated. */
    public static void keepIn(Path folder) {
        dir = folder;
    }

    /** A compute program; its text is the result's vsh. */
    public static Translator.Result compute(String csh, Translator.Target target) {
        return translate(csh, null, null, null, target);
    }

    /** {@link Translator#translate}, or what it gave for exactly this before. */
    public static Translator.Result translate(String vsh, String gsh, String fsh, int[] drawBuffers, Translator.Target target) {
        String key = key(vsh, gsh, fsh, drawBuffers, target); // before the translation: it changes the target
        Translator.Result here = RECENT.get(key);
        if (here != null) {
            if (gsh != null) {
                target.overlay = false; // as the translation leaves it
            }
            return here;
        }
        here = kept(key, vsh, gsh, fsh, drawBuffers, target);
        RECENT.put(key, here);
        return here;
    }

    /**
     * What was translated since {@link #forget}: a pack's programs are translated beside the frames, and whoever makes one afterwards on the render thread asks
     * for it once more. Nobody changes a result.
     */
    private static final Map<String, Translator.Result> RECENT = new java.util.concurrent.ConcurrentHashMap<>();

    /** The pack is there. */
    public static void forget() {
        RECENT.clear();
    }

    private static Translator.Result kept(String key, String vsh, String gsh, String fsh, int[] drawBuffers, Translator.Target target) {
        Path d = dir;
        if (d == null) {
            MADE.incrementAndGet();
            return Translator.translate(vsh, gsh, fsh, drawBuffers, target);
        }
        Path f = d.resolve(key.substring(0, 2)).resolve(key + ".glsl");
        Translator.Result r = read(f);
        if (r != null) {
            if (gsh != null) {
                target.overlay = false; // as the translation leaves it
            }
            READ.incrementAndGet();
            return r;
        }
        r = Translator.translate(vsh, gsh, fsh, drawBuffers, target);
        MADE.incrementAndGet();
        byte[] b = bytes(r);
        CompletableFuture.runAsync(() -> write(d, f, b));
        return r;
    }

    // ------------------------------------------------------------------ key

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

    /** The code that translates: what an older version of it made is not used again. */
    private static final class Code {
        static final String NAME = name();

        private static String name() {
            MessageDigest d = digest();
            for (Class<?> c : new Class<?>[]{Translator.class, Lexer.class, Zeros.class, rip.antimatter.shaders.pack.Cpp.class, Translations.class}) {
                Class<?>[] all = c.getNestMembers();
                Arrays.sort(all, Comparator.comparing(Class::getName));
                for (Class<?> x : all) {
                    try (java.io.InputStream in = x.getResourceAsStream(x.getName().substring(x.getName().lastIndexOf('.') + 1) + ".class")) {
                        if (in == null) {
                            return null; // a loader that does not show its files: nothing is kept
                        }
                        d.update(in.readAllBytes());
                    } catch (IOException e) {
                        return null;
                    }
                }
            }
            return HexFormat.of().formatHex(d.digest(), 0, 8);
        }
    }

    /** A field of the target as text, the same whatever the order of a set or map without one. */
    static String text(Object o) {
        if (o == null) {
            return "null";
        }
        if (o instanceof Map<?, ?> m) {
            Map<String, String> t = new TreeMap<>();
            m.forEach((k, v) -> t.put(String.valueOf(k), String.valueOf(v)));
            return "map" + t;
        }
        if (o instanceof Collection<?> c) {
            TreeSet<String> t = new TreeSet<>();
            c.forEach(x -> t.add(String.valueOf(x)));
            return "set" + t;
        }
        if (o instanceof String || o instanceof Number || o instanceof Boolean || o instanceof Enum<?>) {
            return o.getClass().getSimpleName() + ":" + o;
        }
        throw new IllegalStateException("a target field of a kind the key does not know: " + o.getClass());
    }

    static String key(String vsh, String gsh, String fsh, int[] drawBuffers, Translator.Target target) {
        MessageDigest d = digest();
        put(d, Code.NAME);
        put(d, vsh);
        put(d, gsh);
        put(d, fsh);
        put(d, Arrays.toString(drawBuffers));
        try {
            for (Field f : FIELDS) {
                put(d, f.getName());
                put(d, text(f.get(target)));
            }
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
        return HexFormat.of().formatHex(d.digest(), 0, 20);
    }

    private static final Field[] FIELDS = Stream.of(Translator.Target.class.getDeclaredFields())
            .filter(f -> !Modifier.isStatic(f.getModifiers()) && !f.isSynthetic()).peek(f -> f.setAccessible(true))
            .sorted(Comparator.comparing(Field::getName)).toArray(Field[]::new);

    // ------------------------------------------------------------------ files

    private static void put(DataOutputStream o, String s) throws IOException {
        byte[] b = s == null ? null : s.getBytes(StandardCharsets.UTF_8);
        o.writeInt(b == null ? -1 : b.length);
        if (b != null) {
            o.write(b);
        }
    }

    private static void put(DataOutputStream o, Collection<String> l) throws IOException {
        o.writeInt(l.size());
        for (String s : l) {
            put(o, s);
        }
    }

    private static String string(DataInputStream i) throws IOException {
        int n = i.readInt();
        return n < 0 ? null : new String(i.readNBytes(n), StandardCharsets.UTF_8);
    }

    private static List<String> strings(DataInputStream i) throws IOException {
        int n = i.readInt();
        List<String> l = new ArrayList<>();
        for (int k = 0; k < n; k++) {
            l.add(string(i));
        }
        return l;
    }

    static byte[] bytes(Translator.Result r) {
        ByteArrayOutputStream b = new ByteArrayOutputStream(1 << 16);
        try (DataOutputStream o = new DataOutputStream(b)) {
            put(o, r.vsh);
            put(o, r.gsh);
            put(o, r.fsh);
            put(o, r.samplers.keySet());
            put(o, r.samplers.values());
            put(o, r.vanillaUniforms);
            put(o, r.vanillaSamplers);
            put(o, r.warnings);
            o.writeInt(r.outputs);
            o.writeInt(r.extAttributes);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        return b.toByteArray();
    }

    static Translator.Result result(byte[] b, int n) throws IOException {
        DataInputStream i = new DataInputStream(new ByteArrayInputStream(b, 0, n));
        Translator.Result r = new Translator.Result();
        r.vsh = string(i);
        r.gsh = string(i);
        r.fsh = string(i);
        List<String> names = strings(i), types = strings(i);
        for (int k = 0; k < names.size(); k++) {
            r.samplers.put(names.get(k), types.get(k));
        }
        r.vanillaUniforms.addAll(strings(i));
        r.vanillaSamplers.addAll(strings(i));
        r.warnings.addAll(strings(i));
        r.outputs = i.readInt();
        r.extAttributes = i.readInt();
        return r;
    }

    private static int sum(byte[] b, int n) {
        java.util.zip.CRC32C c = new java.util.zip.CRC32C();
        c.update(b, 0, n);
        return (int) c.getValue();
    }

    private static Translator.Result read(Path f) {
        try {
            if (Code.NAME == null || !Files.isRegularFile(f)) {
                return null;
            }
            byte[] b = Files.readAllBytes(f);
            int n = b.length - 4;
            if (n < 0 || ByteBuffer.wrap(b).getInt(n) != sum(b, n)) {
                return null; // not as it was written: a power cut, a full disk
            }
            Translator.Result r = result(b, n);
            long now = System.currentTimeMillis();
            if (now - Files.getLastModifiedTime(f).toMillis() > DAY) {
                Files.setLastModifiedTime(f, FileTime.fromMillis(now));
            }
            return r;
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    private static void write(Path d, Path f, byte[] b) {
        if (Code.NAME == null) {
            return;
        }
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
            if (!pruned) {
                pruned = true;
                prune(d);
            }
        } catch (IOException | RuntimeException e) {
            // a full or read-only disk: translated again next time
        }
    }

    /** The oldest go when there are too many. Only our own files are looked at. */
    private static void prune(Path d) throws IOException {
        record Old(Path f, long time, long size) {
        }
        List<Old> all = new ArrayList<>();
        try (Stream<Path> s = Files.walk(d, 2)) {
            for (Path f : (Iterable<Path>) s.filter(x -> x.getFileName().toString().endsWith(".glsl"))::iterator) {
                all.add(new Old(f, Files.getLastModifiedTime(f).toMillis(), Files.size(f)));
            }
        }
        all.sort(Comparator.comparingLong(Old::time).reversed());
        long sum = 0;
        for (Old o : all) {
            sum += o.size;
            if (sum > KEEP_BYTES) {
                Files.deleteIfExists(o.f);
            }
        }
    }
}
