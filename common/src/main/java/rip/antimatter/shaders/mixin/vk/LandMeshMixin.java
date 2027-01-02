package rip.antimatter.shaders.mixin.vk;

import rip.antimatter.shaders.vk.LandTags;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.CompiledSectionMesh;
import net.minecraft.client.renderer.chunk.SectionCompiler;
import net.minecraft.client.renderer.chunk.TranslucencyPointOfView;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(CompiledSectionMesh.class)
abstract class LandMeshMixin implements LandTags.Layers {
    @Unique private long[][] antimatterShaders$layers;

    @Inject(method = "<init>", at = @At("RETURN"))
    private void antimatterShaders$built(TranslucencyPointOfView view, SectionCompiler.Results results, long start, CallbackInfo ci) {
        for (var e : results.renderedLayers.entrySet()) {
            long[] data = e.getValue().antimatter$materials;
            if (data == null) continue;
            if (antimatterShaders$layers == null) antimatterShaders$layers = new long[ChunkSectionLayer.values().length][];
            antimatterShaders$layers[e.getKey().ordinal()] = data;
        }
    }

    @Override
    public long[] antimatterShaders$tags(ChunkSectionLayer layer) {
        return antimatterShaders$layers == null ? null : antimatterShaders$layers[layer.ordinal()];
    }
}
