package rip.antimatter.shaders.pack;

import rip.antimatter.shaders.Log;
import rip.antimatter.shaders.ShaderTrials;

import java.util.Properties;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The setting "Fast Rendering" of Video Settings, Advanced: off, Auto or a size. On, a pack draws a smaller picture and
 * {@link rip.antimatter.shaders.glsl.Rebuild} puts the full size together from several frames. With a core from before the setting it is fastPacks in the file of the add-on: off, auto or the percentage.
 */
public final class FastRendering {
    public static final int OFF = 0, AUTO = 1;
    private static final String KEY = "fastPacks";
    private static volatile int chosen = OFF;
    /** What was chosen when the pack was read, and whether Auto left it at its full size ({@link #keepsPixels}). */
    private static volatile int read = OFF;
    private static volatile boolean kept;
    /** The pack was read with Anti-Aliasing on: one of ours puts its picture together from several frames at its full size too. */
    private static volatile boolean smooth;
    /** Packs whose picture turned black with it ({@link BlackWatch}): they draw their full size until something else is chosen. */
    private static final Set<String> BLACK = ConcurrentHashMap.newKeySet();
    private static final String BLACK_KEY = "fastPacksBlack";
    /** Debug: -Dantimatter_shaders.blackWatch=false leaves it on whatever the picture does, so that a test sees the fault itself. */
    private static final boolean WATCHED = !"false".equals(System.getProperty("antimatter_shaders.blackWatch"));
    private static volatile String pack = "";
    private static volatile boolean again;

    /** Debug: -Dantimatter_shaders.packSize=PERCENT always that size (0: not said, 100: never), -Dantimatter_shaders.fastPacks=true or false as if Auto or Off were chosen. */
    private static volatile int labSize = Integer.getInteger("antimatter_shaders.packSize", 0);
    private static final String LAB = System.getProperty("antimatter_shaders.fastPacks");

    private FastRendering() {
    }

    public static void load(Properties p) {
        chosen = parse(p.getProperty(KEY));
        BLACK.clear();
        for (String s : p.getProperty(BLACK_KEY, "").split("/")) if (!s.isEmpty()) BLACK.add(s); // no file name has a slash
    }

    public static void save(Properties p) {
        p.setProperty(KEY, text(chosen));
        if (!BLACK.isEmpty()) p.setProperty(BLACK_KEY, String.join("/", new java.util.TreeSet<>(BLACK)));
    }

    static int parse(String s) {
        s = s == null ? "" : s.trim().toLowerCase(java.util.Locale.ROOT);
        if (s.equals("auto") || s.equals("true")) return AUTO;
        try {
            int n = Integer.parseInt(s);
            return n >= 100 || n <= 1 ? OFF : known(n);
        } catch (NumberFormatException e) {
            return OFF;
        }
    }

    /** A size this version does not know, from another version of the core or a file: the usual one. */
    private static int known(int percent) {
        return percent < Math.round(SmallPicture.LEAST * 100) || percent >= 100 ? Math.round(SmallPicture.USUAL * 100) : percent;
    }

    static String text(int choice) {
        return choice == OFF ? "off" : choice == AUTO ? "auto" : String.valueOf(choice);
    }

    /** {@link #OFF}, {@link #AUTO} or a percentage. */
    public static int chosen() {
        if (labSize > 0) return labSize < 100 ? known(labSize) : OFF;
        if (LAB != null) return LAB.equals("true") ? AUTO : OFF;
        int core = ShaderTrials.fastRendering();
        return core > AUTO ? known(core) : core >= 0 ? core : chosen;
    }

    /** Debug: another size while the pack is there, without reading it again. The Render Scale of the core has a floor of its own. */
    public static void lab(int percent) {
        labSize = percent;
        seen = chosen();
    }

    public static boolean on() {
        return chosen() != OFF;
    }

    /** A pack is being read with what is chosen now. */
    public static boolean reading(String name) {
        pack = name;
        read = BLACK.contains(name) ? OFF : chosen();
        kept = false;
        smooth = smoothing();
        return read != OFF || smooth;
    }

    /** The picture of the pack being shown turns black again and again. Render thread. */
    public static void turnsBlack() {
        if (!WATCHED || read == OFF || !BLACK.add(pack)) return;
        Log.warn(pack + ": the picture turned black again and again, so Fast Rendering is off for this pack. Another choice in Video Settings tries it again");
        again = true;
    }

    /** Packs of others have a way of their own to smooth edges. Ours leave it to this one. */
    private static boolean smoothing() {
        return ShaderTrials.antiAlias() && !BLACK.contains(pack) && BuiltIn.ours(rip.antimatter.shaders.Shaders.packsDir(), pack);
    }

    /** The pack being read is to draw a smaller picture, and not only to smooth its full one. */
    static boolean small() {
        return read != OFF;
    }

    /** The pack has to be read again for what was chosen; another size alone needs nothing. */
    public static boolean stale() {
        return read == OFF != (chosen() == OFF) || kept && read != chosen() || smooth != smoothing();
    }

    private static int seen = -1, waits;

    /**
     * Every tick. {@code choosing}: a menu is open. Somebody who clicks on to the third choice does not want the pack made
     * three times, and in the game it can be seen how far it is. True once, when the active pack has to be read again for what was chosen.
     */
    public static boolean turned(boolean choosing) {
        int now = chosen() + (ShaderTrials.antiAlias() ? 1000 : 0);
        if (again) {
            again = false;
            return true;
        }
        if (now != seen) {
            waits = seen < 0 ? 0 : 5;
            if (seen >= 0) BLACK.clear();
            seen = now;
        }
        return waits > 0 && !choosing && --waits == 0 && stale();
    }

    /** Whether Auto left the pack that was read last at its full size. */
    public static boolean kept() {
        return kept;
    }

    /** A pack that was read before draws again, {@link #reading} was asked for it: what was found out then. */
    public static void readBefore(boolean wasKept) {
        kept = wasKept;
    }

    /** {@code yes}: Auto leaves the pack being read at its full size, a size the player chooses does not. */
    static boolean keepsPixels(boolean yes) {
        return kept = yes;
    }

    /** The part of the width and height the pack draws. {@code asked}: Render Scale of Video Settings, {@code lines}: height of the full size. */
    public static float size(ShaderPack p, float asked, int lines) {
        int c = chosen();
        return !p.joins ? asked : c == OFF ? asked : c > AUTO ? c / 100f : asked < 1 ? asked : p.size > 0 ? p.size : SmallPicture.usual(lines);
    }
}
