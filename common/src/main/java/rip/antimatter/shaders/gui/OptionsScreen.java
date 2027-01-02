package rip.antimatter.shaders.gui;

import rip.antimatter.shaders.Log;
import rip.antimatter.shaders.PackLock;
import rip.antimatter.shaders.Progress;
import rip.antimatter.shaders.Shaders;
import rip.antimatter.shaders.pack.OptionMenu;
import rip.antimatter.shaders.pack.Options;
import rip.antimatter.client.GlowUi;
import rip.antimatter.early.Glow;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.ContainerObjectSelectionList;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.narration.NarratableEntry;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import org.lwjgl.glfw.GLFW;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * One page of a pack's options, laid out as its shaders.properties says ({@link OptionMenu}): a grid of vanilla
 * buttons and sliders, sub pages behind "..." buttons, the profile button. Left click steps forward, right click
 * back, Shift click resets one option. The root page writes shaderpacks/&lt;pack&gt;.txt on Apply and Done and, when
 * the pack is the active one, rebuilds its programs (no terrain rebuild).
 */
public final class OptionsScreen extends Screen {
    private static final int ROW = 24;
    private static final int TOP = 32;
    private static final int FOOTER = 33;

    private final Screen parent;
    private final Session session;
    private final String page;
    private Rows list;
    private int columns;
    private int colWidth;
    private int gap;
    private int rowWidth;
    private final List<Live> live = new ArrayList<>();
    private final Set<AbstractWidget> drawn = new HashSet<>();
    private String message = "";
    private boolean themed;
    private AbstractWidget rested;
    private long restedSince;
    private long since;

    /** One pack being edited: the menu (its {@link Options} hold the working values) and the file text last written. */
    static final class Session {
        final String pack;
        final OptionMenu menu;
        String saved;

        Session(String pack, OptionMenu menu) {
            this.pack = pack;
            this.menu = menu;
            this.saved = menu.options.save();
        }

        Options options() {
            return menu.options;
        }
    }

    /** A widget whose text and state follow the option values. */
    private interface Live {
        AbstractWidget widget();

        void refresh();

        List<Component> tooltip();
    }

    /** The root page of a pack's options (the pack's files are read now). */
    static OptionsScreen open(Screen parent, String pack) throws IOException {
        String locale = Minecraft.getInstance().getLanguageManager().getSelected();
        return new OptionsScreen(parent, new Session(pack, Shaders.loadMenu(pack, locale)), OptionMenu.MAIN);
    }

    private OptionsScreen(Screen parent, Session session, String page) {
        super(Component.literal(page.isEmpty() ? PackScreen.displayName(session.pack) : session.menu.screenLabel(page)));
        this.parent = parent;
        this.session = session;
        this.page = page;
    }

    /** The pages above this one, from the pack on. */
    private String path() {
        return parent instanceof OptionsScreen o ? (o.root() ? "" : o.path() + " / ") + Widgets.plain(o.title.getString()) : "";
    }

    private int top() {
        return themed ? 28 : TOP;
    }

    private boolean root() {
        return page.isEmpty();
    }

    @Override
    protected void init() {
        live.clear();
        themed = GlowUi.on(this);
        OptionMenu.Page p = session.menu.page(page);
        columns = p == null ? 2 : p.columns();
        gap = columns <= 2 ? 10 : 6;
        rowWidth = Math.min(columns <= 2 ? 310 : 420, width - 24);
        colWidth = (rowWidth - gap * (columns - 1)) / columns;
        list = new Rows(minecraft, width, height, top(), height - FOOTER);
        if (p != null) {
            AbstractWidget[] slots = new AbstractWidget[columns];
            int n = 0;
            for (OptionMenu.Item item : p.items()) {
                slots[n++] = widgetFor(item);
                if (n == columns) {
                    list.add(new Row(slots));
                    slots = new AbstractWidget[columns];
                    n = 0;
                }
            }
            if (n > 0) {
                list.add(new Row(slots));
            }
        }
        addRenderableWidget(list);

        int y = height - 27;
        Button reset = Button.builder(Component.translatable("antimatter_shaders.reset"), b -> reset())
                .tooltip(Tooltip.create(Component.translatable(root() ? "antimatter_shaders.reset.all" : "antimatter_shaders.reset.page")))
                .build();
        Button done = Button.builder(CommonComponents.GUI_DONE, b -> onClose()).build();
        if (root()) {
            int w = (Math.min(310, width - 24) - 2 * 5) / 3;
            int x = width / 2 - (3 * w + 10) / 2;
            place(reset, w, x, y);
            addRenderableWidget(reset);
            addRenderableWidget(Button.builder(Component.translatable("antimatter_shaders.apply"), b -> save(false))
                    .tooltip(Tooltip.create(Component.translatable("antimatter_shaders.apply.tooltip"))).bounds(x + w + 5, y, w, 20).build());
            place(done, w, x + 2 * (w + 5), y);
            addRenderableWidget(done);
        } else {
            int w = Math.min(150, (width - 24 - 10) / 2);
            place(reset, w, width / 2 - w - 5, y);
            place(done, w, width / 2 + 5, y);
            addRenderableWidget(reset);
            addRenderableWidget(done);
        }
        refreshAll();
    }

    // ------------------------------------------------------------------------------------------ actions

    private static void place(AbstractWidget w, int width, int x, int y) {
        w.setWidth(width);
        w.setPosition(x, y);
    }

    private void changed() {
        message = "";
        refreshAll();
    }

    private void refreshAll() {
        for (Live l : live) {
            l.refresh();
        }
    }

    private void reset() {
        Options o = session.options();
        if (root()) {
            o.chosen.clear();
        } else {
            for (String n : session.menu.optionsUnder(page)) {
                o.set(n, null);
            }
        }
        changed();
    }

    /** Writes the option file when it changed and rebuilds the active pack's programs; {@code close}: then leave. */
    private void save(boolean close) {
        String text = session.options().save();
        if (!text.equals(session.saved)) {
            try {
                Shaders.writeOptions(session.pack, text);
                session.saved = text;
                Shaders.watchNextBuild();
                Shaders.applyOptions(session.pack);
                message = Component.translatable("antimatter_shaders.saved").getString();
            } catch (IOException e) {
                Log.warn("options of " + session.pack + " not written: " + e);
                message = Component.translatable("antimatter_shaders.not_saved", e.getMessage()).getString();
                return;
            }
        }
        if (close) {
            minecraft.setScreen(parent);
        }
    }

    @Override
    public void onClose() {
        if (root()) {
            save(true);
        } else {
            minecraft.setScreen(parent);
        }
    }

    // ------------------------------------------------------------------------------------------ widgets

    private AbstractWidget widgetFor(OptionMenu.Item item) {
        OptionMenu m = session.menu;
        Live l = switch (item.kind()) {
            case EMPTY -> null;
            case PROFILE -> m.profiles.isEmpty() ? null : new ProfileButton();
            case LINK -> new LinkButton(item.name());
            case OPTION -> {
                Options.Option o = m.options.all.get(item.name());
                yield o == null ? null : m.isSlider(o.name) ? new OptionSlider(o) : new OptionButton(o);
            }
        };
        if (l == null) {
            return null;
        }
        live.add(l);
        if (l instanceof OptionButton b && PackLock.there(session.pack, b.option.name)) {
            b.lock = new LockButton(b.option);
            b.setWidth(colWidth - LockButton.WIDTH - 1);
            live.add(b.lock);
        }
        return l.widget();
    }

    /** A setting with a single value: the pack only says something with it. */
    private static boolean says(Options.Option o) {
        return o.values.size() < 2;
    }

    /** A value that leaves at least a third of the control to its name. */
    private String shortValue(Pen p, Options.Option o, int w) {
        return Light.cut(p, Widgets.plain(currentValueText(o).getString()), (w - 12) * .85f);
    }

    private String shortName(Options.Option o) {
        return Widgets.plain(session.menu.optionLabel(o.name));
    }

    /** Whether something of it had to be cut. */
    private boolean tight(Options.Option o, int w, int more) {
        return font.width(shortName(o)) * .75f + font.width(Widgets.plain(currentValueText(o).getString())) * .75f + more > w;
    }

    private Component labelText(Options.Option o) {
        return Component.literal(session.menu.optionLabel(o.name));
    }

    private Component currentValueText(Options.Option o) {
        return valueText(o, session.options().value(o.name));
    }

    /** "Label: value", or the label alone when the value's label is empty (info buttons). */
    private Component optionText(Options.Option o) {
        String label = session.menu.optionLabel(o.name);
        Component value = valueText(o, session.options().value(o.name));
        if (value.getString().isEmpty()) {
            return Component.literal(label);
        }
        return Component.literal(label + "§r: ").append(value);
    }

    private Component valueText(Options.Option o, String v) {
        OptionMenu m = session.menu;
        if (o.toggle && !m.lang.containsKey("value." + o.name + "." + v)) {
            return "true".equals(v) ? CommonComponents.OPTION_ON : CommonComponents.OPTION_OFF;
        }
        return Component.literal(m.valueLabel(o.name, v));
    }

    private List<Component> optionTooltip(Options.Option o, boolean clipped) {
        List<Component> out = new ArrayList<>();
        if (clipped) {
            out.add(optionText(o));
        }
        out.addAll(commentLines(session.menu.optionComment(o.name)));
        if (o.ambiguous) {
            out.add(Component.translatable("antimatter_shaders.locked").withStyle(themed ? ChatFormatting.WHITE : ChatFormatting.GOLD));
        }
        if (!out.isEmpty()) {
            out.add(Component.empty());
        }
        if (o.values.size() > 1) { // one value: a button that only explains
            out.add(Component.translatable("antimatter_shaders.default", themed ? Component.literal(Widgets.plain(valueText(o, o.defaultValue).getString())) : valueText(o, o.defaultValue))
                    .withStyle(ChatFormatting.GRAY));
        }
        out.add(Component.literal(o.name).withStyle(ChatFormatting.DARK_GRAY));
        return out;
    }

    private List<Component> commentLines(String comment) {
        List<Component> out = new ArrayList<>();
        for (OptionMenu.Line l : OptionMenu.tooltipLines(comment)) {
            MutableComponent c = Component.literal(themed ? Widgets.plain(l.text()) : l.text());
            out.add(themed ? c.withStyle(style -> style.withColor(l.warning() ? 0xFFFFFF : 0xC4C8D0)) : l.warning() ? c.withStyle(ChatFormatting.RED) : c);
        }
        return out;
    }

    private final class OptionButton extends Widgets.StillButton implements Live {
        private final Options.Option option;
        private LockButton lock;

        OptionButton(Options.Option option) {
            super(0, 0, colWidth, 20, Component.empty(), b -> ((OptionButton) b).step());
            this.option = option;
            Glow.State state = new Glow.State();
            boolean yesNo = option.toggle && !session.menu.lang.containsKey("value." + option.name + ".true") && !session.menu.lang.containsKey("value." + option.name + ".false");
            if (themed) face((p, b, hot) -> {
                String name = shortName(option);
                int x = b.getX(), y = b.getY(), w = b.getWidth(), h = b.getHeight();
                clipped = tight(option, w, yesNo ? 24 : 18);
                if (says(option)) {
                    String v = Widgets.plain(currentValueText(option).getString());
                    Light.note(p, x, y, w, h, v.isEmpty() || option.toggle ? name : name + ": " + v);
                } else if (yesNo) {
                    Glow.toggle(p, state, x, y, w, h, name, null, "true".equals(session.options().value(option.name)), active, hot, false);
                } else {
                    Glow.choice(p, state, x, y, w, h, name, shortValue(p, option, w), null, indexOf(option.values, session.options().value(option.name)), option.values.size(), active, hot, false);
                }
            });
        }

        private void step() {
            Options opts = session.options();
            if (hasShiftDown()) {
                opts.set(option.name, null);
            } else {
                List<String> vals = option.values;
                int i = indexOf(vals, opts.value(option.name));
                int n = vals.size();
                opts.set(option.name, vals.get(((mouseButton == 1 ? i - 1 : i + 1) % n + n) % n));
            }
            changed();
        }

        private boolean clipped;

        @Override
        protected boolean acceptsRightClick() {
            return true;
        }

        @Override
        public void renderString(GuiGraphics g, Font font, int color) {
            clipped = Widgets.drawLabelValue(g, font, labelText(option), currentValueText(option), getX() + 4, getY() + (height - 8) / 2, width - 8, color);
        }

        @Override
        public AbstractWidget widget() {
            return this;
        }

        @Override
        public void refresh() {
            setMessage(optionText(option));
            active = !option.ambiguous;
        }

        @Override
        public List<Component> tooltip() {
            return optionTooltip(option, clipped);
        }
    }

    /** Behind the quality of our two packs while Best Graphics is on. What is chosen here stays from Apply on, so it is shown closed at once. */
    private final class LockButton extends Widgets.StillButton implements Live {
        static final int WIDTH = 13;
        private final Options.Option option;

        LockButton(Options.Option option) {
            super(0, 0, WIDTH, 20, Component.empty(), b -> ((LockButton) b).turn());
            this.option = option;
            Glow.State state = new Glow.State();
            if (themed) face((p, b, hot) -> Glow.lock(p, state, b.getX(), b.getY(), b.getWidth(), b.getHeight(), shut(), hot));
        }

        private boolean chosen() {
            return !session.options().value(option.name).equals(PackLock.level(session.saved));
        }

        private boolean shut() {
            return chosen() || PackLock.shut(session.pack);
        }

        private void turn() {
            if (chosen()) {
                session.options().set(option.name, PackLock.level(session.saved));
                if (PackLock.shut(session.pack)) PackLock.set(session.pack, false);
            } else PackLock.set(session.pack, !PackLock.shut(session.pack));
            changed();
        }

        @Override
        public void renderString(GuiGraphics g, Font font, int color) {
            Pen p = Pen.of(g);
            Glow.padlock(p, getX() + 3, getY() + 5, shut() ? 1 : 0, shut() ? 1 : .6f);
            p.done();
        }

        @Override
        public AbstractWidget widget() {
            return this;
        }

        @Override
        public void refresh() {
            setMessage(Component.literal(rip.antimatter.early.Say.t((shut() ? "Locked: " : "Not locked: ") + shortName(option))));
        }

        @Override
        public List<Component> tooltip() {
            return List.of(Component.literal(rip.antimatter.early.Say.t(PackLock.help(shut()))));
        }
    }

    private static int indexOf(List<String> vals, String v) {
        for (int i = 0; i < vals.size(); i++) {
            if (OptionMenu.sameValue(vals.get(i), v)) {
                return i;
            }
        }
        return -1;
    }

    private final class OptionSlider extends AbstractSliderButton implements Live {
        private final Options.Option option;

        private final Glow.State state = new Glow.State();

        @Override
        public void renderWidget(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
            if (!themed) {
                super.renderWidget(g, mouseX, mouseY, partialTick);
                return;
            }
            Pen p = Pen.of(g);
            clipped = tight(option, getWidth(), 6);
            Glow.slider(p, state, getX(), getY(), getWidth(), getHeight(), shortName(option), shortValue(p, option, getWidth()), Glow.Track.LINE, (float) value, active, Pen.hot(this));
            p.done();
        }

        OptionSlider(Options.Option option) {
            super(0, 0, colWidth, 20, Component.empty(), 0);
            this.option = option;
        }

        private int steps() {
            return option.values.size() - 1;
        }

        @Override
        protected void updateMessage() {
            setMessage(optionText(option));
        }

        @Override
        protected void applyValue() {
            int i = (int) Math.round(value * steps());
            session.options().set(option.name, option.values.get(i));
            changed();
        }

        @Override
        public void onClick(double mouseX, double mouseY) {
            if (hasShiftDown()) {
                session.options().set(option.name, null);
                changed();
                return;
            }
            super.onClick(mouseX, mouseY);
        }

        @Override
        public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
            if (keyCode == GLFW.GLFW_KEY_LEFT || keyCode == GLFW.GLFW_KEY_RIGHT) {
                int i = Math.max(0, indexOf(option.values, session.options().value(option.name)));
                i = Math.max(0, Math.min(steps(), i + (keyCode == GLFW.GLFW_KEY_LEFT ? -1 : 1)));
                session.options().set(option.name, option.values.get(i));
                changed();
                return true;
            }
            return super.keyPressed(keyCode, scanCode, modifiers);
        }

        private boolean clipped;

        @Override
        protected void renderScrollingString(GuiGraphics g, Font font, int margin, int color) {
            clipped = Widgets.drawLabelValue(g, font, labelText(option), currentValueText(option), getX() + 4, getY() + (height - 8) / 2, width - 8, color);
        }

        @Override
        public AbstractWidget widget() {
            return this;
        }

        @Override
        public void refresh() {
            int i = indexOf(option.values, session.options().value(option.name));
            value = i < 0 ? 0 : i / (double) steps();
            updateMessage();
            active = !option.ambiguous;
        }

        @Override
        public List<Component> tooltip() {
            return optionTooltip(option, clipped);
        }
    }

    private final class LinkButton extends Widgets.StillButton implements Live {
        private final String target;

        LinkButton(String target) {
            super(0, 0, colWidth, 20, Component.literal(session.menu.screenLabel(target) + "§r..."),
                    b -> minecraft.setScreen(new OptionsScreen(OptionsScreen.this, session, target)));
            this.target = target;
            Glow.State state = new Glow.State();
            if (themed) face((p, b, hot) -> Light.link(p, state, b.getX(), b.getY(), b.getWidth(), b.getHeight(), Widgets.plain(session.menu.screenLabel(target)), active, hot));
        }

        @Override
        public AbstractWidget widget() {
            return this;
        }

        @Override
        public void refresh() {
            active = session.menu.page(target) != null;
        }

        @Override
        public List<Component> tooltip() {
            return commentLines(session.menu.screenComment(target));
        }
    }

    private final class ProfileButton extends Widgets.StillButton implements Live {
        ProfileButton() {
            super(0, 0, colWidth, 20, Component.empty(), b -> ((ProfileButton) b).step());
            Glow.State state = new Glow.State();
            if (themed) face((p, b, hot) -> {
                List<String> all = new ArrayList<>(session.menu.profiles.keySet());
                String cur = session.menu.currentProfile(), value = cur == null ? Component.translatable("antimatter_shaders.profile.custom").getString() : Widgets.plain(session.menu.profileLabel(cur));
                Glow.choice(p, state, b.getX(), b.getY(), b.getWidth(), b.getHeight(), Component.translatable("antimatter_shaders.profile.name").getString(), Light.cut(p, value, (b.getWidth() - 12) * .85f), null,
                        cur == null ? -1 : all.indexOf(cur), all.size(), active, hot, false);
            });
        }

        private void step() {
            String next = session.menu.cycleProfile(mouseButton == 1);
            if (next != null) {
                session.menu.applyProfile(next);
            }
            changed();
        }

        @Override
        protected boolean acceptsRightClick() {
            return true;
        }

        @Override
        public AbstractWidget widget() {
            return this;
        }

        @Override
        public void refresh() {
            String cur = session.menu.currentProfile();
            Component name = cur == null ? Component.translatable("antimatter_shaders.profile.custom")
                    : Component.literal(session.menu.profileLabel(cur));
            setMessage(Component.translatable("antimatter_shaders.profile", name));
        }

        @Override
        public List<Component> tooltip() {
            return commentLines(session.menu.profileComment(session.menu.currentProfile()));
        }
    }

    // ------------------------------------------------------------------------------------------ list

    private final class Rows extends ContainerObjectSelectionList<Row> {
        Rows(Minecraft mc, int w, int h, int y, int bottom) {
            super(mc, w, h, y, bottom, themed ? 22 : ROW);
            if (themed) {
                setRenderBackground(false);
                setRenderTopAndBottom(false);
            }
            centerListVertically = false;
        }

        void add(Row r) {
            addEntry(r);
        }

        @Override
        public int getRowWidth() {
            return rowWidth;
        }

        @Override
        protected int getScrollbarPosition() {
            return width / 2 + rowWidth / 2 + 8;
        }

    }

    private final class Row extends ContainerObjectSelectionList.Entry<Row> {
        private final AbstractWidget[] slots;
        private final List<AbstractWidget> kids = new ArrayList<>();

        Row(AbstractWidget[] slots) {
            this.slots = slots;
            for (AbstractWidget w : slots) {
                if (w != null) {
                    kids.add(w);
                    if (w instanceof OptionButton b && b.lock != null) kids.add(b.lock);
                }
            }
        }

        @Override
        public void render(GuiGraphics g, int index, int top, int left, int w, int h, int mouseX, int mouseY, boolean hovered, float partialTick) {
            int x0 = OptionsScreen.this.width / 2 - rowWidth / 2;
            for (int i = 0; i < slots.length; i++) {
                AbstractWidget wd = slots[i];
                if (wd != null) {
                    wd.setPosition(x0 + i * (colWidth + gap), top);
                    wd.render(g, mouseX, mouseY, partialTick);
                    drawn.add(wd);
                    if (wd instanceof OptionButton b && b.lock != null) {
                        b.lock.setPosition(wd.getX() + wd.getWidth() + 1, top);
                        b.lock.render(g, mouseX, mouseY, partialTick);
                        drawn.add(b.lock);
                    }
                }
            }
        }

        @Override
        public List<? extends GuiEventListener> children() {
            return kids;
        }

        @Override
        public List<? extends NarratableEntry> narratables() {
            return kids;
        }
    }

    // ------------------------------------------------------------------------------------------ render

    /** The name of the page, the way to it, and how far the pack is after Apply. */
    private void head(Pen p) {
        Glow.title(p, Widgets.plain(title.getString()), 12, 6, width - 24, 8, false);
        Progress build = session.pack.equals(Shaders.packName()) ? Shaders.progress() : null;
        if (live.isEmpty()) {
            small(p, Component.translatable("antimatter_shaders.no_options").getString(), top() + 20);
        }
        String below = build != null ? Status.of(build).getString() : !message.isEmpty() ? message : root() ? "" : path();
        if (!below.isEmpty()) {
            small(p, below, 17);
        }
        if (build != null) {
            Light.progress(p, width / 2f - rowWidth / 2f, top() - .5f, rowWidth, build.share(), 1);
        }
        p.done();
    }

    private void small(Pen p, String s, int y) {
        s = Light.cut(p, s, width - 24);
        Light.text(p, s, (width - p.width(s)) / 2f, y, 1, Light.QUIET, 0);
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        if (themed) renderBackground(g);
        drawn.clear();
        if (themed) {
            Light.frame(mouseX, mouseY);
            super.render(g, mouseX, mouseY, partialTick);
            head(Pen.of(g));
        } else {
            super.render(g, mouseX, mouseY, partialTick);
            g.drawCenteredString(font, title, width / 2, 12, 0xFFFFFF);
            if (live.isEmpty()) {
                g.drawCenteredString(font, Component.translatable("antimatter_shaders.no_options"), width / 2, TOP + 20, 0xA0A0A0);
            }
            Progress build = session.pack.equals(Shaders.packName()) ? Shaders.progress() : null;
            String said = build != null ? Status.of(build).getString() : message;
            if (!said.isEmpty()) {
                g.drawCenteredString(font, said, width / 2, 22, 0xA0A0A0);
            }
        }
        AbstractWidget before = rested;
        rested = null;
        if (list.isMouseOver(mouseX, mouseY)) {
            for (Live l : live) {
                AbstractWidget w = l.widget();
                if (drawn.contains(w) && mouseX >= w.getX() && mouseX < w.getX() + w.getWidth() && mouseY >= w.getY() && mouseY < w.getY() + w.getHeight()) {
                    if (themed) {   // as in Video Settings: explained once the pointer rests on it
                        if (w != before) restedSince = System.nanoTime();
                        rested = w;
                        if (System.nanoTime() - restedSince < 420_000_000L) return;
                    }
                    List<Component> tip = l.tooltip();
                    if (!tip.isEmpty()) {
                        setTooltipForNextRenderPass(Widgets.wrap(font, tip, Math.min(300, width - 20)));
                    }
                    break;
                }
            }
        }
    }
}
