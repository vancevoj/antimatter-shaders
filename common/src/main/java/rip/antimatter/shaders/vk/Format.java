package rip.antimatter.shaders.vk;

import org.lwjgl.vulkan.VK12;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/** OpenGL's names for texture formats, as packs write them, in Vulkan's numbers. */
final class Format {
    /** VK format, bytes a texel, integer, three channels only (alpha reads 1). */
    record F(int vk, int bytes, boolean integer, boolean noAlpha) {
        int channels() {
            return switch (vk) {
                case 9, 10, 13, 14, 70, 71, 74, 75, 76, 98, 99, 100 -> 1;
                case 16, 17, 20, 21, 77, 78, 81, 82, 83, 101, 102, 103 -> 2;
                default -> 4;
            };
        }

        boolean floating() {
            return switch (vk) {
                case 76, 83, 97, 100, 103, 109, 122 -> true;
                default -> false;
            };
        }

        /** Fractions from -1 to 1. */
        boolean signed() {
            return switch (vk) {
                case 10, 17, 38, 71, 78, 92 -> true;
                default -> false;
            };
        }
    }

    private static final Map<String, F> BY_NAME = new HashMap<>();
    private static final Map<Integer, Integer> USABLE = new HashMap<>();

    private Format() {
    }

    private static void f(String name, int vk, int bytes, boolean integer, boolean noAlpha) {
        BY_NAME.put(name, new F(vk, bytes, integer, noAlpha));
    }

    static {
        f("R8", 9, 1, false, false); f("RG8", 16, 2, false, false); f("RGB8", 37, 4, false, true); f("RGBA8", 37, 4, false, false);
        f("R8_SNORM", 10, 1, false, false); f("RG8_SNORM", 17, 2, false, false); f("RGB8_SNORM", 38, 4, false, true); f("RGBA8_SNORM", 38, 4, false, false);
        f("R16", 70, 2, false, false); f("RG16", 77, 4, false, false); f("RGB16", 91, 8, false, true); f("RGBA16", 91, 8, false, false);
        f("R16_SNORM", 71, 2, false, false); f("RG16_SNORM", 78, 4, false, false); f("RGB16_SNORM", 92, 8, false, true); f("RGBA16_SNORM", 92, 8, false, false);
        f("R16F", 76, 2, false, false); f("RG16F", 83, 4, false, false); f("RGB16F", 97, 8, false, true); f("RGBA16F", 97, 8, false, false);
        f("R32F", 100, 4, false, false); f("RG32F", 103, 8, false, false); f("RGB32F", 109, 16, false, true); f("RGBA32F", 109, 16, false, false);
        f("R8I", 14, 1, true, false); f("RG8I", 21, 2, true, false); f("RGB8I", 42, 4, true, true); f("RGBA8I", 42, 4, true, false);
        f("R8UI", 13, 1, true, false); f("RG8UI", 20, 2, true, false); f("RGB8UI", 41, 4, true, true); f("RGBA8UI", 41, 4, true, false);
        f("R16I", 75, 2, true, false); f("RG16I", 82, 4, true, false); f("RGB16I", 96, 8, true, true); f("RGBA16I", 96, 8, true, false);
        f("R16UI", 74, 2, true, false); f("RG16UI", 81, 4, true, false); f("RGB16UI", 95, 8, true, true); f("RGBA16UI", 95, 8, true, false);
        f("R32I", 99, 4, true, false); f("RG32I", 102, 8, true, false); f("RGB32I", 108, 16, true, true); f("RGBA32I", 108, 16, true, false);
        f("R32UI", 98, 4, true, false); f("RG32UI", 101, 8, true, false); f("RGB32UI", 107, 16, true, true); f("RGBA32UI", 107, 16, true, false);
        f("R3_G3_B2", 37, 4, false, true); f("RGB5_A1", 37, 4, false, false); f("RGB565", 37, 4, false, true); f("RGBA2", 37, 4, false, false); f("RGBA4", 37, 4, false, false);
        f("RGB10_A2", VK12.VK_FORMAT_A2B10G10R10_UNORM_PACK32, 4, false, false); f("RGB10_A2UI", VK12.VK_FORMAT_A2B10G10R10_UINT_PACK32, 4, true, false);
        f("R11F_G11F_B10F", VK12.VK_FORMAT_B10G11R11_UFLOAT_PACK32, 4, false, true); f("RGB9_E5", 97, 8, false, true);
        f("SRGB8", 43, 4, false, true); f("SRGB8_ALPHA8", 43, 4, false, false);
        f("RED", 9, 1, false, false); f("RG", 16, 2, false, false); f("RGB", 37, 4, false, true); f("RGBA", 37, 4, false, false);
    }

    /** RGBA8 when the name says nothing. */
    static F of(String name) {
        F f = name == null ? null : BY_NAME.get(name.trim().toUpperCase(Locale.ROOT));
        return f == null ? BY_NAME.get("RGBA8") : f;
    }

    static boolean known(String name) {
        return name != null && BY_NAME.containsKey(name.trim().toUpperCase(Locale.ROOT));
    }

    /** The format itself, or a wider one the card can draw into and blend. Buffers are planned on several threads. */
    static synchronized F drawable(String name, boolean storage) {
        F f = of(name);
        int vk = USABLE.computeIfAbsent(f.vk * 2 + (storage ? 1 : 0), k -> {
            int need = VK12.VK_FORMAT_FEATURE_COLOR_ATTACHMENT_BIT | VK12.VK_FORMAT_FEATURE_SAMPLED_IMAGE_BIT | (storage ? VK12.VK_FORMAT_FEATURE_STORAGE_IMAGE_BIT : 0);
            if (Gpu.supports(f.vk, need)) return f.vk;
            int wider = switch (f.vk) {
                case 10, 17, 38, 71, 78, 92, 70, 77, 91 -> 97; // signed or 16 bit fractions: half floats
                case 122, 64 -> 97;
                default -> f.integer ? 107 : 109;
            };
            rip.antimatter.shaders.Log.info("Format " + name + " is not drawable here" + (storage ? " as an image" : "") + ", using " + wider);
            return wider;
        });
        return vk == f.vk ? f : new F(vk, vk == 97 ? 8 : 16, f.integer, f.noAlpha || f.vk == 122);
    }
}
