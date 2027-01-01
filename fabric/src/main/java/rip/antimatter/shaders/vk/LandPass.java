package rip.antimatter.shaders.vk;

import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.SectionBufferBuilder;
import rip.antimatter.shaders.Log;
import rip.antimatter.shaders.mixin.vk.LandCountAccess;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.CardinalLighting;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import org.lwjgl.system.MemoryUtil;

import java.util.Arrays;
import java.util.Map;

/**
 * {@link LandData} for sections that Fabric API's renderer writes: it puts the game's records into the section's buffers,
 * but not through the game's methods. So the faces are counted after every block, and when a layer is finished its records
 * get the block they belong to and its corners their directions. One per builder thread, only while a pack is chosen.
 */
public final class LandPass {
    private static final ThreadLocal<LandPass> MINE = ThreadLocal.withInitial(LandPass::new);
    private static final int LAYERS = ChunkSectionLayer.values().length, FACE = 32, KIND = 128;
    private static volatile boolean said;

    /** Per layer: up to this face, this block (as in the face's two numbers). */
    private final int[][] ends = new int[LAYERS][256], states = new int[LAYERS][256], places = new int[LAYERS][256];
    private final int[] runs = new int[LAYERS];
    private CardinalLighting light;
    private byte[] shades = new byte[64];

    private LandPass() {
    }

    /** What this section began with, see {@link LandData#begin}. */
    private boolean with;

    public static void begin() {
        if (!LandData.COLOURED) return;
        LandPass p = MINE.get();
        p.with = LandData.on();
        if (p.with) Arrays.fill(p.runs, 0);
    }

    /** The section is done: what else this thread builds is no land of a section. */
    public static void end() {
        if (LandData.COLOURED) MINE.get().with = false;
    }

    private static LandPass mine() {
        LandPass p = LandData.COLOURED ? MINE.get() : null;
        return p != null && p.with ? p : null;
    }

    /** What came to the layers since the last call belongs to this block, or to the fluid in it. */
    public static void after(Map<ChunkSectionLayer, SectionBufferBuilder> layers, BlockAndTintGetter level, BlockPos pos, BlockState s, boolean fluid) {
        LandPass p = mine();
        if (p != null) p.count(layers, level, pos, s, fluid);
    }

    private void count(Map<ChunkSectionLayer, SectionBufferBuilder> layers, BlockAndTintGetter level, BlockPos pos, BlockState s, boolean fluid) {
        for (Map.Entry<ChunkSectionLayer, SectionBufferBuilder> e : layers.entrySet()) {
            int l = e.getKey().ordinal(), n = runs[l], faces = ((LandCountAccess) e.getValue()).antimatterShaders$vertices() / 4;
            if (faces == (n == 0 ? 0 : ends[l][n - 1])) continue;
            if (n == ends[l].length) {
                ends[l] = Arrays.copyOf(ends[l], n * 2);
                states[l] = Arrays.copyOf(states[l], n * 2);
                places[l] = Arrays.copyOf(places[l], n * 2);
            }
            light = level.cardinalLighting();
            ends[l][n] = faces;
            states[l][n] = Block.BLOCK_STATE_REGISTRY.getId(s) & 0xFFFFFF | (fluid ? 1 << 24 : 0);
            places[l][n] = pos.getX() & 15 | (pos.getY() & 15) << 4 | (pos.getZ() & 15) << 8;
            runs[l] = n + 1;
        }
    }

    /** A finished layer, its faces in the order in which they were written: records of 32 bytes a face, behind them 128 bytes for every kind of face. */
    public static void fill(ChunkSectionLayer layer, MeshData mesh) {
        LandPass p = mine();
        if (p != null) p.write(layer, mesh);
    }

    private void write(ChunkSectionLayer layer, MeshData mesh) {
        int l = layer.ordinal(), n = runs[l], faces = mesh.drawState().vertexCount() / 4;
        long at = MemoryUtil.memAddress(mesh.vertexBuffer()), corners = at + (long) faces * FACE, rest = mesh.vertexBuffer().remaining() - (long) faces * FACE;
        if (n == 0 || ends[l][n - 1] != faces || layer.vertexBufferFaceSize() != FACE || layer.vertexBufferBakedFaceSize() != KIND || rest <= 0 || rest % KIND != 0) {
            if (!said) Log.warn("A section of land is written in a way that is not known: packs do not see its blocks (" + layer + ", " + faces + " faces, " + (n == 0 ? 0 : ends[l][n - 1]) + " counted)");
            said = true;
            return;
        }
        int kinds = (int) (rest / KIND);
        if (shades.length < kinds) shades = new byte[kinds * 2];
        for (int k = 0; k < kinds; k++) {
            long q = corners + (long) k * KIND;
            LandData.quad(q);
            shades[k] = (byte) Math.clamp(light == null ? 255 : Math.round(light.byFace(side(q)) * 255), 1, 255);
        }
        for (int r = 0, f = 0; r < n; r++) {
            int state = states[l][r], place = places[l][r];
            boolean fluid = (state & 1 << 24) != 0;
            for (int end = ends[l][r]; f < end; f++) {
                long face = at + (long) f * FACE;
                int kind = MemoryUtil.memGetInt(face + 20), shade = fluid || kind < 0 || kind >= kinds ? Math.max(1, MemoryUtil.memGetByte(face + 8) & 255) : shades[kind] & 255;
                MemoryUtil.memPutInt(face + 24, state);
                MemoryUtil.memPutInt(face + 28, place | shade << 16);
            }
        }
    }

    /** The side a kind of face looks to, by two of its edges. */
    private static Direction side(long q) {
        float x0 = MemoryUtil.memGetFloat(q), y0 = MemoryUtil.memGetFloat(q + 4), z0 = MemoryUtil.memGetFloat(q + 8), x1 = MemoryUtil.memGetFloat(q + 32), y1 = MemoryUtil.memGetFloat(q + 36), z1 = MemoryUtil.memGetFloat(q + 40);
        float ax = MemoryUtil.memGetFloat(q + 64) - x0, ay = MemoryUtil.memGetFloat(q + 68) - y0, az = MemoryUtil.memGetFloat(q + 72) - z0, bx = MemoryUtil.memGetFloat(q + 96) - x1, by = MemoryUtil.memGetFloat(q + 100) - y1, bz = MemoryUtil.memGetFloat(q + 104) - z1;
        return Direction.getApproximateNearest(ay * bz - az * by, az * bx - ax * bz, ax * by - ay * bx);
    }
}
