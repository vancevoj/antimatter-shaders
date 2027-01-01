package rip.antimatter.shaders.uniform;

import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Shadow matrices pinned to a map (a map spread over frames is read while the next one is drawn): pinned to the
 * camera's own cell and angle they are the camera's matrices, and for a camera that moved on they still put every
 * world point where that map has it.
 */
class ShadowPinTest {
    private static Vector3f lightView(FrameState s, double px, double py, double pz) {
        // positions are camera relative, as every draw and every reader has them
        Vector4f v = new Vector4f((float) (px - s.camera.x), (float) (py - s.camera.y), (float) (pz - s.camera.z), 1f);
        s.shadowModelView.transform(v);
        return new Vector3f(v.x, v.y, v.z);
    }

    private static void near(Vector3f a, Vector3f b) {
        assertEquals(a.x, b.x, 2e-3);
        assertEquals(a.y, b.y, 2e-3);
        assertEquals(a.z, b.z, 2e-3);
    }

    @Test
    void pinnedToItsOwnCellIsTheCamerasMatrix() {
        FrameState s = new FrameState();
        s.camera.set(101.3f, 64.6f, -20.7f);
        s.pinShadow(Float.NaN, 0, 0, 0); // follows the camera
        Matrix4f own = new Matrix4f(s.shadowModelView);
        float interval = s.shadowIntervalSize;
        s.pinShadow(0f, s.camera.x - s.camera.x % interval, s.camera.y - s.camera.y % interval, s.camera.z - s.camera.z % interval);
        for (int i = 0; i < 16; i++) {
            assertEquals(own.get(i / 4, i % 4), s.shadowModelView.get(i / 4, i % 4), 1e-5);
        }
    }

    @Test
    void aMovedCameraStillReadsTheMapsPlaces() {
        FrameState s = new FrameState();
        s.camera.set(101.3f, 64.6f, -20.7f);
        float interval = s.shadowIntervalSize;
        double cx = s.camera.x - s.camera.x % interval, cy = s.camera.y - s.camera.y % interval, cz = s.camera.z - s.camera.z % interval;
        s.pinShadow(0.1f, cx, cy, cz);
        Vector3f atMap = lightView(s, 120.5, 70.25, -5.5);
        // the camera walks into another cell; readers keep the map's cell and angle
        s.camera.set(106.9f, 65.1f, -24.2f);
        s.pinShadow(0.1f, cx, cy, cz);
        near(atMap, lightView(s, 120.5, 70.25, -5.5));
        s.unpinShadow();
    }
}
