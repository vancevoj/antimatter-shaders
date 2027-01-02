package rip.antimatter.shaders.vk;

import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.blaze3d.vertex.VertexFormatElement;
import com.mojang.renderpearl.backend.vulkan.VulkanConst;
import rip.antimatter.shaders.glsl.Stage;
import rip.antimatter.shaders.glsl.Surroundings;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkDescriptorSetLayoutBinding;
import org.lwjgl.vulkan.VkDescriptorSetLayoutCreateInfo;

import java.nio.LongBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Where vertices come from and what a draw brings along, as text around a pack program. Everything of a draw is in
 * descriptor set 1 (one layout for all programs) and in {@link Program#PUSH} bytes of push constants.
 */
final class Geometry implements Surroundings {
    // ---- set 1
    static final int B_TRANSFORMS = 0, B_PASS = 1, B_ALBEDO = 2, B_LIGHT = 3, B_NORMALS = 4, B_SPECULAR = 5, B_TEXELS = 6, B_STATES = 7, B_TAGS = 8, B_VERTICES = 9, B_CLOUDS = 10, BINDINGS = 11;
    static final int[] TYPES = {VK12.VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER_DYNAMIC, VK12.VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER_DYNAMIC, 1, 1, 1, 1, VK12.VK_DESCRIPTOR_TYPE_UNIFORM_TEXEL_BUFFER,
            VK12.VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, VK12.VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, VK12.VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, VK12.VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER};
    /** Bytes of the pass block below. */
    static final int PASS_SIZE = 64 * 6 + 32 + 16;
    private static long layout;

    static synchronized long layout() {
        if (layout == 0) {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                var b = VkDescriptorSetLayoutBinding.calloc(BINDINGS, stack);
                for (int i = 0; i < BINDINGS; i++) b.get(i).binding(i).descriptorCount(1).descriptorType(TYPES[i]).stageFlags(VK12.VK_SHADER_STAGE_ALL_GRAPHICS);
                LongBuffer out = stack.callocLong(1);
                Gpu.check(VK12.vkCreateDescriptorSetLayout(Gpu.dev, VkDescriptorSetLayoutCreateInfo.calloc(stack).sType$Default().pBindings(b), null, out));
                layout = out.get(0);
            }
        }
        return layout;
    }

    static synchronized void end() {
        long l = layout;
        layout = 0;
        if (l != 0) Gpu.later(() -> VK12.vkDestroyDescriptorSetLayout(Gpu.dev, l, null));
    }

    private static final String PUSH = """
            layout(push_constant) uniform am_PushBlock {
                int am_RenderStage;
                int am_FirstWord;
                ivec2 am_AtlasSize;
                ivec4 am_BlendFunc;
                vec4 am_DrawColor;
                int am_DrawTag;
                int am_Words;
                int am_Flags;
                float am_Line;
            };
            """;
    /** Matrices of the stretch: the view with the walking sway in it, the projection as OpenGL has it. */
    private static final String PASS = """
            layout(std140, set = 1, binding = 1) uniform am_PassBlock {
                mat4 am_Projection;
                mat4 am_ProjectionInverse;
                mat4 am_Sway;
                mat4 am_SwayInverse;
                mat4 am_LandView;
                mat4 am_LandViewInverse;
                ivec4 am_CameraBlock;
                vec4 am_CameraPart;
                vec4 am_Screen;
            };
            """;
    private static final String TRANSFORMS = """
            layout(std140, set = 1, binding = 0) uniform am_TransformBlock {
                mat4 am_GameView;
                mat4 am_GameTexture;
                vec4 am_GameColor;
                vec3 am_GameOffset;
            };
            """;

    enum Kind { LAND, /** Distant Horizons' vertices, 16 bytes each. */ FAR, CLOUDS, FORMAT, LINES, SCREEN, /** A grid of points over the shadow map ({@link ShadowShape}). */ PROBE }

    /** What the pack says about vertex colours (shaders.properties), same for all its programs. */
    record Colour(boolean oldLighting, boolean separateAo, float aoLevel) {
    }

    final Kind kind;
    final VertexFormat format;
    private final boolean quads;
    private final Colour colour;
    /** Drawn into the shadow map: turned into the light's space already, and what is too far away to cast ({@link Tags}) goes nowhere. */
    private final boolean cast;
    /** Distant land for a program that knows only near land: it is told which block a rectangle stands for. */
    private final boolean joined;
    /** Antimatter's own land, which says which picture belongs to a corner instead of moving it a little. */
    private final boolean own;
    private final Set<String> has = new LinkedHashSet<>();
    private final Set<String> elements = new LinkedHashSet<>();
    private final String key;

    Geometry(Kind kind, VertexFormat format, boolean quads, Colour colour) {
        this(kind, format, quads, colour, false);
    }

    Geometry(Kind kind, VertexFormat format, boolean quads, Colour colour, boolean cast) {
        this(kind, format, quads, colour, cast, false);
    }

    Geometry(Kind kind, VertexFormat format, boolean quads, Colour colour, boolean cast, boolean joined) {
        this.kind = kind;
        this.joined = joined;
        own = kind == Kind.FAR && rip.antimatter.shaders.compat.DistantHorizons.own();
        this.cast = cast;
        this.quads = quads;
        this.format = format;
        this.colour = colour;
        if (format != null) for (VertexFormatElement e : format.getElements()) elements.add(e.name());
        if (kind == Kind.SCREEN) {
            has.addAll(List.of("am_Position", "am_UV0", "am_UV2", "am_ModelView", "am_ModelViewInverse", "am_Projection", "am_ProjectionInverse", "am_NormalMatrix", "am_TextureMatrix"));
        } else {
            has.addAll(List.of("am_Position", "am_Color", "am_UV0", "am_UV1", "am_UV2", "am_Normal", "am_ModelView", "am_ModelViewInverse", "am_Projection", "am_ProjectionInverse", "am_NormalMatrix",
                    "am_TextureMatrix", "am_RenderStage", "am_AtlasSize", "am_BlendFunc", "am_Albedo", "am_Lightmap", "am_Normals", "am_Specular", "am_Entity", "am_MidTex", "am_Tangent",
                    "am_EntityColor", "am_EntityId", "am_BlockEntityId", "am_ItemId", "am_Whose"));
            if (kind == Kind.LAND) has.add("am_MidBlock");
            if (kind == Kind.FAR) has.add("am_DhMaterial");
            if (kind == Kind.FAR && !joined) has.addAll(List.of("am_Coord1", "am_LightMatrix"));
        }
        StringBuilder places = new StringBuilder(); // the text reads corners by their places in the format
        if (format != null) for (VertexFormatElement e : format.getElements()) places.append('.').append(e.offset());
        key = kind + "|" + String.join(",", elements) + (format == null ? "" : places + "/" + format.getVertexSize()) + (kind == Kind.LAND ? "|" + colour + (LandData.COLOURED ? "|c" : "") : "") + (joined ? "|joined" : "") + (quads ? "|q" : "|t") + (cast ? "|cast" : "") + (kind == Kind.FAR ? own ? "|own" + java.util.Arrays.toString(rip.antimatter.api.LandBridge.blocks()) : "|2" : "") + "|23";
    }

    /** Its vertices say whose they are ({@link Tags}). */
    boolean tagged() {
        return kind == Kind.FORMAT && elements.contains("UV1");
    }

    @Override
    public Set<String> has() {
        return has;
    }

    @Override
    public String key() {
        return key;
    }

    /** The attributes the vertex stage reads, in the order of their locations. */
    private static final String[] NAMES = {"Position", "Color", "UV0", "UV1", "UV2", "Normal", "UV3", "LineWidth"}, GLSL = {"vec3", "vec4", "vec2", "ivec2", "ivec2", "vec3", "vec2", "float"};

    /** The vertex input of a pipeline made with this geometry. */
    Program.Vertices vertices() {
        if (kind == Kind.LAND) return new Program.Vertices(24, 1, new int[]{0, 1, 2}, new int[]{VK12.VK_FORMAT_R32G32B32_SINT, VK12.VK_FORMAT_R32_SFLOAT, VK12.VK_FORMAT_R32G32_SINT}, new int[]{0, 12, 16});
        // What only the corners of real chunks have is read from any place in the others, and not used there.
        if (kind == Kind.FAR) return own ? new Program.Vertices(16, 0, FAR_PLACES, FAR_FORMATS, new int[]{0, 8, 12, 0, 0}) : new Program.Vertices(16, 0, new int[]{0, 1, 2}, new int[]{FAR_FORMATS[0], FAR_FORMATS[1], FAR_FORMATS[2]}, new int[]{0, 8, 12});
        if (format == null) return Program.Vertices.NONE;
        List<int[]> a = new ArrayList<>();
        for (VertexFormatElement e : format.getElements()) for (int i = 0; i < NAMES.length; i++) if (NAMES[i].equals(e.name())) a.add(new int[]{i, VulkanConst.toVk(e.format()), e.offset()});
        int[] l = new int[a.size()], f = new int[a.size()], o = new int[a.size()];
        for (int i = 0; i < a.size(); i++) {
            l[i] = a.get(i)[0];
            f[i] = a.get(i)[1];
            o[i] = a.get(i)[2];
        }
        return new Program.Vertices(format.getVertexSize(), 0, l, f, o);
    }

    private static final int[] FAR_PLACES = {0, 1, 2, 3, 4}, FAR_FORMATS = {VK12.VK_FORMAT_R16G16B16A16_UINT, VK12.VK_FORMAT_R8G8B8A8_UNORM, VK12.VK_FORMAT_R8G8B8A8_UINT, VK12.VK_FORMAT_R8G8B8A8_UINT, VK12.VK_FORMAT_R16G16_UNORM};

    /** The same for the corners of real chunks far away ({@code LandClose}). */
    Program.Vertices real() {
        return own ? new Program.Vertices(24, 0, FAR_PLACES, FAR_FORMATS, new int[]{0, 8, 12, 16, 20}) : vertices();
    }

    private static boolean any(Set<String> needed, String... names) {
        for (String n : names) if (needed.contains(n)) return true;
        return false;
    }

    @Override
    public String glsl(Stage stage, Set<String> needed) {
        StringBuilder s = new StringBuilder();
        if (kind == Kind.SCREEN) {
            screen(s, stage, needed);
            return s.toString();
        }
        boolean vertex = stage == Stage.VERTEX;
        s.append(PUSH);
        s.append(PASS);
        // packs written for Iris find the light of distant land ready to use, 1/32 to 31/32, with nothing left for the matrix; a program for near land finds it as there, 0 to 240
        if (kind == Kind.FAR && !joined) s.append("#define am_LightMatrix mat4(1.0)\n#define am_Coord1 vec4((vec2(am_UV2) + 8.0) / 256.0, 0.0, 1.0)\n");
        boolean plain = kind == Kind.LAND || kind == Kind.FAR || kind == Kind.PROBE;
        if (!plain) s.append(TRANSFORMS);
        String view = plain ? "am_LandView" : "(am_Sway * am_GameView)", back = plain ? "am_LandViewInverse" : "(inverse(am_GameView) * am_SwayInverse)";
        if (cast) {
            // Iris hands things over in the light's own space here and says nothing is left to turn: packs that take the plain gl_Normal see that
            s.append("mat4 am_Light = ").append(view).append(";\n");
            view = back = "mat4(1.0)";
        }
        // variables, not macros: a pack may call a parameter like one of its matrices
        if (needed.contains("am_ModelView")) s.append("mat4 am_ModelView = ").append(view).append(";\n");
        if (needed.contains("am_ModelViewInverse")) s.append("mat4 am_ModelViewInverse = ").append(back).append(";\n");
        if (needed.contains("am_NormalMatrix")) s.append("mat3 am_NormalMatrix = mat3(").append(view).append(");\n");
        if (needed.contains("am_TextureMatrix")) s.append("mat4 am_TextureMatrix = ").append(plain ? "mat4(1.0)" : "(am_Flags & 2) != 0 ? mat4(1.0) : am_GameTexture").append(";\n");
        if (needed.contains("am_Albedo")) s.append("layout(set = 1, binding = 2) uniform sampler2D am_Albedo;\n");
        if (needed.contains("am_Lightmap")) s.append("layout(set = 1, binding = 3) uniform sampler2D am_Lightmap;\n");
        if (needed.contains("am_Normals")) s.append("layout(set = 1, binding = 4) uniform sampler2D am_Normals;\n");
        if (needed.contains("am_Specular")) s.append("layout(set = 1, binding = 5) uniform sampler2D am_Specular;\n");
        if (vertex) {
            globals(s, needed);
            if (kind == Kind.LAND) land(s, needed);
            else if (kind == Kind.FAR) far(s, needed);
            else if (kind == Kind.CLOUDS) clouds(s, needed);
            else if (kind == Kind.PROBE) points(s, needed);
            else format(s, needed);
        }
        return s.toString();
    }

    private static final Map<String, String> VERTEX_TYPES = new HashMap<>();

    static {
        String[][] t = {{"am_Position", "vec3"}, {"am_Color", "vec4"}, {"am_UV0", "vec2"}, {"am_UV1", "ivec2"}, {"am_UV2", "ivec2"}, {"am_Normal", "vec3"}, {"am_Entity", "vec4"}, {"am_MidTex", "vec4"},
                {"am_Tangent", "vec4"}, {"am_MidBlock", "vec4"}, {"am_EntityColor", "vec4"}, {"am_EntityId", "int"}, {"am_BlockEntityId", "int"}, {"am_ItemId", "int"}, {"am_Whose", "int"}, {"am_DhMaterial", "int"}};
        for (String[] p : t) VERTEX_TYPES.put(p[0], p[1]);
    }

    private static void globals(StringBuilder s, Set<String> needed) {
        for (String n : List.of("am_Position", "am_Color", "am_UV0", "am_UV1", "am_UV2", "am_Normal", "am_Entity", "am_MidTex", "am_Tangent", "am_MidBlock", "am_EntityColor", "am_EntityId", "am_BlockEntityId",
                "am_ItemId", "am_Whose", "am_DhMaterial")) {
            if (needed.contains(n)) s.append(VERTEX_TYPES.get(n)).append(' ').append(n).append(";\n");
        }
    }

    // ---- the full screen quad

    private static void screen(StringBuilder s, Stage stage, Set<String> needed) {
        if (needed.contains("am_ModelView")) s.append("const mat4 am_ModelView = mat4(1.0);\n");
        if (needed.contains("am_ModelViewInverse")) s.append("const mat4 am_ModelViewInverse = mat4(1.0);\n");
        if (needed.contains("am_NormalMatrix")) s.append("const mat3 am_NormalMatrix = mat3(1.0);\n");
        if (needed.contains("am_TextureMatrix")) s.append("const mat4 am_TextureMatrix = mat4(1.0);\n");
        // 0 to 1 becomes -1 to 1
        if (needed.contains("am_Projection")) s.append("const mat4 am_Projection = mat4(2.0, 0.0, 0.0, 0.0, 0.0, 2.0, 0.0, 0.0, 0.0, 0.0, -1.0, 0.0, -1.0, -1.0, 0.0, 1.0);\n");
        if (needed.contains("am_ProjectionInverse")) s.append("const mat4 am_ProjectionInverse = mat4(0.5, 0.0, 0.0, 0.0, 0.0, 0.5, 0.0, 0.0, 0.0, 0.0, -1.0, 0.0, 0.5, 0.5, 0.0, 1.0);\n");
        if (stage != Stage.VERTEX) return;
        globals(s, needed);
        s.append("void am_fetch() {\n    vec2 am_c = vec2(gl_VertexIndex & 1, gl_VertexIndex >> 1);\n");
        if (needed.contains("am_Position")) s.append("    am_Position = vec3(am_c, 0.0);\n");
        if (needed.contains("am_UV0")) s.append("    am_UV0 = am_c;\n");
        if (needed.contains("am_UV2")) s.append("    am_UV2 = ivec2(0);\n"); // no light: as Iris
        s.append("}\n");
    }

    // ---- land: pulled from the game's buffers

    private void land(StringBuilder s, Set<String> needed) {
        s.append("""
                layout(location = 0) in ivec3 am_ChunkPosition;
                layout(location = 2) in ivec2 am_BufferStart;
                layout(set = 1, binding = 6) uniform usamplerBuffer am_Land;
                """);
        boolean state = any(needed, "am_Entity", "am_MidBlock"), second = any(needed, "am_UV0", "am_Normal", "am_Tangent", "am_MidTex", "am_Color");
        if (state) s.append("layout(std430, set = 1, binding = 7) readonly buffer am_StateBlock { int am_States[]; };\n");
        if (LandData.COLOURED && any(needed, "am_Normal", "am_Tangent")) s.append("""
                vec3 am_unfold(vec2 e) {
                    vec3 v = vec3(e, 1.0 - abs(e.x) - abs(e.y));
                    float t = max(-v.z, 0.0);
                    v.xy += vec2(v.x >= 0.0 ? -t : t, v.y >= 0.0 ? -t : t);
                    return normalize(v);
                }
                """);
        s.append("""
                void am_fetch() {
                    int am_c = gl_VertexIndex & 3, am_at = am_BufferStart.x + (gl_VertexIndex >> 2) * 2;
                    uvec4 am_a = texelFetch(am_Land, am_at), am_b = texelFetch(am_Land, am_at + 1);
                    int am_q = am_BufferStart.y + int(am_b.y) * 8 + am_c * 2;
                    vec4 am_v = uintBitsToFloat(texelFetch(am_Land, am_q));
                    vec3 am_p = (vec3(uvec3(am_a.x, am_a.x >> 8u, am_a.x >> 16u) & 255u) - 7.0) / 15.0 + am_v.xyz;
                """);
        if (second) s.append("    uvec4 am_w = texelFetch(am_Land, am_q + 1);\n");
        if (needed.contains("am_Position")) s.append("    am_Position = am_p + vec3(am_ChunkPosition - am_CameraBlock.xyz) + am_CameraPart.xyz;\n");
        if (needed.contains("am_UV0")) s.append("    am_UV0 = vec2(am_v.w, uintBitsToFloat(am_w.x));\n");
        if (needed.contains("am_UV1")) s.append("    am_UV1 = ivec2(0, 10);\n");
        if (needed.contains("am_UV2")) s.append("    uint am_l = (am_c < 2 ? am_a.w : am_b.x) >> (16u * uint(am_c & 1));\n    am_UV2 = ivec2(am_l & 255u, am_l >> 8u & 255u);\n");
        if (needed.contains("am_Normal")) s.append(LandData.COLOURED ? "    am_Normal = am_unfold(unpackSnorm4x8(am_w.z).xy);\n" : "    am_Normal = unpackSnorm4x8(am_w.y).xyz;\n");
        if (needed.contains("am_Tangent")) s.append(LandData.COLOURED ? "    am_Tangent = vec4(am_unfold(vec2(unpackSnorm4x8(am_w.z).z, float(bitfieldExtract(int(am_w.z), 24, 7)) / 63.0)), (am_w.z >> 31u) != 0u ? -1.0 : 1.0);\n" : "    am_Tangent = unpackSnorm4x8(am_w.z);\n");
        if (needed.contains("am_MidTex")) s.append("    am_MidTex = vec4(vec2(am_w.w & 65535u, am_w.w >> 16u) / 65536.0, 0.0, 1.0);\n");
        if (needed.contains("am_Color")) {
            // The game keeps the tint apart from the brightness of a corner, which is face shade times smooth lighting.
            s.append("    vec3 am_t = vec3(uvec3(am_a.y >> 8u, am_a.y >> 16u, am_a.y >> 24u) & 255u) / 255.0;\n    float am_s = float(am_a.z >> (8u * uint(am_c)) & 255u) / 255.0;\n");
            if (colour.oldLighting() && !colour.separateAo() && colour.aoLevel() == 1f) {
                s.append("    am_Color = vec4(am_t * am_s, 1.0);\n");
            } else {
                s.append("    float am_f = max(float(am_b.w >> 16u & 255u), 1.0) / 255.0, am_o = min(am_s / am_f, 1.0);\n");
                if (colour.aoLevel() != 1f) s.append("    am_o = 1.0 - ").append(String.format(Locale.ROOT, "%.4f", Math.clamp(colour.aoLevel(), 0f, 1f))).append(" * (1.0 - am_o);\n");
                if (colour.oldLighting()) s.append("    am_t *= am_f;\n");
                s.append(colour.separateAo() ? "    am_Color = vec4(am_t, am_o);\n" : "    am_Color = vec4(am_t * am_o, 1.0);\n");
            }
            if (LandData.COLOURED) s.append("    am_Color *= vec4(unpackUnorm4x8(am_w.y).rgb, 1.0);\n");
            if (LandData.COLOURED && !colour.separateAo()) s.append("    am_Color.a = unpackUnorm4x8(am_w.y).a * float(am_a.y & 255u) / 255.0;\n");
        }
        if (state) s.append("    int am_id = am_States[min(am_b.z & 0xFFFFFFu, uint(am_States.length()) - 1u)];\n");
        if (needed.contains("am_Entity")) s.append("    am_Entity = vec4(float((am_id << 8 >> 8)), (am_b.z >> 24u) != 0u ? 1.0 : 0.0, 0.0, 1.0);\n");
        if (needed.contains("am_MidBlock")) s.append("    am_MidBlock = vec4((vec3(uvec3(am_b.w, am_b.w >> 4u, am_b.w >> 8u) & 15u) + 0.5 - am_p) * 64.0, float(uint(am_id) >> 24u));\n");
        none(s, needed);
        s.append("}\n");
    }

    // ---- land behind the game's own ({@link Distance})

    /**
     * As Distant Horizons describes its vertices: whole blocks from the mesh's corner (am_DrawColor brings that), light of the sky and of blocks in four
     * bits each, two bits for x and two for z that move a corner a hundredth of a block so that no sky shows through between two levels of detail.
     */
    private void far(StringBuilder s, Set<String> needed) {
        boolean block = joined && needed.contains("am_Entity");
        if (block) s.append("layout(std430, set = 1, binding = 7) readonly buffer am_StateBlock { int am_States[]; };\n");
        s.append("""
                layout(location = 0) in uvec4 am_FarPlace;
                layout(location = 1) in vec4 am_FarColor;
                layout(location = 2) in uvec4 am_FarKind;
                """);
        if (own) s.append("layout(location = 3) in uvec4 am_FarPart;\nlayout(location = 4) in vec2 am_FarUv;\n");
        if (own && block) s.append("const uint am_Kinds[16] = uint[](").append(java.util.Arrays.stream(rip.antimatter.api.LandBridge.blocks()).mapToObj(i -> i + "u").collect(java.util.stream.Collectors.joining(", "))).append(");\n");
        s.append("void am_fetch() {\n    uint am_m = ").append(own ? "0u" : "am_FarPlace.w >> 8u").append(";\n");
        if (own) s.append("    bool am_Real = (am_FarPlace.w >> 8u & 63u) == 63u;\n");
        if (needed.contains("am_Position")) s.append("    am_Position = vec3(am_FarPlace.xyz) + am_DrawColor.xyz + 0.01 * vec3((am_m & 1u) == 0u ? 0.0 : (am_m & 2u) == 0u ? 1.0 : -1.0, 0.0, (am_m & 16u) == 0u ? 0.0 : (am_m & 32u) == 0u ? 1.0 : -1.0);\n");
        // the game's water ends a ninth of a block below the block's edge: without this a thin line of the ground shows where the two meet
        if (joined && needed.contains("am_Position")) s.append("    if (am_FarKind.x == 12u").append(own ? " && !am_Real" : "").append(") am_Position.y -= 1.0 / 9.0;\n");
        if (own && needed.contains("am_Position")) s.append("    if (am_Real) am_Position += vec3(am_FarPart.xyz) / 256.0 - ((am_FarPart.w & 1u) != 0u ? vec3(greaterThan(am_FarPlace.xyz, uvec3(32767u))) * 65536.0 : vec3(0.0));\n");
        if (needed.contains("am_Color")) s.append("    am_Color = am_FarColor;\n");
        if (needed.contains("am_Normal")) s.append("    am_Normal = vec3[](vec3(0, -1, 0), vec3(0, 1, 0), vec3(0, 0, -1), vec3(0, 0, 1), vec3(-1, 0, 0), vec3(1, 0, 0))[min(am_FarKind.y, 5u)];\n");
        if (needed.contains("am_DhMaterial")) s.append("    am_DhMaterial = int(am_FarKind.x);\n");
        still(s, needed);
        if (block) s.append("    am_Entity = vec4(float(am_States[min(").append(own ? "am_Kinds[min(am_FarKind.x, 15u)]" : "am_FarKind.z | am_FarKind.w << 8u").append(", uint(am_States.length()) - 1u)] << 8 >> 8), am_FarKind.x == 12u ? 1.0 : 0.0, 2.0, 1.0);\n");
        if (needed.contains("am_UV2")) s.append("    am_UV2 = ivec2(am_FarPlace.w >> 4u & 15u, am_FarPlace.w & 15u) * 16;\n");
        s.append("}\n");
    }

    /** Land and clouds are nobody's. */
    private static void none(StringBuilder s, Set<String> needed) {
        if (needed.contains("am_EntityColor")) s.append("    am_EntityColor = vec4(0.0);\n");
        if (needed.contains("am_EntityId")) s.append("    am_EntityId = 0;\n");
        if (needed.contains("am_BlockEntityId")) s.append("    am_BlockEntityId = -1;\n");
        if (needed.contains("am_ItemId")) s.append("    am_ItemId = -1;\n");
        if (needed.contains("am_Whose")) s.append("    am_Whose = 0;\n");
    }

    // ---- the game's vertex formats

    /** Declares an attribute of the format, as am_vNAME: packs have a Color and a Normal of their own. */
    private String in(StringBuilder s, String name, String other) {
        if (!elements.contains(name)) return other;
        for (int i = 0; i < NAMES.length; i++) if (NAMES[i].equals(name)) s.append("layout(location = ").append(i).append(") in ").append(GLSL[i]).append(" am_v").append(name).append(";\n");
        return "am_v" + name;
    }

    private void format(StringBuilder s, Set<String> needed) {
        boolean tagged = elements.contains("UV1"), ids = any(needed, "am_EntityId", "am_BlockEntityId", "am_ItemId", "am_Whose");
        boolean corners = any(needed, "am_MidTex", "am_Tangent") && elements.contains("UV0") && kind == Kind.FORMAT && quads;
        boolean bare = quads && !elements.contains("Color") && !elements.contains("UV0"); // the end portal: packs expect it as other shader mods draw it, dim, with its stars moving over each side
        String position = in(s, "Position", "vec3(0.0)"), color = in(s, "Color", bare ? "((am_Flags & 4) != 0 ? vec4(0.075, 0.15, 0.2, 1.0) : vec4(1.0))" : "vec4(1.0)"),
                uv0 = in(s, "UV0", bare ? "((am_Flags & 4) != 0 ? vec2(((gl_VertexIndex - gl_BaseVertex + 1) >> 1) & 1, ((gl_VertexIndex - gl_BaseVertex) >> 1) & 1) * 0.2 + am_Line : vec2(0.0))" : "vec2(0.0)"), uv1 = in(s, "UV1", "ivec2(0, 10)"), uv2 = in(s, "UV2", "ivec2(240)"),
                normal = in(s, "Normal", "vec3(0.0, 1.0, 0.0)");
        in(s, "UV3", "");
        String width = in(s, "LineWidth", "1.0");
        if (ids || cast) s.append("layout(std430, set = 1, binding = 8) readonly buffer am_TagBlock { ivec4 am_Tags[]; };\n");
        if (corners) s.append("layout(std430, set = 1, binding = 9) readonly buffer am_VertexBlock { float am_Vertices[]; };\n");
        if (kind == Kind.LINES) s.append("int am_End = 0;\n");
        s.append("void am_fetch() {\n");
        if (needed.contains("am_Position")) s.append("    am_Position = ").append(position).append(kind == Kind.LINES ? " + am_vNormal * float(am_End)" : "").append(" + am_GameOffset;\n");
        if (needed.contains("am_Color")) s.append("    am_Color = (am_Flags & 32) != 0 ? am_DrawColor : ").append(color).append(" * am_GameColor * am_DrawColor;\n");
        if (needed.contains("am_UV0")) s.append("    am_UV0 = (am_Flags & 1) != 0 ? ").append(elements.contains("UV3") ? "am_vUV3" : uv0).append(" : ").append(uv0).append(";\n");
        if (needed.contains("am_UV1")) s.append("    am_UV1 = ").append(tagged ? "am_vUV1 & 15" : uv1).append(";\n");
        if (needed.contains("am_UV2")) s.append("    am_UV2 = ").append(uv2).append(";\n");
        if (needed.contains("am_Normal")) s.append("    am_Normal = ").append(kind == Kind.LINES ? "vec3(0.0, 1.0, 0.0)" : normal).append(";\n");
        if (needed.contains("am_Entity")) s.append("    am_Entity = vec4(0.0, 0.0, 0.0, 1.0);\n");
        if (corners) {
            int uv = 0, words = format.getVertexSize() / 4;
            for (VertexFormatElement e : format.getElements()) if (e.name().equals("UV0")) uv = e.offset() / 4;
            s.append("    int am_f = am_FirstWord + (gl_VertexIndex - ((gl_VertexIndex - gl_BaseVertex) & 3)) * ").append(words).append(";\n    vec2 am_uv[4];\n    vec3 am_ps[4];\n    for (int i = 0; i < 4; i++) {\n        int k = am_f + i * ").append(words)
                    .append(";\n        am_ps[i] = vec3(am_Vertices[k], am_Vertices[k + 1], am_Vertices[k + 2]);\n        am_uv[i] = vec2(am_Vertices[k + ").append(uv).append("], am_Vertices[k + ").append(uv + 1).append("]);\n    }\n");
        }
        if (needed.contains("am_MidTex")) s.append("    am_MidTex = vec4(").append(corners ? "(am_uv[0] + am_uv[1] + am_uv[2] + am_uv[3]) * 0.25" : uv0).append(", 0.0, 1.0);\n");
        if (needed.contains("am_Tangent")) {
            if (corners) {
                s.append("""
                            vec3 am_e1 = am_ps[1] - am_ps[0], am_e2 = am_ps[2] - am_ps[0];
                            vec2 am_d1 = am_uv[1] - am_uv[0], am_d2 = am_uv[2] - am_uv[0];
                            float am_det = am_d1.x * am_d2.y - am_d2.x * am_d1.y;
                            float am_r = am_det == 0.0 ? 1.0 : 1.0 / am_det;
                            vec3 am_tg = am_r * (am_d2.y * am_e1 - am_d1.y * am_e2), am_bt = am_r * (am_d1.x * am_e2 - am_d2.x * am_e1);
                            am_tg = dot(am_tg, am_tg) > 0.0 ? normalize(am_tg) : vec3(1.0, 0.0, 0.0);
                        """);
                s.append("    am_Tangent = vec4(am_tg, dot(am_bt, cross(am_tg, ").append(normal).append(")) < 0.0 ? -1.0 : 1.0);\n");
            } else {
                s.append("    am_Tangent = vec4(1.0, 0.0, 0.0, 1.0);\n");
            }
        }
        if (needed.contains("am_EntityColor")) {
            // The game's overlay texture, computed: the upper rows are the red of a hurt mob, the lower ones the white flash by column.
            if (tagged) {
                s.append("    ivec2 am_o = am_vUV1 & 15;\n    am_EntityColor = (am_Flags & 8) != 0 ? vec4(0.0) : am_o.y < 8 ? vec4(1.0, 0.0, 0.0, 1.0 - 178.0 / 255.0)"
                        + " : vec4(1.0, 1.0, 1.0, am_o.x == 0 ? 0.0 : 1.0 - floor((1.0 - float(am_o.x) / 15.0 * 0.75) * 255.0) / 255.0);\n"); // nothing is exactly 0: 1.0 - 255.0 / 255.0 came out below it
            } else {
                s.append("    am_EntityColor = vec4(0.0);\n");
            }
        }
        if (ids || cast) {
            s.append(tagged ? "    int am_t = (am_vUV1.x >> 4 & 0xFFF) | (am_vUV1.y >> 4 & 0xFFF) << 12;\n    ivec4 am_i = am_Tags[am_t != 0 ? am_t : am_DrawTag];\n" : "    ivec4 am_i = am_Tags[am_DrawTag];\n");
            if (needed.contains("am_EntityId")) s.append("    am_EntityId = am_i.x;\n");
            if (needed.contains("am_BlockEntityId")) s.append("    am_BlockEntityId = am_i.y;\n");
            if (needed.contains("am_ItemId")) s.append("    am_ItemId = am_i.z;\n");
            if (needed.contains("am_Whose")) s.append("    am_Whose = am_i.w >> 12;\n");
            if (cast && needed.contains("am_Position")) s.append("    if ((am_i.w & 256) != 0) am_Position = vec3(1.0e6);\n"); // all corners in one point, and outside of every voxel map
        }
        if (cast) {
            if (needed.contains("am_Position")) s.append("    am_Position = (am_Light * vec4(am_Position, 1.0)).xyz;\n");
            if (needed.contains("am_Normal")) s.append("    am_Normal = mat3(am_Light) * am_Normal;\n");
            if (needed.contains("am_Tangent")) s.append("    am_Tangent.xyz = mat3(am_Light) * am_Tangent.xyz;\n");
        }
        s.append("}\n");
        if (kind == Kind.LINES) {
            // As the game does it: the line's two ends on the screen, moved apart by its width.
            s.append("vec4 am_widen(vec4 a, vec4 b) {\n    vec3 n1 = a.xyz / a.w, n2 = b.xyz / b.w;\n    vec2 d = (n2.xy - n1.xy) * am_Screen.xy;\n    d = dot(d, d) > 0.0 ? normalize(d) : vec2(1.0, 0.0);\n"
                    + "    vec2 o = vec2(-d.y, d.x) * ").append(width).append(" * am_Line / am_Screen.xy;\n    if (o.x < 0.0) o = -o;\n    return vec4((n1 + vec3((gl_VertexIndex & 1) == 0 ? o : -o, 0.0)) * a.w, a.w);\n}\n");
        }
    }

    @Override
    public String mainBody() {
        return kind == Kind.LINES ? "    am_End = 1;\n    am_fetch();\n    am_inputs();\n    am_main();\n    vec4 am_far = gl_Position;\n    am_End = 0;\n    am_fetch();\n    am_inputs();\n    am_main();\n"
                + "    gl_Position = am_widen(gl_Position, am_far);\n" : Surroundings.super.mainBody() + (kind == Kind.PROBE ? "    am_Found[gl_VertexIndex] = gl_Position;\n    gl_PointSize = 1.0;\n" : "");
    }

    // ---- points over the shadow map, closer together towards its middle

    private static void points(StringBuilder s, Set<String> needed) {
        s.append("layout(std430, set = 1, binding = 9) writeonly buffer am_FoundBlock { vec4 am_Found[]; };\nvoid am_fetch() {\n    vec2 am_g = vec2(gl_VertexIndex % ").append(ShadowShape.GRID)
                .append(", gl_VertexIndex / ").append(ShadowShape.GRID).append(") / ").append((ShadowShape.GRID - 1) / 2).append(".0 - 1.0;\n    vec4 am_p = am_LandViewInverse * (am_ProjectionInverse * vec4(am_g * abs(am_g), 0.0, 1.0));\n");
        if (needed.contains("am_Position")) s.append("    am_Position = am_p.xyz / am_p.w;\n");
        if (needed.contains("am_Color")) s.append("    am_Color = vec4(1.0);\n");
        if (needed.contains("am_Normal")) s.append("    am_Normal = vec3(0.0, 1.0, 0.0);\n");
        still(s, needed);
        s.append("}\n");
    }

    /** What clouds and points have no other value for. */
    private static void still(StringBuilder s, Set<String> needed) {
        if (needed.contains("am_UV0")) s.append("    am_UV0 = vec2(0.5);\n");
        if (needed.contains("am_UV1")) s.append("    am_UV1 = ivec2(0, 10);\n");
        if (needed.contains("am_UV2")) s.append("    am_UV2 = ivec2(240);\n");
        if (needed.contains("am_Entity")) s.append("    am_Entity = vec4(0.0, 0.0, 0.0, 1.0);\n");
        if (needed.contains("am_MidTex")) s.append("    am_MidTex = vec4(0.5, 0.5, 0.0, 1.0);\n");
        if (needed.contains("am_Tangent")) s.append("    am_Tangent = vec4(1.0, 0.0, 0.0, 1.0);\n");
        none(s, needed);
    }

    // ---- clouds: pulled as the game does

    private static void clouds(StringBuilder s, Set<String> needed) {
        s.append("""
                layout(std140, set = 1, binding = 10) uniform am_CloudBlock { vec4 am_CloudColor; vec3 am_CloudOffset; vec3 am_CellSize; };
                layout(set = 1, binding = 6) uniform isamplerBuffer am_CloudFaces;
                const vec3 am_CloudNormals[6] = vec3[](vec3(0, -1, 0), vec3(0, 1, 0), vec3(0, 0, -1), vec3(0, 0, 1), vec3(-1, 0, 0), vec3(1, 0, 0));
                const float am_CloudShade[6] = float[](0.7, 1.0, 0.8, 0.8, 0.9, 0.9);
                void am_fetch() {
                    int am_c = gl_VertexIndex & 3, am_f = (gl_VertexIndex >> 2) * 3;
                    int am_x = texelFetch(am_CloudFaces, am_f).r, am_z = texelFetch(am_CloudFaces, am_f + 1).r, am_d = texelFetch(am_CloudFaces, am_f + 2).r, am_s = am_d & 7;
                    bool am_in = (am_d & 16) != 0;
                    am_x = am_x << 1 | (am_d & 128) >> 7;
                    am_z = am_z << 1 | (am_d & 64) >> 6;
                    int am_i = am_s * 4 + (am_in ? 3 - am_c : am_c);
                    vec3 am_v = vec3(0xF03CC3 >> am_i & 1, 0x6666F0 >> am_i & 1, 0xC3F066 >> am_i & 1);
                """);
        if (needed.contains("am_Position")) s.append("    am_Position = am_v * am_CellSize + vec3(am_x, 0, am_z) * am_CellSize + am_CloudOffset;\n");
        if (needed.contains("am_Color")) s.append("    am_Color = vec4(vec3((am_d & 32) != 0 ? 1.0 : am_CloudShade[am_s]), 1.0) * am_CloudColor;\n");
        if (needed.contains("am_Normal")) s.append("    am_Normal = am_in ? -am_CloudNormals[am_s] : am_CloudNormals[am_s];\n");
        still(s, needed);
        s.append("}\n");
    }
}
