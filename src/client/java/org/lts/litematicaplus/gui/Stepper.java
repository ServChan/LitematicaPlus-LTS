package org.lts.litematicaplus.gui;

import com.mojang.blaze3d.platform.InputConstants;
import java.util.function.IntConsumer;
import java.util.function.IntFunction;
import java.util.function.IntSupplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.narration.NarratedElementType;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.input.CharacterEvent;
import net.minecraft.client.input.InputWithModifiers;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Util;

public final class Stepper extends AbstractWidget {
    private static final int BUTTON_WIDTH = 18;
    private static final int MAX_DIGITS = 10;
    private static final Pattern INTEGER = Pattern.compile("-?\\d+");

    private final IntSupplier getter;
    private final IntConsumer setter;
    private final int min;
    private final int max;
    private final int step;
    private IntFunction<String> formatter = Integer::toString;
    private boolean labelled = true;
    private boolean buttons = true;
    private boolean editing;
    private boolean replaceOnType;
    private String buffer = "";

    public Stepper(int x, int y, int width, Component label, IntSupplier getter, IntConsumer setter, int min, int max,
            int step) {
        super(x, y, width, Theme.CONTROL_HEIGHT, label);
        this.getter = getter;
        this.setter = setter;
        this.min = min;
        this.max = max;
        this.step = Math.max(1, step);
    }

    public Stepper format(IntFunction<String> function) {
        this.formatter = function;
        return this;
    }

    public Stepper compact() {
        this.labelled = false;
        return this;
    }

    public Stepper field() {
        this.buttons = false;
        return this;
    }

    public boolean editing() {
        return this.editing;
    }

    private int buttonWidth() {
        int labelSpace = this.labelled ? Math.min(12, getWidth() / 4) : 0;
        return this.buttons ? Math.max(0, Math.min(BUTTON_WIDTH, (getWidth() - labelSpace - 24) / 2)) : 0;
    }

    private void change(int direction, boolean fast) {
        commit();
        int amount = this.step * (fast ? 10 : 1);
        long next = (long) this.getter.getAsInt() + (long) direction * amount;
        this.setter.accept((int) Math.max(this.min, Math.min(this.max, next)));
    }

    private void change(int direction, InputWithModifiers input) {
        change(direction, input.hasShiftDown());
    }

    private void beginEdit(boolean keepValue) {
        this.editing = true;
        this.buffer = keepValue ? Integer.toString(this.getter.getAsInt()) : "";
        this.replaceOnType = keepValue;
    }

    public void commit() {
        if (!this.editing) {
            return;
        }
        this.editing = false;
        this.replaceOnType = false;
        try {
            long parsed = Long.parseLong(this.buffer.strip());
            this.setter.accept((int) Math.max(this.min, Math.min(this.max, parsed)));
        } catch (NumberFormatException exception) {
            this.buffer = "";
        }
    }

    public void cancel() {
        this.editing = false;
        this.replaceOnType = false;
        this.buffer = "";
    }

    public void enter(int value) {
        this.editing = true;
        this.replaceOnType = false;
        this.buffer = Integer.toString(Math.max(this.min, Math.min(this.max, value)));
    }

    @Override
    public void onClick(MouseButtonEvent event, boolean doubleClick) {
        int right = getX() + getWidth();
        int valueRight = right - buttonWidth();
        int valueLeft = valueRight - valueWidth();
        if (this.buttons && event.x() >= valueRight) {
            change(1, event);
        } else if (this.buttons && event.x() >= valueLeft - buttonWidth() && event.x() < valueLeft) {
            change(-1, event);
        } else if (event.x() >= valueLeft && event.x() < valueRight || !this.buttons) {
            if (!this.editing) {
                beginEdit(true);
            }
        }
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (!this.visible || !this.active || scrollY == 0.0 || !isMouseOver(mouseX, mouseY)) {
            return false;
        }
        boolean fast = InputConstants.isKeyDown(InputConstants.KEY_LSHIFT)
                || InputConstants.isKeyDown(InputConstants.KEY_RSHIFT);
        change(scrollY > 0.0 ? 1 : -1, fast);
        return true;
    }

    private int valueWidth() {
        if (!this.buttons) {
            return Math.max(10, getWidth() - (this.labelled ? 14 : 0));
        }
        int labelSpace = this.labelled ? Math.min(12, getWidth() / 4) : 0;
        int available = Math.max(0, getWidth() - buttonWidth() * 2 - labelSpace);
        return this.labelled ? Math.min(available, Math.min(64, Math.max(40, getWidth() / 4))) : available;
    }

    @Override
    public void setFocused(boolean focused) {
        boolean changed = focused != isFocused();
        super.setFocused(focused);
        if (changed) {
            Minecraft.getInstance().onTextInputFocusChange(this, focused);
        }
        if (!focused) {
            commit();
        }
    }

    private boolean pasteClipboard() {
        String text = Minecraft.getInstance().keyboardHandler.getClipboard();
        if (text == null || text.isBlank()) {
            return false;
        }
        Matcher matcher = INTEGER.matcher(text.length() > 64 ? text.substring(0, 64) : text);
        if (!matcher.find()) {
            return false;
        }
        try {
            long parsed = Long.parseLong(matcher.group());
            int clamped = (int) Math.max(this.min, Math.min(this.max, parsed));
            this.editing = false;
            this.replaceOnType = false;
            this.buffer = "";
            this.setter.accept(clamped);
            return true;
        } catch (NumberFormatException exception) {
            return false;
        }
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        if (!this.active || !isFocused()) {
            return false;
        }
        int key = event.key();
        if (event.isPaste() || key == InputConstants.KEY_V && event.hasControlDown()) {
            return pasteClipboard();
        }
        if (event.isCopy() || key == InputConstants.KEY_C && event.hasControlDown()) {
            Minecraft.getInstance().keyboardHandler.setClipboard(this.editing ? this.buffer
                    : Integer.toString(this.getter.getAsInt()));
            return true;
        }
        if (this.editing) {
            if (key == InputConstants.KEY_RETURN || key == InputConstants.KEY_NUMPADENTER) {
                commit();
                return true;
            }
            if (key == InputConstants.KEY_ESCAPE) {
                cancel();
                return true;
            }
            if (key == InputConstants.KEY_BACKSPACE) {
                if (this.replaceOnType) {
                    this.buffer = "";
                } else if (!this.buffer.isEmpty()) {
                    this.buffer = this.buffer.substring(0, this.buffer.length() - 1);
                }
                this.replaceOnType = false;
                return true;
            }
            if (key == InputConstants.KEY_DELETE) {
                this.buffer = "";
                this.replaceOnType = false;
                return true;
            }
            if (key == InputConstants.KEY_LEFT || key == InputConstants.KEY_RIGHT || key == InputConstants.KEY_END
                    || key == InputConstants.KEY_HOME) {
                this.replaceOnType = false;
                return true;
            }
            return false;
        }
        if (key == InputConstants.KEY_LEFT) {
            change(-1, event);
            return true;
        }
        if (key == InputConstants.KEY_RIGHT) {
            change(1, event);
            return true;
        }
        if (key == InputConstants.KEY_RETURN || key == InputConstants.KEY_NUMPADENTER) {
            beginEdit(true);
            return true;
        }
        return false;
    }

    @Override
    public boolean charTyped(CharacterEvent event) {
        if (!this.active || !isFocused()) {
            return false;
        }
        int codepoint = event.codepoint();
        boolean digit = codepoint >= '0' && codepoint <= '9';
        boolean minus = codepoint == '-' && this.min < 0;
        if (!digit && !minus) {
            return false;
        }
        if (!this.editing) {
            beginEdit(false);
        }
        if (this.replaceOnType) {
            this.buffer = "";
            this.replaceOnType = false;
        }
        if (minus) {
            this.buffer = this.buffer.startsWith("-") ? this.buffer.substring(1) : "-" + this.buffer;
        } else if (this.buffer.length() < MAX_DIGITS) {
            this.buffer = this.buffer + (char) codepoint;
        }
        return true;
    }

    @Override
    protected void extractWidgetRenderState(GuiGraphicsExtractor graphics) {
        int mouseX = graphics.mouseX();
        int mouseY = graphics.mouseY();
        Font font = Minecraft.getInstance().font;
        int x = getX();
        int y = getY();
        int width = getWidth();
        int height = getHeight();
        int valueWidth = valueWidth();
        int buttonWidth = buttonWidth();
        int plusX = x + width - buttonWidth;
        int valueX = plusX - valueWidth;
        int minusX = valueX - buttonWidth;
        int textY = y + (height - 8) / 2;
        if (this.labelled) {
            graphics.fill(x, y, minusX, y + height, Theme.MENU_PANEL);
            graphics.outline(x, y, width, height, Theme.MENU_BORDER);
            int labelSpace = minusX - x;
            int inset = labelSpace < 40 ? 4 : 8;
            Ui.clipped(graphics, font, getMessage().getString(), x + inset, textY, labelSpace - inset - 2,
                    this.active ? Theme.TEXT : Theme.TEXT_DISABLED);
        }
        boolean over = this.active && mouseY >= y && mouseY < y + height;
        int value = this.getter.getAsInt();
        graphics.fill(valueX, y, plusX, y + height, Theme.TRACK);
        if (buttonWidth > 0) {
            boolean minusHover = over && mouseX >= minusX && mouseX < valueX;
            boolean plusHover = over && mouseX >= plusX && mouseX < plusX + buttonWidth;
            graphics.fill(minusX, y, valueX, y + height, minusHover ? Theme.MENU_HOVER : Theme.MENU_CONTROL);
            graphics.fill(plusX, y, plusX + buttonWidth, y + height, plusHover ? Theme.MENU_HOVER : Theme.MENU_CONTROL);
            graphics.fill(valueX, y + 2, valueX + 1, y + height - 2, Theme.DIVIDER);
            graphics.fill(plusX - 1, y + 2, plusX, y + height - 2, Theme.DIVIDER);
            graphics.centeredText(font, "-", minusX + buttonWidth / 2, textY,
                    this.active && value > this.min ? Theme.TEXT_BRIGHT : Theme.TEXT_DISABLED);
            graphics.centeredText(font, "+", plusX + buttonWidth / 2, textY,
                    this.active && value < this.max ? Theme.TEXT_BRIGHT : Theme.TEXT_DISABLED);
        }
        boolean valueHover = over && mouseX >= valueX && mouseX < plusX;
        graphics.outline(minusX, y, buttonWidth * 2 + valueWidth, height,
                this.editing ? Theme.MENU_ACCENT : valueHover ? Theme.BORDER_STRONG : Theme.MENU_BORDER);
        String shown;
        if (this.editing) {
            boolean caret = Util.getMillis() / 400L % 2L == 0L;
            shown = this.buffer + (caret ? "_" : " ");
        } else {
            shown = this.formatter.apply(value);
        }
        int textWidth = Math.max(0, valueWidth - 4);
        if (font.width(shown) > textWidth) {
            shown = font.plainSubstrByWidth(shown, textWidth, true);
        }
        if (this.editing && this.replaceOnType) {
            int selected = Math.min(textWidth, font.width(this.buffer));
            int start = valueX + valueWidth / 2 - font.width(shown) / 2;
            graphics.fill(start - 1, textY - 1, start + selected + 1, textY + 9, Theme.MENU_ACCENT_FILL);
        }
        graphics.centeredText(font, shown, valueX + valueWidth / 2, textY,
                this.active ? Theme.TEXT_BRIGHT : Theme.TEXT_DISABLED);
        if (isFocused()) {
            graphics.outline(x - 1, y - 1, width + 2, height + 2, Theme.FOCUS);
        }
    }

    @Override
    protected void updateWidgetNarration(NarrationElementOutput output) {
        output.add(NarratedElementType.TITLE, Component.literal(getMessage().getString() + ": "
                + (this.editing ? this.buffer : this.formatter.apply(this.getter.getAsInt()))));
    }
}
