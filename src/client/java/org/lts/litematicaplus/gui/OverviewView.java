package org.lts.litematicaplus.gui;

import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import java.util.function.Predicate;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.network.chat.Component;
import org.lts.litematicaplus.LitematicaPlusConfig;
import org.lts.litematicaplus.engine.GhostEngine;
import org.lts.litematicaplus.engine.PlacementRuntime;
import org.lts.litematicaplus.placement.PlacementManager;
import org.lts.litematicaplus.placement.SchematicPlacement;
import org.lts.litematicaplus.preview.PreviewService;
import org.lts.litematicaplus.schematic.Schematic;
import org.lts.litematicaplus.tool.ToolController;
import org.lts.litematicaplus.verify.MismatchType;
import org.lts.litematicaplus.world.LayerRange;

final class OverviewView extends TabView {
    private static final List<HubScreen.Tab> TASKS = List.of(HubScreen.Tab.LAYERS, HubScreen.Tab.MATERIALS, HubScreen.Tab.VERIFIER);
    private static final int CARD_PADDING = 10;

    private record ToggleSpec(String option, Predicate<LitematicaPlusConfig> getter, Consumer<LitematicaPlusConfig> flip) {
    }

    private static final List<ToggleSpec> QUICK_TOGGLES = List.of(
            new ToggleSpec("render_enabled", c -> c.renderEnabled, c -> c.renderEnabled = !c.renderEnabled),
            new ToggleSpec("easy_place", c -> c.easyPlaceEnabled, c -> c.easyPlaceEnabled = !c.easyPlaceEnabled),
            new ToggleSpec("easy_place_hold", c -> c.easyPlaceHold, c -> c.easyPlaceHold = !c.easyPlaceHold),
            new ToggleSpec("render_overlay", c -> c.renderOverlay, c -> c.renderOverlay = !c.renderOverlay),
            new ToggleSpec("excavation_guard", c -> c.excavationGuard, c -> c.excavationGuard = !c.excavationGuard),
            new ToggleSpec("auto_tool_switch", c -> c.autoToolSwitch, c -> c.autoToolSwitch = !c.autoToolSwitch));

    private int cardHeight;
    private int cardTextWidth;
    private int togglesTop;
    private int togglesHeight;
    private int quickBarTop;
    private SchematicPlacement placement;
    private Schematic previewed;
    private PreviewWidget preview;
    private final TextMemo progressText = new TextMemo();

    OverviewView(HubScreen screen) {
        super(screen);
    }

    @Override
    Component summary() {
        return tr("litematicaplus.overview.summary", PlacementManager.get().placements().size());
    }

    @Override
    void init() {
        this.placement = PlacementManager.get().selected();
        this.cardHeight = this.height >= 230 ? 96 : 68;
        boolean withPreview = this.placement != null && this.width >= 276 && PreviewService.enabled();
        int previewWidth = withPreview ? Math.min(180, this.width / 3) : 0;
        this.cardTextWidth = this.width - 2 * CARD_PADDING - previewWidth;
        this.preview = withPreview
                ? add(new PreviewWidget(this.left + this.width - previewWidth, this.top + 1,
                        previewWidth - 1, this.cardHeight - 2, null, this.placement.name()))
                : null;
        this.previewed = null;
        updatePreview();
        int x = this.left + CARD_PADDING;
        int buttonY = this.top + this.cardHeight - Theme.CONTROL_HEIGHT - 6;
        if (this.placement == null) {
            Component label = tr("litematicaplus.overview.browse");
            add(FlatButton.primary(x, buttonY, Math.min(this.cardTextWidth, this.font.width(label) + 18), label,
                    button -> this.screen.switchTab(HubScreen.Tab.SCHEMATICS)));
        } else {
            Component manage = tr("litematicaplus.overview.manage");
            int manageW = Math.min(this.cardTextWidth, this.font.width(manage) + 18);
            add(FlatButton.primary(x, buttonY, manageW, manage,
                    button -> this.minecraft.gui.setScreen(new PlacementEditorScreen(this.screen, this.placement))));
            Component browse = tr("litematicaplus.overview.browse");
            int browseW = this.font.width(browse) + 16;
            if (manageW + Theme.GAP + browseW <= this.cardTextWidth) {
                add(FlatButton.secondary(x + manageW + Theme.GAP, buttonY, browseW, browse,
                        button -> this.screen.switchTab(HubScreen.Tab.SCHEMATICS)));
            }
        }
        int taskHeight = this.height >= 200 ? 30 : Theme.CONTROL_HEIGHT;
        int taskTop = this.top + this.cardHeight + Theme.GAP;
        int taskWidth = (this.width - Theme.GAP * (TASKS.size() - 1)) / TASKS.size();
        for (int i = 0; i < TASKS.size(); i++) {
            HubScreen.Tab tab = TASKS.get(i);
            int taskX = this.left + i * (taskWidth + Theme.GAP);
            int width = i == TASKS.size() - 1 ? this.left + this.width - taskX : taskWidth;
            add(new FlatButton(taskX, taskTop, width, taskHeight, tab.title(), FlatButton.Style.TASK,
                    button -> this.screen.switchTab(tab)).withDetail(() -> taskDetail(tab)));
        }
        this.togglesTop = taskTop + taskHeight + Theme.GAP;
        int bottom = this.top + this.height;
        int innerWidth = this.width - 2 * CARD_PADDING;
        int columns = innerWidth >= 420 ? 3 : innerWidth >= 240 ? 2 : 1;
        int rowPitch = Theme.CONTROL_HEIGHT + 4;
        int toggleStart = this.togglesTop + 17;
        int reserveBar = this.height >= 240 ? Theme.CONTROL_HEIGHT + 24 : 0;
        int availableForToggles = Math.max(Theme.CONTROL_HEIGHT, bottom - toggleStart - 6 - reserveBar);
        int maxRows = Math.max(1, (availableForToggles + 4) / rowPitch);
        int totalRows = (QUICK_TOGGLES.size() + columns - 1) / columns;
        int rowsToShow = Math.min(totalRows, maxRows);
        int cellWidth = (innerWidth - Theme.GAP * (columns - 1)) / columns;
        int count = Math.min(QUICK_TOGGLES.size(), rowsToShow * columns);
        for (int i = 0; i < count; i++) {
            ToggleSpec spec = QUICK_TOGGLES.get(i);
            int col = i % columns;
            int row = i / columns;
            int tx = x + col * (cellWidth + Theme.GAP);
            int tw = col == columns - 1 ? x + innerWidth - tx : cellWidth;
            int ty = toggleStart + row * rowPitch;
            if (ty + Theme.CONTROL_HEIGHT <= bottom - 4) {
                toggle(tx, ty, tw, spec.option(), spec.getter(), spec.flip());
            }
        }
        this.togglesHeight = Math.min(bottom - this.togglesTop, 17 + rowsToShow * rowPitch + 2);
        this.quickBarTop = 0;
        int barPanelTop = this.togglesTop + this.togglesHeight + Theme.GAP;
        int barPanelHeight = 17 + Theme.CONTROL_HEIGHT + 6;
        if (barPanelTop + barPanelHeight <= bottom) {
            this.quickBarTop = barPanelTop;
            addQuickControls(x, barPanelTop + 17, innerWidth);
        }
    }

    private void addQuickControls(int x, int y, int width) {
        LayerRange layer = GhostEngine.get().layer();
        int stepWidth = 22;
        int modeWidth = Math.max(84, (width - stepWidth * 2 - Theme.GAP * 3) / 2);
        int toolWidth = width - modeWidth - stepWidth * 2 - Theme.GAP * 3;
        add(FlatButton.secondary(x, y, modeWidth, tr("litematicaplus.layer.mode_button",
                tr("litematicaplus.layer.mode." + layer.mode().name().toLowerCase(Locale.ROOT))), button -> {
                    ToolController.get().cycleLayerMode(this.minecraft);
                    this.screen.refresh();
                }));
        int minusX = x + modeWidth + Theme.GAP;
        add(hint(FlatButton.secondary(minusX, y, stepWidth, Component.literal("-"), button -> {
            ToolController.get().shiftLayer(this.minecraft, -1);
            this.screen.refresh();
        }), "key.litematicaplus.layer_down"));
        int plusX = minusX + stepWidth + Theme.GAP;
        add(hint(FlatButton.secondary(plusX, y, stepWidth, Component.literal("+"), button -> {
            ToolController.get().shiftLayer(this.minecraft, 1);
            this.screen.refresh();
        }), "key.litematicaplus.layer_up"));
        int toolX = plusX + stepWidth + Theme.GAP;
        add(hint(FlatButton.secondary(toolX, y, toolWidth,
                tr("litematicaplus.overview.tool_mode", tr(ToolController.get().mode().translationKey())), button -> {
                    ToolController.get().cycleMode(!button.shiftHeld());
                    this.screen.refresh();
                }), "litematicaplus.overview.tool_mode.tip"));
    }

    private void toggle(int x, int y, int width, String option, Predicate<LitematicaPlusConfig> getter,
            Consumer<LitematicaPlusConfig> flip) {
        boolean hold = option.equals("easy_place_hold");
        Component label = tr("litematicaplus.option." + option);
        FlatButton control = add(FlatButton.toggle(x, y, width, label,
                () -> getter.test(LitematicaPlusConfig.current()), button -> {
                    LitematicaPlusConfig config = LitematicaPlusConfig.currentCopy();
                    if (hold && !config.easyPlaceEnabled) {
                        return;
                    }
                    flip.accept(config);
                    LitematicaPlusConfig.save(config);
                    if (option.equals("easy_place")) {
                        this.screen.refresh();
                    }
                }));
        if (this.font.width(label) + 54 > width) {
            control.withDisplayLabel(tr("litematicaplus.compact.overview." + option)).withCompactBadge();
        }
        if (hold) {
            if (LitematicaPlusConfig.current().easyPlaceEnabled) {
                control.withHint(tr("litematicaplus.option.easy_place_hold.tip"));
            } else {
                control.active = false;
                control.withUnavailableBadge(Component.literal("\u2014")).withHint(tr("litematicaplus.option.easy_place_hold.paused"));
            }
        }
    }

    @Override
    void tick() {
        if (this.placement != PlacementManager.get().selected()) {
            this.screen.refresh();
            return;
        }
        updatePreview();
    }

    private void updatePreview() {
        if (this.preview == null) {
            return;
        }
        Schematic loaded = this.placement.schematic();
        if (loaded != this.previewed) {
            this.previewed = loaded;
            this.preview.setSource(loaded == null ? null
                    : PreviewService.Source.loaded(this.placement.id().toString(), loaded), this.placement.name());
        }
    }

    private PlacementRuntime runtime() {
        return this.placement == null || !this.placement.enabled() ? null : GhostEngine.get().runtime(this.placement.id());
    }

    private Component taskDetail(HubScreen.Tab tab) {
        if (tab == HubScreen.Tab.LAYERS) {
            LayerRange layer = GhostEngine.get().layer();
            return switch (layer.mode()) {
                case ALL -> tr("litematicaplus.layer.mode.all");
                case SINGLE -> tr("litematicaplus.overview.layer_position", layer.axis().getName().toUpperCase(Locale.ROOT),
                        layer.single());
                default -> tr("litematicaplus.layer.mode." + layer.mode().name().toLowerCase(Locale.ROOT));
            };
        }
        PlacementRuntime runtime = runtime();
        if (runtime == null || runtime.volume() == null) {
            return tr(tab == HubScreen.Tab.MATERIALS ? "litematicaplus.overview.materials_hint" : "litematicaplus.overview.verify_hint");
        }
        if (tab == HubScreen.Tab.MATERIALS) {
            return tr("litematicaplus.overview.missing_blocks", runtime.count(MismatchType.MISSING));
        }
        long problems = runtime.count(MismatchType.WRONG_BLOCK) + runtime.count(MismatchType.WRONG_STATE)
                + runtime.count(MismatchType.WRONG_DATA) + runtime.count(MismatchType.EXTRA);
        return tr("litematicaplus.overview.issues", problems);
    }

    @Override
    void extract(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
        panel(graphics, this.top, this.cardHeight);
        int x = this.left + CARD_PADDING;
        if (this.placement == null) {
            Ui.clipped(graphics, this.font, tr("litematicaplus.overview.empty_title").getString(), x, this.top + 8,
                    this.cardTextWidth, Theme.TEXT_BRIGHT);
            Ui.wrapped(graphics, this.font, tr("litematicaplus.overview.empty_hint"), x, this.top + 20,
                    this.cardTextWidth, 2, Theme.TEXT_DIM, mouseX, mouseY);
        } else {
            drawPlacement(graphics, x, mouseX, mouseY);
        }
        panel(graphics, this.togglesTop, this.togglesHeight);
        graphics.text(this.font, tr("litematicaplus.overview.during_build"), x, this.togglesTop + 5, Theme.TEXT_BRIGHT, true);
        if (this.quickBarTop > 0) {
            panel(graphics, this.quickBarTop, 17 + Theme.CONTROL_HEIGHT + 6);
            graphics.text(this.font, tr("litematicaplus.overview.layers_and_tool"), x, this.quickBarTop + 5,
                    Theme.TEXT_BRIGHT, true);
        }
    }

    private void panel(GuiGraphicsExtractor graphics, int y, int height) {
        graphics.fill(this.left, y, this.left + this.width, y + height, Theme.MENU_PANEL);
        graphics.outline(this.left, y, this.width, height, Theme.MENU_BORDER);
    }

    private void drawPlacement(GuiGraphicsExtractor graphics, int x, int mouseX, int mouseY) {
        Ui.clipped(graphics, this.font, this.placement.name(), x, this.top + 7, this.cardTextWidth, Theme.MENU_ACCENT);
        Ui.clipped(graphics, this.font, "X " + this.placement.x() + "  Y " + this.placement.y() + "  Z " + this.placement.z(),
                x, this.top + 19, this.cardTextWidth, Theme.TEXT_DIM);
        PlacementRuntime runtime = runtime();
        if (this.placement.loadState() == SchematicPlacement.LoadState.FAILED) {
            Ui.wrapped(graphics, this.font, tr("litematicaplus.placement.failed", this.placement.error()), x,
                    this.top + 30, this.cardTextWidth, this.cardHeight > 70 ? 2 : 1, Theme.DANGER, mouseX, mouseY);
        } else if (runtime == null || runtime.volume() == null) {
            graphics.text(this.font, tr(this.placement.enabled() ? "litematicaplus.hud.loading"
                    : "litematicaplus.hud.disabled"), x, this.top + 31, Theme.TEXT_DIM, false);
        } else {
            double progress = runtime.progress();
            long correct = runtime.count(MismatchType.CORRECT);
            long total = runtime.totalBlocks();
            String text = this.progressText.stale(null, Double.doubleToLongBits(progress), correct, total)
                    ? this.progressText.set(tr("litematicaplus.hud.progress",
                            String.format(Locale.ROOT, "%.1f", progress * 100.0), correct, total).getString())
                    : this.progressText.text();
            Ui.clipped(graphics, this.font, text, x, this.top + 30, this.cardTextWidth, Theme.TEXT);
            Ui.progress(graphics, x, this.top + 41, this.cardTextWidth, 4, progress,
                    progress >= 0.9999 ? Theme.SUCCESS : Theme.MENU_ACCENT);
            if (runtime.scoped() && this.cardHeight > 80) {
                Ui.clipped(graphics, this.font, tr("litematicaplus.hud.scoped").getString(), x, this.top + 50,
                        this.cardTextWidth, Theme.WARNING);
            }
        }
    }
}
