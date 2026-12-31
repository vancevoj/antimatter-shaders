package ee.vance.antimatter.shaders;

import static org.lwjgl.opengl.GL11.*;
import static org.lwjgl.opengl.GL12.*;
import static org.lwjgl.opengl.GL15.glBindBuffer;
import static org.lwjgl.opengl.GL21.GL_PIXEL_UNPACK_BUFFER;
import static org.lwjgl.opengl.GL21.GL_PIXEL_UNPACK_BUFFER_BINDING;

/** The game can leave a subrectangle of an atlas selected. Our images start
 * at byte zero, with tightly packed rows and no pixel buffer object. */
final class Unpack implements AutoCloseable {
    private final int buffer = glGetInteger(GL_PIXEL_UNPACK_BUFFER_BINDING);
    private final int alignment = glGetInteger(GL_UNPACK_ALIGNMENT);
    private final int rowLength = glGetInteger(GL_UNPACK_ROW_LENGTH);
    private final int height = glGetInteger(GL_UNPACK_IMAGE_HEIGHT);
    private final int pixels = glGetInteger(GL_UNPACK_SKIP_PIXELS);
    private final int rows = glGetInteger(GL_UNPACK_SKIP_ROWS);
    private final int images = glGetInteger(GL_UNPACK_SKIP_IMAGES);

    Unpack() {
        if (buffer != 0) glBindBuffer(GL_PIXEL_UNPACK_BUFFER, 0);
        glPixelStorei(GL_UNPACK_ALIGNMENT, 1);
        glPixelStorei(GL_UNPACK_ROW_LENGTH, 0);
        glPixelStorei(GL_UNPACK_IMAGE_HEIGHT, 0);
        glPixelStorei(GL_UNPACK_SKIP_PIXELS, 0);
        glPixelStorei(GL_UNPACK_SKIP_ROWS, 0);
        glPixelStorei(GL_UNPACK_SKIP_IMAGES, 0);
    }

    @Override public void close() {
        glPixelStorei(GL_UNPACK_ALIGNMENT, alignment);
        glPixelStorei(GL_UNPACK_ROW_LENGTH, rowLength);
        glPixelStorei(GL_UNPACK_IMAGE_HEIGHT, height);
        glPixelStorei(GL_UNPACK_SKIP_PIXELS, pixels);
        glPixelStorei(GL_UNPACK_SKIP_ROWS, rows);
        glPixelStorei(GL_UNPACK_SKIP_IMAGES, images);
        if (buffer != 0) glBindBuffer(GL_PIXEL_UNPACK_BUFFER, buffer);
    }
}
