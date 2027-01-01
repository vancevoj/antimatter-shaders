package rip.antimatter.shaders.mixin.vk;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import rip.antimatter.shaders.vk.Tags;
import rip.antimatter.modern.Tagging;
import net.minecraft.client.renderer.StagedVertexBuffer;
import net.minecraft.client.renderer.rendertype.PreparedRenderType;
import net.minecraft.client.renderer.rendertype.RenderType;
import com.mojang.blaze3d.vertex.VertexConsumer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Things with different programs do not share a draw although their material is the same. */
@Mixin(targets = "net.minecraft.client.renderer.feature.RenderTypeFeatureRenderer$Group")
abstract class BuildGroupMixin {
    @Shadow private StagedVertexBuffer.Draw lastDraw;
    @Unique private int antimatterShaders$last;

    @Inject(method = "getVertexBuilder", at = @At("HEAD"))
    private void antimatterShaders$other(RenderType type, CallbackInfoReturnable<VertexConsumer> ci) {
        if (Tagging.building == antimatterShaders$last) return;
        antimatterShaders$last = Tagging.building;
        lastDraw = null;
    }

    @ModifyExpressionValue(method = "getOrAddDraw", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/rendertype/RenderType;prepare()Lnet/minecraft/client/renderer/rendertype/PreparedRenderType;"))
    private PreparedRenderType antimatterShaders$marked(PreparedRenderType p) {
        return Tagging.building == 0 ? p : Tags.markedNow(p);
    }
}
