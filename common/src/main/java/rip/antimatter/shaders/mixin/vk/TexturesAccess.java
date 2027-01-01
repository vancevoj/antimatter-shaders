package rip.antimatter.shaders.mixin.vk;

import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.resources.Identifier;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.Map;

@Mixin(TextureManager.class)
public interface TexturesAccess {
    @Accessor("byPath")
    Map<Identifier, ?> antimatterShaders$byPath();
}
