package rip.antimatter.shaders.vk;

import com.mojang.blaze3d.vertex.VertexFormat;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.CardinalLighting;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import org.lwjgl.system.MemoryUtil;

/**
 * What packs want to know about a face of land, written into bytes the game leaves free while a section is built: eight
 * in every face, twelve in every corner of a shared quad. Block ids are not in it, only the block state's number, so
 * choosing another pack builds no land. One per builder thread.
 *
 * <pre>
 * face + 24: int   block state number (24 bits) | 1 &lt;&lt; 24 for a fluid
 * face + 28: int   block's place in the section, x | y &lt;&lt; 4 | z &lt;&lt; 8 | face shade (0 to 255) &lt;&lt; 16
 * corner + 20: byte4 normal     + 24: byte4 tangent with handedness     + 28: short2 middle of the quad's texture * 65536
 * NeoForge has a colour at + 20:   + 24: {@link #both normal and tangent}
 * </pre>
 */
public final class LandData {
    /**
     * Written while a pack is chosen; the land is built anew when this turns on. A section that is being built asks once, when it begins ({@link #begin}): the one that
     * began before has nothing of it to its end, and is one of those that are built anew. Only {@link #choose} changes it.
     */
    private static volatile boolean on;
    /** Has been on in this session: until then no block has to look what its section began with. */
    private static volatile boolean used;
    /** NeoForge keeps a colour of its own in every corner (+ 20) and an alpha in every face (+ 4). Its build turns this on. */
    public static final boolean COLOURED = rip.antimatter.fabric.Meshes.HERE;
    private static final ThreadLocal<LandData> MINE = ThreadLocal.withInitial(LandData::new);

    /** Upper half of the last number of a corner in the core's joined water faces (modern/WaterSheets): land that outlives the pack must not look like one. */
    private static final int SHEET = 0x5A7E;

    /** By block state number: the layer the pack draws it in ({@link rip.antimatter.shaders.render.Ids#layerMoves}), or null. Changes together with a rebuild of the land. */
    private static volatile byte[] moves;

    /** Between {@link #begin} and {@link #end}, and what holds for this section. */
    private boolean building, with;
    private byte[] map;
    private int state, place;
    private CardinalLighting light;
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
        d.light = null;
        d.moved = null;
    }

    /** The section is done. */
    public static void end() {
        LandData d = MINE.get();
        d.building = d.with = false;
        d.map = null;
        d.light = null;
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
        light = level.cardinalLighting();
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

    /** Whatever comes is written down somehow: a face without a material is one of a fluid, also when {@link #block} did not say so (fluids that another mod draws). */
    public void face(long at, BakedQuad quad, int brightness) {
        int shade, state = this.state;
        BakedQuad.MaterialInfo material = quad.materialInfo();
        if (material == null) state |= 1 << 24;
        if ((state & 1 << 24) != 0) {
            shade = brightness & 255; // fluids have no smooth lighting: all of it is the face's shade
        } else {
            Direction d = material.shadeDirectionOverride();
            if (d == null) d = quad.direction();
            shade = light == null || d == null ? 255 : Math.round(light.byFace(d) * 255);
        }
        MemoryUtil.memPutInt(at + 24, state);
        MemoryUtil.memPutInt(at + 28, place | Math.clamp(shade, 1, 255) << 16);
    }

    /** The four corners of a shared quad, 32 bytes each, after the game wrote their places and texture coordinates. */
    public static void quad(long at) {
        float x0 = f(at), y0 = f(at + 4), z0 = f(at + 8), x1 = f(at + 32), y1 = f(at + 36), z1 = f(at + 40);
        float ax = f(at + 64) - x0, ay = f(at + 68) - y0, az = f(at + 72) - z0, bx = f(at + 96) - x1, by = f(at + 100) - y1, bz = f(at + 104) - z1;
        float nx = ay * bz - az * by, ny = az * bx - ax * bz, nz = ax * by - ay * bx, nl = (float) Math.sqrt(nx * nx + ny * ny + nz * nz);
        if (nl != 0) {
            nx /= nl;
            ny /= nl;
            nz /= nl;
        }
        float u0 = f(at + 12), v0 = f(at + 16), u1 = f(at + 44), v1 = f(at + 48), u2 = f(at + 76), v2 = f(at + 80), u3 = f(at + 108), v3 = f(at + 112);
        float e1x = x1 - x0, e1y = y1 - y0, e1z = z1 - z0;
        float du1 = u1 - u0, dv1 = v1 - v0, du2 = u2 - u0, dv2 = v2 - v0, det = du1 * dv2 - du2 * dv1, f = det == 0 ? 1 : 1 / det;
        float tx = f * (dv2 * e1x - dv1 * ax), ty = f * (dv2 * e1y - dv1 * ay), tz = f * (dv2 * e1z - dv1 * az);
        float sx = f * (du1 * ax - du2 * e1x), sy = f * (du1 * ay - du2 * e1y), sz = f * (du1 * az - du2 * e1z);
        float tl = (float) Math.sqrt(tx * tx + ty * ty + tz * tz);
        if (tl != 0) {
            tx /= tl;
            ty /= tl;
            tz /= tl;
        }
        float w = sx * (ty * nz - tz * ny) + sy * (tz * nx - tx * nz) + sz * (tx * ny - ty * nx) < 0 ? -1 : 1;
        int normal = pack(nx, ny, nz, 0), tangent = COLOURED ? both(nx, ny, nz, tx, ty, tz, w) : pack(tx, ty, tz, w);
        int mid = Math.clamp(Math.round((u0 + u1 + u2 + u3) * 16384), 0, 65535) | Math.clamp(Math.round((v0 + v1 + v2 + v3) * 16384), 0, 65535) << 16;
        if (mid >>> 16 == SHEET) mid += 1 << 16;
        for (int i = 0; i < 4; i++, at += 32) {
            if (!COLOURED) MemoryUtil.memPutInt(at + 20, normal);
            MemoryUtil.memPutInt(at + 24, tangent);
            MemoryUtil.memPutInt(at + 28, mid);
        }
    }

    private static float f(long at) {
        return MemoryUtil.memGetFloat(at);
    }

    /**
     * Normal and tangent in four bytes, both folded onto the faces of an octahedron: normal 8 + 8 bits, tangent 8 + 7 bits,
     * handedness 1 bit. Directions along the axes come out exactly. {@link Geometry} unfolds them.
     */
    static int both(float nx, float ny, float nz, float tx, float ty, float tz, float w) {
        long n = fold(nx, ny, nz), t = fold(tx, ty, tz);
        return Math.round(Float.intBitsToFloat((int) n) * 127) & 255 | (Math.round(Float.intBitsToFloat((int) (n >> 32)) * 127) & 255) << 8
                | (Math.round(Float.intBitsToFloat((int) t) * 127) & 255) << 16 | (Math.round(Float.intBitsToFloat((int) (t >> 32)) * 63) & 127) << 24 | (w < 0 ? 1 << 31 : 0);
    }

    /** Two numbers from -1 to 1 for a direction, as the bits of two floats. */
    private static long fold(float x, float y, float z) {
        float sum = Math.abs(x) + Math.abs(y) + Math.abs(z);
        if (sum == 0) return 0;
        float u = x / sum, v = y / sum;
        if (z < 0) {
            float a = (1 - Math.abs(v)) * (u < 0 ? -1 : 1);
            v = (1 - Math.abs(u)) * (v < 0 ? -1 : 1);
            u = a;
        }
        return Float.floatToRawIntBits(u) & 0xFFFFFFFFL | (long) Float.floatToRawIntBits(v) << 32;
    }

    private static int pack(float x, float y, float z, float w) {
        return Math.round(x * 127) & 255 | (Math.round(y * 127) & 255) << 8 | (Math.round(z * 127) & 255) << 16 | (Math.round(w * 127) & 255) << 24;
    }
}
