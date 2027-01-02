package rip.antimatter.shaders.gui;

import rip.antimatter.early.Glow;
import rip.antimatter.shaders.PackSettings;
import rip.antimatter.shaders.pack.OptionMenu;
import rip.antimatter.shaders.pack.Options;
import rip.antimatter.shading.Shaders;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import org.lwjgl.input.Mouse;

/** A pack's own pages share one draft. Apply writes it once, Escape discards it. */
final class FileOptions extends Widgets {
    private final Object previous;
    private final PackSettings packs;
    private final int pack;
    private final Deque<OptionMenu.Page> history = new ArrayDeque<>();
    private final FutureTask<OptionMenu> reader;
    private OptionMenu menu;
    private OptionMenu.Page page;
    private String saved, drag;
    private int first, limit;

    FileOptions(Object parent, PackSettings packs, int pack) {
        super(parent);
        previous = parent;
        this.packs = packs;
        this.pack = pack;
        reader = packs.menu(pack);
    }

    @Override protected void dismiss() {
        if (history.isEmpty()) {
            if (!reader.isDone()) reader.cancel(true);
            super.dismiss();
        } else {
            page = history.pop();
            drag = null;
            first = 0;
        }
    }

    private void open(String name) {
        OptionMenu.Page next = menu.page(name);
        if (next == null || next == page || history.contains(next)) return;
        history.push(page);
        page = next;
        drag = null;
        first = 0;
    }

    private boolean save() {
        try {
            String data = menu.options.save();
            if (!data.equals(saved)) {
                packs.settings(pack, data);
                saved = data;
                if (pack == packs.selected()) Shaders.change(true);
            }
            return true;
        } catch (RuntimeException error) {
            failure(error);
            return false;
        }
    }

    private void reset() {
        for (String key : page == menu.main() ? menu.options.all.keySet() : menu.optionsUnder(page.name)) {
            menu.options.set(key, null);
        }
    }

    @Override protected boolean reverse(String id) { return id.startsWith("option"); }
    @Override protected void scroll(int steps) { first = Math.max(0, Math.min(first - steps, limit)); }

    private boolean read() {
        if (menu != null) return true;
        if (!reader.isDone()) return false;
        try {
            menu = reader.get();
            saved = menu.options.save();
            page = menu.main();
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            Shaders.fail(e);
        } catch (ExecutionException e) {
            Shaders.fail(e.getCause());
        }
        show(new ErrorScreen(previous));
        return false;
    }

    @Override protected void paint() {
        Light.frame(mx, my);
        if (!read()) {
            title("Pack Options");
            center("Reading options...", panelWidth() / 2, panelHeight() / 2, 0xfff7f9ff);
            return;
        }
        title(Light.cut(pen, history.isEmpty() ? packs.display(pack) : menu.screenLabel(page.name), panelWidth() - 24));
        if (!Mouse.isButtonDown(0)) drag = null;
        int columns = Math.max(1, Math.min(page.columns, 4)), left = start(), width = 2 * half() + 10;
        int step = (width + 8) / columns;
        int rows = (page.items.size() + columns - 1) / columns;
        int visible = Math.max(1, (panelHeight() - 58) / 22);
        limit = Math.max(0, rows - visible);
        scroll(0);
        if (limit > 0) {
            int h = 22 * visible;
            Glow.scroller(pen, left + width + 1, 28, h, 28 + (float) h * first / rows, (float) h * visible / rows);
        }
        if (rows == 0) center("No options", panelWidth() / 2, panelHeight() / 2, 0xfff7f9ff);
        for (int i = first * columns; i < Math.min(page.items.size(), (first + visible) * columns); i++) {
            control(page.items.get(i), "option" + i, left + i % columns * step, 28 + (i / columns - first) * 22, step - 8);
        }
        int w = 2 * half() / 3, y = panelHeight() - 26;
        button("reset", left, y, w, "Reset to Default", this::reset);
        button("apply", left + w + 5, y, w, "Apply", this::save);
        if (history.isEmpty()) button("done", left + 2 * (w + 5), y, w, "Done", () -> { if (save()) dismiss(); });
        else button("back", left + 2 * (w + 5), y, w, "Back", this::dismiss);
        tip("reset", history.isEmpty() ? "Reset all options in this pack" : "Reset options on this page and its subpages");
        tip("apply", "Save and reload this pack if it is active");
    }

    private void control(OptionMenu.Item item, String id, int x, int y, int w) {
        String key = item.name;
        switch (item.kind) {
            case LINK:
                String link = menu.screenLabel(key);
                button(id, x, y, w, Light.cut(pen, link, w - 19) + "...", () -> open(key));
                hint(id, link, menu.screenComment(key));
                break;
            case PROFILE:
                String p = menu.currentProfile();
                String label = p == null ? "Custom" : menu.profileLabel(p);
                button(id, x, y, w, Light.cut(pen, "Profile: " + label, w - 10),
                        () -> menu.applyProfile(menu.cycleProfile(Mouse.getEventButton() == 1)));
                hint(id, label, menu.profileComment(p));
                break;
            case OPTION:
                Options.Option option = menu.options.all.get(key);
                if (option != null) option(option, id, x, y, w);
                break;
            default: break;
        }
    }

    private void hint(String id, String name, String text) {
        String help = text == null || text.isEmpty() ? name : name + "\n" + text;
        tip(id, help.length() > 480 ? help.substring(0, 477) + "..." : help);
    }

    private void option(Options.Option o, String id, int x, int y, int w) {
        String key = o.name;
        int count = o.values.size();
        boolean slider = count > 1 && menu.isSlider(key) && !o.ambiguous;
        if (id.equals(drag) && slider) slide(o, x, w);
        String name = menu.optionLabel(key), value = menu.options.value(key), shown = menu.valueLabel(key, value);
        int at = Math.max(0, o.values.indexOf(value));
        Runnable change = o.ambiguous || count < 2 ? null : () -> {
            if (shiftHeld()) menu.options.set(key, null);
            else if (slider && Mouse.getEventButton() == 0) {
                drag = id;
                slide(o, x, w);
            } else {
                int dir = Mouse.getEventButton() == 1 ? -1 : 1;
                menu.options.set(key, o.values.get(Math.floorMod(at + dir, count)));
            }
        };
        if (o.toggle) {
            toggle(id, x, y, w, Light.cut(pen, name, w - 40), "true".equals(value), change);
        } else {
            String text = Light.cut(pen, shown, w / 2);
            String caption = Light.cut(pen, name, Math.max(8, w - pen.width(text) - 23));
            if (slider && theme) {
                boolean over = area(id, x, y, w, 20, change);
                Glow.slider(pen, state(id), x, y, w, 20, caption, text, Glow.Track.LINE, (float) at / (count - 1), true, over);
            } else choice(id, x, y, w, caption, text, at, count, change);
        }
        hint(id, name + ": " + shown, menu.optionComment(key));
    }

    private void slide(Options.Option option, int x, int w) {
        float at = Math.max(0, Math.min(1, (float) (mx - x - 6) / (w - 12)));
        menu.options.set(option.name, option.values.get(Math.round(at * (option.values.size() - 1))));
    }
}
