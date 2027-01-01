package rip.antimatter.shaders.pack;

import rip.antimatter.shaders.glsl.Stage;
import rip.antimatter.shaders.uniform.Uniforms;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class NativePackTest {
    private static final String MANIFEST = """
        {
          "antimatter":1, "levels":["low","medium","high"],
          "material":"surface.glsl","sky":"sky.glsl",
          "define":{"VIVID":1,"SOFTNESS":0.54,"EXPOSURE":1.0},
          "blocks":{"7":["minecraft:snow"]},
          "shadow":{"level":"medium","resolution":1024,"distance":64},
          "frame":{"file":"frame.glsl","size":[4,4]},
          "passes":[{"name":"finish","fragment":"finish.glsl","in":["color","depth","material"],"out":"screen"}]
        }
        """;
    private static final String VERTEX = "#version 120\nvoid main(){ gl_Position=ftransform(); }\n";
    private static final String FRAGMENT = "#version 120\nvoid main(){ gl_FragData[0]=vec4(1.0); }\n";
    private static final Map<String,String> MACROS = ShaderPack.standardMacros(460, 460, "", "", Set.of());

    static PackSource pack(String text) {
        return new PackSource.Memory("trial.zip", Map.of(
                "shaders/antimatter.json", text,
                "shaders/surface.glsl", "vec4 shade(AmSurface s){ return s.albedo; }\n",
                "shaders/sky.glsl", "vec4 sky(vec3 d){ return vec4(d,1.0); }\n",
                "shaders/frame.glsl", "vec4 frameValue(ivec2 p){ return vec4(0.0); }\n",
                "shaders/finish.glsl", "vec4 run(){ return AM_LOAD(color) + 0.01*AM_LOAD(material); }\n",
                "shaders/final.vsh", VERTEX,
                "shaders/final.fsh", FRAGMENT));
    }

    @Test
    void manifestWinsAndCannotSilentlyFallBack() throws Exception {
        ShaderPack p = ShaderPack.load(pack(MANIFEST), MACROS, "SOFTNESS=0.96\nQUALITY=wrong\nEXPOSURE=1.1\n");
        String folder = p.folderFor("minecraft:overworld");
        assertTrue(p.has(folder, "dh_terrain"));
        PackInfo info = PackInfo.read(p, folder);
        assertSame(info.geometry.get("gbuffers_terrain"), info.geometry.get("dh_terrain"));
        assertSame(info.geometry.get("gbuffers_water"), info.geometry.get("dh_water"));
        assertEquals(7, IdMap.load(p, "block").entries.getFirst().id());
        assertTrue(info.shadow.on);
        assertTrue(info.shadow.entities && info.shadow.blockEntities, "what moves casts on the usual level too");
        assertTrue(info.shadow.most > 0, "but not without a limit");
        assertEquals(Integer.toString(info.shadow.most), p.props.get("shadow.casters")); // 1.21.1 reads it there
        assertEquals("medium", p.options.value("QUALITY"));
        assertFalse(p.options.all.containsKey("SOFTNESS"));
        assertEquals("EXPOSURE=1.1\n", p.options.save());
        assertEquals(0.4f, p.custom.getFirst().expr().eval(null)[2]);
        assertNotEquals(FRAGMENT, info.passes.get("final").getFirst().sources.get(Stage.FRAGMENT));
        assertNotNull(new Uniforms(p, null).find("nativeShadowMatrix"));
        assertNull(new Uniforms(p, null).find("nativeLightGrid"));
        assertThrows(IOException.class, () -> ShaderPack.load(pack("{bad"), MACROS, null));
        assertThrows(IOException.class, () -> ShaderPack.load(pack("{\"antimatter\":99}"), MACROS, null));
    }

    @Test
    void ordinaryPackKeepsOptionsPropertiesAndFinalPass() throws Exception {
        var ordinary = new PackSource.Memory("trial.zip", Map.of(
                "shaders/gbuffers_terrain.vsh", VERTEX, "shaders/gbuffers_terrain.fsh", FRAGMENT,
                "shaders/final.vsh", VERTEX, "shaders/final.fsh", FRAGMENT,
                "shaders/block.properties", "block.3=minecraft:glass\n",
                "shaders/shaders.properties", "clouds=off\n"));
        for (PackSource source : new PackSource[]{ordinary, pack(MANIFEST), ordinary}) {
            ShaderPack p = ShaderPack.load(source, MACROS, null);
            PackInfo info = PackInfo.read(p, p.folderFor("minecraft:overworld"));
            assertNotNull(info.geometry.get("gbuffers_terrain"));
            assertEquals(1, info.passes.get("final").size());
            if (source == ordinary) {
                assertEquals(0, info.shadow.most);
                assertNull(new Uniforms(p, null).find("nativeShadowMatrix"));
                assertEquals("off", info.clouds);
                assertEquals(3, IdMap.load(p, "block").entries.getFirst().id());
                assertFalse(p.options.all.containsKey("QUALITY"));
            }
        }
    }

    @Test
    void rebuildingAndDimensionChangesKeepTheRightPasses() throws Exception {
        PackSource source = pack(MANIFEST);
        ShaderPack p = ShaderPack.load(source, MACROS, null);
        p.shadowLimit = new ShadowLimit("manual", 50, 40, "test");
        assertSame(p, SmallPicture.of(p, source, MACROS, "", "minecraft:overworld"));
        assertTrue(p.joins);
        assertEquals("", SmallPicture.mixes(p));
        String world = p.folderFor("minecraft:overworld");
        PackInfo day = PackInfo.read(p, world);
        assertEquals(512, day.shadow.resolution);
        assertEquals(40f, day.shadow.distance);
        assertEquals(1, p.passes(world, "prepare").size());
        assertArrayEquals(new int[]{0, 2}, ShaderPack.drawBuffers(p.live(p.program(world, "gbuffers_water").fsh())));
        PackInfo cavern = PackInfo.read(p, p.folderFor("minecraft:the_nether"));
        assertFalse(cavern.shadow.on);
        assertFalse(cavern.geometry.containsKey("gbuffers_skybasic"));
        assertTrue(PackInfo.read(p, world).shadow.on);
    }
}
