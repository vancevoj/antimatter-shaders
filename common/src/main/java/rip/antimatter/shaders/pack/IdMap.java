package rip.antimatter.shaders.pack;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * A pack's id mapping file (shaders/block.properties, item.properties, entity.properties; published shaders.txt "Block
 * ID mapping"): {@code <kind>.<id>=<entry> <entry> ...}, preprocessed with the pack's macros. An entry is
 * {@code [namespace:]name[:property=value[,value...]]...}; numeric legacy ids are skipped. Pure data: resolving names
 * against the game's registries happens in {@code render.Ids}.
 */
public final class IdMap {
    /** One entry: the id it maps to, the registry name, and per property the allowed values (empty: any state). */
    public record Entry(int id, String namespace, String path, Map<String, List<String>> properties) {
        public String name() {
            return namespace + ":" + path;
        }
    }

    /** Entries in file order (lines in file order, entries in line order): the first entry that matches wins. */
    public final List<Entry> entries = new ArrayList<>();
    public final List<String> warnings = new ArrayList<>();
    /**
     * block.properties {@code layer.<solid|cutout|cutout_mipped|translucent>=<entry> ...}: the chunk layer the pack draws
     * these blocks in. The entry's id is the layer code (1 solid, 2 cutout_mipped, 3 cutout, 4 translucent, as
     * Antimatter's ShaderBridge.LAYER_*).
     */
    public final List<Entry> layers = new ArrayList<>();

    /** A layer name of {@code layer.*}, as its code, or 0. */
    static int layerCode(String name) {
        return switch (name.trim().toLowerCase(Locale.ROOT)) {
            case "solid" -> 1;
            case "cutout_mipped" -> 2;
            case "cutout" -> 3;
            case "translucent" -> 4;
            default -> 0;
        };
    }

    /** Reads {@code shaders/<kind>.properties} of a pack ({@code kind}: block, item or entity); empty when missing. */
    public static IdMap load(ShaderPack pack, String kind) throws IOException {
        if (pack.nativeReader != null) return pack.nativeReader.ids(kind);
        return parse(pack.propertyFile("shaders/" + kind + ".properties"), kind);
    }

    /** Builds the map from already preprocessed keys and values. */
    public static IdMap parse(Map<String, String> props, String kind) {
        IdMap m = new IdMap();
        String prefix = kind + ".";
        for (Map.Entry<String, String> e : props.entrySet()) {
            String k = e.getKey();
            if (kind.equals("block") && k.startsWith("layer.")) {
                int code = layerCode(k.substring("layer.".length()));
                if (code == 0) {
                    m.warnings.add("unknown layer " + k);
                    continue;
                }
                for (String tok : e.getValue().trim().split("\\s+")) {
                    Entry en = tok.isEmpty() ? null : entry(code, tok);
                    if (en != null) {
                        m.layers.add(en);
                    }
                }
                continue;
            }
            if (!k.startsWith(prefix)) {
                continue;
            }
            int id;
            try {
                id = Integer.parseInt(k.substring(prefix.length()).trim());
            } catch (NumberFormatException ex) {
                continue; // layer.* and other keys
            }
            for (String tok : e.getValue().trim().split("\\s+")) {
                if (tok.isEmpty()) {
                    continue;
                }
                Entry en = entry(id, tok);
                if (en != null) {
                    m.entries.add(en);
                }
            }
        }
        return m;
    }

    /** One entry, or null for a legacy numeric id or something unreadable. */
    static Entry entry(int id, String tok) {
        String[] parts = tok.split(":");
        List<String> names = new ArrayList<>();
        Map<String, List<String>> props = new LinkedHashMap<>();
        for (String p : parts) {
            int eq = p.indexOf('=');
            if (eq >= 0) {
                List<String> values = new ArrayList<>();
                for (String v : p.substring(eq + 1).split(",")) {
                    if (!v.isEmpty()) {
                        values.add(v.toLowerCase(Locale.ROOT));
                    }
                }
                props.put(p.substring(0, eq).toLowerCase(Locale.ROOT), values);
            } else if (props.isEmpty()) {
                names.add(p);
            } else {
                return null; // a name after a property: not the format
            }
        }
        String ns;
        String path;
        if (names.size() == 1) {
            ns = "minecraft";
            path = names.get(0);
        } else if (names.size() == 2) {
            ns = names.get(0);
            path = names.get(1);
        } else {
            return null;
        }
        if (path.isEmpty() || path.chars().allMatch(Character::isDigit)) {
            return null; // legacy numeric ids (pre-1.13 packs)
        }
        return new Entry(id, ns.toLowerCase(Locale.ROOT), path.toLowerCase(Locale.ROOT), props);
    }
}
