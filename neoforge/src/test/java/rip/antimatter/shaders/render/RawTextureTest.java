package rip.antimatter.shaders.render;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class RawTextureTest {
    /** The lines of Photon v1.4. */
    @Test
    void linesOfAPack() {
        RawTexture.Spec s = RawTexture.parse("image/atmosphere/scattering.dat TEXTURE_3D RGB16F 32 64 32 RGB HALF_FLOAT");
        assertEquals("3D", s.kind());
        assertEquals(0x806F, s.target());
        assertEquals(0x881B, s.internal());
        assertEquals(0x1907, s.format());
        assertEquals(0x140B, s.type());
        assertEquals(6, s.texel());
        assertEquals(32 * 64 * 32, s.width() * s.height() * s.depth());
        RawTexture.Spec n = RawTexture.parse("image/worley_swirley.dat TEXTURE_3D R8 64 64 64 RED UNSIGNED_BYTE");
        assertEquals(1, RawTexture.alignment(n, 64 * 64 * 64));
        assertThrows(IllegalArgumentException.class, () -> RawTexture.alignment(n, 64 * 64 * 64 - 1));
        assertThrows(IllegalArgumentException.class, () -> RawTexture.parse("a.dat TEXTURE_3D R8 0 64 64 RED UNSIGNED_BYTE"));
        assertThrows(IllegalArgumentException.class, () -> RawTexture.parse("a.dat TEXTURE_3D NOTHING 64 64 64 RED UNSIGNED_BYTE"));
    }

    /** Rows that end on a multiple of four bytes, and files without that. */
    @Test
    void rowsAsTheFileHasThem() {
        RawTexture.Spec s = RawTexture.parse("a.dat TEXTURE_2D RGB8 5 4 RGB UNSIGNED_BYTE");
        assertEquals(1, RawTexture.alignment(s, 60));
        assertEquals(4, RawTexture.alignment(s, 64));
    }

    @Test
    void theSamplersTypeDecides() {
        assertEquals("", RawTexture.kind("sampler2D"));
        assertEquals("", RawTexture.kind("sampler2DShadow"));
        assertEquals("", RawTexture.kind("usampler2D"));
        assertEquals("3D", RawTexture.kind("sampler3D"));
        assertEquals("3D", RawTexture.kind("usampler3D"));
        assertEquals("1D", RawTexture.kind("sampler1D"));
        assertEquals("Rect", RawTexture.kind("sampler2DRect"));
        assertEquals("", RawTexture.kind(null));
    }

    /** Every number of the table is OpenGL's own. */
    @Test
    void theNumbersAreOpenGls() throws Exception {
        java.lang.reflect.Field f = RawTexture.class.getDeclaredField("GL");
        f.setAccessible(true);
        for (var e : ((java.util.Map<?, ?>) f.get(null)).entrySet()) {
            assertEquals(org.lwjgl.opengl.GL46C.class.getField("GL_" + e.getKey()).getInt(null), e.getValue(), (String) e.getKey());
        }
    }
}
