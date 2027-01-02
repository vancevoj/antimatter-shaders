package rip.antimatter.shaders.pack;

import rip.antimatter.shaders.fast.FastPack;
import rip.antimatter.shaders.glsl.Stage;
import rip.antimatter.shaders.pack.ShaderPack.Custom;
import rip.antimatter.shaders.pack.ShaderPack.Program;
import java.io.IOException;
import java.util.*;

/** A manifest selects the native graph before any compatibility stages are scanned. */
final class NativeReader {
    final ShaderPack host;
    final FastPack spec;
    final Options options;
    final int level;
    final boolean lights;
    /** shader, vanilla or off. */
    final String clouds;
    private final Map<String, String> defaults;
    private volatile NativeGraph graph;

    NativeReader(ShaderPack host, FastPack spec, String choices) throws IOException {
        this.host = host;
        this.spec = spec;
        options = host.options;
        host.warnings.addAll(spec.warnings);
        int selected = spec.defaultLevel < 0 ? spec.levels.size() / 2 : spec.defaultLevel;
        String preset = spec.levels.get(selected);
        options.all.put("QUALITY", new Options.Option("QUALITY", false, preset, spec.levels, "Select the rendering quality."));
        control("EXPOSURE", "Adjust overall brightness.", "0.8 0.9 1.0 1.1 1.2");
        control("WATER_CLARITY", "Set how far you can see through water.", "0.5 0.75 1.0 1.25 1.5");
        boolean vivid = spec.defines.containsKey("VIVID");
        if (!vivid) control("SOFTNESS", "Adjust shadow softness.", "0.4 0.54 0.68 0.82 0.96");
        control("HAZE", "Adjust haze in the distance, over Distant Land too.", "0.0 0.25 0.5 0.75 1.0 1.25 1.5 2.0");
        control("LAMP_STRENGTH", "Adjust colored light from nearby blocks.", "0.0 0.25 0.5 0.75 1.0");
        control("CLOUDS", "Choose the clouds in the sky. Vanilla also leaves room for the clouds of other mods.", "shader vanilla off");
        control("SHADOW_GRID", "Draw shadows in squares, this many along each edge of a block.", "off 8 16 32");
        // Keep old text settings and unsupported expressions out of native uniforms.
        options.load(choices);
        options.unknown.clear();
        options.chosen.entrySet().removeIf(e -> !options.all.get(e.getKey()).values.contains(e.getValue()));
        // Bind the saved values to this pack's frame block. Editing a slider
        // must not invalidate the executable for every material and pass.
        float[] levels = {
                value("EXPOSURE", 1), value("WATER_CLARITY", 1),
                vivid ? 0.4f : value("SOFTNESS", 0.68f), value("HAZE", 1)
        };
        float[] tint = {value("LAMP_STRENGTH", 0)};
        lights = tint[0] > 0 && !spec.lamps.isEmpty();
        Custom controls = new Custom(true, "vec4", "nativeControls", ignored -> levels, Arrays.toString(levels));
        host.custom.add(controls);
        if (lights)
            host.custom.add(new Custom(true, "float", "nativeTint", ignored -> tint, Float.toString(tint[0])));
        spec.defines.replace("EXPOSURE", "nativeControls.x");
        spec.defines.replace("WATER_CLARITY", "nativeControls.y");
        spec.defines.replace("SOFTNESS", vivid ? "0.4" : "nativeControls.z");
        spec.defines.replace("HAZE", "nativeControls.w");
        // the uniform is declared with the placed lamps' code: a pack that has no colours for lamps, as all did before 0.4.9, gets the number itself
        spec.defines.replace("LAMP_STRENGTH", lights ? "nativeTint" : Float.toString(tint[0]));
        // Packs without the choice, as older ones are, have clouds of their own when they bring a file for them.
        clouds = spec.defines.remove("CLOUDS") != null ? options.value("CLOUDS") : spec.clouds != null ? "shader" : "vanilla";
        if (clouds.equals("shader")) spec.defines.put("OWN_CLOUDS", "1");
        else spec.noise = false;
        if (spec.noise) NoiseVolume.start();
        if (spec.defines.remove("SHADOW_GRID") != null && !options.value("SHADOW_GRID").equals("off")) spec.defines.put("SHADOW_GRID", options.value("SHADOW_GRID"));
        level = spec.levels.indexOf(options.value("QUALITY"));
        var props = host.props;
        props.put("screen", String.join(" ", options.all.keySet()));
        props.put("screen.columns", "2");
        props.put("oldLighting", "false");
        props.put("vignette", "false");
        props.put("underwaterOverlay", "false");
        defaults = Map.copyOf(props);
    }

    private float value(String name, float fallback) throws IOException {
        String current = options.value(name);
        if (current == null) return fallback;
        try {
            float v = Float.parseFloat(current);
            if (!Float.isFinite(v) || v < 0 || (v == 0 && name.equals("WATER_CLARITY")))
                throw new NumberFormatException();
            return v;
        } catch (NumberFormatException ex) {
            throw new IOException("Invalid value for " + name);
        }
    }

    private void control(String key, String description, String choices) {
        String value = spec.defines.get(key);
        if (value != null) {
            List<String> allowed = new ArrayList<>(List.of(choices.split(" ")));
            if (!allowed.contains(value)) allowed.add(value);
            options.all.put(key, new Options.Option(key, false, value, List.copyOf(allowed), description));
        }
    }

    String folderFor(String dimension) {
        return switch (dimension) {
            case "minecraft:the_nether", "minecraft:the_end" -> "cavern";
            case "minecraft:overworld" -> "";
            default -> "custom";
        };
    }

    NativeGraph graph(String folder) throws IOException {
        NativeGraph current = graph;
        return current != null && current.info.folder.equals(folder) ? current : create(folder);
    }

    private synchronized NativeGraph create(String folder) throws IOException {
        if (graph == null || !graph.info.folder.equals(folder)) {
            if (graph != null) {
                host.props.clear();
                host.props.putAll(defaults);
            }
            graph = new NativeGraph(this, folder);
        }
        return graph;
    }

    PackInfo.Program binding(String name) {
        return graph == null ? null : graph.bindings.get(name);
    }

    Program program(String folder, String name) throws IOException {
        PackInfo.Program p = graph(folder).bindings.get(name);
        if (p == null) return null;
        return new Program(p.name, folder, p.sources.get(Stage.VERTEX), null, p.sources.get(Stage.FRAGMENT));
    }

    List<String> passes(String folder, String group) {
        return checked(folder).info.passes.getOrDefault(group, List.of()).stream().map(p -> p.name).toList();
    }

    private NativeGraph checked(String folder) {
        try {
            return graph(folder);
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    boolean has(String folder, String name) { return checked(folder).bindings.containsKey(name); }
    boolean enabled(String folder, String name) { return has(folder, name); }

    // The GL backend queries stage lines, render targets and constants together.
    // Preserve typed output bindings without encoding them in shader source.
    static final class Lines extends AbstractList<String> {
        final List<String> text;
        final int[] targets;
        final Map<String, String> constants;
        Lines(String source, int[] targets, Map<String, String> constants) {
            this.text = source.lines().toList();
            this.targets = targets;
            this.constants = constants;
        }
        @Override public String get(int index) { return text.get(index); }
        @Override public int size() { return text.size(); }
    }

    List<String> live(String source) {
        NativeGraph g = graph;
        if (g == null) return source.lines().toList();
        return g.lines.computeIfAbsent(source, key -> new Lines(key, g.outputs.get(key), g.info.consts));
    }

    IdMap ids(String kind) {
        IdMap map = new IdMap();
        if (kind.equals("entity") && NativeStages.VULKAN) map.entries.add(new IdMap.Entry(PackInfo.Shadow.SELF, "minecraft", "current_player", Map.of())); // 1.21.1: Pipeline.entityTag
        boolean items = kind.equals("item");
        if (!items && !kind.equals("block")) return map;
        spec.blocks.forEach((id, names) -> {
            if (items && id < 10) return;
            for (String key : names) {
                int at = key.indexOf(':');
                map.entries.add(new IdMap.Entry(id, at == -1 ? "minecraft" : key.substring(0, at),
                        key.substring(at + 1), Map.of()));
            }
        });
        return map;
    }
}
