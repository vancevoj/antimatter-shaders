package antimatter.build;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * Builds Antimatter Shaders against an edition of Antimatter that has been built:
 * <pre>
 * edition.json         which Minecraft, which mod loader, whether the loader has names of its own for Minecraft
 * src/main/java        Antimatter Shaders
 * src/main/resources   texts, shaders of its own, the list of patches, the description for the loader
 * libs                 the API of Distant Horizons to compile against (editions for a loader only)
 * src/installer        what runs on a double-click (edition without a mod loader only)
 * </pre>
 */
public final class Addon {
    private Addon() {
    }

    /**
     * @param root       the folder of this branch
     * @param antimatter the folder of the edition of Antimatter, build/fabric for example
     * @param java       the JDK that this version of Minecraft needs
     * @return the finished jar
     */
    @SuppressWarnings("unchecked")
    public static Path build(Path root, Path antimatter, Path java) {
        Path about = antimatter.resolve("build/addon.json"), out = Tools.make(root.resolve("build")), libs = root.resolve("libs");
        Map<String, Object> own = Json.read(root.resolve("edition.json"));
        String edition = own.get("loader").equals("none") ? "standalone" : own.get("loader").toString();
        if (!Files.exists(about)) throw new IllegalStateException(about + " is missing. Build Antimatter first: ./gradlew " + edition + " in its folder, on the branch " + own.get("minecraft"));
        Map<String, Object> core = Json.read(about);
        if (!core.get("minecraft").equals(own.get("minecraft")) || !core.get("loader").equals(own.get("loader")))
            throw new IllegalStateException("That is Antimatter for " + core.get("minecraft") + " " + core.get("loader") + ", this needs " + own.get("minecraft") + " " + own.get("loader"));
        Tools tools = new Tools(java);
        List<Path> with = paths((List<String>) core.get("compile")), move = paths((List<String>) core.get("move")), api = Tools.files(libs, ".jar");

        Path classes = tools.javac(out.resolve("classes"), Stream.concat(with.stream(), api.stream()).toList(), Tools.files(root.resolve("src/main/java"), ".java"), core.get("java").toString());
        Path moved = out.resolve("moved");
        Tools.delete(moved);
        tools.java(move, "Move", core.get("classes"), classes, moved); // Antimatter's stand-ins for loader types have a package of ours
        if (Boolean.TRUE.equals(own.get("rename"))) moved = renamed(tools, core, out, moved, with, api);

        List<Path> folders = new ArrayList<>(List.of(moved, root.resolve("src/main/resources")));
        Path installer = root.resolve("src/installer/java"), manifest = root.resolve("manifest.txt"), file = out.resolve(own.get("jar").toString());
        if (Files.exists(installer)) folders.add(1, tools.javac(out.resolve("installer"), List.of(), Tools.files(installer, ".java"), "8"));
        try (Jar jar = new Jar(file)) {
            if (Files.exists(manifest)) jar.put("META-INF/MANIFEST.MF", Tools.bytes(manifest));
            folders.forEach(jar::folder);
        }
        return file;
    }

    /** The loader has names of its own for Minecraft: those that Antimatter's build has made. */
    @SuppressWarnings("unchecked")
    private static Path renamed(Tools tools, Map<String, Object> core, Path out, Path moved, List<Path> with, List<Path> api) {
        Path table = out.resolve("table.txt"), raw = out.resolve("classes-named.jar"), done = out.resolve("classes-running.jar"), to = out.resolve("running");
        tools.java(paths((List<String>) core.get("move")), "Strings", core.get("names"), moved, table);
        if (!Tools.read(table).isBlank()) throw new IllegalStateException("a class of Minecraft is looked up by its name: " + Tools.read(table));
        try (Jar jar = new Jar(raw)) {
            for (Path f : Tools.files(moved, ".class")) jar.put(Tools.name(moved, f), Tools.bytes(f));
        }
        Tools.delete(done);
        tools.java(paths((List<String>) core.get("remap")), "Remap", core.get("names"), raw, done, core.get("named"), with.subList(1, with.size()), api);
        Tools.delete(to);
        Jar.each(done, n -> true, (n, data) -> Tools.write(to.resolve(n), data));
        return to;
    }

    private static List<Path> paths(List<String> names) {
        return names.stream().map(Path::of).toList();
    }
}
