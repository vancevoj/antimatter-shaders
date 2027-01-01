package rip.antimatter.shaders.fast;

import java.util.HashSet;

/** Host access to the v1 include resolver, frame functions and material entry point. */
public final class NativeSource {
    private NativeSource() {}

    public static String material(FastPack pack) {
        return pack.expand(pack.material, new HashSet<>())
                .replaceFirst("\\bvec4\\s+shade\\s*\\(\\s*(?:(?:in|inout)\\s+)?AmSurface\\b",
                        "vec4 shade(inout AmSurface");
    }

    /** The pack's {@code weather}, without what a material needs beside it. */
    public static String weather(FastPack pack) {
        return pack.expand(pack.weather, new HashSet<>());
    }

    public static String functions(FastPack pack) {
        return Codegen.frameReader(pack) + Codegen.HELPERS;
    }
}
