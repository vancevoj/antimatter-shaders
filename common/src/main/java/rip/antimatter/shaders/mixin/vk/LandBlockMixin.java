package rip.antimatter.shaders.mixin.vk;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import rip.antimatter.shaders.vk.LandData;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.client.renderer.block.BlockQuadOutput;
import net.minecraft.client.renderer.block.FluidRenderer;
import net.minecraft.client.renderer.block.ModelBlockRenderer;
import net.minecraft.client.renderer.block.dispatch.BlockStateModel;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.SectionCompiler;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Which block the faces being written belong to. "compile*": NeoForge has a second one that does the work (with geometry of other mods), the game's only calls it there. */
@Mixin(SectionCompiler.class)
abstract class LandBlockMixin {
    @Inject(method = "compile*", at = @At("HEAD"))
    private void antimatterShaders$begin(CallbackInfoReturnable<SectionCompiler.Results> ci) {
        LandData.begin();
    }

    @Inject(method = "compile*", at = @At("RETURN"))
    private void antimatterShaders$end(CallbackInfoReturnable<SectionCompiler.Results> ci) {
        LandData.end();
    }

    @WrapOperation(method = "compile*", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/block/ModelBlockRenderer;tesselateBlock(Lnet/minecraft/client/renderer/block/BlockQuadOutput;FFFLnet/minecraft/client/renderer/block/BlockAndTintGetter;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/client/renderer/block/dispatch/BlockStateModel;J)V"))
    private void antimatterShaders$block(ModelBlockRenderer renderer, BlockQuadOutput output, float x, float y, float z, BlockAndTintGetter level, BlockPos pos, BlockState state, BlockStateModel model,
                                         long seed, Operation<Void> original) {
        LandData data = LandData.mine();
        if (data != null) data.block(level, pos, state, false);
        original.call(renderer, output, x, y, z, level, pos, state, model, seed);
    }

    @WrapOperation(method = "compile*", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/block/FluidRenderer;tesselate(Lnet/minecraft/client/renderer/block/BlockAndTintGetter;Lnet/minecraft/core/BlockPos;Lnet/minecraft/client/renderer/block/FluidRenderer$Output;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/material/FluidState;)V"))
    private void antimatterShaders$fluid(FluidRenderer renderer, BlockAndTintGetter level, BlockPos pos, FluidRenderer.Output output, BlockState state, FluidState fluid, Operation<Void> original) {
        LandData data = LandData.mine();
        if (data != null) data.block(level, pos, fluid.createLegacyBlock(), true);
        original.call(renderer, level, pos, output, state, fluid);
    }

    @ModifyVariable(method = "getOrBeginLayer", at = @At("HEAD"), argsOnly = true)
    private ChunkSectionLayer antimatterShaders$layer(ChunkSectionLayer own) {
        LandData data = LandData.mine();
        return data != null ? data.layer(own) : own;
    }
}
