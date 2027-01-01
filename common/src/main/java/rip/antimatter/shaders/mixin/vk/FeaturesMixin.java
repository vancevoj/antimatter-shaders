package rip.antimatter.shaders.mixin.vk;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.mojang.renderpearl.backend.vulkan.VulkanFeatureSets;
import com.mojang.renderpearl.backend.vulkan.init.FeatureSet;
import rip.antimatter.shaders.vk.Features;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import java.util.HashSet;
import java.util.Set;

/** The device is made with what packs may need, each only where the card has it. */
@Mixin(VulkanFeatureSets.class)
abstract class FeaturesMixin {
    @ModifyReturnValue(method = "optionalFeatureSets", at = @At("RETURN"))
    private static Set<FeatureSet> antimatterShaders$more(Set<FeatureSet> sets) {
        Set<FeatureSet> all = new HashSet<>(sets);
        Features.add(all);
        return all;
    }
}
