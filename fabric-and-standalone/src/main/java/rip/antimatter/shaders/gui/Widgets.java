package rip.antimatter.shaders.gui;

import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.locale.Language;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.FormattedText;
import net.minecraft.util.FormattedCharSequence;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/** Small GUI pieces shared by the shader screens: still text (long labels end in "..." instead of scrolling). */
final class Widgets {
    private Widgets() {
    }

    /** The text cut to {@code width} with "..." when it does not fit. */
    static FormattedCharSequence clip(Font font, Component text, int width) {
        if (font.width(text) <= width) {
            return text.getVisualOrderText();
        }
        FormattedText cut = font.substrByWidth(text, Math.max(0, width - font.width("...")));
        return Language.getInstance().getVisualOrder(FormattedText.composite(cut, FormattedText.of("...")));
    }

    /** Draws the text centered in [x, x + width), cut with "..." when it does not fit. */
    static void drawCentered(GuiGraphics g, Font font, Component text, int x, int y, int width, int color) {
        FormattedCharSequence s = clip(font, text, width);
        g.drawString(font, s, x + (width - font.width(s)) / 2, y, color);
    }

    /**
     * Draws "label: value" centered in [x, x + width); when it does not fit, the label is cut with "..." and the value
     * stays whole (it is what changes). Returns true when something was cut.
     */
    static boolean drawLabelValue(GuiGraphics g, Font font, Component label, Component value, int x, int y, int width, int color) {
        if (value.getString().isEmpty()) {
            drawCentered(g, font, label, x, y, width, color);
            return font.width(label) > width;
        }
        Component sep = Component.literal(": ");
        int lw = font.width(label);
        int vw = font.width(sep) + font.width(value);
        if (lw + vw <= width) {
            int x0 = x + (width - lw - vw) / 2;
            g.drawString(font, label, x0, y, color);
            g.drawString(font, sep, x0 + lw, y, color);
            g.drawString(font, value, x0 + lw + font.width(sep), y, color);
            return false;
        }
        if (vw > width * 2 / 3) {
            drawCentered(g, font, Component.empty().append(label).append(sep).append(value), x, y, width, color);
            return true;
        }
        FormattedCharSequence cut = clip(font, label, width - vw);
        int x0 = x + (width - font.width(cut) - vw) / 2;
        g.drawString(font, cut, x0, y, color);
        g.drawString(font, sep, x0 + font.width(cut), y, color);
        g.drawString(font, value, x0 + font.width(cut) + font.width(sep), y, color);
        return true;
    }

    /** Wraps tooltip text to lines of at most {@code width}; "\n" breaks a line. */
    static List<FormattedCharSequence> wrap(Font font, List<Component> lines, int width) {
        List<FormattedCharSequence> out = new ArrayList<>();
        for (Component l : lines) {
            if (l.getString().isEmpty()) {
                out.add(FormattedCharSequence.EMPTY);
            } else {
                out.addAll(font.split(l, width));
            }
        }
        return out;
    }

    /** What a control looks like in the theme. */
    interface Face {
        void draw(Pen p, AbstractWidget w, boolean hot);
    }

    /** Words without the colour marks some packs put into them. */
    static String plain(String s) {
        return s.indexOf('\u00a7') < 0 ? s : ChatFormatting.stripFormatting(s);
    }

    /** A vanilla button whose label stays still: cut with "..." when too long, never scrolled. */
    static class StillButton extends Button {
        /** Not null: how it looks in the theme. */
        protected Face face;
        /** The mouse button of the click being handled (0 left, 1 right). */
        protected int mouseButton;

        StillButton(int x, int y, int w, int h, Component message, OnPress onPress) {
            super(x, y, w, h, message, onPress, DEFAULT_NARRATION);
        }

        static StillButton of(Component message, Consumer<StillButton> action) {
            return new StillButton(0, 0, 150, 20, message, b -> action.accept((StillButton) b));
        }

        StillButton face(Face face) {
            this.face = face;
            return this;
        }

        @Override
        protected void renderWidget(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
            if (face == null) {
                super.renderWidget(g, mouseX, mouseY, partialTick);
                return;
            }
            Pen p = Pen.of(g);
            face.draw(p, this, Pen.hot(this));
            p.done();
        }

        @Override
        public void renderString(GuiGraphics g, Font font, int color) {
            drawCentered(g, font, getMessage(), getX() + 4, getY() + (height - 8) / 2, width - 8, color);
        }

        @Override
        protected boolean isValidClickButton(int button) {
            return button == 0 || button == 1 && acceptsRightClick();
        }

        @Override
        public boolean mouseClicked(double mouseX, double mouseY, int button) {
            mouseButton = button;
            return super.mouseClicked(mouseX, mouseY, button);
        }

        @Override
        public void onPress() {
            super.onPress();
            mouseButton = 0;
        }

        protected boolean acceptsRightClick() {
            return false;
        }
    }
}
