package rip.antimatter.shaders.plain;

/** Mods beside this one. In the edition without a loader there are none (the loaders have their own: loader/versions/26.4.1). */
public final class Others {
    private Others() {
    }

    /** The id of a mod that draws the world itself, or null. */
    public static String drawer() {
        return null;
    }

    public static boolean has(String id) {
        return false;
    }
}
