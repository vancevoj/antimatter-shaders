package rip.antimatter.shaders.vk;

import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.commands.RenderPassDescriptor;
import com.mojang.renderpearl.backend.vulkan.VulkanRenderPass;
import rip.antimatter.shaders.CrashGuard;
import rip.antimatter.shaders.Shaders;
import rip.antimatter.shaders.compat.DistantHorizons;
import rip.antimatter.shaders.glsl.VulkanCompiler;
import rip.antimatter.shaders.pack.ProgramError;
import rip.antimatter.shaders.pack.ShaderPack;
import rip.antimatter.shaders.render.PackRenderer;
import rip.antimatter.modern.SectionDraws;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.state.level.CameraRenderState;

import java.util.Arrays;
import java.util.List;

/** The places in the game's frame where a pack takes over (called by mixin/vk). Render thread. */
public final class Level {
    /** The next pass the game begins is the world's. */
    public static boolean next;
    private static Renderer now;
    /** The first thing that went wrong while the pack drew this frame. Nothing more is drawn then; when the pass ends shaders go off with a message. */
    private static Throwable broken;

    private Level() {
    }

    /** Packs are drawn by {@link Renderer} from now on (called once, when the add-on starts). */
    public static void register() {
        DistantHorizons.start();
        // finished programs are kept on disk: the second start of a pack compiles nothing
        VulkanCompiler compiler = new VulkanCompiler(CrashGuard.pipelines().resolveSibling("shaders"));
        Shaders.renderer = new PackRenderer.Factory() {
            @Override
            public void before() {
                Gpu.missing();
            }

            @Override
            public boolean worldReady() {
                return landReady();
            }

            @Override
            public PackRenderer create(ShaderPack pack, String dimension, List<ProgramError> problems) throws Exception {
                return new Renderer(pack, dimension, problems, compiler, null);
            }

            @Override
            public void ahead(ShaderPack pack, String dimension, rip.antimatter.shaders.render.Ahead a) throws Exception {
                Renderer r = new Renderer(pack, dimension, java.util.Collections.synchronizedList(new java.util.ArrayList<>()), compiler, a);
                try {
                    r.world.warmed(a);
                } finally {
                    Minecraft.getInstance().execute(r::close); // writes the pipelines to the disk
                }
            }
        };
    }

    /** A pack is on and would draw this frame's world. */
    public static boolean active() {
        return Shaders.enabled() && Shaders.unavailable() == null;
    }

    /** The world is about to be drawn; the pack side has loaded the pack and brought its values up to date (mixin/FrameMixin). */
    public static void begin(CameraRenderState camera) {
        now = null;
        broken = null;
        Renderer.CLEAN.set(camera.projectionMatrix);
        Renderer.VIEW.set(camera.viewRotationMatrix);
        landData();
        if (Shaders.frame() instanceof Renderer r && !Minecraft.getInstance().gameRenderer.useImprovedTransparency()) now = r;
        if (now == null) DistantHorizons.gameFrame();
        else DistantHorizons.packFrame(now.state, partial(), now.told, now.distance != null && now.world.reaches());
    }

    /**
     * The land gets what this pack asks for: built anew while it stays in the picture, what is in view first. Called as
     * soon as the pack's ids are known, long before its programs are made ({@link #landReady}). Render thread.
     */
    private static void rebuild() {
        SectionDraws.again();
        net.minecraft.client.Minecraft.getInstance().levelExtractor.allChanged();
    }

    static void land(byte[] moves) {
        if (LandData.on() && Arrays.equals(moves, LandData.moves())) return;
        LandData.choose(true, moves);
        rebuild(); // after it: what began before is built once more, what begins from now on has it from the start
    }

    /** Everything in view carries what the pack asked for. */
    static boolean landReady() {
        return SectionDraws.againDone();
    }

    /** Once made, the land's data stays while the pack is off, so on and off with K costs no new land; only layers that would show do. */
    private static void landData() {
        byte[] moves = LandData.moves();
        if (Shaders.packName() == null || Shaders.unavailable() != null) {
            if (!LandData.on() && moves == null) return;
            LandData.choose(false, null);
            if (moves != null && !LandData.harmless(moves)) rebuild();
        } else if (Shaders.frame() instanceof Renderer r) {
            land(r.state.ids.layerMoves);
        } else if (!Shaders.enabled() && moves != null && !LandData.harmless(moves)) {
            LandData.choose(LandData.on(), null);
            rebuild();
        }
    }

    static float partial() {
        return Minecraft.getInstance().gameRenderer.gameRenderState().levelRenderState.worldPartialTicks;
    }

    /** Null: the game's own pass. */
    public static VulkanRenderPass open(RenderPassDescriptor d) {
        if (!next || now == null) return null;
        next = false;
        try {
            return now.open(Minecraft.getInstance().gameRenderer.mainRenderTarget(), d.label());
        } catch (Throwable t) {
            Renderer r = now;
            now = null;
            r.abandon();
            Shaders.fail(t);
            return null;
        }
    }

    /** The solid part of the world is done: the deferred passes run here, and everything blended comes behind them (slimes, banner patterns, text, glowing eyes, the outer light of a beacon), as Iris draws this version whatever separateEntityDraws says. */
    public static void translucents() {
        if (now == null || Renderer.drawing != now || broken != null) return;
        try {
            now.translucents();
        } catch (Throwable t) {
            trouble(t);
        }
    }

    /** In the middle of the pass: the game still has to end it, so nothing is closed yet. */
    static void trouble(Throwable t) {
        if (broken == null) broken = t;
    }

    static boolean broken() {
        return broken != null;
    }

    /** Before the pass opened: the game draws this frame itself. */
    static void failed(Throwable t) {
        now = null;
        Shaders.fail(t);
    }

    /** True when the pass was the pack's: it is finished now. */
    public static boolean close(VulkanRenderPass p) {
        if (!(p instanceof PackPass)) return false;
        Renderer r = now;
        now = null;
        try {
            if (broken == null) r.finish();
        } catch (Throwable t) {
            trouble(t);
        }
        if (broken != null) {
            r.abandon();
            Shaders.fail(broken);
            broken = null;
        }
        return true;
    }

    public static void pipeline(RenderPipeline p) {
        World.NAMES.put(p.getLocation().toString(), p);
    }
}
