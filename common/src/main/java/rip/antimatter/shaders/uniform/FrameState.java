package rip.antimatter.shaders.uniform;

import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.material.FogType;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;

/**
 * Everything the built-in uniforms read, computed once per frame at the start of the level render (published
 * shaders.txt and ShaderDoc semantics). Render thread only.
 */
public final class FrameState {
    public final Matrix4f modelView = new Matrix4f();
    public final Matrix4f modelViewInv = new Matrix4f();
    public final Matrix4f prevModelView = new Matrix4f().zero();
    /** As on 26.x: the pack's picture is made at this part of the full size and moved by a part of a pixel ({@link rip.antimatter.shaders.glsl.Rebuild}). 1: neither. */
    public float scale = 1;
    public float stepX, stepY;
    public boolean pastKnown;
    public final Matrix4f again = new Matrix4f(), back = new Matrix4f(), then = new Matrix4f();
    public int movers;
    /** {@link #projection} without that movement: the world is drawn with it, the viewport is what moves. */
    public final Matrix4f steady = new Matrix4f(), steadyInv = new Matrix4f();
    private final float[] step = new float[2];
    private final org.joml.Matrix4d last = new org.joml.Matrix4d();
    private double lastX, lastY, lastZ;

    private void moved(Matrix4f p) {
        float x = 2 * stepX / width, y = 2 * stepY / height;
        p.m00(p.m00() + x * p.m03()).m10(p.m10() + x * p.m13()).m20(p.m20() + x * p.m23()).m30(p.m30() + x * p.m33())
                .m01(p.m01() + y * p.m03()).m11(p.m11() + y * p.m13()).m21(p.m21() + y * p.m23()).m31(p.m31() + y * p.m33());
    }

    /** After {@link #update}, when the size of the pack's picture is known: this frame's movement, and where a point was in the last frame. */
    public void small(float scale, boolean known) {
        this.scale = scale;
        prevProjection.set(steady);
        steady.set(projection);
        steadyInv.set(projectionInv);
        rip.antimatter.shaders.glsl.Rebuild.step(frameCounter, 1 / scale, step);
        stepX = step[0];
        stepY = step[1];
        moved(projection);
        moved(prevProjection); // by the same: what stands still has not moved, neither for what a pack collects over frames nor for its motion blur
        projection.invert(projectionInv);
        org.joml.Matrix4d now = new org.joml.Matrix4d(steady).mul(new org.joml.Matrix4d(modelView)), inverse = now.invert(new org.joml.Matrix4d());
        double dx = camX - lastX, dy = camY - lastY, dz = camZ - lastZ;
        pastKnown = known && dx * dx + dy * dy + dz * dz < 64 * 64;
        back.set(inverse);
        then.set(last);
        again.set(last.translate(dx, dy, dz).mul(inverse));
        last.set(now);
        lastX = camX;
        lastY = camY;
        lastZ = camZ;
    }

    public final Matrix4f projection = new Matrix4f();
    public final Matrix4f projectionInv = new Matrix4f();
    public final Matrix4f prevProjection = new Matrix4f().zero();
    public final Matrix4f shadowModelView = new Matrix4f();
    public final Matrix4f shadowModelViewInv = new Matrix4f();
    public final Matrix4f shadowProjection = new Matrix4f();
    public final Matrix4f shadowProjectionInv = new Matrix4f();
    /**
     * Distant Horizons: its projection this frame and last frame, its clip planes and render distance in blocks
     * (Iris's dhProjection, dhNearPlane, dhFarPlane, dhRenderDistance). Without DH: the main projection.
     */
    public final Matrix4f dhProjection = new Matrix4f();
    public final Matrix4f dhProjectionInv = new Matrix4f();
    public final Matrix4f dhPrevProjection = new Matrix4f().zero();
    public float dhNear = 0.05f, dhFar = 128f;
    public int dhRenderDistance;
    public boolean dhFogLinked;
    public boolean dhLayerReady;

    /** Keep the near projection and every depth conversion on the original far plane. */
    public float viewRange() {
        return dhLayerReady && eyeInWater == 0 && !heavyFog && blindness <= 0 && darkness <= 0
                ? Math.max(far, dhRenderDistance) : far;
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
    public final Vector3f look = new Vector3f();
    public final Vector3f eye = new Vector3f();

    public float near = 0.05f;
    public float far = 128f;
    /** 26.x: see there. This version brings a smaller picture up with the core's own pass. */
    public float lobe;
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
    /** The pack's ids (block, item, entity), set by the pipeline. */
    public rip.antimatter.shaders.render.Ids ids;
    /** The colours of placed lamps, for a pack that has any, or null. */
    public rip.antimatter.shaders.lamps.PlacedLamps lamps;
    public int heldItemId = -1, heldItemId2 = -1, heldLight, heldLight2;
    /**
     * Per draw (dynamic uniforms): the entity, block entity and item being drawn, -1 when none. Set by the draw hooks
     * of entity, block entity and item rendering; read when a program's uniforms are uploaded.
     */
    public int entityId = -1, blockEntityId = -1, currentItemId = 0;
    /** The render stage being drawn (MC_RENDER_STAGE_* numbers of the standard macros), per draw. */
    public int renderStage;
    /** The player's cave mood (0 to 1). */
    public float playerMood;
    /** The dimension's cloud height (NaN where it has no clouds). */
    public float cloudHeight = 192f, cloudTime;
    private boolean eyeSeeded;
    public float screenBrightness;
    public boolean hideGui;
    public float fogStart;
    public float fogEnd;
    public float fogDensity;
    /** Depth at the screen centre, smoothed (centerDepthSmooth); 0.5 until a program reads it. */
    public float centerDepth = 0.5f;
    public int fogShape;
    public float health = 1, maxHealth = 20, air = 1, maxAir = 300, hunger = 1, maxHunger = 20, armor = 0, maxArmor = 20;
    public boolean sneaking, sprinting, hurt, invisible, burning, onGround, firstPerson = true, spectator;
    public boolean hasCeiling, hasSkylight = true;
    public float ambientLight;
    public int bedrockLevel, heightLimit = 384, logicalHeight = 384;
    public int biome = -1;
    public int biomeCategory;
    public int precipitation;
    public float temperature = 0.8f;
    public float rainfall = 0.4f;
    /** Biome ids (registry ids) by upper case path, for the BIOME_ constants of custom uniforms. */
    public final java.util.Map<String, Integer> biomeIds = new java.util.HashMap<>();
    private Object biomeRegistry;
    public float sunPathRotation;
    public float shadowDistance = 160f;
    /** How far entities cast shadows (entityShadowDistanceMul). */
    public float entityShadowDistance = 160f;
    public float shadowIntervalSize = 2f;
    /**
     * Optional (debug): the shadow camera turns in steps of this many degrees of shadowAngle. 0 (default): exactly the
     * convention packs expect. The sun's angle only moves once per game tick (vanilla's time of day has no partial
     * tick), so even exact matrices change at most 20 times a second while time runs, and not at all while it stands.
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
    /** The camera snapped to shadowIntervalSize: the shadow map's content in its own space only changes with this. */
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

    private long lastNanos;
    private final long startNanos = System.nanoTime();

    /** At the head of the level render: camera, matrices and world facts for this frame. */
    public void update(Camera cam, Matrix4f view, Matrix4f proj, float partialTick) {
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
        prevProjection.set(projection);
        prevCamera.set(camera);
        prevCamX = camX;
        prevCamY = camY;
        prevCamZ = camZ;
        modelView.set(view);
        modelView.invert(modelViewInv);
        projection.set(proj);
        projection.invert(projectionInv);

        Vec3 p = cam.getPosition();
        camX = p.x;
        camY = p.y;
        camZ = p.z;
        camera.set((float) p.x, (float) p.y, (float) p.z);
        eyeAltitude = (float) p.y;
        // the main target's size, which the pack's buffers follow (the window's can differ for a frame or be clamped)
        width = mc.getMainRenderTarget().width;
        height = mc.getMainRenderTarget().height;
        far = mc.gameRenderer.getRenderDistance();
        hideGui = mc.options.hideGui;
        screenBrightness = mc.options.gamma().get().floatValue();
        firstPerson = mc.options.getCameraType().isFirstPerson();
        look.set(cam.getLookVector());

        if (level != null) {
            float celestial = level.getTimeOfDay(partialTick);
            sunAngle = celestial < 0.75f ? celestial + 0.25f : celestial - 0.75f;
            shadowAngle = sunAngle > 0.5f ? sunAngle - 0.5f : sunAngle;
            long day = level.getDayTime();
            worldTime = (int) (day % 24000L);
            cloudTime = (level.getGameTime() % (256 * 400) + partialTick) * 0.03f; // begins again when the 256 cells of the clouds have gone by
            worldDay = (int) (day / 24000L);
            moonPhase = level.getMoonPhase();
            rain = level.getRainLevel(partialTick);
            thunder = level.getThunderLevel(partialTick);
            Vec3 sky = level.getSkyColor(p, partialTick);
            skyColor.set((float) sky.x, (float) sky.y, (float) sky.z);
            celestial(celestial);
            shadowAngleStep();
            var dim = level.dimensionType();
            hasCeiling = dim.hasCeiling();
            hasSkylight = dim.hasSkyLight();
            ambientLight = dim.ambientLight();
            cloudHeight = level.effects().getCloudHeight();
            // the thick fog of some dimensions and boss fights (vanilla's fog distance shortens for it)
            heavyFog = level.effects().isFoggyAt(net.minecraft.util.Mth.floor(p.x), net.minecraft.util.Mth.floor(p.z))
                    || mc.gui.getBossOverlay().shouldCreateWorldFog();
            bedrockLevel = dim.minY();
            heightLimit = dim.height();
            logicalHeight = dim.logicalHeight();
            FogType fluid = cam.getFluidInCamera();
            eyeInWater = fluid == FogType.WATER ? 1 : fluid == FogType.LAVA ? 2 : fluid == FogType.POWDER_SNOW ? 3 : 0;
            BlockPos bp = BlockPos.containing(p);
            // eye brightness: the light at the camera entity's eyes (OptiFine and Iris read the entity, not the camera)
            net.minecraft.world.entity.Entity ce = cam.getEntity();
            BlockPos eb = ce != null ? BlockPos.containing(ce.getX(), ce.getEyeY(), ce.getZ()) : bp;
            eyeBlock = level.getBrightness(LightLayer.BLOCK, eb);
            eyeSky = level.getBrightness(LightLayer.SKY, eb);
            biome(level, bp);
        }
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

        LocalPlayer pl = mc.player;
        if (pl != null) {
            nightVision = pl.hasEffect(MobEffects.NIGHT_VISION) ? GameRenderer.getNightVisionScale(pl, partialTick) : 0f;
            MobEffectInstance blind = pl.getEffect(MobEffects.BLINDNESS);
            blindness = blind == null ? 0f : blind.isInfiniteDuration() ? 1f : Math.min(1f, blind.getDuration() / 20f);
            // darkness as vanilla's light map computes it: the effect's blend times the accessibility scale, and the
            // pulsing light variation on top
            MobEffectInstance dark = pl.getEffect(MobEffects.DARKNESS);
            float scale = mc.options.darknessEffectScale().get().floatValue();
            float gamma = dark != null && dark.getFactorData().isPresent() ? dark.getFactorData().get().getFactor(pl, partialTick) : 0f;
            darkness = gamma * scale;
            darknessLight = Math.max(0.0f, net.minecraft.util.Mth.cos(((float) pl.tickCount - partialTick) * (float) Math.PI * 0.025f) * 0.45f * darkness) * scale;
            var main = pl.getMainHandItem();
            var off = pl.getOffhandItem();
            playerMood = pl.getCurrentMood();
            rightHanded = mc.options.mainHand().get() == net.minecraft.world.entity.HumanoidArm.RIGHT;
            elytraFlying = pl.isFallFlying();
            heldItemId = ids != null ? ids.item(main) : -1;
            heldItemId2 = ids != null ? ids.item(off) : -1;
            heldLight = rip.antimatter.shaders.render.Ids.lightOf(main);
            heldLight2 = rip.antimatter.shaders.render.Ids.lightOf(off);
            // the player stats read -1 where the game shows no bars (creative, spectator), as Iris reports them
            boolean bars = mc.gameMode == null || mc.gameMode.getPlayerMode().isSurvival();
            health = bars ? pl.getHealth() / Math.max(1f, pl.getMaxHealth()) : -1f;
            maxHealth = bars ? pl.getMaxHealth() : -1f;
            air = bars ? pl.getAirSupply() / (float) Math.max(1, pl.getMaxAirSupply()) : -1f;
            maxAir = bars ? pl.getMaxAirSupply() : -1f;
            hunger = bars ? pl.getFoodData().getFoodLevel() / 20f : -1f;
            maxHunger = bars ? 20f : -1f;
            armor = bars ? pl.getArmorValue() / 20f : -1f;
            maxArmor = bars ? 20f : -1f;
            // fog density as the pre-1.17 fixed function fog had it (the packs written for it read it): exponential
            // water fog 0.05, less with water vision (a bit more in swamps), lava 2
            if (eyeInWater == 1) {
                float wv = pl.getWaterVision();
                fogDensity = Math.max(0f, 0.05f - wv * wv * 0.03f + (biomeCategory == 14 ? 0.005f : 0f));
            } else if (eyeInWater == 2) {
                fogDensity = 2.0f;
            } else {
                fogDensity = 0f;
            }
            sneaking = pl.isShiftKeyDown();
            sprinting = pl.isSprinting();
            hurt = pl.hurtTime > 0;
            invisible = pl.isInvisible();
            burning = pl.isOnFire();
            onGround = pl.onGround();
            spectator = pl.isSpectator();
            Vec3 e = pl.getEyePosition(partialTick);
            eye.set((float) e.x, (float) e.y, (float) e.z);
        }
        shadowMatrices();
    }

    /** The biome at the camera: registry id, precipitation, temperature, downfall, and a category from its tags. */
    private void biome(ClientLevel level, BlockPos bp) {
        var reg = level.registryAccess().registryOrThrow(net.minecraft.core.registries.Registries.BIOME);
        if (biomeRegistry != reg) {
            biomeRegistry = reg;
            biomeIds.clear();
            for (var e : reg.entrySet()) {
                biomeIds.put(e.getKey().location().getPath().toUpperCase(java.util.Locale.ROOT), reg.getId(e.getValue()));
            }
        }
        var holder = level.getBiome(bp);
        var b = holder.value();
        biome = reg.getId(b);
        var p = b.getPrecipitationAt(bp);
        precipitation = p == net.minecraft.world.level.biome.Biome.Precipitation.RAIN ? 1 : p == net.minecraft.world.level.biome.Biome.Precipitation.SNOW ? 2 : 0;
        temperature = b.getBaseTemperature();
        rainfall = b.climateSettings.downfall();
        biomeCategory = category(holder);
    }

    /** OptiFine's legacy biome categories (CAT_ constants), from the biome's vanilla tags. */
    private static int category(net.minecraft.core.Holder<net.minecraft.world.level.biome.Biome> h) {
        if (h.is(net.minecraft.tags.BiomeTags.IS_NETHER)) {
            return 16;
        }
        if (h.is(net.minecraft.tags.BiomeTags.IS_END)) {
            return 8;
        }
        if (h.is(net.minecraft.tags.BiomeTags.IS_OCEAN)) {
            return 11;
        }
        if (h.is(net.minecraft.tags.BiomeTags.IS_RIVER)) {
            return 13;
        }
        if (h.is(net.minecraft.tags.BiomeTags.IS_BEACH)) {
            return 9;
        }
        if (h.is(net.minecraft.tags.BiomeTags.IS_JUNGLE)) {
            return 3;
        }
        if (h.is(net.minecraft.tags.BiomeTags.IS_BADLANDS)) {
            return 4;
        }
        if (h.is(net.minecraft.tags.BiomeTags.IS_SAVANNA)) {
            return 6;
        }
        if (h.is(net.minecraft.tags.BiomeTags.IS_TAIGA)) {
            return 1;
        }
        if (h.is(net.minecraft.tags.BiomeTags.IS_MOUNTAIN) || h.is(net.minecraft.tags.BiomeTags.IS_HILL)) {
            return 2;
        }
        if (h.is(net.minecraft.tags.BiomeTags.IS_FOREST)) {
            return 10;
        }
        if (h.is(net.minecraft.tags.BiomeTags.HAS_SWAMP_HUT) || h.is(net.minecraft.tags.BiomeTags.SPAWNS_WARM_VARIANT_FROGS) && h.unwrapKey().map(k -> k.location().getPath().contains("swamp")).orElse(false)) {
            return 14;
        }
        String path = h.unwrapKey().map(k -> k.location().getPath()).orElse("");
        if (path.contains("mushroom")) {
            return 15;
        }
        if (path.contains("desert")) {
            return 12;
        }
        if (path.contains("snow") || path.contains("ice") || path.contains("frozen")) {
            return 7;
        }
        if (path.contains("plains") || path.contains("meadow")) {
            return 5;
        }
        return 0;
    }

    private static final int[] ATLAS = new int[2];
    /** A composite, deferred or final pass is uploading its uniforms (render thread). */
    public static boolean passUpload;
    private static final int[] NONE = new int[2];

    /**
     * The size of the texture atlas bound as the albedo (shader texture 0) when it is the block atlas, else 0 by 0
     * (OptiFine: "only set when the atlas texture is bound"). Render thread.
     */
    public static int[] boundAtlasSize() {
        if (passUpload) {
            return ATLAS; // composite and final: the last atlas size a world draw saw
        }
        int bound = RenderSystem.getShaderTexture(0);
        if (bound == 0) {
            return NONE;
        }
        net.minecraft.client.renderer.texture.TextureAtlas atlas = atlasById(bound);
        if (atlas == null) {
            return NONE;
        }
        var acc = (rip.antimatter.shaders.mixin.TextureAtlasAccessor) atlas;
        ATLAS[0] = acc.antimatterShaders$width();
        ATLAS[1] = acc.antimatterShaders$height();
        return ATLAS;
    }

    private static final it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<net.minecraft.client.renderer.texture.TextureAtlas> ATLASES =
            new it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<>();
    private static int atlasesFor = -1;

    /**
     * The texture atlas with this GL id (blocks, particles, the sign, chest, banner and other sheets), or null. The
     * table is rebuilt only when the texture manager's set of textures changed size.
     */
    private static net.minecraft.client.renderer.texture.TextureAtlas atlasById(int id) {
        var all = ((rip.antimatter.shaders.mixin.TextureManagerAccessor) Minecraft.getInstance().getTextureManager()).antimatterShaders$byPath();
        if (all.size() != atlasesFor) {
            atlasesFor = all.size();
            ATLASES.clear();
            for (var t : all.values()) {
                if (t instanceof net.minecraft.client.renderer.texture.TextureAtlas a) {
                    ATLASES.put(a.getId(), a);
                }
            }
        }
        var a = ATLASES.get(id);
        if (a != null && a.getId() != id) {
            atlasesFor = -1; // an atlas got a new GL id (resource reload): look again next time
            return null;
        }
        return a;
    }


    /** Vanilla's fog for this frame, read after the level render set it up. */
    /** Vanilla's fog start right now (Float.MAX_VALUE: no fog), read at every use of a program. */
    public static float liveFogStart() {
        return RenderSystem.getShaderFogStart();
    }

    public static float liveFogEnd() {
        return RenderSystem.getShaderFogEnd();
    }

    /** GL_LINEAR while vanilla's fog is on, 0 without fog (after the world: the hand, composite and final). */
    public static int liveFogMode() {
        return RenderSystem.getShaderFogStart() >= Float.MAX_VALUE ? 0 : 9729;
    }

    /** Vanilla's fog shape (0 sphere, 1 cylinder), -1 without fog. */
    public static int liveFogShape() {
        return RenderSystem.getShaderFogStart() >= Float.MAX_VALUE ? -1 : RenderSystem.getShaderFogShape().getIndex();
    }

    public void fog() {
        float[] c = RenderSystem.getShaderFogColor();
        fogColor.set(c[0], c[1], c[2]);
        fogStart = RenderSystem.getShaderFogStart();
        fogEnd = RenderSystem.getShaderFogEnd();
        fogShape = RenderSystem.getShaderFogShape().getIndex();
    }

    private static float smooth(float cur, float target, float dtTicks, float halfLifeTicks) {
        if (halfLifeTicks <= 0) {
            return target;
        }
        float k = (float) Math.pow(0.5, dtTicks / halfLifeTicks);
        return target + (cur - target) * k;
    }

    /**
     * Sun and moon in eye space: (0, 100, 0) and (0, -100, 0) turned the way vanilla turns the sky (90 degrees about Y,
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

    private void shadowMatrices() {
        float interval = Math.max(0.0001f, shadowIntervalSize);
        // from the camera as packs see it (cameraPosition, float): the probe's Iris values follow the float position
        // (x 101.3 gives 0.300003, and a camera a hair under a cell boundary in double is on it in float)
        double cx = camera.x;
        double cy = camera.y;
        double cz = camera.z;
        double rx = cx % interval;
        double ry = cy % interval;
        double rz = cz % interval;
        shadowCellX = cx - rx;
        shadowCellY = cy - ry;
        shadowCellZ = cz - rz;
        float half = interval / 2f;
        float angle = shadowCameraAngle;
        if (!Float.isNaN(pinAngle)) {
            angle = pinAngle;
            rx = cx - pinX;
            ry = cy - pinY;
            rz = cz - pinZ;
        }
        shadowModelView.identity()
                .rotateX((float) Math.toRadians(90))
                .rotateZ((float) Math.toRadians(90.0 - 360.0 * angle))
                .rotateX((float) Math.toRadians(sunPathRotation))
                .translate((float) rx - half, (float) ry - half, (float) rz - half);
        shadowModelView.invert(shadowModelViewInv);
        float d = shadowDistance;
        shadowProjection.setOrtho(-d, d, -d, d, SHADOW_NEAR, SHADOW_FAR);
        shadowProjection.invert(shadowProjectionInv);
    }
}
