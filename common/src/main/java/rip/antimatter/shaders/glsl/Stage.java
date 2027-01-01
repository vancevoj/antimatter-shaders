package rip.antimatter.shaders.glsl;

/** A shader stage of a pack program: its file ending, shaderc's kind and Vulkan's stage bit. */
public enum Stage {
    VERTEX(".vsh", 0, 1), TESS_CONTROL(".tcs", 4, 2), TESS_EVAL(".tes", 5, 4), GEOMETRY(".gsh", 3, 8), FRAGMENT(".fsh", 1, 16), COMPUTE(".csh", 2, 32);

    public final String ending;
    /** shaderc_glsl_*_shader. */
    public final int shaderc;
    /** VK_SHADER_STAGE_*_BIT. */
    public final int vulkan;

    Stage(String ending, int shaderc, int vulkan) {
        this.ending = ending;
        this.shaderc = shaderc;
        this.vulkan = vulkan;
    }
}
