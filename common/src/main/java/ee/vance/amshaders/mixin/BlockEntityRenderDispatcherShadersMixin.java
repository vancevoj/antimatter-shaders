package ee.vance.amshaders.mixin;

import ee.vance.amshaders.Shaders;
import ee.vance.amshaders.render.Draw;
import ee.vance.amshaders.render.Pipeline;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * A block entity's vertices are written under its tag: gbuffers_block and its blockEntityId (block.properties). Plain
 * head and return hooks, after other mods' (Antimatter's replay returns early at the head for cached ones: they are
 * tagged by its own host hooks).
 */
@Mixin(value = BlockEntityRenderDispatcher.class, priority = 1100)
abstract class BlockEntityRenderDispatcherShadersMixin {
    @Inject(method = "render(Lnet/minecraft/world/level/block/entity/BlockEntity;FLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;)V",
            at = @At("HEAD"))
    private void antimatterShaders$enter(BlockEntity be, float partialTick, com.mojang.blaze3d.vertex.PoseStack poseStack,
                                         net.minecraft.client.renderer.MultiBufferSource buffer, CallbackInfo ci) {
        if (Draw.on) {
            Pipeline p = Shaders.frame();
            Draw.enter(p != null ? p.blockEntityTag(be) : Draw.NO_TAG);
        }
    }

    @Inject(method = "render(Lnet/minecraft/world/level/block/entity/BlockEntity;FLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;)V",
            at = @At("RETURN"))
    private void antimatterShaders$exit(CallbackInfo ci) {
        if (Draw.on) {
            Draw.exit();
        }
    }
}
