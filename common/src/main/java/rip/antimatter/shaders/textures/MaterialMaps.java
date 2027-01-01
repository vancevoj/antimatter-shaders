package rip.antimatter.shaders.textures;

import com.mojang.blaze3d.platform.NativeImage;
import rip.antimatter.shaders.Log;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import org.lwjgl.system.MemoryUtil;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Normal and specular maps of resource packs (labPBR: {@code stone_n.png}, {@code stone_s.png} next to {@code stone.png}),
 * as bytes for the renderer: for an atlas in the atlas's own layout, so a program reads them at the coordinate of the
 * colour, or for a texture that stands alone (mobs). Where a resource pack has no map the neutral value stays: a flat
 * normal (128, 128, 255, 255), no specular (0, 0, 0, 0). An animated texture gets the map of its first frame.
 */
public final class MaterialMaps {
    /** {@code levels[0]} is the full size, RGBA, one byte each, in native memory: {@link #free} it when the graphics card has it. */
    public static final class Pixels {
        public final int width, height;
        public final ByteBuffer[] levels;
        /** How many textures of the atlas have a map. */
        public final int maps;

        Pixels(int width, int height, ByteBuffer[] levels, int maps) {
            this.width = width;
            this.height = height;
            this.levels = levels;
            this.maps = maps;
        }

        public void free() {
            for (int i = 0; i < levels.length; i++) {
                if (levels[i] != null) MemoryUtil.memFree(levels[i]);
                levels[i] = null;
            }
        }
    }

    private static volatile int generation;

    private MaterialMaps() {
    }

    /** Moves with every reload of the game's resources: maps made before are of other resource packs and other atlases. */
    public static int generation() {
        return generation;
    }

    public static void reloaded() {
        generation++;
    }

    /**
     * The normal ({@code specular} false) or specular maps of an atlas, made on other cores; null when no resource pack
     * has any. The list of sprites is read before this returns, so call it on the render thread.
     */
    public static CompletableFuture<Pixels> atlas(TextureAtlas atlas, boolean specular) {
        ResourceManager rm = Minecraft.getInstance().getResourceManager();
        List<TextureAtlasSprite> sprites = new ArrayList<>(atlas.sprites);
        int w = atlas.width, h = atlas.height, mips = atlas.maxMipLevel;
        return CompletableFuture.supplyAsync(() -> build(rm, sprites, w, h, mips, specular));
    }

    private static Pixels build(ResourceManager rm, List<TextureAtlasSprite> sprites, int w, int h, int mips, boolean specular) {
        String end = specular ? "_s.png" : "_n.png";
        Map<Identifier, Resource> found = rm.listResources("textures", id -> id.getPath().endsWith(end));
        record Job(TextureAtlasSprite sprite, Resource map) {
        }
        List<Job> jobs = new ArrayList<>();
        for (TextureAtlasSprite s : sprites) {
            Identifier n = s.contents().name();
            Resource r = found.get(Identifier.fromNamespaceAndPath(n.getNamespace(), "textures/" + n.getPath() + end));
            if (r != null) jobs.add(new Job(s, r));
        }
        if (jobs.isEmpty()) return null;
        long t0 = System.nanoTime();
        ByteBuffer base = MemoryUtil.memAlloc(w * h * 4);
        int neutral = specular ? 0 : 0xFFFF8080;
        long at = MemoryUtil.memAddress(base);
        if (neutral == 0) MemoryUtil.memSet(at, 0, (long) w * h * 4);
        else for (long i = 0; i < (long) w * h; i++) MemoryUtil.memPutInt(at + i * 4, neutral);
        AtomicInteger n = new AtomicInteger();
        jobs.parallelStream().forEach(j -> {
            if (put(at, w, h, j.sprite, j.map)) n.incrementAndGet();
        });
        ByteBuffer[] levels = new ByteBuffer[mips + 1];
        levels[0] = base;
        for (int l = 1; l <= mips; l++) levels[l] = half(levels[l - 1], Math.max(1, w >> l - 1), Math.max(1, h >> l - 1));
        Log.info((specular ? "Specular" : "Normal") + " maps: " + n + " of " + sprites.size() + " textures, atlas " + w + "x" + h + ", " + (System.nanoTime() - t0) / 1_000_000 + " ms");
        return new Pixels(w, h, levels, n.get());
    }

    /** One map into its sprite's place, at the sprite's size, its edge repeated over the space around the sprite. */
    private static boolean put(long atlas, int w, int h, TextureAtlasSprite sprite, Resource map) {
        int sw = sprite.contents().width(), sh = sprite.contents().height();
        try (InputStream in = map.open(); NativeImage img = NativeImage.read(in)) {
            int iw = img.getWidth(), ih = img.getHeight();
            // frames stand below each other: the first one has the sprite's shape
            int fh = Math.min(ih, Math.max(1, (int) ((long) iw * sh / sw)));
            int pad = sprite.padding, x0 = sprite.getX(), y0 = sprite.getY();
            for (int y = 0; y < sh + 2 * pad; y++) {
                if (y0 + y < 0 || y0 + y >= h) continue;
                int sy = Math.clamp(y - pad, 0, sh - 1);
                for (int x = 0; x < sw + 2 * pad; x++) {
                    if (x0 + x < 0 || x0 + x >= w) continue;
                    int sx = Math.clamp(x - pad, 0, sw - 1);
                    MemoryUtil.memPutInt(atlas + 4L * ((long) (y0 + y) * w + x0 + x), pixel(img, iw, fh, sx, sy, sw, sh));
                }
            }
            return true;
        } catch (IOException | RuntimeException e) {
            Log.warn("Map of " + sprite.contents().name() + ": " + e.getMessage());
            return false;
        }
    }

    /** The map's value for a pixel of the texture, as bytes RGBA: the mean of its pixels when the map is finer, the nearest one when it is coarser. */
    private static int pixel(NativeImage img, int iw, int ih, int x, int y, int w, int h) {
        int x0 = x * iw / w, x1 = Math.max(x0 + 1, (x + 1) * iw / w), y0 = y * ih / h, y1 = Math.max(y0 + 1, (y + 1) * ih / h);
        if (x1 - x0 == 1 && y1 - y0 == 1) return abgr(img, x0, y0);
        int a = 0, b = 0, g = 0, r = 0, n = (x1 - x0) * (y1 - y0);
        for (int j = y0; j < y1; j++) {
            for (int i = x0; i < x1; i++) {
                int p = abgr(img, i, j);
                a += p >>> 24;
                b += p >> 16 & 255;
                g += p >> 8 & 255;
                r += p & 255;
            }
        }
        return (a / n) << 24 | (b / n) << 16 | (g / n) << 8 | r / n;
    }

    private static int abgr(NativeImage img, int x, int y) {
        int p = img.getPixel(x, y);
        return p & 0xFF00FF00 | p >> 16 & 255 | (p & 255) << 16;
    }

    /** The next smaller level: the mean of four pixels. */
    private static ByteBuffer half(ByteBuffer from, int w, int h) {
        int nw = Math.max(1, w >> 1), nh = Math.max(1, h >> 1);
        ByteBuffer to = MemoryUtil.memAlloc(nw * nh * 4);
        long a = MemoryUtil.memAddress(from), b = MemoryUtil.memAddress(to);
        for (int y = 0; y < nh; y++) {
            int y0 = Math.min(h - 1, y * 2), y1 = Math.min(h - 1, y * 2 + 1);
            for (int x = 0; x < nw; x++) {
                int x0 = Math.min(w - 1, x * 2), x1 = Math.min(w - 1, x * 2 + 1);
                long p = MemoryUtil.memGetInt(a + 4L * ((long) y0 * w + x0)) & 0xFFFFFFFFL, q = MemoryUtil.memGetInt(a + 4L * ((long) y0 * w + x1)) & 0xFFFFFFFFL,
                        r = MemoryUtil.memGetInt(a + 4L * ((long) y1 * w + x0)) & 0xFFFFFFFFL, s = MemoryUtil.memGetInt(a + 4L * ((long) y1 * w + x1)) & 0xFFFFFFFFL;
                // two channels at a time, with room for the sum of four
                long even = (p & 0xFF00FF) + (q & 0xFF00FF) + (r & 0xFF00FF) + (s & 0xFF00FF) + 0x20002, odd = (p >> 8 & 0xFF00FF) + (q >> 8 & 0xFF00FF) + (r >> 8 & 0xFF00FF) + (s >> 8 & 0xFF00FF) + 0x20002;
                MemoryUtil.memPutInt(b + 4L * ((long) y * nw + x), (int) (even >> 2 & 0xFF00FF | (odd >> 2 & 0xFF00FF) << 8));
            }
        }
        return to;
    }

    /**
     * The normal or specular map of a texture that is not in an atlas ({@code minecraft:textures/entity/cow/cow.png}), or
     * null. One level: the game draws these textures without smaller ones.
     */
    public static Pixels single(Identifier texture, boolean specular) {
        String p = texture.getPath();
        if (!p.endsWith(".png")) return null;
        Identifier id = Identifier.fromNamespaceAndPath(texture.getNamespace(), p.substring(0, p.length() - 4) + (specular ? "_s.png" : "_n.png"));
        Resource r = Minecraft.getInstance().getResourceManager().getResource(id).orElse(null);
        if (r == null) return null;
        try (InputStream in = r.open(); NativeImage img = NativeImage.read(in)) {
            return pixels(img);
        } catch (IOException | RuntimeException e) {
            Log.warn("Map " + id + ": " + e.getMessage());
            return null;
        }
    }

    static Pixels pixels(NativeImage img) {
        int w = img.getWidth(), h = img.getHeight();
        ByteBuffer b = MemoryUtil.memAlloc(w * h * 4);
        long at = MemoryUtil.memAddress(b);
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) MemoryUtil.memPutInt(at + 4L * ((long) y * w + x), abgr(img, x, y));
        return new Pixels(w, h, new ByteBuffer[]{b}, 1);
    }
}
