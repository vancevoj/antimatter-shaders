package rip.antimatter.shaders.mixin;

import rip.antimatter.shaders.render.Draw;
import rip.antimatter.shaders.render.Hand;
import net.minecraft.client.renderer.ItemInHandRenderer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * First person: a held block whose block is translucent terrain (glass panes, ice, slime) draws with gbuffers_hand_water,
 * everything else with gbuffers_hand. Third person (an entity's held item) keeps the entity's tag.
 */
@Mixin(value = ItemInHandRenderer.class, priority = 1100)
abstract class ItemInHandRendererShadersMixin {
    @Inject(method = "renderItem", at = @At("HEAD"))
    private void antimatterShaders$enter(LivingEntity entity, ItemStack stack, ItemDisplayContext context, boolean leftHand,
                                         com.mojang.blaze3d.vertex.PoseStack poseStack, net.minecraft.client.renderer.MultiBufferSource buffer,
                                         int seed, CallbackInfo ci) {
        if (Draw.on && Draw.phase == Draw.HAND_PHASE) {
            Draw.enter(Draw.tag(Hand.translucent(stack) ? Draw.HAND_TRANSLUCENT : Draw.HAND, -1));
        }
    }

    @Inject(method = "renderItem", at = @At("RETURN"))
    private void antimatterShaders$exit(CallbackInfo ci) {
        if (Draw.on && Draw.phase == Draw.HAND_PHASE) {
            Draw.exit();
        }
    }
}
