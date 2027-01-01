package rip.antimatter.shaders.render;

import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class DhLandTest {
    @Test void neverExtendTheOriginalCapture() {
        assertTrue(DhLand.fresh(1, 1, 0));
        assertTrue(DhLand.fresh(10, 49_999_999, 1));
        assertFalse(DhLand.fresh(11, 1, 0));
        assertFalse(DhLand.fresh(1, 50_000_000, 0));
        assertFalse(DhLand.fresh(1, 1, 2));
        assertFalse(DhLand.fresh(1, 1, -1));
        assertFalse(DhLand.fresh(0, 1, 0));
        assertFalse(DhLand.fresh(-1, 1, 0));
        assertFalse(DhLand.fresh(1, -1, 0));
    }

    @Test void motionBudgetScalesWithResolution() {
        var p = new Matrix4f().perspective(1.2f, 16f / 9f, 2, 1000);
        var a = new Matrix4f();
        assertTrue(DhLand.still(a, a, p, 1080, 99, 0, 0, 0));
        var drift = new Matrix4f().rotateY(0.00015f);
        assertTrue(DhLand.still(a, drift, p, 1080, 99, 0, 0, 0));
        assertFalse(DhLand.still(a, drift, p, 2160, 99, 0, 0, 0));
        assertFalse(DhLand.still(a, new Matrix4f().rotateX(0.001f), p, 1080, 99, 0, 0, 0));
        assertFalse(DhLand.still(a, new Matrix4f().translate(0.001f, 0, 0), p, 1080, 99, 0, 0, 0));
        assertFalse(DhLand.still(a, a, new Matrix4f().zero(), 1080, 99, 0, 0, 0));
        assertFalse(DhLand.still(a, new Matrix4f().m00(Float.NaN), p, 1080, 99, 0, 0, 0));
    }

    @Test void parallaxAndRotationShareTheBudget() {
        var p = new Matrix4f().perspective(1.2f, 16f / 9f, 99, 1000);
        var a = new Matrix4f();
        assertTrue(DhLand.still(a, a, p, 1080, 99, .04, 0, 0));
        assertFalse(DhLand.still(a, a, p, 1080, 99, .08, 0, 0));
        assertFalse(DhLand.still(a, a, p, 1080, 42, .04, 0, 0));
        assertFalse(DhLand.still(a, a, p, 1080, 99, .04, 0, .04));
        assertFalse(DhLand.still(a, a, p, 2160, 99, .04, 0, 0));
        assertFalse(DhLand.still(a, a, p, 1080, 10, .001, 0, 0));
        assertFalse(DhLand.still(a, a, p, 1080, 99, Double.NaN, 0, 0));
        assertFalse(DhLand.still(a, new Matrix4f().rotateY(.00015f), p, 1080, 99, .04, 0, 0));
    }

    @Test void storageAndImagesNeedLiveDraws() {
        assertTrue(DhLand.readOnly(0, 0, org.lwjgl.opengl.GL20C.GL_SAMPLER_2D));
        assertFalse(DhLand.readOnly(1, 0, 0));
        assertFalse(DhLand.readOnly(0, 1, 0));
        assertFalse(DhLand.readOnly(0, 0, org.lwjgl.opengl.GL42C.GL_IMAGE_2D));
        assertFalse(DhLand.readOnly(0, 0, org.lwjgl.opengl.GL42C.GL_UNSIGNED_INT_IMAGE_2D_MULTISAMPLE_ARRAY));
    }
}
