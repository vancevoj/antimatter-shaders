package rip.antimatter.shaders.compat;

import rip.antimatter.shaders.uniform.FrameState;
import rip.antimatter.shaders.vk.Distance;
import rip.antimatter.api.LandBridge;

import java.nio.ByteBuffer;

/**
 * Antimatter's own distant land through shader packs. To a pack with programs for it (dh_terrain, dh_water) it looks as if Distant Horizons
 * were there. For a pack without them the land is simply more land: the pack's own programs for blocks and water draw
 * it into the same depth, and the pack is told that one sees as far as the land goes.
 */
public final class OwnLand implements DistantHorizons.Link, LandBridge.Painter {
    /** The packs' own idea of how far one sees, not to be overdone: their fog and their steps through the air are made for some hundred blocks. */
    private static final int JOINED = 4096;
    /**
     * Where the depth of the far land begins for packs, in blocks. Most packs take dhNearPlane or dhProjectionInverse and are right with any number. Some read
     * the depth as if it were the game's (0.05) and call the result 1/256 of the distance (Sildur's), which is right for 0.05 * 256: with 1 all land seemed
     * thirteen times as far away as it is and lay in full fog.
     */
    private static final float NEAR = 12.8f;

    public OwnLand() {
        LandBridge.painter(this);
    }

    private static final class Mesh implements LandBridge.Mesh {
        final Distance.Mesh mesh = new Distance.Mesh();

        @Override
        public void upload(ByteBuffer corners, int count) {
            mesh.upload(corners, count);
        }

        @Override
        public void close() {
            mesh.close();
        }
    }

    // ---- what the land asks

    @Override
    public boolean meshes() {
        return Distance.current() != null;
    }

    @Override
    public boolean joined() {
        Distance d = Distance.current();
        return d != null && d.joined;
    }

    @Override
    public boolean skyLow() {
        return true;
    }

    @Override
    public boolean pictures() {
        return true;
    }

    @Override
    public boolean real() {
        Distance d = Distance.current();
        return d != null && d.pictured();
    }

    @Override
    public LandBridge.Mesh mesh() {
        return new Mesh();
    }

    // ---- what the add-on asks

    @Override
    public boolean active() {
        return LandBridge.here();
    }

    @Override
    public void packFrame(FrameState s, float partialTick, boolean told, boolean programs) {
        if (!active()) return;
        if (joined()) {
            s.far = Math.max(s.far, Math.min(JOINED, LandBridge.range()));
            return;
        }
        if (!told) return;
        float near = NEAR, far = LandBridge.far();
        s.dhRenderDistance = LandBridge.range();
        s.dhNear = near;
        s.dhFar = far;
        s.dhProjection.m22((far + near) / (near - far)).m32(2 * far * near / (near - far)).invert(s.dhProjectionInv);
    }

    @Override
    public void gameFrame() {
    }

    @Override
    public void draw(boolean blended, float partialTick) {
        Distance d = Distance.now();
        if (d == null || !active()) return;
        boolean[] open = new boolean[1];
        LandBridge.draw(blended, (m, x, y, z, first, count) -> {
            if (!open[0]) {
                d.begin();
                open[0] = d.open();
            }
            if (!open[0]) return;
            d.at(x, y, z);
            d.mesh(((Mesh) m).mesh, first, count);
        });
        if (open[0]) d.done();
    }
}
