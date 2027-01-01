package rip.antimatter.shaders.glsl;

import java.util.Set;

/**
 * What the runtime puts around a pack program: where the vertex data comes from and the values of a draw. The translator
 * renames everything of the old fixed pipeline, of OptiFine and of Iris to the canonical names below, collects which of
 * them a stage really uses, and puts {@link #glsl} before the pack's text. It never knows about Minecraft's formats.
 *
 * <p>Canonical names (the text of {@link #glsl} declares every one that is asked for):
 * <pre>
 * Vertex stage, globals, filled by void am_fetch(), which the translator calls first in main:
 *   vec3 am_Position   relative to the camera's block grid or model, chunk offset already in it (chunkOffset is 0)
 *   vec4 am_Color      vertex colour as the pack is to see it (face shade, smooth lighting, colour modulator done)
 *   vec2 am_UV0        ivec2 am_UV1 (overlay, clean)   ivec2 am_UV2 (light, 0 to 240)   vec3 am_Normal
 *   vec4 am_Entity     mc_Entity                       vec4 am_MidTex   mc_midTexCoord
 *   vec4 am_Tangent    at_tangent                      vec4 am_MidBlock at_midBlock     vec3 am_Velocity at_velocity
 * Vertex stage, globals from am_fetch() that later stages may read too (the translator hands them on as flat varyings):
 *   vec4 am_EntityColor   int am_EntityId   int am_BlockEntityId   int am_ItemId (currentRenderedItemId)
 * Every stage:
 *   mat4 am_ModelView am_ModelViewInverse am_Projection am_ProjectionInverse am_TextureMatrix (unit 0)   mat3 am_NormalMatrix
 *     (projection as OpenGL has it: near -1, far 1)
 *   int am_RenderStage   ivec2 am_AtlasSize   ivec4 am_BlendFunc
 *   sampler2D am_Albedo (texture, tex, gtexture)   am_Lightmap (lightmap)   am_Normals (normals)   am_Specular (specular)
 *     (in full screen and compute programs only when {@link #has} names them)
 * </pre>
 * One that calls am_Coord1 (gl_MultiTexCoord1 and 2) or am_LightMatrix (gl_TextureMatrix[1] and [2]) its own has them in every text as #define.
 */
public interface Surroundings {
    /** The canonical names this geometry can give. A name that is missing here gets the translator's default. */
    Set<String> has();

    /** GLSL 460 text that declares the {@code needed} names for this stage (a subset of {@link #has}); in the vertex stage also {@code void am_fetch()}. */
    String glsl(Stage stage, Set<String> needed);

    /** Part of cache keys: equal surroundings give equal text. */
    String key();

    /**
     * What main does before the translator's own endings (emulated varyings before it, depth fix-up after it). The
     * translator writes {@code void am_inputs()} (globals of the pack's own types filled from the canonical names) and
     * {@code void am_main()} (the pack's main) and puts this text into the real main of the vertex stage.
     * Lines run the pack's main twice.
     */
    default String mainBody() {
        return "    am_fetch();\n    am_inputs();\n    am_main();\n";
    }
}
