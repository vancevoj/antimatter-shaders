package rip.antimatter.shaders.gui;

import net.neoforged.fml.ModList;

/** "Antimatter Shaders 1.2.3" for the corner of the menu, from what is really installed, so it never has to be written anywhere. */
final class VersionText {
    static final float SIZE = .75f;
    static final int COLOR = 0xFF808080;
    private static String own;

    private VersionText() {
    }

    static String own() {
        if (own == null) {
            String v = ModList.get().getModContainerById("antimatter_shaders").map(c -> c.getModInfo().getVersion().toString()).orElse("");
            // some files have the version of Minecraft in front of their own
            own = ("Antimatter Shaders " + v.replaceFirst("^(?:1\\.\\d+(?:\\.\\d+)?|2\\d\\.\\d+(?:\\.\\d+)?)-(?=\\d)", "").replaceFirst("\\+.*$", "")).trim();
        }
        return own;
    }
}
