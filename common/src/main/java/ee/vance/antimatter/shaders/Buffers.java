package ee.vance.antimatter.shaders;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.charset.StandardCharsets;

final class Buffers {
    private Buffers() {}

    static ByteBuffer bytes(int count) { return ByteBuffer.allocateDirect(count).order(ByteOrder.nativeOrder()); }
    static FloatBuffer floats(int count) { return bytes(count * 4).asFloatBuffer(); }

    static byte[] asset(String name) throws IOException {
        try (InputStream in = Buffers.class.getResourceAsStream("/assets/antimatter_shaders/legacy/" + name)) {
            if (in == null) throw new IOException("Missing shader file " + name);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] chunk = new byte[16384];
            for (int n; (n = in.read(chunk)) >= 0; ) out.write(chunk, 0, n);
            return out.toByteArray();
        }
    }

    static String read(String name) throws IOException {
        return new String(asset(name), StandardCharsets.UTF_8);
    }
}
