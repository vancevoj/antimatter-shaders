package ee.vance.antimatter.shaders;

import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import static org.lwjgl.opengl.GL11.GL_FALSE;
import static org.lwjgl.opengl.GL20.*;

/** A linked native stage. Locations are cached per link and discarded on reload. */
final class Program {
    final int id;
    private final Map<String, Integer> locations = new HashMap<String, Integer>();

    private static int compile(int kind, String path) throws IOException {
        String source = Buffers.read(path);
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
        String vertex = "water".equals(pass) || "land".equals(pass) ? "land.vsh" : "screen.vsh";
        id = glCreateProgram();
        if (id == 0) throw new IOException("Cannot link " + pass);
        int vs = 0, fs = 0;
        try {
            vs = compile(GL_VERTEX_SHADER, vertex);
            fs = compile(GL_FRAGMENT_SHADER, pack + "/" + pass + ".fsh");
            glAttachShader(id, vs);
            glAttachShader(id, fs);
            glLinkProgram(id);
            if (glGetProgrami(id, GL_LINK_STATUS) == GL_FALSE) throw new IOException(pass + " " + glGetProgramInfoLog(id, 2048));
            glDetachShader(id, vs);
            glDetachShader(id, fs);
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
