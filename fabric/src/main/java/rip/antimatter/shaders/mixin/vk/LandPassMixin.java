package rip.antimatter.shaders.mixin.vk;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.blaze3d.vertex.SectionBufferBuilder;
import rip.antimatter.shaders.vk.LandPass;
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
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Map;

/** Fabric API's renderer writes faces of land past the game's own methods: {@link LandPass} counts them block by block and fills in what packs ask for when a layer is finished ({@link LandMeshMixin}). */
@Mixin(SectionCompiler.class)
abstract class LandPassMixin {
    @Inject(method = "compile", at = @At("HEAD"))
    private void antimatterShaders$begin(CallbackInfoReturnable<SectionCompiler.Results> cir) {
        LandPass.begin();
    }

    @Inject(method = "compile", at = @At("RETURN"))
    private void antimatterShaders$end(CallbackInfoReturnable<SectionCompiler.Results> cir) {
        LandPass.end();
    }

    @WrapOperation(method = "compile", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/block/ModelBlockRenderer;tesselateBlock(Lnet/minecraft/client/renderer/block/BlockQuadOutput;FFFLnet/minecraft/client/renderer/block/BlockAndTintGetter;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/client/renderer/block/dispatch/BlockStateModel;J)V"))
    private void antimatterShaders$blockDone(ModelBlockRenderer renderer, BlockQuadOutput output, float x, float y, float z, BlockAndTintGetter level, BlockPos pos, BlockState state, BlockStateModel model,
                                             long seed, Operation<Void> original, @Local Map<ChunkSectionLayer, SectionBufferBuilder> started) {
        original.call(renderer, output, x, y, z, level, pos, state, model, seed);
        LandPass.after(started, level, pos, state, false);
    }

    @WrapOperation(method = "compile", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/block/FluidRenderer;tesselate(Lnet/minecraft/client/renderer/block/BlockAndTintGetter;Lnet/minecraft/core/BlockPos;Lnet/minecraft/client/renderer/block/FluidRenderer$Output;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/material/FluidState;)V"))
    private void antimatterShaders$fluidDone(FluidRenderer renderer, BlockAndTintGetter level, BlockPos pos, FluidRenderer.Output output, BlockState state, FluidState fluid, Operation<Void> original,
                                             @Local Map<ChunkSectionLayer, SectionBufferBuilder> started) {
        original.call(renderer, level, pos, output, state, fluid);
        LandPass.after(started, level, pos, fluid.createLegacyBlock(), true);
    }
}
