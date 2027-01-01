package rip.antimatter.shaders.mixin.vk;

import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import rip.antimatter.shaders.vk.Casters;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.chunk.ChunkSectionsToRender;
import net.minecraft.client.renderer.feature.FeatureRenderDispatcher;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** The entities of this frame, already written: the light draws them too. */
@Mixin(LevelRenderer.class)
abstract class CasterFrameMixin {
    @Inject(method = "lambda$addMainPass$0", at = @At("HEAD"))
    private void antimatterShaders$seen(GpuBufferSlice fog, FeatureRenderDispatcher.PreparedFrame frame, boolean improved, ChunkSectionsToRender land, boolean a, boolean b, CallbackInfo ci) {
        Casters.seen = frame;
    }

    @Inject(method = "lambda$addMainPass$0", at = @At("RETURN"))
    private void antimatterShaders$gone(CallbackInfo ci) {
        Casters.seen = null;
    }
}
