package rip.antimatter.shaders.gui;

import rip.antimatter.early.Glow;

/** Measured link progress, then a short acknowledgement. */
public final class Notice {
    private static final Light.Stage stage = new Light.Stage();
    private static String pack = "", words = "";
    private static long until;
    private static int made, total;
    private Notice() {}

    public static void building(String name, int count, int all) {
        total = all;
        made = count;
        pack = name;
        words = "Compiling " + Math.min(count + 1, all) + " of " + all + " programs";
    }

    public static void cancel() { total = 0; until = 0; }

    public static void say(String text) {
        total = 0;
        words = text;
        until = System.nanoTime() + 2000000000L;
    }

    public static String line() {
        return total > 0 ? pack + ": " + words : System.nanoTime() < until ? words : "";
    }

    public static void draw(Glow.Canvas pen, int width) {
        Light.frame(-4000, -4000);
        if (total > 0) Light.building(pen, stage, width, pack, words, (float) made / total);
        else {
            Light.said(pen, width, words, Math.min(1, Math.max(0, (until - System.nanoTime()) / 250000000f)));
            stage.fresh = true;
        }
    }
}
