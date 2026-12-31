package ee.vance.amshaders.gui;

import ee.vance.antimatter.core.Config;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;

/** Puts {@link Notice} into the game's interface while no screen is open. */
public final class NoticeView {
    private NoticeView() {
    }

    public static void draw(GuiGraphics g) {
        if (Notice.quiet() || !Config.themeSettings || Minecraft.getInstance().screen != null) return;
        Pen p = Pen.of(g);
        Notice.draw(p, g.guiWidth());
        p.done();
    }
}
