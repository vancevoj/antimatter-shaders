package rip.antimatter.shaders.render;

import rip.antimatter.shaders.pack.PackSource;
import rip.antimatter.shaders.pack.ShaderPack;
import rip.antimatter.api.ShaderBridge;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** The extended attributes a compact pack stream keeps: what the terrain and shadow programs declare in live code. */
class PackVertexMaskTest {
    private static ShaderPack pack(Map<String, String> files) throws Exception {
        return ShaderPack.load(new PackSource.Memory("t", files), ShaderPack.standardMacros(450, 450, "Mesa", "llvmpipe", java.util.Set.of()), null);
    }

    /** Sildur's Vibrant 2.03 in short: terrain through gbuffers_textured, water and shadow with fewer attributes. */
    private static Map<String, String> sildurLike() {
        Map<String, String> f = new LinkedHashMap<>();
        f.put("shaders/gbuffers_textured.vsh", "attribute vec4 mc_Entity;\nattribute vec4 mc_midTexCoord;\n#ifdef TANGENTS\n#endif\n"
                + "attribute vec4 at_tangent; //xyz = tangent vector\nvoid main(){}\n");
        f.put("shaders/gbuffers_textured.fsh", "void main(){}");
        f.put("shaders/gbuffers_water.vsh", "attribute vec4 mc_Entity;\nattribute vec4 at_tangent;\nvoid main(){}\n");
        f.put("shaders/gbuffers_water.fsh", "void main(){}");
        f.put("shaders/shadow.vsh", "attribute vec4 mc_Entity;\nvoid main(){}\n");
        f.put("shaders/shadow.fsh", "void main(){}");
        f.put("shaders/composite.vsh", "attribute vec4 at_midBlock;\nvoid main(){}\n"); // not a terrain program
        f.put("shaders/composite.fsh", "void main(){}");
        f.put("shaders/shaders.properties", "oldLighting=false\n");
        return f;
    }

    @Test
    void sildurLikePackKeepsMeanUvTangentAndColour() throws Exception {
        ShaderPack p = pack(sildurLike());
        assertEquals(ShaderBridge.ATTR_MID_TEX | ShaderBridge.ATTR_TANGENT | ShaderBridge.ATTR_COLOR, Pipeline.extMask(p, "shaders", false));
        // layer moves read at_midBlock
        assertEquals(ShaderBridge.ATTR_MID_TEX | ShaderBridge.ATTR_TANGENT | ShaderBridge.ATTR_COLOR | ShaderBridge.ATTR_MID_BLOCK,
                Pipeline.extMask(p, "shaders", true));
    }

    @Test
    void eachLayerKeepsWhatItsOwnProgramsDeclare() throws Exception {
        ShaderPack p = pack(sildurLike());
        int[] m = Pipeline.extMasks(p, "shaders", false);
        int opaque = ShaderBridge.ATTR_MID_TEX | ShaderBridge.ATTR_TANGENT | ShaderBridge.ATTR_COLOR;
        assertEquals(opaque, m[ShaderBridge.LAYER_SOLID]);
        assertEquals(opaque, m[ShaderBridge.LAYER_CUTOUT_MIPPED]);
        assertEquals(opaque, m[ShaderBridge.LAYER_CUTOUT]);
        // gbuffers_water and the shadow program: no mean UV
        assertEquals(ShaderBridge.ATTR_TANGENT | ShaderBridge.ATTR_COLOR, m[ShaderBridge.LAYER_TRANSLUCENT]);
        ShaderBridge.TerrainVertex tv = new ShaderBridge.TerrainVertex(new int[0], null, ShaderBridge.layered(m));
        assertEquals(opaque, tv.layerAttributes(0)); // tripwire and other layers: the union
        assertEquals(ShaderBridge.ATTR_TANGENT | ShaderBridge.ATTR_COLOR, tv.layerAttributes(ShaderBridge.LAYER_TRANSLUCENT));
        // a shadow program of its own for the opaque layers adds to them only
        Map<String, String> f = sildurLike();
        f.put("shaders/shadow_solid.vsh", "attribute vec4 at_midBlock;\nvoid main(){}\n");
        f.put("shaders/shadow_solid.fsh", "void main(){}");
        int[] own = Pipeline.extMasks(pack(f), "shaders", false);
        assertEquals(opaque | ShaderBridge.ATTR_MID_BLOCK, own[ShaderBridge.LAYER_SOLID]);
        assertEquals(opaque, own[ShaderBridge.LAYER_CUTOUT]);
        assertEquals(Pipeline.layerCode("translucent"), ShaderBridge.LAYER_TRANSLUCENT);
        assertEquals(0, Pipeline.layerCode("tripwire"));
    }

    @Test
    void declarationsBehindAFalseBranchAreNotKept() throws Exception {
        Map<String, String> f = sildurLike();
        f.put("shaders/gbuffers_textured.vsh", "attribute vec4 mc_Entity;\n#ifdef NOPE\nattribute vec4 mc_midTexCoord;\n#endif\nvoid main(){}\n");
        f.put("shaders/gbuffers_water.vsh", "attribute vec4 mc_Entity;\nvoid main(){}\n");
        assertEquals(ShaderBridge.ATTR_COLOR, Pipeline.extMask(pack(f), "shaders", false));
    }

    @Test
    void vanillaColourNeedsNoPackColour() throws Exception {
        Map<String, String> f = sildurLike();
        f.put("shaders/shaders.properties", "oldLighting=true\n");
        assertEquals(ShaderBridge.ATTR_MID_TEX | ShaderBridge.ATTR_TANGENT, Pipeline.extMask(pack(f), "shaders", false));
        // separateAo or an ambient occlusion level make the translation read the pack's colour
        f.put("shaders/shaders.properties", "oldLighting=true\nseparateAo=true\n");
        assertEquals(ShaderBridge.ATTR_MID_TEX | ShaderBridge.ATTR_TANGENT | ShaderBridge.ATTR_COLOR, Pipeline.extMask(pack(f), "shaders", false));
        f.put("shaders/shaders.properties", "oldLighting=true\n");
        f.put("shaders/gbuffers_water.fsh", "const float ambientOcclusionLevel = 0.5;\nvoid main(){}");
        assertEquals(ShaderBridge.ATTR_MID_TEX | ShaderBridge.ATTR_TANGENT | ShaderBridge.ATTR_COLOR, Pipeline.extMask(pack(f), "shaders", false));
    }

    @Test
    void packedAndAttributesGoThroughTheCoreOnlyWhenItHasThem() {
        // this core has compact pack vertices (the debug switch is not set in tests)
        assertEquals(true, Pipeline.packCompact());
        assertEquals(false, Pipeline.packed(null));
        ShaderBridge.TerrainVertex full = new ShaderBridge.TerrainVertex(new int[0], null);
        assertEquals(false, Pipeline.packed(full));
        assertEquals(ShaderBridge.FULL, Pipeline.attributes(full));
        int[] m = {0, ShaderBridge.ATTR_MID_TEX, 0, 0, ShaderBridge.ATTR_COLOR};
        ShaderBridge.TerrainVertex packed = new ShaderBridge.TerrainVertex(new int[0], null, ShaderBridge.layered(m));
        assertEquals(true, Pipeline.packed(packed));
        assertEquals(ShaderBridge.layered(m), Pipeline.attributes(packed));
    }
}
