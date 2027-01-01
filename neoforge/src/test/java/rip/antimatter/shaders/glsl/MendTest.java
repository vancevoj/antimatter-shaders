package rip.antimatter.shaders.glsl;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MendTest {
    @Test
    void functionsNobodyCallsGo() {
        String text = """
                #version 430 core
                #define am_X helper(1)
                struct Light { vec3 at; float far; };
                uniform float a, b;
                layout(std430, binding = 0) buffer Lights { uint n; uint[] data; } lights;
                float used(float x) { return x * a; }
                float broken(float x) {
                    return x * nowhere;
                }
                float alsoBroken() { return broken(b) + used(b); }
                int helper(int i) { return i; }
                float used(vec2 x);
                float used(vec2 x) { return deeper(x.x); }
                float deeper(float x) { if (x > 0) { return x; } return 0; }
                out vec4 c;
                void main() { c = vec4(used(1)); }
                """;
        String t = Mend.text(text);
        assertFalse(t.contains("nowhere") || t.contains("broken") || t.contains("alsoBroken"), t);
        for (String s : new String[]{"float used(float x)", "float used(vec2 x);", "float deeper(float x)", "int helper", "struct Light", "buffer Lights", "uniform float a, b;", "void main()"}) assertTrue(t.contains(s), s + " in " + t);
        assertEquals(text.lines().count(), t.lines().count()); // messages of the driver name the same lines
    }

    @Test
    void numbersGetTheirF() {
        assertEquals("float x = clamp(i, 0.0f, 1.f) + .5f + 1e-3f + 2.0f + 0x1F + 3u + 1 + v.x;", Mend.text("float x = clamp(i, 0.0, 1.) + .5 + 1e-3 + 2.0f + 0x1F + 3u + 1 + v.x;"));
        String fine = "void main() { int i = 1; }";
        assertSame(fine, Mend.text(fine));
        assertNull(Mend.text(null));
    }
}
