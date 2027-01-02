package rip.antimatter.shaders.mixin.vk;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.mojang.blaze3d.vertex.PoseStack;
import rip.antimatter.shaders.vk.Tags;
import rip.antimatter.modern.Tagging;
import net.minecraft.client.renderer.SubmitNodeCollection;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.block.MovingBlockRenderState;
import net.minecraft.client.renderer.feature.QuadParticleFeatureRenderer;
import net.minecraft.client.renderer.feature.phase.SimpleFeatureRenderPhase;
import net.minecraft.client.renderer.state.level.QuadParticleRenderState;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Whatever is noted down for the world carries whose it is, unless a core of the crowd wrote that already. */
@Mixin(SubmitNodeCollection.class)
abstract class TagCollectMixin {
    @Shadow @Final public SimpleFeatureRenderPhase solid;
    @Shadow @Final public SimpleFeatureRenderPhase afterTerrain;

    @ModifyVariable(method = {"submitModel", "submitCrumblingOverlay", "submitBlockModel", "submitItem"}, at = @At("HEAD"), argsOnly = true, ordinal = 1)
    private int antimatterShaders$overlay(int overlay) {
        return Tagging.tagger == null ? overlay : Tags.overlayNow(overlay);
    }

    @ModifyVariable(method = "submitCustomGeometry", at = @At("HEAD"), argsOnly = true)
    private SubmitNodeCollector.CustomGeometryRenderer antimatterShaders$geometry(SubmitNodeCollector.CustomGeometryRenderer geometry) {
        return Tagging.tagger == null ? geometry : Tags.geometryNow(geometry);
    }

    @Inject(method = "submitMovingBlock", at = @At("HEAD"))
    private void antimatterShaders$moving(PoseStack poses, MovingBlockRenderState block, int outline, CallbackInfo ci) {
        if (Tagging.tagger != null && Tags.noted() != 0) ((Tags.Noted) block).antimatterShaders$tag(Tags.noted());
    }

    @Inject(method = "submitNameTag", at = @At("HEAD"))
    private void antimatterShaders$name(CallbackInfo ci) {
        Tags.naming = true;
    }

    @Inject(method = "submitNameTag", at = @At("RETURN"))
    private void antimatterShaders$named(CallbackInfo ci) {
        Tags.naming = false;
    }

    /** particles.ordering of the pack: all before the deferred passes, or all after them. */
    @WrapMethod(method = "submitQuadParticleGroup")
    private void antimatterShaders$particles(QuadParticleRenderState particles, Operation<Void> original) {
        int order = Tagging.tagger == null ? 0 : Tags.particles();
        if (order == 0) {
            original.call(particles);
            return;
        }
        SimpleFeatureRenderPhase to = order < 0 ? solid : afterTerrain;
        to.submit(new QuadParticleFeatureRenderer.Submit(particles, false));
        to.submit(new QuadParticleFeatureRenderer.Submit(particles, true));
    }
}
