package rip.antimatter.shaders.pack;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Feature flags (iris.features.required, iris.features.optional): a pack names what it would use, and gets a macro
 * IRIS_FEATURE_NAME for each one that is there. A required one that is not there keeps the pack from loading, with a
 * message that names it.
 */
public final class PackFlags {
    /** What the renderer of 26.4.1 does. */
    public static final Set<String> HAVE = Set.of("SEPARATE_HARDWARE_SAMPLERS", "PER_BUFFER_BLENDING", "COMPUTE_SHADERS", "CUSTOM_IMAGES", "ENTITY_TRANSLUCENT", "SSBO",
            "HIGHER_SHADOWCOLOR", "BLOCK_EMISSION_ATTRIBUTE", "REVERSED_CULLING", "CAN_DISABLE_WEATHER", "TESSELLATION_SHADERS", "TESSELATION_SHADERS", "TEXTURE_FILTERING");

    /** Those that stand on compute programs, images and storage buffers: OpenGL 4.3. */
    public static final Set<String> COMPUTE = Set.of("COMPUTE_SHADERS", "CUSTOM_IMAGES", "SSBO");
    /** Those that only 26.4.1 has. */
    public static final Set<String> FINER = Set.of("TESSELLATION_SHADERS", "TESSELATION_SHADERS", "TEXTURE_FILTERING");
    /** What the renderer in use does (1.21.1 sets it when it knows the graphics card). */
    public static volatile Set<String> have = HAVE;

    private PackFlags() {
    }

    /** Before shaders.properties is read for good: the flags it asks for become macros for every file of the pack. */
    static void define(ShaderPack pack) throws IOException {
        for (String key : List.of("iris.features.optional", "iris.features.required")) {
            for (String flag : flags(pack.propertyFile("shaders/shaders.properties"), key)) {
                if (!have.contains(flag)) continue;
                pack.standard().put("IRIS_FEATURE_" + flag, "");
                pack.macros.put("IRIS_FEATURE_" + flag, "");
            }
        }
    }

    /** The required features that are missing here, empty for a pack that can run. */
    public static List<String> missing(ShaderPack pack) {
        List<String> out = new ArrayList<>(flags(pack.props, "iris.features.required"));
        out.removeAll(have);
        return out;
    }

    /**
     * The pack cannot do without compute programs: it says so, or steps its picture is made of (not only the setup or what
     * belongs to the shadows) run as compute programs with the options it has now.
     */
    public static boolean needsCompute(ShaderPack pack, String folder) throws IOException {
        for (String flag : flags(pack.props, "iris.features.required")) if (COMPUTE.contains(flag)) return true;
        for (String f : pack.src.list()) {
            if (!f.startsWith(folder + "/") || f.indexOf('/', folder.length() + 1) > 0 || !f.endsWith(".csh")) continue;
            String name = f.substring(folder.length() + 1, f.length() - 4);
            if (!name.startsWith("setup") && !name.startsWith("shadow") && name.matches("(?:begin|prepare|deferred|composite|final)\\d*(?:_[a-z])?") && pack.enabled(folder, name)) return true;
        }
        return false;
    }

    private static Set<String> flags(Map<String, String> props, String key) {
        String v = props.get(key);
        Set<String> out = new LinkedHashSet<>();
        if (v != null) for (String s : v.trim().split("\\s+")) if (!s.isEmpty()) out.add(s);
        return out;
    }

    private static final String[] DISTANT = {"UNKNOWN", "LEAVES", "STONE", "WOOD", "METAL", "DIRT", "LAVA", "DEEPSLATE", "SNOW", "SAND", "TERRACOTTA", "NETHER_STONE", "WATER", "GRASS", "AIR", "ILLUMINATED"};
    private static final String[] CATEGORIES = {"NONE", "TAIGA", "EXTREME_HILLS", "JUNGLE", "MESA", "PLAINS", "SAVANNA", "ICY", "THE_END", "BEACH", "FOREST", "OCEAN", "DESERT", "RIVER", "SWAMP", "MUSHROOM", "NETHER"};

    /** The materials of Distant Horizons: packs name them without asking whether it is there. */
    static void distant(Map<String, String> m) {
        for (int i = 0; i < DISTANT.length; i++) m.put("DH_BLOCK_" + DISTANT[i], String.valueOf(i));
    }

    /**
     * Macros of the documentation whose values never change: the material atlases are always bound, the materials of
     * Distant Horizons (packs name them without asking whether it is there), categories of biomes and kinds of
     * precipitation. BIOME_ constants are for custom uniforms only: no pack asks for them in GLSL, and many have
     * options with such names (BIOME_FOG) that they test with #ifdef.
     */
    static void constants(Map<String, String> m) {
        m.put("MC_NORMAL_MAP", "");
        m.put("MC_SPECULAR_MAP", "");
        distant(m);
        for (int i = 0; i < CATEGORIES.length; i++) m.put("CAT_" + CATEGORIES[i], String.valueOf(i));
        m.put("PPT_NONE", "0");
        m.put("PPT_RAIN", "1");
        m.put("PPT_SNOW", "2");
    }
}
