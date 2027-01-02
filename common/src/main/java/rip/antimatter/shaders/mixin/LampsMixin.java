package rip.antimatter.shaders.mixin;

import rip.antimatter.shaders.lamps.PlacedLamps;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** A lamp was placed, a wall built, a chunk has come: the colours of placed lamps are made again. */
@Mixin(ClientLevel.class)
abstract class LampsMixin {
    @Inject(method = "setBlocksDirty", at = @At("HEAD"))
    private void antimatterShaders$lamp(BlockPos pos, BlockState was, BlockState is, CallbackInfo ci) {
        PlacedLamps.changed(pos, was, is);
    }

    @Inject(method = "onChunkLoaded", at = @At("RETURN"))
    private void antimatterShaders$lamps(ChunkPos pos, CallbackInfo ci) {
        PlacedLamps.loaded(pos.x(), pos.z());
    }
}
