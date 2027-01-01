package rip.antimatter.shaders.render;

import java.util.HashMap;
import java.util.Map;
import java.util.Random;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PassTargetsTest {
    @Test
    void writesAndForcedFlipsNeedAnAlternateImage() {
        var p = new PassTargets("test", new int[]{0, 0, 4},
                Map.of("flip.test.colortex4", "false", "flip.test.colortex3", "true"));
        assertEquals(17, p.written);
        assertEquals(9, p.flips);
        assertEquals(25, p.paired());
        var t = new Targets();
        t.plan(p.paired(), false);
        assertFalse(t.paired(1));
        assertTrue(t.paired(4));
        assertTrue(t.paired(3));
    }

    @Test
    void planMatchesRepeatedPackDirectivesWithMixedBuffersAndUnwrittenOutputs() {
        var random = new Random(712);
        var t = new Targets();
        for (int i = 0; i < 15; i++) t.declare(i, null);
        for (int trial = 0; trial < 500; trial++) {
            Map<String, String> props = new HashMap<>();
            int[] db = random.ints(random.nextInt(9), 0, 15).toArray();
            for (int i = 0; i < 16; i++) {
                if (random.nextBoolean()) props.put("flip.test.colortex" + i, Boolean.toString(random.nextBoolean()));
            }
            var p = new PassTargets("test", db, props);
            t.plan(p.paired(), true);
            for (int frame = 0; frame < 4; frame++) {
                boolean[] expected = new boolean[15];
                for (int i = 0; i < 15; i++) {
                    boolean write = false;
                    for (int target : db) if (target == i) write = true;
                    String f = props.get("flip.test.colortex" + i);
                    boolean toggle = write ? !"false".equals(f) : "true".equals(f);
                    expected[i] = t.buffers[i].mainIsA ^ toggle;
                    assertEquals(write || toggle, t.paired(i));
                }
                p.flip(t);
                for (int i = 0; i < 15; i++) assertEquals(expected[i], t.buffers[i].mainIsA);
            }
        }
    }

    @Test
    void lazyReadsAreConservative() {
        String uniform = "uniform sampler2D depthtex2;";
        assertFalse(PassTargets.maySampleHandDepth(uniform));
        assertFalse(PassTargets.maySampleHandDepth("/* logo \\\n */\r\n  " + uniform + "\r\n"));
        assertTrue(PassTargets.maySampleHandDepth(uniform + "\n#define PICK depthtex2"));
        assertTrue(PassTargets.maySampleHandDepth(uniform + "\ntexture(depthtex2, uv)"));
        assertTrue(PassTargets.maySampleHandDepth("uniform sampler2D depthtex2, extra;"));
        assertTrue(PassTargets.maySampleHandDepth("#define NAME depthtex#\\\r\n#2"));
        assertTrue(PassTargets.maySampleHandDepth("#define depth(x) depthtex ## x"));
        assertTrue(PassTargets.maySampleHandDepth("depthtex\\\n2"));
        assertFalse(PassTargets.maySampleHandDepth("uniform sampler2D depthtex1;"));
        assertFalse(PassTargets.maySampleHandDepth(null));
    }

    @Test
    void mipmapsAreOnlyRedundantForExplicitBaseReads() {
        String fetch = "uniform sampler2D colortex3;\nvec4 c = texelFetch(colortex3, pixel, 0);";
        assertTrue(PassTargets.baseFetchOnly("colortex3", "composite", fetch, null, fetch));
        assertTrue(PassTargets.baseFetchOnly("colortex12", null, fetch.replace("3", "12")));
        for (String other : new String[] {"texture(composite, uv)", "textureLod(colortex3, uv, 1)",
                "shade(colortex3)", "texelFetch(colortex3, pixel, i)", "#define TEX colortex3",
                "#define texelFetch fetchOther", "#define JOIN(a,b) a##b", "texture(color\\\ntex3, uv)"}) {
            assertFalse(PassTargets.baseFetchOnly("colortex3", "composite", fetch, other), other);
        }
        assertFalse(PassTargets.baseFetchOnly("colortex3", "composite", "uniform sampler2D colortex3;"));
    }

    /** size.buffer and scale (Photon: colortex4 = 192 108, Complementary: scale.composite4 = 0.4). */
    @org.junit.jupiter.api.Test
    void sizesOfBuffersAndPasses() {
        Targets t = new Targets();
        t.width = 2560;
        t.height = 1440;
        t.sizes = i -> i == 4 ? "192 108" : i == 6 ? "0.5 0.5" : i == 7 ? "SOMETHING" : null;
        for (int i : new int[]{0, 4, 6, 7}) t.declare(i, "RGBA8");
        org.junit.jupiter.api.Assertions.assertArrayEquals(new int[]{0, 0, 192, 108}, new PassTargets("deferred", new int[]{4}, java.util.Map.of()).view(t));
        org.junit.jupiter.api.Assertions.assertArrayEquals(new int[]{0, 0, 1280, 720}, new PassTargets("deferred1", new int[]{6}, java.util.Map.of()).view(t));
        org.junit.jupiter.api.Assertions.assertArrayEquals(new int[]{0, 0, 2560, 1440}, new PassTargets("deferred2", new int[]{0, 7}, java.util.Map.of()).view(t));
        org.junit.jupiter.api.Assertions.assertArrayEquals(new int[]{0, 0, 1024, 576}, new PassTargets("composite4", new int[]{0}, java.util.Map.of(), "0.4").view(t));
        org.junit.jupiter.api.Assertions.assertArrayEquals(new int[]{1280, 0, 640, 360}, new PassTargets("composite5", new int[]{0}, java.util.Map.of(), "0.25 0.5 0.0").view(t));
        org.junit.jupiter.api.Assertions.assertArrayEquals(new int[]{0, 0, 2560, 1440}, new PassTargets("composite6", new int[]{0}, java.util.Map.of(), "NAME").view(t));
    }

    /** colortex0ClearColor = vec4(0, 0, 0, 1) is black, not four times red. */
    @org.junit.jupiter.api.Test
    void clearColours() {
        org.junit.jupiter.api.Assertions.assertArrayEquals(new float[]{0, 0, 0, 1}, Pipeline.vec4("vec4(0, 0, 0, 1)"));
        org.junit.jupiter.api.Assertions.assertArrayEquals(new float[]{0.5f, -1, 2, 0}, Pipeline.vec4(" vec4 (0.5, -1.0, 2., 0.0)"));
        org.junit.jupiter.api.Assertions.assertArrayEquals(new float[]{1, 1, 1, 1}, Pipeline.vec4("vec4(1.0)"));
    }
}
