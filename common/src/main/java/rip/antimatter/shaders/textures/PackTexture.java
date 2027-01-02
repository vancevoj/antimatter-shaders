package rip.antimatter.shaders.textures;

import rip.antimatter.shaders.pack.PackInfo;
import org.lwjgl.stb.STBImage;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.util.Locale;

/**
 * A pack's own texture (PNG, JPG or raw data) as bytes the graphics card takes as they are: the channels and the number
 * type are those of {@link #format}, a format every card can sample. Raw data in another shape than its format (RGB
 * floats for RGB16F, one channel for RG8) is converted, as OpenGL does while it uploads.
 */
public final class PackTexture {
    /** GL's name of the format of {@link #data}: one of the formats with one, two or four channels. */
    public final String format;
    public final int width, height, depth, dimensions;
    /** Native memory, tight rows. {@link #free} it when the graphics card has it. */
    public final ByteBuffer data;

    private PackTexture(String format, int width, int height, int depth, int dimensions, ByteBuffer data) {
        this.format = format;
        this.width = width;
        this.height = height;
        this.depth = depth;
        this.dimensions = dimensions;
        this.data = data;
    }

    public void free() {
        MemoryUtil.memFree(data);
    }

    /** Reads {@code t} (one with {@code data}, not a texture of the game). Any thread. Throws with a message for the player's log when the data does not fit what the pack says about it. */
    public static PackTexture read(PackInfo.Texture t) {
        return t.raw ? raw(t) : image(t);
    }

    private static PackTexture image(PackInfo.Texture t) {
        ByteBuffer file = MemoryUtil.memAlloc(t.data.length);
        file.put(t.data).flip();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer w = stack.mallocInt(1), h = stack.mallocInt(1), n = stack.mallocInt(1);
            // sixteen bits a channel stay sixteen: lookup tables and height maps need them
            boolean deep = STBImage.stbi_is_16_bit_from_memory(file);
            ByteBuffer out;
            if (deep) {
                var px = STBImage.stbi_load_16_from_memory(file, w, h, n, 4);
                if (px == null) throw new IllegalArgumentException(STBImage.stbi_failure_reason());
                out = MemoryUtil.memAlloc(px.remaining() * 2);
                MemoryUtil.memCopy(MemoryUtil.memAddress(px), MemoryUtil.memAddress(out), out.capacity());
                STBImage.stbi_image_free(px);
            } else {
                ByteBuffer px = STBImage.stbi_load_from_memory(file, w, h, n, 4);
                if (px == null) throw new IllegalArgumentException(STBImage.stbi_failure_reason());
                out = MemoryUtil.memAlloc(px.remaining());
                MemoryUtil.memCopy(px, out);
                STBImage.stbi_image_free(px);
            }
            return new PackTexture(deep ? "RGBA16" : "RGBA8", w.get(0), h.get(0), 1, 2, out);
        } finally {
            MemoryUtil.memFree(file);
        }
    }

    // ---------------------------------------------------------------- raw data

    private static int channels(String pixelFormat) {
        return switch (pixelFormat.replace("_INTEGER", "")) {
            case "RED", "R", "GREEN", "BLUE", "ALPHA", "LUMINANCE", "DEPTH_COMPONENT" -> 1;
            case "RG", "LUMINANCE_ALPHA" -> 2;
            case "RGB", "BGR" -> 3;
            case "RGBA", "BGRA" -> 4;
            default -> throw new IllegalArgumentException("pixel format " + pixelFormat);
        };
    }

    /** Bytes of one channel; 0 for the types that pack a whole pixel into one number. */
    private static int bytes(String type) {
        return switch (type) {
            case "UNSIGNED_BYTE", "BYTE" -> 1;
            case "UNSIGNED_SHORT", "SHORT", "HALF_FLOAT" -> 2;
            case "UNSIGNED_INT", "INT", "FLOAT" -> 4;
            default -> 0;
        };
    }

    /** One value of the file as a number: fractions 0 to 1 (or -1 to 1) unless {@code whole}. */
    private static double read(long at, String type, boolean whole) {
        return switch (type) {
            case "UNSIGNED_BYTE" -> (MemoryUtil.memGetByte(at) & 255) / (whole ? 1.0 : 255.0);
            case "BYTE" -> whole ? MemoryUtil.memGetByte(at) : Math.max(-1.0, MemoryUtil.memGetByte(at) / 127.0);
            case "UNSIGNED_SHORT" -> (MemoryUtil.memGetShort(at) & 65535) / (whole ? 1.0 : 65535.0);
            case "SHORT" -> whole ? MemoryUtil.memGetShort(at) : Math.max(-1.0, MemoryUtil.memGetShort(at) / 32767.0);
            case "HALF_FLOAT" -> Float.float16ToFloat(MemoryUtil.memGetShort(at));
            case "UNSIGNED_INT" -> (MemoryUtil.memGetInt(at) & 0xFFFFFFFFL) / (whole ? 1.0 : 4294967295.0);
            case "INT" -> whole ? MemoryUtil.memGetInt(at) : Math.max(-1.0, MemoryUtil.memGetInt(at) / 2147483647.0);
            default -> MemoryUtil.memGetFloat(at);
        };
    }

    private static void write(long at, String kind, double v) {
        switch (kind) {
            case "8" -> MemoryUtil.memPutByte(at, (byte) Math.round(Math.clamp(v, 0, 1) * 255));
            case "8_SNORM" -> MemoryUtil.memPutByte(at, (byte) Math.round(Math.clamp(v, -1, 1) * 127));
            case "16" -> MemoryUtil.memPutShort(at, (short) Math.round(Math.clamp(v, 0, 1) * 65535));
            case "16_SNORM" -> MemoryUtil.memPutShort(at, (short) Math.round(Math.clamp(v, -1, 1) * 32767));
            case "16F" -> MemoryUtil.memPutShort(at, Float.floatToFloat16((float) v));
            case "32F" -> MemoryUtil.memPutFloat(at, (float) v);
            case "8I", "8UI" -> MemoryUtil.memPutByte(at, (byte) (long) v);
            case "16I", "16UI" -> MemoryUtil.memPutShort(at, (short) (long) v);
            default -> MemoryUtil.memPutInt(at, (int) (long) v);
        }
    }

    private static PackTexture raw(PackInfo.Texture t) {
        String internal = t.internal.toUpperCase(Locale.ROOT), type = t.pixelType.toUpperCase(Locale.ROOT), pixel = t.pixelFormat.toUpperCase(Locale.ROOT);
        int dims = t.target.endsWith("3D") ? 3 : t.target.endsWith("1D") ? 1 : 2;
        // what the texture is kept as: the format's own numbers, three channels as four
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("(R|RG|RGB|RGBA)(8|16|32)(_SNORM|F|I|UI)?").matcher(internal);
        String kind;
        int keep;
        if (m.matches()) {
            keep = m.group(1).length();
            kind = m.group(2) + (m.group(3) == null ? "" : m.group(3));
        } else {
            keep = internal.startsWith("RGB") || internal.startsWith("R11F") || internal.startsWith("SRGB") ? internal.contains("RGBA") || internal.endsWith("A2") || internal.endsWith("ALPHA8") ? 4 : 3
                    : internal.startsWith("RG") ? 2 : internal.startsWith("RED") || internal.equals("R") ? 1 : 4;
            kind = internal.startsWith("R11F") || internal.contains("E5") ? "16F" : internal.contains("10") || internal.contains("12") ? "16" : "8";
        }
        boolean whole = kind.endsWith("I");
        int have = channels(pixel), size = bytes(type), out = keep == 3 ? 4 : keep, step = kind.startsWith("8") ? 1 : kind.startsWith("16") ? 2 : 4;
        if (size == 0) throw new IllegalArgumentException("pixel type " + type);
        long pixels = (long) t.width * t.height * t.depth;
        if (pixels <= 0 || pixels * out * step > Integer.MAX_VALUE) throw new IllegalArgumentException("size " + t.width + "x" + t.height + "x" + t.depth);
        // OpenGL starts every row at a multiple of four bytes, and that is what the file holds when its size says so
        long tight = (long) t.width * have * size, padded = (tight + 3) / 4 * 4, rows = (long) t.height * t.depth, row = t.data.length >= padded * rows ? padded : tight;
        if (row != tight && t.data.length != padded * rows && t.data.length >= tight * rows) row = tight;
        if (t.data.length < tight * rows) throw new IllegalArgumentException("the file has " + t.data.length + " bytes, its size needs " + tight * rows);
        boolean bgr = pixel.startsWith("BGR"), same = have == out && !bgr && plain(kind).equals(type);
        ByteBuffer in = MemoryUtil.memAlloc(t.data.length), data = MemoryUtil.memAlloc((int) (pixels * out * step));
        try {
            in.put(t.data).flip();
            long a = MemoryUtil.memAddress(in), b = MemoryUtil.memAddress(data);
            for (long y = 0; y < rows; y++) {
                long from = a + y * row, to = b + y * t.width * out * step;
                if (same) {
                    MemoryUtil.memCopy(from, to, tight);
                    continue;
                }
                for (int x = 0; x < t.width; x++) {
                    for (int c = 0; c < out; c++) {
                        int s = bgr && c < 3 ? 2 - c : c;
                        double v = c < have ? read(from + (long) (x * have + s) * size, type, whole) : c == 3 ? 1 : 0;
                        write(to + (long) (x * out + c) * step, kind, v);
                    }
                }
            }
        } finally {
            MemoryUtil.memFree(in);
        }
        return new PackTexture((out == 1 ? "R" : out == 2 ? "RG" : "RGBA") + kind, t.width, t.height, t.depth, dims, data);
    }

    /** The type of a file's numbers that already are what the format keeps. */
    private static String plain(String kind) {
        return switch (kind) {
            case "8", "8UI" -> "UNSIGNED_BYTE";
            case "8_SNORM", "8I" -> "BYTE";
            case "16", "16UI" -> "UNSIGNED_SHORT";
            case "16_SNORM", "16I" -> "SHORT";
            case "16F" -> "HALF_FLOAT";
            case "32F" -> "FLOAT";
            case "32UI" -> "UNSIGNED_INT";
            default -> "INT";
        };
    }
}
