package org.lts.litematicaplus.gui;

import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import org.lts.litematicaplus.LitematicaPlusClient;
import org.lts.litematicaplus.materials.CountParser;
import org.lts.litematicaplus.materials.MaterialReport;
import org.lts.litematicaplus.materials.ResourceProject;
import org.lts.litematicaplus.materials.ResourceProject.Change;
import org.lts.litematicaplus.materials.ResourceProject.Progress;
import org.lts.litematicaplus.materials.ResourceProject.Resource;
import org.lts.litematicaplus.materials.ResourceProjectStore;
import org.lts.litematicaplus.util.Notify;

final class ResourceProjectScreen extends Screen {
    private enum Page {
        RESOURCES, TEAM, HISTORY, ASSIGN
    }

    private static final int MARGIN = 12;
    private static final int STEP = Theme.CONTROL_HEIGHT + 4;
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("MM-dd HH:mm").withZone(ZoneId.systemDefault());

    private final Screen parent;
    private final MaterialReport report;
    private final ResourceProjectStore store;
    private final List<Runnable> controls = new ArrayList<>();
    private ResourceProject project = ResourceProject.empty();
    private Progress progress = this.project.progress(null);
    private Page page = Page.RESOURCES;
    private boolean loading = true;
    private boolean loaded;
    private boolean saving;
    private boolean exporting;
    private boolean hideDone;
    private String query = "";
    private String collectorFilter;
    private String selectedId;
    private String selectedCollector;
    private String assignment;
    private Component status;
    private ListPanel<Resource> resources;
    private EditBox amount;
    private EditBox weight;
    private int resourceScroll;
    private int left;
    private int panelWidth;
    private int footer;
    private int column;
    private int headerY;

    ResourceProjectScreen(Screen parent, String key, MaterialReport report) {
        super(tr("title", report.title()));
        this.parent = parent;
        this.report = report;
        this.store = new ResourceProjectStore(key);
        this.store.load().whenCompleteAsync((data, failure) -> {
            this.loading = false;
            if (failure == null) {
                this.project = data.withMaterials(this.report.rows());
                this.loaded = true;
            } else {
                failed("load_failed", failure);
            }
            if (this.minecraft != null && this.minecraft.gui.screen() == this) {
                rebuildWidgets();
            }
        }, Minecraft.getInstance());
    }

    @Override
    protected void init() {
        this.controls.clear();
        this.resources = null;
        this.panelWidth = Math.min(760, this.width - 2 * MARGIN);
        this.left = (this.width - this.panelWidth) / 2;
        this.footer = this.height - STEP - MARGIN;
        this.column = Math.min(88, this.panelWidth / 5);
        this.progress = this.project.progress(this.collectorFilter);
        int nav = 34;
        List<Component> labels = List.of(tr("resources"), tr("team"), tr("history"), tr("export"),
                Component.translatable("gui.back"));
        int[] edges = navigationEdges(labels);
        navButton(nav, edges, 0, labels.get(0), () -> show(Page.RESOURCES), () -> this.loaded)
                .withState(() -> this.page == Page.RESOURCES);
        navButton(nav, edges, 1, labels.get(1), () -> show(Page.TEAM), () -> this.loaded)
                .withState(() -> this.page == Page.TEAM || this.page == Page.ASSIGN);
        navButton(nav, edges, 2, labels.get(2), () -> show(Page.HISTORY), () -> this.loaded)
                .withState(() -> this.page == Page.HISTORY);
        navButton(nav, edges, 3, labels.get(3), this::export, () -> this.loaded && !this.exporting)
                .withHint(tr("export_hint"));
        navButton(nav, edges, 4, labels.get(4), this::onClose, () -> !this.saving);
        if (this.loaded) {
            int body = nav + STEP;
            switch (this.page) {
                case RESOURCES -> initResources(body);
                case TEAM, ASSIGN -> initTeam(body);
                case HISTORY -> initHistory(body);
            }
        }
        Ui.decorate(children());
        updateControls();
    }

    private int[] navigationEdges(List<Component> labels) {
        int[] widths = labels.stream().mapToInt(label -> this.font.width(label) + 12).toArray();
        int total = Arrays.stream(widths).sum();
        int available = this.panelWidth - Theme.GAP * (labels.size() - 1);
        int[] edges = new int[labels.size() + 1];
        int filled = 0;
        for (int i = 0; i < widths.length; i++) {
            filled += widths[i];
            int position = available >= total ? filled + (available - total) * (i + 1) / widths.length
                    : filled * available / total;
            edges[i + 1] = position + Theme.GAP * (i + 1);
        }
        return edges;
    }

    private FlatButton navButton(int y, int[] edges, int index, Component text, Runnable action, BooleanSupplier enabled) {
        return buttonAt(this.left + edges[index], y, edges[index + 1] - edges[index] - Theme.GAP, text, action, enabled);
    }

    private void initResources(int top) {
        EditBox search = field(top, 0, 3, this.query, tr("search"), 96);
        search.setResponder(value -> {
            this.query = value;
            this.resourceScroll = 0;
            refreshResources();
        });
        button(top, 1, 3, tr("hide_done"), () -> {
            this.hideDone = !this.hideDone;
            refreshResources();
        }, () -> true).withState(() -> this.hideDone);
        button(top, 2, 3, this.collectorFilter == null ? tr("all_collectors") : tr("filter", this.collectorFilter), () -> {
            if (this.collectorFilter == null) {
                show(Page.TEAM);
            } else {
                this.collectorFilter = null;
                show(Page.RESOURCES);
            }
        }, () -> true).withState(() -> this.collectorFilter != null);
        this.headerY = top + STEP;
        this.resources = list(this.headerY + 12, this.footer - STEP - 4, this::renderResource);
        this.resources.empty(tr("no_resources"), tr("no_resources_hint"))
                .describe(resource -> tr("item_progress", resource.name(), resource.collected(), resource.required()).getString())
                .onSelect(resource -> {
                    this.selectedId = resource.id();
                    syncEditor();
                });
        this.amount = field(this.footer - STEP, 0, 5, "", tr("amount"), 24);
        Ui.hint(this.amount, tr("amount_hint"));
        button(this.footer - STEP, 1, 5, Component.literal("+1"), () -> deliver(1L), this::canDeliver);
        button(this.footer - STEP, 2, 5, tr("one_stack"), () -> deliver(selected().stackSize()), this::canDeliver);
        button(this.footer - STEP, 3, 5, tr("rest"), () -> deliver(selected().remaining()), this::canDeliver);
        button(this.footer - STEP, 4, 5, tr("deliver"), this::deliverInput,
                () -> canDeliver() && parseAmount() > 0L);
        button(this.footer, 0, 3, tr("assign"), () -> {
            this.assignment = selected().collector();
            show(Page.ASSIGN);
        }, () -> selected() != null);
        this.weight = field(this.footer, 1, 3, "", tr("weight"), 8);
        Ui.hint(this.weight, tr("weight_hint"));
        button(this.footer, 2, 3, tr("set_weight"), () -> {
            Resource resource = selected();
            save(this.project.weight(resource, parseWeight()));
        }, () -> selected() != null && ResourceProject.validWeight(parseWeight()) && parseWeight() != selected().weight());
        refreshResources();
    }

    private void refreshResources() {
        String needle = this.query.strip();
        List<Resource> shown = this.project.resources().stream()
                .filter(item -> !this.hideDone || item.remaining() > 0L)
                .filter(item -> this.collectorFilter == null || this.collectorFilter.equals(item.collector()))
                .filter(item -> needle.isEmpty() || SettingsView.matches(item.name() + " " + item.id(), needle))
                .sorted(Comparator.comparingLong(Resource::remaining).reversed()
                        .thenComparing(Resource::name, String.CASE_INSENSITIVE_ORDER).thenComparing(Resource::id))
                .toList();
        this.resources.setItems(shown);
        Resource selected = this.project.resource(this.selectedId);
        this.resources.setScroll(this.resourceScroll);
        this.resources.selectItem(selected);
        syncEditor();
    }

    private Resource selected() {
        return this.resources == null ? null : this.resources.selectedItem();
    }

    private void syncEditor() {
        Resource resource = selected();
        this.amount.setValue("");
        this.amount.setEditable(resource != null);
        this.weight.setValue(resource == null ? "" : Double.toString(resource.weight()));
        this.weight.setEditable(resource != null);
        updateControls();
    }

    private boolean canDeliver() {
        Resource resource = selected();
        return resource != null && resource.remaining() > 0L;
    }

    private long parseAmount() {
        Resource resource = selected();
        return resource == null ? CountParser.INVALID : CountParser.parse(this.amount.getValue(), resource.stackSize());
    }

    private double parseWeight() {
        try {
            return Double.parseDouble(this.weight.getValue().strip().replace(',', '.'));
        } catch (NumberFormatException exception) {
            return Double.NaN;
        }
    }

    private void deliverInput() {
        deliver(parseAmount());
    }

    private void deliver(long count) {
        save(this.project.deliver(selected(), count));
    }

    private void initTeam(int top) {
        boolean picking = this.page == Page.ASSIGN;
        List<String> names = new ArrayList<>(this.project.collectors());
        if (picking) {
            names.addFirst("");
        }
        Map<String, Progress> byCollector = new HashMap<>();
        names.forEach(name -> byCollector.put(name, this.project.progress(name)));
        ListPanel<String> team = list(top + STEP, this.footer - 4,
                (graphics, font, name, x, y, width, height, selected, hovered) ->
                        renderCollector(graphics, font, name, byCollector.get(name), x, y, width));
        team.setItems(names);
        team.selectItem(picking ? this.assignment : this.selectedCollector);
        team.empty(tr("no_collectors"), tr("no_collectors_hint")).describe(name -> collector(name).getString());
        if (picking) {
            team.onSelect(name -> this.assignment = name).onActivate(name -> assign(name));
            button(this.footer, 0, 1, tr("confirm_assign"), () -> assign(this.assignment), () -> this.assignment != null);
            return;
        }
        EditBox name = field(this.footer, 0, 4, "", tr("name"), ResourceProject.MAX_NAME);
        team.onSelect(collector -> {
            this.selectedCollector = collector;
            name.setValue(collector);
        });
        team.onActivate(this::filterBy);
        button(top, 0, 2, tr("distribute"), () -> save(this.project.distribute()), this.project::canDistribute);
        button(top, 1, 2, tr("collector_resources"), () -> filterBy(this.selectedCollector),
                () -> this.selectedCollector != null);
        button(this.footer, 1, 4, tr("add"), () -> save(this.project.addCollector(name.getValue().strip())),
                () -> this.project.canAddCollector(name.getValue().strip()));
        button(this.footer, 2, 4, tr("rename"), () -> {
            String next = name.getValue().strip();
            String previous = this.selectedCollector;
            save(this.project.renameCollector(previous, next), () -> {
                if (previous.equals(this.collectorFilter)) {
                    this.collectorFilter = next;
                }
                this.selectedCollector = next;
            });
        }, () -> this.selectedCollector != null && !name.getValue().strip().equals(this.selectedCollector)
                && (name.getValue().strip().equalsIgnoreCase(this.selectedCollector)
                        || this.project.availableName(name.getValue().strip())));
        button(this.footer, 3, 4, tr("remove"), this::confirmRemove, () -> this.selectedCollector != null);
    }

    private void confirmRemove() {
        String name = this.selectedCollector;
        this.minecraft.gui.setScreen(new ConfirmScreen(confirmed -> {
            this.minecraft.gui.setScreen(this);
            if (confirmed) {
                save(this.project.removeCollector(name));
            }
        }, tr("remove_title", name), tr("remove_details")));
    }

    private void assign(String name) {
        Resource resource = this.project.resource(this.selectedId);
        if (this.saving || resource == null) {
            return;
        }
        show(Page.RESOURCES);
        save(this.project.assign(resource, name));
    }

    private void filterBy(String name) {
        this.collectorFilter = name;
        this.query = "";
        this.resourceScroll = 0;
        show(Page.RESOURCES);
    }

    private void initHistory(int top) {
        ListPanel<Change> history = list(top, this.footer - 4, (graphics, font, change, x, y, width, height, selected, hovered) -> {
            int textY = y + (height - 8) / 2;
            String timestamp = TIME.format(Instant.ofEpochMilli(change.time()));
            graphics.text(font, timestamp, x + 6, textY, Theme.TEXT_DIM, false);
            int start = x + font.width(timestamp) + 16;
            Ui.clipped(graphics, font, describe(change).getString(), start, textY, x + width - start - 6, Theme.TEXT);
        });
        history.setItems(this.project.history());
        history.empty(tr("no_history"), Component.empty()).describe(change -> describe(change).getString());
        button(this.footer, 0, 1, tr("undo"), () -> save(this.project.undo()), this.project::canUndo);
    }

    private static Component describe(Change change) {
        return switch (change.action()) {
            case ADDED -> tr("log_added", change.subject());
            case RENAMED -> tr("log_renamed", change.subject(), change.detail());
            case REMOVED -> tr("log_removed", change.subject());
            case ASSIGNED -> tr("log_assigned", change.subject(), collector(change.detail()));
            case DISTRIBUTED -> tr("log_distributed", change.amount());
            case DELIVERED -> tr("log_delivered", change.detail(), change.amount());
            case UNDONE -> tr("log_undone", change.detail(), change.amount());
        };
    }

    private void renderResource(GuiGraphicsExtractor graphics, Font font, Resource item, int x, int y, int width,
            int height, boolean selected, boolean hovered) {
        Identifier id = Identifier.tryParse(item.id());
        if (id != null) {
            BuiltInRegistries.ITEM.getOptional(id).ifPresent(value -> graphics.fakeItem(value.getDefaultInstance(), x + 5, y + 6));
        }
        int right = this.left + this.panelWidth - 12;
        int labelWidth = right - 3 * this.column - x - 28;
        Ui.clipped(graphics, font, item.name(), x + 26, y + 4, labelWidth, Theme.TEXT_BRIGHT);
        Ui.clipped(graphics, font, collector(item.collector()).getString(), x + 26, y + 15, labelWidth, Theme.TEXT_DIM);
        number(graphics, font, item.required(), right - 2 * this.column, y, Theme.TEXT);
        number(graphics, font, item.collected(), right - this.column, y, Theme.TEXT);
        number(graphics, font, item.remaining(), right, y, item.remaining() == 0L ? Theme.SUCCESS : Theme.TEXT_BRIGHT);
    }

    private void number(GuiGraphicsExtractor graphics, Font font, long amount, int right, int y, int color) {
        String digits = Long.toString(amount);
        int available = this.column - 6;
        String text = font.width(digits) <= available ? digits : String.format(Locale.ROOT, "%.2g", (double) amount);
        Ui.right(graphics, font, text, right, y + 9, color);
    }

    private void renderCollector(GuiGraphicsExtractor graphics, Font font, String name, Progress progress,
            int x, int y, int width) {
        Ui.clipped(graphics, font, collector(name).getString(), x + 8, y + 9, width / 2 - 12, Theme.TEXT_BRIGHT);
        Ui.clipped(graphics, font, tr("progress", progress.collected(), progress.required()).getString(),
                x + width / 2, y + 9, width / 2 - 8, Theme.TEXT_DIM);
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics) {
        int mouseX = graphics.mouseX();
        int mouseY = graphics.mouseY();
        float delta = graphics.partialTicks();
        graphics.fill(0, 0, this.width, this.height, Theme.SIDEBAR);
        Ui.clipped(graphics, this.font, this.title.getString(), this.left, 8, this.panelWidth, Theme.TEXT_BRIGHT);
        Component detail = this.saving ? tr("saving") : this.status != null ? this.status
                : this.loading ? tr("loading") : this.page == Page.ASSIGN ? tr("pick_collector")
                : tr("progress", this.progress.collected(), this.progress.required());
        Ui.clipped(graphics, this.font, detail.getString(), this.left, 20, this.panelWidth, Theme.TEXT_DIM);
        if (this.page == Page.RESOURCES && this.loaded) {
            int right = this.left + this.panelWidth - 12;
            Ui.clipped(graphics, this.font, tr("resource").getString(), this.left + 27, this.headerY, this.column * 2, Theme.ACCENT);
            Ui.right(graphics, this.font, tr("required").getString(), right - 2 * this.column, this.headerY, Theme.ACCENT);
            Ui.right(graphics, this.font, tr("collected").getString(), right - this.column, this.headerY, Theme.ACCENT);
            Ui.right(graphics, this.font, tr("remaining").getString(), right, this.headerY, Theme.ACCENT);
        }
        super.extractRenderState(graphics);
    }

    private void show(Page next) {
        this.page = next;
        this.status = null;
        refresh();
    }

    private void refresh() {
        if (this.resources != null) {
            this.resourceScroll = this.resources.scroll();
        }
        rebuildWidgets();
    }

    private void save(ResourceProject next) {
        save(next, () -> { });
    }

    private void save(ResourceProject next, Runnable applied) {
        if (this.saving || this.project == next) {
            return;
        }
        this.saving = true;
        this.status = null;
        updateControls();
        this.store.save(next).whenCompleteAsync((ignored, failure) -> {
            this.saving = false;
            if (failure == null) {
                this.project = next;
                applied.run();
                if (this.selectedCollector != null && !this.project.collectors().contains(this.selectedCollector)) {
                    this.selectedCollector = null;
                }
                if (this.collectorFilter != null && !this.project.collectors().contains(this.collectorFilter)) {
                    this.collectorFilter = null;
                }
                refresh();
            } else {
                failed("save_failed", failure);
                updateControls();
            }
        }, this.minecraft);
    }

    private void export() {
        this.exporting = true;
        this.status = null;
        ResourceProjectStore.export(this.report.title(), this.project).whenCompleteAsync((path, failure) -> {
            this.exporting = false;
            if (failure == null) {
                Path file = path.toAbsolutePath();
                Component link = Component.literal(file.getFileName().toString()).withStyle(style -> style
                        .withUnderlined(true).withColor(ChatFormatting.AQUA).withClickEvent(new ClickEvent.OpenFile(file)));
                this.status = tr("exported", file.getFileName().toString());
                Notify.chat(tr("exported", link));
            } else {
                failed("export_failed", failure);
            }
        }, this.minecraft);
    }

    private void failed(String key, Throwable failure) {
        this.status = tr(key);
        LitematicaPlusClient.LOGGER.warn("Resource project operation failed for {}", this.report.title(), failure);
    }

    private <T> ListPanel<T> list(int y, int bottom, ListPanel.RowRenderer<T> renderer) {
        return addRenderableWidget(new ListPanel<>(this.left, y, this.panelWidth,
                Math.max(2, bottom - y), 26, this.title, renderer));
    }

    private int slot(int index, int slots) {
        return this.left + (this.panelWidth + Theme.GAP) * index / slots;
    }

    private int cell(int index, int slots) {
        return slot(index + 1, slots) - slot(index, slots) - Theme.GAP;
    }

    private FlatButton button(int y, int index, int slots, Component text, Runnable action, BooleanSupplier enabled) {
        return buttonAt(slot(index, slots), y, cell(index, slots), text, action, enabled);
    }

    private FlatButton buttonAt(int x, int y, int width, Component text, Runnable action, BooleanSupplier enabled) {
        Consumer<FlatButton> press = button -> {
            if (!this.saving && enabled.getAsBoolean()) {
                action.run();
            }
        };
        FlatButton button = addRenderableWidget(FlatButton.secondary(x, y, width, text, press));
        this.controls.add(() -> button.active = !this.saving && enabled.getAsBoolean());
        return button;
    }

    private EditBox field(int y, int index, int slots, String value, Component hint, int limit) {
        EditBox field = new InkField(this.font, slot(index, slots), y, cell(index, slots), Theme.CONTROL_HEIGHT, hint);
        field.setMaxLength(limit);
        field.setHint(hint);
        field.setValue(value);
        return addRenderableWidget(field);
    }

    private void updateControls() {
        this.controls.forEach(Runnable::run);
    }

    @Override
    public void tick() {
        updateControls();
    }

    @Override
    public void onClose() {
        if (!this.saving) {
            if (this.page == Page.ASSIGN) {
                show(Page.RESOURCES);
            } else {
                this.minecraft.gui.setScreen(this.parent);
            }
        }
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    private static Component collector(String name) {
        return name.isEmpty() ? tr("unassigned") : Component.literal(name);
    }

    private static Component tr(String key, Object... args) {
        return Component.translatable("litematicaplus.resources." + key, args);
    }
}
