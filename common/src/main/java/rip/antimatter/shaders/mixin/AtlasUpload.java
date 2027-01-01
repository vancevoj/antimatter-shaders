package rip.antimatter.shaders.mixin;

import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.renderer.texture.SpriteContents;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(SpriteContents.class)
public interface AtlasUpload {
    @Invoker("upload")
    void antimatterShaders$upload(int x, int y, int u, int v, NativeImage[] pixels);
}
