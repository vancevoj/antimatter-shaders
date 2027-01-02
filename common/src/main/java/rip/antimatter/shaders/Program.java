package rip.antimatter.shaders;

import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import static org.lwjgl.opengl.GL11.GL_FALSE;
import static org.lwjgl.opengl.GL20.*;

/** A linked native stage. Locations are cached per link and discarded on reload. */
final class Program {
    final int id;
    private final Map<String, Integer> locations = new HashMap<String, Integer>();

    private static int compile(int kind, String path, String source) throws IOException {
        int shader = glCreateShader(kind);
        if (shader == 0) throw new IOException("Cannot create " + path);
        try {
            glShaderSource(shader, source);
            glCompileShader(shader);
            if (glGetShaderi(shader, GL_COMPILE_STATUS) == GL_FALSE) {
                throw new IOException(path + " " + glGetShaderInfoLog(shader, 2048));
            }
            return shader;
        } catch (IOException | RuntimeException | LinkageError failure) {
            glDeleteShader(shader);
            throw failure;
        }
    }

    Program(String pack, String pass) throws IOException {
        this(pack, pass, false);
    }

    Program(String pack, String pass, boolean cavern) throws IOException {
        this(pack, pass, cavern, "");
    }

    /** @param defines what the player's options are in the programs, a line for each */
    Program(String pack, String pass, boolean cavern, String defines) throws IOException {
        String vertex = "caster".equals(pass) ? "caster.vsh" : "water".equals(pass) || "land".equals(pass) ? "land.vsh" : "screen.vsh";
        id = glCreateProgram();
        if (id == 0) throw new IOException("Cannot link " + pass);
        int vs = 0, fs = 0;
        try {
            String fragment = "caster".equals(pass) ? "caster.fsh" : pack + "/" + pass + ".fsh";
            String v = Buffers.read(vertex), f = Buffers.read(fragment);
            if (!defines.isEmpty() && f.startsWith("#version")) f = f.substring(0, f.indexOf('\n') + 1) + defines + f.substring(f.indexOf('\n') + 1);
            // The other controls are uniforms so changing a value never invalidates the linked program.
            f = f.replace("#define EXPOSURE 1.0", "#define EXPOSURE nativeControls.x")
                    .replace("#define WATER_CLARITY 1.0", "#define WATER_CLARITY nativeControls.y")
                    .replace("#define SOFTNESS 0.68", "#define SOFTNESS nativeControls.z")
                    .replace("#define HAZE 1.0", "#define HAZE nativeControls.w");
            if (cavern) {
                // No daylight or screen-space passes. Both meshes read the
                // current game lightmap at the centers of its 16 by 16 texels.
                f = f.replaceFirst("(?m)^#define am_state .*", "#define am_state ivec4(0)");
                if (pass.equals("land") || pass.equals("water")) {
                    f = f.replace("in vec4 am_vLight;", "uniform sampler2D nativeLightmap;")
                            .replace("s.lightmap = am_vLight;",
                                    "s.lightmap = textureLod(nativeLightmap, (am_vLm * 15.0 + 0.5) / 16.0, 0.0);");
                }
            }
            if (pass.equals("land") || pass.equals("water")) {
                f = f.replace("#define am_lampTint(pos,normal,warm) (warm)", PlacedLights.SOURCE);
            }
            if (pass.equals("land")) f = f.replace("#include \"meadow.glsl\"", Buffers.read("meadow.glsl"));
            if (pass.equals("water")) f = f.replace("#include \"distantWater.glsl\"", Buffers.read("distantWater.glsl"));
            java.nio.file.Path file = ProgramCache.path(v, f);
            if (ProgramCache.load(id, file)) return;
            if (file != null) org.lwjgl.opengl.GL41.glProgramParameteri(id, org.lwjgl.opengl.GL41.GL_PROGRAM_BINARY_RETRIEVABLE_HINT, 1);
            vs = compile(GL_VERTEX_SHADER, vertex, v);
            fs = compile(GL_FRAGMENT_SHADER, fragment, f);
            glAttachShader(id, vs);
            glAttachShader(id, fs);
            glLinkProgram(id);
            if (glGetProgrami(id, GL_LINK_STATUS) == GL_FALSE) throw new IOException(pass + " " + glGetProgramInfoLog(id, 2048));
            glDetachShader(id, vs);
            glDetachShader(id, fs);
            ProgramCache.save(id, file);
        } catch (IOException | RuntimeException | LinkageError failure) {
            glDeleteProgram(id);
            throw failure;
        } finally {
            if (vs != 0) glDeleteShader(vs);
            if (fs != 0) glDeleteShader(fs);
        }
    }

    void close() { glDeleteProgram(id); }

    int find(String uniform) {
        Integer location = locations.get(uniform);
        if (location == null) {
            location = glGetUniformLocation(id, uniform);
            locations.put(uniform, location);
        }
        return location;
    }

    void i(String key, int value) {
        int at = find(key);
        if (at >= 0) glUniform1i(at, value);
    }

    void f(String key, float value) {
        int at = find(key);
        if (at >= 0) glUniform1f(at, value);
    }

    void position(String integers, String fractions, double[] xyz) {
        int i = find(integers), f = find(fractions);
        if (i < 0 && f < 0) return;
        int x = (int) Math.floor(xyz[0]), y = (int) Math.floor(xyz[1]), z = (int) Math.floor(xyz[2]);
        if (i >= 0) glUniform3i(i, x, y, z);
        if (f >= 0) glUniform3f(f, (float) (xyz[0] - x), (float) (xyz[1] - y), (float) (xyz[2] - z));
    }
}
