package rip.antimatter.shaders.render;

import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class TerrainSampleTest {
    @Test void elapsedTimeAndSampleCountAreIndependentLimits() {
        assertTrue(TerrainSample.fresh(4, 15_999_999));
        assertFalse(TerrainSample.fresh(5, 100));
        assertFalse(TerrainSample.fresh(0, 100));
        assertFalse(TerrainSample.fresh(-4, 100));
        assertFalse(TerrainSample.fresh(1, 16_000_000));
        assertFalse(TerrainSample.fresh(1, -1));
        assertTrue(TerrainSample.fresh(5, 19_999_999, true));
        assertFalse(TerrainSample.fresh(5, 19_999_999, false));
        assertFalse(TerrainSample.fresh(5, 20_000_000, true));
        assertFalse(TerrainSample.fresh(6, 19_999_999, true));
        assertFalse(TerrainSample.fresh(0, 0, true));
        assertFalse(TerrainSample.fresh(1, -1, true));
    }

    @Test void noSecondReplayAfterCrossingATick() {
        assertTrue(TerrainSample.validTick(0, false));
        assertTrue(TerrainSample.validTick(1, false));
        assertFalse(TerrainSample.validTick(1, true));
        assertFalse(TerrainSample.validTick(2, false));
        assertFalse(TerrainSample.validTick(-1, false));
    }

    @Test void rejectTranslationsAndTurns() {
        Matrix4f base = new Matrix4f();
        Matrix4f p = new Matrix4f().perspective(1.2f, 16f / 9, 0.05f, 512);
        assertTrue(TerrainSample.sameView(base, new Matrix4f().rotateY(0.000001f), p, 1080));
        float scale = 540 * p.m11() * (1 + 1 / (p.m00() * p.m00()) + 1 / (p.m11() * p.m11()));
        assertTrue(TerrainSample.sameView(base, new Matrix4f().rotateY(0.239f / scale), p, 1080));
        assertFalse(TerrainSample.sameView(base, new Matrix4f().rotateY(0.241f / scale), p, 1080));
        assertFalse(TerrainSample.sameView(base, new Matrix4f().rotateY(0.239f / scale), p, 2160));
        Matrix4f drift = new Matrix4f().rotateY(0.479f / scale);
        assertTrue(TerrainSample.withinCapture(base, drift, p, 1080, true));
        assertFalse(TerrainSample.withinCapture(base, drift, p, 1080, false));
        assertFalse(TerrainSample.withinCapture(base, drift, p, 2160, true));
        assertFalse(TerrainSample.withinCapture(base, new Matrix4f().rotateY(0.481f / scale), p, 1080, true));
        assertFalse(TerrainSample.withinCapture(base, drift.translate(0.001f, 0, 0), p, 1080, true));
        assertFalse(TerrainSample.sameView(base, new Matrix4f().translate(0, 0, 0.001f), p, 1080));
    }
}
