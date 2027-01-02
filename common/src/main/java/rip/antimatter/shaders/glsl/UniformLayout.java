package rip.antimatter.shaders.glsl;

/**
 * Where the pack's loose uniforms live: one std140 block (set 0, binding 0), the same for every program of a pack,
 * written once a frame. A program declares only the members it uses, each with layout(offset = ...), so all programs
 * share one buffer. Implemented by the pack side (uniform/FrameBlock); the translator only asks for places.
 */
public interface UniformLayout {
    /**
     * The byte offset of a uniform, made on first use. Threads may ask at the same time. The same name asked for with
     * another type gets a place of its own (the value is converted when it is written). A name nobody knows gets a
     * place that stays 0, or the initializer.
     *
     * @param type  GLSL type as the pack wrote it (float, ivec2, mat4, bool ...)
     * @param array number of elements, 0 for none
     * @param init  text of the initializer in the declaration, or null
     */
    int offset(String name, String type, int array, String init);

    /** Bytes so far. Final once every program is translated. */
    int size();
}
