package rip.antimatter.shaders;

import rip.antimatter.shaders.pack.PackInfo;
import rip.antimatter.shaders.pack.ShaderPack;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.MemoryCacheImageInputStream;
import org.lwjgl.BufferUtils;
import static org.lwjgl.opengl.GL11.*;
import static org.lwjgl.opengl.GL12.*;
import static org.lwjgl.opengl.GL13.*;
import static org.lwjgl.opengl.GL20.*;

/** Pack images and the names of their texture units. No pack file is extracted to disk. */
final class PackTextures implements AutoCloseable {
    private final Map<String, Map<String, Image>> stages = new HashMap<>();
    private final Set<Integer> owned = new HashSet<>();
    private final int maxUnits = glGetInteger(GL_MAX_COMBINED_TEXTURE_IMAGE_UNITS);
    private final int[] targets = new int[maxUnits];
    private int highest;
    PackTargets buffers;
    private Image normal, black, white;

    private static final class Image {
        final int target, id;
        Image(int target, int id) { this.target = target; this.id = id; }
    }

    PackTextures(PackInfo info, PackTargets buffers) throws IOException {
        this.buffers = buffers;
        boolean ok = false;
        try {
            normal = pixel(0x8080ffff);
            black = pixel(0);
            white = pixel(0xffffffff);
            for (PackInfo.Texture t : info.textures) {
                if (t.data == null) continue;
                Image image = image(t);
                stages.computeIfAbsent(t.stage, k -> new HashMap<>()).put(t.name, image);
                t.data = null;
            }
            ok = true;
        } finally {
            if (!ok) close();
        }
    }

    private int texture(int target, boolean blur, boolean clamp) {
        int tex = glGenTextures();
        owned.add(tex);
        glBindTexture(target, tex);
        int filter = blur ? GL_LINEAR : GL_NEAREST, wrap = clamp ? GL_CLAMP_TO_EDGE : GL_REPEAT;
        glTexParameteri(target, GL_TEXTURE_MIN_FILTER, filter);
        glTexParameteri(target, GL_TEXTURE_MAG_FILTER, filter);
        glTexParameteri(target, GL_TEXTURE_WRAP_S, wrap);
        if (target != GL_TEXTURE_1D) glTexParameteri(target, GL_TEXTURE_WRAP_T, wrap);
        if (target == GL_TEXTURE_3D) glTexParameteri(target, GL_TEXTURE_WRAP_R, wrap);
        return tex;
    }

    private Image pixel(int rgba) {
        int id = texture(GL_TEXTURE_2D, false, false);
        ByteBuffer data = BufferUtils.createByteBuffer(4);
        for (int i = 24; i >= 0; i -= 8) data.put((byte)(rgba >>> i));
        data.flip();
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, 1, 1, 0, GL_RGBA, GL_UNSIGNED_BYTE, data);
        return new Image(GL_TEXTURE_2D, id);
    }

    private static BufferedImage decode(byte[] bytes) throws IOException {
        try (MemoryCacheImageInputStream stream = new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
            java.util.Iterator<ImageReader> readers = ImageIO.getImageReaders(stream);
            if (!readers.hasNext()) throw new IOException("Unknown pack image format");
            ImageReader reader = readers.next();
            try {
                reader.setInput(stream, true, true);
                if ((long) reader.getWidth(0) * reader.getHeight(0) > (32L << 20))
                    throw new IOException("Shader image is too large");
                return reader.read(0);
            } finally { reader.dispose(); }
        }
    }

    // Unlike ImageIO, a raw pack texture carries no header. Check the actual
    // byte count before passing the direct buffer to the OpenGL driver.
    static int pixelBytes(String format, String type) throws IOException {
        int channels;
        switch (format) {
            case "RED": case "RED_INTEGER": channels = 1; break;
            case "RG": case "RG_INTEGER": channels = 2; break;
            case "RGB": case "BGR": case "RGB_INTEGER": case "BGR_INTEGER": channels = 3; break;
            case "RGBA": case "BGRA": case "RGBA_INTEGER": case "BGRA_INTEGER": channels = 4; break;
            default: throw new IOException("Invalid pixel format " + format);
        }
        switch (type) {
            case "BYTE": case "UNSIGNED_BYTE": return channels;
            case "SHORT": case "UNSIGNED_SHORT": case "HALF_FLOAT": return channels * 2;
            case "INT": case "UNSIGNED_INT": case "FLOAT": return channels * 4;
            default:
                gl(type);
                if (type.startsWith("UNSIGNED_BYTE_")) return 1;
                if (type.startsWith("UNSIGNED_SHORT_")) return 2;
                if (type.startsWith("UNSIGNED_INT_")) return 4;
                throw new IOException("Invalid pixel type " + type);
        }
    }

    private Image image(PackInfo.Texture t) throws IOException {
        if (t.raw) {
            int target = gl(t.target);
            if (target != GL_TEXTURE_1D && target != GL_TEXTURE_2D && target != GL_TEXTURE_3D && target != 0x84F5)
                throw new IOException("Invalid texture target " + t.target);
            int format = gl(t.pixelFormat), type = gl(t.pixelType), internal = gl(t.internal);
            if (t.width <= 0 || t.height <= 0 || t.depth <= 0 || t.width > 16384 || t.height > 16384 || t.depth > 2048
                    || (long) t.width * t.height * t.depth * pixelBytes(t.pixelFormat, t.pixelType) > t.data.length)
                throw new IOException("Invalid dimensions for " + t.name);
            int id = texture(target, t.blur, t.clamp);
            ByteBuffer data = BufferUtils.createByteBuffer(t.data.length);
            data.put(t.data).flip();
            if (target == GL_TEXTURE_3D)
                glTexImage3D(target, 0, internal, t.width, t.height, t.depth, 0, format, type, data);
            else if (target == GL_TEXTURE_1D)
                glTexImage1D(target, 0, internal, t.width, 0, format, type, data);
            else glTexImage2D(target, 0, internal, t.width, t.height, 0, format, type, data);
            return new Image(target, id);
        }
        BufferedImage image = decode(t.data);
        int id = texture(GL_TEXTURE_2D, t.blur, t.clamp);
        int w = image.getWidth(), h = image.getHeight();
        ByteBuffer data = BufferUtils.createByteBuffer(w * h * 4);
        int[] row = new int[w];
        for (int y = 0; y < h; y++) {
            image.getRGB(0, y, w, 1, row, 0, w);
            for (int c : row) data.put((byte)(c >> 16)).put((byte)(c >> 8)).put((byte)c).put((byte)(c >> 24));
        }
        data.flip();
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, w, h, 0, GL_RGBA, GL_UNSIGNED_BYTE, data);
        return new Image(GL_TEXTURE_2D, id);
    }

    private int named(String key, boolean waterShadow) {
        switch (key) {
            case "normals": return normal.id;
            case "specular": return black.id;
            case "depthtex0": case "gdepthtex": return buffers.depth[0];
            case "depthtex1": return buffers.depth[1];
            case "depthtex2": return buffers.depth[2];
            case "shadowtex0": case "shadowtex0HW": case "watershadow": return buffers.shadow[0];
            case "shadowtex1": case "shadowtex1HW": return buffers.shadow[1];
            case "shadow": return buffers.shadow[waterShadow ? 1 : 0];
            case "shadowcolor": case "shadowcolor0": return buffers.shade[0].read;
        }
        if (key.startsWith("shadowcolor") && key.length() == 12) {
            int i = key.charAt(11) - '0';
            return i >= 0 && i < 8 && buffers.shade[i] != null ? buffers.shade[i].read : white.id;
        }
        int i = ShaderPack.bufferIndex(key);
        return i >= 0 && i < 16 && buffers.scene[i] != null ? buffers.scene[i].read : black.id;
    }

    void bind(PackProgram program, String group) {
        Map<String, Image> local = stages.get(group), all = stages.get(null);
        int unit = 4, before = glGetInteger(GL_ACTIVE_TEXTURE);
        boolean waterShadow = false;
        for (PackProgram.Input input : program.samplers) if ("watershadow".equals(input.name)) waterShadow = true;
        try {
            for (PackProgram.Input input : program.samplers) {
                String key = input.name;
                Image image = local == null ? null : local.get(key);
                if (image == null && all != null) image = all.get(key);
                if (image == null && (key.equals("texture") || key.equals("tex") || key.equals("gtexture"))) {
                    glUniform1i(input.location, 0);
                    continue;
                }
                if (image == null && key.equals("lightmap")) {
                    glUniform1i(input.location, 1);
                    continue;
                }
                if (unit >= maxUnits) throw new IllegalStateException("Not enough texture units");
                int tex = image == null ? named(key, waterShadow) : image.id;
                int target = image == null ? GL_TEXTURE_2D : image.target;
                glActiveTexture(GL_TEXTURE0 + unit);
                if (targets[unit] != 0 && targets[unit] != target) glBindTexture(targets[unit], 0);
                glBindTexture(target, tex);
                targets[unit] = target;
                glUniform1i(input.location, unit++);
                highest = Math.max(highest, unit);
            }
        } finally { glActiveTexture(before); }
    }

    void release() {
        if (highest <= 4) return;
        int before = glGetInteger(GL_ACTIVE_TEXTURE);
        for (int i = 4; i < highest; i++) {
            glActiveTexture(GL_TEXTURE0 + i);
            glBindTexture(targets[i], 0);
            targets[i] = 0;
        }
        highest = 0;
        glActiveTexture(before);
    }

    @Override public void close() {
        for (int tex : owned) glDeleteTextures(tex);
        owned.clear();
    }

    private static int gl(String name) throws IOException {
        switch (name) {
            case "TEXTURE_1D": return 0x0DE0;
            case "TEXTURE_2D": return 0x0DE1;
            case "TEXTURE_3D": return 0x806F;
            case "TEXTURE_RECTANGLE": return 0x84F5;
            case "R8": return 0x8229;
            case "RG8": return 0x822B;
            case "RGB8": return 0x8051;
            case "RGBA8": return 0x8058;
            case "R8_SNORM": return 0x8F94;
            case "RG8_SNORM": return 0x8F95;
            case "RGB8_SNORM": return 0x8F96;
            case "RGBA8_SNORM": return 0x8F97;
            case "R16": return 0x822A;
            case "RG16": return 0x822C;
            case "RGB16": return 0x8054;
            case "RGBA16": return 0x805B;
            case "R16_SNORM": return 0x8F98;
            case "RG16_SNORM": return 0x8F99;
            case "RGB16_SNORM": return 0x8F9A;
            case "RGBA16_SNORM": return 0x8F9B;
            case "R16F": return 0x822D;
            case "RG16F": return 0x822F;
            case "RGB16F": return 0x881B;
            case "RGBA16F": return 0x881A;
            case "R32F": return 0x822E;
            case "RG32F": return 0x8230;
            case "RGB32F": return 0x8815;
            case "RGBA32F": return 0x8814;
            case "R8I": return 0x8231;
            case "RG8I": return 0x8237;
            case "RGB8I": return 0x8D8F;
            case "RGBA8I": return 0x8D8E;
            case "R8UI": return 0x8232;
            case "RG8UI": return 0x8238;
            case "RGB8UI": return 0x8D7D;
            case "RGBA8UI": return 0x8D7C;
            case "R16I": return 0x8233;
            case "RG16I": return 0x8239;
            case "RGB16I": return 0x8D89;
            case "RGBA16I": return 0x8D88;
            case "R16UI": return 0x8234;
            case "RG16UI": return 0x823A;
            case "RGB16UI": return 0x8D77;
            case "RGBA16UI": return 0x8D76;
            case "R32I": return 0x8235;
            case "RG32I": return 0x823B;
            case "RGB32I": return 0x8D83;
            case "RGBA32I": return 0x8D82;
            case "R32UI": return 0x8236;
            case "RG32UI": return 0x823C;
            case "RGB32UI": return 0x8D71;
            case "RGBA32UI": return 0x8D70;
            case "R3_G3_B2": return 0x2A10;
            case "RGB5_A1": return 0x8057;
            case "RGB10_A2": return 0x8059;
            case "R11F_G11F_B10F": return 0x8C3A;
            case "RGB9_E5": return 0x8C3D;
            case "RED": return 0x1903;
            case "RG": return 0x8227;
            case "RGB": return 0x1907;
            case "BGR": return 0x80E0;
            case "RGBA": return 0x1908;
            case "BGRA": return 0x80E1;
            case "RED_INTEGER": return 0x8D94;
            case "RG_INTEGER": return 0x8228;
            case "RGB_INTEGER": return 0x8D98;
            case "BGR_INTEGER": return 0x8D9A;
            case "RGBA_INTEGER": return 0x8D99;
            case "BGRA_INTEGER": return 0x8D9B;
            case "BYTE": return 0x1400;
            case "SHORT": return 0x1402;
            case "INT": return 0x1404;
            case "HALF_FLOAT": return 0x140B;
            case "FLOAT": return 0x1406;
            case "UNSIGNED_BYTE": return 0x1401;
            case "UNSIGNED_BYTE_3_3_2": return 0x8032;
            case "UNSIGNED_BYTE_2_3_3_REV": return 0x8362;
            case "UNSIGNED_SHORT": return 0x1403;
            case "UNSIGNED_SHORT_5_6_5": return 0x8363;
            case "UNSIGNED_SHORT_5_6_5_REV": return 0x8364;
            case "UNSIGNED_SHORT_4_4_4_4": return 0x8033;
            case "UNSIGNED_SHORT_4_4_4_4_REV": return 0x8365;
            case "UNSIGNED_SHORT_5_5_5_1": return 0x8034;
            case "UNSIGNED_SHORT_1_5_5_5_REV": return 0x8366;
            case "UNSIGNED_INT": return 0x1405;
            case "UNSIGNED_INT_8_8_8_8": return 0x8035;
            case "UNSIGNED_INT_8_8_8_8_REV": return 0x8367;
            case "UNSIGNED_INT_10_10_10_2": return 0x8036;
            case "UNSIGNED_INT_2_10_10_10_REV": return 0x8368;
            case "UNSIGNED_INT_10F_11F_11F_REV": return 0x8C3B;
            case "UNSIGNED_INT_5_9_9_9_REV": return 0x8C3E;
            default: throw new IOException("Unknown texture format " + name);
        }
    }
}
