package org.lts.litematicaplus.gui;

import java.util.List;
import java.util.Locale;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractButton;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.narration.NarratedElementType;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.input.InputWithModifiers;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

public final class FlatButton extends AbstractButton {
    public enum Style {
        PRIMARY,
        SECONDARY,
        DANGER,
        TAB,
        NAV_GROUP,
        TOGGLE,
        TASK
    }

    private final Consumer<FlatButton> action;
    private final Style style;
    private BooleanSupplier state = () -> false;
    private BooleanSupplier warning = () -> false;
    private boolean shiftHeld;
    private Component hint;
    private Component unavailableBadge;
    private Component displayLabel;
    private boolean compactBadge;
    private List<FormattedCharSequence> toggleLines;
    private Supplier<Component> detail = Component::empty;
    private final TextMemo label = new TextMemo();
    private final TextMemo fitted = new TextMemo();

    public FlatButton(int x, int y, int width, int height, Component message, Style style, Consumer<FlatButton> action) {
        super(x, y, width, height, message);
        this.style = style;
        this.action = action;
        updateTooltip();
    }

    public FlatButton withHint(Component text) {
        this.hint = text;
        updateTooltip();
        return this;
    }

    FlatButton withDisplayLabel(Component text) {
        this.displayLabel = text;
        updateTooltip();
        return this;
    }

    FlatButton withCompactBadge() {
        this.compactBadge = true;
        return this;
    }

    boolean hasUnavailableHint() {
        return !this.active && this.unavailableBadge != null && this.hint != null;
    }

    private void updateTooltip() {
        Component message = getMessage();
        int reserved = switch (this.style) {
            case TOGGLE -> 44;
            case TAB -> 15;
            default -> 8;
        };
        Font font = Minecraft.getInstance().font;
        int labelWidth = this.style == Style.NAV_GROUP ? font.width(message.getString().toUpperCase(Locale.ROOT))
                : font.width(message);
        boolean clipped = this.displayLabel != null || labelWidth > getWidth() - reserved;
        if (this.hint != null) {
            setTooltip(Tooltip.create(clipped ? message.copy().append("\n").append(this.hint) : this.hint));
        } else {
            setTooltip(clipped ? Tooltip.create(message) : null);
        }
    }

    public static FlatButton primary(int x, int y, int width, Component message, Consumer<FlatButton> action) {
        return new FlatButton(x, y, width, Theme.CONTROL_HEIGHT, message, Style.PRIMARY, action);
    }

    public static FlatButton secondary(int x, int y, int width, Component message, Consumer<FlatButton> action) {
        return new FlatButton(x, y, width, Theme.CONTROL_HEIGHT, message, Style.SECONDARY, action);
    }

    public static FlatButton danger(int x, int y, int width, Component message, Consumer<FlatButton> action) {
        return new FlatButton(x, y, width, Theme.CONTROL_HEIGHT, message, Style.DANGER, action);
    }

    public static FlatButton toggle(int x, int y, int width, Component message, BooleanSupplier state,
            Consumer<FlatButton> action) {
        FlatButton button = new FlatButton(x, y, width, Theme.CONTROL_HEIGHT, message, Style.TOGGLE, action);
        button.state = state;
        return button;
    }

    static int wrappedToggleHeight(Font font, Component label, int width) {
        int lines = wrappedToggleLines(font, label, width).size();
        return lines <= 1 ? Theme.CONTROL_HEIGHT : 8 + Math.min(3, lines) * 9;
    }

    private static List<FormattedCharSequence> wrappedToggleLines(Font font, Component label, int width) {
        return font.split(label, Math.max(12, width - 54));
    }

    static FlatButton wrappedToggle(int x, int y, int width, Component label, BooleanSupplier state,
            Consumer<FlatButton> action) {
        Font font = Minecraft.getInstance().font;
        FlatButton button = new FlatButton(x, y, width, wrappedToggleHeight(font, label, width), label, Style.TOGGLE,
                action);
        button.state = state;
        button.toggleLines = wrappedToggleLines(font, label, width);
        return button;
    }

    FlatButton withUnavailableBadge(Component text) {
        this.unavailableBadge = text;
        return this;
    }

    public boolean isToggle() {
        return this.style == Style.TOGGLE;
    }

    public FlatButton withState(BooleanSupplier supplier) {
        this.state = supplier;
        return this;
    }

    public FlatButton withWarning(BooleanSupplier supplier) {
        this.warning = supplier;
        return this;
    }

    FlatButton withDetail(Supplier<Component> supplier) {
        this.detail = supplier;
        return this;
    }

    @Override
    public void onPress(InputWithModifiers input) {
        this.shiftHeld = input.hasShiftDown();
        this.action.accept(this);
    }

    public boolean shiftHeld() {
        return this.shiftHeld;
    }

    @Override
    protected void extractContents(GuiGraphicsExtractor graphics) {
        int mouseX = graphics.mouseX();
        int mouseY = graphics.mouseY();
        float delta = graphics.partialTicks();
        Font font = Minecraft.getInstance().font;
        int x = getX();
        int y = getY();
        int width = getWidth();
        int height = getHeight();
        boolean hovered = this.active && (isHovered() || isFocused());
        boolean on = this.state.getAsBoolean();
        int textY = y + (height - 8) / 2;
        switch (this.style) {
            case TAB -> {
                if (on) {
                    graphics.fill(x, y, x + width, y + height, Theme.MENU_ACCENT_FILL);
                    graphics.outline(x, y, width, height, isFocused() ? Theme.FOCUS : Theme.alpha(Theme.MENU_ACCENT, 0x99));
                    graphics.fill(x, y, x + 2, y + height, Theme.MENU_ACCENT);
                } else if (hovered) {
                    graphics.fill(x, y, x + width, y + height, Theme.MENU_HOVER);
                    if (isFocused()) {
                        graphics.outline(x, y, width, height, Theme.FOCUS);
                    }
                }
                int textX = x + 7;
                graphics.text(font, fit(font, x + width - textX - 6), textX, textY,
                        this.warning.getAsBoolean() ? Theme.WARNING : on ? Theme.TEXT_BRIGHT : Theme.TEXT, true);
            }
            case NAV_GROUP -> {
                graphics.fill(x, y, x + width, y + height, hovered ? Theme.MENU_HOVER : Theme.MENU_CONTROL);
                graphics.outline(x, y, width, height, isFocused() ? Theme.FOCUS
                        : hovered ? Theme.MENU_ACCENT : Theme.MENU_BORDER);
                Ui.clipped(graphics, font, label().toUpperCase(Locale.ROOT), x + 5, y + (height - 8) / 2, width - 10,
                        this.warning.getAsBoolean() ? Theme.WARNING : hovered ? Theme.TEXT_BRIGHT : Theme.TEXT);
            }
            case TASK -> {
                graphics.fill(x, y, x + width, y + height, hovered ? Theme.MENU_CONTROL : Theme.MENU_PANEL);
                graphics.outline(x, y, width, height, isFocused() ? Theme.FOCUS
                        : hovered ? Theme.MENU_ACCENT : Theme.MENU_BORDER);
                if (hovered) {
                    graphics.fill(x, y, x + 2, y + height, Theme.MENU_ACCENT);
                }
                int pad = width < 72 ? 4 : 8;
                if (height >= 30) {
                    graphics.text(font, fit(font, width - pad * 2), x + pad, y + 6, Theme.TEXT_BRIGHT, true);
                    Ui.clipped(graphics, font, this.detail.get().getString(), x + pad, y + 18,
                            width - pad * 2, Theme.TEXT_DIM);
                } else {
                    graphics.text(font, fit(font, width - pad * 2), x + pad, textY, Theme.TEXT_BRIGHT, true);
                }
            }
            case TOGGLE -> {
                boolean unavailable = !this.active && this.unavailableBadge != null;
                Component badge = unavailable ? this.unavailableBadge : Component.translatable(on ? "options.on" : "options.off");
                int minSwitch = Math.max(30, font.width(badge) + 10);
                int switchWidth = Math.min(44, Math.max(minSwitch, Math.min(44, width / 3)));
                if (switchWidth > width - 20) {
                    switchWidth = Math.max(22, width / 2);
                }
                if (this.compactBadge) {
                    switchWidth = Math.min(switchWidth, 18);
                }
                int switchX = x + width - switchWidth;
                graphics.fill(x, y, switchX, y + height, hovered ? Theme.MENU_HOVER : Theme.MENU_PANEL);
                graphics.outline(x, y, width, height, this.active && isFocused() ? Theme.FOCUS
                        : hovered ? Theme.BORDER_STRONG : Theme.MENU_BORDER);
                if (this.active && on) {
                    graphics.fill(x + 1, y + 1, x + 3, y + height - 1, Theme.TOGGLE_ON_BORDER);
                }
                int labelColor = !this.active ? Theme.TEXT_DISABLED : on ? Theme.TEXT_BRIGHT : Theme.TEXT;
                if (this.toggleLines == null || this.toggleLines.size() <= 1) {
                    graphics.text(font, fit(font, switchX - x - 10), x + 6, textY, labelColor, false);
                } else {
                    int lines = Math.min(3, this.toggleLines.size());
                    int labelTop = y + (height - lines * 9) / 2;
                    for (int i = 0; i < lines; i++) {
                        graphics.text(font, this.toggleLines.get(i), x + 6, labelTop + i * 9, labelColor, false);
                    }
                }
                int badgeFill = !this.active ? Theme.MENU_PANEL
                        : on ? Theme.TOGGLE_ON_BG : hovered ? Theme.MENU_CONTROL : Theme.TOGGLE_OFF_BG;
                int badgeBorder = !this.active ? Theme.MENU_BORDER
                        : on ? Theme.TOGGLE_ON_BORDER : hovered ? Theme.BORDER_STRONG : Theme.TOGGLE_OFF_BORDER;
                graphics.fill(switchX, y, x + width, y + height, badgeFill);
                graphics.outline(switchX, y, switchWidth, height, badgeBorder);
                String badgeText = font.width(badge) + 2 <= switchWidth ? badge.getString() : on && !unavailable ? "+" : "-";
                graphics.text(font, badgeText, switchX + (switchWidth - font.width(badgeText)) / 2, textY,
                        !this.active ? Theme.TEXT_DISABLED : on ? Theme.SUCCESS : Theme.TEXT_DIM, on && this.active);
            }
            default -> {
                boolean marked = on && this.style == Style.SECONDARY;
                boolean primary = this.active && this.style == Style.PRIMARY;
                boolean danger = this.active && this.style == Style.DANGER;
                surface(graphics, x, y, width, height, hovered, primary, marked, danger);
                int color = !this.active ? Theme.TEXT_DISABLED
                        : primary ? Theme.MENU_ACCENT_INK : danger ? Theme.DANGER
                        : this.warning.getAsBoolean() ? Theme.WARNING : Theme.TEXT_BRIGHT;
                centered(graphics, font, x, width, textY, color);
                if (marked) {
                    graphics.fill(x + 1, y + height - 2, x + width - 1, y + height - 1, Theme.MENU_ACCENT);
                }
            }
        }
    }

    static void drawNavGroup(GuiGraphicsExtractor graphics, Font font, String name, int x, int y, int width, int height,
            boolean hovered, boolean warning) {
        Ui.clipped(graphics, font, name.toUpperCase(Locale.ROOT), x + 4, y + (height - 8) / 2, width - 8,
                warning ? Theme.WARNING : Theme.TEXT_DIM);
        graphics.fill(x + 4, y + height - 1, x + width - 4, y + height, Theme.DIVIDER);
    }

    private void surface(GuiGraphicsExtractor graphics, int x, int y, int width, int height, boolean hovered,
            boolean primary, boolean marked, boolean danger) {
        int fill = !this.active ? Theme.MENU_PANEL
                : primary ? hovered ? Theme.MENU_ACCENT_HOVER : Theme.MENU_ACCENT
                : danger ? hovered ? Theme.DANGER_DARK : Theme.MENU_CONTROL
                : marked ? hovered ? Theme.MENU_HOVER : Theme.MENU_ACCENT_FILL
                : hovered ? Theme.MENU_HOVER : Theme.MENU_CONTROL;
        int border = this.active && isFocused() ? Theme.FOCUS
                : primary ? Theme.MENU_ACCENT_HOVER
                : danger ? hovered ? Theme.DANGER : Theme.alpha(Theme.DANGER, 0x80)
                : marked ? Theme.MENU_ACCENT
                : hovered ? Theme.BORDER_STRONG : Theme.MENU_BORDER;
        graphics.fill(x, y, x + width, y + height, fill);
        graphics.outline(x, y, width, height, border);
    }

    private void centered(GuiGraphicsExtractor graphics, Font font, int x, int width, int y, int color) {
        String shown = fit(font, width - (width <= 16 ? 2 : 8));
        graphics.text(font, shown, x + (width - font.width(shown)) / 2, y, color, color != Theme.MENU_ACCENT_INK);
    }

    private String label() {
        Component message = this.displayLabel != null ? this.displayLabel : getMessage();
        return this.label.stale(message) ? this.label.set(message.getString()) : this.label.text();
    }

    private String fit(Font font, int width) {
        String text = label();
        return this.fitted.stale(text, width, 0L, 0L) ? this.fitted.set(Ui.fit(font, text, width)) : this.fitted.text();
    }

    @Override
    public void setWidth(int width) {
        super.setWidth(width);
        if (this.style != null) {
            updateTooltip();
        }
    }

    @Override
    public void setMessage(Component message) {
        super.setMessage(message);
        if (this.style != null) {
            updateTooltip();
        }
    }

    @Override
    protected void updateWidgetNarration(NarrationElementOutput output) {
        defaultButtonNarrationText(output);
        if (this.style == Style.TOGGLE) {
            output.add(NarratedElementType.HINT, Component.translatable(this.state.getAsBoolean()
                    ? "litematicaplus.state.on" : "litematicaplus.state.off"));
        } else if (this.style == Style.TASK) {
            output.add(NarratedElementType.HINT, this.detail.get());
        }
    }
}
