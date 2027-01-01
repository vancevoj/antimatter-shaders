package rip.antimatter.shaders.mixin.vk;

import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.blaze3d.vertex.SectionBufferBuilder;
import rip.antimatter.shaders.vk.LandData;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Faces of land carry what packs want to know (see {@link LandData}). */
@Mixin(SectionBufferBuilder.class)
abstract class LandFaceMixin {
    /** Builders live for one section on one thread, and what that section began with holds for all of them. */
    @Unique private final LandData antimatterShaders$data = LandData.mine();

    @Inject(method = "addQuad(Lnet/minecraft/client/resources/model/geometry/BakedQuad;FFFIIJ)V", at = @At("RETURN"))
    private void antimatterShaders$face(BakedQuad quad, float x, float y, float z, int color, int brightness, long light, CallbackInfo ci, @Local(ordinal = 1) long pointer) {
        if (antimatterShaders$data != null) antimatterShaders$data.face(pointer, quad, brightness);
    }

    @Inject(method = "writeBakedQuad", at = @At("RETURN"))
    private void antimatterShaders$quad(BakedQuad quad, CallbackInfo ci, @Local(ordinal = 0) long end) {
        if (antimatterShaders$data != null) LandData.quad(end - 128);
    }
}
