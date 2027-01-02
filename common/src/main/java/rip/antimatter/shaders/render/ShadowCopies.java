package rip.antimatter.shaders.render;

import org.lwjgl.opengl.GL11C;

/** Two independent pairs of same-sized attachments. The depth and color of a pair can travel together. */
final class ShadowCopies {
    private ShadowCopies() {}

    static int mask(int color, int depth) {
        return (color == 0 ? 0 : GL11C.GL_COLOR_BUFFER_BIT) | (depth == 0 ? 0 : GL11C.GL_DEPTH_BUFFER_BIT);
    }

    /** A bare terrain map already contains the complete result when a player-only shadow has no caster.
     * Preserve the existing postprocessing and mipmap paths, even with nothing to draw.
     */
    static boolean canUseTerrain(boolean hasCaster, boolean post, boolean[] mip) {
        return !hasCaster && !post && !mip[0] && !mip[1] && !mip[2] && !mip[3];
    }
}
