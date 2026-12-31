package ee.vance.amshaders.plain;

import ee.vance.antimatter.platform.Mods;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Mods that draw the world themselves. Packs are drawn with the game's own way of drawing (and Antimatter's), which is not
 * used next to such a mod, and several of them replace the very code this add-on patches: all of its patches stay out then,
 * and the pack screen says why. 26.4.1 has its own copy (loader/versions, plain/versions).
 */
public final class Others implements IMixinConfigPlugin {
    private static final Map<String, String> DRAWERS = Map.of("sodium", "Sodium", "embeddium", "Embeddium", "rubidium", "Rubidium",
            "iris", "Iris", "oculus", "Oculus", "vulkanmod", "VulkanMod", "canvas", "Canvas", "nvidium", "Nvidium");
    private static final String DRAWER = find(Mods.ids());

    /** The name of such a mod among these ids, or null. */
    static String find(Set<String> ids) {
        return ids == null ? null : DRAWERS.keySet().stream().filter(ids::contains).sorted().map(DRAWERS::get)
                .reduce((a, b) -> b.equals("Sodium") ? b : a).orElse(null); // Iris and Nvidium sit on Sodium: name that one
    }

    /** The name of such a mod, or null. */
    public static String drawer() {
        return DRAWER;
    }

    @Override public boolean shouldApplyMixin(String target, String mixin) { return DRAWER == null; }
    @Override public void onLoad(String mixinPackage) { }
    @Override public String getRefMapperConfig() { return null; }
    @Override public void acceptTargets(Set<String> mine, Set<String> others) { }
    @Override public List<String> getMixins() { return null; }
    @Override public void preApply(String target, ClassNode node, String mixin, IMixinInfo info) { }
    @Override public void postApply(String target, ClassNode node, String mixin, IMixinInfo info) { }
}
