package rip.antimatter.shaders.pack;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OptionMenuTest {
    private static final String GLSL = """
            #define SHADOWS // Real time shadows
            #ifdef SHADOWS
            #endif
            //#define BLOOM // Glow around bright things. Costs a lot!
            #ifdef BLOOM
            #endif
            #define QUALITY 2 // Shadow quality [1 2 3]
            #define STRENGTH 0.50 // [0.25 0.50 0.75 1.00]
            #define HIDDEN 1 // [0 1]
            const float shadowDistance = 128.0; // [64.0 128.0 256.0]
            """;

    private static ShaderPack pack(Map<String, String> extra, String optionFile) throws Exception {
        Map<String, String> f = new LinkedHashMap<>();
        f.put("shaders/lib/settings.glsl", GLSL);
        f.putAll(extra);
        return ShaderPack.load(new PackSource.Memory("t", f), ShaderPack.standardMacros(450, 450, "Mesa", "llvmpipe", java.util.Set.of()), optionFile);
    }

    private static List<String> names(OptionMenu.Page p) {
        return p.items().stream().map(i -> switch (i.kind()) {
            case OPTION -> i.name();
            case LINK -> "[" + i.name() + "]";
            case PROFILE -> "<profile>";
            case EMPTY -> "<empty>";
        }).toList();
    }

    @Test
    void pagesLinksStarColumnsSliders() throws Exception {
        String props = """
                screen=<profile> <empty> SHADOWS [LOOK] *
                screen.columns=1
                screen.LOOK=BLOOM STRENGTH \\
                  [MISSING]
                screen.LOOK.columns=3
                sliders=STRENGTH QUALITY SHADOWS
                """;
        OptionMenu m = OptionMenu.load(pack(Map.of("shaders/shaders.properties", props), null), "en_us");
        assertEquals(List.of("<profile>", "<empty>", "SHADOWS", "[LOOK]", "QUALITY", "HIDDEN", "shadowDistance"), names(m.main()));
        assertEquals(1, m.main().columns());
        assertEquals(List.of("BLOOM", "STRENGTH", "[MISSING]"), names(m.page("LOOK")));
        assertEquals(3, m.page("LOOK").columns());
        assertNull(m.page("MISSING"));
        assertTrue(m.isSlider("STRENGTH"));
        assertTrue(m.isSlider("QUALITY"));
        assertFalse(m.isSlider("SHADOWS"), "a switch is never a slider");
        assertFalse(m.isSlider("HIDDEN"), "not listed");
        assertEquals(List.of("BLOOM", "STRENGTH"), List.copyOf(m.optionsUnder("LOOK")));
        assertEquals(6, m.optionsUnder(OptionMenu.MAIN).size(), "every option, through the links");
    }

    @Test
    void noScreenShowsEveryOptionWithTheProfileFirst() throws Exception {
        OptionMenu m = OptionMenu.load(pack(Map.of("shaders/shaders.properties", "profile.LOW=!SHADOWS\n"), null), "en_us");
        assertEquals(List.of("<profile>", "SHADOWS", "BLOOM", "QUALITY", "STRENGTH", "HIDDEN", "shadowDistance"), names(m.main()));
        assertEquals(2, m.main().columns());
    }

    @Test
    void profilesIncludeOverrideAndDetect() throws Exception {
        String props = """
                profile.LOW=!SHADOWS QUALITY=1 shadowDistance=64 !program.composite1 UNKNOWN=3
                profile.MEDIUM=profile.LOW SHADOWS QUALITY:2 shadowDistance=128.0
                profile.HIGH=profile.MEDIUM BLOOM QUALITY=3 program.composite1
                """;
        ShaderPack p = pack(Map.of("shaders/shaders.properties", props), null);
        OptionMenu m = OptionMenu.load(p, "en_us");
        assertEquals(List.of("LOW", "MEDIUM", "HIGH"), List.copyOf(m.profiles.keySet()));
        assertEquals(Map.of("SHADOWS", "true", "QUALITY", "2", "shadowDistance", "128.0", "UNKNOWN", "3"), m.profiles.get("MEDIUM").values());
        assertEquals(List.of("composite1"), m.profiles.get("LOW").programsOff());
        assertEquals(List.of(), m.profiles.get("HIGH").programsOff());
        // defaults: SHADOWS on, QUALITY 2, shadowDistance 128.0 -> MEDIUM (BLOOM is not named by it)
        assertEquals("MEDIUM", m.currentProfile());
        m.applyProfile("LOW");
        assertEquals("LOW", m.currentProfile());
        assertEquals("false", p.options.value("SHADOWS"));
        assertEquals("64.0", p.options.value("shadowDistance"), "spelled as the option's own value list");
        assertEquals("MEDIUM", m.cycleProfile(false));
        assertEquals("HIGH", m.cycleProfile(true), "back from the first wraps to the last");
        m.applyProfile("HIGH");
        assertEquals("true", p.options.value("BLOOM"));
        p.options.set("STRENGTH", "1.00");
        assertEquals("HIGH", m.currentProfile(), "options a profile does not name do not matter");
        p.options.set("QUALITY", "1");
        assertNull(m.currentProfile(), "custom");
        assertEquals("LOW", m.cycleProfile(false), "from custom the first");
    }

    @Test
    void langLabelsValuesAndTooltips() throws Exception {
        String en = "\uFEFF# comment\r\noption.QUALITY=Shadow Quality\r\noption.QUALITY.comment=How sharp. Higher costs more!\r\n"
                + "value.QUALITY.1=\u00a7aLow\r\nvalue.HIDDEN.0=\r\nprefix.STRENGTH=x\r\nsuffix.STRENGTH=%\r\n"
                + "screen.LOOK=Look\r\nscreen.LOOK.comment=Colors and glow\r\nprofile.LOW=Low\r\nprofile.comment=Presets\r\n"
                + "option.SHADOWS=Shadows \\u00e9\r\n";
        String de = "option.QUALITY=Schattenqualit\u00e4t\n";
        Map<String, String> f = new LinkedHashMap<>();
        f.put("shaders/lang/en_US.lang", en);
        f.put("shaders/lang/de_DE.lang", de);
        OptionMenu m = OptionMenu.load(pack(f, null), "de_de");
        assertEquals("Schattenqualit\u00e4t", m.optionLabel("QUALITY"), "the game's language over English");
        assertEquals("How sharp. Higher costs more!", m.optionComment("QUALITY"), "English underneath");
        assertEquals("Shadows \u00e9", m.optionLabel("SHADOWS"));
        assertEquals("BLOOM", m.optionLabel("BLOOM"), "no label: the name");
        assertEquals("Glow around bright things. Costs a lot!", m.optionComment("BLOOM"), "no lang comment: the define's comment");
        assertEquals("", m.optionComment("STRENGTH"), "a comment that is only the value list");
        assertEquals("\u00a7aLow", m.valueLabel("QUALITY", "1"));
        assertEquals("3", m.valueLabel("QUALITY", "3"));
        assertEquals("", m.valueLabel("HIDDEN", "0"), "an empty value label stays empty");
        assertEquals("x0.50%", m.valueLabel("STRENGTH", "0.50"));
        assertEquals("Look", m.screenLabel("LOOK"));
        assertEquals("Colors and glow", m.screenComment("LOOK"));
        assertEquals("Low", m.profileLabel("LOW"));
        assertEquals("Presets", m.profileComment("LOW"));
        assertEquals(List.of(new OptionMenu.Line("How sharp.", false), new OptionMenu.Line("Higher costs more!", true)),
                OptionMenu.tooltipLines(m.optionComment("QUALITY")));
        assertEquals(List.of(new OptionMenu.Line("try these:", false), new OptionMenu.Line("- one.", false), new OptionMenu.Line("- two", false)),
                OptionMenu.tooltipLines("try these:. - one. - two"));
        assertTrue(OptionMenu.tooltipLines("  ").isEmpty());
    }

    @Test
    void sameValueIsNumeric() {
        assertTrue(OptionMenu.sameValue("64", "64.0"));
        assertTrue(OptionMenu.sameValue("true", "true"));
        assertFalse(OptionMenu.sameValue("0.5", "0.50001"));
        assertFalse(OptionMenu.sameValue("abc", "abd"));
    }
}
