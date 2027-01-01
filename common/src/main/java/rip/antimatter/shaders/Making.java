package rip.antimatter.shaders;

import com.mojang.blaze3d.platform.GlStateManager;
import rip.antimatter.shaders.compat.DistantHorizons;
import rip.antimatter.shaders.glsl.Translations;
import rip.antimatter.shaders.pack.BuiltIn;
import rip.antimatter.shaders.pack.FastRendering;
import rip.antimatter.shaders.pack.PackFlags;
import rip.antimatter.shaders.pack.PackSource;
import rip.antimatter.shaders.pack.ProgramError;
import rip.antimatter.shaders.pack.ShaderPack;
import rip.antimatter.shaders.pack.ShadowLimit;
import rip.antimatter.shaders.pack.SmallPicture;
import rip.antimatter.shaders.render.DhTerrain;
import rip.antimatter.shaders.render.Pipeline;
import net.minecraft.client.Minecraft;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL20C;
import org.lwjgl.opengl.GL30C;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;

/**
 * A pack on its way for one dimension, while the game goes on with the picture it had. Texts are read, changed and translated on a thread of their own,
 * the driver compiles all programs side by side, and the render thread only does small steps between the frames ({@link #step}). Before this the game stood
 * still for all of it, many seconds with a new version of the add-on.
 *
 * <p>There are up to three ways to draw a pack: with its programs for far land, as a smaller picture, and as it is. When one does not work the next is tried.
 */
final class Making {
    private enum Stage { TEXTS, HAND, WORLD, START, LINKING, FINISH, WARM, OVER }

    private static final int WITH_FAR_LAND = 0, SMALLER = 1, WHOLE = 2;

    final String name, dimension;
    /** Failed programs, in the order they failed. */
    final List<ProgramError> problems = new ArrayList<>();
    final Progress progress;
    final ShadowLimit shadowLimit;
    /** For a pack without programs for far land: whether it matters if there is some, and whether there was. See {@link Shaders}. */
    boolean landCounts;
    final boolean landAtLoad, dhAtLoad;
    boolean dhCandidate;
    /** What it has become, or why it has not. */
    Pipeline pipeline;
    Throwable failure;

    private final Path file;
    private final String options;
    private final Map<String, String> macros, farMacros = new HashMap<>();
    private final int maxGlsl;
    private final boolean fast, compute, dhPresent, own;
    private final long begun = System.nanoTime();
    private final int read = Translations.READ.get();
    private volatile boolean stopped;
    /** Right now in one of its steps: what is asked for by name then is its own. */
    boolean working;
    private PackSource src;
    private int way = WITH_FAR_LAND, using;
    private boolean smaller;
    private Stage stage = Stage.TEXTS;
    private FutureTask<Pipeline> texts;
    private FutureTask<Void> world;
    private long worked, limit;

    /** Nobody sees a picture that could stand still: all programs at once. */
    boolean hurry;
    /** There is no world yet: it goes as far as the driver's work and leaves the finished programs on the disk, so that nobody waits for them later. */
    private final boolean rehearsal;
    /** Everything that decides which programs come out, for {@link #known}. */
    final String note;

    /** Everything that has to be asked on the render thread is asked here. {@code there}: whether what would come out is there already, then it is over at once. */
    Making(String name, String dimension, boolean rehearsal, java.util.function.Predicate<String> there) {
        this.rehearsal = rehearsal;
        DistantHorizons.rehearsal = rehearsal;
        this.name = name;
        this.dimension = dimension;
        file = Shaders.packsDir().resolve(name);
        options = Shaders.readOptions(name);
        macros = Shaders.standardMacros();
        maxGlsl = Shaders.maxGlsl();
        shadowLimit = ShaderTrials.shadowQuality();
        compute = Pipeline.computeHere();
        fast = FastRendering.reading(name) && Pipeline.joinsPossible();
        dhPresent = !DhTerrain.OFF && DistantHorizons.present();
        dhAtLoad = dhPresent && DistantHorizons.packPrograms();
        own = DistantHorizons.own();
        landAtLoad = DistantHorizons.active();
        farMacros.putAll(macros);
        DistantHorizons.macros(farMacros);
        progress = new Progress(null, () -> stopped);
        Pipeline.ask();
        note = note();
        if (rehearsal ? !known() : note == null || !there.test(note)) {
            texts = beside(this::next);
        } else {
            stage = Stage.OVER;
        }
    }

    // ---- which programs lie on the disk already

    private static Path notes() {
        return net.neoforged.fml.loading.FMLPaths.GAMEDIR.get().resolve(".antimatter").resolve("programs").resolve("made.txt");
    }

    private String note() {
        try {
            var d = java.security.MessageDigest.getInstance("SHA-256");
            Map<String, String> sorted = new java.util.TreeMap<>(macros);
            String size = BuiltIn.ours(Shaders.packsDir(), name) ? "built in " + BuiltIn.mark(name) : Files.isRegularFile(file) ? Files.size(file) + " " + Files.getLastModifiedTime(file).toMillis() : "folder " + System.nanoTime(); // one that is being worked on is always new
            for (String s : new String[]{name, size, dimension, options, shadowLimit.line(), sorted.toString(), fast + " " + dhAtLoad + " " + landAtLoad + " " + own + " " + maxGlsl, versions(),
                    rip.antimatter.api.ShaderBridge.programKey("made")}) {
                d.update(String.valueOf(s).getBytes(java.nio.charset.StandardCharsets.UTF_8));
                d.update((byte) 0);
            }
            return java.util.HexFormat.of().formatHex(d.digest(), 0, 16);
        } catch (IOException | java.security.NoSuchAlgorithmException e) {
            return null;
        }
    }

    /** The add-on and the core: both have a say in the texts. */
    private static String versions() {
        StringBuilder b = new StringBuilder();
        for (Class<?> c : new Class<?>[]{Making.class, rip.antimatter.api.ShaderBridge.class}) {
            try {
                var place = c.getProtectionDomain().getCodeSource();
                b.append(place == null ? null : place.getLocation()).append(' ');
            } catch (RuntimeException e) {
                b.append(e.getClass()).append(' ');
            }
        }
        var mods = net.neoforged.fml.ModList.get();
        for (String id : new String[]{AmShaders.MOD_ID, "antimatter"}) {
            b.append(mods == null ? null : mods.getModContainerById(id).map(m -> m.getModInfo().getVersion().toString()).orElse(null)).append(' ');
        }
        return b.toString();
    }

    private boolean known() {
        try {
            return note != null && Files.isRegularFile(notes()) && Files.readAllLines(notes()).contains(note);
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    /** All its programs are finished and on their way to the disk. */
    private void remember() {
        if (note == null || known()) return;
        try {
            List<String> all = Files.isRegularFile(notes()) ? new ArrayList<>(Files.readAllLines(notes())) : new ArrayList<>();
            all.add(note);
            Files.createDirectories(notes().getParent());
            Files.write(notes(), all.subList(Math.max(0, all.size() - 200), all.size()));
        } catch (IOException | RuntimeException e) {
            // a full or read-only disk: made once more next time
        }
    }

    boolean over() {
        return stage == Stage.OVER;
    }

    private <T> FutureTask<T> beside(Callable<T> work) {
        FutureTask<T> t = new FutureTask<>(() -> {
            Progress.MINE.set(progress);
            return work.call();
        });
        Thread thread = new Thread(t, "Antimatter Shaders pack");
        thread.setDaemon(true);
        thread.setPriority(rehearsal ? Thread.MIN_PRIORITY : Thread.NORM_PRIORITY - 1);
        thread.start();
        return t;
    }

    // ---- beside the frames, only text

    /** The first half of the pipeline for the next way there is, null: there is none. */
    private Pipeline next() throws IOException {
        if (src == null) {
            src = BuiltIn.open(Shaders.packsDir(), name);
            if (src == null) throw new IOException("not a shader pack: " + name);
            if (!compute) {
                ShaderPack pack = ShaderPack.load(src, macros, options);
                if (PackFlags.needsCompute(pack, pack.folderFor(dimension))) throw Shaders.needsCompute();
            }
            dhCandidate = dhPresent && src.list().stream().anyMatch(n -> n.endsWith("/dh_terrain.vsh"));
        }
        using = way++;
        if (using == WITH_FAR_LAND) {
            if (dhCandidate && dhAtLoad) {
                // Never let an unsupported pack see DH macros. A partial pair
                // would leave later passes reading depth that was never drawn.
                try {
                    ShaderPack pack = ShaderPack.load(src, farMacros, options);
                    pack.shadowLimit = shadowLimit;
                    if (fast && own) pack = SmallPicture.of(pack, src, farMacros, options, dimension);
                    if (DhTerrain.supported(pack, dimension)) return Pipeline.texts(pack, dimension, maxGlsl, problems);
                } catch (IOException | RuntimeException | LinkageError e) {
                    if (e instanceof Progress.Stopped) throw e;
                    notThatWay(e);
                }
            }
            using = way++;
        }
        if (using > WHOLE || using == WHOLE && !smaller) return null;
        problems.clear();
        ShaderPack pack = ShaderPack.load(src, macros, options);
        pack.shadowLimit = shadowLimit;
        if (using == WHOLE) return Pipeline.texts(pack, dimension, maxGlsl, problems);
        List<String> missing = PackFlags.missing(pack);
        if (!missing.isEmpty()) throw Shaders.needsFeatures(missing);
        // The pack's programs for near land draw the far land as well. Where they cannot, it is a picture as large as the window, and so
        // is what the pack draws then.
        boolean joins = DhTerrain.joins(pack, pack.folderFor(dimension));
        landCounts = joins || fast;
        ShaderPack small = fast && (!landAtLoad || joins) ? SmallPicture.of(pack, src, macros, options, dimension) : pack;
        smaller = small.joins;
        return Pipeline.texts(small, dimension, maxGlsl, problems);
    }

    private static void notThatWay(Throwable e) {
        Log.warn("Distant Horizons: using the color composite: " + e);
    }

    // ---- between the frames

    /** Goes on until {@code until} (System.nanoTime) or until there is something to wait for. True: it is over, one way or the other. Render thread. */
    boolean step(long until) {
        if (stage == Stage.TEXTS && !texts.isDone() || stage == Stage.WORLD && !world.isDone()) return false;
        long t0 = System.nanoTime();
        if (stage == Stage.LINKING) { // takes in what is finished, changes nothing that is bound: the questions below would wait for the driver
            try {
                if (pipeline.linking()) return false;
            } catch (Throwable t) {
                failed(t);
                return stage == Stage.OVER;
            } finally {
                worked += System.nanoTime() - t0;
            }
        }
        // whoever draws next finds the graphics card as he left it: this runs after a picture of the world, before the hand and the menus
        int draw = GL11C.glGetInteger(GL30C.GL_DRAW_FRAMEBUFFER_BINDING), seen = GL11C.glGetInteger(GL30C.GL_READ_FRAMEBUFFER_BINDING), program = GL11C.glGetInteger(GL20C.GL_CURRENT_PROGRAM),
                array = GL11C.glGetInteger(GL30C.GL_VERTEX_ARRAY_BINDING), texture = GlStateManager._getActiveTexture();
        Progress.MINE.set(progress);
        working = true;
        limit = until;
        try {
            do {
                if (!step()) return stage == Stage.OVER;
            } while (System.nanoTime() < until);
            return stage == Stage.OVER;
        } catch (Throwable t) {
            failed(t);
            return stage == Stage.OVER;
        } finally {
            working = false;
            Progress.MINE.remove();
            GlStateManager._glBindFramebuffer(GL30C.GL_DRAW_FRAMEBUFFER, draw);
            GlStateManager._glBindFramebuffer(GL30C.GL_READ_FRAMEBUFFER, seen);
            GlStateManager._glUseProgram(program);
            GlStateManager._glBindVertexArray(array);
            GlStateManager._activeTexture(texture);
            worked += System.nanoTime() - t0;
        }
    }

    /** One small piece. False: nothing to do right now. */
    private boolean step() throws Throwable {
        switch (stage) {
            case TEXTS -> {
                if (!texts.isDone()) return false;
                pipeline = result(texts);
                if (pipeline == null) throw new IOException("no way to draw " + name);
                if (!rehearsal) Shaders.early(pipeline);
                stage = Stage.HAND;
            }
            case HAND -> {
                Pipeline p = pipeline;
                if (rehearsal) p.rehearse();
                p.hand();
                boolean rare = rehearsal;
                world = beside(() -> {
                    p.worldTexts();
                    if (rare) p.rareTexts();
                    return null;
                });
                stage = Stage.WORLD;
            }
            case WORLD -> {
                if (!world.isDone()) return false;
                result(world);
                stage = Stage.START;
            }
            case START -> {
                boolean more = pipeline.startNext();
                if (rehearsal && !more) {
                    remember();
                    Log.info(name + ": its programs are made before anybody needs them, in " + times());
                    Pipeline p = pipeline;
                    pipeline = null;
                    stage = Stage.OVER;
                    end(p);
                    return false;
                }
                boolean single = rehearsal && !hurry; // ahead of time one after the other
                if (single || !more) stage = Stage.LINKING;
                if (single) return false;
            }
            case LINKING -> {
                if (pipeline.linking()) return false;
                stage = rehearsal ? Stage.START : Stage.FINISH;
            }
            case FINISH -> {
                if (!pipeline.finish(limit)) return false;
                if (using == WITH_FAR_LAND && !DistantHorizons.connectPrograms()) {
                    again();
                } else if (using == SMALLER && smaller && landAtLoad && pipeline.dh == null) {
                    again();
                } else {
                    stage = Stage.WARM;
                }
            }
            case WARM -> {
                if (!pipeline.warmNext()) {
                    remember();
                    stage = Stage.OVER;
                }
            }
            case OVER -> {
                return false;
            }
        }
        return true;
    }

    private static <T> T result(FutureTask<T> t) throws Throwable {
        try {
            return t.get();
        } catch (java.util.concurrent.ExecutionException e) {
            throw e.getCause();
        }
    }

    private void again() {
        Pipeline p = pipeline;
        pipeline = null;
        if (p != null) p.close();
        stage = Stage.TEXTS;
        texts = beside(this::next);
    }

    private void failed(Throwable t) {
        if (using == WITH_FAR_LAND && stage != Stage.TEXTS && (t instanceof IOException || t instanceof RuntimeException || t instanceof LinkageError)) {
            notThatWay(t);
            again();
            return;
        }
        failure = t;
        Pipeline p = pipeline;
        pipeline = null;
        if (p != null) {
            try {
                p.close();
            } catch (RuntimeException e) {
                Log.warn("closing what there was of " + name + ": " + e);
            }
        }
        closeSource();
        Translations.forget();
        stage = Stage.OVER;
    }

    private void closeSource() {
        if (src == null) return;
        try {
            src.close();
        } catch (IOException ignored) {
            // closing a zip
        }
    }

    /** Nobody wants it any more. What is compiled lies in the caches, the next one takes it from there. Render thread. */
    void stop() {
        if (stage == Stage.OVER) return;
        stopped = true;
        stage = Stage.OVER;
        FutureTask<?> busy = world != null && !world.isDone() ? world : !texts.isDone() ? texts : null;
        Pipeline had = pipeline;
        pipeline = null;
        Log.info(name + ": the build ended early; what is compiled is kept");
        if (busy == null) {
            end(had);
            return;
        }
        Thread wait = new Thread(() -> { // it stops at its next program; what it leaves is closed where OpenGL is
            Pipeline late = had;
            try {
                Object made = busy.get();
                if (made instanceof Pipeline p) late = p;
            } catch (Exception e) {
                // stopped
            }
            Pipeline last = late;
            Minecraft.getInstance().execute(() -> end(last));
        }, "Antimatter Shaders pack end");
        wait.setDaemon(true);
        wait.start();
    }

    private void end(Pipeline p) {
        Translations.forget();
        if (p != null) p.close();
        closeSource();
    }

    /** For the log: from the start until now, and the part of it that the render thread had to do. */
    String times() {
        return (System.nanoTime() - begun) / 1_000_000 + " ms, " + worked / 1_000_000 + " ms of them on the render thread (passes: " + pipeline.translateNs / 1_000_000 + " ms translating, "
                + pipeline.driverNs / 1_000_000 + " ms in the driver, " + pipeline.fromDisk + " from the program cache, " + (Translations.READ.get() - read) + " translations read)";
    }

    long millis() {
        return (System.nanoTime() - begun) / 1_000_000;
    }
}
