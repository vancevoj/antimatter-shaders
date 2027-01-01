package rip.antimatter.shaders.pack;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/**
 * Our packs as players may still have them in their folder. Every version that was given out lies in src/test/packs, one folder for each (0.4.8 was also handed out as
 * two ZIP files); whoever changes a pack for a release puts the last one there. And today's without the table "lamps", as any other native pack may be.
 */
public final class OldPacks {
    private static final Pattern LAMPS = Pattern.compile(",\\s*\"lamps\"\\s*:\\s*\\{[^}]*}");

    private OldPacks() {
    }

    /** Puts them into {@code folder}; the names they have there. */
    public static List<String> in(Path folder) throws IOException {
        List<String> names = new ArrayList<>();
        try (var given = Files.walk(Path.of("src/test/packs"))) {
            for (Path p : given.filter(x -> x.toString().endsWith(".zip")).sorted().toList()) {
                String name = "old " + p.getParent().getFileName() + " " + p.getFileName();
                Files.copy(p, folder.resolve(name));
                names.add(name);
            }
        }
        if (names.size() < 2) throw new IOException("src/test/packs is empty");
        for (String s : List.of("cinema", "vivid")) {
            String name = "old without lamps " + s + ".zip";
            try (ZipInputStream in = new ZipInputStream(OldPacks.class.getResourceAsStream("/assets/antimatter_shaders/packs/" + s + ".zip")); ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(folder.resolve(name)))) {
                for (ZipEntry e; (e = in.getNextEntry()) != null; ) {
                    byte[] b = in.readAllBytes();
                    if (e.getName().endsWith("antimatter.json")) {
                        String was = new String(b, StandardCharsets.UTF_8), now = LAMPS.matcher(was).replaceFirst("");
                        if (now.equals(was)) throw new IOException(s + " has no table of lamps");
                        b = now.getBytes(StandardCharsets.UTF_8);
                    }
                    out.putNextEntry(new ZipEntry(e.getName()));
                    out.write(b);
                }
            }
            names.add(name);
        }
        return names;
    }
}
