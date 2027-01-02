package rip.antimatter.shaders.pack;

import java.io.Closeable;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * The files of a shader pack, a zip or a folder, addressed by paths relative to the folder that holds {@code shaders/}
 * (zips sometimes wrap everything in one more folder). Paths use '/' and never start with it.
 */
public abstract class PackSource implements Closeable {
    public final String name;

    protected PackSource(String name) {
        this.name = name;
    }

    /** The file's bytes, or null when it does not exist. */
    public abstract byte[] read(String path) throws IOException;

    /** Every file path in the pack. */
    public abstract List<String> list();

    public boolean exists(String path) {
        try {
            return read(path) != null;
        } catch (IOException e) {
            return false;
        }
    }

    /** True when any file lives under this folder. */
    public boolean isDir(String dir) {
        String d = dir.endsWith("/") ? dir : dir + "/";
        for (String p : list()) {
            if (p.startsWith(d)) {
                return true;
            }
        }
        return false;
    }

    private static byte[] bytes(java.io.InputStream source, long size) throws IOException {
        try (java.io.InputStream in = source) {
            final int max = 64 << 20;
            if (size > max) throw new IOException("Shader pack file too large");
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream((int) Math.max(4096, Math.min(size, 1 << 20)));
            byte[] block = new byte[8192];
            for (int n; (n = in.read(block)) != -1; ) {
                if (out.size() + n > max) throw new IOException("Shader pack file too large");
                out.write(block, 0, n);
            }
            return out.toByteArray();
        }
    }

    public String text(String path) throws IOException {
        byte[] b = read(path);
        return b == null ? null : new String(b, StandardCharsets.UTF_8);
    }

    @Override
    public void close() throws IOException {
    }

    /** A pack at this path (zip or folder), or null when it holds no shaders folder. */
    public static PackSource open(Path p) throws IOException {
        if (Files.isDirectory(p)) {
            return Files.isDirectory(p.resolve("shaders")) ? new Dir(p) : null;
        }
        String n = p.getFileName().toString().toLowerCase(java.util.Locale.ROOT);
        if (n.endsWith(".zip")) {
            ZipFile z = new ZipFile(p.toFile());
            String root = null;
            Enumeration<? extends ZipEntry> en = z.entries();
            while (en.hasMoreElements()) {
                String e = en.nextElement().getName().replace('\\', '/');
                int i = e.indexOf("shaders/");
                if (i >= 0 && (i == 0 || e.charAt(i - 1) == '/')) {
                    String r = e.substring(0, i);
                    if (root == null || r.length() < root.length()) {
                        root = r;
                    }
                }
            }
            if (root == null) {
                z.close();
                return null;
            }
            return new Zip(p.getFileName().toString(), p, z, root);
        }
        return null;
    }

    /**
     * A zip pack. {@link #close()} lets go of the file (a kept pipeline while shaders are off holds no file open); a
     * later read opens it again.
     */
    static final class Zip extends PackSource {
        private final Path path;
        private ZipFile zip;
        private final String root;
        private List<String> files;

        Zip(String name, Path path, ZipFile zip, String root) {
            super(name);
            this.path = path;
            this.zip = zip;
            this.root = root;
        }

        private synchronized ZipFile zip() throws IOException {
            if (zip == null) {
                zip = new ZipFile(path.toFile());
            }
            return zip;
        }

        @Override
        public byte[] read(String path) throws IOException {
            ZipFile z = zip();
            ZipEntry e = z.getEntry(root + path);
            if (e == null || e.isDirectory()) {
                return null;
            }
            return bytes(z.getInputStream(e), e.getSize());
        }

        @Override
        public List<String> list() {
            if (files == null) {
                List<String> l = new ArrayList<>();
                try {
                    Enumeration<? extends ZipEntry> en = zip().entries();
                    while (en.hasMoreElements()) {
                        ZipEntry e = en.nextElement();
                        String n = e.getName().replace('\\', '/');
                        if (!e.isDirectory() && n.startsWith(root)) {
                            l.add(n.substring(root.length()));
                        }
                    }
                } catch (IOException e) {
                    return l; // the zip went away: nothing to list
                }
                files = l;
            }
            return files;
        }

        @Override
        public synchronized void close() throws IOException {
            ZipFile z = zip;
            zip = null;
            if (z != null) {
                z.close();
            }
        }
    }

    static final class Dir extends PackSource {
        private final Path root;
        private List<String> files;

        Dir(Path root) {
            super(root.getFileName().toString());
            this.root = root;
        }

        @Override
        public byte[] read(String path) throws IOException {
            Path f = root.resolve(path).normalize();
            if (!f.startsWith(root) || !Files.isRegularFile(f)) {
                return null;
            }
            if (!f.toRealPath().startsWith(root.toRealPath())) return null;
            return bytes(Files.newInputStream(f), Files.size(f));
        }

        @Override
        public List<String> list() {
            if (files == null) {
                List<String> l = new ArrayList<>();
                try (Stream<Path> s = Files.walk(root)) {
                    s.filter(Files::isRegularFile).forEach(f -> l.add(root.relativize(f).toString().replace('\\', '/')));
                } catch (IOException e) {
                    // an unreadable folder lists what it could
                }
                files = l;
            }
            return files;
        }
    }

    /** A pack held in memory (tests, the built-in pack). */
    public static final class Memory extends PackSource {
        private final java.util.Map<String, byte[]> files;

        public Memory(String name, java.util.Map<String, String> text) {
            super(name);
            this.files = new java.util.LinkedHashMap<>();
            text.forEach((k, v) -> files.put(k, v.getBytes(StandardCharsets.UTF_8)));
        }

        @Override
        public byte[] read(String path) {
            return files.get(path);
        }

        @Override
        public List<String> list() {
            return new ArrayList<>(files.keySet());
        }
    }
}
