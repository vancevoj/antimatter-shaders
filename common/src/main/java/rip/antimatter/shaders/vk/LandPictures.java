package rip.antimatter.shaders.vk;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.TextureAtlas;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuTextureView;
import org.lwjgl.vulkan.VK12;
import rip.antimatter.api.LandBridge;

/** The pictures of blocks for Antimatter's own distant land on Vulkan ({@link rip.antimatter.shaders.glsl.LandSkins}). */
final class LandPictures {
    private static Image sheet;
    private static Object of;

    private LandPictures() {
    }

    /** Other textures, another sheet. Outside of a pass. */
    static void ready() {
        LandBridge.Skins s = LandBridge.skins();
        if (sheet != null && of == s.of()) return;
        byte[][] levels = new byte[s.levels().length][];
        for (int l = 0; l < levels.length; l++) {
            int[] from = s.levels()[l];
            byte[] to = levels[l] = new byte[from.length * 4];
            for (int i = 0; i < from.length; i++) for (int k = 0; k < 4; k++) to[i * 4 + k] = (byte) (from[i] >> 8 * k); // red is the lowest byte
        }
        close();
        sheet = Image.texture("pictures of distant land", VK12.VK_FORMAT_R8G8B8A8_UNORM, s.size(), s.size() * s.rows(), 1, 2, levels);
        of = s.of();
    }

    static Image sheet() {
        return sheet;
    }

    /** The game's own picture of all blocks, with its coarser ones. What moves in it (water, lava, fire) moves from far away too. */
    static long blocks() {
        return ((VulkanGpuTextureView) Minecraft.getInstance().getTextureManager().getTexture(TextureAtlas.LOCATION_BLOCKS).getTextureView()).vkImageView();
    }

    static void close() {
        if (sheet != null) sheet.close();
        sheet = null;
        of = null;
    }
}
