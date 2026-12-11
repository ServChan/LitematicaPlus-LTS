package org.lts.litematicaplus.gui;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;

public final class InkField extends EditBox {
    private static final int INSET = 6;
    private static final int CLEAR_WIDTH = 14;

    private int outerX;
    private int outerY;
    private int outerWidth;
    private int outerHeight;
    private Component fullHint;
    private boolean clearable;
    private boolean editable = true;

    public InkField(Font font, int x, int y, int width, int height, Component narration) {
        super(font, x + INSET, y + (height - 8) / 2, Math.max(1, width - INSET * 2), 8, narration);
        this.outerX = x;
        this.outerY = y;
        this.outerWidth = width;
        this.outerHeight = height;
        setBordered(false);
    }

    public InkField clearable() {
        this.clearable = true;
        updateInnerWidth();
        return this;
    }

    private int rightInset() {
        return this.clearable ? INSET + CLEAR_WIDTH : INSET;
    }

    private void updateInnerWidth() {
        super.setWidth(Math.max(1, this.outerWidth - INSET - rightInset()));
        if (this.fullHint != null) {
            super.setHint(fitted(this.fullHint));
        }
    }

    @Override
    public void setEditable(boolean editable) {
        this.editable = editable;
        super.setEditable(editable);
    }

    private boolean showClear() {
        return this.clearable && this.editable && !getValue().isEmpty() && this.outerWidth >= 48;
    }

    private boolean overClear(double mouseX, double mouseY) {
        return showClear() && mouseX >= this.outerX + this.outerWidth - CLEAR_WIDTH - 2
                && mouseX < this.outerX + this.outerWidth && mouseY >= this.outerY && mouseY < this.outerY + this.outerHeight;
    }

    @Override
    public void setX(int x) {
        this.outerX = x;
        super.setX(x + INSET);
    }

    @Override
    public void setY(int y) {
        this.outerY = y;
        super.setY(y + (this.outerHeight - 8) / 2);
    }

    @Override
    public void setWidth(int width) {
        this.outerWidth = width;
        updateInnerWidth();
    }

    @Override
    public void setHint(Component hint) {
        this.fullHint = hint;
        super.setHint(hint == null ? null : fitted(hint));
    }

    private Component fitted(Component hint) {
        Font font = Minecraft.getInstance().font;
        String text = hint.getString();
        int width = getWidth();
        if (font.width(text) <= width) {
            return hint;
        }
        return Component.literal(font.plainSubstrByWidth(text, Math.max(0, width - font.width(".."))) + "..")
                .withStyle(hint.getStyle());
    }

    @Override
    public boolean isMouseOver(double mouseX, double mouseY) {
        return this.visible && mouseX >= this.outerX && mouseX < this.outerX + this.outerWidth
                && mouseY >= this.outerY && mouseY < this.outerY + this.outerHeight;
    }

    @Override
    public void onClick(MouseButtonEvent event, boolean doubleClick) {
        if (event.button() == InputConstants.MOUSE_BUTTON_LEFT && overClear(event.x(), event.y())) {
            setValue("");
            return;
        }
        super.onClick(event, doubleClick);
    }

    @Override
    public void extractWidgetRenderState(GuiGraphicsExtractor graphics) {
        int mouseX = graphics.mouseX();
        int mouseY = graphics.mouseY();
        float delta = graphics.partialTicks();
        if (!this.visible) {
            return;
        }
        boolean focused = isFocused();
        boolean hovered = isMouseOver(mouseX, mouseY);
        int x = this.outerX;
        int y = this.outerY;
        int width = this.outerWidth;
        int height = this.outerHeight;
        graphics.fill(x, y, x + width, y + height, this.editable ? Theme.TRACK : Theme.MENU_PANEL);
        int border = !this.editable ? Theme.MENU_BORDER
                : focused ? Theme.MENU_ACCENT : hovered ? Theme.BORDER_STRONG : Theme.MENU_BORDER;
        graphics.outline(x, y, width, height, border);
        super.extractWidgetRenderState(graphics);
        if (showClear()) {
            boolean hot = overClear(mouseX, mouseY);
            Font font = Minecraft.getInstance().font;
            int cx = x + width - CLEAR_WIDTH / 2 - 2;
            int cy = y + (height - 8) / 2;
            graphics.centeredText(font, "\u00d7", cx, cy, hot ? Theme.TEXT_BRIGHT : Theme.TEXT_DIM);
        }
    }
}
