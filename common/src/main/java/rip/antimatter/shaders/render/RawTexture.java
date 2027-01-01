package rip.antimatter.shaders.render;

import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL12C;
import org.lwjgl.opengl.GL31C;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;
import java.util.Locale;
import java.util.Map;

/**
 * A pack's raw texture data: {@code texture.<stage>.<sampler> = <path> <target> <internal format> <sizes> <pixel format>
 * <pixel type>} in shaders.properties (light tables, 3D noise). OpenGL takes the file as it is. Textures that are not
 * two dimensional have a place of their own on every unit, so they are bound beside whatever else is there: {@link #target}
 * says which. Render thread.
 */
final class RawTexture {
    /** Target of every texture here that is not two dimensional. */
    private static final Int2IntOpenHashMap TARGETS = new Int2IntOpenHashMap();

    /** What a line of shaders.properties says. */
    record Spec(String path, String kind, int target, int internal, int width, int height, int depth, int format, int type, boolean whole, int texel) {
    }

    private RawTexture() {
    }

    static int target(int texture) {
        return TARGETS.isEmpty() ? GL11C.GL_TEXTURE_2D : TARGETS.getOrDefault(texture, GL11C.GL_TEXTURE_2D);
    }

    static void remember(int texture, int target) {
        TARGETS.put(texture, target);
    }

    static void forget(int texture) {
        TARGETS.remove(texture);
    }

    /** "1D", "3D" or "Rect" for a sampler type of GLSL that does not read a two dimensional texture, "" for one that does. */
    static String kind(String glslType) {
        return glslType == null || glslType.contains("2D") && !glslType.contains("Rect") ? "" : glslType.contains("3D") ? "3D" : glslType.contains("1D") ? "1D"
                : glslType.contains("Rect") ? "Rect" : glslType.contains("Cube") ? "Cube" : "";
    }

    /** The GLSL name (without its number type) of an active uniform's sampler type. */
    static String glsl(int glType) {
        return switch (glType) {
            case 0x8B5F, 0x8DCB, 0x8DD3 -> "sampler3D";
            case 0x8B5D, 0x8DC9, 0x8DD1 -> "sampler1D";
            case 0x8B63, 0x8DCD, 0x8DD5 -> "sampler2DRect";
            case 0x8B62 -> "sampler2DShadow";
            default -> "sampler2D";
        };
    }

    /** What shaders.txt allows in such a line, as OpenGL's numbers. */
    private static final Map<String, Integer> GL = Map.ofEntries(
            e("TEXTURE_1D", 0x0DE0), e("TEXTURE_2D", 0x0DE1), e("TEXTURE_3D", 0x806F), e("TEXTURE_RECTANGLE", 0x84F5),
            // internal formats
            e("R8", 0x8229), e("RG8", 0x822B), e("RGB8", 0x8051), e("RGBA8", 0x8058),
            e("R8_SNORM", 0x8F94), e("RG8_SNORM", 0x8F95), e("RGB8_SNORM", 0x8F96), e("RGBA8_SNORM", 0x8F97),
            e("R16", 0x822A), e("RG16", 0x822C), e("RGB16", 0x8054), e("RGBA16", 0x805B),
            e("R16_SNORM", 0x8F98), e("RG16_SNORM", 0x8F99), e("RGB16_SNORM", 0x8F9A), e("RGBA16_SNORM", 0x8F9B),
            e("R16F", 0x822D), e("RG16F", 0x822F), e("RGB16F", 0x881B), e("RGBA16F", 0x881A),
            e("R32F", 0x822E), e("RG32F", 0x8230), e("RGB32F", 0x8815), e("RGBA32F", 0x8814),
            e("R8I", 0x8231), e("RG8I", 0x8237), e("RGB8I", 0x8D8F), e("RGBA8I", 0x8D8E),
            e("R8UI", 0x8232), e("RG8UI", 0x8238), e("RGB8UI", 0x8D7D), e("RGBA8UI", 0x8D7C),
            e("R16I", 0x8233), e("RG16I", 0x8239), e("RGB16I", 0x8D89), e("RGBA16I", 0x8D88),
            e("R16UI", 0x8234), e("RG16UI", 0x823A), e("RGB16UI", 0x8D77), e("RGBA16UI", 0x8D76),
            e("R32I", 0x8235), e("RG32I", 0x823B), e("RGB32I", 0x8D83), e("RGBA32I", 0x8D82),
            e("R32UI", 0x8236), e("RG32UI", 0x823C), e("RGB32UI", 0x8D71), e("RGBA32UI", 0x8D70),
            e("R3_G3_B2", 0x2A10), e("RGB5_A1", 0x8057), e("RGB10_A2", 0x8059), e("R11F_G11F_B10F", 0x8C3A), e("RGB9_E5", 0x8C3D),
            // pixel formats
            e("RED", 0x1903), e("RG", 0x8227), e("RGB", 0x1907), e("BGR", 0x80E0), e("RGBA", 0x1908), e("BGRA", 0x80E1),
            e("RED_INTEGER", 0x8D94), e("RG_INTEGER", 0x8228), e("RGB_INTEGER", 0x8D98), e("BGR_INTEGER", 0x8D9A),
            e("RGBA_INTEGER", 0x8D99), e("BGRA_INTEGER", 0x8D9B),
            // pixel types
            e("BYTE", 0x1400), e("SHORT", 0x1402), e("INT", 0x1404), e("HALF_FLOAT", 0x140B), e("FLOAT", 0x1406),
            e("UNSIGNED_BYTE", 0x1401), e("UNSIGNED_BYTE_3_3_2", 0x8032), e("UNSIGNED_BYTE_2_3_3_REV", 0x8362),
            e("UNSIGNED_SHORT", 0x1403), e("UNSIGNED_SHORT_5_6_5", 0x8363), e("UNSIGNED_SHORT_5_6_5_REV", 0x8364),
            e("UNSIGNED_SHORT_4_4_4_4", 0x8033), e("UNSIGNED_SHORT_4_4_4_4_REV", 0x8365),
            e("UNSIGNED_SHORT_5_5_5_1", 0x8034), e("UNSIGNED_SHORT_1_5_5_5_REV", 0x8366),
            e("UNSIGNED_INT", 0x1405), e("UNSIGNED_INT_8_8_8_8", 0x8035), e("UNSIGNED_INT_8_8_8_8_REV", 0x8367),
            e("UNSIGNED_INT_10_10_10_2", 0x8036), e("UNSIGNED_INT_2_10_10_10_REV", 0x8368),
            e("UNSIGNED_INT_10F_11F_11F_REV", 0x8C3B), e("UNSIGNED_INT_5_9_9_9_REV", 0x8C3E));

    private static Map.Entry<String, Integer> e(String name, int number) {
        return Map.entry(name, number);
    }

    private static int gl(String name) {
        Integer n = GL.get(name);
        if (n == null) {
            throw new IllegalArgumentException("OpenGL has no " + name);
        }
        return n;
    }

    private static int channels(String format) {
        return switch (format.replace("_INTEGER", "")) {
            case "RED", "GREEN", "BLUE", "ALPHA", "DEPTH_COMPONENT" -> 1;
            case "RG" -> 2;
            case "RGB", "BGR" -> 3;
            case "RGBA", "BGRA" -> 4;
            default -> throw new IllegalArgumentException("pixel format " + format);
        };
    }

    /** Bytes of one pixel in the file. */
    private static int texel(String format, String type) {
        if (type.startsWith("UNSIGNED_BYTE_")) return 1;
        if (type.startsWith("UNSIGNED_SHORT_")) return 2;
        if (type.startsWith("UNSIGNED_INT_")) return 4;
        return channels(format) * switch (type) {
            case "BYTE", "UNSIGNED_BYTE" -> 1;
            case "SHORT", "UNSIGNED_SHORT", "HALF_FLOAT" -> 2;
            case "INT", "UNSIGNED_INT", "FLOAT" -> 4;
            default -> throw new IllegalArgumentException("pixel type " + type);
        };
    }

    static Spec parse(String line) {
        String[] v = line.trim().split("\\s+");
        String target = v[1].toUpperCase(Locale.ROOT);
        int n = switch (target) {
            case "TEXTURE_1D" -> 1;
            case "TEXTURE_2D", "TEXTURE_RECTANGLE" -> 2;
            case "TEXTURE_3D" -> 3;
            default -> throw new IllegalArgumentException("target " + target);
        };
        if (v.length < 5 + n) {
            throw new IllegalArgumentException("incomplete");
        }
        int w = Integer.parseInt(v[3]), h = n > 1 ? Integer.parseInt(v[4]) : 1, d = n > 2 ? Integer.parseInt(v[5]) : 1;
        if (w <= 0 || h <= 0 || d <= 0) {
            throw new IllegalArgumentException("size " + w + "x" + h + "x" + d);
        }
        String format = v[3 + n].toUpperCase(Locale.ROOT), type = v[4 + n].toUpperCase(Locale.ROOT), internal = v[2].toUpperCase(Locale.ROOT);
        return new Spec(v[0], n == 1 ? "1D" : n == 3 ? "3D" : target.endsWith("E") ? "Rect" : "", gl(target), gl(internal), w, h, d, gl(format), gl(type),
                internal.endsWith("I"), texel(format, type));
    }

    /** Bytes from one row to the next: OpenGL starts rows at multiples of four, and most files are written that way. */
    static int alignment(Spec s, long bytes) {
        long tight = (long) s.width * s.texel, rows = (long) s.height * s.depth, padded = (tight + 3) / 4 * 4;
        if (bytes < tight * rows) {
            throw new IllegalArgumentException("the file has " + bytes + " bytes, its size needs " + tight * rows);
        }
        return padded != tight && bytes >= padded * rows ? 4 : 1;
    }

    /** An empty volume of colours that goes on at its rims from the other side. */
    static int volume(int w, int h, int d) {
        int before = GL11C.glGetInteger(GL12C.GL_TEXTURE_BINDING_3D), id = GL11C.glGenTextures();
        ByteBuffer px = MemoryUtil.memCalloc(w * h * d * 4);
        int[] unpack = Unpack.begin();
        try {
            GL11C.glBindTexture(GL12C.GL_TEXTURE_3D, id);
            GL12C.glTexImage3D(GL12C.GL_TEXTURE_3D, 0, GL11C.GL_RGBA8, w, h, d, 0, GL11C.GL_RGBA, GL11C.GL_UNSIGNED_BYTE, px);
            for (int p : new int[]{GL11C.GL_TEXTURE_MIN_FILTER, GL11C.GL_TEXTURE_MAG_FILTER}) GL11C.glTexParameteri(GL12C.GL_TEXTURE_3D, p, GL11C.GL_LINEAR);
            for (int p : new int[]{GL11C.GL_TEXTURE_WRAP_S, GL11C.GL_TEXTURE_WRAP_T, GL12C.GL_TEXTURE_WRAP_R}) GL11C.glTexParameteri(GL12C.GL_TEXTURE_3D, p, GL11C.GL_REPEAT);
            GL11C.glTexParameteri(GL12C.GL_TEXTURE_3D, GL12C.GL_TEXTURE_MAX_LEVEL, 0);
        } finally {
            Unpack.end(unpack);
            GL11C.glBindTexture(GL12C.GL_TEXTURE_3D, before);
            MemoryUtil.memFree(px);
        }
        TARGETS.put(id, GL12C.GL_TEXTURE_3D);
        return id;
    }

    /** New colours for {@link #volume}. */
    static void fill(int id, int w, int h, int d, byte[] texels) {
        int before = GL11C.glGetInteger(GL12C.GL_TEXTURE_BINDING_3D);
        ByteBuffer px = MemoryUtil.memAlloc(texels.length);
        int[] unpack = Unpack.begin();
        try {
            px.put(texels).flip();
            GL11C.glBindTexture(GL12C.GL_TEXTURE_3D, id);
            GL12C.glTexSubImage3D(GL12C.GL_TEXTURE_3D, 0, 0, 0, 0, w, h, d, GL11C.GL_RGBA, GL11C.GL_UNSIGNED_BYTE, px);
        } finally {
            Unpack.end(unpack);
            GL11C.glBindTexture(GL12C.GL_TEXTURE_3D, before);
            MemoryUtil.memFree(px);
        }
    }

    /** The texture on the graphics card. Smooth and ending at its edges unless its .mcmeta says otherwise. */
    static int load(Spec s, byte[] data, String meta) {
        int align = alignment(s, data.length);
        boolean blur = !s.whole, clamp = true;
        if (meta != null) {
            String m = meta.replaceAll("\\s", "");
            if (m.contains("\"blur\":")) blur = !s.whole && m.contains("\"blur\":true");
            if (m.contains("\"clamp\":")) clamp = m.contains("\"clamp\":true");
        }
        int binding = switch (s.kind) {
            case "1D" -> GL11C.GL_TEXTURE_BINDING_1D;
            case "3D" -> GL12C.GL_TEXTURE_BINDING_3D;
            case "Rect" -> GL31C.GL_TEXTURE_BINDING_RECTANGLE;
            default -> GL11C.GL_TEXTURE_BINDING_2D;
        };
        int before = GL11C.glGetInteger(binding);
        int id = GL11C.glGenTextures();
        ByteBuffer px = MemoryUtil.memAlloc(data.length);
        int[] unpack = Unpack.begin();
        try {
            px.put(data).flip();
            GL11C.glPixelStorei(GL11C.GL_UNPACK_ALIGNMENT, align);
            GL11C.glBindTexture(s.target, id);
            if (s.kind.equals("1D")) {
                GL11C.glTexImage1D(s.target, 0, s.internal, s.width, 0, s.format, s.type, px);
            } else if (s.kind.equals("3D")) {
                GL12C.glTexImage3D(s.target, 0, s.internal, s.width, s.height, s.depth, 0, s.format, s.type, px);
            } else {
                GL11C.glTexImage2D(s.target, 0, s.internal, s.width, s.height, 0, s.format, s.type, px);
            }
            int filter = blur ? GL11C.GL_LINEAR : GL11C.GL_NEAREST;
            int wrap = clamp || s.kind.equals("Rect") ? GL12C.GL_CLAMP_TO_EDGE : GL11C.GL_REPEAT;
            GL11C.glTexParameteri(s.target, GL11C.GL_TEXTURE_MIN_FILTER, filter);
            GL11C.glTexParameteri(s.target, GL11C.GL_TEXTURE_MAG_FILTER, filter);
            GL11C.glTexParameteri(s.target, GL11C.GL_TEXTURE_WRAP_S, wrap);
            if (!s.kind.equals("1D")) GL11C.glTexParameteri(s.target, GL11C.GL_TEXTURE_WRAP_T, wrap);
            if (s.kind.equals("3D")) GL11C.glTexParameteri(s.target, GL12C.GL_TEXTURE_WRAP_R, wrap);
            if (!s.kind.equals("Rect")) GL11C.glTexParameteri(s.target, GL12C.GL_TEXTURE_MAX_LEVEL, 0);
        } finally {
            GL11C.glPixelStorei(GL11C.GL_UNPACK_ALIGNMENT, 1); // what end() takes for granted
            Unpack.end(unpack);
            GL11C.glBindTexture(s.target, before);
            MemoryUtil.memFree(px);
        }
        if (s.target != GL11C.GL_TEXTURE_2D) {
            TARGETS.put(id, s.target);
        }
        return id;
    }
}
