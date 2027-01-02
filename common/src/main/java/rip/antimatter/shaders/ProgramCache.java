package rip.antimatter.shaders;

import rip.antimatter.core.Config;
import rip.antimatter.core.Feature;
import org.lwjgl.opengl.GLContext;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.nio.file.*;
import java.security.MessageDigest;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import static org.lwjgl.opengl.GL11.*;
import static org.lwjgl.opengl.GL20.*;
import static org.lwjgl.opengl.GL41.*;

/** Keyed by both programs and the driver. A cache miss or a driver rejection just recompiles the pair. */
final class ProgramCache {
    private static final int MAX = 16 << 20;
    static int loaded, stored;
    private ProgramCache() {}

    static Path path(String vs, String fs) {
        if (!Feature.SHADER_CACHE.on() || !GLContext.getCapabilities().OpenGL41 || glGetInteger(GL_NUM_PROGRAM_BINARY_FORMATS) == 0) return null;
        try {
            MessageDigest hash = MessageDigest.getInstance("SHA-256");
            for (String s : new String[]{glGetString(GL_VENDOR), glGetString(GL_RENDERER), glGetString(GL_VERSION), vs, fs}) {
                hash.update(s.getBytes(StandardCharsets.UTF_8));
                hash.update((byte) 0);
            }
            StringBuilder key = new StringBuilder();
            for (byte b : hash.digest()) key.append(Integer.toHexString(256 | b & 255).substring(1));
            return Config.directory().resolveSibling("antimatter").resolve("programs").resolve(key + ".bin");
        } catch (Exception unavailable) { return null; }
    }

    static boolean load(int id, Path p) {
        if (p == null) return false;
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(Files.newInputStream(p)))) {
            int format = in.readInt(), size = in.readInt();
            if (size <= 0 || size > MAX || Files.size(p) != size + 40L) return false;
            byte[] bytes = new byte[size], tag = new byte[32];
            in.readFully(bytes);
            in.readFully(tag);
            if (!Arrays.equals(tag, MessageDigest.getInstance("SHA-256").digest(bytes))) return false;
            ByteBuffer buffer = Buffers.bytes(bytes.length);
            buffer.put(bytes).flip();
            glProgramBinary(id, format, buffer);
            if (glGetProgrami(id, GL_LINK_STATUS) == 0) return false;
            loaded++;
            return true;
        } catch (Exception ignored) { return false; }
    }

    static void save(int id, Path p) {
        if (p == null) return;
        Path temp = null;
        try {
            int size = glGetProgrami(id, GL_PROGRAM_BINARY_LENGTH);
            if (size <= 0 || size > MAX) return;
            IntBuffer format = Buffers.bytes(4).asIntBuffer(), length = Buffers.bytes(4).asIntBuffer();
            ByteBuffer data = Buffers.bytes(size);
            glGetProgramBinary(id, length, format, data);
            int n = length.get(0);
            if (n <= 0 || n > size) return;
            byte[] bytes = new byte[n];
            data.get(bytes);
            Files.createDirectories(p.getParent());
            temp = Files.createTempFile(p.getParent(), "linked-", ".tmp");
            try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(temp)))) {
                out.writeInt(format.get(0));
                out.writeInt(n);
                out.write(bytes);
                out.write(MessageDigest.getInstance("SHA-256").digest(bytes));
            }
            Files.move(temp, p, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            temp = null;
            stored++;
        } catch (Exception ignored) {
            // Optional. A read-only game folder still works.
        } finally {
            if (temp != null) try { Files.deleteIfExists(temp); } catch (IOException ignored) {}
        }
    }
}
