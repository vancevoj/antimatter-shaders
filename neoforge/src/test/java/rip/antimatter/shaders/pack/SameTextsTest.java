package rip.antimatter.shaders.pack;

import rip.antimatter.shaders.glsl.Rebuild;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** The quick ways to a program's text give letter for letter what the plain ones gave up to 0.4.7. With -Dpacks=FOLDER every program of every pack there. */
class SameTextsTest {
    private static final Pattern INCLUDE = Pattern.compile("^\\s*#\\s*include\\s+(?:[\"<](?=[^\">]+[\">]))?((?<=[\"<])[^\">]+|[^\\s\"<>]+)");

    private static void expand(ShaderPack p, String path, StringBuilder out, int depth) throws IOException {
        String text = p.src.text(path);
        if (text == null) {
            out.append("// antimatter_shaders: missing include ").append(path).append('\n');
            return;
        }
        if (out.length() > 1 << 25) throw new IOException("never ends");
        text = p.shadowLimit.apply(p.options.apply(text.replace("\r", "")));
        String dir = path.contains("/") ? path.substring(0, path.lastIndexOf('/')) : "";
        for (String line : text.split("\n", -1)) {
            Matcher m = INCLUDE.matcher(line);
            if (m.find()) {
                if (depth >= 32) {
                    out.append("// antimatter_shaders: include too deep\n");
                    continue;
                }
                String inc = m.group(1).trim();
                expand(p, ShaderPack.normalize(inc.startsWith("/") ? "shaders" + inc : (dir.isEmpty() ? inc : dir + "/" + inc)), out, depth + 1);
                continue;
            }
            out.append(line).append('\n');
        }
    }

    private static String still(String source, Set<String> counted, Set<String> sized) {
        String was = source;
        for (String n : counted) if (source.contains(n)) source = source.replaceAll("\\b" + n + "\\b", Rebuild.STILL + n);
        if (!source.equals(was)) for (String n : sized) if (source.contains(n)) source = source.replaceAll("\\b" + n + "\\b", Rebuild.STILL + n);
        return source;
    }

    private static String steady(String source) {
        return source.replaceAll("\\b(gbufferProjection(?:Inverse)?)\\b", Rebuild.STILL + "$1");
    }

    @Test
    void wordsAreReplacedAsBefore() {
        String s = "int a = frameCounter; float xframeCounter = 2frameCounter + frameCounter2 + b.frameCounter;\nvec2(viewWidth,viewHeight)*frameCounter";
        Set<String> c = Set.of("frameCounter", "jit"), z = Set.of("viewWidth", "viewHeight");
        assertEquals(still(s, c, z), Rebuild.still(s, c, z));
        String none = "vec2(viewWidth, viewHeight)";
        assertSame(none, Rebuild.still(none, c, z));
        String p = "gbufferProjection * gbufferProjectionInverse[1] + gbufferProjectionInverse2 + dgbufferProjection";
        assertEquals(steady(p), Rebuild.steady(p));
    }

    @Test
    void everyProgramOfEveryPack() throws Exception {
        String folder = System.getProperty("packs");
        if (folder == null) return;
        Map<String, String> std = ShaderPack.standardMacros(460, 460, "NVIDIA Corporation", "NVIDIA GeForce RTX 4060/PCIe/SSE2", Set.of("GL_ARB_shader_texture_lod"));
        int packs = 0, texts = 0;
        try (var all = Files.list(Path.of(folder))) {
            for (Path f : (Iterable<Path>) all.sorted()::iterator) {
                try (PackSource src = PackSource.open(f)) {
                    if (src == null) continue;
                    ShaderPack p = ShaderPack.load(src, std, null);
                    p.joins = true;
                    packs++;
                    Set<String> counted = Rebuild.counted(rip.antimatter.shaders.uniform.Uniforms.made(p)), sized = Rebuild.sized(rip.antimatter.shaders.uniform.Uniforms.made(p));
                    for (String n : src.list()) {
                        if (!n.matches("shaders/(?:world-?\\d+/)?\\w+\\.(?:vsh|fsh|gsh|csh)")) continue;
                        StringBuilder sb = new StringBuilder();
                        try {
                            expand(p, n, sb, 0);
                        } catch (IOException endless) {
                            assertThrows(IOException.class, () -> p.expand(n));
                            continue;
                        }
                        String was = Rebuild.complete(sb.toString()), now = p.expand(n);
                        assertEquals(was, now, f.getFileName() + " " + n);
                        assertEquals(still(was, counted, sized), Rebuild.still(now, counted, sized), f.getFileName() + " " + n);
                        assertEquals(steady(was), Rebuild.steady(now), f.getFileName() + " " + n);
                        texts++;
                    }
                }
            }
        }
        System.out.println(packs + " packs, " + texts + " texts the same");
    }
}
