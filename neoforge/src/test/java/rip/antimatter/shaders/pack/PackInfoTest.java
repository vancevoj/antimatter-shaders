package rip.antimatter.shaders.pack;

import rip.antimatter.shaders.glsl.Stage;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PackInfoTest {
    private static final String V = "#version 120\nvoid main() { gl_Position = ftransform(); }\n";

    private static PackInfo read(String options, String... files) throws Exception {
        Map<String, String> m = new HashMap<>();
        for (int i = 0; i < files.length; i += 2) m.put("shaders/" + files[i], files[i + 1]);
        ShaderPack p = ShaderPack.load(new PackSource.Memory("test", m), ShaderPack.standardMacros(460, 460, "", "", Set.of()), options);
        return PackInfo.read(p, p.folderFor("minecraft:overworld"));
    }

    @Test
    void programsFallBackAndKeepTheirOwnRules() throws Exception {
        PackInfo i = read(null, "gbuffers_textured.vsh", V, "gbuffers_textured.fsh", "/* DRAWBUFFERS:02 */\nvoid main() {}\n", "gbuffers_terrain.vsh", V, "gbuffers_terrain.fsh", "/* RENDERTARGETS: 1,12 */\nvoid main() {}\n",
                "gbuffers_terrain.gsh", "void main() {}\n", "shaders.properties", "blend.gbuffers_water=SRC_ALPHA ONE ZERO ONE\nblend.gbuffers_water.gaux1=off\nalphaTest.gbuffers_terrain=GREATER 0.25\nalphaTest.gbuffers_textured=off\n");
        assertEquals("gbuffers_terrain", i.geometry.get("gbuffers_terrain_solid").name);
        assertEquals("gbuffers_textured", i.geometry.get("gbuffers_entities").name);
        assertNull(i.geometry.get("gbuffers_basic"));
        assertArrayEquals(new int[]{1, 12}, i.geometry.get("gbuffers_terrain").drawBuffers);
        assertTrue(i.geometry.get("gbuffers_terrain").sources.containsKey(Stage.GEOMETRY));
        PackInfo.Program water = i.geometry.get("gbuffers_water");
        assertEquals("gbuffers_terrain", water.name);
        assertEquals(new PackInfo.Blend(false, 0x302, 1, 0, 1), water.blend.get(-1));
        assertTrue(water.blend.get(4).off());
        assertEquals(0.25f, water.alphaTest);
        assertNull(i.geometry.get("gbuffers_terrain").blend);
        assertEquals(-1f, i.geometry.get("gbuffers_textured").alphaTest);
        assertTrue(i.targets[12].used && i.targets[2].used && !i.targets[5].used);
    }

    @Test
    void rulesOfTheProgramThatStandsIn() throws Exception {
        PackInfo i = read(null, "gbuffers_textured.vsh", V, "gbuffers_textured.fsh", "/* DRAWBUFFERS:01 */\nvoid main() {}\n",
                "shaders.properties", "blend.gbuffers_textured.colortex1=off\nblend.gbuffers_water=ONE ONE ONE ONE\n");
        assertTrue(i.geometry.get("gbuffers_entities").blend.get(1).off()); // it says nothing itself
        assertEquals(new PackInfo.Blend(false, 1, 1, 1, 1), i.geometry.get("gbuffers_water").blend.get(-1));
        assertNull(i.geometry.get("gbuffers_water").blend.get(1));
    }

    @Test
    void passesWithComputeProgramsAndFlips() throws Exception {
        PackInfo i = read(null, "composite.vsh", V, "composite.fsh", "const bool colortex3MipmapEnabled = true;\n/* DRAWBUFFERS:3 */\nvoid main() {}\n", "composite.csh", "layout(local_size_x = 8, local_size_y = 8) in;\nconst vec2 workGroupsRender = vec2(0.5, 0.25);\nvoid main() {}\n",
                "composite_b.csh", "#define SIZE 64\nlayout(local_size_x = 8) in;\nconst ivec3 workGroups = ivec3(SIZE / 8, (SIZE + 1) / 13, 1);\nvoid main() {}\n", "composite7.csh", "layout(local_size_x = 1) in;\nvoid main() {}\n",
                "final.fsh", "void main() {}\n", "deferred1.vsh", V, "deferred1.fsh", "void main() {}\n",
                "shaders.properties", "flip.composite.colortex5=true\nflip.composite.colortex3=false\nflip.composite_pre.colortex7=true\nscale.composite=0.5 0.25 0.125\nindirect.composite7=2 16\nprogram.deferred1.enabled=false\n");
        List<PackInfo.Program> c = i.passes.get("composite");
        assertEquals(List.of("composite", "composite7"), c.stream().map(p -> p.name).toList());
        PackInfo.Program p = c.get(0);
        assertEquals(8, p.mipmaps);
        assertEquals(32, p.flipOn);
        assertEquals(8, p.flipOff);
        assertEquals(128, i.flipBefore.get("composite"));
        assertEquals(0.5f, p.scale);
        assertEquals(0.125f, p.offsetY);
        assertArrayEquals(new float[]{0.5f, 0.25f}, p.computes.get(0).relative);
        assertEquals("composite_b", p.computes.get(1).name);
        assertArrayEquals(new int[]{8, 5, 1}, p.computes.get(1).groups);
        assertTrue(c.get(1).sources.isEmpty());
        assertArrayEquals(new float[]{1, 1}, c.get(1).computes.get(0).relative);
        assertEquals(2, c.get(1).computes.get(0).indirectBuffer);
        assertEquals(16, c.get(1).computes.get(0).indirectOffset);
        assertTrue(i.passes.get("deferred").isEmpty());
        assertEquals("mixed", i.particles);
        assertTrue(i.passes.get("final").get(0).sources.containsKey(Stage.VERTEX)); // the usual one stands in
    }

    @Test
    void buffersShadowsAndValuesFromMacros() throws Exception {
        PackInfo i = read(null, "final.vsh", V, "final.fsh", "#define SHADOW_DIST 96 // [64 96 128]\n#define HALF 0.5 // [0.25 0.5]\n/*\nconst int colortex4Format = RGBA16F;\nconst int gnormalFormat = R11F_G11F_B10F;\n*/\nconst bool colortex4Clear = false;\nconst vec4 colortex2ClearColor = vec4(1.0, 0.5, 0.0, 1.0);\n"
                        + "const int shadowMapResolution = 3072;\nconst float shadowDistance = SHADOW_DIST;\nconst bool shadowHardwareFiltering1 = true;\nconst float sunPathRotation = -35.0;\nuniform sampler2D colortex4;\nuniform sampler2DShadow shadowtex1;\nuniform sampler2D shadowcolor1;\nvoid main() {}\n",
                "shadow.vsh", V, "shadow.fsh", "void main() {}\n",
                "shaders.properties", "size.buffer.colortex4=HALF HALF\nsize.buffer.gnormal=256 128\nshadowEntities=false\nshadowPlayer=true\nclouds=off\nweather=false true\nparticles.ordering=after\noldHandLight=false\n");
        assertEquals("RGBA16F", i.targets[4].format);
        assertFalse(i.targets[4].clear);
        assertEquals(0.5f, i.targets[4].width);
        assertFalse(i.targets[4].absolute);
        assertEquals("R11F_G11F_B10F", i.targets[2].format);
        assertArrayEquals(new float[]{1, 0.5f, 0, 1}, i.targets[2].clearColor);
        assertTrue(i.targets[2].absolute);
        assertTrue(i.shadow.on && i.shadow.compare[1] && !i.shadow.compare[0] && i.shadow.depthRead[1] && i.shadow.colors[1].used && !i.shadow.colors[0].used);
        assertEquals(3072, i.shadow.resolution);
        assertEquals(96f, i.shadow.distance);
        assertEquals(-35f, i.sunPathRotation);
        assertTrue(!i.shadow.entities && i.shadow.player && i.shadow.blockEntities && i.shadow.lightBlockEntities);
        assertEquals("off", i.clouds);
        assertTrue(!i.weather && i.weatherParticles && !i.oldHandLight);
        assertEquals("after", i.particles);
    }

    @Test
    void shadowMapsWithoutAProgramAndPacksThatReadNone() throws Exception {
        PackInfo reads = read(null, "final.vsh", V, "final.fsh", "uniform sampler2D shadowtex0;\nvoid main() {}\n");
        assertTrue(reads.shadow.on);
        assertTrue(reads.geometry.get("shadow_solid").sources.get(Stage.FRAGMENT).contains("discard"));
        PackInfo none = read(null, "final.vsh", V, "final.fsh", "void main() {}\n", "shadow.vsh", V, "shadow.fsh", "uniform sampler2D shadowtex0;\nvoid main() {}\n");
        assertFalse(none.shadow.on);
        assertTrue(read(null, "shadow.vsh", V, "shadow.fsh", "void main() {}\n", "shaders.properties", "shadow.enabled=true\n").shadow.on);
        assertFalse(read(null, "final.vsh", V, "final.fsh", "uniform sampler2D shadowtex0;\nvoid main() {}\n", "shaders.properties", "shadow.enabled=false\n").shadow.on);
    }

    @Test
    void texturesImagesAndStorage() throws Exception {
        PackInfo i = read(null, "final.vsh", V, "final.fsh", "#define SIDE 32 // [32 64]\nvoid main() {}\n", "tex/a.png", "PNG", "tex/a.png.mcmeta", "{\"texture\": {\"blur\": true, \"clamp\": false}}", "tex/lut.bin", "0123456789012345678901234567890123456789",
                "shaders.properties", "texture.composite.gaux1=tex/a.png\ncustomTexture.lut=/tex/lut.bin TEXTURE_3D RGB8 2 3 2 RGB UNSIGNED_BYTE\ntexture.noise=tex/a.png\ncustomTexture.light=minecraft:dynamic/lightmap_1\n"
                        + "image.voxels=voxelSampler red_integer r32ui unsigned_int true false SIDE 16 SIDE\nimage.half=none rgba rgba16f half_float false true 0.5 0.5\nbufferObject.0=128\nbufferObject.1=16 true 0.5 1.0\nbufferObject.2=0\nbufferObject.3=64 tex/lut.bin\n");
        Map<String, PackInfo.Texture> t = new HashMap<>();
        for (PackInfo.Texture x : i.textures) t.put(x.name, x);
        assertTrue(t.get("gaux1").blur && !t.get("gaux1").clamp && !t.get("gaux1").raw);
        assertEquals("composite", t.get("gaux1").stage);
        assertTrue(t.get("lut").raw && t.get("lut").blur && t.get("lut").clamp);
        assertEquals(3, t.get("lut").height);
        assertEquals(2, t.get("lut").depth);
        assertEquals("minecraft:dynamic/lightmap_1", t.get("light").resource);
        assertEquals(1, i.textures.stream().filter(x -> x.name.equals("noisetex")).count());
        assertEquals(32f, i.images.get(0).z);
        assertTrue(i.images.get(0).clear && !i.images.get(0).relative && i.images.get(1).relative);
        assertNull(i.images.get(1).sampler);
        assertEquals(3, i.buffers.size());
        assertTrue(i.buffers.get(1).relative);
        assertEquals(40, i.buffers.get(2).content.length);
    }

    @Test
    void aProfileSwitchesProgramsOff() throws Exception {
        String[] files = {"final.fsh", "#define BLOOM 1 // [0 1]\nvoid main() {}\n", "final.vsh", V, "composite2.vsh", V, "composite2.fsh", "void main() {}\n", "shaders.properties", "profile.LOW=BLOOM:0 !program.composite2\nprofile.HIGH=BLOOM:1\n"};
        assertEquals(1, read(null, files).passes.get("composite").size());
        assertEquals(0, read("BLOOM=0\n", files).passes.get("composite").size());
    }

    @Test
    void featureFlagsBecomeMacros() throws Exception {
        ShaderPack p = ShaderPack.load(new PackSource.Memory("test", Map.of("shaders/final.fsh", "void main() {}\n", "shaders/shaders.properties",
                "iris.features.optional=SSBO NOT_A_THING\niris.features.required=CUSTOM_IMAGES ALSO_NOT\n#ifdef IRIS_FEATURE_SSBO\nclouds=off\n#endif\n")), ShaderPack.standardMacros(460, 460, "", "", Set.of()), null);
        assertEquals("off", p.props.get("clouds"));
        assertTrue(p.standard().containsKey("IRIS_FEATURE_CUSTOM_IMAGES") && !p.standard().containsKey("IRIS_FEATURE_NOT_A_THING"));
        assertEquals(List.of("ALSO_NOT"), PackFlags.missing(p));
    }

    /** On a computer without compute programs: which packs have to be refused, and which only lose something. */
    @Test
    void packsThatCannotDoWithoutCompute() throws Exception {
        String csh = "layout(local_size_x = 1) in;\nvoid main() {}\n", fsh = "#define SKY // light of the sky\n#ifdef SKY\n#endif\nvoid main() {}\n";
        assertTrue(needsCompute("final.fsh", fsh, "shaders.properties", "iris.features.required=SSBO\n"));
        assertTrue(needsCompute("final.fsh", fsh, "deferred2_a.csh", csh));
        assertFalse(needsCompute("final.fsh", fsh, "shadowcomp.csh", csh, "setup1.csh", csh, "shaders.properties", "iris.features.optional=SSBO CUSTOM_IMAGES\n"));
        assertFalse(needsCompute("final.fsh", fsh, "deferred2_a.csh", csh, "shaders.properties", "program.deferred2_a.enabled=false\n"));
        assertFalse(needsCompute("final.fsh", fsh, "lib/deferred.csh", csh));
    }

    private static boolean needsCompute(String... files) throws Exception {
        Map<String, String> m = new HashMap<>();
        for (int i = 0; i < files.length; i += 2) m.put("shaders/" + files[i], files[i + 1]);
        return PackFlags.needsCompute(ShaderPack.load(new PackSource.Memory("test", m), ShaderPack.standardMacros(410, 410, "", "", Set.of()), null), "shaders");
    }
}
