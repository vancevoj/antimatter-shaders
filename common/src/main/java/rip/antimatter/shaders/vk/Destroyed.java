package rip.antimatter.shaders.vk;

/** Called by the patches of the game's buffers and views when one is really destroyed. */
public final class Destroyed {
    private Destroyed() {
    }

    public static void gone(long handle) {
        Kept.gone(handle);
    }
}
