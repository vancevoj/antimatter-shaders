package rip.antimatter.shaders.render;

import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import rip.antimatter.shaders.Log;
import rip.antimatter.shaders.glsl.Translations;
import rip.antimatter.shaders.glsl.Translator;
import rip.antimatter.shaders.pack.ProgramError;
import rip.antimatter.shaders.pack.ShaderPack;
import rip.antimatter.shaders.uniform.FrameState;
import rip.antimatter.shaders.uniform.Uniforms;
import rip.antimatter.api.ShaderBridge;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.item.ItemStack;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL12C;
import org.lwjgl.opengl.GL13C;
import org.lwjgl.opengl.GL14C;
import org.lwjgl.opengl.GL20C;
import org.lwjgl.opengl.GL30C;
import org.lwjgl.system.MemoryStack;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The shadow pass: shadowtex0 (depth of everything that casts), shadowtex1 (depth before translucent terrain),
 * shadowcolor0 and 1, the shadow programs (shadow_solid, shadow_cutout, shadow_water, each falling back to shadow) and
 * the shadowcomp passes. Terrain comes from Antimatter's store through {@link ShaderBridge#drawTerrain}: its own
 * section list for the light (the shadow box and shadowDistanceRenderMul), no cave graph, no occlusion, no face skip.
 *
 * <p>Delete first: no pass at all when the pack has no shadow program or nothing reads a shadow texture; shadowtex1 and
 * each shadowcolor exist only when a live program declares them; shadowcolor gets a second texture only for
 * shadowcomp passes.
 *
 * <p>Drawn again only when what the map shows can have changed: the shadow camera turned (shadowAngle moves once
 * per game tick while time runs; {@link FrameState#shadowStepDegrees} can coarsen that), the camera crossed a
 * shadowIntervalSize cell (inside one cell the map's
 * content in its own space is the same, the matrices only slide), a section mesh inside the shadow box changed, or,
 * when a watched value changes. With Shadow Reuse off in Video Settings it is drawn in every frame. Time-only updates can wait up to two ticks under the limits in {@link #canHold}. Reuse the
 * last map. Render thread only; nothing allocates per frame.
 */
final class Shadow {
    /** Debug: draw the map every frame. */
    private static final boolean EVERY_FRAME = Boolean.getBoolean("antimatter_shaders.shadowEveryFrame");
    /** Debug: no shadow pass (the 1x1 "nothing casts" maps), to compare a pack's look with and without it. */
    private static final boolean OFF = Boolean.getBoolean("antimatter_shaders.noShadow");
    /** Debug: GPU timer and a stats line every 10 s. */
    private static final boolean STATS = Boolean.getBoolean("antimatter_shaders.shadowStats");

    /** Chunk layers of the shadow pass and the program each one asks for (all fall back to shadow). */
    private static final String[] ROLES = {"solid", "cutout_mipped", "cutout", "translucent", "tripwire"};
    private static final String[] PROGRAMS = {"shadow_solid", "shadow_cutout", "shadow_cutout", "shadow_water", "shadow_cutout"};
    private static final boolean[] TRANSLUCENT = {false, false, false, true, true};
    /** renderStage of each layer: packs find lights by it, and to them a torch is as solid as a lamp there. */
    private static final int[] STAGES = {Roles.ST_TERRAIN_SOLID, Roles.ST_TERRAIN_SOLID, Roles.ST_TERRAIN_SOLID, Roles.ST_TERRAIN_TRANSLUCENT, Roles.ST_TERRAIN_TRANSLUCENT};
    /** Alpha test of each layer when the pack sets none (alphaTest.shadow...): like the main pass's cutout layers. */
    private static final float[] ALPHA = {-1f, 0.1f, 0.1f, -1f, 0.1f};

    /**
     * Uniforms whose change the redraw rules already cover: matrices, camera, view-space directions (they turn with the
     * camera, the shadow content does not), screen, and the sun's angle (the shadow camera turns a step with it).
     */
    private static final Set<String> STATIC_UNIFORMS = Set.of("sunAngle", "shadowAngle", "gbufferModelView", "gbufferModelViewInverse", "gbufferProjection",
            "gbufferProjectionInverse", "gbufferPreviousModelView", "gbufferPreviousProjection", "shadowModelView",
            "shadowModelViewInverse", "shadowProjection", "shadowProjectionInverse", "cameraPosition", "previousCameraPosition",
            "cameraPositionInt", "cameraPositionFract", "eyePosition", "relativeEyePosition", "eyeAltitude", "sunPosition",
            "moonPosition", "shadowLightPosition", "upPosition", "playerLookVector", "playerBodyVector", "viewWidth", "viewHeight",
            "aspectRatio", "near", "far", "dhProjection", "dhProjectionInverse", "dhPreviousProjection", "bedrockLevel", "heightLimit",
            "logicalHeightLimit", "hasCeiling", "hasSkylight", "ambientLight", "atlasSize", "renderStage", "entityId", "blockEntityId",
            "currentRenderedItemId", "alphaTestRef", "fogMode", "fogShape");
    private static final Set<String> STATIC_SAMPLERS = Set.of("noisetex", "normals", "specular", "shadowtex0", "shadowtex1",
            "shadowcolor", "shadowcolor0", "shadowcolor1", "shadow", "watershadow");
    private static final Pattern DECL = Pattern.compile("\\buniform\\s+(?:\\w+\\s+)*(sampler2D|sampler2DShadow|usampler2D|isampler2D)\\s+([^;]+);");

    /** The pack's pipeline (null only in tests that scan declarations). */
    final Pipeline p;
    /** The frame values the maps are drawn for (the pipeline's). */
    final FrameState state;
    /** A shadow program exists and a live program declares a shadow texture. */
    boolean active;

    // what the pack reads
    private boolean declTex0;
    private boolean declTex1;
    private boolean declWater;
    private boolean declShadow;
    /** shadowcolor0 to 7 are only there for packs that ask for them ({@link Compute}); the others get two, as ever. */
    private static final int COLORS = 8;
    private int colors = 2;

    /** Before anything is scanned: this pack may have all of them. */
    void higherColors() {
        colors = COLORS;
    }

    private final boolean[] declColor = new boolean[COLORS];
    /**
     * The programs of the light write into images or buffers (what they find goes into voxels, lists of lights): every
     * frame needs all of them, whole, casters included.
     */
    private boolean stores = EVERY_FRAME;
    /** The whole map is drawn in every frame: the pack stores something with it, or Shadow Reuse is off in Video Settings. */
    private boolean every = EVERY_FRAME;
    private List<ShaderPack.Program> programs;

    // settings
    int resolution = 1024;
    private float renderMul = -1f;
    private boolean drawTerrain = true;
    private boolean drawTranslucent = true;
    private boolean frustum = true;
    /** shadowtex0, shadowtex1, shadowcolor0, shadowcolor1. */
    private final boolean[] nearest = new boolean[2 + COLORS];
    private final boolean[] mipmap = new boolean[2 + COLORS];
    private final boolean[] hardware = new boolean[2];
    private final int[][] colorFormat = new int[COLORS][];
    private final String[] colorFormatName = new String[COLORS];
    private final boolean[] colorClear = new boolean[COLORS];
    private final float[][] colorClearColor = new float[COLORS][];

    {
        java.util.Arrays.fill(colorFormatName, "RGBA8");
        java.util.Arrays.fill(colorClear, true);
        java.util.Arrays.fill(colorClearColor, new float[]{1f, 1f, 1f, 1f});
    }

    /** One set of shadow textures (0: not allocated). */
    private static final class Maps {
        int depth0;
        int depth1;
        final int[] colorA = new int[COLORS];
        final int[] colorB = new int[COLORS];
        final boolean[] mainIsA = new boolean[COLORS];

        {
            java.util.Arrays.fill(mainIsA, true);
        }

        final boolean[] compareOn = new boolean[2];
        int allocated;
        // One FBO per color/depth pair. These follow the textures, independent of the draw FBO cache.
        final int[] transfers = new int[2];

        int main(int k) {
            return mainIsA[k] ? colorA[k] : colorB[k];
        }

        int alt(int k) {
            return mainIsA[k] ? colorB[k] : colorA[k];
        }

        boolean owns(int tex) {
            return tex != 0 && (tex == depth0 || tex == depth1);
        }
    }

    // textures: the set readers bind and the set the pass draws into (the same set unless a map is spread over frames,
    // then the next map is drawn into the second set while readers keep the last complete one)
    private final Maps setA = new Maps();
    private Maps setB;
    ShadowTiles tiles;
    private Maps read = setA;
    private Maps draw = setA;
    // framebuffers by attachments (color0, color1, depth): a few entries, linear search
    private final int[] fboKey = new int[3 * 16];
    private final int[] fboId = new int[16];
    private int fboCount;
    private int copyRead;
    private int copyDraw;

    // programs
    /** The depth-only program used when the pack has no shadow program but reads shadow depth, else null. */
    private ShaderPack.Program builtin;
    private static final String BUILTIN_VSH = "#version 120\nvarying vec2 texcoord;\nvoid main() {\n    gl_Position = ftransform();\n"
            + "    texcoord = (gl_TextureMatrix[0] * gl_MultiTexCoord0).xy;\n}\n";
    private static final String BUILTIN_FSH = "#version 120\nuniform sampler2D tex;\nvarying vec2 texcoord;\nvoid main() {\n"
            + "    if (texture2D(tex, texcoord).a < 0.1) {\n        discard;\n    }\n}\n";
    private final PackInstance[] instances = new PackInstance[ROLES.length];
    private final boolean[] tried = new boolean[ROLES.length];
    private final Map<String, PackInstance> byProgram = new HashMap<>();
    private final List<Pipeline.Pass> comp = new ArrayList<>();
    /** The shadow programs read the clock or a buffer drawn each frame. Check for changes each game tick. */
    private boolean clock;
    private boolean timeDriven, needsEveryTick;
    /** Other values the shadow programs read (weather, player state, custom uniforms): compared once per game tick. */
    private final List<Uniforms.Source> watched = new ArrayList<>();
    private final Set<String> dynamicWhy = new HashSet<>();
    private float[] watchedNow = new float[0];
    private float[] watchedDrawn = new float[0];
    private final float[] scratchF = new float[16];
    private final int[] scratchI = new int[4];
    private long checkedTick = Long.MIN_VALUE;
    private static final Set<String> CLOCK = Set.of("frameTimeCounter", "frameTime", "frameCounter", "worldTime", "worldDay");

    // what the last map was drawn for
    private boolean valid;
    private long drawnTurn;
    /** The shadow camera angle of the map readers bind (its matrices, see {@link FrameState#pinShadow}). */
    private float drawnAngle;
    private double drawnX = Double.NaN;
    private double drawnY;
    private double drawnZ;
    private long drawnTerrain;
    private long drawnTick = Long.MIN_VALUE;
    private long drawnNs;

    long lastPublication() {
        return drawnNs;
    }

    /** Terrain changes this close to the camera (blocks, horizontally) redraw the map in the same frame. */
    private static final double NEAR_BLOCKS = 48;
    /** Farther ones (terrain loading at the edge) wait until the map is this old. */
    private static final long FAR_BATCH_NS = 250_000_000L;
    private int failedLayers;
    /** After a layer the store could not draw: the next try (frames), so a store that is off costs no clear per frame. */
    private long retryAt;

    // a map spread over frames (frame time evenness: no frame carries a whole map, see redraw)
    /** Debug: parts of the terrain per map (1: every map in one frame, as before; 0: chosen from the frame rate). */
    private static final int PARTS = Integer.getInteger("antimatter_shaders.shadowParts", 0);
    private static final int MAX_PARTS = 8;
    private static boolean partsLogged;
    /** {@link #next}: the next step of the map being drawn. */
    private static final int STEP = 9;
    /** Step of the map being drawn (-1: none). */
    private int part = -1;
    private int opaqueParts;
    private int translucentParts;
    private boolean cycleDone;
    /** A spread map is complete: it becomes the read set at the next frame start (before anything reads). */
    private boolean swapReady;
    /** The frame's shadow matrices are pinned to the read map (spread maps), not the camera's own. */
    private boolean pinned;
    private float buildAngle;
    private long buildTurn;
    private double buildX;
    private double buildY;
    private double buildZ;
    private long buildTerrain;
    private long buildTick;
    private float[] watchedBuild = new float[0];
    /** Frame interval, smoothed (decides how many frames a map is spread over). */
    private long frameNs;
    /** Average time between the starts of map redraws (camera cells, terrain), for spreading at low frame rates. */
    private long redrawGapNs;
    private long lastRedrawAt;
    private long lastFrameAt;
    private long spreadMaps;
    private long spreadSteps;
    private long lastSpreadMaps;
    private long lastSpreadSteps;

    // stats
    private long frames;
    private long redraws;
    private final long[] reasons = new long[9];
    private static final String[] REASON = {"", "first", "turn", "cell", "terrain", "values or clock", "retry", "every frame", "entities"};
    private final long[] lastReasons = new long[9];
    private long lastFrames;
    private long lastRedraws;
    private long lastCpuNs;
    private long lastRedrawCpuNs;
    private long cpuNs;
    private long statsNs;
    private long redrawCpuNs;
    private long sections;
    private rip.antimatter.present.GpuSpan gpu;

    // Live targets start with the current terrain map. Moving casters
    // (entities, the player, block entities) are drawn on top with the same matrices, so their shadows keep up
    /** Debug: casters back in the terrain map (old behaviour, a tick or more behind). */
    private static final boolean LIVE_OFF = Boolean.getBoolean("antimatter_shaders.noLiveCasters");
    private Maps live;
    /** The live targets hold this frame's casters over the current terrain map (readers bind them). */
    private boolean liveValid;
    /** A depth texture the caster framebuffers attach instead of the draw set's shadowtex0 (live shadowtex1). */
    private int fboDepthOverride;
    private int mergeProgram;
    private int mergeVao;
    private int mergeLoc = -2;
    private final rip.antimatter.present.GpuSpan gpuLive = STATS ? new rip.antimatter.present.GpuSpan() : null;
    private long liveFrames;
    private long liveCpuNs;
    private long lastLiveFrames;
    private long lastLiveCpuNs;

    /** Entities and block entities in the map (gbuffers side). */
    final ShadowEntities casters;
    /** {@link FrameState#onUpdate}: swaps in a complete spread map at the frame start. */
    private final Runnable hook = this::frameStart;

    Shadow(Pipeline p) {
        this.p = p;
        this.state = p == null ? null : p.state; // tests scan declarations without a pipeline
        this.casters = new ShadowEntities(p);
        if (state != null) {
            state.onUpdate = hook;
        }
    }

    /** The framebuffer of a shadow program's draw buffers (entity programs of {@link ShadowEntities}). */
    int entityFbo(int[] drawBuffers) {
        return fboFor(drawBuffers);
    }

    // ------------------------------------------------------------------------------------------- setup

    /** The shadow programs and shadowcomp passes this pack runs here (their directives count like any program's). */
    List<ShaderPack.Program> programs() throws IOException {
        if (programs == null) {
            programs = new ArrayList<>();
            Set<String> seen = new HashSet<>();
            for (String n : PROGRAMS) {
                ShaderPack.Program prog = p.pack.resolve(p.folder, n);
                if (prog != null && seen.add(prog.name())) {
                    programs.add(prog);
                }
            }
            if (p.compute != null) {
                programs.addAll(p.compute.drawn("shadowcomp"));
                return programs;
            }
            for (String n : p.pack.passes(p.folder, "shadowcomp")) {
                programs.add(p.pack.program(p.folder, n));
            }
        }
        return programs;
    }

    /** One live source line of any program: records the shadow textures it declares. */
    void scan(String line) {
        if (!line.contains("uniform")) {
            return;
        }
        Matcher m = DECL.matcher(line);
        while (m.find()) {
            for (String part : m.group(2).split(",")) {
                String n = part.trim();
                int b = n.indexOf('[');
                if (b >= 0) {
                    n = n.substring(0, b).trim();
                }
                switch (n) {
                    case "shadowtex0", "shadowtex0HW" -> declTex0 = true;
                    case "shadowtex1", "shadowtex1HW" -> declTex1 = true;
                    case "watershadow" -> declWater = true;
                    case "shadow" -> declShadow = true;
                    case "shadowcolor", "shadowcolor0" -> declColor[0] = true;
                    case "shadowcolor1" -> declColor[1] = true;
                    default -> {
                        int k = number(n);
                        if (k > 1 && k < colors) declColor[k] = true;
                    }
                }
            }
        }
    }

    /** N of shadowcolorN and shadowcolorimgN, else -1. */
    static int number(String name) {
        int at = name.startsWith("shadowcolorimg") ? 14 : name.startsWith("shadowcolor") ? 11 : -1;
        return at < 0 ? -1 : name.length() == at ? 0 : name.length() == at + 1 && name.charAt(at) >= '0' && name.charAt(at) < '8' ? name.charAt(at) - '0' : -1;
    }

    /** What the scan found, for tests: the declared shadow texture names in a fixed order. */
    String declared() {
        StringBuilder sb = new StringBuilder();
        if (declTex0) {
            sb.append("shadowtex0 ");
        }
        if (declTex1) {
            sb.append("shadowtex1 ");
        }
        if (declShadow) {
            sb.append("shadow ");
        }
        if (declWater) {
            sb.append("watershadow ");
        }
        if (declColor[0]) {
            sb.append("shadowcolor0 ");
        }
        if (declColor[1]) {
            sb.append("shadowcolor1 ");
        }
        return sb.toString().trim();
    }

    /** After every program was scanned: settings from the const directives and shaders.properties, shadowcomp passes. */
    void setup(Map<String, String> consts) throws IOException {
        boolean program = false;
        for (String n : PROGRAMS) {
            if (p.pack.resolve(p.folder, n) != null) {
                program = true;
                break;
            }
        }
        boolean read = declTex0 || declTex1 || declWater || declShadow || declColor[0] || declColor[1];
        if (p.compute != null) {
            declTex0 |= p.compute.info.shadow.depthRead[0]; // read by compute programs alone (Alpha Piscium)
            declTex1 |= p.compute.info.shadow.depthRead[1];
            for (int k = 0; k < colors; k++) {
                declColor[k] |= p.compute.info.shadow.colors[k].used;
                read |= declColor[k];
            }
            stores |= p.compute.light;
            read |= p.compute.light || p.compute.info.shadow.on;
        }
        // no shadow program but a live program reads shadow depth: a depth map is drawn anyway (as Iris does, measured
        // with the parity probe: 1024 px, the terrain's depth), by a built-in depth-only program
        if (!program && (declTex0 || declTex1 || declWater || declShadow)) {
            builtin = new ShaderPack.Program("shadow", p.folder, BUILTIN_VSH, null, BUILTIN_FSH);
            program = true;
        }
        active = program && read && !OFF;
        if (!active) {
            return;
        }
        int res = (int) number(consts, 1024, "shadowMapResolution");
        int max = GL11C.glGetInteger(GL11C.GL_MAX_TEXTURE_SIZE);
        resolution = Math.max(16, Math.min(Math.max(16, max), res));
        renderMul = number(consts, -1f, "shadowDistanceRenderMul");
        drawTerrain = !"false".equals(prop("shadowTerrain"));
        drawTranslucent = !"false".equals(prop("shadowTranslucent"));
        frustum = !"false".equals(prop("shadow.culling")) && (p.compute == null || !"reversed".equals(prop("shadow.culling")));
        nearest[0] = bool(consts, "shadowtex0Nearest", "shadowtexNearest", "shadow0MinMagNearest");
        nearest[1] = bool(consts, "shadowtex1Nearest", "shadowtexNearest", "shadow1MinMagNearest");
        mipmap[0] = bool(consts, "shadowtex0Mipmap", "shadowtexMipmap");
        mipmap[1] = bool(consts, "shadowtex1Mipmap", "shadowtexMipmap");
        hardware[0] = bool(consts, "shadowHardwareFiltering0", "shadowHardwareFiltering");
        hardware[1] = bool(consts, "shadowHardwareFiltering1", "shadowHardwareFiltering");
        for (int k = 0; k < colors; k++) {
            nearest[2 + k] = bool(consts, "shadowcolor" + k + "Nearest", "shadowColor" + k + "Nearest", "shadowColor" + k + "MinMagNearest");
            mipmap[2 + k] = bool(consts, "shadowcolor" + k + "Mipmap", "shadowColor" + k + "Mipmap");
            String f = consts.get("shadowcolor" + k + "Format");
            if (f == null && k == 0) {
                f = consts.get("shadowcolorFormat");
            }
            if (f != null) {
                colorFormatName[k] = f.trim();
            }
            colorFormat[k] = Targets.format(colorFormatName[k]);
            if (p.compute != null) colorFormat[k] = Targets.storable(colorFormat[k]);
            String c = consts.get("shadowcolor" + k + "Clear");
            if ("false".equals(c == null ? null : c.trim())) {
                colorClear[k] = false;
            }
            String cc = consts.get("shadowcolor" + k + "ClearColor");
            if (cc != null) {
                colorClearColor[k] = Pipeline.vec4(cc);
            }
        }
        for (ShaderPack.Program prog : programs()) {
            if (prog.name().startsWith("shadowcomp")) {
                if (p.rehearsal) {
                    p.queue(prog);
                    continue;
                }
                Pipeline.Pass pass = p.compilePass(prog);
                if (pass != null) {
                    comp.add(pass);
                }
            }
        }
        if (p.compute != null && !p.rehearsal) p.compute.arrange("shadowcomp", comp);
        // shadowcomp passes read and write shadowcolor buffers the pack may not declare elsewhere
        for (Pipeline.Pass pass : comp) {
            for (int b : pass.drawBuffers) {
                if (b >= 0 && b < colors) {
                    declColor[b] = true;
                }
            }
        }
        casters.setup();
        // Any caster set and any of depth only, one or two colors: tiles restore what the last casters touched.
        // Colors round trip exactly through the restore shader only as RGBA8.
        if (p.maxGlsl >= 330 && liveCasters() && comp.isEmpty()
                && (!declColor[0] || colorFormat[0][0] == GL11C.GL_RGBA8)
                && (!declColor[1] || colorFormat[1][0] == GL11C.GL_RGBA8)
                && ShadowCopies.canUseTerrain(false, false, mipmap)
                && ShadowTiles.compatible(p.pack, p.pack.resolve(p.folder, "shadow_entities"))
                && ShadowTiles.compatible(p.pack, p.pack.resolve(p.folder, "shadow_block"))) {
            tiles = ShadowTiles.create(p, resolution);
        }
        if (STATS) {
            gpu = new rip.antimatter.present.GpuSpan();
        }
    }

    private String prop(String key) {
        String v = p.pack.props.get(key);
        return v == null ? null : v.trim();
    }

    private static float number(Map<String, String> consts, float def, String name) {
        String v = consts.get(name);
        if (v == null) {
            return def;
        }
        try {
            return (float) rip.antimatter.shaders.pack.Cpp.number(v.trim());
        } catch (RuntimeException e) {
            return def;
        }
    }

    private static boolean bool(Map<String, String> consts, String... names) {
        for (String n : names) {
            String v = consts.get(n);
            if (v != null) {
                return "true".equals(v.trim());
            }
        }
        return false;
    }

    String describe() {
        if (!active) {
            return "no shadow pass";
        }
        StringBuilder sb = new StringBuilder("shadow ").append(resolution).append("px, distance ").append(state.shadowDistance);
        if (builtin != null) {
            sb.append(", built-in depth program (the pack has none)");
        }
        sb.append(", reads");
        if (declTex0 || declWater || declShadow) {
            sb.append(" shadowtex0");
        }
        if (usesDepth1()) {
            sb.append(" shadowtex1");
        }
        for (int k = 0; k < colors; k++) {
            if (declColor[k]) {
                sb.append(" shadowcolor").append(k).append('(').append(colorFormatName[k]).append(')');
            }
        }
        if (!comp.isEmpty()) {
            sb.append(", shadowcomp ").append(Pipeline.names(comp));
        }
        if (!drawTranslucent) {
            sb.append(", no translucent");
        }
        if (!frustum) {
            sb.append(", no frustum culling");
        }
        if (renderMul > 0) {
            sb.append(", render distance ").append(state.shadowDistance * renderMul);
        }
        sb.append(", ").append(casters.describe());
        return sb.toString();
    }

    private boolean usesDepth1() {
        return declTex1 || declShadow && declWater;
    }

    // ------------------------------------------------------------------------------------------- textures

    /** The texture a shadow depth sampler name reads. */
    int depth(String name) {
        Maps m = readers();
        ensureTextures(m);
        return switch (name) {
            case "shadowtex1", "shadowtex1HW" -> m.depth1 != 0 ? m.depth1 : m.depth0;
            case "shadow" -> declWater && m.depth1 != 0 ? m.depth1 : m.depth0;
            default -> m.depth0;
        };
    }

    /** The texture a shadowcolor sampler name reads (always the same texture: see {@link #shadowcomp}). */
    int color(String name) {
        Maps m = readers();
        ensureTextures(m);
        return m.main(Math.max(0, number(name)));
    }

    /** shadowcolorimgN and its format. */
    int image(int k) {
        Maps m = readers();
        ensureTextures(m);
        return m.main(k);
    }

    int imageFormat(int k) {
        return colorFormat[k] == null ? GL11C.GL_RGBA8 : colorFormat[k][0];
    }

    /**
     * A shadow depth texture was just bound on {@code unit} for a sampler of this kind: depth compare on for
     * sampler2DShadow, off for sampler2D (sampling either way against the other mode is undefined in GL).
     */
    void compare(int unit, int tex, boolean shadowSampler) {
        if (p.compute != null) {
            // one texture may be read both ways by one program: the way to read it belongs to the unit then
            Maps of = !active ? null : read.owns(tex) ? read : draw.owns(tex) ? draw : live != null && live.owns(tex) ? live : null;
            p.compute.sampler(unit, of == null || !shadowSampler ? -1 : tex == of.depth0 ? 0 : 1);
            return;
        }
        Maps m = read.owns(tex) ? read : draw.owns(tex) ? draw : live != null && live.owns(tex) ? live : null;
        if (!active || m == null) {
            return;
        }
        int i = tex == m.depth0 ? 0 : 1;
        if (m.compareOn[i] == shadowSampler) {
            return;
        }
        m.compareOn[i] = shadowSampler;
        int mode = shadowSampler ? GL30C.GL_COMPARE_REF_TO_TEXTURE : GL11C.GL_NONE;
        if (unit < 12) {
            GlStateManager._activeTexture(GL13C.GL_TEXTURE0 + unit);
            GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL14C.GL_TEXTURE_COMPARE_MODE, mode);
        } else {
            int a = GlStateManager._getActiveTexture();
            GL13C.glActiveTexture(GL13C.GL_TEXTURE0 + unit);
            GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL14C.GL_TEXTURE_COMPARE_MODE, mode);
            GL13C.glActiveTexture(a);
        }
    }

    private void ensureTextures(Maps m) {
        if (m.allocated == resolution && m.depth0 != 0) {
            return;
        }
        deleteTextures(m);
        int r = resolution;
        m.depth0 = depthTexture(r, nearest[0], mipmap[0]);
        if (usesDepth1()) {
            m.depth1 = depthTexture(r, nearest[1], mipmap[1]);
        }
        for (int k = 0; k < colors; k++) {
            if (declColor[k]) {
                m.colorA[k] = colorTexture(r, k);
                if (!comp.isEmpty()) {
                    m.colorB[k] = colorTexture(r, k);
                }
            }
            m.mainIsA[k] = true;
        }
        m.compareOn[0] = false;
        m.compareOn[1] = false;
        m.allocated = r;
        if (m == read) {
            valid = false;
        }
    }

    private static int filter(boolean nearest, boolean mip) {
        if (mip) {
            return nearest ? GL11C.GL_NEAREST_MIPMAP_NEAREST : GL11C.GL_LINEAR_MIPMAP_LINEAR;
        }
        return nearest ? GL11C.GL_NEAREST : GL11C.GL_LINEAR;
    }

    private static int depthTexture(int r, boolean nearest, boolean mip) {
        int t = GlStateManager._genTexture();
        GlStateManager._bindTexture(t);
        GlStateManager._texParameter(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_MIN_FILTER, filter(nearest, mip));
        GlStateManager._texParameter(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_MAG_FILTER, nearest ? GL11C.GL_NEAREST : GL11C.GL_LINEAR);
        GlStateManager._texParameter(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_WRAP_S, GL12C.GL_CLAMP_TO_EDGE);
        GlStateManager._texParameter(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_WRAP_T, GL12C.GL_CLAMP_TO_EDGE);
        GlStateManager._texParameter(GL11C.GL_TEXTURE_2D, GL14C.GL_TEXTURE_COMPARE_MODE, GL11C.GL_NONE);
        GlStateManager._texParameter(GL11C.GL_TEXTURE_2D, GL14C.GL_TEXTURE_COMPARE_FUNC, GL11C.GL_LEQUAL);
        if (!mip) {
            GlStateManager._texParameter(GL11C.GL_TEXTURE_2D, GL12C.GL_TEXTURE_MAX_LEVEL, 0);
        }
        GL11C.glTexImage2D(GL11C.GL_TEXTURE_2D, 0, GL14C.GL_DEPTH_COMPONENT24, r, r, 0, GL11C.GL_DEPTH_COMPONENT, GL11C.GL_UNSIGNED_INT,
                (java.nio.ByteBuffer) null);
        GlStateManager._bindTexture(0);
        return t;
    }

    private int colorTexture(int r, int k) {
        int[] f = colorFormat[k];
        boolean near = nearest[2 + k] || f[3] == 1;
        boolean mip = mipmap[2 + k] && f[3] == 0;
        int t = GlStateManager._genTexture();
        GlStateManager._bindTexture(t);
        GlStateManager._texParameter(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_MIN_FILTER, filter(near, mip));
        GlStateManager._texParameter(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_MAG_FILTER, near ? GL11C.GL_NEAREST : GL11C.GL_LINEAR);
        GlStateManager._texParameter(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_WRAP_S, GL12C.GL_CLAMP_TO_EDGE);
        GlStateManager._texParameter(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_WRAP_T, GL12C.GL_CLAMP_TO_EDGE);
        if (!mip) {
            GlStateManager._texParameter(GL11C.GL_TEXTURE_2D, GL12C.GL_TEXTURE_MAX_LEVEL, 0);
        }
        GL11C.glTexImage2D(GL11C.GL_TEXTURE_2D, 0, f[0], r, r, 0, f[1], f[2], (java.nio.ByteBuffer) null);
        GlStateManager._bindTexture(0);
        return t;
    }

    /** A framebuffer with these color textures (0: no attachment at that draw buffer) and depth (0: none). */
    private int fbo(int c0, int c1, int n, int depth) {
        int key0 = n == 0 ? -1 : c0;
        int key1 = n < 2 ? -1 : c1;
        for (int i = 0; i < fboCount; i++) {
            if (fboKey[3 * i] == key0 && fboKey[3 * i + 1] == key1 && fboKey[3 * i + 2] == depth) {
                return fboId[i];
            }
        }
        int id = makeFbo(c0, c1, n, depth, false);
        if (fboCount == fboId.length) {
            GlStateManager._glDeleteFramebuffers(fboId[0]); // never in practice (a handful of attachment sets)
            System.arraycopy(fboId, 1, fboId, 0, fboCount - 1);
            System.arraycopy(fboKey, 3, fboKey, 0, 3 * (fboCount - 1));
            fboCount--;
        }
        fboKey[3 * fboCount] = key0;
        fboKey[3 * fboCount + 1] = key1;
        fboKey[3 * fboCount + 2] = depth;
        fboId[fboCount++] = id;
        return id;
    }

    private static int makeFbo(int c0, int c1, int n, int depth, boolean optional) {
        return makeFbo(new int[]{c0, c1}, n, depth, optional);
    }

    private static int makeFbo(int[] cs, int n, int depth, boolean optional) {
        int id = GlStateManager.glGenFramebuffers();
        GlStateManager._glBindFramebuffer(GL30C.GL_FRAMEBUFFER, id);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            java.nio.IntBuffer db = stack.mallocInt(Math.max(1, n));
            if (n == 0) {
                db.put(GL11C.GL_NONE);
            }
            for (int i = 0; i < n; i++) {
                if (cs[i] != 0) {
                    GlStateManager._glFramebufferTexture2D(GL30C.GL_FRAMEBUFFER, GL30C.GL_COLOR_ATTACHMENT0 + i, GL11C.GL_TEXTURE_2D, cs[i], 0);
                    db.put(GL30C.GL_COLOR_ATTACHMENT0 + i);
                } else {
                    db.put(GL11C.GL_NONE);
                }
            }
            db.flip();
            GL20C.glDrawBuffers(db);
        }
        if (n == 0) {
            GL11C.glReadBuffer(GL11C.GL_NONE);
        }
        if (depth != 0) {
            GlStateManager._glFramebufferTexture2D(GL30C.GL_FRAMEBUFFER, GL30C.GL_DEPTH_ATTACHMENT, GL11C.GL_TEXTURE_2D, depth, 0);
        }
        int status = GlStateManager.glCheckFramebufferStatus(GL30C.GL_FRAMEBUFFER);
        if (status != GL30C.GL_FRAMEBUFFER_COMPLETE) {
            GlStateManager._glDeleteFramebuffers(id);
            if (optional) return -1;
            throw new IllegalStateException("shadow framebuffer incomplete 0x" + Integer.toHexString(status));
        }
        return id;
    }

    /** Framebuffers with more than two colors, by their textures. */
    private final Map<List<Integer>, Integer> many = new HashMap<>();

    private int fbo(int[] textures, int depth) {
        int n = textures.length;
        while (n > 0 && textures[n - 1] == 0) n--;
        if (n <= 2) return fbo(n > 0 ? textures[0] : 0, n > 1 ? textures[1] : 0, n, depth);
        List<Integer> key = new ArrayList<>();
        for (int i = 0; i < n; i++) key.add(textures[i]);
        key.add(depth);
        return many.computeIfAbsent(key, x -> makeFbo(textures, x.size() - 1, depth, false));
    }

    /** The framebuffer a shadow program writes: its draw buffers mapped to the main shadowcolor textures. */
    private int fboFor(int[] drawBuffers) {
        if (drawBuffers.length > 2) {
            int[] cs = new int[drawBuffers.length];
            for (int i = 0; i < cs.length; i++) cs[i] = colorAt(drawBuffers[i]);
            return fbo(cs, fboDepthOverride != 0 ? fboDepthOverride : draw.depth0);
        }
        int n = Math.min(2, drawBuffers.length);
        int c0 = n > 0 ? colorAt(drawBuffers[0]) : 0;
        int c1 = n > 1 ? colorAt(drawBuffers[1]) : 0;
        if (c0 == 0 && c1 == 0) {
            n = 0;
        }
        return fbo(c0, c1, n, fboDepthOverride != 0 ? fboDepthOverride : draw.depth0);
    }

    /** The set readers bind: the live targets while they hold this frame's casters, else the terrain map. */
    private Maps readers() {
        return liveValid && live != null ? live : read;
    }

    /** Casters are drawn live each frame (not into the cached or spread terrain map). */
    private boolean liveCasters() {
        return casters.any() && !LIVE_OFF && !every && many.isEmpty() && !higher();
    }

    /** More than two colors: there is no quicker way for moving casters then. */
    private boolean higher() {
        for (int k = 2; k < colors; k++) if (declColor[k]) return true;
        return false;
    }

    private int colorAt(int b) {
        return b >= 0 && b < colors ? draw.main(b) : 0;
    }

    // ------------------------------------------------------------------------------------------- programs

    private PackInstance instance(int i) {
        if (tried[i]) {
            return instances[i];
        }
        tried[i] = true;
        try {
            ShaderPack.Program prog = p.pack.resolve(p.folder, PROGRAMS[i]);
            if (prog == null) {
                prog = builtin;
            }
            if (prog == null) {
                return null;
            }
            float alpha = prog == builtin ? -1f : alphaRef(prog.name(), ALPHA[i]);
            String key = prog.name() + "@" + alpha;
            PackInstance inst = byProgram.get(key);
            if (inst == null) {
                long ts = StallProbe.ON ? StallProbe.start() : 0;
                inst = compile(prog, alpha);
                byProgram.put(key, inst);
                extByProgram.put(key, lastExt);
                if (StallProbe.ON) StallProbe.program("make_shadow", prog.name(), ts);
            }
            // the compact pack stream of this layer must keep what its shadow program declares
            p.noteExt(i < 4 ? i + 1 : 0, extByProgram.getOrDefault(key, 0));
            instances[i] = inst;
            return inst;
        } catch (Throwable t) {
            String msg = "shadow " + ROLES[i] + ": " + t.getMessage();
            p.errors.add(msg);
            ProgramError.add(p.problems, ProgramError.of(p.pack, p.folder, programFor(i), "shadow " + ROLES[i].replace('_', ' ') + " terrain", t));
            Log.warn(msg);
            return null;
        }
    }

    /** The program that renders a shadow layer (after fallbacks), or the layer's own program name. */
    private String programFor(int i) {
        try {
            ShaderPack.Program prog = p.pack.resolve(p.folder, PROGRAMS[i]);
            return prog != null ? prog.name() : PROGRAMS[i];
        } catch (IOException | RuntimeException e) {
            return PROGRAMS[i];
        }
    }

    /** alphaTest.&lt;program&gt; (published format: off, or a comparison and reference such as GREATER 0.1). */
    private float alphaRef(String program, float def) {
        String v = prop("alphaTest." + program);
        if (v == null) {
            return def;
        }
        if (v.equalsIgnoreCase("off") || v.equalsIgnoreCase("false")) {
            return -1f;
        }
        String[] parts = v.split("\\s+");
        try {
            return Float.parseFloat(parts[parts.length - 1]);
        } catch (NumberFormatException e) {
            return def;
        }
    }

    /** The extended attributes the last {@link #compile}d program declares, and those of every compiled program by key. */
    private int lastExt;
    private final Map<String, Integer> extByProgram = new HashMap<>();

    /** The instance of a layer, null: none, or not made yet. */
    PackInstance made(int layer) {
        return instances[layer];
    }

    /** The programs of the tiles are through. Render thread, before anything draws. */
    void link() {
        if (tiles != null && !tiles.link()) tiles = null;
    }

    /** How many layers the land has in the light's map. */
    static final int LAYERS = ROLES.length;

    /** Makes the program of a layer before the first picture asks for it. False: this pack draws no shadows. Render thread. */
    boolean warm(int layer) {
        if (!active) return false;
        instance(layer);
        return true;
    }

    /** A program of the land in the light's map as text, and what its corners have. */
    record Text(Pipeline.WorldText world, List<String> attributes) {
    }

    /** All of them, for {@link Pipeline#worldTexts}. Any thread, after {@link #setup}. */
    List<Text> texts() {
        List<Text> out = new ArrayList<>();
        if (!active) return out;
        Set<String> had = new HashSet<>();
        for (int i = 0; i < LAYERS; i++) {
            try {
                ShaderPack.Program prog = p.pack.resolve(p.folder, PROGRAMS[i]);
                if (prog == null) prog = builtin;
                if (prog == null) continue;
                float alpha = prog == builtin ? -1f : alphaRef(prog.name(), ALPHA[i]);
                if (had.add(prog.name() + "@" + alpha)) out.add(new Text(text(prog, alpha), DefaultVertexFormat.BLOCK.getElementAttributeNames()));
            } catch (IOException | RuntimeException e) {
                // told when it is made
            }
        }
        return out;
    }

    private Pipeline.WorldText text(ShaderPack.Program prog, float alpha) {
        int[] db = prog == builtin ? new int[0] : ShaderPack.drawBuffers(p.pack.live(prog.fsh()));
        Translator.Target t = new Translator.Target();
        t.worldTextures = p.worldTextures();
        t.kind = Translator.Kind.SHADOW;
        t.terrain = true;
        t.extended = p.extended;
        t.layerMoves = p.ids != null && p.ids.layerMoves != null;
        t.packedMid = t.extended && p.packedMid;
        t.oldLighting = p.oldLighting;
        t.separateAo = p.separateAo;
        t.aoLevel = p.floatConst("ambientOcclusionLevel", 1f);
        t.attributes = new HashSet<>(DefaultVertexFormat.BLOCK.getElementAttributeNames());
        t.alphaRef = alpha;
        t.ownTest = p.compute != null;
        t.macros = p.pack.standard();
        t.maxGlsl = p.maxGlsl;
        Translator.Result res = Translations.translate(prog.vsh(), prog.gsh(), prog.fsh(), db, t);
        if (db == null) {
            db = new int[Math.max(1, res.outputs)];
            for (int k = 0; k < db.length; k++) {
                db[k] = k;
            }
        }
        return new Pipeline.WorldText(db, t, res, false);
    }

    private PackInstance compile(ShaderPack.Program prog, float alpha) throws IOException {
        Pipeline.WorldText text = text(prog, alpha);
        Translator.Result res = text.result();
        int[] db = text.drawBuffers();
        lastExt = text.target().extended ? res.extAttributes : 0;
        String path = "g" + p.gen + "/" + (prog == builtin ? "shadow_builtin" : prog.name()) + (alpha >= 0 ? "_a" + Math.round(alpha * 1000) : "");
        PackInstance inst = p.newInstance(path, "shadow:" + prog.name(), prog.name(), DefaultVertexFormat.BLOCK, db, res);
        // the redraw rules: does this program read anything that moves without the camera, the light or terrain?
        for (Map.Entry<String, int[]> e : Uniforms.active(inst.getId()).entrySet()) {
            String n = e.getKey();
            boolean sampler = Uniforms.isSampler(e.getValue()[1]);
            if (n.startsWith("Sampler") && n.length() <= 8 || n.startsWith("Am") || Pipeline.vanillaName(n)) {
                continue;
            }
            if (sampler ? STATIC_SAMPLERS.contains(n) || p.isCustomTexture(n) : STATIC_UNIFORMS.contains(n)) {
                continue;
            }
            if (sampler || CLOCK.contains(n)) {
                clock = true;
                if (sampler || n.equals("frameTime") || n.equals("frameCounter")) needsEveryTick = true;
                if (n.equals("frameTimeCounter")) timeDriven = true;
                dynamicWhy.add(n);
                continue;
            }
            Uniforms.Source src = p.uniforms.find(n);
            if (src != null && dynamicWhy.add(n)) {
                watched.add(src);
            }
        }
        int size = 0;
        for (Uniforms.Source w : watched) {
            size += w.size();
        }
        watchedNow = new float[size];
        watchedDrawn = new float[size];
        java.util.Arrays.fill(watchedDrawn, Float.NaN);
        Log.info("shadow " + prog.name() + (alpha >= 0 ? " (alpha " + alpha + ")" : "") + " (" + p.folder + "), draw buffers "
                + java.util.Arrays.toString(db) + ", samplers " + inst.samplerUnits.keySet() + ", " + redrawRule());
        return inst;
    }

    // ------------------------------------------------------------------------------------------- the pass

    private int idleId = -1;
    private long idleTime, idleTick, idleTerrain;
    private double idleX, idleY, idleZ;
    private float idleHead, idleYaw, idlePitch, idleBody;
    private boolean reportedIdle;
    private static final EquipmentSlot[] SLOTS = {EquipmentSlot.MAINHAND, EquipmentSlot.OFFHAND,
            EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET};
    private final ItemStack[] equipment = new ItemStack[SLOTS.length];
    private boolean sameEquipment(LivingEntity player) {
        for (int i = 0; i < SLOTS.length; i++) {
            if (equipment[i] != player.getItemBySlot(SLOTS[i])) return false;
        }
        return true;
    }

    static boolean stillCurrent(long age, long tick, long drawnTick, long terrain, long drawnTerrain) {
        return age >= 0 && age < (tick == drawnTick ? 9_000_000L : 12_000_000L)
                && (tick == drawnTick || tick - drawnTick == 1) && terrain == drawnTerrain;
    }

    /**
     * With several hundred frames a second the casters are not drawn for every one of them: for so long the last map with
     * them stays, if the land's map is the same and nothing moved by more than a fraction of its points
     * ({@link ShadowEntities#still}).
     */
    private static final long BRIEF_NS = Long.getLong("antimatter_shaders.shadowBrief", 4_000_000L);
    private long composedOn, composedAt, liveKept, lastLiveKept;

    /** Only for a player-only tiled map. Force a refresh after a tick replay. */
    private boolean idleShadow(boolean present, long now) {
        var player = Minecraft.getInstance().player;
        if (!present || tiles == null || !casters.onlyPlayer() || player == null || player.isPassenger() || player.isUsingItem()
                || player.swinging || player.hurtTime != 0 || player.deathTime != 0 || player.isCrouching()
                || player.getPose() != Pose.STANDING
                || player.xOld != player.getX() || player.yOld != player.getY() || player.zOld != player.getZ()
                || player.walkAnimation.speed() != 0 || player.yBodyRotO != player.yBodyRot
                || player.yHeadRotO != player.yHeadRot || player.xRotO != player.getXRot()
                || player.yRotO != player.getYRot()) {
            idleId = -1;
            return false;
        }
        if (liveValid && tiles.reusable && player.getId() == idleId
                && stillCurrent(now - idleTime, tickNow, idleTick, drawnNs, idleTerrain)
                && player.getX() == idleX && player.getY() == idleY && player.getZ() == idleZ
                && player.yHeadRot == idleHead && player.yBodyRot == idleBody
                && player.getYRot() == idleYaw && player.getXRot() == idlePitch && sameEquipment(player)) {
            if (tickNow != idleTick) {
                idleId = -1;
                if (!reportedIdle) {
                    Log.info("Reused a recent idle player shadow on a tick");
                    reportedIdle = true;
                }
            }
            return true;
        }
        for (int i = 0; i < SLOTS.length; i++) equipment[i] = player.getItemBySlot(SLOTS[i]);
        idleId = player.getId();
        idleX = player.getX();
        idleY = player.getY();
        idleZ = player.getZ();
        idleHead = player.yHeadRot;
        idleBody = player.yBodyRot;
        idleYaw = player.getYRot();
        idlePitch = player.getXRot();
        idleTick = tickNow;
        idleTerrain = drawnNs;
        idleTime = now;
        return false;
    }

    /** Before the first terrain layer: draws the map again (or the next part of it) if what it shows can have changed. */
    void render() {
        long t0 = System.nanoTime();
        int why = next();
        if (why != 0) {
            if (StallProbe.ON) StallProbe.shadow(why == STEP ? "part" + part : REASON[why]);
            if (GpuPasses.ON) GpuPasses.mark(why == STEP ? "shadow_map_part" : "shadow_map");
            redraw(why, t0);
            if (GpuPasses.ON) GpuPasses.mark("shadow_other");
        }
        boolean wasLive = liveValid;
        if (liveCasters() && valid) {
            boolean hasCaster = casters.present(state);
            if (ShadowCopies.canUseTerrain(hasCaster, !comp.isEmpty(), mipmap)) {
                // Keep the render boundary even when both the caster and its entire copy pass disappear.
                Minecraft.getInstance().renderBuffers().bufferSource().endBatch();
                liveValid = false;
                idleId = -1;
            } else if (idleShadow(hasCaster, t0)) {
                Minecraft.getInstance().renderBuffers().bufferSource().endBatch();
            } else if (liveValid && tiles != null && tiles.reusable && composedOn == drawnNs && t0 - composedAt < BRIEF_NS && casters.still(state)) {
                Minecraft.getInstance().renderBuffers().bufferSource().endBatch();
                liveKept++;
                idleId = -1; // noted down for a map that was not drawn
            } else {
                if (GpuPasses.ON) GpuPasses.mark("shadow_live_casters");
                composeLive();
                composedOn = drawnNs;
                composedAt = t0;
            }
        } else {
            idleId = -1;
            liveValid = false;
        }
        if (p != null && liveValid != wasLive) p.texGen++;
        endFrame(t0);
    }

    /**
     * Counts this frame and says what to draw now: {@link #STEP} (the next part of the map being drawn), why the map
     * must be drawn again (a reason), or 0 (the last map stays).
     */
    int next() {
        frames++;
        long now = System.nanoTime();
        if (lastFrameAt != 0) {
            long dt = now - lastFrameAt;
            if (dt > 0 && dt < 250_000_000L) {
                frameNs = frameNs == 0 ? dt : (frameNs * 7 + dt) / 8;
            }
        }
        lastFrameAt = now;
        Minecraft mc = Minecraft.getInstance();
        long previousTick = tickNow;
        tickNow = mc.level == null ? 0 : mc.level.getGameTime();
        tickNs = mc.level == null ? 50_000_000L : Math.max(1_000_000L, mc.level.tickRateManager().nanosecondsPerTick());
        boolean each = stores || !rip.antimatter.shaders.ShaderTrials.shadowReuse();
        if (each != every) {   // what the map holds is another thing now (with casters or without): begin with a whole one
            every = each;
            part = -1;
            swapReady = valid = false;
            retryAt = 0;
        }
        if (part >= 0) {
            return STEP;
        }
        if (swapReady || valid && frames < retryAt) {
            return 0;
        }
        return reason(state, tickNow, previousTick);
    }

    private long tickNow;
    /** The game tick's length (50 ms unless a server or /tick changed the rate). */
    private long tickNs = 50_000_000L;

    /**
     * Draws the map again ({@code why} from {@link #next}). When frames come several times per game tick, a map is
     * spread over frames so no frame carries a whole one (the redraws come up to 20 times a second, a heavy frame at
     * that rate is the periodic judder players feel): the terrain in parts (a fixed split of the sections, Antimatter's
     * {@link ShaderBridge#drawTerrain} part) with the entity and block entity casters in as many parts, then the
     * translucent terrain in parts, shadowcomp and mipmaps, each on its own frame, into a second set of textures while readers keep the last complete map with its
     * own matrices; the new map is swapped in at the next frame start. Otherwise (low frame rates, the first map, the debug switch shadowParts=1) the whole map is drawn now, as before.
     */
    void redraw(int why, long t0) {
        if (why == STEP) {
            step();
            redrawCpuNs += System.nanoTime() - t0;
            return;
        }
        FrameState s = state;
        reasons[why]++;
        redraws++;
        long at = System.nanoTime();
        if (lastRedrawAt != 0 && (why == 3 || why == 4)) {
            long gap = at - lastRedrawAt;
            if (gap > 0 && gap < 1_000_000_000L) {
                redrawGapNs = redrawGapNs == 0 ? gap : (redrawGapNs * 3 + gap) / 4;
            }
        }
        lastRedrawAt = at;
        int n = !valid || every ? 1 : parts();
        if (n <= 1) {
            if (tiles != null) tiles.reusable = false;
            whole(s, t0);
            return;
        }
        if (setB == null) {
            setB = new Maps();
        }
        draw = read == setA ? setB : setA;
        ensureTextures(draw);
        opaqueParts = n;
        translucentParts = Math.max(1, n / 3);
        buildAngle = s.shadowCameraAngle();
        buildTurn = s.shadowTurn;
        buildX = s.shadowCellX;
        buildY = s.shadowCellY;
        buildZ = s.shadowCellZ;
        buildTerrain = ShaderBridge.terrainVersion();
        buildTick = tickNow;
        if (!watched.isEmpty()) {
            readWatched(s);
            if (watchedBuild.length != watchedNow.length) {
                watchedBuild = new float[watchedNow.length];
            }
            System.arraycopy(watchedNow, 0, watchedBuild, 0, watchedNow.length);
        }
        if (!pinned) {
            // readers keep the last complete map until the new one is swapped in: its matrices, not the camera's
            pinned = true;
            s.pinShadow(drawnAngle, drawnX, drawnY, drawnZ);
        }
        part = 0;
        spreadMaps++;
        step();
        redrawCpuNs += System.nanoTime() - t0;
    }

    /** The whole map now, into the textures readers bind (matrices follow the camera again). */
    private void whole(FrameState s, long t0) {
        part = -1;
        swapReady = false;
        draw = read;
        if (pinned) {
            pinned = false;
            s.unpinShadow();
        }
        ensureTextures(read);
        if (gpu != null) {
            gpu.begin();
        }
        draw(s);
        if (gpu != null) {
            gpu.end();
        }
        drawnTurn = s.shadowTurn;
        drawnAngle = s.shadowCameraAngle();
        drawnX = s.shadowCellX;
        drawnY = s.shadowCellY;
        drawnZ = s.shadowCellZ;
        drawnTick = tickNow;
        drawnNs = System.nanoTime();
        if (!watched.isEmpty()) {
            readWatched(s);
            System.arraycopy(watchedNow, 0, watchedDrawn, 0, watchedNow.length);
        }
        redrawCpuNs += System.nanoTime() - t0;
    }

    /**
     * Opaque terrain parts per map: about 0.6 of the frames a game tick has (1: the whole map in one frame). At low
     * frame rates a tick holds too few frames to split a map, so the spread follows the time until the next map is
     * expected instead (the average gap between camera cell and terrain redraws, capped at 250 ms): with a map every
     * 140 ms at 55 frames per second, about 7 parts. Readers keep the last complete map with its own matrices while the
     * new one is built, so a longer spread only delays the swap; it never shows a partial map.
     */
    private int parts() {
        if (PARTS > 0) {
            if (!partsLogged) {
                partsLogged = true;
                Log.info("Debug profile: shadowParts override n=" + Math.min(PARTS, 32) + " (map spread when frames come faster than ticks and the map is valid)");
            }
            return Math.min(PARTS, 32);
        }
        if (frameNs <= 0) {
            return 1;
        }
        int n = (int) ((double) tickNs / frameNs * 0.6);
        if (redrawGapNs > tickNs) {
            n = Math.max(n, (int) ((double) Math.min(redrawGapNs, 250_000_000L) / frameNs * 0.9));
        }
        return Math.max(1, Math.min(MAX_PARTS, n));
    }

    /** One frame's part of the map being drawn into the other set, with that map's matrices. */
    private void step() {
        FrameState s = state;
        int k = part;
        s.pinShadow(buildAngle, buildX, buildY, buildZ);
        if (gpu != null) {
            gpu.begin();
        }
        boolean done = false;
        try {
            if (k == 0) {
                failedLayers = 0;
                clear();
            }
            double limit = renderMul > 0 ? s.shadowDistance * renderMul : 0;
            int flags = ShaderBridge.TERRAIN_KEEP_BUILT | (frustum ? 0 : ShaderBridge.TERRAIN_NO_FRUSTUM);
            if (k < opaqueParts) {
                if (drawTerrain) {
                    for (int i = 0; i < ROLES.length; i++) {
                        if (!TRANSLUCENT[i]) {
                            layer(i, s, limit, flags, k, opaqueParts);
                        }
                    }
                }
                // the casters in the same parts (depth decides what is nearest, the order does not matter), unless
                // they are drawn live each frame over this map
                if (!liveCasters()) {
                    casters.draw(s, k, opaqueParts);
                }
            } else {
                int t = k - opaqueParts;
                if (t == 0 && draw.depth1 != 0) {
                    copyDepth(draw.depth0, draw.depth1);
                }
                if (drawTerrain && drawTranslucent) {
                    for (int i = 0; i < ROLES.length; i++) {
                        if (TRANSLUCENT[i]) {
                            layer(i, s, limit, flags, t, translucentParts);
                        }
                    }
                }
                if (t == translucentParts - 1) {
                    if (!liveCasters()) {
                        if (!comp.isEmpty()) {
                            shadowcomp();
                        }
                        mipmaps();
                    }
                    done = true;
                }
            }
        } finally {
            if (gpu != null) {
                gpu.end();
            }
            spreadSteps++;
            part = k + 1;
            if (failedLayers > 0) {
                // the store could not draw a layer: this map is dropped, readers keep theirs, a new one later
                part = -1;
                retryAt = frames + 20;
                draw = read;
            } else if (done) {
                part = -1;
                swapReady = true;
            }
            s.pinShadow(drawnAngle, drawnX, drawnY, drawnZ);
            p.restoreViewport();
        }
    }

    /**
     * Frame start ({@link FrameState#onUpdate}, before anything reads): a complete spread map becomes the one readers
     * bind, with its matrices. Shader textures are resolved again each frame.
     */
    private void frameStart() {
        if (!swapReady) {
            return;
        }
        swapReady = false;
        read = draw;
        if (tiles != null) tiles.reusable = false;
        drawnTurn = buildTurn;
        drawnAngle = buildAngle;
        drawnX = buildX;
        drawnY = buildY;
        drawnZ = buildZ;
        drawnTerrain = buildTerrain;
        drawnTick = buildTick;
        drawnNs = System.nanoTime();
        if (watchedDrawn.length == watchedBuild.length) {
            System.arraycopy(watchedBuild, 0, watchedDrawn, 0, watchedBuild.length);
        }
        valid = true;
        pinned = true;
        state.pinShadow(drawnAngle, drawnX, drawnY, drawnZ);
    }

    /** The frame's bookkeeping (render thread time, the debug stats line). */
    void endFrame(long t0) {
        cpuNs += System.nanoTime() - t0;
        if (STATS && t0 - statsNs > 10_000_000_000L) {
            if (statsNs != 0) {
                stats();
            }
            statsNs = t0;
        }
    }

    private int reason(FrameState s, long tick, long previousTick) {
        if (!valid) {
            return redraws == 0 ? 1 : frames >= retryAt ? 6 : 0;
        }
        if (every || rip.antimatter.shaders.compat.Sable.any()) { // a ship moves in every frame
            return 7;
        }
        if (s.shadowCellX != drawnX || s.shadowCellY != drawnY || s.shadowCellZ != drawnZ) {
            return 3;
        }
        // entities: what casts in the box moved (compared once per game tick)
        if (!liveCasters() && casters.changed(s, tick)) {
            return 8;
        }
        // terrain: edits near the player show at once; the stream of far changes while terrain loads is batched
        double d = ShaderBridge.terrainChangeDistance(drawnTerrain);
        if (d < NEAR_BLOCKS || d != Double.POSITIVE_INFINITY && System.nanoTime() - drawnNs >= FAR_BATCH_NS) {
            return 4;
        }
        // The light must still fit the completed map. Cell changes, actual
        // edits, moving casters and non-clock uniforms always take priority.
        boolean changed = s.shadowTurn != drawnTurn;
        boolean clockOnly = timeDriven && !needsEveryTick && liveCasters() && comp.isEmpty()
                && (casters.chosen() || !casters.entities && !casters.blockEntities) && tickNs <= 50_000_000L;
        long age = tick - drawnTick;
        boolean steady = clockOnly && pinned && !changed && s.rain == 0 && s.thunder == 0
                && s.shadowCameraAngle() == drawnAngle && frameNs > 0 && frameNs <= tickNs / 6;
        boolean hold = clockOnly && canHold(age, System.nanoTime() - drawnNs, resolution,
                        s.shadowCameraAngle() - drawnAngle, changed, pinned,
                        ((s.shadowTurn ^ drawnTurn) & 1L) != 0, steady);
        if (changed && !hold) return 2;
        if (tick != drawnTick && tick != checkedTick) {
            // Leave the map due until the next frame. The tick has already
            // run simulation and uploads. Never delay a changed light or a
            // material input, and keep live player shadows on every frame.
            boolean inputChanged = watchedChanged(s);
            if (!inputChanged && clock && !hold && clockOnly && !changed && pinned
                    && afterTick(tick - previousTick, age, tickNs, frameNs, steady)) return 0;
            checkedTick = tick;
            if (inputChanged || (clock && !hold)) return 5;
        }
        return 0;
    }

    static boolean afterTick(long tickStep, long age, long tickPeriod, long framePeriod) {
        return afterTick(tickStep, age, tickPeriod, framePeriod, false);
    }

    static boolean afterTick(long tickStep, long age, long tickPeriod, long framePeriod, boolean steady) {
        return tickStep == 1 && (age == 2 || steady && age == 3) && framePeriod > 0 && framePeriod <= tickPeriod / 6;
    }

    /**
     * Defer time-only work one tick, or two in a steady clear view. The light rotates
     * through 2*pi radians per turn. Limit its travel at the edge of a
     * map (resolution/2) to a fraction of a texel and keep its matrices.
     */
    static boolean canHold(long ageTicks, long ageNs, int size, float angleDelta,
                           boolean turned, boolean pinned, boolean changedLight) {
        return canHold(ageTicks, ageNs, size, angleDelta, turned, pinned, changedLight, false);
    }

    static boolean canHold(long ageTicks, long ageNs, int size, float angleDelta,
                           boolean turned, boolean pinned, boolean changedLight, boolean steady) {
        if (ageTicks < 0 || ageNs < 0 || changedLight) return false;
        if (steady && !turned && pinned && angleDelta == 0f) {
            return ageTicks <= 2 && ageNs < 105_000_000L;
        }
        if (ageTicks > 1 || ageNs >= 55_000_000L) return false;
        return !turned || pinned && Math.abs(angleDelta) * Math.PI * size <= 0.4;
    }

    /** The watched uniform values now, against those of the last map (NaN before the first). */
    private boolean watchedChanged(FrameState s) {
        if (watched.isEmpty()) {
            return false;
        }
        readWatched(s);
        return !java.util.Arrays.equals(watchedNow, watchedDrawn);
    }

    private void readWatched(FrameState s) {
        int at = 0;
        for (int k = 0, n = watched.size(); k < n; k++) {
            Uniforms.Source w = watched.get(k);
            w.read(s, scratchF, scratchI);
            for (int c = 0; c < w.size() && at < watchedNow.length; c++) {
                watchedNow[at++] = w.kind() == 1 ? scratchI[Math.min(c, 3)] : scratchF[c];
            }
        }
    }

    private String redrawRule() {
        return clock ? "redrawn each game tick at most (reads " + dynamicWhy + ")"
                : watched.isEmpty() ? "static" : "redrawn when " + dynamicWhy + " change (checked each game tick)";
    }

    /** The whole map into the draw set (which is the read set here). */
    private void draw(FrameState s) {
        drawnTerrain = ShaderBridge.terrainVersion();
        if (p.compute != null) p.compute.group("shadow");
        clear();
        failedLayers = 0;
        double limit = renderMul > 0 ? s.shadowDistance * renderMul : 0;
        int flags = ShaderBridge.TERRAIN_KEEP_BUILT | (frustum ? 0 : ShaderBridge.TERRAIN_NO_FRUSTUM);
        if (drawTerrain) {
            for (int i = 0; i < ROLES.length; i++) {
                if (!TRANSLUCENT[i]) {
                    layer(i, s, limit, flags, 0, 1);
                }
            }
        }
        boolean live = liveCasters();
        if (!live) {
            casters.draw(s);
        }
        if (draw.depth1 != 0) {
            copyDepth(draw.depth0, draw.depth1);
        }
        if (drawTerrain && drawTranslucent) {
            for (int i = 0; i < ROLES.length; i++) {
                if (TRANSLUCENT[i]) {
                    layer(i, s, limit, flags, 0, 1);
                }
            }
        }
        if (!live) {
            if (!comp.isEmpty()) {
                shadowcomp();
            }
            mipmaps();
        }
        valid = failedLayers == 0;
        if (!valid) {
            retryAt = frames + 20;
        }
        p.restoreViewport();
    }

    /** Clear of the draw set: depth to the far plane, shadowcolor to its clear color. */
    private void clear() {
        Maps m = draw;
        int n = declColor[1] ? 2 : declColor[0] ? 1 : 0;
        for (int k = 2; k < colors; k++) if (declColor[k]) n = k + 1;
        if (n > 2) {
            int[] cs = new int[n];
            for (int k = 0; k < n; k++) cs[k] = m.main(k);
            GlStateManager._glBindFramebuffer(GL30C.GL_FRAMEBUFFER, fbo(cs, m.depth0));
        } else {
            GlStateManager._glBindFramebuffer(GL30C.GL_FRAMEBUFFER, fbo(m.main(0), m.main(1), n, m.depth0));
        }
        GlStateManager._viewport(0, 0, resolution, resolution);
        RenderSystem.depthMask(true);
        RenderSystem.colorMask(true, true, true, true);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            GL30C.glClearBufferfv(GL11C.GL_DEPTH, 0, stack.floats(1f));
            for (int k = 0; k < n; k++) {
                if (m.main(k) != 0 && colorClear[k]) {
                    float[] c = colorClearColor[k];
                    if (colorFormat[k][3] == 1) {
                        GL30C.glClearBufferiv(GL11C.GL_COLOR, k, stack.ints((int) c[0], (int) c[1], (int) c[2], (int) c[3]));
                    } else {
                        GL30C.glClearBufferfv(GL11C.GL_COLOR, k, stack.floats(c[0], c[1], c[2], c[3]));
                    }
                }
            }
        }
    }

    private static RenderType type(int i) {
        return switch (i) {
            case 0 -> RenderType.solid();
            case 1 -> RenderType.cutoutMipped();
            case 2 -> RenderType.cutout();
            case 3 -> RenderType.translucent();
            default -> RenderType.tripwire();
        };
    }

    private void layer(int i, FrameState s, double limit, int flags, int part, int parts) {
        net.minecraft.client.renderer.ShaderInstance inst = instance(i);
        if (inst == null) {
            return;
        }
        if (p.compute != null) {
            // voxels are made of what these say
            s.renderStage = STAGES[i];
            s.entityId = s.blockEntityId = -1;
            s.currentItemId = 0;
        }
        RenderType rt = type(i);
        rt.setupRenderState();
        // the render type bound the main target (redirected to the gbuffers framebuffer): the shadow map instead
        GlStateManager._glBindFramebuffer(GL30C.GL_FRAMEBUFFER, inst instanceof PackInstance pi ? fboFor(pi.drawBuffers) : fbo(0, 0, 0, draw.depth0));
        GlStateManager._viewport(0, 0, resolution, resolution);
        // the light sees the sides the player does not; no blending (shadowcolor holds what the program writes)
        RenderSystem.disableCull();
        RenderSystem.disableBlend();
        RenderSystem.enableDepthTest();
        RenderSystem.depthFunc(GL11C.GL_LEQUAL);
        RenderSystem.depthMask(true);
        int drawn = parts > 1
                ? ShaderBridge.drawTerrain(s.shadowModelView, s.shadowProjection, s.camX, s.camY, s.camZ, limit, rt, inst, flags, part, parts)
                : ShaderBridge.drawTerrain(s.shadowModelView, s.shadowProjection, s.camX, s.camY, s.camZ, limit, rt, inst, flags);
        if (part == 0 && rip.antimatter.shaders.compat.Sable.any()) {
            inst.setDefaultUniforms(com.mojang.blaze3d.vertex.VertexFormat.Mode.QUADS, s.shadowModelView, s.shadowProjection, Minecraft.getInstance().getWindow());
            inst.apply();
            GlStateManager._glBindFramebuffer(GL30C.GL_FRAMEBUFFER, inst instanceof PackInstance pi ? fboFor(pi.drawBuffers) : fbo(0, 0, 0, draw.depth0));
            rip.antimatter.shaders.compat.Sable.draw(rt, inst, s.camX, s.camY, s.camZ, s.shadowModelView, s.shadowProjection);
            inst.clear();
        }
        Blending.restore();
        // back to culling: the render types of the world pass only switch it off (their clear never switches it back on),
        // so left off it drew every block's back faces, seen through cutout holes (copper grates, leaves)
        RenderSystem.enableCull();
        rt.clearRenderState();
        if (drawn < 0) {
            failedLayers++;
        } else {
            sections += drawn;
        }
    }

    private void copyDepth(int from, int to) {
        if (copyRead == 0) {
            copyRead = GlStateManager.glGenFramebuffers();
            copyDraw = GlStateManager.glGenFramebuffers();
        }
        GlStateManager._glBindFramebuffer(GL30C.GL_READ_FRAMEBUFFER, copyRead);
        GL30C.glFramebufferTexture2D(GL30C.GL_READ_FRAMEBUFFER, GL30C.GL_DEPTH_ATTACHMENT, GL11C.GL_TEXTURE_2D, from, 0);
        GL11C.glReadBuffer(GL11C.GL_NONE);
        GlStateManager._glBindFramebuffer(GL30C.GL_DRAW_FRAMEBUFFER, copyDraw);
        GL30C.glFramebufferTexture2D(GL30C.GL_DRAW_FRAMEBUFFER, GL30C.GL_DEPTH_ATTACHMENT, GL11C.GL_TEXTURE_2D, to, 0);
        GL11C.glDrawBuffer(GL11C.GL_NONE);
        GL30C.glBlitFramebuffer(0, 0, resolution, resolution, 0, 0, resolution, resolution, GL11C.GL_DEPTH_BUFFER_BIT, GL11C.GL_NEAREST);
        GlStateManager._glBindFramebuffer(GL30C.GL_FRAMEBUFFER, 0);
    }

    /**
     * shadowcomp passes: read the main shadowcolor textures, write the other one of each pair, then those flip. A pair
     * that ends flipped is copied back, so the texture every reader binds is always the same one.
     */
    private void shadowcomp() {
        Maps m = draw;
        // the passes read the shadow textures through the read set's names: point them at the map being drawn
        Maps r = read;
        read = m;
        p.texGen++;
        p.begin();
        int stage = p.compute != null ? Compute.SHADOWCOMP : 2;
        for (Pipeline.Pass pass : comp) {
            if (pass.computes != null) p.compute.run(pass, stage, resolution, resolution);
            if (pass.program == 0) continue; // compute programs only
            int[] cs = new int[pass.drawBuffers.length];
            for (int k = 0; k < cs.length; k++) cs[k] = pass.drawBuffers[k] >= 0 && pass.drawBuffers[k] < colors ? m.alt(pass.drawBuffers[k]) : 0;
            GlStateManager._glBindFramebuffer(GL30C.GL_FRAMEBUFFER, fbo(cs, 0));
            GlStateManager._viewport(0, 0, resolution, resolution);
            p.draw(pass, stage);
            int flipped = 0;
            for (int b : pass.drawBuffers) {
                if (b >= 0 && b < colors && (flipped & 1 << b) == 0 && m.colorB[b] != 0) {
                    m.mainIsA[b] = !m.mainIsA[b];
                    flipped |= 1 << b;
                }
            }
            p.texGen++; // the next pass reads the flipped textures
        }
        for (int k = 0; k < colors; k++) {
            if (!m.mainIsA[k]) {
                copyColor(m.colorB[k], m.colorA[k]);
                m.mainIsA[k] = true;
            }
        }
        p.end();
        read = r;
        p.texGen++;
    }

    private void copyColor(int from, int to) {
        if (copyRead == 0) {
            copyRead = GlStateManager.glGenFramebuffers();
            copyDraw = GlStateManager.glGenFramebuffers();
        }
        GlStateManager._glBindFramebuffer(GL30C.GL_READ_FRAMEBUFFER, copyRead);
        GL30C.glFramebufferTexture2D(GL30C.GL_READ_FRAMEBUFFER, GL30C.GL_DEPTH_ATTACHMENT, GL11C.GL_TEXTURE_2D, 0, 0);
        GL30C.glFramebufferTexture2D(GL30C.GL_READ_FRAMEBUFFER, GL30C.GL_COLOR_ATTACHMENT0, GL11C.GL_TEXTURE_2D, from, 0);
        GL11C.glReadBuffer(GL30C.GL_COLOR_ATTACHMENT0);
        GlStateManager._glBindFramebuffer(GL30C.GL_DRAW_FRAMEBUFFER, copyDraw);
        GL30C.glFramebufferTexture2D(GL30C.GL_DRAW_FRAMEBUFFER, GL30C.GL_DEPTH_ATTACHMENT, GL11C.GL_TEXTURE_2D, 0, 0);
        GL30C.glFramebufferTexture2D(GL30C.GL_DRAW_FRAMEBUFFER, GL30C.GL_COLOR_ATTACHMENT0, GL11C.GL_TEXTURE_2D, to, 0);
        GL11C.glDrawBuffer(GL30C.GL_COLOR_ATTACHMENT0);
        GL30C.glBlitFramebuffer(0, 0, resolution, resolution, 0, 0, resolution, resolution, GL11C.GL_COLOR_BUFFER_BIT, GL11C.GL_NEAREST);
        GL30C.glFramebufferTexture2D(GL30C.GL_READ_FRAMEBUFFER, GL30C.GL_COLOR_ATTACHMENT0, GL11C.GL_TEXTURE_2D, 0, 0);
        GL30C.glFramebufferTexture2D(GL30C.GL_DRAW_FRAMEBUFFER, GL30C.GL_COLOR_ATTACHMENT0, GL11C.GL_TEXTURE_2D, 0, 0);
        GlStateManager._glBindFramebuffer(GL30C.GL_FRAMEBUFFER, 0);
    }

    private void mipmaps() {
        boolean any = false;
        for (int k = 0; k < 2 + colors; k++) {
            int tex = k == 0 ? draw.depth0 : k == 1 ? draw.depth1 : draw.main(k - 2);
            if (mipmap[k] && tex != 0) {
                GlStateManager._bindTexture(tex);
                GL30C.glGenerateMipmap(GL11C.GL_TEXTURE_2D);
                any = true;
            }
        }
        if (any) {
            GlStateManager._bindTexture(0);
        }
    }

    // ------------------------------------------------------------------------------------------- live casters

    private static int transferFbo(Maps map, int k) {
        if (map.transfers[k] == 0) {
            int color = map.colorA[k];
            map.transfers[k] = makeFbo(color, 0, color == 0 ? 0 : 1, k == 0 ? map.depth0 : map.depth1, true);
        }
        return map.transfers[k];
    }

    /**
     * Source and destination come from ensureTextures at the same resolution and formats. Pair each
     * depth with at most one color, keeping the same nearest sampling even for integer colors. Keep
     * separate blits if the driver rejects a pair or a shadowcomp pass left the alternate image active.
     */
    private void seedLive(Maps src) {
        seed(src, live);
    }

    private void seed(Maps src, Maps dst) {
        for (int k = 0; k < 2; k++) {
            int depth = k == 0 ? src.depth0 : src.depth1;
            int color = src.main(k);
            int mask = ShadowCopies.mask(color, depth);
            if (mask == 0) continue;
            int from = src.mainIsA[k] ? transferFbo(src, k) : -1;
            int to = transferFbo(dst, k);
            if (from > 0 && to > 0) {
                GlStateManager._glBindFramebuffer(GL30C.GL_READ_FRAMEBUFFER, from);
                GlStateManager._glBindFramebuffer(GL30C.GL_DRAW_FRAMEBUFFER, to);
                GL30C.glBlitFramebuffer(0, 0, resolution, resolution, 0, 0, resolution, resolution, mask, GL11C.GL_NEAREST);
            } else {
                if (depth != 0) copyDepth(depth, k == 0 ? dst.depth0 : dst.depth1);
                if (color != 0) copyColor(color, dst.colorA[k]);
            }
            dst.mainIsA[k] = true;
        }
        GlStateManager._glBindFramebuffer(GL30C.GL_FRAMEBUFFER, 0);
    }

    /**
     * Restore terrain under the last casters, or fully seed the live targets on a new map. Draw moving casters
     * with this frame's matrices (the same ones readers get, so their shadows sit exactly under them), then shadowcomp
     * and mipmaps run on the live targets. With shadowtex1 the casters go into the live shadowtex1 and shadowtex0
     * becomes the nearer of the terrain's shadowtex0 and that (one full screen depth pass), so casters are drawn once.
     */
    private void composeLive() {
        long t0 = STATS ? System.nanoTime() : 0;
        FrameState s = state;
        if (live == null) {
            live = new Maps();
        }
        ensureTextures(live);
        Maps src = read;
        Maps saved = draw;
        if (STATS) gpuLive.begin();
        try {
            boolean d1 = live.depth1 != 0 && src.depth1 != 0;
            if (tiles != null) tiles.begin();
            boolean reuse = tiles != null && tiles.reusable && liveValid;
            if (tiles != null) tiles.reusable = false;
            if (reuse) {
                // the casters write the colors with shadowtex1 when there is one, else with shadowtex0
                GlStateManager._viewport(0, 0, resolution, resolution);
                rawDepth(src, 0);
                rawDepth(src, 1);
                if (d1) {
                    // what the full merge left there: the nearer of the terrain's shadowtex0 and shadowtex1
                    tiles.draw(fbo(0, 0, 0, live.depth0), src.depth0, 0, 0, false);
                    tiles.draw(fbo(0, 0, 0, live.depth0), src.depth1, 0, 0, true);
                }
                tiles.draw(restoreFbo(live, d1 ? live.depth1 : live.depth0),
                        d1 ? src.depth1 : src.depth0, src.colorA[0], src.colorA[1], false);
                // leave the binding a full seed leaves: whatever the casters' first flush draws lands in the same place
                GlStateManager._glBindFramebuffer(GL30C.GL_FRAMEBUFFER, 0);
                tileFrames++;
            } else {
                seedLive(src);
                if (tiles != null) seedFrames++;
            }
            if (tiles != null) tiles.clear();
            draw = live;
            fboDepthOverride = d1 ? live.depth1 : 0;
            GlStateManager._viewport(0, 0, resolution, resolution);
            if (tiles != null) tiles.watch();
            try {
                casters.drawLive(s);
            } finally {
                if (tiles != null) tiles.unwatch();
            }
            fboDepthOverride = 0;
            if (tiles != null) tiles.marked();
            if (reuse) {
                if (d1) {
                    rawDepth(live, 1);
                    tiles.draw(fbo(0, 0, 0, live.depth0), live.depth1, 0, 0, true);
                }
            } else if (d1) {
                mergeNearest(live, live.depth1, live.depth0);
            }
            if (!comp.isEmpty()) {
                shadowcomp();
            }
            mipmaps();
            liveValid = true;
            if (tiles != null) {
                tiles.reusable = !tiles.unmarked;
                if (VERIFY && reuse && ++verifyCount % VERIFY_EVERY == 0) {
                    verifyTiles(src, d1, s);
                }
            }
        } finally {
            if (tiles != null) tiles.end();
            fboDepthOverride = 0;
            draw = saved;
            if (STATS) gpuLive.end();
            GlStateManager._glBindFramebuffer(GL30C.GL_FRAMEBUFFER, 0);
            p.restoreViewport();
        }
        if (STATS) {
            liveFrames++;
            liveCpuNs += System.nanoTime() - t0;
        }
    }

    /** The framebuffer the tile restore writes: this depth and the map's colors in order (one, two or none). */
    private int restoreFbo(Maps m, int depth) {
        int a = m.colorA[0];
        int b = m.colorA[1];
        if (a == 0) {
            a = b;
            b = 0;
        }
        return fbo(a, b, a == 0 ? 0 : b == 0 ? 1 : 2, depth);
    }

    // ------------------------------------------------------------------------------------------- debug: tile check

    /** Debug: every N tile restores, the full copy path is built into scratch maps and compared with the live maps. */
    private static final boolean VERIFY = Boolean.getBoolean("antimatter_shaders.tilesVerify");
    private static final int VERIFY_EVERY = Math.max(1, Integer.getInteger("antimatter_shaders.tilesVerifyEvery", 120));
    private long verifyCount;
    private long verifyRuns;
    private long verifyBad;
    private Maps verifyRef;
    private java.nio.ByteBuffer verifyA;
    private java.nio.ByteBuffer verifyB;
    private long tileFrames;
    private long seedFrames;
    private long lastTileFrames;
    private long lastSeedFrames;
    private long lastUnmarked;

    /**
     * The full copy reference: seed scratch maps from the terrain map with the same blits as a full seed, draw the
     * casters again with the same matrices, merge as the full path does. Then read both back and count texels that
     * differ in shadowtex0, shadowtex1 and the shadowcolors.
     */
    private void verifyTiles(Maps src, boolean d1, FrameState s) {
        if (verifyRef == null) {
            verifyRef = new Maps();
        }
        Maps ref = verifyRef;
        ensureTextures(ref);
        Maps saved = draw;
        try {
            seed(src, ref);
            draw = ref;
            fboDepthOverride = d1 ? ref.depth1 : 0;
            GlStateManager._viewport(0, 0, resolution, resolution);
            casters.drawLive(s);
            fboDepthOverride = 0;
            if (d1) {
                mergeNearest(ref, ref.depth1, ref.depth0);
            }
        } finally {
            fboDepthOverride = 0;
            draw = saved;
            GlStateManager._glBindFramebuffer(GL30C.GL_FRAMEBUFFER, 0);
        }
        long d0 = differ(live.depth0, ref.depth0, true);
        long t1 = d1 ? differ(live.depth1, ref.depth1, true) : -1;
        long c0 = live.colorA[0] != 0 ? differ(live.colorA[0], ref.colorA[0], false) : -1;
        long c1 = live.colorA[1] != 0 ? differ(live.colorA[1], ref.colorA[1], false) : -1;
        verifyRuns++;
        boolean bad = d0 > 0 || t1 > 0 || c0 > 0 || c1 > 0;
        if (bad) verifyBad++;
        Log.info(String.format(Locale.ROOT, "Debug profile: tiles verify %s after %d tile restores, mismatching texels depth0 %d depth1 %s color0 %s color1 %s of %d, %d of %d checks differ",
                bad ? "MISMATCH" : "exact", verifyCount, d0, t1 < 0 ? "-" : Long.toString(t1),
                c0 < 0 ? "-" : Long.toString(c0), c1 < 0 ? "-" : Long.toString(c1), (long) resolution * resolution, verifyBad, verifyRuns));
    }

    /** Texels that differ between two textures of the same size and format (a full GL readback of both). */
    private long differ(int a, int b, boolean depth) {
        int bytes = resolution * resolution * 4;
        if (verifyA == null || verifyA.capacity() < bytes) {
            if (verifyA != null) {
                org.lwjgl.system.MemoryUtil.memFree(verifyA);
                org.lwjgl.system.MemoryUtil.memFree(verifyB);
            }
            verifyA = org.lwjgl.system.MemoryUtil.memAlloc(bytes);
            verifyB = org.lwjgl.system.MemoryUtil.memAlloc(bytes);
        }
        readBack(a, depth, verifyA);
        readBack(b, depth, verifyB);
        long n = 0;
        for (int i = 0; i < bytes; i += 4) {
            if (verifyA.getInt(i) != verifyB.getInt(i)) n++;
        }
        return n;
    }

    private void readBack(int tex, boolean depth, java.nio.ByteBuffer into) {
        int pack = GL11C.glGetInteger(GL30C.GL_PIXEL_PACK_BUFFER_BINDING);
        int align = GL11C.glGetInteger(GL11C.GL_PACK_ALIGNMENT);
        GL30C.glBindBuffer(GL30C.GL_PIXEL_PACK_BUFFER, 0);
        GL11C.glPixelStorei(GL11C.GL_PACK_ALIGNMENT, 4);
        GlStateManager._activeTexture(GL13C.GL_TEXTURE0);
        int old = GL11C.glGetInteger(GL11C.GL_TEXTURE_BINDING_2D);
        GlStateManager._bindTexture(tex);
        into.clear();
        if (depth) {
            GL11C.glGetTexImage(GL11C.GL_TEXTURE_2D, 0, GL11C.GL_DEPTH_COMPONENT, GL11C.GL_UNSIGNED_INT, into);
        } else {
            GL11C.glGetTexImage(GL11C.GL_TEXTURE_2D, 0, GL11C.GL_RGBA, GL11C.GL_UNSIGNED_BYTE, into);
        }
        GlStateManager._bindTexture(old);
        GL11C.glPixelStorei(GL11C.GL_PACK_ALIGNMENT, align);
        GL30C.glBindBuffer(GL30C.GL_PIXEL_PACK_BUFFER, pack);
    }

    private void rawDepth(Maps map, int index) {
        if (!map.compareOn[index]) return;
        int depth = index == 0 ? map.depth0 : map.depth1;
        GlStateManager._activeTexture(GL13C.GL_TEXTURE0);
        GlStateManager._bindTexture(depth);
        compare(0, depth, false);
    }

    private static final String MERGE_VSH = "#version 330 core\nvoid main() {\n"
            + "    vec2 p = vec2((gl_VertexID << 1) & 2, gl_VertexID & 2);\n    gl_Position = vec4(p * 2.0 - 1.0, 0.0, 1.0);\n}\n";
    private static final String MERGE_FSH = "#version 330 core\nuniform sampler2D depthIn;\nvoid main() {\n"
            + "    gl_FragDepth = texelFetch(depthIn, ivec2(gl_FragCoord.xy), 0).r;\n}\n";

    /** {@code to} = the nearer of {@code to} and {@code from} (depth test LESS, gl_FragDepth from {@code from}). */
    private void mergeNearest(Maps m, int from, int to) {
        if (mergeProgram == 0) {
            mergeProgram = compileMerge();
            mergeVao = GlStateManager._glGenVertexArrays();
        }
        if (mergeProgram <= 0) {
            return;
        }
        GlStateManager._glBindFramebuffer(GL30C.GL_FRAMEBUFFER, fbo(0, 0, 0, to));
        GlStateManager._viewport(0, 0, resolution, resolution);
        RenderSystem.disableBlend();
        RenderSystem.disableCull();
        RenderSystem.enableDepthTest();
        RenderSystem.depthFunc(GL11C.GL_LESS);
        RenderSystem.depthMask(true);
        GlStateManager._glUseProgram(mergeProgram);
        GlStateManager._activeTexture(GL13C.GL_TEXTURE0);
        GlStateManager._bindTexture(from);
        GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL14C.GL_TEXTURE_COMPARE_MODE, GL11C.GL_NONE);
        m.compareOn[from == m.depth0 ? 0 : 1] = false;
        if (mergeLoc == -2) {
            mergeLoc = GL20C.glGetUniformLocation(mergeProgram, "depthIn");
        }
        GL20C.glUniform1i(mergeLoc, 0);
        GlStateManager._glBindVertexArray(mergeVao);
        GL11C.glDrawArrays(GL11C.GL_TRIANGLES, 0, 3);
        GlStateManager._glBindVertexArray(0);
        GlStateManager._glUseProgram(0);
        rip.antimatter.shaders.mixin.ShaderInstanceAccessor.antimatterShaders$setLastProgramId(-1);
        rip.antimatter.shaders.mixin.ShaderInstanceAccessor.antimatterShaders$setLastAppliedShader(null);
        com.mojang.blaze3d.vertex.BufferUploader.invalidate();
        GlStateManager._bindTexture(0);
        RenderSystem.depthFunc(GL11C.GL_LEQUAL);
        RenderSystem.enableCull();
    }

    private static int compileMerge() {
        int vs = GlStateManager.glCreateShader(GL20C.GL_VERTEX_SHADER);
        GlStateManager.glShaderSource(vs, java.util.List.of(rip.antimatter.shaders.glsl.Older.fit(MERGE_VSH, rip.antimatter.shaders.Shaders.maxGlsl())));
        GlStateManager.glCompileShader(vs);
        int fs = GlStateManager.glCreateShader(GL20C.GL_FRAGMENT_SHADER);
        GlStateManager.glShaderSource(fs, java.util.List.of(rip.antimatter.shaders.glsl.Older.fit(MERGE_FSH, rip.antimatter.shaders.Shaders.maxGlsl())));
        GlStateManager.glCompileShader(fs);
        int prog = GlStateManager.glCreateProgram();
        GlStateManager.glAttachShader(prog, vs);
        GlStateManager.glAttachShader(prog, fs);
        GlStateManager.glLinkProgram(prog);
        GlStateManager.glDeleteShader(vs);
        GlStateManager.glDeleteShader(fs);
        if (GlStateManager.glGetProgrami(prog, GL20C.GL_LINK_STATUS) == 0) {
            Log.warn("shadow: depth merge program did not link: " + GlStateManager.glGetProgramInfoLog(prog, 4096));
            GlStateManager.glDeleteProgram(prog);
            return -1;
        }
        return prog;
    }

    // ------------------------------------------------------------------------------------------- stats and teardown

    /** Debug (antimatter_shaders.shadowStats): the last 10 s window, then the totals. */
    private void stats() {
        StringBuilder r = new StringBuilder();
        for (int k = 1; k < reasons.length; k++) {
            long w = reasons[k] - lastReasons[k];
            if (w > 0) {
                r.append(r.length() == 0 ? "" : ", ").append(REASON[k]).append(' ').append(w);
            }
        }
        long f = frames - lastFrames;
        long m = redraws - lastRedraws;
        long sm = spreadMaps - lastSpreadMaps;
        long ss = spreadSteps - lastSpreadSteps;
        Log.info(String.format(Locale.ROOT, "Shadow, last 10 s: %d frames, %d maps drawn (%s; %d of them spread over %d frames, %.1f ms a frame apart), "
                        + "render thread %.3f ms per map, %.3f ms per frame; GPU %.3f ms per draw%s; totals %d frames, %d maps, %.0f section layers per map; %s; Antimatter %s",
                f, m, r, sm, ss, frameNs / 1e6, m == 0 ? 0 : (redrawCpuNs - lastRedrawCpuNs) / 1e6 / m, f == 0 ? 0 : (cpuNs - lastCpuNs) / 1e6 / f,
                gpu == null ? 0 : gpu.avgNs() / 1e6, gpu == null || !gpu.supported() ? " (no timer)" : " (average, a whole map or one part)",
                frames, redraws, redraws == 0 ? 0.0 : (double) sections / redraws, redrawRule() + ", " + casters.stats(), ShaderBridge.terrainStats()));
        lastSpreadMaps = spreadMaps;
        lastSpreadSteps = spreadSteps;
        long lf = liveFrames - lastLiveFrames;
        if (lf > 0) {
            Log.info(String.format(Locale.ROOT, "Shadow live casters, last 10 s: %d frames (%d more kept them, %d figures and %d block entities now), render thread %.3f ms per frame (copy, casters, merge%s), GPU %.3f ms per frame%s",
                    lf, liveKept - lastLiveKept, casters.lastEntities, casters.lastBlockEntities, (liveCpuNs - lastLiveCpuNs) / 1e6 / lf, comp.isEmpty() ? "" : ", shadowcomp", gpuLive.avgNs() / 1e6,
                    gpuLive.supported() ? " (average)" : " (no timer)"));
        }
        if (tiles != null) {
            Log.info(String.format(Locale.ROOT, "Shadow tiles, last 10 s: %d tile restores, %d full seeds, %d frames with unmarked caster draws",
                    tileFrames - lastTileFrames, seedFrames - lastSeedFrames, tiles.unmarkedFrames - lastUnmarked));
            lastTileFrames = tileFrames;
            lastSeedFrames = seedFrames;
            lastUnmarked = tiles.unmarkedFrames;
        }
        lastLiveFrames = liveFrames;
        lastLiveKept = liveKept;
        lastLiveCpuNs = liveCpuNs;
        System.arraycopy(reasons, 0, lastReasons, 0, reasons.length);
        lastFrames = frames;
        lastRedraws = redraws;
        lastCpuNs = cpuNs;
        lastRedrawCpuNs = redrawCpuNs;
    }

    private void deleteTextures(Maps m) {
        for (int k = 0; k < m.transfers.length; k++) {
            if (m.transfers[k] > 0) GlStateManager._glDeleteFramebuffers(m.transfers[k]);
            m.transfers[k] = 0;
        }
        for (int i = 0; i < fboCount; i++) {
            GlStateManager._glDeleteFramebuffers(fboId[i]);
        }
        fboCount = 0;
        for (int f : many.values()) GlStateManager._glDeleteFramebuffers(f);
        many.clear();
        for (int k = -1; k < COLORS; k++) {
            for (int t : k < 0 ? new int[]{m.depth0, m.depth1} : new int[]{m.colorA[k], m.colorB[k]}) {
                if (t != 0) {
                    GlStateManager._deleteTexture(t);
                }
            }
        }
        m.depth0 = m.depth1 = 0;
        java.util.Arrays.fill(m.colorA, 0);
        java.util.Arrays.fill(m.colorB, 0);
        m.allocated = 0;
    }

    /** Both sets go, no map is being drawn, the matrices follow the camera again. */
    private void deleteAll() {
        if (tiles != null) tiles.reusable = false;
        if (live != null) {
            deleteTextures(live);
            live = null;
        }
        if (verifyRef != null) {
            deleteTextures(verifyRef);
            verifyRef = null;
        }
        if (verifyA != null) {
            org.lwjgl.system.MemoryUtil.memFree(verifyA);
            org.lwjgl.system.MemoryUtil.memFree(verifyB);
            verifyA = verifyB = null;
        }
        liveValid = false;
        deleteTextures(setA);
        if (setB != null) {
            deleteTextures(setB);
            setB = null;
        }
        read = draw = setA;
        part = -1;
        swapReady = false;
        valid = false;
        if (pinned) {
            pinned = false;
            if (state != null) {
                state.unpinShadow();
            }
        }
    }

    /** The map does not fit any more, the next picture draws it anew: the player is somewhere else than when it was drawn. */
    void outdated() {
        valid = false;
    }

    /** Bytes of graphics memory the maps take, about. */
    long bytes() {
        long n = 0;
        for (Maps m : new Maps[]{setA, setB, live, verifyRef}) {
            if (m == null || m.allocated == 0) continue;
            long texels = (long) m.allocated * m.allocated;
            n += texels * 4 * ((m.depth0 != 0 ? 1 : 0) + (m.depth1 != 0 ? 1 : 0));
            for (int k = 0; k < COLORS; k++) n += m.colorA[k] == 0 ? 0 : texels * Targets.texel(colorFormat[k][0]) * (m.colorB[k] != 0 ? 2 : 1);
        }
        return n;
    }

    /** Shaders off with the pipeline kept: the shadow maps go; the next shadow pass allocates them again (valid false). */
    void release() {
        deleteAll();
    }

    void close() {
        deleteAll();
        if (tiles != null) tiles.close();
        if (mergeProgram > 0) {
            GlStateManager.glDeleteProgram(mergeProgram);
        }
        if (mergeVao != 0) {
            GlStateManager._glDeleteVertexArrays(mergeVao);
        }
        mergeProgram = 0;
        mergeVao = 0;
        mergeLoc = -2;
        if (state != null && state.onUpdate == hook) {
            state.onUpdate = null;
        }
        if (copyRead != 0) {
            GlStateManager._glDeleteFramebuffers(copyRead);
            GlStateManager._glDeleteFramebuffers(copyDraw);
            copyRead = copyDraw = 0;
        }
        for (PackInstance i : byProgram.values()) {
            try {
                ShaderBridge.releaseShader(i);
                i.close();
            } catch (Throwable t) {
                Log.warn("closing " + i.role + ": " + t);
            }
        }
        byProgram.clear();
        java.util.Arrays.fill(instances, null);
        java.util.Arrays.fill(tried, false);
        for (Pipeline.Pass pass : comp) {
            if (pass.program != 0) GlStateManager.glDeleteProgram(pass.program);
        }
        comp.clear();
    }
}
