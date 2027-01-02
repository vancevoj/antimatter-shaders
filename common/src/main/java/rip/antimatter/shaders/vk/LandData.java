package rip.antimatter.shaders.vk;

import com.mojang.renderpearl.api.vertex.VertexFormat;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.CardinalLighting;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import org.lwjgl.system.MemoryUtil;

/** The layer and material of the faces being built on this thread. */
public final class LandData {
    /**
     * Written while a pack is chosen; the land is built anew when this turns on. A section that is being built asks once, when it begins ({@link #begin}): the one that
     * began before has nothing of it to its end, and is one of those that are built anew. Only {@link #choose} changes it.
     */
    private static volatile boolean on;
    /** Has been on in this session: until then no block has to look what its section began with. */
    private static volatile boolean used;
    /** NeoForge keeps a colour of its own in every corner (+ 20) and an alpha in every face (+ 4). Its build turns this on. */
    public static final boolean COLOURED = false;
    private static final ThreadLocal<LandData> MINE = ThreadLocal.withInitial(LandData::new);

    /** Upper half of the last number of a corner in the core's joined water faces (modern/WaterSheets): land that outlives the pack must not look like one. */
    private static final int SHEET = 0x5A7E;

    /** By block state number: the layer the pack draws it in ({@link rip.antimatter.shaders.render.Ids#layerMoves}), or null. Changes together with a rebuild of the land. */
    private static volatile byte[] moves;

    /** Between {@link #begin} and {@link #end}, and what holds for this section. */
    private boolean building, with;
    private byte[] map;
    private int state, place;
    private ChunkSectionLayer moved;

    private LandData() {
    }

    public static boolean on() {
        return on;
    }

    public static byte[] moves() {
        return moves;
    }

    /** Render thread; the caller has the land built anew where that is needed, afterwards. The moves come first: whoever sees that it is on sees them too. */
    static void choose(boolean yes, byte[] by) {
        if (yes) {
            used = true;
            moves = by;
            on = true;
        } else {
            on = false;
            moves = by;
        }
    }

    /** A section begins on this thread: from here to its end it carries data or it does not, whatever is switched meanwhile. */
    public static void begin() {
        LandData d = MINE.get();
        d.building = true;
        d.with = on;
        d.map = d.with ? moves : null;
        d.state = d.place = 0;
        d.moved = null;
    }

    /** The section is done. */
    public static void end() {
        LandData d = MINE.get();
        d.building = d.with = false;
        d.map = null;
        d.moved = null;
    }

    /** For the section that is being built on this thread, or null: it carries nothing. What writes faces outside of a section's building goes by the switch itself. */
    public static LandData mine() {
        if (!used) return null;
        LandData d = MINE.get();
        return d.building ? d.with ? d : null : on ? d : null;
    }

    /** The next faces belong to this block, or to the fluid in it. */
    public void block(BlockAndTintGetter level, BlockPos pos, BlockState s, boolean fluid) {
        state = Block.BLOCK_STATE_REGISTRY.getId(s) & 0xFFFFFF | (fluid ? 1 << 24 : 0);
        place = pos.getX() & 15 | (pos.getY() & 15) << 4 | (pos.getZ() & 15) << 8;
        byte[] m = map;
        int id = state & 0xFFFFFF;
        moved = m == null || id >= m.length ? null : switch (m[id]) {
            case 1 -> ChunkSectionLayer.SOLID;
            case 2, 3 -> ChunkSectionLayer.CUTOUT;
            case 4 -> ChunkSectionLayer.TRANSLUCENT;
            default -> null;
        };
    }

    /** The layer the block's faces go to. */
    public ChunkSectionLayer layer(ChunkSectionLayer own) {
        return moved != null ? moved : own;
    }

    /** Whether land with these moves looks right without the pack too: more things blended does, a portal without its transparency does not. */
    static boolean harmless(byte[] m) {
        for (byte b : m) if (b != 0 && b != 4) return false;
        return true;
    }

    /** Low word is the block state and fluid flag, high word its position inside the section. */
    public static long material() {
        if (!used) return 0;
        LandData d = MINE.get();
        if (!d.building || !d.with) return 0;
        return (d.state & 0x1ffffffL) | ((long) d.place << 32) | (1L << 63);
    }
}
