package rip.antimatter.shaders.mixin.vk;

import rip.antimatter.shaders.vk.MoverAccess;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(EntityRenderer.class)
abstract class EntityWhoSetMixin {
    @Inject(method = "extractRenderState", at = @At("HEAD"))
    private void antimatterShaders$who(Entity entity, EntityRenderState state, float partial, CallbackInfo ci) {
        ((MoverAccess) state).antimatterShaders$who(entity.getId() + 1);
    }
}
