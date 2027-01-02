package rip.antimatter.shaders.mixin;

import rip.antimatter.shaders.Shaders;
import rip.antimatter.shaders.render.Draw;
import rip.antimatter.shaders.render.Pipeline;
import rip.antimatter.api.ShaderBridge;
import net.minecraft.client.renderer.entity.ItemRenderer;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * An item's vertices (held, dropped, in frames, on armour stands, in hand) are written under its item.properties id:
 * currentRenderedItemId per draw, batches split where another item starts one. Only during a pack frame.
 */
@Mixin(value = ItemRenderer.class, priority = 1100)
abstract class ItemRendererShadersMixin {
    @Inject(method = "render(Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/item/ItemDisplayContext;ZLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;IILnet/minecraft/client/resources/model/BakedModel;)V",
            at = @At("HEAD"))
    private void antimatterShaders$enter(ItemStack stack, net.minecraft.world.item.ItemDisplayContext context, boolean leftHand,
                                         com.mojang.blaze3d.vertex.PoseStack poseStack, net.minecraft.client.renderer.MultiBufferSource buffer,
                                         int light, int overlay, net.minecraft.client.resources.model.BakedModel model, CallbackInfo ci) {
        if (Draw.on) {
            Pipeline p = Shaders.frame();
            int id = p != null && p.ids != null ? p.ids.renderedItem(stack) : 0; // block items: their block's id
            if (ShaderBridge.recording(buffer)) ShaderBridge.recordItem(buffer, id);
            else Draw.enterItem(id);
        }
    }

    @Inject(method = "render(Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/item/ItemDisplayContext;ZLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;IILnet/minecraft/client/resources/model/BakedModel;)V",
            at = @At("RETURN"))
    private void antimatterShaders$exit(ItemStack stack, net.minecraft.world.item.ItemDisplayContext context, boolean leftHand,
                                        com.mojang.blaze3d.vertex.PoseStack poseStack, net.minecraft.client.renderer.MultiBufferSource buffer,
                                        int light, int overlay, net.minecraft.client.resources.model.BakedModel model, CallbackInfo ci) {
        if (Draw.on) {
            if (ShaderBridge.recording(buffer)) ShaderBridge.recordItemEnd(buffer);
            else Draw.exitItem();
        }
    }
}
