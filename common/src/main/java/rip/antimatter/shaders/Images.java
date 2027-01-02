package rip.antimatter.shaders;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.io.IOException;

import static org.lwjgl.opengl.GL11.*;
import static org.lwjgl.opengl.GL12.*;
import static org.lwjgl.opengl.GL13.*;
import static org.lwjgl.opengl.GL14.*;
import static org.lwjgl.opengl.GL20.*;
import static org.lwjgl.opengl.GL30.*;

/** Storage for one native graph. Slots are also texture units. A history pass reads the other texture. */
final class Images {
    final int[] textures = new int[16], width = new int[16], height = new int[16], back = new int[16];
    private final FloatBuffer zero = Buffers.floats(4);
    private final IntBuffer outputs = Buffers.bytes(8).asIntBuffer();
    final int w, h;
    private int buffer, noise;
    private int oldActive, oldTable, oldNoise, oldLightmap;
    private boolean mapBound;
    private boolean held, attached, blend, bed;
    private int oldBed, oldFloor;
    private int surface;

    Images(int w, int h) {
        this.w = w;
        this.h = h;
    }

    void create(boolean cinema, boolean direct) throws IOException {
        glActiveTexture(GL_TEXTURE0);
        buffer = glGenFramebuffers();
        if (!direct) {
            create(0, w, h, GL_RGBA8, false);
            create(2, w, h, GL_RGBA16, false);
            create(3, w, h, GL_DEPTH_COMPONENT24, false);
            create(4, w, h, GL_DEPTH_COMPONENT24, false);
        }
        if (cinema) {
            byte[] data = Buffers.asset("noise.rgba");
            if (data.length != 64 * 64 * 64 * 4) throw new IOException("Invalid native cloud texture");
            ByteBuffer pixels = Buffers.bytes(data.length);
            pixels.put(data);
            pixels.rewind();
            noise = glGenTextures();
            glBindTexture(GL_TEXTURE_3D, noise);
            glTexParameteri(GL_TEXTURE_3D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
            glTexParameteri(GL_TEXTURE_3D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
            glTexImage3D(GL_TEXTURE_3D, 0, GL_RGBA8, 64, 64, 64, 0, GL_RGBA, GL_UNSIGNED_BYTE, pixels);
        }
    }

    void create(int slot, int width, int height, int format, boolean history) {
        if (slot < 0 || slot >= textures.length || slot == 5 || textures[slot] != 0) throw new IllegalArgumentException("Invalid shader slot");
        boolean depth = format == GL_DEPTH_COMPONENT24;
        int filter = depth || slot == 2 ? GL_NEAREST : GL_LINEAR;
        this.width[slot] = width;
        this.height[slot] = height;
        for (int i = 0; i < (history ? 2 : 1); i++) {
            int tex = glGenTextures();
            if (i == 0) textures[slot] = tex;
            else back[slot] = tex;
            glBindTexture(GL_TEXTURE_2D, tex);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, filter);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, filter);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
            glTexImage2D(GL_TEXTURE_2D, 0, format, width, height, 0, depth ? GL_DEPTH_COMPONENT : GL_RGBA,
                    depth ? GL_UNSIGNED_INT : GL_UNSIGNED_BYTE, (ByteBuffer) null);
            if (history || slot == 2) clear(tex);
        }
    }

    private void clear(int id) {
        attach(id);
        glClearBuffer(GL_COLOR, 0, zero);
    }

    private void attach(int texture) {
        glBindFramebuffer(GL_DRAW_FRAMEBUFFER, buffer);
        glFramebufferTexture2D(GL_DRAW_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, texture, 0);
        if (glCheckFramebufferStatus(GL_DRAW_FRAMEBUFFER) != GL_FRAMEBUFFER_COMPLETE)
            throw new IllegalStateException("Incomplete Antimatter screen target");
    }

    void clearWater() { clear(textures[2]); }

    void target(int slot) {
        attach(back[slot] == 0 ? textures[slot] : back[slot]);
        glViewport(0, 0, width[slot], height[slot]);
    }

    void publish(int slot) {
        if (back[slot] == 0) return;
        int old = textures[slot];
        textures[slot] = back[slot];
        back[slot] = old;
        bind(slot);
    }

    void bind(int slot) {
        glActiveTexture(GL_TEXTURE0 + slot);
        glBindTexture(GL_TEXTURE_2D, textures[slot]);
    }

    void bindAll() {
        for (int i = 0; i < textures.length; i++) if (textures[i] != 0) bind(i);
        if (noise != 0) {
            glActiveTexture(GL_TEXTURE5);
            glBindTexture(GL_TEXTURE_3D, noise);
        }
    }

    void copy(int slot) {
        bind(slot);
        glCopyTexSubImage2D(GL_TEXTURE_2D, 0, 0, 0, 0, 0, w, h);
    }

    // While the game draws its terrain it owns units zero and one. Only borrow the pack units.
    void terrain(boolean water, boolean behind, boolean tag, int lightmap) {
        oldActive = glGetInteger(GL_ACTIVE_TEXTURE);
        glActiveTexture(GL_TEXTURE6);
        oldTable = glGetInteger(GL_TEXTURE_BINDING_2D);
        glBindTexture(GL_TEXTURE_2D, textures[6]);
        if (noise != 0) {
            glActiveTexture(GL_TEXTURE5);
            oldNoise = glGetInteger(GL_TEXTURE_BINDING_3D);
            glBindTexture(GL_TEXTURE_3D, noise);
        }
        held = true;
        if (lightmap != 0) {
            glActiveTexture(GL_TEXTURE11);
            oldLightmap = glGetInteger(GL_TEXTURE_BINDING_2D);
            mapBound = true;
            glBindTexture(GL_TEXTURE_2D, lightmap);
        }
        if (water && textures[2] != 0) {
            glActiveTexture(GL_TEXTURE4);
            int saved = glGetInteger(GL_TEXTURE_BINDING_2D);
            try { if (behind) copy(4); } finally { glBindTexture(GL_TEXTURE_2D, saved); }
            // Put the water tag alongside the game's own picture only if the attachment is free.
            surface = glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING);
            if (tag && surface != 0 && glGetInteger(GL_DRAW_BUFFER0) == GL_COLOR_ATTACHMENT0 && glGetInteger(GL_DRAW_BUFFER1) == GL_NONE
                    && glGetFramebufferAttachmentParameteri(GL_DRAW_FRAMEBUFFER, GL_COLOR_ATTACHMENT1, GL_FRAMEBUFFER_ATTACHMENT_OBJECT_TYPE) == GL_NONE) {
                blend = glIsEnabledi(GL_BLEND, 1);
                glFramebufferTexture2D(GL_DRAW_FRAMEBUFFER, GL_COLOR_ATTACHMENT1, GL_TEXTURE_2D, textures[2], 0);
                attached = true;
                outputs.put(0, GL_COLOR_ATTACHMENT0).put(1, GL_COLOR_ATTACHMENT1);
                glDrawBuffers(outputs);
                if (glCheckFramebufferStatus(GL_DRAW_FRAMEBUFFER) != GL_FRAMEBUFFER_COMPLETE)
                    throw new IllegalStateException("Incompatible client framebuffer");
                glDisablei(GL_BLEND, 1);
                glClearBuffer(GL_COLOR, 1, zero);
            }
        }
        glActiveTexture(oldActive);
    }

    /** Slot three is free until the final composite. Keep the distant bed there
     * while the real water is drawn. The floor of a shallow lake can be across
     * the chunk edge even when the surface is still inside a real chunk. */
    void riverbed(boolean capture) {
        glActiveTexture(GL_TEXTURE3);
        oldBed = glGetInteger(GL_TEXTURE_BINDING_2D);
        glActiveTexture(GL_TEXTURE4);
        oldFloor = glGetInteger(GL_TEXTURE_BINDING_2D);
        bed = true;
        if (capture) copy(3);
        else {
            bind(3);
            bind(4);
        }
        glActiveTexture(oldActive);
    }

    void endTerrain() {
        if (!held) return;
        held = false;
        int current = glGetInteger(GL_ACTIVE_TEXTURE);
        if (bed) {
            glActiveTexture(GL_TEXTURE3);
            glBindTexture(GL_TEXTURE_2D, oldBed);
            glActiveTexture(GL_TEXTURE4);
            glBindTexture(GL_TEXTURE_2D, oldFloor);
            bed = false;
        }
        if (attached) {
            int target = glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING);
            if (target != surface) glBindFramebuffer(GL_DRAW_FRAMEBUFFER, surface);
            glDrawBuffer(GL_COLOR_ATTACHMENT0);
            glFramebufferTexture2D(GL_DRAW_FRAMEBUFFER, GL_COLOR_ATTACHMENT1, GL_TEXTURE_2D, 0, 0);
            if (blend) glEnablei(GL_BLEND, 1);
            else glDisablei(GL_BLEND, 1);
            attached = false;
            if (target != surface) glBindFramebuffer(GL_DRAW_FRAMEBUFFER, target);
        }
        if (noise != 0) {
            glActiveTexture(GL_TEXTURE5);
            glBindTexture(GL_TEXTURE_3D, oldNoise);
        }
        if (mapBound) {
            glActiveTexture(GL_TEXTURE11);
            glBindTexture(GL_TEXTURE_2D, oldLightmap);
            mapBound = false;
        }
        glActiveTexture(GL_TEXTURE6);
        glBindTexture(GL_TEXTURE_2D, oldTable);
        glActiveTexture(current);
    }

    void close() {
        endTerrain();
        if (buffer != 0) glDeleteFramebuffers(buffer);
        if (noise != 0) glDeleteTextures(noise);
        for (int tex : textures) if (tex != 0) glDeleteTextures(tex);
        for (int tex : back) if (tex != 0) glDeleteTextures(tex);
    }
}
