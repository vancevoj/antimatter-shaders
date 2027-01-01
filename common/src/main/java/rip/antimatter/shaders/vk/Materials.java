package rip.antimatter.shaders.vk;

import com.mojang.renderpearl.backend.vulkan.VulkanConst;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuTextureView;
import rip.antimatter.shaders.Log;
import rip.antimatter.shaders.mixin.vk.TexturesAccess;
import rip.antimatter.shaders.textures.MaterialMaps;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureHandle;
import net.minecraft.resources.Identifier;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkImageViewCreateInfo;

import java.util.ArrayDeque;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

/**
 * The normal and specular maps that belong to the texture a thing is drawn with. A texture is looked up the first time
 * it is seen; its maps arrive a frame later at the earliest, because nothing can be uploaded while the world is drawn.
 */
public final class Materials {
    /** One channel as all four: the letters of some fonts have only their strength. */
    private final Map<VulkanGpuTextureView, Long> greys = new IdentityHashMap<>();

    long grey(VulkanGpuTextureView of) {
        Long known = greys.get(of);
        if (known != null) return known;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            var i = VkImageViewCreateInfo.calloc(stack).sType$Default().image(of.texture().vkImage()).viewType(VK12.VK_IMAGE_VIEW_TYPE_2D).format(VulkanConst.toVk(of.texture().getFormat()));
            int red = VK12.VK_COMPONENT_SWIZZLE_R;
            i.components().set(red, red, red, red);
            i.subresourceRange().set(VK12.VK_IMAGE_ASPECT_COLOR_BIT, of.baseMipLevel(), of.mipLevels(), 0, 1);
            var out = stack.callocLong(1);
            Gpu.check(VK12.vkCreateImageView(Gpu.dev, i, null, out));
            greys.put(of, out.get(0));
            return out.get(0);
        }
    }

    private static void drop(long grey) {
        Gpu.later(() -> {
            Kept.gone(grey);
            VK12.vkDestroyImageView(Gpu.dev, grey, null);
        });
    }

    private static final class Maps {
        Image normal, specular;
        CompletableFuture<MaterialMaps.Pixels> makingNormal, makingSpecular;
    }

    /** By the texture itself: its number may go to another one when it is gone. */
    private final Map<VulkanGpuTextureView, Maps> byView = new IdentityHashMap<>();
    private final ArrayDeque<VulkanGpuTextureView> asked = new ArrayDeque<>();
    private final Set<Maps> making = new HashSet<>();
    /** Some program of the pack reads them. */
    volatile boolean normals, speculars;
    private final Set<Object> atlases = Collections.newSetFromMap(new IdentityHashMap<>());
    private Object last;
    private boolean lastAtlas;

    /** Many small pictures in one (the uniform atlasSize is 0 for everything else). */
    boolean atlas(VulkanGpuTextureView view) {
        if (view != last) {
            last = view;
            lastAtlas = view != null && atlases.contains(view);
        }
        return lastAtlas;
    }

    private Object atlasSprites;
    private int frames;

    private Maps of(VulkanGpuTextureView view) {
        Maps m = byView.get(view);
        if (m == null) {
            byView.put(view, m = new Maps());
            asked.add(view);
        }
        return m;
    }

    long normal(VulkanGpuTextureView view, Image none) {
        if (!normals || view == null) return none.view;
        Maps m = of(view);
        return m.normal == null ? none.view : m.normal.view;
    }

    long specular(VulkanGpuTextureView view, Image none) {
        if (!speculars || view == null) return none.view;
        Maps m = of(view);
        return m.specular == null ? none.view : m.specular.view;
    }

    /** Before the world's pass: textures seen last time are looked up, finished maps go to the graphics card. */
    void frame(VkCommandBuffer c) {
        Minecraft mc = Minecraft.getInstance();
        TextureAtlas blocks = atlas(mc, TextureAtlas.LOCATION_BLOCKS);
        Object sprites = blocks == null ? null : blocks.sprites;
        if (sprites != atlasSprites) { // resource packs changed
            atlasSprites = sprites;
            clear();
            atlases.clear();
            last = null;
            mc.getAtlasManager().forEach((id, a) -> atlases.add(mc.getTextureManager().getTexture(a.location()).textureView()));
        }
        if (++frames % 256 == 0) for (var i = greys.entrySet().iterator(); i.hasNext(); ) {
            var e = i.next();
            if (!e.getKey().isClosed()) continue;
            drop(e.getValue());
            i.remove();
        }
        if (!normals && !speculars) return;
        boolean copied = false;
        if (frames % 256 == 0) for (var i = byView.entrySet().iterator(); i.hasNext(); ) {
            var e = i.next();
            if (!e.getKey().isClosed() || making.contains(e.getValue())) continue;
            close(e.getValue());
            i.remove();
        }
        for (VulkanGpuTextureView view; (view = asked.poll()) != null; ) {
            Maps m = byView.get(view);
            if (m == null) continue;
            Identifier id = find(mc, view);
            if (id == null) continue;
            TextureAtlas a = atlas(mc, id);
            if (a != null) {
                if (normals) m.makingNormal = MaterialMaps.atlas(a, false);
                if (speculars) m.makingSpecular = MaterialMaps.atlas(a, true);
                making.add(m);
            } else {
                if (normals) copied |= (m.normal = image(c, MaterialMaps.single(id, false), id + " normals")) != null;
                if (speculars) copied |= (m.specular = image(c, MaterialMaps.single(id, true), id + " specular")) != null;
            }
        }
        for (var i = making.iterator(); i.hasNext(); ) {
            Maps m = i.next();
            if (m.makingNormal != null && m.makingNormal.isDone()) {
                copied |= (m.normal = image(c, take(m.makingNormal), "normals")) != null;
                m.makingNormal = null;
            }
            if (m.makingSpecular != null && m.makingSpecular.isDone()) {
                copied |= (m.specular = image(c, take(m.makingSpecular), "specular")) != null;
                m.makingSpecular = null;
            }
            if (m.makingNormal == null && m.makingSpecular == null) i.remove();
        }
        if (copied) Gpu.full(c);
    }

    /** A texture in the game's list (mixin/vk/TextureEntryMixin). */
    public interface Held {
        TextureHandle antimatterShaders$held();
    }

    private static Identifier find(Minecraft mc, VulkanGpuTextureView view) {
        for (var e : ((TexturesAccess) mc.getTextureManager()).antimatterShaders$byPath().entrySet()) {
            TextureHandle t = ((Held) e.getValue()).antimatterShaders$held();
            if (t != null && t.textureView() == view) return e.getKey();
        }
        return null;
    }

    private static TextureAtlas atlas(Minecraft mc, Identifier location) {
        TextureAtlas[] found = new TextureAtlas[1];
        mc.getAtlasManager().forEach((id, a) -> {
            if (a.location().equals(location)) found[0] = a;
        });
        return found[0];
    }

    private static MaterialMaps.Pixels take(CompletableFuture<MaterialMaps.Pixels> f) {
        try {
            return f.join();
        } catch (RuntimeException e) {
            Log.warn("Maps of an atlas: " + e);
            return null;
        }
    }

    private static Image image(VkCommandBuffer c, MaterialMaps.Pixels p, String name) {
        if (p == null) return null;
        long size = 0;
        for (var l : p.levels) size += l.capacity();
        Gpu.Buffer from = new Gpu.Buffer(size, VK12.VK_BUFFER_USAGE_TRANSFER_SRC_BIT, true, false);
        Image i = new Image(name, VK12.VK_FORMAT_R8G8B8A8_UNORM, p.width, p.height, 1, 2, p.levels.length, false, Image.LOADED);
        long at = 0;
        for (int l = 0; l < p.levels.length; l++) {
            MemoryUtil.memCopy(MemoryUtil.memAddress0(p.levels[l]), from.address + at, p.levels[l].capacity());
            i.upload(c, from, at, l, Math.max(1, p.width >> l), Math.max(1, p.height >> l), 1);
            at += p.levels[l].capacity();
        }
        from.close();
        p.free();
        return i;
    }

    private static void close(Maps m) {
        if (m.normal != null) m.normal.close();
        if (m.specular != null) m.specular.close();
    }

    private void clear() {
        for (Maps m : byView.values()) {
            close(m);
            if (m.makingNormal != null) m.makingNormal.thenAccept(p -> { if (p != null) p.free(); });
            if (m.makingSpecular != null) m.makingSpecular.thenAccept(p -> { if (p != null) p.free(); });
        }
        byView.clear();
        asked.clear();
        making.clear();
    }

    void close() {
        clear();
        for (long g : greys.values()) drop(g);
        greys.clear();
        atlasSprites = null;
    }
}
