package rip.antimatter.shaders.glsl;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

class ZerosTest {
    private static void is(String want, String text) {
        assertEquals(want, Zeros.text(text, false));
    }

    @Test
    void variablesOfAFunction() {
        is("void main() { float a = float(0), b = 1.0, c = float(0); a += b; }", "void main() { float a, b = 1.0, c; a += b; }");
        is("void main() { if (x) { vec3 s = vec3(0); s += y; } for (int i = int(0); i < 4; i++) { mat3 m = mat3(0); } }",
                "void main() { if (x) { vec3 s; s += y; } for (int i; i < 4; i++) { mat3 m; } }");
        is("void main() { bool b = false; bvec2 c = bvec2(false); highp uint u = uint(0); }", "void main() { bool b; bvec2 c; highp uint u; }");
        is("int f(int k) { switch (k) { case 1: ivec2 v = ivec2(0); return v.x; } return 0; }", "int f(int k) { switch (k) { case 1: ivec2 v; return v.x; } return 0; }");
    }

    @Test
    void tablesAndStructures() {
        is("void main() { float a[3] = float[3](float(0), float(0), float(0)); vec2[2] b = vec2[2](vec2(0), vec2(0)); }", "void main() { float a[3]; vec2[2] b; }");
        String large = "void main() { float a[64]; float b[N]; float c[2][2]; }";
        assertSame(large, Zeros.text(large, false));
        is("struct S { float x, y; vec3 n; bool k; };\nstruct T { S s; int i[2]; };\nvoid main() { T a = T(S(float(0), float(0), vec3(0), false), int[2](int(0), int(0))); }",
                "struct S { float x, y; vec3 n; bool k; };\nstruct T { S s; int i[2]; };\nvoid main() { T a; }");
        String odd = "struct S { sampler2D x; };\nuniform S s;\nvoid main() { }";
        assertSame(odd, Zeros.text(odd, false));
    }

    /** Bliss 3.0.0 has one. The fields got a value of their own, and the program did not compile. */
    @Test
    void aStructureInsideAFunction() {
        is("void main() { if (x) { struct S { vec2 a; float b; } s; S r = S(vec2(0), float(0)); float c = float(0); s.b = c; } }",
                "void main() { if (x) { struct S { vec2 a; float b; } s; S r; float c; s.b = c; } }");
    }

    @Test
    void whatAFunctionHandsBack() {
        is("vec3 f(in vec3 a, out vec3 b, inout vec3 c, out float d) { b = vec3(0); d = float(0); b += a; return c; }",
                "vec3 f(in vec3 a, out vec3 b, inout vec3 c, out float d) { b += a; return c; }");
        String first = "void f(out vec3 b);\nvoid main() { }";
        assertSame(first, Zeros.text(first, false));
    }

    @Test
    void onlyOurOwnAtTheOutermostLevel() {
        is("uniform float u;\nin vec3 p;\nlayout(location = 0) out vec4 o;\nconst float k = 1.0;\nfloat g = float(0);\nvec4 h[2] = vec4[2](vec4(0), vec4(0));\nout Block { vec3 a; } b;\nvoid main() { o = vec4(g); }",
                "uniform float u;\nin vec3 p;\nlayout(location = 0) out vec4 o;\nconst float k = 1.0;\nfloat g;\nvec4 h[2];\nout Block { vec3 a; } b;\nvoid main() { o = vec4(g); }");
        String same = "layout(std140) uniform B { vec4 a; mat4 m; };\n#define X float y;\nvoid main() { a.x; f(a, b); float z = f(1.0, 2.0); }";
        assertSame(same, Zeros.text(same, false));
    }

    @Test
    void whatTheNextStageGets() {
        String text = "flat out vec3 sky, sun;\nlayout(location = 2) out float k[2];\nin vec3 p;\nout Block { vec3 a; } b;\nvoid main() { sky += p; }";
        assertEquals("flat out vec3 sky, sun;\nlayout(location = 2) out float k[2];\nin vec3 p;\nout Block { vec3 a; } b;\n"
                + "void main() { sky = vec3(0); sun = vec3(0); k = float[2](float(0), float(0)); sky += p; }", Zeros.text(text, true));
        assertSame(text, Zeros.text(text, false));
    }
}
