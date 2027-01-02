package rip.antimatter.shaders;

import rip.antimatter.early.Say;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.device.DeviceInfo;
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
import rip.antimatter.shaders.pack.ShadowLimit;
import rip.antimatter.shaders.render.PackRenderer;
import rip.antimatter.shaders.uniform.FrameState;
import rip.antimatter.api.ShaderBridge;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.network.chat.Component;
import net.neoforged.fml.loading.FMLPaths;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.TreeSet;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.stream.Stream;

/**
 * The shader pack state on Minecraft 26.x: which pack, on or off (K), its options and problems, and the active
 * {@link PackRenderer}, made at the first frame of a world (and again when the dimension changes). Everything that runs in a
 * frame is guarded: an error turns the pack off with a message and the game draws itself. Render thread only.
 */
public final class Shaders {
    /** Makes the renderer. Null: this build has none, packs can be chosen and set up but not drawn. */
    public static PackRenderer.Factory renderer;

    private static boolean enabled;
    /** Off only for this session after a driver crash: saving the config keeps it on until K or a pack choice. */
    private static boolean onInConfig;
    private static String packName;
    private static PackRenderer active;
    /** The pack's files or options changed since {@link #active} was made: it draws on until its successor is ready. */
    private static boolean stale;
    /** The pack being made ready beside the game, or null. */
    private static Loading loading;
    /** The pack and dimension that failed to load (not retried every frame). */
    private static String failedKey;
    /** The Shadow quality a pack failed with, so a change retries it once. */
    private static ShadowLimit failedShadow;
    private static String lastMessage = "";
    /** The first-start check of the reload key ran (AmShaders): its result stays the player's to change. */
    private static boolean reloadKeyChecked;
    private static boolean frameActive;
    /** Programs that failed in the last build. */
    private static List<ProgramError> problems = new ArrayList<>();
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
        Path p = FMLPaths.GAMEDIR.get().resolve("shaderpacks");
        try {
            Files.createDirectories(p);
        } catch (IOException ignored) {
            // listed as empty
        }
        return p;
    }

    private static Path configFile() {
        return FMLPaths.CONFIGDIR.get().resolve("antimatter_shaders.properties");
    }

    /** The part of the width and height a pack draws. */
    private static float size(ShaderPack p) {
        float asked = ShaderTrials.renderScale();
        return FastRendering.size(p, asked, Minecraft.getInstance().gameRenderer.mainRenderTarget().height);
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
        if (packName.isEmpty()) packName = null;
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
        try {
            Files.createDirectories(configFile().getParent());
            var out = new java.io.StringWriter();
            p.store(out, "Antimatter Shaders");
            SafeFile.write(configFile(), out.toString());
        } catch (IOException e) {
            Log.warn("config not saved: " + e);
        }
    }

    /** The packs that come with the add-on, then those in shaderpacks/: zips and folders that hold a shaders folder. */
    public static List<String> listPacks() {
        List<String> out = new ArrayList<>();
        try (Stream<Path> s = Files.list(packsDir())) {
            s.sorted().forEach(p -> {
                String n = p.getFileName().toString();
                if (Files.isDirectory(p) ? Files.isDirectory(p.resolve("shaders")) : n.toLowerCase(Locale.ROOT).endsWith(".zip")) {
                    out.add(n);
                }
            });
        } catch (IOException e) {
            // none
        }
        return BuiltIn.with(out);
    }

    static boolean reloadKeyChecked() {
        return reloadKeyChecked;
    }

    static void setReloadKeyChecked() {
        reloadKeyChecked = true;
        saveConfig();
    }

    // ------------------------------------------------------------------ on, off, which pack

    /** Why packs cannot be drawn in this game, or null. */
    public static Component unavailable() {
        if (rip.antimatter.shaders.plain.Others.drawer() != null) return Component.translatable("antimatter_shaders.unavailable.mod", net.neoforged.fml.ModList.get().getMods().stream()
                .filter(m -> m.getModId().equals(rip.antimatter.shaders.plain.Others.drawer())).map(m -> m.getDisplayName()).findFirst().orElse(rip.antimatter.shaders.plain.Others.drawer()));
        if (renderer == null) return Component.translatable("antimatter_shaders.unavailable.build");
        return Machine.vulkan() ? null : Component.translatable("antimatter_shaders.unavailable.opengl");
    }

    /** The game's graphics device, asked once it exists. */
    private static final class Machine {
        private static final DeviceInfo INFO = RenderSystem.getDevice().getDeviceInfo();

        static boolean vulkan() {
            return INFO.backendName().equalsIgnoreCase("Vulkan");
        }
    }

    public static boolean enabled() {
        return enabled && packName != null;
    }

    public static String packName() {
        return packName;
    }

    /** Shaders on and the renderer of the chosen pack made (the last level frame ran through it, unless it failed); false while a newer one is on its way. */
    public static boolean active() {
        return enabled && active != null && !stale && loading == null;
    }

    public static String lastMessage() {
        return lastMessage;
    }

    /**
     * Without a pack Antimatter draws on a thread of its own, and the picture that runs right now reads what is about to change here: it is finished first. From then on
     * the pack is known to be on, and the game's thread draws itself.
     */
    private static void still() {
        rip.antimatter.lane.Lane.join();
    }

    /** K: shaders on or off. The pack's compiled programs stay while off (its screen sized buffers go), so turning it back on compiles nothing. */
    public static void toggle() {
        still();
        if (packName == null) {
            List<String> packs = listPacks();
            if (packs.isEmpty()) {
                say("No shader packs in shaderpacks/", ChatFormatting.YELLOW);
                return;
            }
            packName = packs.get(0);
        }
        Component no = unavailable();
        if (!enabled && no != null) {
            say(no.getString(), ChatFormatting.YELLOW);
            return;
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
     * same pack only switches on or off; another pack loads from its files.
     */
    public static void select(String name, boolean on) {
        still();
        String was = packName;
        if (name != null) {
            packName = name;
        }
        enabled = on && name != null;
        onInConfig = false;
        saveConfig();
        if (Objects.equals(was, packName)) {
            switched();
        } else {
            reload();
        }
    }

    /** The pack that draws is closed because another one is ready: the game goes on. */
    public static boolean takingOver;

    /** The last change came from Best Graphics: nobody is told. */
    private static boolean quiet;

    /** Something of the pack is being made. */
    public static boolean changing() {
        return loading != null || stale;
    }

    /** Fast Rendering went on or off: the pack is read in another way. */
    static void remade() {
        boolean chosen = Levels.choosing;
        Levels.choosing = Levels.byItself();
        reload();
        Levels.choosing = chosen;
    }

    /** Makes the renderer again from the files (R, another pack, options). */
    public static void reload() {
        still();
        dropLoading();
        endRehearsal();
        rehearsed = null;
        quiet = Levels.choosing && active != null;
        if (enabled() && !quiet) Notice.switched(true);
        if (enabled()) stale = active != null; // it draws on until the new one is ready
        else closeActive();
        switched();
    }

    // ------------------------------------------------------------------ in the menus

    /** The chosen pack while there is no world, and for which pack that was done since the start of the game. */
    private static Rehearsal rehearsal;
    private static String rehearsed;
    private static final String OVERWORLD = "minecraft:overworld";
    private static final boolean REHEARSE = !"false".equals(System.getProperty("antimatter_shaders.rehearse"));

    /**
     * In the menus, once for a new pack, new options, a new version or driver: the chosen pack's programs are made and kept on the disk, also while shaders are off.
     * Whoever switches them on finds them there. A few threads that give way to everything else; it ends when a world is entered, and what is there by then is found.
     */
    private static final class Rehearsal implements Runnable {
        final String pack = packName, options = readOptions(pack);
        final ShadowLimit shadow = ShaderTrials.shadowQuality();
        final boolean distant = DistantHorizons.active();
        final rip.antimatter.shaders.render.Ahead ahead = new rip.antimatter.shaders.render.Ahead();
        final Thread thread = new Thread(this, "Antimatter Shaders loader");

        @Override
        public void run() {
            long t0 = System.nanoTime();
            try (PackSource src = open(pack)) {
                ShaderPack p = ShaderPack.load(src, macros(src, distant), options);
                if (!PackFlags.missing(p).isEmpty()) return;
                p.shadowLimit = shadow;
                if (FastRendering.reading(pack)) p = rip.antimatter.shaders.pack.SmallPicture.of(p, src, macros(src, distant), options, OVERWORLD);
                ahead.check();
                Log.info("Making the programs of " + pack + " ready");
                renderer.ahead(p, OVERWORLD, ahead);
                MadeAhead.remember(note);
                Log.info(String.format(Locale.ROOT, "The programs of %s are ready after %d ms", pack, (System.nanoTime() - t0) / 1_000_000));
            } catch (java.util.concurrent.CancellationException e) {
                Log.info("The programs of " + pack + " are made later");
            } catch (Throwable t) {
                if (ahead.stopped()) Log.info("The programs of " + pack + " are made later");
                else Log.info("The programs of " + pack + " are not made ahead: " + t); // told when it is really switched on
            }
        }

        /** What it would leave on the disk. Null: that cannot be told. */
        final String note = note();

        private String note() {
            DeviceInfo card = Machine.INFO;
            return MadeAhead.note(packsDir(), pack, options, shadow.line(), distant + " " + DistantHorizons.own() + " " + FastRendering.reading(pack), String.valueOf(new java.util.TreeMap<>(macros())),
                    card.name() + " " + card.driverInfo());
        }
    }

    private static void rehearse(Minecraft mc) {
        if (rehearsal != null) {
            if (rehearsal.pack.equals(packName) && rehearsal.thread.isAlive()) return;
            rehearsed = rehearsal.thread.isAlive() ? null : rehearsal.pack;
            endRehearsal();
        }
        if (!REHEARSE || renderer == null || packName == null || packName.equals(rehearsed) || loading != null || active != null || !mc.isGameLoadFinished() || mc.gui.overlay() != null
                || unavailable() != null || CrashGuard.plain() || weak() || !BuiltIn.exists(packsDir(), packName)) return;
        rehearsed = packName;
        Rehearsal r = new Rehearsal();
        if (r.note == null || MadeAhead.known(r.note)) return;
        CrashGuard.buildStart(packName);
        renderer.before();
        rehearsal = r;
        LOADERS.removeIf(x -> !x.isAlive());
        LOADERS.add(rehearsal.thread);
        rehearsal.thread.setDaemon(true);
        rehearsal.thread.setPriority(Thread.MIN_PRIORITY);
        rehearsal.thread.start();
    }

    /** Render thread: a world is entered, the pack or its options changed, or the game ends. */
    private static void endRehearsal() {
        Rehearsal r = rehearsal;
        if (r == null) return;
        rehearsal = null;
        r.ahead.stop();
        CrashGuard.clear();
    }

    /** Drawn by the processor, or a computer with little to spare. */
    private static boolean weak() {
        return "SOFTWARE".equals(String.valueOf(rip.antimatter.machine.Machine.gpuKind)) || Runtime.getRuntime().availableProcessors() < 6 || Runtime.getRuntime().maxMemory() < 1_500_000_000L;
    }

    private static boolean resting;

    /** Every tick. Without a world (the title screen) the pack's images go, hundreds of megabytes; its programs stay for the next world. */
    static void world(boolean there) {
        if (there) {
            if (rehearsal != null) rehearsed = null; // the rest of it the next time in the menus
            endRehearsal();
        } else {
            rehearse(Minecraft.getInstance());
        }
        if (there && active == null && loading == null && enabled() && unavailable() == null && failedKey == null) {
            Minecraft mc = Minecraft.getInstance();
            startLoading(mc.level.dimension().identifier().toString(), ShaderTrials.shadowQuality()); // behind the game's loading screen already
        }
        if (there || active == null) resting = false;
        else if (!resting) {
            resting = true;
            active.release();
        }
    }

    /** On or off took effect: Antimatter is told, a kept renderer frees its buffers while off, a pack that failed is tried again when turned on. */
    private static void switched() {
        ShaderBridge.setPackActive(enabled() && unavailable() == null);
        if (enabled) {
            failedKey = null;
        } else {
            CrashGuard.clear(); // a pack still in its first frames did not crash
            if (active != null) active.release();
        }
    }

    /** The options of {@code pack} were written: when it is the selected pack its programs are made again (now if it is on, at the next enable if it is off). */
    public static void applyOptions(String pack) {
        if (pack.equals(packName) && (enabled() || active != null)) {
            reload();
        } else if (pack.equals(packName)) {
            endRehearsal();
            rehearsed = null;
        }
    }

    private static void say(String msg, ChatFormatting color) {
        lastMessage = msg;
        Log.info(msg);
        Minecraft mc = Minecraft.getInstance();
        if (mc.player != null) mc.player.sendOverlayMessage(Component.literal(Say.t(msg)).withStyle(color));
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

    /** A pack's option pages for the option screens, labels in {@code locale}: its files and option file read, the source closed again. */
    public static OptionMenu loadMenu(String pack, String locale) throws IOException {
        try (PackSource src = open(pack)) {
            return OptionMenu.load(ShaderPack.load(src, macros(src, DistantHorizons.active()), readOptions(pack)), locale);
        }
    }

    private static PackSource open(String pack) throws IOException {
        PackSource src = BuiltIn.open(packsDir(), pack);
        if (src == null) throw new IOException("not a shader pack: " + pack);
        return src;
    }

    private static final Progress FIRST = new Progress(null);

    /** Shaders are on and there is a world, but the next picture of it has yet to ask for the pack. */
    private static boolean awaited() {
        Minecraft mc = Minecraft.getInstance();
        return enabled() && mc.level != null && unavailable() == null && (active == null || stale) && !(packName + "@" + mc.level.dimension().identifier()).equals(failedKey);
    }

    /** How far the pack is that is being made ready, or null. */
    public static Progress progress() {
        if (quiet && stale && active != null) return null; // Best Graphics has changed it, the picture goes on
        Loading l = loading;
        if (l == null) return awaited() ? FIRST : null;
        if (l.made.isDone() && l.progress.step() != Progress.Step.WORLD) l.progress.start(Progress.Step.WORLD, 0, .97f, .97f);
        return l.progress;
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
        if (enabled() && Minecraft.getInstance().level != null) {
            watchBuild = builds;
            watchUntil = System.nanoTime() + 20_000_000_000L;
        }
    }

    /** True once when a watched build finished with problems. */
    public static boolean takeProblemsToShow() {
        if (watchBuild < 0) return false;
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

    // ------------------------------------------------------------------ the renderer

    private static void closeActive() {
        PackRenderer r = active;
        active = null;
        stale = false;
        if (r != null) close(r);
    }

    private static void close(PackRenderer r) {
        try {
            r.close();
            r.pack().src.close();
        } catch (Throwable t) {
            Log.error("closing the pack", t);
        }
    }

    /** How long a finished pack waits for the land in view at most (ns). */
    private static final long LAND_WAIT = 5_000_000_000L;
    /** Every load that may still run, wanted or not. */
    private static final List<Thread> LOADERS = new ArrayList<>();

    /** One pack being made ready for one dimension: read, translated, its pipelines made. The game goes on meanwhile. */
    private static final class Loading {
        final String pack = packName, dimension, options = readOptions(packName);
        final ShadowLimit shadow;
        /** There is land of Distant Horizons to draw. */
        final boolean distant = DistantHorizons.active();
        /** The pack has programs for it. */
        volatile boolean reaches;
        final List<ProgramError> problems = Collections.synchronizedList(new ArrayList<>());
        final long started = System.nanoTime();
        long waits;
        final Progress progress = new Progress(null);
        final CompletableFuture<PackRenderer> made = new CompletableFuture<>();
        final Thread thread = new Thread(this::run, "Antimatter Shaders loader");

        Loading(String dimension, ShadowLimit shadow) {
            this.dimension = dimension;
            this.shadow = shadow;
            thread.setDaemon(true);
        }

        String key() {
            return pack + "@" + dimension;
        }

        private void run() {
            Progress.MINE.set(progress);
            PackSource src = null;
            try {
                src = open(pack);
                reaches = reaches(src) || DistantHorizons.own(); // with our own land every pack is made for it
                ShaderPack p = ShaderPack.load(src, macros(src, distant), options);
                List<String> missing = PackFlags.missing(p);
                if (!missing.isEmpty()) throw new IOException("the pack needs " + String.join(", ", missing) + ", which Antimatter Shaders does not have yet");
                p.shadowLimit = shadow;
                if (FastRendering.reading(pack)) p = rip.antimatter.shaders.pack.SmallPicture.of(p, src, macros(src, distant), options, dimension);
                Log.info(shadow.line());
                made.complete(renderer.create(p, dimension, problems));
            } catch (Throwable t) {
                if (src != null) {
                    try {
                        src.close();
                    } catch (IOException ignored) {
                        // closing a broken zip
                    }
                }
                made.completeExceptionally(t);
            }
        }
    }

    private static void startLoading(String dimension, ShadowLimit shadow) {
        endRehearsal();
        CrashGuard.buildStart(packName);
        renderer.before();
        loading = new Loading(dimension, shadow);
        LOADERS.removeIf(x -> !x.isAlive());
        LOADERS.add(loading.thread);
        loading.thread.start();
        Log.info("Loading " + packName);
    }

    /** The pack that draws could draw the land of Distant Horizons, and there was some when it was loaded. */
    private static boolean reaches, distant;
    private static int looks;

    private static boolean reaches(PackSource src) {
        return src.list().stream().anyMatch(f -> f.endsWith("/dh_terrain.fsh"));
    }

    /** What is being made is not wanted any more: it goes away as soon as it is done. */
    private static void dropLoading() {
        Loading l = loading;
        loading = null;
        if (l != null) l.made.thenAccept(r -> Minecraft.getInstance().execute(() -> close(r)));
    }

    /** The graphics device goes away: nothing may still be made with it. */
    /** The game quits: the pack goes before the graphics card does (mixin/vk/DeviceCloseMixin). */
    public static void quit() {
        endRehearsal();
        stopLoading();
        closeActive();
    }

    public static void stopLoading() {
        still();
        loading = null;
        long until = System.nanoTime() + 20_000_000_000L;
        for (Thread x : LOADERS) {
            try {
                x.join(Math.max(1, (until - System.nanoTime()) / 1_000_000));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
        LOADERS.clear();
    }

    /** Sees to the pack for this dimension: true when there is a renderer to draw with (for a moment still the one before, if it is the same place). */
    private static boolean load(String dimension) {
        ShadowLimit shadow = ShaderTrials.shadowQuality();
        if (active != null) {
            if (!active.dimension().equals(dimension)) {
                closeActive();
            } else if (!shadow.sameAs(active.pack().shadowLimit)) {
                if (!stale) {
                    Log.info("Shadow quality changed: " + packName + " loads again"); // the pack's consts change
                    quiet = Levels.byItself();
                }
                stale = true;
            } else if (reaches && !stale && (++looks & 31) == 0 && distant != DistantHorizons.active()) {
                Log.info("Distant Horizons went " + (distant ? "off" : "on") + ": " + packName + " loads again"); // packs ask #ifdef DISTANT_HORIZONS
                stale = true;
            }
            if (active != null && !stale) return true;
        }
        String key = packName + "@" + dimension;
        if (key.equals(failedKey) && (failedShadow == null || shadow.sameAs(failedShadow))) {
            closeActive();
            return false;
        }
        if (loading != null && (!loading.key().equals(key) || !shadow.sameAs(loading.shadow))) dropLoading();
        if (loading == null) startLoading(dimension, shadow);
        if (!loading.made.isDone()) return active != null;
        if (!loading.made.isCompletedExceptionally() && !renderer.worldReady()) { // for a moment: the land in view is built with what the pack asks for
            long now = System.nanoTime();
            if (loading.waits == 0) loading.waits = now;
            if (now - loading.waits < LAND_WAIT) return active != null;
        }
        Loading l = loading;
        loading = null;
        problems = l.problems;
        announced = 0;
        takingOver = active != null && !l.made.isCompletedExceptionally();
        closeActive();
        takingOver = false;
        try {
            PackRenderer r = l.made.join();
            try {
                r.ready();
            } catch (Throwable t) {
                close(r);
                throw t;
            }
            active = r;
            reaches = l.reaches;
            distant = l.distant;
            long ms = (System.nanoTime() - l.started) / 1_000_000;
            lastMessage = "Loaded " + packName + " in " + ms + " ms";
            Log.info(lastMessage + " for " + dimension + (problems.isEmpty() ? "" : ", " + problems.size() + " problems"));
            for (String w : r.pack().warnings) Log.warn(packName + ": " + w);
            failedKey = null;
            announceProblems();
        } catch (Throwable thrown) {
            Throwable t = thrown instanceof CompletionException && thrown.getCause() != null ? thrown.getCause() : thrown;
            Log.error("Shader pack " + packName + " failed", t);
            failedKey = key;
            failedShadow = shadow;
            String why = t.getMessage() == null ? t.toString() : t.getMessage();
            if (problems.isEmpty()) problems.add(ProgramError.pack(packName, why));
            announced = problems.size();
            say(Say.t("{} failed: {}", packName, why), ChatFormatting.RED);
        }
        builds++;
        CrashGuard.built(active != null);
        return active != null;
    }

    /** Tells new problems (programs may also fail at first use) in the action bar and the log. */
    private static void announceProblems() {
        if (problems.size() > announced) {
            Log.warn(ProgramError.report(packName, problems.subList(announced, problems.size())));
            announced = problems.size();
            int n = problems.size();
            say(packName + ": " + Say.t(n == 1 ? "{} program failed, {} shows where" : "{} programs failed, {} shows where", n, AmShaders.SCREEN.getTranslatedKeyMessage().getString()), ChatFormatting.YELLOW);
        }
    }

    /** The standard macros for packs: the renderer's, if there is one. */
    public static Map<String, String> macros() {
        return renderer == null ? deviceMacros() : renderer.macros();
    }

    private static Map<String, String> macros(PackSource src, boolean distant) {
        Map<String, String> m = macros();
        if (distant && reaches(src)) m.put("DISTANT_HORIZONS", "");
        return m;
    }

    /**
     * The standard macros for this graphics device. Packs are written for OpenGL 4.6 at most and get what it has; the
     * names of extensions that OpenGL 4.6 contains are given because older packs ask for them.
     */
    public static Map<String, String> deviceMacros() {
        String vendor = "", name = "";
        TreeSet<String> can = new TreeSet<>();
        try {
            vendor = Machine.INFO.vendorName();
            name = Machine.INFO.name();
            can.addAll(rip.antimatter.shaders.vk.Subgroups.extensions());
        } catch (IllegalStateException noDevice) {
            // before the device exists
        }
        can.addAll(List.of("GL_ARB_shading_language_420pack", "GL_ARB_shading_language_packing", "GL_ARB_explicit_attrib_location",
                "GL_ARB_shader_image_load_store", "GL_ARB_shader_image_size", "GL_ARB_shader_storage_buffer_object", "GL_ARB_compute_shader", "GL_ARB_gpu_shader5", "GL_ARB_texture_gather",
                "GL_ARB_texture_query_levels", "GL_ARB_texture_query_lod", "GL_ARB_texture_cube_map_array", "GL_ARB_derivative_control", "GL_ARB_conservative_depth", "GL_ARB_shader_bit_encoding",
                "GL_ARB_shader_texture_lod", "GL_ARB_shader_texture_image_samples", "GL_ARB_tessellation_shader", "GL_ARB_draw_buffers_blend", "GL_EXT_gpu_shader4", "GL_EXT_shader_texture_lod"));
        return ShaderPack.standardMacros(460, 460, vendor, name, can);
    }

    // ------------------------------------------------------------------ what the pack changes in the game

    /** The pack is on and its shaders.properties sets this switch (vignette, underwaterOverlay, ...) to false. */
    public static boolean packFlagOff(String key) {
        PackRenderer r = active;
        if (r == null || !enabled()) return false;
        String v = r.pack().props.get(key);
        return v != null && v.trim().equals("false");
    }

    /** Degrees the pack turns the path of the sun by; 0 without a pack. */
    public static float sunPath() {
        PackRenderer r = active;
        return r == null || !enabled() ? 0 : r.state().sunPathRotation;
    }

    /** weather = GEOMETRY SPLASHES of shaders.properties: part 0 rain and snow, part 1 the splashes of rain. */
    public static boolean weatherOff(int part) {
        PackRenderer r = active;
        String v = r == null || !enabled() ? null : r.pack().props.get("weather");
        if (v == null) return false;
        String[] t = v.trim().split("\\s+");
        return part < t.length && t[part].equals("false");
    }

    /** clouds of shaders.properties (fast, fancy, off) while a pack is on, else null: the player's own setting. */
    public static String clouds() {
        PackRenderer r = active;
        String v = r == null || !enabled() ? null : r.pack().props.get("clouds");
        return v == null ? null : v.trim();
    }

    // ------------------------------------------------------------------ a frame

    private static final Matrix4f PROJECTION = new Matrix4f();
    private static boolean bobLogged;

    /**
     * The game is about to put view bobbing and the hurt tilt into the projection. With a pack on they go into the model
     * view instead, and true is returned: packs take gbufferProjection for a clean perspective (many rebuild positions
     * from depth with its diagonal alone). What is drawn stays the same, only the matrix that carries it changes.
     */
    public static boolean bobIntoModelView(CameraRenderState camera, Matrix4fc bob) {
        if (!enabled() || unavailable() != null) return false;
        camera.viewRotationMatrix.mulLocal(bob);
        if (!bobLogged) {
            bobLogged = true;
            Log.info("View bobbing goes into the model view while a pack is on");
        }
        return true;
    }

    /** The projection the world is drawn with this frame. */
    public static void projection(Matrix4fc game) {
        PROJECTION.set(game);
    }

    /** The world is about to be drawn: loads the pack if needed and brings its values up to date. {@link #frame} is set from here to {@link #endLevel}. */
    public static void beginLevel(CameraRenderState camera) {
        frameActive = false;
        Minecraft mc = Minecraft.getInstance();
        if (mc.player != null) {
            String crashed = CrashGuard.takeMessage();
            if (crashed != null) {
                lastMessage = crashed;
                mc.player.sendSystemMessage(Component.literal(Say.t(crashed)).withStyle(ChatFormatting.YELLOW));
            }
        }
        if (!enabled() || mc.level == null || unavailable() != null || camera.isPanoramicMode) return;
        try {
            if (!load(mc.level.dimension().identifier().toString())) return;
            FrameState s = active.state();
            s.scale = size(active.pack());
            s.lobe = ShaderTrials.lobe();
            s.update(mc.gameRenderer.mainCamera(), camera.viewRotationMatrix, PROJECTION, RenderSystem.getDevice().getDeviceInfo().isZZeroToOne(), camera.fogData,
                    mc.gameRenderer.gameRenderState().levelRenderState.worldPartialTicks);
            frameActive = true;
            active.beginLevel();
        } catch (Throwable t) {
            fail(t);
        }
    }

    /** The renderer while a pack draws the world, else null: the game draws. */
    public static PackRenderer frame() {
        return frameActive ? active : null;
    }

    /** The pack that is ready, also between frames, or null. */
    public static PackRenderer current() {
        return active;
    }

    /** The world and the hand are drawn: the pack's last passes. */
    public static void endLevel() {
        if (!frameActive) return;
        if (problems.size() > announced) announceProblems();
        try {
            active.endLevel();
            CrashGuard.frameDone();
        } catch (Throwable t) {
            fail(t);
        }
        frameActive = false;
    }

    /** Something of the pack broke in a frame: shaders go off, the game draws itself from the next frame on. */
    public static void fail(Throwable t) {
        Log.error("Shader pack frame failed, shaders off", t);
        frameActive = false;
        enabled = false;
        try {
            closeActive();
        } catch (Throwable again) {
            Log.error("and closing it", again);
        }
        CrashGuard.clear();
        ShaderBridge.setPackActive(false);
        say("Shaders off after an error: " + t, ChatFormatting.RED);
    }
}
