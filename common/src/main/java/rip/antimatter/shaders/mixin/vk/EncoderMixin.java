package rip.antimatter.shaders.mixin.vk;

import com.mojang.renderpearl.api.commands.RenderPassDescriptor;
import com.mojang.renderpearl.backend.api.RenderPassBackend;
import com.mojang.renderpearl.backend.vulkan.VulkanCommandEncoder;
import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import com.mojang.renderpearl.backend.vulkan.VulkanRenderPass;
import rip.antimatter.shaders.vk.EncoderAccess;
import rip.antimatter.shaders.vk.Level;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** The game's pass for the world is the pack's while one draws. */
@Mixin(VulkanCommandEncoder.class)
abstract class EncoderMixin implements EncoderAccess {
    @Shadow @Final private VulkanDevice device;
    @Shadow private long currentSubmitIndex;
    @Shadow private VulkanRenderPass currentRenderPass;

    @Override
    public VulkanDevice antimatterShaders$device() {
        return device;
    }

    @Override
    public long antimatterShaders$submit() {
        return currentSubmitIndex;
    }

    @Inject(method = "createRenderPass", at = @At("HEAD"), cancellable = true)
    private void antimatterShaders$open(RenderPassDescriptor descriptor, CallbackInfoReturnable<RenderPassBackend> ci) {
        VulkanRenderPass ours = Level.open(descriptor);
        if (ours == null) return;
        currentRenderPass = ours;
        ci.setReturnValue(ours);
    }

    @Inject(method = "submitRenderPass", at = @At("HEAD"), cancellable = true)
    private void antimatterShaders$close(CallbackInfo ci) {
        if (!Level.close(currentRenderPass)) return;
        currentRenderPass = null;
        ci.cancel();
    }
}
