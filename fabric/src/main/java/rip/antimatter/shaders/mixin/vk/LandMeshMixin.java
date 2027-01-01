package rip.antimatter.shaders.mixin.vk;

import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.SectionBufferBuilder;
import rip.antimatter.shaders.vk.LandPass;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * A layer of land is complete and still in the order in which it was written. This is the last moment for {@link LandPass}: at the end of {@code build} Antimatter puts
 * the faces together by the side they look to, and after that a face at the same place belongs to another block.
 */
@Mixin(SectionBufferBuilder.class)
abstract class LandMeshMixin {
    @Shadow @Final private ChunkSectionLayer layer;

    @Inject(method = "storeMesh", at = @At("RETURN"))
    private void antimatterShaders$blocks(CallbackInfoReturnable<MeshData> cir) {
        if (cir.getReturnValue() != null) LandPass.fill(layer, cir.getReturnValue());
    }
}
