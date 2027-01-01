package rip.antimatter.shaders.pack;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class IdMapTest {
    @Test
    void entriesInFileOrder() {
        Map<String, String> p = new LinkedHashMap<>();
        p.put("block.10009", "oak_leaves:waterlogged=false minecraft:birch_leaves:waterlogged=false,true");
        p.put("block.32000", "water flowing_water 9");
        p.put("block.60000", "immersiveengineering:hemp:growth=bottom0");
        p.put("layer.translucent", "glass");
        p.put("item.5000", "diamond_sword");
        IdMap m = IdMap.parse(p, "block");
        assertEquals(5, m.entries.size()); // the legacy numeric id 9 is skipped, layer.* is not an id
        IdMap.Entry a = m.entries.get(0);
        assertEquals(10009, a.id());
        assertEquals("minecraft:oak_leaves", a.name());
        assertEquals(Map.of("waterlogged", List.of("false")), a.properties());
        IdMap.Entry b = m.entries.get(1);
        assertEquals("minecraft:birch_leaves", b.name());
        assertEquals(List.of("false", "true"), b.properties().get("waterlogged"));
        assertEquals("minecraft:water", m.entries.get(2).name());
        assertTrue(m.entries.get(2).properties().isEmpty());
        IdMap.Entry e = m.entries.get(4);
        assertEquals(60000, e.id());
        assertEquals("immersiveengineering:hemp", e.name());
        assertEquals(List.of("bottom0"), e.properties().get("growth"));
        IdMap items = IdMap.parse(p, "item");
        assertEquals(1, items.entries.size());
        assertEquals(5000, items.entries.get(0).id());
        // layer.* goes to its own list, by layer code
        assertEquals(1, m.layers.size());
        assertEquals("minecraft:glass", m.layers.get(0).name());
        assertEquals(4, m.layers.get(0).id());
        assertTrue(items.layers.isEmpty());
    }

    @Test
    void layerOverrides() {
        Map<String, String> p = new LinkedHashMap<>();
        p.put("layer.translucent", "glass glass_pane beacon");
        p.put("layer.cutout", "minecraft:grass_block:snowy=false");
        p.put("layer.solid", "oak_leaves");
        p.put("layer.cutout_mipped", "vine");
        p.put("layer.bogus", "stone");
        IdMap m = IdMap.parse(p, "block");
        assertTrue(m.entries.isEmpty());
        assertEquals(6, m.layers.size());
        assertEquals(List.of(4, 4, 4, 3, 1, 2), m.layers.stream().map(IdMap.Entry::id).toList());
        assertEquals(List.of("false"), m.layers.get(3).properties().get("snowy"));
        assertEquals(1, m.warnings.size());
    }
}
