package rip.antimatter.shaders.pack;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/** The packs inside the add-on: there without any file, read as native packs, and the player's own of the same name goes first. */
class BuiltInTest {
    private static final Map<String, String> MACROS = ShaderPack.standardMacros(460, 460, "", "", Set.of());

    @Test
    void bothComeFirstAndLoadFromAnEmptyFolder() throws Exception {
        Path dir = Files.createTempDirectory("packs");
        List<String> names = BuiltIn.with(List.of("BSL.zip"));
        assertEquals(List.of("Antimatter Cinema", "Antimatter Vivid", "BSL.zip"), names);
        for (String name : names.subList(0, 2)) {
            assertTrue(BuiltIn.exists(dir, name));
            assertTrue(BuiltIn.ours(dir, name));
            assertFalse(BuiltIn.mark(name).startsWith("0 "));
            try (PackSource src = BuiltIn.open(dir, name)) {
                assertNotNull(src, name);
                assertTrue(ShaderPack.load(src, MACROS, null).nativeFormat(), name);
            }
        }
        assertFalse(BuiltIn.exists(dir, "BSL.zip"));
        assertNull(PackSource.open(dir.resolve("BSL")));
    }

    /** Lamps have the colour their flame has, standing and in the hand, in both packs. */
    @Test
    void lampsAreInTheGroupOfTheirFlame() throws Exception {
        Map<String, Integer> flames = Map.ofEntries(Map.entry("torch", 10), Map.entry("wall_torch", 10), Map.entry("lava_cauldron", 11), Map.entry("soul_torch", 12),
                Map.entry("sea_lantern", 13), Map.entry("redstone_torch", 14), Map.entry("copper_torch", 16), Map.entry("copper_wall_torch", 16), Map.entry("copper_bulb", 10),
                Map.entry("oxidized_copper_bulb", 17), Map.entry("waxed_weathered_copper_bulb", 17), Map.entry("blue_candle_cake", 19), Map.entry("lime_candle_cake", 16));
        for (String name : List.of("Antimatter Cinema", "Antimatter Vivid")) {
            try (PackSource src = BuiltIn.open(Path.of("nowhere"), name)) {
                ShaderPack p = ShaderPack.load(src, MACROS, null);
                Map<String, Integer> blocks = groups(p, "block"), items = groups(p, "item");
                flames.forEach((block, group) -> assertEquals(group, blocks.get(block), name + ", " + block));
                for (String wax : List.of("", "waxed_")) for (String rust : List.of("", "exposed_", "weathered_", "oxidized_")) {
                    assertEquals(16, blocks.get(wax + rust + "copper_lantern"));
                    assertEquals(16, items.get(wax + rust + "copper_lantern"));
                }
                assertEquals(16, items.get("copper_torch"));
            }
        }
    }

    private static Map<String, Integer> groups(ShaderPack p, String kind) throws Exception {
        Map<String, Integer> out = new java.util.HashMap<>();
        for (IdMap.Entry e : IdMap.load(p, kind).entries) assertNull(out.put(e.path(), e.id()), e.path() + " is there twice");
        return out;
    }

    @Test
    void thePlayersOwnPackOfTheSameNameGoesFirst() throws Exception {
        assertEquals(List.of("Antimatter Vivid", "Antimatter Cinema.zip"), BuiltIn.with(List.of("Antimatter Cinema.zip")));
        Path dir = Files.createTempDirectory("packs");
        Files.createDirectories(dir.resolve("Antimatter Vivid/shaders"));
        Files.writeString(dir.resolve("Antimatter Vivid/shaders/final.fsh"), "#version 120\nvoid main(){ gl_FragData[0]=vec4(1.0); }\n");
        assertFalse(BuiltIn.ours(dir, "Antimatter Vivid"));
        try (PackSource src = BuiltIn.open(dir, "Antimatter Vivid")) {
            assertEquals(List.of("shaders/final.fsh"), src.list());
        }
    }
}
