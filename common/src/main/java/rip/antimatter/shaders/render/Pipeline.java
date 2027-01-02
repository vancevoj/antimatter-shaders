package rip.antimatter.shaders.render;

import rip.antimatter.shaders.lamps.LampVolume;
import rip.antimatter.shaders.lamps.PlacedLamps;
import rip.antimatter.shaders.pack.NoiseVolume;
import rip.antimatter.shaders.glsl.Rebuild;
import rip.antimatter.shaders.CrashGuard;
import rip.antimatter.shaders.ShaderTrials;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.platform.TextureUtil;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferUploader;
import com.mojang.blaze3d.vertex.VertexFormat;
import rip.antimatter.shaders.Log;
import rip.antimatter.shaders.Progress;
import rip.antimatter.shaders.glsl.Mend;
import rip.antimatter.shaders.glsl.Translations;
import rip.antimatter.shaders.glsl.Translator;
import rip.antimatter.shaders.mixin.ShaderInstanceAccessor;
import rip.antimatter.shaders.pack.ProgramError;
import rip.antimatter.shaders.pack.PackInfo;
import rip.antimatter.shaders.pack.ShaderPack;
import rip.antimatter.shaders.uniform.FrameState;
import rip.antimatter.shaders.uniform.Uniforms;
import rip.antimatter.api.ShaderBridge;
import rip.antimatter.gpu.PortableGlsl;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import org.joml.Matrix4f;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL12C;
import org.lwjgl.opengl.GL13C;
import org.lwjgl.opengl.GL14C;
import org.lwjgl.opengl.GL15C;
import org.lwjgl.opengl.GL20C;
import org.lwjgl.opengl.GL30C;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * One loaded pack in one dimension: its targets, passes, gbuffers shader instances, textures and uniforms, and the
 * frame flow. Render thread only.
 *
 * <p>Frame flow (vanilla's level render, Fancy graphics):
 * <ol>
 *   <li>Level render start: frame values, targets sized, the main target bound so vanilla's clear hits the shared depth.</li>
 *   <li>After that clear: the pack's buffers cleared, the default gbuffers framebuffer bound (anything drawn with a
 *       vanilla shader lands in the pack's color buffer; every bind of the main target is sent here too).</li>
 *   <li>Before the sky: prepare passes (Iris order). Before the first terrain layer: the shadow pass. Before translucent terrain: depthtex1 copied, deferred passes.</li>
 *   <li>Hand: drawn without vanilla's depth clear, its depth squeezed in front (MC_HAND_DEPTH); depthtex2 copied first.</li>
 *   <li>End of the level render (after the hand): composite passes, then final into the main target.</li>
 * </ol>
 */
public final class Pipeline {
    private static int generations;
    private static final boolean REUSE_PASSES = !Boolean.getBoolean("antimatter_shaders.noPassReuse");
    private boolean opaqueDepth;
    private int materialMaps;

    public final ShaderPack pack;
    public final String folder;
    public final String dimension;
    final int gen;
    public final FrameState state = new FrameState();
    final Uniforms uniforms;
    final Targets targets = new Targets();
    /** The shadow pass (shadowtex, shadowcolor, shadow programs, shadowcomp). */
    final Shadow shadow = new Shadow(this);

    /** The pack draws real shadows: vanilla's round entity shadows are left out (Iris shows none then either). */
    public boolean dropsBlobShadows() {
        return shadow.active;
    }
    final List<Pass> prepare = new ArrayList<>();
    final List<Pass> deferred = new ArrayList<>();
    final List<Pass> composite = new ArrayList<>();
    Pass fin;
    /** Compute programs, images, storage buffers and what goes with them; null for a pack that has none of it here. */
    Compute compute;
    final Map<String, String> sources = new HashMap<>();
    private final Map<String, String> consts = new LinkedHashMap<>();
    /** Custom textures by stage name (gbuffers, deferred, composite, ...) and sampler name. */
    private final Map<String, Map<String, Integer>> custom = new HashMap<>();
    private static final String[] STAGE_NAMES = {"gbuffers", "deferred", "composite", "prepare", "begin", "setup", "shadowcomp"}; // the last four: Compute
    int colorBuffer;
    private int noise;
    private int normalsTex;
    private int specularTex;
    private int shadowDepth;
    private int shadowDepthCmp;
    private int shadowColor;
    private int vao;
    private int vbo;
    public boolean inWorld;
    /**
     * This frame renders the world below the window's size (render scale under 1): every pack buffer, the world depth
     * (the pack's own, not the main target's) and every world viewport are {@link #viewW} x {@link #viewH}, and the end
     * of the frame stretches the result onto the main target.
     */
    private boolean scaled;
    /** The world's size this frame: the window's at scale 1. Fixed for the frame (a lazy program can zero the targets). */
    private int viewW, viewH;
    /** The scale of the last "Render scale" log line. */
    private float loggedScale = -1f;
    private boolean handActive;
    private boolean preparedThisFrame;
    private boolean shadowThisFrame;
    private boolean deferredThisFrame;
    private int frame;
    private TerrainSample sample;
    private AtlasCycles animationCycles;
    private long atlasGeneration;

    public AtlasCycles animationCycles() {
        long generation = PbrAtlas.generation();
        if (animationCycles == null || atlasGeneration != generation) {
            animationCycles = new AtlasCycles();
            atlasGeneration = generation;
        }
        return animationCycles;
    }

    public boolean terrainSampleDrawn() {
        return sample != null && sample.skipDraw();
    }

    /** Debug profile: render stage of the last terrain layer begun. */
    private int labLayer;

    public void endLayer() {
        if (sample != null) sample.endLayer();
        // entities and block entities follow the last cutout layer
        if (GpuPasses.ON) GpuPasses.mark(labLayer == 10 ? "entities" : "world_other");
    }
    public final List<String> errors = new ArrayList<>();
    /** The pack's block, item and entity ids. */
    public Ids ids;
    /** Some program reads centerDepthSmooth: the centre depth is read back each frame. */
    private boolean centerDepthWanted;
    private final CenterDepth centerDepth = new CenterDepth();
    /**
     * Terrain (and shadow) programs read Antimatter's extended vertex: the pack's attributes (block ids, mid UV,
     * tangent, mid block) or its own vertex colour (oldLighting=false, separateAo=true). Translate those programs with
     * {@code Translator.Target.extended}.
     */
    public boolean extended;
    /** shaders.properties oldLighting and separateAo (OptiFine's defaults: false, false). */
    public boolean oldLighting, separateAo;
    /** The store keeps compact pack vertices for this pack: programs read mc_midTexCoord times 2^-16 (see Translator). */
    public boolean packedMid;
    /** What Antimatter's store keeps per vertex for this pack (null: nothing beyond vanilla's vertex). */
    public rip.antimatter.api.ShaderBridge.TerrainVertex terrainVertex;
    /** The programs that failed, with their driver messages mapped to pack files and lines (the error screen). */
    List<ProgramError> problems;
    /** particles.ordering: all before deferred, mixed (opaque before, translucent after), all after. */
    public static final int PARTICLES_BEFORE = 0;
    public static final int PARTICLES_MIXED = 1;
    public static final int PARTICLES_AFTER = 2;
    public int particleOrdering = PARTICLES_MIXED;
    /** shaders.properties sun, moon, sky, stars, weather (first value), rain.depth. */
    public boolean sun = true;
    public boolean moon = true;
    public boolean sky = true;
    public boolean stars = true;
    public boolean weather = true;
    public boolean rainDepth;
    final int maxGlsl;
    private final boolean groupVote;
    /** Distant Horizons' LODs through the pack's dh_ programs (null: no DH, no dh_ program, or not built yet). */
    public DhTerrain dh;
    private final DhComposite lod = new DhComposite();
    private static final boolean LOD_ALTERNATE = Boolean.getBoolean("antimatter_shaders.dhAlternate");
    private static final boolean LOD_COVERAGE = Boolean.getBoolean("antimatter_shaders.dhCoverage");
    private final Targets lodSnapshot = new Targets();
    private Pass lodPass, lodCoveragePass;
    private int lodSky, lodSurface, lodSamples, lodPackSky;
    private boolean lodSeen;
    private int lodDisplayed = -1;
    private long lodNextSample;
    private boolean lodFailed;

    /** A deferred, composite or final pass. */
    static final class Pass {
        final String name;
        final int program;
        final int[] drawBuffers;
        final Map<String, int[]> samplers;
        final Uniforms.Plan plan;
        final int locMv, locProj, locTexMat, locFogStart, locFogEnd, locFogColor, locColorMod;
        boolean unitsSet;
        PassTargets outputs;
        /** What runs before it ({@link Compute}). A step may be made of that alone: {@link #program} is 0 then. */
        List<Compute.Dispatch> computes;
        Compute.Access access;
        Blending blending;
        /** Buffers whose mipmaps this pass reads ({@code const bool colortexNMipmapEnabled = true;}), empty for none. */
        int[] mipmaps = new int[0];
        int generateMipmaps = 0xffff;
        /** Debug profile label (stage:name), made on first use with it on. */
        String lab;

        Pass(String name, int program, int[] drawBuffers, Map<String, int[]> samplers, Uniforms.Plan plan) {
            this.name = name;
            this.program = program;
            this.drawBuffers = drawBuffers;
            this.samplers = samplers;
            this.plan = plan;
            if (program == 0) {
                locMv = locProj = locTexMat = locFogStart = locFogEnd = locFogColor = locColorMod = -1;
                return;
            }
            locMv = GL20C.glGetUniformLocation(program, "ModelViewMat");
            locProj = GL20C.glGetUniformLocation(program, "ProjMat");
            locTexMat = GL20C.glGetUniformLocation(program, "TextureMat");
            locFogStart = GL20C.glGetUniformLocation(program, "FogStart");
            locFogEnd = GL20C.glGetUniformLocation(program, "FogEnd");
            locFogColor = GL20C.glGetUniformLocation(program, "FogColor");
            locColorMod = GL20C.glGetUniformLocation(program, "ColorModulator");
        }
    }

    private Pipeline(ShaderPack pack, String dimension, int maxGlsl, List<ProgramError> problems) {
        this.pack = pack;
        this.problems = problems;
        this.dimension = dimension;
        this.folder = pack.folderFor(dimension);
        this.gen = ++generations;
        this.maxGlsl = maxGlsl;
        this.groupVote = Card.now().groupVote();
        this.uniforms = new Uniforms(pack, state);
    }

    /** Where programs that fail from now on are told. */
    public void problems(List<ProgramError> into) {
        problems = into;
    }

    /** Everything the texts of a pack need to know about the graphics card is asked now. Render thread. */
    public static void ask() {
        Card.ask();
    }

    /** This computer has what compute programs, images and storage buffers of packs need. */
    public static boolean computeHere() {
        return Compute.here();
    }

    /**
     * The first half of a build, only text: any thread, while the game goes on with the picture it had. After it, on the render thread, {@link #hand};
     * then {@link #worldTexts} on any thread; then, on the render thread again, {@link #startNext} until it has nothing left, {@link #linking} until the driver is
     * through, {@link #finish} and {@link #warmNext} until everything of the first picture is there. {@link Card#ask} comes before all. Whoever stops in between
     * closes it on the render thread. Failed programs go to {@code problems} as they happen.
     */
    public static Pipeline texts(ShaderPack pack, String dimension, int maxGlsl, List<ProgramError> problems) throws IOException {
        Pipeline p = new Pipeline(pack, dimension, maxGlsl, problems);
        p.texts();
        return p;
    }

    private static final Pattern BUFFER_NAME = Pattern.compile("\\b(colortex\\d+|gcolor|gdepth|gnormal|composite|gaux[1-4])\\b");

    /** The graphics driver can move the viewport by parts of a pixel. Render thread. */
    public static boolean joinsPossible() {
        return FullSize.possible();
    }

    /** The full size is put together from small pictures ({@link rip.antimatter.shaders.glsl.Rebuild}); else null. */
    private FullSize full;

    /** Every frame is moved by another part of a pixel: nothing of an earlier one can stand in for it. */
    boolean joins() {
        return full != null;
    }

    /** The full screen programs in their order, what is left of every stage after the preprocessor, and the translations. Gone after {@link #finish}. */
    private Map<String, ShaderPack.Program> passPrograms = new LinkedHashMap<>();
    private Map<String, List<String>> liveOf = new HashMap<>();
    private List<Object> translated;
    private Map<String, PendingPass> pending = new LinkedHashMap<>();
    private int inputs;
    private boolean anyPass;

    private void texts() throws IOException {
        targets.sizes = this::bufferSize;
        if (pack.joins) full = new FullSize(this);
        pack.changes = full == null ? null : full.texts::change;
        compute = Compute.of(this);
        if (compute != null) {
            shadow.higherColors();
            targets.stored = compute.stored();
            if (full != null) full.texts.change(compute.info);
        }
        // every program this pack runs here, for its directives and the buffers it touches
        List<ShaderPack.Program> programs = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (Roles.Role role : Roles.ALL) {
            if (!seen.add(role.program())) {
                continue;
            }
            ShaderPack.Program prog = pack.resolve(folder, role.program());
            if (prog != null && seen.add("=" + prog.name())) {
                programs.add(prog);
            }
        }
        if (pack.standard().containsKey("DISTANT_HORIZONS")) {
            // Distant Horizons' programs: the buffers they write and the constants they declare
            for (String n : DhTerrain.roles()) {
                ShaderPack.Program prog = pack.resolve(folder, n);
                if (prog != null && seen.add("=" + prog.name())) {
                    programs.add(prog);
                }
            }
        }
        inputs = LOD_COVERAGE || LOD_ALTERNATE ? PassTargets.HAND | PassTargets.OPAQUE : 0;
        if (!REUSE_PASSES || !ShaderTrials.enabled("shaders.packInputs")) inputs |= PassTargets.OPAQUE | PbrAtlas.BOTH;
        for (String macro : pack.macros.values()) inputs |= PassTargets.inputs(macro);
        inputs = lazyInputs(inputs, programs);
        inputs = lazyInputs(inputs, shadow.programs());
        List<String> passNames = new ArrayList<>();
        if (compute == null) {
            passNames.addAll(pack.passes(folder, "prepare"));
            passNames.addAll(pack.passes(folder, "deferred"));
            passNames.addAll(pack.passes(folder, "composite"));
            if (pack.has(folder, "final")) {
                passNames.add("final");
            }
        } else {
            passPrograms.putAll(compute.fullscreen());
            programs.addAll(passPrograms.values());
        }
        for (String n : passNames) {
            ShaderPack.Program prog = pack.program(folder, n);
            passPrograms.put(n, prog);
            programs.add(prog);
        }
        anyPass = !passNames.isEmpty();
        // the preprocessor over every stage once (it ran three times per stage before: directives, draw buffers, again
        // at each compile)
        long tj = System.nanoTime();
        List<ShaderPack.Program> all = new ArrayList<>(programs);
        all.addAll(shadow.programs());
        List<String> stages = new ArrayList<>(new java.util.LinkedHashSet<>(all.stream().flatMap(pr -> java.util.stream.Stream.of(pr.vsh(), pr.fsh())).toList()));
        Progress.begin(Progress.Step.READING, stages.size(), .02f, .2f);
        List<Object> liveLists = parallel(stages, stage -> {
            List<String> live = pack.live(stage);
            Progress.one();
            return live;
        });
        for (int k = 0; k < stages.size(); k++) {
            @SuppressWarnings("unchecked")
            List<String> l = (List<String>) result(liveLists.get(k));
            liveOf.put(stages.get(k), l);
        }
        sample = full != null || compute != null ? null : TerrainSample.create(this, liveOf); // it repeats movements of the pack's own
        translateNs += System.nanoTime() - tj;
        Set<Integer> used = new HashSet<>();
        used.add(0);
        for (ShaderPack.Program prog : programs) {
            for (String stage : new String[]{prog.vsh(), prog.fsh()}) {
                List<String> live = liveOf.get(stage);
                consts.putAll(ShaderPack.constDirectives(live));
                for (String line : live) {
                    Matcher m = BUFFER_NAME.matcher(line);
                    while (m.find()) {
                        int i = ShaderPack.bufferIndex(m.group(1));
                        if (i >= 0) {
                            used.add(i);
                        }
                    }
                    shadow.scan(line);
                }
            }
            int[] db = ShaderPack.drawBuffers(liveOf.get(prog.fsh()));
            if (db != null) {
                for (int i : db) {
                    if (i >= 0 && i < 16) {
                        used.add(i);
                    }
                }
            }
        }
        // the shadow programs: their directives and the buffers they read (their draw buffers are shadowcolor ones)
        for (ShaderPack.Program prog : shadow.programs()) {
            for (String stage : new String[]{prog.vsh(), prog.fsh()}) {
                List<String> live = liveOf.get(stage);
                consts.putAll(ShaderPack.constDirectives(live));
                for (String line : live) {
                    Matcher m = BUFFER_NAME.matcher(line);
                    while (m.find()) {
                        int i = ShaderPack.bufferIndex(m.group(1));
                        if (i >= 0) {
                            used.add(i);
                        }
                    }
                    shadow.scan(line);
                }
            }
        }
        if (compute != null) {
            consts.putAll(compute.info.consts);
            for (int i = 0; i < 16; i++) if (compute.info.targets[i].used) used.add(i);
        }
        for (int i : used) {
            String fmt = constFor(i, "Format");
            if (fmt == null && i == 1 && used.contains(1)) {
                fmt = "RGBA32F"; // gdepth: higher precision (shaders.txt)
            }
            targets.declare(i, fmt);
            String clear = constFor(i, "Clear");
            if ("false".equals(clear)) {
                targets.buffers[i].clear = false;
            }
            String cc = constFor(i, "ClearColor");
            if (cc != null) {
                targets.buffers[i].clearColor = vec4(cc);
            }
        }
        if (full != null) full.texts.alone(passPrograms, i -> targets.buffers[i] != null && !targets.buffers[i].clear, liveOf);
        ids = Ids.load(pack);
        state.ids = ids;
        oldLighting = "true".equals(prop("oldLighting"));
        separateAo = "true".equals(prop("separateAo"));
        // vanilla's vertex colour already has face shade and smooth lighting in it: any other lighting needs the extra data
        // block.properties layer.* moves blocks to other chunk layers: the programs read the pack stream for them too
        extended = readsExtended() || !oldLighting || separateAo || floatConst("ambientOcclusionLevel", 1f) != 1f || ids.layerMoves != null;
        // every OptiFine format pack reads the pack stream (Normal at least): its data while the pack is selected
        terrainVertex = terrainVertex(pack, folder, ids);
        packedMid = packed(terrainVertex);
        String order = pack.props.get("particles.ordering");
        String before = pack.props.get("particles.before.deferred");
        if (order != null) {
            particleOrdering = switch (order.trim()) {
                case "before" -> PARTICLES_BEFORE;
                case "after" -> PARTICLES_AFTER;
                default -> PARTICLES_MIXED;
            };
        } else if (before != null) {
            particleOrdering = "true".equals(before.trim()) ? PARTICLES_BEFORE : PARTICLES_AFTER;
        } else {
            // Iris: mixed without deferred passes, after with them
            particleOrdering = pack.passes(folder, "deferred").isEmpty() ? PARTICLES_MIXED : PARTICLES_AFTER;
        }
        sun = !"false".equals(prop("sun"));
        moon = !"false".equals(prop("moon"));
        sky = !"false".equals(prop("sky"));
        stars = !"false".equals(prop("stars"));
        String w = prop("weather");
        weather = w == null || !w.split("\\s+")[0].equals("false");
        rainDepth = "true".equals(prop("rain.depth"));
        state.sunPathRotation = floatConst("sunPathRotation", 0f);
        state.shadowDistance = floatConst("shadowDistance", 160f);
        if (!consts.containsKey("shadowDistance")) {
            // no const in the pack: its GLSL never sees the distance, so the Shadow quality cap applies to the default
            // (a literal const is already capped in the pack's source by ShadowLimit)
            state.shadowDistance = pack.shadowLimit.distance(state.shadowDistance);
        }
        float entities = floatConst("entityShadowDistanceMul", 1f);
        state.entityShadowDistance = state.shadowDistance * Math.min(1, entities > 0 ? entities : 1);
        state.shadowIntervalSize = floatConst("shadowIntervalSize", 2f);
        state.wetnessHalfLife = floatConst("wetnessHalflife", 600f);
        state.drynessHalfLife = floatConst("drynessHalflife", 200f);
        state.eyeBrightnessHalfLife = floatConst("eyeBrightnessHalflife", 10f);

        // where things drawn with vanilla's own shaders land: the pack's color buffer
        ShaderPack.Program tex = pack.resolve(folder, "gbuffers_textured");
        if (tex == null) {
            tex = pack.resolve(folder, "gbuffers_terrain");
        }
        int[] texDb = tex == null ? null : ShaderPack.drawBuffers(pack.live(tex.fsh()));
        colorBuffer = texDb != null && texDb.length > 0 ? texDb[0] : 0;
        if (targets.buffers[colorBuffer] == null) {
            targets.declare(colorBuffer, null);
        }

        // every pass translated, then handed to the driver before any status is read (a driver with
        // KHR_parallel_shader_compile works on all of them at once; binaries from Antimatter's program cache skip the
        // compile)
        long tt = System.nanoTime();
        Progress.begin(Progress.Step.TRANSLATING, passPrograms.size(), .2f, .3f);
        translated = parallel(new ArrayList<>(passPrograms.values()), pr -> {
            Object made = translatePass(pr, liveOf.get(pr.fsh()));
            Progress.one();
            return made;
        });
        if (compute != null) compute.texts();
        if (full != null) translatePass(FullSize.JOIN, pack.live(FullSize.JOIN.fsh()));
        translateNs += System.nanoTime() - tt;
        noise(noiseSize());
    }

    /** What the texts need on the card, and the full screen programs handed to the driver. Render thread. */
    public void hand() throws IOException {
        CrashGuard.stage("textures");
        textures();
        driverThreads();
        starter = this;
        if (compute != null) compute.start(); // before the shadow pass is set up, which takes those of shadowcomp
        CrashGuard.stage("shadow setup");
        shadow.setup(consts);
        passes = passPrograms.size();
        Progress.begin(Progress.Step.COMPILING, passes + first().length, .3f, 1);
        int pi = 0;
        for (Map.Entry<String, ShaderPack.Program> e : passPrograms.entrySet()) {
            CrashGuard.stage("compiling " + e.getKey());
            Object made = translated.get(pi++);
            Progress.alive();
            if (made instanceof TranslatedPass t && send(t.result.vsh, t.result.gsh, t.result.fsh)) {
                pending.put(e.getKey(), null); // asked for in finish(), when it is through
                continue;
            }
            PendingPass pp = startPass(e.getValue(), made);
            if (pp != null) {
                pending.put(e.getKey(), pp);
            }
        }
        if (full != null) startAhead(FullSize.JOIN);
    }

    /** One of our own full screen programs on its way before {@link #compilePass} makes it. */
    private void startAhead(ShaderPack.Program prog) {
        Translator.Result r = translatePass(prog, pack.live(prog.fsh())).result;
        send(r.vsh, r.gsh, r.fsh);
    }

    private static final List<String> RAW = List.of("Position", "UV0");

    private static String key(String vsh, String gsh, String fsh) {
        return CrashGuard.key(ShaderBridge.programKey("pass", "Position,UV0", vsh, gsh, fsh), vsh, gsh, fsh);
    }

    /** It only leaves finished programs behind: nothing is started by itself, all of it waits for {@link #startNext}, and nothing goes to the graphics card besides. */
    boolean rehearsal;

    public void rehearse() {
        rehearsal = true;
    }

    /** A full screen program on its way, or among those that wait. False: whoever needs it makes it. */
    boolean send(String vsh, String gsh, String fsh) {
        if (!rehearsal) return ahead(vsh, gsh, fsh);
        queue(vsh, gsh, fsh);
        return true;
    }

    /** {@code fsh} null: {@code vsh} is a compute program. */
    void queue(String vsh, String gsh, String fsh) {
        synchronized (ahead) {
            ahead.add(new Ahead(vsh, gsh, fsh, null, false, false, false));
        }
    }

    /** A full screen program's text goes among those that wait. */
    void queue(ShaderPack.Program prog) {
        try {
            Translator.Result r = translatePass(prog, pack.live(prog.fsh())).result;
            queue(r.vsh, r.gsh, r.fsh);
        } catch (RuntimeException e) {
            // told when it is made
        }
    }

    /**
     * A program that is not one of the game's kind is made where nobody waits for it: {@link #startLink0} finds it finished. False: it cannot be (an older core, a
     * driver that keeps no programs), whoever needs it makes it.
     */
    static boolean ahead(String vsh, String gsh, String fsh) {
        String key = key(vsh, gsh, fsh);
        try {
            return key != null && ShaderBridge.startProgram(key, vsh, gsh, fsh, RAW);
        } catch (LinkageError olderCore) {
            return false;
        }
    }

    /** Of {@link #finish} while it is under way. */
    private List<ShaderPack.Program> order;
    private int paired;
    private final List<Pass> begin = new ArrayList<>();

    /** The full screen programs are linked: everything else but the programs of the world. Until {@code until} (System.nanoTime), then it goes on with the next call. True: all done. Render thread. */
    public boolean finish(long until) throws IOException {
        if (order == null) {
            shadow.link();
            order = new ArrayList<>(passPrograms.values());
        }
        for (var i = pending.entrySet().iterator(); i.hasNext(); ) {
            if (System.nanoTime() >= until) return false; // between two pictures there is no time for all of them
            Map.Entry<String, PendingPass> e = i.next();
            CrashGuard.stage("linking " + e.getKey());
            ShaderPack.Program prog = passPrograms.get(e.getKey());
            PendingPass pp = e.getValue() != null ? e.getValue() : startPass(prog, translated.get(order.indexOf(prog)));
            Pass p = pp == null ? null : finishPass(pp);
            i.remove();
            Progress.one();
            Progress.alive();
            if (p == null) {
                continue;
            }
            String n = e.getKey();
            inputs |= inputs(p);
            if (!n.equals("final")) {
                p.outputs = new PassTargets(n, p.drawBuffers, pack.props, value("scale." + n));
                paired |= p.outputs.paired();
            }
            if (n.startsWith("begin")) {
                begin.add(p);
            } else if (n.startsWith("prepare")) {
                prepare.add(p);
            } else if (n.startsWith("deferred")) {
                deferred.add(p);
            } else if (n.startsWith("composite")) {
                composite.add(p);
            } else {
                fin = p;
            }
        }
        if (compute != null) {
            List<Pass> last = new ArrayList<>(fin == null ? List.of() : List.of(fin));
            compute.arrange(begin);
            compute.arrange("prepare", prepare);
            compute.arrange("deferred", deferred);
            compute.arrange("composite", composite);
            compute.arrange("final", last);
            fin = last.isEmpty() ? null : last.get(0);
            paired |= compute.paired();
            for (List<Pass> l : List.of(begin, prepare, deferred, composite, last)) {
                for (Pass p : l) {
                    if (p.outputs != null) paired |= p.outputs.paired();
                    if (p.computes != null) for (Compute.Dispatch d : p.computes) inputs |= inputs(d.pass());
                }
            }
        }
        order = null;
        if (!errors.isEmpty() && prepare.isEmpty() && deferred.isEmpty() && composite.isEmpty() && fin == null && anyPass) {
            throw new IOException("no pass of " + pack.src.name + " compiled: " + errors.get(0));
        }
        if (full != null) {
            full.programs();
            inputs |= PassTargets.OPAQUE;
        }
        boolean beforeHand = (inputs & PassTargets.HAND) != 0;
        opaqueDepth = (inputs & PassTargets.OPAQUE) != 0;
        materialMaps = atlasMaps ? PbrAtlas.BOTH : inputs & PbrAtlas.BOTH;
        targets.plan(paired, beforeHand, opaqueDepth);
        if (compute == null && REUSE_PASSES && ShaderTrials.enabled("shaders.packMipmaps")) {
            planMipmaps(prepare, null);
            planMipmaps(deferred, null);
            planMipmaps(composite, fin);
        }
        if (pack.standard().containsKey("DISTANT_HORIZONS")) {
            dh = DhTerrain.create(this);
            if (dh == null) throw new IOException("Both distant terrain programs must link");
        } else if (rip.antimatter.shaders.compat.DistantHorizons.active() && DhTerrain.joins(pack, folder)) {
            dh = DhTerrain.join(this);
        }
        StringBuilder fmts = new StringBuilder();
        for (Targets.Buffer b : targets.buffers) {
            if (b != null) {
                fmts.append(' ').append(b.index).append(':').append(Integer.toHexString(b.internal)).append(b.clear ? "" : "(keep)").append(targets.paired(b.index) ? "" : "(single)");
            }
        }
        Log.info("Pipeline " + pack.src.name + " (" + folder + "): buffers" + fmts + ", opaque depth " + opaqueDepth
                + ", before hand depth " + beforeHand + ", material map mask " + materialMaps
                + ", color buffer " + colorBuffer + ", passes prepare "
                + names(prepare) + " deferred " + names(deferred) + " composite " + names(composite) + " final " + (fin != null)
                + ", " + pack.custom.size() + " custom uniforms, " + shadow.describe());
        passPrograms = null;
        liveOf = null;
        translated = null;
        pending = null;
        begin.clear();
        return true;
    }

    /** Debug: false leaves packs without compute programs without the pack's rules for blending, as up to 0.4.3. */
    private static final boolean BLEND_ALL = !"false".equals(System.getProperty("antimatter_shaders.blendAll"));

    /** The pack's rules for {@code asked}, else for the program that stands in for it. */
    private Blending blending(String asked, String program, int[] outputs) {
        if (compute != null) return compute.blending(asked, outputs);
        if (!BLEND_ALL || asked.startsWith("shadow")) return null;
        Map<Integer, PackInfo.Blend> rules = PackInfo.blends(pack, asked);
        return Blending.of(rules != null ? rules : PackInfo.blends(pack, program), outputs);
    }

    private static boolean threadsAsked;

    /**
     * NVIDIA's driver only compiles on threads of its own when it was told how many: 52 programs of Reverie were there after
     * 1.9 s instead of 4.3 s.
     */
    private static void driverThreads() {
        if (threadsAsked) return;
        threadsAsked = true;
        var caps = org.lwjgl.opengl.GL.getCapabilities();
        int n = Integer.getInteger("antimatter_shaders.driverThreads", Math.max(1, Math.min(12, Runtime.getRuntime().availableProcessors() / 2)));
        if (n < 0) return; // debug: as the driver has it
        if (caps.GL_KHR_parallel_shader_compile) org.lwjgl.opengl.KHRParallelShaderCompile.glMaxShaderCompilerThreadsKHR(n);
        else if (caps.GL_ARB_parallel_shader_compile) org.lwjgl.opengl.ARBParallelShaderCompile.glMaxShaderCompilerThreadsARB(n);
    }

    /** In fullscreen programs depthtex0 and gdepthtex read the live main depth instead. */
    private static int inputs(Pass p) {
        return (p.samplers.containsKey("depthtex2") ? PassTargets.HAND : 0) | (p.samplers.containsKey("depthtex1") ? PassTargets.OPAQUE : 0)
                | (p.samplers.containsKey("normals") ? PbrAtlas.NORMAL : 0) | (p.samplers.containsKey("specular") ? PbrAtlas.SPECULAR : 0);
    }

    private static int lazyInputs(int inputs, Iterable<ShaderPack.Program> programs) {
        for (ShaderPack.Program program : programs) {
            if (inputs == PassTargets.ALL_INPUTS) break;
            inputs |= PassTargets.inputs(program.vsh()) | PassTargets.inputs(program.gsh()) | PassTargets.inputs(program.fsh());
        }
        return inputs;
    }

    private static void planMipmaps(List<Pass> passes, Pass last) {
        PassTargets.Mipmaps levels = new PassTargets.Mipmaps();
        for (Pass pass : passes) pass.generateMipmaps = levels.required(pass.mipmaps, pass.outputs);
        if (last != null) last.generateMipmaps = levels.required(last.mipmaps, null);
    }

    /** A property with the values of the pack's options in place of their names. */
    private String value(String key) {
        String v = prop(key);
        return v == null ? null : pack.withOptions(v);
    }

    /** size.buffer by any of a buffer's names. */
    private String bufferSize(int i) {
        String v = value("size.buffer.colortex" + i);
        return v != null || i >= LEGACY_BUFFER_NAMES.length ? v : value("size.buffer." + LEGACY_BUFFER_NAMES[i]);
    }

    private String prop(String key) {
        String v = pack.props.get(key);
        return v == null ? null : v.trim();
    }

    private static final Pattern EXT_DECL = Pattern.compile("\\b(attribute|in)\\b[^;]*\\b(mc_Entity|mc_midTexCoord|at_tangent|at_midBlock)\\b");

    /**
     * The terrain vertex for these ids: packed (only the extended attributes the pack's terrain and shadow programs
     * declare, see {@link #extMask}) when Antimatter keeps compact pack vertices, else the full one.
     */
    static ShaderBridge.TerrainVertex terrainVertex(ShaderPack pack, String folder, Ids ids) throws IOException {
        if (!packCompact()) {
            return new ShaderBridge.TerrainVertex(ids.blockStates, ids.layerMoves);
        }
        return new ShaderBridge.TerrainVertex(ids.blockStates, ids.layerMoves, ShaderBridge.layered(extMasks(pack, folder, ids.layerMoves != null)));
    }

    /** The programs drawing each chunk layer of the store ({@code ShaderBridge.LAYER_*} code): its gbuffers and shadow program. */
    private static final String[][] LAYER_PROGRAMS = {
            {},
            {"gbuffers_terrain_solid", "shadow_solid"},
            {"gbuffers_terrain_cutout", "shadow_cutout"},
            {"gbuffers_terrain_cutout", "shadow_cutout"},
            {"gbuffers_water", "shadow_water"},
    };

    /**
     * {@link #extMask} per chunk layer: index = {@code ShaderBridge.LAYER_*} code (1 to 4), each from the programs that
     * draw that layer ({@link #LAYER_PROGRAMS}). The pack's colour is kept in every layer or none.
     */
    public static int[] extMasks(ShaderPack pack, String folder, boolean layerMoves) throws IOException {
        int[] out = new int[5];
        boolean colour = (extMask(pack, folder, layerMoves) & ShaderBridge.ATTR_COLOR) != 0;
        for (int code = 1; code < out.length; code++) {
            out[code] = declared(pack, folder, List.of(LAYER_PROGRAMS[code])) | (layerMoves ? ShaderBridge.ATTR_MID_BLOCK : 0)
                    | (colour ? ShaderBridge.ATTR_COLOR : 0);
        }
        return out;
    }

    /** mc_midTexCoord, at_tangent, at_midBlock declared in live code by these programs (after fallbacks). */
    private static int declared(ShaderPack pack, String folder, Iterable<String> programs) throws IOException {
        int mask = 0;
        for (String n : programs) {
            ShaderPack.Program prog = pack.resolve(folder, n);
            if (prog == null) {
                continue;
            }
            for (String line : pack.live(prog.vsh())) {
                for (int i = 0; i < EXT_NAMES.length; i++) {
                    if (EXT_NAMES[i].matcher(line).find()) {
                        mask |= 1 << i; // ATTR_MID_TEX, ATTR_TANGENT, ATTR_MID_BLOCK
                    }
                }
            }
        }
        return mask;
    }

    /** Antimatter keeps compact pack vertices (an older core without the switch: never). */
    public static boolean packCompact() {
        return PACK_COMPACT;
    }

    /** The core's switch, read once (a property read at its class init; an older core throws on every call). */
    private static final boolean PACK_COMPACT = readPackCompact();

    private static boolean readPackCompact() {
        try {
            return ShaderBridge.packCompact();
        } catch (LinkageError olderCore) {
            return false;
        }
    }

    /**
     * {@code tv} is a packed terrain vertex. Only asked of the core when it has compact pack vertices: an older core's
     * TerrainVertex has no {@code packed()} (and every terrain vertex made for it is full).
     */
    public static boolean packed(ShaderBridge.TerrainVertex tv) {
        return tv != null && PACK_COMPACT && tv.packed();
    }

    /** {@code tv}'s attribute sets, {@link ShaderBridge#FULL} for a full one or on an older core without them. */
    public static int attributes(ShaderBridge.TerrainVertex tv) {
        return PACK_COMPACT ? tv.attributes() : ShaderBridge.FULL;
    }

    private static final Pattern[] EXT_NAMES = {
            Pattern.compile("\\b(attribute|in)\\b[^;]*\\bmc_midTexCoord\\b"),
            Pattern.compile("\\b(attribute|in)\\b[^;]*\\bat_tangent\\b"),
            Pattern.compile("\\b(attribute|in)\\b[^;]*\\bat_midBlock\\b"),
    };

    /**
     * The extended attributes ({@code ShaderBridge.ATTR_*}) a compact pack stream keeps for this pack: mc_midTexCoord,
     * at_tangent and at_midBlock where a terrain or shadow program of the folder declares them in live code (at_midBlock
     * also for layer moves), and the pack's vertex colour unless the translation reads vanilla's colour as it is
     * (oldLighting without separateAo or an ambientOcclusionLevel). A program that turns out to declare more when it is
     * translated widens it ({@link #noteExt}).
     */
    static int extMask(ShaderPack pack, String folder, boolean layerMoves) throws IOException {
        int mask = layerMoves ? ShaderBridge.ATTR_MID_BLOCK : 0;
        boolean aoConst = false;
        for (String n : terrainPrograms()) {
            ShaderPack.Program prog = pack.resolve(folder, n);
            if (prog == null) {
                continue;
            }
            for (String line : pack.live(prog.vsh())) {
                for (int i = 0; i < EXT_NAMES.length; i++) {
                    if (EXT_NAMES[i].matcher(line).find()) {
                        mask |= 1 << i; // ATTR_MID_TEX, ATTR_TANGENT, ATTR_MID_BLOCK
                    }
                }
                aoConst |= line.contains("ambientOcclusionLevel");
            }
            for (String line : pack.live(prog.fsh())) {
                aoConst |= line.contains("ambientOcclusionLevel");
            }
        }
        String old = pack.props.get("oldLighting");
        String sep = pack.props.get("separateAo");
        boolean vanillaColour = old != null && "true".equals(old.trim()) && !(sep != null && "true".equals(sep.trim())) && !aoConst;
        if (!vanillaColour) {
            mask |= ShaderBridge.ATTR_COLOR;
        }
        return mask;
    }

    /** The programs that draw the region store's terrain: the terrain gbuffers roles and the shadow programs. */
    private static Set<String> terrainPrograms() {
        Set<String> names = new java.util.LinkedHashSet<>();
        for (Roles.Role r : Roles.ALL) {
            if (r.terrain()) {
                names.add(r.program());
            }
        }
        names.add("shadow");
        names.add("shadow_solid");
        names.add("shadow_cutout");
        names.add("shadow_water");
        return names;
    }

    /**
     * A terrain or shadow program drawing chunk layer {@code layerCode} ({@code ShaderBridge.LAYER_*}, 0 for a layer
     * without one) declared these extended attributes ({@link Translator.Result#extAttributes}): a packed terrain vertex
     * that leaves one of them out for that layer is widened, so the store keeps it (it rebuilds its sections).
     */
    void noteExt(int layerCode, int declared) {
        ShaderBridge.TerrainVertex tv = terrainVertex;
        if (!packed(tv)) {
            return;
        }
        int add = declared & 15 & ~tv.layerAttributes(layerCode);
        if (add == 0) {
            return;
        }
        int attrs = tv.attributes() | add; // the union serves every layer without its own set
        if ((attrs & ShaderBridge.ATTR_LAYERED) != 0 && layerCode >= 1 && layerCode <= 4) {
            attrs |= add << 4 * layerCode;
        }
        ShaderBridge.TerrainVertex wider = new ShaderBridge.TerrainVertex(tv.blockIds(), tv.layers(), attrs);
        terrainVertex = wider;
        Log.info("Compact pack vertices: a program of layer " + layerCode + " declares extended attributes " + Integer.toBinaryString(add)
                + " beyond " + Integer.toBinaryString(tv.layerAttributes(layerCode)) + ", the pack stream keeps them");
        // the core may hold an equal terrain vertex made while shaders were off (Shaders keeps that one when the values
        // match): compared by value, so a program compiled late (a shadow program) still widens the stream it draws
        ShaderBridge.TerrainVertex cur = ShaderBridge.terrainVertex();
        if (cur == tv || cur != null && java.util.Arrays.equals(cur.blockIds(), tv.blockIds())
                && java.util.Arrays.equals(cur.layers(), tv.layers()) && attributes(cur) == tv.attributes()) {
            ShaderBridge.setTerrainVertex(wider);
        }
    }

    /** The ShaderBridge.LAYER_* code of a terrain role (0 for tripwire). */
    static int layerCode(String role) {
        return switch (role) {
            case "solid" -> ShaderBridge.LAYER_SOLID;
            case "cutout_mipped" -> ShaderBridge.LAYER_CUTOUT_MIPPED;
            case "cutout" -> ShaderBridge.LAYER_CUTOUT;
            case "translucent" -> ShaderBridge.LAYER_TRANSLUCENT;
            default -> 0;
        };
    }

    /** Does a terrain or shadow program here declare one of the extended vertex attributes (in live code)? */
    private boolean readsExtended() throws IOException {
        java.util.Set<String> names = new java.util.LinkedHashSet<>();
        for (Roles.Role r : Roles.ALL) {
            if (r.terrain()) {
                names.add(r.program());
            }
        }
        names.add("shadow");
        names.add("shadow_solid");
        names.add("shadow_cutout");
        for (String n : names) {
            ShaderPack.Program prog = pack.resolve(folder, n);
            if (prog == null) {
                continue;
            }
            for (String line : pack.live(prog.vsh())) {
                if (EXT_DECL.matcher(line).find()) {
                    return true;
                }
            }
        }
        return false;
    }

    static List<String> names(List<Pass> l) {
        List<String> n = new ArrayList<>();
        for (Pass p : l) {
            n.add(p.name);
        }
        return n;
    }

    private String constFor(int index, String suffix) {
        String[] names = switch (index) {
            case 0 -> new String[]{"colortex0", "gcolor"};
            case 1 -> new String[]{"colortex1", "gdepth"};
            case 2 -> new String[]{"colortex2", "gnormal"};
            case 3 -> new String[]{"colortex3", "composite"};
            case 4 -> new String[]{"colortex4", "gaux1"};
            case 5 -> new String[]{"colortex5", "gaux2"};
            case 6 -> new String[]{"colortex6", "gaux3"};
            case 7 -> new String[]{"colortex7", "gaux4"};
            default -> new String[]{"colortex" + index};
        };
        for (String n : names) {
            String v = consts.get(n + suffix);
            if (v != null) {
                return v.trim();
            }
        }
        return null;
    }

    float floatConst(String name, float def) {
        String v = consts.get(name);
        if (v == null) {
            return def;
        }
        try {
            return (float) rip.antimatter.shaders.pack.Cpp.number(v);
        } catch (RuntimeException e) {
            return def;
        }
    }

    static float[] vec4(String text) {
        // without the word in front: its own 4 is no number of the colour
        Matcher m = Pattern.compile("-?[0-9]*\\.?[0-9]+(?:[eE][-+]?[0-9]+)?").matcher(text.replaceFirst("^\\s*vec\\d\\s*\\(", ""));
        float[] v = new float[4];
        int n = 0;
        while (m.find() && n < 4) {
            v[n++] = Float.parseFloat(m.group());
        }
        if (n == 1) {
            v[1] = v[2] = v[3] = v[0];
        }
        return v;
    }

    // ------------------------------------------------------------------------------------------- gbuffers roles

    private final PackInstance[] byRole = new PackInstance[Roles.COUNT];
    private final boolean[] vanillaRole = new boolean[Roles.COUNT];
    /** Instances by program, format and alpha test: roles that resolve alike share one (one GL program). */
    private final Map<String, PackInstance> shared = new java.util.concurrent.ConcurrentHashMap<>();
    private final List<PackInstance> instances = new ArrayList<>();
    /** GL programs Antimatter made from our instances (terrain multi-draw variants). */
    private final Int2ObjectOpenHashMap<ProgState> variants = new Int2ObjectOpenHashMap<>();
    /** Bumped whenever a buffer's main texture may have changed (flips, reallocation): gbuffers samplers resolve again. */
    int texGen;
    /** Bumped whenever the textures are reallocated: cached framebuffers are dropped. */
    int allocGen;
    private final int[] defaultFbo = new int[2];
    private int defaultAlloc = -1;
    private int white;
    private Integer whiteBoxed;
    /** A pack framebuffer with more than the default color buffer is bound (vanilla-shaded draws rebind the default). */
    public static boolean packFboBound;
    /**
     * The draw framebuffer last bound through GlStateManager (every bind of vanilla, of ours and of Antimatter's GPU
     * layer, which puts vanilla's binding back after its raw ones), -1 unknown: a pack draw whose framebuffer is already
     * bound skips the bind. Forgotten at every frame start.
     */
    public static int boundDraw = -1;
    // per-frame counters (plain increments, logged with the frame line)
    int statDraws;
    int statFboBinds;
    int statDynUploads;
    long statNs;
    /** Debug: -Dantimatter_shaders.timing=true times the per-draw work (apply and shader choice); off, the JIT drops it. */
    static final boolean TIMING = Boolean.getBoolean("antimatter_shaders.timing");
    /** Debug: -Dantimatter_shaders.relinkLab=N links every pack program again every N frames (as other mods do). */
    static final int RELINK_LAB = Integer.getInteger("antimatter_shaders.relinkLab", 0);
    /** Debug: -Dantimatter_shaders.noFresh=true keeps what programs were sent across relinks (the old behaviour). */
    static final boolean NO_FRESH = Boolean.getBoolean("antimatter_shaders.noFresh");

    /** Names the pipeline sets per draw or vanilla sets: never in a per-frame plan. */
    private static final Set<String> GBUFFERS_SKIP;

    static {
        Set<String> s = new HashSet<>(Set.of("am_AlphaRef", "am_quadAt"));
        s.addAll(Set.of("ModelViewMat", "ProjMat", "TextureMat", "ChunkOffset", "ColorModulator", "FogStart", "FogEnd", "FogColor",
                "FogShape", "GameTime", "ScreenSize", "Sampler0", "Sampler1", "Sampler2", "AmBase", "AmOffsets", "AmOff"));
        GBUFFERS_SKIP = Set.copyOf(s);
    }

    /** One GL program's per-program state: units set, plan uploaded this frame, the alpha reference as last sent. */
    static final class ProgState {
        /** Values of a program were gone once: see {@link #wiped}. */
        private static boolean everWiped;
        private static final boolean seldom = rip.antimatter.core.Solo.alone();
        private int frameNow;
        final int program;
        boolean unitsSet;
        int planFrame = -1;
        Uniforms.Plan plan;
        int locAlpha = -2;
        /** Its images and storage buffers, once {@link Compute} has looked. */
        Compute.Access access;
        boolean looked;
        /** Where am_quadAt is, -1 for a program without it. */
        int quads = -1;
        float lastAlpha = Float.NaN;
        private String[] samplerNames;
        private int[] samplerLocations;
        private int epoch = Integer.MIN_VALUE;
        private int seenFrame = -1;

        ProgState(int program) {
            this.program = program;
        }

        /**
         * Forgets what this program was sent (sampler units, plan, alpha reference) when a new frame starts or a GL
         * program may have been linked again since (Antimatter's program epoch: other mods relink shaders, which
         * resets every uniform to 0; a forgotten alpha reference of 0 lets particles' clear texels draw as black
         * squares).
         */
        void fresh(int frame) {
            if (NO_FRESH) {
                return;
            }
            frameNow = frame;
            int e = ShaderBridge.programEpoch();
            refresh(frame, e, e == epoch && frame == seenFrame && planFrame == frame && needsUpload());
        }

        private int misses, directUploads;

        // A driver readback can cost more than resending the values. If it
        // keeps failing, do exactly what a failed check would have done.
        // Never assume a value survived without checking the program.
        boolean needsUpload() {
            if (directUploads > 0) {
                directUploads--;
                return true;
            }
            return checked(wiped());
        }

        boolean checked(boolean reset) {
            misses = reset ? Math.min(3, misses + 1) : 0;
            directUploads = misses == 3 ? 63 : 0;
            return reset;
        }

        void refresh(int frame, int e, boolean wiped) {
            if (e != epoch || wiped) {
                samplerNames = null;
                locAlpha = -2;
            }
            if (e != epoch || frame != seenFrame || wiped) {
                epoch = e;
                seenFrame = frame;
                unitsSet = false;
                planFrame = -1;
                lastAlpha = Float.NaN;
            }
        }

        // A new frame needs the sampler assignments again. Their locations belong to the linked
        // program, including the separate multi-draw variants, and survive an ordinary frame change.
        int[] locations(String[] names, Map<String, int[]> linked) {
            if (samplerNames != names) {
                if (samplerLocations == null || samplerLocations.length != names.length) {
                    samplerLocations = new int[names.length];
                }
                for (int i = 0; i < names.length; i++) {
                    samplerLocations[i] = linked == null
                            ? GL20C.glGetUniformLocation(program, names[i]) : linked.get(names[i])[0];
                }
                samplerNames = names;
            }
            return samplerLocations;
        }

        /** The program lost what it was sent: the plan's sentinel, else the alpha reference (glints have no other value). */
        private boolean wiped() {
            // The question makes the driver finish what it still has to do. Only other mods were ever seen to wipe values:
            // without any, one frame in 32 asks, and all of them once the answer was yes.
            if (seldom && !everWiped && (frameNow & 31) != 0) return false;
            boolean yes = plan != null && plan.hasSentinel() ? !plan.intact(program)
                    : locAlpha >= 0 && lastAlpha == lastAlpha && lastAlpha != 0f && GL20C.glGetUniformf(program, locAlpha) != lastAlpha;
            everWiped |= yes;
            return yes;
        }

        /** The plan: everything at the first use in a frame, the per-draw ones (only those that changed) after. */
        int upload(FrameState s, int frame) {
            if (planFrame != frame) {
                planFrame = frame;
                plan.upload(s);
                return 0;
            }
            return plan.uploadDynamic(s);
        }

        /** The per-draw alpha test reference, when it changed (the program is in use). */
        int alpha(float alpha) {
            if (locAlpha == -2) {
                locAlpha = GL20C.glGetUniformLocation(program, "am_AlphaRef");
            }
            if (locAlpha >= 0 && alpha != lastAlpha) {
                GL20C.glUniform1f(locAlpha, alpha);
                lastAlpha = alpha;
                return 1;
            }
            return 0;
        }
    }

    /** The shader instance for a terrain layer role name, or null to keep vanilla's. */
    public PackInstance instance(String role) {
        int r = Roles.byName(role);
        return r < 0 ? null : instance(r);
    }

    /** The shader instance for a role, or null to keep vanilla's (no such program, or it failed). Compiled on first use. */
    /** What the first picture of a world draws with, in the order it asks for it. Everything rarer is made when it is first seen. */
    private static final int[] FIRST = {Roles.SKY, Roles.SKY_TEX, Roles.SOLID, Roles.CUTOUT_MIPPED, Roles.CUTOUT, Roles.TRANSLUCENT, Roles.TRIPWIRE, Roles.CLOUDS, Roles.ENTITIES, Roles.BLOCK, Roles.HAND, Roles.PARTICLES, Roles.SHADOW_ENTITIES, Roles.EYES};
    private int passes;
    /** The programs of the first picture are there too. */
    public boolean warm;

    private int[] firstRoles;

    /** Those of them that the pack has. */
    private int[] first() {
        if (firstRoles != null) return firstRoles;
        return firstRoles = java.util.Arrays.stream(FIRST).filter(r -> {
            try {
                // The first spider or enderman can appear long after level load: a program of its own for eyes is made with the others.
                // Packs that share the ordinary entity fallback get theirs when one is seen.
                if (r == Roles.SHADOW_ENTITIES && !shadow.casters.any()) return false;
                return r == Roles.EYES ? pack.has(folder, Roles.ALL[r].program()) : pack.resolve(folder, Roles.ALL[r].program()) != null;
            } catch (IOException | RuntimeException e) {
                return false;
            }
        }).toArray();
    }

    /** A program on its way to the driver before anybody needs it. {@code layer}: also the copies Antimatter's terrain draws with. */
    private record Ahead(String vsh, String gsh, String fsh, List<String> attributes, boolean layer, boolean light, boolean onlyOutputs) {
    }

    private final java.util.ArrayDeque<Ahead> ahead = new java.util.ArrayDeque<>();
    private final Set<Linking> rawAhead = new HashSet<>();
    /** Whose programs are on their way: a build that was given up is closed only when its thread has stopped, and then another may have begun. */
    private static Pipeline starter;
    /** Until the core or the driver says otherwise. */
    private boolean aheadWorks = true;

    /**
     * The programs of the first picture as text, for {@link #startNext}. Any thread. Nothing of it is kept but in the memory of {@link Translations} and
     * {@link ShaderPack}: whoever makes the program afterwards asks for the same text again and has it at once, and one that was not foreseen here is
     * only slower.
     */
    public void worldTexts() {
        List<Ahead> out = new ArrayList<>();
        Set<String> had = new HashSet<>();
        for (int r : first()) {
            try {
                Roles.Role role = Roles.ALL[r];
                WorldText w = worldText(r);
                if (w == null) continue;
                boolean opaque = r == Roles.SOLID || r == Roles.CUTOUT_MIPPED || r == Roles.CUTOUT;
                add(out, had, w, role.format().getElementAttributeNames(), role.terrain(), false, opaque && w.onlyOutputs);
            } catch (IOException | RuntimeException e) {
                // told when it is made
            }
            Progress.alive();
        }
        for (Shadow.Text t : shadow.texts()) add(out, had, t.world(), t.attributes(), true, true, false);
        for (Translator.Result res : DhTerrain.texts(this)) out.add(new Ahead(res.vsh, res.gsh, res.fsh, null, false, false, false));
        synchronized (ahead) {
            ahead.addAll(out);
        }
    }

    /** Tests: how many are ready for {@link #startNext}. */
    int waiting() {
        synchronized (ahead) {
            return ahead.size();
        }
    }

    /** Tests: the vertex, geometry and fragment stage of everything that is ready, as the driver gets them. */
    List<String[]> finished() {
        List<String[]> out = new ArrayList<>();
        synchronized (ahead) {
            for (Ahead a : ahead) out.add(new String[]{a.vsh, a.gsh, a.fsh});
        }
        for (Object o : translated) {
            if (!(o instanceof TranslatedPass t)) throw new IllegalStateException(String.valueOf(o));
            out.add(new String[]{t.result.vsh, t.result.gsh, t.result.fsh});
        }
        if (full != null) {
            Translator.Result r = translatePass(FullSize.JOIN, pack.live(FullSize.JOIN.fsh())).result;
            out.add(new String[]{r.vsh, r.gsh, r.fsh});
        }
        return out;
    }

    /** The rarer programs too, for a build that only leaves finished programs behind ({@link Later} makes them otherwise). Any thread, after {@link #worldTexts}. */
    public void rareTexts() {
        List<Ahead> out = new ArrayList<>();
        Set<String> had = new HashSet<>();
        for (int r : Later.ROLES) {
            Progress.alive();
            try {
                if (Roles.shadow(r) && !shadow.casters.any()) continue;
                WorldText w = worldText(r);
                if (w != null) add(out, had, w, Roles.ALL[r].format().getElementAttributeNames(), false, false, false);
            } catch (IOException | RuntimeException e) {
                // told when it is made
            }
        }
        synchronized (ahead) {
            ahead.addAll(out);
        }
    }

    private static void add(List<Ahead> out, Set<String> had, WorldText w, List<String> attributes, boolean layer, boolean light, boolean onlyOutputs) {
        Translator.Result res = w.result;
        String v = res.gsh != null ? GeometryStage.mark(res.vsh, res.gsh) : res.vsh, f = res.fsh;
        if (had.add(attributes + "\0" + layer + light + onlyOutputs + "\0" + v + "\0" + f)) out.add(new Ahead(v, res.gsh, f, attributes, layer, light, onlyOutputs));
    }

    /** Hands one more program to the driver, which goes on by itself. False: that was all. Render thread. */
    public boolean startNext() {
        Ahead a;
        synchronized (ahead) {
            a = ahead.poll();
        }
        if (a == null) return false;
        starter = this;
        if (a.attributes == null) {
            if (a.fsh == null) {
                Compute.ahead(a.vsh);
                return true;
            }
            if (ahead(a.vsh, a.gsh, a.fsh) || rehearsal) return true;
            Linking l = startLink("ahead", a.vsh, a.gsh, a.fsh);
            early.put(new Texts(a.vsh, a.gsh, a.fsh), l);
            rawAhead.add(l);
            return true;
        }
        try {
            boolean kept = ShaderBridge.startProgram(a.vsh, a.gsh, a.fsh, a.attributes);
            if (kept && a.layer) ShaderBridge.startTerrain(a.vsh, a.gsh, a.fsh, a.light, a.onlyOutputs);
            aheadWorks = kept;
            if (!kept) synchronized (ahead) { // the driver keeps no programs: each is made when it is needed, as ever
                ahead.removeIf(x -> x.attributes != null);
            }
        } catch (LinkageError olderCore) {
            aheadWorks = false;
            synchronized (ahead) {
                ahead.removeIf(x -> x.attributes != null);
            }
        }
        return true;
    }

    /** The driver is still at work on something that was started. Asks without waiting for it. Render thread. */
    public boolean linking() {
        try {
            if (ShaderBridge.programsRunning() > 0) return true;
        } catch (LinkageError olderCore) {
            // nothing was started there
        }
        var caps = org.lwjgl.opengl.GL.getCapabilities();
        if (!caps.GL_KHR_parallel_shader_compile && !caps.GL_ARB_parallel_shader_compile) return false; // asking would wait
        for (PendingPass p : pending.values()) if (p != null && running(p.link)) return true;
        for (Linking l : rawAhead) if (running(l)) return true;
        return compute != null && compute.linking();
    }

    private static boolean running(Linking l) {
        return !l.cached && GL20C.glGetProgrami(l.program, COMPLETION_STATUS) == 0;
    }

    /** GL_COMPLETION_STATUS of KHR and ARB_parallel_shader_compile. */
    static final int COMPLETION_STATUS = 0x91B1;

    private int warmed, copied;
    /** The layers of the land, in the order {@link Shadow} has them too. */
    private static final int[] COPIES = {Roles.SOLID, Roles.CUTOUT_MIPPED, Roles.CUTOUT, Roles.TRANSLUCENT, Roles.TRIPWIRE};

    private static RenderType type(int layer) {
        return switch (layer) {
            case 0 -> RenderType.solid();
            case 1 -> RenderType.cutoutMipped();
            case 2 -> RenderType.cutout();
            case 3 -> RenderType.translucent();
            default -> RenderType.tripwire();
        };
    }

    /**
     * Makes the next program of the first picture, false when all are there. Without this they were made in the middle of that picture, seconds in which
     * nothing said what the game was doing. Render thread.
     */
    public boolean warmNext() {
        int[] roles = first();
        if (warmed < roles.length) {
            instance(roles[warmed++]);
            Progress.one();
            return true;
        }
        int k = warmed - roles.length;
        if (k < Shadow.LAYERS && shadow.warm(k)) {
            warmed++;
            return true;
        }
        for (k = copied; k < 2 * COPIES.length; k++) { // one that the first picture would make otherwise, 20 to 30 ms each
            boolean light = k >= COPIES.length;
            int layer = k % COPIES.length;
            PackInstance from = light ? shadow.made(layer) : byRole[COPIES[layer]];
            copied = k + 1;
            if (from == null) continue;
            try {
                ShaderBridge.makeTerrain(from, type(layer), light);
                return true;
            } catch (LinkageError olderCore) {
                copied = 2 * COPIES.length;
                break;
            }
        }
        PbrAtlas.prepare(materialMaps); // as the first picture would
        warm = true;
        return false;
    }

    /** How many steps {@link #warmNext} and the full screen programs are, for the line of the build. */
    public int steps() {
        return passes + first().length;
    }

    public PackInstance instance(int role) {
        PackInstance i = byRole[role];
        if (i != null || vanillaRole[role]) {
            return i;
        }
        long ts = StallProbe.ON ? StallProbe.start() : 0;
        boolean marked = CrashGuard.enter(pack.src.name, "gbuffers " + Roles.ALL[role].name());
        try {
            i = compileGbuffers(role);
            ShaderBridge.programsMade(); // a long first draw with it is driver compile work
            if (StallProbe.ON) StallProbe.program("make_gbuffers", Roles.ALL[role].name(), ts);
        } catch (Throwable t) {
            String msg = Roles.ALL[role].name() + ": " + t.getMessage();
            errors.add(msg);
            Roles.Role rr = Roles.ALL[role];
            ProgramError.add(problems, ProgramError.of(pack, folder, programFor(role), rr.name().replace('_', ' ') + (rr.terrain() ? " terrain" : ""), t));
            Log.warn("gbuffers " + msg);
            i = null;
        } finally {
            CrashGuard.leave(marked);
        }
        if (i == null) {
            vanillaRole[role] = true;
        } else {
            byRole[role] = i;
        }
        return i;
    }

    private Later later;
    private boolean laterDone;

    /** What draws a role in this picture: its own program, or a relative's while its own is on its way ({@link Later}). */
    private PackInstance drawn(int role) {
        if (later != null && byRole[role] == null && !vanillaRole[role]) {
            int other = later.standIn(role, System.nanoTime());
            if (other >= 0) return byRole[other];
        }
        return instance(role);
    }

    /** The pack draws, for the first time or again: from now on {@link #laterStep} makes what the first picture did not need. */
    public void later() {
        if (later != null || laterDone) return;
        later = new Later(new Later.Maker() {
            @Override
            public boolean settled(int role) {
                return byRole[role] != null || vanillaRole[role];
            }

            private final int[][] buffers = new int[Roles.COUNT][];
            private final Blending[] blendings = new Blending[Roles.COUNT];
            private final Set<String> had = new HashSet<>();

            @Override
            public boolean ahead() {
                return aheadWorks;
            }

            @Override
            public boolean text(int role) throws IOException {
                if (Roles.shadow(role) && !shadow.casters.any()) return false;
                Roles.Role r = Roles.ALL[role];
                ShaderPack.Program prog = pack.resolve(folder, r.program());
                if (prog == null) return false;
                WorldText w = worldText(role, prog, axes(role, prog));
                buffers[role] = w.drawBuffers;
                blendings[role] = blending(r.program(), prog.name(), w.drawBuffers);
                if (shared.containsKey(shareKey(r, prog))) return true; // it only has to be told that this one is there
                List<Ahead> out = new ArrayList<>();
                add(out, had, w, r.format().getElementAttributeNames(), false, false, false);
                synchronized (ahead) {
                    ahead.addAll(out);
                }
                return true;
            }

            @Override
            public boolean startNext() {
                return Pipeline.this.startNext();
            }

            @Override
            public boolean linking() {
                try {
                    return ShaderBridge.programsRunning() > 0;
                } catch (LinkageError olderCore) {
                    return false;
                }
            }

            @Override
            public boolean room(int role) {
                if (!Roles.shadow(role)) for (int b : buffers[role]) if (b >= 0 && b < 16 && targets.buffers[b] == null) return false;
                return true;
            }

            @Override
            public void make(int role) {
                int e = errors.size(), p = problems.size();
                // this runs after a picture of the world, before the menus: they find the graphics card as they left it
                int draw = GL11C.glGetInteger(GL30C.GL_DRAW_FRAMEBUFFER_BINDING), read = GL11C.glGetInteger(GL30C.GL_READ_FRAMEBUFFER_BINDING), program = GL11C.glGetInteger(GL20C.GL_CURRENT_PROGRAM),
                        array = GL11C.glGetInteger(GL30C.GL_VERTEX_ARRAY_BINDING), texture = GlStateManager._getActiveTexture();
                try {
                    instance(role);
                } finally {
                    GlStateManager._glBindFramebuffer(GL30C.GL_DRAW_FRAMEBUFFER, draw);
                    GlStateManager._glBindFramebuffer(GL30C.GL_READ_FRAMEBUFFER, read);
                    GlStateManager._glUseProgram(program);
                    GlStateManager._glBindVertexArray(array);
                    GlStateManager._activeTexture(texture);
                }
                if (!vanillaRole[role]) return;
                // told when somebody sees something of it, like before
                vanillaRole[role] = false;
                errors.subList(e, errors.size()).clear();
                problems.subList(p, problems.size()).clear();
            }

            @Override
            public boolean alike(int role, int other) {
                PackInstance o = byRole[other];
                return o != null && java.util.Arrays.equals(buffers[role], o.drawBuffers) && Blending.same(blendings[role], o.blending);
            }

            @Override
            public void over() {
                pack.forget();
                rip.antimatter.shaders.glsl.Translations.forget();
            }
        }, System.nanoTime());
    }

    /** After a picture. Not while the game measures itself. */
    public void laterStep(long until) {
        if (later == null || measuring()) return;
        if (!later.step(until)) return;
        later = null;
        laterDone = true;
    }

    private static boolean measuring() {
        try {
            return ShaderBridge.measuring();
        } catch (LinkageError olderCore) {
            return false;
        }
    }

    /** The program that renders a role (after fallbacks), or the role's own program name when none resolves. */
    private String programFor(int role) {
        String name = Roles.ALL[role].program();
        try {
            ShaderPack.Program p = pack.resolve(folder, name);
            return p != null ? p.name() : name;
        } catch (IOException | RuntimeException e) {
            return name;
        }
    }

    /**
     * The pack's instance for a vanilla shader family in the current draw context ({@link Draw}), or null for vanilla's.
     * {@code alpha}: the vanilla shader's alpha test reference (-1 none), used when the pack sets none for the program.
     */
    public PackInstance select(int family, float alpha) {
        long t0 = TIMING ? System.nanoTime() : 0;
        int role = roleFor(family);
        if (role < 0) {
            return null;
        }
        PackInstance i = drawn(role);
        if (i != null) {
            i.nextAlpha = alpha;
            i.nextStage = Draw.phase == Draw.HAND_PHASE ? (role == Roles.HAND_WATER ? Roles.ST_HAND_TRANSLUCENT : Roles.ST_HAND_SOLID)
                    : Roles.ALL[role].stage();
        }
        if (TIMING) {
            statNs += System.nanoTime() - t0;
        }
        return i;
    }

    /**
     * A chunk layer render type asked for while something other than the terrain draws (a block entity renderer, an
     * entity, the hand, the shadow pass's casters): that thing's program in the block vertex format, with the layer's
     * alpha test, or null when the terrain itself draws (the terrain program).
     */
    public PackInstance selectLayer(int layerRole) {
        int phase = Draw.phase;
        int kind = Draw.kind(Draw.current());
        boolean translucent = layerRole == Roles.TRANSLUCENT;
        int role;
        if (phase == Draw.HAND_PHASE) {
            role = translucent || kind == Draw.HAND_TRANSLUCENT ? Roles.HAND_WATER_LAYER : Roles.HAND_LAYER;
        } else if (phase == Draw.SHADOW) {
            role = kind == Draw.BLOCK_ENTITY ? Roles.SHADOW_BLOCK_LAYER : Roles.SHADOW_ENTITIES_LAYER;
        } else if (kind == Draw.BLOCK_ENTITY) {
            role = translucent ? Roles.BLOCK_LAYER_TRANSLUCENT : Roles.BLOCK_LAYER;
        } else if (kind == Draw.ENTITY || kind == Draw.GLOWING) {
            role = translucent ? Roles.ENTITIES_LAYER_TRANSLUCENT : Roles.ENTITIES_LAYER;
        } else {
            return null;
        }
        PackInstance i = drawn(role);
        if (i != null) {
            i.nextAlpha = Roles.layerAlpha(layerRole);
            i.nextStage = Roles.ALL[role].stage();
        }
        return i;
    }

    /** Which role draws a shader family now: the batch's tag, the render type's translucency, the vanilla pass. */
    static int roleFor(int family) {
        int phase = Draw.phase;
        if (phase == Draw.SHADOW) {
            // entities and block entities from the light (ShadowEntities); other kinds are left out of the map
            return family == Roles.F_ENTITY ? (Draw.kind(Draw.current()) == Draw.BLOCK_ENTITY ? Roles.SHADOW_BLOCK : Roles.SHADOW_ENTITIES) : -1;
        }
        return switch (family) {
            case Roles.F_ENTITY -> {
                int kind = Draw.kind(Draw.current());
                if (phase == Draw.HAND_PHASE) {
                    yield kind == Draw.HAND_TRANSLUCENT ? Roles.HAND_WATER : Roles.HAND;
                }
                boolean translucent = Draw.drawType != null && Draw.drawType.sortOnUpload();
                if (kind == Draw.BLOCK_ENTITY) {
                    yield translucent ? Roles.BLOCK_TRANSLUCENT : Roles.BLOCK;
                }
                if (kind == Draw.GLOWING) {
                    yield Roles.ENTITIES_GLOWING;
                }
                yield translucent ? Roles.ENTITIES_TRANSLUCENT : Roles.ENTITIES;
            }
            case Roles.F_EYES -> Roles.EYES;
            case Roles.F_ENTITY_SHADOW -> Roles.ENTITY_SHADOW;
            case Roles.F_GLINT -> Roles.GLINT;
            case Roles.F_BEACON -> Roles.BEACON;
            case Roles.F_LIGHTNING -> Roles.LIGHTNING;
            case Roles.F_LINES -> Roles.LINES;
            case Roles.F_CRUMBLING -> Roles.DAMAGED;
            case Roles.F_PARTICLE -> phase == Draw.WEATHER ? Roles.WEATHER
                    : phase == Draw.PARTICLES ? (Draw.particleTranslucent ? Roles.PARTICLES_TRANSLUCENT : Roles.PARTICLES) : -1;
            case Roles.F_CLOUDS -> Roles.CLOUDS;
            case Roles.F_END_PORTAL -> Roles.END_PORTAL;
            case Roles.F_POSITION -> phase == Draw.SKY ? Roles.SKY : -1;
            case Roles.F_POSITION_COLOR -> phase == Draw.SKY ? Roles.SKY_COLOR : -1;
            case Roles.F_POSITION_TEX -> phase == Draw.SKY ? Roles.SKY_TEX : -1;
            case Roles.F_POSITION_TEX_COLOR -> phase == Draw.SKY ? Roles.SKY_TEX_COLOR : -1;
            default -> -1;
        };
    }

    /** {@code alphaTest.<program>} of shaders.properties: the reference (fragments below it are discarded), -1 off, NaN unset. */
    float alphaTest(String... programs) {
        for (String n : programs) {
            String v = pack.props.get("alphaTest." + n);
            if (v == null) {
                continue;
            }
            String[] p = v.trim().split("\\s+");
            String fn = p[0].toUpperCase(java.util.Locale.ROOT);
            if (p.length >= 2 && (fn.equals("GREATER") || fn.equals("GEQUAL"))) {
                try {
                    return Float.parseFloat(p[1]);
                } catch (NumberFormatException e) {
                    return Float.NaN;
                }
            }
            return -1f; // off, ALWAYS, or a function the discard form cannot express
        }
        return Float.NaN;
    }

    private static final Pattern ALPHA_REF = Pattern.compile("\\buniform\\s+float\\s+alphaTestRef\\s*;");

    /** A pack that tests the alpha itself asks for the reference it has set in shaders.properties. Without a test it is 0: Bliss gives its water less than any other would let through. */
    static String withReference(String fragment, float set) {
        if (Float.isNaN(set)) return fragment;
        java.util.regex.Matcher m = ALPHA_REF.matcher(fragment);
        return !m.find() ? fragment : fragment.substring(0, m.start()) + "const float alphaTestRef = " + Math.max(0f, set) + ";" + ALPHA_REF.matcher(fragment.substring(m.end())).replaceAll("");
    }

    /** The fragment stage a role is tried with first: one that takes the axes of the land from fewer inputs where it can, else the pack's own. */
    private String axes(int roleId, ShaderPack.Program prog) {
        if (CrashGuard.plain() || prog.gsh() != null || roleId != Roles.SOLID && roleId != Roles.CUTOUT_MIPPED && roleId != Roles.CUTOUT) return prog.fsh();
        return TerrainAxes.transform(prog.vsh(), prog.fsh(), pack.live(prog.vsh()), pack.live(prog.fsh()));
    }

    /** The text a role's program will be made of, null: the pack has none for it. Any thread. */
    WorldText worldText(int roleId) throws IOException {
        ShaderPack.Program prog = pack.resolve(folder, Roles.ALL[roleId].program());
        return prog == null ? null : worldText(roleId, prog, axes(roleId, prog));
    }

    private PackInstance compileGbuffers(int roleId) throws IOException {
        Roles.Role r = Roles.ALL[roleId];
        ShaderPack.Program prog = pack.resolve(folder, r.program());
        if (prog == null) {
            return null;
        }
        {
            String axes = axes(roleId, prog);
            if (axes != prog.fsh()) {
                try {
                    var result = compileGbuffers(roleId, prog, axes);
                    Log.info("Shared terrain axes for " + r.name());
                    return result;
                } catch (IOException | RuntimeException failed) {
                    Log.warn("Retrying " + r.name() + " with the original terrain inputs");
                }
            }
        }
        return compileGbuffers(roleId, prog, prog.fsh());
    }

    /** What a program does besides writing its outputs. */
    private static final Pattern EFFECTS = Pattern.compile("\\bgl_FragDepth|\\bimage(?:Store|Atomic)|\\batomic|\\bbuffer\\b|\\bearly_fragment_tests\\b");

    /** A program that draws the world, translated. {@code target}: what it was translated for. */
    record WorldText(int[] drawBuffers, Translator.Target target, Translator.Result result, boolean onlyOutputs) {
    }

    /** The alpha test of a role's program, NaN: every draw brings its own. */
    private float alpha(Roles.Role r, ShaderPack.Program prog) {
        float prop = alphaTest(r.program(), prog.name());
        return Float.isNaN(prop) ? r.alphaRef() : prop;
    }

    private WorldText worldText(int roleId, ShaderPack.Program prog, String fragment) {
        Roles.Role r = Roles.ALL[roleId];
        float alpha = alpha(r, prog);
        boolean perDraw = Float.isNaN(alpha), shadowRole = Roles.shadow(roleId);
        Set<String> attrs = new HashSet<>(r.format().getElementAttributeNames());
        List<String> live = pack.live(prog.fsh());
        int[] db = ShaderPack.drawBuffers(live);
        Translator.Target t = new Translator.Target();
        t.worldTextures = worldTextures();
        if (shadowRole && shadow.tiles != null) t.shadowMark = shadow.tiles.mark;
        t.kind = shadowRole ? Translator.Kind.SHADOW : Translator.Kind.GBUFFERS;
        t.terrain = r.terrain();
        t.extended = r.terrain() && extended;
        t.layerMoves = ids != null && ids.layerMoves != null;
        t.packedMid = t.extended && packedMid;
        t.oldLighting = oldLighting;
        t.separateAo = separateAo;
        t.aoLevel = floatConst("ambientOcclusionLevel", 1f);
        t.attributes = attrs;
        t.alphaRef = perDraw ? -1f : alpha;
        t.alphaUniform = perDraw;
        t.ownTest = compute != null;
        t.quads = compute == null || r.terrain() ? -1 : compute.quads;
        t.overlay = !r.terrain() && attrs.contains("UV1");
        t.modulate = !r.terrain();
        t.lines = roleId == Roles.LINES;
        t.macros = pack.standard();
        t.maxGlsl = maxGlsl;
        Translator.Result res = Translations.translate(prog.vsh(), prog.gsh(), withReference(fragment, alphaTest(r.program(), prog.name())), db, t);
        if (db == null) {
            db = new int[Math.max(1, res.outputs)];
            for (int k = 0; k < db.length; k++) {
                db[k] = k;
            }
        }
        return new WorldText(db, t, res, r.terrain() && !shadowRole && prog.gsh() == null && !EFFECTS.matcher(String.join("\n", live)).find());
    }

    /** Roles with the same one are drawn by one program. */
    private String shareKey(Roles.Role r, ShaderPack.Program prog) {
        float alpha = alpha(r, prog);
        return prog.name() + "|" + new HashSet<>(r.format().getElementAttributeNames()) + "|" + (Float.isNaN(alpha) ? "draw" : String.valueOf(alpha)) + "|" + alphaTest(r.program(), prog.name()) + "|" + r.terrain();
    }

    private PackInstance compileGbuffers(int roleId, ShaderPack.Program prog, String fragment) throws IOException {
        Roles.Role r = Roles.ALL[roleId];
        String key = shareKey(r, prog);
        float alpha = alpha(r, prog);
        boolean perDraw = Float.isNaN(alpha);
        if (!r.terrain()) {
            PackInstance same = shared.get(key);
            if (same != null) {
                Log.info("gbuffers " + r.name() + " <- " + prog.name() + " (shares " + Roles.ALL[same.role].name() + ")");
                return same;
            }
        }
        boolean shadowRole = Roles.shadow(roleId);
        WorldText text = worldText(roleId, prog, fragment);
        Translator.Target t = text.target;
        Translator.Result res = text.result;
        int[] db = text.drawBuffers;
        if (t.extended) {
            noteExt(layerCode(r.name()), res.extAttributes);
        }
        for (int b : db) {
            if (!shadowRole && b >= 0 && b < 16 && targets.buffers[b] == null) {
                // allocated now at the current size: zeroing the width here left this frame's composites a 0x0
                // viewport and the next frame a full reallocation that dropped every buffer's history
                targets.lateDeclare(b);
                allocGen++;
                texGen++;
            }
        }
        VertexFormat format = r.format();
        String path = "g" + gen + "/" + r.name() + (fragment != prog.fsh() ? "_axes" : "");
        ResourceLocation id = ResourceLocation.fromNamespaceAndPath("antimatter_shaders", path);
        JsonObject json = new JsonObject();
        json.addProperty("vertex", id.toString());
        json.addProperty("fragment", id.toString());
        JsonArray samplers = new JsonArray();
        for (String s : new String[]{"Sampler0", "Sampler1", "Sampler2"}) {
            if (res.vanillaSamplers.contains(s)) {
                JsonObject o = new JsonObject();
                o.addProperty("name", s);
                samplers.add(o);
            }
        }
        json.add("samplers", samplers);
        JsonArray uniforms = new JsonArray();
        for (String u : res.vanillaUniforms) {
            uniforms.add(uniformJson(u));
        }
        json.add("uniforms", uniforms);
        json.add("attributes", names(format));
        String base = "antimatter_shaders:shaders/core/" + path;
        sources.put(base + ".json", json.toString());
        sources.put(base + ".vsh", res.gsh != null ? GeometryStage.mark(res.vsh, res.gsh) : res.vsh);
        sources.put(base + ".fsh", res.fsh);
        Map<String, Integer> units = new LinkedHashMap<>();
        int[] outputs = db;
        PackInstance inst = made(path, name -> new PackInstance(this, this::resource, name, r.format(), roleId, shadowRole, prog.name(), outputs, res.samplers, units));
        inst.onlyOutputs = text.onlyOutputs;
        finishInstance(inst, units, res);
        inst.blending = blending(r.program(), prog.name(), db);
        if (shadowRole && t.shadowMark != null && shadow.tiles != null && res.fsh != null && res.fsh.contains("amMarkShadow();")) {
            shadow.tiles.registerMarked(inst.getId());
        }
        if (!r.terrain()) {
            shared.put(key, inst);
        }
        instances.add(inst);
        Log.info("gbuffers " + r.name() + " <- " + prog.name() + " (" + folder + "), draw buffers " + java.util.Arrays.toString(db)
                + ", samplers " + units.keySet() + (perDraw ? ", alpha per draw" : alpha >= 0 ? ", alpha " + alpha : ""));
        return inst;
    }

    /**
     * Texture units for the samplers the linked program really reads (declarations in dead code are not active), the
     * sampler fast path (names, units, kinds) and the program's uniform plan.
     */
    private void finishInstance(PackInstance inst, Map<String, Integer> units, Translator.Result res) {
        int unit = 3;
        Map<String, int[]> linked = Uniforms.active(inst.getId());
        for (Map.Entry<String, int[]> e : linked.entrySet()) {
            String n = e.getKey();
            if (Uniforms.isSampler(e.getValue()[1]) && !Compute.image(e.getValue()[1]) && !n.equals("Sampler0") && !n.equals("Sampler1") && !n.equals("Sampler2")) {
                units.put(n, unit++);
            }
        }
        int n = units.size();
        inst.samplerNames = units.keySet().toArray(new String[0]);
        if (n > 0) {
            inst.prog.epoch = ShaderBridge.programEpoch();
            inst.prog.locations(inst.samplerNames, linked);
        }
        inst.samplerGlsl = new String[n];
        inst.samplerShadow = new boolean[n];
        inst.units = new int[n];
        inst.textures = new int[n];
        for (int k = 0; k < n; k++) {
            String type = res.samplers.get(inst.samplerNames[k]);
            inst.samplerGlsl[k] = type;
            inst.samplerShadow[k] = type != null && type.contains("Shadow");
            inst.units[k] = units.get(inst.samplerNames[k]);
        }
        inst.fboByMask = new int[inst.drawBuffers.length <= 8 ? 1 << inst.drawBuffers.length : 0];
        inst.prog.plan = uniforms(inst.getId());
    }

    Uniforms.Plan uniforms(int program) {
        Uniforms.Plan plan = uniforms.plan(program, GBUFFERS_SKIP);
        centerDepthWanted |= plan.reads("centerDepthSmooth");
        if (!plan.unknown.isEmpty()) {
            Log.info("program " + program + ": uniforms without a source (stay 0): " + plan.unknown);
        }
        return plan;
    }

    /**
     * A shader instance from a finished translation (core shader json and sources served under {@code path}), with
     * texture units for the samplers its linked program really reads. Used by the shadow pass.
     */
    PackInstance newInstance(String path, String role, String program, VertexFormat format, int[] db, Translator.Result res) throws IOException {
        ResourceLocation id = ResourceLocation.fromNamespaceAndPath("antimatter_shaders", path);
        JsonObject json = new JsonObject();
        json.addProperty("vertex", id.toString());
        json.addProperty("fragment", id.toString());
        JsonArray samplers = new JsonArray();
        for (String s : new String[]{"Sampler0", "Sampler1", "Sampler2"}) {
            if (res.vanillaSamplers.contains(s)) {
                JsonObject o = new JsonObject();
                o.addProperty("name", s);
                samplers.add(o);
            }
        }
        json.add("samplers", samplers);
        JsonArray uniforms = new JsonArray();
        for (String u : res.vanillaUniforms) {
            uniforms.add(uniformJson(u));
        }
        json.add("uniforms", uniforms);
        json.add("attributes", names(format));
        String base = "antimatter_shaders:shaders/core/" + path;
        sources.put(base + ".json", json.toString());
        sources.put(base + ".vsh", res.gsh != null ? GeometryStage.mark(res.vsh, res.gsh) : res.vsh);
        sources.put(base + ".fsh", res.fsh);
        Map<String, Integer> units = new LinkedHashMap<>();
        PackInstance inst = made(path, name -> new PackInstance(this, this::resource, name, format, -1, role.startsWith("shadow"), program, db, res.samplers, units));
        finishInstance(inst, units, res);
        inst.blending = blending(program, program, db);
        instances.add(inst);
        return inst;
    }

    private static JsonArray names(VertexFormat format) {
        JsonArray names = new JsonArray();
        format.getElementAttributeNames().forEach(names::add);
        return names;
    }

    static JsonObject uniformJson(String name) {
        JsonObject o = new JsonObject();
        o.addProperty("name", name);
        JsonArray v = new JsonArray();
        switch (name) {
            case "ModelViewMat", "ProjMat", "TextureMat" -> {
                o.addProperty("type", "matrix4x4");
                o.addProperty("count", 16);
                for (int k = 0; k < 16; k++) {
                    v.add(k % 5 == 0 ? 1f : 0f);
                }
            }
            case "ChunkOffset" -> {
                o.addProperty("type", "float");
                o.addProperty("count", 3);
                v.add(0f);
                v.add(0f);
                v.add(0f);
            }
            case "FogColor", "ColorModulator" -> {
                o.addProperty("type", "float");
                o.addProperty("count", 4);
                for (int k = 0; k < 4; k++) {
                    v.add(1f);
                }
            }
            case "ScreenSize" -> {
                o.addProperty("type", "float");
                o.addProperty("count", 2);
                v.add(1f);
                v.add(1f);
            }
            case "FogShape" -> {
                o.addProperty("type", "int");
                o.addProperty("count", 1);
                v.add(0);
            }
            default -> {
                o.addProperty("type", "float");
                o.addProperty("count", 1);
                v.add(0f);
            }
        }
        o.add("values", v);
        return o;
    }

    /** Sources of this pipeline's shader instances (also served to Antimatter's terrain variants through its bridge). */
    public Optional<Resource> resource(ResourceLocation loc) {
        String text = sources.get(loc.toString());
        if (text == null) {
            return Optional.empty();
        }
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        return Optional.of(new Resource(Minecraft.getInstance().getVanillaPackResources(), () -> (InputStream) new ByteArrayInputStream(bytes)));
    }

    /** True when this instance belongs to this pipeline and the uniform is the pack's (set by us, not by vanilla). */
    public boolean ownsUniform(PackInstance inst, String name) {
        return inst.pipeline == this && !VANILLA_NAMES.contains(name);
    }

    /** A uniform or sampler name Minecraft's own code sets (or Antimatter's terrain variants). */
    static boolean vanillaName(String name) {
        return VANILLA_NAMES.contains(name);
    }

    /** Names of the pictures the pack puts behind samplers of the programs that draw the world. */
    Set<String> worldTextures() {
        Map<String, Integer> m = custom.get(STAGE_NAMES[0]);
        if (compute != null) {
            Set<String> all = compute.names();
            if (m != null) all.addAll(m.keySet());
            return all;
        }
        return m == null ? Set.of() : m.keySet();
    }

    /** A pack texture (texture.&lt;stage&gt;.&lt;name&gt; in shaders.properties) for this sampler name in any stage. */
    boolean isCustomTexture(String name) {
        for (Map<String, Integer> m : custom.values()) {
            if (m.containsKey(name) || m.containsKey(name + "3D")) {
                return true;
            }
        }
        return false;
    }

    private static final Set<String> VANILLA_NAMES = Set.of("ModelViewMat", "ProjMat", "TextureMat", "ChunkOffset", "ColorModulator",
            "FogStart", "FogEnd", "FogColor", "FogShape", "GameTime", "ScreenSize", "Sampler0", "Sampler1", "Sampler2", "AmBase",
            "AmOffsets", "AmOff");

    /**
     * Before vanilla applies an instance whose format has no texture or light coordinate: Sampler0 and Sampler2 are a
     * white texel (lightning, glints, the sky draw without the light map bound; a pack reading it would go black).
     */
    /** Level frames drawn by this pipeline. */
    int frame() {
        return frame;
    }

    /** A 1x1 white texture (made on first use). */
    int white() {
        if (white == 0) {
            white = solid(0xFF, 0xFF, 0xFF, 0xFF);
            whiteBoxed = white;
        }
        return white;
    }

    void whiteSamplers(PackInstance inst) {
        if (white == 0) {
            white = solid(0xFF, 0xFF, 0xFF, 0xFF);
            whiteBoxed = white;
        }
        if (inst.whiteAlbedo) {
            inst.setSampler("Sampler0", whiteBoxed);
        }
        if (inst.whiteLightmap) {
            inst.setSampler("Sampler2", whiteBoxed);
        }
    }

    /** After vanilla applied one of our instances (its program in use): framebuffer, textures, uniforms, per-draw values. */
    void applyGbuffers(PackInstance inst) {
        long t0 = TIMING || StallProbe.ON ? System.nanoTime() : 0;
        // the uniforms go to this instance's program: vanilla's apply skips its glUseProgram when it believes the
        // program is bound already, which code binding programs behind ShaderInstance's back makes untrue (in his
        // large test modpack the sky program never got a uniform: the lower sky came out NaN, black on screen)
        GlStateManager._glUseProgram(inst.getId());
        if (Draw.phase == Draw.SKY) {
            inst.prog.planFrame = -1; // a few sky draws a frame: everything again, never a stale or lost upload
        }
        if (inst.shadow && Draw.phase == Draw.SHADOW) {
            int fbo = shadow.entityFbo(inst.drawBuffers);
            if (fbo != boundDraw) {
                GlStateManager._glBindFramebuffer(GL30C.GL_FRAMEBUFFER, fbo);
            }
        } else if (inWorld && !inst.shadow) {
            bindWorldTarget(inst, guardTerrainTarget(inst.role));
        }
        inst.prog.fresh(frame);
        bindSamplers(inst, inst.prog);
        ProgState ps = inst.prog;
        if (!inst.shadow || compute != null && Draw.phase == Draw.SHADOW) {
            int tag = Draw.current();
            int kind = Draw.kind(tag);
            state.entityId = kind == Draw.ENTITY || kind == Draw.GLOWING ? Draw.id(tag) : -1;
            state.blockEntityId = kind == Draw.BLOCK_ENTITY ? Draw.id(tag) : -1;
            state.renderStage = Draw.skyStage >= 0 ? Draw.skyStage : inst.nextStage;
            // Iris gives 0 when no item draws (Complementary's entities pick their materials on currentRenderedItemId == 0)
            state.currentItemId = Math.max(0, Draw.currentItem());
        } else {
            state.currentItemId = Math.max(0, Draw.currentItem()); // shadow entity pass: held and dropped items
            if (pack.nativeFormat()) {
                // their shadow program knows the player by it (pack/NativeSun)
                int tag = Draw.current();
                state.entityId = Draw.kind(tag) == Draw.ENTITY ? Draw.id(tag) : -1;
            }
        }
        statDynUploads += ps.upload(state, frame);
        statDynUploads += ps.alpha(inst.nextAlpha);
        if (compute != null) compute.world(inst, ps);
        else if (inst.blending != null) inst.blending.apply();
        if (rainDepth && Draw.phase == Draw.WEATHER) {
            RenderSystem.depthMask(true); // rain.depth: weather writes depth (vanilla's Fancy path turns it off)
        }
        statDraws++;
        if (DrawProbe.FRAME >= 0) {
            DrawProbe.probe(frame, inst);
        }
        if (TIMING) {
            statNs += System.nanoTime() - t0;
        }
        if (StallProbe.ON) StallProbe.program("apply", inst.program, t0);
    }

    /** The tag an entity renders under: glowing or not, and its entity.properties id (-1 unmapped). */
    public int entityTag(net.minecraft.world.entity.Entity e) {
        if (Draw.phase == Draw.SHADOW && e == Minecraft.getInstance().player && pack.nativeFormat()) return Draw.tag(Draw.ENTITY, rip.antimatter.shaders.pack.PackInfo.Shadow.SELF);
        return Draw.tag(Minecraft.getInstance().shouldEntityAppearGlowing(e) ? Draw.GLOWING : Draw.ENTITY, ids.entity(e));
    }

    /** The tag a block entity renders under: its block state's block.properties id (-1 unmapped). */
    public int blockEntityTag(net.minecraft.world.level.block.entity.BlockEntity be) {
        return Draw.tag(Draw.BLOCK_ENTITY, ids.block(be.getBlockState()));
    }

    /** Antimatter draws with an applied instance itself (replayed block entities): this draw's tag (its ids). */
    public void beforeDraw(PackInstance inst, int tag) {
        int kind = Draw.kind(tag);
        state.entityId = kind == Draw.ENTITY || kind == Draw.GLOWING ? Draw.id(tag) : -1;
        state.blockEntityId = kind == Draw.BLOCK_ENTITY ? Draw.id(tag) : -1;
        state.renderStage = inst.nextStage;
        state.currentItemId = 0; // replayed block entities are no item (Iris: 0)
        inst.prog.fresh(frame);
        statDynUploads += inst.prog.upload(state, frame);
        if (inst.prog.quads >= 0) compute.corners(inst.prog.quads); // other vertices than at apply
    }

    /** Antimatter made its multi-draw copy of one of our instances current (program already in use). */
    public void applyVariant(PackInstance inst, int program) {
        if (inst.pipeline != this) {
            return;
        }
        long ts = StallProbe.ON ? StallProbe.start() : 0;
        if (inWorld && !inst.shadow && guardTerrainTarget(inst.role)) {
            bindWorldTarget(inst, true);
        }
        ProgState ps = variants.get(program);
        if (ps == null) {
            long tv = StallProbe.ON ? StallProbe.start() : 0;
            ps = new ProgState(program);
            ps.plan = uniforms(program);
            variants.put(program, ps);
            if (StallProbe.ON) StallProbe.program("make_variant", inst.program, tv);
        }
        ps.fresh(frame);
        bindSamplers(inst, ps);
        if (inst.role >= 0) {
            // a terrain layer: its stage, no entity (the shadow pass sets its own values)
            state.entityId = -1;
            state.blockEntityId = -1;
            state.currentItemId = 0; // no item: a held item's id must not leak into terrain (Complementary's shadow pass lights it)
            state.renderStage = Roles.ALL[inst.role].stage();
        }
        statDynUploads += ps.upload(state, frame);
        Blending.restore();
        if (compute != null) compute.world(inst, ps);
        else if (inst.blending != null) inst.blending.apply();
        if (StallProbe.ON) StallProbe.program("variant_apply", inst.program, ts);
    }

    // A mod can bind a raw GL framebuffer between chunk layers without updating boundDraw. At the
    // cutout and translucent boundaries (plain and stained glass), restore our target for both draw
    // paths. Avoid a glGet or a forced rebind on the much more frequent entity and particle draws.
    static boolean guardTerrainTarget(int role) {
        return role == Roles.CUTOUT || role == Roles.CUTOUT_MIPPED || role == Roles.TRANSLUCENT;
    }

    private void bindWorldTarget(PackInstance inst, boolean force) {
        int fbo = fboFor(inst);
        int normal = defaultFbo(); // first use can create and bind a different framebuffer
        if (force || fbo != boundDraw) {
            GlStateManager._glBindFramebuffer(GL30C.GL_FRAMEBUFFER, fbo);
            statFboBinds++;
        }
        // The mod that bound its own framebuffer may also have set its own (window sized) viewport.
        if (force && scaled) worldViewport();
        packFboBound = fbo != normal;
    }

    /** The framebuffer of an instance's draw buffers with the buffers' current main textures (cached per flip state). */
    private int fboFor(PackInstance inst) {
        int[] db = inst.drawBuffers;
        if (inst.fboGen != allocGen) {
            java.util.Arrays.fill(inst.fboByMask, 0);
            inst.fboGen = allocGen;
        }
        int mask = 0;
        for (int k = 0; k < db.length && k < 8; k++) {
            Targets.Buffer b = db[k] >= 0 && db[k] < 16 ? targets.buffers[db[k]] : null;
            if (b != null && b.mainIsA) {
                mask |= 1 << k;
            }
        }
        int f = mask < inst.fboByMask.length ? inst.fboByMask[mask] : 0;
        if (f == 0) {
            int[] colors = new int[db.length];
            for (int k = 0; k < db.length; k++) {
                Targets.Buffer b = db[k] >= 0 && db[k] < 16 ? targets.buffers[db[k]] : null;
                colors[k] = b == null ? targets.buffers[colorBuffer].main() : b.main();
            }
            f = targets.fbo(colors, worldDepth());
            if (mask < inst.fboByMask.length) {
                inst.fboByMask[mask] = f;
            }
        }
        return f;
    }

    /** The default gbuffers framebuffer (the pack's color buffer and the main depth), cached per flip state. */
    private int defaultFbo() {
        if (defaultAlloc != allocGen) {
            defaultFbo[0] = 0;
            defaultFbo[1] = 0;
            defaultAlloc = allocGen;
        }
        Targets.Buffer b = targets.buffers[colorBuffer];
        int k = b.mainIsA ? 1 : 0;
        if (defaultFbo[k] == 0) {
            defaultFbo[k] = targets.fbo(new int[]{b.main()}, worldDepth());
        }
        return defaultFbo[k];
    }

    /**
     * Feedback reads: a gbuffers program that samples a colortex it also draws into (Sildur's water reads colortex4,
     * the scene behind it, while writing colortex4). OptiFine and Iris let the draw read the attachment itself, which
     * makes Intel's driver resolve and decompress the whole buffer for every such draw. The program reads a copy taken
     * at its first draw in the frame instead: what it would have read from every other pixel. Debug switch to keep the
     * old in-place read: -Dantimatter_shaders.feedbackInPlace=true.
     */
    private static final boolean FEEDBACK_IN_PLACE = Boolean.getBoolean("antimatter_shaders.feedbackInPlace");
    private final java.util.IdentityHashMap<PackInstance, int[]> feedback = new java.util.IdentityHashMap<>();
    private final int[] feedbackCopy = new int[16];
    private final int[] feedbackFrame = new int[16];
    private int feedbackW, feedbackH, feedbackGen = -1;
    private int feedbackCopies;
    private int copyImage = -1;

    private boolean copyImage() {
        if (copyImage < 0) {
            var caps = org.lwjgl.opengl.GL.getCapabilities();
            copyImage = caps.OpenGL43 || caps.GL_ARB_copy_image ? 1 : 0;
        }
        return copyImage == 1;
    }

    /** Per sampler of a gbuffers instance: the buffer index it reads while drawing into it, or -1. Null when none. */
    private int[] feedbackOf(PackInstance inst) {
        if (FEEDBACK_IN_PLACE || inst.shadow) {
            return null;
        }
        int[] f = feedback.get(inst);
        if (f != null && f.length == inst.samplerNames.length) {
            return f.length == 0 || f[0] != -2 ? f : null;
        }
        String[] names = inst.samplerNames;
        Map<String, Integer> cs = custom.get(STAGE_NAMES[0]);
        f = new int[names.length];
        boolean any = false;
        for (int k = 0; k < names.length; k++) {
            f[k] = -1;
            int b = ShaderPack.bufferIndex(names[k]);
            if (b < 0 || b >= 16 || cs != null && cs.containsKey(names[k]) || !RawTexture.kind(inst.samplerGlsl[k]).isEmpty()) {
                continue;
            }
            for (int d : inst.drawBuffers) {
                if (d == b) {
                    f[k] = b;
                    any = true;
                    break;
                }
            }
        }
        if (!any) {
            f = names.length == 0 ? f : new int[names.length];
            if (names.length > 0) {
                java.util.Arrays.fill(f, -2);
            }
            feedback.put(inst, f);
            return null;
        }
        feedback.put(inst, f);
        return f;
    }

    /** This frame's copy of buffer b (made on the first feedback read of the frame). */
    private int feedbackTexture(int b) {
        Targets.Buffer buf = targets.buffers[b];
        if (buf == null) {
            return 0;
        }
        int fw = buf.width(targets.width), fh = buf.height(targets.height);
        if (feedbackW != targets.width || feedbackH != targets.height || feedbackGen != allocGen) {
            for (int i = 0; i < feedbackCopy.length; i++) {
                if (feedbackCopy[i] != 0) {
                    GlStateManager._deleteTexture(feedbackCopy[i]);
                    feedbackCopy[i] = 0;
                }
            }
            java.util.Arrays.fill(feedbackFrame, -1);
            feedbackW = targets.width;
            feedbackH = targets.height;
            feedbackGen = allocGen;
        }
        if (feedbackCopy[b] == 0) {
            feedbackCopy[b] = Targets.colorTexture(buf, fw, fh);
        }
        if (feedbackFrame[b] != frame) {
            org.lwjgl.opengl.GL43C.glCopyImageSubData(buf.main(), GL11C.GL_TEXTURE_2D, 0, 0, 0, 0,
                    feedbackCopy[b], GL11C.GL_TEXTURE_2D, 0, 0, 0, 0, fw, fh, 1);
            feedbackFrame[b] = frame;
            feedbackCopies++;
        }
        return feedbackCopy[b];
    }

    private void bindSamplers(PackInstance inst, ProgState ps) {
        String[] names = inst.samplerNames;
        int n = names.length;
        if (n == 0) {
            return;
        }
        if (inst.texGen != texGen) {
            for (int k = 0; k < n; k++) {
                inst.textures[k] = texture(names[k], inst.samplerGlsl[k], 0);
            }
            inst.texGen = texGen;
        }
        int active = GlStateManager._getActiveTexture();
        int[] fb = copyImage() ? feedbackOf(inst) : null;
        for (int k = 0; k < n; k++) {
            int tex = fb != null && fb[k] >= 0 ? feedbackTexture(fb[k]) : inst.textures[k];
            bind(inst.units[k], tex);
            shadow.compare(inst.units[k], tex, inst.samplerShadow[k]);
        }
        GlStateManager._activeTexture(active);
        if (!ps.unitsSet || ps.samplerNames != names) {
            int[] locations = ps.locations(names, null);
            ps.unitsSet = true;
            for (int k = 0; k < n; k++) {
                int loc = locations[k];
                if (loc >= 0) {
                    GL20C.glUniform1i(loc, inst.units[k]);
                }
            }
        }
    }

    /** Binds a texture to a unit; GlStateManager tracks units 0 to 11, raw GL above. */
    static void bind(int unit, int tex) {
        int target = RawTexture.target(tex);
        if (target != GL11C.GL_TEXTURE_2D) {
            // beside the unit's picture, which GlStateManager goes on knowing
            GL13C.glActiveTexture(GL13C.GL_TEXTURE0 + unit);
            GL11C.glBindTexture(target, tex);
            GL13C.glActiveTexture(GlStateManager._getActiveTexture());
            return;
        }
        if (unit < 12) {
            GlStateManager._activeTexture(GL13C.GL_TEXTURE0 + unit);
            GlStateManager._bindTexture(tex);
        } else {
            GL13C.glActiveTexture(GL13C.GL_TEXTURE0 + unit);
            GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, tex);
            GL13C.glActiveTexture(GlStateManager._getActiveTexture());
        }
    }

    /** The texture a pack sampler reads. {@code stage}: 0 gbuffers, 1 deferred and prepare, 2 composite and final. */
    int texture(String name, String glslType, int stage) {
        if (name.equals(PlacedLamps.SAMPLER)) return hues;
        if (name.equals(NoiseVolume.SAMPLER)) return noiseVolume;
        if (name.equals(rip.antimatter.shaders.glsl.LandSkins.SAMPLER)) return LandSheetTexture.get();
        if (name.equals(rip.antimatter.shaders.glsl.LandSkins.ATLAS)) return LandSheetTexture.blocks();
        int b = ShaderPack.bufferIndex(name);
        Map<String, Integer> cs = custom.get(STAGE_NAMES[stage]);
        String kind = RawTexture.kind(glslType);
        if (!kind.isEmpty()) {
            Integer own = cs == null ? null : cs.get(name + kind); // no buffer has another shape than a picture
            return own != null ? own : compute == null ? 0 : compute.texture(name, kind);
        }
        Integer c = cs == null || stage > 0 && b >= 0 && (written & 1 << b) != 0 ? null : cs.get(name);
        if (c != null) {
            return c == ATLAS_NORMALS ? PbrAtlas.normals() != 0 ? PbrAtlas.normals() : normalsTex
                    : c == ATLAS_SPECULAR ? PbrAtlas.specular() != 0 ? PbrAtlas.specular() : specularTex : c;
        }
        if (compute != null) {
            int own = compute.texture(name, "");
            if (own != 0) {
                return own;
            }
            if (Shadow.number(name) > 1 && shadow.active) {
                return shadow.color(name);
            }
        }
        if (b >= 0) {
            Targets.Buffer buf = targets.buffers[b];
            return buf == null ? 0 : buf.main();
        }
        boolean shadowType = glslType != null && glslType.contains("Shadow");
        return switch (name) {
            case "depthtex0", "gdepthtex" -> stage == 0 ? targets.depthTex1 : worldDepth();
            case "depthtex1" -> targets.depthTex1;
            case "depthtex2" -> targets.depthTex2;
            case "shadowtex0", "shadowtex1", "shadow", "watershadow", "shadowtex0HW", "shadowtex1HW" ->
                    shadow.active ? shadow.depth(name) : shadowType ? shadowDepthCmp : shadowDepth;
            case "shadowcolor", "shadowcolor0", "shadowcolor1" -> shadow.active ? shadow.color(name) : shadowColor;
            case "noisetex" -> noise;
            case Rebuild.SMALL, Rebuild.SMALL_DEPTH, Rebuild.PAST, Rebuild.SURE -> full == null ? 0 : full.texture(name);
            case "am_DhLightDepth" -> stage == 2 && state.dhLayerReady && lod.ready(mainDepth())
                    && lodSnapshot.width == targets.width && lodSnapshot.height == targets.height
                    ? lodSnapshot.depthTex1 : white();
            case "dhDepthTex", "dhDepthTex0" -> {
                int t = dh != null && !dh.joined ? rip.antimatter.shaders.compat.DistantHorizons.depthTexture() : 0;
                yield t != 0 ? t : white(); // no LOD anywhere: depth 1
            }
            case "dhDepthTex1" -> dh != null && dh.depth1() != 0 ? dh.depth1() : white();
            case "normals" -> PbrAtlas.normals() != 0 ? PbrAtlas.normals() : normalsTex;
            case "specular" -> PbrAtlas.specular() != 0 ? PbrAtlas.specular() : specularTex;
            // In a full screen step a name nothing is behind ("texture", "tex", "lightmap") is the first unit's, and there the picture so far is.
            default -> stage > 0 && targets.buffers[0] != null && (glslType == null || glslType.equals("sampler2D")) ? targets.buffers[0].main() : 0;
        };
    }

    private static int mainDepth() {
        return Minecraft.getInstance().getMainRenderTarget().getDepthTextureId();
    }

    /** The depth the world draws into and tests against: the main target's, or the pack's own one at a scale under 1. */
    public int worldDepth() {
        return targets.worldDepth != 0 ? targets.worldDepth : mainDepth();
    }

    /** True while this frame renders the world at a reduced internal size (render scale under 1). */
    public boolean scaledWorld() {
        return scaled;
    }

    /** The viewport of the world's framebuffers (scaled frames only; vanilla's own viewport otherwise). */
    public void worldViewport() {
        GlStateManager._viewport(0, 0, viewW, viewH);
        if (full != null) full.move(viewW, viewH);
    }

    /** Stretches the scaled world depth into another target's depth (a mod's or vanilla's copy of the main depth). */
    public void copyWorldDepth(com.mojang.blaze3d.pipeline.RenderTarget into) {
        GlStateManager._glBindFramebuffer(GL30C.GL_READ_FRAMEBUFFER, defaultFbo());
        GlStateManager._glBindFramebuffer(GL30C.GL_DRAW_FRAMEBUFFER, into.frameBufferId);
        GL30C.glBlitFramebuffer(0, 0, viewW, viewH, 0, 0, into.width, into.height, GL11C.GL_DEPTH_BUFFER_BIT, GL11C.GL_NEAREST);
        GlStateManager._glBindFramebuffer(GL30C.GL_FRAMEBUFFER, 0);
    }

    /**
     * The world's size for this frame from the render scale: the window's size at 1, and always at 1 while Distant
     * Horizons draws (its layers and depth are window sized). Antimatter's own far land is as large as the pack's pictures when the pack draws it.
     * Logs the choice at the first frame and when it changes.
     */
    private void chooseSize(int fullW, int fullH) {
        float requested = rip.antimatter.shaders.Shaders.packSize(pack);
        boolean lodBlocks = requested < 1f && (dh != null ? !rip.antimatter.shaders.compat.DistantHorizons.own() : rip.antimatter.shaders.compat.DistantHorizons.active());
        float s = lodBlocks ? 1f : requested;
        int w = fullW, h = fullH;
        if (s < 1f) {
            w = rip.antimatter.shaders.pack.SmallPicture.side(fullW, s);
            h = rip.antimatter.shaders.pack.SmallPicture.side(fullH, s);
        }
        viewW = w;
        viewH = h;
        // At its full size too the world has pictures of its own when several frames are put together.
        targets.apart = full != null && pack.nativeFormat() && !(dh != null ? !rip.antimatter.shaders.compat.DistantHorizons.own() : rip.antimatter.shaders.compat.DistantHorizons.active());
        scaled = w != fullW || h != fullH || targets.apart;
        if (s != loggedScale) {
            // once per pipeline (pack load) and when the scale changes, not on every step of a window resize
            loggedScale = s;
            Log.info("Render scale " + s + ": internal " + w + "x" + h + " for " + fullW + "x" + fullH
                    + (lodBlocks ? " (Distant Horizons is drawing, requested " + requested + ")" : ""));
        }
    }

    /** The colours of placed lamps, 0 until there are any. */
    private int hues;
    /** The volume of noise, 0 if the pack reads none. */
    private int noiseVolume;

    private void noiseVolume() {
        noiseVolume = RawTexture.volume(NoiseVolume.SIDE, NoiseVolume.SIDE, NoiseVolume.SIDE);
        RawTexture.fill(noiseVolume, NoiseVolume.SIDE, NoiseVolume.SIDE, NoiseVolume.SIDE, NoiseVolume.start().join());
    }

    private void lamps() {
        byte[] c = state.lamps.frame(state);
        if (hues == 0) hues = RawTexture.volume(LampVolume.ACROSS, LampVolume.UP, LampVolume.ACROSS);
        if (c != null) RawTexture.fill(hues, LampVolume.ACROSS, LampVolume.UP, LampVolume.ACROSS, c);
    }

    // ------------------------------------------------------------------------------------------- frame flow

    /** Level render start (vanilla bound the main target already). */
    public void beginLevel(Camera camera, Matrix4f view, Matrix4f proj, float partialTick) {
        if (GpuPasses.ON) GpuPasses.frameBegin();
        PbrAtlas.prepare(materialMaps); // resource packs' normal and specular maps (rebuilt after a resource reload)
        frame++;
        lod.clear();
        lodSky = lodSurface = 0;
        state.update(camera, view, proj, partialTick);
        if (restedIn != null) rested();
        state.fog();
        if (state.lamps != null) lamps();
        if (noiseVolume == 0 && pack.noise()) noiseVolume();
        rip.antimatter.shaders.compat.DistantHorizons.frame(state, partialTick, dh != null);
        // The pack draws before DH reports its textures. Use one range for every
        // stage, only after a successful composite, and expire it on a missed frame.
        state.dhLayerReady = dh == null && !lodFailed && lodDisplayed == frame - 1
                && state.dhFogLinked && ShaderTrials.enabled("shaders.dhBlend");
        if (dh != null) {
            rip.antimatter.shaders.compat.DistantHorizons.packSettings("off".equals(prop("dhClouds")));
        }
        Minecraft mc = Minecraft.getInstance();
        com.mojang.blaze3d.pipeline.RenderTarget main = mc.getMainRenderTarget();
        chooseSize(main.width, main.height);
        if (targets.ensure(main.width, main.height, viewW, viewH, main.getDepthTextureId())) {
            allocGen++; // cached framebuffers point at old textures
        }
        if (scaled) {
            // viewWidth, viewHeight and aspectRatio report the world's internal size
            state.width = viewW;
            state.height = viewH;
        }
        if (full != null) full.begin(scaled);
        texGen++;
        boundDraw = -1;
        uniforms.evaluate();
        if (sample != null) sample.begin(worldDepth());
        if (frame == 301 || frame == 1201) {
            Log.info(String.format(java.util.Locale.ROOT, "frame %d gbuffers: %d pack draws, %d framebuffer binds, %d per-draw uniform uploads, %d batches split by entity, %d roles on %d GL programs, %d feedback copies so far%s",
                    frame - 1, statDraws, statFboBinds, statDynUploads, Draw.splits, countRoles(), instances.size(), feedbackCopies,
                    TIMING ? String.format(java.util.Locale.ROOT, ", %.3f ms CPU in shader choice and apply", statNs / 1e6) : ""));
        }
        if (RELINK_LAB > 0 && frame % RELINK_LAB == 0) {
            for (PackInstance i : instances) {
                GlStateManager.glLinkProgram(i.getId()); // through vanilla's wrapper, as Veil and others do
            }
        }
        statNs = 0;
        Draw.splits = 0;
        statDraws = 0;
        statFboBinds = 0;
        statDynUploads = 0;
        Draw.reset();
        if (frame == 300 || frame == 1200) {
            Log.info(String.format(java.util.Locale.ROOT, "frame %d: far %.0f, camera %.1f %.1f %.1f, sun %.1f %.1f %.1f, fog %.2f %.2f %.2f, sky %.2f %.2f %.2f, rain %.2f, eyeInWater %d, eyeBright %.0f %.0f, biome %d, view %.0fx%.0f",
                    frame, state.far, state.camera.x, state.camera.y, state.camera.z, state.sun.x, state.sun.y, state.sun.z, state.fogColor.x, state.fogColor.y,
                    state.fogColor.z, state.skyColor.x, state.skyColor.y, state.skyColor.z, state.rain, state.eyeInWater, state.eyeBlockSmooth, state.eyeSkySmooth,
                    state.biome, state.width, state.height));
        }
        preparedThisFrame = false;
        shadowThisFrame = false;
        deferredThisFrame = false;
        inWorld = true;
    }

    /** Right after vanilla cleared the main target (fog color now known): clears, then the gbuffers framebuffer. */
    public void afterClear() {
        if (GpuPasses.ON) GpuPasses.mark("clears");
        state.fog();
        targets.clear(state.fogColor.x, state.fogColor.y, state.fogColor.z);
        if (dh != null && !dh.joined) {
            // no stale LOD depth on a frame DH does not draw
            dh.clearDepth(rip.antimatter.shaders.compat.DistantHorizons.depthTexture(), state.frameCounter);
        }
        bindDefault();
        if (scaled) {
            // vanilla cleared the main target; the world draws into the pack's own depth at the scaled size
            RenderSystem.depthMask(true);
            if (targets.depthStencil()) {
                GL30C.glClearBufferfi(GL30C.GL_DEPTH_STENCIL, 0, 1f, 0);
            } else {
                try (MemoryStack stack = MemoryStack.stackPush()) {
                    GL30C.glClearBufferfv(GL11C.GL_DEPTH, 0, stack.floats(1f));
                }
            }
            worldViewport();
        }
        Draw.on = true;
        if (compute != null) {
            // begin, the light's map with what belongs to it, prepare: all of it before the world (Iris's order), as the
            // programs in there build on each other
            compute.begin();
            shadowThisFrame = true;
            if (shadow.active) {
                if (GpuPasses.ON) GpuPasses.mark("shadow_other");
                shadow.render();
                compute.leave();
            }
            bindDefault();
            prepare();
        }
        if (GpuPasses.ON) GpuPasses.mark("world_other");
    }

    private int countRoles() {
        int n = 0;
        for (PackInstance i : byRole) {
            if (i != null) {
                n++;
            }
        }
        return n;
    }

    /**
     * The prepare passes, once per frame, before anything of the world is drawn into the pack's buffers: Iris runs them
     * before the sky (gbuffers_skybasic and skytextured), so a pack whose prepare pass fills the colour buffer with its
     * sky (MakeUp) gets its sun and moon drawn over it, not under it.
     */
    public void prepare() {
        if (preparedThisFrame) {
            return;
        }
        preparedThisFrame = true;
        if (!prepare.isEmpty()) {
            state.fog();
            runPasses(prepare, compute != null ? Compute.PREPARE : 1);
            bindDefault();
        }
    }

    /** How large the world is drawn: smaller than the window with render scale. */
    public int worldWidth() {
        return targets.width;
    }

    public int worldHeight() {
        return targets.height;
    }

    /** Binds the framebuffer vanilla-shaded draws go to (the pack's color buffer and the main depth). */
    public void bindDefault() {
        GlStateManager._glBindFramebuffer(GL30C.GL_FRAMEBUFFER, defaultFbo());
        packFboBound = false;
    }

    /** The next terrain layer starts after transparent blocks have written their depth. */
    public void afterTranslucentTerrain() {
        if (lodSky == 0 || lodSurface != 0 || lodFailed || !deferredThisFrame || Draw.phase == Draw.SHADOW) return;
        if (GpuPasses.ON) GpuPasses.mark("depth_copies");
        try {
            lodSurface = targets.copySurface(worldDepth());
        } catch (RuntimeException | LinkageError e) {
            lodFailed = true;
            Log.warn("Distant Horizons: skipping composite after surface depth failure: " + e);
        } finally {
            bindDefault();
        }
    }

    /** Before a terrain layer: prepare passes before the first one, deferred passes before translucent terrain. */
    public void beforeLayer(boolean first, boolean translucent) {
        Draw.phase = Draw.WORLD;
        int labStage = GpuPasses.ON ? state.renderStage : 0;
        if (GpuPasses.ON) labLayer = labStage;
        if (first && !shadowThisFrame) {
            shadowThisFrame = true;
            state.fog(); // vanilla's terrain fog of this frame (start, end, shape) is set up now
            if (shadow.active) {
                if (GpuPasses.ON) GpuPasses.mark("shadow_other");
                shadow.render();
                bindDefault();
            }
        }
        if (first) {
            prepare(); // when the sky did not draw this frame (OLED sky skip, custom sky)
            rip.antimatter.shaders.compat.DistantHorizons.solid(this);
            bindDefault();
            // The apply event may arrive before or after this point. Also arm the next
            // frame, but never reuse a previous frame's depth or color to draw this one.
            if (lodSeen && !lodFailed && lodSky == 0) {
                if (GpuPasses.ON) GpuPasses.mark("depth_copies");
                lodSeen = false;
                lodSky = targets.copySky(worldDepth());
                bindDefault();
            }
        }
        if (sample != null) sample.layer(state.renderStage);
        if (translucent && !deferredThisFrame) {
            deferredThisFrame = true;
            if (GpuPasses.ON) GpuPasses.mark("depth_copies");
            if (dh != null && !dh.joined) {
                dh.copyDepth1(rip.antimatter.shaders.compat.DistantHorizons.depthTexture(), state.frameCounter);
            }
            // the opaque hand goes in before deferred (Iris order): depthtex2 without it, depthtex1 with it
            if (targets.depthTex2 != 0) targets.copyDepth(worldDepth(), targets.depthTex2);
            bindDefault();
            if (GpuPasses.ON) GpuPasses.mark("hand_opaque");
            Hand.renderOpaque();
            bindDefault();
            if (GpuPasses.ON) GpuPasses.mark("depth_copies");
            // The independent DH composite also needs this snapshot on frames with a sky capture.
            if (opaqueDepth || lodSky != 0) targets.copyDepth(worldDepth(), targets.depthTex1);
            if (!deferred.isEmpty()) {
                runPasses(deferred, 1);
            }
            rip.antimatter.shaders.compat.DistantHorizons.water(this);
            bindDefault();
        }
        // beforeHand and endWorld call this with no layer (the stage left from the last program): no terrain label then
        if (GpuPasses.ON) GpuPasses.mark(translucent && labStage != 17 ? "world_other" : layerLabel(labStage));
    }

    /** Debug profile label of the terrain layer about to draw (its render stage). */
    private static String layerLabel(int stage) {
        return switch (stage) {
            case 8 -> "terrain_solid";
            case 9, 10 -> "terrain_cutout";
            case 17 -> "terrain_translucent";
            case 18 -> "terrain_tripwire";
            default -> "terrain_other";
        };
    }

    /**
     * Vanilla's hand moment (its depth clear is skipped): deferred passes and the opaque hand if no translucent terrain ran,
     * then the translucent hand pass with the hand's depth.
     */
    public void beforeHand() {
        if (!deferredThisFrame) {
            beforeLayer(false, true);
        }
        if (rip.antimatter.shaders.compat.Veil.PRESENT) targets.keepDepth(worldDepth());
        bindDefault();
        Hand.depthRange();
        Hand.pass = Hand.later();
        handActive = true;
        Draw.phase = Draw.HAND_PHASE;
        Draw.tag = Draw.tag(Draw.HAND, -1);
        Draw.depth = 0;
        if (GpuPasses.ON) GpuPasses.mark("hand");
    }

    /** Something of the hand was drawn at the game's own moment: its depth counts too. */
    public void handDrawn() {
        if (!handActive || !rip.antimatter.shaders.compat.Veil.PRESENT) return;
        targets.keepDepth(worldDepth());
        bindDefault();
    }

    public void afterHand() {
        if (handActive) {
            GL11C.glDepthRange(0.0, 1.0);
            if (rip.antimatter.shaders.compat.Veil.PRESENT) targets.giveDepthBack(worldDepth());
            handActive = false;
            Hand.pass = Hand.NONE;
        }
    }

    /** End of the level render and hand: composite passes, final into the main target. */
    public void endWorld() {
        Draw.reset();
        Draw.on = false;
        afterHand();
        if (!deferredThisFrame) {
            beforeLayer(false, true);
        }
        inWorld = false;
        if (GpuPasses.ON) GpuPasses.mark("depth_copies");
        if (centerDepthWanted) {
            // one pixel of the shared depth, read back a frame later (no stall)
            if (scaled) {
                // the world's depth is the pack's scaled one: its own centre
                centerDepth.sample(defaultFbo(), viewW, viewH);
            } else {
                com.mojang.blaze3d.pipeline.RenderTarget m = Minecraft.getInstance().getMainRenderTarget();
                centerDepth.sample(m.frameBufferId, m.width, m.height);
            }
            state.centerDepth = centerDepth.update(state.frameTime, floatConst("centerDepthHalflife", 1f));
        }
        runPasses(composite, 2);
        com.mojang.blaze3d.pipeline.RenderTarget main = Minecraft.getInstance().getMainRenderTarget();
        if (GpuPasses.ON) GpuPasses.mark("final");
        begin();
        if (scaled) {
            // the final pass runs at the internal size too (gl_FragCoord and viewWidth agree), then gets stretched
            GlStateManager._glBindFramebuffer(GL30C.GL_FRAMEBUFFER, targets.presentFbo(viewW, viewH));
            GlStateManager._viewport(0, 0, viewW, viewH);
        } else {
            GlStateManager._glBindFramebuffer(GL30C.GL_FRAMEBUFFER, main.frameBufferId);
            GlStateManager._viewport(0, 0, main.width, main.height);
        }
        if (fin != null && fin.computes != null) {
            compute.run(fin, 2, viewW, viewH);
        }
        if (fin != null && fin.program != 0) {
            mipmapsBefore(fin);
            draw(fin, 2);
            mipmapsAfter(fin);
        } else {
            blitColor(targets.buffers[0] != null ? targets.buffers[0].main() : targets.buffers[colorBuffer].main());
        }
        if (!scaled && !lodFailed && lodSky != 0 && lod.ready(main.getDepthTextureId())) {
            if (GpuPasses.ON) GpuPasses.mark("dh_composite");
            compositeDistantTerrain(main.frameBufferId);
        }
        end();
        if (scaled) {
            // upscale of the finished image (sharpened when the core's Upscale Sharpening is on, else linear),
            // nearest of the world depth: the main target holds the world as it would at scale 1 for everything after
            // (outlines, post effects, screenshots, frame generation)
            if (full == null || !full.show(main, viewW, viewH)) targets.present(main, viewW, viewH, main.width, main.height);
            scaled = false; // vanilla's own viewport from here on
        }
        main.bindWrite(true);
        if (GpuPasses.ON) GpuPasses.frameEnd();
    }

    /** Called by DH immediately before its own apply shader would mix the two depth spaces. */
    public boolean acceptDistantTerrain(int color, int depth) {
        if (!inWorld || Draw.phase == Draw.SHADOW || dh != null || lodFailed
                || !lod.receive(color, depth) || !lod.ready(mainDepth())) return false;
        try {
            lodSnapshot.snapshot(color, depth);
            lodSeen = true;
            return lod.receive(lodSnapshot.buffers[0].main(), lodSnapshot.depthTex1);
        } catch (RuntimeException | LinkageError e) {
            lod.clear();
            lodFailed = true;
            throw e;
        }
    }

    private Pass makeLodPass(boolean coverage) {
        String vs = DhComposite.translate(PortableGlsl.Stage.VERTEX, maxGlsl >= 330, false);
        String fs = DhComposite.translate(PortableGlsl.Stage.FRAGMENT, maxGlsl >= 330, coverage);
        int program = link("pack_dh_color", vs, null, fs);
        Map<String, int[]> samplers = Map.of("amLodColor", new int[]{0, GL20C.GL_SAMPLER_2D},
                "amLodDepth", new int[]{1, GL20C.GL_SAMPLER_2D}, "amNearDepth", new int[]{2, GL20C.GL_SAMPLER_2D},
                "amSkyDepth", new int[]{3, GL20C.GL_SAMPLER_2D}, "amSurfaceDepth", new int[]{4, GL20C.GL_SAMPLER_2D},
                "amPackSky", new int[]{5, GL20C.GL_SAMPLER_2D});
        return new Pass("pack_dh_color", program, new int[]{0}, samplers, uniforms.builtins(program));
    }

    /** Only sample independent world depth copies. Main depth can change during post processing. */
    private void compositeDistantTerrain(int mainFbo) {
        try {
            if (lodPass == null) {
                lodPass = makeLodPass(LOD_COVERAGE && !LOD_ALTERNATE);
                if (LOD_ALTERNATE) lodCoveragePass = makeLodPass(true);
                Log.info("Distant Horizons: first color composite, snapshot=" + lodSnapshot.width + "x" + lodSnapshot.height
                        + ", main=" + targets.width + "x" + targets.height
                        + ", surface=" + (lodSurface != 0) + ", coverage=" + LOD_COVERAGE + ", alternate=" + LOD_ALTERNATE);
            }
            long now = LOD_ALTERNATE || LOD_COVERAGE ? System.nanoTime() : 0;
            if ((LOD_ALTERNATE || LOD_COVERAGE) && lodSamples < 6 && (lodSamples == 0 || now >= lodNextSample)) {
                lodSamples++;
                lodNextSample = now + 8_000_000_000L;
                DhLayerProbe.report(lodSnapshot, targets, lodSky, mainDepth());
            }
            lodPackSky = ShaderTrials.enabled("shaders.dhLighting") ? targets.samplePackSky(mainFbo) : white();
            RenderSystem.colorMask(true, true, true, false);
            RenderSystem.enableBlend();
            RenderSystem.defaultBlendFunc();
            draw(LOD_ALTERNATE && DhComposite.marker(now) ? lodCoveragePass : lodPass, 2);
            lodDisplayed = frame;
        } catch (RuntimeException | LinkageError e) {
            lodFailed = true;
            Log.warn("Distant Horizons: skipping color pass for this pipeline: " + e);
        } finally {
            RenderSystem.disableBlend();
            RenderSystem.colorMask(true, true, true, true);
            lod.clear();
        }
    }

    /**
     * The buffers the full screen programs of this stage have written so far: a picture the pack puts in place of
     * colortexN counts only until then (Bliss: its picture, then the buffer). The final program belongs to composite.
     */
    private int written;

    void runPasses(List<Pass> passes, int stage) {
        written = compute == null ? 0 : compute.before(stage, false);
        if (passes.isEmpty()) {
            return;
        }
        begin();
        String back = GpuPasses.ON ? GpuPasses.phase() : null;
        for (Pass p : passes) {
            if (GpuPasses.ON) {
                if (p.lab == null) {
                    p.lab = (passes == prepare ? "prepare:" : passes == deferred ? "deferred:" : passes == composite ? "composite:" : "pass:") + p.name;
                }
                GpuPasses.mark(p.lab);
            }
            if (p.computes != null) {
                compute.run(p, stage, targets.width, targets.height);
            }
            if (p.program == 0) {
                p.outputs.flip(targets);
                written |= p.outputs.flips;
                continue;
            }
            GlStateManager._glBindFramebuffer(GL30C.GL_FRAMEBUFFER, p.outputs.framebuffer(targets, allocGen));
            int[] view = p.outputs.view(targets);
            GlStateManager._viewport(view[0], view[1], view[2], view[3]);
            mipmapsBefore(p);
            draw(p, stage);
            mipmapsAfter(p);
            p.outputs.flip(targets);
            for (int b : p.drawBuffers) if (b >= 0 && b < 32) written |= 1 << b;
        }
        texGen++; // gbuffers drawn after these passes read the new main textures
        end();
        if (GpuPasses.ON && back != null) GpuPasses.mark(back);
    }

    /** One full screen draw of a pass into whatever framebuffer is bound. */
    void draw(Pass p, int stage) {
        if (compute != null) compute.settle();
        use(p, stage);
        if (p.blending != null) p.blending.apply();
        quad();
        if (p.blending != null) Blending.restore();
    }

    /** The program with its textures and values. */
    void use(Pass p, int stage) {
        GlStateManager._glUseProgram(p.program);
        int active = GlStateManager._getActiveTexture();
        for (Map.Entry<String, int[]> e : p.samplers.entrySet()) {
            int unit = e.getValue()[0];
            int glType = e.getValue()[1];
            boolean cmp = glType == GL20C.GL_SAMPLER_2D_SHADOW;
            int tex = p == lodPass || p == lodCoveragePass ? switch (unit) {
                case 2 -> targets.depthTex1;
                case 3 -> lodSky;
                case 4 -> lodSurface != 0 ? lodSurface : targets.depthTex1;
                case 5 -> lodPackSky;
                default -> lod.texture(unit);
            } : texture(e.getKey(), RawTexture.glsl(glType), stage);
            bind(unit, tex);
            shadow.compare(unit, tex, cmp);
            if (!p.unitsSet) {
                GL20C.glUniform1i(GL20C.glGetUniformLocation(p.program, e.getKey()), unit);
            }
        }
        p.unitsSet = true;
        GlStateManager._activeTexture(active);
        FrameState.passUpload = true; // atlasSize keeps the last atlas the world drew with (as Iris reports it)
        int worldStage = state.renderStage;
        state.renderStage = 0; // no world stage in composite and final passes (Iris: 0)
        try {
            p.plan.upload(state);
        } finally {
            FrameState.passUpload = false;
            state.renderStage = worldStage;
        }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            if (p.locMv >= 0) {
                GL20C.glUniformMatrix4fv(p.locMv, false, IDENTITY.get(stack.mallocFloat(16)));
            }
            if (p.locProj >= 0) {
                GL20C.glUniformMatrix4fv(p.locProj, false, QUAD_ORTHO.get(stack.mallocFloat(16)));
            }
            if (p.locTexMat >= 0) {
                GL20C.glUniformMatrix4fv(p.locTexMat, false, IDENTITY.get(stack.mallocFloat(16)));
            }
        }
        if (p.locFogStart >= 0) {
            GL20C.glUniform1f(p.locFogStart, state.fogStart);
        }
        if (p.locFogEnd >= 0) {
            GL20C.glUniform1f(p.locFogEnd, state.fogEnd);
        }
        if (p.locFogColor >= 0) {
            GL20C.glUniform4f(p.locFogColor, state.fogColor.x, state.fogColor.y, state.fogColor.z, 1f);
        }
        if (p.locColorMod >= 0) {
            GL20C.glUniform4f(p.locColorMod, 1f, 1f, 1f, 1f);
        }
        if (p.access != null) compute.bind(p.access);
    }

    private static final Matrix4f IDENTITY = new Matrix4f();
    private static final Matrix4f QUAD_ORTHO = new Matrix4f().setOrtho(0, 1, 0, 1, -1, 1);
    private Pass blit;

    /** Copies a color texture to the bound framebuffer (a pack without a final pass). */
    private void blitColor(int tex) {
        if (blit == null) {
            String vsh = "#version 330 core\nin vec3 Position; in vec2 UV0; out vec2 uv;\nvoid main() { uv = UV0; gl_Position = vec4(Position.xy * 2.0 - 1.0, 0.0, 1.0); }\n";
            String fsh = "#version 330 core\nuniform sampler2D colortex0; in vec2 uv; out vec4 color;\nvoid main() { color = vec4(texture(colortex0, uv).rgb, 1.0); }\n";
            int prog = link("blit", vsh, null, fsh);
            Map<String, int[]> s = new LinkedHashMap<>();
            s.put("colortex0", new int[]{0, GL20C.GL_SAMPLER_2D});
            blit = new Pass("blit", prog, new int[]{0}, s, uniforms.plan(prog, Set.of()));
        }
        GlStateManager._glUseProgram(blit.program);
        int active = GlStateManager._getActiveTexture();
        bind(0, tex);
        GlStateManager._activeTexture(active);
        GL20C.glUniform1i(GL20C.glGetUniformLocation(blit.program, "colortex0"), 0);
        quad();
    }

    void begin() {
        FullSize.still();
        RenderSystem.disableBlend();
        RenderSystem.disableDepthTest();
        RenderSystem.disableCull();
        RenderSystem.depthMask(false);
        RenderSystem.colorMask(true, true, true, true);
    }

    /** Back to the state vanilla's render types leave behind, and vanilla's program and vertex caches told to rebind. */
    void end() {
        if (compute != null) compute.leave();
        RenderSystem.depthMask(true);
        RenderSystem.enableCull();
        GlStateManager._glUseProgram(0);
        ShaderInstanceAccessor.antimatterShaders$setLastProgramId(-1);
        ShaderInstanceAccessor.antimatterShaders$setLastAppliedShader(null);
        GlStateManager._glBindVertexArray(0);
        BufferUploader.invalidate();
        restoreViewport();
    }

    /** The main target's viewport, or mid-world in a scaled frame the world's scaled one (after passes and shadows). */
    void restoreViewport() {
        if (scaled && inWorld) {
            worldViewport();
            return;
        }
        com.mojang.blaze3d.pipeline.RenderTarget main = Minecraft.getInstance().getMainRenderTarget();
        GlStateManager._viewport(0, 0, main.width, main.height);
    }

    private void quad() {
        if (vao == 0) {
            vao = GlStateManager._glGenVertexArrays();
            vbo = GlStateManager._glGenBuffers();
            GlStateManager._glBindVertexArray(vao);
            GlStateManager._glBindBuffer(GL15C.GL_ARRAY_BUFFER, vbo);
            float[] v = {0, 0, 0, 0, 0, 1, 0, 0, 1, 0, 0, 1, 0, 0, 1, 1, 1, 0, 1, 1};
            try (MemoryStack stack = MemoryStack.stackPush()) {
                GL15C.glBufferData(GL15C.GL_ARRAY_BUFFER, stack.floats(v), GL15C.GL_STATIC_DRAW);
            }
            GL20C.glEnableVertexAttribArray(0);
            GL20C.glVertexAttribPointer(0, 3, GL11C.GL_FLOAT, false, 20, 0);
            GL20C.glEnableVertexAttribArray(1);
            GL20C.glVertexAttribPointer(1, 2, GL11C.GL_FLOAT, false, 20, 12);
        } else {
            GlStateManager._glBindVertexArray(vao);
        }
        GL11C.glDrawArrays(GL11C.GL_TRIANGLE_STRIP, 0, 4);
    }

    // ------------------------------------------------------------------------------------------- passes

    /** One pass compiled now (the shadowcomp passes): translated, handed to the driver, waited for. */
    Pass compilePass(ShaderPack.Program prog) {
        Object translated;
        try {
            translated = translatePass(prog, pack.live(prog.fsh()));
        } catch (RuntimeException e) {
            translated = e;
        }
        PendingPass pp = startPass(prog, translated);
        return pp == null ? null : finishPass(pp);
    }

    /** A pass handed to the driver: translated, its program compiling and linking, nothing read back yet. */
    private record PendingPass(ShaderPack.Program prog, int[] drawBuffers, Linking link, boolean optimized, Translator.Result result) {
    }

    /** The same mended, null when there is nothing to mend ({@link Mend}). */
    private static PendingPass mended(PendingPass pp) {
        String v = Mend.text(pp.result.vsh), g = Mend.text(pp.result.gsh), f = Mend.text(pp.result.fsh);
        return v == pp.result.vsh && g == pp.result.gsh && f == pp.result.fsh ? null
                : new PendingPass(pp.prog, pp.drawBuffers, startLink(pp.prog.name(), v, g, f), false, pp.result);
    }

    private interface Making {
        PackInstance make(ResourceLocation id) throws IOException;
    }

    /**
     * An instance from the sources of {@code path}; when the driver refuses them, once more mended ({@link Mend}) and under
     * another name, as the game keeps the stages of a name.
     */
    private PackInstance made(String path, Making making) throws IOException {
        ResourceLocation id = ResourceLocation.fromNamespaceAndPath("antimatter_shaders", path);
        try {
            return making.make(id);
        } catch (IOException | RuntimeException refused) {
            String base = "antimatter_shaders:shaders/core/", v = sources.get(base + path + ".vsh"), f = sources.get(base + path + ".fsh"), v2 = Mend.text(v), f2 = Mend.text(f);
            if (v == v2 && f == f2) throw refused;
            String name = path + "_mended";
            sources.put(base + name + ".vsh", v2);
            sources.put(base + name + ".fsh", f2);
            sources.put(base + name + ".json", sources.get(base + path + ".json").replace('"' + id.toString() + '"', "\"antimatter_shaders:" + name + '"'));
            try {
                return making.make(ResourceLocation.fromNamespaceAndPath("antimatter_shaders", name));
            } catch (IOException | RuntimeException again) {
                throw refused;
            }
        }
    }

    /** A pass translated (any thread): its program, draw buffers and translated sources. */
    private record TranslatedPass(ShaderPack.Program prog, int[] drawBuffers, Translator.Result result, boolean optimized) {
    }

    private TranslatedPass translatePass(ShaderPack.Program prog, List<String> liveFsh) {
        if (CrashGuard.plain()) {
            return translatePass(prog, liveFsh, prog.fsh()); // after a driver crash: the pack's own loops and taps
        }
        String fsh = RayLoops.transform(prog.fsh(), liveFsh, groupVote);
        if (fsh == prog.fsh() && prog.gsh() == null) {
            fsh = BloomTaps.transform(prog.vsh(), fsh, liveFsh);
        }
        if (fsh != prog.fsh()) {
            try {
                return translatePass(prog, liveFsh, fsh);
            } catch (RuntimeException ignored) {
                // The unmodified program below retains the normal error reporting.
            }
        }
        return translatePass(prog, liveFsh, prog.fsh());
    }

    private TranslatedPass translatePass(ShaderPack.Program prog, List<String> liveFsh, String fsh) {
        int[] db = ShaderPack.drawBuffers(liveFsh);
        Translator.Target t = new Translator.Target();
        t.kind = Translator.Kind.COMPOSITE;
        t.attributes = Set.of("Position", "UV0");
        t.macros = pack.standard();
        t.maxGlsl = maxGlsl;
        Translator.Result r = Translations.translate(prog.vsh(), prog.gsh(), fsh, db, t);
        if (db == null) {
            db = new int[Math.max(1, r.outputs)];
            for (int k = 0; k < db.length; k++) {
                db[k] = k;
            }
        }
        return new TranslatedPass(prog, db, r, fsh != prog.fsh());
    }

    /** Render thread: the translated pass (or its translation failure) handed to the driver. */
    private PendingPass startPass(ShaderPack.Program prog, Object translated) {
        try {
            TranslatedPass tp = (TranslatedPass) result(translated);
            for (int b : tp.drawBuffers) {
                if (!prog.name().startsWith("shadowcomp") && b >= 0 && b < 16 && targets.buffers[b] == null) {
                    targets.declare(b, null);
                }
            }
            long t1 = System.nanoTime();
            Translator.Result r = tp.result;
            Linking l = startLink(prog.name(), r.vsh, r.gsh, r.fsh);
            driverNs += System.nanoTime() - t1;
            return new PendingPass(prog, tp.drawBuffers, l, tp.optimized, r);
        } catch (RuntimeException e) {
            passFailed(prog, e);
            return null;
        }
    }

    /** A translation result, or its failure rethrown. */
    private static Object result(Object o) {
        if (o instanceof RuntimeException e) {
            throw e;
        }
        if (o instanceof Error e) {
            throw e;
        }
        return o;
    }

    /**
     * {@code fn} over every item, on this thread and up to {@code antimatter_shaders.translateThreads - 1} of Minecraft's
     * worker threads (default 1: this thread alone). This thread takes items too and then waits
     * only for items already running elsewhere (never for a helper still queued behind other work), so a busy pool costs
     * at most the sequential time. Results in item order: the value, or the RuntimeException or Error the item threw.
     */
    private static <T, R> List<Object> parallel(List<T> items, java.util.function.Function<T, R> fn) {
        int n = items.size();
        Object[] out = new Object[n];
        java.util.concurrent.atomic.AtomicInteger next = new java.util.concurrent.atomic.AtomicInteger();
        java.util.concurrent.CountDownLatch done = new java.util.concurrent.CountDownLatch(n);
        Runnable work = () -> {
            int i;
            while ((i = next.getAndIncrement()) < n) {
                try {
                    out[i] = fn.apply(items.get(i));
                } catch (RuntimeException | Error e) {
                    out[i] = e;
                }
                done.countDown();
            }
        };
        // Helpers: none for now. On a cold JVM (the first K of a session) it ran slower with helpers
        // than on one thread (LoadProfile, Complementary: 1949 against 1027 ms; warm 326 against 539 ms), the JIT
        // compiling for many threads at once. ./gradlew loadProfile -Pparallel measures it again on another machine.
        int helpers = Math.max(0, Math.min(n - 1, Integer.getInteger("antimatter_shaders.translateThreads", 1) - 1));
        for (int h = 0; h < helpers; h++) {
            net.minecraft.Util.backgroundExecutor().execute(work);
        }
        work.run();
        try {
            done.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while programs were translated", e);
        }
        return java.util.Arrays.asList(out);
    }

    private static final String[] LEGACY_BUFFER_NAMES = {"gcolor", "gdepth", "gnormal", "composite", "gaux1", "gaux2", "gaux3", "gaux4"};

    /** The buffers a pass declares {@code const bool <buffer>MipmapEnabled = true;} for (colortexN or the legacy names). */
    private int[] mipmapBuffers(ShaderPack.Program prog) {
        Map<String, String> consts = new LinkedHashMap<>();
        try {
            consts.putAll(ShaderPack.constDirectives(pack.live(prog.vsh())));
            consts.putAll(ShaderPack.constDirectives(pack.live(prog.fsh())));
        } catch (RuntimeException e) {
            return new int[0];
        }
        int[] out = new int[16];
        int n = 0;
        for (int i = 0; i < 16; i++) {
            String v = consts.get("colortex" + i + "MipmapEnabled");
            if (v == null && i < LEGACY_BUFFER_NAMES.length) {
                v = consts.get(LEGACY_BUFFER_NAMES[i] + "MipmapEnabled");
            }
            if (v != null && "true".equals(v.trim()) && targets.buffers[i] != null) {
                if (REUSE_PASSES && ShaderTrials.enabled("shaders.packMipmaps")
                        && PassTargets.baseFetchOnly("colortex" + i,
                        i < LEGACY_BUFFER_NAMES.length ? LEGACY_BUFFER_NAMES[i] : null,
                        prog.vsh(), prog.gsh(), prog.fsh())) continue;
                out[n++] = i;
            }
        }
        if (n > 0) {
            Log.info(prog.name() + ": mipmaps of " + java.util.Arrays.toString(java.util.Arrays.copyOf(out, n)));
        }
        return java.util.Arrays.copyOf(out, n);
    }

    /**
     * Before a pass that reads mipmaps: the levels of those buffers' current textures, made from what earlier programs
     * wrote, and a mipmapped minifying filter while it runs ({@link #mipmapsAfter} puts the plain one back).
     */
    void mipmapsBefore(Pass p) {
        if (p.mipmaps.length == 0) {
            return;
        }
        int active = GlStateManager._getActiveTexture();
        GlStateManager._activeTexture(GL13C.GL_TEXTURE0);
        for (int i : p.mipmaps) {
            Targets.Buffer b = targets.buffers[i];
            GlStateManager._bindTexture(b.main());
            if ((p.generateMipmaps & (1 << i)) != 0) GL30C.glGenerateMipmap(GL11C.GL_TEXTURE_2D);
            GlStateManager._texParameter(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_MIN_FILTER,
                    b.integer ? GL11C.GL_NEAREST_MIPMAP_NEAREST : GL11C.GL_LINEAR_MIPMAP_LINEAR);
        }
        GlStateManager._bindTexture(0);
        GlStateManager._activeTexture(active);
    }

    void mipmapsAfter(Pass p) {
        if (p.mipmaps.length == 0) {
            return;
        }
        int active = GlStateManager._getActiveTexture();
        GlStateManager._activeTexture(GL13C.GL_TEXTURE0);
        for (int i : p.mipmaps) {
            Targets.Buffer b = targets.buffers[i];
            // The flip runs after this reset. Only the current texture was put into mipmap mode.
            GlStateManager._bindTexture(b.main());
            GlStateManager._texParameter(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_MIN_FILTER, b.integer ? GL11C.GL_NEAREST : GL11C.GL_LINEAR);
        }
        GlStateManager._bindTexture(0);
        GlStateManager._activeTexture(active);
    }

    private Pass finishPass(PendingPass pp) {
        ShaderPack.Program prog = pp.prog;
        try {
            long t0 = System.nanoTime();
            int program;
            try {
                program = finishLink(pp.link);
            } catch (RuntimeException failed) {
                if (!pp.optimized) {
                    PendingPass shorter = mended(pp);
                    if (shorter == null) throw failed;
                    program = finishLink(shorter.link);
                    return linked(prog.name(), program, pp.drawBuffers, mipmapBuffers(prog));
                }
                Log.warn("Retrying " + prog.name() + " with the original shader");
                var original = translatePass(prog, pack.live(prog.fsh()), prog.fsh());
                PendingPass retry = startPass(prog, original);
                return retry == null ? null : finishPass(retry);
            }
            if (pp.optimized) Log.info(prog.name() + " uses an optimized shader loop");
            driverNs += System.nanoTime() - t0;
            if (pp.link.cached) {
                fromDisk++;
            }
            return linked(prog.name(), program, pp.drawBuffers, mipmapBuffers(prog));
        } catch (RuntimeException e) {
            passFailed(prog, e);
            return null;
        }
    }

    /** A linked full screen or compute program: its textures and values looked up. */
    Pass linked(String name, int program, int[] drawBuffers, int[] mipmaps) {
        Map<String, int[]> samplers = new LinkedHashMap<>();
        int unit = 0;
        for (Map.Entry<String, int[]> e : Uniforms.active(program).entrySet()) {
            if (Uniforms.isSampler(e.getValue()[1]) && !Compute.image(e.getValue()[1])) {
                samplers.put(e.getKey(), new int[]{unit++, e.getValue()[1]});
            }
        }
        Uniforms.Plan plan = uniforms.plan(program, VANILLA_NAMES);
        centerDepthWanted |= plan.reads("centerDepthSmooth");
        if (!plan.unknown.isEmpty()) {
            Log.info(name + ": uniforms without a source (stay 0): " + plan.unknown);
        }
        Pass pass = new Pass(name, program, drawBuffers, samplers, plan);
        pass.mipmaps = mipmaps;
        if (compute != null) pass.access = compute.access(program);
        return pass;
    }

    private void passFailed(ShaderPack.Program prog, RuntimeException e) {
        errors.add(prog.name() + ": " + e.getMessage());
        ProgramError.add(problems, ProgramError.of(pack, prog.folder(), prog.name(), "", e));
        Log.warn("pass " + prog.name() + " failed: " + e.getMessage());
    }

    /** Time spent translating pass programs and in the driver for them (compile, link, binaries); passes from disk. */
    public long translateNs;
    public long driverNs;
    public int fromDisk;

    /** A program on its way: from the program cache (linked already) or compiling and linking. */
    private record Linking(String name, int program, int v, int g, int f, String key, boolean cached) {
    }

    /** A gbuffers instance of this pipeline whose program a Windows NVIDIA driver gets from source, not a binary. */
    public boolean binaryRisk(String programName) {
        int colon = programName.indexOf(':');
        String base = "antimatter_shaders:shaders/core/" + programName.substring(colon + 1);
        return CrashGuard.binaryRisk(sources.get(base + ".vsh"), sources.get(base + ".fsh"));
    }

    /** Minecraft made the main target's textures again: see {@link Targets#forgetMainDepth}. */
    public void mainTargetRecreated() {
        targets.forgetMainDepth();
    }

    /** Creates a pass program: from Antimatter's program cache when it holds it, else compile and link started. */
    private static Linking startLink(String name, String vsh, String gsh, String fsh) {
        long ts = StallProbe.ON ? StallProbe.start() : 0;
        try {
            return startLink0(name, vsh, gsh, fsh);
        } finally {
            if (StallProbe.ON) StallProbe.program("link_start", name, ts);
        }
    }

    /** The stages of a program. */
    private record Texts(String vsh, String gsh, String fsh) {
    }

    /** Programs that were started before somebody asked for them ({@link #startNext}). */
    private static final Map<Texts, Linking> early = new HashMap<>();

    /** What was started and never asked for. */
    private static void dropEarly() {
        early.values().forEach(Pipeline::drop);
        early.clear();
    }

    private static void drop(Linking l) {
        GL20C.glDeleteProgram(l.program);
        for (int shader : new int[]{l.v, l.g, l.f}) if (shader != 0) GL20C.glDeleteShader(shader);
    }

    private static Linking startLink0(String name, String vsh, String gsh, String fsh) {
        Linking l = early.remove(new Texts(vsh, gsh, fsh));
        if (l != null) return new Linking(name, l.program, l.v, l.g, l.f, l.key, l.cached);
        int program = GlStateManager.glCreateProgram();
        String key = key(vsh, gsh, fsh);
        if (CrashGuard.loadProgram(program, key)) {
            return new Linking(name, program, 0, 0, 0, key, true);
        }
        int v = source(GL20C.GL_VERTEX_SHADER, vsh);
        int g = gsh == null ? 0 : source(0x8DD9, gsh);
        int f = source(GL20C.GL_FRAGMENT_SHADER, fsh);
        GL20C.glAttachShader(program, v);
        if (g != 0) {
            GL20C.glAttachShader(program, g);
        }
        GL20C.glAttachShader(program, f);
        GL20C.glBindAttribLocation(program, 0, "Position");
        GL20C.glBindAttribLocation(program, 1, "UV0");
        ShaderBridge.beforeLink(program, key);
        GL20C.glLinkProgram(program);
        return new Linking(name, program, v, g, f, key, false);
    }

    /** Waits for a started program: its compile and link status (errors as the error screen reads them), then saved. */
    private static int finishLink(Linking l) {
        long ts = StallProbe.ON ? StallProbe.start() : 0;
        try {
            return finishLink0(l);
        } finally {
            if (StallProbe.ON) StallProbe.program("link_finish", l.name, ts);
        }
    }

    private static int finishLink0(Linking l) {
        if (l.cached) {
            return l.program;
        }
        int program = l.program;
        try {
            check(l.name, GL20C.GL_VERTEX_SHADER, l.v);
            if (l.g != 0) {
                check(l.name, 0x8DD9, l.g);
            }
            check(l.name, GL20C.GL_FRAGMENT_SHADER, l.f);
            if (GL20C.glGetProgrami(program, GL20C.GL_LINK_STATUS) == 0) {
                String log = GL20C.glGetProgramInfoLog(program);
                throw new ProgramError.CompileException(l.name, "link", log, l.name + " link: " + log.trim());
            }
        } catch (RuntimeException e) {
            GL20C.glDeleteProgram(program);
            throw e;
        } finally {
            GL20C.glDeleteShader(l.v);
            GL20C.glDeleteShader(l.f);
            if (l.g != 0) {
                GL20C.glDeleteShader(l.g);
            }
        }
        ShaderBridge.saveProgram(program, l.key);
        return program;
    }

    static int link(String name, String vsh, String gsh, String fsh) {
        return finishLink(startLink(name, vsh, gsh, fsh));
    }

    private static int source(int type, String src) {
        int s = GL20C.glCreateShader(type);
        GL20C.glShaderSource(s, rip.antimatter.shaders.glsl.Older.fit(src, rip.antimatter.shaders.Shaders.maxGlsl()));
        GL20C.glCompileShader(s);
        return s;
    }

    private static void check(String name, int type, int s) {
        if (GL20C.glGetShaderi(s, GL20C.GL_COMPILE_STATUS) == 0) {
            String log = GL20C.glGetShaderInfoLog(s);
            String[] l = log.trim().split("\n");
            throw new ProgramError.CompileException(name, type == GL20C.GL_VERTEX_SHADER ? "vertex" : type == GL20C.GL_FRAGMENT_SHADER ? "fragment" : "geometry", log,
                    name + (type == GL20C.GL_VERTEX_SHADER ? ".vsh" : type == GL20C.GL_FRAGMENT_SHADER ? ".fsh" : ".gsh")
                    + ": " + String.join(" | ", java.util.Arrays.copyOf(l, Math.min(3, l.length))));
        }
    }

    // ------------------------------------------------------------------------------------------- textures

    /** In a rehearsal only the names of the pictures that are there, everything else about them is left alone. */
    void textures() {
        if (!rehearsal) {
            int res = noiseSize();
            String noisePath = pack.props.get("texture.noise");
            noise = noisePath != null ? loadTexture(noisePath) : 0;
            if (noise == 0) {
                noise = noiseTexture(res);
            }
            normalsTex = solid(0x80, 0x80, 0xFF, 0xFF);
            specularTex = solid(0, 0, 0, 0);
            shadowColor = solid(0xFF, 0xFF, 0xFF, 0xFF);
            shadowDepth = depthOne(false);
            shadowDepthCmp = depthOne(true);
        }
        for (Map.Entry<String, String> e : pack.props.entrySet()) {
            String k = e.getKey();
            if (!k.startsWith("texture.") || k.equals("texture.noise")) {
                continue;
            }
            String[] parts = k.split("\\.");
            if (parts.length >= 3) {
                packTexture(custom.computeIfAbsent(parts[1], s -> new HashMap<>()), parts[2], e.getValue().trim());
            }
        }
        // customTexture.<name>: a sampler of the pack's own, the same in every program
        Map<String, Integer> everywhere = new HashMap<>();
        for (Map.Entry<String, String> e : pack.props.entrySet()) {
            if (e.getKey().startsWith("customTexture.")) {
                packTexture(everywhere, e.getKey().substring("customTexture.".length()), e.getValue().trim());
            }
        }
        for (String stage : STAGE_NAMES) {
            Map<String, Integer> m = custom.computeIfAbsent(stage, s -> new HashMap<>());
            everywhere.forEach(m::putIfAbsent);
        }
    }

    /** Tests: what the pack calls its pictures, for each stage. The texts of its programs depend on that. */
    Map<String, Set<String>> pictures() {
        Map<String, Set<String>> all = new java.util.TreeMap<>();
        custom.forEach((stage, m) -> all.put(stage, new java.util.TreeSet<>(m.keySet())));
        return all;
    }

    /**
     * A picture, or raw data with its size and format. One sampler name may have several textures: the sampler's type in
     * the program decides, so those that are not two dimensional are kept under the name and their kind.
     */
    private void packTexture(Map<String, Integer> into, String name, String line) {
        if (line.split("\\s+").length == 1) {
            int t = loadTexture(line);
            if (t != 0) {
                into.put(name, t);
            }
            return;
        }
        try {
            String[] words = line.split("\\s+");
            for (int i = 3; i < words.length; i++) words[i] = pack.withOptions(words[i]); // Alpha Piscium gives sizes by name
            RawTexture.Spec s = RawTexture.parse(String.join(" ", words));
            String full = ShaderPackPath.join("shaders", s.path());
            byte[] bytes = pack.src.read(full);
            if (bytes == null) {
                errors.add("texture " + line + " not loaded (missing)");
                return;
            }
            if (rehearsal) {
                RawTexture.alignment(s, bytes.length); // says so when the file is too short
                into.put(name + s.kind(), 0);
                return;
            }
            int id = RawTexture.load(s, bytes, pack.src.text(full + ".mcmeta"));
            owned.add(id);
            into.put(name + s.kind(), id);
        } catch (IOException | RuntimeException e) {
            errors.add("texture " + line + " not loaded: " + e.getMessage());
        }
    }

    /** A texture from the pack (path relative to shaders/), or a game texture (namespace:path); 0 when unsupported. */
    private int loadTexture(String spec) {
        String path = spec.split("\\s+")[0];
        try {
            if (path.contains(":")) {
                Matcher maps = ATLAS_MAPS.matcher(path);
                if (maps.matches()) {
                    atlasMaps = true;
                    return maps.group(1).equals("s") ? ATLAS_SPECULAR : ATLAS_NORMALS;
                }
                if (rehearsal) return 1;
                path = path.replace("dynamic/lightmap_1", "dynamic/light_map_1"); // as the documentation has it, and as the game does
                var tex = Minecraft.getInstance().getTextureManager().getTexture(ResourceLocation.parse(path));
                return tex.getId();
            }
            String full = ShaderPackPath.join("shaders", path);
            if (rehearsal) return pack.src.exists(full) && path.toLowerCase(java.util.Locale.ROOT).endsWith(".png") ? 1 : 0;
            byte[] bytes = pack.src.read(full);
            if (bytes == null || !path.toLowerCase(java.util.Locale.ROOT).endsWith(".png")) {
                errors.add("texture " + spec + " not loaded (missing or raw)");
                return 0;
            }
            boolean blur = false;
            boolean clamp = false;
            String meta = pack.src.text(full + ".mcmeta");
            if (meta != null) {
                blur = meta.replace(" ", "").contains("\"blur\":true");
                clamp = meta.replace(" ", "").contains("\"clamp\":true");
            }
            try (NativeImage img = NativeImage.read(new ByteArrayInputStream(bytes))) {
                int id = TextureUtil.generateTextureId();
                TextureUtil.prepareImage(id, img.getWidth(), img.getHeight());
                img.upload(0, 0, 0, false);
                GlStateManager._texParameter(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_MIN_FILTER, blur ? GL11C.GL_LINEAR : GL11C.GL_NEAREST);
                GlStateManager._texParameter(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_MAG_FILTER, blur ? GL11C.GL_LINEAR : GL11C.GL_NEAREST);
                int wrap = clamp ? GL12C.GL_CLAMP_TO_EDGE : GL11C.GL_REPEAT;
                GlStateManager._texParameter(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_WRAP_S, wrap);
                GlStateManager._texParameter(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_WRAP_T, wrap);
                GlStateManager._texParameter(GL11C.GL_TEXTURE_2D, GL12C.GL_TEXTURE_MAX_LEVEL, 0);
                owned.add(id);
                return id;
            }
        } catch (Exception e) {
            errors.add("texture " + spec + ": " + e.getMessage());
            return 0;
        }
    }

    /** The material maps of the block atlas by the names packs know them by: they are made anew with the resource packs, so what stands for them is looked up at every use. */
    private static final Pattern ATLAS_MAPS = Pattern.compile("(?:minecraft:)?textures/atlas/blocks_([nms])\\.png");
    private static final int ATLAS_NORMALS = -1, ATLAS_SPECULAR = -2;
    private boolean atlasMaps;

    private final List<Integer> owned = new ArrayList<>();

    private int noiseSize() {
        return rip.antimatter.plain.Old.clamp((int) floatConst("noiseTextureResolution", 256f), 16, 2048);
    }

    /** The noise of a size, the same for every pack that brings none. Made on the pack's thread ({@link #texts}): five milliseconds. */
    private static volatile byte[] noiseMade;

    private static byte[] noise(int size) {
        byte[] b = noiseMade;
        if (b != null && b.length == size * size * 4) return b;
        b = new byte[size * size * 4];
        java.util.Random r = new java.util.Random(0x5EED);
        for (int i = 0; i < b.length; i++) b[i] = (byte) r.nextInt(256);
        return noiseMade = b;
    }

    private int noiseTexture(int size) {
        ByteBuffer buf = MemoryUtil.memAlloc(size * size * 4).put(noise(size)).flip();
        int id = upload(size, size, GL11C.GL_RGBA8, GL11C.GL_RGBA, GL11C.GL_UNSIGNED_BYTE, buf, GL11C.GL_LINEAR, GL11C.GL_REPEAT);
        MemoryUtil.memFree(buf);
        return id;
    }

    private int solid(int r, int g, int b, int a) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            ByteBuffer px = stack.bytes((byte) r, (byte) g, (byte) b, (byte) a);
            return upload(1, 1, GL11C.GL_RGBA8, GL11C.GL_RGBA, GL11C.GL_UNSIGNED_BYTE, px, GL11C.GL_NEAREST, GL11C.GL_REPEAT);
        }
    }

    /** A 1x1 depth texture at the far plane: a shadow map in which nothing casts a shadow. */
    private int depthOne(boolean compare) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            ByteBuffer px = stack.malloc(4);
            px.putFloat(0, 1f);
            int id = upload(1, 1, GL14C.GL_DEPTH_COMPONENT32, GL11C.GL_DEPTH_COMPONENT, GL11C.GL_FLOAT, px, compare ? GL11C.GL_LINEAR : GL11C.GL_NEAREST, GL12C.GL_CLAMP_TO_EDGE);
            GlStateManager._bindTexture(id);
            GlStateManager._texParameter(GL11C.GL_TEXTURE_2D, GL14C.GL_TEXTURE_COMPARE_MODE, compare ? GL30C.GL_COMPARE_REF_TO_TEXTURE : 0);
            GlStateManager._texParameter(GL11C.GL_TEXTURE_2D, GL14C.GL_TEXTURE_COMPARE_FUNC, GL11C.GL_LEQUAL);
            GlStateManager._bindTexture(0);
            return id;
        }
    }

    private int upload(int w, int h, int internal, int format, int type, ByteBuffer data, int filter, int wrap) {
        int id = GlStateManager._genTexture();
        GlStateManager._bindTexture(id);
        GlStateManager._texParameter(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_MIN_FILTER, filter);
        GlStateManager._texParameter(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_MAG_FILTER, filter);
        GlStateManager._texParameter(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_WRAP_S, wrap);
        GlStateManager._texParameter(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_WRAP_T, wrap);
        int[] unpack = Unpack.begin(); // tight rows, whatever vanilla's last sprite upload left set
        try {
            GL11C.glTexImage2D(GL11C.GL_TEXTURE_2D, 0, internal, w, h, 0, format, type, data);
        } finally {
            Unpack.end(unpack);
        }
        GlStateManager._bindTexture(0);
        owned.add(id);
        return id;
    }

    // ------------------------------------------------------------------------------------------- teardown

    /** Where the player was when this one drew last. */
    private java.lang.ref.WeakReference<Object> restedIn;

    /**
     * Shaders off, or another pack draws, with this one kept for a quick return: programs, buffers and shadow maps stay, so that the next picture with it costs no more than
     * any other. The pack's zip is let go. {@link #release} gives the memory back.
     */
    public void rest() {
        if (later != null) {
            later.stop(); // the pack's files are closed here, it begins anew when shaders come on again
            later = null;
        }
        animationCycles = null;
        afterHand();
        inWorld = false;
        restedIn = new java.lang.ref.WeakReference<>(Minecraft.getInstance().level);
        targets.rest();
        if (full != null) full.rest();
        if (compute != null) compute.release(); // images that a pack fills over many frames: they would show the world as it was
        try {
            pack.src.close(); // a zip pack opens again if a program not built yet needs its files
        } catch (IOException e) {
            Log.warn("closing " + pack.src.name + ": " + e);
        }
    }

    /** Resting, and its graphics memory is needed or has not been used for long: the buffers and the shadow maps go, the programs and the small textures stay. */
    public void release() {
        targets.close();
        if (full != null) full.release();
        shadow.release();
    }

    /** Resting, and the world is left. */
    public void leave() {
        if (state.lamps != null) state.lamps.leave();
    }

    /** Bytes of graphics memory that {@link #release} gives back, about. */
    public long bytes() {
        return targets.bytes() + shadow.bytes() + (full == null ? 0 : full.bytes());
    }

    /** The first picture after a rest. The shadow map is still right where the player stands where it was drawn; the land counts its changes itself. */
    private void rested() {
        double x = state.camX - state.prevCamX, y = state.camY - state.prevCamY, z = state.camZ - state.prevCamZ;
        if (restedIn.get() != Minecraft.getInstance().level || x * x + y * y + z * z > 16 * 16) shadow.outdated();
        restedIn = null;
    }

    public void close() {
        if (later != null) {
            later.stop();
            later = null;
            rip.antimatter.shaders.glsl.Translations.forget();
        }
        if (starter == this) { // else they are those of the pack that was chosen meanwhile
            starter = null;
            dropEarly();
            try {
                ShaderBridge.forgetPrograms();
            } catch (LinkageError olderCore) {
                // nothing was started there
            }
        }
        if (pending != null) {
            for (PendingPass pp : pending.values()) if (pp != null) drop(pp.link); // stopped before anybody asked for them
            pending = null;
        }
        // the shadow pass first: it lets Antimatter drop its copies of the shadow instances before they close
        shadow.close();
        if (sample != null) sample.close();
        if (full != null) full.close();
        if (state.lamps != null) state.lamps.close();
        if (noiseVolume != 0) {
            RawTexture.forget(noiseVolume);
            GL11C.glDeleteTextures(noiseVolume);
            noiseVolume = 0;
        }
        if (hues != 0) {
            RawTexture.forget(hues);
            GL11C.glDeleteTextures(hues);
            hues = 0;
        }
        if (dh != null) {
            dh.close();
            dh = null;
        }
        for (PackInstance i : instances) {
            try {
                i.close();
            } catch (Throwable t) {
                Log.warn("closing " + i.program + ": " + t);
            }
        }
        instances.clear();
        shared.clear();
        java.util.Arrays.fill(byRole, null);
        variants.clear();
        if (compute != null) {
            if (fin != null) composite.add(fin);
            for (List<Pass> l : List.of(prepare, deferred, composite)) Compute.close(l);
            fin = null;
            compute.close();
            GeometryStage.close();
        }
        for (List<Pass> l : List.of(prepare, deferred, composite)) {
            for (Pass p : l) {
                GlStateManager.glDeleteProgram(p.program);
            }
            l.clear();
        }
        if (fin != null) {
            GlStateManager.glDeleteProgram(fin.program);
            fin = null;
        }
        if (lodPass != null) {
            GlStateManager.glDeleteProgram(lodPass.program);
            lodPass = null;
        }
        if (lodCoveragePass != null) {
            GlStateManager.glDeleteProgram(lodCoveragePass.program);
            lodCoveragePass = null;
        }
        lodSnapshot.close();
        if (blit != null) {
            GlStateManager.glDeleteProgram(blit.program);
            blit = null;
        }
        for (int t : owned) {
            RawTexture.forget(t);
            GlStateManager._deleteTexture(t);
        }
        owned.clear();
        if (vao != 0) {
            GlStateManager._glDeleteVertexArrays(vao);
            GlStateManager._glDeleteBuffers(vbo);
            vao = 0;
        }
        targets.close();
        centerDepth.close();
        sources.clear();
    }

    /** Path helper (pack paths always use '/'). */
    static final class ShaderPackPath {
        static String join(String a, String b) {
            String p = b.startsWith("/") ? b.substring(1) : b;
            return a + "/" + p;
        }
    }
}
