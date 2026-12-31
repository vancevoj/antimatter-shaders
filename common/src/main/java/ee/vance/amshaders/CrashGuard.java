package ee.vance.amshaders;

import ee.vance.antimatter.api.ShaderBridge;
import org.lwjgl.opengl.GL11C;

import java.io.IOException;
import java.io.StringReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Properties;
import java.util.regex.Pattern;

/**
 * A graphics driver that crashes (an access violation inside the driver, no Java exception) takes the game down with
 * nothing to catch. Marker files in {@code .antimatter/} record what was running: a pack build and its first frames,
 * and each load of a cached program binary. A marker found at the next start means the last run died there, so that
 * start keeps shaders off with a chat message, and the build after it compiles every program from source without the
 * optional shader rewrites. A binary that was loading is deleted, and program binaries stay off for the pack's
 * programs on that driver until the driver changes. A normal exit removes the markers.
 */
public final class CrashGuard {
    /** Shader storage blocks, atomics and image stores: the programs whose binaries are skipped on Windows NVIDIA. */
    private static final Pattern STORAGE = Pattern.compile(
            "\\bbuffer\\s+\\w+\\s*\\{|\\batomic\\w*\\s*\\(|\\bimage(Store|Atomic\\w*)\\s*\\(");
    /** Frames the pack must draw after its build before the build marker goes. */
    private static final int SETTLE_FRAMES = 60;

    private static boolean started;
    /** The last run died in a pack build or its first frames: shaders start off, the next build is plain. */
    private static boolean safeStart;
    /** No optional rewrites (loop vote, bloom taps, shared terrain axes) this session. */
    private static boolean plain;
    /** Program binaries for the pack's programs: 0 not decided, 1 on, -1 off. */
    private static int binaries;
    private static boolean binariesOffThisSession;
    /** Windows with an NVIDIA driver: storage and atomic programs compile from source. */
    private static int storageRisk;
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

    private static Path binaryMarker() {
        return dir().resolve("amshaders-binary-loading");
    }

    private static Path noBinaries() {
        return dir().resolve("amshaders-no-binaries");
    }

    /** At mod construction: reads what a crashed run left. True when shaders should start off this session. */
    public static boolean startup() {
        if (started) {
            return safeStart;
        }
        started = true;
        String binaryNote = "";
        try {
            Path bin = binaryMarker();
            if (Files.isRegularFile(bin)) {
                String key = Files.readString(bin).trim();
                Files.deleteIfExists(bin);
                if (key.matches("[0-9a-f]{8,128}")) {
                    Files.deleteIfExists(dir().resolve("programs").resolve(key + ".bin"));
                }
                Files.createDirectories(dir());
                Files.writeString(noBinaries(), ""); // the driver is written at the first GL use
                binariesOffThisSession = true;
                binaryNote = " while loading cached program " + key + " (deleted; cached programs stay off for shader packs on this driver)";
                Log.warn("The last run crashed while the driver loaded cached program " + key
                        + ": that file is deleted and shader packs compile from source on this driver");
            }
            Path build = buildMarker();
            if (Files.isRegularFile(build)) {
                Properties p = new Properties();
                p.load(new StringReader(Files.readString(build)));
                Files.deleteIfExists(build);
                String pack = p.getProperty("pack", "the shader pack");
                String stage = p.getProperty("stage", "?");
                safeStart = true;
                plain = true;
                binariesOffThisSession = true;
                if (binaryNote.isEmpty() && (stage.startsWith("compiling") || stage.startsWith("linking") || stage.startsWith("gbuffers"))) {
                    // Antimatter loads gbuffers binaries itself (no marker of ours names them): with a crash in the
                    // driver's program work, binaries stay off on this driver so the next start cannot repeat it
                    Files.createDirectories(dir());
                    Files.writeString(noBinaries(), "");
                    binaryNote = " (cached programs stay off for shader packs on this driver)";
                }
                message = "Antimatter Shaders: the game crashed last time while " + pack + " was " + describe(stage) + binaryNote
                        + ". Shaders stay off for now; K turns them on again (compiled from source, without optional rewrites).";
                Log.warn("The last run crashed while " + pack + " was at stage \"" + stage + "\": shaders start off, the next build"
                        + " compiles from source without optional rewrites");
            }
        } catch (IOException | RuntimeException e) {
            Log.warn("Crash markers not read: " + e);
        }
        Runtime.getRuntime().addShutdownHook(new Thread(CrashGuard::exit, "Antimatter Shaders exit"));
        return safeStart;
    }

    private static String describe(String stage) {
        return stage.equals("frames") ? "drawing its first frames" : "building (" + stage + ")";
    }

    /** A normal exit (also after a Java crash report): no marker is left for the next start. */
    private static void exit() {
        delete(buildMarker());
        delete(binaryMarker());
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

    // ------------------------------------------------------------------ program binaries

    /** Program binaries may be used for the pack's programs (render thread, GL current). */
    public static boolean binariesAllowed() {
        if (binaries == 0) {
            binaries = 1;
            try {
                Path f = noBinaries();
                if (Files.isRegularFile(f)) {
                    String driver = driver();
                    String recorded = Files.readString(f).trim();
                    if (recorded.isEmpty()) {
                        Files.writeString(f, driver);
                        binaries = -1;
                    } else if (recorded.equals(driver)) {
                        binaries = -1;
                    } else {
                        Files.deleteIfExists(f);
                        Log.info("Graphics driver changed since a cached program crashed it: shader pack programs are cached again");
                    }
                }
            } catch (IOException | RuntimeException e) {
                binaries = -1;
            }
            if (binariesOffThisSession) {
                binaries = -1;
            }
            if (binaries < 0) {
                Log.info("Shader pack programs compile from source (no cached binaries) after a driver crash");
            }
        }
        return binaries > 0;
    }

    private static String driver() {
        return GL11C.glGetString(GL11C.GL_VENDOR) + " | " + GL11C.glGetString(GL11C.GL_RENDERER) + " | " + GL11C.glGetString(GL11C.GL_VERSION);
    }

    /**
     * Programs with storage blocks or atomics: on Windows with an NVIDIA driver they compile from source instead of
     * loading a binary, the only program kind in the pack build whose binary load had never been seen working there.
     */
    public static boolean binaryRisk(String... sources) {
        if (storageRisk == 0) {
            String vendor = String.valueOf(GL11C.glGetString(GL11C.GL_VENDOR)).toUpperCase(Locale.ROOT);
            boolean windows = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows");
            storageRisk = windows && vendor.contains("NVIDIA") ? 1 : -1;
        }
        if (storageRisk < 0) {
            return false;
        }
        for (String s : sources) {
            if (s != null && STORAGE.matcher(s).find()) {
                return true;
            }
        }
        return false;
    }

    /** The program cache key to use for a pack program, or null to compile it from source and keep no binary. */
    public static String key(String key, String vsh, String gsh, String fsh) {
        if (key == null || !binariesAllowed() || binaryRisk(vsh, gsh, fsh)) {
            return null;
        }
        return key;
    }

    /**
     * Links {@code program} from its cached binary, with a marker naming the binary while the driver loads it: true when
     * linked. A driver crash in the load leaves the marker, and the next start deletes that binary.
     */
    public static boolean loadProgram(int program, String key) {
        if (key == null) {
            return false;
        }
        Path marker = binaryMarker();
        write(marker, key);
        try {
            return ShaderBridge.loadProgram(program, key);
        } finally {
            delete(marker);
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
