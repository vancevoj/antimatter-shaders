package rip.antimatter.shaders.compat;

import rip.antimatter.shaders.Log;
import rip.antimatter.shaders.Shaders;
import net.minecraft.client.multiplayer.ClientLevel;
import net.neoforged.bus.api.Event;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.common.NeoForge;

/**
 * Flywheel (Create's instancing renderer) with an OptiFine format pack on. Flywheel draws Create's shafts, cogs and
 * belts with its own programs, which write one colour and nothing the pack's buffers expect, so they come out
 * vanilla-lit or missing under a pack. Flywheel's published answer for shader packs: while one is in use its backends
 * report unsupported, the backend is off, and the mods draw those parts through their block entity renderers, which
 * the pack's gbuffers_block program then draws like any block entity. Flywheel asks a shader mod through its lib link
 * ({@code isShaderPackInUse}); the mixin answers yes while such a pack is on. K never reloads the level renderer, so a
 * change is passed on with Flywheel's own reload event (it chooses its backend again and resets its visuals).
 *
 * <p>Render thread.
 */
public final class Flywheel {
    private static final boolean PRESENT = ModList.get() != null && ModList.get().isLoaded("flywheel");
    /** What Flywheel was last told (null: it never asked). */
    private static Boolean told;
    private static java.lang.reflect.Constructor<?> reloadEvent;
    private static boolean failed;

    private Flywheel() {
    }

    /** An OptiFine format pack is on: Flywheel should step aside. */
    public static boolean shaderPackInUse() {
        return Shaders.enabled() && Shaders.optifineFormat();
    }

    /** The mixin: Flywheel asked (its backend choice). */
    public static boolean answer() {
        boolean v = shaderPackInUse();
        if (told == null || told != v) {
            Log.info("Flywheel asked whether a shader pack is in use: " + (v ? "yes, its backend steps aside" : "no"));
        }
        told = v;
        return v;
    }

    /** Each level frame: tells Flywheel when the answer changed since it last asked (K, another pack). */
    public static void frame(ClientLevel level) {
        if (!PRESENT || failed || level == null) {
            return;
        }
        boolean want = shaderPackInUse();
        Boolean t = told;
        if (t != null && t == want || t == null && !want) {
            return;
        }
        told = want;
        try {
            if (reloadEvent == null) {
                reloadEvent = Class.forName("dev.engine_room.flywheel.api.event.ReloadLevelRendererEvent").getConstructor(ClientLevel.class);
            }
            NeoForge.EVENT_BUS.post((Event) reloadEvent.newInstance(level));
            Log.info("Flywheel: " + (want ? "a shader pack is on, Flywheel's backend steps aside (block entity renderers draw with the pack)"
                    : "shader pack off, Flywheel's backend back"));
        } catch (Throwable e) {
            failed = true;
            Log.warn("Flywheel: could not tell it about the shader pack: " + e);
        }
    }
}
