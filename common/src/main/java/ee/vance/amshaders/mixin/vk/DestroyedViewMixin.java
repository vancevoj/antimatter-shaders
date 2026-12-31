package ee.vance.amshaders.mixin.vk;

import com.mojang.renderpearl.backend.vulkan.VulkanGpuTextureView;
import ee.vance.amshaders.vk.Destroyed;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(VulkanGpuTextureView.class)
abstract class DestroyedViewMixin {
    @Shadow
    public abstract long vkImageView();

    @Inject(method = "destroy", at = @At("HEAD"))
    private void antimatterShaders$gone(CallbackInfo ci) {
        Destroyed.gone(vkImageView());
    }
}
