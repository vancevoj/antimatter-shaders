package rip.antimatter.shaders.glsl;

import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.spvc.Spvc;
import org.lwjgl.util.spvc.SpvcReflectedResource;

import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * The second way out: a finished program as core OpenGL GLSL (3.30 to 4.60), made from its SPIR-V by SPIRV-Cross as the
 * game's own OpenGL backend does. The depth stays 0 to 1 (the game sets glClipControl to that). Descriptor sets do not
 * exist there, so every resource gets a unit of its kind: from 4.20 on it is in the text, below that the program asks
 * for it by {@link Unit#name}.
 *
 * <p>Translate with {@code ProgramSpec.uniforms = null}: OpenGL wants the members of a block in the order of their
 * places, so such a program keeps its own order ({@link Translated#uniforms}) and gets a buffer of its own. A uniform
 * block is one unit for every stage, because each stage declares only the members it reads and OpenGL wants blocks of
 * one name to be the same everywhere; bind the same buffer to all of them. The alpha test's constant is the macro
 * SPIRV_CROSS_CONSTANT_ID_0, to be defined after the first line.
 */
public final class OpenGlText {
    public enum Kind { UNIFORM_BLOCK, STORAGE_BLOCK, SAMPLER, IMAGE }

    /** Descriptor {@code set} and {@code binding} of the Vulkan program is unit {@code unit} of its kind; {@code name} as in the text. {@code stage}: for uniform blocks, else null. */
    public record Unit(Kind kind, int set, int binding, int unit, String name, Stage stage) {
    }

    public final Map<Stage, String> glsl = new EnumMap<>(Stage.class);
    public final List<Unit> units = new ArrayList<>();

    private static final int[] TYPES = {Spvc.SPVC_RESOURCE_TYPE_UNIFORM_BUFFER, Spvc.SPVC_RESOURCE_TYPE_STORAGE_BUFFER, Spvc.SPVC_RESOURCE_TYPE_SAMPLED_IMAGE,
            Spvc.SPVC_RESOURCE_TYPE_STORAGE_IMAGE};
    private static final int LOCATION = 30, BINDING = 33, SET = 34;

    /** {@code version}: 330 to 460, what the context has. Throws when the program needs more (images, buffers, compute below 4.30). */
    public OpenGlText(Translated program, int version) {
        Map<String, Unit> known = new TreeMap<>();
        int[] next = new int[Kind.values().length];
        for (Map.Entry<Stage, int[]> e : program.spirv.entrySet()) {
            glsl.put(e.getKey(), stage(e.getKey(), e.getValue(), version, known, next));
        }
        units.addAll(known.values());
    }

    private static void check(int result, long context) {
        if (result != Spvc.SPVC_SUCCESS) {
            throw new IllegalStateException(context == 0 ? "SPIRV-Cross " + result : Spvc.spvc_context_get_last_error_string(context));
        }
    }

    private String stage(Stage stage, int[] words, int version, Map<String, Unit> known, int[] next) {
        IntBuffer spirv = MemoryUtil.memAllocInt(words.length).put(words).flip();
        long context = 0;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            PointerBuffer p = stack.callocPointer(1), n = stack.callocPointer(1);
            check(Spvc.spvc_context_create(p), 0);
            context = p.get(0);
            check(Spvc.spvc_context_parse_spirv(context, spirv, words.length, p), context);
            check(Spvc.spvc_context_create_compiler(context, Spvc.SPVC_BACKEND_GLSL, p.get(0), Spvc.SPVC_CAPTURE_MODE_TAKE_OWNERSHIP, p), context);
            long c = p.get(0);
            check(Spvc.spvc_compiler_create_compiler_options(c, p), context);
            long o = p.get(0);
            Spvc.spvc_compiler_options_set_uint(o, Spvc.SPVC_COMPILER_OPTION_GLSL_VERSION, version);
            Spvc.spvc_compiler_options_set_bool(o, Spvc.SPVC_COMPILER_OPTION_GLSL_ES, false);
            Spvc.spvc_compiler_options_set_bool(o, Spvc.SPVC_COMPILER_OPTION_GLSL_VULKAN_SEMANTICS, false);
            Spvc.spvc_compiler_options_set_bool(o, Spvc.SPVC_COMPILER_OPTION_GLSL_ENABLE_420PACK_EXTENSION, version >= 420);
            Spvc.spvc_compiler_options_set_bool(o, Spvc.SPVC_COMPILER_OPTION_GLSL_SEPARATE_SHADER_OBJECTS, version >= 410);
            check(Spvc.spvc_compiler_install_compiler_options(c, o), context);
            check(Spvc.spvc_compiler_create_shader_resources(c, p), context);
            long res = p.get(0);
            for (int k = 0; k < TYPES.length; k++) {
                check(Spvc.spvc_resources_get_resource_list_for_type(res, TYPES[k], p, n), context);
                SpvcReflectedResource.Buffer l = SpvcReflectedResource.create(p.get(0), (int) n.get(0));
                Kind kind = Kind.values()[k];
                for (int i = 0; i < l.capacity(); i++) {
                    SpvcReflectedResource r = l.get(i);
                    int set = Spvc.spvc_compiler_get_decoration(c, r.id(), SET), binding = Spvc.spvc_compiler_get_decoration(c, r.id(), BINDING);
                    Stage own = kind == Kind.UNIFORM_BLOCK ? stage : null;
                    String name = "am_r" + set + "_" + binding + (own == null ? "" : "_" + own.ordinal());
                    Unit u = known.computeIfAbsent(kind.ordinal() + " " + name, x -> new Unit(kind, set, binding, next[kind.ordinal()]++, name, own));
                    Spvc.spvc_compiler_set_decoration(c, r.id(), BINDING, u.unit);
                    // blocks are found by the name of their type, the others by their own
                    if (kind == Kind.UNIFORM_BLOCK || kind == Kind.STORAGE_BLOCK) {
                        Spvc.spvc_compiler_set_name(c, r.base_type_id(), name);
                        Spvc.spvc_compiler_set_name(c, r.id(), name + "i");
                    } else {
                        Spvc.spvc_compiler_set_name(c, r.id(), name);
                    }
                }
            }
            // below 4.10 stages find each other's varyings by name
            for (int type : new int[]{Spvc.SPVC_RESOURCE_TYPE_STAGE_INPUT, Spvc.SPVC_RESOURCE_TYPE_STAGE_OUTPUT}) {
                boolean in = type == Spvc.SPVC_RESOURCE_TYPE_STAGE_INPUT;
                if (stage == Stage.COMPUTE || in && stage == Stage.VERTEX || !in && stage == Stage.FRAGMENT) {
                    continue;
                }
                check(Spvc.spvc_resources_get_resource_list_for_type(res, type, p, n), context);
                SpvcReflectedResource.Buffer l = SpvcReflectedResource.create(p.get(0), (int) n.get(0));
                for (int i = 0; i < l.capacity(); i++) {
                    String at = "am_v" + (in ? before(stage) : stage.ordinal()) + "_" + Spvc.spvc_compiler_get_decoration(c, l.get(i).id(), LOCATION);
                    Spvc.spvc_compiler_set_name(c, l.get(i).id(), at);
                }
            }
            check(Spvc.spvc_compiler_compile(c, p), context);
            return MemoryUtil.memUTF8(p.get(0));
        } finally {
            if (context != 0) {
                Spvc.spvc_context_destroy(context);
            }
            MemoryUtil.memFree(spirv);
        }
    }

    private int before(Stage stage) {
        int b = 0;
        for (Stage s : glsl.keySet()) {
            if (s.ordinal() < stage.ordinal()) {
                b = s.ordinal();
            }
        }
        return b;
    }
}
