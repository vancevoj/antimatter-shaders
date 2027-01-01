package rip.antimatter.shaders.pack;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ShadowLimitTest {
    private static final ShadowLimit MID = new ShadowLimit("auto", 50, 64, "test");

    @Test
    void literalConstsAreRewritten() {
        String src = "  const int shadowMapResolution = 2048; //[512 1024 2048 4096]\n"
                + "  const float shadowDistance = 256.0; //[128.0 256.0]\n"
                + "const int shadowMapResolutionM = 7;\n";
        String out = MID.apply(src);
        assertTrue(out.contains("const int shadowMapResolution = 1024; //[512 1024 2048 4096]"), out);
        assertTrue(out.contains("const float shadowDistance = 64.0; //[128.0 256.0]"), out);
        assertTrue(out.contains("shadowMapResolutionM = 7;"), out);
        assertEquals(src.split("\n", -1).length, out.split("\n", -1).length);
    }

    @Test
    void shorterDistancesSmallMapsAndMacrosStay() {
        assertEquals("const float shadowDistance = 48.0;", MID.apply("const float shadowDistance = 48.0;"));
        // never under 512 px unless the pack is already smaller
        assertEquals("const int shadowMapResolution = 512;", MID.apply("const int shadowMapResolution = 768;"));
        assertEquals("const int shadowMapResolution = 256;", MID.apply("const int shadowMapResolution = 256;"));
        assertEquals("const int shadowMapResolution = SHADOW_RES;", MID.apply("const int shadowMapResolution = SHADOW_RES;"));
        assertEquals("const float shadowDistance = 96.0f;", new ShadowLimit("75", 75, 96, "t").apply("const float shadowDistance = 96.0f;"));
        assertEquals("const int shadowMapResolution = 2304;", new ShadowLimit("75", 75, 96, "t").apply("const int shadowMapResolution = 3072;"));
        String any = "const int shadowMapResolution = 4096;";
        assertSame(any, ShadowLimit.NONE.apply(any));
    }

    @Test
    void sameEffectIgnoresTheReason() {
        assertTrue(MID.sameAs(new ShadowLimit("50", 50, 64, "chosen")));
        assertFalse(MID.sameAs(ShadowLimit.NONE));
        assertTrue(ShadowLimit.NONE.sameAs(new ShadowLimit("auto", 100, 0, "discrete graphics")));
        assertEquals("Shadow quality: auto 50% 64 blocks (test)", MID.line());
    }

    @Test
    void theExpandedSourceAndTheConstsAgree() throws Exception {
        Map<String, String> f = new LinkedHashMap<>();
        f.put("shaders/lib/settings.glsl", "const int shadowMapResolution = 2048; //[1024 2048 4096]\nconst float shadowDistance = 192.0;\n");
        f.put("shaders/shadow.fsh", "#include \"/lib/settings.glsl\"\nvoid main(){}\n");
        ShaderPack p = ShaderPack.load(new PackSource.Memory("t", f),
                ShaderPack.standardMacros(450, 450, "Mesa", "llvmpipe", java.util.Set.of()), "shadowMapResolution=4096\n");
        p.shadowLimit = MID;
        Map<String, String> consts = ShaderPack.constDirectives(p.live(p.expand("shaders/shadow.fsh")));
        assertEquals("2048", consts.get("shadowMapResolution")); // the player's 4096, then 50%
        assertEquals("64.0", consts.get("shadowDistance"));
        // the option menu still shows the pack's own values
        assertEquals("4096", p.options.value("shadowMapResolution"));
    }
}
