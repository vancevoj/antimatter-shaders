package rip.antimatter.shaders.mixin.vk;

import com.mojang.blaze3d.vertex.PoseStack;
import rip.antimatter.shaders.vk.Hand;
import net.minecraft.client.renderer.FirstPersonHandsAndItemsRenderer;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.state.level.FirstPersonHandsAndItemsRenderState;
import net.minecraft.client.renderer.state.level.PlayerRenderState;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Solid and blended hands are noted down apart. */
@Mixin(FirstPersonHandsAndItemsRenderer.class)
abstract class HandArmMixin {
    @Inject(method = "submitArmWithItem", at = @At("HEAD"), cancellable = true)
    private void antimatterShaders$half(PlayerRenderState player, FirstPersonHandsAndItemsRenderState state, float partial, float xRot, InteractionHand hand, float attack, ItemStack item, float height,
                                        PoseStack poses, SubmitNodeCollector out, int light, CallbackInfo ci) {
        if (Hand.skips(item)) ci.cancel();
    }
}
