package rip.antimatter.shaders;

import rip.antimatter.api.ShaderBridge;

/** Keep the add-on usable with the core from before the Dev tab. */
public final class ShaderTrials {
    private ShaderTrials() {}

    /**
     * The core's render scale for shader packs (Video Settings, Auto per device, or the Benchmark's session value), or
     * NaN with a core from before the shared setting, so the add-on's own saved scale applies.
     */
    public static float renderScale() {
        if (!sharedScale) return Float.NaN;
        if (!floorDeclared) declareFloor();
        try {
            return ShaderBridge.renderScale();
        } catch (NoSuchMethodError | NoClassDefFoundError olderCore) {
            sharedScale = false; // asked every frame: fail once
            return Float.NaN;
        }
    }

    /** Benchmark: a session scale through the core; false with an older core. */
    public static boolean renderScaleOverride(int percent) {
        if (!sharedScale) return false;
        try {
            ShaderBridge.renderScaleOverride(percent);
            return true;
        } catch (NoSuchMethodError | NoClassDefFoundError olderCore) {
            sharedScale = false;
            return false;
        }
    }

    private static volatile boolean sharedScale = true;

    /** The lowest shared scale this add-on renders at (the core's adaptive Auto for packs goes down to 40 percent). */
    public static final float SCALE_FLOOR = 0.4f;
    private static volatile boolean floorDeclared;

    /** Tells the core once that packs render down to {@link #SCALE_FLOOR}; an older core has no such call and stays at 50 percent. */
    static void declareFloor() {
        floorDeclared = true;
        try {
            ShaderBridge.declareRenderScaleFloor(Math.round(SCALE_FLOOR * 100f));
        } catch (NoSuchMethodError | NoClassDefFoundError olderCore) {
            // the core clamps its pack scale at 50 percent itself
        }
    }

    /**
     * The core's shared Shadow quality for shader packs (Video Settings, Auto per device, a Benchmark measurement or the
     * launch override), or {@link rip.antimatter.shaders.pack.ShadowLimit#NONE} with a core from before the setting.
     */
    public static rip.antimatter.shaders.pack.ShadowLimit shadowQuality() {
        if (!sharedShadow) return rip.antimatter.shaders.pack.ShadowLimit.NONE;
        try {
            ShaderBridge.ShadowQuality q = ShaderBridge.shadowQuality();
            if (q != lastShadowFrom) { // the core caches its value: a new one only after a change
                lastShadow = new rip.antimatter.shaders.pack.ShadowLimit(q.mode(), q.resolution(), q.distance(), q.reason());
                lastShadowFrom = q;
            }
            return lastShadow;
        } catch (NoSuchMethodError | NoClassDefFoundError olderCore) {
            sharedShadow = false; // asked every frame: fail once
            return rip.antimatter.shaders.pack.ShadowLimit.NONE;
        }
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

    /** Benchmark: store the shadow quality measured for this renderer; false with an older core. */
    public static boolean storeMeasuredShadowQuality(int percent, int distance) {
        if (!sharedShadow) return false;
        try {
            ShaderBridge.storeMeasuredShadowQuality(percent, distance);
            return true;
        } catch (NoSuchMethodError | NoClassDefFoundError olderCore) {
            sharedShadow = false;
            return false;
        }
    }

    private static volatile boolean sharedShadow = true;
    private static Object lastShadowFrom;
    private static rip.antimatter.shaders.pack.ShadowLimit lastShadow = rip.antimatter.shaders.pack.ShadowLimit.NONE;

    /**
     * Upscales the finished scaled frame onto the main target with the core's shared Upscale Sharpening (color only).
     * False when the core did not draw (sharpening off, full size, unavailable) or is older than the setting: the
     * caller then copies with its linear blit.
     */
    public static boolean upscaleSharpened(int colorTexture, int width, int height, int textureWidth, int textureHeight,
                                           com.mojang.blaze3d.pipeline.RenderTarget target) {
        if (!sharedSharpen) return false;
        try {
            return ShaderBridge.upscaleSharpened(colorTexture, width, height, textureWidth, textureHeight, target);
        } catch (NoSuchMethodError | NoClassDefFoundError olderCore) {
            sharedSharpen = false; // asked every frame: fail once
            return false;
        }
    }

    private static volatile boolean sharedSharpen = true;

    /** What the four neighbours of a pixel weigh with the player's Upscale Sharpening (0: off), the core's own rule. */
    public static float lobe() {
        float s = .5f;
        if (sharedSharpen) {
            try {
                s = ShaderBridge.upscaleSharpening();
            } catch (NoSuchMethodError | NoClassDefFoundError olderCore) {
                sharedSharpen = false;
            }
        }
        return s <= 0 ? 0 : -1f / (8f - 3f * Math.min(s, 1f));
    }

    public static boolean enabled(String key) {
        try {
            return ShaderBridge.shaderTrial(key);
        } catch (NoSuchMethodError olderCore) {
            return true;
        }
    }
}
