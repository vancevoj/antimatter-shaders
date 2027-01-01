package rip.antimatter.shaders.mixin.vk;

import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(GameRenderer.class)
public interface HandRendererAccess {
    @Invoker("bobHurt")
    void antimatterShaders$bobHurt(CameraRenderState camera, PoseStack poses);

    @Invoker("bobView")
    void antimatterShaders$bobView(CameraRenderState camera, PoseStack poses);
}
