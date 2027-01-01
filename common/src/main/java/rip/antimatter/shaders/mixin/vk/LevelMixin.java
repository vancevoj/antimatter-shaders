package rip.antimatter.shaders.mixin.vk;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.resource.GraphicsResourceAllocator;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.pipeline.RenderPassLayout;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import rip.antimatter.shaders.vk.Level;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Optional;
import java.util.OptionalDouble;
import java.util.function.Supplier;

/** Where the world begins, where its solid part is done, and which of the game's passes is the world's. */
@Mixin(LevelRenderer.class)
abstract class LevelMixin {
    @Inject(method = "render", at = @At("HEAD"))
    private void antimatterShaders$begin(GraphicsResourceAllocator allocator, boolean outline, CameraRenderState camera, GpuBufferSlice fog, boolean depth, CallbackInfo ci) {
        Level.begin(camera);
    }

    @WrapOperation(method = "lambda$addMainPass$0", at = @At(value = "INVOKE", target = "Lcom/mojang/renderpearl/api/commands/CommandEncoder;createRenderPass(Ljava/util/function/Supplier;Lcom/mojang/renderpearl/api/pipeline/RenderPassLayout;Lcom/mojang/renderpearl/api/textures/GpuTextureView;Ljava/util/Optional;Lcom/mojang/renderpearl/api/textures/GpuTextureView;Ljava/util/OptionalDouble;)Lcom/mojang/renderpearl/api/commands/RenderPass;"))
    private RenderPass antimatterShaders$world(CommandEncoder encoder, Supplier<String> label, RenderPassLayout layout, GpuTextureView color, Optional<?> clear, GpuTextureView depth, OptionalDouble far,
                                               Operation<RenderPass> original) {
        Level.next = true;
        try {
            return original.call(encoder, label, layout, color, clear, depth, far);
        } finally {
            Level.next = false;
        }
    }

    @Inject(method = "executeClassicTransparency", at = @At("HEAD"))
    private void antimatterShaders$translucents(CallbackInfo ci) {
        Level.translucents();
    }
}
