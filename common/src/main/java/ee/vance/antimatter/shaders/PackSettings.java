package ee.vance.antimatter.shaders;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Locale;

/** Keep the original selector file readable by old clients. Remember quality for each pack. */
final class PackSettings {
    private static final String[] PACKS = {"Off", "Cinema", "Vivid"};
    private static final String[] LEVELS = {"Low", "Medium", "High"};
    private final Path selector;
    private int pack, level;

    PackSettings(Path config) {
        selector = config.resolve("antimatter-shaders.txt");
        reload();
    }

    String name() { return PACKS[pack]; }
    String quality() { return LEVELS[level]; }
    boolean enabled() { return pack != 0; }
    boolean clouds() { return pack == 1; }
    boolean direct() { return level == 0; }

    String folder() {
        String base = name().toLowerCase(Locale.ROOT);
        return level == 1 ? base : base + "/" + quality().toLowerCase(Locale.ROOT);
    }

    private Path file(int choice) {
        return selector.resolveSibling("antimatter-" + PACKS[choice].toLowerCase(Locale.ROOT) + "-quality.txt");
    }

    private static int read(Path file, String[] values, int fallback) {
        try {
            if (Files.isRegularFile(file) && Files.size(file) < 128) {
                String saved = new String(Files.readAllBytes(file), StandardCharsets.UTF_8).trim();
                for (int i = 0; i < values.length; i++) if (values[i].equalsIgnoreCase(saved)) return i;
            }
            return fallback;
        } catch (IOException e) {
            throw new IllegalStateException("Cannot read shader settings", e);
        }
    }

    private static void save(Path file, String value) {
        try {
            Files.createDirectories(file.getParent());
            Path tmp = Files.createTempFile(file.getParent(), "antimatter-shaders-", ".tmp");
            try {
                Files.write(tmp, (value + "\n").getBytes(StandardCharsets.UTF_8));
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            } finally {
                Files.deleteIfExists(tmp);
            }
        } catch (IOException e) {
            throw new IllegalStateException("Cannot save shader settings", e);
        }
    }

    private int qualityOf(int choice) {
        return choice == 0 ? 1 : read(file(choice), LEVELS, 1);
    }

    void reload() {
        int current = read(selector, PACKS, 0);
        level = qualityOf(current);
        pack = current;
    }

    void next() {
        int target = (pack + 1) % PACKS.length;
        int chosen = qualityOf(target);
        save(selector, PACKS[target]);
        pack = target;
        level = chosen;
    }

    void nextQuality() {
        if (!enabled()) return;
        int target = (level + 1) % LEVELS.length;
        save(file(pack), LEVELS[target]);
        level = target;
    }
}
