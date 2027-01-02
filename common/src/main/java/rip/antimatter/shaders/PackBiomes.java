package rip.antimatter.shaders;

import java.util.Map;

/** The pre-flattening biome registry plus common aliases used in pack expressions. */
final class PackBiomes {
    private static final String[] CATEGORIES = {"NONE", "TAIGA", "EXTREME_HILLS", "JUNGLE", "MESA",
            "PLAINS", "SAVANNA", "ICY", "THE_END", "BEACH", "FOREST", "OCEAN", "DESERT", "RIVER", "SWAMP", "MUSHROOM", "NETHER"};
    private static final int[] KIND = {11,5,12,2,10,1,14,13,16,8,11,13,7,7,15,15,9,12,10,1,2,3,3,3,11,9,9,10,10,10,1,1,1,1,2,6,6,4,4,4};
    private static final String[] BASE = {
            "OCEAN", "PLAINS", "DESERT", "EXTREME_HILLS MOUNTAINS WINDSWEPT_HILLS", "FOREST", "TAIGA",
            "SWAMPLAND SWAMP", "RIVER", "HELL NETHER NETHER_WASTES", "SKY THE_END", "FROZEN_OCEAN", "FROZEN_RIVER",
            "ICE_FLATS ICE_PLAINS SNOWY_TUNDRA SNOWY_PLAINS", "ICE_MOUNTAINS SNOWY_MOUNTAINS", "MUSHROOM_ISLAND MUSHROOM_FIELDS",
            "MUSHROOM_ISLAND_SHORE MUSHROOM_FIELD_SHORE", "BEACHES BEACH", "DESERT_HILLS", "FOREST_HILLS WOODED_HILLS",
            "TAIGA_HILLS", "SMALLER_EXTREME_HILLS MOUNTAIN_EDGE", "JUNGLE", "JUNGLE_HILLS", "JUNGLE_EDGE SPARSE_JUNGLE",
            "DEEP_OCEAN", "STONE_BEACH STONE_SHORE STONY_SHORE", "COLD_BEACH SNOWY_BEACH", "BIRCH_FOREST", "BIRCH_FOREST_HILLS",
            "ROOFED_FOREST DARK_FOREST", "TAIGA_COLD COLD_TAIGA SNOWY_TAIGA", "TAIGA_COLD_HILLS COLD_TAIGA_HILLS SNOWY_TAIGA_HILLS",
            "REDWOOD_TAIGA MEGA_TAIGA GIANT_TREE_TAIGA OLD_GROWTH_PINE_TAIGA", "REDWOOD_TAIGA_HILLS MEGA_TAIGA_HILLS GIANT_TREE_TAIGA_HILLS",
            "EXTREME_HILLS_WITH_TREES WOODED_MOUNTAINS WINDSWEPT_FOREST", "SAVANNA", "SAVANNA_ROCK SAVANNA_PLATEAU", "MESA BADLANDS",
            "MESA_ROCK WOODED_BADLANDS_PLATEAU WOODED_BADLANDS", "MESA_CLEAR_ROCK BADLANDS_PLATEAU"
    };
    private static final int[] CHANGED = {1,2,3,4,5,6,12,21,23,27,28,29,30,32,33,34,35,36,37,38,39};
    private static final String[] ALIASES = {
            "SUNFLOWER_PLAINS", "DESERT_LAKES", "GRAVELLY_MOUNTAINS WINDSWEPT_GRAVELLY_HILLS", "FLOWER_FOREST",
            "TAIGA_MOUNTAINS", "SWAMP_HILLS", "ICE_SPIKES", "MODIFIED_JUNGLE", "MODIFIED_JUNGLE_EDGE",
            "TALL_BIRCH_FOREST OLD_GROWTH_BIRCH_FOREST", "TALL_BIRCH_HILLS", "DARK_FOREST_HILLS", "SNOWY_TAIGA_MOUNTAINS",
            "GIANT_SPRUCE_TAIGA OLD_GROWTH_SPRUCE_TAIGA", "GIANT_SPRUCE_TAIGA_HILLS", "MODIFIED_GRAVELLY_MOUNTAINS",
            "SHATTERED_SAVANNA WINDSWEPT_SAVANNA", "SHATTERED_SAVANNA_PLATEAU", "ERODED_BADLANDS",
            "MODIFIED_WOODED_BADLANDS_PLATEAU", "MODIFIED_BADLANDS_PLATEAU"
    };

    static void flags(Map<String,String> flags) {
        for (int i = 0; i < CATEGORIES.length; i++) flags.put("CAT_" + CATEGORIES[i], String.valueOf(i));
        flags.put("PPT_NONE", "0");
        flags.put("PPT_RAIN", "1");
        flags.put("PPT_SNOW", "2");
    }

    static int category(int id) {
        if (id >= 128) {
            for (int base : CHANGED) if (id == 128 + base) return KIND[base];
            return 0;
        }
        return id >= 0 && id < KIND.length ? KIND[id] : 0;
    }

    static void constants(PackUniforms values, int version) {
        for (int i = 0; i < BASE.length; i++) {
            for (String name : BASE[i].split(" ")) values.set("BIOME_" + name, i);
        }
        for (int i = 0; i < CHANGED.length; i++) {
            int n = CHANGED[i];
            values.set("BIOME_MUTATED_" + BASE[n].split(" ")[0], 128 + n);
            for (String alias : ALIASES[i].split(" ")) values.set("BIOME_" + alias, 128 + n);
        }
        if (version >= 10900) {
            values.set("BIOME_VOID", 127);
            values.set("BIOME_THE_VOID", 127);
        }
    }

    private PackBiomes() {}
}
