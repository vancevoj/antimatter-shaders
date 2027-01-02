package rip.antimatter.shaders.glsl;

/**
 * Pack GLSL (OpenGL, 1.20 to 4.60, names of OptiFine and Iris) to Vulkan GLSL 460 to SPIR-V, with the shaderc the game
 * brings. Any thread, many at once.
 */
public interface PackCompiler {
    /** Throws ProgramError.CompileException (stage, message with the pack's own file lines) when the pack's code does not compile. */
    Translated compile(ProgramSpec spec);
}
