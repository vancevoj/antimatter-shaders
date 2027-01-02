package rip.antimatter.shaders.mixin.vk;

import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import rip.antimatter.shaders.Shaders;
import rip.antimatter.shaders.vk.Gpu;
import rip.antimatter.shaders.vk.World;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(VulkanDevice.class)
abstract class DeviceCloseMixin {
    @Inject(method = "close", at = @At("HEAD"))
    private void antimatterShaders$rest(CallbackInfo ci) {
        Shaders.quit();
        World.stop();
        Gpu.end();
    }
}
