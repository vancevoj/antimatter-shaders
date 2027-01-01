package rip.antimatter.shaders.mixin;

import net.minecraft.client.renderer.RenderStateShard;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** A render type's name (which kinds cast in the shadow pass), read once per type. */
@Mixin(RenderStateShard.class)
public interface RenderStateShardAccessor {
    @Accessor("name")
    String antimatterShaders$name();
}
