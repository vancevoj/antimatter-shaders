package rip.antimatter.shaders.compat;

import rip.antimatter.shaders.Log;
import rip.antimatter.shaders.render.DhTerrain;
import rip.antimatter.shaders.uniform.FrameState;
import net.neoforged.fml.ModList;

import java.util.Map;

/**
 * Distant Horizons, optional. Everything that names a DH class lives in {@code compat.dh.DhLink}, which is loaded
 * only when DH is installed; without DH every call here is a constant answer and DH's classes are never touched.
 *
 * <p>Ordinary packs keep DH's own renderer. The apply event hands the finished textures to a
 * depth-tested pass after pack grading. Only complete dh_ program pairs use overrides.
 */
public final class DistantHorizons {
    /** The calls the add-on makes; implemented by DhLink. */
    public interface Link {
        void init();

        /** DH is running its own OpenGL renderer with LODs on (the pack's programs can draw them). */
        boolean active();

        /** Link the apply event only while an OptiFine-format pack needs it. */
        void packFrame();

        boolean connectPrograms();

        /** Per level frame: DH's planes, render distance and projection into the frame state; the pack draws LODs. */
        void frame(FrameState s, float partialTick, boolean packDraws);

        /** Whatever the add-on set in DH (API config values) goes back: DH renders as it always does. */
        void restore();

        /** DH's depth texture (0 before DH made it). */
        int depthTexture();

        /** shaders.properties dhClouds=off and similar per-pack switches, applied while the pack is on. */
        void packSettings(boolean cloudsOff);

        String describe();

        /** Antimatter's own land is drawn when the pipeline says so; Distant Horizons comes by itself. */
        default void solid(rip.antimatter.shaders.render.Pipeline p) {
        }

        default void water(rip.antimatter.shaders.render.Pipeline p) {
        }
    }

    private static final boolean PRESENT = ModList.get() != null && ModList.get().isLoaded("distanthorizons");
    private static Link link, own;
    /** A pack's programs are made before there is a world: {@link #active} says what it will say in one. */
    public static volatile boolean rehearsal;
    private static boolean failed;

    private DistantHorizons() {
    }

    /** Mod construction: links to DH's API when DH is installed. */
    public static void init() {
        if (own == null) {
            // Antimatter's own distant land, when this core has it. It has the word while Distant Horizons draws nothing.
            try {
                Class.forName("rip.antimatter.api.LandBridge");
                own = (Link) Class.forName("rip.antimatter.shaders.compat.OwnLand").getConstructor().newInstance();
                own.init();
            } catch (Throwable t) {
                own = null;
            }
        }
        if (!PRESENT || link != null || failed) {
            return;
        }
        try {
            link = (Link) Class.forName("rip.antimatter.shaders.compat.dh.DhLink").getConstructor().newInstance();
            link.init();
        } catch (Throwable t) {
            failed = true;
            link = null;
            Log.warn("Distant Horizons: its API could not be used, LODs stay DH's own: " + t);
        }
    }

    public static boolean present() {
        return PRESENT || own != null;
    }

    /** DH draws LODs with its own OpenGL renderer: the pack sees DISTANT_HORIZONS and its dh_ programs are used. */
    public static boolean active() {
        Link l = pick();
        if (l == null) {
            return false;
        }
        try {
            return l.active();
        } catch (Throwable t) {
            fail(t);
            return false;
        }
    }

    /** Only supported packs need to recompile when the DH renderer changes. */
    public static boolean packPrograms() {
        return !DhTerrain.OFF && active();
    }

    public static boolean connectPrograms() {
        Link l = pick();
        return l != null && l.connectPrograms();
    }

    /** Standard macros for packs (Iris's names): DISTANT_HORIZONS and the DH_BLOCK_* material ids, while DH is active. */
    public static void macros(Map<String, String> m) {
        m.put("DISTANT_HORIZONS", "");
        String[] names = {"UNKNOWN", "LEAVES", "STONE", "WOOD", "METAL", "DIRT", "LAVA", "DEEPSLATE", "SNOW", "SAND", "TERRACOTTA",
                "NETHER_STONE", "WATER", "GRASS", "AIR", "ILLUMINATED"};
        for (int i = 0; i < names.length; i++) {
            m.put("DH_BLOCK_" + names[i], String.valueOf(i));
        }
    }

    /** Per level frame (render thread). Without DH, DH's matrices read as the main ones. */
    public static void frame(FrameState s, float partialTick, boolean packDraws) {
        s.dhPrevProjection.set(s.dhProjection);
        Link l = pick();
        boolean done = false;
        if (l != null) {
            try {
                l.packFrame();
                if (l.active()) {
                    l.frame(s, partialTick, packDraws);
                    done = true;
                }
            } catch (Throwable t) {
                fail(t);
            }
        }
        if (!done) {
            s.dhProjection.set(s.projection);
            s.dhNear = s.near;
            s.dhFar = s.far;
            s.dhRenderDistance = (int) s.far;
            s.dhFogLinked = false;
        }
        s.dhProjection.invert(s.dhProjectionInv);
    }

    /** A level frame without an OptiFine format pack (shaders off): DH renders as it always does. */
    public static void noPackFrame(float partialTick) {
        Link l = link;
        if (l != null) {
            try {
                l.restore();
            } catch (Throwable t) {
                fail(t);
            }
        }
    }

    /** Whether the land is Antimatter's own: then a pack only needs the two programs, no word about a distant shadow. */
    public static boolean own() {
        return own != null && pick() == own;
    }

    /** Before the first near block of a frame. */
    public static void solid(rip.antimatter.shaders.render.Pipeline p) {
        Link l = pick();
        if (l == null) return;
        try {
            l.solid(p);
        } catch (Throwable t) {
            fail(t);
        }
    }

    /** After the deferred passes. */
    public static void water(rip.antimatter.shaders.render.Pipeline p) {
        Link l = pick();
        if (l == null) return;
        try {
            l.water(p);
        } catch (Throwable t) {
            fail(t);
        }
    }

    public static int depthTexture() {
        Link l = pick();
        if (l == null) {
            return 0;
        }
        try {
            return l.depthTexture();
        } catch (Throwable t) {
            fail(t);
            return 0;
        }
    }

    public static void packSettings(boolean cloudsOff) {
        Link l = pick();
        if (l != null) {
            try {
                l.packSettings(cloudsOff);
            } catch (Throwable t) {
                fail(t);
            }
        }
    }

    public static String describe() {
        Link l = pick();
        return l == null ? (PRESENT ? "Distant Horizons: not linked" : "no Distant Horizons") : l.describe();
    }

    /** Whose land it is: that of Distant Horizons while it draws, else Antimatter's own. */
    private static Link pick() {
        Link l = link;
        if (own == null) return l;
        try {
            if (l != null && l.active()) return l;
        } catch (Throwable t) {
            fail(t);
        }
        return own;
    }

    static void fail(Throwable t) {
        if (link == null || java.util.Arrays.stream(t.getStackTrace()).anyMatch(e -> e.getClassName().endsWith(".OwnLand") || e.getClassName().startsWith("rip.antimatter.land."))) {
            if (own != null) Log.warn("Distant land: packs do without it after an error: " + t);
            own = null;
            return;
        }
        if (!failed) {
            Log.warn("Distant Horizons: link off after an error, LODs stay DH's own: " + t);
        }
        failed = true;
        link = null;
    }
}
