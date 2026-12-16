package org.lts.litematicaplus.gui;

import java.util.List;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.world.item.ItemStack;

public final class Ui {
    private Ui() {
    }

    public static final java.time.Duration HINT_DELAY = java.time.Duration.ofMillis(500);

    public static <T extends net.minecraft.client.gui.components.AbstractWidget> T hint(T widget, Component text) {
        if (widget instanceof FlatButton button) {
            button.withHint(text);
        } else {
            widget.setTooltip(net.minecraft.client.gui.components.Tooltip.create(text));
        }
        return widget;
    }

    public static void decorate(Iterable<? extends net.minecraft.client.gui.components.events.GuiEventListener> children) {
        net.minecraft.locale.Language language = net.minecraft.locale.Language.getInstance();
        for (net.minecraft.client.gui.components.events.GuiEventListener child : children) {
            if (!(child instanceof net.minecraft.client.gui.components.AbstractWidget widget)) {
                continue;
            }
            widget.setTooltipDelay(HINT_DELAY);
            if (widget instanceof FlatButton button && button.hasUnavailableHint()) {
                continue;
            }
            if (!(widget.getMessage().getContents() instanceof net.minecraft.network.chat.contents.TranslatableContents label)) {
                continue;
            }
            String key = label.getKey();
            if (language.has(key + ".help")) {
                hint(widget, Component.translatable(key + ".help"));
            } else if (key.startsWith("litematicaplus.option.") && language.has(key + ".tip")) {
                hint(widget, Component.translatable(key + ".tip"));
            }
        }
    }

    public static void panel(GuiGraphicsExtractor graphics, int x, int y, int width, int height) {
        graphics.fill(x, y, x + width, y + height, Theme.SURFACE);
        graphics.outline(x, y, width, height, Theme.BORDER);
    }

    public static void raised(GuiGraphicsExtractor graphics, int x, int y, int width, int height, int spine) {
        graphics.fill(x, y, x + width, y + height, Theme.SURFACE_RAISED);
        Blueprint.frame(graphics, x, y, width, height, Theme.BORDER, Theme.BORDER_STRONG);
    }

    public static void progress(GuiGraphicsExtractor graphics, int x, int y, int width, int height, double value, int color) {
        Blueprint.progress(graphics, x, y, width, height, value, color);
    }

    public static int chip(GuiGraphicsExtractor graphics, Font font, int x, int y, Component text, int color) {
        return chip(graphics, font, x, y, text, color, color);
    }

    public static int chip(GuiGraphicsExtractor graphics, Font font, int x, int y, Component text, int color, int textColor) {
        int width = font.width(text) + 10;
        graphics.fill(x, y + 4, x + 5, y + 9, textColor == Theme.TEXT_DIM ? Theme.TEXT_DISABLED : color);
        graphics.text(font, text, x + 9, y + 3, textColor == Theme.TEXT_DIM ? Theme.TEXT_DIM : Theme.TEXT, false);
        return x + width + 8;
    }

    public static void label(GuiGraphicsExtractor graphics, Font font, Component text, int x, int y) {
        Blueprint.section(graphics, font, text, x, y, 0);
    }

    public static void section(GuiGraphicsExtractor graphics, Font font, Component text, int x, int y, int width) {
        Blueprint.section(graphics, font, text, x, y, width);
    }

    public static void heading(GuiGraphicsExtractor graphics, Font font, Component text, int x, int y, float scale, int color) {
        graphics.text(font, text, x, y, color, true);
    }

    public static void clipped(GuiGraphicsExtractor graphics, Font font, String text, int x, int y, int maxWidth, int color) {
        if (maxWidth <= 0) {
            return;
        }
        graphics.text(font, fit(font, text, maxWidth), x, y, color, false);
    }

    static String fit(Font font, String text, int width) {
        if (width <= 0) {
            return "";
        }
        if (font.width(text) <= width) {
            return text;
        }
        String suffix = font.plainSubstrByWidth("..", width);
        return font.plainSubstrByWidth(text, width - font.width(suffix)) + suffix;
    }

    public static int wrapped(GuiGraphicsExtractor graphics, Font font, Component text, int x, int y, int width,
            int maxLines, int color, int mouseX, int mouseY) {
        if (width <= 0 || maxLines <= 0) {
            return 0;
        }
        List<FormattedCharSequence> lines = font.split(text, width);
        int shown = Math.min(lines.size(), maxLines);
        for (int i = 0; i < shown; i++) {
            graphics.text(font, lines.get(i), x, y + i * 10, color, false);
        }
        if (lines.size() > shown) {
            int end = x + font.width(lines.get(shown - 1)) + 1;
            if (end + font.width("..") <= x + width) {
                graphics.text(font, "..", end, y + (shown - 1) * 10, color, false);
            }
        }
        if (lines.size() > shown && mouseX >= x && mouseX < x + width && mouseY >= y && mouseY < y + shown * 10) {
            graphics.setTooltipForNextFrame(font.split(text, 240), mouseX, mouseY);
        }
        return shown;
    }

    public static void right(GuiGraphicsExtractor graphics, Font font, String text, int right, int y, int color) {
        graphics.text(font, text, right - font.width(text), y, color, false);
    }

    public static void checkbox(GuiGraphicsExtractor graphics, int x, int y, boolean checked, boolean hovered) {
        graphics.fill(x, y, x + 11, y + 11, hovered ? Theme.SURFACE_HOVER : Theme.SURFACE);
        graphics.outline(x, y, 11, 11, hovered ? Theme.FOCUS : checked ? Theme.SUCCESS : Theme.BORDER_STRONG);
        if (checked) {
            tick(graphics, x + 2, y + 3, Theme.SUCCESS);
        }
    }

    public static void tick(GuiGraphicsExtractor graphics, int x, int y, int color) {
        graphics.fill(x, y + 2, x + 1, y + 4, color);
        graphics.fill(x + 1, y + 3, x + 2, y + 5, color);
        graphics.fill(x + 2, y + 4, x + 3, y + 6, color);
        graphics.fill(x + 3, y + 3, x + 4, y + 5, color);
        graphics.fill(x + 4, y + 2, x + 5, y + 4, color);
        graphics.fill(x + 5, y + 1, x + 6, y + 3, color);
        graphics.fill(x + 6, y, x + 7, y + 2, color);
    }

    public static void slot(GuiGraphicsExtractor graphics, ItemStack stack, int x, int y) {
        graphics.fill(x, y, x + 18, y + 18, Theme.SLOT);
        graphics.fill(x, y, x + 17, y + 1, Theme.SLOT_BORDER);
        graphics.fill(x, y, x + 1, y + 17, Theme.SLOT_BORDER);
        graphics.fill(x + 1, y + 17, x + 18, y + 18, 0xFFFFFFFF);
        graphics.fill(x + 17, y + 1, x + 18, y + 18, 0xFFFFFFFF);
        graphics.fakeItem(stack, x + 1, y + 1);
    }

    public static void emptyState(GuiGraphicsExtractor graphics, Font font, int x, int y, int width, int height,
            Component title, Component hint) {
        panel(graphics, x, y, width, height);
        emptyMessage(graphics, font, x, y, width, height, title, hint, -1, -1);
    }

    static void emptyMessage(GuiGraphicsExtractor graphics, Font font, int x, int y, int width, int height,
            Component title, Component hint, int mouseX, int mouseY) {
        int inner = Math.min(320, width - Math.min(32, Math.max(4, width / 8)));
        if (inner <= 0 || height <= 2) {
            return;
        }
        int pitch = font.lineHeight + 1;
        int capacity = Math.max(0, (height - 2) / pitch);
        List<FormattedCharSequence> titles = font.split(title, inner);
        List<FormattedCharSequence> hints = font.split(hint, inner);
        int titleLines = Math.min(capacity, titles.size());
        int hintLines = Math.min(capacity - titleLines, hints.size());
        int gap = hintLines == 0 ? 0 : Math.min(4, height - 2 - (titleLines + hintLines) * pitch);
        int top = y + (height - (titleLines + hintLines) * pitch - gap) / 2;
        graphics.enableScissor(x + 1, y + 1, x + width - 1, y + height - 1);
        for (int i = 0; i < titleLines; i++) {
            graphics.centeredText(font, titles.get(i), x + width / 2, top + i * pitch, Theme.TEXT_BRIGHT);
        }
        top += titleLines * pitch + gap;
        for (int i = 0; i < hintLines; i++) {
            graphics.text(font, hints.get(i), x + (width - inner) / 2, top + i * pitch, Theme.TEXT_DIM, false);
        }
        graphics.disableScissor();
        if ((titleLines < titles.size() || hintLines < hints.size())
                && mouseX >= x && mouseX < x + width && mouseY >= y && mouseY < y + height) {
            graphics.setTooltipForNextFrame(font.split(title.copy().append("\n").append(hint), 240), mouseX, mouseY);
        }
    }
}
