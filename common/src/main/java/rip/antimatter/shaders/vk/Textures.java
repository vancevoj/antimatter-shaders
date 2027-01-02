package rip.antimatter.shaders.vk;

import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuSampler;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuTextureView;
import rip.antimatter.shaders.Log;
import rip.antimatter.shaders.pack.PackInfo;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.resources.Identifier;
import org.lwjgl.stb.STBImage;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Supplier;

/** The textures a pack brings or borrows from the game, by the stage and name its programs know them by. */
final class Textures {
    /** One of them: an image of our own, or one of the game's that is looked up again every time (it may be loaded anew). */
    private final class Bound {
        final int dimensions;
        Image image;
        long sampler;
        Identifier game;
        boolean light;
        /** Makes {@link #image} out of what was read. */
        Supplier<Image> made;
        GpuTextureView seen;

        Bound(int dimensions) {
            this.dimensions = dimensions;
        }

        /** Whether it can be used now. */
        boolean give(long[] out) {
            if (image != null) {
                out[0] = image.view;
                out[1] = sampler;
                return true;
            }
            GpuTextureView v;
            if (light) {
                v = Minecraft.getInstance().gameRenderer.levelLightmap();
                sampler = Gpu.sampler(Gpu.LINEAR | Gpu.CLAMP);
            } else {
                AbstractTexture t = Minecraft.getInstance().getTextureManager().getTexture(game);
                v = t.getTextureView();
                sampler = ((VulkanGpuSampler) t.getSampler()).vkSampler();
            }
            if (v == null) return false;
            if (v != seen) {
                if (seen != null) renewed = true;
                seen = v;
            }
            out[0] = ((VulkanGpuTextureView) v).vkImageView();
            out[1] = sampler;
            return true;
        }
    }

    private final Map<String, List<Bound>> all = new HashMap<>();
    /** The game's textures among them. */
    private final Identifier[] borrowed;
    /** A texture of the game became another one: sets that name it are out of date. */
    boolean renewed;

    Textures(List<PackInfo.Texture> textures) {
        for (PackInfo.Texture t : textures) {
            try {
                Bound b = load(t);
                if (b != null) all.computeIfAbsent(key(t.stage, t.name), k -> new ArrayList<>()).add(b);
                if (Shorter.pairs(t)) all.computeIfAbsent(Shorter.PAIR, k -> new ArrayList<>()).add(pair(t));
            } catch (Exception | LinkageError e) {
                Log.warn("Texture " + t + ": " + e);
            }
        }
        borrowed = all.values().stream().flatMap(List::stream).filter(b -> b.game != null && !b.light).map(b -> b.game).distinct().toArray(Identifier[]::new);
    }

    /** Everything read goes to the graphics card. Render thread. */
    void upload() {
        for (List<Bound> l : all.values()) {
            for (Bound b : l) {
                if (b.made != null) b.image = b.made.get();
                b.made = null;
            }
        }
    }

    /** Before the world's pass opens: the game loads a texture when somebody asks for it the first time (or after a reload), and inside a pass it cannot. */
    void touch() {
        for (int i = 0; i < borrowed.length; i++) Minecraft.getInstance().getTextureManager().getTexture(borrowed[i]);
    }

    private static String key(String stage, String name) {
        return stage == null ? name : stage + "." + name;
    }

    /** The pack's texture for this stage, or for every stage, that fits the sampler's number of dimensions. */
    boolean find(String stage, String name, int dimensions, long[] out) {
        return find(all.get(stage + "." + name), dimensions, out) || find(all.get(name), dimensions, out);
    }

    private static boolean find(List<Bound> l, int dimensions, long[] out) {
        if (l == null) return false;
        for (Bound b : l) if (b.dimensions == dimensions && b.give(out)) return true;
        return false;
    }

    private Bound load(PackInfo.Texture t) throws IOException {
        if (t.resource != null) {
            Bound b = new Bound(2);
            Identifier id = Identifier.tryParse(t.resource);
            if (id == null) throw new IOException("not a texture's name");
            b.light = id.getPath().startsWith("dynamic/light");
            b.game = id;
            return b;
        }
        if (t.data == null) return null;
        int flags = (t.blur ? Gpu.LINEAR : Gpu.NEAREST) | (t.clamp ? Gpu.CLAMP : 0);
        if (!t.raw) {
            Bound b = new Bound(2);
            b.made = picture(t);
            b.sampler = Gpu.sampler(flags);
            return b;
        }
        int dimensions = switch (t.target.toUpperCase(Locale.ROOT)) {
            case "TEXTURE_1D" -> 1;
            case "TEXTURE_3D" -> 3;
            default -> 2;
        };
        Bound b = new Bound(dimensions);
        Format.F f = Format.of(t.internal);
        int w = Math.max(1, t.width), h = dimensions > 1 ? Math.max(1, t.height) : 1, d = dimensions > 2 ? Math.max(1, t.depth) : 1;
        byte[] texels = convert(t, f, w * h * d);
        b.made = () -> Image.texture(t.name, f.vk(), w, h, d, dimensions, f.noAlpha(), texels);
        boolean smooth = t.blur && !f.integer() && Gpu.supports(f.vk(), Gpu.FILTERED);
        b.sampler = Gpu.sampler((smooth ? Gpu.LINEAR : Gpu.NEAREST) | (t.clamp ? Gpu.CLAMP : 0));
        return b;
    }

    /** {@link Shorter#PAIR} */
    private Bound pair(PackInfo.Texture t) throws IOException {
        Bound b = new Bound(2);
        b.made = picture(t, true);
        b.sampler = Gpu.sampler(Gpu.LINEAR);
        return b;
    }

    private static Supplier<Image> picture(PackInfo.Texture t) throws IOException {
        return picture(t, false);
    }

    private static Supplier<Image> picture(PackInfo.Texture t, boolean pair) throws IOException {
        ByteBuffer in = MemoryUtil.memAlloc(t.data.length);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            in.put(t.data).flip();
            var w = stack.mallocInt(1);
            var h = stack.mallocInt(1);
            var n = stack.mallocInt(1);
            ByteBuffer px = STBImage.stbi_load_from_memory(in, w, h, n, 4);
            if (px == null) throw new IOException("not a picture: " + STBImage.stbi_failure_reason());
            byte[] b = new byte[px.remaining()];
            px.get(0, b); // the place in it must not move: it is freed by its address
            STBImage.stbi_image_free(px);
            int width = w.get(0), height = h.get(0);
            if (pair) {
                byte[] c = new byte[width * height * 2];
                int right = Shorter.RIGHT * width / Shorter.OF, down = Shorter.DOWN * height / Shorter.OF;
                for (int y = 0; y < height; y++) for (int x = 0; x < width; x++) {
                    c[(y * width + x) * 2] = b[(y * width + x) * 4];
                    c[(y * width + x) * 2 + 1] = b[((y + down) % height * width + (x + right) % width) * 4];
                }
                return () -> Image.texture(Shorter.PAIR, org.lwjgl.vulkan.VK10.VK_FORMAT_R8G8_UNORM, width, height, 1, 2, false, c);
            }
            return () -> Image.texture(t.name, 37, width, height, 1, 2, false, b);
        } finally {
            MemoryUtil.memFree(in);
        }
    }

    // ---- raw texels: any OpenGL format and type to the format the image has

    /** The file's texels in the image's own layout. Missing ones are 0. */
    static byte[] convert(PackInfo.Texture t, Format.F f, int texels) throws IOException {
        String format = t.pixelFormat.toUpperCase(Locale.ROOT).replace("GL_", ""), type = t.pixelType.toUpperCase(Locale.ROOT).replace("GL_", "");
        boolean integer = format.endsWith("_INTEGER"), turned = format.startsWith("BGR");
        String base = integer ? format.substring(0, format.length() - 8) : format;
        int from = switch (base) {
            case "RED", "R", "LUMINANCE", "ALPHA", "DEPTH_COMPONENT" -> 1;
            case "RG", "LUMINANCE_ALPHA" -> 2;
            case "RGB", "BGR" -> 3;
            default -> 4;
        };
        ByteBuffer in = ByteBuffer.wrap(t.data).order(ByteOrder.LITTLE_ENDIAN);
        ByteBuffer out = ByteBuffer.allocate(texels * f.bytes()).order(ByteOrder.LITTLE_ENDIAN);
        double[] v = new double[4];
        int size = packed(type);
        int step = size != 0 ? size : from * width(type), n = Math.min(texels, t.data.length / step);
        if (n < texels) Log.warn("Texture " + t + " has " + t.data.length + " bytes, " + texels * (long) step + " are needed");
        for (int i = 0; i < n; i++) {
            v[0] = v[1] = v[2] = 0;
            v[3] = 1;
            int at = i * step;
            if (size != 0) unpack(in, at, type, v, integer || f.integer());
            else for (int c = 0; c < from; c++) v[c] = read(in, at + c * width(type), type, integer || f.integer());
            if (turned) {
                double x = v[0];
                v[0] = v[2];
                v[2] = x;
            }
            write(out, i * f.bytes(), f, v);
        }
        return out.array();
    }

    private static int width(String type) {
        return switch (type) {
            case "BYTE", "UNSIGNED_BYTE" -> 1;
            case "SHORT", "UNSIGNED_SHORT", "HALF_FLOAT" -> 2;
            default -> 4;
        };
    }

    /** Bytes of a type that holds a whole texel, else 0. */
    private static int packed(String type) {
        return switch (type) {
            case "UNSIGNED_BYTE_3_3_2", "UNSIGNED_BYTE_2_3_3_REV" -> 1;
            case "UNSIGNED_SHORT_5_6_5", "UNSIGNED_SHORT_5_6_5_REV", "UNSIGNED_SHORT_4_4_4_4", "UNSIGNED_SHORT_4_4_4_4_REV", "UNSIGNED_SHORT_5_5_5_1", "UNSIGNED_SHORT_1_5_5_5_REV" -> 2;
            case "UNSIGNED_INT_8_8_8_8", "UNSIGNED_INT_8_8_8_8_REV", "UNSIGNED_INT_10_10_10_2", "UNSIGNED_INT_2_10_10_10_REV", "UNSIGNED_INT_10F_11F_11F_REV", "UNSIGNED_INT_5_9_9_9_REV" -> 4;
            default -> 0;
        };
    }

    private static double read(ByteBuffer in, int at, String type, boolean integer) {
        return switch (type) {
            case "BYTE" -> integer ? in.get(at) : Math.max(-1, in.get(at) / 127.0);
            case "SHORT" -> integer ? in.getShort(at) : Math.max(-1, in.getShort(at) / 32767.0);
            case "UNSIGNED_SHORT" -> integer ? in.getShort(at) & 0xFFFF : (in.getShort(at) & 0xFFFF) / 65535.0;
            case "HALF_FLOAT" -> Float.float16ToFloat(in.getShort(at));
            case "FLOAT" -> in.getFloat(at);
            case "INT" -> integer ? in.getInt(at) : Math.max(-1, in.getInt(at) / 2147483647.0);
            case "UNSIGNED_INT" -> integer ? in.getInt(at) & 0xFFFFFFFFL : (in.getInt(at) & 0xFFFFFFFFL) / 4294967295.0;
            default -> integer ? in.get(at) & 255 : (in.get(at) & 255) / 255.0;
        };
    }

    private static void unpack(ByteBuffer in, int at, String type, double[] v, boolean integer) {
        int size = packed(type);
        long x = size == 1 ? in.get(at) & 255 : size == 2 ? in.getShort(at) & 0xFFFF : in.getInt(at) & 0xFFFFFFFFL;
        if (type.equals("UNSIGNED_INT_10F_11F_11F_REV")) {
            v[0] = small((int) (x & 2047), 6);
            v[1] = small((int) (x >> 11 & 2047), 6);
            v[2] = small((int) (x >> 22 & 1023), 5);
            return;
        }
        if (type.equals("UNSIGNED_INT_5_9_9_9_REV")) {
            double scale = Math.pow(2, (int) (x >> 27) - 24);
            for (int i = 0; i < 3; i++) v[i] = (x >> 9 * i & 511) * scale;
            return;
        }
        String[] p = type.split("_(?=\\d)");
        List<Integer> bits = new ArrayList<>();
        for (String s : p) if (Character.isDigit(s.charAt(0))) bits.add(Integer.parseInt(s.replace("_REV", "")));
        boolean reversed = type.endsWith("_REV");
        int n = bits.size(), total = size * 8;
        for (int i = 0; i < n; i++) {
            // reversed: the first component is in the lowest bits, and the name lists them from the top
            int b = reversed ? bits.get(n - 1 - i) : bits.get(i), shift = 0;
            if (reversed) for (int k = 0; k < i; k++) shift += bits.get(n - 1 - k);
            else {
                shift = total;
                for (int k = 0; k <= i; k++) shift -= bits.get(k);
            }
            long max = (1L << b) - 1, c = x >> shift & max;
            v[i] = integer ? c : c / (double) max;
        }
    }

    /** An unsigned float of five exponent bits and {@code m} mantissa bits. */
    private static double small(int x, int m) {
        int e = x >> m, f = x & (1 << m) - 1;
        return e == 0 ? f * Math.pow(2, -14 - m) : e == 31 ? f == 0 ? Double.POSITIVE_INFINITY : Double.NaN : (1 + f / (double) (1 << m)) * Math.pow(2, e - 15);
    }

    private static int tiny(double v, int m) {
        if (!(v > 0)) return 0;
        if (v >= 65024) return 30 << m | (1 << m) - 1;
        int e = Math.clamp(Math.getExponent(v), -15, 15);
        if (e < -14) return (int) Math.round(v * Math.pow(2, 14 + m));
        int f = (int) Math.round((v / Math.pow(2, e) - 1) * (1 << m));
        if (f == 1 << m) {
            f = 0;
            e++;
        }
        return e + 15 << m | f;
    }

    private static void write(ByteBuffer out, int at, Format.F f, double[] v) {
        switch (f.vk()) {
            case 122 -> out.putInt(at, tiny(v[0], 6) | tiny(v[1], 6) << 11 | tiny(v[2], 5) << 22);
            case 64 -> out.putInt(at, unorm(v[0], 1023) | unorm(v[1], 1023) << 10 | unorm(v[2], 1023) << 20 | unorm(v[3], 3) << 30);
            case 68 -> out.putInt(at, (int) v[0] & 1023 | ((int) v[1] & 1023) << 10 | ((int) v[2] & 1023) << 20 | ((int) v[3] & 3) << 30);
            default -> {
                int n = f.channels(), w = f.bytes() / n;
                for (int c = 0; c < n; c++) {
                    int p = at + c * w;
                    double x = v[c];
                    if (f.integer()) {
                        if (w == 1) out.put(p, (byte) (long) x);
                        else if (w == 2) out.putShort(p, (short) (long) x);
                        else out.putInt(p, (int) (long) x);
                    } else if (f.floating()) {
                        if (w == 2) out.putShort(p, Float.floatToFloat16((float) x));
                        else out.putFloat(p, (float) x);
                    } else if (f.signed()) {
                        if (w == 1) out.put(p, (byte) Math.round(Math.clamp(x, -1, 1) * 127));
                        else out.putShort(p, (short) Math.round(Math.clamp(x, -1, 1) * 32767));
                    } else {
                        if (w == 1) out.put(p, (byte) unorm(x, 255));
                        else out.putShort(p, (short) unorm(x, 65535));
                    }
                }
            }
        }
    }

    private static int unorm(double v, int max) {
        return (int) Math.round(Math.clamp(v, 0, 1) * max);
    }

    void close() {
        for (List<Bound> l : all.values()) for (Bound b : l) if (b.image != null) b.image.close();
        all.clear();
    }
}
