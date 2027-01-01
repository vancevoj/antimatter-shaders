package rip.antimatter.shaders.render;

import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.platform.NativeImage;
import rip.antimatter.shaders.Log;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL12C;
import org.lwjgl.opengl.GL30C;

import java.io.InputStream;
import java.util.Map;

/**
 * Resource packs' normal and specular maps (labPBR: {@code <texture>_n.png}, {@code <texture>_s.png} next to each block
 * texture) stitched in the block atlas's own layout, so a terrain shader reads them at the albedo's atlas coordinate.
 * Built on first use after each resource reload, on the render thread; nothing is allocated when no pack has them.
 * Sprites without a map keep the neutral texel (flat normal (128, 128, 255, 255), specular zero). Animated sprites
 * get their first frame; maps at a multiple of the sprite's size are scaled down to it.
 */
public final class PbrAtlas {
    static final int NORMAL = 1, SPECULAR = 2, BOTH = NORMAL | SPECULAR;
    private static int prepared;
    private static int normals;
    private static int specular;
    private static volatile long reloads;

    private static long builtReload = -1;
    private static int builtAtlas;

    private PbrAtlas() {
    }

    static long generation() { return reloads; }

    /** Resources reloaded: build again on the next use. Any thread. */
    public static synchronized void invalidate() {
        reloads++;
    }

    /** The normal map atlas, or 0 when no resource pack has normal maps (or before {@link #prepare}). */
    public static int normals() {
        return normals;
    }

    /** The specular map atlas, or 0 when no resource pack has specular maps (or before {@link #prepare}). */
    public static int specular() {
        return specular;
    }

    /**
     * At the start of a world frame (before anything draws): builds the atlases if resources were reloaded since. The
     * framebuffers, viewport and the active unit's texture are as they were afterwards. Render thread.
     */
    public static void prepare() {
        prepare(BOTH);
    }

    static void prepare(int requested) {
        long generation = reloads;
        if (requested == 0) {
            // An unrelated resource reload may have obsoleted a previous pack's maps.
            if (prepared != 0 && builtReload != generation) delete();
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        AbstractTexture t = mc.getTextureManager().getTexture(TextureAtlas.LOCATION_BLOCKS);
        if (!(t instanceof TextureAtlas atlas)) {
            return;
        }
        int atlasId = atlas.getId();
        if (builtReload != generation || builtAtlas != atlasId) {
            delete();
            builtReload = generation;
            builtAtlas = atlasId;
        }
        // Switching packs can add a consumer. Keep any existing map and build only the newly
        // requested one. Remember empty searches too, until a resource change.
        int missing = requested & ~prepared;
        if (missing == 0) return;
        prepared |= missing;
        long t0 = System.nanoTime();
        int draw = GL11C.glGetInteger(GL30C.GL_DRAW_FRAMEBUFFER_BINDING);
        int read = GL11C.glGetInteger(GL30C.GL_READ_FRAMEBUFFER_BINDING);
        int[] vp = new int[4];
        GL11C.glGetIntegerv(GL11C.GL_VIEWPORT, vp);
        int bound = GL11C.glGetInteger(GL11C.GL_TEXTURE_BINDING_2D);
        try {
            build(mc.getResourceManager(), atlas, atlasId, missing);
        } catch (Throwable e) {
            Log.warn("PBR atlas: could not build requested maps (" + e + "), using neutral textures");
            discard(missing);
        }
        GlStateManager._glBindFramebuffer(GL30C.GL_DRAW_FRAMEBUFFER, draw);
        GlStateManager._glBindFramebuffer(GL30C.GL_READ_FRAMEBUFFER, read);
        GlStateManager._viewport(vp[0], vp[1], vp[2], vp[3]);
        GlStateManager._bindTexture(bound);
        if (normals != 0 || specular != 0) {
            Log.info(String.format(java.util.Locale.ROOT, "PBR atlas: normal maps %s, specular maps %s (%.0f ms)",
                    normals != 0 ? "yes" : "no", specular != 0 ? "yes" : "no", (System.nanoTime() - t0) / 1e6));
        }
    }

    private static void build(ResourceManager rm, TextureAtlas atlas, int atlasId, int missing) throws Exception {
        Map<ResourceLocation, Resource> found = rm.listResources("textures",
                p -> (missing & NORMAL) != 0 && p.getPath().endsWith("_n.png")
                        || (missing & SPECULAR) != 0 && p.getPath().endsWith("_s.png"));
        if (found.isEmpty()) {
            return;
        }
        GlStateManager._bindTexture(atlasId);
        int w = GL11C.glGetTexLevelParameteri(GL11C.GL_TEXTURE_2D, 0, GL11C.GL_TEXTURE_WIDTH);
        int h = GL11C.glGetTexLevelParameteri(GL11C.GL_TEXTURE_2D, 0, GL11C.GL_TEXTURE_HEIGHT);
        int levels = Math.max(0, GL11C.glGetTexParameteri(GL11C.GL_TEXTURE_2D, GL12C.GL_TEXTURE_MAX_LEVEL));
        levels = Math.min(levels, 4);
        int nCount = 0;
        int sCount = 0;
        for (TextureAtlasSprite sprite : atlas.texturesByName.values()) {
            ResourceLocation name = sprite.contents().name();
            for (int k = 0; k < 2; k++) {
                if ((missing & (1 << k)) == 0) continue;
                ResourceLocation file = ResourceLocation.fromNamespaceAndPath(name.getNamespace(),
                        "textures/" + name.getPath() + (k == 0 ? "_n.png" : "_s.png"));
                Resource r = found.get(file);
                if (r == null) {
                    continue;
                }
                if (k == 0 && normals == 0) {
                    normals = create(w, h, levels, 0.5f, 0.5f, 1f, 1f);
                } else if (k == 1 && specular == 0) {
                    specular = create(w, h, levels, 0f, 0f, 0f, 0f);
                }
                if (upload(k == 0 ? normals : specular, r, sprite)) {
                    if (k == 0) {
                        nCount++;
                    } else {
                        sCount++;
                    }
                }
            }
        }
        for (int k = 0; k < 2; k++) {
            int tex = k == 0 ? normals : specular;
            if ((missing & (1 << k)) != 0 && tex != 0 && levels > 0) {
                GlStateManager._bindTexture(tex);
                GL30C.glGenerateMipmap(GL11C.GL_TEXTURE_2D);
            }
        }
        Log.info("PBR atlas " + w + "x" + h + ": " + nCount + " normal and " + sCount + " specular maps of " + found.size() + " found");
    }

    private static int create(int w, int h, int levels, float r, float g, float b, float a) {
        int t = GlStateManager._genTexture();
        GlStateManager._bindTexture(t);
        GlStateManager._texParameter(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_MIN_FILTER, levels > 0 ? GL11C.GL_NEAREST_MIPMAP_LINEAR : GL11C.GL_NEAREST);
        GlStateManager._texParameter(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_MAG_FILTER, GL11C.GL_NEAREST);
        GlStateManager._texParameter(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_WRAP_S, GL12C.GL_CLAMP_TO_EDGE);
        GlStateManager._texParameter(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_WRAP_T, GL12C.GL_CLAMP_TO_EDGE);
        GlStateManager._texParameter(GL11C.GL_TEXTURE_2D, GL12C.GL_TEXTURE_MAX_LEVEL, levels);
        for (int l = 0; l <= levels; l++) {
            GL11C.glTexImage2D(GL11C.GL_TEXTURE_2D, l, GL11C.GL_RGBA8, Math.max(1, w >> l), Math.max(1, h >> l), 0, GL11C.GL_RGBA,
                    GL11C.GL_UNSIGNED_BYTE, (java.nio.ByteBuffer) null);
        }
        // the neutral texel everywhere (a clear, not a host buffer the atlas's size)
        int fbo = GlStateManager.glGenFramebuffers();
        GlStateManager._glBindFramebuffer(GL30C.GL_FRAMEBUFFER, fbo);
        GlStateManager._glFramebufferTexture2D(GL30C.GL_FRAMEBUFFER, GL30C.GL_COLOR_ATTACHMENT0, GL11C.GL_TEXTURE_2D, t, 0);
        GL11C.glDrawBuffer(GL30C.GL_COLOR_ATTACHMENT0);
        GL11C.glViewport(0, 0, w, h);
        GL11C.glClearColor(r, g, b, a);
        GL11C.glClear(GL11C.GL_COLOR_BUFFER_BIT);
        GL11C.glClearColor(0f, 0f, 0f, 0f);
        GlStateManager._glBindFramebuffer(GL30C.GL_FRAMEBUFFER, 0);
        GlStateManager._glDeleteFramebuffers(fbo);
        GlStateManager._bindTexture(t);
        return t;
    }

    /** One map into the sprite's place: the first frame, scaled down when the map is a multiple of the sprite's size. */
    private static boolean upload(int tex, Resource r, TextureAtlasSprite sprite) {
        int sw = sprite.contents().width();
        int sh = sprite.contents().height();
        try (InputStream in = r.open(); NativeImage img = NativeImage.read(in)) {
            int scale = Math.max(1, img.getWidth() / sw);
            if (img.getWidth() < sw || img.getHeight() < sh * scale) {
                return false;
            }
            GlStateManager._bindTexture(tex);
            if (scale == 1) {
                img.upload(0, sprite.getX(), sprite.getY(), 0, 0, sw, sh, false, false);
            } else {
                try (NativeImage small = new NativeImage(sw, sh, false)) {
                    img.resizeSubRectTo(0, 0, sw * scale, sh * scale, small);
                    small.upload(0, sprite.getX(), sprite.getY(), 0, 0, sw, sh, false, false);
                }
            }
            return true;
        } catch (Exception e) {
            Log.warn("PBR atlas: " + sprite.contents().name() + ": " + e.getMessage());
            return false;
        }
    }

    private static void delete() {
        discard(BOTH);
        prepared = 0;
    }

    private static void discard(int mask) {
        if ((mask & NORMAL) != 0 && normals != 0) {
            GlStateManager._deleteTexture(normals);
            normals = 0;
        }
        if ((mask & SPECULAR) != 0 && specular != 0) {
            GlStateManager._deleteTexture(specular);
            specular = 0;
        }
    }
}
