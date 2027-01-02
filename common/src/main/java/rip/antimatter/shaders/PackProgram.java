package rip.antimatter.shaders;

import rip.antimatter.shaders.glsl.Stage;
import rip.antimatter.shaders.pack.Cpp;
import rip.antimatter.shaders.pack.PackInfo;
import rip.antimatter.shaders.pack.ShaderPack;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.lwjgl.BufferUtils;

import static org.lwjgl.opengl.GL11.*;
import static org.lwjgl.opengl.GL20.*;

/** Compile compatibility-profile sources directly. Attribute numbers agree with the client's terrain uploader. */
final class PackProgram implements AutoCloseable {
    private static final Pattern VERSION = Pattern.compile("(?m)^[ \\t]*#\\s*version\\s+[0-9]+[^\\n]*");
    private static final String[] FORMATS = {
            "R8", "RG8", "RGB8", "RGBA8", "R8_SNORM", "RG8_SNORM", "RGB8_SNORM", "RGBA8_SNORM",
            "R16", "RG16", "RGB16", "RGBA16", "R16_SNORM", "RG16_SNORM", "RGB16_SNORM", "RGBA16_SNORM",
            "R16F", "RG16F", "RGB16F", "RGBA16F", "R32F", "RG32F", "RGB32F", "RGBA32F",
            "R8I", "RG8I", "RGB8I", "RGBA8I", "R8UI", "RG8UI", "RGB8UI", "RGBA8UI",
            "R16I", "RG16I", "RGB16I", "RGBA16I", "R16UI", "RG16UI", "RGB16UI", "RGBA16UI",
            "R32I", "RG32I", "RGB32I", "RGBA32I", "R32UI", "RG32UI", "RGB32UI", "RGBA32UI",
            "RGB332", "RGB5_A1", "RGB10_A2", "R11F_G11F_B10F", "RGB9_E5", "SRGB8", "SRGB8_ALPHA8"
    };

    static final class Input {
        final String name;
        final int location, type;

        Input(String name, int location, int type) {
            this.name = name;
            this.location = location;
            this.type = type;
        }
    }

    private static String source(String raw, Map<String, String> macros, boolean line) {
        // Old packs sometimes request newer built-ins in a compatibility shader.
        if (raw.contains("gl_VertexID") || raw.contains("attribute int") || raw.contains("attribute ivec"))
            raw = raw.replaceFirst("(?m)^[ \\t]*#\\s*version\\s+1[12]0\\b[^\\n]*", "#version 330 compatibility");
        StringBuilder code = new StringBuilder(raw.length() + 4096);
        Matcher version = VERSION.matcher(raw);
        int skip = 0;
        if (version.find()) {
            code.append(version.group().trim()).append('\n');
            skip = version.end();
        } else code.append("#version 120\n");
        for (Map.Entry<String, String> m : macros.entrySet()) {
            String key = m.getKey();
            if (!key.startsWith("MC_GL_") || raw.contains(key))
                code.append("#define ").append(key).append(' ').append(m.getValue()).append('\n');
        }
        for (int i = 0; i < FORMATS.length; i++) {
            String value = FORMATS[i];
            if (raw.contains(value)) code.append("#define ").append(value).append(' ').append(i + 1).append('\n');
        }
        // The old line path gets its projection from the compatibility stack.
        if (line && raw.contains("projectionMatrix") && !raw.contains("uniform mat4 projectionMatrix"))
            code.append("#define projectionMatrix gl_ProjectionMatrix\n");
        if (line && raw.contains("modelViewMatrix") && !raw.contains("uniform mat4 modelViewMatrix"))
            code.append("#define modelViewMatrix gl_ModelViewMatrix\n");
        if (line) {
            code.append("#define vaPosition gl_Vertex.xyz\n#define vaNormal gl_Normal\n")
                .append("#define vaColor gl_Color\n#define vaUV0 gl_MultiTexCoord0.xy\n")
                .append("#define vaUV2 ivec2(gl_MultiTexCoord1.xy)\n");
        }
        if (raw.contains("clamp("))
            raw = raw.replaceAll("(\\bclamp\\s*\\([^,;\\n]+,\\s*)(-?\\d+)(\\s*,\\s*-?\\d+\\.\\d*\\s*\\))", "$1$2.0$3");
        return code.append("#line 1\n").append(raw, skip, raw.length()).toString();
    }

    private static final Pattern EXTENSION = Pattern.compile("[ \\t]*#[ \\t]*extension[ \\t]+.*");

    // Some packs enable extensions in includes below declarations. Mesa and
    // other strict drivers require all active extensions before the first type.
    private static String extensions(String text, Map<String, String> standard) {
        if (!text.contains("extension")) return text;
        String[] lines = text.split("\\n", -1);
        java.util.Set<String> header = new java.util.LinkedHashSet<>();
        boolean[] live = null;
        for (int i = 1; i < lines.length; i++) {
            if (!EXTENSION.matcher(lines[i]).matches()) continue;
            if (live == null) {
                Cpp cpp = new Cpp(standard);
                for (String key : standard.keySet())
                    if (key.startsWith("MC_GL_")) cpp.macros.put(key.substring(3), "1");
                cpp.macros.put("__VERSION__", lines[0].replaceFirst("[^0-9]*([0-9]+).*", "$1"));
                live = cpp.liveMask(java.util.Arrays.asList(lines));
            }
            if (live[i]) header.add(lines[i].trim());
            lines[i] = "";
        }
        if (live == null) return text;
        lines[0] += "\n" + String.join("\n", header);
        return String.join("\n", lines);
    }

    static boolean sampler(int type) {
        return type >= 0x8b5d && type <= 0x8b64 || type >= 0x8dc0 && type <= 0x8dc5
                || type >= 0x8dc9 && type <= 0x8dd8 || type >= 0x9108 && type <= 0x910d;
    }

    private static int kind(Stage stage) {
        switch (stage) {
            case VERTEX: return GL_VERTEX_SHADER;
            case FRAGMENT: return GL_FRAGMENT_SHADER;
            case GEOMETRY: return 0x8dd9;
            case TESS_CONTROL: return 0x8e88;
            case TESS_EVAL: return 0x8e87;
            default: throw new IllegalArgumentException(stage.toString());
        }
    }

    final int id;
    final String name;
    final List<Input> samplers = new ArrayList<>(), values = new ArrayList<>();
    private boolean closed;

    PackProgram(ShaderPack pack, PackInfo.Program program) throws IOException {
        this(pack, program, false, false);
    }

    PackProgram(ShaderPack pack, PackInfo.Program program, boolean land, boolean water) throws IOException {
        this(pack, program, land, water, water && program.sources.size() == 2);
    }

    PackProgram(ShaderPack pack, PackInfo.Program program, boolean land, boolean water, boolean tile) throws IOException {
        name = program.name;
        id = glCreateProgram();
        if (id == 0) throw new IOException("Cannot create program " + name);
        boolean success = false;
        try {
            Map<Stage, String> sources = new java.util.EnumMap<>(Stage.class);
            for (Map.Entry<Stage, String> e : program.sources.entrySet()) {
                String text = source(e.getValue(), pack.standard(), name.equals("gbuffers_line") && e.getKey() == Stage.VERTEX);
                if (land) text = PackLand.source(text, e.getKey(), water, tile);
                sources.put(e.getKey(), extensions(text, pack.standard()));
            }
            link(sources);
            int max = glGetProgrami(id, GL_ACTIVE_UNIFORM_MAX_LENGTH);
            for (int i = 0, n = glGetProgrami(id, GL_ACTIVE_UNIFORMS); i < n; i++) {
                String key = glGetActiveUniform(id, i, max);
                if (key.startsWith("gl_")) continue;
                int type = glGetActiveUniformType(id, i);
                int location = glGetUniformLocation(id, key);
                if (location >= 0) (sampler(type) ? samplers : values).add(new Input(key, location, type));
            }
            success = true;
        } finally { if (!success) close(); }
    }

    private static boolean compile(int shader, String text) {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        ByteBuffer data = BufferUtils.createByteBuffer(bytes.length);
        data.put(bytes).flip();
        glShaderSource(shader, data);
        glCompileShader(shader);
        return glGetShaderi(shader, GL_COMPILE_STATUS) != GL_FALSE;
    }

    private static boolean modern(int shader, Stage stage, String text) {
        if (!org.lwjgl.opengl.GLContext.getCapabilities().OpenGL33) return false;
        String upgraded = text.startsWith("#version 120")
                ? VERSION.matcher(text).replaceFirst("#version 330 compatibility") : text;
        if (stage == Stage.VERTEX || stage == Stage.FRAGMENT)
            upgraded = upgraded.replaceAll("\\bflat\\s+varying\\b", stage == Stage.VERTEX ? "flat out" : "flat in");
        return !upgraded.equals(text) && compile(shader, upgraded);
    }

    private void link(Map<Stage,String> sources) throws IOException {
        // Include the attribute layout and every expanded stage in the cache key.
        java.nio.file.Path file = null;
        if (rip.antimatter.core.Feature.SHADER_CACHE.on()) {
            StringBuilder key = new StringBuilder();
            for (Map.Entry<Stage,String> e : sources.entrySet())
                key.append(e.getKey()).append('#').append(e.getValue().length()).append(':').append(e.getValue());
            file = ProgramCache.path("pack-attrs-10-14", key.toString());
            if (ProgramCache.load(id, file)) return;
            if (file != null) org.lwjgl.opengl.GL41.glProgramParameteri(id, org.lwjgl.opengl.GL41.GL_PROGRAM_BINARY_RETRIEVABLE_HINT, GL_TRUE);
        }
        for (Map.Entry<Stage, String> e : sources.entrySet()) {
            String stageFile = name + e.getKey().ending;
            int shader = glCreateShader(kind(e.getKey()));
            if (shader == 0) throw new IOException("Unsupported shader stage " + stageFile);
            try {
                String text = e.getValue();
                if (!compile(shader, text)) {
                    // Legacy packs sometimes declare 1.20 but use integer
                    // varyings. Retry only that stage on compatible drivers.
                    if (!modern(shader, e.getKey(), text))
                        throw new IOException(stageFile + ": " + glGetShaderInfoLog(shader, 1800).trim());
                }
                glAttachShader(id, shader);
            } finally { glDeleteShader(shader); }
        }
        glBindAttribLocation(id, 10, "mc_Entity");
        glBindAttribLocation(id, 11, "mc_midTexCoord");
        glBindAttribLocation(id, 12, "at_tangent");
        glBindAttribLocation(id, 13, "at_midBlock");
        glBindAttribLocation(id, 14, "at_velocity");
        glLinkProgram(id);
        if (glGetProgrami(id, GL_LINK_STATUS) == GL_FALSE)
            throw new IOException(name + ": " + glGetProgramInfoLog(id, 1800).trim());
        ProgramCache.save(id, file);
    }

    @Override public void close() {
        if (!closed) glDeleteProgram(id);
        closed = true;
    }
}
