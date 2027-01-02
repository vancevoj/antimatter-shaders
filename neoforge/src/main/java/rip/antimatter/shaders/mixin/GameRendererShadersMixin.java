package rip.antimatter.shaders.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import rip.antimatter.shaders.Shaders;
import rip.antimatter.shaders.render.Hand;
import rip.antimatter.shaders.render.Roles;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.ItemInHandRenderer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.ShaderInstance;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * The chunk layer shaders become the pack's gbuffers programs while a pack is on (every draw path, vanilla's and
 * Antimatter's terrain store, asks these getters), the hand keeps the world's depth, and the frame ends with the pack's
 * composite and final passes.
 */
@Mixin(GameRenderer.class)
abstract class GameRendererShadersMixin {
    /** Far land that a pack draws with its programs for near land lies in the same depth. */
    @Inject(method = "getDepthFar", at = @At("RETURN"), cancellable = true)
    private void antimatterShaders$farPlane(CallbackInfoReturnable<Float> cir) {
        float to = rip.antimatter.shaders.compat.OwnLand.farPlane(cir.getReturnValueF());
        if (to != cir.getReturnValueF()) cir.setReturnValue(to);
    }

    @Inject(method = "getRendertypeSolidShader", at = @At("HEAD"), cancellable = true)
    private static void antimatterShaders$solid(CallbackInfoReturnable<ShaderInstance> cir) {
        ShaderInstance s = Shaders.gbuffers(Roles.SOLID);
        if (s != null) {
            cir.setReturnValue(s);
        }
    }

    @Inject(method = "getRendertypeCutoutMippedShader", at = @At("HEAD"), cancellable = true)
    private static void antimatterShaders$cutoutMipped(CallbackInfoReturnable<ShaderInstance> cir) {
        ShaderInstance s = Shaders.gbuffers(Roles.CUTOUT_MIPPED);
        if (s != null) {
            cir.setReturnValue(s);
        }
    }

    @Inject(method = "getRendertypeCutoutShader", at = @At("HEAD"), cancellable = true)
    private static void antimatterShaders$cutout(CallbackInfoReturnable<ShaderInstance> cir) {
        ShaderInstance s = Shaders.gbuffers(Roles.CUTOUT);
        if (s != null) {
            cir.setReturnValue(s);
        }
    }

    @Inject(method = "getRendertypeTranslucentShader", at = @At("HEAD"), cancellable = true)
    private static void antimatterShaders$translucent(CallbackInfoReturnable<ShaderInstance> cir) {
        ShaderInstance s = Shaders.gbuffers(Roles.TRANSLUCENT);
        if (s != null) {
            cir.setReturnValue(s);
        }
    }

    @Inject(method = "getRendertypeTripwireShader", at = @At("HEAD"), cancellable = true)
    private static void antimatterShaders$tripwire(CallbackInfoReturnable<ShaderInstance> cir) {
        ShaderInstance s = Shaders.gbuffers(Roles.TRIPWIRE);
        if (s != null) {
            cir.setReturnValue(s);
        }
    }

    /** Vanilla clears depth before the hand; with a pack the hand is drawn in front by depth range instead. */
    @WrapOperation(method = "renderLevel", at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/systems/RenderSystem;clear(IZ)V"))
    private void antimatterShaders$handClear(int mask, boolean osx, Operation<Void> original) {
        if (!Shaders.beforeHand()) {
            original.call(mask, osx);
        }
    }

    /**
     * View bobbing (and the hurt tilt) go into the model view while an OptiFine format pack draws: since 1.20.5 vanilla
     * multiplies them into the projection, but packs take gbufferProjection for a clean perspective (many rebuild view
     * positions from depth with its diagonal alone), so their light, shadows and fog swayed with every step. The
     * product the world is drawn with is the same; only which matrix carries the bob changes.
     */
    @WrapOperation(method = "renderLevel", at = @At(value = "INVOKE", target = "Lorg/joml/Matrix4f;mul(Lorg/joml/Matrix4fc;)Lorg/joml/Matrix4f;", ordinal = 0),
            require = 0)
    private Matrix4f antimatterShaders$bobOut(Matrix4f projection, Matrix4fc bob, Operation<Matrix4f> original) {
        if (Shaders.bobIntoModelView(bob)) {
            return projection;
        }
        return original.call(projection, bob);
    }

    @WrapOperation(method = "renderLevel", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/LevelRenderer;renderLevel(Lnet/minecraft/client/DeltaTracker;ZLnet/minecraft/client/Camera;Lnet/minecraft/client/renderer/GameRenderer;Lnet/minecraft/client/renderer/LightTexture;Lorg/joml/Matrix4f;Lorg/joml/Matrix4f;)V"),
            require = 0)
    private void antimatterShaders$bobIn(net.minecraft.client.renderer.LevelRenderer level, DeltaTracker delta, boolean outline, net.minecraft.client.Camera camera,
                                         GameRenderer gameRenderer, net.minecraft.client.renderer.LightTexture light, Matrix4f view, Matrix4f projection,
                                         Operation<Void> original) {
        original.call(level, delta, outline, camera, gameRenderer, light, Shaders.bobbedView(view), projection);
    }

    @WrapOperation(method = "renderLevel", at = @At(value = "INVOKE", target = "Lnet/neoforged/neoforge/client/ClientHooks;dispatchRenderStage(Lnet/neoforged/neoforge/client/event/RenderLevelStageEvent$Stage;Lnet/minecraft/client/renderer/LevelRenderer;Lcom/mojang/blaze3d/vertex/PoseStack;Lorg/joml/Matrix4f;Lorg/joml/Matrix4f;ILnet/minecraft/client/Camera;Lnet/minecraft/client/renderer/culling/Frustum;)V"),
            require = 0)
    private void antimatterShaders$bobAfterLevel(net.neoforged.neoforge.client.event.RenderLevelStageEvent.Stage stage, net.minecraft.client.renderer.LevelRenderer level,
                                                 PoseStack pose, Matrix4f view, Matrix4f projection, int tick, net.minecraft.client.Camera camera,
                                                 net.minecraft.client.renderer.culling.Frustum frustum, Operation<Void> original) {
        original.call(stage, level, pose, Shaders.bobbedView(view), projection, tick, camera, frustum);
    }

    @Inject(method = "renderLevel", at = @At("RETURN"))
    private void antimatterShaders$end(DeltaTracker delta, CallbackInfo ci) {
        Shaders.endWorld();
    }

    /** The early opaque hand pass leaves the screen overlays (fire, in-wall, underwater) to vanilla's hand moment. */
    @WrapOperation(method = "renderItemInHand", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/ScreenEffectRenderer;renderScreenEffect(Lnet/minecraft/client/Minecraft;Lcom/mojang/blaze3d/vertex/PoseStack;)V"))
    private void antimatterShaders$overlays(Minecraft mc, PoseStack poseStack, Operation<Void> original) {
        if (Hand.pass != Hand.OPAQUE) {
            original.call(mc, poseStack);
        }
    }

    /**
     * Vanilla's hand moment with a pack: only translucent held blocks are left to draw (the opaque hand went before
     * deferred), or all of it when another mod kept the early pass from drawing.
     */
    @WrapOperation(method = "renderItemInHand", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/ItemInHandRenderer;renderHandsWithItems(FLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource$BufferSource;Lnet/minecraft/client/player/LocalPlayer;I)V"))
    private void antimatterShaders$hands(ItemInHandRenderer renderer, float partialTick, PoseStack poseStack, MultiBufferSource.BufferSource buffer,
                                         LocalPlayer player, int light, Operation<Void> original) {
        if (Hand.pass == Hand.TRANSLUCENT && !Hand.anyTranslucent(player)) {
            return;
        }
        if (Hand.pass == Hand.OPAQUE) Hand.drawn();
        original.call(renderer, partialTick, poseStack, buffer, player, light);
        if (Hand.pass == Hand.TRANSLUCENT || Hand.pass == Hand.ALL) Shaders.handDrawn();
    }
}
