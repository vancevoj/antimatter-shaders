package rip.antimatter.shaders.render;

import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL12C;
import org.lwjgl.opengl.GL21C;
import org.lwjgl.opengl.GL15C;

/**
 * Pixel unpack state for an upload from a client pointer. Vanilla's NativeImage uploads leave UNPACK_ROW_LENGTH,
 * SKIP_ROWS and SKIP_PIXELS at the last sprite or glyph it sent (an animated sprite sets the row length to its sheet's
 * width and the skipped rows to its frame), so a 1x1 upload from a 4 byte buffer could make the driver read far past
 * it. {@link #begin} saves that state and sets tight packing, {@link #end} puts the saved state back.
 */
public final class Unpack {
    private static final int[] NAMES = {GL11C.GL_UNPACK_ALIGNMENT, GL11C.GL_UNPACK_ROW_LENGTH, GL11C.GL_UNPACK_SKIP_ROWS,
            GL11C.GL_UNPACK_SKIP_PIXELS, GL12C.GL_UNPACK_IMAGE_HEIGHT, GL12C.GL_UNPACK_SKIP_IMAGES};
    private static final int[] TIGHT = {1, 0, 0, 0, 0, 0};

    private Unpack() {
    }

    /** Saves the unpack state and sets tight packing with no pixel unpack buffer bound. Render thread. */
    public static int[] begin() {
        int[] saved = new int[NAMES.length + 1];
        for (int i = 0; i < NAMES.length; i++) {
            saved[i] = GL11C.glGetInteger(NAMES[i]);
            if (saved[i] != TIGHT[i]) {
                GL11C.glPixelStorei(NAMES[i], TIGHT[i]);
            }
        }
        saved[NAMES.length] = GL11C.glGetInteger(GL21C.GL_PIXEL_UNPACK_BUFFER_BINDING);
        if (saved[NAMES.length] != 0) {
            GL15C.glBindBuffer(GL21C.GL_PIXEL_UNPACK_BUFFER, 0);
        }
        return saved;
    }

    /** Restores what {@link #begin} saved. */
    public static void end(int[] saved) {
        for (int i = 0; i < NAMES.length; i++) {
            if (saved[i] != TIGHT[i]) {
                GL11C.glPixelStorei(NAMES[i], saved[i]);
            }
        }
        if (saved[NAMES.length] != 0) {
            GL15C.glBindBuffer(GL21C.GL_PIXEL_UNPACK_BUFFER, saved[NAMES.length]);
        }
    }
}
