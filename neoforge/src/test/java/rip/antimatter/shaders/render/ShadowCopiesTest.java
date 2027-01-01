package rip.antimatter.shaders.render;

import rip.antimatter.shaders.pack.ShaderPack;
import org.junit.jupiter.api.Test;
import org.lwjgl.opengl.GL11C;
import static org.junit.jupiter.api.Assertions.*;

class ShadowCopiesTest {
    @Test
    void packsWithTheirOwnStorageOrOriginKeepFullCopies() {
        assertTrue(ShadowTiles.compatible(new ShaderPack.Program("shadow", "", "void main(){}", null, "void main(){}")));
        for (String special : new String[]{"layout(origin_upper_left) in vec4 gl_FragCoord;",
                "layout(binding=7) buffer Data { int value; };", "uint amDirty;", "a ## b"}) {
            assertFalse(ShadowTiles.compatible(new ShaderPack.Program("shadow", "", "v", null, special)));
            assertFalse(ShadowTiles.compatible(new ShaderPack.Program("shadow", "", special, null, "f")));
        }
    }

    @Test
    void pairedTransfersPreserveEveryRequestedAttachment() {
        for (int bits = 0; bits < 16; bits++) {
            int attached = 0;
            int blits = 0;
            for (int k = 0; k < 2; k++) {
                int color = bits & (1 << k);
                int depth = bits & (4 << k);
                int mask = ShadowCopies.mask(color, depth);
                assertEquals(color != 0, (mask & GL11C.GL_COLOR_BUFFER_BIT) != 0);
                assertEquals(depth != 0, (mask & GL11C.GL_DEPTH_BUFFER_BIT) != 0);
                attached += Integer.bitCount(mask);
                if (mask != 0) blits++;
            }
            assertEquals(Integer.bitCount(bits), attached);
            assertEquals(Integer.bitCount((bits | (bits >> 2)) & 3), blits);
        }
    }

    @Test
    void noCasterShortcutRequiresACompleteTerrainMap() {
        boolean[] mips = new boolean[4];
        assertTrue(ShadowCopies.canUseTerrain(false, false, mips));
        assertFalse(ShadowCopies.canUseTerrain(true, false, mips));
        assertFalse(ShadowCopies.canUseTerrain(false, true, mips));
        for (int k = 0; k < mips.length; k++) {
            mips[k] = true;
            assertFalse(ShadowCopies.canUseTerrain(false, false, mips));
            mips[k] = false;
        }
    }

    @Test
    void glassLayerGuardDoesNotForceFrequentNonTerrainDraws() {
        assertTrue(Pipeline.guardTerrainTarget(Roles.CUTOUT));
        assertTrue(Pipeline.guardTerrainTarget(Roles.CUTOUT_MIPPED));
        assertTrue(Pipeline.guardTerrainTarget(Roles.TRANSLUCENT));
        assertFalse(Pipeline.guardTerrainTarget(-1));
        assertFalse(Pipeline.guardTerrainTarget(Roles.PARTICLES));
        assertFalse(Pipeline.guardTerrainTarget(Roles.ENTITIES));
        assertFalse(Pipeline.guardTerrainTarget(Roles.BLOCK_TRANSLUCENT));
    }
}
