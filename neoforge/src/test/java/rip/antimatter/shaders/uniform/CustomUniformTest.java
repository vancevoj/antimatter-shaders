package rip.antimatter.shaders.uniform;

import rip.antimatter.shaders.pack.PackSource;
import rip.antimatter.shaders.pack.ShaderPack;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class CustomUniformTest {
    private final FrameState state = new FrameState();
    private final int[] ints = new int[4];
    private final float[] floats = new float[16];

    private Uniforms load(String properties) throws Exception {
        var files = new PackSource.Memory("test", Map.of("shaders/shaders.properties", properties));
        var pack = ShaderPack.load(files, ShaderPack.standardMacros(450, 450, "Mesa", "llvmpipe", Set.of()), null);
        return new Uniforms(pack, state);
    }

    private float read(Uniforms u, String name) {
        Uniforms.Source source = u.find(name);
        source.read(state, floats, ints);
        return source.kind() == 1 ? ints[0] : floats[0];
    }

    @Test
    void readsTheCurrentRegistryAndReusesTypedDestinations() throws Exception {
        var u = load("""
                variable.int.amount = rainStrength * 4
                uniform.bool.rainy = amount
                uniform.int.region = BIOME_FOREST
                uniform.int.category = CAT_FOREST
                uniform.int.weather = PPT_SNOW
                uniform.int.unknown = CAT_MISSING
                uniform.float.total = amount + category + weather
                """);
        state.rain = 0.75f;
        state.biomeIds.put("FOREST", 42);
        u.evaluate();
        assertNull(u.find("amount"));
        assertEquals(1f, read(u, "rainy"));
        assertEquals(42f, read(u, "region"));
        assertEquals(-1f, read(u, "unknown"));
        assertEquals(15f, read(u, "total"));

        state.biomeIds.clear();
        state.rain = 0.125f;
        u.evaluate();
        assertEquals(-1f, read(u, "region"));
        assertEquals(0f, read(u, "rainy"));
        assertEquals(12f, read(u, "total"));
        state.biomeIds.put("FOREST", 20);
        u.evaluate();
        assertEquals(20f, read(u, "region"));
    }

    @Test
    void shadowingAndForwardReferencesKeepFileOrder() throws Exception {
        var u = load("""
                uniform.float.before = worldTime + 1
                uniform.float.next = later + 2
                variable.int.later = 3.6
                uniform.int.worldTime = worldTime + 5
                uniform.float.after = worldTime + 1
                """);
        state.worldTime = 20;
        assertEquals(0f, read(u, "worldTime"));
        u.evaluate();
        assertEquals(21f, read(u, "before"));
        assertEquals(2f, read(u, "next"));
        assertEquals(26f, read(u, "after"));

        state.worldTime = 100;
        u.evaluate();
        assertEquals(26f, read(u, "before")); // previous custom value is now available
        assertEquals(5f, read(u, "next"));
        assertEquals(31f, read(u, "after"));
    }

    @Test
    void optionsStandForTheirValues() throws Exception {
        var files = new PackSource.Memory("test", Map.of("shaders/final.fsh", "#define FOG 2 // [0 1 2 3 4]\n#define LOW -10 // [-20 -10]\n#define BASE FOG\nvoid main() {}\n", "shaders/shaders.properties", """
                #define HALF 128
                uniform.float.density = 10.0 / (FOG + rainStrength)
                uniform.float.low = exp2(LOW) * 1024 -LOW
                uniform.float.half = -HALF
                variable.float.own = 7
                uniform.float.sum = own + HALF
                """));
        var u = new Uniforms(ShaderPack.load(files, ShaderPack.standardMacros(450, 450, "Mesa", "llvmpipe", Set.of()), "FOG=4\n"), state);
        state.rain = 1;
        u.evaluate();
        assertEquals(2f, read(u, "density"));
        assertEquals(11f, read(u, "low"));
        assertEquals(-128f, read(u, "half"));
        assertEquals(135f, read(u, "sum"));
    }
}
