package rip.antimatter.shaders.glsl;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class OlderTest {
    private static final String TEXT = "#version 330 core\nlayout(location = 0) out vec4 color;\nvoid main() { color = vec4(intBitsToFloat(1)); }\n";

    @Test
    void newerCompilersGetTheTextAsItIs() {
        assertSame(TEXT, Older.fit(TEXT, 330));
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
}
