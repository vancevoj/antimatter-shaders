package rip.antimatter.shaders.mixin.vk;

import rip.antimatter.shaders.vk.MoverAccess;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

/** What is drawn of an entity knows whose it is. */
@Mixin(EntityRenderState.class)
abstract class EntityWhoMixin implements MoverAccess {
    @Unique
    private int antimatterShaders$who;

    @Override
    public int antimatterShaders$who() {
        return antimatterShaders$who;
    }

    @Override
    public void antimatterShaders$who(int id) {
        antimatterShaders$who = id;
    }
}
