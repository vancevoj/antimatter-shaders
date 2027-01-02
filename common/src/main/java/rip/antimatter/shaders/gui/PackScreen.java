package rip.antimatter.shaders.gui;

import rip.antimatter.early.Glow;
import rip.antimatter.shaders.PackSettings;
import rip.antimatter.shading.Shaders;

public final class PackScreen extends Widgets {
    private final PackSettings packs;
    private final Light.Stage stage = new Light.Stage();
    private final Light.State errors = new Light.State();
    private int selected, first, visible;
    private boolean reveal = true;
    private long nextScan;
    private long lastClick;
    private int lastItem = -1;

    public PackScreen(Object parent, PackSettings packs) {
        super(parent);
        this.packs = packs;
        selected = packs.selected();
    }

    private int shown() { return selected != 0 ? selected : packs.recent(); }
    private void apply() {
        if (selected == packs.selected() && Shaders.error() == null) return;
        try {
            packs.select(selected);
            Shaders.change(true);
        } catch (RuntimeException error) { failure(error); }
    }
    private void toggle() {
        selected = shown() == packs.selected() && Shaders.error() == null ? 0 : shown();
        apply();
    }
    private void pick(int id) {
        long now = System.nanoTime();
        selected = id;
        if (id == lastItem && now - lastClick < 250_000_000L) apply();
        lastItem = id;
        lastClick = now;
    }
    @Override protected void scroll(int steps) {
        first = Math.max(0, Math.min(first - steps, packs.count() - visible));
    }

    private void options() {
        int id = shown();
        try {
            show(packs.external(id) ? new FileOptions(this, packs, id) : new OptionsScreen(this, packs, id));
        } catch (RuntimeException e) { failure(e); }
    }

    private void folder() {
        try { packs.openFolder(); }
        catch (java.io.IOException | RuntimeException e) { failure(e); }
    }

    @Override protected void paint() {
        long now = System.nanoTime();
        if (now > nextScan) {
            nextScan = now + 1_000_000_000L;
            int old = selected;
            selected = packs.refresh(selected);
            if (old != selected) reveal = true;
        }
        Light.frame(mx, my);
        title("Shader Packs");
        int x = start(), w = 2 * half() + 10;
        int y = panelHeight() >= 300 ? 24 : 19;
        int shown = shown();
        boolean on = shown != 0 && shown == packs.selected() && Shaders.error() == null;
        String problem = Shaders.error();
        String status = problem == null ? Status.of(shown != 0, on, inWorld()) : "";
        Light.stage(pen, stage, x, y, w, 34, shown == 0 ? "No shader pack" : packs.display(shown), status, on, -1, w - 112);
        toggle("enabled", x + w - 92, y + 7, 86, "Shaders", on, shown == 0 ? null : this::toggle);
        if (problem != null) {
            boolean hot = area("errors", x + 8, y + 19, w - 108, 11, () -> show(new ErrorScreen(this)));
            String hint = problem.startsWith("Enable Terrain renderer") ? "Enable Terrain renderer, show details"
                    : "One of its programs did not compile, show where";
            Light.hint(pen, errors, x + 8, y + 20, w - 108, hint, hot);
        }
        int list = y + 41;
        visible = Math.max(1, (panelHeight() - 52 - list) / 19);
        if (reveal) {
            first = Math.max(0, selected - visible + 1);
            reveal = false;
        }
        scroll(0);
        int total = packs.count();
        if (total > visible) {
            int h = visible * 19;
            Glow.scroller(pen, x + w + 1, list, h, list + (float) h * first / total, (float) h * visible / total);
        }
        for (int i = first; i < Math.min(total, first + visible); i++) {
            final int item = i;
            int top = list + (i - first) * 19;
            String id = "row" + i;
            boolean hot = area(id, x, top, w, 18, () -> pick(item));
            String tag = i != 0 && i == packs.selected() && problem == null ? "Active" : "";
            String name = i == 0 ? "None (vanilla)" : packs.display(i);
            Light.row(pen, state(id), x, top, w, 18, name, tag, i == selected, hot);
            if (pen.width(name) > w - 57) tip(id, name);
        }
        button("options", x, panelHeight() - 50, half(), "Pack Options...", shown == 0 ? null : this::options);
        button("folder", x + half() + 10, panelHeight() - 50, half(), "Shader Packs Folder", this::folder);
        bottom("Reload", () -> { Shaders.change(true); selected = packs.selected(); reveal = true; },
                this::apply, () -> { apply(); if (Shaders.error() == null) dismiss(); });
        tip("first", "Reads the active pack's files again");
    }
}
