package rip.antimatter.shaders.pack;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

class ExprTest {
    static final class Ctx implements Expr.Ctx {
        final Map<String, float[]> v = new HashMap<>();
        float dt = 0.05f;

        @Override
        public float[] lookup(String name) {
            return v.get(name);
        }

        @Override
        public float frameTime() {
            return dt;
        }
    }

    private static float eval(String s, Ctx c) {
        return Expr.parse(s).eval(c)[0];
    }

    @Test
    void arithmeticAndLogic() {
        Ctx c = new Ctx();
        c.v.put("worldTime", new float[]{6000});
        assertEquals(0.25f, eval("worldTime * 0.001 * 0.04166666666666667", c), 1e-6);
        assertEquals(1f, eval("worldTime >= 0 && worldTime < 12485 || worldTime >= 23515", c));
        assertEquals(0f, eval("!(1 > 0)", c));
        assertEquals(-2f, eval("-(1 + 1)", c));
        assertEquals(2f, eval("fmod(-1, 3)", c));
        assertEquals(1f, eval("in(2, 1, 2, 3)", c));
        assertEquals(5f, eval("if(0, 1, 0, 2, 5)", c));
        assertEquals(1f, eval("between(0.5, 0, 1)", c));
        assertEquals(2f, eval("clamp(7, 0, 2)", c));
        assertEquals(0.5f, eval("lerp(0.5, 0, 1)", c));
        assertEquals((float) Math.PI, eval("pi", c), 1e-6);
    }

    @Test
    void functionsOfTheDocumentation() {
        Ctx c = new Ctx();
        assertEquals(2.5f, eval("mix(2, 4, 0.25)", c));
        assertEquals(2.5f, eval("lerp(0.25, 2, 4)", c));
        assertEquals(8f, eval("exp2(3)", c));
        assertEquals(100f, eval("exp10(2)", c), 1e-4);
        assertEquals(5f, eval("log2(32)", c), 1e-6);
        assertEquals(2f, eval("log10(100)", c), 1e-6);
        assertEquals(3f, eval("log(2, 8)", c), 1e-6);
        assertEquals(-1f, eval("sign(-4)", c));
        assertEquals(0f, eval("edge(2, 1.5)", c));
        assertEquals(1f, eval("edge(2, 2)", c));
        assertEquals((float) Math.toRadians(90), eval("radians(90)", c), 1e-6);
        assertEquals((float) Math.atan2(1, -1), eval("atan(1, -1)", c), 1e-6);
        float r = eval("random(3, 4)", c), i = eval("randomInt(3, 5)", c);
        assertEquals(1f, eval(r + " >= 3 && " + r + " <= 4", c));
        assertEquals(1f, eval("in(" + i + ", 3, 4)", c));
    }

    @Test
    void vectorsAndMembers() {
        Ctx c = new Ctx();
        c.v.put("sunPosition", new float[]{1, 2, 3});
        float[] m = new float[16];
        m[1 * 4 + 0] = 9; // column 1, row 0
        c.v.put("gbufferModelView", m);
        assertEquals(2f, eval("sunPosition.y", c));
        assertEquals(3f, eval("sunPosition.b", c));
        assertEquals(9f, eval("gbufferModelView.1.0", c)); // column, row, as packs write it
        assertArrayEquals(new float[]{2, 4, 6}, Expr.parse("sunPosition * 2").eval(c));
        assertArrayEquals(new float[]{1, 0.5f, 0.5f}, Expr.parse("vec3(1.0, 0.5, 0.5)").eval(c));
    }

    @Test
    void smoothEasesAndTellsIdFromValue() {
        Ctx c = new Ctx();
        c.v.put("x", new float[]{0});
        Expr.Node withId = Expr.parse("smooth(3, x, 1, 1)");
        Expr.Node twoArgsId = Expr.parse("smooth(1, x)");
        assertEquals(0f, withId.eval(c)[0]);
        assertEquals(0f, twoArgsId.eval(c)[0]);
        c.v.put("x", new float[]{1});
        float a = withId.eval(c)[0];
        float b = twoArgsId.eval(c)[0];
        assertEquals(1f - (float) Math.exp(-0.05 * 4.6), a, 1e-5);
        assertEquals(a, b, 1e-6); // the 1 is an id, the value is x
    }

    /** Without an id: value, fade in, fade out (Photon's sandstorm, Bliss's damage effect). */
    @Test
    void smoothWithoutIdTakesItsValueFirst() {
        Ctx c = new Ctx();
        c.v.put("x", new float[]{0});
        Expr.Node all = Expr.parse("smooth(if(x > 0.5, 1.0, 0.0), 60.0, 30.0)"), one = Expr.parse("smooth(x, 1.0)");
        assertEquals(0f, all.eval(c)[0]);
        assertEquals(0f, one.eval(c)[0]);
        c.v.put("x", new float[]{1});
        assertEquals(1f - (float) Math.exp(-0.05 * 4.6 / 60), all.eval(c)[0], 1e-6);
        assertEquals(1f - (float) Math.exp(-0.05 * 4.6), one.eval(c)[0], 1e-6);
    }

    /** An element of a matrix: column, then row, each as a number or as a letter. */
    @Test
    void elementsOfAMatrix() {
        Ctx c = new Ctx();
        float[] m = new float[16];
        for (int i = 0; i < 16; i++) m[i] = i;
        c.v.put("gbufferModelViewInverse", m);
        assertEquals(6f, eval("gbufferModelViewInverse.1.2", c));
        assertEquals(6f, eval("gbufferModelViewInverse.1.z", c));
        assertArrayEquals(new float[]{8, 9, 10}, Expr.parse("vec3(gbufferModelViewInverse.2.x, gbufferModelViewInverse.2.y, gbufferModelViewInverse.2.z)").eval(c));
    }
}
