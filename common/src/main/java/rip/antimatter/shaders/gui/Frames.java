package rip.antimatter.shaders.gui;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.VertexSorting;
import rip.antimatter.shaders.Log;
import rip.antimatter.shaders.Progress;
import rip.antimatter.shaders.Shaders;
import rip.antimatter.core.Config;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import org.joml.Matrix4f;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.glfw.GLFWFramebufferSizeCallback;
import org.lwjgl.glfw.GLFWKeyCallback;
import org.lwjgl.glfw.GLFWMouseButtonCallback;
import org.lwjgl.opengl.GL30;

import java.util.ArrayList;
import java.util.List;

/**
 * Pictures while the game stands still because a pack is built, which it only does when a world is entered: the last picture there was, with
 * a panel that says how far the pack is. The key for shaders is heard: it ends the build. Every other key or click waits until the game goes on.
 */
public final class Frames {
    private static final long EVERY = 45_000_000L;
    private static long last;
    private static boolean broken;

    /** The world as it was when the build began. */
    private static TextureTarget kept;
    private static boolean stop;
    private static KeyMapping key;
    private static final List<Runnable> LATER = new ArrayList<>();
    private static GLFWKeyCallback keys, ourKeys;
    private static GLFWMouseButtonCallback clicks, ourClicks;
    private static GLFWFramebufferSizeCallback sizes, ourSizes;

    private Frames() {
    }

    private static void show(RenderTarget target) {
        Minecraft mc = Minecraft.getInstance();
        target.unbindWrite();
        target.blitToScreen(mc.getWindow().getWidth(), mc.getWindow().getHeight());
        GLFW.glfwSwapBuffers(mc.getWindow().getWindow());
        target.bindWrite(true);
    }

    private static void broken(RuntimeException e) {
        broken = true;
        Log.warn("no pictures while a pack is built: " + e);
    }

    // ---- in the game

    /** A build begins with no screen open. {@code toggle}: the key that ends it. */
    public static void begin(KeyMapping toggle) {
        key = toggle;
        stop = false;
        last = 0;
        try {
            RenderTarget main = Minecraft.getInstance().getMainRenderTarget();
            kept = new TextureTarget(main.width, main.height, false, Minecraft.ON_OSX);
            copy(main, kept);
            listen();
        } catch (RuntimeException e) {
            broken(e);
        }
    }

    /** It is over, done or not. True: the player ended it. */
    public static boolean end() {
        hush();
        if (kept != null) kept.destroyBuffers();
        kept = null;
        Minecraft.getInstance().getMainRenderTarget().bindWrite(true);
        return stop;
    }

    public static boolean stopped() {
        return stop;
    }

    public static void game() {
        long now = System.nanoTime();
        if (broken || kept == null || now - last < EVERY) return;
        try {
            Minecraft mc = Minecraft.getInstance();
            RenderTarget main = mc.getMainRenderTarget();
            copy(kept, main);
            main.bindWrite(true);
            RenderSystem.clear(256, Minecraft.ON_OSX);
            var w = mc.getWindow();
            RenderSystem.backupProjectionMatrix();
            RenderSystem.setProjectionMatrix(new Matrix4f().setOrtho(0, (float) (w.getWidth() / w.getGuiScale()), (float) (w.getHeight() / w.getGuiScale()), 0, 1000, 21000), VertexSorting.ORTHOGRAPHIC_Z);
            var m = RenderSystem.getModelViewStack();
            m.pushMatrix();
            m.identity();
            m.translate(0, 0, -11000);
            RenderSystem.applyModelViewMatrix();
            RenderSystem.enableBlend();
            RenderSystem.defaultBlendFunc();
            GuiGraphics g = new GuiGraphics(mc, mc.renderBuffers().bufferSource());
            Progress p = Shaders.progress();
            if (p != null) {
                if (Config.themeSettings) {
                    Notice.draw(Pen.of(g), g.guiWidth(), p);
                } else {
                    g.drawCenteredString(mc.font, Notice.line(p), g.guiWidth() / 2, g.guiHeight() - 72, 0xFFFFFF);
                }
            }
            g.flush();
            m.popMatrix();
            RenderSystem.applyModelViewMatrix();
            RenderSystem.restoreProjectionMatrix();
            show(main);
            GLFW.glfwPollEvents();
        } catch (RuntimeException e) {
            broken(e);
        }
        last = System.nanoTime();
    }

    private static void copy(RenderTarget from, RenderTarget to) {
        GlStateManager._glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, from.frameBufferId);
        GlStateManager._glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, to.frameBufferId);
        GlStateManager._glBlitFrameBuffer(0, 0, from.width, from.height, 0, 0, to.width, to.height, GL30.GL_COLOR_BUFFER_BIT, GL30.GL_NEAREST);
        GlStateManager._glBindFramebuffer(GL30.GL_FRAMEBUFFER, 0);
    }

    /** The game's own reaction to input would change it in the middle of the build: it is noted down and given back afterwards. */
    private static void listen() {
        long w = Minecraft.getInstance().getWindow().getWindow();
        if (ourKeys == null) {
            ourKeys = GLFWKeyCallback.create((win, k, scan, action, mods) -> {
                if (key != null && key.matches(k, scan)) {
                    if (action == GLFW.GLFW_PRESS) stop = true;
                    return;
                }
                LATER.add(() -> keys.invoke(win, k, scan, action, mods));
            });
            ourClicks = GLFWMouseButtonCallback.create((win, button, action, mods) -> LATER.add(() -> clicks.invoke(win, button, action, mods)));
            ourSizes = GLFWFramebufferSizeCallback.create((win, x, y) -> LATER.add(() -> sizes.invoke(win, x, y)));
        }
        keys = GLFW.glfwSetKeyCallback(w, ourKeys);
        clicks = GLFW.glfwSetMouseButtonCallback(w, ourClicks);
        sizes = GLFW.glfwSetFramebufferSizeCallback(w, ourSizes);
    }

    private static void hush() {
        if (keys == null && clicks == null && sizes == null) return;
        long w = Minecraft.getInstance().getWindow().getWindow();
        GLFW.glfwSetKeyCallback(w, keys);
        GLFW.glfwSetMouseButtonCallback(w, clicks);
        GLFW.glfwSetFramebufferSizeCallback(w, sizes);
        List<Runnable> all = List.copyOf(LATER);
        LATER.clear();
        for (Runnable r : all) r.run();
        keys = null;
        clicks = null;
        sizes = null;
    }
}
