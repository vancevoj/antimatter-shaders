package rip.antimatter.shaders.glsl;

import java.util.EnumMap;
import java.util.Map;

/** A pack program and what it is for: the translator's input. */
public final class ProgramSpec {
    public enum Kind { GBUFFERS, SHADOW, FULLSCREEN, COMPUTE }

    /** For messages and dumps: gbuffers_terrain, composite3, shadowcomp_a. */
    public String name;
    public Kind kind = Kind.GBUFFERS;
    /** Stage to text as the pack wrote it: includes expanded, options applied, #version and preprocessor lines still in it. */
    public final Map<Stage, String> sources = new EnumMap<>(Stage.class);
    /** Standard macros (MC_VERSION ...), as ShaderPack.standard() gives them. */
    public Map<String, String> macros = Map.of();
    /** Fragment output slot (gl_FragData index, declared location) to Vulkan attachment, -1 dropped; null: slot = attachment. */
    public int[] attachments;
    /**
     * Output 0 is tested: {@code if (alpha < am_AlphaTest) discard}, am_AlphaTest being specialization constant 0 (float).
     * Not when the pack reads alphaTestRef itself: then only that is the constant.
     */
    public boolean alphaTest;
    /** Also wanted: the fragment stage that only knows where there is a pixel ({@link Translated#bare}). */
    public boolean bare;
    public Surroundings around;
    /** Names of textures and images the pack brings itself for such a program. */
    public java.util.Set<String> textures = java.util.Set.of();
    public UniformLayout uniforms;
}
