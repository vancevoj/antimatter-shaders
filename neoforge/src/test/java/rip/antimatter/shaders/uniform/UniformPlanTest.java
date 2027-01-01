package rip.antimatter.shaders.uniform;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.opengl.GL20C.*;

/** Test the render thread's upload decisions without a graphics context. */
class UniformPlanTest {
    @Test
    void rangeOnlyExtendsWhenDistantLandCanShow() {
        FrameState s = new FrameState();
        s.far = 144;
        s.dhRenderDistance = 4096;
        assertEquals(144f, s.viewRange());
        s.dhLayerReady = true;
        assertEquals(4096f, s.viewRange());
        assertEquals(144f, s.far);
        s.eyeInWater = 1;
        assertEquals(144f, s.viewRange());
        s.eyeInWater = 0;
        s.darkness = 1;
        assertEquals(144f, s.viewRange());
        s.darkness = 0;
        s.dhRenderDistance = 64;
        assertEquals(144f, s.viewRange());
    }

    private static Uniforms.Plan plan(List<String> names, List<String> sources, int... types) {
        var inputs = sources.stream().map(Uniforms.BUILTIN::get).toArray(Uniforms.Source[]::new);
        return new Uniforms.Plan(new int[types.length], types, inputs, names, List.of());
    }

    @Test
    void nearbyVectorCannotInvalidateAnUnchangedScalar() {
        var s = new FrameState();
        // Stand in for the live atlas with another 2-int source.
        var p = plan(List.of("entityId", "atlasSize", "blockEntityId", "gbufferModelView"),
                List.of("entityId", "eyeBrightness", "blockEntityId", "gbufferModelView"),
                GL_INT, GL_INT_VEC2, GL_INT, GL_FLOAT_MAT4);
        s.eyeSky = 15;
        for (int k = 0; k < 4; k++) assertTrue(p.prepare(s, k, true));
        assertArrayEquals(new int[]{0, 1, 2}, p.dynamic);
        assertEquals(0, p.uploadDynamic(s)); // no GL call, despite the matrix using all lanes
        for (int draw = 0; draw < 100; draw++) {
            s.eyeSky = draw % 2;
            assertFalse(p.prepare(s, 0, false));
            assertTrue(p.prepare(s, 1, false));
            assertFalse(p.prepare(s, 2, false));
        }
        // A relink, forced refresh or new frame always resends even identical values.
        for (int k = 0; k < 4; k++) assertTrue(p.prepare(s, k, true));
        assertEquals(0, p.uploadDynamic(s));
    }

    @Test
    void compareAfterConversionAndPreserveAllIntegerBits() {
        var s = new FrameState();
        var p = plan(List.of("entityId", "blockEntityId", "renderStage"),
                List.of("entityId", "entityId", "rainStrength"), GL_INT, GL_FLOAT, GL_INT);
        s.entityId = 1 << 24;
        s.rain = 1.25f;
        for (int k : p.dynamic) assertTrue(p.prepare(s, k, true));
        s.entityId++;
        s.rain = 1.75f;
        assertTrue(p.prepare(s, 0, false));
        assertFalse(p.prepare(s, 1, false)); // nearest representable float is unchanged
        assertFalse(p.prepare(s, 2, false)); // still 1 after conversion
        s.entityId++;
        s.rain = 2;
        assertTrue(p.prepare(s, 1, false));
        assertTrue(p.prepare(s, 2, false));
    }

    @Test
    void compareOnlyTheDeclaredLanesAndKeepSignedZero() {
        var s = new FrameState();
        var p = plan(List.of("fogStart", "fogEnd", "entityColor"),
                List.of("cameraPosition", "cameraPosition", "cameraPosition"), GL_FLOAT, GL_FLOAT_VEC2, GL_FLOAT_VEC3);
        for (int k : p.dynamic) assertTrue(p.prepare(s, k, true));
        s.camera.z = 0.75f;
        assertFalse(p.prepare(s, 0, false));
        assertFalse(p.prepare(s, 1, false));
        assertTrue(p.prepare(s, 2, false));
        s.camera.x = -0f;
        for (int k : p.dynamic) assertTrue(p.prepare(s, k, false));
        assertEquals(0, p.uploadDynamic(s));
    }

    @Test
    void widerDeclarationKeepsLegacyScratchConversion() {
        var s = new FrameState();
        var p = plan(List.of("fogStart", "entityId"),
                List.of("cameraPosition", "entityId"), GL_FLOAT_VEC3, GL_INT_VEC2);
        for (int k : p.dynamic) assertTrue(p.prepare(s, k, true));
        s.camera.y = 12f;
        assertTrue(p.prepare(s, 0, false));
        assertTrue(p.prepare(s, 1, false)); // second integer came from the previous entry
        assertEquals(0, p.uploadDynamic(s));
    }
}
