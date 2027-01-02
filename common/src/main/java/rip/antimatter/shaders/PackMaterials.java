package rip.antimatter.shaders;

import rip.antimatter.shaders.pack.IdMap;
import rip.antimatter.shaders.pack.LegacyIds;
import rip.antimatter.shaders.pack.ShaderPack;
import java.io.IOException;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** The legacy terrain stream identifies a sprite by UV. Match atlas rectangles
 * once at stitch or pack change, never by reading pixels back from the GPU. */
final class PackMaterials {
    private final Map<String,Integer> blocks = new HashMap<>(), items = new HashMap<>();
    private int width, height;
    private int[] table;
    private String lastItem;
    private int lastNumber, held;

    PackMaterials(ShaderPack pack) throws IOException {
        names(IdMap.load(pack, "block"), blocks);
        names(IdMap.load(pack, "item"), items);
    }

    private static void names(IdMap map, Map<String,Integer> to) {
        for (IdMap.Entry e : map.entries) {
            String name = e.namespace.equals("minecraft") ? e.path : e.name();
            List<String> data = e.properties.get("metadata");
            if (data != null) for (String meta : data) to.put(name + ":" + meta, e.id);
            if (e.properties.isEmpty()) to.put(name, e.id);
            else to.putIfAbsent(name, e.id);
        }
    }

    int item(String name, int id) {
        if (name == null) return -1;
        if (name.equals(lastItem) && id == lastNumber) return held;
        lastItem = name;
        lastNumber = id;
        String shortName = name.startsWith("minecraft:") ? name.substring(10) : name;
        Integer replacement = items.get(shortName);
        if (replacement == null) replacement = items.get(String.valueOf(id));
        if (replacement == null) replacement = blocks.get(shortName);
        held = replacement == null ? id : replacement;
        return held;
    }

    private static String plain(String name) {
        if (name.startsWith("minecraft:")) name = name.substring(10);
        if (name.startsWith("blocks/")) name = name.substring(7);
        return name;
    }

    private static String block(String s) {
        if (s.startsWith("water_")) return "water";
        if (s.startsWith("lava_")) return "lava";
        if (s.startsWith("leaves_")) return s.contains("acacia") || s.contains("big_oak") ? "leaves2" : "leaves";
        if (s.startsWith("log_")) return s.contains("acacia") || s.contains("big_oak") ? "log2" : "log";
        if (s.startsWith("planks_")) return "planks";
        if (s.startsWith("double_plant_")) return "double_plant";
        if (s.startsWith("flower_")) return s.equals("flower_dandelion") ? "yellow_flower" : "red_flower";
        if (s.equals("fern")) return "tallgrass";
        if (s.startsWith("torch_")) return "torch";
        if (s.startsWith("grass_")) return "grass";
        if (s.startsWith("fire_")) return "fire";
        if (s.startsWith("wheat_")) return "wheat";
        if (s.startsWith("carrots_")) return "carrots";
        if (s.startsWith("potatoes_")) return "potatoes";
        if (s.startsWith("sapling_")) return "sapling";
        if (s.equals("ice_packed")) return "packed_ice";
        if (s.startsWith("stone_") && !s.endsWith("ore")) return "stone";
        return s;
    }

    private static int number(String name) {
        switch (name) {
            case "grass": return 2;
            case "planks": return 5;
            case "sapling": return 6;
            case "water": return 9;
            case "lava": return 11;
            case "log": return 17;
            case "leaves": return 18;
            case "tallgrass": return 31;
            case "deadbush": return 32;
            case "yellow_flower": return 37;
            case "red_flower": return 38;
            case "reeds": return 83;
            case "waterlily": return 111;
            case "leaves2": return 161;
            case "log2": return 162;
            case "double_plant": return 175;
            default: return LegacyIds.BLOCKS.getOrDefault(name, 1);
        }
    }

    int resolve(String raw) {
        String s = plain(raw.toLowerCase(Locale.ROOT));
        String name = block(s);
        int id = number(name);
        int meta = s.equals("tallgrass") || s.contains("spruce") || s.contains("big_oak") ? 1
                : s.equals("fern") || s.contains("birch") ? 2 : s.contains("jungle") ? 3 : 0;
        Integer value = blocks.get(name + ":" + meta);
        if (value == null) value = blocks.get(id + ":" + meta);
        if (value == null) value = blocks.get(s);
        if (value == null) value = blocks.get(name);
        if (value == null) value = blocks.get(String.valueOf(id));
        if (value == null && (id == 9 || id == 11)) value = blocks.get(String.valueOf(id - 1));
        int type = id == 9 || id == 11 ? 1
                : id == 31 || id == 37 || id == 38 || id == 6 || id == 32 || id == 175 ? 2 : 0;
        return ((value == null ? id : value) & 65535) | (type << 16);
    }

    void stitch(Map<String,float[]> regions, int pixelsX, int pixelsY) {
        width = Math.min(2048, (pixelsX + 3) / 4);
        height = Math.min(2048, (pixelsY + 3) / 4);
        table = new int[width * height];
        for (Map.Entry<String,float[]> e : regions.entrySet()) {
            float[] uv = e.getValue();
            int x = Math.round(uv[0] * width), y = Math.round(uv[1] * height);
            int x1 = Math.round(uv[2] * width), y1 = Math.round(uv[3] * height);
            if (x < 0 || y < 0 || x1 > width || y1 > height || x >= x1 || y >= y1) continue;
            int value = resolve(e.getKey());
            for (; y < y1; y++) Arrays.fill(table, y * width + x, y * width + x1, value);
        }
    }

    int lookup(float u, float v) {
        int x = (int)(u * width), y = (int)(v * height);
        return x < 0 || y < 0 || x >= width || y >= height ? 0 : table[y * width + x];
    }
}
