package rip.antimatter.shaders.mixin.vk;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import rip.antimatter.shaders.vk.LandData;
import rip.antimatter.shaders.vk.LandTags;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.SectionMesh;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher.RenderSectionBufferSlice;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Include returns added by the optional core uploader. */
@Mixin(value = SectionRenderDispatcher.class, priority = 1100)
abstract class LandSliceMixin {
    @WrapMethod(method = "getRenderSectionSlice")
    private RenderSectionBufferSlice antimatterShaders$record(SectionMesh mesh, ChunkSectionLayer layer,
                                                               Operation<RenderSectionBufferSlice> original) {
        RenderSectionBufferSlice slice = original.call(mesh, layer);
        if (slice != null && LandData.on() && mesh instanceof LandTags.Layers tagged) {
            long[] values = tagged.antimatterShaders$tags(layer);
            if (values != null) LandTags.install(slice.vertexBuffer(), slice.vertexBufferOffset(), values);
        }
        return slice;
    }

    @Inject(method = "dispose", at = @At("RETURN"))
    private void antimatterShaders$release(CallbackInfo ci) {
        LandTags.releaseClosed();
    }
}
