package rip.antimatter.shaders.render;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** A pack that tests the alpha itself gets the value it has set. */
class AlphaReferenceTest {
    private static final String SOURCE = "uniform float alphaTestRef;\nuniform  float alphaTestRef ;\nvoid main() { if (c.a < alphaTestRef) discard; }";

    @Test
    void itIsWhatThePackHasSet() {
        assertEquals("const float alphaTestRef = 0.5;\n\nvoid main() { if (c.a < alphaTestRef) discard; }", Pipeline.withReference(SOURCE, .5f));
        assertTrue(Pipeline.withReference(SOURCE, -1).startsWith("const float alphaTestRef = 0.0;"), "no test at all");
    }

    @Test
    void nothingSetChangesNothing() {
        assertSame(SOURCE, Pipeline.withReference(SOURCE, Float.NaN));
        assertEquals("void main() {}", Pipeline.withReference("void main() {}", .5f));
    }
}
