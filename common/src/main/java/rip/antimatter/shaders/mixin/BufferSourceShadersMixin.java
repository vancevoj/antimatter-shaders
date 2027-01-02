package rip.antimatter.shaders.mixin;

import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.vertex.MeshData;
import rip.antimatter.shaders.render.Draw;
import rip.antimatter.shaders.render.Hand;
import rip.antimatter.shaders.render.TaggedBuilder;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Map;

/**
 * Per-entity draws for the pack's per-draw uniforms (entityId, blockEntityId, the program choice): a batch is tagged
 * with the scope it started in; asking for its render type under another tag draws it first (as vanilla does when a
 * shared batch changes type), and while it draws its tag is the draw's. Splits happen only at the top level of the
 * entity and block entity loops ({@link Draw#depth} at most 1): a nested render (an entity inside a block entity) adds
 * to the outer batch, so no consumer an outer renderer still holds is ever drawn under it. Only during a pack frame.
 */
@Mixin(value = MultiBufferSource.BufferSource.class, priority = 1100)
abstract class BufferSourceShadersMixin {
    @Shadow
    @Final
    protected Map<RenderType, BufferBuilder> startedBuilders;

    @Shadow
    protected RenderType lastSharedType;

    @Shadow
    public abstract void endBatch(RenderType renderType);

    @Inject(method = "getBuffer", at = @At("HEAD"))
    private void antimatterShaders$split(RenderType type, CallbackInfoReturnable<VertexConsumer> cir) {
        if (Draw.on && Draw.depth <= 1) {
            BufferBuilder b = this.startedBuilders.get(type);
            if (b != null && (((TaggedBuilder) b).antimatterShaders$tag() != Draw.tag || ((TaggedBuilder) b).antimatterShaders$item() != Draw.item)) {
                Draw.splits++;
                endBatch(type);
            }
        }
    }

    @Inject(method = "getBuffer", at = @At(value = "INVOKE", target = "Ljava/util/Map;put(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;"))
    private void antimatterShaders$stamp(RenderType type, CallbackInfoReturnable<VertexConsumer> cir, @Local BufferBuilder builder) {
        ((TaggedBuilder) builder).antimatterShaders$setTag(Draw.on ? Draw.tag : Draw.NO_TAG);
        ((TaggedBuilder) builder).antimatterShaders$setItem(Draw.on ? Draw.item : 0);
    }

    /** The batch draws under its tag (or is dropped: the other hand pass draws it). No allocation per batch. */
    @Inject(method = "endBatch(Lnet/minecraft/client/renderer/RenderType;Lcom/mojang/blaze3d/vertex/BufferBuilder;)V",
            at = @At("HEAD"), cancellable = true)
    private void antimatterShaders$beginDraw(RenderType type, BufferBuilder builder, CallbackInfo ci) {
        if (!Draw.on) {
            return; // shaders off: nothing to tag or drop
        }
        int tag = ((TaggedBuilder) builder).antimatterShaders$tag();
        boolean drop = Hand.pass != Hand.NONE && (Draw.kind(tag) == Draw.HAND_TRANSLUCENT) != (Hand.pass == Hand.TRANSLUCENT)
                || Draw.phase == Draw.SHADOW && !rip.antimatter.shaders.render.ShadowEntities.castsInShadow(type)
                || Draw.on && rip.antimatter.shaders.render.ShadowEntities.blobShadow(type) && rip.antimatter.shaders.Shaders.frame() != null
                && rip.antimatter.shaders.Shaders.frame().dropsBlobShadows();
        if (drop) {
            // built and released, as a draw would
            MeshData mesh = builder.build();
            if (mesh != null) {
                mesh.close();
            }
            if (type.equals(this.lastSharedType)) {
                this.lastSharedType = null;
            }
            ci.cancel();
            return;
        }
        Draw.beginDraw(tag, ((TaggedBuilder) builder).antimatterShaders$item(), type);
    }

    @Inject(method = "endBatch(Lnet/minecraft/client/renderer/RenderType;Lcom/mojang/blaze3d/vertex/BufferBuilder;)V", at = @At("RETURN"))
    private void antimatterShaders$endDraw(RenderType type, BufferBuilder builder, CallbackInfo ci) {
        if (Draw.on) {
            Draw.endDraw();
        }
    }
}
