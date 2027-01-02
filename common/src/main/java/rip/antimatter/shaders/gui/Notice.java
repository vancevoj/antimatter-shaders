package rip.antimatter.shaders.gui;

import rip.antimatter.early.Say;
import rip.antimatter.shaders.Progress;
import rip.antimatter.shaders.Shaders;
import rip.antimatter.early.Glow;
import net.minecraft.network.chat.Component;

import java.util.function.Consumer;

/**
 * What happens to the shaders, said in the game itself: a small panel at the top while a pack is made ready, with the
 * real number of programs, and for two seconds what K has done. With the theme off the same words are the game's own
 * message above the hotbar. Nothing is drawn or asked for otherwise. Render thread.
 */
public final class Notice {
    private static final long STAYS = 2_000_000_000L, GOES = 250_000_000L;
    private static final Light.Stage LOOK = new Light.Stage();
    private static String words = "", sent = "";
    private static long until;
    /** The pack was switched on: said once it is ready. */
    private static boolean owed;
    private static Progress building;

    private Notice() {
    }

    /** K, a choice in the list, R. */
    public static void switched(boolean on) {
        owed = on;
        if (!on) tell(Component.translatable("antimatter_shaders.now.off").getString());
    }

    private static void tell(String s) {
        words = s;
        until = System.nanoTime() + STAYS;
    }

    /** Every tick. {@code message}: the game's own way to say something above the hotbar, used with the theme off. */
    public static void tick(boolean world, boolean themed, Consumer<Component> message) {
        building = world && Shaders.enabled() ? Shaders.progress() : null;
        if (!world) {
            until = 0;
            owed = false;
            return;
        }
        if (owed && building == null) {
            owed = false;
            if (Shaders.active()) tell(Component.translatable("antimatter_shaders.now.on", PackScreen.displayName(Shaders.packName())).getString());
        }
        if (themed) return;
        String now = building != null ? line(building) : System.nanoTime() < until ? words : "";
        if (!now.isEmpty() && (building != null || !now.equals(sent))) message.accept(Component.literal(Say.t(now)));
        sent = now;
    }

    /** One line for everything: where there is no panel. */
    static String line(Progress p) {
        return PackScreen.displayName(Shaders.packName()) + ": " + Status.of(p).getString();
    }

    public static boolean quiet() {
        return building == null && until == 0;
    }

    /** At the top, in the middle. */
    static void draw(Glow.Canvas c, int width) {
        long left = until - System.nanoTime();
        if (building != null) {
            draw(c, width, building);
        } else if (left > 0) {
            Light.frame(-4000, -4000);
            Light.said(c, width, words, Math.min(1, (float) left / GOES));
            LOOK.fresh = true;
        } else {
            until = 0;
            LOOK.fresh = true;
        }
    }

    static void draw(Glow.Canvas c, int width, Progress p) {
        Light.frame(-4000, -4000);
        Light.building(c, LOOK, width, PackScreen.displayName(Shaders.packName()), Status.of(p).getString(), p.share());
    }
}
