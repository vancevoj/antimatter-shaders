package rip.antimatter.shaders.pack;

import rip.antimatter.shaders.glsl.Translator;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ProgramErrorTest {
    private static ShaderPack pack(Map<String, String> files) throws IOException {
        return ShaderPack.load(new PackSource.Memory("t", files), ShaderPack.standardMacros(450, 450, "Mesa", "llvmpipe", java.util.Set.of()), null);
    }

    @Test
    void driverLogFormats() {
        List<ProgramError.LogLine> mesa = ProgramError.parseLog("0:12(5): error: `foo' undeclared\n0:3(1): warning: unused\n0:14(2): error: syntax error\n");
        assertEquals(List.of(new ProgramError.LogLine(0, 12, "error: `foo' undeclared"), new ProgramError.LogLine(0, 14, "error: syntax error")), mesa,
                "warnings dropped next to errors");
        assertEquals(List.of(new ProgramError.LogLine(0, 7, "error C1008: undefined variable \"foo\"")),
                ProgramError.parseLog("0(7) : error C1008: undefined variable \"foo\""));
        assertEquals(List.of(new ProgramError.LogLine(0, 9, "error: 'foo' : undeclared identifier")),
                ProgramError.parseLog("ERROR: 0:9: 'foo' : undeclared identifier\r\n"));
        assertEquals(List.of(new ProgramError.LogLine(0, 3, "warning: only a warning")), ProgramError.parseLog("0:3(1): warning: only a warning"));
        assertEquals(List.of(new ProgramError.LogLine(0, 0, "error: fragment shader output `x' not written")),
                ProgramError.parseLog("error: fragment shader output `x' not written"));
    }

    @Test
    void linesMapThroughIncludes() throws IOException {
        Map<String, String> f = new LinkedHashMap<>();
        f.put("shaders/composite.fsh", "#version 120\n#include \"/lib/a.glsl\"\nvoid main() {\n  gl_FragColor = vec4(bad);\n}\n");
        f.put("shaders/lib/a.glsl", "// a\n#include \"b.glsl\"\nuniform float x;\n");
        f.put("shaders/lib/b.glsl", "float y = 1.0;\nfloat z = q;\n");
        ShaderPack p = pack(f);
        // expanded: 1 #version, 2 // a, 3 float y, 4 float z = q, 5 (end of b), 6 uniform x, 7 (end of a), 8 void main, 9 gl_FragColor
        String log = "0:4(11): error: `q' undeclared\n0:9(23): error: `bad' undeclared\n0:400(1): error: in the wrapper";
        ProgramError e = ProgramError.fromLog(p, "shaders", "composite", "fragment", "", log);
        assertEquals("composite (fragment)", e.title());
        assertEquals(new ProgramError.Message("shaders/lib/b.glsl", 2, "float z = q;", "error: `q' undeclared"), e.messages().get(0));
        assertEquals(new ProgramError.Message("shaders/composite.fsh", 4, "gl_FragColor = vec4(bad);", "error: `bad' undeclared"), e.messages().get(1));
        assertEquals(new ProgramError.Message(null, 400, null, "error: in the wrapper"), e.messages().get(2));
        assertEquals("shaders/lib/b.glsl:2", ProgramError.where(e.messages().get(0)));
        assertEquals("generated line 400", ProgramError.where(e.messages().get(2)));
        assertTrue(ProgramError.report("t", List.of(e)).contains("  shaders/composite.fsh:4\n    | gl_FragColor = vec4(bad);\n    error: `bad' undeclared\n"),
                ProgramError.report("t", List.of(e)));
        // several messages about one line: one place, the messages under it
        ProgramError two = ProgramError.fromLog(p, "shaders", "composite", "fragment", "", "0:4(1): error: a\n0:4(1): error:    b\n0:9(1): error: c");
        assertEquals(2, two.groups().size());
        assertEquals(List.of("error: a", "error:    b"), two.groups().get(0).texts());
    }

    @Test
    void exceptionsVanillaAndOthers() throws IOException {
        Map<String, String> f = new LinkedHashMap<>();
        f.put("shaders/gbuffers_terrain.vsh", "void main() {\n  gl_Position = nope;\n}\n");
        ShaderPack p = pack(f);
        // a gbuffers program built as a vanilla shader instance: vanilla's message, wrapped by its json exception
        Exception vanilla = new RuntimeException("Invalid shaders/core/g1/solid.json: Couldn't compile vertex program "
                + "(antimatter_shaders:g1/solid, antimatter_shaders:g1/solid) : 0:2(17): error: `nope' undeclared\n");
        ProgramError v = ProgramError.of(p, "shaders", "gbuffers_terrain", "solid terrain", vanilla);
        assertEquals("gbuffers_terrain (vertex, solid terrain)", v.title());
        assertEquals(new ProgramError.Message("shaders/gbuffers_terrain.vsh", 2, "gl_Position = nope;", "error: `nope' undeclared"), v.messages().get(0));
        // ours, with the whole log
        ProgramError c = ProgramError.of(p, "shaders", "gbuffers_terrain", "", new IllegalStateException("wrap",
                new ProgramError.CompileException("gbuffers_terrain", "vertex", "0:2(1): error: x\n0:3(1): error: y", "short")));
        assertEquals(2, c.messages().size());
        // a translation failure: one message, no stage
        ProgramError t = ProgramError.of(p, "shaders", "composite", "", new IllegalArgumentException("bad token"));
        assertNull(t.stage());
        assertEquals("bad token", t.messages().get(0).text());
    }

    @Test
    void oneProgramForSeveralLayersIsOneProblem() {
        List<ProgramError> list = new java.util.ArrayList<>();
        List<ProgramError.Message> m = List.of(new ProgramError.Message("shaders/gbuffers_terrain.fsh", 11, "x", "error: syntax error"));
        ProgramError.add(list, new ProgramError("gbuffers_terrain", "fragment", "solid terrain", m));
        ProgramError.add(list, new ProgramError("gbuffers_terrain", "fragment", "cutout mipped terrain", m));
        ProgramError.add(list, new ProgramError("gbuffers_terrain", "fragment", "tripwire terrain", m));
        ProgramError.add(list, new ProgramError("composite", "fragment", "", m));
        assertEquals(2, list.size());
        assertEquals("gbuffers_terrain (fragment, solid, cutout mipped, tripwire terrain)", list.get(0).title());
    }

    /** The translator keeps the body's line breaks after its {@code #line 1}: driver lines are expanded lines. */
    @Test
    void translatorKeepsBodyLines() throws IOException {
        StringBuilder fsh = new StringBuilder("#version 120\n#extension GL_EXT_gpu_shader4 : enable\n");
        String[] body = {
                "#include \"/lib/u.glsl\"",
                "varying vec2 texcoord;",
                "varying vec4 color, extra;",
                "uniform sampler2D texture;",
                "uniform mat4 gbufferModelView, gbufferProjection;",
                "/* DRAWBUFFERS:0 */",
                "void main() {",
                "  vec4 c = texture2D(texture, texcoord) * color;",
                "  gl_FragData[0] = c * extra;",
                "}",
        };
        for (String b : body) {
            fsh.append(b).append('\n');
        }
        Map<String, String> f = new LinkedHashMap<>();
        f.put("shaders/gbuffers_textured.fsh", fsh.toString());
        f.put("shaders/gbuffers_textured.vsh", "#version 120\nvarying vec2 texcoord;\nvarying vec4 color, extra;\nvoid main() {\n"
                + "  gl_Position = ftransform();\n  texcoord = gl_MultiTexCoord0.xy;\n  color = gl_Color;\n  extra = vec4(1.0);\n}\n");
        f.put("shaders/lib/u.glsl", "uniform float frameTimeCounter;\nuniform int frameCounter;\n");
        ShaderPack p = pack(f);
        ShaderPack.Program prog = p.program("shaders", "gbuffers_textured");
        String[] expanded = prog.fsh().split("\n", -1);
        // mark every line with its number (in a name, comments are gone after the preprocessor), except #version and #extension
        StringBuilder marked = new StringBuilder();
        for (int i = 0; i < expanded.length; i++) {
            String l = expanded[i];
            boolean skip = l.startsWith("#version") || l.startsWith("#extension") || l.isEmpty();
            marked.append(l).append(skip ? "" : " int L" + (i + 1) + "_;").append('\n');
        }
        Translator.Target t = new Translator.Target();
        t.macros = p.standard();
        Translator.Result r = Translator.translate(prog.vsh(), null, marked.toString(), new int[]{0}, t);
        String out = r.fsh;
        int at = out.indexOf("#line 1\n");
        assertTrue(at >= 0, out);
        String[] lines = out.substring(at + "#line 1\n".length()).split("\n", -1);
        for (int i = 0; i < expanded.length; i++) {
            String l = expanded[i];
            if (l.startsWith("#version") || l.startsWith("#extension") || l.isEmpty()) {
                continue;
            }
            assertTrue(lines[i].contains("L" + (i + 1) + "_"), "line " + (i + 1) + " moved: " + lines[i] + "\n" + out);
        }
    }
}
