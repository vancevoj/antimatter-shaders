package rip.antimatter.shaders.glsl;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TranslatorTest {
    private static final String VSH = """
            #version 120
            attribute vec4 mc_Entity;
            varying vec2 texcoord;
            varying vec4 color;
            void main() {
                gl_Position = ftransform();
                texcoord = (gl_TextureMatrix[0] * gl_MultiTexCoord0).xy;
                color = gl_Color;
                if (mc_Entity.x == 10001.0) color.r = 1.0;
            }
            """;
    private static final String FSH = """
            #version 120
            uniform sampler2D gtexture;
            uniform sampler2D lightmap;
            uniform sampler2D noisetex;
            varying vec2 texcoord;
            varying vec4 color;
            void main() {
                vec4 texture = texture2D(gtexture, texcoord) * color;
                /* DRAWBUFFERS:02 */
                gl_FragData[0] = texture;
                gl_FragData[1] = texture2D(lightmap, vec2(0.5)) + texture2D(noisetex, texcoord);
            }
            """;

    @Test
    void markOnlyLiveShadowFragmentsBeforePackCodeCanDiscardThem() {
        var target = new Translator.Target();
        target.kind = Translator.Kind.SHADOW;
        target.maxGlsl = 330;
        String marker = "void amMarkShadow() {}";
        var regular = Translator.translate(VSH, null, FSH, new int[]{0, 2}, target);
        assertFalse(regular.fsh.contains("amMarkShadow"));
        target.shadowMark = marker;
        var tiled = Translator.translate(VSH, null, FSH, new int[]{0, 2}, target);
        assertEquals(regular.vsh, tiled.vsh);
        assertTrue(tiled.fsh.startsWith("#version 330 core\n#extension GL_ARB_shader_storage_buffer_object : require"));
        assertTrue(tiled.fsh.contains(marker + "\nvoid main() {\n    amMarkShadow();"));
        assertEquals(regular.samplers, tiled.samplers);
        assertEquals(regular.outputs, tiled.outputs);
    }

    /** Every line keeps its number, and no run of empty lines is left that another mod's search would walk through again and again. */
    /** Bliss 3.0.0 declares centerDepthSmooth in two files, and NVIDIA's driver refuses the second one. */
    @Test
    void aUniformIsDeclaredOnce() {
        var target = new Translator.Target();
        target.kind = Translator.Kind.COMPOSITE;
        target.maxGlsl = 330;
        var r = Translator.translate("#version 120\nvoid main() { gl_Position = ftransform(); }", null,
                "#version 120\nuniform float centerDepthSmooth;\nuniform vec3 a, b;\n#ifdef NOT_SET\nuniform float c;\n#endif\nuniform float centerDepthSmooth;\nuniform vec3 b;\nuniform float c;\n"
                        + "void main() { gl_FragData[0] = vec4(a + b, centerDepthSmooth + c); }", null, target);
        assertEquals(1, r.fsh.split("uniform float centerDepthSmooth;", -1).length - 1, r.fsh);
        assertEquals(1, r.fsh.split("uniform vec3 a, b;", -1).length - 1);
        assertFalse(r.fsh.contains("uniform vec3 b;"));
        assertTrue(r.fsh.contains("uniform float c;"));
    }

    /** As Bliss 3.0.0 hands its weather on. The old word stayed in the program, and no driver took it. */
    @Test
    void aStructureIsHandedOn() {
        String both = "flat varying struct Weather {\n  vec2 low;\n  float high;\n} weather;\n";
        var target = new Translator.Target();
        target.kind = Translator.Kind.COMPOSITE;
        target.maxGlsl = 330;
        var r = Translator.translate("#version 120\n" + both + "void main() { gl_Position = ftransform(); weather.high = 1.0; }", null,
                "#version 120\n" + both + "void main() { gl_FragData[0] = vec4(weather.low, weather.high, 1.0); }", null, target);
        assertTrue(r.vsh.contains("struct Weather {") && r.vsh.contains("}; flat out Weather weather;"), r.vsh);
        assertTrue(r.fsh.contains("struct Weather {") && r.fsh.contains("}; flat in Weather weather;"), r.fsh);
        assertFalse(r.vsh.contains("varying") || r.fsh.contains("varying"));
    }

    @Test
    void longGapsBecomeLineNumbers() {
        StringBuilder in = new StringBuilder("#define A(x) \\\n  (x)\n");
        java.util.Map<String, Integer> where = new java.util.HashMap<>();
        int line = 3;
        for (int k = 0; k < 40; k++) {
            int gap = k * k;
            for (int i = 0; i < gap; i++) in.append(i % 3 == 0 ? "  \t\n" : "\n");
            line += gap;
            in.append("float v").append(k).append(";\n");
            where.put("float v" + k + ";", line++);
        }
        StringBuilder out = new StringBuilder();
        Translator.gaps(out, in.toString());
        int at = 1, empty = 0, found = 0;
        for (String l : out.toString().split("\n")) {
            empty = l.isBlank() ? empty + 1 : 0;
            assertTrue(empty <= 3);
            if (l.startsWith("#line ")) {
                at = Integer.parseInt(l.substring(6));
                continue;
            }
            if (where.containsKey(l)) {
                assertEquals(where.get(l), at, l);
                found++;
            }
            at++;
        }
        assertEquals(40, found);
        for (String s : new String[]{"", "\n", "a", "a\n", "a\n\n\n\nb", "\n\n\na\n"}) {
            StringBuilder same = new StringBuilder();
            Translator.gaps(same, s);
            assertEquals(s, same.toString());
        }
    }

    @Test
    void distanceAliasDoesNotEnablePackDepthOrChangeFar() {
        String fog = """
                uniform float far;
                #ifndef DISTANT_HORIZONS
                float reach = far;
                #else
                float reach = float(dhRenderDistance);
                #endif
                void main() { gl_FragColor = vec4(reach, far, 0., 1.); }
                """;
        var target = new Translator.Target();
        String shared = Translator.translate(VSH, null, fog, new int[]{0}, target).fsh;
        assertTrue(shared.contains("uniform float am_DhViewRange;"));
        assertTrue(shared.contains("float reach = am_DhViewRange;"));
        assertTrue(shared.contains("vec4(reach, far,"));
        assertFalse(shared.contains("#define DISTANT_HORIZONS"));
        String other = fog.replace("float reach = float", "float unrelated = float");
        assertFalse(Translator.translate(VSH, null, other, new int[]{0}, target).fsh.contains("am_DhViewRange"));
        target.macros = java.util.Map.of("DISTANT_HORIZONS", "");
        assertFalse(Translator.translate(VSH, null, fog, new int[]{0}, target).fsh.contains("am_DhViewRange"));
    }

    @Test
    void optionalShaftCorrectionNeedsItsOwnCompleteGuard() {
        String effect = """
                #ifdef DISTANT_HORIZONS
                   #ifdef OVERWORLD
                     volumetricLight *= (dhProjectionInverse * texelFetch(dhDepthTex, q, 0)).x;
                   #endif
                #endif
                return volumetricLight;
                """;
        String patched = Translator.lightDepth(effect);
        assertTrue(patched.contains("am_DhLightInverse"));
        assertTrue(patched.contains("textureSize(am_DhLightDepth"));
        assertTrue(patched.contains("#ifdef OVERWORLD"));
        assertTrue(patched.contains("return volumetricLight;"));
        for (String bad : List.of(effect.replace("dhDepthTex", "dhDepthTex1"),
                effect.replace("OVERWORLD", "OVERWORLD\n#else\n#endif"),
                effect.replace("return volumetricLight", "return color"))) {
            assertEquals(bad, Translator.lightDepth(bad));
        }
    }

    private static int count(String s, String needle) {
        int n = 0;
        for (int i = s.indexOf(needle); i >= 0; i = s.indexOf(needle, i + 1)) {
            n++;
        }
        return n;
    }

    @Test
    void legacyTerrainProgram() {
        Translator.Target t = new Translator.Target();
        t.terrain = true;
        t.attributes = Set.of("Position", "Color", "UV0", "UV2", "Normal");
        t.alphaRef = 0.1f;
        Translator.Result r = Translator.translate(VSH, null, FSH, new int[]{0, 2}, t);
        assertTrue(r.vsh.startsWith("#version 330 core\n"));
        // exactly one plain ChunkOffset declaration, the line Antimatter's terrain store patches
        assertEquals(1, count(r.vsh, "uniform vec3 ChunkOffset;"));
        assertFalse(r.vsh.contains("attribute "));
        assertFalse(r.vsh.contains("varying "));
        assertTrue(r.vsh.contains("out vec2 texcoord;"));
        assertTrue(r.vsh.contains("vec4 mc_Entity = vec4(0);"), r.vsh); // a global with a first value, set in main
        assertTrue(r.vsh.contains("void am_main()"));
        assertFalse(r.fsh.contains("texture2D"));
        assertFalse(r.fsh.contains("gl_FragData"));
        assertTrue(r.fsh.contains("out vec4 am_FragData[2]"));
        assertTrue(r.fsh.contains("texture(Sampler0, texcoord)"), r.fsh);
        assertTrue(r.fsh.contains("vec4 am_texture_ ="), r.fsh); // the local named texture no longer hides texture()
        assertTrue(r.fsh.contains("discard"));
        assertEquals(2, r.outputs);
        assertTrue(r.vanillaSamplers.contains("Sampler0") && r.vanillaSamplers.contains("Sampler2"));
        assertEquals(Set.of("noisetex"), r.samplers.keySet());
    }

    @Test
    void modernOutputsGetLocations() {
        String fsh = """
                #version 330 compatibility
                /* RENDERTARGETS: 3,4 */
                out vec4 outColor1;
                out vec4 outColor0;
                void main() { outColor0 = vec4(1.0); outColor1 = vec4(0.0); }
                """;
        String vsh = "#version 330 compatibility\nin vec3 vaPosition;\nuniform mat4 modelViewMatrix;\nuniform mat4 projectionMatrix;\n"
                + "void main() { gl_Position = projectionMatrix * modelViewMatrix * vec4(vaPosition, 1.0); }\n";
        Translator.Target t = new Translator.Target();
        t.kind = Translator.Kind.COMPOSITE;
        t.attributes = Set.of("Position", "UV0");
        Translator.Result r = Translator.translate(vsh, null, fsh, new int[]{3, 4}, t);
        assertTrue(r.fsh.contains("layout(location = 1) out vec4 outColor1;"), r.fsh);
        assertTrue(r.fsh.contains("layout(location = 0) out vec4 outColor0;"), r.fsh);
        assertTrue(r.vsh.contains("ProjMat * ModelViewMat * vec4(Position, 1.0)"), r.vsh);
        assertEquals(1, count(r.vsh, "uniform mat4 ModelViewMat;"));
    }

    private static final String ENTITY_FSH = """
            #version 120
            uniform sampler2D gtexture;
            uniform vec4 entityColor;
            uniform int entityId;
            varying vec2 texcoord;
            varying vec4 color;
            void main() {
                vec4 albedo = texture2D(gtexture, texcoord) * color;
                albedo.rgb = mix(albedo.rgb, entityColor.rgb, entityColor.a);
                if (entityId == 10101) albedo.r = 1.0;
                gl_FragData[0] = albedo;
            }
            """;

    @Test
    void entityProgramGetsOverlayColorAlphaUniformAndModulatedColor() {
        Translator.Target t = new Translator.Target();
        t.attributes = Set.of("Position", "Color", "UV0", "UV1", "UV2", "Normal");
        t.alphaUniform = true;
        t.overlay = true;
        t.modulate = true;
        Translator.Result r = Translator.translate(VSH, null, ENTITY_FSH, null, t);
        // entityColor: a flat varying computed from UV1 (vanilla's overlay), no uniform left
        assertFalse(r.fsh.contains("uniform vec4 entityColor"), r.fsh);
        assertTrue(r.fsh.contains("flat in vec4 am_EntityColor;"), r.fsh);
        assertTrue(r.vsh.contains("flat out vec4 am_EntityColor;"), r.vsh);
        assertTrue(r.vsh.contains("am_EntityColor = am_overlay(UV1);"), r.vsh);
        assertTrue(r.vsh.contains("in ivec2 UV1;"), r.vsh);
        // the alpha test reads the per-draw reference
        assertTrue(r.fsh.contains("uniform float am_AlphaRef;"), r.fsh);
        assertTrue(r.fsh.contains(".a < am_AlphaRef) discard;"), r.fsh);
        // gl_Color is the vertex color times ColorModulator
        assertTrue(r.vsh.contains("#define am_VColor (Color * ColorModulator)"), r.vsh);
        assertTrue(r.vanillaUniforms.contains("ColorModulator"), r.vanillaUniforms.toString());
        // entityId stays a plain uniform (set per draw)
        assertTrue(r.fsh.contains("uniform int entityId"), r.fsh);
    }

    @Test
    void overlayNeedsUv1AndNoGeometryStage() {
        Translator.Target t = new Translator.Target();
        t.attributes = Set.of("Position", "Color", "UV0", "UV1", "UV2", "Normal");
        t.overlay = true;
        Translator.Result r = Translator.translate(VSH, "#version 150\nlayout(triangles) in; layout(triangle_strip, max_vertices = 3) out;\nvoid main() {}\n", ENTITY_FSH, null, t);
        assertTrue(r.fsh.contains("uniform vec4 entityColor"), r.fsh);
        assertFalse(r.fsh.contains("am_EntityColor"), r.fsh);
    }

    @Test
    void extendedTerrainAttributes() {
        Translator.Target t = new Translator.Target();
        t.terrain = true;
        t.extended = true;
        t.attributes = Set.of("Position", "Color", "UV0", "UV2", "Normal");
        String vsh = """
                #version 120
                attribute vec4 mc_Entity;
                attribute vec2 mc_midTexCoord;
                attribute vec3 at_midBlock;
                varying vec4 color;
                void main() {
                    gl_Position = ftransform();
                    color = gl_Color * vec4(mc_Entity.x, mc_midTexCoord, at_midBlock.x);
                }
                """;
        String fsh = """
                #version 120
                varying vec4 color;
                void main() { gl_FragColor = color; }
                """;
        Translator.Result r = Translator.translate(vsh, null, fsh, null, t);
        // raw attributes at Antimatter's fixed locations, the pack's names made from them in main
        assertTrue(r.vsh.contains("layout(location = 9) in vec4 am_ext_mc_Entity;"), r.vsh);
        assertTrue(r.vsh.contains("layout(location = 10) in vec4 am_ext_mc_midTexCoord;"), r.vsh);
        assertTrue(r.vsh.contains("layout(location = 12) in vec4 am_ext_at_midBlock;"), r.vsh);
        assertFalse(r.vsh.contains("am_ext_at_tangent"), r.vsh); // not declared by the pack: not read
        assertTrue(r.vsh.contains("mc_Entity = am_ext_mc_Entity.y > 0.5 ? vec4(vec4(am_ext_mc_Entity.x - 1.0, am_ext_mc_Entity.y - 2.0, 0.0, 1.0)) : vec4(vec4(0.0, 0.0, 0.0, 1.0));"), r.vsh); // what is no block has the id 0
        assertTrue(r.vsh.contains("mc_midTexCoord = am_ext_mc_Entity.y > 0.5 ? vec2(am_ext_mc_midTexCoord) : vec2(vec4(UV0, 0.0, 1.0));"), r.vsh);
        assertTrue(r.vsh.contains("at_midBlock = am_ext_mc_Entity.y > 0.5 ? vec3(vec4(am_ext_at_midBlock.xyz, mod(am_ext_at_midBlock.w, 16.0))) : "), r.vsh);
        assertFalse(r.vsh.contains("am_Pos"), r.vsh); // no layer moves: vanilla's position as it is
        // the pack's vertex colour: oldLighting=false, separateAo=false (OptiFine's defaults) without the extended data
        // falls back to vanilla's colour
        assertTrue(r.vsh.contains("layout(location = 13) in vec4 am_ext_color;"), r.vsh);
        assertTrue(r.vsh.contains("am_PackColor = am_ext_mc_Entity.y > 0.5 ? vec4(am_ext_color.rgb * am_ext_color.a, Color.a) : Color;"), r.vsh);
        // without the extended store format: defaults
        t.extended = false;
        Translator.Result d = Translator.translate(vsh, null, fsh, null, t);
        assertFalse(d.vsh.contains("am_ext_"), d.vsh);
        assertTrue(d.vsh.contains("mc_Entity = vec4(vec4(0.0, 0.0, 0.0, 1.0));"), d.vsh);
        assertTrue(d.vsh.contains("color = Color * vec4("), d.vsh); // vanilla's colour as gl_Color
    }

    @Test
    void compactPackVerticesDecodeTheMeanUvAndReportWhatTheyDeclare() {
        Translator.Target t = new Translator.Target();
        t.terrain = true;
        t.extended = true;
        t.packedMid = true;
        t.attributes = Set.of("Position", "Color", "UV0", "UV2", "Normal");
        String vsh = """
                #version 120
                attribute vec4 mc_Entity;
                attribute vec4 mc_midTexCoord;
                attribute vec4 at_tangent;
                varying vec4 color;
                void main() {
                    gl_Position = ftransform();
                    color = gl_Color * vec4(mc_Entity.x, mc_midTexCoord.xy, at_tangent.w) + gl_MultiTexCoord0;
                }
                """;
        String fsh = """
                #version 120
                varying vec4 color;
                void main() { gl_FragColor = color; }
                """;
        Translator.Result r = Translator.translate(vsh, null, fsh, null, t);
        // the store keeps the mean UV times 2^16: read back exactly by a power of two
        assertTrue(r.vsh.contains("mc_midTexCoord = am_ext_mc_Entity.y > 0.5 ? vec4(vec4(am_ext_mc_midTexCoord.xy * (1.0 / 65536.0), am_ext_mc_midTexCoord.zw)) : vec4(vec4(UV0, 0.0, 1.0));"), r.vsh);
        // the plain declarations Antimatter's store patches into its exact fixed point decode
        assertTrue(r.vsh.contains("in vec3 Position;\n"), r.vsh);
        assertTrue(r.vsh.contains("in vec2 UV0;\n"), r.vsh);
        assertEquals(Translator.ATTR_MID_TEX | Translator.ATTR_TANGENT | Translator.ATTR_COLOR, r.extAttributes);
        assertEquals(rip.antimatter.api.ShaderBridge.ATTR_MID_TEX, Translator.ATTR_MID_TEX);
        assertEquals(rip.antimatter.api.ShaderBridge.ATTR_TANGENT, Translator.ATTR_TANGENT);
        assertEquals(rip.antimatter.api.ShaderBridge.ATTR_MID_BLOCK, Translator.ATTR_MID_BLOCK);
        assertEquals(rip.antimatter.api.ShaderBridge.ATTR_COLOR, Translator.ATTR_COLOR);
        // the full layouts: the mean UV as it is
        t.packedMid = false;
        assertTrue(Translator.translate(vsh, null, fsh, null, t).vsh.contains("? vec4(am_ext_mc_midTexCoord) :"));
        // oldLighting without separateAo reads vanilla's colour: no pack colour declared, none kept
        t.oldLighting = true;
        Translator.Result old = Translator.translate(vsh, null, fsh, null, t);
        assertFalse(old.vsh.contains("am_ext_color"), old.vsh);
        assertEquals(Translator.ATTR_MID_TEX | Translator.ATTR_TANGENT, old.extAttributes);
        // a shadow program reading only the block id needs nothing beyond mc_Entity
        String shadow = """
                #version 120
                attribute vec4 mc_Entity;
                varying float id;
                void main() { gl_Position = ftransform(); id = mc_Entity.x; }
                """;
        t.kind = Translator.Kind.SHADOW;
        assertEquals(0, Translator.translate(shadow, null, "#version 120\nvarying float id;\nvoid main() { gl_FragColor = vec4(id); }\n", null, t).extAttributes);
    }

    @Test
    void layerMovesFixPositions() {
        Translator.Target t = new Translator.Target();
        t.terrain = true;
        t.extended = true;
        t.layerMoves = true;
        t.attributes = Set.of("Position", "Color", "UV0", "UV2", "Normal");
        String legacy = """
                #version 120
                void main() { gl_Position = ftransform(); }
                """;
        String core = """
                #version 330 core
                in vec3 vaPosition;
                uniform vec3 chunkOffset;
                uniform mat4 modelViewMatrix;
                uniform mat4 projectionMatrix;
                void main() { gl_Position = projectionMatrix * modelViewMatrix * vec4(vaPosition + chunkOffset, 1.0); }
                """;
        String fsh = """
                #version 120
                void main() { gl_FragColor = vec4(1.0); }
                """;
        for (String vsh : new String[]{legacy, core}) {
            Translator.Result r = Translator.translate(vsh, null, fsh, null, t);
            // the flags ride in at_midBlock.w: read even when the pack does not declare it
            assertTrue(r.vsh.contains("layout(location = 9) in vec4 am_ext_mc_Entity;"), r.vsh);
            assertTrue(r.vsh.contains("layout(location = 12) in vec4 am_ext_at_midBlock;"), r.vsh);
            assertTrue(r.vsh.contains("am_Pos = Position;"), r.vsh);
            assertTrue(r.vsh.contains("am_Pos += (am_ext_at_midBlock.w < 31.5 ? 1.0 : -1.0) * am_ext_at_midBlock.xyz / 64.0;"), r.vsh);
            assertFalse(r.vsh.contains("in vec3 am_Pos"), r.vsh); // the pack's own vaPosition declaration is dropped
            assertFalse(r.vsh.matches("(?s).*[^_a-zA-Z]vaPosition.*"), r.vsh);
        }
        Translator.Result r = Translator.translate(legacy, null, fsh, null, t);
        assertTrue(r.vsh.contains("#define am_Vertex vec4(am_Pos + ChunkOffset, 1.0)"), r.vsh);
    }

    /** Photon: a macro that stands for the function texture. Older packs: a sampler, or a variable, with that name. */
    @Test
    void textureIsRenamedOnlyWhereSomethingHasThatName() {
        String vsh = "#version 400 compatibility\nout vec2 uv;\nvoid main() { uv = gl_MultiTexCoord0.xy; gl_Position = vec4(gl_Vertex.xy * 2.0 - 1.0, 0.0, 1.0); }\n";
        Translator.Target t = new Translator.Target();
        t.kind = Translator.Kind.COMPOSITE;
        t.attributes = Set.of("Position", "UV0");
        String alias = "#version 400 compatibility\n#define FILTER texture\nuniform sampler2D colortex0;\nin vec2 uv;\nlayout(location = 0) out vec3 c;\nvoid main() { c = FILTER(colortex0, uv).rgb; }\n";
        Translator.Result a = Translator.translate(vsh, null, alias, null, t);
        assertFalse(a.fsh.contains("am_texture_"), a.fsh);
        assertTrue(a.fsh.contains("c = texture(colortex0, uv).rgb"), a.fsh); // the preprocessor has put the name in its place
        String sampler = "#version 120\nuniform sampler2D texture;\nvarying vec2 uv;\nvoid main() { gl_FragColor = texture2D(texture, uv); }\n";
        Translator.Result s = Translator.translate(vsh, null, sampler, null, t);
        assertTrue(s.fsh.contains("texture(am_texture_, uv)"), s.fsh);
        String variable = "#version 120\nuniform sampler2D colortex0;\nvarying vec2 uv;\nvoid main() { vec4 texture = texture2D(colortex0, uv); gl_FragColor = texture * 2.0; }\n";
        Translator.Result v = Translator.translate(vsh, null, variable, null, t);
        assertTrue(v.fsh.contains("vec4 am_texture_ = texture(colortex0, uv)") && v.fsh.contains("am_texture_ * 2.0"), v.fsh);
    }

    /** Photon's sky and shadow programs write three channels: the game's alpha test has nothing to look at there. */
    @Test
    void noAlphaTestWithoutAlpha() {
        String vsh = "#version 400 compatibility\nout vec2 uv;\nvoid main() { uv = gl_MultiTexCoord0.xy; gl_Position = ftransform(); }\n";
        for (String type : new String[]{"vec3", "vec4"}) {
            Translator.Target t = new Translator.Target();
            t.attributes = Set.of("Position", "UV0");
            t.alphaRef = 0.1f;
            String fsh = "#version 400 compatibility\nuniform sampler2D gtexture;\nin vec2 uv;\nlayout(location = 0) out " + type + " frag_color;\nvoid main() { frag_color = " + type + "(0.5); }\n";
            Translator.Result r = Translator.translate(vsh, null, fsh, null, t);
            assertEquals(type.equals("vec4"), r.fsh.contains("frag_color.a < 0.1"), r.fsh);
        }
    }

    /** Mellow: a varying with the name of the game's vertex input. */
    @Test
    void aPacksOwnNormal() {
        Translator.Target t = new Translator.Target();
        t.terrain = true;
        t.attributes = Set.of("Position", "Color", "UV0", "UV2", "Normal");
        Translator.Result r = Translator.translate("#version 330 compatibility\nout vec3 Normal;\nvoid main() { Normal = gl_NormalMatrix * gl_Normal; gl_Position = ftransform(); }\n", null,
                "#version 330 compatibility\nin vec3 Normal;\nlayout(location = 0) out vec4 c;\nvoid main() { c = vec4(Normal, 1.0); }\n", null, t);
        assertTrue(r.vsh.contains("out vec3 am_own_Normal;") && r.vsh.contains("in vec3 Normal;"), r.vsh);
        assertTrue(r.fsh.contains("in vec3 am_own_Normal;") && r.fsh.contains("vec4(am_own_Normal, 1.0)"), r.fsh);
    }
}
