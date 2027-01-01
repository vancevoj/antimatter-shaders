package rip.antimatter.shaders.mixin.vk;

import rip.antimatter.shaders.vk.Renderer;
import net.minecraft.client.renderer.GameRenderer;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

/** The matrix the world is drawn with, walking sway and all. */
@Mixin(GameRenderer.class)
abstract class MatricesMixin {
    @ModifyArg(method = "renderLevel", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/ProjectionMatrixBuffer;getBuffer(Lorg/joml/Matrix4f;)Lcom/mojang/renderpearl/api/buffers/GpuBufferSlice;"))
    private Matrix4f antimatterShaders$projection(Matrix4f m) {
        Renderer.PROJECTION.set(m);
        return m;
    }
}
