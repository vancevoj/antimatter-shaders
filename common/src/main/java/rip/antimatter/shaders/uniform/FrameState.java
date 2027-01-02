package rip.antimatter.shaders.uniform;

import rip.antimatter.shaders.pack.Cpp;
import rip.antimatter.shaders.pack.PackInfo;
import rip.antimatter.shaders.render.Ids;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.EndFlashState;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.fog.FogData;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.tags.BiomeTags;
import net.minecraft.util.Mth;
import net.minecraft.world.attribute.EnvironmentAttributeProbe;
import net.minecraft.world.attribute.EnvironmentAttributes;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.LightningBolt;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.material.FogType;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Vector3f;
import org.joml.Vector3fc;
import org.joml.Vector4f;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Everything the built-in uniforms read, computed once per frame before the world is drawn (published shaders.txt and
 * ShaderDoc semantics), for Minecraft 26.x. Render thread only.
 *
 * <p>Depth: the game draws with a reversed depth (1 at the near plane, 0 far away). Packs expect OpenGL's old one, so
 * the matrices here are the ones OpenGL would have had: {@link #projection} takes the near plane to -1 and the far plane to 1.
 * The two depths of a point always add up to 1: a depth texture read by a pack holds 1 - d of the game's value d.
 */
public final class FrameState {
    public final Matrix4f modelView = new Matrix4f();
    public final Matrix4f modelViewInv = new Matrix4f();
    public final Matrix4f prevModelView = new Matrix4f().zero();
    /** The full size is put together from the frames before ({@link rip.antimatter.shaders.glsl.Rebuild}), every one moved by another part of a pixel. */
    public boolean moving;
    /** By how much of one of its pixels it is moved in this frame, and whether the frame before is known. */
    public float stepX, stepY;
    public boolean pastKnown;
    /** From a place in this frame's picture to the one it had in the last, both not moved. */
    public final Matrix4f again = new Matrix4f();
    /** The two halves of it, for what moved by itself: to a place seen from this frame's eye, and from one seen from the last frame's eye; where in the list this frame's movements begin. */
    public final Matrix4f back = new Matrix4f(), then = new Matrix4f();
    public int movers;
    private final float[] step = new float[2];
    /** {@link #projection} without that movement: the world is drawn with it, the viewport is what moves. */
    public final Matrix4f steady = new Matrix4f(), steadyInv = new Matrix4f();

    /** The same projection, moved by this frame's part of a pixel. */
    public Matrix4f moved(Matrix4f p) {
        if (!moving) return p;
        float x = 2 * stepX / width, y = 2 * stepY / height;
        return p.m00(p.m00() + x * p.m03()).m10(p.m10() + x * p.m13()).m20(p.m20() + x * p.m23()).m30(p.m30() + x * p.m33())
                .m01(p.m01() + y * p.m03()).m11(p.m11() + y * p.m13()).m21(p.m21() + y * p.m23()).m31(p.m31() + y * p.m33());
    }

    /** OpenGL's projection of this frame, without view bobbing (that is part of {@link #modelView}). */
    public final Matrix4f projection = new Matrix4f();
    public final Matrix4f projectionInv = new Matrix4f();
    public final Matrix4f prevProjection = new Matrix4f().zero();
    public final Matrix4f shadowModelView = new Matrix4f();
    public final Matrix4f shadowModelViewInv = new Matrix4f();
    /** OpenGL's (depth -1 to 1), as packs read it; {@link #deviceProjection} makes the one to draw with. */
    public final Matrix4f shadowProjection = new Matrix4f();
    public final Matrix4f shadowProjectionInv = new Matrix4f();
    /** Distant Horizons' matrices and planes: without it the main ones (there is no release of it for this version). */
    public final Matrix4f dhProjection = new Matrix4f();
    public final Matrix4f dhProjectionInv = new Matrix4f();
    public final Matrix4f dhPrevProjection = new Matrix4f().zero();
    /** Without distant land as Iris has them then ({@code compat.DistantHorizons} sets the real ones). */
    public float dhNear, dhFar;
    public int dhRenderDistance;
    public boolean dhFogLinked;

    public float viewRange() {
        return far;
    }

    public final Vector3f camera = new Vector3f();
    public final Vector3f prevCamera = new Vector3f();
    public double camX, camY, camZ;
    public double prevCamX, prevCamY, prevCamZ;
    public boolean rightHanded = true, elytraFlying, heavyFog;
    public final Vector3f sun = new Vector3f();
    public final Vector3f moon = new Vector3f();
    public final Vector3f shadowLight = new Vector3f();
    public final Vector3f up = new Vector3f();
    public final Vector3f fogColor = new Vector3f();
    public final Vector3f skyColor = new Vector3f();
    /** Where the player's head points. */
    public final Vector3f look = new Vector3f();
    /** What the player rides: where its head points, where it is seen from the camera (camera minus vehicle), its entity id in the pack's list. */
    public final Vector3f vehicleLook = new Vector3f(), vehicle = new Vector3f();
    public int vehicleId = -1;
    public boolean vehicleInWater;
    public final Vector3f eye = new Vector3f();
    /** A lightning bolt near the player, relative to the camera; w 1 while there is one. */
    public final Vector4f lightning = new Vector4f(0f);
    /** The End's flash: strength, and its place in the sky in eye space. */
    public float endFlash, prevEndFlash;
    public final Vector3f endFlashPosition = new Vector3f();
    private float flashX, flashY;

    public float near = 0.05f;
    public float far = 128f;
    /** Render Scale: the part of the main target's width and height the pack draws, and how much the result is sharpened on its way up ({@link rip.antimatter.shaders.ShaderTrials}). */
    public float scale = 1, lobe;
    public float width = 1;
    public float height = 1;
    public float frameTime;
    public float frameTimeCounter;
    public int frameCounter;
    public float sunAngle;
    public float shadowAngle;
    public float rain;
    public float wetness;
    public float thunder;
    public int worldTime;
    public int worldDay;
    public int moonPhase;
    public int eyeInWater;
    public int eyeBlock;
    public int eyeSky;
    public float eyeBlockSmooth;
    public float eyeSkySmooth;
    public float eyeAltitude;
    public float nightVision;
    public float blindness;
    public float darkness;
    public float darknessLight;
    /** The pack's ids (block, item, entity), set by the renderer. */
    public Ids ids;
    /** The colours of placed lamps, for a pack that has any, or null. */
    public rip.antimatter.shaders.lamps.PlacedLamps lamps;
    public int heldItemId = -1, heldItemId2 = -1, heldLight, heldLight2;
    /** oldHandLight: heldBlockLightValue is the brighter one of both hands. */
    public boolean oldHandLight = true;
    /** The block the player looks at (its id in the pack's list, 0 without one) and where it is, relative to the camera. */
    public int selectedBlock;
    public final Vector3f selectedBlockPos = new Vector3f(-256f);
    /**
     * Per draw (dynamic uniforms): the entity, block entity and item being drawn, -1 or 0 when none. Set by the renderer
     * and read when a draw's values are written.
     */
    public int entityId = -1, blockEntityId = -1, currentItemId;
    /** The overlay colour of the entity being drawn (hurt, creeper flash), as packs read entityColor. */
    public final Vector4f entityColor = new Vector4f(0f); // JOML starts a Vector4f with w = 1, which would paint everything black
    /** Size of the atlas the draw samples (0 by 0: not an atlas; composite and final: the block atlas). */
    public int atlasWidth, atlasHeight;
    /** The render stage being drawn (MC_RENDER_STAGE_* numbers of the standard macros), per draw. */
    public int renderStage;
    /** Fog applies to the draw. Off after the world: the hand's, composite and final programs see no fog. */
    public boolean fogOn = true;
    /** The player's cave mood (0 to 1). */
    public float playerMood;
    /** The same without the fall back to 0 when the cave sound has played: stays at 1 until the player leaves the dark. */
    public float constantMood;
    private float lastMood;
    /** 0 none, 1 RGSS, 2 anisotropic: the player's texture filtering. */
    public int textureFiltering;
    /** Where the clouds are (NaN: this place has none). */
    public float cloudHeight = 192f, cloudTime;
    private boolean eyeSeeded;
    /** cameraPosition is given from here (whole steps of 30000 blocks), so its floats keep their precision far out. */
    private double originX, originZ;
    private static final double WRAP = 30000;
    public float screenBrightness;
    public boolean hideGui;
    public float fogStart;
    public float fogEnd;
    public float fogDensity;
    /** Depth at the screen centre, smoothed (centerDepthSmooth), in OpenGL's depth; 0.5 until a program reads it. */
    public float centerDepth = 0.5f;
    public float centerDepthHalfLife = 1f;
    private boolean centerSeeded;
    public int fogShape;
    public float health = 1, maxHealth = 20, air = 1, maxAir = 300, hunger = 1, maxHunger = 20, armor = 0, maxArmor = 50;
    public boolean sneaking, sprinting, hurt, invisible, burning, onGround, firstPerson = true, spectator, riding, swimming, inWater;
    public boolean hasCeiling, hasSkylight = true;
    public float ambientLight;
    public int bedrockLevel, heightLimit = 384, logicalHeight = 384;
    /** 0 none, 1 other, 2 ender dragon, 3 wither, 4 raid. */
    public int bossBattle;
    public int biome = -1;
    public int biomeCategory;
    public int precipitation;
    public float temperature = 0.8f;
    public float rainfall = 0.4f;
    /** Biome ids (registry ids) by upper case path, for the BIOME_ constants of custom uniforms. */
    public final Map<String, Integer> biomeIds = new HashMap<>();
    private Object biomeRegistry;
    public float sunPathRotation;
    public float shadowDistance = 160f;
    public float shadowIntervalSize = 2f;
    /**
     * Optional (debug): the shadow camera turns in steps of this many degrees of shadowAngle. 0 (default): exactly the
     * convention packs expect.
     */
    public float shadowStepDegrees = Float.parseFloat(System.getProperty("antimatter_shaders.shadowStep", "0"));
    /** Changes whenever the shadow camera turns. */
    public long shadowTurn;
    /** shadowAngle as the shadow camera uses it (stepped when {@link #shadowStepDegrees} is set). */
    private float shadowCameraAngle;
    /**
     * The shadow map the matrices are for, when it is not the camera's own: its camera angle and interval cell (NaN
     * angle: follow the camera). A map spread over several frames is read while the next one is drawn, so readers get
     * the matrices of the map they bind and the shadow programs those of the map they draw ({@link #pinShadow}).
     */
    private float pinAngle = Float.NaN;
    private double pinX, pinY, pinZ;
    /** Runs first in {@link #update} (a shadow map spread over frames is swapped in there, before anything reads it). */
    public Runnable onUpdate;
    /** The shadow projection's depth range in its own view space (published OptiFine convention, Iris probe). */
    public static final float SHADOW_NEAR = -100.05f;
    public static final float SHADOW_FAR = 156f;
    private float shadowNear = SHADOW_NEAR, shadowFar = SHADOW_FAR, shadowFov;
    private boolean endFlashShadows;
    /** The camera snapped to shadowIntervalSize, in the world: the shadow map's content in its own space only changes with this. */
    public double shadowCellX, shadowCellY, shadowCellZ;
    private final Matrix4f scratch = new Matrix4f();
    private final Vector4f scratch4 = new Vector4f();
    /**
     * The time base of the smoothed uniforms (wetness, eyeBrightnessSmooth, centerDepthSmooth): their half-lives are
     * counted at 10 per second, not at the game's 20 ticks, as Iris has them. Measured on Iris: after about 62 s of rain
     * wetness reads 0.496 with wetnessHalflife 600, which is a 60 s half-life (at 20 per second it would read 0.746).
     */
    public static final float SMOOTH_TICKS_PER_SECOND = 10f;
    public float wetnessHalfLife = 600f;
    public float drynessHalfLife = 200f;
    public float eyeBrightnessHalfLife = 10f;

    /** The values are of a world (set by {@link #update}): before that nothing may ease from them, smooth() starts at the first value it sees. */
    public boolean seen;
    private long lastNanos;
    private final long startNanos = System.nanoTime();

    /** The pack's own settings of these values. */
    public void settings(PackInfo pack) {
        sunPathRotation = pack.sunPathRotation;
        shadowDistance = pack.shadow.distance;
        shadowIntervalSize = pack.shadow.interval;
        shadowNear = pack.shadow.near;
        shadowFar = pack.shadow.far;
        shadowFov = pack.shadow.fov;
        endFlashShadows = pack.endFlashShadows;
        oldHandLight = pack.oldHandLight;
        wetnessHalfLife = number(pack, "wetnessHalflife", 600f);
        drynessHalfLife = number(pack, "drynessHalflife", 200f);
        eyeBrightnessHalfLife = number(pack, "eyeBrightnessHalflife", 10f);
        centerDepthHalfLife = number(pack, "centerDepthHalflife", 1f);
    }

    private static float number(PackInfo pack, String name, float fallback) {
        String v = pack.consts.get(name);
        try {
            return v == null ? fallback : (float) Cpp.number(v.trim());
        } catch (RuntimeException e) {
            return fallback;
        }
    }

    /** The newest depth read back at the centre of the screen (OpenGL's, 0 near), once a frame: eases {@link #centerDepth} toward it. */
    public void centerDepth(float depth) {
        centerDepth = centerSeeded ? smooth(centerDepth, depth, frameTime * SMOOTH_TICKS_PER_SECOND, centerDepthHalfLife) : depth;
        centerSeeded = true;
    }

    // ---------------------------------------------------------------- the two depth conventions

    /**
     * OpenGL's projection from the one the game draws with: the same picture, near plane at -1 and far plane at 1.
     * {@code zeroToOne}: the game's clip space ends at 0 and 1 (Vulkan), not at -1 and 1 (OpenGL). x, y and w stay as they are.
     */
    public static Matrix4f packProjection(Matrix4fc game, boolean zeroToOne, Matrix4f dest) {
        dest.set(game);
        // the game's z is n = 1 (near) to 0 (far) times w, or w to -w; the pack's is w - 2 z, or -z
        if (zeroToOne) return dest.m02(dest.m03() - 2f * dest.m02()).m12(dest.m13() - 2f * dest.m12()).m22(dest.m23() - 2f * dest.m22()).m32(dest.m33() - 2f * dest.m32());
        return dest.m02(-dest.m02()).m12(-dest.m12()).m22(-dest.m22()).m32(-dest.m32());
    }

    /** The other way: a projection in OpenGL's convention (a shadow map's) as this device draws it with reversed depth. */
    public static Matrix4f deviceProjection(Matrix4fc pack, boolean zeroToOne, Matrix4f dest) {
        dest.set(pack);
        if (zeroToOne) return dest.m02(.5f * (dest.m03() - dest.m02())).m12(.5f * (dest.m13() - dest.m12())).m22(.5f * (dest.m23() - dest.m22())).m32(.5f * (dest.m33() - dest.m32()));
        return dest.m02(-dest.m02()).m12(-dest.m12()).m22(-dest.m22()).m32(-dest.m32());
    }

    // ---------------------------------------------------------------- a frame

    /**
     * Before the world is drawn. {@code view}: the camera's rotation, after the bobbing; {@code game}: the projection the
     * game draws the world with, without the bobbing; {@code zeroToOne}: see {@link #packProjection}.
     */
    public void update(Camera cam, Matrix4fc view, Matrix4fc game, boolean zeroToOne, FogData fog, float partialTick) {
        Runnable hook = onUpdate;
        if (hook != null) {
            hook.run();
        }
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        long now = System.nanoTime();
        frameTime = lastNanos == 0 ? 0f : Math.min(1f, (now - lastNanos) / 1e9f);
        lastNanos = now;
        frameTimeCounter = (float) (((now - startNanos) / 1e9) % 3600.0);
        frameCounter = (frameCounter + 1) % 720720;

        prevModelView.set(modelView);
        prevProjection.set(steady);
        prevCamX = camX;
        prevCamY = camY;
        prevCamZ = camZ;
        modelView.set(view);
        modelView.invert(modelViewInv);
        // the main target's size, which the pack's buffers follow (the window's can differ for a frame or be clamped)
        int fw = mc.gameRenderer.mainRenderTarget().width, fh = mc.gameRenderer.mainRenderTarget().height;
        width = scale < 1 ? rip.antimatter.shaders.pack.SmallPicture.side(fw, scale) : fw;
        height = scale < 1 ? rip.antimatter.shaders.pack.SmallPicture.side(fh, scale) : fh;
        if (moving) {
            rip.antimatter.shaders.glsl.Rebuild.step(frameCounter, 1 / scale, step);
            stepX = step[0];
            stepY = step[1];
        }
        moved(prevProjection); // by the same as this frame: what stands still has not moved, neither for what a pack collects over frames nor for its motion blur
        packProjection(game, zeroToOne, steady);
        steady.invert(steadyInv);
        moved(projection.set(steady));
        projection.invert(projectionInv);
        dhPrevProjection.set(dhProjection);
        dhNear = dhFar = 0.01f;
        dhProjection.set(steady);
        dhProjectionInv.set(steadyInv);

        Vec3 p = cam.position();
        camX = p.x;
        camY = p.y;
        camZ = p.z;
        double ox = (long) (p.x / WRAP) * WRAP, oz = (long) (p.z / WRAP) * WRAP;
        if (Math.abs(p.x - originX) > WRAP + 1000 || Math.abs(p.z - originZ) > WRAP + 1000 || originX == 0 && originZ == 0) {
            originX = ox;
            originZ = oz;
        }
        camera.set((float) (p.x - originX), (float) p.y, (float) (p.z - originZ));
        prevCamera.set((float) (prevCamX - originX), (float) prevCamY, (float) (prevCamZ - originZ));
        eyeAltitude = (float) p.y;
        far = mc.options.getEffectiveRenderDistance() * 16;
        dhRenderDistance = mc.options.getEffectiveRenderDistance();
        hideGui = mc.gui.hud.isHidden();
        screenBrightness = mc.options.gamma().get().floatValue();
        firstPerson = mc.options.getCameraType().isFirstPerson();
        textureFiltering = switch (mc.options.textureFiltering().get()) {
            case NONE -> 0;
            case RGSS -> 1;
            case ANISOTROPIC -> 2;
        };

        if (level != null) world(mc, level, cam, p, fog, partialTick);
        float dt = frameTime * SMOOTH_TICKS_PER_SECOND;
        if (!eyeSeeded) {
            // the first frame starts at the value (no ramp up from black after a world join)
            eyeSeeded = true;
            eyeBlockSmooth = eyeBlock * 16f;
            eyeSkySmooth = eyeSky * 16f;
            wetness = rain;
        }
        eyeBlockSmooth = smooth(eyeBlockSmooth, eyeBlock * 16f, dt, eyeBrightnessHalfLife);
        eyeSkySmooth = smooth(eyeSkySmooth, eyeSky * 16f, dt, eyeBrightnessHalfLife);
        wetness = smooth(wetness, rain, dt, rain > wetness ? wetnessHalfLife : drynessHalfLife);
        if (mc.player != null) player(mc, mc.player, partialTick);
        shadowMatrices();
        seen = level != null && mc.player != null;
    }

    private void world(Minecraft mc, ClientLevel level, Camera cam, Vec3 p, FogData fog, float partialTick) {
        DimensionType dim = level.dimensionType();
        EnvironmentAttributeProbe env = cam.attributeProbe();
        boolean sky = dim.skybox() == DimensionType.Skybox.OVERWORLD;
        // The sun's angle moves once a tick, as it always did: a shadow map stays valid for all frames of a tick. The game
        // turns its own sun a hundredth of a degree further between two ticks, which nobody can see. Places without a day
        // stand still: midnight under a ceiling (the Nether), noon elsewhere (the End).
        float celestial = sky ? Mth.positiveModulo(env.getValue(EnvironmentAttributes.SUN_ANGLE, 1f) / 360f, 1f) : dim.hasCeiling() ? 0.5f : 0f;
        sunAngle = celestial < 0.75f ? celestial + 0.25f : celestial - 0.75f;
        shadowAngle = sunAngle > 0.5f ? sunAngle - 0.5f : sunAngle;
        long day = sky && dim.defaultClock().isPresent() ? level.getDefaultClockTime() : level.getOverworldClockTime();
        worldTime = (int) Math.floorMod(day, 24000L);
        worldDay = (int) Math.floorDiv(day, 24000L);
        moonPhase = sky ? env.getValue(EnvironmentAttributes.MOON_PHASE, 1f).index() : (int) Math.floorMod(Math.floorDiv(day, 24000L), 8L);
        rain = level.getRainLevel(partialTick);
        thunder = level.getThunderLevel(partialTick);
        Vector3fc c = env.getValue(EnvironmentAttributes.SKY_COLOR, partialTick);
        skyColor.set(c);
        celestial(celestial);
        shadowAngleStep();
        endFlash(mc, level, partialTick);
        lightning(level, partialTick);
        hasCeiling = dim.hasCeiling();
        hasSkylight = dim.hasSkyLight();
        ambientLight = dim.ambientLight();
        cloudHeight = env.getValue(EnvironmentAttributes.CLOUD_COLOR, partialTick).w() > 0f ? (float) Math.floor(env.getValue(EnvironmentAttributes.CLOUD_HEIGHT, partialTick)) : Float.NaN;
        cloudTime = (level.getGameTime() % (256 * 400) + partialTick) * 0.03f; // begins again when the 256 cells of the game's clouds have gone by, as the game counts it
        bedrockLevel = dim.minY();
        heightLimit = dim.height();
        logicalHeight = dim.logicalHeight();
        FogType fluid = cam.getFluidInCamera();
        eyeInWater = fluid == FogType.WATER ? 1 : fluid == FogType.LAVA ? 2 : fluid == FogType.POWDER_SNOW ? 3 : 0;
        fog(fog);
        // the thick fog of some places (the Nether) and boss fights
        heavyFog = net.minecraft.client.Minecraft.getInstance().gui.hud.getBossOverlay().shouldCreateWorldFog() || env.getValue(EnvironmentAttributes.FOG_END_DISTANCE, partialTick) <= 192f;
        BlockPos bp = BlockPos.containing(p);
        // eye brightness: the light at the camera entity's eyes (OptiFine and Iris read the entity, not the camera)
        Entity ce = cam.entity();
        BlockPos eb = ce != null ? BlockPos.containing(ce.getX(), ce.getEyeY(), ce.getZ()) : bp;
        eyeBlock = level.getBrightness(LightLayer.BLOCK, eb);
        eyeSky = level.getBrightness(LightLayer.SKY, eb);
        biome(level, bp);
        boss(mc);
        selected(mc, level);
    }

    /**
     * One fog for packs, which know one range: the one of the place, the weather and fluids (Iris gives this one on this
     * version). It begins at the camera, so far land pales; the other one, at the end of the render distance, is not told.
     */
    private void fog(FogData fog) {
        fogColor.set(fog.color.x, fog.color.y, fog.color.z);
        fogStart = fog.environmentalStart;
        fogEnd = fog.environmentalEnd;
        fogShape = eyeInWater == 0 ? 1 : 0;
    }

    /** GL_LINEAR while the draw has fog, else 0. */
    public int fogMode() {
        return fogOn ? 9729 : 0;
    }

    private void endFlash(Minecraft mc, ClientLevel level, float partialTick) {
        EndFlashState flash = level.endFlashState();
        prevEndFlash = endFlash;
        endFlash = flash == null || mc.options.hideLightningFlash().get() ? 0f : flash.getIntensity(partialTick);
        if (flash == null) return;
        flashX = flash.getXAngle();
        flashY = flash.getYAngle();
        Vector4f f = scratch.set(modelView).rotateY((float) Math.toRadians(180f - flashY)).rotateX((float) Math.toRadians(-90f - flashX)).transform(scratch4.set(0, 100, 0, 0));
        endFlashPosition.set(f.x, f.y, f.z);
        if (endFlashShadows && endFlash > 0f) shadowLight.set(endFlashPosition);
    }

    private void lightning(ClientLevel level, float partialTick) {
        lightning.set(0f);
        if (thunder <= 0f) return;
        double best = Double.MAX_VALUE;
        for (Entity e : level.entitiesForRendering()) {
            if (!(e instanceof LightningBolt)) continue;
            Vec3 at = e.getPosition(partialTick);
            double d = at.distanceToSqr(camX, camY, camZ);
            if (d < best) {
                best = d;
                lightning.set((float) (at.x - camX), (float) (at.y - camY), (float) (at.z - camZ), 1f);
            }
        }
    }

    private void boss(Minecraft mc) {
        bossBattle = 0;
        for (var e : mc.gui.hud.getBossOverlay().events.values()) {
            String name = e.getName().getContents() instanceof net.minecraft.network.chat.contents.TranslatableContents t ? t.getKey() : "";
            bossBattle = name.equals("entity.minecraft.ender_dragon") ? 2 : name.equals("entity.minecraft.wither") ? 3 : name.startsWith("event.minecraft.raid") ? 4 : 1;
        }
    }

    private void selected(Minecraft mc, ClientLevel level) {
        selectedBlock = 0;
        selectedBlockPos.set(-256f);
        if (ids != null && mc.hitResult instanceof net.minecraft.world.phys.BlockHitResult hit && hit.getType() == net.minecraft.world.phys.HitResult.Type.BLOCK) {
            BlockPos at = hit.getBlockPos();
            selectedBlock = Math.max(0, ids.block(level.getBlockState(at)));
            selectedBlockPos.set((float) (at.getX() + 0.5 - camX), (float) (at.getY() + 0.5 - camY), (float) (at.getZ() + 0.5 - camZ));
        }
    }

    private void player(Minecraft mc, LocalPlayer pl, float partialTick) {
        nightVision = pl.hasEffect(MobEffects.NIGHT_VISION) ? GameRenderer.nightVisionScale(pl, partialTick) : 0f;
        blindness = pl.getEffectBlendFactor(MobEffects.BLINDNESS, partialTick);
        // darkness as the game's light map computes it: the effect's blend times the accessibility scale, and the
        // pulsing light variation on top
        float scale = mc.options.darknessEffectScale().get().floatValue();
        darkness = pl.getEffectBlendFactor(MobEffects.DARKNESS, partialTick) * scale;
        darknessLight = Math.max(0f, Mth.cos((pl.tickCount - partialTick) * (float) Math.PI * 0.025f) * 0.45f * darkness) * scale;
        var main = pl.getMainHandItem();
        var off = pl.getOffhandItem();
        playerMood = pl.getCurrentMood();
        // the mood drops to 0 once the sound has played: from there on it counts as full until it really sinks
        constantMood = playerMood >= lastMood ? Math.max(playerMood, constantMood >= 1f ? 1f : 0f) : lastMood > 0.9f && playerMood < 0.1f ? 1f : playerMood;
        lastMood = playerMood;
        rightHanded = mc.options.mainHand().get() == HumanoidArm.RIGHT;
        elytraFlying = pl.isFallFlying();
        heldItemId = ids != null ? ids.item(main) : -1;
        heldItemId2 = ids != null ? ids.item(off) : -1;
        heldLight2 = Ids.lightOf(off);
        heldLight = oldHandLight ? Math.max(Ids.lightOf(main), heldLight2) : Ids.lightOf(main);
        // the player stats read -1 where the game shows no bars (creative, spectator), as Iris reports them
        boolean bars = mc.gameMode == null || mc.gameMode.getPlayerMode().isSurvival();
        health = bars ? pl.getHealth() / Math.max(1f, pl.getMaxHealth()) : -1f;
        maxHealth = bars ? pl.getMaxHealth() : -1f;
        air = bars ? pl.getAirSupply() / (float) Math.max(1, pl.getMaxAirSupply()) : -1f;
        maxAir = bars ? pl.getMaxAirSupply() : -1f;
        hunger = bars ? pl.getFoodData().getFoodLevel() / 20f : -1f;
        maxHunger = bars ? 20f : -1f;
        armor = bars ? pl.getArmorValue() / 50f : -1f;
        maxArmor = 50f;
        // fog density as the pre-1.17 fixed function fog had it (the packs written for it read it): exponential
        // water fog 0.05, less with water vision (a bit more in swamps), lava 2
        if (eyeInWater == 1) {
            float wv = pl.getWaterVision();
            fogDensity = Math.max(0f, 0.05f - wv * wv * 0.03f + (biomeCategory == 14 ? 0.005f : 0f));
        } else {
            fogDensity = eyeInWater == 2 ? 2f : 0f;
        }
        sneaking = pl.isShiftKeyDown();
        sprinting = pl.isSprinting();
        hurt = pl.hurtTime > 0;
        invisible = pl.isInvisible();
        burning = pl.isOnFire();
        onGround = pl.onGround();
        spectator = pl.isSpectator();
        swimming = pl.isVisuallySwimming();
        inWater = pl.isInWater();
        Entity ride = pl.getVehicle();
        riding = ride != null;
        vehicleId = ride == null ? ids == null ? 0 : -1 : ids == null ? 0 : ids.entity(ride);
        vehicleInWater = ride != null && ride.isInWater();
        vehicleLook.set(0f);
        vehicle.set(0f);
        if (ride != null) {
            Vec3 to = ride.getViewVector(partialTick), at = ride.getPosition(partialTick);
            vehicleLook.set((float) to.x, (float) to.y, (float) to.z);
            vehicle.set((float) (camX - at.x), (float) (camY - at.y), (float) (camZ - at.z));
        }
        Vec3 e = pl.getEyePosition(partialTick);
        eye.set((float) (e.x - originX), (float) e.y, (float) (e.z - originZ));
        Vec3 head = pl.getViewVector(partialTick);
        look.set((float) head.x, (float) head.y, (float) head.z);
    }

    /** The biome at the camera: registry id, precipitation, temperature, downfall, and a category from its tags. */
    private void biome(ClientLevel level, BlockPos bp) {
        Registry<Biome> reg = level.registryAccess().lookupOrThrow(Registries.BIOME);
        if (biomeRegistry != reg) {
            biomeRegistry = reg;
            biomeIds.clear();
            for (var e : reg.entrySet()) {
                biomeIds.put(e.getKey().identifier().getPath().toUpperCase(Locale.ROOT), reg.getId(e.getValue()));
            }
        }
        Holder<Biome> holder = level.getBiome(bp);
        Biome b = holder.value();
        biome = reg.getId(b);
        Biome.Precipitation p = b.getPrecipitationAt(bp, level.getSeaLevel());
        precipitation = p == Biome.Precipitation.RAIN ? 1 : p == Biome.Precipitation.SNOW ? 2 : 0;
        temperature = b.getBaseTemperature();
        rainfall = ((Downfall) (Object) b).antimatterShaders$downfall();
        biomeCategory = category(holder);
    }

    /** OptiFine's legacy biome categories (CAT_ constants), from the biome's tags and name. */
    private static int category(Holder<Biome> h) {
        if (h.is(BiomeTags.IS_NETHER)) return 16;
        if (h.is(BiomeTags.IS_END)) return 8;
        if (h.is(BiomeTags.IS_OCEAN)) return 11;
        if (h.is(BiomeTags.IS_RIVER)) return 13;
        if (h.is(BiomeTags.IS_BEACH)) return 9;
        if (h.is(BiomeTags.IS_JUNGLE)) return 3;
        if (h.is(BiomeTags.IS_BADLANDS)) return 4;
        if (h.is(BiomeTags.IS_SAVANNA)) return 6;
        if (h.is(BiomeTags.IS_TAIGA)) return 1;
        if (h.is(BiomeTags.IS_MOUNTAIN) || h.is(BiomeTags.IS_HILL)) return 2;
        if (h.is(BiomeTags.IS_FOREST)) return 10;
        String path = h.unwrapKey().map(k -> k.identifier().getPath()).orElse("");
        if (h.is(BiomeTags.HAS_SWAMP_HUT) || path.contains("swamp")) return 14;
        if (path.contains("mushroom")) return 15;
        if (path.contains("desert")) return 12;
        if (path.contains("snow") || path.contains("ice") || path.contains("frozen")) return 7;
        return path.contains("plains") || path.contains("meadow") ? 5 : 0;
    }

    private static float smooth(float cur, float target, float dtTicks, float halfLifeTicks) {
        if (halfLifeTicks <= 0) {
            return target;
        }
        float k = (float) Math.pow(0.5, dtTicks / halfLifeTicks);
        return target + (cur - target) * k;
    }

    // ---------------------------------------------------------------- sun, moon and the shadow camera

    /**
     * Sun and moon in eye space: (0, 100, 0) and (0, -100, 0) turned the way the game turns the sky (90 degrees about Y,
     * the pack's sunPathRotation about Z, the time of day about X), then by the camera.
     */
    private void celestial(float celestial) {
        Matrix4f sky = scratch.set(modelView)
                .rotateY((float) Math.toRadians(-90))
                .rotateZ((float) Math.toRadians(sunPathRotation))
                .rotateX(celestial * (float) (Math.PI * 2));
        Vector4f s = sky.transform(scratch4.set(0, 100, 0, 0));
        sun.set(s.x, s.y, s.z);
        moon.set(-s.x, -s.y, -s.z);
        shadowLight.set(sunAngle <= 0.5f ? sun : moon);
        Vector4f u = modelView.transform(scratch4.set(0, 100, 0, 0));
        up.set(u.x, u.y, u.z);
    }

    /** The angle the shadow camera turns by: shadowAngle, or stepped (debug option). */
    private void shadowAngleStep() {
        float step = shadowStepDegrees / 360f;
        if (step > 0) {
            long index = Math.round(shadowAngle / step);
            shadowCameraAngle = index * step;
            shadowTurn = index * 2 + (sunAngle > 0.5f ? 1 : 0);
        } else {
            shadowCameraAngle = shadowAngle;
            shadowTurn = Float.floatToIntBits(shadowAngle) * 2L + (sunAngle > 0.5f ? 1 : 0);
        }
    }

    /** The shadow camera's angle this frame (stepped when {@link #shadowStepDegrees} is set). */
    public float shadowCameraAngle() {
        return shadowCameraAngle;
    }

    /**
     * The shadow matrices from now on are those of a map drawn at this camera angle and interval cell (for the camera
     * where it is now): {@code R(angle) * T(camera - cell - interval / 2)}, the same as the camera's own while it is in
     * that cell at that angle.
     */
    public void pinShadow(float angle, double cellX, double cellY, double cellZ) {
        pinAngle = angle;
        pinX = cellX;
        pinY = cellY;
        pinZ = cellZ;
        shadowMatrices();
    }

    /** The shadow matrices follow the camera again. */
    public void unpinShadow() {
        if (!Float.isNaN(pinAngle)) {
            pinAngle = Float.NaN;
            shadowMatrices();
        }
    }

    /**
     * The shadow camera, in the convention packs are written for (OptiFine's, as Iris reproduces it; fitted to the
     * parity probe's Iris values to float precision at noon, sunset and midnight, with sunPathRotation 0 and 30,
     * shadowIntervalSize 2 and 3, shadowDistance 160 and 100):
     * <pre>
     *   shadowModelView  = Rx(90) * Rz(90 - 360 * shadowAngle) * Rx(sunPathRotation) * T(cam % interval - interval / 2)
     *   shadowProjection = ortho(-shadowDistance, shadowDistance, -shadowDistance, shadowDistance, -100.05, 156)
     * </pre>
     * {@code %} is the remainder with the dividend's sign, per axis, of the float camera position (cameraPosition). The
     * camera sits at the centre of its interval cell
     * (the world slides under it in whole steps, so shadow texels do not swim); depth runs from 100.05 blocks toward
     * the light to 156 blocks away from it, whatever the shadow distance.
     */
    private void shadowMatrices() {
        float interval = Math.max(0.0001f, shadowIntervalSize);
        // from the camera as packs see it (cameraPosition, float): the probe's Iris values follow the float position
        double cx = camera.x;
        double cy = camera.y;
        double cz = camera.z;
        double rx = cx % interval;
        double ry = cy % interval;
        double rz = cz % interval;
        shadowCellX = originX + cx - rx;
        shadowCellY = cy - ry;
        shadowCellZ = originZ + cz - rz;
        float half = interval / 2f;
        float angle = shadowCameraAngle;
        if (!Float.isNaN(pinAngle)) {
            angle = pinAngle;
            rx = cx + originX - pinX;
            ry = cy - pinY;
            rz = cz + originZ - pinZ;
        }
        shadowModelView.identity().rotateX((float) Math.toRadians(90));
        // endFlashShadows: the light comes from the End's flash. Its own turn, undone; the sun's otherwise
        if (endFlashShadows && endFlash > 0f) shadowModelView.rotateX((float) Math.toRadians(90f + flashX)).rotateY((float) Math.toRadians(flashY - 180f));
        else shadowModelView.rotateZ((float) Math.toRadians(90.0 - 360.0 * angle)).rotateX((float) Math.toRadians(sunPathRotation));
        shadowModelView.translate((float) rx - half, (float) ry - half, (float) rz - half);
        shadowModelView.invert(shadowModelViewInv);
        float d = shadowDistance;
        if (shadowFov > 0f) shadowProjection.setPerspective((float) Math.toRadians(shadowFov), 1f, 0.05f, 256f);
        else shadowProjection.setOrtho(-d, d, -d, d, shadowNear, shadowFar);
        shadowProjection.invert(shadowProjectionInv);
    }
}
