package rip.antimatter.shaders.mixin;

import rip.antimatter.shaders.Shaders;
import rip.antimatter.shaders.render.Roles;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.ShaderInstance;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Every vanilla shader the world's entities, block entities, hand, particles, weather, clouds and sky draw with is asked
 * for through these getters (render types hold them as suppliers, called at each draw). While a pack frame draws the
 * world they return the pack's program for the family and the draw's context ({@code Draw}); outside the world (GUI,
 * item icons) and for roles the pack has no program for they return vanilla's. Grouped by vanilla alpha test.
 */
@Mixin(GameRenderer.class)
abstract class GameRendererGbuffersMixin {
    @org.spongepowered.asm.mixin.Unique
    private static void antimatterShaders$pick(int family, float alpha, CallbackInfoReturnable<ShaderInstance> cir) {
        ShaderInstance s = Shaders.family(family, alpha);
        if (s != null) {
            cir.setReturnValue(s);
        }
    }

    @Inject(method = {"getRendertypeEntitySolidShader", "getRendertypeEntityAlphaShader"},
            at = @At("HEAD"), cancellable = true)
    private static void antimatterShaders$entityOpaque(CallbackInfoReturnable<ShaderInstance> cir) {
        antimatterShaders$pick(Roles.F_ENTITY, -1f, cir);
    }

    @Inject(method = {"getRendertypeEntityCutoutShader", "getRendertypeEntityCutoutNoCullShader", "getRendertypeEntityCutoutNoCullZOffsetShader",
            "getRendertypeEntitySmoothCutoutShader", "getRendertypeArmorCutoutNoCullShader", "getRendertypeItemEntityTranslucentCullShader",
            "getRendertypeEntityTranslucentCullShader", "getRendertypeEntityTranslucentShader", "getRendertypeEntityTranslucentEmissiveShader",
            "getRendertypeEntityDecalShader", "getRendertypeEnergySwirlShader",
            // banners and shields: vanilla blends their clear texels away; a pack program also writes its other buffers
            "getRendertypeEntityNoOutlineShader"},
            at = @At("HEAD"), cancellable = true)
    private static void antimatterShaders$entityCutout(CallbackInfoReturnable<ShaderInstance> cir) {
        antimatterShaders$pick(Roles.F_ENTITY, 0.1f, cir);
    }

    @Inject(method = "getRendertypeEyesShader", at = @At("HEAD"), cancellable = true)
    private static void antimatterShaders$eyes(CallbackInfoReturnable<ShaderInstance> cir) {
        antimatterShaders$pick(Roles.F_EYES, 0.0001f, cir);
    }

    @Inject(method = "getRendertypeEntityShadowShader", at = @At("HEAD"), cancellable = true)
    private static void antimatterShaders$entityShadow(CallbackInfoReturnable<ShaderInstance> cir) {
        antimatterShaders$pick(Roles.F_ENTITY_SHADOW, 0.0001f, cir); // blob shadows: the quad's clear corners stay out of the pack's other buffers
    }

    @Inject(method = {"getRendertypeArmorGlintShader", "getRendertypeArmorEntityGlintShader", "getRendertypeGlintTranslucentShader", "getRendertypeGlintShader",
            "getRendertypeGlintDirectShader", "getRendertypeEntityGlintShader", "getRendertypeEntityGlintDirectShader"},
            at = @At("HEAD"), cancellable = true)
    private static void antimatterShaders$glint(CallbackInfoReturnable<ShaderInstance> cir) {
        antimatterShaders$pick(Roles.F_GLINT, 0.1f, cir);
    }

    @Inject(method = "getRendertypeBeaconBeamShader", at = @At("HEAD"), cancellable = true)
    private static void antimatterShaders$beacon(CallbackInfoReturnable<ShaderInstance> cir) {
        antimatterShaders$pick(Roles.F_BEACON, 0.0001f, cir);
    }

    /** End portal and gateway: gbuffers_block (packs draw their own portal effect by blockEntityId). */
    @Inject(method = {"getRendertypeEndPortalShader", "getRendertypeEndGatewayShader"}, at = @At("HEAD"), cancellable = true)
    private static void antimatterShaders$endPortal(CallbackInfoReturnable<ShaderInstance> cir) {
        antimatterShaders$pick(Roles.F_END_PORTAL, -1f, cir);
    }

    @Inject(method = "getRendertypeLightningShader", at = @At("HEAD"), cancellable = true)
    private static void antimatterShaders$lightning(CallbackInfoReturnable<ShaderInstance> cir) {
        antimatterShaders$pick(Roles.F_LIGHTNING, -1f, cir);
    }

    @Inject(method = "getRendertypeLinesShader", at = @At("HEAD"), cancellable = true)
    private static void antimatterShaders$lines(CallbackInfoReturnable<ShaderInstance> cir) {
        antimatterShaders$pick(Roles.F_LINES, -1f, cir);
    }

    @Inject(method = "getRendertypeCrumblingShader", at = @At("HEAD"), cancellable = true)
    private static void antimatterShaders$crumbling(CallbackInfoReturnable<ShaderInstance> cir) {
        antimatterShaders$pick(Roles.F_CRUMBLING, 0.1f, cir);
    }

    @Inject(method = "getParticleShader", at = @At("HEAD"), cancellable = true)
    private static void antimatterShaders$particle(CallbackInfoReturnable<ShaderInstance> cir) {
        antimatterShaders$pick(Roles.F_PARTICLE, 0.1f, cir);
    }

    @Inject(method = "getPositionTexColorNormalShader", at = @At("HEAD"), cancellable = true)
    private static void antimatterShaders$clouds(CallbackInfoReturnable<ShaderInstance> cir) {
        antimatterShaders$pick(Roles.F_CLOUDS, 0.1f, cir);
    }

    // the position shaders are the GUI's too: the pack's only while the sky draws (Draw.SKY)

    @Inject(method = "getPositionShader", at = @At("HEAD"), cancellable = true)
    private static void antimatterShaders$position(CallbackInfoReturnable<ShaderInstance> cir) {
        antimatterShaders$pick(Roles.F_POSITION, -1f, cir);
    }

    @Inject(method = "getPositionColorShader", at = @At("HEAD"), cancellable = true)
    private static void antimatterShaders$positionColor(CallbackInfoReturnable<ShaderInstance> cir) {
        antimatterShaders$pick(Roles.F_POSITION_COLOR, 0.0001f, cir);
    }

    @Inject(method = "getPositionTexShader", at = @At("HEAD"), cancellable = true)
    private static void antimatterShaders$positionTex(CallbackInfoReturnable<ShaderInstance> cir) {
        antimatterShaders$pick(Roles.F_POSITION_TEX, 0.0001f, cir);
    }

    @Inject(method = "getPositionTexColorShader", at = @At("HEAD"), cancellable = true)
    private static void antimatterShaders$positionTexColor(CallbackInfoReturnable<ShaderInstance> cir) {
        antimatterShaders$pick(Roles.F_POSITION_TEX_COLOR, 0.1f, cir);
    }
}
