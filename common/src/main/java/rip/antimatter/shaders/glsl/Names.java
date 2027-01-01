package rip.antimatter.shaders.glsl;

import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/** The tables of the translation: old names, what they are called now, and what stands in for them. */
final class Names {
    private Names() {
    }

    /** Where a canonical name (see {@link Surroundings}) lives. */
    enum Scope { VERTEX, FLAT, ALL, SAMPLER }

    /** {@code fallback}: its value when the surroundings do not have it. */
    record Canonical(String type, Scope scope, String fallback, String... needs) {
    }

    /** A macro of ours: its text and the names in it. */
    record Define(String text, String... needs) {
    }

    static final Map<String, Canonical> CANONICAL = new LinkedHashMap<>();
    static final Map<String, Define> DEFINES = new LinkedHashMap<>();
    /** gl_ names that become one name: every stage, vertex stage, fragment stage. */
    static final Map<String, String> GL = new HashMap<>(), GL_VERTEX = new HashMap<>(), GL_FRAGMENT = new HashMap<>();
    /** Vertex attributes and uniforms that have a canonical name. */
    static final Map<String, String> ATTRIBUTES = new HashMap<>(), UNIFORMS = new HashMap<>(), SAMPLERS = new HashMap<>();
    /** Samplers with something behind them in a program that draws the world. Any other name is the first unit's there, the texture of the draw: colortex0 to 3 and their old names too. */
    static final java.util.regex.Pattern IN_WORLD = java.util.regex.Pattern.compile("gaux[1-4]|colortex(?:[4-9]|1\\d)|g?depthtex\\d?|shadow\\w*|watershadow|noisetex|dh[A-Z]\\w*");
    /** Functions that are called differently now. */
    static final Map<String, String> FUNCTIONS = new HashMap<>();
    /** Names of today's functions that old packs use for variables. */
    static final Set<String> TAKEN = new HashSet<>();
    /** Words nobody may use as a name in GLSL 4.60 for Vulkan. */
    static final Set<String> RESERVED = Set.of("common", "partition", "active", "asm", "class", "union", "enum", "typedef", "template", "this",
            "resource", "goto", "inline", "noinline", "public", "static", "extern", "external", "interface", "long", "short", "half", "fixed",
            "unsigned", "superp", "input", "output", "hvec2", "hvec3", "hvec4", "fvec2", "fvec3", "fvec4", "sampler3DRect", "filter", "sizeof",
            "cast", "namespace", "using", "sampler", "samplerShadow", "texture1D", "texture2D", "texture3D", "textureCube", "texture2DArray",
            "texture1DArray", "texture2DRect", "textureBuffer", "texture2DMS", "itexture2D", "utexture2D", "itexture3D", "utexture3D", "subpassInput");
    /** Words that are qualifiers before another word, and names anywhere else (they came with GLSL 4.00 to 4.30). */
    static final Set<String> SOFT = Set.of("sample", "patch", "buffer", "shared", "precise", "coherent", "volatile", "restrict", "readonly",
            "writeonly", "subroutine", "flat", "smooth", "centroid", "noperspective", "invariant");
    /** Extensions the compiler knows and packs may really need; the others are part of 4.60 or of no use. */
    static final Set<String> EXTENSIONS = Set.of("GL_KHR_shader_subgroup_basic", "GL_KHR_shader_subgroup_vote", "GL_KHR_shader_subgroup_arithmetic",
            "GL_KHR_shader_subgroup_ballot", "GL_KHR_shader_subgroup_shuffle", "GL_KHR_shader_subgroup_shuffle_relative",
            "GL_KHR_shader_subgroup_clustered", "GL_KHR_shader_subgroup_quad", "GL_EXT_shader_explicit_arithmetic_types",
            "GL_EXT_shader_explicit_arithmetic_types_int8", "GL_EXT_shader_explicit_arithmetic_types_int16",
            "GL_EXT_shader_explicit_arithmetic_types_int32", "GL_EXT_shader_explicit_arithmetic_types_int64",
            "GL_EXT_shader_explicit_arithmetic_types_float16", "GL_EXT_shader_explicit_arithmetic_types_float32", "GL_EXT_shader_16bit_storage",
            "GL_EXT_shader_8bit_storage", "GL_EXT_shader_subgroup_extended_types_float16", "GL_EXT_shader_subgroup_extended_types_int8",
            "GL_EXT_shader_subgroup_extended_types_int16", "GL_EXT_shader_subgroup_extended_types_int64", "GL_ARB_gpu_shader_int64",
            "GL_EXT_nonuniform_qualifier", "GL_EXT_control_flow_attributes", "GL_EXT_scalar_block_layout", "GL_EXT_shader_atomic_float",
            "GL_EXT_shader_atomic_float2", "GL_EXT_shader_image_load_formatted", "GL_EXT_samplerless_texture_functions",
            "GL_ARB_shader_viewport_layer_array", "GL_EXT_shader_image_int64", "GL_EXT_shader_atomic_int64", "GL_NV_shader_subgroup_partitioned", "GL_NV_shader_atomic_int64");
    /** Extensions whose functions 4.60 has anyway: packs that ask for their macros get them. */
    static final Set<String> EXTENSION_MACROS = Set.of("GL_ARB_shader_texture_lod", "GL_ARB_explicit_attrib_location", "GL_ARB_shader_image_load_store",
            "GL_ARB_shader_storage_buffer_object", "GL_ARB_compute_shader", "GL_ARB_gpu_shader5", "GL_ARB_texture_gather",
            "GL_ARB_shader_bit_encoding", "GL_ARB_shading_language_packing", "GL_ARB_shading_language_420pack", "GL_ARB_derivative_control",
            "GL_ARB_texture_query_lod", "GL_ARB_texture_query_levels", "GL_ARB_shader_image_size", "GL_ARB_conservative_depth",
            "GL_ARB_uniform_buffer_object", "GL_ARB_separate_shader_objects", "GL_ARB_arrays_of_arrays", "GL_ARB_shader_precision",
            "GL_EXT_gpu_shader4", "GL_ARB_texture_cube_map_array", "GL_ARB_sample_shading");

    private static void canonical(String name, String type, Scope scope, String fallback, String... needs) {
        CANONICAL.put(name, new Canonical(type, scope, fallback, needs));
    }

    private static void define(String name, String text, String... needs) {
        DEFINES.put(name, new Define(text, needs));
    }

    static {
        canonical("am_Position", "vec3", Scope.VERTEX, "vec3(0.0)");
        canonical("am_Color", "vec4", Scope.VERTEX, "vec4(1.0)");
        canonical("am_UV0", "vec2", Scope.VERTEX, "vec2(0.0)");
        canonical("am_UV1", "ivec2", Scope.VERTEX, "ivec2(0, 10)");
        canonical("am_UV2", "ivec2", Scope.VERTEX, "ivec2(240, 240)");
        canonical("am_Normal", "vec3", Scope.VERTEX, "vec3(0.0, 1.0, 0.0)");
        canonical("am_Entity", "vec4", Scope.VERTEX, "vec4(0.0, 0.0, 0.0, 1.0)");
        canonical("am_MidTex", "vec4", Scope.VERTEX, "vec4(am_UV0, 0.0, 1.0)", "am_UV0");
        canonical("am_Tangent", "vec4", Scope.VERTEX,
                "vec4(normalize(abs(am_Normal.y) > 0.9 ? vec3(1.0, 0.0, 0.0) : cross(vec3(0.0, 1.0, 0.0), am_Normal)), 1.0)", "am_Normal");
        canonical("am_MidBlock", "vec4", Scope.VERTEX, "vec4(0.0)");
        canonical("am_Velocity", "vec3", Scope.VERTEX, "vec3(0.0)");
        canonical("am_DhMaterial", "int", Scope.VERTEX, "0");
        canonical("am_EntityColor", "vec4", Scope.FLAT, "vec4(0.0)");
        canonical("am_EntityId", "int", Scope.FLAT, "0");
        canonical("am_BlockEntityId", "int", Scope.FLAT, "-1");
        canonical("am_ItemId", "int", Scope.FLAT, "-1");
        canonical("am_Whose", "int", Scope.FLAT, "0");
        for (String m : new String[]{"am_ModelView", "am_ModelViewInverse", "am_Projection", "am_ProjectionInverse", "am_TextureMatrix"}) {
            canonical(m, "mat4", Scope.ALL, "mat4(1.0)");
        }
        canonical("am_NormalMatrix", "mat3", Scope.ALL, "mat3(1.0)");
        canonical("am_RenderStage", "int", Scope.ALL, "0");
        canonical("am_AtlasSize", "ivec2", Scope.ALL, "ivec2(0)");
        canonical("am_BlendFunc", "ivec4", Scope.ALL, "ivec4(0)");
        for (String s : new String[]{"am_Albedo", "am_Lightmap", "am_Normals", "am_Specular"}) {
            canonical(s, "sampler2D", Scope.SAMPLER, null);
        }

        define("am_Vertex", "vec4(am_Position, 1.0)", "am_Position");
        define("am_Coord0", "vec4(am_UV0, 0.0, 1.0)", "am_UV0");
        define("am_Coord1", "vec4(vec2(am_UV2), 0.0, 1.0)", "am_UV2");
        define("am_CoordZ", "vec4(0.0, 0.0, 0.0, 1.0)");
        define("am_MVP", "(am_Projection * am_ModelView)", "am_Projection", "am_ModelView");
        define("am_ftransform", "(am_Projection * (am_ModelView * vec4(am_Position, 1.0)))", "am_Projection", "am_ModelView", "am_Position");
        define("am_MVPInverse", "(am_ModelViewInverse * am_ProjectionInverse)", "am_ModelViewInverse", "am_ProjectionInverse");
        define("am_ModelViewT", "transpose(am_ModelView)", "am_ModelView");
        define("am_ProjectionT", "transpose(am_Projection)", "am_Projection");
        define("am_MVPT", "transpose(am_Projection * am_ModelView)", "am_Projection", "am_ModelView");
        define("am_ModelViewIT", "transpose(am_ModelViewInverse)", "am_ModelViewInverse");
        define("am_ProjectionIT", "transpose(am_ProjectionInverse)", "am_ProjectionInverse");
        // unit 1: light 0 to 240 to the middle of the light map's texels
        define("am_LightMatrix", "mat4(vec4(0.00390625, 0.0, 0.0, 0.0), vec4(0.0, 0.00390625, 0.0, 0.0), vec4(0.0, 0.0, 0.00390625, 0.0), vec4(0.03125, 0.03125, 0.03125, 1.0))");
        define("am_Identity", "mat4(1.0)");
        define("am_Zero4", "vec4(0.0)");
        define("am_One4", "vec4(1.0)");
        define("am_Zero3", "vec3(0.0)");
        define("am_InstanceID", "(gl_InstanceIndex - gl_BaseInstance)");
        define("am_max3(a, b, c)", "max(max(a, b), c)");
        define("am_min3(a, b, c)", "min(min(a, b), c)");
        define("am_mid3(a, b, c)", "max(min(a, b), min(max(a, b), c))");
        define("am_AlbedoSize", "textureSize(am_Albedo, 0)", "am_Albedo");

        String[][] all = {{"gl_ModelViewMatrix", "am_ModelView"}, {"gl_ProjectionMatrix", "am_Projection"}, {"gl_ModelViewProjectionMatrix", "am_MVP"},
                {"gl_ModelViewMatrixInverse", "am_ModelViewInverse"}, {"gl_ProjectionMatrixInverse", "am_ProjectionInverse"},
                {"gl_ModelViewProjectionMatrixInverse", "am_MVPInverse"}, {"gl_ModelViewMatrixTranspose", "am_ModelViewT"},
                {"gl_ProjectionMatrixTranspose", "am_ProjectionT"}, {"gl_ModelViewProjectionMatrixTranspose", "am_MVPT"},
                {"gl_ModelViewMatrixInverseTranspose", "am_ModelViewIT"}, {"gl_ProjectionMatrixInverseTranspose", "am_ProjectionIT"},
                {"gl_NormalMatrix", "am_NormalMatrix"}, {"gl_Fog", "am_Fog"}, {"gl_TexCoord", "am_TexCoord"}, {"gl_FogFragCoord", "am_FogFragCoord"},
                {"gl_DepthRange", "am_DepthRange"}, {"gl_TextureMatrix", "am_TexMats"}};
        for (String[] p : all) {
            GL.put(p[0], p[1]);
        }
        String[][] vertex = {{"gl_Vertex", "am_Vertex"}, {"gl_Color", "am_Color"}, {"gl_SecondaryColor", "am_Zero4"}, {"gl_Normal", "am_Normal"},
                {"gl_MultiTexCoord0", "am_Coord0"}, {"gl_MultiTexCoord1", "am_Coord1"}, {"gl_MultiTexCoord2", "am_Coord1"}, {"gl_MultiTexCoord3", "am_CoordZ"},
                {"gl_MultiTexCoord4", "am_CoordZ"}, {"gl_MultiTexCoord5", "am_CoordZ"}, {"gl_MultiTexCoord6", "am_CoordZ"}, {"gl_MultiTexCoord7", "am_CoordZ"},
                {"gl_FrontColor", "am_FrontColor"}, {"gl_BackColor", "am_Unused"}, {"gl_FrontSecondaryColor", "am_Unused"}, {"gl_BackSecondaryColor", "am_Unused"},
                {"gl_ClipVertex", "am_Unused"}, {"gl_VertexID", "gl_VertexIndex"}, {"gl_InstanceID", "am_InstanceID"}};
        for (String[] p : vertex) {
            GL_VERTEX.put(p[0], p[1]);
        }
        GL_FRAGMENT.put("gl_Color", "am_InColor");
        GL_FRAGMENT.put("gl_SecondaryColor", "am_Zero4");
        GL_FRAGMENT.put("gl_FragColor", "am_Frag0");

        String[][] attributes = {{"vaPosition", "am_Position"}, {"vaColor", "am_Color"}, {"vaUV0", "am_UV0"}, {"vaUV1", "am_UV1"}, {"vaUV2", "am_UV2"},
                {"vaNormal", "am_Normal"}, {"mc_Entity", "am_Entity"}, {"mc_midTexCoord", "am_MidTex"}, {"at_tangent", "am_Tangent"},
                {"at_midBlock", "am_MidBlock"}, {"at_velocity", "am_Velocity"}, {"dhMaterialId", "am_DhMaterial"}};
        for (String[] p : attributes) {
            ATTRIBUTES.put(p[0], p[1]);
        }
        String[][] uniforms = {{"modelViewMatrix", "am_ModelView"}, {"modelViewMatrixInverse", "am_ModelViewInverse"}, {"projectionMatrix", "am_Projection"},
                {"projectionMatrixInverse", "am_ProjectionInverse"}, {"normalMatrix", "am_NormalMatrix"}, {"textureMatrix", "am_TextureMatrix"},
                {"chunkOffset", "am_Zero3"}, {"modelOffset", "am_Zero3"}, {"colorModulator", "am_One4"}, {"entityColor", "am_EntityColor"},
                {"entityId", "am_EntityId"}, {"blockEntityId", "am_BlockEntityId"}, {"currentRenderedItemId", "am_ItemId"}, {"amWhose", "am_Whose"}, {"renderStage", "am_RenderStage"},
                {"atlasSize", "am_AtlasSize"}, {"blendFunc", "am_BlendFunc"}, {"alphaTestRef", "am_AlphaTest"}};
        for (String[] p : uniforms) {
            UNIFORMS.put(p[0], p[1]);
        }
        String[][] samplers = {{"texture", "am_Albedo"}, {"tex", "am_Albedo"}, {"gtexture", "am_Albedo"}, {"lightmap", "am_Lightmap"},
                {"normals", "am_Normals"}, {"specular", "am_Specular"}};
        for (String[] p : samplers) {
            SAMPLERS.put(p[0], p[1]);
        }

        for (String d : new String[]{"1D", "2D", "3D", "Cube", "2DRect", "1DArray", "2DArray", "CubeArray"}) {
            FUNCTIONS.put("texture" + d, "texture");
            for (String e : new String[]{"", "EXT", "ARB"}) {
                FUNCTIONS.put("texture" + d + "Lod" + e, "textureLod");
                FUNCTIONS.put("texture" + d + "Grad" + e, "textureGrad");
                FUNCTIONS.put("texture" + d + "ProjLod" + e, "textureProjLod");
                FUNCTIONS.put("texture" + d + "ProjGrad" + e, "textureProjGrad");
            }
            FUNCTIONS.put("texture" + d + "Proj", "textureProj");
            FUNCTIONS.put("texture" + d + "Offset", "textureOffset");
            FUNCTIONS.put("texture" + d + "LodOffset", "textureLodOffset");
            FUNCTIONS.put("texture" + d + "GradOffset", "textureGradOffset");
            FUNCTIONS.put("texelFetch" + d, "texelFetch");
            FUNCTIONS.put("texelFetch" + d + "Offset", "texelFetchOffset");
            FUNCTIONS.put("textureSize" + d, "textureSize");
        }
        FUNCTIONS.put("textureQueryLOD", "textureQueryLod");
        TAKEN.addAll(FUNCTIONS.values());
        TAKEN.add("textureGather");
        FUNCTIONS.put("shadow2D", "am_shadow2D");
        FUNCTIONS.put("shadow2DLod", "am_shadow2DLod");
        FUNCTIONS.put("shadow2DProj", "am_shadow2DProj");
        FUNCTIONS.put("shadow2DGradARB", "am_shadow2DGrad");
        FUNCTIONS.put("shadow2DGrad", "am_shadow2DGrad");
        FUNCTIONS.put("shadow2DOffset", "am_shadow2DOffset");
    }

    /** Functions that take a float for their later arguments with any vector first. */
    static final Set<String> MIXED = Set.of("min", "max", "mod", "clamp", "mix");

    /** Functions of ours a pack can call by an old name, and some the pack may lack. */
    static final Map<String, String> HELPERS = Map.ofEntries(
            helper("am_shadow2D", """
                    vec4 am_shadow2D(sampler2DShadow s, vec3 c) { return vec4(texture(s, vec3(c.xy, clamp(c.z, 0.0, 1.0)))); }
                    vec4 am_shadow2D(sampler2D s, vec3 c) { return vec4(step(c.z, texture(s, c.xy).r)); }
                    """),
            helper("am_shadow2DLod", """
                    vec4 am_shadow2DLod(sampler2DShadow s, vec3 c, float l) { return vec4(textureLod(s, vec3(c.xy, clamp(c.z, 0.0, 1.0)), l)); }
                    vec4 am_shadow2DLod(sampler2D s, vec3 c, float l) { return vec4(step(c.z, textureLod(s, c.xy, l).r)); }
                    """),
            helper("am_shadow2DProj", """
                    vec4 am_shadow2DProj(sampler2DShadow s, vec4 c) { return vec4(textureProj(s, c)); }
                    """),
            helper("am_shadow2DGrad", """
                    vec4 am_shadow2DGrad(sampler2DShadow s, vec3 c, vec2 x, vec2 y) { return vec4(textureGrad(s, vec3(c.xy, clamp(c.z, 0.0, 1.0)), x, y)); }
                    """),
            // what is compared with a depth: OpenGL's depths are fractions and it keeps this between 0 and 1 as well, ours are floats. Behind the far end of the light's box all is lit
            helper("am_ref", """
                    float am_ref(float z) { return clamp(z, 0.0, 1.0); }
                    vec2 am_ref(vec2 c) { return c; }
                    vec3 am_ref(vec3 c) { return vec3(c.xy, clamp(c.z, 0.0, 1.0)); }
                    """),
            // OpenGL drivers ask whether x reaches the edge, Vulkan ones whether it stays below: another answer when one of them is no number
            helper("am_step", """
                    float am_step(float e, float x) { return x >= e ? 1.0 : 0.0; }
                    vec2 am_step(vec2 e, vec2 x) { return vec2(greaterThanEqual(x, e)); }
                    vec3 am_step(vec3 e, vec3 x) { return vec3(greaterThanEqual(x, e)); }
                    vec4 am_step(vec4 e, vec4 x) { return vec4(greaterThanEqual(x, e)); }
                    vec2 am_step(float e, vec2 x) { return vec2(greaterThanEqual(x, vec2(e))); }
                    vec3 am_step(float e, vec3 x) { return vec3(greaterThanEqual(x, vec3(e))); }
                    vec4 am_step(float e, vec4 x) { return vec4(greaterThanEqual(x, vec4(e))); }
                    """),
            // the direction of nothing is no number; whether a difference comes out as nothing or as almost nothing is up to the driver
            helper("am_normalize", """
                    float am_normalize(float v) { return sign(v); }
                    vec2 am_normalize(vec2 v) { return v * inversesqrt(max(dot(v, v), 1.2e-38)); }
                    vec3 am_normalize(vec3 v) { return v * inversesqrt(max(dot(v, v), 1.2e-38)); }
                    vec4 am_normalize(vec4 v) { return v * inversesqrt(max(dot(v, v), 1.2e-38)); }
                    """),
            // an offset that is no constant
            helper("am_textureOffset", """
                    vec4 am_textureOffset(sampler2D s, vec2 c, ivec2 o) { return texture(s, c + vec2(o) / vec2(textureSize(s, 0))); }
                    """),
            helper("am_textureLodOffset", """
                    vec4 am_textureLodOffset(sampler2D s, vec2 c, float l, ivec2 o) { return textureLod(s, c + vec2(o) / vec2(textureSize(s, int(l))), l); }
                    """),
            helper("am_texelFetchOffset", """
                    vec4 am_texelFetchOffset(sampler2D s, ivec2 c, int l, ivec2 o) { return texelFetch(s, c + o, l); }
                    """),
            // drivers take a single value where the language wants a vector
            helper("any", "bool any(bool b) { return b; }"),
            helper("all", "bool all(bool b) { return b; }"),
            // Distant Horizons' textures: there are none
            helper("dh_hasTexture", "bool dh_hasTexture() { return false; }"),
            helper("dh_sampleTexture", "vec4 dh_sampleTexture() { return vec4(1.0); }"));

    private static Map.Entry<String, String> helper(String name, String text) {
        return Map.entry(name, text);
    }

    /** Uniforms every loader has, by type: declared for packs that use one without saying so. */
    static final Map<String, String> KNOWN = new java.util.TreeMap<>();

    private static void known(String type, String names) {
        for (String n : names.split(" ")) {
            KNOWN.put(n, type);
        }
    }

    static {
        known("mat4", "gbufferModelView gbufferModelViewInverse gbufferPreviousModelView gbufferProjection gbufferProjectionInverse gbufferPreviousProjection "
                + "shadowModelView shadowModelViewInverse shadowProjection shadowProjectionInverse");
        known("vec3", "cameraPosition previousCameraPosition sunPosition moonPosition shadowLightPosition upPosition fogColor skyColor eyePosition relativeEyePosition");
        known("float", "viewWidth viewHeight aspectRatio near far frameTime frameTimeCounter rainStrength wetness sunAngle shadowAngle eyeAltitude screenBrightness "
                + "nightVision blindness darknessFactor darknessLightFactor playerMood centerDepthSmooth fogStart fogEnd fogDensity");
        known("int", "worldTime worldDay moonPhase frameCounter isEyeInWater hideGUI heldItemId heldItemId2 heldBlockLightValue heldBlockLightValue2 fogMode fogShape");
        known("ivec2", "eyeBrightness eyeBrightnessSmooth");
        StringBuilder s = new StringBuilder("depthtex0 depthtex1 depthtex2 shadowtex0 shadowtex1 shadowcolor0 shadowcolor1 noisetex gaux1 gaux2 gaux3 gaux4");
        for (int i = 0; i < 16; i++) {
            s.append(" colortex").append(i);
        }
        known("sampler2D", s.toString());
    }

    /** The pack's own word behind a name we changed because the word is taken. */
    static String original(String name) {
        return name.startsWith("am_n_") ? name.substring(5) : name;
    }
}
