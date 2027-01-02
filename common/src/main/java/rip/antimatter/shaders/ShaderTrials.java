package rip.antimatter.shaders;

import rip.antimatter.shaders.pack.ShadowLimit;
import rip.antimatter.api.ShaderBridge;

/** What the add-on takes from Antimatter's own settings. */
public final class ShaderTrials {
    private static Object lastFrom;
    private static ShadowLimit last = ShadowLimit.NONE;

    private ShaderTrials() {
    }

    /** Shadow Quality of Video Settings (Auto per device). The core caches its value: a new object only after a change. */
    public static ShadowLimit shadowQuality() {
        ShaderBridge.ShadowQuality q = ShaderBridge.shadowQuality();
        if (q != lastFrom) {
            last = new ShadowLimit(q.mode(), q.resolution(), q.distance(), q.reason());
            lastFrom = q;
        }
        return last;
    }

    private static boolean floor;

    /**
     * Render Scale of Video Settings for shader packs (the player's, or Auto's for this device, which may change it while
     * playing): the part of the window's width and height the pack draws, 0.4 to 1.
     */
    public static float renderScale() {
        if (!floor) {
            floor = true;
            ShaderBridge.declareRenderScaleFloor(40);
        }
        return Math.clamp(ShaderBridge.renderScale(), .4f, 1f);
    }

    /** What the four neighbours of a pixel weigh when a smaller picture is brought to the window's size (Upscale Sharpening of Video Settings; 0: off). The core's own rule. */
    public static float lobe() {
        float s = ShaderBridge.upscaleSharpening();
        return s <= 0 ? 0 : -1f / (8f - 3f * Math.min(s, 1f));
    }

    /** Fast Rendering as Video Settings has it: 0 off, 1 Auto, else percent; -1 with a core from before the setting. */
    public static int fastRendering() {
        if (!sharedFast) return -1;
        try {
            return ShaderBridge.fastRendering();
        } catch (NoSuchMethodError | NoClassDefFoundError olderCore) {
            sharedFast = false; // asked every frame: fail once
            return -1;
        }
    }

    private static volatile boolean sharedSmooth = true;

    /** Anti-Aliasing of Video Settings. False with a core from before the setting. */
    public static boolean antiAlias() {
        if (!sharedSmooth) return false;
        try {
            return ShaderBridge.antiAlias();
        } catch (NoSuchMethodError | NoClassDefFoundError olderCore) {
            sharedSmooth = false; // asked every frame: fail once
            return false;
        }
    }

    /** Shadow Reuse of Video Settings: whether the shadow map of the land may serve more than one frame while the light or the camera moves. True with a core from before the setting. */
    public static boolean shadowReuse() {
        if (!sharedReuse) return true;
        try {
            return ShaderBridge.shadowReuse();
        } catch (NoSuchMethodError | NoClassDefFoundError olderCore) {
            sharedReuse = false; // asked every frame: fail once
            return true;
        }
    }

    private static volatile boolean sharedReuse = true;

    private static volatile boolean sharedFast = true;
}
