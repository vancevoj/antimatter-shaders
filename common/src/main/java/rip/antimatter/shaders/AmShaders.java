package rip.antimatter.shaders;

import com.mojang.blaze3d.platform.InputConstants;
import rip.antimatter.shaders.gui.ErrorScreen;
import rip.antimatter.shaders.gui.Notice;
import rip.antimatter.shaders.gui.OptionsScreen;
import rip.antimatter.shaders.gui.PackScreen;
import rip.antimatter.shaders.pack.FastRendering;
import rip.antimatter.shaders.textures.MaterialMaps;
import rip.antimatter.api.ShaderBridge;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.ResourceManagerReloadListener;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterClientReloadListenersEvent;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import net.neoforged.neoforge.common.NeoForge;

/** Antimatter Shaders: shader packs (OptiFine and Iris format) on Antimatter's renderer. K toggles, I opens the list (O is the game's friends list here). */
public final class AmShaders {
    public static final String MOD_ID = "antimatter_shaders";
    private static final KeyMapping.Category CATEGORY = KeyMapping.Category.register(Identifier.fromNamespaceAndPath(MOD_ID, "keys"));
    static final KeyMapping TOGGLE = new KeyMapping("key.antimatter_shaders.toggle", InputConstants.Type.KEYBOARD, InputConstants.KEY_K, CATEGORY);
    static final KeyMapping SCREEN = new KeyMapping("key.antimatter_shaders.screen", InputConstants.Type.KEYBOARD, InputConstants.KEY_I, CATEGORY);
    static final KeyMapping RELOAD = new KeyMapping("key.antimatter_shaders.reload", InputConstants.Type.KEYBOARD, InputConstants.KEY_R, CATEGORY);

    public AmShaders(IEventBus modBus) {
        try {
            rip.antimatter.early.Say.more(AmShaders.class, "/assets/antimatter_shaders/lang/");
        } catch (LinkageError olderCore) {
            // it speaks English only
        }
        rip.antimatter.shaders.vk.Level.register();
        Shaders.loadConfig();
        ShaderBridge.registerScreen(PackScreen::new);
        Levels.register();
        ShaderBridge.setPackActive(Shaders.enabled() && Shaders.unavailable() == null); // on in the file, but OpenGL or a mod that draws the world: the game is as fast as without the add-on
        modBus.addListener(RegisterKeyMappingsEvent.class, e -> {
            e.register(TOGGLE);
            e.register(SCREEN);
            e.register(RELOAD);
        });
        modBus.addListener(RegisterClientReloadListenersEvent.class, e -> e.registerReloadListener((ResourceManagerReloadListener) rm -> MaterialMaps.reloaded()));
        NeoForge.EVENT_BUS.addListener(ClientTickEvent.Post.class, e -> tick());
    }

    private static boolean keysChecked;

    private static void tick() {
        Minecraft mc = Minecraft.getInstance();
        if (!keysChecked) {
            keysChecked = true;
            freeReloadKey(mc);
        }
        Shaders.world(mc.level != null);
        while (TOGGLE.consumeClick()) {
            Shaders.toggle();
        }
        while (SCREEN.consumeClick()) {
            if (mc.gui.screen() == null) {
                mc.gui.setScreen(new PackScreen(null));
            }
        }
        while (RELOAD.consumeClick()) {
            Shaders.reload();
        }
        if (FastRendering.turned(!Levels.byItself() && mc.gui.screen() != null && !(mc.gui.screen() instanceof PackScreen)) && Shaders.enabled()) {
            Shaders.remade();
            Shaders.watchNextBuild();
            Shaders.saveConfig();
        }
        Notice.tick(mc.level != null, rip.antimatter.core.Config.themeSettings, words -> {
            if (mc.player != null && mc.gui.screen() == null) mc.player.sendOverlayMessage(words);
        });
        // an Apply from our screens built a pack with programs that failed: show where (over our screens or the game)
        if (Shaders.takeProblemsToShow() && (mc.gui.screen() == null || mc.gui.screen() instanceof PackScreen || mc.gui.screen() instanceof OptionsScreen)) {
            mc.gui.setScreen(new ErrorScreen(mc.gui.screen()));
        }
    }

    /**
     * R (Iris's reload key) only when it is free: on the first start, if another key mapping already uses our default
     * key, ours is left unbound (the pack list has a Reload button). Checked once, so a key the player sets later
     * stays.
     */
    private static void freeReloadKey(Minecraft mc) {
        moveScreenKey(mc);
        if (Shaders.reloadKeyChecked()) {
            return;
        }
        Shaders.setReloadKeyChecked();
        if (!RELOAD.isDefault()) {
            return;
        }
        for (KeyMapping k : mc.options.keyMappings) {
            if (k != RELOAD && k.same(RELOAD)) {
                RELOAD.setKey(InputConstants.UNKNOWN);
                KeyMapping.resetMapping();
                mc.options.save();
                Log.info("Reload key " + RELOAD.getDefaultKey().getDisplayName().getString() + " is taken by \""
                        + Component.translatable(k.getName()).getString() + "\": left unbound (Reload button in the pack list, or bind it in Controls)");
                return;
            }
        }
    }

    /** Up to 0.4.0 the list was on O, where this version of the game has its friends list and wins. Whoever still has both there gets ours on its new key. */
    private static void moveScreenKey(Minecraft mc) {
        InputConstants.Key o = InputConstants.Type.KEYBOARD.getOrCreate(InputConstants.KEY_O);
        if (!SCREEN.saveString().equals(o.getName())) return;
        for (KeyMapping k : mc.options.keyMappings) {
            if (k != SCREEN && k.same(SCREEN)) {
                SCREEN.setKey(SCREEN.getDefaultKey());
                KeyMapping.resetMapping();
                mc.options.save();
                Log.info("The shader pack list is on " + SCREEN.getTranslatedKeyMessage().getString() + " now: \"" + Component.translatable(k.getName()).getString() + "\" has O");
                return;
            }
        }
    }
}
