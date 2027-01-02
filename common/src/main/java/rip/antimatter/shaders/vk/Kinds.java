package rip.antimatter.shaders.vk;

import rip.antimatter.shaders.Log;
import rip.antimatter.shaders.CrashGuard;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Which kinds of drawing really come up: the ones of a normal world come with the add-on (kinds.txt beside this class),
 * the ones seen on this PC are added in shader-kinds.txt beside the kept pipelines. They are made while a pack is loaded,
 * everything else later in the background. One list for all packs: what the game draws does not depend on the pack.
 */
final class Kinds {
    /** A pipeline of the game, what kind of thing it draws ({@link Tags}) and what for ({@link World#hand}). */
    record Kind(String pipeline, int kind, int hand) {
    }

    private static final int MOST = 400;
    private static Set<Kind> known;
    private static boolean news;

    private Kinds() {
    }

    private static Path file() {
        return CrashGuard.pipelines().resolveSibling("shader-kinds.txt");
    }

    private static Set<Kind> all() {
        if (known != null) return known;
        known = new LinkedHashSet<>();
        try (InputStream in = Kinds.class.getResourceAsStream("kinds.txt")) {
            if (in != null) read(new String(in.readAllBytes(), StandardCharsets.UTF_8));
            if (Files.isRegularFile(file())) read(Files.readString(file()));
        } catch (IOException | RuntimeException e) {
            Log.warn("Kinds of drawing: " + e);
        }
        return known;
    }

    private static void read(String text) {
        for (String line : text.lines().toList()) {
            String[] p = line.trim().split(" ");
            if (p.length != 3 || known.size() >= MOST) continue;
            try {
                known.add(new Kind(p[0], Integer.parseInt(p[1]), Integer.parseInt(p[2])));
            } catch (NumberFormatException e) {
                // somebody else's line
            }
        }
    }

    static synchronized List<Kind> known() {
        return new ArrayList<>(all());
    }

    static synchronized boolean known(Kind k) {
        return all().contains(k);
    }

    /** This was drawn. */
    static synchronized void used(String pipeline, int kind, int hand) {
        if (all().size() < MOST && all().add(new Kind(pipeline, kind, hand))) news = true;
    }

    static synchronized void save() {
        if (!news) return;
        news = false;
        StringBuilder s = new StringBuilder();
        for (Kind k : all()) s.append(k.pipeline).append(' ').append(k.kind).append(' ').append(k.hand).append('\n');
        try {
            Files.createDirectories(file().getParent());
            Files.writeString(file(), s);
        } catch (IOException | RuntimeException e) {
            Log.warn("Kinds of drawing were not saved: " + e);
        }
    }
}
