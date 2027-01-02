package rip.antimatter.shaders.render;

import com.mojang.blaze3d.platform.GlStateManager;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL12C;
import org.lwjgl.opengl.GL15C;
import org.lwjgl.opengl.GL21C;
import rip.antimatter.api.LandBridge;

/** The pictures of distant land's blocks as a texture ({@link rip.antimatter.shaders.glsl.LandSkins}). Render thread only. */
final class LandSheetTexture {
    private static int texture;
    private static Object of;

    private LandSheetTexture() {
    }

    /** The game's own picture of all blocks, with its coarser ones. What moves in it (water, lava, fire) moves from far away too. */
    static int blocks() {
        net.minecraft.client.renderer.texture.AbstractTexture t = net.minecraft.client.Minecraft.getInstance().getTextureManager().getTexture(net.minecraft.client.renderer.texture.TextureAtlas.LOCATION_BLOCKS);
        t.setFilter(false, true);
        return t.getId();
    }

    static int get() {
        LandBridge.Skins s = LandBridge.skins();
        if (texture != 0 && of == s.of()) return texture;
        int before = GL11C.glGetInteger(GL11C.GL_TEXTURE_BINDING_2D);
        if (texture == 0) texture = GlStateManager._genTexture();
        GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, texture);
        int[] stored = {GL11C.glGetInteger(GL11C.GL_UNPACK_ROW_LENGTH), GL11C.glGetInteger(GL11C.GL_UNPACK_SKIP_PIXELS), GL11C.glGetInteger(GL11C.GL_UNPACK_SKIP_ROWS), GL11C.glGetInteger(GL11C.GL_UNPACK_ALIGNMENT)};
        GL11C.glPixelStorei(GL11C.GL_UNPACK_ROW_LENGTH, 0);
        GL11C.glPixelStorei(GL11C.GL_UNPACK_SKIP_PIXELS, 0);
        GL11C.glPixelStorei(GL11C.GL_UNPACK_SKIP_ROWS, 0);
        GL11C.glPixelStorei(GL11C.GL_UNPACK_ALIGNMENT, 4);
        int bound = GL11C.glGetInteger(GL21C.GL_PIXEL_UNPACK_BUFFER_BINDING);
        if (bound != 0) GL15C.glBindBuffer(GL21C.GL_PIXEL_UNPACK_BUFFER, 0);
        for (int l = 0; l < s.levels().length; l++) GL11C.glTexImage2D(GL11C.GL_TEXTURE_2D, l, GL11C.GL_RGBA8, s.size() >> l, (s.size() >> l) * s.rows(), 0, GL11C.GL_RGBA, GL11C.GL_UNSIGNED_BYTE, s.levels()[l]);
        if (bound != 0) GL15C.glBindBuffer(GL21C.GL_PIXEL_UNPACK_BUFFER, bound);
        GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL12C.GL_TEXTURE_MAX_LEVEL, s.levels().length - 1);
        GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_MIN_FILTER, GL11C.GL_NEAREST_MIPMAP_LINEAR);
        GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_MAG_FILTER, GL11C.GL_NEAREST);
        GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_WRAP_S, GL12C.GL_CLAMP_TO_EDGE);
        GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_WRAP_T, GL12C.GL_CLAMP_TO_EDGE);
        GL11C.glPixelStorei(GL11C.GL_UNPACK_ROW_LENGTH, stored[0]);
        GL11C.glPixelStorei(GL11C.GL_UNPACK_SKIP_PIXELS, stored[1]);
        GL11C.glPixelStorei(GL11C.GL_UNPACK_SKIP_ROWS, stored[2]);
        GL11C.glPixelStorei(GL11C.GL_UNPACK_ALIGNMENT, stored[3]);
        GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, before);
        of = s.of();
        return texture;
    }
}
