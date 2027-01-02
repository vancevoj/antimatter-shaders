package rip.antimatter.shaders.mixin;

import net.minecraft.client.renderer.texture.TextureAtlas;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** The atlas size for the atlasSize uniform. */
@Mixin(TextureAtlas.class)
public interface TextureAtlasAccessor {
    @Accessor("width")
    int antimatterShaders$width();

    @Accessor("height")
    int antimatterShaders$height();
}
