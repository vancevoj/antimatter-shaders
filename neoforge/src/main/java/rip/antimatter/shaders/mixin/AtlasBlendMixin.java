package rip.antimatter.shaders.mixin;

import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.blaze3d.platform.NativeImage;
import rip.antimatter.shaders.Shaders;
import rip.antimatter.shaders.render.AtlasCycles;
import net.minecraft.client.renderer.texture.SpriteContents;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Leave the tick, unused-sprite check and atlas upload intact. Only bypass the interpolation loop. */
@Mixin(targets = "net.minecraft.client.renderer.texture.SpriteContents$InterpolationData", priority = 900)
abstract class AtlasBlendMixin {
    @Shadow @Final SpriteContents this$0;
    @Shadow @Final private NativeImage[] activeFrame;
    /** The blend of the running upload, read where every build of the game has the values at hand. */
    @Unique private double antimatterShaders$weight;
    @Unique private int antimatterShaders$first, antimatterShaders$next;

    @Inject(method = "uploadInterpolatedFrame", at = @At(value = "FIELD", ordinal = 0,
            target = "Lnet/minecraft/client/renderer/texture/SpriteContents$InterpolationData;activeFrame:[Lcom/mojang/blaze3d/platform/NativeImage;"),
            cancellable = true, require = 0)
    private void antimatterShaders$reuse(CallbackInfo ci, @Local(ordinal = 0) double weight,
            @Local(ordinal = 0) int x, @Local(ordinal = 1) int y, @Local(ordinal = 2) int first,
            @Local(ordinal = 3) int next, @Local(ordinal = 4) int level) {
        if (level != 0) return;
        antimatterShaders$weight = weight;
        antimatterShaders$first = first;
        antimatterShaders$next = next;
        AtlasCycles cycles = Shaders.animationCycles();
        if (cycles != null && cycles.restore(this$0, activeFrame, first, next, weight)) {
            ((AtlasUpload) (Object) this$0).antimatterShaders$upload(x, y, 0, 0, activeFrame);
            ci.cancel();
        }
    }

    @Inject(method = "uploadInterpolatedFrame", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/texture/SpriteContents;upload(IIII[Lcom/mojang/blaze3d/platform/NativeImage;)V"),
            require = 0)
    private void antimatterShaders$remember(CallbackInfo ci) {
        AtlasCycles cycles = Shaders.animationCycles();
        if (cycles != null) cycles.store(this$0, activeFrame, antimatterShaders$first, antimatterShaders$next, antimatterShaders$weight);
    }
}
