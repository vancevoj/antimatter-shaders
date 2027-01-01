package rip.antimatter.shaders.plain;

import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class OthersTest {
    @Test
    void stepsAsideOnlyNextToModsThatDrawTheWorld() {
        assertNull(Others.find(null));
        assertNull(Others.find(Set.of("minecraft", "antimatter", "antimatter_shaders", "lithium", "sodium_extra_lookalike")));
        assertEquals("Sodium", Others.find(Set.of("minecraft", "sodium")));
        assertEquals("Sodium", Others.find(Set.of("nvidium", "sodium", "iris")));
        assertEquals("Embeddium", Others.find(Set.of("embeddium", "lithium")));
    }
}
