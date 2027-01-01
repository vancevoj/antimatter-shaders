package ee.vance.antimatter.shaders;

import ee.vance.antimatter.shading.Pack;
import static org.lwjgl.opengl.GL11.*;
import static org.lwjgl.opengl.GL13.*;
import static org.lwjgl.opengl.GL20.*;
import static org.lwjgl.opengl.GL30.*;

/** Isolate full-screen work from both the game's state cache and Antimatter's delayed state. */
final class Screen {
    private final Pack.Device device;
    private int draw, read, program, texture, vao;
    private int empty;
    private boolean saved;

    Screen(Pack.Device device) { this.device = device; }

    void begin() {
        if (saved) throw new IllegalStateException("Nested shader screen pass");
        device.sync();
        draw = glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING);
        read = glGetInteger(GL_READ_FRAMEBUFFER_BINDING);
        program = glGetInteger(GL_CURRENT_PROGRAM);
        texture = glGetInteger(GL_ACTIVE_TEXTURE);
        vao = glGetInteger(GL_VERTEX_ARRAY_BINDING);
        glPushAttrib(GL_ENABLE_BIT | GL_COLOR_BUFFER_BIT | GL_DEPTH_BUFFER_BIT | GL_VIEWPORT_BIT |
                GL_TEXTURE_BIT | GL_POLYGON_BIT | GL_SCISSOR_BIT | GL_PIXEL_MODE_BIT);
        saved = true;
        // The full-screen triangle uses only gl_VertexID. Array zero can still
        // hold pointers installed by the game or another renderer.
        if (empty == 0) {
            empty = glGenVertexArrays();
            if (empty == 0) throw new IllegalStateException("No shader vertex array");
        }
        glBindVertexArray(empty);
        glActiveTexture(GL_TEXTURE0);
        glColorMask(true, true, true, true);
        glDepthMask(false);
        glPolygonMode(GL_FRONT_AND_BACK, GL_FILL);
        glDisable(GL_DEPTH_TEST);
        glDisable(GL_ALPHA_TEST);
        glDisable(GL_STENCIL_TEST);
        glDisable(GL_BLEND);
        glDisable(GL_CULL_FACE);
        glDisable(GL_SCISSOR_TEST);
        glDisable(GL_COLOR_LOGIC_OP);
        glDisable(GL_FRAMEBUFFER_SRGB);
        glBindFramebuffer(GL_READ_FRAMEBUFFER, draw);
    }

    void destination(int w, int h) {
        glBindFramebuffer(GL_DRAW_FRAMEBUFFER, draw);
        glViewport(0, 0, w, h);
    }

    void close() {
        end();
        if (empty != 0) glDeleteVertexArrays(empty);
        empty = 0;
    }

    void end() {
        if (!saved) return;
        saved = false;
        glBindFramebuffer(GL_DRAW_FRAMEBUFFER, draw);
        glBindFramebuffer(GL_READ_FRAMEBUFFER, read);
        glBindVertexArray(vao);
        glPopAttrib();
        glActiveTexture(texture);
        device.program(program);
    }
}
