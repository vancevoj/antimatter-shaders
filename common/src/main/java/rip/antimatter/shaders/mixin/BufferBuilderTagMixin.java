package rip.antimatter.shaders.mixin;

import com.mojang.blaze3d.vertex.BufferBuilder;
import rip.antimatter.shaders.render.Draw;
import rip.antimatter.shaders.render.TaggedBuilder;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

/** Each buffer builder remembers the entity or block entity scope its batch started in (one int). */
@Mixin(BufferBuilder.class)
abstract class BufferBuilderTagMixin implements TaggedBuilder {
    @Unique
    private int antimatterShaders$tag = Draw.NO_TAG;

    @Unique
    private int antimatterShaders$item;

    @Override
    public int antimatterShaders$item() {
        return antimatterShaders$item;
    }

    @Override
    public void antimatterShaders$setItem(int item) {
        antimatterShaders$item = item;
    }

    @Override
    public int antimatterShaders$tag() {
        return antimatterShaders$tag;
    }

    @Override
    public void antimatterShaders$setTag(int tag) {
        antimatterShaders$tag = tag;
    }
}
