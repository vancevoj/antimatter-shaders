package antimatter.build;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/** Builds a Java 8 shader add-on against the matching client. */
public final class Addon {
    private Addon() {}

    @SuppressWarnings("unchecked")
    public static Path build(Path root, Path host, Path jdk) {
        Map<String, Object> edition = Json.read(root.resolve("edition.json"));
        Path description = host.resolve("build/addon.json");
        if (!Files.isRegularFile(description))
            throw new IllegalStateException("Build the matching Antimatter edition first. Missing " + description);
        Map<String, Object> core = Json.read(description);
        for (String key : List.of("minecraft", "loader", "java")) {
            if (!edition.get(key).equals(core.get(key))) throw new IllegalArgumentException("Wrong Antimatter " + key
                    + ". Expected " + edition.get(key) + ", found " + core.get(key));
        }

        Tools tools = new Tools(jdk);
        Path out = Tools.make(root.resolve("build"));
        List<Path> cp = ((List<String>) core.get("compile")).stream().map(Path::of).toList();
        if (cp.isEmpty() || !Files.isRegularFile(cp.get(0).resolve("ee/vance/antimatter/shading/Pack.class")))
            throw new IllegalStateException("Rebuild the Antimatter client before compiling its shaders");
        Path classes = tools.javac(out.resolve("classes"), cp, Tools.files(root.resolve("src/main/java"), ".java"), "8");
        Path installer = root.resolve("src/installer/java");
        Path file = out.resolve(edition.get("jar").toString());
        try (Jar jar = new Jar(file)) {
            jar.put("META-INF/MANIFEST.MF", Tools.bytes(root.resolve("manifest.txt")));
            jar.folder(classes);
            if (Files.isDirectory(installer)) jar.folder(tools.javac(out.resolve("installer"), List.of(), Tools.files(installer, ".java"), "8"));
            jar.folder(root.resolve("src/main/resources"));
        }
        return file;
    }
}
