package rip.antimatter.shaders.render;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.VertexSorting;
import rip.antimatter.shaders.mixin.GameRendererHandAccessor;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.FogRenderer;
import net.minecraft.client.renderer.ItemBlockRenderTypes;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import org.joml.Matrix4f;
import org.joml.Matrix4fStack;
import org.joml.Quaternionf;
import org.lwjgl.opengl.GL11C;

/**
 * The first-person hand as packs expect it (Iris order): the opaque hand (gbuffers_hand) is drawn before the deferred
 * passes, so depthtex1 holds it and depthtex2 does not; translucent held blocks (gbuffers_hand_water) are drawn at
 * vanilla's hand moment, after translucent terrain. Its depth is the pack convention: clip-space depth times
 * MC_HAND_DEPTH (0.125), stored as 0.5 +- 0.0625 (packs tell the hand apart by depth below 0.56 and recover its real
 * depth in NDC), done with the depth range so every program and vanilla's own draws get it. Render thread only.
 */
public final class Hand {
    public static final double HAND_DEPTH = 0.125;
    private static final double NEAR = 0.5 - 0.5 * HAND_DEPTH;
    private static final double FAR = 0.5 + 0.5 * HAND_DEPTH;
    /** handPass values: none, the opaque pass (before deferred), the translucent pass (vanilla's hand moment). */
    public static final int NONE = 0;
    public static final int OPAQUE = 1;
    public static final int TRANSLUCENT = 2;
    /** Everything held, at vanilla's hand moment: the early pass did not get to draw it. */
    public static final int ALL = 3;
    public static int pass = NONE;
    /** The early pass of this frame came as far as the hands. Another mod may hold the hand back until its own moment (frame generation does). */
    private static boolean drawn;

    private static final Matrix4f SAVED_PROJECTION = new Matrix4f();
    private static final Matrix4f VIEW = new Matrix4f();
    private static final Quaternionf ROT = new Quaternionf();

    private Hand() {
    }

    /** A new frame: no hand drawn yet. */
    static void begin() {
        drawn = false;
    }

    /** The early pass has reached the hands of this frame. */
    public static void drawn() {
        drawn = true;
    }

    /** Vanilla's hand moment: what the early pass left, or all of it when that pass was kept from drawing. */
    static int later() {
        return drawn ? TRANSLUCENT : ALL;
    }

    /** Whether the running pass leaves out a batch of this kind: the other pass draws it. */
    public static boolean leavesOut(int kind) {
        return leavesOut(pass, kind);
    }

    static boolean leavesOut(int pass, int kind) {
        return (pass == OPAQUE || pass == TRANSLUCENT) && (kind == Draw.HAND_TRANSLUCENT) != (pass == TRANSLUCENT);
    }

    public static void depthRange() {
        GL11C.glDepthRange(NEAR, FAR);
    }

    /** The opaque hand, now (the main depth and the world's matrices stay as they were). */
    @SuppressWarnings("resource")
    static void renderOpaque() {
        begin();
        Minecraft mc = Minecraft.getInstance();
        GameRendererHandAccessor gr = (GameRendererHandAccessor) mc.gameRenderer;
        if (!gr.antimatterShaders$renderHand() || mc.player == null) {
            return;
        }
        mc.renderBuffers().bufferSource().endBatch(); // anything the world left pending draws with the world's state
        Camera camera = mc.gameRenderer.getMainCamera();
        float partialTick = mc.getTimer().getGameTimeDeltaPartialTick(true);
        SAVED_PROJECTION.set(RenderSystem.getProjectionMatrix());
        VertexSorting sorting = RenderSystem.getVertexSorting();
        float fogStart = RenderSystem.getShaderFogStart();
        float fogEnd = RenderSystem.getShaderFogEnd();
        float[] fc = RenderSystem.getShaderFogColor();
        float fr = fc[0];
        float fg = fc[1];
        float fb = fc[2];
        float fa = fc[3];
        com.mojang.blaze3d.shaders.FogShape shape = RenderSystem.getShaderFogShape();
        Matrix4fStack mv = RenderSystem.getModelViewStack();
        mv.pushMatrix().identity();
        RenderSystem.applyModelViewMatrix();
        FogRenderer.setupNoFog(); // vanilla draws the hand after the level's fog is gone
        int prevPhase = Draw.phase;
        int prevTag = Draw.tag;
        Draw.phase = Draw.HAND_PHASE;
        Draw.tag = Draw.tag(Draw.HAND, -1);
        Draw.depth = 0;
        pass = OPAQUE;
        depthRange();
        try {
            VIEW.rotation(camera.rotation().conjugate(ROT));
            gr.antimatterShaders$renderItemInHand(camera, partialTick, VIEW);
        } finally {
            GL11C.glDepthRange(0.0, 1.0);
            pass = NONE;
            Draw.phase = prevPhase;
            Draw.tag = prevTag;
            mv.popMatrix();
            RenderSystem.applyModelViewMatrix();
            RenderSystem.setProjectionMatrix(SAVED_PROJECTION, sorting);
            RenderSystem.setShaderFogStart(fogStart);
            RenderSystem.setShaderFogEnd(fogEnd);
            RenderSystem.setShaderFogColor(fr, fg, fb, fa);
            RenderSystem.setShaderFogShape(shape);
        }
    }

    /** A held block that draws as translucent terrain (gbuffers_hand_water). */
    @SuppressWarnings("deprecation")
    public static boolean translucent(ItemStack stack) {
        return stack.getItem() instanceof BlockItem bi
                && ItemBlockRenderTypes.getChunkRenderType(bi.getBlock().defaultBlockState()) == RenderType.translucent();
    }

    /** The translucent pass has something to draw: a translucent block in either hand. */
    public static boolean anyTranslucent(Player player) {
        return translucent(player.getMainHandItem()) || translucent(player.getOffhandItem());
    }
}
