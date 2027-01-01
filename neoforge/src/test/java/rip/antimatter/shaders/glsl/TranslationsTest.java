package rip.antimatter.shaders.glsl;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

class TranslationsTest {
    private static final String V = "#version 120\nattribute vec4 mc_Entity;\nvarying vec2 uv;\nvarying vec4 c;\nvoid main() {\n uv = gl_MultiTexCoord0.xy;\n c = gl_Color * mc_Entity.x;\n gl_Position = ftransform();\n}\n";
    private static final String F = "#version 120\nuniform sampler2D texture;\nuniform sampler2D colortex4;\nvarying vec2 uv;\nvarying vec4 c;\n/* DRAWBUFFERS:02 */\nvoid main() {\n gl_FragData[0] = texture2D(texture, uv) * c;\n gl_FragData[1] = texture2D(colortex4, uv);\n}\n";

    @TempDir
    Path dir;

    @AfterEach
    void off() {
        Translations.keepIn(null);
    }

    private static Translator.Target target() {
        Translator.Target t = new Translator.Target();
        t.terrain = true;
        t.extended = true;
        t.attributes = Set.of("Position", "Color", "UV0", "UV2", "Normal");
        t.alphaRef = 0.1f;
        t.worldTextures = Set.of("colortex5");
        t.macros = Map.of("MC_VERSION", "12101", "MC_GL_VERSION", "460");
        return t;
    }

    private static void same(Translator.Result a, Translator.Result b) throws IllegalAccessException {
        for (Field f : Translator.Result.class.getDeclaredFields()) {
            f.setAccessible(true);
            assertEquals(f.get(a), f.get(b), f.getName());
            if (f.get(a) instanceof Iterable<?> i) assertEquals(List.of(i.toString()), List.of(f.get(b).toString()), f.getName() + " in order");
        }
        assertEquals(List.copyOf(a.samplers.entrySet()).toString(), List.copyOf(b.samplers.entrySet()).toString());
    }

    @Test
    void secondTimeFromDiskAndTheSame() throws Exception {
        Translator.Result plain = Translator.translate(V, null, F, new int[]{0, 2}, target());
        Translations.keepIn(dir);
        int made = Translations.MADE.get(), read = Translations.READ.get();
        same(plain, Translations.translate(V, null, F, new int[]{0, 2}, target()));
        assertEquals(made + 1, Translations.MADE.get());
        long until = System.nanoTime() + 5_000_000_000L;
        while (files().isEmpty() && System.nanoTime() < until) Thread.sleep(5); // written beside the game
        same(plain, Translations.translate(V, null, F, new int[]{0, 2}, target()));
        assertEquals(read, Translations.READ.get()); // still in memory
        Translations.forget();
        same(plain, Translations.translate(V, null, F, new int[]{0, 2}, target()));
        assertEquals(read + 1, Translations.READ.get());
        // a damaged file is no file
        Path f = files().get(0);
        byte[] b = Files.readAllBytes(f);
        b[b.length / 2] ^= 1;
        Files.write(f, b);
        Translations.forget();
        same(plain, Translations.translate(V, null, F, new int[]{0, 2}, target()));
        assertEquals(made + 2, Translations.MADE.get());
    }

    private List<Path> files() throws Exception {
        for (int i = 0; ; i++) {
            try (Stream<Path> s = Files.walk(dir)) {
                return s.filter(x -> x.toString().endsWith(".glsl")).toList();
            } catch (java.io.UncheckedIOException e) { // a file was just being given its name
                if (i > 200) throw e;
                Thread.sleep(2);
            }
        }
    }

    /** Whatever changes the translation changes the key: every field of the target, one after the other. */
    @Test
    void everyFieldCounts() throws Exception {
        String base = Translations.key(V, null, F, null, target());
        assertEquals(base, Translations.key(V, null, F, null, target()));
        Set<String> keys = new TreeSet<>(Set.of(base, Translations.key(V + " ", null, F, null, target()), Translations.key(V, "", F, null, target()),
                Translations.key(V, null, F + " ", null, target()), Translations.key(V, null, F, new int[]{0}, target())));
        int n = 5;
        for (Field f : Translator.Target.class.getDeclaredFields()) {
            if (java.lang.reflect.Modifier.isStatic(f.getModifiers())) continue;
            Translator.Target t = target();
            f.setAccessible(true);
            Object o = f.get(t);
            Class<?> c = f.getType();
            f.set(t, c == boolean.class ? (Object) !(boolean) o : c == float.class ? (Object) ((float) o + 0.5f) : c == int.class ? (Object) ((int) o + 1)
                    : c == String.class ? o + "x" : c == Set.class ? Set.of("other") : c == Map.class ? Map.of("a", "b") : Translator.Kind.SHADOW);
            keys.add(Translations.key(V, null, F, null, t));
            assertEquals(++n, keys.size(), f.getName());
        }
    }
}
