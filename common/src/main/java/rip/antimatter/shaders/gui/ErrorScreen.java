package rip.antimatter.shaders.gui;

import rip.antimatter.early.Say;
import rip.antimatter.shaders.Shaders;
import rip.antimatter.shaders.pack.ProgramError;
import rip.antimatter.client.GlowUi;
import rip.antimatter.early.Glow;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.ObjectSelectionList;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.util.FormattedCharSequence;

import java.util.List;

/**
 * The programs of the active pack that did not compile: for each, the program and stage, then every driver message
 * at the pack file and line it points to, with that line of the pack. Copy Report puts it all on the clipboard.
 */
public final class ErrorScreen extends Screen {
    private static final int TOP = 32;
    /** Messages shown per place (Mesa lists every overload of a function after a bad call). */
    private static final int MAX_PER_PLACE = 4;
    private final Screen parent;
    private final String pack;
    private final List<ProgramError> problems;
    private Lines list;
    private String note = "";
    private boolean themed;

    public ErrorScreen(Screen parent) {
        super(Component.translatable("antimatter_shaders.errors.title"));
        this.parent = parent;
        this.pack = Shaders.packName() == null ? "" : Shaders.packName();
        this.problems = List.copyOf(Shaders.problems());
    }

    @Override
    protected void init() {
        themed = GlowUi.on(this);
        list = new Lines(minecraft, width, height, TOP, height - 33);
        int w = Math.min(460, width - 24);
        for (ProgramError e : problems) {
            if (themed) {
                list.head(e.title(), w);
            } else {
                list.line(0, Component.literal(Say.t(e.title())).withStyle(ChatFormatting.WHITE), w);
            }
            for (ProgramError.Group grp : e.groups()) {
                String where = ProgramError.where(grp);
                int indent = 8;
                if (!where.isEmpty()) {
                    list.line(8, Component.literal(where).withStyle(themed ? ChatFormatting.WHITE : ChatFormatting.YELLOW), w);
                    if (grp.source() != null && !grp.source().isEmpty()) {
                        list.quote = themed;
                        list.line(16, Component.literal(grp.source()).withStyle(ChatFormatting.GRAY), w);
                        list.quote = false;
                    }
                    indent = 16;
                }
                int shown = 0;
                for (String t : grp.texts()) {
                    if (shown++ == MAX_PER_PLACE && grp.texts().size() > MAX_PER_PLACE + 1) {
                        list.line(indent, Component.translatable("antimatter_shaders.errors.more", grp.texts().size() - MAX_PER_PLACE)
                                .withStyle(ChatFormatting.DARK_GRAY), w);
                        break;
                    }
                    list.line(indent, Component.literal(t.replaceAll("\\s{2,}", " ")).withStyle(themed ? Style.EMPTY.withColor(0xC4C8D0) : Style.EMPTY.withColor(ChatFormatting.RED)), w);
                }
            }
            list.line(0, Component.empty(), w);
        }
        addRenderableWidget(list);
        int bw = Math.min(150, (width - 24 - 10) / 2);
        addRenderableWidget(Button.builder(Component.translatable("antimatter_shaders.errors.copy"), b -> {
            minecraft.keyboardHandler.setClipboard(ProgramError.report(pack, problems));
            note = Component.translatable("antimatter_shaders.errors.copied").getString();
        }).bounds(width / 2 - bw - 5, height - 27, bw, 20).build());
        addRenderableWidget(Button.builder(CommonComponents.GUI_DONE, b -> onClose()).bounds(width / 2 + 5, height - 27, bw, 20).build());
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        if (themed) renderBackground(g);
        String sub = note.isEmpty() ? PackScreen.displayName(pack) : note;
        if (themed) {
            Light.frame(mouseX, mouseY);
            super.render(g, mouseX, mouseY, partialTick);
            Pen p = Pen.of(g);
            Glow.title(p, title.getString(), 0, 7, width, 8, false);
            sub = Light.cut(p, sub, width - 24);
            Light.text(p, sub, (width - p.width(sub)) / 2f, 19, 1, Light.QUIET, 0);
            p.done();
            return;
        }
        super.render(g, mouseX, mouseY, partialTick);
        g.drawCenteredString(font, title, width / 2, 8, 0xFFFFFF);
        Widgets.drawCentered(g, font, Component.literal(Say.t(sub)), 12, 19, width - 24, 0xA0A0A0);
    }

    @Override
    public void onClose() {
        minecraft.setScreen(parent);
    }

    /** One wrapped line of text per row; nothing to select. */
    private final class Lines extends ObjectSelectionList<Lines.Line> {
        private int rowWidth = 460;
        /** The lines that come now are the pack's own. */
        boolean quote;

        Lines(Minecraft mc, int w, int h, int top, int bottom) {
            super(mc, w, h, top, bottom, 11);
            if (themed) {
                setRenderBackground(false);
                setRenderTopAndBottom(false);
            }
            centerListVertically = false;
        }

        void head(String text, int w) {
            rowWidth = w;
            Line l = new Line(0, FormattedCharSequence.EMPTY, Component.literal(Say.t(text)));
            l.head = text;
            addEntry(l);
        }

        /** A text, wrapped to the row, every line {@code indent} pixels in. */
        void line(int indent, Component text, int w) {
            rowWidth = w;
            if (text.getString().isEmpty()) {
                addEntry(new Line(0, FormattedCharSequence.EMPTY, text));
                return;
            }
            for (FormattedCharSequence p : font.split(text, w - 8 - indent)) {
                Line l = new Line(indent, p, text);
                l.quote = quote;
                addEntry(l);
            }
        }

        @Override
        public int getRowWidth() {
            return rowWidth;
        }

        final class Line extends ObjectSelectionList.Entry<Line> {
            private final int indent;
            private final FormattedCharSequence text;
            private final Component narration;
            private String head;
            private boolean quote;

            Line(int indent, FormattedCharSequence text, Component narration) {
                this.indent = indent;
                this.text = text;
                this.narration = narration;
            }

            @Override
            public Component getNarration() {
                return narration;
            }

            @Override
            public void render(GuiGraphics g, int index, int top, int left, int width, int height, int mouseX, int mouseY,
                               boolean hovered, float partialTick) {
                if (head != null || quote) {
                    Pen p = Pen.of(g);
                    if (head != null) {
                        Light.head(p, left + 2, top, width - 6, head);
                    } else {
                        Light.quote(p, left + indent - 1, top - 1, width - indent - 4, 11);
                    }
                    p.done();
                }
                g.drawString(font, text, left + 2 + indent, top + 1, 0xFFFFFF, !themed);
            }

            @Override
            public boolean mouseClicked(double mouseX, double mouseY, int button) {
                return false;
            }
        }
    }
}
