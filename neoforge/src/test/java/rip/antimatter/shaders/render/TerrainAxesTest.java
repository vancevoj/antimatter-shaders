package rip.antimatter.shaders.render;

import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class TerrainAxesTest {
    private static final String VIEW = "uniform mat4 gbufferModelView;";
    private static final String FRAGMENT = VIEW + "\nflat in vec3 upVec, sunVec, northVec, eastVec;\n";
    private static final String VERTEX = VIEW + """

            flat out vec3 upVec, sunVec, northVec, eastVec;
            void main() {
                upVec = normalize(gbufferModelView[1].xyz);
                eastVec = normalize(gbufferModelView[0].xyz);
                northVec = normalize(gbufferModelView[2].xyz);
            }
            """;

    private static String apply(String v, String f) {
        return TerrainAxes.transform(v, f, v.lines().toList(), f.lines().toList());
    }

    @Test void sharesOnlyTheThreeKnownAxes() {
        String f = apply(VERTEX, FRAGMENT);
        assertTrue(f.contains("flat in vec3 sunVec;"));
        assertTrue(f.contains("#define upVec (normalize(gbufferModelView[1].xyz))"));
        assertTrue(f.contains("#define eastVec (normalize(gbufferModelView[0].xyz))"));
        assertTrue(f.contains("#define northVec (normalize(gbufferModelView[2].xyz))"));
    }

    @Test void modifiedAxesOrConflictingInputsKeepTheOriginal() {
        for (String v : List.of(VERTEX.replace("[0]", "[2]"), VERTEX + "upVec *= 2.0;",
                VERTEX.replace(VIEW, ""), VERTEX + "#define normalize other")) {
            assertSame(FRAGMENT, apply(v, FRAGMENT));
        }
        for (String f : List.of(FRAGMENT.replace(VIEW, ""), FRAGMENT + "vec3 northVec;",
                FRAGMENT + "#define upVec other", FRAGMENT + FRAGMENT)) {
            assertSame(f, apply(VERTEX, f));
        }
        assertSame(FRAGMENT, TerrainAxes.transform(VERTEX, FRAGMENT, VERTEX.lines().toList(), List.of()));
    }
}
