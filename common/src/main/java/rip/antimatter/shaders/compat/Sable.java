package rip.antimatter.shaders.compat;

import rip.antimatter.shaders.Log;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.ShaderInstance;
import net.neoforged.fml.ModList;
import org.joml.Matrix4f;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;

/**
 * Ships of Sable (Create Aeronautics): pieces of the world that move. Sable draws them itself, right behind each layer of the land, and knows nothing of a shadow map: a ship threw no
 * shadow with a pack. Its own drawing is asked for once more there, by the public methods it has for that.
 */
public final class Sable {
    public static final boolean PRESENT = ModList.get() != null && ModList.get().isLoaded("sable");
    private static MethodHandle container, ships, dispatcher, draw;
    private static boolean failed;

    private Sable() {
    }

    private static boolean link() {
        if (draw != null) return true;
        if (failed) return false;
        try {
            Class<?> all = Class.forName("dev.ryanhcode.sable.api.sublevel.SubLevelContainer"), d = Class.forName("dev.ryanhcode.sable.sublevel.render.dispatcher.SubLevelRenderDispatcher");
            container = open(all, "getContainer", ClientLevel.class).asType(MethodType.methodType(Object.class, ClientLevel.class));
            ships = open(all, "getAllSubLevels").asType(MethodType.methodType(List.class, Object.class));
            dispatcher = open(d, "get").asType(MethodType.methodType(Object.class));
            draw = open(d, "renderSectionLayer", Iterable.class, RenderType.class, ShaderInstance.class, double.class, double.class, double.class, Matrix4f.class, Matrix4f.class, float.class)
                    .asType(MethodType.methodType(void.class, Object.class, Iterable.class, RenderType.class, ShaderInstance.class, double.class, double.class, double.class, Matrix4f.class,
                            Matrix4f.class, float.class));
            return true;
        } catch (ReflectiveOperationException | LinkageError e) {
            return fail(e);
        }
    }

    /** A public method of Sable. Looked for among all of them: the build takes a name that is asked for directly for one of the game, and some of these are. */
    private static MethodHandle open(Class<?> in, String name, Class<?>... takes) throws ReflectiveOperationException {
        for (Method m : in.getMethods()) {
            if (!m.isBridge() && m.getName().equals(name) && Arrays.equals(m.getParameterTypes(), takes)) return MethodHandles.publicLookup().unreflect(m);
        }
        throw new NoSuchMethodException(in.getName() + "." + name);
    }

    private static boolean fail(Throwable e) {
        failed = true;
        draw = null;
        Log.warn("Sable: its ships throw no shadows with shader packs: " + e);
        return false;
    }

    private static List<?> all() throws Throwable {
        ClientLevel level = Minecraft.getInstance().level;
        Object c = level == null ? null : container.invokeExact(level);
        return c == null ? List.of() : (List<?>) ships.invokeExact(c);
    }

    /** Whether there is a ship now: then the shadow map is as old as the last frame at most. */
    public static boolean any() {
        if (!PRESENT || !link()) return false;
        try {
            return !all().isEmpty();
        } catch (Throwable e) {
            return fail(e);
        }
    }

    /** The ships' part of a layer with a program that is in use already. */
    public static void draw(RenderType layer, ShaderInstance program, double x, double y, double z, Matrix4f view, Matrix4f projection) {
        if (!PRESENT || !link()) return;
        try {
            Object d = dispatcher.invokeExact();
            float partial = Minecraft.getInstance().getTimer().getGameTimeDeltaPartialTick(false);
            draw.invokeExact(d, (Iterable) all(), layer, program, x, y, z, view, projection, partial);
        } catch (Throwable e) {
            fail(e);
        }
    }
}
