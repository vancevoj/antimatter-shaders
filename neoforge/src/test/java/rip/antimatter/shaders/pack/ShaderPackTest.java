package rip.antimatter.shaders.pack;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ShaderPackTest {
    private static ShaderPack pack(Map<String, String> files, String options) throws Exception {
        return ShaderPack.load(new PackSource.Memory("t", files), ShaderPack.standardMacros(450, 450, "Mesa", "llvmpipe", java.util.Set.of()), options);
    }

    @Test
    void fallbacksDimensionsAndEnable() throws Exception {
        Map<String, String> f = new LinkedHashMap<>();
        f.put("shaders/gbuffers_textured.vsh", "void main(){}");
        f.put("shaders/gbuffers_textured.fsh", "void main(){}");
        f.put("shaders/composite.vsh", "");
        f.put("shaders/composite.fsh", "");
        f.put("shaders/composite2.vsh", "");
        f.put("shaders/composite2.fsh", "");
        f.put("shaders/world-1/gbuffers_terrain.vsh", "");
        f.put("shaders/world-1/gbuffers_terrain.fsh", "");
        f.put("shaders/lib/common.glsl", "#define BLOOM // bloom\n#ifdef BLOOM\n#endif\n");
        f.put("shaders/shaders.properties", "program.composite2.enabled=!BLOOM\nclouds=off\n");
        ShaderPack p = pack(f, null);
        assertEquals("gbuffers_textured", p.resolve("shaders", "gbuffers_terrain_solid").name());
        assertEquals("shaders/world-1", p.folderFor("minecraft:the_nether"));
        assertEquals("shaders", p.folderFor("minecraft:overworld"));
        assertEquals(List.of("composite"), p.passes("shaders", "composite"));
        assertEquals("off", p.props.get("clouds"));
        // the switch off brings composite2 back
        ShaderPack off = pack(f, "BLOOM=false\n");
        assertEquals(List.of("composite", "composite2"), off.passes("shaders", "composite"));
    }

    /** A rule for "shadow" does not reach the program of a pack that asks for the shadow pass itself; any other rule holds in the dimension folders too. */
    @Test
    void theShadowPassAPackAsksFor() throws Exception {
        Map<String, String> f = new LinkedHashMap<>();
        for (String n : List.of("shadow", "composite")) {
            f.put("shaders/world0/" + n + ".vsh", "");
            f.put("shaders/world0/" + n + ".fsh", "");
        }
        f.put("shaders/shaders.properties", "program.shadow.enabled=false\nprogram.composite.enabled=false\n");
        assertFalse(pack(f, null).has("shaders/world0", "shadow"));
        f.put("shaders/shaders.properties", "program.shadow.enabled=false\nprogram.composite.enabled=false\nshadow.enabled=true\n");
        assertTrue(pack(f, null).has("shaders/world0", "shadow"));
        assertFalse(pack(f, null).has("shaders/world0", "composite"));
    }

    @Test
    void dimensionPropertiesWin() throws Exception {
        Map<String, String> f = new LinkedHashMap<>();
        f.put("shaders/dimension.properties", "dimension.world0 = minecraft:overworld\ndimension.other = *\n");
        f.put("shaders/world0/final.vsh", "");
        assertEquals("shaders/world0", pack(f, null).folderFor("minecraft:overworld"));
        assertEquals("shaders/other", pack(f, null).folderFor("mymod:moon"));
    }

    @Test
    void includesOptionsAndDirectives() throws Exception {
        Map<String, String> f = new LinkedHashMap<>();
        f.put("shaders/lib/a.glsl", "#include \"b.glsl\"\nA\n");
        f.put("shaders/lib/b.glsl", "B\n#define SHADOWS 2 // quality [1 2 3]\n");
        f.put("shaders/x.fsh", "#include \"/lib/a.glsl\"\n#if SHADOWS == 3\n/* DRAWBUFFERS:7 */\n#else\n/* RENDERTARGETS: 0, 12 */\n#endif\n"
                + "/*\nconst int colortex0Format = RGBA16F;\n*/\n/* GAUX4FORMAT:RGBA32F */\n");
        ShaderPack p = pack(f, null);
        String x = p.expand("shaders/x.fsh");
        assertTrue(x.startsWith("B\n#define SHADOWS 2"), x);
        assertArrayEquals(new int[]{0, 12}, ShaderPack.drawBuffers(p.live(x)));
        Map<String, String> c = ShaderPack.constDirectives(p.live(x));
        assertEquals("RGBA16F", c.get("colortex0Format"));
        assertEquals("RGBA32F", c.get("gaux4Format"));
        ShaderPack three = pack(f, "SHADOWS=3\n");
        String x3 = three.expand("shaders/x.fsh");
        assertTrue(x3.contains("#define SHADOWS 3 // quality [1 2 3]"), x3);
        assertArrayEquals(new int[]{7}, ShaderPack.drawBuffers(three.live(x3)));
        assertNull(ShaderPack.drawBuffers(List.of("nothing")));
    }

    /** A buffer that stays at eight bits cuts off what is bright and nothing says why, so every way to write the format has to be read. */
    @Test
    void formatsInComments() throws Exception {
        String x = "/*\nconst int colortex0Format = R11F_G11F_B10F;\n  const int colortex1Format=RGBA16F; // two\n*/\n"
                + "/* const int colortex2Format = RGBA16F; */\n  /*const int colortex3Format = RG16F; const int colortex4Format = R32F;*/\n"
                + "const int colortex5Format = RGBA32F;\n"
                + "// const int colortex6Format = RGBA16F;\n//const int colortex7Format = RGBA16F;\n// /* const int colortex8Format = RGBA16F; */\n"
                + "/* const int shadowMapResolution = 4096; */\n/* const bool colortex2Clear = false; */\n"
                + "#if 0\n/* const int colortex9Format = RGBA16F; */\n#endif\n";
        Map<String, String> f = new LinkedHashMap<>();
        f.put("shaders/x.fsh", x);
        ShaderPack p = pack(f, null);
        assertEquals(Map.of("colortex0Format", "R11F_G11F_B10F", "colortex1Format", "RGBA16F", "colortex2Format", "RGBA16F", "colortex3Format", "RG16F",
                "colortex4Format", "R32F", "colortex5Format", "RGBA32F"), ShaderPack.constDirectives(p.live(p.expand("shaders/x.fsh"))));
    }

    /** What RenderPearl writes for a product with a projection is the whole product when the picture is moved by parts of a pixel, and the text of before otherwise. */
    @Test
    void productsWithAProjectionAreComplete() throws Exception {
        String to = "vec4 proj_mmul(mat4 proj_mat, vec3 view) {\n\treturn vec4(\n\t\tvec2(proj_mat[0].x, proj_mat[1].y) * view.xy,\n\t\tfma(proj_mat[2].z, view.z, proj_mat[3].z),\n\t\tproj_mat[2].w * view.z\n\t);\n}\n";
        String from = "vec4 proj_inv_mmul(mat4 inv, vec3 ndc) {\n\treturn vec4(\n\t\tvec2(inv[0].x, inv[1].y) * ndc.xy,\n\t\tinv[3].z,\n\t\tfma(inv[2].w, ndc.z, inv[3].w)\n\t);\n}\n";
        String done = "vec3 v = vec3(vec2(inv[0].x, inv[1].y) * p.xy + inv[3].xy, inv[3].z);\nvec2 l = vec2(a[0].x, a[1].y) * v.xy, m = b[3].z;\n";
        Map<String, String> f = new LinkedHashMap<>();
        f.put("shaders/x.fsh", to + from + done);
        ShaderPack p = pack(f, null);
        String was = p.expand("shaders/x.fsh");
        assertTrue(was.startsWith(to + from + done), was);
        p.joins = true;
        String now = p.expand("shaders/x.fsh");
        assertEquals(was.replace("proj_mat[1].y) * view.xy,", "proj_mat[1].y) * view.xy + proj_mat[2].xy * view.z,").replace("inv[1].y) * ndc.xy,", "inv[1].y) * ndc.xy + inv[3].xy,"), now);
        assertEquals(was.lines().count(), now.lines().count()); // the places of errors stay right
    }

    @Test
    void customUniformsInOrder() throws Exception {
        Map<String, String> f = new LinkedHashMap<>();
        f.put("shaders/shaders.properties", "variable.float.h = worldTime * 0.001\nuniform.float.day = \\\n  h / 24.0\n");
        ShaderPack p = pack(f, null);
        assertEquals(2, p.custom.size());
        assertEquals("day", p.custom.get(1).name());
        assertTrue(p.custom.get(1).uniform());
    }

    /** Photon: the sky's light from a compute program, with another way when its switch is off. */
    @Test
    void switchesOfComputeProgramsStayOff() {
        java.util.Map<String, String> files = new java.util.LinkedHashMap<>();
        files.put("shaders/settings.glsl", "#define SH_SKYLIGHT\n#define BLOOM\n#ifdef SH_SKYLIGHT\n#endif\n#ifdef BLOOM\n#endif\n");
        files.put("shaders/world0/deferred4_a.csh", "");
        files.put("shaders/world0/composite5.fsh", "");
        Options o = Options.discover(files);
        ShaderPack.computeOnly("program.world0/deferred4_a.enabled = SH_SKYLIGHT\nprogram.world0/composite5.enabled = BLOOM\n", files.keySet(), o);
        assertEquals("false", o.value("SH_SKYLIGHT"));
        assertEquals("true", o.value("BLOOM"));
        assertFalse(o.macros().containsKey("SH_SKYLIGHT"));
        assertTrue(o.apply(files.get("shaders/settings.glsl")).startsWith("//#define SH_SKYLIGHT\n#define BLOOM\n"));
        o.set("SH_SKYLIGHT", "true");
        assertEquals("false", o.value("SH_SKYLIGHT"));
        assertEquals("", o.save()); // the file Iris reads stays as it is
    }
}
