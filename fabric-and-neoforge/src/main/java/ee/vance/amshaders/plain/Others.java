package ee.vance.amshaders.plain;

import ee.vance.antimatter.platform.Mods;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

import java.util.List;
import java.util.Set;

/**
 * Mods that draw the world themselves. Packs are drawn with the game's own way of drawing (and Antimatter's), which is not
 * used next to such a mod: all patches of this add-on stay out then, and the pack screen says why.
 */
public final class Others implements IMixinConfigPlugin {
    /** As in Antimatter's platform/Beside. */
    private static final List<String> DRAWERS = List.of("sodium", "embeddium", "iris", "oculus", "vulkanmod", "canvas", "nvidium");
    private static final String DRAWER = find();

    private static String find() {
        Set<String> ids = Mods.ids();
        if (ids != null) for (String d : DRAWERS) if (ids.contains(d)) return d;
        return null;
    }

    /** The id of such a mod, or null. */
    public static String drawer() {
        return DRAWER;
    }

    public static boolean has(String id) {
        Set<String> ids = Mods.ids();
        return ids != null && ids.contains(id);
    }

    @Override public boolean shouldApplyMixin(String target, String mixin) { return DRAWER == null; }
    @Override public void onLoad(String mixinPackage) { }
    @Override public String getRefMapperConfig() { return null; }
    @Override public void acceptTargets(Set<String> mine, Set<String> others) { }
    @Override public List<String> getMixins() { return null; }
    @Override public void preApply(String target, ClassNode node, String mixin, IMixinInfo info) { }
    @Override public void postApply(String target, ClassNode node, String mixin, IMixinInfo info) { }
}
