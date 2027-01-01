package rip.antimatter.shaders.render;

import java.nio.ByteBuffer;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class AtlasCyclesTest {
    @Test void compareOnlyRequestedRowsWithoutMissingOneByteEdits() {
        ByteBuffer bytes = ByteBuffer.allocateDirect(768);
        for (int i = 0; i < 768; i++) bytes.put(i, (byte) i);
        AtlasCycles.Level level = new AtlasCycles.Level(bytes, ByteBuffer.allocateDirect(256));
        for (int row : new int[] {2, 0, 1}) {
            assertTrue(level.unchanged(row));
            for (int at : new int[] {0, 127, 255}) {
                int i = row * 256 + at;
                bytes.clear().put(i, (byte) ~i);
                assertFalse(level.unchanged(row));
                assertTrue(level.unchanged((row + 1) % 3));
                bytes.clear().put(i, (byte) i);
                assertTrue(level.unchanged(row));
            }
        }
    }
}
