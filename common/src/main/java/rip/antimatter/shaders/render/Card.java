package rip.antimatter.shaders.render;

import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL43C;

/**
 * What the graphics card can do, as far as the text of a pack depends on it. Asked once on the render thread: the first half of a build
 * ({@link Pipeline#texts}) runs on a thread without OpenGL, where every question to the driver ends the game.
 *
 * @param groupVote GL_ARB_shader_group_vote
 * @param compute   compute programs, images and storage buffers as packs need them
 * @param quads     the storage buffer in which vertex stages find the corners of a face, -1: vertex stages have none
 * @param samples   what {@link TerrainSample} needs
 */
record Card(boolean groupVote, boolean compute, int quads, boolean samples) {
    private static volatile Card now;

    static Card now() {
        Card c = now;
        return c != null ? c : ask();
    }

    /** Render thread. */
    static Card ask() {
        if (now != null) return now;
        var c = GL.getCapabilities();
        boolean compute = !Boolean.getBoolean("antimatter_shaders.noCompute") // debug: as on a computer without it
                && (c.OpenGL43 || c.GL_ARB_compute_shader && c.GL_ARB_shader_storage_buffer_object && c.GL_ARB_shader_image_load_store && c.GL_ARB_program_interface_query
                 && c.GL_ARB_clear_buffer_object && c.GL_ARB_texture_storage && c.OpenGL33);
        int quads = !compute || GL11C.glGetInteger(GL43C.GL_MAX_VERTEX_SHADER_STORAGE_BLOCKS) < 2 ? -1 : GL11C.glGetInteger(GL43C.GL_MAX_SHADER_STORAGE_BUFFER_BINDINGS) - 1;
        // NVIDIA's driver does it by itself, and what it has compiled already stays good
        rip.antimatter.shaders.glsl.Zeros.needed = !String.valueOf(GL11C.glGetString(GL11C.GL_VENDOR)).toUpperCase(java.util.Locale.ROOT).contains("NVIDIA");
        return now = new Card(c.GL_ARB_shader_group_vote, compute, quads,
                c.OpenGL33 && (c.OpenGL45 || c.GL_ARB_direct_state_access) && (c.OpenGL43 || c.GL_ARB_copy_image));
    }

    /** Tests: a card that is not there. */
    static void pretend(Card card) {
        now = card;
    }
}
