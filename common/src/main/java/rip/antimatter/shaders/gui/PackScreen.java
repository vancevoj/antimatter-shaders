package rip.antimatter.shaders.gui;

import rip.antimatter.early.Say;
import rip.antimatter.shaders.Log;
import rip.antimatter.shaders.Progress;
import rip.antimatter.shaders.Shaders;
import rip.antimatter.shaders.pack.PackSource;
import rip.antimatter.shaders.pack.ProgramError;
import rip.antimatter.client.GlowUi;
import rip.antimatter.early.Glow;
import net.minecraft.ChatFormatting;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.ObjectSelectionList;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.stream.Stream;

/**
 * The Shader Packs screen: "None" and the packs in shaderpacks/ (zips and folders), the active one marked. Click
 * selects, double click or Apply switches, Done switches and closes. Pack Options opens the selected pack's option
 * pages; zips and pack folders dropped on the window are copied into shaderpacks/. The list follows the folder.
 * Opens from Antimatter settings and O. Older core versions use Options and Video Settings.
 */
public final class PackScreen extends Screen {
    private static final int TOP = 36;
    private final Screen parent;
    private PackList list;
    private List<String> packs = List.of();
    /** The selected entry: a pack, or null for None. */
    private String selected;
    private Button optionsButton;
    private Button reloadButton;
    private Button errorsButton;
    /** In the look of Antimatter's settings: a panel for the chosen pack above the list. */
    private boolean themed;
    private int panelX, panelY, panelW, panelH;
    private final Light.Stage stage = new Light.Stage();
    private String note = "";
    private int noteColor = 0xA0A0A0;
    private int ticks;
    private long lastClick;
    private String lastClicked = "";

    public PackScreen(Screen parent) {
        super(Component.translatable("antimatter_shaders.title"));
        this.parent = parent;
        this.selected = active();
    }

    /** A pack's name as shown: without ".zip". */
    static String displayName(String pack) {
        return pack.toLowerCase(Locale.ROOT).endsWith(".zip") ? pack.substring(0, pack.length() - 4) : pack;
    }

    /** The pack that renders now, or null (None). */
    private static String active() {
        return Shaders.enabled() ? Shaders.packName() : null;
    }

    @Override
    protected void init() {
        themed = GlowUi.on(this);
        int w = Math.min(150, (width - 24 - 10) / 2);
        int l = width / 2 - w - 5;
        int r = width / 2 + 5;
        if (themed) {
            boolean tall = height >= 300;
            panelX = l;
            panelW = 2 * w + 10;
            panelY = tall ? 24 : 19;
            panelH = 34;
            int top = panelY + panelH + 5;
            addRenderableOnly((g, mouseX, mouseY, partialTick) -> drawPanel(g));
            addRenderableWidget(new Widgets.StillButton(l + panelW - 92, panelY + 7, 86, 20, Component.empty(), b -> toggle()).face(new Widgets.Face() {
                private final Glow.State state = new Glow.State();

                @Override
                public void draw(Pen p, AbstractWidget b, boolean hot) {
                    boolean on = shown() != null && shown().equals(active());
                    b.active = shown() != null && Shaders.unavailable() == null;
                    b.setMessage(Component.translatable("antimatter_shaders.switch").append(": ").append(on ? CommonComponents.OPTION_ON : CommonComponents.OPTION_OFF));
                    Glow.toggle(p, state, b.getX(), b.getY(), b.getWidth(), b.getHeight(), Component.translatable("antimatter_shaders.switch").getString(), null, on, b.active, hot, true);
                }
            }));
            list = new PackList(minecraft, width, height, top, height - 67, 19);
            Light.State state = new Light.State();
            errorsButton = new Widgets.StillButton(l + 8, panelY + 19, panelW - 108, 11, Component.empty(), b -> minecraft.setScreen(new ErrorScreen(this)))
                    .face((p, b, hot) -> Light.hint(p, state, b.getX(), b.getY() + 1, b.getWidth(), b.getMessage().getString(), hot));
        } else {
            list = new PackList(minecraft, width, height, TOP, height - 84, 20);
            errorsButton = Button.builder(Component.empty(), b -> minecraft.setScreen(new ErrorScreen(this))).bounds(l, height - 78, 2 * w + 10, 20).build();
        }
        fill();
        addRenderableWidget(list);
        addRenderableWidget(errorsButton);
        optionsButton = addRenderableWidget(Button.builder(Component.translatable("antimatter_shaders.options"), b -> openOptions())
                .bounds(l, height - 50, w, 20).build());
        addRenderableWidget(Button.builder(Component.translatable("antimatter_shaders.folder"),
                b -> Util.getPlatform().openFile(Shaders.packsDir().toFile())).bounds(r, height - 50, w, 20).build());
        int w3 = (2 * w + 10 - 2 * 5) / 3;
        reloadButton = addRenderableWidget(Button.builder(Component.translatable("antimatter_shaders.reload"), b -> {
                    Shaders.reload();
                    Shaders.watchNextBuild();
                })
                .tooltip(Tooltip.create(Component.translatable("antimatter_shaders.reload.tooltip"))).bounds(l, height - 26, w3, 20).build());
        addRenderableWidget(Button.builder(Component.translatable("antimatter_shaders.apply"), b -> apply())
                .bounds(l + w3 + 5, height - 26, w3, 20).build());
        addRenderableWidget(Button.builder(CommonComponents.GUI_DONE, b -> {
            apply();
            minecraft.setScreen(parent);
        }).bounds(l + 2 * (w3 + 5), height - 26, w3, 20).build());
        updateButtons();
    }

    private void fill() {
        packs = Shaders.listPacks();
        list.clear();
        list.add(null);
        for (String p : packs) {
            list.add(p);
        }
    }

    private void updateButtons() {
        optionsButton.active = selected != null;
        reloadButton.active = Shaders.enabled();
        List<ProgramError> problems = Shaders.problems();
        boolean show = !problems.isEmpty() && Shaders.enabled() && (themed ? Shaders.progress() == null && Objects.equals(shown(), active()) : note.isEmpty());
        errorsButton.visible = show;
        if (show) {
            int n = problems.size();
            errorsButton.setMessage(themed ? Component.translatable(n == 1 ? "antimatter_shaders.errors.see.one" : "antimatter_shaders.errors.see", n)
                    : Component.translatable(n == 1 ? "antimatter_shaders.errors.one" : "antimatter_shaders.errors.many", n).withStyle(ChatFormatting.RED));
            errorsButton.setTooltip(Tooltip.create(Component.literal(Say.t(problems.get(0).title()))));
        }
    }

    // ------------------------------------------------------------------------------------------ actions

    private void apply() {
        if (!Objects.equals(selected, active())) {
            Shaders.select(selected, selected != null);
            Shaders.watchNextBuild();
            note = "";
        }
    }

    /** The pack in the panel: the chosen one, or with None the one that was on last. */
    private String shown() {
        String last = Shaders.packName();
        return selected != null ? selected : last != null && packs.contains(last) ? last : null;
    }

    /** The switch of the panel. */
    private void toggle() {
        String pack = shown();
        selected = pack == null || pack.equals(active()) ? null : pack;
        list.select(selected);
        apply();
        updateButtons();
    }

    private void drawPanel(GuiGraphics g) {
        String pack = shown();
        boolean on = pack != null && pack.equals(active());
        Progress p = on ? Shaders.progress() : null;
        Pen pen = Pen.of(g);
        Light.stage(pen, stage, panelX, panelY, panelW, panelH, pack == null ? Component.translatable("antimatter_shaders.no_pack").getString() : displayName(pack),
                errorsButton.visible ? "" : Status.of(pack, packs.isEmpty(), on, minecraft.level != null).getString(), on, p == null ? -1 : p.share(), panelW - 112);
        pen.done();
    }

    private void openOptions() {
        if (selected == null) {
            return;
        }
        try {
            minecraft.setScreen(OptionsScreen.open(this, selected));
        } catch (IOException | RuntimeException e) {
            Log.warn("options of " + selected + " not read: " + e);
            setNote(Component.translatable("antimatter_shaders.options_failed", String.valueOf(e.getMessage())).getString(), 0xFF6060);
        }
    }

    private void setNote(String text, int color) {
        note = text;
        noteColor = color;
    }

    @Override
    public void tick() {
        // the folder changes under us (a file manager, a download): follow it every second
        if (++ticks % 20 == 0 && !Shaders.listPacks().equals(packs)) {
            fill();
        }
        updateButtons();
    }

    /** Zips and pack folders dropped on the window are copied into shaderpacks/ and selected. */
    @Override
    public void onFilesDrop(List<Path> files) {
        List<String> added = new ArrayList<>();
        List<String> rejected = new ArrayList<>();
        boolean activeReplaced = false;
        for (Path f : files) {
            String name = f.getFileName().toString();
            try {
                boolean ok;
                try (PackSource src = PackSource.open(f)) {
                    ok = src != null;
                }
                if (!ok) {
                    rejected.add(name);
                    continue;
                }
                Path to = Shaders.packsDir().resolve(name);
                if (!to.toAbsolutePath().normalize().equals(f.toAbsolutePath().normalize())) {
                    if (Files.isDirectory(f)) {
                        copyTree(f, to);
                    } else {
                        Files.copy(f, to, StandardCopyOption.REPLACE_EXISTING);
                    }
                    activeReplaced |= name.equals(active());
                }
                added.add(name);
            } catch (IOException | RuntimeException e) {
                Log.warn("dropped pack " + name + " not copied: " + e);
                rejected.add(name);
            }
        }
        fill();
        if (!added.isEmpty()) {
            selected = added.get(0);
            list.select(selected);
            if (activeReplaced) {
                Shaders.reload();
            }
        }
        if (!rejected.isEmpty()) {
            setNote(Component.translatable("antimatter_shaders.not_a_pack", String.join(", ", rejected)).getString(), 0xFF6060);
        } else if (!added.isEmpty()) {
            setNote(Component.translatable("antimatter_shaders.added",
                    String.join(", ", added.stream().map(PackScreen::displayName).toList())).getString(), 0x80FF80);
        }
        updateButtons();
    }

    private static void copyTree(Path from, Path to) throws IOException {
        try (Stream<Path> s = Files.walk(from)) {
            for (Path p : (Iterable<Path>) s::iterator) {
                Path t = to.resolve(from.relativize(p).toString());
                if (Files.isDirectory(p)) {
                    Files.createDirectories(t);
                } else {
                    Files.copy(p, t, StandardCopyOption.REPLACE_EXISTING);
                }
            }
        }
    }

    @Override
    public void onClose() {
        minecraft.setScreen(parent);
    }

    // ------------------------------------------------------------------------------------------ render

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        if (themed) renderBackground(g);
        menu(g, mouseX, mouseY, partialTick);
        String v = VersionText.own();
        g.pose().pushPose();
        g.pose().translate(width - 4 - font.width(v) * VersionText.SIZE, height - 9, 0);
        g.pose().scale(VersionText.SIZE, VersionText.SIZE, 1);
        g.drawString(font, v, 0, 0, VersionText.COLOR, false);
        g.pose().popPose();
    }

    private void menu(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        if (themed) {
            Light.frame(mouseX, mouseY);
            super.render(g, mouseX, mouseY, partialTick);
            Pen p = Pen.of(g);
            Glow.title(p, title.getString(), 0, height >= 300 ? 9 : 6, width, 8, false);
            Component no = no();
            String said = !note.isEmpty() ? note : no != null ? no.getString() : "";
            quiet(p, said.isEmpty() ? Component.translatable("antimatter_shaders.drop_hint").getString() : said, height - 64, said.isEmpty() ? Light.OFF : Light.BRIGHT);
            p.done();
            return;
        }
        super.render(g, mouseX, mouseY, partialTick);
        g.drawCenteredString(font, title, width / 2, 10, 0xFFFFFF);
        g.drawCenteredString(font, Component.translatable("antimatter_shaders.drop_hint"), width / 2, 22, 0x808080);
        if (!errorsButton.visible) {
            Component no = no();
            Progress build = Shaders.progress();
            String msg = !note.isEmpty() ? note : no != null ? no.getString() : build != null ? Status.of(build).getString() : Shaders.lastMessage();
            int color = !note.isEmpty() ? noteColor : no != null ? 0xFFDB8D : 0xA0A0A0;
            if (!msg.isEmpty()) {
                Widgets.drawCentered(g, font, Component.literal(Say.t(msg)), 12, height - 72, width - 24, color);
            }
        }
    }

    /** Why nothing, or not the chosen pack, can be drawn here; null when it can. */
    private Component no() {
        Component no = Shaders.unavailable();
        return no != null ? no : Shaders.refused(shown());
    }

    private void quiet(Pen p, String s, int y, float alpha) {
        s = Light.cut(p, s, width - 24);
        Light.text(p, s, (width - p.width(s)) / 2f, y, 1, alpha, 0);
    }

    // ------------------------------------------------------------------------------------------ list

    final class PackList extends ObjectSelectionList<PackList.Entry> {
        PackList(Minecraft mc, int w, int h, int top, int bottom, int row) {
            super(mc, w, h, top, bottom, row);
            if (themed) {
                setRenderBackground(false);
                setRenderTopAndBottom(false);
            }
        }

        @Override
        protected void renderSelection(GuiGraphics g, int top, int w, int h, int outer, int inner) {
            if (!themed) {
                super.renderSelection(g, top, w, h, outer, inner);
            }
        }

        void clear() {
            clearEntries();
        }

        void add(String pack) {
            Entry e = new Entry(pack);
            addEntry(e);
            if (Objects.equals(pack, selected)) {
                setSelected(e);
            }
        }

        void select(String pack) {
            for (Entry e : children()) {
                if (Objects.equals(e.pack, pack)) {
                    setSelected(e);
                    ensureVisible(e);
                }
            }
        }

        @Override
        public int getRowWidth() {
            return Math.min(310, width - 24);
        }

        final class Entry extends ObjectSelectionList.Entry<Entry> {
            final String pack;
            private final Glow.State state = new Glow.State();

            Entry(String pack) {
                this.pack = pack;
            }

            private Component name() {
                return pack == null ? Component.translatable("antimatter_shaders.none") : Component.literal(displayName(pack));
            }

            @Override
            public Component getNarration() {
                return name();
            }

            @Override
            public void render(GuiGraphics g, int index, int top, int left, int width, int height, int mouseX, int mouseY,
                               boolean hovered, float partialTick) {
                boolean current = Objects.equals(pack, active()) && Shaders.refused(pack) == null; // chosen, but it cannot run here
                if (themed) {
                    Pen p = Pen.of(g);
                    boolean hot = hovered || PackList.this.isFocused() && getSelected() == this && Minecraft.getInstance().getLastInputType().isKeyboard();
                    Light.row(p, state, left - 2, top - 2, width, height + 2, name().getString(),
                            current && pack != null ? Component.translatable("antimatter_shaders.active").getString() : "", getSelected() == this, hot);
                    p.done();
                    return;
                }
                int tagW = 0;
                if (current) {
                    Component tag = Component.translatable("antimatter_shaders.active");
                    tagW = font.width(tag) + 8;
                    g.drawString(font, tag, left + width - tagW, top + 5, 0x80FF80);
                }
                g.drawString(font, Widgets.clip(font, name(), width - 8 - tagW), left + 4, top + 5, current ? 0x80FF80 : 0xFFFFFF);
            }

            @Override
            public boolean mouseClicked(double mouseX, double mouseY, int button) {
                PackList.this.setSelected(this);
                selected = pack;
                long now = Util.getMillis();
                if (Objects.equals(lastClicked, pack) && now - lastClick < 250) {
                    apply();
                }
                lastClick = now;
                lastClicked = pack;
                note = "";
                updateButtons();
                return true;
            }
        }
    }
}
