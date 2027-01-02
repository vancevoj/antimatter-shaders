package rip.antimatter.shaders.mixin.vk;

import rip.antimatter.shaders.vk.Tags;
import net.minecraft.client.renderer.block.MovingBlockRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

/** A falling or pushed block remembers who noted it down. */
@Mixin(MovingBlockRenderState.class)
abstract class TagMovingMixin implements Tags.Noted {
    @Unique private int antimatterShaders$bits;

    @Override
    public int antimatterShaders$tag() {
        return antimatterShaders$bits;
    }

    @Override
    public void antimatterShaders$tag(int bits) {
        antimatterShaders$bits = bits;
    }
}
