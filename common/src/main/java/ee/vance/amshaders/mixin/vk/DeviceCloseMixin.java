package ee.vance.amshaders.mixin.vk;

import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import ee.vance.amshaders.Shaders;
import ee.vance.amshaders.vk.Gpu;
import ee.vance.amshaders.vk.World;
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
