package rip.antimatter.shaders.glsl;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class OlderTest {
    private static final String TEXT = "#version 330 core\nlayout(location = 0) out vec4 color;\nvoid main() { color = vec4(intBitsToFloat(1)); }\n";

    @Test
    void newerCompilersGetTheTextAsItIs() {
        assertEquals(TEXT, Older.fit(TEXT, 330));
        assertSame(TEXT, Older.fit(TEXT, 400));
        assertSame(TEXT, Older.fit(TEXT, 460));
    }

    @Test
    void anOlderOneIsToldWhatIsUsed() {
        String t = Older.fit(TEXT, 150);
        assertTrue(t.startsWith("#version 150 core\n#extension GL_ARB_explicit_attrib_location : enable\n"), t);
        assertTrue(t.contains("#extension GL_ARB_shader_bit_encoding : enable\n"));
        assertFalse(t.contains("image_load_store"), "only what is used");
        assertFalse(t.contains("uniform_location"));
        assertTrue(t.endsWith(TEXT.substring(TEXT.indexOf('\n') + 1)));
        assertEquals(t, Older.fit(t, 150), "once is enough");
    }

    @Test
    void whatThePackAsksForItselfStays() {
        String t = Older.fit("#version 150 core\n#extension GL_ARB_explicit_attrib_location : require\nlayout(location=1) out vec4 c;\n", 150);
        assertEquals(1, t.split("explicit_attrib_location", -1).length - 1);
    }

    /** What the translator writes for such a driver names the extension before the first layout. */
    @Test
    void theTranslatorDoesItToo() throws Exception {
        String t = Older.fit("#version 430 compatibility\nlayout(std430, binding = 2) buffer B { float b[]; };\nuniform writeonly image2D i;\n", 150);
        for (String e : new String[]{"420pack", "storage_buffer_object", "image_load_store"}) assertTrue(t.contains(e), e);
        assertTrue(t.startsWith("#version 150 core\n"));
    }

    /** Mellow on a GeForce 210: OpenGL 3.3 and nothing newer. */
    @Test
    void fmaIsSaidInOtherWords() {
        String s = "#version 330 core\nvoid main() { float z = fma(a[2].w, ndc.z, a[3].w); }\n", t = Older.fit(s, 330);
        assertEquals("#version 330 core\n#extension GL_ARB_gpu_shader5 : enable\n#define fma(a, b, c) ((a) * (b) + (c))\nvoid main() { float z = fma(a[2].w, ndc.z, a[3].w); }\n", t);
        assertEquals(t, Older.fit(t, 330), "once is enough");
        for (String own : new String[]{"float fma(float a, float b, float c) { return a*b+c; }\n", "#define fma(x, y, z) (x*y+z)\n"}) assertFalse(Older.fit("#version 330 core\n" + own + "void main() { float z = fma(1.0, 2.0, 3.0); }\n", 330).contains("(a) * (b)"), own);
    }

    @Test
    void wholeNumbersAmongFractionsBecomeFractions() {
        String head = "#version 330 core\n";
        for (String[] p : new String[][]{{"step(isEyeInWater, 0)", "step(isEyeInWater, 0.0)"}, {"step(0, step(1 , x))", "step(0.0, step(1.0 , x))"}, {"pow(max(0, a), 2)", "pow(max(0, a), 2.0)"}, {"mod(f(1, 2)[3], 4)", "mod(f(1, 2)[3], 4.0)"},
                {"step(-1, x)", "step(-1.0, x)"}, {"step(0.5, x)", "step(0.5, x)"}, {"footstep(1)", "footstep(1)"}, {"smoothstep(0, 1, x)", "smoothstep(0.0, 1.0, x)"}, {"max(0, 1)", "max(0, 1)"}})
            assertEquals(head + p[1], Older.fit(head + p[0], 330), p[0]);
        assertEquals(head + "step(x, 0)", Older.fit(head + "step(x, 0)", 400), "newer compilers know");
    }

    @Test
    void theCasesOfASwitchAreOfItsKind() {
        String head = "#version 330 core\n";
        assertEquals(head + "switch (int(Id)) { case 1: break; }", Older.fit(head + "switch(uint(Id)) { case 1: break; }", 330));
        String fine = head + "switch(uint(Id)) { case 1u: break; }";
        assertEquals(fine, Older.fit(fine, 330));
    }
}
