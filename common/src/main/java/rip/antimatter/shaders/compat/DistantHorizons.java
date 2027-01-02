package rip.antimatter.shaders.compat;

import rip.antimatter.shaders.Log;
import rip.antimatter.shaders.render.DhTerrain;
import rip.antimatter.shaders.uniform.FrameState;

import java.util.Map;

/** Use the standard distant terrain program names for Antimatter's own Distant Land. */
public final class DistantHorizons {
    /** The renderer supplies the projection, depth and geometry for shader packs. */
    public interface Link {
        void init();

        boolean active();

        void packFrame();

        boolean connectPrograms();

        void frame(FrameState s, float partialTick, boolean packDraws);

        void restore();

        int depthTexture();

        /** shaders.properties dhClouds=off and similar per-pack switches, applied while the pack is on. */
        void packSettings(boolean cloudsOff);

        String describe();

        default void solid(rip.antimatter.shaders.render.Pipeline p) {
        }

        default void water(rip.antimatter.shaders.render.Pipeline p) {
        }
    }

    private static Link own;
    /** A pack's programs are made before there is a world: {@link #active} says what it will say in one. */
    public static volatile boolean rehearsal;

    private DistantHorizons() {
    }

    /** Older builds of Antimatter can run the pack without the land bridge. */
    public static void init() {
        if (own != null) return;
        try {
            Class.forName("rip.antimatter.api.LandBridge");
            Link renderer = new OwnLand();
            renderer.init();
            own = renderer;
        } catch (ClassNotFoundException absent) {
            // This version of Antimatter has no Distant Land.
        } catch (Throwable error) {
            Log.warn("Distant Land will use its normal renderer. " + error);
        }
    }

    public static boolean present() {
        return own != null;
    }

    public static boolean active() {
        Link l = own;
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

    /** Only supported packs need to recompile when the land renderer changes. */
    public static boolean packPrograms() {
        return !DhTerrain.OFF && active();
    }

    public static boolean connectPrograms() {
        Link l = own;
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
        Link l = own;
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

    public static void noPackFrame(float partialTick) {
        if (own != null) own.restore();
    }

    public static boolean own() {
        return own != null;
    }

    /** Before the first near block of a frame. */
    public static void solid(rip.antimatter.shaders.render.Pipeline p) {
        Link l = own;
        if (l == null) return;
        try {
            l.solid(p);
        } catch (Throwable t) {
            fail(t);
        }
    }

    /** After the deferred passes. */
    public static void water(rip.antimatter.shaders.render.Pipeline p) {
        Link l = own;
        if (l == null) return;
        try {
            l.water(p);
        } catch (Throwable t) {
            fail(t);
        }
    }

    public static int depthTexture() {
        Link l = own;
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
        Link l = own;
        if (l != null) {
            try {
                l.packSettings(cloudsOff);
            } catch (Throwable t) {
                fail(t);
            }
        }
    }

    public static String describe() {
        return own == null ? "Distant Land unavailable" : own.describe();
    }

    static void fail(Throwable error) {
        if (own != null) Log.warn("Distant Land disabled in shader packs after an error. " + error);
        own = null;
    }
}
