package rip.antimatter.shaders.gui;

import rip.antimatter.early.PanelScreen;
import rip.antimatter.early.VersionLine;
import rip.antimatter.shading.Shaders;

abstract class Widgets extends PanelScreen {
    Widgets(Object parent) { super(parent); }
    @Override protected String version() { return VersionLine.ADDON; }
    @Override protected void drawVersion(String label) {
        float x = panelWidth() - 4 - pen.width(label) * .75f;
        pen.text(label, x, panelHeight() - (x < start() + 2 * half() + 10 ? 6 : 9), .75f, VersionLine.COLOR);
    }
    final int half() { return Math.min(150, (panelWidth() - 34) / 2); }
    final int start() { return panelWidth() / 2 - half() - 5; }
    final void bottom(String first, Runnable left, Runnable apply, Runnable done) {
        int x = start(), y = panelHeight() - 26, size = 2 * half() / 3;
        button("first", x, y, size, first, left);
        button("apply", x + size + 5, y, size, "Apply", apply);
        button("done", x + 2 * (size + 5), y, size, "Done", done);
    }
    final void failure(Throwable t) {
        Shaders.fail(t);
        show(new ErrorScreen(this));
    }
}
