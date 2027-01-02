package rip.antimatter.shaders.render;

import rip.antimatter.shaders.pack.ProgramError;
import org.lwjgl.opengl.GL20C;
import org.lwjgl.opengl.GL32C;
import org.lwjgl.system.MemoryStack;

import java.nio.IntBuffer;
import java.util.HashMap;
import java.util.Map;

/**
 * Geometry stages ({@code .gsh}) of programs that draw the world. The game's shader instances know a vertex and a fragment
 * stage, and Antimatter's terrain store makes copies of them out of the sources the driver has. So the vertex source ends
 * with a line that names its geometry stage, and whatever is about to be linked with such a source gets that stage too.
 * Render thread, but for {@link #mark}.
 */
public final class GeometryStage {
    private static final String MARK = "// amGeometry ";
    private static final Map<String, String> SOURCES = new java.util.concurrent.ConcurrentHashMap<>();
    private static final Map<String, Integer> SHADERS = new HashMap<>();

    private GeometryStage() {
    }

    /** {@code vsh} with the name of this geometry stage in it. */
    static String mark(String vsh, String gsh) {
        String name = Long.toHexString(gsh.hashCode() * 31L + gsh.length()) + Integer.toHexString(new StringBuilder(gsh).reverse().toString().hashCode());
        SOURCES.put(name, gsh);
        return vsh + "\n" + MARK + name + "\n";
    }

    /** A program has its stages and is linked next (ShaderInstance.attachToProgram). */
    public static void attach(int program) {
        if (SOURCES.isEmpty()) return;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer n = stack.mallocInt(1), all = stack.mallocInt(8);
            GL20C.glGetAttachedShaders(program, n, all);
            for (int i = 0; i < n.get(0); i++) {
                int s = all.get(i);
                if (GL20C.glGetShaderi(s, GL20C.GL_SHADER_TYPE) != GL20C.GL_VERTEX_SHADER) continue;
                String text = GL20C.glGetShaderSource(s);
                int at = text.lastIndexOf(MARK);
                if (at < 0) return;
                String name = text.substring(at + MARK.length()).strip();
                String source = SOURCES.get(name);
                if (source != null) GL20C.glAttachShader(program, SHADERS.computeIfAbsent(name, k -> compile(source)));
                return;
            }
        }
    }

    private static int compile(String source) {
        int s = GL20C.glCreateShader(GL32C.GL_GEOMETRY_SHADER);
        GL20C.glShaderSource(s, rip.antimatter.shaders.glsl.Older.fit(source, rip.antimatter.shaders.Shaders.maxGlsl()));
        GL20C.glCompileShader(s);
        if (GL20C.glGetShaderi(s, GL20C.GL_COMPILE_STATUS) == 0) {
            String log = GL20C.glGetShaderInfoLog(s);
            GL20C.glDeleteShader(s);
            throw new ProgramError.CompileException("geometry", "geometry", log, "geometry stage: " + log.trim());
        }
        return s;
    }

    /** The pipeline they belong to is gone. */
    static void close() {
        for (int s : SHADERS.values()) GL20C.glDeleteShader(s);
        SHADERS.clear();
        SOURCES.clear();
    }
}
