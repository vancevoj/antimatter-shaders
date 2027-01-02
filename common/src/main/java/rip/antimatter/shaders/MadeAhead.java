package rip.antimatter.shaders;

import rip.antimatter.shaders.pack.BuiltIn;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;

/** Which packs' programs lie on the disk already: one line for each pack, with everything that has a say in them. */
final class MadeAhead {
    private static final int MOST = 200;

    private MadeAhead() {
    }

    private static Path file() {
        return CrashGuard.pipelines().resolveSibling("made.txt");
    }

    /** {@code said}: whatever changes the programs besides the pack's own files. Null: not to be told. */
    static String note(Path packs, String name, String... said) {
        try {
            MessageDigest d = MessageDigest.getInstance("SHA-256");
            Path f = packs.resolve(name);
            // a folder is being worked on and always new
            String state = BuiltIn.ours(packs, name) ? "built in " + BuiltIn.mark(name) : Files.isRegularFile(f) ? Files.size(f) + " " + Files.getLastModifiedTime(f).toMillis() : "folder " + System.nanoTime();
            add(d, name);
            add(d, state);
            for (String s : said) add(d, s);
            var mods = net.neoforged.fml.ModList.get();
            for (String id : new String[]{AmShaders.MOD_ID, "antimatter"}) add(d, mods == null ? null : mods.getModContainerById(id).map(m -> m.getModInfo().getVersion().toString()).orElse(null));
            return HexFormat.of().formatHex(d.digest(), 0, 16);
        } catch (IOException | java.security.NoSuchAlgorithmException e) {
            return null;
        }
    }

    private static void add(MessageDigest d, String s) {
        d.update(String.valueOf(s).getBytes(StandardCharsets.UTF_8));
        d.update((byte) 0);
    }

    private static List<String> all() {
        try {
            return Files.isRegularFile(file()) ? new ArrayList<>(Files.readAllLines(file())) : new ArrayList<>();
        } catch (IOException | RuntimeException e) {
            return new ArrayList<>();
        }
    }

    static boolean known(String note) {
        return Files.isRegularFile(CrashGuard.pipelines()) && all().contains(note); // they may have been thrown away since
    }

    static void remember(String note) {
        List<String> all = all();
        if (all.contains(note)) return;
        all.add(note);
        try {
            Files.createDirectories(file().getParent());
            Files.write(file(), all.subList(Math.max(0, all.size() - MOST), all.size()));
        } catch (IOException e) {
            // a full or read-only disk: made once more next time
        }
    }
}
