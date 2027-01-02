package rip.antimatter.shaders.mixin.plain;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import rip.antimatter.shaders.Shaders;
import net.minecraft.client.Camera;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.LightTexture;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

/**
 * View bobbing and the hurt tilt go into the view matrix while a pack is on. The game puts them into the projection,
 * but packs take gbufferProjection for a clean perspective (many rebuild positions from depth with its diagonal alone),
 * so their light, shadows and fog would sway with every step. What is drawn is the same, only the other matrix has it.
 */
@Mixin(GameRenderer.class)
abstract class BobMixin {
    @Unique private PoseStack antimatterShaders$bob;

    @WrapOperation(method = "renderLevel", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/GameRenderer;bobHurt(Lcom/mojang/blaze3d/vertex/PoseStack;F)V"))
    private void antimatterShaders$hurt(GameRenderer self, PoseStack projection, float partial, Operation<Void> original) {
        PoseStack bob = null;
        if (Shaders.enabled()) {
            bob = new PoseStack();
            original.call(self, bob, partial);
            if (!Shaders.bobIntoModelView(bob.last().pose())) bob = null;
        }
        antimatterShaders$bob = bob;
        if (bob == null) original.call(self, projection, partial);
    }

    @WrapOperation(method = "renderLevel", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/GameRenderer;bobView(Lcom/mojang/blaze3d/vertex/PoseStack;F)V"))
    private void antimatterShaders$walk(GameRenderer self, PoseStack projection, float partial, Operation<Void> original) {
        PoseStack bob = antimatterShaders$bob;
        original.call(self, bob != null ? bob : projection, partial);
        if (bob != null) Shaders.bobIntoModelView(bob.last().pose());
    }

    /** After the frustum was made from the camera alone, as always. The hand starts from a fresh matrix afterwards. */
    @WrapOperation(method = "renderLevel", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/LevelRenderer;renderLevel(Lcom/mojang/blaze3d/vertex/PoseStack;FJZLnet/minecraft/client/Camera;Lnet/minecraft/client/renderer/GameRenderer;Lnet/minecraft/client/renderer/LightTexture;Lorg/joml/Matrix4f;)V"))
    private void antimatterShaders$level(LevelRenderer level, PoseStack view, float partial, long nanos, boolean outline, Camera camera, GameRenderer renderer,
                                         LightTexture light, Matrix4f projection, Operation<Void> original) {
        PoseStack bob = antimatterShaders$bob;
        antimatterShaders$bob = null;
        if (bob != null) {
            view.last().pose().mulLocal(bob.last().pose());
            view.last().normal().mulLocal(bob.last().normal());
            RenderSystem.setInverseViewRotationMatrix(new Matrix3f(view.last().normal()).invert());
        }
        original.call(level, view, partial, nanos, outline, camera, renderer, light, projection);
    }
}
