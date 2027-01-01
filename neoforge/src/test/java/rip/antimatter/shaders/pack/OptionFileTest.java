package rip.antimatter.shaders.pack;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The per-pack option file (shaderpacks/&lt;pack&gt;.txt): read, changed, written, read again, applied to the sources. */
class OptionFileTest {
    private static final String GLSL = """
            #define SHADOWS // Real time shadows
            //#define BLOOM // Glow
            #ifdef SHADOWS
            #endif
            #ifdef BLOOM
            #endif
            #define QUALITY 2 // [1 2 3]
            #define STRENGTH 0.50 // [0.25 0.50 0.75]
            const int shadowMapResolution = 2048; // [1024 2048 4096]
            """;

    private static Options options(String file) {
        Options o = Options.discover(Map.of("shaders/lib/settings.glsl", GLSL));
        o.load(file);
        return o;
    }

    @Test
    void roundTripKeepsOrderUnknownKeysAndDropsDefaults() {
        // as OptiFine writes it: a date comment, CRLF, any order; a default value and an option the pack no longer has
        String file = "#Mon Dec 14 10:00:00 CET 2026\r\nSTRENGTH=0.75\r\nOLD_OPTION=3\r\nSHADOWS=false\r\nQUALITY=2\r\n"
                + "shadowMapResolution = 4096\r\n\r\n";
        Options o = options(file);
        assertEquals(Map.of("SHADOWS", "false", "STRENGTH", "0.75", "shadowMapResolution", "4096"), o.chosen);
        assertEquals(Map.of("OLD_OPTION", "3"), o.unknown);
        String saved = o.save();
        assertEquals("SHADOWS=false\nSTRENGTH=0.75\nshadowMapResolution=4096\nOLD_OPTION=3\n", saved);
        // written again unchanged: the same text, the same values
        Options again = options(saved);
        assertEquals(saved, again.save());
        assertEquals(o.chosen, again.chosen);
        assertEquals(o.unknown, again.unknown);
    }

    @Test
    void setAndResetWriteOnlyChanges() {
        Options o = options(null);
        assertEquals("", o.save());
        o.set("BLOOM", "true");
        o.set("QUALITY", "3");
        o.set("QUALITY", "2"); // back to the default: gone
        o.set("NOT_AN_OPTION", "1");
        assertEquals("BLOOM=true\n", o.save());
        assertEquals("true", o.value("BLOOM"));
        assertEquals("2", o.value("QUALITY"));
        o.set("BLOOM", null);
        assertTrue(o.chosen.isEmpty());
    }

    @Test
    void writtenValuesRewriteTheSources() {
        Options o = options(null);
        o.set("SHADOWS", "false");
        o.set("BLOOM", "true");
        o.set("STRENGTH", "0.25");
        o.set("shadowMapResolution", "4096");
        Options loaded = options(o.save());
        String out = loaded.apply(GLSL);
        assertTrue(out.contains("//#define SHADOWS // Real time shadows"), out);
        assertTrue(out.contains("\n#define BLOOM // Glow"), out);
        assertFalse(out.contains("//#define BLOOM"), out);
        assertTrue(out.contains("#define STRENGTH 0.25 // [0.25 0.50 0.75]"), out);
        assertTrue(out.contains("const int shadowMapResolution = 4096;"), out);
        assertTrue(out.contains("#define QUALITY 2 //"), out);
        Map<String, String> macros = new LinkedHashMap<>(loaded.macros());
        assertFalse(macros.containsKey("SHADOWS"));
        assertEquals("", macros.get("BLOOM"));
        assertEquals("0.25", macros.get("STRENGTH"));
    }

    /** Real packs: CRLF files (most of them) and options in an included file of another extension (Sildur's). */
    @Test
    void crlfFilesAndIncludedSettingsFiles() throws Exception {
        Map<String, String> f = new LinkedHashMap<>();
        f.put("shaders/final.fsh", "#version 120\r\n#include \"/shaders.settings\"\r\n#ifdef Bloom\r\n#endif\r\nvoid main() {}\r\n");
        f.put("shaders/shaders.settings", "#define Bloom\r\n#define Brightness 1.0 //Adjust brightness. [0.5 1.0 2.0]\r\n");
        ShaderPack p = ShaderPack.load(new PackSource.Memory("t", f), ShaderPack.standardMacros(450, 450, "Mesa", "llvmpipe", java.util.Set.of()), "Brightness=2.0\r\n");
        assertTrue(p.options.all.containsKey("Bloom"));
        assertEquals("Adjust brightness.", p.options.all.get("Brightness").comment);
        assertEquals("2.0", p.options.value("Brightness"));
        assertTrue(p.program("shaders", "final").fsh().contains("#define Brightness 2.0 //"));
    }

    /** An include guard asked for with #if !defined is no option, so the property files must not hear of it. */
    @Test
    void anIncludeGuardStaysOutOfThePropertyFiles() {
        Options o = Options.discover(Map.of("shaders/a.glsl", """
                #if !defined(GUARD)
                #define GUARD
                #define WAVES
                #ifdef WAVES
                #endif
                #endif
                """));
        assertTrue(o.macros().containsKey("WAVES"));
        assertFalse(o.macros().containsKey("GUARD"));
    }
}
