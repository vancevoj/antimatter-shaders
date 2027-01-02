package rip.antimatter.shaders;

import java.nio.ByteBuffer;

import static org.lwjgl.opengl.GL11.*;
import static org.lwjgl.opengl.GL12.GL_CLAMP_TO_EDGE;
import static org.lwjgl.opengl.GL13.*;
import static org.lwjgl.opengl.GL30.GL_R8;

/** One nearest sample per terrain vertex. Keep the CPU copy across pack or
 * world changes, so changing shaders never requires another resource reload. */
final class SurfaceIds {
    private int width, height, texture, previous;
    private byte[] ids;
    private boolean dirty, bound;

    void atlas(int w, int h, byte[] data) {
        width = w;
        height = h;
        ids = data;
        dirty = true;
    }

    void bind(Program land) {
        land.i("nativeMaterialActive", ids == null ? 0 : 1);
        if (ids == null) return;
        int active = glGetInteger(GL_ACTIVE_TEXTURE);
        glActiveTexture(GL_TEXTURE8);
        try {
            previous = glGetInteger(GL_TEXTURE_BINDING_2D);
            bound = true;
            if (texture == 0) texture = glGenTextures();
            glBindTexture(GL_TEXTURE_2D, texture);
            if (dirty) {
                ByteBuffer data = Buffers.bytes(ids.length);
                data.put(ids).flip();
                try (Unpack layout = new Unpack()) {
                    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
                    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
                    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
                    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
                    glTexImage2D(GL_TEXTURE_2D, 0, GL_R8, width, height, 0, GL_RED, GL_UNSIGNED_BYTE, data);
                }
                dirty = false;
            }
        } finally {
            glActiveTexture(active);
        }
    }

    void release() {
        if (!bound) return;
        int active = glGetInteger(GL_ACTIVE_TEXTURE);
        glActiveTexture(GL_TEXTURE8);
        glBindTexture(GL_TEXTURE_2D, previous);
        glActiveTexture(active);
        bound = false;
    }

    void close() {
        release();
        if (texture != 0) glDeleteTextures(texture);
        texture = 0;
        dirty = true;
    }
}
