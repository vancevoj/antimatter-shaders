package rip.antimatter.shaders.glsl;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/** A pack program ready for Vulkan 1.2: the translator's output. Only what the program really uses is listed. */
public final class Translated {
    public enum Type { UNIFORMS, SAMPLER, IMAGE, STORAGE }

    /**
     * One resource of descriptor set 0. Binding 0 is always the uniform block (left out of the list when no stage uses it).
     * Set 1 belongs to the surroundings and is not listed.
     *
     * @param name   the pack's name (colortex4, shadowtex0HW, a custom texture or image, an SSBO's block name)
     * @param glsl   sampler2D, sampler2DShadow, usampler3D, image2D ...; empty for blocks
     * @param format layout format of an image (rgba16f), or null
     * @param index  for STORAGE the binding the pack wrote (bufferObject.N), else -1
     * @param stages Vulkan stage bits
     */
    public record Resource(Type type, int binding, String name, String glsl, String format, int index, int stages, boolean writes) {
    }

    /**
     * A loose uniform in the block at set 0, binding 0. {@code array}: elements, 0 for none; {@code init}: the text of the
     * declaration's initializer, or null.
     */
    public record Uniform(String name, String type, int array, String init, int offset) {
    }

    /** SPIR-V words by stage, entry point main. */
    public final Map<Stage, int[]> spirv = new EnumMap<>(Stage.class);
    /**
     * The fragment stage without its colours, when {@link ProgramSpec#bare} asked for it: it discards what the whole one discards and does nothing else.
     * Null: nobody asked, or the program sets the depth itself or writes to more than its colours.
     */
    public int[] bare;
    /** The Vulkan GLSL it was made from (dumps, error screen). */
    public final Map<Stage, String> glsl = new EnumMap<>(Stage.class);
    public final List<Resource> resources = new ArrayList<>();
    /** The loose uniforms at the places the finished code reads them from: UniformLayout's, or the program's own order without one. */
    public final List<Uniform> uniforms = new ArrayList<>();
    /** Canonical names the program asked its surroundings for. */
    public final java.util.Set<String> needed = new java.util.TreeSet<>();
    /** Attachments the fragment stage writes (bit = attachment). */
    public int written;
    /** Fragment output slots the program has (when it gives no draw buffers). */
    public int outputs;
    /** The fragment stage can discard or sets the depth: no early depth. */
    public boolean discards;
    /** SPIR-V capability numbers of all stages: which device features the program needs (62 subgroup ballots, 55 writes to images without a format ...). */
    public final java.util.Set<Integer> capabilities = new java.util.TreeSet<>();
    /** Compute: local size. */
    public int[] workGroup;
    public final List<String> warnings = new ArrayList<>();
}
