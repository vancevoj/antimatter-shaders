package rip.antimatter.shaders.render;

import rip.antimatter.shaders.pack.BuiltIn;
import rip.antimatter.shaders.pack.OldPacks;
import rip.antimatter.shaders.pack.PackSource;
import rip.antimatter.shaders.pack.ShaderPack;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Every program the packs that come with the add-on run with on 1.21.1 is compiled and linked by a real OpenGL, the one Mesa works out on the processor
 * (plain/check/gl/link.c): no window and no graphics card. Where there is no Mesa or no C compiler the test says so and is left out.
 */
class ProgramsLinkTest {
    @BeforeAll
    static void game() {
        SharedConstants.tryDetectVersion();
        net.neoforged.fml.loading.LoadingModList.of(List.of(), List.of(), List.of(), List.of(), Map.of());
        Bootstrap.bootStrap();
        Card.pretend(new Card(true, true, 7, true));
    }

    @Test
    void bothPacksInEveryQualityAndPlace() throws Exception {
        Path vendor = Path.of("/usr/share/glvnd/egl_vendor.d/50_mesa.json"), dir = Files.createTempDirectory("programs"), tool = dir.resolve("link");
        assumeTrue(Files.exists(vendor), "no Mesa here");
        assumeTrue(run(List.of("gcc", "-O1", "-o", tool.toString(), "plain/check/gl/link.c", "-lEGL"), vendor)[0].equals("0"), "no C compiler or no EGL here");
        Map<String, String> std = ShaderPack.standardMacros(460, 460, "", "", Set.of("GL_ARB_shader_texture_lod"));
        Path texts = Files.createDirectory(dir.resolve("texts")), none = Files.createDirectory(dir.resolve("none"));
        Set<String> had = new LinkedHashSet<>();
        List<String> names = new ArrayList<>(BuiltIn.with(List.of()));
        names.addAll(OldPacks.in(none));
        for (String name : names) for (String quality : List.of("low", "medium", "high")) for (String lamps : List.of("0.0", "1.0")) {
            for (String place : List.of("minecraft:overworld", "minecraft:the_nether")) for (boolean small : new boolean[]{false, true}) {
                try (PackSource src = BuiltIn.open(none, name)) {
                    ShaderPack pack = ShaderPack.load(src, std, "QUALITY=" + quality + "\nLAMP_STRENGTH=" + lamps + "\n");
                    pack.joins = small;
                    Pipeline p = Pipeline.texts(pack, place, 460, new ArrayList<>());
                    p.worldTexts();
                    p.rareTexts();
                    for (String[] s : p.finished()) {
                        if (!had.add(String.join("\0", s[0], String.valueOf(s[1]), s[2]))) continue;
                        String file = String.format("%03d %s %s %s %s", had.size(), name, quality, lamps, place.substring(10));
                        Files.writeString(texts.resolve(file + ".vsh"), s[0]);
                        if (s[1] != null) Files.writeString(texts.resolve(file + ".gsh"), s[1]);
                        Files.writeString(texts.resolve(file + ".fsh"), s[2]);
                    }
                }
            }
        }
        String[] said = run(List.of(tool.toString(), texts.toString()), vendor);
        System.out.println(said[1]);
        assumeTrue(!said[0].equals("3"), "no OpenGL here");
        assertTrue(had.size() > 60, had.size() + " programs");
        assertEquals("0", said[0], said[1]);
    }

    /** What it ended with and what it said. */
    private static String[] run(List<String> command, Path vendor) throws Exception {
        ProcessBuilder b = new ProcessBuilder(command).redirectErrorStream(true);
        b.environment().putAll(Map.of("__EGL_VENDOR_LIBRARY_FILENAMES", vendor.toString(), "LIBGL_ALWAYS_SOFTWARE", "1", "EGL_PLATFORM", "surfaceless"));
        try {
            Process p = b.start();
            String said = new String(p.getInputStream().readAllBytes());
            return new String[]{String.valueOf(p.waitFor()), said};
        } catch (java.io.IOException e) {
            return new String[]{"none", e.toString()};
        }
    }
}
