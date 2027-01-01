package rip.antimatter.shaders.mixin.vk;

import com.mojang.blaze3d.resource.GraphicsResourceAllocator;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import rip.antimatter.shaders.vk.World;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** What belongs to the pack is noted down and written before the world's pass opens. */
@Mixin(LevelRenderer.class)
abstract class WorldBeginMixin {
    @Inject(method = "render", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/feature/FeatureRenderDispatcher;prepareFrame(Lnet/minecraft/client/renderer/SubmitNodeStorage;)Lnet/minecraft/client/renderer/feature/FeatureRenderDispatcher$PreparedFrame;", shift = At.Shift.AFTER))
    private void antimatterShaders$written(GraphicsResourceAllocator allocator, boolean outline, CameraRenderState camera, GpuBufferSlice fog, boolean depth, CallbackInfo ci) {
        World.written();
    }
}
