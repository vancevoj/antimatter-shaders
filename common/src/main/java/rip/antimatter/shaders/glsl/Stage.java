package rip.antimatter.shaders.glsl;

/** File extensions used in the shaders directory of a pack. */
public enum Stage {
    VERTEX(".vsh"), TESS_CONTROL(".tcs"), TESS_EVAL(".tes"), GEOMETRY(".gsh"), FRAGMENT(".fsh"), COMPUTE(".csh");

    public final String ending;

    Stage(String ending) { this.ending = ending; }
}
