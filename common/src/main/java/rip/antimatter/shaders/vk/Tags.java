package rip.antimatter.shaders.vk;

import com.mojang.blaze3d.vertex.VertexConsumer;
import rip.antimatter.shaders.Shaders;
import rip.antimatter.shaders.pack.ShadowPick;
import rip.antimatter.shaders.render.Ids;
import rip.antimatter.modern.Tagging;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.block.MovingBlockRenderState;
import net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.entity.state.ZombieVillagerRenderState;
import net.minecraft.client.renderer.rendertype.PreparedRenderType;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VK12;

import java.util.Arrays;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Who a vertex belongs to. The game puts everything of one material into one draw, so ids cannot be told per draw:
 * every vertex of an entity carries a number in the free bits of its overlay coordinate (4 of 16 bits are used for each
 * half), and a table on the graphics card says which entity, block entity and item that is. Rows stay as long as the pack.
 * Several threads note things down at once, each keeps in mind what it is at.
 */
public final class Tags implements Tagging.Tagger {
    /** Kinds: what never shares a draw because another program draws it. */
    static final int ENTITY = 0, BLOCK = 1, GLOWING = 2;
    private static final int CLEAN = 0x000F000F;

    /** {@code far}: too far away to cast a shadow (entityShadowDistanceMul); {@code who}: 0 or the number of {@link Movers}. */
    private record Row(int entity, int block, int item, int kind, boolean far, int who) {
    }

    /** What a thread notes down right now. */
    private static final class Cur {
        int entity = -1, block = -1, item, kind, bits, who;
        boolean far;
        final int[] before = new int[84];
        int depth, turn;
        /** The row it looked up last. */
        Tags of;
        int lastEntity, lastBlock, lastItem, lastKind, lastBits, lastWho;
        boolean lastFar;
    }

    private static final ThreadLocal<Cur> CUR = ThreadLocal.withInitial(Cur::new);
    /** Counts the times things began to be noted down: what a thread was at before then is over, even if an error kept it from saying so. */
    private static volatile int turn;

    private static Cur cur() {
        Cur c = CUR.get();
        if (c.turn != turn) {
            c.turn = turn;
            c.entity = c.block = -1;
            c.item = c.kind = c.bits = c.depth = c.who = 0;
            c.far = false;
        }
        return c;
    }

    private final Ids ids;
    private final Map<Row, Integer> index = new ConcurrentHashMap<>();
    private volatile Row[] rows = new Row[256];
    private volatile int count;
    /** Ids of entities in a state of their own, -1: the pack has none for it. */
    private final int player, converting;
    /** Entities with an outline are drawn by a program of their own. */
    final boolean glowing;
    /** particles.ordering: -1 all before the deferred passes, 1 all after, 0 solid ones before and blended ones after. */
    private final int particles;
    /** The rows of fire on entities, blob shadows and name tags. */
    final int flameRow, shadowRow, nameRow;
    /** Where everybody was, when the picture is put together over frames; else null. */
    Movers movers;
    private Gpu.Buffer table;
    private int written;

    /** How far entities cast shadows, on the ground. */
    private final double reach;
    /** Native packs: who casts a shadow; else null, and reach says it. */
    ShadowPick<net.minecraft.world.entity.Entity> pick;
    ShadowPick<net.minecraft.world.level.block.entity.BlockEntity> pickBlocks;
    private rip.antimatter.shaders.pack.PackInfo.Shadow about;

    void casters(rip.antimatter.shaders.pack.PackInfo.Shadow s) {
        if (!s.on || s.most <= 0) return;
        about = s;
        pick = s.entityPick();
        pickBlocks = s.blockPick();
    }

    /** Where the eye is while things are noted down. */
    private static volatile double eyeX, eyeZ;

    Tags(Ids ids, boolean glowing, int particles, double reach) {
        this.ids = ids;
        this.reach = reach;
        this.particles = particles;
        this.glowing = glowing;
        row(new Row(-1, -1, 0, ENTITY, false, 0)); // number 0: nobody
        player = ids.special("current_player", -1);
        converting = ids.special("zombie_villager_converting", -1);
        flameRow = row(new Row(ids.special("entity_flame", -1), -1, 0, ENTITY, false, 0));
        shadowRow = row(new Row(ids.special("entity_shadow", -1), -1, 0, ENTITY, false, 0));
        nameRow = row(new Row(ids.special("name_tag", -1), -1, 0, ENTITY, false, 0));
    }

    // ---- when

    /** The pack that drew the last frame, or null. */
    private static Tags last;

    static void drawn(Tags t) {
        last = t;
    }

    static void gone(Tags t) {
        if (last == t) last = null;
        if (Tagging.tagger == t) Tagging.tagger = null;
    }

    /** From here on things for the world are noted down (mixin/vk). */
    public static void begin() {
        turn++;
        var eye = Minecraft.getInstance().gameRenderer.mainCamera().position();
        eyeX = eye.x;
        eyeZ = eye.z;
        Tags t = Shaders.enabled() ? last : null;
        if (t != null && t.pick != null) Casters.choose(t.about, t.pick, t.pickBlocks, eye.x, eye.y, eye.z);
        Tagging.tagger = t;
    }

    public static void end() {
        Tagging.tagger = null;
        Tagging.building = 0;
    }

    static Tags now() {
        return (Tags) Tagging.tagger;
    }

    // ---- rows

    private int row(Row r) {
        Integer i = index.get(r);
        if (i != null) return i;
        synchronized (this) {
            i = index.get(r);
            if (i != null) return i;
            int n = count;
            if (n >= 1 << 24) return 0;
            if (n == rows.length) rows = Arrays.copyOf(rows, n * 2);
            rows[n] = r;
            count = n + 1;
            index.put(r, n);
            return n;
        }
    }

    private Row at(int n) {
        Row[] all = rows;
        return n < count ? all[n] : all[0];
    }

    private static int bits(int row) {
        return (row & 0xFFF) << 4 | (row >> 12 & 0xFFF) << 20;
    }

    private static int number(int overlay) {
        return overlay >> 4 & 0xFFF | (overlay >> 20 & 0xFFF) << 12;
    }

    private void set(Cur c) {
        if (c.of != this || c.lastEntity != c.entity || c.lastBlock != c.block || c.lastItem != c.item || c.lastKind != c.kind || c.lastFar != c.far || c.lastWho != c.who) { // often the same as before
            c.of = this;
            c.lastEntity = c.entity;
            c.lastBlock = c.block;
            c.lastItem = c.item;
            c.lastKind = c.kind;
            c.lastFar = c.far;
            c.lastWho = c.who;
            c.lastBits = bits(row(new Row(c.entity, c.block, c.item, c.kind, c.far, c.who)));
        }
        c.bits = c.lastBits;
    }

    private static void push(Cur c) {
        int d = c.depth++ * 7;
        if (d + 7 > c.before.length) return;
        c.before[d] = c.entity;
        c.before[d + 1] = c.block;
        c.before[d + 2] = c.item;
        c.before[d + 3] = c.kind;
        c.before[d + 4] = c.bits;
        c.before[d + 5] = c.far ? 1 : 0;
        c.before[d + 6] = c.who;
    }

    /** Back to what the thread was at before. */
    public static void leave() {
        Cur c = cur();
        if (c.depth == 0) return;
        int d = --c.depth * 7;
        if (d + 7 > c.before.length) return;
        c.entity = c.before[d];
        c.block = c.before[d + 1];
        c.item = c.before[d + 2];
        c.kind = c.before[d + 3];
        c.bits = c.before[d + 4];
        c.far = c.before[d + 5] != 0;
        c.who = c.before[d + 6];
    }

    @Override
    public void enter(EntityRenderState s) {
        entity(s);
    }

    @Override
    public void enter(BlockEntityRenderState s) {
        block(s);
    }

    @Override
    public void exit() {
        leave();
    }

    public static void entity(EntityRenderState s) {
        Tags t = now();
        Cur c = cur();
        push(c);
        if (t == null) return;
        c.entity = t.player != -1 && s instanceof AvatarRenderState a && Minecraft.getInstance().player != null && a.id == Minecraft.getInstance().player.getId() ? t.player
                : t.converting != -1 && s instanceof ZombieVillagerRenderState z && z.isConverting ? t.converting : t.ids.entity(s.entityType);
        c.block = -1;
        c.item = 0;
        c.kind = t.glowing && s.appearsGlowing() ? GLOWING : ENTITY;
        double x = s.x - eyeX, z = s.z - eyeZ;
        c.far = t.pick != null ? !t.pick.has(((MoverAccess) s).antimatterShaders$who()) : x * x + z * z > t.reach * t.reach;
        c.who = t.movers == null ? 0 : t.movers.note(s);
        t.set(c);
    }

    public static void block(BlockEntityRenderState e) {
        BlockState s = ((rip.antimatter.shaders.mixin.vk.BlockStateAccess) e).antimatterShaders$state();
        Tags t = now();
        Cur c = cur();
        push(c);
        if (t == null) return;
        c.entity = -1;
        c.block = t.ids.block(s);
        c.item = 0;
        c.kind = BLOCK;
        c.far = t.pickBlocks != null && (e.blockPos == null || !t.pickBlocks.has(e.blockPos.asLong()));
        c.who = 0;
        t.set(c);
    }

    /** {@code id}: as {@link #item(ItemStack)} gave it. */
    public static void item(int id) {
        Tags t = now();
        Cur c = cur();
        push(c);
        if (t == null || c.item == id) return;
        c.item = id;
        t.set(c);
    }

    /** The pack's id of an item that will be drawn; 0 while no pack asks. */
    public static int item(ItemStack stack) {
        Tags t = now();
        return t == null ? 0 : t.ids.renderedItem(stack);
    }

    // ---- what gets the number

    @Override
    public int overlay(int overlay) {
        return (overlay & ~CLEAN) != 0 ? overlay : overlay | cur().bits;
    }

    @Override
    public int kind(int overlay) {
        return at(number(overlay)).kind;
    }

    /** For {@link Tagging#building}: the kind, and for vertices without an overlay coordinate whose they are. */
    static int mark(int overlay, boolean carried) {
        Tags t = now();
        if (t == null || (overlay & ~CLEAN) == 0) return 0;
        int n = number(overlay);
        return t.at(n).kind | (carried ? 0 : n << 2);
    }

    static int mark(int row) {
        return row << 2;
    }

    /** The tag of what this thread is at, as overlay bits. */
    static int here() {
        return now() == null ? 0 : cur().bits;
    }

    /** Geometry whose vertices are written later, by whom it was noted down. */
    static final class Tagged implements SubmitNodeCollector.CustomGeometryRenderer {
        final SubmitNodeCollector.CustomGeometryRenderer geometry;
        final int bits;

        Tagged(SubmitNodeCollector.CustomGeometryRenderer geometry, int bits) {
            this.geometry = geometry;
            this.bits = bits;
        }

        @Override
        public void render(com.mojang.blaze3d.vertex.PoseStack.Pose pose, VertexConsumer buffer) {
            geometry.render(pose, new Writer(buffer, bits));
        }
    }

    /** Puts the number into every overlay coordinate that passes. */
    private record Writer(VertexConsumer to, int bits) implements VertexConsumer {
        @Override
        public VertexConsumer addVertex(float x, float y, float z) {
            to.addVertex(x, y, z);
            return this;
        }

        @Override
        public VertexConsumer setColor(int r, int g, int b, int a) {
            to.setColor(r, g, b, a);
            return this;
        }

        @Override
        public VertexConsumer setColor(int color) {
            to.setColor(color);
            return this;
        }

        @Override
        public VertexConsumer setUv(float u, float v) {
            to.setUv(u, v);
            return this;
        }

        @Override
        public VertexConsumer setUv1(int u, int v) {
            to.setUv1(u & 15 | bits & 0xFFFF, v & 15 | bits >>> 16);
            return this;
        }

        @Override
        public VertexConsumer setUv2(int u, int v) {
            to.setUv2(u, v);
            return this;
        }

        @Override
        public VertexConsumer setUv3(float u, float v) {
            to.setUv3(u, v);
            return this;
        }

        @Override
        public VertexConsumer setNormal(float x, float y, float z) {
            to.setNormal(x, y, z);
            return this;
        }

        @Override
        public VertexConsumer setLineWidth(float width) {
            to.setLineWidth(width);
            return this;
        }
    }

    @Override
    public SubmitNodeCollector.CustomGeometryRenderer geometry(SubmitNodeCollector.CustomGeometryRenderer geometry) {
        int bits = cur().bits;
        return bits == 0 || geometry instanceof Tagged ? geometry : new Tagged(geometry, bits);
    }

    @Override
    public void moving(MovingBlockRenderState block) {
        ((Noted) block).antimatterShaders$tag(cur().bits);
    }

    /** Things that keep the number of who noted them down (mixin/vk). */
    public interface Noted {
        int antimatterShaders$tag();

        void antimatterShaders$tag(int bits);
    }

    // ---- the table

    /** Rows that are not on the graphics card yet go there. Render thread, before draws that use them. */
    void sync(World w) {
        int n = count;
        if (table == null || table.size < n * 16L) {
            if (table != null) table.close();
            table = new Gpu.Buffer(Math.max(1024, n * 2) * 16L, VK12.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT, true, false);
            written = 0;
        }
        Row[] r = rows;
        for (; written < n; written++) {
            long at = table.address + written * 16L;
            MemoryUtil.memPutInt(at, Math.max(0, r[written].entity)); // no id of its own: 0
            MemoryUtil.memPutInt(at + 4, r[written].block);
            MemoryUtil.memPutInt(at + 8, r[written].item);
            MemoryUtil.memPutInt(at + 12, r[written].kind | (r[written].far ? 256 : 0) | r[written].who << 12);
        }
        w.tagsBuffer = table.handle;
        w.tagsOffset = 0;
        w.tagsSize = VK12.VK_WHOLE_SIZE;
    }

    void close() {
        gone(this);
        if (table != null) table.close();
        table = null;
        if (movers != null) movers.close();
        movers = null;
    }

    @Override
    public String toString() {
        return count + " kinds of things";
    }

    // ---- called by the patches of the feature renderers

    /** Vertices of this submit are written now. {@code carried}: they have an overlay coordinate. */
    public static void building(int overlay, boolean carried) {
        Tagging.building = mark(overlay, carried);
    }

    /** A material whose draw must not be shared with others of the same material, and that says why when it is drawn. */
    public PreparedRenderType marked(PreparedRenderType p, int mark) {
        if (mark == 0) return p;
        PreparedRenderType q = new PreparedRenderType(p.name() + " #" + mark, p.pipeline(), p.oitPipelineSet(), p.dynamicTransforms(), p.scissorState(), p.textures());
        ((Noted) (Object) q).antimatterShaders$tag(mark);
        return q;
    }

    public static PreparedRenderType markedNow(PreparedRenderType p) {
        Tags t = now();
        return t == null ? p : t.marked(p, Tagging.building);
    }

    public static void built() {
        Tagging.building = 0;
    }

    public static int particles() {
        Tags t = now();
        return t == null ? 0 : t.particles;
    }

    public static int noted() {
        return here();
    }

    /** A name tag is being noted down. Render thread. */
    public static boolean naming;

    /** Whose a text is that is noted down now: name tags belong to nobody but themselves in packs. */
    public static int textBits() {
        Tags t = now();
        if (t == null) return 0;
        int here = naming ? 0 : here();
        return here != 0 ? here : bits(t.nameRow);
    }

    public static void flames() {
        Tags t = now();
        Tagging.building = t == null ? 0 : mark(t.flameRow);
    }

    public static void shadows() {
        Tags t = now();
        Tagging.building = t == null ? 0 : mark(t.shadowRow);
    }

    public static int overlayNow(int overlay) {
        Tags t = now();
        return t == null ? overlay : t.overlay(overlay);
    }

    public static SubmitNodeCollector.CustomGeometryRenderer geometryNow(SubmitNodeCollector.CustomGeometryRenderer g) {
        Tags t = now();
        return t == null ? g : t.geometry(g);
    }

    public static int bitsOf(SubmitNodeCollector.CustomGeometryRenderer g) {
        return g instanceof Tagged t ? t.bits : 0;
    }
}
