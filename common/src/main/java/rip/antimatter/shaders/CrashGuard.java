package rip.antimatter.shaders;

import com.mojang.renderpearl.api.device.GpuDeviceLossException;
import com.mojang.renderpearl.api.device.GpuOutOfMemoryException;

import java.io.IOException;
import java.io.StringReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

/**
 * A graphics driver that crashes takes the game down with nothing to catch, and a graphics card that gave up (device
 * lost) ends the game with a crash report. A marker file in {@code .antimatter/} records what was running: a pack build
 * and its first frames, and any later frame that lost the device. A marker found at the next start means the last run
 * died there, so that start keeps shaders off with a chat message, throws away the compiled pipelines kept on disk, and
 * the build after it leaves out the optional shader rewrites. A normal exit removes the marker.
 */
public final class CrashGuard {
    /** Frames the pack must draw after its build before the build marker goes. */
    private static final int SETTLE_FRAMES = 60;

    private static boolean started;
    /** The last run died in a pack build or its first frames: shaders start off, the next build is plain. */
    private static boolean safeStart;
    /** No optional rewrites and no pipelines from disk this session. */
    private static boolean plain;
    /** The game is going down because of the graphics card: the marker stays. */
    private static volatile boolean lost;
    private static String message;

    /** The pack whose build or first frames the build marker covers (null: no marker). */
    private static String building;
    private static int framesLeft = -1;

    private CrashGuard() {
    }

    private static Path dir() {
        return net.neoforged.fml.loading.FMLPaths.GAMEDIR.get().resolve(".antimatter");
    }

    private static Path buildMarker() {
        return dir().resolve("amshaders-building");
    }

    /** The compiled pipelines the renderer keeps on disk. */
    public static Path pipelines() {
        return dir().resolve("shader-pipelines.bin");
    }

    /** Where a pack's values stand in memory, the same in every session, or the pipelines above fit nothing (FrameBlock). */
    public static Path places(String pack) {
        return dir().resolve("shader-places").resolve(java.util.UUID.nameUUIDFromBytes(pack.getBytes(java.nio.charset.StandardCharsets.UTF_8)) + ".txt");
    }

    /** At mod construction: reads what a crashed run left. True when shaders should start off this session. */
    public static boolean startup() {
        if (started) {
            return safeStart;
        }
        started = true;
        try {
            Path build = buildMarker();
            if (Files.isRegularFile(build)) {
                Properties p = new Properties();
                p.load(new StringReader(Files.readString(build)));
                Files.deleteIfExists(build);
                String pack = p.getProperty("pack", "the shader pack");
                String stage = p.getProperty("stage", "?");
                safeStart = true;
                plain = true;
                Files.deleteIfExists(pipelines());
                message = "Antimatter Shaders: the game crashed last time while " + pack + " was " + describe(stage)
                        + ". Shaders stay off for now; K turns them on again (everything compiled again, without optional rewrites).";
                Log.warn("The last run crashed while " + pack + " was at stage \"" + stage + "\": shaders start off, the next build"
                        + " compiles everything again without optional rewrites");
            }
        } catch (IOException | RuntimeException e) {
            Log.warn("Crash markers not read: " + e);
        }
        Runtime.getRuntime().addShutdownHook(new Thread(CrashGuard::exit, "Antimatter Shaders exit"));
        return safeStart;
    }

    private static String describe(String stage) {
        return stage.equals("frames") ? "drawing its first frames" : stage.equals("playing") ? "drawing the world and the graphics card stopped answering" : "building (" + stage + ")";
    }

    /** A normal exit (also after a Java crash report): no marker is left for the next start. */
    private static void exit() {
        if (!lost) delete(buildMarker());
    }

    /**
     * The game ends with a crash report. When the graphics card or this add-on is the reason while a pack draws, the
     * next start keeps shaders off, or it would end the same way.
     */
    public static void crashed(Throwable t) {
        if (!Shaders.active()) return;
        for (Throwable c = t; c != null; c = c.getCause() == c ? null : c.getCause()) {
            boolean ours = c instanceof GpuDeviceLossException || c instanceof GpuOutOfMemoryException;
            for (StackTraceElement e : c.getStackTrace()) ours |= e.getClassName().startsWith("rip.antimatter.shaders.");
            if (!ours) continue;
            lost = true;
            if (building == null) write(buildMarker(), "pack=" + escape(String.valueOf(Shaders.packName())) + "\nstage=playing\n");
            return;
        }
    }

    /** The message for the chat once the player is in a world, then null. */
    public static String takeMessage() {
        String m = message;
        message = null;
        return m;
    }

    /** Shader rewrites that are optional (the plain source works too) stay off this session. */
    public static boolean plain() {
        return plain;
    }

    // ------------------------------------------------------------------ builds and first frames

    /** A pack build starts (render thread). */
    public static void buildStart(String pack) {
        building = pack == null ? "?" : pack;
        framesLeft = -1;
        stage("start");
    }

    /** The build reached {@code stage}: logged and written to the marker, so a driver crash names it. */
    public static void stage(String stage) {
        if (building == null) {
            return;
        }
        Log.info("Pack build: " + stage);
        write(buildMarker(), "pack=" + escape(building) + "\nstage=" + escape(stage) + "\n");
    }

    /** The build ended: a failure (a Java exception, handled) removes the marker, a success waits for its first frames. */
    public static void built(boolean ok) {
        if (building == null) {
            return;
        }
        if (!ok) {
            clear();
            return;
        }
        String pack = building;
        framesLeft = SETTLE_FRAMES;
        write(buildMarker(), "pack=" + escape(pack) + "\nstage=frames\n");
    }

    /** A pack frame finished. */
    public static void frameDone() {
        if (framesLeft > 0 && --framesLeft == 0) {
            clear();
        }
    }

    /** Shaders went off or the pack failed in Java: nothing crashed. */
    public static void clear() {
        if (building != null) {
            building = null;
            framesLeft = -1;
            delete(buildMarker());
        }
    }

    /**
     * Around a compile after the build (a gbuffers program at first use): true when this call wrote the marker, which
     * {@link #leave} then removes. Inside a build or its first frames the build marker just names the stage.
     */
    public static boolean enter(String pack, String stage) {
        if (building != null) {
            stage(stage);
            return false;
        }
        Log.info("Pack build: " + stage);
        return write(buildMarker(), "pack=" + escape(pack == null ? "?" : pack) + "\nstage=" + escape(stage) + "\n");
    }

    public static void leave(boolean entered) {
        if (entered && building == null) {
            delete(buildMarker());
        } else if (building != null && framesLeft > 0) {
            write(buildMarker(), "pack=" + escape(building) + "\nstage=frames\n");
        }
    }

    // ------------------------------------------------------------------ files

    private static String escape(String s) {
        return s.replace("\\", "\\\\").replace("\n", " ").replace("\r", " ");
    }

    private static boolean write(Path f, String text) {
        try {
            Files.createDirectories(f.getParent());
            Files.writeString(f, text);
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    private static void delete(Path f) {
        try {
            Files.deleteIfExists(f);
        } catch (IOException ignored) {
            // read only game folder: nothing was written either
        }
    }
}
