package rip.antimatter.shaders;

import com.mojang.blaze3d.platform.InputConstants;
import rip.antimatter.shaders.gui.ErrorScreen;
import rip.antimatter.shaders.gui.Notice;
import rip.antimatter.shaders.gui.OptionsScreen;
import rip.antimatter.shaders.gui.PackScreen;
import rip.antimatter.shaders.pack.FastRendering;
import rip.antimatter.api.ShaderBridge;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import net.neoforged.neoforge.common.NeoForge;
import org.lwjgl.glfw.GLFW;

/** Antimatter Shaders: shader packs (OptiFine and Iris format) on Antimatter's renderer. K toggles, O opens the list. */
public final class AmShaders {
    public static final String MOD_ID = "antimatter_shaders";
    private static final String CATEGORY = "key.categories.antimatter_shaders";
    static final KeyMapping TOGGLE = new KeyMapping("key.antimatter_shaders.toggle", InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_K, CATEGORY);
    static final KeyMapping SCREEN = new KeyMapping("key.antimatter_shaders.screen", InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_O, CATEGORY);
    static final KeyMapping RELOAD = new KeyMapping("key.antimatter_shaders.reload", InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_R, CATEGORY);

    // Older Antimatter jars still need the two legacy menu entries.
    private static volatile boolean integratedMenu;

    public static boolean integratedMenu() {
        return integratedMenu;
    }

    public AmShaders(IEventBus modBus) {
        try {
            rip.antimatter.early.Say.more(AmShaders.class, "/assets/antimatter_shaders/lang/");
        } catch (LinkageError olderCore) {
            // it speaks English only
        }
        if (rip.antimatter.shaders.plain.StandBack.on()) {
            Log.warn("Shader packs are off: another mod changes how Minecraft writes its vertices");
            return;
        }
        Shaders.loadConfig();
        ShaderBridge.register(Shaders.HOST);
        Levels.register();
        ShaderTrials.declareFloor(); // adaptive Auto for packs may go to 40 percent (an older core ignores it)
        try {
            rip.antimatter.client.SettingsScreen.registerShaderPacks(PackScreen::new);
            integratedMenu = true;
        } catch (NoSuchMethodError oldCore) {
            Log.info("Using legacy Shader Packs buttons with this Antimatter version");
        }
        try {
            rip.antimatter.client.FastRenderingOption.registerNote(Shaders::fastNote);
        } catch (NoClassDefFoundError | NoSuchMethodError oldCore) {
            // no such setting there: the file of the add-on has it
        }
        rip.antimatter.shaders.compat.DistantHorizons.init();
        modBus.addListener(net.neoforged.neoforge.client.event.RegisterClientReloadListenersEvent.class, e -> e.registerReloadListener(
                (net.minecraft.server.packs.resources.ResourceManagerReloadListener) rm -> rip.antimatter.shaders.render.PbrAtlas.invalidate()));
        Shaders.start();
        modBus.addListener(RegisterKeyMappingsEvent.class, e -> {
            e.register(TOGGLE);
            e.register(SCREEN);
            e.register(RELOAD);
        });
        NeoForge.EVENT_BUS.addListener(ClientTickEvent.Post.class, e -> tick());
    }

    private static boolean keysChecked;

    private static void tick() {
        Minecraft mc = Minecraft.getInstance();
        if (!keysChecked) {
            keysChecked = true;
            freeReloadKey(mc);
        }
        while (TOGGLE.consumeClick()) {
            Shaders.toggle();
        }
        while (SCREEN.consumeClick()) {
            if (mc.screen == null) {
                mc.setScreen(new PackScreen(null));
            }
        }
        while (RELOAD.consumeClick()) {
            Shaders.reload();
        }
        Shaders.prepare();
        if (FastRendering.turned(!Levels.byItself() && mc.screen != null && !(mc.screen instanceof PackScreen)) && Shaders.enabled()) {
            Shaders.remade();
            Shaders.watchNextBuild();
            Shaders.saveConfig();
        }
        Notice.tick(mc.level != null, rip.antimatter.core.Config.themeSettings, words -> {
            if (mc.player != null && mc.screen == null) mc.player.displayClientMessage(words, true);
        });
        // an Apply from our screens built a pack with programs that failed: show where (over our screens or the game)
        if (Shaders.takeProblemsToShow() && (mc.screen == null || mc.screen instanceof PackScreen || mc.screen instanceof OptionsScreen)) {
            mc.setScreen(new ErrorScreen(mc.screen));
        }
    }

    /**
     * R (Iris's reload key) only when it is free: on the first start, if another key mapping already uses our default
     * key, ours is left unbound (the pack list has a Reload button). Checked once, so a key the player sets later
     * stays.
     */
    private static void freeReloadKey(Minecraft mc) {
        if (Shaders.reloadKeyChecked()) {
            return;
        }
        Shaders.setReloadKeyChecked();
        if (!RELOAD.isDefault()) {
            return;
        }
        for (KeyMapping k : mc.options.keyMappings) {
            if (k != RELOAD && k.key.equals(RELOAD.key)) {
                RELOAD.setKey(InputConstants.UNKNOWN);
                KeyMapping.resetMapping();
                mc.options.save();
                Log.info("Reload key " + RELOAD.getDefaultKey().getDisplayName().getString() + " is taken by \""
                        + Component.translatable(k.getName()).getString() + "\": left unbound (Reload button in the pack list, or bind it in Controls)");
                return;
            }
        }
    }
}
