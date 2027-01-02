package rip.antimatter.shaders;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Locale;

/** Keep the original selector file readable by old clients. Remember quality for each pack. */
public final class PackSettings {
    private static final String[] BUILT_IN = {"Off", "Cinema", "Vivid"};
    private String[] packs = BUILT_IN;
    private final Path folder;
    private static final String[] LEVELS = {"Low", "Medium", "High"};
    private final Path selector;
    private int pack, level;
    private int last;
    private final int[] active = defaults(0);

    public enum Setting {
        EXPOSURE("Brightness", "Adjust overall brightness.", 2, "0.8 0.9 1.0 1.1 1.2"),
        WATER_CLARITY("Water clarity", "Set how far you can see through water.", 2, "0.5 0.75 1.0 1.25 1.5"),
        SOFTNESS("Shadow softness", "Adjust shadow softness.", 2, "0.4 0.54 0.68 0.82 0.96"),
        HAZE("Distance haze", "Adjust haze in the distance, over Distant Land too.", 4, "0.0 0.25 0.5 0.75 1.0 1.25 1.5 2.0"),
        LAMP_STRENGTH("Colored light", "Adjust colored light from nearby blocks.", 4, "0.0 0.25 0.5 0.75 1.0"),
        CLOUDS("Clouds", "Choose the volumetric clouds of the pack, the clouds of Minecraft, or none.", 0, "Shader Vanilla Off"),
        SHADOW_GRID("Pixel shadows", "Shadows come in squares on the grid of the blocks, like the texels of their textures.", 0, "Off 8x8 16x16 32x32");

        public final String label, hint;
        public final int initial;
        private final String[] text;
        private final float[] value;
        Setting(String label, String hint, int initial, String options) {
            this.label = label;
            this.hint = hint;
            this.initial = initial;
            text = options.split(" ");
            value = new float[text.length];
            for (int i = 0; i < text.length; i++) value[i] = Character.isDigit(options.charAt(0)) ? Float.parseFloat(text[i]) : i;
        }
        /** It is part of the programs: they are made anew for it. */
        boolean built() { return this == CLOUDS || this == SHADOW_GRID; }
        public int initial(int pack) { return this == CLOUDS && pack == 2 ? 1 : initial; }
        public boolean shown(int pack) { return this != SOFTNESS || pack == 1; }
        public String text(int i) { return text[i]; }
        public int size() { return text.length; }
    }

    public static int[] defaults(int pack) {
        int[] options = new int[Setting.values().length];
        for (Setting s : Setting.values()) options[s.ordinal()] = s.initial(pack);
        return options;
    }

    private Path controls(int id) {
        return selector.resolveSibling("antimatter-" + packs[id].toLowerCase(Locale.ROOT) + "-options.txt");
    }

    public int[] options(int id) {
        int[] options = defaults(id);
        Path file = controls(id);
        try {
            if (Files.isRegularFile(file) && Files.size(file) < 2048) {
                for (String row : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                    for (Setting s : Setting.values()) {
                        if (!s.shown(id) || !row.startsWith(s.name() + "=")) continue;
                        String text = row.substring(s.name().length() + 1).trim();
                        for (int i = 0; i < s.size(); i++) if (text.equals(s.text(i))) options[s.ordinal()] = i;
                    }
                }
            }
        } catch (IOException e) {
            throw new IllegalStateException("Cannot read shader options", e);
        }
        return options;
    }

    public void options(int id, int[] values) {
        StringBuilder data = new StringBuilder();
        for (Setting s : Setting.values()) if (s.shown(id)) {
            data.append(s.name()).append('=').append(s.text(values[s.ordinal()])).append('\n');
        }
        save(controls(id), data.toString().trim());
        if (id == pack) System.arraycopy(values, 0, active, 0, active.length);
    }

    /** Whether these options need other programs than the saved ones. */
    public boolean rebuilt(int id, int[] values) {
        int[] now = options(id);
        for (Setting s : Setting.values()) if (s.built() && now[s.ordinal()] != values[s.ordinal()]) return true;
        return false;
    }

    private void readControls() {
        int[] values = pack == 0 || external(pack) ? defaults(0) : options(pack);
        System.arraycopy(values, 0, active, 0, active.length);
    }

    float value(Setting s) { return s.value[active[s.ordinal()]]; }

    PackSettings(Path config) {
        selector = config.resolve("antimatter-shaders.txt");
        folder = config.toAbsolutePath().normalize().resolveSibling("shaderpacks");
        reload();
    }

    String name() { return packs[pack]; }
    String quality() { return external(pack) ? null : LEVELS[level]; }
    boolean enabled() { return pack != 0; }
    boolean clouds() { return enabled() && !external() && value(Setting.CLOUDS) == 0; }
    /** Minecraft draws its own. */
    boolean vanillaClouds() { return external() || value(Setting.CLOUDS) == 1; }
    boolean cinema() { return pack == 1; }

    /** What the chosen options are in the programs. */
    String defines() {
        int grid = (int) value(Setting.SHADOW_GRID);
        return (clouds() ? "#define OWN_CLOUDS 1\n" : "") + (grid == 0 ? "" : "#define SHADOW_GRID " + (4 << grid) + "\n");
    }
    boolean direct() { return level == 0; }

    String folder() {
        String base = name().toLowerCase(Locale.ROOT);
        return level == 1 ? base : base + "/" + quality().toLowerCase(Locale.ROOT);
    }

    private Path file(int choice) {
        return selector.resolveSibling("antimatter-" + packs[choice].toLowerCase(Locale.ROOT) + "-quality.txt");
    }

    private static int read(Path file, String[] values, int fallback) {
        try {
            if (Files.isRegularFile(file) && Files.size(file) < 2048) {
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

    private void scan() {
        java.util.List<String> files = new java.util.ArrayList<>();
        if (Files.isDirectory(folder)) {
            try (java.nio.file.DirectoryStream<Path> stream = Files.newDirectoryStream(folder)) {
                for (Path p : stream) {
                    String name = p.getFileName().toString();
                    if (name.startsWith(".") || !name.equals(name.trim()) || name.indexOf('\n') >= 0 || name.indexOf('\r') >= 0) continue;
                    if ((Files.isRegularFile(p) && name.toLowerCase(Locale.ROOT).endsWith(".zip")) || Files.isDirectory(p.resolve("shaders"))) {
                        boolean reserved = false;
                        for (String builtin : BUILT_IN) if (name.equalsIgnoreCase(builtin)) reserved = true;
                        if (!reserved) files.add(name);
                    }
                }
            } catch (IOException | SecurityException unreadable) { files.clear(); }
        }
        files.sort(String.CASE_INSENSITIVE_ORDER.thenComparing(java.util.Comparator.naturalOrder()));
        files.addAll(0, java.util.Arrays.asList(BUILT_IN));
        packs = files.toArray(new String[0]);
    }

    public void openFolder() throws IOException {
        Files.createDirectories(folder);
        if (!java.awt.Desktop.isDesktopSupported() || !java.awt.Desktop.getDesktop().isSupported(java.awt.Desktop.Action.OPEN))
            throw new IOException("Open the shaderpacks folder in your Minecraft directory.");
        java.awt.Desktop.getDesktop().open(folder.toFile());
    }

    public int refresh(int choice) {
        String current = packs[pack], recent = packs[last], highlighted = packs[choice];
        String[] previous = packs;
        scan();
        java.util.List<String> found = java.util.Arrays.asList(packs);
        if (!found.contains(current)) {
            packs = previous;
            return choice;
        }
        pack = found.indexOf(current);
        last = Math.max(0, found.indexOf(recent));
        return found.contains(highlighted) ? found.indexOf(highlighted) : pack;
    }

    public int count() { return packs.length; }
    public boolean external(int id) { return id >= BUILT_IN.length; }
    boolean external() { return external(pack); }

    Path archive(int id) {
        if (!external(id)) throw new IllegalArgumentException("Built-in pack");
        return folder.resolve(packs[id]);
    }

    private Path settingsFile(int id) {
        return selector.resolveSibling("antimatter-pack-" + java.util.UUID.nameUUIDFromBytes(packs[id].getBytes(StandardCharsets.UTF_8)) + ".txt");
    }

    String settings(int id) throws IOException {
        return contents(settingsFile(id));
    }

    private static String contents(Path path) throws IOException {
        return Files.isRegularFile(path) && Files.size(path) <= (1 << 20)
                ? new String(Files.readAllBytes(path), StandardCharsets.UTF_8) : null;
    }

    public void settings(int id, String data) { save(settingsFile(id), data); }

    public java.util.concurrent.FutureTask<rip.antimatter.shaders.pack.OptionMenu> menu(int id) {
        java.util.Map<String, String> macros = FilePack.macros();
        Path path = archive(id), options = settingsFile(id);
        java.util.concurrent.FutureTask<rip.antimatter.shaders.pack.OptionMenu> task =
                new java.util.concurrent.FutureTask<>(() -> readMenu(path, options, macros));
        Thread worker = new Thread(task, "Antimatter shader options");
        worker.setDaemon(true);
        worker.start();
        return task;
    }

    private rip.antimatter.shaders.pack.OptionMenu readMenu(Path path, Path options, java.util.Map<String, String> macros) throws IOException {
        try (rip.antimatter.shaders.pack.PackSource src = rip.antimatter.shaders.pack.PackSource.open(path)) {
            if (src == null) throw new IOException("No shaders folder in " + path.getFileName());
            rip.antimatter.shaders.pack.ShaderPack shader =
                    rip.antimatter.shaders.pack.ShaderPack.load(src, macros, contents(options));
            return rip.antimatter.shaders.pack.OptionMenu.build(shader.props, shader.options,
                    rip.antimatter.shaders.pack.OptionMenu.langFor(src, "en_US"));
        }
    }

    public String display(int id) {
        if (!external(id)) return id == 0 ? packs[id] : "Antimatter " + packs[id];
        String file = packs[id];
        return file.toLowerCase(Locale.ROOT).endsWith(".zip") ? file.substring(0, file.length()-4) : file;
    }
    public String label(int id) { return LEVELS[id]; }
    public int selected() { return pack; }
    public int recent() { return last; }

    public void select(int target) {
        int chosen = qualityOf(target);
        if (target != 0) {
            save(selector.resolveSibling("antimatter-last-pack.txt"), packs[target]);
            last = target;
        }
        save(selector, packs[target]);
        pack = target;
        level = chosen;
        readControls();
    }

    public void quality(int choice, int target) {
        if (choice == 0 || external(choice)) return;
        save(file(choice), LEVELS[target]);
        if (choice == pack) level = target;
    }

    public int qualityOf(int choice) {
        return choice == 0 || external(choice) ? 1 : read(file(choice), LEVELS, 1);
    }

    public void reload() {
        scan();
        int current = read(selector, packs, 0);
        level = qualityOf(current);
        pack = current;
        readControls();
        last = current == 0 ? read(selector.resolveSibling("antimatter-last-pack.txt"), packs, 0) : current;
    }

    void next() { select((pack + 1) % packs.length); }

    void nextQuality() {
        if (!enabled() || external()) return;
        int target = (level + 1) % LEVELS.length;
        save(file(pack), LEVELS[target]);
        level = target;
    }
}
