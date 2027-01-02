package rip.antimatter.shaders.vk;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.renderpearl.backend.vulkan.VulkanConst;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuTextureView;
import rip.antimatter.shaders.Log;
import rip.antimatter.shaders.Progress;
import rip.antimatter.shaders.Shaders;
import rip.antimatter.shaders.glsl.PackCompiler;
import rip.antimatter.shaders.glsl.ProgramSpec;
import rip.antimatter.shaders.glsl.Rebuild;
import rip.antimatter.shaders.glsl.Stage;
import rip.antimatter.shaders.pack.PackInfo;
import rip.antimatter.shaders.pack.ProgramError;
import rip.antimatter.shaders.pack.ShaderPack;
import rip.antimatter.shaders.render.Ids;
import rip.antimatter.shaders.render.PackRenderer;
import rip.antimatter.shaders.uniform.FrameBlock;
import rip.antimatter.shaders.uniform.FrameState;
import net.minecraft.client.Minecraft;
import net.minecraft.util.Mth;
import rip.antimatter.modern.Occlusion;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkCommandBuffer;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/**
 * One pack in one dimension, drawing the world on the game's Vulkan device: the order of a frame and what all parts
 * share. {@link World} knows which program draws which geometry, {@link Screens} runs full screen and compute programs
 * and finds the images behind the pack's names, {@link PackPass} is what the game draws into. Render thread.
 */
public final class Renderer implements PackRenderer {
    static final int STORAGE = Occlusion.STORAGE;
    /** The one that draws the world right now (between {@link #open} and {@link #finish}). */
    public static Renderer drawing;
    /** This frame's matrices as the game has them: with the walking sway, without, and the view. Set before the level is drawn (mixin/vk/LevelMixin). */
    public static final Matrix4f PROJECTION = new Matrix4f(), CLEAN = new Matrix4f(), VIEW = new Matrix4f();

    final ShaderPack pack;
    private final String dimension;
    private final List<ProgramError> problems;
    final PackInfo info;
    /** The pack's noise is there in pairs too ({@link Shorter#PAIR}). */
    final boolean pairs;
    final FrameState state;
    final FrameBlock uniforms;
    final PackCompiler compiler;
    final Geometry.Colour colour;
    final Targets targets = new Targets();
    final Screens screens;
    final World world;
    final DepthFirst first = new DepthFirst();
    /** The land behind the game's own, when there is some and the pack has programs for it; else null. */
    final Distance distance;
    /** The pack was loaded with DISTANT_HORIZONS. */
    final boolean told;

    // ---- this frame
    VkCommandBuffer commands;
    PackPass pass;
    /** The block of matrices for what is drawn now, and a draw's transforms when it brings none. */
    long passBuffer, plainBuffer, plainOffset, lightmap;
    int passOffset, draws;
    Gpu.Buffer uniformBuffer;
    /** Bytes of one frame's values, with room for programs that are only made later. */
    long uniformRoom;
    int uniformAt;
    /** Three would do with one picture a submit; a panorama draws the world six times in one, and each keeps its values. */
    private static final int PLACES = 8;
    /** The deferred passes are done: what is drawn now is blended over the world. */
    boolean late;
    private boolean inside, closed;
    private int frames;

    Renderer(ShaderPack pack, String dimension, List<ProgramError> problems, PackCompiler compiler, rip.antimatter.shaders.render.Ahead ahead) throws Exception {
        String missing = Gpu.missing();
        if (missing != null) throw new IllegalStateException("Shader packs need Vulkan (Video Settings, Graphics API): " + missing);
        this.pack = pack;
        this.dimension = dimension;
        this.problems = problems;
        this.compiler = compiler;
        long t0 = System.nanoTime();
        info = PackInfo.read(pack, pack.folderFor(dimension));
        boolean joins = pack.joins;
        if (joins) smaller();
        PackInfo.Program water = info.joined ? null : info.geometry.get("dh_water");
        if (water != null) water.sources.computeIfPresent(Stage.FRAGMENT, (t, s) -> rip.antimatter.shaders.glsl.FarWater.own(s));
        for (PackInfo.Texture t : info.textures) if (t.stage == null || t.stage.equals("gbuffers")) own.add(t.name);
        for (PackInfo.Image i : info.images) if (i.sampler != null) own.add(i.sampler);
        own.add(rip.antimatter.shaders.glsl.LandSkins.SAMPLER);
        own.add(rip.antimatter.shaders.glsl.LandSkins.ATLAS);
        pairs = info.textures.stream().anyMatch(Shorter::pairs);
        state = new FrameState();
        state.moving = joins;
        state.settings(info);
        uniforms = new FrameBlock(pack, state, rip.antimatter.shaders.CrashGuard.places(pack.src.name));
        colour = new Geometry.Colour(info.oldLighting, info.separateAo, info.aoLevel);
        state.ids = Ids.load(pack);
        byte[] moves = state.ids.layerMoves;
        if (ahead == null) Minecraft.getInstance().execute(() -> Level.land(moves));
        long t1 = System.nanoTime();
        int threads = ahead == null ? Math.clamp(Runtime.getRuntime().availableProcessors() - 2, 2, 12) : Math.clamp(Runtime.getRuntime().availableProcessors() / 4, 1, 4);
        Progress progress = Progress.MINE.get() != null ? Progress.MINE.get() : new Progress(null);
        ThreadPoolExecutor pool = new ThreadPoolExecutor(threads, threads, 0, TimeUnit.MILLISECONDS, new LinkedBlockingQueue<>(), r -> {
            Thread t = new Thread(r, "Antimatter Shaders compiler");
            t.setDaemon(true);
            if (ahead != null) t.setPriority(Thread.MIN_PRIORITY);
            return t;
        }) {
            @Override
            protected void afterExecute(Runnable r, Throwable t) {
                progress.of((int) getTaskCount());
                progress.count();
            }
        };
        distance = info.joined || info.geometry.containsKey(Role.FAR_SOLID.program) ? new Distance(this) : null;
        told = pack.standard().containsKey("DISTANT_HORIZONS");
        world = new World(this);
        screens = new Screens(this);
        try {
            if (ahead != null) ahead.by(pool);
            world.plan();
            screens.plan(world.attachments);
            progress.start(Progress.Step.COMPILING, 0, .08f, .95f);
            var a = screens.start(pool);
            var b = world.start(pool);
            progress.of((int) pool.getTaskCount());
            screens.done(a);
            world.done(b);
        } catch (Throwable t) {
            if (ahead == null) pool.shutdownNow();
            else ahead.drain(); // whoever is still making something has to be through before it goes away
            pool.awaitTermination(20, java.util.concurrent.TimeUnit.SECONDS);
            net.minecraft.client.Minecraft.getInstance().execute(this::close); // this may be a thread of its own ({@link Shaders})
            throw t;
        } finally {
            pool.shutdown();
        }
        uniforms.keep();
        Program.save();
        Log.info(String.format(Locale.ROOT, "%s in %s: read in %d ms, programs in %d ms (%d pipelines so far, %d ms of driver time), the world goes to buffers %s, uniforms %d bytes", pack.src.name, info.folder,
                (t1 - t0) / 1_000_000, (System.nanoTime() - t1) / 1_000_000, Program.made, Program.madeNs / 1_000_000, Arrays.toString(world.attachments), uniforms.size()));
    }

    @Override
    public void ready() {
        screens.textures();
    }

    /** The pack's own textures and images by the names its programs of the world use. */
    private final java.util.Set<String> own = new java.util.HashSet<>();

    /** The world's textures are read finer than a small picture asks for ({@link Gpu#sampler}), because more pictures come. */
    int finer;

    /** The pack for a small picture: nothing of its own moves it, and it leaves the frames before to {@link Rebuild}. */
    private void smaller() {
        Map<String, String> made = rip.antimatter.shaders.uniform.Uniforms.made(pack);
        java.util.Set<String> counted = Rebuild.counted(made), sized = Rebuild.sized(made);
        java.util.Set<String> steps = new java.util.HashSet<>(counted); // the movement itself, which other programs take back
        steps.retainAll(sized);
        PackInfo.Program land = info.geometry.get("gbuffers_terrain") != null ? info.geometry.get("gbuffers_terrain") : info.geometry.get("gbuffers_textured");
        boolean moves = land != null && land.sources.get(Stage.VERTEX) != null && Rebuild.moves(land.sources.get(Stage.VERTEX), pack.standard(), counted, steps);
        java.util.Set<String> calls = moves ? Rebuild.stepCalls(land.sources.get(Stage.VERTEX), pack.standard()) : java.util.Set.of(); // asked before that stage is changed
        for (var e : info.geometry.entrySet()) {
            if (e.getKey().startsWith("shadow")) {
                e.getValue().sources.replaceAll((t, s) -> Rebuild.steady(s)); // parts of the shadow map that follow the view (Shrimple) must not move with every frame
                continue;
            }
            Map<Stage, String> s = e.getValue().sources;
            for (Stage t : s.keySet().toArray(new Stage[0])) {
                if (t == Stage.FRAGMENT || t == Stage.COMPUTE) continue;
                String v = s.get(t);
                if (moves) v = Rebuild.still(v, counted, e.getKey().equals("gbuffers_line") || e.getKey().equals("gbuffers_basic") ? java.util.Set.of() : sized); // lines are as wide as so many pixels
                s.put(t, Rebuild.steady(v));
            }
        }
        // not "begin": packs keep a copy of the matrices there for all that comes later, and it has to know the movement (Alpha Piscium, Arc, Shrimple)
        for (String g : List.of("setup", "shadowcomp")) for (PackInfo.Program p : info.passes.getOrDefault(g, List.of())) {
            p.sources.replaceAll((t, s) -> Rebuild.steady(s));
            for (PackInfo.Compute c : p.computes) c.source = Rebuild.steady(c.source);
        }
        if (moves && !(steps.isEmpty() && calls.isEmpty())) {
            for (PackInfo.Program p : info.geometry.values()) p.sources.replaceAll((t, s) -> Rebuild.unmoved(Rebuild.still(s, steps, java.util.Set.of()), calls));
            for (List<PackInfo.Program> l : info.passes.values()) for (PackInfo.Program p : l) {
                p.sources.replaceAll((t, s) -> Rebuild.unmoved(Rebuild.still(s, steps, java.util.Set.of()), calls));
                for (PackInfo.Compute c : p.computes) c.source = Rebuild.unmoved(Rebuild.still(c.source, steps, java.util.Set.of()), calls);
            }
        }
        PackInfo.Program mixer = null;
        String named = rip.antimatter.shaders.pack.SmallPicture.mixes(pack);
        if (named != null) {
            for (List<PackInfo.Program> l : info.passes.values()) for (PackInfo.Program p : l) if (p.name.equals(named)) mixer = p;
        } else if (moves) for (PackInfo.Program p : info.passes.getOrDefault("composite", List.of())) {
            String f = p.sources.get(Stage.FRAGMENT);
            if (f != null && Rebuild.mixes(p.sources.get(Stage.VERTEX), f, pack.standard(), p.drawBuffers, ShaderPack::bufferIndex, b -> b < 16 && info.targets[b] != null && !info.targets[b].clear)) mixer = p;
        }
        if (mixer != null && named == null && Rebuild.measures(mixer.sources.get(Stage.FRAGMENT), pack.standard(), mixer.drawBuffers, ShaderPack::bufferIndex)) {
            Log.info("Its own " + mixer.name + " goes on mixing frames, its brightness depends on that");
            mixer = null;
        }
        if (mixer != null && named == null && !Rebuild.asks(mixer.sources.get(Stage.FRAGMENT), pack.standard())) {
            Log.info("Its own " + mixer.name + " goes on mixing frames, it never asks whether a place lies outside the last picture");
            mixer = null;
        }
        if (mixer != null) {
            int way = Rebuild.way(pack.standard(), mixer.sources.values().toArray(new String[0]));
            mixer.sources.replaceAll((t, s) -> Rebuild.alone(s, way, pack.standard()));
        }
        Log.info(String.format(Locale.ROOT, "The full size comes from smaller pictures of several frames%s", mixer == null ? "" : ", its own " + mixer.name + " does not mix them any more"));
    }

    ProgramSpec spec(String name, ProgramSpec.Kind kind, Map<Stage, String> sources, Geometry g, int[] slots) {
        ProgramSpec s = new ProgramSpec();
        s.name = name;
        s.kind = kind;
        s.sources.putAll(sources);
        if (state.moving && kind == ProgramSpec.Kind.GBUFFERS && g != null && g.tagged() && sources.containsKey(Stage.FRAGMENT)) s.sources.put(Stage.FRAGMENT, sources.get(Stage.FRAGMENT) + Rebuild.NOTE);
        s.macros = pack.standard();
        s.attachments = slots;
        s.around = g;
        s.textures = own;
        s.uniforms = uniforms;
        s.alphaTest = kind == ProgramSpec.Kind.GBUFFERS || kind == ProgramSpec.Kind.SHADOW;
        return s;
    }

    void problem(String name, Throwable e) {
        Log.warn(name + ": " + e.getMessage());
        synchronized (problems) {
            ProgramError.add(problems, ProgramError.of(pack, info.folder, name, "", e));
        }
    }

    @Override
    public ShaderPack pack() {
        return pack;
    }

    @Override
    public String dimension() {
        return dimension;
    }

    @Override
    public FrameState state() {
        return state;
    }

    @Override
    public void beginLevel() {
        frames++;
        screens.touch();
    }

    @Override
    public void endLevel() {
    }

    // ------------------------------------------------------------------------------------------- the frame

    /** OpenGL's projection (near -1, far 1) of what the game draws with reversed depth (near 1, far 0). */
    static Matrix4f classic(Matrix4fc game, Matrix4f out) {
        return out.set(game).m02(game.m03() - 2 * game.m02()).m12(game.m13() - 2 * game.m12()).m22(game.m23() - 2 * game.m22()).m32(game.m33() - 2 * game.m32());
    }

    /** The matrices everything drawn from now on uses. {@code sway}: comes before the view of every draw. */
    void matrices(Matrix4fc projection, Matrix4fc sway, Matrix4fc view, double x, double y, double z, int w, int h) {
        Gpu.Buffer b = Gpu.RING.take(Geometry.PASS_SIZE, Gpu.uniformAlign);
        long at = Gpu.RING.address;
        projection.getToAddress(at);
        projection.invert(new Matrix4f()).getToAddress(at + 64);
        sway.getToAddress(at + 128);
        sway.invert(new Matrix4f()).getToAddress(at + 192);
        Matrix4f land = sway.mul(view, new Matrix4f());
        land.getToAddress(at + 256);
        land.invert(new Matrix4f()).getToAddress(at + 320);
        int bx = Mth.floor(x), by = Mth.floor(y), bz = Mth.floor(z);
        MemoryUtil.memPutInt(at + 384, bx);
        MemoryUtil.memPutInt(at + 388, by);
        MemoryUtil.memPutInt(at + 392, bz);
        MemoryUtil.memPutInt(at + 396, 0);
        MemoryUtil.memPutFloat(at + 400, (float) (bx - x));
        MemoryUtil.memPutFloat(at + 404, (float) (by - y));
        MemoryUtil.memPutFloat(at + 408, (float) (bz - z));
        MemoryUtil.memPutFloat(at + 412, 0);
        MemoryUtil.memPutFloat(at + 416, w);
        MemoryUtil.memPutFloat(at + 420, h);
        MemoryUtil.memPutFloat(at + 424, 1f / w);
        MemoryUtil.memPutFloat(at + 428, 1f / h);
        passBuffer = b.handle;
        passOffset = (int) Gpu.RING.offset;
    }

    private void changed() {
        Passes.forget();
        screens.changed();
        world.changed();
    }

    /** Everything before the first thing of the world; then the game's pass is ours. */
    PackPass open(RenderTarget main, Supplier<String> label) {
        commands = Gpu.cmd();
        VkCommandBuffer c = commands;
        Dump.frame();
        Watch.frame(c);
        Watch.mark(c, "clear and begin");
        int w = (int) state.width, h = (int) state.height; // smaller than the main target with a Render Scale below 100
        finer = state.moving && state.scale < 1 ? Math.round(-8 * Rebuild.finer(state.scale)) : 0;
        if (w != shownW || h != shownH) {
            if (shownW != 0 || w != main.width) Log.info("Render Scale: the pack draws " + w + "x" + h + " of " + main.width + "x" + main.height);
            shownW = w;
            shownH = h;
        }
        if (targets.ensure(w, h) | (distance != null && distance.ensure(w, h))) changed();
        lightmap = ((VulkanGpuTextureView) Minecraft.getInstance().gameRenderer.levelLightmap()).vkImageView();
        if (state.moving) again(main.width, main.height);
        int size = Math.max(16, uniforms.size()), step = (size + Gpu.uniformAlign - 1) / Gpu.uniformAlign * Gpu.uniformAlign;
        if (uniformBuffer == null || uniformRoom < step + 1024) { // the warm up may ask for more places between here and the end of write()
            if (uniformBuffer != null) uniformBuffer.close();
            uniformRoom = step + (8191L + Gpu.uniformAlign) / Gpu.uniformAlign * Gpu.uniformAlign;
            uniformBuffer = new Gpu.Buffer(uniformRoom * PLACES * 2, VK12.VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT, true, false);
            screens.changed();
        }
        uniformAt = (int) (Integer.toUnsignedLong(frames) % PLACES * uniformRoom);
        uniforms.write(uniformBuffer.address + uniformAt);
        if (Dump.now()) Dump.text("uniforms", uniforms.list());
        if (Dump.now()) Dump.text("pipelines", String.join("\n", Dump.PIPELINES));
        Gpu.Buffer plain = Gpu.RING.take(160, Gpu.uniformAlign);
        MemoryUtil.memSet(Gpu.RING.address, 0, 160);
        VIEW.getToAddress(Gpu.RING.address);
        new Matrix4f().getToAddress(Gpu.RING.address + 64);
        for (int i = 0; i < 4; i++) MemoryUtil.memPutFloat(Gpu.RING.address + 128 + i * 4, 1);
        plainBuffer = plain.handle;
        plainOffset = Gpu.RING.offset;
        world.frame();
        first.frame(c);

        Gpu.full(c);
        screens.lamps(c);
        targets.clear(c, state.fogColor.x, state.fogColor.y, state.fogColor.z);
        if (state.moving) screens.nobody(c);
        if (distance != null) distance.clear(c);
        Gpu.barrier(c, Gpu.STAGE_COPY, Gpu.WRITE, Gpu.STAGE_ALL, Gpu.READ | Gpu.WRITE);
        screens.run("begin");
        screens.run("shadowcomp");
        screens.run("prepare");
        matrices(classic(CLEAN, new Matrix4f()), CLEAN.invert(new Matrix4f()).mul(PROJECTION), VIEW, state.camX, state.camY, state.camZ, w, h);
        late = false;
        drawing = this;
        draws = 0;
        pass = new PackPass(this, c, w, h, label);
        world.next(Role.SKY);
        Watch.mark(commands, "world: enter");
        enter(true, true);
        if (distance != null) distance.due = true;
        Occlusion.picture = picture;
        return pass;
    }

    private final org.joml.Matrix4d last = new org.joml.Matrix4d();
    private double lastX, lastY, lastZ;
    private int lastW, lastH;

    /** Where a point of this frame was in the last one. */
    private void again(int w, int h) {
        org.joml.Matrix4d now = new org.joml.Matrix4d(classic(CLEAN, new Matrix4f())).mul(new org.joml.Matrix4d(CLEAN).invert()).mul(new org.joml.Matrix4d(PROJECTION)).mul(new org.joml.Matrix4d(VIEW));
        double x = state.camX - lastX, y = state.camY - lastY, z = state.camZ - lastZ;
        state.pastKnown = w == lastW && h == lastH && x * x + y * y + z * z < 64 * 64 && screens.pastKnown();
        org.joml.Matrix4d back = now.invert(new org.joml.Matrix4d());
        state.back.set(back);
        state.then.set(last);
        state.again.set(last.translate(x, y, z).mul(back));
        if (world.tags != null && world.tags.movers != null) state.movers = world.tags.movers.write(state.camX, state.camY, state.camZ, lastX, lastY, lastZ);
        last.set(now);
        lastX = state.camX;
        lastY = state.camY;
        lastZ = state.camZ;
        lastW = w;
        lastH = h;
    }

    /** Land behind land is found out in the middle of the world's pass (core, modern/Occlusion). */
    private final Occlusion.Picture picture = new Occlusion.Picture() {
        @Override
        public void end() {
            why = "look at what is hidden";
            leave();
        }

        @Override
        public long depthView() {
            return targets.depth.view;
        }

        @Override
        public int width() {
            return targets.width;
        }

        @Override
        public int height() {
            return targets.height;
        }

        @Override
        public void resume() {
            enter(false, false);
        }
    };

    /** The frame's values once more, with the shadow matrices as they are now: for a part of the next shadow map. The caller puts {@link #uniformAt} back. */
    void secondUniforms() {
        uniformAt = (int) ((PLACES + Integer.toUnsignedLong(frames) % PLACES) * uniformRoom);
        uniforms.write(uniformBuffer.address + uniformAt);
    }

    /** Begins the real pass the world is drawn in; again after every {@link #leave}. {@code copies}: world programs that read what they draw into get it as it is now. */
    void enter(boolean first, boolean copies) {
        world.begin(first, copies);
        inside = true;
        pass.restarted();
    }

    /** Debug: all buffers as they are now. */
    void dump(String when) {
        if (!Dump.now()) return;
        for (Targets.Buffer b : targets.buffers) if (b != null) Dump.image(commands, when + "_colortex" + b.index, b.main());
        Dump.image(commands, when + "_depth", targets.depth);
        if (when.equals("solid")) for (int i = 0; i < 2; i++) Dump.image(commands, "shadowtex" + i, screens.shadow.depth(i));
        if (when.equals("solid")) for (int i = 0; i < 2; i++) Dump.image(commands, "shadowcolor" + i, screens.shadow.color(i));
    }

    /** The next draw goes to other buffers (a pack with more than the card takes at a time). */
    void turn(int group) {
        guestsGone();
        leave();
        world.open = group;
        enter(false, false);
    }

    /** Debug: what comes after the world's pass was left. */
    private String why = "left";

    /** A mod is about to draw with a pipeline of its own: the world's pass makes room for the one of such things. False: its kind of picture is not ours. */
    boolean guests() {
        if (screens.guesting) return true;
        RenderTarget main = Minecraft.getInstance().gameRenderer.mainRenderTarget();
        if (VulkanConst.toVk(main.getDepthTexture().getFormat()) != targets.depth.format) return false;
        why = "mods";
        leave();
        screens.guest(VulkanConst.toVk(main.getColorTexture().getFormat()));
        Passes.view(commands, state.stepX, state.stepY, targets.width, targets.height, 0, 1);
        return true;
    }

    /** The world goes on. */
    void guestsGone() {
        if (!screens.guesting) return;
        screens.guestDone();
        enter(false, false);
    }

    void leave() {
        if (screens.guesting) screens.guestDone();
        if (!inside) return;
        inside = false;
        Watch.counted(commands);
        VK12.vkCmdEndRenderPass(commands);
        Watch.mark(commands, why);
        Gpu.barrier(commands, Gpu.STAGE_COLOR | Gpu.STAGE_DEPTH, Gpu.WRITE, Gpu.STAGE_ALL, Gpu.READ | Gpu.WRITE);
    }

    /** Solid things are done: the depth is kept, the deferred passes run, blended things follow. */
    public void translucents() {
        if (late) return;
        guestsGone();
        if (distance != null && distance.due) distance.solid(); // there is nothing near
        if (pass != null && inside) pass.shines();
        late = true;
        why = "depth copies, solid hand";
        leave();
        dump("solid");
        VkCommandBuffer c = commands;
        if (targets.depth2 != null) targets.depth2.copyFrom(c, targets.depth);
        Hand.solid(this);
        if (targets.depth1 != null) targets.depth1.copyFrom(c, targets.depth);
        Gpu.barrier(c, Gpu.STAGE_COPY, Gpu.WRITE, Gpu.STAGE_ALL, Gpu.READ | Gpu.WRITE);
        screens.run("deferred");
        if (distance != null) distance.blended();
        world.next(Role.LAND_TRANSLUCENT);
        enter(false, true);
    }

    private int shownW, shownH;
    /** The game's own picture as it was in the last frame. */
    private Object picture0;

    /** The game closed its pass: the last passes, and the picture goes where the game wants it. */
    void finish() {
        guestsGone();
        if (inside) pass.shines(); // nothing blended came in this frame
        Occlusion.picture = null;
        why = "blended hand";
        leave();
        Hand.translucent(this);
        dump("world");
        screens.run("composite");
        RenderTarget main = Minecraft.getInstance().gameRenderer.mainRenderTarget();
        if (picture0 != main.getColorTextureView()) {
            // The driver may give a new image the number of one that is gone: what was made for that one must not be found again.
            if (picture0 != null) Passes.forget();
            picture0 = main.getColorTextureView();
        }
        long view = ((VulkanGpuTextureView) main.getColorTextureView()).vkImageView();
        int format = VulkanConst.toVk(main.getColorTexture().getFormat());
        if (state.moving) screens.rebuild(view, format, main.width, main.height);
        else if (targets.width == main.width && targets.height == main.height) screens.fin(view, format, main.width, main.height);
        else screens.enlarge(view, format, main.width, main.height);
        if (Dump.now()) Dump.image(commands, "main", ((com.mojang.renderpearl.backend.vulkan.VulkanGpuTexture) main.getColorTexture()).vkImage(), VulkanConst.toVk(main.getColorTexture().getFormat()), main.width, main.height);
        Watch.mark(commands, "end");
        Gpu.full(commands);
        drawing = null;
        pass.free();
        pass = null;
        commands = null;
    }

    /** Something went wrong in the middle of a frame: the command buffer is left in a state the game can go on with. */
    void abandon() {
        Occlusion.picture = null;
        if (commands != null && screens.guesting) {
            screens.guesting = false;
            VK12.vkCmdEndRenderPass(commands);
        }
        if (commands != null && inside) leave();
        if (commands != null) Gpu.full(commands);
        drawing = null;
        if (pass != null) pass.free();
        pass = null;
        commands = null;
    }

    // ------------------------------------------------------------------------------------------- the end

    @Override
    public void release() {
        targets.close();
        screens.dropSmall();
        screens.dropGuest();
        if (distance != null) distance.release();
        screens.shadow.release(); // and the core stops keeping land for the light
        changed();
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        if (drawing == this) drawing = null;
        // With the pipelines first needed while playing. Another pack takes over: files are written beside the frames, a frame must not wait for a disk.
        if (Shaders.takingOver) {
            Thread t = new Thread(() -> {
                uniforms.keep();
                Program.save();
            }, "Antimatter Shaders files");
            t.setDaemon(true);
            t.start();
        } else {
            uniforms.keep();
            Program.save();
        }
        release();
        screens.close();
        world.close();
        if (distance != null) distance.close();
        if (uniformBuffer != null) uniformBuffer.close();
        first.close();
    }
}
