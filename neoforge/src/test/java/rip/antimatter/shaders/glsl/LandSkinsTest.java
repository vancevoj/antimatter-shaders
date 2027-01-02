package rip.antimatter.shaders.glsl;

import org.junit.jupiter.api.Test;
import rip.antimatter.shaders.pack.BuiltIn;
import rip.antimatter.shaders.pack.PackSource;
import rip.antimatter.shaders.pack.ShaderPack;

import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The pictures of blocks over a pack's own colours of distant land ({@link LandSkins}). */
class LandSkinsTest {
    private static final LandSkins.Names N = new LandSkins.Names("am_dhPos", "am_dhData", "am_dhUv", "Position", "ModelViewMat", "ProjMat", "gl_VertexID");
    private static final String VERTEX = "#version 120\nvarying vec4 tint;\nvoid main() {\n    tint = gl_Color;\n    gl_Position = ftransform();\n}\n";
    private static final String FRAGMENT = "#version 120\nvarying vec4 tint;\nvoid main() {\n    vec3 n = normalize(dFdx(vec3(1.0)));\n    gl_FragData[0] = tint * n.x;\n}\n";

    @Test
    void thePackReadsTheColourWithThePicture() {
        LandSkins.Both b = LandSkins.lay(VERTEX, FRAGMENT, N);
        assertTrue(b.vertex().contains("amLandCorner();"));
        assertTrue(b.fragment().contains("gl_FragData[0] = amLandTint * n.x;"));
        assertEquals(1, b.fragment().split("amLandBegin\\(\\);", -1).length - 1);
    }

    /** A pixel that is given up at the start leaves its neighbours without a direction: dark seams on every real chunk far away. */
    @Test
    void nothingIsGivenUpBeforeThePackIsDone() {
        LandSkins.Both b = LandSkins.lay(VERTEX, FRAGMENT, N);
        assertFalse(b.fragment().contains("discard"));
        assertTrue(b.fragment().contains(LandSkins.GONE));
    }

    /** With conditions in the text a colour may be declared twice. What is added counts once. */
    @Test
    void twoDeclarations() {
        String two = FRAGMENT.replace("varying vec4 tint;\n", "#ifdef A\nvarying vec4 tint;\n#else\nin vec4 tint;\n#endif\n");
        LandSkins.Both b = LandSkins.lay(VERTEX, two, N);
        assertEquals(2, b.fragment().split("#ifndef AM_LAND_TINT", -1).length - 1);
    }

    @Test
    void aPackThatHandsItOnInAnotherWay() {
        assertNull(LandSkins.lay(VERTEX.replace("tint = gl_Color", "tint = shaded(gl_Color)"), FRAGMENT, N));
    }

    /** A name of a picture nobody knows means the block's own one in the programs of a pack, and that is white for distant land. Ours must come out as they went in. */
    @Test
    void ourPacksReadBothPictures() throws Exception {
        for (String name : List.of("Antimatter Cinema", "Antimatter Vivid")) try (PackSource src = BuiltIn.open(Path.of("nowhere"), name)) {
            ShaderPack pack = ShaderPack.load(src, ShaderPack.standardMacros(460, 460, "", "", Set.of()), "");
            for (String role : List.of("gbuffers_terrain_solid", "gbuffers_water")) {
                ShaderPack.Program p = pack.resolve(pack.folderFor("minecraft:overworld"), role);
                LandSkins.Both b = LandSkins.lay(p.vsh(), p.fsh(), N);
                Translator.Target t = new Translator.Target();
                t.kind = Translator.Kind.GBUFFERS;
                t.dh = t.farBlocks = t.landSkins = true;
                t.worldTextures = Set.of();
                t.macros = pack.standard();
                Translator.Result r = Translator.translate(b.vertex(), null, b.fragment(), new int[]{0}, t);
                assertTrue(r.samplers.keySet().containsAll(List.of(LandSkins.SAMPLER, LandSkins.ATLAS)), name + " " + role + " " + r.samplers.keySet());
                assertTrue(r.fsh.contains("if (" + LandSkins.GONE + ") discard;"));
                assertTrue(r.vsh.contains("am_dhUv;"));
            }
        }
    }
}
