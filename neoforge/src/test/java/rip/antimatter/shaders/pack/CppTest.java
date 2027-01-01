package rip.antimatter.shaders.pack;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CppTest {
    private static List<String> live(String src, Map<String, String> macros) {
        return new Cpp(macros).run(List.of(src.split("\n", -1)), false);
    }

    @Test
    void branches() {
        String src = """
                #define A 2
                #if A == 2 && defined(B)
                no1
                #elif A > 1
                yes1
                #else
                no2
                #endif
                #ifdef B
                no3
                #else
                yes2
                #endif
                #if !defined B && (A * 3) % 4 == 2
                yes3
                #endif""";
        assertEquals(List.of("yes1", "yes2", "yes3"), live(src, Map.of()));
    }

    @Test
    void nestedDeadBlocksStayDead() {
        String src = """
                #ifdef X
                #if 1
                no
                #else
                no
                #endif
                #endif
                tail""";
        assertEquals(List.of("tail"), live(src, Map.of()));
    }

    @Test
    void macrosExpandAndCommentsIgnored() {
        Cpp c = new Cpp(Map.of("MC_VERSION", "12101"));
        assertEquals(1.0, c.eval("MC_VERSION >= 11700 /* new */ // trailing"));
        assertEquals(0.0, c.eval("UNKNOWN"));
        c.run(List.of("#define Q (MC_VERSION / 100)"), false);
        assertEquals(121.0, c.eval("Q"));
        assertEquals(1.0, c.eval("0x10 == 16"));
        assertEquals(1.0, c.eval("1.5 > 1"));
    }

    @Test
    void directivesInBlockCommentsAreText() {
        String src = """
                /*
                #define HIDDEN
                */
                #ifdef HIDDEN
                no
                #endif""";
        assertTrue(live(src, Map.of()).stream().noneMatch("no"::equals));
    }

    @Test
    void booleanOptionExpressions() {
        Cpp c = new Cpp(Map.of("BLOOM", "", "SSAO", "0", "LEVEL", "3"));
        assertTrue(c.evalBool("(BLOOM || GODRAYS) && !GODRAYS"));
        assertFalse(c.evalBool("SSAO"));
        assertTrue(c.evalBool("LEVEL"));
        assertTrue(c.evalBool("true"));
        assertFalse(c.evalBool("false\t"));
    }

    @Test
    void liveMaskMatchesLines() {
        boolean[] m = new Cpp(Map.of()).liveMask(List.of("a", "#ifdef X", "b", "#endif", "c"));
        assertTrue(m[0]);
        assertFalse(m[2]);
        assertTrue(m[4]);
    }

    /** One set of files for every dimension: WORLD_LIGHT stands for WORLD0_LIGHT, put together with ## (Super Duper Vanilla). */
    @Test
    void namesPutTogetherByAMacro() {
        String src = """
                #define PREFIX WORLD0
                #define WORLD0_LIGHT 1
                #define PASTE_(a, b) a##b
                #define PASTE(a, b) PASTE_(a, b)
                #define SYM(suffix) PASTE(PREFIX, suffix)
                #define LIGHT SYM(_LIGHT)
                #define STARS SYM(_STARS)
                #define MAX(a, b) ((a) > (b) ? (a) : (b))
                #if LIGHT == 1 && defined PREFIX
                yes1
                #endif
                #if STARS == 1
                no1
                #endif
                #if MAX(2, (1 + 3)) == 4
                yes2
                #endif
                #if MAX
                no2
                #endif""";
        assertEquals(List.of("yes1", "yes2"), live(src, Map.of()));
    }
}
