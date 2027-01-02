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
 * {@code [namespace:]name[:property=value[,value...]]...}; legacy numbers can also have a metadata list. PackMaterials
 * resolves these entries against the stitched block atlas.
 */
public final class IdMap {
    /** One entry: the id it maps to, the registry name, and per property the allowed values (empty: any state). */
    public static final class Entry {
        public final int id;
        public final String namespace;
        public final String path;
        public final Map<String, List<String>> properties;

        public Entry(int id, String namespace, String path, Map<String, List<String>> properties) {
            this.id = id;
            this.namespace = namespace;
            this.path = path;
            this.properties = properties;
        }

        public int id() { return id; }
        public String namespace() { return namespace; }
        public String path() { return path; }
        public Map<String, List<String>> properties() { return properties; }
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
        switch (name.trim().toLowerCase(Locale.ROOT)) {
            case "solid": return 1;
            case "cutout_mipped": return 2;
            case "cutout": return 3;
            case "translucent": return 4;
            default: return 0;
        }
    }

    /** Reads {@code shaders/<kind>.properties} of a pack ({@code kind}: block, item or entity); empty when missing. */
    public static IdMap load(ShaderPack pack, String kind) throws IOException {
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
        // The old format also accepts a numeric block and a metadata value,
        // for example a colour or a particular wood species.
        if (names.size() >= 2 && names.get(names.size() - 1).matches("[0-9]+(,[0-9]+)*")
                && !names.get(0).equals("minecraft")) {
            String data = names.remove(names.size() - 1);
            props.put("metadata", java.util.Arrays.asList(data.split(",")));
        }
        if (names.size() == 1) {
            ns = "minecraft";
            path = names.get(0);
        } else if (names.size() == 2) {
            ns = names.get(0);
            path = names.get(1);
        } else {
            return null;
        }
        if (path.isEmpty()) return null;
        return new Entry(id, ns.toLowerCase(Locale.ROOT), path.toLowerCase(Locale.ROOT), props);
    }
}
