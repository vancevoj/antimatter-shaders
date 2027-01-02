package rip.antimatter.shaders.compat;

import net.neoforged.fml.ModList;

/**
 * Veil, the renderer that Sable and Create Aeronautics bring, draws the first person view into a picture of its own. Around the game's hand it copies the depth of that one over the
 * world's. With a pack the hand is drawn elsewhere, so what comes is old or empty: to everything after it all of the world was as near as the hand, and a picture that is put together
 * from several frames (Shader Upscaling) left a trail. NVIDIA's driver refuses the copy, Mesa's makes it. The pipeline keeps the world's depth over that moment.
 */
public final class Veil {
    public static final boolean PRESENT = ModList.get() != null && ModList.get().isLoaded("veil");

    private Veil() {
    }
}
