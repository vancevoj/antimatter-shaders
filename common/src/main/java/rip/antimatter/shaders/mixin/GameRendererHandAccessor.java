package rip.antimatter.shaders.mixin;

import net.minecraft.client.Camera;
import net.minecraft.client.renderer.GameRenderer;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

/** Vanilla's hand render, called early for the pack's opaque hand pass. */
@Mixin(GameRenderer.class)
public interface GameRendererHandAccessor {
    @Invoker("renderItemInHand")
    void antimatterShaders$renderItemInHand(Camera camera, float partialTick, Matrix4f view);

    @Accessor("renderHand")
    boolean antimatterShaders$renderHand();
}
