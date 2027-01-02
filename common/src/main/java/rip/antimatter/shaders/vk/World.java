package rip.antimatter.shaders.vk;

import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.vertex.VertexFormat;
import com.mojang.renderpearl.api.pipeline.BlendFunction;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.CompareOp;
import com.mojang.renderpearl.api.pipeline.DepthStencilState;
import com.mojang.renderpearl.api.pipeline.PolygonMode;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.pipeline.ShaderType;
import com.mojang.renderpearl.backend.vulkan.VulkanConst;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuTextureView;
import com.mojang.renderpearl.backend.vulkan.VulkanRenderPipeline;
import rip.antimatter.shaders.Log;
import rip.antimatter.shaders.Shaders;
import rip.antimatter.shaders.glsl.LandSkins;
import rip.antimatter.shaders.glsl.ProgramSpec;
import rip.antimatter.shaders.glsl.Stage;
import rip.antimatter.shaders.glsl.Translated;
import rip.antimatter.shaders.glsl.VulkanCompiler;
import rip.antimatter.shaders.pack.PackInfo;
import rip.antimatter.shaders.pack.ShaderPack;
import rip.antimatter.modern.Tagging;
import net.minecraft.client.Minecraft;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VK12;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Everything drawn as geometry: which pack program answers which pipeline of the game, and the ids and tables they read. */
public final class World {
    /** Every pipeline the game made, by its place (mixin/vk/PipelineNameMixin). */
    static final Map<String, RenderPipeline> NAMES = new ConcurrentHashMap<>();

    private final Renderer r;
    /** Buffers any world program writes. */
    int[] attachments;

    /** Buffers that are drawn into together. A card takes eight at a time; packs whose world programs write more than that in all get several of these, nearly every pack has one. */
    private static final class Group {
        final int[] attachments;
        int[] formats;
        long pass;

        Group(int buffers) {
            attachments = new int[Integer.bitCount(buffers)];
            for (int i = 0, n = 0; i < 16; i++) if ((buffers & 1 << i) != 0) attachments[n++] = i;
        }

        /** The buffer most programs write comes first: Mesa's renderer on the processor writes no colours at all where the first one is masked. */
        void first(int[] uses) {
            int best = 0;
            for (int i = 1; i < attachments.length; i++) if (uses[attachments[i]] > uses[attachments[best]]) best = i;
            int b = attachments[best];
            System.arraycopy(attachments, 0, attachments, 1, best);
            attachments[0] = b;
        }
    }

    private static final int MOST = Integer.getInteger("antimatter_shaders.attachments", 16);
    /** In the order a frame needs them, so that the next group is opened as rarely as possible. */
    private static final List<Role> ORDER = List.of(Role.SKY, Role.SKY_TEXTURED, Role.FAR_SOLID, Role.LAND_SOLID, Role.LAND_CUTOUT, Role.ENTITIES, Role.GLINT, Role.EYES, Role.BLOCK, Role.ENTITIES_GLOWING, Role.HAND, Role.PARTICLES, Role.DAMAGED,
            Role.FAR_BLENDED, Role.LAND_TRANSLUCENT, Role.ENTITIES_TRANSLUCENT, Role.BLOCK_TRANSLUCENT, Role.TEXT, Role.ENTITY_SHADOW, Role.BEACON, Role.LIGHTNING, Role.LINES, Role.BASIC, Role.PARTICLES_TRANSLUCENT, Role.CLOUDS, Role.WEATHER, Role.BORDER, Role.HAND_WATER);
    private Group[] groups;
    /** By role; the same program is always in the same group. */
    private final int[] group = new int[Role.values().length];
    /** The group that is drawn into, or will be when the real pass begins again. */
    int open;
    /** Where in the depth the picture goes: the hand is squeezed. */
    float near, far = 1;
    /** Buffers world programs read while they may be drawn into, as bits, and copies of them. */
    private volatile int feedback;
    final Image[] copies = new Image[16];
    /** Each made once, by whoever asks first; who asks meanwhile waits. Finished ones are in {@link #finished} as well. Both under the lock of the map. */
    private final Map<String, FutureTask<Made>> made = new HashMap<>();
    private final List<Made> finished = new ArrayList<>();
    private final Map<Asked, PackPass.Choice> choices = new HashMap<>();
    private Gpu.Buffer states;
    long statesBuffer, tagsBuffer, tagsOffset, tagsSize = 16;
    int drawTag;

    private record Made(Program program, PackInfo.Program about) {
    }

    World(Renderer r) {
        this.r = r;
    }

    /** The pack's program for a role. Native packs light animals like the land; name tags and signs stay as the game writes them, readable in the dark. */
    private PackInfo.Program of(Role x) {
        return x == Role.TEXT && r.pack.nativeFormat() ? null : r.info.geometry.get(x.program);
    }

    void plan() {
        int world = 0;
        for (Role x : Role.values()) {
            PackInfo.Program p = of(x);
            if (p == null || x.shadow()) continue;
            for (int b : p.drawBuffers == null ? new int[]{0} : p.drawBuffers) if (b >= 0 && b < 16) world |= 1 << b;
        }
        if (world == 0) world = 1;
        attachments = new Group(world).attachments;
        groups(world);
        int[] uses = new int[16];
        for (Role x : Role.values()) {
            PackInfo.Program p = of(x);
            if (p == null || x.shadow()) continue;
            for (int b : p.drawBuffers == null ? new int[]{0} : p.drawBuffers) if (b >= 0 && b < 16) uses[b]++;
        }
        for (Group g : groups) g.first(uses);
        // mc_Entity and light by block state number: the id in 24 bits (all ones: none), the light above
        int n = Block.BLOCK_STATE_REGISTRY.size();
        states = new Gpu.Buffer(Math.max(16, n * 4L), VK12.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT, true, false);
        for (int i = 0; i < n; i++) {
            BlockState s = Block.BLOCK_STATE_REGISTRY.byId(i);
            MemoryUtil.memPutInt(states.address + i * 4L, (s == null ? -1 : r.state.ids.block(s)) & 0xFFFFFF | (s == null ? 0 : s.getLightEmission()) << 24);
        }
        statesBuffer = states.handle;
        PackInfo.Program glowing = r.info.geometry.get("gbuffers_entities_glowing"), plain = r.info.geometry.get("gbuffers_entities");
        tags = new Tags(r.state.ids, glowing != null && (plain == null || !glowing.name.equals(plain.name)), switch (r.info.particles) {
            case "before" -> -1;
            case "after" -> 1;
            default -> 0;
        }, r.info.shadow.entityReach() < r.info.shadow.distance ? r.info.shadow.entityReach() : Double.POSITIVE_INFINITY);
        tags.casters(r.info.shadow);
        if (r.state.moving) tags.movers = new Movers();
    }

    private int group(Role x) {
        return groups.length == 1 ? 0 : group[x.ordinal()];
    }

    /** What the next draw will probably be: that group is opened at once, and not another one first. */
    void next(Role x) {
        open = group(x);
    }

    private void groups(int world) {
        int most = Math.min(Gpu.maxAttachments, MOST);
        if (Integer.bitCount(world) <= most) {
            groups = new Group[]{new Group(world)};
            return;
        }
        List<Integer> sets = new ArrayList<>();
        Map<String, Integer> programs = new HashMap<>();
        for (Role x : ORDER) {
            PackInfo.Program p = of(x);
            if (p == null && x.far()) continue;
            int need = 0;
            for (int b : p == null ? new int[]{colorBuffer()} : p.drawBuffers == null ? new int[]{0} : p.drawBuffers) if (b >= 0 && b < 16) need |= 1 << b;
            Integer to = p == null ? null : programs.get(p.name);
            for (int i = sets.size() - 1; to == null && i >= 0; i--) if ((sets.get(i) | need) == sets.get(i)) to = i;
            if (to == null && !sets.isEmpty() && Integer.bitCount(sets.getLast() | need) <= most) {
                to = sets.size() - 1;
                sets.set(to, sets.getLast() | need);
            }
            if (to == null) {
                to = sets.size();
                sets.add(need);
            }
            if (p != null) programs.put(p.name, to);
            group[x.ordinal()] = to;
        }
        groups = new Group[sets.size()];
        StringBuilder s = new StringBuilder();
        for (int i = 0; i < groups.length; i++) {
            groups[i] = new Group(sets.get(i));
            s.append(i == 0 ? "" : ", ").append(Arrays.toString(groups[i].attachments));
        }
        Log.info("The pack draws the world into " + Integer.bitCount(world) + " buffers, " + most + " go at a time: " + s);
    }

    // ---- programs

    /** Land, and with it every kind of drawing that was ever needed on this PC ({@link Kinds}). The rare rest follows once the world is seen. */
    List<Future<?>> start(ExecutorService pool) {
        for (Group g : groups) {
            g.formats = new int[g.attachments.length];
            for (int i = 0; i < g.formats.length; i++) g.formats[i] = r.targets.buffers[g.attachments[i]].format.vk();
            g.pass = Passes.pass(g.formats, VK12.VK_FORMAT_D32_SFLOAT, 0);
        }
        List<Future<?>> out = new ArrayList<>();
        Geometry land = new Geometry(Geometry.Kind.LAND, null, true, r.colour);
        for (Role x : List.of(Role.LAND_SOLID, Role.LAND_CUTOUT, Role.LAND_TRANSLUCENT)) out.add(pool.submit(() -> make(x, land)));
        for (Kinds.Kind k : Kinds.known()) out.add(pool.submit(() -> ready(k)));
        if (r.distance != null) for (int i = 0; i < 2; i++) {
            int which = i;
            out.add(pool.submit(() -> fars[which] = far(which == 0 ? Role.FAR_SOLID : Role.FAR_BLENDED)));
        }
        return out;
    }

    void done(List<Future<?>> started) throws Exception {
        for (Future<?> f : started) f.get();
        warm();
    }

    /** A world program that reads a buffer the world is drawn into gets a copy of it. */
    private void reads(Made m) {
        materials.normals |= m.program.t.needed.contains("am_Normals");
        materials.speculars |= m.program.t.needed.contains("am_Specular");
        for (Translated.Resource x : m.program.t.resources) {
            int b = x.type() == Translated.Type.SAMPLER ? ShaderPack.bufferIndex(x.name()) : -1;
            for (int a : attachments) if (a == b && (feedback & 1 << b) == 0) {
                feedback |= 1 << b;
                Log.info(m.program.name + " reads colortex" + b + ", which the world is drawn into: it gets a copy");
            }
        }
    }

    /** Whether the pass that is open draws into this buffer. */
    boolean into(int buffer) {
        for (int a : groups[open].attachments) if (a == buffer) return true;
        return false;
    }

    /** Output slot to attachment of the group's pass. */
    private static int[] slots(PackInfo.Program p, int[] attachments) {
        int n = p.drawBuffers == null ? 8 : p.drawBuffers.length;
        int[] s = new int[n];
        for (int i = 0; i < n; i++) {
            s[i] = -1;
            for (int k = 0; k < attachments.length; k++) if (attachments[k] == (p.drawBuffers == null ? i : p.drawBuffers[i])) s[i] = k;
        }
        return s;
    }

    /** The program for a role with this geometry, the pack's or our own plain one; made now when it is not there yet. Any thread. */
    private Made make(Role x, Geometry g) {
        PackInfo.Program p = of(x);
        String key = (p == null ? "own " + x : p.name) + "|" + g.key();
        FutureTask<Made> f, mine = new FutureTask<>(() -> create(x, g, p));
        synchronized (made) {
            f = made.putIfAbsent(key, mine);
        }
        if (f == null) {
            f = mine;
            mine.run();
        }
        try {
            return f.get();
        } catch (ExecutionException e) {
            throw e.getCause() instanceof RuntimeException r ? r : new IllegalStateException(e.getCause());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private Made create(Role x, Geometry g, PackInfo.Program p) {
        int[] attachments = x.shadow() ? null : groups[group(x)].attachments;
        Made m = null;
        if (p != null) {
            try {
                ProgramSpec spec = r.spec(p.name, x.shadow() ? ProgramSpec.Kind.SHADOW : ProgramSpec.Kind.GBUFFERS, x.far() ? skins(p) : p.sources, g, x.shadow() ? r.screens.shadow.slots(p) : slots(p, attachments));
                spec.bare = x == Role.LAND_SOLID || x == Role.LAND_CUTOUT;
                m = new Made(new Program(p.name, r.compiler.compile(spec), Geometry.layout()), p);
            } catch (RuntimeException | StackOverflowError e) {
                r.problem(p.name, e);
            }
        }
        if (m == null) {
            PackInfo.Program own = Simple.program(x, r.pack.nativeLighting());
            m = new Made(new Program(own.name, r.compiler.compile(r.spec(own.name, x.shadow() ? ProgramSpec.Kind.SHADOW : ProgramSpec.Kind.GBUFFERS, own.sources, g, x.shadow() ? r.screens.shadow.slots(own) : new int[]{Math.max(0, Arrays.binarySearch(attachments, colorBuffer()))})), Geometry.layout()), own);
        }
        synchronized (made) {
            if (closed) {
                m.program.discard();
                throw new IllegalStateException("the pack is closed");
            }
            finished.add(m);
            reads(m);
        }
        return m;
    }

    private static final LandSkins.Names CORNER = new LandSkins.Names("am_FarPlace", "am_FarKind", "am_FarUv", "am_Position", "am_ModelView", "am_Projection", "gl_VertexID");

    /** The program with the pictures of blocks on Antimatter's own land. One that takes its colour another way stays as it is. */
    private static Map<Stage, String> skins(PackInfo.Program p) {
        if (!rip.antimatter.shaders.compat.DistantHorizons.own() || p.sources.containsKey(Stage.GEOMETRY)) return p.sources;
        LandSkins.Both b = LandSkins.lay(p.sources.getOrDefault(Stage.VERTEX, ""), p.sources.getOrDefault(Stage.FRAGMENT, ""), CORNER);
        if (b == null) {
            rip.antimatter.core.Log.info("Distant land: no pictures of blocks, " + p.name + " takes its colour another way");
            return p.sources;
        }
        Map<Stage, String> out = new java.util.EnumMap<>(p.sources);
        out.put(Stage.VERTEX, b.vertex());
        out.put(Stage.FRAGMENT, b.fragment());
        return out;
    }

    /** Where simply coloured things go: the first buffer of the pack's textured program. */
    private int colorBuffer() {
        PackInfo.Program t = r.info.geometry.get("gbuffers_textured");
        if (t == null) t = r.info.geometry.get("gbuffers_terrain");
        return t == null ? attachments[0] : t.drawBuffers == null || t.drawBuffers.length == 0 ? 0 : t.drawBuffers[0];
    }

    // ---- a frame

    Tags tags;
    final Horizon horizon = new Horizon();
    private final Materials materials = new Materials();
    final Kept kept = new Kept();

    /** The game's things of this frame are noted down and written; what is the pack's own comes now. Before the world's pass opens. */
    public static void written() {
        Tags.end();
        try {
            if (Shaders.frame() instanceof Renderer x && !Minecraft.getInstance().gameRenderer.useImprovedTransparency()) Hand.prepare(x);
            else Hand.none();
            if (Shaders.frame() instanceof Renderer x) Casters.prepare(x);
        } catch (Throwable t) {
            Level.failed(t);
        }
    }

    void frame() {
        frames++;
        tags.sync(this);
        Tags.drawn(tags);
        materials.frame(r.commands);
        depth = 0;
        label = "";
        hand = 0;
    }

    /** World programs that read what they draw into get it as it is now. */
    void copies(org.lwjgl.vulkan.VkCommandBuffer c) {
        Targets t = r.targets;
        for (int m = feedback; m != 0; m &= m - 1) {
            int i = Integer.numberOfTrailingZeros(m);
            Image from = t.buffers[i].main();
            if (copies[i] == null) copies[i] = Image.color("copy of colortex" + i, t.buffers[i].format, from.width, from.height, 1, false);
            copies[i].copyFrom(c, from);
        }
        if (feedback != 0) Gpu.barrier(c, Gpu.STAGE_COPY, Gpu.WRITE, Gpu.STAGE_ALL, Gpu.READ | Gpu.WRITE);
    }

    /** Begins the real pass. */
    void begin(boolean first, boolean copy) {
        if (copy) copies(r.commands);
        begin(groups[open], r.targets.depth, first);
    }

    private void begin(Group g, Image depth, boolean first) {
        var c = r.commands;
        Targets t = r.targets;
        int n = g.attachments.length;
        long[] views = new long[n + 1];
        for (int i = 0; i < n; i++) views[i] = t.buffers[g.attachments[i]].main().target;
        views[n] = depth.target;
        float[] clear = new float[n * 4 + 1];
        clear[n * 4] = 1;
        Passes.begin(c, first ? Passes.pass(g.formats, depth.format, 1L << 62) : g.pass, Passes.frame(g.pass, t.width, t.height, views), 0, 0, t.width, t.height, n, first ? clear : null, true);
        Passes.view(c, r.state.stepX, r.state.stepY, t.width, t.height, near, far); // moved by a part of a pixel when the full size is put together from small pictures
    }

    // ---- the land behind the game's own

    /** {@code reads}: it looks at buffers the world is drawn into. */
    record Far(Program program, long pipeline, /** for corners of real chunks */ long real, Group group, boolean reads) {
        boolean pictured() {
            for (Translated.Resource s : program.t.resources) if (s.name().equals(LandSkins.ATLAS)) return true;
            return false;
        }

    }

    private final Far[] fars = new Far[2];

    Far far(boolean blended) {
        return fars[blended ? 1 : 0];
    }

    /** Both programs are there. */
    boolean reaches() {
        return fars[0] != null && fars[1] != null;
    }

    private Far far(Role x) {
        Geometry g = new Geometry(Geometry.Kind.FAR, null, true, r.colour, false, r.info.joined);
        Made m = make(x, g);
        PackInfo.Program its = of(x);
        if (its != null && m.about != its) return null; // the pack's own does not compile, and ours would end in the fog of the near land
        Group to = groups[group(x)];
        int n = to.attachments.length;
        List<Integer> blend = new ArrayList<>(Collections.nCopies(n, x == Role.FAR_BLENDED ? blend(BlendFunction.TRANSLUCENT) : -1));
        boolean reads = false;
        for (Translated.Resource s : m.program.t.resources) {
            int b = s.type() == Translated.Type.SAMPLER ? ShaderPack.bufferIndex(s.name()) : -1;
            for (int a : attachments) reads |= a == b;
        }
        long[] lines = new long[2];
        for (int k = 0; k < 2; k++) {
            lines[k] = m.program.pipeline(new Program.State(to.pass, k == 0 ? g.vertices() : g.real(), VK12.VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST, true, 3 | VK12.VK_COMPARE_OP_LESS_OR_EQUAL << 2, 0, 0, blend,
                    mask(m, to.attachments, blend, 15), Float.isNaN(m.about.alphaTest) ? -1 : m.about.alphaTest, false, false));
        }
        return new Far(m.program, lines[0], lines[1], to, reads);
    }

    void begin(Far f, Image depth) {
        begin(f.group, depth, false);
    }

    // ---- which program draws what

    /** What is being drawn: the world, or the first person hand in its two halves. */
    static final int HAND_SOLID = 1, HAND_BLENDED = 2;
    /**
     * In {@link #hand}'s place while the light draws casters into the shadow map (ShadowMap): all of them, only entities,
     * only block entities, only entities into a map without colours.
     */
    static final int LIGHT = 3, LIGHT_THINGS = 4, LIGHT_BLOCKS = 5, LIGHT_DEPTH = 6;
    int hand;
    private int depth;
    private String label = "";

    /** The game names what it draws; only the outermost name is of interest. */
    void group(Supplier<String> label) {
        if (depth++ == 0) this.label = label.get();
    }

    void groupEnd() {
        if (--depth == 0) label = "";
    }

    private record Asked(VulkanRenderPipeline pipeline, int kind, int hand) {
    }

    PackPass.Choice choose(VulkanRenderPipeline p) {
        int mark = Tagging.drawing;
        drawTag = mark >> 2;
        Asked k = new Asked(p, mark & 3, hand);
        PackPass.Choice c = choices.get(k);
        if (c == null) {
            long t0 = System.nanoTime();
            choices.put(k, c = decide(p, mark & 3));
            if (c.program != null) Kinds.used(((PipelineName) (Object) p).antimatterShaders$name(), mark & 3, hand);
            if (frames > 100 && System.nanoTime() - t0 > 2_000_000) {
                Log.info("Made while playing, " + (System.nanoTime() - t0) / 1_000_000 + " ms: " + (c.program == null ? "nothing" : c.program.name) + " for " + ((PipelineName) (Object) p).antimatterShaders$name());
            }
        }
        return c;
    }

    /** Which role draws a pipeline of the game, or null: nothing is drawn. */
    private Role role(RenderPipeline p, int kind, int hand) {
        String shader = p.getShaders().get(ShaderType.VERTEX).getPath(), at = p.getLocation().getPath();
        if (hand >= LIGHT) {
            // things of flesh and wood cast; not what glows, floats as text, is a line or lies on the ground
            boolean thing = shader.equals("core/entity") && !at.contains("eyes") && !at.contains("energy_swirl") && !at.contains("emissive") || shader.equals("core/item") || shader.equals("core/block");
            PackInfo.Shadow s = r.info.shadow;
            if (!thing || hand != LIGHT && hand == LIGHT_BLOCKS != (kind == Tags.BLOCK)) return null;
            return kind == Tags.BLOCK ? Casters.blocks(s) ? Role.SHADOW_BLOCK : null : s.entities || s.player ? Role.SHADOW_ENTITIES : null;
        }
        boolean blended = blended(p);
        return switch (shader) {
            case "core/terrain" -> at.contains("translucent") ? Role.LAND_TRANSLUCENT : at.contains("cutout") ? Role.LAND_CUTOUT : Role.LAND_SOLID;
            case "core/entity" -> at.contains("eyes") ? Role.EYES : thing(kind, hand, blended);
            case "core/item", "core/block" -> thing(kind, hand, blended);
            case "core/text" -> hand != 0 ? thing(kind, hand, true) : kind == Tags.BLOCK ? Role.BLOCK_TRANSLUCENT : Role.TEXT;
            case "core/particle" -> at.contains("weather") ? Role.WEATHER : blended ? Role.PARTICLES_TRANSLUCENT : Role.PARTICLES;
            case "core/clouds" -> Role.CLOUDS;
            case "core/rendertype_lines" -> Role.LINES;
            case "core/rendertype_beacon_beam" -> Role.BEACON;
            case "core/rendertype_lightning" -> Role.LIGHTNING;
            case "core/rendertype_crumbling" -> Role.DAMAGED;
            // the pack's shadows take the place of the round ones
            case "core/rendertype_entity_shadow" -> r.info.shadow.on ? null : Role.ENTITY_SHADOW;
            case "core/rendertype_leash", "core/debug_point" -> Role.BASIC;
            case "core/rendertype_end_portal" -> Role.BLOCK;
            case "core/glint" -> Role.GLINT;
            case "core/world_border" -> Role.BORDER;
            case "core/sky", "core/stars" -> Role.SKY;
            case "core/position_color" -> at.endsWith("sunrise_sunset") ? Role.SKY : Role.BASIC;
            case "core/position_tex", "core/position_tex_color" -> at.endsWith("celestial") || at.endsWith("end_sky") ? Role.SKY_TEXTURED : Role.BORDER;
            default -> null; // the sky's occluder: packs draw their own horizon
        };
    }

    /** Entities, block entities, items and moving blocks: by what they are, not by what they are made of. */
    private static Role thing(int kind, int hand, boolean blended) {
        if (hand != 0) return hand == HAND_BLENDED ? Role.HAND_WATER : Role.HAND;
        return switch (kind) {
            case Tags.BLOCK -> blended ? Role.BLOCK_TRANSLUCENT : Role.BLOCK;
            case Tags.GLOWING -> Role.ENTITIES_GLOWING;
            default -> blended ? Role.ENTITIES_TRANSLUCENT : Role.ENTITIES;
        };
    }

    private static boolean blended(RenderPipeline p) {
        return !p.getColorTargetStates().isEmpty() && p.getColorTargetStates().getFirst() != null && p.getColorTargetStates().getFirst().blendFunction().isPresent();
    }

    private Geometry geometry(RenderPipeline p, Role x) {
        if (x.land()) return new Geometry(Geometry.Kind.LAND, p.getVertexFormatBindings().size() > 1 ? null : p.getVertexFormatBinding(0), true, r.colour);
        if (x == Role.CLOUDS) return new Geometry(Geometry.Kind.CLOUDS, null, true, r.colour);
        VertexFormat f = p.getVertexFormatBindings().isEmpty() ? null : p.getVertexFormatBinding(0);
        if (f == null) return null;
        return x == Role.LINES ? new Geometry(Geometry.Kind.LINES, f, false, r.colour) : new Geometry(Geometry.Kind.FORMAT, f, p.getPrimitiveTopology() == PrimitiveTopology.QUADS, r.colour, x.shadow());
    }

    private static boolean glint(RenderPipeline p) {
        return p.getShaderDefines().flags().contains("GLINT");
    }

    private PackPass.Choice decide(VulkanRenderPipeline compiled, int kind) {
        PackPass.Choice c = new PackPass.Choice();
        String name = ((PipelineName) (Object) compiled).antimatterShaders$name();
        RenderPipeline p = name == null ? null : NAMES.get(name);
        Role x = p == null ? null : role(p, kind, hand);
        Geometry g = x == null ? null : geometry(p, x);
        if (p != null && x == null && hand == 0 && !p.getShaders().get(ShaderType.VERTEX).getNamespace().equals("minecraft") && p.getColorTargetStates().size() < 2) {
            c.skip = c.guest = true;
            Log.info("A mod draws into the world with a shader of its own: " + name);
            return c;
        }
        if (g == null || x == Role.CLOUDS && !clouds()) {
            if (p == null) Log.warn("Unknown pipeline " + name);
            c.skip = true;
            return c;
        }
        fill(c, compiled, p, x, g);
        if (hand >= LIGHT) return c;
        String at = p.getLocation().getPath();
        if (at.endsWith("sky_disc")) {
            c.horizon = true;
            Made m = make(x, g);
            c.triangles = m.program.pipeline(triangles(state(m, p, g, x, hand)));
        }
        if (at.endsWith("stars")) c.stage = 6;
        if (at.endsWith("sunrise_sunset")) c.stage = 2;
        if (at.endsWith("end_sky")) c.stage = 3;
        if (p.getShaders().get(ShaderType.VERTEX).getPath().equals("core/rendertype_end_portal")) {
            c.flags |= 4;
            for (var u : compiled.uniforms()) if (u.name().equals("Sampler1")) c.albedo = compiled.uniforms().indexOf(u); // the stars, not the sky behind them
        }
        if (glint(p) && c.glint >= 0) {
            // The game adds the enchanted shine in the same draw. Packs have a program for it that comes after, over the very same vertices.
            c.flags |= 2; // the draw's texture matrix is the shine's
            PackPass.Choice s = new PackPass.Choice();
            fill(s, compiled, p, Role.GLINT, g);
            s.albedo = s.glint;
            if (p.getShaderDefines().flags().contains("GLINT_SPECIAL")) s.flags |= 1; // its own coordinates
            // into a buffer the thing itself leaves alone: nothing solid that comes later would cover it there
            s.waits = hand == 0 && (s.group != c.group || (s.program.t.written & ~c.program.t.written) != 0);
            c.then = s;
        }
        return c;
    }

    private static final Pattern VERSION = Pattern.compile("^\\s*#\\s*version\\s+(\\d+)\\s*(\\w*)", Pattern.MULTILINE);

    /**
     * Whether the game's clouds are in the picture. This game keeps no corners of them, and Iris makes some up only for programs in OpenGL's
     * compatibility profile: a pack without a program for clouds, or with one in the core profile (vaPosition), has none, and its sky is made for that.
     */
    private boolean clouds() {
        PackInfo.Program p = r.info.geometry.get(Role.CLOUDS.program);
        String text = p == null ? null : p.sources.get(Stage.VERTEX);
        if (text == null) return false;
        Matcher m = VERSION.matcher(text);
        return !m.find() || (m.group(2).isEmpty() ? Integer.parseInt(m.group(1)) < 150 : !m.group(2).equals("core"));
    }

    private void fill(PackPass.Choice c, VulkanRenderPipeline compiled, RenderPipeline p, Role x, Geometry g) {
        Made m = make(x, g);
        c.program = m.program;
        c.group = x.shadow() ? -1 : group(x);
        c.geometry = g;
        c.corners = x.land() || m.program.t.needed.contains("am_MidTex") || m.program.t.needed.contains("am_Tangent");
        c.stage = hand == HAND_SOLID ? 16 : hand == HAND_BLENDED ? 23 : x.stage;
        for (var u : compiled.uniforms()) {
            switch (u.name()) {
                case "DynamicTransforms", "ChunkSection" -> c.transforms = compiled.uniforms().indexOf(u);
                case "Sampler0" -> c.albedo = compiled.uniforms().indexOf(u);
                case "Sampler2" -> c.light = compiled.uniforms().indexOf(u);
                case "TerrainVertexBuffer", "CloudFaces" -> c.texels = compiled.uniforms().indexOf(u);
                case "CloudInfo" -> c.clouds = compiled.uniforms().indexOf(u);
                case "GlintSampler" -> c.glint = compiled.uniforms().indexOf(u);
                default -> {
                }
            }
        }
        if (p.getShaderDefines().flags().contains("NO_OVERLAY")) c.flags |= 8; // whatever the vertices say, the game shows no hurt colour here
        if (p.getShaderDefines().flags().contains("IS_GRAYSCALE")) c.flags |= 16;
        Program.State s = state(m, p, g, x, hand);
        c.pipeline = m.program.pipeline(s);
        if (hand != 0 || x.shadow()) return;
        c.free = (s.depth() & Program.FREE) != 0;
        // what covers the sky wherever it is drawn: nothing of the sky shines through or stays in a buffer it leaves alone
        c.covers = (s.depth() & 3) == 3 ? solid(s) : 0;
        c.colours = 0;
        for (int i = 0; i < groups[c.group].attachments.length; i++) if ((s.mask() >> i * 4 & 15) != 0) c.colours |= 1L << groups[c.group].attachments[i];
        c.sky = waits(c);
        Program.State[] two = twice(m, x, s);
        if (two != null) {
            c.depth = c.with(m.program.pipeline(two[0]));
            c.shade = c.with(m.program.pipeline(two[1]));
        }
    }

    /** Solid land is drawn twice where that is possible: where it lies, and then what is seen of it. Null: once. */
    private Program.State[] twice(Made m, Role x, Program.State s) {
        if (x != Role.LAND_SOLID && x != Role.LAND_CUTOUT || groups.length != 1 || r.distance != null || (s.depth() & 3) != 3 || !m.program.bare()) return null;
        // The alpha test stays: the grass on the side of a block lies in the plane of the earth below it, so its empty texels are as deep as that and would cover it.
        return new Program.State[]{with(s, s.depth() | Program.BARE, 0, s.alpha()), with(s, 1 | VK12.VK_COMPARE_OP_EQUAL << 2, s.mask(), s.alpha())};
    }

    /** Buffers this kind of drawing replaces completely, by their number. */
    private long solid(Program.State s) {
        long l = 0;
        int[] a = groups[open(s)].attachments;
        for (int i = 0; i < a.length; i++) if ((s.mask() >> i * 4 & 15) == 15 && s.blend().get(i) == -1) l |= 1L << a[i];
        return l;
    }

    private int open(Program.State s) {
        for (int i = 0; i < groups.length; i++) if (groups[i].pass == s.pass()) return i;
        return 0;
    }

    /** The sky may wait until everything solid is there: its programs only colour pixels and do not look at what is drawn before. */
    private boolean waits(PackPass.Choice c) {
        if (!c.free || r.distance != null || groups.length != 1) return false;
        for (Translated.Resource x : c.program.t.resources) {
            if (x.type() == Translated.Type.STORAGE || x.type() == Translated.Type.IMAGE) return false;
            if (x.type() == Translated.Type.SAMPLER && (x.name().startsWith("depthtex") || x.name().equals("gdepthtex"))) return false;
        }
        return true;
    }

    /** The alpha a texel needs to be drawn when neither the pack nor the game's pipeline says it. */
    private static float alpha(Role x) {
        return switch (x) {
            case EYES, ENTITY_SHADOW, BEACON, SKY_TEXTURED -> 0.0001f;
            case GLINT, DAMAGED, PARTICLES, PARTICLES_TRANSLUCENT, WEATHER, CLOUDS, TEXT, ENTITIES, ENTITIES_TRANSLUCENT, ENTITIES_GLOWING, BLOCK, BLOCK_TRANSLUCENT, HAND, HAND_WATER -> 0.1f;
            default -> -1;
        };
    }

    private static Program.State with(Program.State s, int depth, long mask, float alpha) {
        return new Program.State(s.pass(), s.vertices(), s.topology(), s.cull(), depth, s.bias(), s.slope(), s.blend(), mask, alpha, s.lines(), s.clamp());
    }

    private static Program.State triangles(Program.State s) {
        return new Program.State(s.pass(), s.vertices(), VK12.VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST, s.cull(), s.depth(), s.bias(), s.slope(), s.blend(), s.mask(), s.alpha(), s.lines(), s.clamp());
    }

    private Program.State state(Made m, RenderPipeline p, Geometry g, Role x, int hand) {
        if (x.shadow()) {
            String cut = p.getShaderDefines().values().get("ALPHA_CUTOUT");
            return r.screens.shadow.state(m.program, m.about, g, VulkanConst.toVk(p.getPrimitiveTopology()), cut != null ? Float.parseFloat(cut) : 0.1f, hand == LIGHT_DEPTH);
        }
        ColorTargetState color = p.getColorTargetStates().isEmpty() ? null : p.getColorTargetStates().getFirst();
        Group group = groups[group(x)];
        int[] attachments = group.attachments;
        boolean shine = x == Role.GLINT;
        int n = attachments.length, base = shine ? blend(BlendFunction.GLINT) : color != null && color.blendFunction().isPresent() ? blend(color.blendFunction().get()) : -1;
        List<Integer> blend = new ArrayList<>(Collections.nCopies(n, base));
        long mask = mask(m, attachments, blend, color == null ? 15 : VulkanConst.toVk(color));
        DepthStencilState d = p.getDepthStencilState();
        boolean write = d != null && d.writeDepth() && !shine;
        if (d != null && (x == Role.WEATHER && r.info.rainDepth || x == Role.BEACON && r.info.beaconDepth)) write = true;
        String cut = p.getShaderDefines().values().get("ALPHA_CUTOUT");
        // water: packs write next to nothing into its fourth channel, and the game's own 0.1 would leave it out
        float alpha = !Float.isNaN(m.about.alphaTest) ? m.about.alphaTest : x == Role.LAND_TRANSLUCENT ? 0.0001f : cut != null && !shine ? Float.parseFloat(cut) : alpha(x);
        int free = Gpu.depthBounds && !write && (x == Role.SKY || x == Role.SKY_TEXTURED) ? Program.FREE : 0;
        return new Program.State(group.pass, g.vertices(), VulkanConst.toVk(p.getPrimitiveTopology()), p.isCull(), free | (d == null ? 0 : 1 | (write ? 2 : 0) | (shine ? VK12.VK_COMPARE_OP_EQUAL : compare(d.depthTest())) << 2),
                d == null ? 0 : -d.depthBiasConstant(), d == null ? 0 : -d.depthBiasScaleFactor(), blend, mask, alpha, p.getPolygonMode() == PolygonMode.WIREFRAME, false);
    }

    /** What a program writes, four bits a buffer; the pack's own rules for blending go into {@code blend}. */
    private long mask(Made m, int[] attachments, List<Integer> blend, long color) {
        long mask = 0;
        for (int i = 0; i < attachments.length; i++) {
            if (m.about.blend != null) {
                PackInfo.Blend b = m.about.blend.getOrDefault(attachments[i], m.about.blend.get(-1));
                if (b != null) blend.set(i, b.off() ? -1 : blend(b));
            }
            Format.F f = r.targets.buffers[attachments[i]].format;
            if (f.integer() || !blendable(f.vk())) blend.set(i, -1); // OpenGL quietly does not blend these
            if ((m.program.t.written & 1 << i) != 0) mask |= color << i * 4;
        }
        return mask;
    }

    private static final Map<Integer, Boolean> BLENDS = new ConcurrentHashMap<>();

    private static boolean blendable(int format) {
        return BLENDS.computeIfAbsent(format, f -> Gpu.supports(f, VK12.VK_FORMAT_FEATURE_COLOR_ATTACHMENT_BLEND_BIT));
    }

    /** Everything {@link #decide} would have to make for this kind of drawing. Any thread; trouble is told when it is really drawn. */
    private void ready(Kinds.Kind k) {
        if (closed || stopping) return;
        RenderPipeline p = NAMES.get(k.pipeline());
        if (p == null || k.kind() == Tags.GLOWING && !tags.glowing || k.hand() >= LIGHT && !r.info.shadow.on || k.hand() == LIGHT_DEPTH && !r.info.shadow.depthRead[1]) return;
        try {
            Role x = role(p, k.kind(), k.hand());
            Geometry g = x == null ? null : geometry(p, x);
            if (g == null) return;
            Made m = make(x, g);
            Program.State s = state(m, p, g, x, k.hand());
            m.program.pipeline(s);
            Program.State[] two = k.hand() == 0 ? twice(m, x, s) : null;
            if (two != null) for (Program.State t : two) m.program.pipeline(t);
            if (p.getLocation().getPath().endsWith("sky_disc")) m.program.pipeline(triangles(s));
            if (k.hand() < LIGHT && glint(p)) {
                Made shine = make(Role.GLINT, g);
                shine.program.pipeline(state(shine, p, g, Role.GLINT, k.hand()));
            }
        } catch (RuntimeException e) {
            if (!closed && !stopping) Log.warn("Making " + k + " ready: " + e);
        }
    }

    /**
     * Every other pipeline the game has for the world, made ready in the background while the first frames are drawn, so
     * that nothing has to be made when a kind of thing is seen for the first time.
     */
    private void warm() {
        List<Kinds.Kind> rest = new ArrayList<>();
        // entities, block entities, glowing, solid hand, blended hand, in the light: things and block entities
        int[][] turns = {{Tags.ENTITY, 0}, {Tags.BLOCK, 0}, {Tags.GLOWING, 0}, {Tags.ENTITY, HAND_SOLID}, {Tags.ENTITY, HAND_BLENDED}, {Tags.ENTITY, LIGHT}, {Tags.BLOCK, LIGHT}, {Tags.ENTITY, LIGHT_DEPTH}};
        for (int[] turn : turns) for (String name : NAMES.keySet()) {
            if (turn[1] == LIGHT_DEPTH && !r.info.shadow.depthRead[1]) continue;
            if (name.contains("oit_") || name.contains("gui") || name.contains("terrain")) continue;
            Kinds.Kind k = new Kinds.Kind(name, turn[0], turn[1]);
            if (!Kinds.known(k)) rest.add(k);
        }
        int threads = Math.clamp(Runtime.getRuntime().availableProcessors() / 3, 2, 4);
        ExecutorService pool = Executors.newFixedThreadPool(threads, x -> {
            Thread t = new Thread(x, "Antimatter Shaders warm up");
            t.setDaemon(true);
            t.setPriority(Thread.MIN_PRIORITY);
            return t;
        });
        long t0 = System.nanoTime(), before = Program.made;
        AtomicInteger left = new AtomicInteger(rest.size());
        for (Kinds.Kind k : rest) pool.execute(() -> {
            ready(k);
            if (left.decrementAndGet() != 0 || closed || stopping) return;
            Log.info(String.format(java.util.Locale.ROOT, "%d more kinds of drawing made ready in the background in %d ms, %d pipelines new", rest.size(), (System.nanoTime() - t0) / 1_000_000, Program.made - before));
            r.uniforms.keep();
            Program.save();
            if (r.compiler instanceof VulkanCompiler v) v.tidy();
        });
        pool.shutdown();
        warming = pool;
        WARMING.add(this);
    }

    /** Waits for the background threads, or ends them. */
    void warmed(rip.antimatter.shaders.render.Ahead a) throws InterruptedException {
        ExecutorService pool = warming;
        a.by((java.util.concurrent.ThreadPoolExecutor) pool);
        while (!pool.awaitTermination(1, TimeUnit.SECONDS)) if (stopping) a.stop();
        a.check();
    }

    private volatile boolean closed;
    /** This pack's own: the next one is made, and warms up, while this one still draws. */
    private volatile ExecutorService warming;
    private static final Set<World> WARMING = ConcurrentHashMap.newKeySet();
    private static volatile boolean stopping;

    /** Waits until the background threads have let go of what they were making: programs and the graphics card itself may go away afterwards. */
    private void rest() {
        ExecutorService pool = warming;
        if (pool == null) return;
        try {
            pool.awaitTermination(20, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        warming = null;
        WARMING.remove(this);
    }

    /** The game gives the graphics card back (mixin/vk/DeviceCloseMixin). */
    public static void stop() {
        stopping = true;
        for (World w : WARMING) w.rest();
        Kinds.save();
    }

    private int frames;

    /** The game compares with far at 0, packs with far at 1. */
    private static int compare(CompareOp op) {
        return switch (op) {
            case GREATER_THAN_OR_EQUAL -> VK12.VK_COMPARE_OP_LESS_OR_EQUAL;
            case GREATER_THAN -> VK12.VK_COMPARE_OP_LESS;
            case LESS_THAN -> VK12.VK_COMPARE_OP_GREATER;
            case LESS_THAN_OR_EQUAL -> VK12.VK_COMPARE_OP_GREATER_OR_EQUAL;
            default -> VulkanConst.toVk(op);
        };
    }

    private static int blend(BlendFunction f) {
        return VulkanConst.toVk(f.color().sourceFactor()) | VulkanConst.toVk(f.color().destFactor()) << 5 | VulkanConst.toVk(f.alpha().sourceFactor()) << 10 | VulkanConst.toVk(f.alpha().destFactor()) << 15
                | VulkanConst.toVk(f.color().op()) << 20 | VulkanConst.toVk(f.alpha().op()) << 23;
    }

    static int blend(PackInfo.Blend b) {
        return factor(b.src()) | factor(b.dst()) << 5 | factor(b.srcAlpha()) << 10 | factor(b.dstAlpha()) << 15;
    }

    /** OpenGL's number of a blend factor as Vulkan's. */
    private static int factor(int gl) {
        return switch (gl) {
            case 0 -> 0;
            case 0x0300 -> 2;
            case 0x0301 -> 3;
            case 0x0302 -> 6;
            case 0x0303 -> 7;
            case 0x0304 -> 8;
            case 0x0305 -> 9;
            case 0x0306 -> 4;
            case 0x0307 -> 5;
            case 0x0308 -> 14;
            default -> 1;
        };
    }

    /** The normal and specular maps that go with a texture. */
    long normals(VulkanGpuTextureView albedo) {
        return materials.normal(albedo, r.screens.flat);
    }

    /** For a texture that is none of the game's: no maps. */
    long normals(long albedo) {
        return r.screens.flat.view;
    }

    long specular(long albedo) {
        return r.screens.black.view;
    }

    /** A font texture with one channel, as a pack reads it. */
    long grey(VulkanGpuTextureView albedo) {
        return materials.grey(albedo);
    }

    boolean atlas(VulkanGpuTextureView albedo) {
        return materials.atlas(albedo);
    }

    long specular(VulkanGpuTextureView albedo) {
        return materials.specular(albedo, r.screens.black);
    }

    void changed() {
        choices.clear();
        for (int i = 0; i < 16; i++) {
            if (copies[i] != null) copies[i].close();
            copies[i] = null;
        }
    }

    void close() {
        closed = true;
        rest();
        Kinds.save();
        Tags.gone(tags);
        changed();
        synchronized (made) {
            for (Made m : finished) m.program.close();
            finished.clear();
            made.clear();
        }
        if (tags != null) tags.close();
        horizon.close();
        materials.close();
        kept.close();
        Hand.close();
        Casters.close();
        if (states != null) states.close();
    }
}
