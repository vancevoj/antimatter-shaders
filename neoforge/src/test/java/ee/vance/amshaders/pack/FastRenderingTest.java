package ee.vance.amshaders.pack;

import ee.vance.antimatter.core.Config;
import ee.vance.antimatter.early.HardwareDefaults.GpuKind;
import ee.vance.antimatter.machine.Machine;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The setting Fast Rendering, which the core keeps: what a pack does with it, which size comes out of it, and the file of the add-on for older cores. */
class FastRenderingTest {
    private final GpuKind kind = Machine.gpuKind;
    private final String mode = Config.fastRendering;

    @BeforeEach
    void aGraphicsCard() {
        Machine.gpuKind = GpuKind.DISCRETE;
    }

    @AfterEach
    void asItWas() {
        Machine.gpuKind = kind;
        Config.fastRendering = mode;
    }

    private static void set(String s) {
        Config.fastRendering = s;
    }

    private static ShaderPack pack(float size) throws Exception {
        var u = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe");
        u.setAccessible(true);
        ShaderPack p = (ShaderPack) ((sun.misc.Unsafe) u.get(null)).allocateInstance(ShaderPack.class);
        p.joins = true;
        p.size = size;
        return p;
    }

    @Test
    void theCoreDecidesAndOnlyAGraphicsCardHasIt() {
        String[] modes = {"off", "auto", "67", "58", "50", "40", "33", "25"};
        int[] heard = {FastRendering.OFF, FastRendering.AUTO, 67, 58, 50, 40, 33, 25};
        for (GpuKind k : GpuKind.values()) {
            Machine.gpuKind = k;
            for (int i = 0; i < modes.length; i++) {
                set(modes[i]);
                assertEquals(k == GpuKind.DISCRETE ? heard[i] : FastRendering.OFF, FastRendering.chosen(), k + " " + modes[i]);
            }
        }
    }

    @Test
    void theFileForOlderCores() {
        for (String s : new String[]{null, "", "false", "off", "100", "130", "nonsense"}) assertEquals(FastRendering.OFF, FastRendering.parse(s), "" + s);
        for (String s : new String[]{"true", "auto", " Auto "}) assertEquals(FastRendering.AUTO, FastRendering.parse(s), s);
        assertEquals(67, FastRendering.parse("67"));
        assertEquals(50, FastRendering.parse("10"), "a size nobody knows");
        assertEquals(25, FastRendering.parse("25"));
        for (String s : new String[]{"off", "auto", "67", "58", "50", "40", "33", "25"}) {
            Properties p = new Properties();
            p.setProperty("fastPacks", s);
            FastRendering.load(p);
            Properties saved = new Properties();
            FastRendering.save(saved);
            assertEquals(s, saved.getProperty("fastPacks"));
        }
        FastRendering.load(new Properties());
    }

    @Test
    void onlyOnAndOffReadThePackAgain() {
        set("off");
        FastRendering.reading("a.zip");
        assertFalse(FastRendering.stale());
        set("auto");
        assertTrue(FastRendering.stale());
        assertTrue(FastRendering.reading("a.zip"));
        set("50");
        assertFalse(FastRendering.stale());
        set("off");
        assertTrue(FastRendering.stale());
        FastRendering.reading("a.zip");
    }

    @Test
    void whatThePlayerChoseComesFirst() throws Exception {
        set("58");
        assertEquals(.58f, FastRendering.size(pack(0), .5f, 1080));
        set("auto");
        assertEquals(.5f, FastRendering.size(pack(0), .5f, 1080), "Render Scale of Video Settings");
        assertEquals(.75f, FastRendering.size(pack(.75f), 1, 1080), "the pack's own wish");
        assertEquals(.5f, FastRendering.size(pack(0), 1, 1080));
        assertEquals(.5f, FastRendering.size(pack(0), 1, 1440));
        assertEquals(.4f, FastRendering.size(pack(0), 1, 2160));
        ShaderPack p = pack(0);
        p.joins = false;
        assertEquals(1, FastRendering.size(p, 1, 1440));
        set("off");
    }

    @Test
    void aPackThatTurnsBlackKeepsItsFullSizeUntilAnotherChoice() {
        Machine.gpuKind = GpuKind.DISCRETE;
        set("auto");
        FastRendering.turned(false);
        assertTrue(FastRendering.reading("a.zip"));
        FastRendering.turnsBlack();
        assertTrue(FastRendering.turned(true), "read again at once, also with a menu open");
        assertFalse(FastRendering.reading("a.zip"));
        assertFalse(FastRendering.turned(false));
        assertTrue(FastRendering.reading("b.zip"));
        Properties p = new Properties();
        FastRendering.save(p);
        FastRendering.load(new Properties());
        assertTrue(FastRendering.reading("a.zip"));
        FastRendering.load(p);
        assertFalse(FastRendering.reading("a.zip"), "the next start still knows");
        set("67");
        FastRendering.turned(false);
        assertTrue(FastRendering.reading("a.zip"));
        FastRendering.load(new Properties());
    }

    @Test
    void autoGoesByTheLines() throws Exception {
        Machine.gpuKind = GpuKind.DISCRETE;
        ShaderPack p = pack(0);
        set("auto");
        int[] lines = {720, 900, 1010, 1080, 1440, 2160};
        float[] part = {.67f, .58f, .5f, .5f, .5f, .4f};
        for (int i = 0; i < lines.length; i++) assertEquals(part[i], FastRendering.size(p, 1, lines[i]), "" + lines[i]);
        set("25");
        assertEquals(.25f, FastRendering.size(p, 1, 2160));
    }

    @Test
    void sidesThatPacksCanDivide() {
        for (int full : new int[]{1920, 1080, 2560, 1440, 3840, 2160, 1366, 768, 2560, 1387}) for (int percent : new int[]{67, 58, 50, 40, 33, 25}) {
            int s = SmallPicture.side(full, percent / 100f);
            assertEquals(0, s % (percent < 50 ? 4 : 2), full + " " + percent);
            assertEquals(percent / 100f * full, s, percent < 50 ? 2.01 : 1.01, full + " " + percent);
        }
        assertEquals(640, SmallPicture.side(2560, .25f));
        assertEquals(360, SmallPicture.side(1440, .25f));
        assertEquals(1280, SmallPicture.side(2560, .5f));
    }

    @Test
    void packsThatAreNotReadyKeepTheirFullSizeOnAuto() {
        java.util.Set<String> l = SmallPicture.lines("# a comment, with Names\nSome-Pack_v1.2\n\n_r_Lit_4_v2\r\nlast one");
        assertEquals(3, l.size());
        assertTrue(SmallPicture.held(l, "Some-Pack_v1.2.zip"));
        assertTrue(SmallPicture.held(l, "some pack v1.2"), "a folder, and other signs");
        assertTrue(SmallPicture.held(l, "\u00a7rLit \u00a74v2.zip"));
        assertFalse(SmallPicture.held(l, "Some-Pack_v1.3.zip"), "another version may be right");
        assertFalse(SmallPicture.held(l, "Names.zip"));
        assertFalse(SmallPicture.held(l, ".zip"));
    }
}
