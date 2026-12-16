package org.lts.litematicaplus.gui;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.lts.litematicaplus.NewPlayerHint;

final class NewPlayerGuideScreen extends Screen {
    private final HubScreen parent;
    private int left;
    private int top;
    private int panelWidth;
    private int rowHeight;

    NewPlayerGuideScreen(HubScreen parent) {
        super(tr("title"));
        this.parent = parent;
    }

    @Override
    protected void init() {
        this.panelWidth = Math.min(356, this.width - 24);
        this.left = (this.width - this.panelWidth) / 2;
        this.rowHeight = Math.clamp((this.height - 65) / 2, 44, 58);
        this.top = Math.max(10, (this.height - this.rowHeight * 2 - 60) / 2);
        int actionX = this.left + 10;
        int tileY = this.top + 34;
        addRenderableWidget(FlatButton.primary(actionX, tileY + this.rowHeight - 24,
                buttonWidth(tr("open_file")), tr("open_file"), button -> jump(HubScreen.Tab.SCHEMATICS))
                .withHint(tr("load_body")));
        addRenderableWidget(FlatButton.secondary(actionX, tileY + 2 * this.rowHeight - 24,
                buttonWidth(tr("open_capture")), tr("open_capture"), button -> jump(HubScreen.Tab.AREA))
                .withHint(tr("capture_body")));
        Component back = tr("back");
        int width = buttonWidth(back);
        addRenderableWidget(FlatButton.secondary(this.left + this.panelWidth - width - 8,
                tileY + 2 * this.rowHeight + 4, width, back, button -> onClose()));
    }

    private int buttonWidth(Component text) {
        return Math.min(this.panelWidth - 20, this.font.width(text) + 18);
    }

    private void jump(HubScreen.Tab tab) {
        this.parent.switchTab(tab);
        this.minecraft.gui.setScreen(this.parent);
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics) {
        int mouseX = graphics.mouseX();
        int mouseY = graphics.mouseY();
        float delta = graphics.partialTicks();
        graphics.fill(0, 0, this.width, this.height, Theme.MENU_BACKGROUND);
        int bottom = this.top + 2 * this.rowHeight + 62;
        graphics.fill(this.left, this.top, this.left + this.panelWidth, bottom, Theme.MENU_PANEL);
        graphics.outline(this.left, this.top, this.panelWidth, bottom - this.top, Theme.MENU_BORDER);
        graphics.text(this.font, this.title, this.left + 10, this.top + 8, Theme.TEXT_BRIGHT, true);
        Component key = NewPlayerHint.menuBinding();
        Component binding = key == null ? tr("binding_unbound") : tr("binding", key);
        Ui.clipped(graphics, this.font, binding.getString(), this.left + 10, this.top + 21,
                this.panelWidth - 20, Theme.TEXT_DIM);
        drawStep(graphics, this.top + 34, tr("load_title"), tr("load_body"), mouseX, mouseY);
        drawStep(graphics, this.top + 34 + this.rowHeight, tr("capture_title"), tr("capture_body"), mouseX, mouseY);
        super.extractRenderState(graphics);
    }

    private void drawStep(GuiGraphicsExtractor graphics, int y, Component title, Component body, int mouseX, int mouseY) {
        graphics.fill(this.left + 6, y, this.left + this.panelWidth - 6, y + this.rowHeight - 2, Theme.MENU_CONTROL);
        graphics.text(this.font, title, this.left + 10, y + 4, Theme.TEXT_BRIGHT, true);
        Ui.wrapped(graphics, this.font, body, this.left + 10, y + 16,
                this.panelWidth - 20, this.rowHeight >= 55 ? 2 : 1, Theme.TEXT_DIM, mouseX, mouseY);
    }

    @Override
    public void onClose() {
        this.minecraft.gui.setScreen(this.parent);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    private static Component tr(String key, Object... args) {
        return Component.translatable("litematicaplus.guide." + key, args);
    }
}
