package rip.antimatter.shaders;

import rip.antimatter.early.Say;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.platform.GlStateManager;
import rip.antimatter.shaders.gui.Frames;
import rip.antimatter.shaders.gui.Notice;
import rip.antimatter.shaders.compat.DistantHorizons;
import rip.antimatter.shaders.pack.BuiltIn;
import rip.antimatter.shaders.pack.FastRendering;
import rip.antimatter.shaders.pack.OptionMenu;
import rip.antimatter.shaders.pack.PackFlags;
import rip.antimatter.shaders.pack.PackSource;
import rip.antimatter.shaders.pack.ProgramError;
import rip.antimatter.shaders.pack.SafeFile;
import rip.antimatter.shaders.pack.ShaderPack;
import rip.antimatter.shaders.pack.SmallPicture;
import rip.antimatter.shaders.pack.ShadowLimit;
import rip.antimatter.shaders.render.AtlasCycles;
import rip.antimatter.shaders.render.DhTerrain;
import rip.antimatter.shaders.render.Draw;
import rip.antimatter.shaders.render.PackInstance;
import rip.antimatter.shaders.render.Pipeline;
import rip.antimatter.api.ShaderBridge;
import rip.antimatter.shaders.plain.Others;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import org.joml.Matrix4f;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL20C;
import org.lwjgl.opengl.GL30C;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;
import java.util.stream.Stream;

/**
 * The shader pack state: which pack, on or off (K), and the active {@link Pipeline}, built lazily at the first level
 * frame (and again when the dimension changes). Also Antimatter's {@link ShaderBridge} host. Render thread only.
 */
public final class Shaders {
    private static boolean enabled;
    /** Off only for this session after a driver crash: saving the config keeps it on until K or a pack choice. */
    private static boolean onInConfig;
    private static String packName;
    private static Pipeline pipeline;
    /** The pack and dimension that failed to load (not retried every frame). */
    private static String failedKey;
    /** The Shadow quality an OptiFine format pack failed with (null: another failure), so a change retries it once. */
    private static ShadowLimit failedShadow;
    private static String lastMessage = "";
    /** The first-start check of the reload key ran (AmShaders): its result stays the player's to change. */
    private static boolean reloadKeyChecked;
    private static boolean frameActive;
    /**
     * Internal render scale of OptiFine format packs (0.5 to 1.0) saved by the add-on itself: used only with a core from
     * before the shared Render Scale setting (Video Settings, render.scale and render.scaleMode in antimatter.properties).
     */
    private static float renderScale = 1f;
    /** The debug switch -Dantimatter_shaders.renderScale for this run (NaN: none); never saved. */
    private static float labScale = Float.NaN;
    /** Programs that failed in the last build (gbuffers ones join when they compile, at first use). */
    private static final List<ProgramError> problems = new ArrayList<>();
    /** Finished builds (ok or failed): screens wait for the one their Apply started. */
    private static int builds;
    /** The build count an Apply from our screens waits past (-1: none), and until when. */
    private static int watchBuild = -1;
    private static long watchUntil;
    /** Problems already told in the action bar. */
    private static int announced;

    private Shaders() {
    }

    // ------------------------------------------------------------------ config

    public static Path packsDir() {
        Path p = net.neoforged.fml.loading.FMLPaths.GAMEDIR.get().resolve("shaderpacks");
        try {
            Files.createDirectories(p);
        } catch (IOException ignored) {
            // listed as empty
        }
        return p;
    }

    private static Path configFile() {
        return net.neoforged.fml.loading.FMLPaths.CONFIGDIR.get().resolve("antimatter_shaders.properties");
    }

    public static void loadConfig() {
        Properties p = new Properties();
        try (var in = Files.newBufferedReader(configFile())) {
            p.load(in);
        } catch (IOException e) {
            // first start: off, no pack
        }
        enabled = Boolean.parseBoolean(p.getProperty("enabled", "false"));
        reloadKeyChecked = Boolean.parseBoolean(p.getProperty("reloadKeyChecked", "false"));
        FastRendering.load(p);
        packName = p.getProperty("pack", "");
        if (packName.isEmpty()) {
            packName = null;
        } else if (packName.startsWith("Antimatter ") && packName.endsWith(" (built-in)")) {
            packName = null; // the packs that came with the add-on until 0.3.0 are gone: start without a pack
            enabled = false;
        }
        renderScale = parseScale(p.getProperty("renderScale"), 1f);
        // debug: -Dantimatter_shaders.renderScale=<0.5..1.0> overrides the saved scale for this run
        String scale = System.getProperty("antimatter_shaders.renderScale");
        if (scale != null && !scale.isEmpty()) {
            labScale = parseScale(scale, Float.NaN);
        }
        if (CrashGuard.startup()) {
            onInConfig = enabled;
            enabled = false; // the last run died in the driver during a pack build: off until K (the file keeps "on")
        }
        // debug: -Dantimatter_shaders.pack=<name> turns a pack on for a headless run
        String forced = System.getProperty("antimatter_shaders.pack");
        if (forced != null && !forced.isEmpty()) {
            packName = forced;
            enabled = true;
        }
    }

    public static void saveConfig() {
        Properties p = new Properties();
        p.setProperty("enabled", String.valueOf(enabled || onInConfig));
        p.setProperty("pack", packName == null ? "" : packName);
        p.setProperty("reloadKeyChecked", String.valueOf(reloadKeyChecked));
        FastRendering.save(p);
        // Only a scale under 1 is written, so the file stays as before at the default.
        if (renderScale < 1f) p.setProperty("renderScale", String.valueOf(renderScale));
        if (UNSAVED.getAndSet(p) != null) return; // whoever waits to write takes the newer ones
        try {
            net.minecraft.Util.ioPool().execute(Shaders::writeConfig); // the game waits for it when it ends
        } catch (java.util.concurrent.RejectedExecutionException ending) {
            writeConfig();
        }
    }

    /** The settings on their way to the disk: K does not wait for it. */
    private static final java.util.concurrent.atomic.AtomicReference<Properties> UNSAVED = new java.util.concurrent.atomic.AtomicReference<>();

    private static synchronized void writeConfig() {
        Properties p = UNSAVED.getAndSet(null);
        if (p == null) return;
        try {
            var out = new java.io.StringWriter();
            p.store(out, "Antimatter Shaders");
            Files.createDirectories(configFile().getParent());
            SafeFile.write(configFile(), out.toString());
        } catch (IOException e) {
            Log.warn("config not saved: " + e);
        }
    }

    /** A scale from text, clamped to 0.5..1.0; {@code fallback} when missing or not a number. */
    static float parseScale(String text, float fallback) {
        if (text == null) return fallback;
        try {
            float v = Float.parseFloat(text.trim());
            if (!Float.isFinite(v)) return fallback;
            return Math.max(0.5f, Math.min(1f, v));
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    /**
     * The internal render scale for OptiFine format packs (1.0: the window's own size): the debug override of this run,
     * then the core's shared setting for shader packs (0.4 to 1; it may change while the pack runs, which resizes only
     * the screen sized targets at the next level frame), then (older core) the add-on's own saved value.
     */
    public static float renderScale() {
        if (!Float.isNaN(labScale)) return labScale;
        float shared = ShaderTrials.renderScale();
        // the core goes below 0.5 only for adaptive Auto, after this add-on declared its floor (ShaderTrials)
        if (!Float.isNaN(shared)) return Math.max(ShaderTrials.SCALE_FLOOR, Math.min(1f, shared));
        return renderScale;
    }

    /**
     * Sets the internal render scale (clamped to 0.5..1.0). With a core that shares the setting this is the Benchmark's
     * session value (never saved; the player's choice stays); with an older core it is saved here. The running pipeline
     * resizes its buffers at its next level frame. Replaces a debug override of this run. For the Benchmark tool; render
     * thread.
     */
    public static void setRenderScale(float scale) {
        float v = parseScale(String.valueOf(scale), renderScale);
        labScale = Float.NaN;
        if (ShaderTrials.renderScaleOverride(Math.round(v * 100f))) return;
        if (v == renderScale) return;
        renderScale = v;
        saveConfig();
    }

    /** Why Fast Rendering changes nothing right now, or null. Render thread. */
    public static Component fastNote() {
        if (!Pipeline.joinsPossible()) return Component.translatable("antimatter_shaders.fast.driver");
        if (!DistantHorizons.active()) return null;
        if (!DistantHorizons.own()) return Component.translatable("antimatter_shaders.fast.horizons");
        return enabled() && pipeline != null && pipeline.dh == null ? Component.translatable("antimatter_shaders.fast.land") : null;
    }

    /** The part of the width and height a pack draws. */
    public static float packSize(ShaderPack p) {
        float asked = renderScale();
        // packs of others have no step behind a picture of the full size here that could put it together; ours smooth their edges with it
        float size = FastRendering.size(p, asked, Minecraft.getInstance().getMainRenderTarget().height);
        return p.joins && !p.nativeFormat() ? Math.min(.9f, size) : size;
    }

    /** The packs that come with the add-on, then those in shaderpacks/: zips and folders that hold a shaders folder. */
    public static List<String> listPacks() {
        List<String> out = new ArrayList<>();
        try (Stream<Path> s = Files.list(packsDir())) {
            s.sorted().forEach(p -> {
                String n = p.getFileName().toString();
                if (Files.isDirectory(p) ? Files.isDirectory(p.resolve("shaders")) : n.toLowerCase(java.util.Locale.ROOT).endsWith(".zip")) {
                    out.add(n);
                }
            });
        } catch (IOException e) {
            // none
        }
        return BuiltIn.with(out);
    }

    public static boolean reloadKeyChecked() {
        return reloadKeyChecked;
    }

    public static void setReloadKeyChecked() {
        reloadKeyChecked = true;
        saveConfig();
    }

    public static boolean enabled() {
        return enabled && packName != null && Others.drawer() == null;
    }

    /** Why packs cannot be drawn in this game, or null. */
    public static Component unavailable() {
        return Others.drawer() == null ? null : Component.translatable("antimatter_shaders.unavailable.mod", Others.drawer());
    }

    /** By pack: why this computer cannot run it, empty when it can. Only asked where compute programs are missing. */
    private static final Map<String, Optional<Component>> refused = new HashMap<>();

    /** Why this computer cannot draw this pack, or null. Render thread. */
    public static Component refused(String pack) {
        if (pack == null || Pipeline.computeHere()) {
            return null;
        }
        return refused.computeIfAbsent(pack, name -> {
            try (PackSource src = BuiltIn.open(packsDir(), name)) {
                ShaderPack p = src == null ? null : ShaderPack.load(src, standardMacros(), readOptions(name));
                return p != null && PackFlags.needsCompute(p, p.folderFor("minecraft:overworld")) ? Optional.of(Component.translatable("antimatter_shaders.needs_compute", glVersion)) : Optional.empty();
            } catch (IOException | RuntimeException e) {
                return Optional.empty(); // what else is wrong with it is told when it is switched on
            }
        }).orElse(null);
    }

    /** This computer or this version of the game cannot run the pack, and that is said in plain words. */
    private static final class Refused extends IOException {
        Refused(Component why) {
            super(why.getString());
        }
    }

    /** The driver's version of OpenGL, once {@link #standardMacros} has asked for it. */
    private static volatile String glVersion = "?";

    public static String packName() {
        return packName;
    }

    public static AtlasCycles animationCycles() {
        return enabled && pipeline != null && com.mojang.blaze3d.systems.RenderSystem.isOnRenderThread()
                ? pipeline.animationCycles() : null;
    }

    /** Shaders on and the pack's pipeline built (the last level frame ran through it, unless it failed). */
    public static boolean active() {
        return enabled && pipeline != null;
    }

    /** A pack is selected: its terrain programs read the pack stream. */
    public static boolean optifineFormat() {
        return packName != null;
    }

    public static String lastMessage() {
        return lastMessage;
    }

    /**
     * K: shaders on or off. The pack's pipeline stays as it is while off, with its buffers ({@link #thrift} gives them back when the memory is needed),
     * so turning it back on only swaps the shaders the chunk layers return: no compile and no terrain rebuild. Antimatter
     * keeps its terrain variants of both sides the same way.
     */
    public static void toggle() {
        if (unavailable() != null) {
            say(unavailable().getString(), ChatFormatting.YELLOW);
            return;
        }
        if (packName == null) {
            List<String> packs = listPacks();
            if (packs.isEmpty()) {
                say("No shader packs in shaderpacks/", ChatFormatting.YELLOW);
                return;
            }
            packName = packs.get(0);
        }
        enabled = !enabled;
        onInConfig = false;
        saveConfig();
        switched();
        lastMessage = "Shaders " + (enabled ? "on: " + packName : "off");
        Log.info(lastMessage);
        Notice.switched(enabled);
    }

    /**
     * Selects a pack and applies it: {@code name} null ("None") turns shaders off and keeps the last pack for K. The
     * same pack only switches on or off (its resident pipeline stays); another pack loads from its files, or is there already when it
     * was drawn in this session ({@link Kept}). Until it is there, the one before goes on.
     */
    public static void select(String name, boolean on) {
        String was = packName;
        if (name != null) {
            packName = name;
        }
        enabled = on && name != null;
        onInConfig = false;
        saveConfig();
        if (java.util.Objects.equals(was, packName)) {
            switched();
        } else {
            another();
        }
    }

    /** Another pack was chosen. */
    private static void another() {
        rehearseAgain();
        if (enabled() && pipeline != null) {
            again(false);
        } else {
            if (making != null) {
                making.stop();
                making = null;
            }
            putAway();
            if (enabled()) Notice.switched(true);
        }
        switched();
    }

    /** A pack that was drawn in this session and is not now, with all it has. Chosen again it draws from the next picture on. {@code note}: what it was made for, {@link Making#note}. */
    private record Kept(String note, Pipeline pipeline, boolean landCounts, boolean landAtLoad, boolean dhCandidate, boolean dhAtLoad, boolean fullSize, List<ProgramError> problems, long since) {
    }

    /** The latest last. */
    private static final java.util.ArrayDeque<Kept> KEPT = new java.util.ArrayDeque<>();
    private static final int MOST = 2;
    /** Of {@link #pipeline}: what it was made for, and since when it rests (0: it does not). */
    private static String note;
    private static long resting;
    /** {@link FastRendering#kept} of {@link #pipeline}. */
    private static boolean fullSize;

    /** {@link #pipeline} makes room for another pack or dimension and stays for later. */
    private static void putAway() {
        stale = false;
        Pipeline p = pipeline;
        if (p == null) return;
        if (p.dh != null) DistantHorizons.noPackFrame(0);
        pipeline = null;
        packActive(false);
        String made = note;
        boolean rests = resting != 0;
        note = null;
        resting = 0;
        if (made == null || !p.warm || kept(made) != null) {
            retire(p);
            return;
        }
        if (!rests) p.rest();
        KEPT.addLast(new Kept(made, p, landCounts, landAtLoad, dhCandidate, dhAtLoad, fullSize, List.copyOf(problems), System.nanoTime()));
        if (KEPT.size() > MOST) retire(KEPT.removeFirst().pipeline);
        thrift(false);
    }

    /** The files or the options of a pack are others now. */
    private static void forget(String name) {
        KEPT.removeIf(k -> {
            if (!k.pipeline.pack.src.name.equals(name)) return false;
            dispose(k.pipeline);
            return true;
        });
    }

    /** A pack that was put away draws again. */
    private static void back(Kept k) {
        KEPT.remove(k);
        putAway();
        pipeline = k.pipeline;
        note = k.note;
        resting = 0;
        landCounts = k.landCounts;
        landAtLoad = k.landAtLoad;
        dhCandidate = k.dhCandidate;
        dhAtLoad = k.dhAtLoad;
        fullSize = k.fullSize;
        FastRendering.readBefore(fullSize);
        problems.clear();
        problems.addAll(k.problems);
        announced = problems.size();
        pipeline.problems(problems);
        builds++;
        CrashGuard.built(true);
        terrainVertex(pipeline.terrainVertex);
        Log.info(packName + " for " + pipeline.dimension + " is back from before");
        lastMessage = Say.t("Loaded {}", packName);
        pipeline.later();
        packActive(true);
        graphics();
    }

    /** Between two questions how much memory the card has left. */
    private static final long LOOK = 20_000_000_000L;
    private static long lookedAt;

    /** What rests gives its buffers back when it is too much, when the card has little left ({@code look}: ask it) or when nobody comes back ({@link rip.antimatter.shaders.pack.Rest}). */
    private static void thrift(boolean look) {
        long kb = 0;
        try {
            kb = rip.antimatter.machine.Machine.vramKb;
        } catch (LinkageError olderCore) {
            // not known there
        }
        List<Pipeline> all = new ArrayList<>();
        List<Long> since = new ArrayList<>();
        if (pipeline != null && resting != 0) {
            all.add(pipeline);
            since.add(resting);
        }
        for (var i = KEPT.descendingIterator(); i.hasNext(); ) {
            Kept k = i.next();
            all.add(k.pipeline);
            since.add(k.since);
        }
        boolean[] gives = rip.antimatter.shaders.pack.Rest.gives(all.stream().mapToLong(Pipeline::bytes).toArray(), since.stream().mapToLong(Long::longValue).toArray(), System.nanoTime(),
                look && little() ? 0 : rip.antimatter.shaders.pack.Rest.may(kb));
        for (int i = 0; i < gives.length; i++) {
            if (!gives[i]) continue;
            Log.info(all.get(i).pack.src.name + " gives " + (all.get(i).bytes() >> 20) + " MB of buffers back while it rests");
            all.get(i).release();
        }
    }

    private static boolean rests() {
        if (pipeline != null && resting != 0 && pipeline.bytes() > 0) return true;
        for (Kept k : KEPT) if (k.pipeline.bytes() > 0) return true;
        return false;
    }

    /** Debug: as if so many megabytes were free. */
    private static final int FREE = Integer.getInteger("antimatter_shaders.freeVideo", -1);

    /** Less than 400 MB of graphics memory are free. Not known: no. */
    private static boolean little() {
        if (FREE >= 0) return FREE < 400;
        var c = org.lwjgl.opengl.GL.getCapabilities();
        int kb = -1;
        if (c.GL_NVX_gpu_memory_info) {
            kb = GL11C.glGetInteger(org.lwjgl.opengl.NVXGPUMemoryInfo.GL_GPU_MEMORY_INFO_CURRENT_AVAILABLE_VIDMEM_NVX);
        } else if (c.GL_ATI_meminfo) {
            try (var stack = org.lwjgl.system.MemoryStack.stackPush()) {
                var four = stack.mallocInt(4);
                GL11C.glGetIntegerv(org.lwjgl.opengl.ATIMeminfo.GL_TEXTURE_FREE_MEMORY_ATI, four);
                kb = four.get(0);
            }
        }
        return kb >= 0 && kb < 400 << 10;
    }

    /** Drops the pipeline; the next level frame with shaders on builds it again from the files (R, another pack, options). */
    public static void reload() {
        rehearseAgain();
        if (packName != null) forget(packName);
        if (making != null) {
            making.stop();
            making = null;
        }
        closePipeline();
        if (enabled()) Notice.switched(true);
        switched();
    }

    /**
     * On or off took effect. Antimatter is told; the pipeline rests while off; a pack that failed to load
     * is tried again when turned on; with Fabulous graphics the transparency targets go while a pack is on and come back
     * after. Nothing is rebuilt: the chunk meshes serve vanilla's shaders and the pack's alike (Antimatter switches its
     * vertex format itself if a shader needs another one, and keeps its terrain variants of both).
     */
    private static void switched() {
        packActive(active());
        if (packName == null) {
            terrainVertex(null); // no pack selected: no extra vertex data (K alone never changes it)
        }
        if (enabled) {
            failedKey = null;
            resting = 0;
            if (pipeline != null) pipeline.later(); // what was not made yet when they went off
        } else {
            CrashGuard.clear(); // a pack still in its first frames did not crash
            if (making != null) {
                making.stop();
                making = null;
            }
            if (stale && pipeline != null && !pipeline.pack.src.name.equals(packName)) {
                putAway(); // another one was on its way: that one is made when they come on again
            } else if (pipeline != null && resting == 0) {
                pipeline.rest();
                resting = System.nanoTime();
                thrift(false);
            }
        }
        graphics();
    }

    /**
     * The options of {@code pack} were written: when it is the selected pack its programs are built again (now if it is
     * on, at the next enable if it is off; a kept pipeline with the old options goes either way). No terrain rebuild.
     */
    public static void applyOptions(String pack) {
        rehearseAgain();
        forget(pack);
        if (!pack.equals(packName)) return;
        if (enabled() && pipeline != null) {
            again(Levels.choosing);
        } else if (enabled() || pipeline != null || making != null) {
            reload();
        }
    }

    /** Fast Rendering went on or off: the pack is read in another way. */
    static void remade() {
        rehearseAgain();
        if (enabled() && pipeline != null) again(Levels.byItself());
        else reload();
    }

    /** The pack that draws is not up to date any more: it draws on until the new one is ready. Nobody is told when Best Graphics has changed it. */
    private static boolean stale, quiet;

    private static void again(boolean byItself) {
        if (making != null) {
            making.stop();
            making = null;
        }
        stale = true;
        quiet = byItself;
        failedKey = null;
        if (!quiet) Notice.switched(true);
    }

    /** Something of the pack is being made. */
    public static boolean changing() {
        return making != null || stale;
    }

    /** A pack whose place another one has taken. It goes some frames later, when the graphics card is through with it. */
    private static Pipeline retired;
    private static int retiredFrames;

    private static void retire(Pipeline p) {
        if (retired != null) dispose(retired);
        retired = p;
        retiredFrames = 4;
    }

    private static void dispose(Pipeline p) {
        try {
            p.close();
            p.pack.src.close();
        } catch (Throwable t) {
            Log.error("closing the pipeline", t);
        }
    }

    // ------------------------------------------------------------------ options and problems (screens)

    /** The per-pack option file, shaderpacks/&lt;pack&gt;.txt (the name OptiFine and Iris use). */
    public static Path optionFile(String pack) {
        return packsDir().resolve(pack + ".txt");
    }

    public static String readOptions(String pack) {
        Path f = optionFile(pack);
        try {
            return Files.isRegularFile(f) ? Files.readString(f) : null;
        } catch (IOException e) {
            Log.warn("options of " + pack + " not read: " + e);
            return null;
        }
    }

    /** Writes the option file, so that a crash never leaves half of it. */
    public static void writeOptions(String pack, String text) throws IOException {
        SafeFile.write(optionFile(pack), text);
        Levels.written(pack);
    }

    /**
     * A pack's option pages for the option screens, labels in {@code locale}: its files and option file read, no GL
     * objects made, the source closed again.
     */
    public static OptionMenu loadMenu(String pack, String locale) throws IOException {
        PackSource src = BuiltIn.open(packsDir(), pack);
        if (src == null) {
            throw new IOException("not a shader pack: " + pack);
        }
        try {
            return OptionMenu.load(ShaderPack.load(src, standardMacros(), readOptions(pack)), locale);
        } finally {
            src.close();
        }
    }

    /** Programs that failed in the last build of the active pack. */
    public static List<ProgramError> problems() {
        return Collections.unmodifiableList(problems);
    }

    public static int builds() {
        return builds;
    }

    /** Our screens applied a change: the next build's problems open the error screen (if one comes soon). */
    public static void watchNextBuild() {
        Minecraft mc = Minecraft.getInstance();
        if (enabled() && mc.level != null) {
            watchBuild = builds;
            watchUntil = System.nanoTime() + 20_000_000_000L;
        }
    }

    /** True once when a watched build finished with problems. */
    public static boolean takeProblemsToShow() {
        if (watchBuild < 0) {
            return false;
        }
        if (System.nanoTime() > watchUntil) {
            watchBuild = -1;
            return false;
        }
        if (builds > watchBuild) {
            watchBuild = -1;
            return !problems.isEmpty();
        }
        return false;
    }

    // ------------------------------------------------------------------ a build that can be watched

    /** The pack that is being made beside the frames, null: none. */
    private static Making making;
    /** The game stands still for it: only while a world is entered, where nothing is to be seen yet. */
    private static boolean still;
    /** Of the render thread's time a build may take this much each frame, and again each tick (screens without a world behind them). */
    private static final long PIECE = 2_000_000L;

    /** Every tick, between two pictures: makes the chosen pack if the world waits for it, and puts it in when it is ready. */
    public static void prepare() {
        if (still) return;
        Minecraft mc = Minecraft.getInstance();
        if (rehearsal != null || mc.level == null) rehearse(mc, false);
        if (retired != null && (mc.level == null || --retiredFrames <= 0)) {
            Pipeline p = retired;
            retired = null;
            dispose(p);
        }
        if (making != null && !wanted(making)) {
            making.stop();
            making = null;
        }
        if (mc.level == null) {
            if (inWorld) {
                inWorld = false;
                if (pipeline != null) pipeline.leave();
                for (Kept k : KEPT) k.pipeline.leave();
            }
        } else {
            inWorld = true;
            long now = System.nanoTime();
            if (now - lookedAt > LOOK) {
                lookedAt = now;
                if (rests()) thrift(true);
            }
        }
        if (making == null) {
            if (!awaited()) return;
            boolean little = little();
            // the old picture goes on while another pack is made, but not when both do not fit: then the memory is there before it is asked for
            if (!stale || pipeline == null || !pipeline.dimension.equals(mc.level.dimension().location().toString()) || little && !pipeline.pack.src.name.equals(packName)) putAway();
            if (little) thrift(true);
            CrashGuard.buildStart(packName);
            keepTranslations();
            try {
                making = new Making(packName, mc.level.dimension().location().toString(), false, n -> n.equals(note) || kept(n) != null);
            } catch (Throwable t) {
                fail(t);
                return;
            }
            if (making.over() && making.failure == null) {
                Kept k = kept(making.note);
                making = null;
                if (k != null) {
                    back(k);
                } else { // it is the one that draws: another was on its way and is not wanted any more
                    stale = false;
                    FastRendering.readBefore(fullSize);
                    builds++;
                    CrashGuard.built(true);
                }
                return;
            }
            if (!making.shadowLimit.line().equals(shadowLogged)) {
                shadowLogged = making.shadowLimit.line();
                Log.info(shadowLogged);
            }
        }
        if (mc.screen instanceof net.minecraft.client.gui.screens.ReceivingLevelScreen) {
            standStill();
        } else if (making.step(System.nanoTime() + PIECE)) {
            ready();
        }
    }

    private static boolean inWorld;

    private static Kept kept(String note) {
        for (Kept k : KEPT) if (k.note.equals(note)) return k;
        return null;
    }

    /** What was translated once is read the next time a world is entered. */
    private static void keepTranslations() {
        rip.antimatter.shaders.glsl.Translations.keepIn(Boolean.getBoolean("antimatter_shaders.translateAlways") ? null
                : net.neoforged.fml.loading.FMLPaths.GAMEDIR.get().resolve(".antimatter").resolve("translations"));
    }

    /** The chosen pack before there is a world, and for which pack that was done since the start of the game. */
    private static Making rehearsal;
    private static final Set<String> REHEARSED = new java.util.HashSet<>();
    private static final String OVERWORLD = "minecraft:overworld";
    private static final boolean REHEARSE = !"false".equals(System.getProperty("antimatter_shaders.rehearse"));

    /** Its files or options have changed. */
    private static void rehearseAgain() {
        REHEARSED.clear();
        toRehearse = null;
        if (rehearsal == null) return;
        rehearsal.stop();
        rehearsal = null;
        rehearsalOver();
    }

    /**
     * In the menus, once for a new pack, new options, a new version or driver: the chosen pack's programs are made and kept, also while shaders are off. Whoever switches
     * them on finds them finished. One at a time, none in the first second, none while the mouse moves or a key is down: the driver holds the whole game up for a
     * moment while it finishes one. After it the packs that come with the add-on: whoever tries the other one does not wait either. It ends when a world is entered; what is
     * there by then is found, the rest is made in the usual way.
     *
     * <p>{@code loading}: a world is being loaded and there is only a bar to be seen. All programs at once then, whatever the mouse does.
     */
    private static void rehearse(Minecraft mc, boolean loading) {
        boolean inside = mc.level != null && !loading;
        if (rehearsal != null) {
            boolean gone = inside || pipeline != null || !rehearsal.name.equals(packName) && !ours(rehearsal.name) || unavailable() != null;
            rehearsal.hurry = loading;
            if (gone) rehearsal.stop();
            else if (!loading && !calm(mc) || !rehearsal.step(loading ? System.nanoTime() + 4 * PIECE : 0)) return;
            else if (rehearsal.failure != null) Log.info("the programs of " + rehearsal.name + " are not made ahead: " + rehearsal.failure);
            if (gone) {
                REHEARSED.remove(rehearsal.name);
                toRehearse = null;
            }
            rehearsal = null;
            rehearsalOver();
            CrashGuard.clear();
            return;
        }
        if (!REHEARSE || inside || pipeline != null || making != null || packName == null || unavailable() != null || CrashGuard.plain() || !mc.isGameLoadFinished()
                || mc.getOverlay() != null || weak() || !loading && !calm(mc)) return;
        String name = nextRehearsal();
        if (name == null || !BuiltIn.exists(packsDir(), name)) return;
        keepTranslations();
        try {
            Making m = new Making(name, OVERWORLD, true, n -> false);
            if (m.over()) {
                rehearsalOver();
                return; // they lie on the disk
            }
            CrashGuard.buildStart(name);
            rehearsal = m;
        } catch (Throwable t) {
            rehearsalOver();
            Log.info("the programs of " + name + " are not made ahead: " + t);
        }
    }

    /** Those that are still to come; null: not counted yet. */
    private static java.util.ArrayDeque<String> toRehearse;

    /** The chosen pack, then those of the list that come with the add-on, also as files in the folder. */
    private static String nextRehearsal() {
        if (!REHEARSED.contains(packName)) {
            REHEARSED.add(packName);
            return packName;
        }
        if (toRehearse == null) {
            toRehearse = new java.util.ArrayDeque<>();
            for (String s : listPacks()) if (ours(s)) toRehearse.add(s);
        }
        for (String s; (s = toRehearse.poll()) != null; ) if (REHEARSED.add(s)) return s;
        return null;
    }

    private static boolean ours(String name) {
        return BuiltIn.is(name.endsWith(".zip") ? name.substring(0, name.length() - 4) : name);
    }

    private static void rehearsalOver() {
        rip.antimatter.shaders.compat.DistantHorizons.rehearsal = false;
        FastRendering.reading(packName); // it may have been another pack's turn
    }

    /** After every picture of the game while a world is loaded: with nothing to be seen but a bar, the programs that K will want are made. The server works beside it. */
    public static void loading() {
        Minecraft mc = Minecraft.getInstance();
        if (still || making != null || !(mc.screen instanceof net.minecraft.client.gui.screens.LevelLoadingScreen || mc.screen instanceof net.minecraft.client.gui.screens.ReceivingLevelScreen
                || mc.screen instanceof net.minecraft.client.gui.screens.ConnectScreen)) return;
        rehearse(mc, true);
    }

    private static long touched;
    private static double mouseX, mouseY;

    /** Nobody has moved the mouse or held a key for a second. Asked once a tick; the first answers after a pause are no. */
    private static boolean calm(Minecraft mc) {
        long now = System.nanoTime(), w = mc.getWindow().getWindow();
        boolean busy = touched == 0 || mc.mouseHandler.xpos() != mouseX || mc.mouseHandler.ypos() != mouseY;
        mouseX = mc.mouseHandler.xpos();
        mouseY = mc.mouseHandler.ypos();
        for (int b = 0; b <= org.lwjgl.glfw.GLFW.GLFW_MOUSE_BUTTON_LAST && !busy; b++) busy = org.lwjgl.glfw.GLFW.glfwGetMouseButton(w, b) != 0;
        for (int k = org.lwjgl.glfw.GLFW.GLFW_KEY_SPACE; k <= org.lwjgl.glfw.GLFW.GLFW_KEY_LAST && !busy; k++) busy = org.lwjgl.glfw.GLFW.glfwGetKey(w, k) != 0;
        if (busy) touched = now;
        return now - touched > 1_000_000_000L;
    }

    /** Drawn by the processor, or a computer with little to spare. */
    private static boolean weak() {
        try {
            return "SOFTWARE".equals(String.valueOf(rip.antimatter.machine.Machine.gpuKind)) || Runtime.getRuntime().availableProcessors() < 6
                    || Runtime.getRuntime().maxMemory() < 1_500_000_000L;
        } catch (LinkageError olderCore) {
            return true;
        }
    }

    /** A little of it after each picture of the world; what is ready is put in by {@link #prepare}, never in the middle of a picture. */
    private static void onTheSide() {
        if (making == null || still || !wanted(making)) return;
        making.step(System.nanoTime() + PIECE);
    }

    private static boolean wanted(Making m) {
        Minecraft mc = Minecraft.getInstance();
        return enabled() && mc.level != null && m.name.equals(packName) && m.dimension.equals(mc.level.dimension().location().toString())
                && m.shadowLimit.sameAs(ShaderTrials.shadowQuality()) && unavailable() == null;
    }

    private static void standStill() {
        still = true;
        boolean ended = false;
        Frames.begin(AmShaders.TOGGLE);
        try {
            while (!making.step(System.nanoTime() + 20_000_000L)) {
                if (ended = Frames.stopped()) break;
                Frames.game();
                Thread.sleep(1);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            ended |= Frames.end();
            still = false;
        }
        if (ended && enabled) {
            toggle(); // K was pressed meanwhile
        } else if (making != null) {
            ready();
        }
    }

    /** It is over: the pack draws from the next picture on, or everybody learns why not. */
    private static void ready() {
        Making m = making;
        making = null;
        builds++;
        if (m.failure != null) {
            failedToLoad(m);
            return;
        }
        if (pipeline != null && !pipeline.pack.src.name.equals(m.name)) putAway(); // its problems go with it
        else if (pipeline != null) retire(pipeline);
        problems.clear();
        problems.addAll(m.problems);
        pipeline = m.pipeline;
        note = m.note;
        fullSize = FastRendering.kept();
        resting = 0;
        stale = false;
        pipeline.problems(problems); // programs that are made later tell theirs there too
        landCounts = m.landCounts;
        landAtLoad = m.landAtLoad;
        dhCandidate = m.dhCandidate;
        dhAtLoad = m.dhCandidate && m.dhAtLoad;
        CrashGuard.built(true);
        ShaderBridge.programsMade(); // a long first draw with them is driver compile work, not a GPU hang
        terrainVertex(pipeline.terrainVertex);
        Log.info("Loaded " + packName + " for " + m.dimension + " in " + m.times() + (pipeline.errors.isEmpty() ? "" : ", problems: " + pipeline.errors));
        lastMessage = "Loaded " + packName + " in " + m.millis() + " ms";
        announced = 0;
        announceProblems();
        pipeline.later(); // forgets the texts when it is through
        packActive(true);
        graphics();
    }

    private static void failedToLoad(Making m) {
        Throwable t = m.failure;
        stale = false; // what draws goes on
        CrashGuard.built(false);
        boolean refused = t instanceof Refused; // nothing is wrong with the pack
        if (!refused) Log.error("Shader pack " + packName + " failed", t);
        if (pipeline != null && !pipeline.pack.src.name.equals(m.name)) putAway(); // the one before is not what was chosen
        failedKey = m.name + "@" + m.dimension;
        failedShadow = m.shadowLimit;
        problems.clear();
        problems.addAll(m.problems);
        if (problems.isEmpty() && !refused) {
            problems.add(ProgramError.pack(packName, t.getMessage() == null ? t.toString() : t.getMessage()));
        }
        announced = problems.size();
        say(refused ? packName + ": " + t.getMessage() : Say.t("{} failed: {}", packName, t.getMessage()), ChatFormatting.RED);
    }

    static IOException needsCompute() {
        return new Refused(Component.translatable("antimatter_shaders.needs_compute.long", glVersion));
    }

    static IOException needsFeatures(List<String> missing) {
        return new Refused(Component.translatable("antimatter_shaders.needs_features", String.join(", ", missing)));
    }

    /**
     * The chunks may get the pack's data while its programs are made: beside the vertices the game draws with, which stay as they are.
     * Not while another pack draws.
     */
    static void early(Pipeline p) {
        if (pipeline == null) terrainVertex(p.terrainVertex);
    }

    private static boolean told;

    /** The game starts. With shaders on nothing is built for a picture without them first. */
    static void start() {
        told = enabled();
        ShaderBridge.setPackActive(told);
    }

    /** Antimatter draws for a pack from the first picture that is one, not from the key on. */
    private static void packActive(boolean on) {
        if (told == on) return;
        told = on;
        ShaderBridge.setPackActive(on);
    }

    private static void graphics() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.levelRenderer != null && mc.level != null && mc.options.graphicsMode().get() == net.minecraft.client.GraphicsStatus.FABULOUS) {
            mc.levelRenderer.graphicsChanged();
        }
    }

    /** Shaders are on and there is a world, but the pack is not ready for it and has not failed there. */
    private static boolean awaited() {
        Minecraft mc = Minecraft.getInstance();
        if (!enabled() || mc.level == null || unavailable() != null) return false;
        String dimension = mc.level.dimension().location().toString();
        return (stale || pipeline == null || !pipeline.dimension.equals(dimension)) && !(packName + "@" + dimension).equals(failedKey);
    }

    /** How far the pack is, or null: nothing is being built. */
    public static Progress progress() {
        return stale && quiet ? null : making != null ? making.progress : awaited() ? FIRST : null;
    }

    private static final Progress FIRST = new Progress(null);

    private static void closePipeline() {
        stale = false;
        if (pipeline != null) {
            if (pipeline.dh != null) DistantHorizons.noPackFrame(0);
            try {
                pipeline.close();
                pipeline.pack.src.close();
            } catch (Throwable t) {
                Log.error("closing the pipeline", t);
            }
            pipeline = null;
            note = null;
            resting = 0;
            packActive(false);
        }
    }

    private static void say(String msg, ChatFormatting color) {
        lastMessage = msg;
        Log.info(msg);
        Minecraft mc = Minecraft.getInstance();
        if (mc.player != null) {
            mc.player.displayClientMessage(Component.literal(Say.t(msg)).withStyle(color), true);
        }
    }

    // ------------------------------------------------------------------ pipeline

    /** Whether the pack is there for this dimension. One that no longer fits what it was made for goes, {@link #prepare} makes it again. */
    private static boolean load(String dimension) {
        if (!enabled()) {
            return false;
        }
        if (pipeline != null && !ShaderTrials.shadowQuality().sameAs(pipeline.pack.shadowLimit)) {
            // the shared Shadow quality changed (Video Settings, a Benchmark measurement): the pack's consts change
            if (!stale) {
                Log.info("Shadow quality changed: " + packName + " loads again");
                again(Levels.byItself());
            }
        }
        if (pipeline != null && landCounts && landAtLoad != DistantHorizons.active()) {
            Log.info("The distant land is " + (landAtLoad ? "off: " : "on: ") + packName + " loads again");
            closePipeline();
        }
        if (pipeline != null && pipeline.dimension.equals(dimension)) {
            if (!dhCandidate || dhAtLoad == DistantHorizons.packPrograms()) {
                if (pipeline.dh == null || DistantHorizons.connectPrograms()) {
                    if (ShaderBridge.terrainVertex() == null) {
                        terrainVertex(pipeline.terrainVertex); // it went when the player came into this world with shaders off
                    }
                    return true;
                }
            }
            // Distant Horizons' rendering went on or off: the pack sees DISTANT_HORIZONS (its programs and properties change)
            Log.info("Distant Horizons " + (dhAtLoad ? "stopped" : "started") + " drawing LODs: " + packName + " loads again");
            closePipeline();
        }
        String key = packName + "@" + dimension;
        if (key.equals(failedKey) && failedShadow != null && !ShaderTrials.shadowQuality().sameAs(failedShadow)) {
            // the pack failed with other shadow consts: the changed Shadow quality (Off, for one) gets one new try
            Log.info("Shadow quality changed: " + packName + " loads again");
            failedKey = null;
        }
        return false; // the next tick makes it, and until then the game draws
    }

    /** The last "Shadow quality: ..." line logged, so a pack build logs it only when it changed. */
    private static String shadowLogged;

    /**
     * Hands the selected pack's vertex data to Antimatter (its block ids; the pack stream beside vanilla's unchanged
     * vertices). Antimatter rebuilds sections in the background only when the ids differ from what the meshes were built
     * with (a new pack, other block ids); a dimension change or a reload of the same pack rebuilds nothing, and K only the
     * first time in a world that was entered with shaders off ({@link #enteredOff}).
     */
    private static void terrainVertex(ShaderBridge.TerrainVertex tv) {
        ShaderBridge.TerrainVertex cur = ShaderBridge.terrainVertex();
        boolean same = cur == tv || cur != null && tv != null && java.util.Arrays.equals(cur.blockIds(), tv.blockIds())
                && java.util.Arrays.equals(cur.layers(), tv.layers()) && Pipeline.attributes(cur) == Pipeline.attributes(tv);
        if (same) {
            return;
        }
        ShaderBridge.setTerrainVertex(tv);
        Log.info("Terrain vertex data: " + (tv == null ? "none (vanilla's vertex only)" : "pack stream with " + (tv.blockIds() == null ? "no" : "the pack's") + " block ids"
                + (Pipeline.packed(tv) ? ", compact (attributes " + Integer.toBinaryString(Pipeline.attributes(tv)) + ")" : ", full")));
    }

    /** The world the terrain was built for last. */
    private static java.lang.ref.WeakReference<Object> vertexWorld = new java.lang.ref.WeakReference<>(null);

    /**
     * Shaders off cost nothing: with a pack's data beside it the terrain cannot join equal faces and uploads more than
     * twice the bytes. So the data goes when the player enters a world or dimension with shaders off, where every section
     * is built anyway. Switched off inside one it stays there, and the next K rebuilds nothing.
     */
    private static void enteredOff(Object world) {
        if (vertexWorld.get() != world) {
            vertexWorld = new java.lang.ref.WeakReference<>(world);
            terrainVertex(null);
        }
    }

    /** Tells new problems (gbuffers programs fail at first use, after the build) in the action bar and the log. */
    private static void announceProblems() {
        if (problems.size() > announced) {
            Log.warn(ProgramError.report(packName, problems.subList(announced, problems.size())));
            announced = problems.size();
            int n = problems.size();
            say(packName + ": " + Say.t(n == 1 ? "{} program failed, {} shows where" : "{} programs failed, {} shows where", n, "O"), ChatFormatting.YELLOW);
        }
    }

    /** The standard macros of this GL context (render thread). */
    public static Map<String, String> standardMacros() {
        Set<String> ext = new HashSet<>();
        int n = GL11C.glGetInteger(GL30C.GL_NUM_EXTENSIONS);
        for (int i = 0; i < n; i++) {
            ext.add(GL30C.glGetStringi(GL11C.GL_EXTENSIONS, i));
        }
        int major = GL11C.glGetInteger(GL30C.GL_MAJOR_VERSION), minor = GL11C.glGetInteger(GL30C.GL_MINOR_VERSION), gl = major * 100 + minor * 10;
        glVersion = major + "." + minor;
        // no geometry is cut finer here, and below OpenGL 4.3 there are no compute programs, images and storage buffers
        boolean compute = Pipeline.computeHere();
        ShaderPack.withoutCompute = !compute;
        Set<String> can = new HashSet<>(PackFlags.HAVE);
        can.removeAll(PackFlags.FINER);
        if (!compute) can.removeAll(PackFlags.COMPUTE);
        PackFlags.have = can;
        Map<String, String> m = ShaderPack.standardMacros(gl, maxGlsl(), GL11C.glGetString(GL11C.GL_VENDOR), GL11C.glGetString(GL11C.GL_RENDERER), ext);
        return m;
    }

    private static int maxGlsl;

    /** The newest GLSL the driver takes, as 330. Asked once, on a thread with a context. */
    public static int maxGlsl() {
        if (maxGlsl != 0) return maxGlsl;
        String v = GL11C.glGetString(GL20C.GL_SHADING_LANGUAGE_VERSION);
        try {
            String[] p = v.trim().split("[ .]");
            return maxGlsl = Integer.parseInt(p[0]) * 100 + Integer.parseInt(p[1].substring(0, Math.min(2, p[1].length())));
        } catch (RuntimeException e) {
            return 330;
        }
    }

    /** The pack is on and its shaders.properties sets this switch (vignette, underwaterOverlay, ...) to false. */
    public static boolean packFlagOff(String key) {
        Pipeline p = pipeline;
        if (p == null || !enabled()) {
            return false;
        }
        String v = p.pack.props.get(key);
        return v != null && v.trim().equals("false");
    }

    /** The pack says clouds=off (shaders.properties) and a pack frame is running. */
    public static boolean cloudsOff() {
        Pipeline p = pipeline;
        return frameActive && p != null && "off".equals(p.pack.props.get("clouds"));
    }

    /** The pack's shader for a terrain role ({@link rip.antimatter.shaders.render.Roles}) while a pipeline is up, else null. */
    // view bobbing moved from the projection into the model view while an OptiFine format pack is on (GameRenderer mixin)
    private static final org.joml.Matrix4f BOB = new org.joml.Matrix4f();
    private static final org.joml.Matrix4f BOBBED = new org.joml.Matrix4f();
    private static boolean bobMoved;
    private static boolean bobLogged;

    /**
     * GameRenderer is about to multiply the view bobbing and hurt tilt into the projection: while an OptiFine format
     * pack is on it is kept for the model view instead ({@link #bobbedView}), and true is returned (the projection stays
     * a clean perspective, as packs expect gbufferProjection).
     */
    public static boolean bobIntoModelView(org.joml.Matrix4fc bob) {
        bobMoved = active();
        if (bobMoved) {
            BOB.set(bob);
            if (!bobLogged) {
                bobLogged = true;
                Log.info("View bobbing goes into the model view while the pack is on (gbufferProjection stays a clean perspective)");
            }
        }
        return bobMoved;
    }

    /** The view matrix the world is drawn with: the camera rotation, after the bobbing when it was moved out of the projection. */
    public static org.joml.Matrix4f bobbedView(org.joml.Matrix4f view) {
        return bobMoved ? BOB.mul(view, BOBBED) : view;
    }

    public static ShaderInstance gbuffers(int role) {
        Pipeline p = pipeline;
        if (p == null || !enabled || !frameActive || !p.inWorld) {
            return null; // blocks in a menu (Create's Ponder scenes) are drawn as the game draws them
        }
        if (Draw.on) {
            // a block entity, entity or held item renderer drawing block models: its program, not the terrain's
            try {
                ShaderInstance other = p.selectLayer(role);
                if (other != null) {
                    return other;
                }
            } catch (Throwable t) {
                fail(t);
                return null;
            }
        }
        return p.instance(role);
    }

    /**
     * The pack's shader for a vanilla shader family ({@link rip.antimatter.shaders.render.Roles}{@code .F_*}) while a pack
     * frame draws the world, else null (vanilla's: the GUI, item icons and everything outside the world keep theirs).
     * {@code alpha}: the vanilla shader's alpha test reference (-1 none).
     */
    public static ShaderInstance family(int family, float alpha) {
        Pipeline p = pipeline;
        if (!frameActive || p == null || !p.inWorld || !Draw.on) {
            return null;
        }
        try {
            return p.select(family, alpha);
        } catch (Throwable t) {
            fail(t);
            return null;
        }
    }

    /** Distant Horizons pack programs were enabled when the pipeline was built (the DISTANT_HORIZONS macro). */
    private static boolean dhAtLoad, dhCandidate;
    /** For a pack without programs for far land: whether it matters if there is some, and whether there was when it was read. */
    private static boolean landCounts, landAtLoad;

    /** The pack's Distant Horizons programs while a pack frame draws the world (DH draws its LODs with them), else null. */
    public static rip.antimatter.shaders.render.DhTerrain dhTerrain() {
        Pipeline p = pipeline;
        return frameActive && p != null && p.inWorld ? p.dh : null;
    }

    /** An OptiFine format pack draws the world this frame. */
    public static boolean optifineFrame() {
        Pipeline p = pipeline;
        return frameActive && p != null && p.inWorld;
    }

    /** The frame values of the running OptiFine format pack, else null. */
    public static rip.antimatter.shaders.uniform.FrameState frameState() {
        Pipeline p = pipeline;
        return p != null ? p.state : null;
    }

    /** The loaded pack's pipeline, also between frames, or null. */
    public static Pipeline pipeline() {
        return pipeline;
    }

    /** The pipeline while a pack frame draws the world, else null. */
    public static Pipeline frame() {
        Pipeline p = pipeline;
        return frameActive && p != null && p.inWorld ? p : null;
    }

    // ------------------------------------------------------------------ frame hooks (guarded: any failure turns the pack off)

    public static void beginLevel(Camera camera, Matrix4f view, Matrix4f projection, float partialTick) {
        frameActive = false;
        Minecraft mc = Minecraft.getInstance();
        if (mc.player != null) {
            String crashed = CrashGuard.takeMessage();
            if (crashed != null) {
                lastMessage = crashed;
                mc.player.displayClientMessage(Component.literal(Say.t(crashed)).withStyle(ChatFormatting.YELLOW), false);
            }
        }
        rip.antimatter.shaders.compat.Flywheel.frame(mc.level);
        if (!enabled()) {
            rip.antimatter.shaders.compat.DistantHorizons.noPackFrame(partialTick);
            if (mc.level != null) {
                enteredOff(mc.level);
            }
            return;
        }
        if (mc.level == null) {
            return;
        }
        try {
            if (!load(mc.level.dimension().location().toString())) {
                packActive(false);
                rip.antimatter.shaders.compat.DistantHorizons.noPackFrame(partialTick);
                return;
            }
            if (vertexWorld.get() != mc.level) {
                vertexWorld = new java.lang.ref.WeakReference<>(mc.level);
            }
            pipeline.beginLevel(camera, view, projection, partialTick);
            frameActive = true;
        } catch (Throwable t) {
            fail(t);
        }
    }

    public static void afterClear() {
        if (frameActive) {
            try {
                pipeline.afterClear();
            } catch (Throwable t) {
                fail(t);
            }
        }
    }

    /** The sky is about to draw: the pack's prepare passes go first (Iris order). */
    public static void beforeSky() {
        if (frameActive) {
            try {
                pipeline.prepare();
            } catch (Throwable t) {
                fail(t);
            }
        }
    }

    public static void beforeLayer(RenderType type) {
        if (frameActive) {
            try {
                // render stage of the layer (standard macro numbers), read per use of the program
                pipeline.state.renderStage = type == RenderType.solid() ? 8 : type == RenderType.cutoutMipped() ? 9
                        : type == RenderType.cutout() ? 10 : type == RenderType.translucent() ? 17 : type == RenderType.tripwire() ? 18 : 0;
                if (type == RenderType.tripwire()) pipeline.afterTranslucentTerrain();
                pipeline.beforeLayer(type == RenderType.solid(), type == RenderType.translucent());
            } catch (Throwable t) {
                fail(t);
            }
        }
    }

    public static boolean terrainSampleDrawn() {
        return frameActive && pipeline != null && pipeline.terrainSampleDrawn();
    }

    public static void afterLayer() {
        rip.antimatter.shaders.render.Blending.restore();
        if (frameActive && pipeline != null) pipeline.endLayer();
    }

    /** True when the hand's depth clear is replaced (a pack frame is running). */
    public static boolean beforeHand() {
        if (!frameActive) {
            return false;
        }
        try {
            pipeline.beforeHand();
            return true;
        } catch (Throwable t) {
            fail(t);
            return false;
        }
    }

    /** A held block that is seen through was drawn after the world. */
    public static void handDrawn() {
        if (frameActive) pipeline.handDrawn();
    }

    public static void endWorld() {
        bobMoved = false; // a frame whose bobbing was not seen never gets an old one
        if (making != null) onTheSide();
        if (!frameActive) {
            return;
        }
        frameActive = false;
        if (problems.size() > announced) {
            announceProblems();
        }
        try {
            pipeline.endWorld();
            CrashGuard.frameDone();
            if (making == null) pipeline.laterStep(System.nanoTime() + PIECE);
        } catch (Throwable t) {
            fail(t);
        }
    }

    /** A bind of the main target for drawing during a pack frame goes to the pack's gbuffers framebuffer. */
    public static boolean redirectMain(RenderTarget target, boolean setViewport) {
        Pipeline p = pipeline;
        if (!frameActive || p == null || !p.inWorld || target != Minecraft.getInstance().getMainRenderTarget()) {
            return false;
        }
        if (Draw.phase == Draw.SHADOW) {
            return true; // the shadow entity pass: its programs bind the shadow framebuffer themselves
        }
        p.bindDefault();
        if (p.scaledWorld()) {
            p.worldViewport(); // a scaled world: the pack's framebuffer always comes with its own viewport
        } else if (setViewport) {
            GlStateManager._viewport(0, 0, target.viewWidth, target.viewHeight);
        }
        return true;
    }

    /**
     * After vanilla bound a render target other than the main one without a viewport (the entity outline target)
     * while a scaled world renders: that target gets its own full viewport, as it would have at scale 1.
     */
    public static void afterBindWrite(RenderTarget target, boolean setViewport) {
        Pipeline p = pipeline;
        if (setViewport || !frameActive || p == null || !p.inWorld || !p.scaledWorld()
                || Draw.phase == Draw.SHADOW || target == Minecraft.getInstance().getMainRenderTarget()) {
            return;
        }
        GlStateManager._viewport(0, 0, target.viewWidth, target.viewHeight);
    }

    /**
     * A copy of the main depth into another target (Fabulous targets or a mod's) while a scaled world renders: the
     * world's depth is the pack's scaled one, so that is what gets copied, stretched to the target. True when done.
     */
    public static boolean copyDepthFrom(RenderTarget into, RenderTarget from) {
        Pipeline p = pipeline;
        if (!frameActive || p == null || !p.inWorld || !p.scaledWorld() || into == from
                || from != Minecraft.getInstance().getMainRenderTarget()) {
            return false;
        }
        p.copyWorldDepth(into);
        return true;
    }

    /** Minecraft made the main target's textures again (a resize, possibly to the same size). */
    public static void mainTargetRecreated() {
        Pipeline p = pipeline;
        if (p != null) {
            p.mainTargetRecreated();
        }
        for (Kept k : KEPT) k.pipeline.mainTargetRecreated();
    }

    /** Binds the default gbuffers framebuffer of the running pack frame (after a pack draw, before a vanilla-shaded one). */
    public static void bindDefault() {
        Pipeline p = pipeline;
        if (frameActive && p != null && p.inWorld) {
            p.bindDefault();
        } else {
            Pipeline.packFboBound = false;
        }
    }

    private static void fail(Throwable t) {
        Log.error("Shader pack frame failed, shaders off", t);
        frameActive = false;
        Draw.reset();
        Draw.on = false;
        rip.antimatter.shaders.render.Hand.pass = rip.antimatter.shaders.render.Hand.NONE;
        Pipeline.packFboBound = false;
        enabled = false;
        if (making != null) {
            making.stop();
            making = null;
        }
        closePipeline();
        CrashGuard.clear();
        packActive(false);
        Minecraft mc = Minecraft.getInstance();
        GL11C.glDepthRange(0.0, 1.0);
        mc.getMainRenderTarget().bindWrite(true);
        say("Shaders off after an error: " + t, ChatFormatting.RED);
    }

    // ------------------------------------------------------------------ Antimatter bridge

    /** The pipeline that draws; for the one that is being made while its programs are asked for, or while there is no other. */
    private static Pipeline newest() {
        return making != null && (pipeline == null || making.working) ? making.pipeline : pipeline;
    }

    static final ShaderBridge.Host HOST = new ShaderBridge.Host() {
        @Override
        public boolean terrainSampleDrawn() {
            return Shaders.terrainSampleDrawn();
        }

        @Override
        public Optional<Resource> resource(ResourceLocation location) {
            Pipeline p = newest();
            return p == null || !location.getNamespace().equals(AmShaders.MOD_ID) ? Optional.empty() : p.resource(location);
        }

        @Override
        public boolean decodesPackedTerrain() {
            // the OptiFine format programs (PackInstance) read the fixed point base and the packed pack stream
            return true;
        }

        @Override
        public boolean ownsUniform(ShaderInstance from, String name) {
            return from instanceof PackInstance pi && pi.ownsUniform(name);
        }

        @Override
        public boolean cacheable(String programName) {
            if (!programName.startsWith(AmShaders.MOD_ID + ":")) {
                return false; // not one of the pack's gbuffers instances
            }
            Pipeline p = newest();
            return CrashGuard.binariesAllowed() && (p == null || !p.binaryRisk(programName));
        }

        @Override
        public void onUse(ShaderInstance from, int program) {
            if (from instanceof PackInstance pi && pipeline != null) {
                pipeline.applyVariant(pi, program);
            }
        }

        /** Antimatter's replay of static block entities: its draws ask for gbuffers_block. */
        public void blockEntityPass(boolean begin) {
            if (begin) {
                savedTag = Draw.tag;
                Draw.tag = Draw.on ? Draw.tag(Draw.BLOCK_ENTITY, -1) : Draw.tag;
            } else {
                Draw.tag = savedTag;
            }
        }

        public int blockEntityTag(net.minecraft.world.level.block.entity.BlockEntity be) {
            Pipeline p = frame();
            return p == null ? 0 : p.blockEntityTag(be);
        }

        @Override
        public boolean onlyOutputs(ShaderInstance shader) {
            return shader instanceof PackInstance pi && pi.onlyOutputs;
        }

        @Override
        public boolean crowds() {
            return true;
        }

        @Override
        public int entityTag(net.minecraft.world.entity.Entity e) {
            Pipeline p = frame();
            return p == null ? Draw.NO_TAG : p.entityTag(e);
        }

        /** Type null: only for what is written into one of the game's own buffers. */
        @Override
        public boolean beginTagged(int tag, int item, net.minecraft.client.renderer.RenderType type) {
            if (type == null) {
                Draw.enter(tag);
                Draw.enterItem(item);
                return true;
            }
            Draw.beginDraw(tag, item, type);
            boolean shadow = Draw.phase == Draw.SHADOW;
            if (shadow && !rip.antimatter.shaders.render.ShadowEntities.castsInShadow(type)) return false;
            Pipeline p = frame();
            return p == null || !rip.antimatter.shaders.render.ShadowEntities.blobShadow(type) || !p.dropsBlobShadows();
        }

        @Override
        public void endTagged() {
            if (Draw.drawing()) {
                Draw.endDraw();
            } else {
                Draw.exitItem();
                Draw.exit();
            }
        }

        public void beforeDraw(ShaderInstance shader, int tag) {
            Pipeline p = pipeline;
            if (shader instanceof PackInstance pi && p != null) {
                p.beforeDraw(pi, tag);
            }
        }
    };

    private static int savedTag = Draw.NO_TAG;
}
