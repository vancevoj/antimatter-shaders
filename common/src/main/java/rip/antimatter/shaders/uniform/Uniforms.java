package rip.antimatter.shaders.uniform;

import rip.antimatter.shaders.glsl.Rebuild;
import rip.antimatter.shaders.pack.Expr;
import rip.antimatter.shaders.pack.ShaderPack;
import org.joml.Matrix4f;
import org.joml.Vector3f;

import java.util.HashMap;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.ToDoubleFunction;
import java.util.function.ToIntFunction;

/**
 * The uniforms a pack can read: the built-in set (published shaders.txt, ShaderDoc, Iris additions) computed from
 * {@link FrameState}, plus the pack's custom uniforms and variables evaluated once per frame. Programs upload through a
 * {@link Plan}: located once per program, then plain glUniform calls.
 */
public final class Uniforms {
    /** A value source: kind 0 float, 1 int; size 1 to 4, 9 or 16 (matrices). */
    public interface Source {
        int kind();

        int size();

        void read(FrameState s, float[] f, int[] i);
    }

    private record F(int size, java.util.function.BiConsumer<FrameState, float[]> fn) implements Source {
        public int kind() {
            return 0;
        }

        public void read(FrameState s, float[] f, int[] i) {
            fn.accept(s, f);
        }
    }

    private record I(int size, java.util.function.BiConsumer<FrameState, int[]> fn) implements Source {
        public int kind() {
            return 1;
        }

        public void read(FrameState s, float[] f, int[] i) {
            fn.accept(s, i);
        }
    }

    static final Map<String, Source> BUILTIN = new HashMap<>();

    private static void f1(String n, ToDoubleFunction<FrameState> g) {
        BUILTIN.put(n, new F(1, (s, f) -> f[0] = (float) g.applyAsDouble(s)));
    }

    private static void i1(String n, ToIntFunction<FrameState> g) {
        BUILTIN.put(n, new I(1, (s, i) -> i[0] = g.applyAsInt(s)));
    }

    private static void b1(String n, Predicate<FrameState> g) {
        BUILTIN.put(n, new I(1, (s, i) -> i[0] = g.test(s) ? 1 : 0));
    }

    private static void v3(String n, Function<FrameState, Vector3f> g) {
        BUILTIN.put(n, new F(3, (s, f) -> {
            Vector3f v = g.apply(s);
            f[0] = v.x;
            f[1] = v.y;
            f[2] = v.z;
        }));
    }

    private static void v4(String n, Function<FrameState, org.joml.Vector4f> g) {
        BUILTIN.put(n, new F(4, (s, f) -> {
            org.joml.Vector4f v = g.apply(s);
            f[0] = v.x;
            f[1] = v.y;
            f[2] = v.z;
            f[3] = v.w;
        }));
    }

    private static void m4(String n, Function<FrameState, Matrix4f> g) {
        BUILTIN.put(n, new F(16, (s, f) -> g.apply(s).get(f)));
    }

    static {
        m4("gbufferModelView", s -> s.modelView);
        m4("gbufferModelViewInverse", s -> s.modelViewInv);
        m4("gbufferPreviousModelView", s -> s.prevModelView);
        m4("gbufferProjection", s -> s.projection);
        m4("gbufferProjectionInverse", s -> s.projectionInv);
        m4("gbufferPreviousProjection", s -> s.prevProjection);
        // the full size put together from small pictures (glsl/Rebuild)
        BUILTIN.put("antimatterMove", new F(2, (s, f) -> { // for packs: by which part of the screen this frame is moved
            f[0] = s.stepX / s.width;
            f[1] = s.stepY / s.height;
        }));
        BUILTIN.put(rip.antimatter.shaders.glsl.FarWater.SIZE, new F(2, (s, f) -> {
            f[0] = s.width;
            f[1] = s.height;
        }));
        m4(Rebuild.AGAIN, s -> s.again);
        BUILTIN.put(Rebuild.STEP, new F(4, (s, f) -> {
            f[0] = s.stepX;
            f[1] = s.stepY;
            f[2] = s.pastKnown ? 1 : 0;
            f[3] = 14;
        }));
        m4(Rebuild.STILL + "gbufferProjection", s -> s.steady);
        m4(Rebuild.STILL + "gbufferProjectionInverse", s -> s.steadyInv);
        m4(Rebuild.BACK, s -> s.back);
        m4(Rebuild.THEN, s -> s.then);
        BUILTIN.put(Rebuild.LINE, new F(4, (s, f) -> {
            f[0] = s.projection.m22();
            f[1] = s.projection.m32();
            f[2] = s.movers;
            f[3] = 0;
        }));
        // every point four and a half pictures outside, at any depth
        BUILTIN.put(Rebuild.GONE, new F(16, (s, f) -> gone(f, 0)));
        BUILTIN.put(Rebuild.GONE_OWN, new F(16, (s, f) -> {
            java.util.Arrays.fill(f, 0, 16, 0);
            f[12] = f[13] = 10;
            f[14] = .1f;
            f[15] = 1;
        }));
        // outside also by the diagonal and the last column alone, up to the farthest land
        BUILTIN.put(Rebuild.GONE_PIECES, new F(16, (s, f) -> gone(f, 1e6f)));
        // the last picture enlarged a thousand times: outside everywhere but in the pixel in the middle
        BUILTIN.put(Rebuild.GONE_DIAGONAL, new F(16, (s, f) -> {
            java.util.Arrays.fill(f, 0, 16, 0);
            f[0] = f[5] = 1000;
            f[10] = f[11] = -1;
            f[14] = -.1f;
        }));
        m4("shadowModelView", s -> s.shadowModelView);
        m4("shadowModelViewInverse", s -> s.shadowModelViewInv);
        m4("shadowProjection", s -> s.shadowProjection);
        m4("shadowProjectionInverse", s -> s.shadowProjectionInv);
        // Distant Horizons (Iris's names): its projection and planes, the main ones without DH
        m4("dhProjection", s -> s.dhProjection);
        m4("dhProjectionInverse", s -> s.dhProjectionInv);
        m4("am_DhLightInverse", s -> s.dhProjectionInv);
        m4("dhPreviousProjection", s -> s.dhPrevProjection);
        f1("dhNearPlane", s -> s.dhNear);
        f1("dhFarPlane", s -> s.dhFar);
        i1("dhRenderDistance", s -> s.dhRenderDistance);
        v3("cameraPosition", s -> s.camera);
        v3("previousCameraPosition", s -> s.prevCamera);
        BUILTIN.put("cameraPositionFract", new F(3, (s, f) -> {
            f[0] = (float) (s.camX - Math.floor(s.camX));
            f[1] = (float) (s.camY - Math.floor(s.camY));
            f[2] = (float) (s.camZ - Math.floor(s.camZ));
        }));
        BUILTIN.put("cameraPositionInt", new I(3, (s, i) -> {
            i[0] = (int) Math.floor(s.camX);
            i[1] = (int) Math.floor(s.camY);
            i[2] = (int) Math.floor(s.camZ);
        }));
        BUILTIN.put("previousCameraPositionFract", new F(3, (s, f) -> {
            f[0] = (float) (s.prevCamX - Math.floor(s.prevCamX));
            f[1] = (float) (s.prevCamY - Math.floor(s.prevCamY));
            f[2] = (float) (s.prevCamZ - Math.floor(s.prevCamZ));
        }));
        BUILTIN.put("previousCameraPositionInt", new I(3, (s, i) -> {
            i[0] = (int) Math.floor(s.prevCamX);
            i[1] = (int) Math.floor(s.prevCamY);
            i[2] = (int) Math.floor(s.prevCamZ);
        }));
        b1("isRightHanded", s -> s.rightHanded);
        b1("isElytraFlying", s -> s.elytraFlying);
        b1("heavyFog", s -> s.heavyFog);
        v3("sunPosition", s -> s.sun);
        v3("moonPosition", s -> s.moon);
        v3("shadowLightPosition", s -> s.shadowLight);
        v3("upPosition", s -> s.up);
        v3("fogColor", s -> s.fogColor);
        v3("skyColor", s -> s.skyColor);
        v3("eyePosition", s -> s.eye);
        v3("playerLookVector", s -> s.look);
        v3("playerBodyVector", s -> s.look); // Iris gives the head's direction for both
        BUILTIN.put("relativeEyePosition", new F(3, (s, f) -> {
            f[0] = s.camera.x - s.eye.x;
            f[1] = s.camera.y - s.eye.y;
            f[2] = s.camera.z - s.eye.z;
        }));
        v4("entityColor", s -> s.entityColor);
        v4("lightningBoltPosition", s -> s.lightning);
        BUILTIN.put("spriteBounds", new F(4, (s, f) -> {
            f[0] = 0;
            f[1] = 0;
            f[2] = 1;
            f[3] = 1;
        }));
        f1("near", s -> s.near);
        f1("far", s -> s.far);
        f1("am_DhViewRange", FrameState::viewRange);
        f1("viewWidth", s -> s.width);
        f1("amLobe", s -> s.lobe); // our own last step of a smaller picture
        f1("viewHeight", s -> s.height);
        f1("aspectRatio", s -> s.width / Math.max(1f, s.height));
        f1("frameTime", s -> s.frameTime);
        f1("frameTimeCounter", s -> s.frameTimeCounter);
        f1("sunAngle", s -> s.sunAngle);
        f1("shadowAngle", s -> s.shadowAngle);
        f1("rainStrength", s -> s.rain);
        f1("wetness", s -> s.wetness);
        f1("thunderStrength", s -> s.thunder);
        f1("eyeAltitude", s -> s.eyeAltitude);
        f1("nightVision", s -> s.nightVision);
        f1("blindness", s -> s.blindness);
        f1("darknessFactor", s -> s.darkness);
        f1("darknessLightFactor", s -> s.darknessLight);
        f1("screenBrightness", s -> s.screenBrightness);
        f1("playerMood", s -> s.playerMood);
        f1("centerDepthSmooth", s -> s.centerDepth);
        // fog as vanilla has it set at the moment of the draw (terrain, sky, no fog after the world)
        f1("fogStart", s -> s.fogStart);
        f1("fogEnd", s -> s.fogEnd);
        f1("fogDensity", s -> s.fogDensity);
        f1("alphaTestRef", s -> 0.1);
        f1("currentPlayerHealth", s -> s.health);
        f1("maxPlayerHealth", s -> s.maxHealth);
        f1("currentPlayerAir", s -> s.air);
        f1("maxPlayerAir", s -> s.maxAir);
        f1("currentPlayerHunger", s -> s.hunger);
        f1("maxPlayerHunger", s -> s.maxHunger);
        f1("currentPlayerArmor", s -> s.armor);
        f1("maxPlayerArmor", s -> s.maxArmor);
        f1("ambientLight", s -> s.ambientLight);
        f1("cloudHeight", s -> s.cloudHeight);
        f1("cloudTime", s -> s.cloudTime);
        BUILTIN.put("heldBlockLightColor", new F(3, (s, f) -> java.util.Arrays.fill(f, 0, 3, 1f)));
        BUILTIN.put("heldBlockLightColor2", new F(3, (s, f) -> java.util.Arrays.fill(f, 0, 3, 1f)));
        f1("endFlashIntensity", s -> s.endFlash);
        f1("rainfall", s -> s.rainfall);
        f1("temperature", s -> s.temperature);
        i1("worldTime", s -> s.worldTime);
        i1("worldDay", s -> s.worldDay);
        i1("moonPhase", s -> s.moonPhase);
        i1("frameCounter", s -> s.frameCounter);
        i1("amDhClassicFog", s -> 0);
        i1("amDhKeepFog", s -> s.dhFogLinked ? 0 : 1);
        i1("isEyeInWater", s -> s.eyeInWater);
        b1("hideGUI", s -> s.hideGui);
        i1("heldItemId", s -> s.heldItemId);
        i1("heldItemId2", s -> s.heldItemId2);
        i1("heldBlockLightValue", s -> s.heldLight);
        i1("heldBlockLightValue2", s -> s.heldLight2);
        i1("entityId", s -> s.entityId);
        i1("blockEntityId", s -> s.blockEntityId);
        i1("currentRenderedItemId", s -> s.currentItemId);
        i1("fogMode", s -> s.fogMode());
        i1("fogShape", s -> s.fogShape);
        i1("renderStage", s -> s.renderStage);
        i1("bossBattle", s -> s.bossBattle);
        v3("endFlashPosition", s -> s.endFlashPosition);
        f1("previousEndFlashIntensity", s -> s.prevEndFlash);
        i1("currentSelectedBlockId", s -> s.selectedBlock);
        v3("currentSelectedBlockPos", s -> s.selectedBlockPos);
        v3("vehicleLookVector", s -> s.vehicleLook);
        v3("relativeVehiclePosition", s -> s.vehicle);
        i1("vehicleId", s -> s.vehicleId);
        b1("vehicleInWater", s -> s.vehicleInWater);
        b1("isRiding", s -> s.riding);
        b1("inSwimmingAnimation", s -> s.swimming);
        b1("feetInWater", s -> s.inWater);
        f1("constantMood", s -> s.constantMood);
        i1("textureFilteringMode", s -> s.textureFiltering);
        b1("isChangingRealtimeSetting", s -> false);
        BUILTIN.put("currentYearTime", new I(2, (s, i) -> {
            java.time.LocalDateTime t = java.time.LocalDateTime.now();
            i[0] = (t.getDayOfYear() - 1) * 86400 + t.toLocalTime().toSecondOfDay();
            i[1] = t.toLocalDate().lengthOfYear() * 86400 - i[0];
        }));
        i1("instanceId", s -> 0);
        i1("bedrockLevel", s -> s.bedrockLevel);
        i1("heightLimit", s -> s.heightLimit);
        i1("logicalHeightLimit", s -> s.logicalHeight);
        i1("biome", s -> s.biome);
        i1("biome_category", s -> s.biomeCategory);
        i1("biome_precipitation", s -> s.precipitation);
        i1("currentColorSpace", s -> 0);
        BUILTIN.put("eyeBrightness", new I(2, (s, i) -> {
            i[0] = s.eyeBlock * 16;
            i[1] = s.eyeSky * 16;
        }));
        BUILTIN.put("eyeBrightnessSmooth", new I(2, (s, i) -> {
            i[0] = Math.round(s.eyeBlockSmooth);
            i[1] = Math.round(s.eyeSkySmooth);
        }));
        // the size of the texture atlas bound as the albedo (0 when that is not an atlas): read at each use
        BUILTIN.put("atlasSize", new I(2, (s, i) -> {
            i[0] = s.atlasWidth;
            i[1] = s.atlasHeight;
        }));
        BUILTIN.put("currentDate", new I(3, (s, i) -> {
            java.time.LocalDateTime t = java.time.LocalDateTime.now();
            i[0] = t.getYear();
            i[1] = t.getMonthValue();
            i[2] = t.getDayOfMonth();
        }));
        BUILTIN.put("currentTime", new I(3, (s, i) -> {
            java.time.LocalDateTime t = java.time.LocalDateTime.now();
            i[0] = t.getHour();
            i[1] = t.getMinute();
            i[2] = t.getSecond();
        }));
        b1("is_sneaking", s -> s.sneaking);
        b1("is_sprinting", s -> s.sprinting);
        b1("is_hurt", s -> s.hurt);
        b1("is_invisible", s -> s.invisible);
        b1("is_burning", s -> s.burning);
        b1("is_on_ground", s -> s.onGround);
        b1("is_alive", s -> s.health > 0);
        b1("firstPersonCamera", s -> s.firstPerson);
        b1("isSpectator", s -> s.spectator);
        b1("hasCeiling", s -> s.hasCeiling);
        b1("hasSkylight", s -> s.hasSkylight);
    }

    // ------------------------------------------------------------------ custom uniforms and variables

    /** One destination per name, including when an earlier variable and a uniform share a name. */
    private static final class Value {
        float[] current;
        float[] scalar;
    }

    private record Assignment(Expr.Node expr, Value target, boolean integer, boolean bool) {}

    private final Assignment[] assignments;
    private final Map<String, Value> customValues = new HashMap<>();
    private final Map<String, Source> custom = new HashMap<>();
    private final FrameState state;
    private final float[] tf = new float[16];
    private final int[] ti = new int[4];

    private final ShaderPack pack;

    public Uniforms(ShaderPack pack, FrameState state) {
        this.pack = pack;
        this.state = state;
        // Keep these bindings private to this pack while the next one loads.
        if (pack.nativeFormat()) NativeFrame.install(custom);
        if (pack.nativeLighting()) {
            rip.antimatter.shaders.lamps.PlacedLamps lamps = new rip.antimatter.shaders.lamps.PlacedLamps(pack.lampColours());
            custom.put(rip.antimatter.shaders.lamps.PlacedLamps.ON, lamps);
            if (state != null) state.lamps = lamps;
        }
        assignments = new Assignment[pack.custom.size()];
        int index = 0;
        for (ShaderPack.Custom c : pack.custom) {
            String name = c.name();
            Value value = customValues.computeIfAbsent(name, k -> new Value());
            boolean integer = c.type().equals("int");
            boolean bool = c.type().equals("bool");
            if ((integer || bool) && value.scalar == null) value.scalar = new float[1];
            assignments[index++] = new Assignment(c.expr(), value, integer, bool);
            if (!c.uniform()) {
                continue;
            }
            int size = switch (c.type()) {
                case "vec2" -> 2;
                case "vec3" -> 3;
                case "vec4" -> 4;
                default -> 1;
            };
            if (integer || bool) {
                custom.put(name, new I(size, (s, i) -> {
                    float[] v = value.current;
                    for (int k = 0; k < size; k++) {
                        i[k] = v == null ? 0 : (int) v[Math.min(k, v.length - 1)];
                    }
                }));
            } else {
                custom.put(name, new F(size, (s, f) -> {
                    float[] v = value.current;
                    for (int k = 0; k < size; k++) {
                        f[k] = v == null ? 0 : v[Math.min(k, v.length - 1)];
                    }
                }));
            }
        }
    }

    /** Reused arrays of lookups and conversions (custom uniforms run every frame). */
    private final Map<String, float[]> scratch = new HashMap<>();
    private static final float[] ZERO = {0};

    private final Expr.Ctx ctx = new Expr.Ctx() {
        @Override
        public float[] lookup(String name) {
            Value value = customValues.get(name);
            // Until assigned, a forward reference can still resolve to a built-in.
            if (value != null && value.current != null) {
                return value.current;
            }
            Source s = BUILTIN.get(name);
            if (s == null) {
                return constant(name);
            }
            s.read(state, tf, ti);
            float[] out = scratch.get(name); // one array per name, reused every frame
            if (out == null || out.length != s.size()) {
                out = new float[s.size()];
                scratch.put(name, out);
            }
            for (int k = 0; k < out.length; k++) {
                out[k] = s.kind() == 0 ? tf[k] : ti[k];
            }
            return out;
        }

        @Override
        public float frameTime() {
            return state.frameTime;
        }
    };

    private record BiomeConstant(String key, float[] result) {}
    private final Map<String, BiomeConstant> biomes = new HashMap<>();

    private static final String[] CATEGORIES = {"NONE", "TAIGA", "EXTREME_HILLS", "JUNGLE", "MESA", "PLAINS", "SAVANNA", "ICY",
            "THE_END", "BEACH", "FOREST", "OCEAN", "DESERT", "RIVER", "SWAMP", "MUSHROOM", "NETHER"};

    /**
     * Named constants of custom uniform expressions: BIOME_&lt;NAME&gt; (the biome's registry id; -1 for a biome this game
     * does not have, so it never matches), CAT_&lt;NAME&gt; (legacy categories), PPT_NONE, PPT_RAIN, PPT_SNOW.
     */
    private float[] constant(String name) {
        if (name.startsWith("BIOME_")) {
            // Reuse the path but look up the ID in the current registry on every read.
            BiomeConstant c = biomes.computeIfAbsent(name, n -> new BiomeConstant(n.substring(6), new float[1]));
            Integer id = state.biomeIds.get(c.key);
            c.result[0] = id == null ? -1 : id;
            return c.result;
        }
        return scratch.computeIfAbsent(name, Uniforms::fixedConstant);
    }

    private static float[] fixedConstant(String name) {
        if (name.startsWith("CAT_")) {
            String category = name.substring(4);
            for (int k = 0; k < CATEGORIES.length; k++) {
                if (CATEGORIES[k].equals(category)) return new float[]{k};
            }
            return new float[]{-1};
        }
        return switch (name) {
            case "PPT_NONE" -> new float[]{0};
            case "PPT_RAIN" -> new float[]{1};
            case "PPT_SNOW" -> new float[]{2};
            default -> null;
        };
    }

    private final float[] repeatedPhase = new float[1];

    /** Read only the separate sample index. Leave animation time and noise counters live. */
    public int terrainPhase() {
        Value v = customValues.get("framemod8");
        if (v == null || v.current == null || v.current.length != 1) return -1;
        float phase = v.current[0];
        return phase >= 0 && phase < 8 && phase == (int) phase ? (int) phase : -1;
    }

    public void repeatTerrainPhase(int phase) {
        repeatedPhase[0] = phase;
        customValues.get("framemod8").current = repeatedPhase;
    }

    /** Evaluates the pack's variables and custom uniforms in file order (once per frame). */
    public void evaluate() {
        for (Assignment a : assignments) {
            float[] v;
            try {
                v = a.expr.eval(ctx);
            } catch (RuntimeException e) {
                v = ZERO;
            }
            if (a.integer || a.bool) {
                float[] scalar = a.target.scalar;
                scalar[0] = a.integer ? (int) v[0] : v[0] != 0 ? 1 : 0;
                v = scalar;
            }
            a.target.current = v;
        }
    }

    /** The source of a uniform name: a custom uniform first (packs may shadow built-ins), then the built-in, or null. */
    public Source find(String name) {
        if (name.startsWith(rip.antimatter.shaders.glsl.Translator.OWN)) {
            name = name.substring(rip.antimatter.shaders.glsl.Translator.OWN.length()); // the pack has a name of the game's for something of its own
        }
        if (name.startsWith(Rebuild.STILL) && !BUILTIN.containsKey(name)) return still(name.substring(Rebuild.STILL.length()));
        Source s = custom.get(name);
        return s != null ? s : BUILTIN.get(name);
    }

    // ------------------------------------------------------------------ values that do not follow the number of the frame

    /** Which of the pack's values follow it, or the size of the picture. */
    private java.util.Set<String> counted;
    private final java.util.Set<String> steps = new java.util.HashSet<>();
    /** Read again: an expression keeps its result in itself, and the ones above are this frame's values. */
    private final Map<String, Expr.Node> last = new HashMap<>();

    /** The pack's own values by name, with what they are made of ({@link Rebuild#counted}). */
    public static Map<String, String> made(ShaderPack pack) {
        Map<String, String> out = new HashMap<>();
        for (ShaderPack.Custom c : pack.custom) out.merge(c.name(), c.source(), (a, b) -> a + " " + b);
        return out;
    }

    private static final float[] MANY = {1e9f};
    private final float[] high = new float[1];

    private final Expr.Ctx standing = new Expr.Ctx() {
        @Override
        public float[] lookup(String name) {
            if (name.equals("frameCounter")) return ZERO;
            if (name.equals("viewWidth")) return MANY;
            if (name.equals("viewHeight")) {
                high[0] = MANY[0] * state.height / state.width;
                return high;
            }
            return counted.contains(name) && last.containsKey(name) ? last.get(name).eval(this) : ctx.lookup(name);
        }

        @Override
        public float frameTime() {
            return 0;
        }
    };

    private static void gone(float[] f, float last) {
        java.util.Arrays.fill(f, 0, 16, 0);
        f[8] = f[9] = -10;
        f[10] = f[11] = -1;
        f[12] = f[13] = last;
        f[14] = -.1f;
    }

    /** A value as it would be in frame 0 of a picture with very many pixels. */
    private Source still(String name) {
        if (name.equals("frameCounter")) return new I(1, (s, i) -> i[0] = 0);
        if (name.equals("viewWidth")) return new F(1, (s, f) -> f[0] = MANY[0]);
        if (name.equals("viewHeight")) return new F(1, (s, f) -> f[0] = MANY[0] * s.height / s.width);
        Source s = custom.get(name);
        if (s == null) return BUILTIN.get(name);
        if (counted == null) {
            counted = Rebuild.counted(made(pack));
            java.util.Set<String> sized = Rebuild.sized(made(pack));
            steps.addAll(counted);
            steps.retainAll(sized);
            counted.addAll(sized);
            for (ShaderPack.Custom c : pack.custom) if (counted.contains(c.name())) last.put(c.name(), Expr.parse(c.source()));
        }
        if (!counted.contains(name)) return s;
        // The movement itself: next to nothing, but not nothing. Packs add it to where a pixel lies and cut the rest off, and without it
        // rounding decides between a pixel and the one beside it (Kappa, Nostalgia).
        if (steps.contains(name) && s.kind() == 0 && s.size() <= 2) return new F(s.size(), (now, f) -> {
            f[0] = .004f / now.width;
            if (s.size() == 2) f[1] = .004f / now.height;
        });
        boolean whole = s.kind() == 1;
        Expr.Node n = last.get(name);
        return whole ? new I(s.size(), (state, i) -> {
            float[] v = standing(n);
            for (int k = 0; k < s.size(); k++) i[k] = (int) v[Math.min(k, v.length - 1)];
        }) : new F(s.size(), (state, f) -> {
            float[] v = standing(n);
            for (int k = 0; k < s.size(); k++) f[k] = v[Math.min(k, v.length - 1)];
        });
    }

    private float[] standing(Expr.Node n) {
        try {
            return n.eval(standing);
        } catch (RuntimeException e) {
            return ZERO;
        }
    }

}
