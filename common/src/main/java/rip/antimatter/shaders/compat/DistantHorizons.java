package rip.antimatter.shaders.compat;

import rip.antimatter.shaders.Log;
import rip.antimatter.shaders.plain.Others;
import rip.antimatter.shaders.uniform.FrameState;

/**
 * Distant Horizons, optional. Everything that names a class of it is in {@code compat.dh.DhLink}, which only the
 * editions for a loader have and which is loaded only when that mod is there. Without it every call here is one look at
 * a field. A version of it that is not known, or any trouble with it, takes this link away and nothing else.
 */
public final class DistantHorizons {
    /** What the add-on asks of it. Render thread. */
    public interface Link {
        /** It draws distant land, on Vulkan, so a pack could draw that land instead. */
        boolean active();

        /** A pack draws this frame. {@code told}: it knows of the mod, so the frame's values about it are set. {@code programs}: it can draw distant land. */
        void packFrame(FrameState s, float partialTick, boolean told, boolean programs);

        /** The game draws this frame: everything is as without this add-on. */
        void gameFrame();

        /** Hands its meshes to {@code vk.Distance}: what light does not go through, or the rest. */
        void draw(boolean blended, float partialTick);
    }

    private static Link link, own;

    private DistantHorizons() {
    }

    /** The game starts: before a world is opened the link has to be there to hear of it. */
    public static void start() {
        try {
            // Antimatter's own distant land, when this core has it. It has the word while Distant Horizons draws nothing.
            Class.forName("rip.antimatter.api.LandBridge");
            own = (Link) Class.forName("rip.antimatter.shaders.compat.OwnLand").getConstructor().newInstance();
        } catch (Throwable t) {
            own = null;
        }
        if (!Others.has("distanthorizons")) return;
        try {
            link = (Link) Class.forName("rip.antimatter.shaders.compat.dh.DhLink").getConstructor().newInstance();
        } catch (Throwable t) {
            off(t instanceof java.lang.reflect.InvocationTargetException && t.getCause() != null ? t.getCause() : t);
        }
    }

    /** Packs see DISTANT_HORIZONS, and their programs for distant land are used. */
    public static boolean active() {
        Link l = pick();
        if (l == null) return false;
        try {
            return l.active();
        } catch (Throwable t) {
            off(l, t);
            return false;
        }
    }

    public static void packFrame(FrameState s, float partialTick, boolean told, boolean programs) {
        Link l = pick();
        if (l == null) return;
        try {
            l.packFrame(s, partialTick, told, programs);
        } catch (Throwable t) {
            off(l, t);
        }
    }

    public static void gameFrame() {
        if (link == null) return;
        try {
            link.gameFrame();
        } catch (Throwable t) {
            off(t);
        }
    }

    public static void draw(boolean blended, float partialTick) {
        Link l = pick();
        if (l == null) return;
        try {
            l.draw(blended, partialTick);
        } catch (Throwable t) {
            off(l, t);
        }
    }

    /** Antimatter's own land may come in: packs without programs for distant land are made ready for it too. */
    public static boolean own() {
        return own != null && pick() == own;
    }

    /** Whose land it is: that of Distant Horizons while it draws, else Antimatter's own. */
    private static Link pick() {
        Link l = link;
        if (own == null) return l;
        try {
            if (l != null && l.active()) return l;
        } catch (Throwable t) {
            off(t);
        }
        return own;
    }

    private static void off(Link l, Throwable t) {
        if (l != own) {
            off(t);
            return;
        }
        own = null;
        Log.warn("Distant land: packs do without it, " + (t.getMessage() == null ? t : t.getMessage()));
    }

    private static void off(Throwable t) {
        Link l = link;
        link = null;
        Log.warn("Distant Horizons: packs do without its land, " + (t.getMessage() == null ? t : t.getMessage()));
        if (l != null) {
            try {
                l.gameFrame();
            } catch (Throwable ignored) {
                // it was said already
            }
        }
    }
}
