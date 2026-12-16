package org.lts.litematicaplus.gui;

import com.mojang.blaze3d.platform.InputConstants;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.narration.NarratedElementType;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;

public final class ListPanel<T> extends AbstractWidget {
    private static final int SCROLLBAR_WIDTH = 6;
    private static final int SCROLLBAR_GUTTER = 8;

    @FunctionalInterface
    public interface RowRenderer<T> {
        void render(GuiGraphicsExtractor graphics, Font font, T item, int x, int y, int width, int height,
                boolean selected, boolean hovered);
    }

    private final int rowHeight;
    private final RowRenderer<T> renderer;
    private List<T> items = List.of();
    private int selected = -1;
    private int scroll;
    private int columns = 1;
    private boolean draggingBar;
    private double grabOffset;
    private Consumer<T> onSelect = item -> { };
    private Consumer<T> onActivate = item -> { };
    private Consumer<T> onPress;
    private Predicate<T> singleClick = item -> false;
    private Function<T, String> describer;
    private Component emptyTitle = Component.empty();
    private Component emptyHint = Component.empty();

    public ListPanel(int x, int y, int width, int height, int rowHeight, Component narration, RowRenderer<T> renderer) {
        super(x, y, width, height, narration);
        this.rowHeight = rowHeight;
        this.renderer = renderer;
    }

    public ListPanel<T> columns(int count) {
        this.columns = Math.max(1, count);
        clampScroll();
        return this;
    }

    public ListPanel<T> onSelect(Consumer<T> listener) {
        this.onSelect = listener;
        return this;
    }

    public ListPanel<T> onActivate(Consumer<T> listener) {
        this.onActivate = listener;
        return this;
    }

    ListPanel<T> activateOnClick(Predicate<T> predicate) {
        this.singleClick = predicate;
        return this;
    }

    public ListPanel<T> onPress(Consumer<T> listener) {
        this.onPress = listener;
        return this;
    }

    public ListPanel<T> describe(Function<T, String> function) {
        this.describer = function;
        return this;
    }

    public ListPanel<T> empty(Component title, Component hint) {
        this.emptyTitle = title;
        this.emptyHint = hint;
        return this;
    }

    public void setItems(List<T> next) {
        this.items = next == null ? List.of() : next;
        if (this.selected >= this.items.size()) {
            this.selected = this.items.size() - 1;
        }
        clampScroll();
    }

    public List<T> items() {
        return this.items;
    }

    List<T> visibleItems() {
        if (getHeight() <= 2) {
            return List.of();
        }
        int first = Math.min(this.items.size(), this.scroll / this.rowHeight * this.columns);
        int last = Math.min(this.items.size(),
                ((this.scroll + Math.max(0, getHeight() - 3)) / this.rowHeight + 1) * this.columns);
        return this.items.subList(first, last);
    }

    public T selectedItem() {
        return this.selected >= 0 && this.selected < this.items.size() ? this.items.get(this.selected) : null;
    }

    public int selectedIndex() {
        return this.selected;
    }

    public void select(int index) {
        if (index >= -1 && index < this.items.size()) {
            this.selected = index;
            ensureVisible();
        }
    }

    public void selectItem(T item) {
        select(item == null ? -1 : this.items.indexOf(item));
    }

    public int scroll() {
        return this.scroll;
    }

    public void setScroll(int value) {
        this.scroll = value;
        clampScroll();
    }

    public int maxScroll() {
        return Math.max(0, ((this.items.size() + this.columns - 1) / this.columns) * this.rowHeight
                - Math.max(0, getHeight() - 2));
    }

    private void clampScroll() {
        this.scroll = Math.max(0, Math.min(this.scroll, maxScroll()));
    }

    private void ensureVisible() {
        if (this.selected < 0) {
            return;
        }
        int top = (this.selected / this.columns) * this.rowHeight;
        int bottom = top + this.rowHeight;
        int view = Math.max(1, getHeight() - 2);
        if (top < this.scroll || this.rowHeight > view) {
            this.scroll = top;
        } else if (bottom > this.scroll + view) {
            this.scroll = bottom - view;
        }
        clampScroll();
    }

    static int thumbHeight(int view, int max) {
        if (view < 2 || max <= 0) {
            return Math.max(0, view);
        }
        int proportional = (int) ((long) view * view / ((long) view + max));
        return Math.max(Math.min(18, view / 2), proportional);
    }

    private void scrollToMouse(double mouseY) {
        int max = maxScroll();
        if (max <= 0) {
            return;
        }
        int innerHeight = Math.max(1, getHeight() - 2);
        int thumb = thumbHeight(innerHeight, max);
        double ratio = (mouseY - getY() - 1 - this.grabOffset) / Math.max(1.0, innerHeight - thumb);
        this.scroll = (int) Math.round(ratio * max);
        clampScroll();
    }

    @Override
    protected void extractWidgetRenderState(GuiGraphicsExtractor graphics) {
        int mouseX = graphics.mouseX();
        int mouseY = graphics.mouseY();
        float delta = graphics.partialTicks();
        Font font = Minecraft.getInstance().font;
        int x = getX();
        int y = getY();
        int width = getWidth();
        int height = getHeight();
        if (width <= 2 || height <= 2) {
            return;
        }
        graphics.fill(x, y, x + width, y + height, Theme.MENU_PANEL);
        graphics.outline(x, y, width, height, isFocused() ? Theme.FOCUS : Theme.MENU_BORDER);
        if (this.items.isEmpty()) {
            Ui.emptyMessage(graphics, font, x, y, width, height, this.emptyTitle, this.emptyHint, mouseX, mouseY);
            return;
        }
        clampScroll();
        int innerX = x + 1;
        int innerY = y + 1;
        int innerWidth = contentWidth();
        int innerHeight = height - 2;
        graphics.enableScissor(innerX, innerY, x + width - 1, innerY + innerHeight);
        int first = (this.scroll / this.rowHeight) * this.columns;
        int last = Math.min(this.items.size(), ((this.scroll + innerHeight - 1) / this.rowHeight + 1) * this.columns);
        for (int index = first; index < last; index++) {
            int col = index % this.columns;
            int cellX = innerX + innerWidth * col / this.columns;
            int cellWidth = innerX + innerWidth * (col + 1) / this.columns - cellX;
            int rowY = innerY + index / this.columns * this.rowHeight - this.scroll;
            boolean hovered = !this.draggingBar && mouseX >= cellX && mouseX < cellX + cellWidth
                    && mouseY >= Math.max(rowY, innerY) && mouseY < Math.min(rowY + this.rowHeight, innerY + innerHeight);
            boolean isSelected = index == this.selected;
            if (this.columns == 1) {
                if (isSelected) {
                    graphics.fill(cellX, rowY, cellX + cellWidth, rowY + this.rowHeight, Theme.SURFACE_SELECTED);
                    graphics.fill(cellX, rowY, cellX + 2, rowY + this.rowHeight, Theme.MENU_ACCENT);
                } else if (hovered) {
                    graphics.fill(cellX, rowY, cellX + cellWidth, rowY + this.rowHeight, Theme.SURFACE_HOVER);
                }
            }
            this.renderer.render(graphics, font, this.items.get(index), cellX, rowY, cellWidth, this.rowHeight,
                    isSelected, hovered);
        }
        graphics.disableScissor();
        int max = maxScroll();
        if (max > 0) {
            int trackX = x + width - SCROLLBAR_WIDTH - 1;
            graphics.fill(trackX, innerY, trackX + SCROLLBAR_WIDTH, innerY + innerHeight, Theme.TRACK);
            int thumb = thumbHeight(innerHeight, max);
            int thumbY = innerY + Math.round((float) this.scroll / max * (innerHeight - thumb));
            boolean barHot = this.draggingBar || mouseX >= trackX - 2 && mouseX < x + width && mouseY >= innerY
                    && mouseY < innerY + innerHeight;
            graphics.fill(trackX + 1, thumbY, trackX + SCROLLBAR_WIDTH - 1, thumbY + thumb,
                    barHot ? Theme.MENU_ACCENT : Theme.BORDER_STRONG);
        }
    }

    private int contentWidth() {
        return getWidth() - 2 - (maxScroll() > 0 ? SCROLLBAR_GUTTER : 0);
    }

    @Override
    public void onClick(MouseButtonEvent event, boolean doubleClick) {
        int max = maxScroll();
        int width = contentWidth();
        int offset = (int) Math.floor(event.x() - getX() - 1);
        this.draggingBar = false;
        double y = event.y() - getY() - 1;
        int view = getHeight() - 2;
        if (y < 0 || y >= view || offset < 0 || offset >= getWidth() - 2) {
            return;
        }
        if (max > 0 && offset >= width) {
            int thumb = thumbHeight(view, max);
            double thumbTop = (double) this.scroll / max * (view - thumb);
            this.draggingBar = true;
            if (y >= Math.round(thumbTop) && y < Math.round(thumbTop) + thumb) {
                this.grabOffset = y - thumbTop;
            } else {
                this.grabOffset = thumb / 2.0;
                scrollToMouse(event.y());
            }
            return;
        }
        int row = (int) ((event.y() - getY() - 1 + this.scroll) / this.rowHeight);
        int index = row * this.columns + ((offset + 1) * this.columns - 1) / width;
        if (index < 0 || index >= this.items.size()) {
            return;
        }
        boolean same = index == this.selected;
        this.selected = index;
        T item = this.items.get(index);
        this.onSelect.accept(item);
        if (this.onPress != null) {
            this.onPress.accept(item);
        } else if (doubleClick && same || this.singleClick.test(item)) {
            this.onActivate.accept(item);
        }
    }

    @Override
    protected void onDrag(MouseButtonEvent event, double dx, double dy) {
        if (this.draggingBar) {
            scrollToMouse(event.y());
        }
    }

    @Override
    public void onRelease(MouseButtonEvent event) {
        this.draggingBar = false;
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (!isActive() || scrollY == 0.0 || maxScroll() == 0 || !isMouseOver(mouseX, mouseY)) {
            return false;
        }
        this.scroll -= (int) Math.round(scrollY * this.rowHeight * 2);
        clampScroll();
        return true;
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        if (!isActive() || !isFocused() || this.items.isEmpty()) {
            return false;
        }
        int page = Math.max(1, (getHeight() - 2) / this.rowHeight - 1);
        int key = event.key();
        int next = this.selected;
        if (key == InputConstants.KEY_UP) {
            next = Math.max(0, this.selected - this.columns);
        } else if (key == InputConstants.KEY_DOWN) {
            next = Math.min(this.items.size() - 1, this.selected < 0 ? 0 : this.selected + this.columns);
        } else if (this.columns > 1 && key == InputConstants.KEY_LEFT) {
            next = Math.max(0, this.selected - 1);
        } else if (this.columns > 1 && key == InputConstants.KEY_RIGHT) {
            next = Math.min(this.items.size() - 1, this.selected + 1);
        } else if (key == InputConstants.KEY_PAGEUP) {
            next = Math.max(0, this.selected - page * this.columns);
        } else if (key == InputConstants.KEY_PAGEDOWN) {
            next = Math.min(this.items.size() - 1, Math.max(0, this.selected) + page * this.columns);
        } else if (key == InputConstants.KEY_HOME) {
            next = 0;
        } else if (key == InputConstants.KEY_END) {
            next = this.items.size() - 1;
        } else if (key == InputConstants.KEY_RETURN || key == InputConstants.KEY_NUMPADENTER
                || key == InputConstants.KEY_SPACE && this.onPress != null) {
            T item = selectedItem();
            if (item != null) {
                if (this.onPress != null) {
                    this.onPress.accept(item);
                } else {
                    this.onActivate.accept(item);
                }
                return true;
            }
            return false;
        } else {
            return false;
        }
        boolean changed = next != this.selected;
        select(next);
        if (changed) {
            this.onSelect.accept(this.items.get(next));
        }
        return true;
    }

    @Override
    protected void updateWidgetNarration(NarrationElementOutput output) {
        output.add(NarratedElementType.TITLE, getMessage());
        T item = selectedItem();
        if (item != null) {
            output.add(NarratedElementType.POSITION, Component.translatable("narrator.position.list",
                    this.selected + 1, this.items.size()));
            if (this.describer != null) {
                output.add(NarratedElementType.HINT, Component.literal(this.describer.apply(item)));
            }
        }
    }
}
