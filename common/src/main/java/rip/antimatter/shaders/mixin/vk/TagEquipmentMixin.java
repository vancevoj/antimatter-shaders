package rip.antimatter.shaders.mixin.vk;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.mojang.blaze3d.vertex.PoseStack;
import rip.antimatter.shaders.vk.Tags;
import rip.antimatter.modern.Tagging;
import net.minecraft.client.model.Model;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.layers.EquipmentLayerRenderer;
import net.minecraft.client.resources.model.EquipmentClientInfo;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.equipment.EquipmentAsset;
import org.spongepowered.asm.mixin.Mixin;

/** Armour on a body is drawn as the item it is. */
@Mixin(EquipmentLayerRenderer.class)
abstract class TagEquipmentMixin {
    @WrapMethod(method = "renderLayers(Lnet/minecraft/client/resources/model/EquipmentClientInfo$LayerType;Lnet/minecraft/resources/ResourceKey;Lnet/minecraft/client/model/Model;Ljava/lang/Object;Lnet/minecraft/world/item/ItemStack;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;ILnet/minecraft/resources/Identifier;II)V")
    private void antimatterShaders$item(EquipmentClientInfo.LayerType type, ResourceKey<EquipmentAsset> asset, Model<?> model, Object state, ItemStack item, PoseStack poses, SubmitNodeCollector out, int light,
                                       Identifier texture, int outline, int order, Operation<Void> original) {
        if (Tagging.tagger == null) {
            original.call(type, asset, model, state, item, poses, out, light, texture, outline, order);
            return;
        }
        Tags.item(Tags.item(item));
        try {
            original.call(type, asset, model, state, item, poses, out, light, texture, outline, order);
        } finally {
            Tags.leave();
        }
    }
}
