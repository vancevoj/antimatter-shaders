package ee.vance.amshaders.render;

import ee.vance.amshaders.pack.PackSource;
import ee.vance.amshaders.pack.ShaderPack;
import ee.vance.antimatter.gpu.PortableGlsl;
import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static ee.vance.antimatter.gpu.PortableGlsl.Stage.FRAGMENT;
import static ee.vance.antimatter.gpu.PortableGlsl.Stage.VERTEX;
import static org.junit.jupiter.api.Assertions.*;

class DhCompositeTest {
    private static boolean supports(Map<String, String> files) throws IOException {
        ShaderPack pack = ShaderPack.load(new PackSource.Memory("test", files),
                Map.of("DISTANT_HORIZONS", ""), "");
        return DhTerrain.supported(pack, "minecraft:overworld");
    }

    @Test
    void directTerrainNeedsTwoCompleteProgramsAndNoDistantShadows() throws IOException {
        Map<String, String> files = new HashMap<>();
        for (String role : new String[]{"dh_terrain", "dh_water"}) {
            for (String stage : new String[]{"fsh", "vsh"}) {
                files.put("shaders/world0/" + role + "." + stage, "void main() {}");
            }
        }
        String properties = "shaders/shaders.properties";
        assertFalse(supports(files));
        files.put(properties, "dhShadow.enabled=true");
        assertFalse(supports(files));
        files.put(properties, "dhShadow.enabled=false\nprogram.world0/dh_water.enabled=false");
        assertFalse(supports(files));
        files.put(properties, "dhShadow.enabled=false");
        assertTrue(supports(files));
        files.put("shaders/world1/dh_water.fsh", files.remove("shaders/world0/dh_water.fsh"));
        assertFalse(supports(files));
    }

    @Test
    void alternatingMarkerUsesOneSecondIntervals() {
        assertTrue(DhComposite.marker(999_999_999L));
        assertFalse(DhComposite.marker(1_000_000_000L));
        assertTrue(DhComposite.marker(2_000_000_000L));
    }

    @Test
    void probeSeparatesClearDepthAndOcclusionFromMissingColor() {
        var color = java.nio.ByteBuffer.wrap(new byte[]{1,0,0,0, 0,0,0,1, 0,0,0,0, 0,0,0,1});
        var dh = java.nio.FloatBuffer.wrap(new float[]{0.3f, 0.5f, 0.1f, 1f});
        var main = java.nio.FloatBuffer.wrap(new float[]{0.98f, 0.8f, 1f, 1f});
        var sky = java.nio.FloatBuffer.wrap(new float[]{0.98f, 0.98f, 1f, 1f});
        assertEquals("pixels=4, DH depth=3, RGB=1, alpha=2, sky=3, far=2, overlap=2, skyVisible=1",
                DhLayerProbe.counts(4, 1, 4, 1, color, dh, main, sky));
    }

    @Test
    void finiteSkyLeavesUnchangedPixelsAndRejectsForegroundIncludingHand() {
        var color = java.nio.ByteBuffer.wrap(new byte[]{0,0,0,1});
        var dh = java.nio.FloatBuffer.wrap(new float[]{0.9f});
        var sky = java.nio.FloatBuffer.wrap(new float[]{0.999f, 0.999f, 0.999f, 0.999f});
        var opaque = java.nio.FloatBuffer.wrap(new float[]{0.999f, 0.998f, 0.999f, 0.55f});
        assertEquals("pixels=4, DH depth=4, RGB=0, alpha=4, sky=2, far=0, overlap=2, skyVisible=2",
                DhLayerProbe.counts(1, 1, 2, 2, color, dh, opaque, sky));
    }

    @Test
    void neverReusesLastFramesLods() {
        DhComposite lod = new DhComposite();
        assertFalse(lod.ready(1));
        assertTrue(lod.receive(4, 5));
        assertTrue(lod.ready(1));
        assertEquals(4, lod.texture(0));
        assertEquals(5, lod.texture(1));
        lod.clear();
        assertFalse(lod.ready(1));
        assertTrue(lod.receive(7, 8));
        assertFalse(lod.receive(7, -1));
        assertFalse(lod.ready(1));
    }

    @Test
    void requiresSeparateTexturesAndNearDepth() {
        DhComposite lod = new DhComposite();
        assertFalse(lod.receive(2, 2));
        assertFalse(lod.receive(0, 2));
        assertFalse(lod.receive(2, 0));
        assertTrue(lod.receive(2, 3));
        assertFalse(lod.ready(0));
        assertFalse(lod.ready(2));
        assertFalse(lod.ready(3));
        assertTrue(lod.ready(4));
    }

    @Test
    void bothShaderStagesMeetThePortableInterface() {
        String vs = DhComposite.source(VERTEX);
        String fs = DhComposite.source(FRAGMENT);
        assertEquals(java.util.List.of(), PortableGlsl.check("pack_dh_color.vsh", VERTEX, vs));
        assertEquals(java.util.List.of(), PortableGlsl.check("pack_dh_color.fsh", FRAGMENT, fs));
        assertEquals(java.util.List.of(), PortableGlsl.checkPair("v", vs, "f", fs));
        assertEquals(vs.substring(vs.indexOf("layout(std140)"), vs.indexOf("};")),
                fs.substring(fs.indexOf("layout(std140)"), fs.indexOf("};")));
        assertFalse(fs.contains("gl_FragDepth"));
    }

    @Test
    void packPassBindsBothProjectionsAndTheFramesAtmosphere() {
        for (boolean modern : new boolean[]{true, false}) {
            String vertex = DhComposite.translate(VERTEX, modern, false);
            assertFalse(vertex.contains("uniform DhFrame"));
            assertTrue(vertex.contains("uniform mat4 gbufferProjectionInverse;"));
            assertTrue(vertex.contains("uniform vec3 upPosition;"));
            String shader = DhComposite.translate(FRAGMENT, modern, false);
            assertFalse(shader.contains("uniform DhFrame"));
            assertTrue(shader.contains("uniform mat4 gbufferProjectionInverse;"));
            assertTrue(shader.contains("uniform mat4 dhProjectionInverse;"));
            assertTrue(shader.contains("uniform vec3 fogColor;"));
            assertTrue(shader.contains("uniform float far;"));
            assertTrue(shader.contains("uniform int dhRenderDistance;"));
            assertTrue(shader.contains("uniform vec3 upPosition;"));
            assertTrue(shader.contains("uniform int amDhKeepFog;"));
            assertTrue(shader.contains("uniform int isEyeInWater;"));
            assertFalse(shader.contains("uniform uniform"));
        }
    }

    @Test
    void debugCaptureIsExplicitAndDoesNotChangeDepth() {
        for (boolean modern : new boolean[]{true, false}) {
            String flag = "#define AM_LOD_COVERAGE\n";
            String normal = DhComposite.translate(FRAGMENT, modern, false);
            String debug = DhComposite.translate(FRAGMENT, modern, true);
            assertFalse(normal.contains(flag));
            assertTrue(debug.startsWith((modern ? "#version 330 core\n" : "#version 150\n") + flag));
            assertEquals(normal, debug.replace(flag, ""));
        }
    }
}
