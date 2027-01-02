package rip.antimatter.shaders.pack;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * The packs that come with the add-on. They lie in its own file and are read from there, nothing is copied into the
 * player's folder. A pack of the same name in shaderpacks/ is the player's own and goes first.
 */
public final class BuiltIn {
    private static final Map<String, String> FILES = new LinkedHashMap<>();

    static {
        FILES.put("Antimatter Cinema", "cinema");
        FILES.put("Antimatter Vivid", "vivid");
    }

    private BuiltIn() {
    }

    public static boolean is(String name) {
        return name != null && FILES.containsKey(name);
    }

    /** Ours first, then the packs of the folder. */
    public static List<String> with(List<String> folder) {
        List<String> out = new ArrayList<>();
        for (String name : FILES.keySet()) {
            if (folder.stream().noneMatch(n -> n.equalsIgnoreCase(name) || n.equalsIgnoreCase(name + ".zip"))) out.add(name);
        }
        out.addAll(folder);
        return out;
    }

    /** Whether this pack can be opened: one of ours, or a file or folder that is there. */
    public static boolean exists(Path dir, String name) {
        return is(name) || Files.exists(dir.resolve(name));
    }

    /** The pack of this name, from the player's folder when it is there, or null. */
    public static PackSource open(Path dir, String name) throws IOException {
        if (!ours(dir, name)) return PackSource.open(dir.resolve(name));
        try (InputStream in = stream(name)) {
            return in == null ? null : read(name, in);
        }
    }

    /** Whether this name means our pack: the player has none of the same name. */
    public static boolean ours(Path dir, String name) {
        return is(name) && !Files.exists(dir.resolve(name));
    }

    /** Changes when the pack inside the add-on does: what was made ready for the old one is made again. */
    public static String mark(String name) throws IOException {
        try (InputStream in = stream(name)) {
            byte[] b = in == null ? new byte[0] : in.readAllBytes();
            return b.length + " " + Integer.toHexString(java.util.Arrays.hashCode(b));
        }
    }

    private static InputStream stream(String name) {
        return BuiltIn.class.getResourceAsStream("/assets/antimatter_shaders/packs/" + FILES.get(name) + ".zip");
    }

    static PackSource read(String name, InputStream in) throws IOException {
        Map<String, byte[]> files = new LinkedHashMap<>();
        try (ZipInputStream zip = new ZipInputStream(in)) {
            for (ZipEntry e; (e = zip.getNextEntry()) != null; ) {
                if (e.isDirectory()) continue;
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                zip.transferTo(out);
                files.put(e.getName().replace('\\', '/'), out.toByteArray());
            }
        }
        List<String> names = List.copyOf(files.keySet());
        return new PackSource(name) {
            @Override
            public byte[] read(String path) {
                byte[] b = files.get(path);
                return b == null ? null : b.clone();
            }

            @Override
            public List<String> list() {
                return names;
            }
        };
    }
}
