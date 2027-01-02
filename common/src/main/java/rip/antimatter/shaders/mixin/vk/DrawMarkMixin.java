package rip.antimatter.shaders.mixin.vk;

import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.commands.RenderPass;
import rip.antimatter.shaders.vk.Tags;
import rip.antimatter.modern.Tagging;
import net.minecraft.client.renderer.StagedVertexBuffer;
import net.minecraft.client.renderer.rendertype.PreparedRenderType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** And whoever answers the draw is told what kind of thing it is. */
@Mixin(PreparedRenderType.class)
abstract class DrawMarkMixin implements Tags.Noted {
    @Unique private int antimatterShaders$mark;

    @Override
    public int antimatterShaders$tag() {
        return antimatterShaders$mark;
    }

    @Override
    public void antimatterShaders$tag(int mark) {
        antimatterShaders$mark = mark;
    }

    @Inject(method = "draw", at = @At("HEAD"))
    private void antimatterShaders$mark(StagedVertexBuffer.ExecuteInfo info, RenderPass pass, RenderPipeline pipeline, CallbackInfo ci) {
        Tagging.drawing = antimatterShaders$mark;
    }

    @Inject(method = "draw", at = @At("RETURN"))
    private void antimatterShaders$unmark(StagedVertexBuffer.ExecuteInfo info, RenderPass pass, RenderPipeline pipeline, CallbackInfo ci) {
        Tagging.drawing = 0;
    }
}
