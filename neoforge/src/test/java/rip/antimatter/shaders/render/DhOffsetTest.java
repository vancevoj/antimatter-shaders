package rip.antimatter.shaders.render;

import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class DhOffsetTest {
    @Test void emptyMeshesAndPassChangesNeverLeakAnOffset() {
        DhTerrain.PendingOffset pending = new DhTerrain.PendingOffset();
        Matrix4f view = new Matrix4f().rotateXYZ(0.7f, -0.3f, 0.9f);
        Random rng = new Random(913);
        Matrix4f eager = null, actual = null;
        int saved = 0;
        for (int i = 0; i < 10_000; i++) {
            if (i % 123 == 0) {
                pending.clear();
                assertNull(pending.take());
                view.rotateY(0.02f);
                actual = eager = new Matrix4f(view);
            }
            float x = rng.nextFloat() * 8192 - 4096;
            float y = rng.nextFloat() * 512 - 256;
            float z = rng.nextFloat() * 8192 - 4096;
            eager = new Matrix4f(view).translate(x, y, z);
            pending.set(view, x, y, z);
            int buffers = rng.nextInt(4);
            if (buffers == 0) saved++;
            for (int j = 0; j < buffers; j++) {
                Matrix4f update = pending.take();
                if (j == 0) actual = new Matrix4f(update);
                else assertNull(update);
                assertEquals(eager, actual);
            }
        }
        assertTrue(saved > 2000);
    }
}
