package rip.antimatter.shaders.mixin;

import com.mojang.blaze3d.systems.RenderSystem;
import rip.antimatter.shaders.Shaders;
import rip.antimatter.shaders.render.PackInstance;
import rip.antimatter.shaders.render.Pipeline;
import net.minecraft.client.renderer.ShaderInstance;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.function.Supplier;

/**
 * A vanilla shader after a pack draw: the pack's framebuffer had more draw buffers than vanilla's shader writes (their
 * contents would be undefined), so the default gbuffers framebuffer goes back first. Lazy: back-to-back pack draws keep
 * their framebuffer; a render type's own output target (bound after its shader) still wins.
 */
@Mixin(value = RenderSystem.class, remap = false)
abstract class RenderSystemShadersMixin {
    @Inject(method = "setShader", at = @At("RETURN"))
    private static void antimatterShaders$vanillaShader(Supplier<ShaderInstance> supplier, CallbackInfo ci) {
        if (Pipeline.packFboBound && !(RenderSystem.getShader() instanceof PackInstance)) {
            Shaders.bindDefault();
        }
    }
}
