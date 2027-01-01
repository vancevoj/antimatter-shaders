package rip.antimatter.shaders.vk;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.frontend.FrontendGpuDevice;
import com.mojang.renderpearl.frontend.FrontendRenderPass;
import rip.antimatter.shaders.Log;
import rip.antimatter.shaders.mixin.vk.DispatcherAccess;
import rip.antimatter.shaders.mixin.vk.HandRendererAccess;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.Projection;
import net.minecraft.client.renderer.RenderPassLayouts;
import net.minecraft.client.renderer.StagedVertexBuffer;
import net.minecraft.client.renderer.SubmitNodeStorage;
import net.minecraft.client.renderer.feature.FeatureRenderDispatcher;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.state.level.PlayerRenderState;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import org.joml.Matrix4f;
import org.joml.Matrix4fStack;

import java.util.List;

/**
 * The first person hand as packs expect it: solid things (gbuffers_hand) before the deferred passes, a held block of
 * glass or ice (gbuffers_hand_water) after everything blended. No depth is cleared for it; its own depth is squeezed
 * into 0.5 +- 0.0625 (MC_HAND_DEPTH 0.125), which is how packs tell the hand from the world. It is noted down and
 * written before the world's pass opens, with buffers of its own, because the world's are still in use then.
 */
public final class Hand {
    private static final float NEAR = 0.4375f, FAR = 0.5625f;
    /** Which hands are noted down right now: -1 the solid ones, 1 those holding something blended, 0 all (mixin/vk/HandArmMixin). */
    private static int wanted;
    /** The pack drew the hand of this frame, so the game does not. */
    private static boolean taken;
    private static final Half[] HALVES = new Half[2];

    /** One of the two draws: everything the game needs to write and draw things, apart from its own. */
    private static final class Half {
        final StagedVertexBuffer buffer = new StagedVertexBuffer(() -> "Antimatter hand", 1 << 16);
        final SubmitNodeStorage storage = new SubmitNodeStorage();
        final FeatureRenderDispatcher dispatcher;
        FeatureRenderDispatcher.PreparedFrame frame;

        Half(Minecraft mc) {
            GameRenderer g = mc.gameRenderer;
            dispatcher = new FeatureRenderDispatcher(g.renderBuffers(), mc.getModelManager(), mc.getAtlasManager(), mc.font, g.gameRenderState());
            ((DispatcherAccess) dispatcher).antimatterShaders$buffer(buffer);
        }

        void done() {
            if (frame == null) return;
            frame.close();
            frame = null;
        }
    }

    private Hand() {
    }

    /** A held block that is drawn blended (gbuffers_hand_water). */
    static boolean blended(ItemStack stack) {
        if (!(stack.getItem() instanceof BlockItem b)) return false;
        var model = Minecraft.getInstance().getModelManager().getBlockStateModelSet().get(b.getBlock().defaultBlockState());
        return model.hasMaterialFlag(1);
    }

    /** Whether this arm is left out now. */
    public static boolean skips(ItemStack stack) {
        return wanted != 0 && blended(stack) != (wanted > 0);
    }

    /** The game's own hand is left out: the pack has drawn it. */
    public static boolean taken() {
        return taken;
    }

    /** Notes down and writes this frame's hands. Before the world's pass opens. */
    static void prepare(Renderer r) {
        for (Half h : HALVES) {
            if (h == null) continue;
            h.done(); // of a frame that was not drawn to its end
            h.buffer.endFrame();
        }
        taken = false;
        Minecraft mc = Minecraft.getInstance();
        GameRenderer g = mc.gameRenderer;
        var state = g.gameRenderState();
        CameraRenderState camera = state.levelRenderState.cameraRenderState;
        PlayerRenderState player = state.levelRenderState.playerRenderState;
        if (camera.isPanoramicMode || !player.hasPlayer || !state.optionsRenderState.cameraType.isFirstPerson() || camera.entityRenderState.isSleeping || state.guiRenderState.isHudHidden
                || mc.gameMode.getPlayerMode() == GameType.SPECTATOR || player.firstPersonHandsAndItems == null) return;
        note(0, -1, mc, camera, player);
        if (blended(player.firstPersonHandsAndItems.mainHandItem) || blended(player.firstPersonHandsAndItems.offHandItem)) note(1, 1, mc, camera, player);
    }

    /** No pack: the game draws its hand. */
    static void none() {
        taken = false;
    }

    private static void note(int half, int which, Minecraft mc, CameraRenderState camera, PlayerRenderState player) {
        GameRenderer g = mc.gameRenderer;
        HandRendererAccess sway = (HandRendererAccess) g;
        Half h = HALVES[half];
        if (h == null) h = HALVES[half] = new Half(mc);
        PoseStack poses = new PoseStack();
        poses.pushPose();
        poses.mulPose(camera.viewRotationMatrix.invert(new Matrix4f()));
        Matrix4fStack view = RenderSystem.getModelViewStack();
        view.pushMatrix().identity().mul(camera.viewRotationMatrix); // the world's view is on it already
        wanted = which;
        Tags.begin();
        try {
            sway.antimatterShaders$bobHurt(camera, poses);
            if (g.gameRenderState().optionsRenderState.bobView) sway.antimatterShaders$bobView(camera, poses);
            g.firstPersonHandsAndItemsRenderer.submitHandsWithItems(camera.cameraEntityPartialTicks, poses, h.storage, player, player.firstPersonHandsAndItems);
            h.frame = h.dispatcher.prepareFrame(h.storage);
        } finally {
            wanted = 0;
            Tags.end();
            view.popMatrix();
        }
    }

    private static final Projection PROJECTION = new Projection();

    /** The solid hand, into the world's buffers. Outside of the real pass; leaves it that way. */
    static void solid(Renderer r) {
        taken = true;
        draw(r, 0);
    }

    /** What is held and blended. */
    static void translucent(Renderer r) {
        draw(r, 1);
    }

    private static void draw(Renderer r, int half) {
        Half h = HALVES[half];
        if (h == null || h.frame == null) return;
        Gpu.barrier(r.commands, Gpu.STAGE_COPY, Gpu.WRITE, Gpu.STAGE_ALL, Gpu.READ | Gpu.WRITE);
        if (h.frame.isEmpty()) {
            h.done();
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        CameraRenderState camera = mc.gameRenderer.gameRenderState().levelRenderState.cameraRenderState;
        PROJECTION.setupPerspective(0.05F, camera.depthFar, camera.hudFov, r.targets.width, r.targets.height);
        long buffer = r.passBuffer;
        int offset = r.passOffset;
        r.matrices(Renderer.classic(PROJECTION.getMatrix(new Matrix4f()), new Matrix4f()), new Matrix4f(), Renderer.VIEW, r.state.camX, r.state.camY, r.state.camZ, r.targets.width, r.targets.height);
        r.world.hand = half == 0 ? World.HAND_SOLID : World.HAND_BLENDED;
        PackPass.Kept world = r.pass.keep();
        if (r.world.tags != null) r.world.tags.sync(r.world);
        try {
            r.world.next(half == 0 ? Role.HAND : Role.HAND_WATER);
            r.world.near = NEAR;
            r.world.far = FAR;
            r.enter(false, half == 1);
            var target = mc.gameRenderer.mainRenderTarget();
            // A front of its own for the same pass: what the world left bound stays the world's, and is put back below.
            RenderPass pass = new FrontendRenderPass(r.pass, (FrontendGpuDevice) RenderSystem.getDevice(), RenderPassLayouts.COLOR_DEPTH, () -> {
            }, new RenderPass.RenderArea(0, 0, r.targets.width, r.targets.height), List.of(target.getColorTextureView(), target.getDepthTextureView()));
            RenderSystem.bindDefaultUniforms(pass);
            FeatureRenderDispatcher.renderAllFeatures(pass, h.frame);
            pass.close();
        } catch (RuntimeException e) {
            Log.warn("The hand: " + e);
            throw e;
        } finally {
            r.pass.back(world);
            r.leave();
            r.world.near = 0;
            r.world.far = 1;
            r.world.hand = 0;
            r.passBuffer = buffer;
            r.passOffset = offset;
            h.done();
        }
    }

    /** Shaders went off or the game ends. */
    static void close() {
        for (int i = 0; i < 2; i++) {
            Half h = HALVES[i];
            if (h == null) continue;
            HALVES[i] = null;
            h.done();
            h.dispatcher.close();
            h.buffer.close();
        }
        taken = false;
    }
}
