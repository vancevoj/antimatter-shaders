package rip.antimatter.shaders.glsl;

import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Compute programs, and what programs that draw have to keep for the packs that use them. */
class ComputeTextTest {
    private static Translator.Target target() {
        Translator.Target t = new Translator.Target();
        t.kind = Translator.Kind.COMPOSITE;
        t.attributes = Set.of();
        t.macros = Map.of("IS_IRIS", "", "SIZE", "8");
        t.maxGlsl = 460;
        return t;
    }

    @Test
    void computeProgram() {
        String t = Translator.translate("""
                #version 430 compatibility
                #extension GL_ARB_shader_image_load_store : enable
                layout(local_size_x = SIZE, local_size_y = SIZE) in;
                const vec2 workGroupsRender = vec2(1.0, 1.0);
                layout(rgba16f) uniform writeonly image2D colorimg3;
                layout(std430, binding = 1) buffer Data { uint n; vec4[] all; } data;
                shared uint most;
                uniform sampler2D colortex0;
                void main() { imageStore(colorimg3, ivec2(gl_GlobalInvocationID.xy), texture2D(colortex0, vec2(0.5)) * viewWidth); }
                """, null, null, null, target()).vsh;
        assertTrue(t.startsWith("#version 430 core\n#extension GL_ARB_shader_image_load_store"), t);
        assertTrue(t.contains("layout(local_size_x = 8, local_size_y = 8) in;"), t);
        assertTrue(t.contains("texture(colortex0, vec2(0.5f))"), t); // the old name, and a number NVIDIA's compiler cannot take for a double
        assertTrue(t.contains("uniform float viewWidth;"), t); // used, declared nowhere
        assertTrue(t.contains("layout(rgba16f) uniform writeonly image2D colorimg3;") && t.contains("shared uint most;") && t.contains("buffer Data"), t);
        assertFalse(t.contains("gl_FragData") || t.contains("in vec3 Position"), t);
    }

    @Test
    void sourceBelow430() {
        String t = Translator.translate("#version 330\nlayout(local_size_x = 1) in;\nvoid main() { }\n", null, null, null, target()).vsh;
        assertTrue(t.startsWith("#version 430 core"), t);
    }

    @Test
    void depthIsNoOutputWithAPlace() {
        Translator.Target t = target();
        t.kind = Translator.Kind.GBUFFERS;
        t.attributes = Set.of("Position", "UV0");
        t.alphaRef = 0.1f;
        t.ownTest = true;
        String vsh = "#version 430\nvoid main() { gl_Position = ftransform(); }\n", fsh = "#version 430\nlayout(depth_unchanged) out float gl_FragDepth;\nlayout(location = 0) out vec4 first;\nvoid main() { first = vec4(0.0); gl_FragDepth = gl_FragCoord.z; }\n";
        Translator.Result r = Translator.translate(vsh, null, fsh, null, t);
        assertTrue(r.fsh.contains("layout(depth_unchanged) out float gl_FragDepth;"), r.fsh);
        assertEquals(1, r.outputs);
        assertFalse(r.fsh.contains("discard"), r.fsh); // what it writes into the fourth channel is its own business
        t.ownTest = false;
        assertTrue(Translator.translate(vsh, null, fsh, null, t).fsh.contains("first.a < 0.1) discard"));
    }

    @Test
    void namesOfTheGameThatThePackHasItself() {
        Translator.Target t = target();
        t.attributes = Set.of("Position", "UV0");
        String vsh = "#version 330\nout mat4 other, projectionMatrix;\nvec4 f(vec3 a, float b) { return vec4(a, b); }\nvoid main() { projectionMatrix = mat4(1.0); gl_Position = f(vec3(1), projectionMatrix[0].x) + modelViewMatrix[0]; }\n";
        String fsh = "#version 330\nin mat4 other, projectionMatrix;\nuniform vec2 ScreenSize;\nvec3 FogColor = vec3(0.0);\nout vec4 c;\nvoid main() { c = vec4(FogColor.x, ScreenSize, projectionMatrix[0].x); }\n";
        Translator.Result r = Translator.translate(vsh, null, fsh, null, t);
        assertTrue(r.vsh.contains("out mat4 other, projectionMatrix;") && r.vsh.contains("uniform mat4 ModelViewMat;") && !r.vsh.contains("uniform mat4 ProjMat;"), r.vsh);
        assertTrue(r.fsh.contains("in mat4 other, projectionMatrix;") && r.fsh.contains("uniform vec2 am_own_ScreenSize;") && r.fsh.contains("vec3 am_own_FogColor"), r.fsh);
        // given to the program: the game's
        assertTrue(Translator.translate("#version 330\nuniform mat4 modelViewMatrix, projectionMatrix;\nin vec3 vaPosition;\nvoid main() { gl_Position = projectionMatrix * modelViewMatrix * vec4(vaPosition, 1.0); }\n", null, fsh, null, t).vsh.contains("ProjMat * ModelViewMat * vec4(Position"));
    }
}
