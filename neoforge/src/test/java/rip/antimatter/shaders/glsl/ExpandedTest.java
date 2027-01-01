package rip.antimatter.shaders.glsl;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ExpandedTest {
    private static String of(String src) {
        return Expanded.of(src, Map.of("MC_VERSION", "12101", "MC_GL_ARB_texture_gather", ""));
    }

    @Test
    void conditionsAPackMayWriteAndADriverRefuses() {
        String s = of("#version 130\n#define RENDER_SCALE 0.5\n#if RENDER_SCALE < 1.0\nint a;\n#else\nint b;\n#endif\n#ifdef NOTHING text\nint c;\n#endif text\n");
        assertTrue(s.contains("int a;") && !s.contains("int b;") && !s.contains("int c;") && !s.contains("#if"), s);
        assertTrue(s.startsWith("#version 130\n"), s);
    }

    @Test
    void macrosAreGoneAndLinesStay() {
        String s = of("#version 330 compatibility\n#define F(x) (x * 2.0)\n#define F(x) (x * 3.0)\n\nfloat v = F(1.0);\n");
        assertEquals("float v = (1.0 * 3.0);", s.split("\n")[4]);
        assertTrue(s.startsWith("#version 330 compatibility\n"), s);
    }

    @Test
    void extensionsOfTheContextAreKnownByTheirOwnName() {
        String s = of("#version 150\n#extension GL_ARB_texture_gather : enable\n#ifdef GL_ARB_texture_gather\nint yes;\n#endif\n#ifdef GL_ARB_other\nint no;\n#endif\n");
        assertTrue(s.contains("#extension GL_ARB_texture_gather : enable") && s.contains("int yes;") && !s.contains("int no;"), s);
    }

    @Test
    void addsWellKnownUniformsNobodyDeclared() {
        String s = of("#version 330\nuniform sampler2D colortex0, colortex1;\nvoid main() { vec4 a = texture(colortex5, vec2(viewWidth)) + texture(colortex1, vec2(0)); }\n");
        assertTrue(s.contains("uniform sampler2D colortex5;") && s.contains("uniform float viewWidth;"), s);
        assertFalse(s.contains("uniform sampler2D colortex1;"), s);
        s = of("#version 330\nfloat f(float near) { return near; }\nvoid main() { float x = 1.0, far = 2.0; s.wetness = f(far); }\n");
        assertFalse(s.contains("uniform"), s);
    }

    @Test
    void whatItCannotReadStaysAsItIs() {
        String live = "#version 330\n#error no\nint a;\n";
        assertEquals(live, of(live));
    }
}
