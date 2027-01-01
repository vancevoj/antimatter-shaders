package rip.antimatter.shaders.glsl;

import rip.antimatter.shaders.pack.ProgramError;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.shaderc.Shaderc;

import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** {@link PackCompiler} with the shaderc that comes with the game. */
public final class VulkanCompiler implements PackCompiler {
    /** Goes up when the translation changes: what is on disk is then made again. */
    static final int VERSION = 2;
    /** VK_API_VERSION_1_2, as the game compiles for. */
    private static final int VULKAN_1_2 = 1 << 22 | 2 << 12;
    private static final int TRIES = 8;
    /** The graphics card can compute with infinity as it is (set once, before the first program). */
    public static volatile boolean INFINITY = true;
    /**
     * The driver gets the programs already optimized (set once, before the first program). The compiler of AMD's own driver
     * makes mistakes in long programs that are not: variables lose what was worked out for them, and the whole world is black
     * with nearly every pack. NVIDIA's and Mesa's do not, and there the time is saved.
     */
    public static volatile boolean OPTIMIZED;
    /**
     * A program that makes infinity itself or asks for it. Without being told, the driver takes for granted that there is
     * none and leaves anything at all in its place, another thing in every group of vertices.
     */
    private static final Pattern ASKS = Pattern.compile("0x7f800000|0xff800000|\\b(?:isinf|isnan)\\b", Pattern.CASE_INSENSITIVE);

    private static final ThreadLocal<Long> COMPILER = ThreadLocal.withInitial(Shaderc::shaderc_compiler_initialize);

    private final ShaderCache cache;
    /** Finished stages of this session. */
    private final Map<String, java.lang.ref.SoftReference<int[]>> made = new java.util.concurrent.ConcurrentHashMap<>();

    /** Nothing is kept on disk. */
    public VulkanCompiler() {
        cache = null;
    }

    /**
     * Finished programs are kept in {@code dir}. A program that comes from there has no {@link Translated#glsl}. The
     * folder may be deleted at any time.
     */
    public VulkanCompiler(java.nio.file.Path dir) {
        cache = new ShaderCache(dir);
    }

    /** Once in a while, on some thread that has time: keeps the folder from growing without end. */
    public void tidy() {
        if (cache != null) {
            cache.prune();
        }
    }

    @Override
    public Translated compile(ProgramSpec spec) {
        if (cache == null) {
            return translate(spec, null);
        }
        String key = ShaderCache.program(spec, settings());
        ShaderCache.Entry e = cache.program(key);
        if (e != null) {
            place(spec.uniforms, e.uniforms(), e.program());
            return e.program();
        }
        return translate(spec, key);
    }

    private static final String SETTINGS = "am " + VERSION + code(Vulkanizer.class, Preprocessor.class, Unit.class, Toks.class,
            Names.class, Types.class, Eval.class, Spirv.class, ShaderCache.class, VulkanCompiler.class);

    private static String settings() {
        return SETTINGS + " opt " + optimize() + (INFINITY ? "" : " no infinity");
    }

    private static String code(Class<?>... all) {
        StringBuilder s = new StringBuilder();
        for (Class<?> c : all) {
            s.append(' ').append(ShaderCache.CODE.get(c));
        }
        return s.toString();
    }

    private Translated translate(ProgramSpec spec, String key) {
        Map<Stage, String> keys = new java.util.EnumMap<>(Stage.class);
        Set<String> fixes = new HashSet<>();
        for (int n = 0; ; n++) {
            Vulkanizer v;
            try {
                v = new Vulkanizer(spec, fixes);
            } catch (Vulkanizer.Failure e) {
                throw error(spec, e.stage, e.getMessage());
            }
            Failed f = null;
            for (Stage s : v.stages()) {
                String text = v.result.glsl.get(s);
                // many full screen programs share their vertex stage, many kinds of geometry a whole program
                String at = ShaderCache.stage(s, text, settings());
                keys.put(s, at);
                java.lang.ref.SoftReference<int[]> kept = made.get(at);
                int[] had = kept == null ? null : kept.get();
                if (had == null && key != null) {
                    had = cache.spirv(at);
                }
                if (had == null) {
                    Object r = spirv(spec.name + s.ending, text, s);
                    if (r instanceof String log) {
                        f = new Failed(s, log, text, v.text.get(s));
                        break;
                    }
                    had = (int[]) r;
                    if (key != null) {
                        cache.spirv(at, had);
                    }
                }
                if (kept == null || kept.get() == null) {
                    made.put(at, new java.lang.ref.SoftReference<>(had));
                }
                v.result.spirv.put(s, had.clone()); // the places of the uniforms are written into it
            }
            if (f == null) {
                if (Boolean.getBoolean("antimatter.shaders.texts")) {
                    dump(spec, v);
                }
                finish(v);
                String bare = spec.bare ? bare(spec, v.result, key != null) : null;
                if (key != null) {
                    cache.program(key, new ShaderCache.Entry(v.result, v.uniforms), keys, bare);
                }
                place(spec.uniforms, v.uniforms, v.result);
                return v.result;
            }
            if (n >= TRIES || !learn(f, v, fixes)) {
                dump(spec, v);
                throw error(spec, f.stage, f.packLog());
            }
        }
    }

    private static final Pattern COLOUR = Pattern.compile("layout\\(location = \\d+(?:, index = [^)]*)?\\) out ");

    /** {@link Translated#bare}: the colours become variables of its own, and the optimizer throws out all that only served them. Returns its name on the disk. */
    private String bare(ProgramSpec spec, Translated r, boolean keep) {
        String text = r.glsl.get(Stage.FRAGMENT);
        if (text == null || r.spirv.size() != 2 || !Spirv.pure(r.spirv.get(Stage.FRAGMENT))) {
            return null;
        }
        text = COLOUR.matcher(text).replaceAll("");
        String at = keep ? ShaderCache.stage(Stage.FRAGMENT, text, settings() + " bare") : null;
        int[] w = keep ? cache.spirv(at) : null;
        if (w == null) {
            if (!(spirv(spec.name + " bare", text, Stage.FRAGMENT, Shaderc.shaderc_optimization_level_performance) instanceof int[] made)) {
                return null;
            }
            w = made;
            if (keep) {
                cache.spirv(at, w);
            }
        }
        r.bare = w;
        return at;
    }

    /** {@code -Dantimatter.shaders.failed=FOLDER}: the text of programs that do not compile; with {@code -Dantimatter.shaders.texts=true} of all. */
    private static void dump(ProgramSpec spec, Vulkanizer v) {
        String to = System.getProperty("antimatter.shaders.failed");
        if (to == null) {
            return;
        }
        try {
            java.nio.file.Files.createDirectories(java.nio.file.Path.of(to));
            for (Map.Entry<Stage, String> e : v.result.glsl.entrySet()) {
                String one = Boolean.getBoolean("antimatter.shaders.texts") ? "-" + Integer.toHexString(v.result.glsl.toString().hashCode()) : ""; // a program has many kinds of vertices
                java.nio.file.Files.writeString(java.nio.file.Path.of(to, spec.name + one + e.getKey().ending), e.getValue());
            }
        } catch (java.io.IOException e) {
            // only a help for looking
        }
    }

    /** Leaves only those resources the finished code touches. */
    private static void finish(Vulkanizer v) {
        Translated r = v.result;
        Map<Integer, Integer> stages = new HashMap<>();
        for (Map.Entry<Stage, int[]> e : r.spirv.entrySet()) {
            r.capabilities.addAll(Spirv.capabilities(e.getValue()));
            for (int b : Spirv.bindings(e.getValue()).used()) {
                stages.merge(b, e.getKey().vulkan, (x, y) -> x | y);
            }
        }
        List<Translated.Resource> l = new ArrayList<>(r.resources);
        r.resources.clear();
        Integer frame = stages.get(0); // the block of the pack's loose uniforms
        if (frame != null) {
            r.resources.add(new Translated.Resource(Translated.Type.UNIFORMS, 0, "", "", null, -1, frame, false));
        }
        for (Translated.Resource x : l) {
            Integer s = stages.get(x.binding());
            if (s != null) {
                r.resources.add(new Translated.Resource(x.type(), x.binding(), x.name(), x.glsl(), x.format(), x.index(), s, x.writes()));
            }
        }
    }

    private static void place(UniformLayout layout, List<Vulkanizer.Uniform> uniforms, Translated r) {
        Map<Integer, Integer> to = new HashMap<>();
        for (Vulkanizer.Uniform u : uniforms) {
            int at = layout == null ? u.offset() : layout.offset(u.name(), u.type(), u.array(), u.init());
            to.put(u.offset(), at);
            r.uniforms.add(new Translated.Uniform(u.name(), u.type(), u.array(), u.init(), at));
        }
        if (layout == null || uniforms.isEmpty()) {
            return;
        }
        for (int[] w : r.spirv.values()) {
            Spirv.offsets(w, o -> to.getOrDefault(o, o));
        }
        if (r.bare != null) {
            Spirv.offsets(r.bare, o -> to.getOrDefault(o, o));
        }
    }

    // ------------------------------------------------------------------ shaderc

    /** SPIR-V words, or the compiler's log. */
    static Object spirv(String name, String text, Stage stage) {
        return spirv(name, text, stage, optimize());
    }

    private static Object spirv(String name, String text, Stage stage, int optimize) {
        long options = Shaderc.shaderc_compile_options_initialize();
        ByteBuffer source = MemoryUtil.memUTF8(text, false), file = MemoryUtil.memUTF8(name), entry = MemoryUtil.memUTF8("main");
        long result = 0;
        try {
            Shaderc.shaderc_compile_options_set_target_env(options, Shaderc.shaderc_target_env_vulkan, VULKAN_1_2);
            Shaderc.shaderc_compile_options_set_optimization_level(options, optimize);
            // min, max and clamp give the number when the other one is none, as graphics cards do it for OpenGL: packs rely on it
            // without knowing, and one lost pixel spreads through bloom and temporal filters over the whole screen
            Shaderc.shaderc_compile_options_set_nan_clamp(options, NAN_CLAMP);
            Shaderc.shaderc_compile_options_set_suppress_warnings(options);
            result = Shaderc.shaderc_compile_into_spv(COMPILER.get(), source, stage.shaderc, file, entry, options);
            if (Shaderc.shaderc_result_get_compilation_status(result) != Shaderc.shaderc_compilation_status_success) {
                return String.valueOf(Shaderc.shaderc_result_get_error_message(result));
            }
            IntBuffer words = Shaderc.shaderc_result_get_bytes(result).asIntBuffer();
            int[] w = new int[words.remaining()];
            words.get(w);
            w = Spirv.zeroed(w);
            return INFINITY && ASKS.matcher(text).find() ? Spirv.exact(w) : w;
        } finally {
            if (result != 0) {
                Shaderc.shaderc_result_release(result);
            }
            Shaderc.shaderc_compile_options_release(options);
            MemoryUtil.memFree(source);
            MemoryUtil.memFree(file);
            MemoryUtil.memFree(entry);
        }
    }

    private static final boolean NAN_CLAMP = !"false".equals(System.getProperty("antimatter.shaders.nanClamp"));
    private static final Integer OPTIMIZE = Integer.getInteger("antimatter.shaders.spirvOpt");

    private static int optimize() {
        return OPTIMIZE != null ? OPTIMIZE : OPTIMIZED ? Shaderc.shaderc_optimization_level_performance : Shaderc.shaderc_optimization_level_zero;
    }

    // ------------------------------------------------------------------ errors

    private static final Pattern LINE = Pattern.compile("^(?:.*?):(\\d+): (error|warning): (.*)$");

    private record Failed(Stage stage, String log, String text, Vulkanizer.Writer lines) {
        /** The log with the pack's lines in place of ours. */
        String packLog() {
            StringBuilder sb = new StringBuilder();
            for (String l : log.split("\n")) {
                Matcher m = LINE.matcher(l);
                if (!m.matches()) {
                    if (!l.isBlank() && !l.matches("\\d+ errors? generated\\.?")) {
                        sb.append(l).append('\n');
                    }
                    continue;
                }
                int at = Integer.parseInt(m.group(1)), src = at < lines.map.length ? lines.map[at] : 0;
                if (src > 0) {
                    sb.append(m.group(2).toUpperCase(Locale.ROOT)).append(": 0:").append(src).append(": ").append(m.group(3)).append('\n');
                } else {
                    sb.append(m.group(2)).append(": ").append(m.group(3)).append(" (in the text around the pack: ").append(line(at)).append(")\n");
                }
            }
            return sb.toString();
        }

        String line(int n) {
            String[] l = text.split("\n", n + 1);
            return n >= 1 && n <= l.length ? l[n - 1].strip() : "";
        }
    }

    private static ProgramError.CompileException error(ProgramSpec spec, Stage stage, String log) {
        String name = switch (stage) {
            case VERTEX -> "vertex";
            case TESS_CONTROL -> "tessellation control";
            case TESS_EVAL -> "tessellation evaluation";
            case GEOMETRY -> "geometry";
            case FRAGMENT -> "fragment";
            case COMPUTE -> "compute";
        };
        String first = log.lines().findFirst().orElse("no message");
        return new ProgramError.CompileException(spec.name, name, log, spec.name + " (" + name + "): " + first);
    }

    /** Things OpenGL drivers let pass and this compiler does not: notes for the next try. False when there is nothing to learn. */
    private static boolean learn(Failed f, Vulkanizer v, Set<String> fixes) {
        boolean any = false;
        for (String l : f.log.split("\n")) {
            Matcher m = LINE.matcher(l);
            if (!m.matches()) {
                continue;
            }
            String text = m.group(3);
            Matcher q = Pattern.compile("^'([^']*)' : (.*)$").matcher(text);
            if (!q.matches()) {
                continue;
            }
            String what = q.group(1), why = q.group(2), at = f.line(Integer.parseInt(m.group(1))), stage = f.stage + " ";
            if (why.contains("global const initializers must be constant") || why.contains("initializer must be constant") || what.equals("=") && why.contains("const")) {
                Matcher d = Pattern.compile("const\\s+\\w+(?:\\s*\\[[^\\]]*\\])*\\s+(\\w+)").matcher(at);
                if (d.find()) {
                    any |= fixes.add(stage + "const " + d.group(1));
                }
            } else if (why.startsWith("undeclared identifier") && Names.KNOWN.containsKey(what)) {
                any |= fixes.add(stage + "uniform " + what);
            } else if (why.startsWith("undeclared identifier") && v.handed(f.stage, what) != null) {
                any |= fixes.add(stage + v.handed(f.stage, what));
            } else if (why.contains("must have the same parameter precision qualifiers") || why.contains("overloaded functions must have the same return type")) {
                Matcher d = Pattern.compile("(\\w+)\\s*\\(").matcher(at);
                if (d.find()) {
                    any |= fixes.add(stage + "own " + d.group(1));
                }
            } else if (why.startsWith("no matching overloaded function found")) {
                if (what.startsWith("am_f_")) {
                    any |= fixes.add(stage + "forward " + what.substring(5));
                } else if (what.equals("any") || what.equals("all")) {
                    any |= fixes.add(stage + "helper " + what);
                }
            } else if (why.contains("GL_AMD_shader_trinary_minmax")) {
                any |= fixes.add(stage + "three");
            } else if (what.equals(":") && why.contains("sampler")) {
                any |= fixes.add(stage + "choice");
            } else if (what.equals("texel offset")) {
                any |= fixes.add(stage + "offset");
            } else if (what.isEmpty() && why.startsWith("function does not return a value: ")) {
                any |= fixes.add(stage + "return " + why.substring(34).strip());
            }
        }
        return any;
    }
}
