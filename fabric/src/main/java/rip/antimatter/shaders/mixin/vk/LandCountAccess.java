package rip.antimatter.shaders.mixin.vk;

import com.mojang.blaze3d.vertex.SectionBufferBuilder;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(SectionBufferBuilder.class)
public interface LandCountAccess {
    @Accessor("vertices")
    int antimatterShaders$vertices();
}
