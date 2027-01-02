package rip.antimatter.shaders.mixin.vk;

import net.minecraft.client.renderer.StagedVertexBuffer;
import net.minecraft.client.renderer.feature.FeatureRenderDispatcher;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(FeatureRenderDispatcher.class)
public interface DispatcherAccess {
    @Mutable
    @Final
    @Accessor("stagedVertexBuffer")
    void antimatterShaders$buffer(StagedVertexBuffer buffer);
}
