package rip.antimatter.shaders;

import rip.antimatter.shaders.pack.PackInfo;
import java.io.IOException;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.*;

import static org.lwjgl.opengl.GL11.*;
import static org.lwjgl.opengl.GL12.*;
import static org.lwjgl.opengl.GL14.*;
import static org.lwjgl.opengl.GL20.*;
import static org.lwjgl.opengl.GL30.*;

/** Color attachments are numbered by output location, not by the name of the pack texture.
 * A composite reads the published side of a pair while it draws into the other side. */
final class PackTargets implements AutoCloseable {
    static final int[] FIRST = {0};
    private static final float[] WHITE = {1, 1, 1, 1}, BLACK = {0, 0, 0, 0};
    private final float[] fog = {0, 0, 0, 1};
    private final IntBuffer list = BufferUtils.createIntBuffer(16);
    private final List<Integer> owned = new ArrayList<>();
    private final int frame = glGenFramebuffers();
    private final int[] bound = new int[16];
    private final int maxSlots = Math.min(16, Math.min(glGetInteger(GL_MAX_COLOR_ATTACHMENTS), glGetInteger(GL_MAX_DRAW_BUFFERS)));
    private final int limit = glGetInteger(GL_MAX_TEXTURE_SIZE);
    private int count, attached;
    private boolean first = true;
    final int width, height, size;
    final Pair[] scene = new Pair[16], shade = new Pair[8];
    final int[] depth = new int[3], shadow = new int[2];
    int mask;
    private long bytes;

    static final class Pair {
        final int w, h, filter;
        final PackInfo.Target target;
        final float[] clear;
        int read, write, mipmapped;

        Pair(PackInfo.Target target, int width, int height, int filter, float[] fallback) {
            this.target = target;
            clear = target.clearColor != null ? target.clearColor : fallback;
            this.filter = filter;
            w = length(target.width, target.absolute, width);
            h = length(target.height, target.absolute, height);
        }

        private static int length(float n, boolean absolute, int total) {
            return n <= 0 ? total : Math.max(1, Math.round(absolute ? n : total * n));
        }

        void flip() {
            if (write == 0) return;
            int t = read;
            read = write;
            write = t;
        }
    }

    private int allocate(int w, int h, int filter, int... format) throws IOException {
        if (w < 1 || h < 1 || w > limit || h > limit || (bytes += (long) w * h * 4) > (2048L << 20))
            throw new IOException("The shader pack needs smaller render targets");
        int id = glGenTextures();
        owned.add(id);
        glBindTexture(GL_TEXTURE_2D, id);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, filter);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, filter);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
        glTexImage2D(GL_TEXTURE_2D, 0, format[0], w, h, 0, format[1], format[2], (java.nio.ByteBuffer) null);
        return id;
    }

    private void create(Pair[] pairs, PackInfo.Target[] targets, int w, int h, boolean[] nearest, int paired) throws IOException {
        for (int i = 0; i < targets.length; i++) {
            PackInfo.Target target = targets[i];
            if (!target.used && i != 0 && (paired & 1 << i) == 0) continue;
            int[] f = format(target.format);
            int filter = f[3] == 1 || nearest != null && nearest[i] ? GL_NEAREST : GL_LINEAR;
            float[] defaultColor = pairs == shade ? WHITE : i == 0 ? fog : i == 1 ? WHITE : BLACK;
            Pair pair = pairs[i] = new Pair(target, w, h, filter, defaultColor);
            pair.read = allocate(pair.w, pair.h, filter, f);
            if ((paired & 1 << i) != 0) pair.write = allocate(pair.w, pair.h, filter, f);
        }
    }

    private static int paired(PackInfo info, boolean shadows) {
        int mask = 0;
        for (String name : PackInfo.GROUPS) {
            if (name.equals("final") || name.equals("shadow") || shadows != name.equals("shadowcomp")) continue;
            mask |= info.flipBefore.getOrDefault(name, 0);
            for (PackInfo.Program p : info.passes.get(name)) {
                mask |= p.flipOn;
                for (int n : p.drawBuffers == null ? FIRST : p.drawBuffers) if (n >= 0 && n < 16) mask |= 1 << n;
            }
        }
        return mask;
    }

    PackTargets(PackInfo info, int w, int h) throws IOException {
        width = w;
        height = h;
        size = info.shadow.on ? info.shadow.resolution : 1;
        boolean ok = false;
        try {
            create(scene, info.targets, w, h, null, paired(info, false));
            create(shade, info.shadow.colors, size, size, info.shadow.colorNearest, paired(info, true));
            for (int i = 0; i < depth.length; i++)
                depth[i] = allocate(w, h, GL_NEAREST, GL_DEPTH_COMPONENT24, GL_DEPTH_COMPONENT, GL_UNSIGNED_INT);
            for (int i = 0; i < shadow.length; i++) {
                shadow[i] = allocate(size, size, info.shadow.nearest[i] ? GL_NEAREST : GL_LINEAR,
                        GL_DEPTH_COMPONENT24, GL_DEPTH_COMPONENT, GL_UNSIGNED_INT);
                if (info.shadow.compare[i]) glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_COMPARE_MODE, GL_COMPARE_R_TO_TEXTURE);
            }
            ok = true;
        } finally { if (!ok) close(); }
    }

    private void color(int slot, int id) {
        if (bound[slot] == id) return;
        glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0 + slot, GL_TEXTURE_2D, id, 0);
        bound[slot] = id;
    }

    private void depth(int id) {
        if (attached == id) return;
        glFramebufferTexture2D(GL_FRAMEBUFFER, GL_DEPTH_ATTACHMENT, GL_TEXTURE_2D, id, 0);
        attached = id;
    }

    private void check() {
        int status = glCheckFramebufferStatus(GL_FRAMEBUFFER);
        if (status != GL_FRAMEBUFFER_COMPLETE)
            throw new IllegalStateException("Shader framebuffer " + Integer.toHexString(status));
    }

    void clear(FloatBuffer background) {
        for (int i = 0; i < 3; i++) fog[i] = background.get(i);
        glBindFramebuffer(GL_FRAMEBUFFER, frame);
        glDrawBuffer(GL_COLOR_ATTACHMENT0);
        glReadBuffer(GL_COLOR_ATTACHMENT0);
        while (count > 1) color(--count, 0);
        count = 1;
        depth(0);
        glDepthMask(true);
        glClearDepth(1);
        for (int group = 0; group < 2; group++) {
            Pair[] buffers = group == 0 ? scene : shade;
            for (Pair b : buffers) {
                if (b == null || !first && !b.target.clear) continue;
                b.mipmapped = 0;
                float[] c = b.clear;
                glClearColor(c[0], c[1], c[2], c[3]);
                color(0, b.read);
                if (first) check();
                glClear(GL_COLOR_BUFFER_BIT);
                if (b.write != 0) {
                    color(0, b.write);
                    glClear(GL_COLOR_BUFFER_BIT);
                }
            }
            depth(group == 0 ? depth[0] : shadow[0]);
            glClear(GL_DEPTH_BUFFER_BIT);
            depth(0);
        }
        first = false;
        glDepthMask(false);
    }

    void output(Pair[] bank, int[] slots, int z, boolean post) {
        glBindFramebuffer(GL_FRAMEBUFFER, frame);
        depth(z);
        if (slots == null) slots = FIRST;
        if (slots.length > maxSlots) throw new IllegalStateException("Not enough simultaneous shader outputs");
        int w = 0, h = 0;
        mask = 0;
        list.clear();
        for (int i = 0; i < slots.length; i++) {
            int n = slots[i];
            Pair p = n < 0 || n >= bank.length ? null : bank[n];
            if (p == null) {
                list.put(GL_NONE);
                color(i, 0);
            } else {
                int target = post ? p.write : p.read;
                if (target == p.mipmapped) p.mipmapped = 0;
                color(i, target);
                mask |= 1 << n;
                list.put(GL_COLOR_ATTACHMENT0 + i);
                if (w == 0) { w = p.w; h = p.h; }
            }
        }
        while (count > slots.length) color(--count, 0);
        count = slots.length;
        list.flip();
        if (slots.length == 0) glDrawBuffer(GL_NONE);
        else glDrawBuffers(list);
        glReadBuffer(slots.length > 0 ? list.get(0) : GL_NONE);
        check();
        if (post) glViewport(0, 0, w, h);
    }

    void view() { output(scene, FIRST, depth[0], false); }

    void copyDepth(boolean light, int i) {
        glBindFramebuffer(GL_READ_FRAMEBUFFER, frame);
        glBindTexture(GL_TEXTURE_2D, light ? shadow[i] : depth[i]);
        glCopyTexSubImage2D(GL_TEXTURE_2D, 0, 0, 0, 0, 0, light ? size : width, light ? size : height);
    }

    static void flip(Pair[] bank, int mask) {
        for (int i = 0; i < bank.length; i++) if ((mask & 1 << i) != 0 && bank[i] != null) bank[i].flip();
    }

    static void mip(int id, int filter) {
        glBindTexture(GL_TEXTURE_2D, id);
        glGenerateMipmap(GL_TEXTURE_2D);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, filter == GL_NEAREST ? GL_NEAREST_MIPMAP_NEAREST : GL_LINEAR_MIPMAP_LINEAR);
    }

    static void mips(Pair[] bank, int mask) {
        if (mask == 0) return;
        boolean reuse = rip.antimatter.core.Feature.PACK_MIPMAPS.on();
        for (int i = 0; i < bank.length; i++) {
            Pair p = bank[i];
            if ((mask & 1 << i) == 0 || p == null || reuse && p.mipmapped == p.read) continue;
            mip(p.read, p.filter);
            p.mipmapped = p.read;
        }
    }

    @Override public void close() {
        glDeleteFramebuffers(frame);
        for (int id : owned) glDeleteTextures(id);
        owned.clear();
    }

    public static int[] format(String name) {
        String n = name.trim().toUpperCase(Locale.ROOT);
        switch (n) {
            case "R8": return new int[]{GL30.GL_R8, GL11.GL_RED, GL11.GL_UNSIGNED_BYTE, 0};
            case "RG8": return new int[]{GL30.GL_RG8, GL30.GL_RG, GL11.GL_UNSIGNED_BYTE, 0};
            case "RGB8": return new int[]{GL11.GL_RGB8, GL11.GL_RGB, GL11.GL_UNSIGNED_BYTE, 0};
            case "R8_SNORM": return new int[]{0x8F94, GL11.GL_RED, GL11.GL_BYTE, 0};
            case "RG8_SNORM": return new int[]{0x8F95, GL30.GL_RG, GL11.GL_BYTE, 0};
            case "RGB8_SNORM": return new int[]{0x8F96, GL11.GL_RGB, GL11.GL_BYTE, 0};
            case "RGBA8_SNORM": return new int[]{0x8F97, GL11.GL_RGBA, GL11.GL_BYTE, 0};
            case "R16": return new int[]{0x822A, GL11.GL_RED, GL11.GL_UNSIGNED_SHORT, 0};
            case "RG16": return new int[]{0x822C, GL30.GL_RG, GL11.GL_UNSIGNED_SHORT, 0};
            case "RGB16": return new int[]{GL11.GL_RGB16, GL11.GL_RGB, GL11.GL_UNSIGNED_SHORT, 0};
            case "RGBA16": return new int[]{GL11.GL_RGBA16, GL11.GL_RGBA, GL11.GL_UNSIGNED_SHORT, 0};
            case "R16_SNORM": return new int[]{0x8F98, GL11.GL_RED, GL11.GL_SHORT, 0};
            case "RG16_SNORM": return new int[]{0x8F99, GL30.GL_RG, GL11.GL_SHORT, 0};
            case "RGB16_SNORM": return new int[]{0x8F9A, GL11.GL_RGB, GL11.GL_SHORT, 0};
            case "RGBA16_SNORM": return new int[]{0x8F9B, GL11.GL_RGBA, GL11.GL_SHORT, 0};
            case "R16F": return new int[]{GL30.GL_R16F, GL11.GL_RED, GL11.GL_FLOAT, 0};
            case "RG16F": return new int[]{GL30.GL_RG16F, GL30.GL_RG, GL11.GL_FLOAT, 0};
            case "RGB16F": return new int[]{GL30.GL_RGB16F, GL11.GL_RGB, GL11.GL_FLOAT, 0};
            case "RGBA16F": return new int[]{GL30.GL_RGBA16F, GL11.GL_RGBA, GL11.GL_FLOAT, 0};
            case "R32F": return new int[]{GL30.GL_R32F, GL11.GL_RED, GL11.GL_FLOAT, 0};
            case "RG32F": return new int[]{GL30.GL_RG32F, GL30.GL_RG, GL11.GL_FLOAT, 0};
            case "RGB32F": return new int[]{GL30.GL_RGB32F, GL11.GL_RGB, GL11.GL_FLOAT, 0};
            case "RGBA32F": return new int[]{GL30.GL_RGBA32F, GL11.GL_RGBA, GL11.GL_FLOAT, 0};
            case "R8I": return new int[]{GL30.GL_R8I, GL30.GL_RED_INTEGER, GL11.GL_BYTE, 1};
            case "RG8I": return new int[]{GL30.GL_RG8I, GL30.GL_RG_INTEGER, GL11.GL_BYTE, 1};
            case "RGB8I": return new int[]{GL30.GL_RGB8I, GL30.GL_RGB_INTEGER, GL11.GL_BYTE, 1};
            case "RGBA8I": return new int[]{GL30.GL_RGBA8I, GL30.GL_RGBA_INTEGER, GL11.GL_BYTE, 1};
            case "R8UI": return new int[]{GL30.GL_R8UI, GL30.GL_RED_INTEGER, GL11.GL_UNSIGNED_BYTE, 1};
            case "RG8UI": return new int[]{GL30.GL_RG8UI, GL30.GL_RG_INTEGER, GL11.GL_UNSIGNED_BYTE, 1};
            case "RGB8UI": return new int[]{GL30.GL_RGB8UI, GL30.GL_RGB_INTEGER, GL11.GL_UNSIGNED_BYTE, 1};
            case "RGBA8UI": return new int[]{GL30.GL_RGBA8UI, GL30.GL_RGBA_INTEGER, GL11.GL_UNSIGNED_BYTE, 1};
            case "R16I": return new int[]{GL30.GL_R16I, GL30.GL_RED_INTEGER, GL11.GL_SHORT, 1};
            case "RG16I": return new int[]{GL30.GL_RG16I, GL30.GL_RG_INTEGER, GL11.GL_SHORT, 1};
            case "RGB16I": return new int[]{GL30.GL_RGB16I, GL30.GL_RGB_INTEGER, GL11.GL_SHORT, 1};
            case "RGBA16I": return new int[]{GL30.GL_RGBA16I, GL30.GL_RGBA_INTEGER, GL11.GL_SHORT, 1};
            case "R16UI": return new int[]{GL30.GL_R16UI, GL30.GL_RED_INTEGER, GL11.GL_UNSIGNED_SHORT, 1};
            case "RG16UI": return new int[]{GL30.GL_RG16UI, GL30.GL_RG_INTEGER, GL11.GL_UNSIGNED_SHORT, 1};
            case "RGB16UI": return new int[]{GL30.GL_RGB16UI, GL30.GL_RGB_INTEGER, GL11.GL_UNSIGNED_SHORT, 1};
            case "RGBA16UI": return new int[]{GL30.GL_RGBA16UI, GL30.GL_RGBA_INTEGER, GL11.GL_UNSIGNED_SHORT, 1};
            case "R32I": return new int[]{GL30.GL_R32I, GL30.GL_RED_INTEGER, GL11.GL_INT, 1};
            case "RG32I": return new int[]{GL30.GL_RG32I, GL30.GL_RG_INTEGER, GL11.GL_INT, 1};
            case "RGB32I": return new int[]{GL30.GL_RGB32I, GL30.GL_RGB_INTEGER, GL11.GL_INT, 1};
            case "RGBA32I": return new int[]{GL30.GL_RGBA32I, GL30.GL_RGBA_INTEGER, GL11.GL_INT, 1};
            case "R32UI": return new int[]{GL30.GL_R32UI, GL30.GL_RED_INTEGER, GL11.GL_UNSIGNED_INT, 1};
            case "RG32UI": return new int[]{GL30.GL_RG32UI, GL30.GL_RG_INTEGER, GL11.GL_UNSIGNED_INT, 1};
            case "RGB32UI": return new int[]{GL30.GL_RGB32UI, GL30.GL_RGB_INTEGER, GL11.GL_UNSIGNED_INT, 1};
            case "RGBA32UI": return new int[]{GL30.GL_RGBA32UI, GL30.GL_RGBA_INTEGER, GL11.GL_UNSIGNED_INT, 1};
            case "R3_G3_B2": return new int[]{GL11.GL_R3_G3_B2, GL11.GL_RGB, GL11.GL_UNSIGNED_BYTE, 0};
            case "RGB5_A1": return new int[]{GL11.GL_RGB5_A1, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, 0};
            case "RGB10_A2": return new int[]{GL11.GL_RGB10_A2, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, 0};
            case "R11F_G11F_B10F": return new int[]{GL30.GL_R11F_G11F_B10F, GL11.GL_RGB, GL11.GL_FLOAT, 0};
            case "RGB9_E5": return new int[]{GL30.GL_RGB9_E5, GL11.GL_RGB, GL11.GL_FLOAT, 0};
            default: return new int[]{GL11.GL_RGBA8, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, 0};
        }
    }
}
