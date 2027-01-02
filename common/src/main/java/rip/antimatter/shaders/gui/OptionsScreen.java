package rip.antimatter.shaders.gui;

import rip.antimatter.shading.Shaders;
import rip.antimatter.shaders.PackSettings;

final class OptionsScreen extends Widgets {
    private final PackSettings packs;
    private final int pack;
    private int level;
    private int[] options;
    private final PackSettings.Setting[] controls = PackSettings.Setting.values();
    private long lastSave;

    OptionsScreen(Object parent, PackSettings packs, int pack) {
        super(parent);
        this.packs = packs;
        this.pack = pack;
        level = packs.qualityOf(pack);
        options = packs.options(pack);
    }

    private void apply() {
        try {
            boolean again = packs.rebuilt(pack, options);
            if (!java.util.Arrays.equals(options, packs.options(pack))) packs.options(pack, options);
            if (level != packs.qualityOf(pack)) {
                packs.quality(pack, level);
                again = true;
            }
            if (again && pack == packs.selected()) Shaders.change(true);
            lastSave = System.nanoTime();
        } catch (RuntimeException error) { failure(error); }
    }
    @Override protected boolean reverse(String id) {
        if (id.equals("quality")) return true;
        for (PackSettings.Setting s : controls) if (s.name().equals(id)) return true;
        return false;
    }

    private int step() { return org.lwjgl.input.Mouse.getEventButton() == 1 ? -1 : 1; }

    @Override protected void paint() {
        Light.frame(mx, my);
        title(packs.display(pack));
        choice("quality", start(), 32, half(), "Quality", packs.label(level), level, 3,
                () -> level = shiftHeld() ? 1 : Math.floorMod(level + step(), 3));
        tip("quality", "Select the rendering quality. Default: " + packs.label(1));
        int index = 1;
        for (PackSettings.Setting control : controls) {
            if (!control.shown(pack)) continue;
            int x = start() + (index & 1) * (half() + 10), y = 32 + (index >> 1) * 22;
            int key = control.ordinal(), which = options[key];
            choice(control.name(), x, y, half(), control.label, control.text(which), which, control.size(),
                    () -> options[key] = shiftHeld() ? control.initial(pack) : Math.floorMod(options[key] + step(), control.size()));
            tip(control.name(), control.hint + " Default: " + control.text(control.initial(pack)));
            index++;
        }
        if (lastSave != 0 && System.nanoTime() - lastSave < 2000000000L)
            center("Options saved", panelWidth() / 2, panelHeight() - 43, 0xfff7f9ff);
        bottom("Reset to Default", () -> { level = 1; options = PackSettings.defaults(pack); }, this::apply, () -> { apply(); if (Shaders.error() == null) dismiss(); });
        tip("first", "Every option of this pack back to its default. Shift-click an option to reset only that one.");
        tip("apply", "Saves the options and rebuilds the pack's programs if it is the active pack");
    }
}
