package org.lts.litematicaplus.gui;

import com.mojang.blaze3d.Blaze3D;
import com.mojang.blaze3d.platform.InputConstants;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.stream.Stream;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import org.lts.litematicaplus.LitematicaPlusClient;
import org.lts.litematicaplus.Session;
import org.lts.litematicaplus.compat.AxiomBridge;
import org.lts.litematicaplus.placement.PlacementManager;
import org.lts.litematicaplus.placement.SchematicPlacement;
import org.lts.litematicaplus.preview.PreviewService;
import org.lts.litematicaplus.schematic.EmbeddedPlacement;
import org.lts.litematicaplus.schematic.Schematic;
import org.lts.litematicaplus.schematic.SchematicExport;
import org.lts.litematicaplus.schematic.SchematicIo;
import org.lts.litematicaplus.schematic.SchematicTrash;
import org.lts.litematicaplus.schematic.SchematicMetadata;
import org.lts.litematicaplus.share.SyncmaticaClient;
import org.lts.litematicaplus.util.Notify;
import org.lts.litematicaplus.util.Workers;

final class SchematicsView extends TabView {
    private record Entry(Path path, boolean directory, boolean parent, String name, long size, long modified,
            String sizeText) {
    }

    private enum Sort {
        NAME(false),
        SIZE(true),
        WEIGHT(true),
        DATE(true);

        private final boolean descendingByDefault;

        Sort(boolean descendingByDefault) {
            this.descendingByDefault = descendingByDefault;
        }

        Sort next() {
            return values()[(ordinal() + 1) % values().length];
        }

        String key() {
            return "litematicaplus.schematics.sort." + name().toLowerCase(Locale.ROOT);
        }
    }

    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("yyyy-MM-dd").withZone(ZoneId.systemDefault());
    private static final DateTimeFormatter DAY_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
            .withZone(ZoneId.systemDefault());
    private static final Map<String, SchematicMetadata> METADATA = new ConcurrentHashMap<>();
    private static final Map<String, Long> VOLUMES = new ConcurrentHashMap<>();
    private static final long UNKNOWN_VOLUME = -1L;
    private static Path currentDirectory;
    private static String filter = "";
    private static Sort sort = Sort.NAME;
    private static boolean descending;

    private enum Drawer {
        NONE,
        EXPORT,
        MORE
    }

    private ListPanel<Entry> list;
    private InkField search;
    private Drawer drawer = Drawer.NONE;
    private FlatButton placeButton;
    private FlatButton placeSavedButton;
    private FlatButton openFolderEntryButton;
    private FlatButton placeEditButton;
    private FlatButton exportDrawerButton;
    private FlatButton moreDrawerButton;
    private boolean editingPlace;
    private boolean placeSaving;
    private boolean placing;
    private int placeRequest;
    private String[] placeFields = {"", "", ""};
    private Rotation placeRotation = Rotation.NONE;
    private Mirror placeMirror = Mirror.NONE;
    private Path reselect;
    private int placeRowWidth;
    private FlatButton materialsButton;
    private FlatButton compareButton;
    private FlatButton exportSponge;
    private FlatButton exportStructure;
    private FlatButton exportBlueprint;
    private FlatButton deleteButton;
    private Entry deleteArmed;
    private int deleteTicks;
    private boolean deleting;
    private Component status;
    private int statusTicks;
    private boolean exporting;
    private List<Entry> entries = List.of();
    private boolean loading;
    private int request;
    private Entry selected;
    private SchematicMetadata metadata;
    private Component metadataError;
    private int detailX;
    private int detailWidth;
    private boolean compactToolbar;
    private PreviewWidget preview;
    private int previewSide;
    private final TextMemo parentText = new TextMemo();
    private volatile int volumeRequest;
    private boolean readingVolumes;

    SchematicsView(HubScreen screen) {
        super(screen);
    }

    @Override
    Component summary() {
        if (this.status != null) {
            return this.status;
        }
        if (this.readingVolumes) {
            return tr("litematicaplus.schematics.sort.reading");
        }
        Path root = PlacementManager.schematicsDirectory();
        Path directory = directory();
        Path axiom = axiomRoot();
        if (axiom != null && directory.startsWith(axiom) && !directory.startsWith(root)) {
            String inside = axiom.relativize(directory).toString().replace('\\', '/');
            return Component.literal("Axiom" + (inside.isEmpty() ? "" : "/" + inside));
        }
        Path extra = extraRoot(directory);
        if (extra != null) {
            return Component.literal(directory.toString());
        }
        String relative = directory.startsWith(root) ? root.relativize(directory).toString().replace('\\', '/') : "";
        return Component.literal(root.getFileName() + (relative.isEmpty() ? "" : "/" + relative));
    }

    private static Path axiomRoot() {
        return AxiomBridge.installed() ? AxiomBridge.blueprintsDirectory() : null;
    }

    private static Path extraRoot(Path directory) {
        for (Path extra : PlacementManager.extraSchematicRoots()) {
            if (directory.startsWith(extra)) {
                return extra;
            }
        }
        return null;
    }

    private static Path directory() {
        Path root = PlacementManager.schematicsDirectory();
        Path axiom = axiomRoot();
        if (currentDirectory == null || !currentDirectory.startsWith(root)
                && (axiom == null || !currentDirectory.startsWith(axiom)) && extraRoot(currentDirectory) == null) {
            currentDirectory = root;
        }
        return currentDirectory;
    }

    record Layout(int listWidth, int detailWidth, int searchWidth, int sortWidth, int sortOffset) {
        static final int DIRECTION = 24;

        static Layout of(int width, boolean previews, int preferredSort) {
            int preferredDetail = Math.max(150, Math.min(previews ? 400 : 340, width * (previews ? 52 : 48) / 100));
            int usable = width - Theme.GAP;
            int detail = Math.min(preferredDetail, Math.max(usable / 2, usable - 104));
            int list = usable - detail;
            int remaining = list - preferredSort - DIRECTION - Theme.GAP * 2;
            if (remaining >= 72) {
                return new Layout(list, detail, remaining, preferredSort, 0);
            }
            return new Layout(list, detail, list, list - DIRECTION - Theme.GAP, Theme.CONTROL_HEIGHT + 4);
        }
    }

    @Override
    void init() {
        boolean previews = PreviewService.enabled();
        int sortWidth = 0;
        for (Sort entry : Sort.values()) {
            sortWidth = Math.max(sortWidth, this.font.width(tr(entry.key())) + 12);
        }
        Layout layout = Layout.of(this.width, previews, sortWidth);
        int listWidth = layout.listWidth();
        this.detailWidth = layout.detailWidth();
        this.detailX = this.left + listWidth + Theme.GAP;
        int sortY = this.top + layout.sortOffset();
        int directionX = this.left + listWidth - Layout.DIRECTION;
        FlatButton sortButton = add(FlatButton.secondary(directionX - Theme.GAP - layout.sortWidth(), sortY, layout.sortWidth(),
                tr(sort.key()), button -> {
                    sort = sort.next();
                    descending = sort.descendingByDefault;
                    this.screen.refresh();
                    loadVolumes();
                }));
        sortButton.setTooltip(Tooltip.create(tr("litematicaplus.schematics.sort.tip", tr(sort.key()))));
        FlatButton directionButton = add(FlatButton.secondary(directionX, sortY,
                Layout.DIRECTION, Component.literal(descending ? "\u2193" : "\u2191"), button -> {
                    descending = !descending;
                    this.screen.refresh();
                }));
        directionButton.setTooltip(Tooltip.create(tr(descending ? "litematicaplus.schematics.sort.descending"
                : "litematicaplus.schematics.sort.ascending")));
        this.search = field(this.left, this.top, layout.searchWidth(), filter,
                tr("litematicaplus.schematics.search"), 64).clearable();
        this.search.setResponder(value -> {
            filter = value;
            applyFilter();
        });
        int bottomY = this.top + this.height - Theme.CONTROL_HEIGHT;
        int listTop = sortY + Theme.CONTROL_HEIGHT + 4;
        int rowPitch = Theme.CONTROL_HEIGHT + 4;
        this.compactToolbar = listWidth < 170 || this.detailWidth < 184;
        int libraryY = this.compactToolbar ? bottomY - rowPitch : bottomY;
        int createY = libraryY - rowPitch - (this.compactToolbar && this.drawer != Drawer.NONE ? rowPitch : 0);
        add(FlatButton.secondary(this.left, createY, listWidth, tr("litematicaplus.tab.area"),
                button -> this.screen.switchTab(HubScreen.Tab.AREA)));
        this.list = add(new ListPanel<Entry>(this.left, listTop, listWidth,
                createY - 4 - listTop, Theme.ROW_HEIGHT, tr("litematicaplus.tab.schematics"), this::renderRow)
                .describe(Entry::name)
                .activateOnClick(Entry::parent)
                .onSelect(this::select)
                .onActivate(this::activate)
                .empty(tr("litematicaplus.schematics.empty_title"), tr("litematicaplus.schematics.empty_hint")));
        int libraryWidth = this.compactToolbar ? this.width : listWidth;
        int libThird = (libraryWidth - Theme.GAP * 2) / 3;
        add(FlatButton.secondary(this.left, libraryY, libThird, tr("litematicaplus.schematics.open_folder"),
                button -> openFolder()));
        add(FlatButton.secondary(this.left + libThird + Theme.GAP, libraryY, libThird,
                tr("litematicaplus.schematics.refresh"), button -> {
                    PreviewService.retryFailed();
                    reload();
                }));
        add(FlatButton.secondary(this.left + (libThird + Theme.GAP) * 2, libraryY,
                libraryWidth - (libThird + Theme.GAP) * 2, tr("litematicaplus.trash.open"),
                button -> this.minecraft.gui.setScreen(new TrashScreen(this.screen))))
                .withHint(tr("litematicaplus.trash.open.tip", SchematicTrash.KEEP_DAYS));
        int toolbarX = this.compactToolbar ? this.left : this.detailX;
        int toolbarWidth = this.compactToolbar ? this.width : this.detailWidth;
        int third = (toolbarWidth - Theme.GAP * 2) / 3;
        int secondaryY = bottomY;
        this.materialsButton = add(FlatButton.secondary(toolbarX, secondaryY, third,
                tr("litematicaplus.schematics.materials"), button -> openMaterials()));
        this.materialsButton.withHint(tr("litematicaplus.schematics.materials.tip"));
        this.exportDrawerButton = add(FlatButton.secondary(toolbarX + third + Theme.GAP, secondaryY, third,
                tr("litematicaplus.materials.export"), button -> toggleDrawer(Drawer.EXPORT))
                .withState(() -> this.drawer == Drawer.EXPORT));
        this.moreDrawerButton = add(FlatButton.secondary(toolbarX + (third + Theme.GAP) * 2, secondaryY,
                toolbarWidth - (third + Theme.GAP) * 2, tr("litematicaplus.schematics.more_actions"),
                button -> toggleDrawer(Drawer.MORE)).withState(() -> this.drawer == Drawer.MORE));
        this.exportSponge = null;
        this.exportStructure = null;
        this.exportBlueprint = null;
        this.compareButton = null;
        this.placeEditButton = null;
        this.deleteButton = null;
        int placeY = libraryY - rowPitch;
        if (this.drawer == Drawer.EXPORT) {
            int drawerY = placeY;
            this.exportSponge = add(FlatButton.secondary(toolbarX, drawerY, third,
                    tr("litematicaplus.schematics.export_sponge"), button -> export(SchematicExport.Format.SPONGE)));
            this.exportStructure = add(FlatButton.secondary(toolbarX + third + Theme.GAP, drawerY, third,
                    tr("litematicaplus.schematics.export_structure"), button -> export(SchematicExport.Format.STRUCTURE)));
            this.exportBlueprint = add(FlatButton.secondary(toolbarX + (third + Theme.GAP) * 2, drawerY,
                    toolbarWidth - (third + Theme.GAP) * 2, tr("litematicaplus.schematics.export_blueprint"),
                    button -> export(SchematicExport.Format.BLUEPRINT)));
            this.exportBlueprint.setTooltip(Tooltip.create(tr(AxiomBridge.installed()
                    ? "litematicaplus.schematics.export_blueprint.tip_axiom" : "litematicaplus.schematics.export_blueprint.tip")));
            placeY = drawerY - rowPitch;
        } else if (this.drawer == Drawer.MORE) {
            int drawerY = placeY;
            this.compareButton = add(FlatButton.secondary(toolbarX, drawerY, third,
                    tr("litematicaplus.schematics.compare"), button -> openCompare()));
            this.compareButton.withHint(tr("litematicaplus.schematics.compare.tip"));
            this.placeEditButton = add(FlatButton.secondary(toolbarX + third + Theme.GAP, drawerY, third,
                    tr("litematicaplus.schematics.edit_place"), button -> openPlaceEditor()));
            this.placeEditButton.withHint(tr("litematicaplus.schematics.edit_place.tip"));
            this.deleteButton = add(FlatButton.danger(toolbarX + (third + Theme.GAP) * 2, drawerY,
                    toolbarWidth - (third + Theme.GAP) * 2, deleteLabel(), button -> delete()));
            placeY = drawerY - rowPitch;
        }
        this.placeRowWidth = this.detailWidth;
        this.placeSavedButton = add(FlatButton.primary(this.detailX, placeY, this.placeRowWidth,
                tr("litematicaplus.schematics.place_saved"), button -> placeSaved()));
        this.placeButton = add(FlatButton.primary(this.detailX, placeY, this.placeRowWidth,
                tr("litematicaplus.schematics.place"), button -> place()));
        this.openFolderEntryButton = add(FlatButton.primary(this.detailX, placeY, this.placeRowWidth,
                tr("litematicaplus.schematics.enter_folder"), button -> {
                    if (this.selected != null && this.selected.directory()) {
                        activate(this.selected);
                    }
                }));
        int panelHeight = panelHeight();
        this.previewSide = previews && !this.editingPlace ? Math.min(this.detailWidth - 16, panelHeight - 60) : 0;
        this.preview = null;
        if (this.previewSide >= 64) {
            this.preview = add(new PreviewWidget(this.detailX + 8, this.top + 8, this.detailWidth - 16, this.previewSide,
                    previewSource(this.selected), previewName(this.selected)));
        } else {
            this.previewSide = 0;
        }
        if (this.editingPlace) {
            addPlaceEditor(panelHeight);
        }
        updateButtons();
        if (this.entries.isEmpty() && !this.loading) {
            reload();
        } else {
            applyFilter();
        }
    }

    @Override
    boolean keyPressed(KeyEvent event) {
        if (event.key() == InputConstants.KEY_F && event.hasControlDown() && !HubScreen.typing(this.screen.getFocused())) {
            this.screen.setFocused(this.search);
            this.search.moveCursorToEnd(false);
            return true;
        }
        if (!this.search.isFocused()) {
            return false;
        }
        if (event.key() == InputConstants.KEY_ESCAPE && !this.search.getValue().isEmpty()) {
            this.search.setValue("");
            return true;
        }
        if (event.key() == InputConstants.KEY_DOWN || event.key() == InputConstants.KEY_RETURN
                || event.key() == InputConstants.KEY_NUMPADENTER) {
            this.screen.setFocused(this.list);
            if (this.list.selectedIndex() < 0 && !this.list.items().isEmpty()) {
                this.list.select(0);
                select(this.list.selectedItem());
            }
            return true;
        }
        return false;
    }

    private void toggleDrawer(Drawer target) {
        this.drawer = this.drawer == target ? Drawer.NONE : target;
        disarmDelete();
        this.screen.refresh();
    }

    private int panelHeight() {
        int rows = (this.drawer == Drawer.NONE ? 2 : 3) + (this.compactToolbar ? 1 : 0);
        return this.height - (Theme.CONTROL_HEIGHT + 4) * rows;
    }

    private void openMaterials() {
        if (this.selected == null || this.selected.directory()) {
            return;
        }
        this.minecraft.gui.setScreen(new SchematicMaterialsScreen(this.screen,this.selected.path(),
                SchematicIo.baseName(this.selected.path())));
    }

    private void openCompare() {
        if (this.selected != null && !this.selected.directory()) {
            this.minecraft.gui.setScreen(new SchematicCompareScreen(this.screen, this.selected.path()));
        }
    }

    private void updateButtons() {
        boolean folder = this.selected != null && this.selected.directory() && !this.editingPlace;
        if (this.openFolderEntryButton != null) {
            this.openFolderEntryButton.setVisible(folder);
            this.openFolderEntryButton.active = folder;
        }
        if (this.placeButton != null) {
            boolean placeable = this.selected != null && !this.selected.directory() && this.minecraft.player != null
                    && !this.editingPlace && !this.placing && this.metadataError == null;
            EmbeddedPlacement saved = savedPlacement();
            this.placeButton.setVisible(!folder);
            this.placeButton.active = placeable;
            this.placeSavedButton.active = placeable;
            this.placeSavedButton.setVisible(!folder && saved != null);
            if (saved != null && !folder) {
                int savedWidth = (this.placeRowWidth - Theme.GAP) / 2;
                this.placeSavedButton.setWidth(savedWidth);
                this.placeSavedButton.withHint(savedTooltip(saved));
                this.placeButton.setX(this.detailX + savedWidth + Theme.GAP);
                this.placeButton.setWidth(this.placeRowWidth - savedWidth - Theme.GAP);
                this.placeButton.setMessage(tr("litematicaplus.schematics.place_here"));
            } else {
                this.placeButton.setX(this.detailX);
                this.placeButton.setWidth(this.placeRowWidth);
                this.placeButton.setMessage(tr("litematicaplus.schematics.place"));
            }
        }
        boolean file = this.selected != null && !this.selected.directory() && !this.exporting && !this.editingPlace && !this.placing;
        if (this.exportDrawerButton != null) {
            this.exportDrawerButton.active = file;
        }
        if (this.moreDrawerButton != null) {
            this.moreDrawerButton.active = file;
        }
        if (this.placeEditButton != null) {
            this.placeEditButton.active = file && this.metadata != null && !this.placeSaving && !shared(this.selected);
        }
        if (this.materialsButton != null) {
            this.materialsButton.active = file;
        }
        if (this.compareButton != null) {
            this.compareButton.active = file;
        }
        if (this.exportSponge != null) {
            this.exportSponge.active = file;
            this.exportStructure.active = file;
            this.exportBlueprint.active = file;
            Component privacy = tr("litematicaplus.schematics.export_privacy");
            this.exportSponge.setTooltip(Tooltip.create(privacy));
            this.exportStructure.setTooltip(Tooltip.create(privacy));
            this.exportBlueprint.setTooltip(Tooltip.create(tr(AxiomBridge.installed()
                    ? "litematicaplus.schematics.export_blueprint.tip_axiom" : "litematicaplus.schematics.export_blueprint.tip").copy()
                    .append("\n").append(privacy)));
        }
        if (this.deleteButton != null) {
            this.deleteButton.active = file && !this.deleting;
            this.deleteButton.setMessage(deleteLabel());
        }
    }

    private Component deleteLabel() {
        return tr(this.deleteArmed != null && this.deleteArmed == this.selected
                ? "litematicaplus.schematics.delete_confirm" : "litematicaplus.schematics.delete");
    }

    private void disarmDelete() {
        this.deleteArmed = null;
        this.deleteTicks = 0;
    }

    private void delete() {
        Entry entry = this.selected;
        if (entry == null || entry.directory() || this.deleting) {
            return;
        }
        if (this.deleteArmed != entry) {
            this.deleteArmed = entry;
            this.deleteTicks = 80;
            status(tr("litematicaplus.schematics.delete_hint", entry.name()));
            updateButtons();
            return;
        }
        disarmDelete();
        this.deleting = true;
        updateButtons();
        try {
            Workers.io().execute(() -> {
                Component message;
                try {
                    if (Files.isRegularFile(entry.path())) {
                        SchematicTrash.global().trash(entry.path(), System.currentTimeMillis());
                        message = tr("litematicaplus.schematics.trashed", entry.name(), SchematicTrash.KEEP_DAYS);
                    } else {
                        message = tr("litematicaplus.schematics.delete_gone", entry.name());
                    }
                } catch (IOException | RuntimeException exception) {
                    LitematicaPlusClient.LOGGER.warn("Could not delete schematic {}", entry.path(), exception);
                    message = tr("litematicaplus.schematics.delete_failed", Notify.describe(exception));
                }
                Component result = message;
                this.minecraft.execute(() -> {
                    this.deleting = false;
                    if (this.selected == entry) {
                        select(null);
                        if (this.list != null) {
                            this.list.selectItem(null);
                        }
                    }
                    status(result);
                    updateButtons();
                    reload();
                });
            });
        } catch (RejectedExecutionException exception) {
            this.deleting = false;
            status(tr("litematicaplus.schematics.delete_failed", Notify.describe(exception)));
            updateButtons();
        }
    }

    private void reload() {
        Path directory = directory();
        int id = ++this.request;
        this.loading = true;
        try {
            Workers.io().execute(() -> {
                List<Entry> result = listDirectory(directory);
                this.minecraft.execute(() -> {
                    if (id != this.request) {
                        return;
                    }
                    this.loading = false;
                    this.entries = result;
                    applyFilter();
                    reselect();
                    loadVolumes();
                });
            });
        } catch (RejectedExecutionException exception) {
            this.loading = false;
        }
    }

    private static List<Entry> listDirectory(Path directory) {
        List<Entry> result = new ArrayList<>();
        Path root = PlacementManager.schematicsDirectory();
        Path axiom = axiomRoot();
        List<Path> extras = PlacementManager.extraSchematicRoots();
        try {
            if (extraRoot(directory) == null) {
                Files.createDirectories(directory);
            }
            if (!directory.equals(root)) {
                result.add(new Entry(directory.equals(axiom) || extras.contains(directory) ? root : directory.getParent(), true,
                        true, "..", 0L, 0L, ""));
            } else {
                if (axiom != null && !axiom.startsWith(root)) {
                    result.add(new Entry(axiom, true, false,
                            Component.translatable("litematicaplus.schematics.axiom_folder").getString(), 0L,
                            Files.isDirectory(axiom) ? Files.getLastModifiedTime(axiom).toMillis() : 0L, ""));
                }
                for (Path extra : extras) {
                    if (Files.isDirectory(extra)) {
                        result.add(new Entry(extra, true, false, Component.translatable("litematicaplus.schematics.extra_folder",
                                extra.toString()).getString(), 0L, Files.getLastModifiedTime(extra).toMillis(), ""));
                    }
                }
            }
            if (!Files.isDirectory(directory)) {
                return result;
            }
            List<Entry> found = new ArrayList<>();
            try (Stream<Path> stream = Files.list(directory)) {
                stream.forEach(path -> {
                    try {
                        if (Files.isDirectory(path)) {
                            found.add(new Entry(path, true, false, path.getFileName().toString(), 0L,
                                    Files.getLastModifiedTime(path).toMillis(), ""));
                        } else if (SchematicIo.isSupported(path)) {
                            long size = Files.size(path);
                            found.add(new Entry(path, false, false, path.getFileName().toString(), size,
                                    Files.getLastModifiedTime(path).toMillis(), formatSize(size)));
                        }
                    } catch (IOException exception) {
                        LitematicaPlusClient.LOGGER.debug("Could not read {}; skipping it", path, exception);
                    }
                });
            }
            found.sort(Comparator.comparing((Entry entry) -> !entry.directory())
                    .thenComparing(entry -> entry.name().toLowerCase(Locale.ROOT)));
            result.addAll(found);
        } catch (IOException | RuntimeException exception) {
            LitematicaPlusClient.LOGGER.warn("Could not list schematics in {}", directory, exception);
        }
        return result;
    }

    private static String key(Entry entry) {
        return entry.path() + "|" + entry.modified() + "|" + entry.size();
    }

    private static long volume(Entry entry) {
        return VOLUMES.getOrDefault(key(entry), UNKNOWN_VOLUME);
    }

    private static long volumeOf(SchematicMetadata metadata) {
        long volume = (long) metadata.enclosingX * metadata.enclosingY * metadata.enclosingZ;
        return volume > 0L ? volume : UNKNOWN_VOLUME;
    }

    private void loadVolumes() {
        if (sort != Sort.SIZE) {
            this.readingVolumes = false;
            return;
        }
        List<Entry> missing = new ArrayList<>();
        for (Entry entry : this.entries) {
            if (!entry.directory() && !VOLUMES.containsKey(key(entry))) {
                missing.add(entry);
            }
        }
        if (missing.isEmpty()) {
            this.readingVolumes = false;
            return;
        }
        int id = ++this.volumeRequest;
        this.readingVolumes = true;
        try {
            Workers.io().execute(() -> {
                for (Entry entry : missing) {
                    if (id != this.volumeRequest) {
                        return;
                    }
                    String key = key(entry);
                    long volume = UNKNOWN_VOLUME;
                    try {
                        SchematicMetadata loaded = SchematicIo.readMetadata(entry.path());
                        volume = volumeOf(loaded);
                        if (METADATA.size() > 512) {
                            METADATA.clear();
                        }
                        METADATA.put(key, loaded);
                    } catch (IOException | RuntimeException exception) {
                        LitematicaPlusClient.LOGGER.debug("Could not read the size of {}", entry.path(), exception);
                    }
                    if (VOLUMES.size() > 8192) {
                        VOLUMES.clear();
                    }
                    VOLUMES.put(key, volume);
                }
                this.minecraft.execute(() -> {
                    if (id == this.volumeRequest) {
                        this.readingVolumes = false;
                        applyFilter();
                    }
                });
            });
        } catch (RejectedExecutionException exception) {
            this.readingVolumes = false;
        }
    }

    private static Comparator<Entry> order() {
        Comparator<Entry> byName = Comparator.comparing(entry -> entry.name().toLowerCase(Locale.ROOT));
        Comparator<Entry> files = switch (sort) {
            case NAME -> byName;
            case SIZE -> Comparator.comparingLong(SchematicsView::volume);
            case WEIGHT -> Comparator.comparingLong(Entry::size);
            case DATE -> Comparator.comparingLong(Entry::modified);
        };
        if (descending) {
            files = files.reversed();
        }
        Comparator<Entry> folders = sort == Sort.DATE ? Comparator.comparingLong(Entry::modified) : byName;
        if (descending && (sort == Sort.NAME || sort == Sort.DATE)) {
            folders = folders.reversed();
        }
        Comparator<Entry> filesThenName = files.thenComparing(byName);
        Comparator<Entry> foldersThenName = folders.thenComparing(byName);
        return Comparator.comparing(Entry::parent, Comparator.reverseOrder())
                .thenComparing(Entry::directory, Comparator.reverseOrder())
                .thenComparing(entry -> sort == Sort.SIZE && !entry.directory() && volume(entry) == UNKNOWN_VOLUME)
                .thenComparing((a, b) -> a.directory() ? foldersThenName.compare(a, b) : filesThenName.compare(a, b));
    }

    private void applyFilter() {
        if (this.list == null) {
            return;
        }
        String needle = filter.strip().toLowerCase(Locale.ROOT);
        List<Entry> shown = new ArrayList<>();
        for (Entry entry : this.entries) {
            if (needle.isEmpty() || entry.parent() || entry.name().toLowerCase(Locale.ROOT).contains(needle)) {
                shown.add(entry);
            }
        }
        shown.sort(order());
        this.list.setItems(shown);
        if (this.selected != null && !shown.contains(this.selected)) {
            select(null);
        }
        this.list.selectItem(this.selected);
    }

    private static PreviewService.Source previewSource(Entry entry) {
        return entry == null || entry.directory() ? null
                : PreviewService.Source.file(entry.path(), entry.size(), entry.modified());
    }

    private static String previewName(Entry entry) {
        return entry == null ? "" : entry.name();
    }

    private void reselect() {
        Path target = this.reselect;
        this.reselect = null;
        if (target == null || this.list == null) {
            return;
        }
        for (Entry entry : this.list.items()) {
            if (!entry.directory() && entry.path().equals(target)) {
                select(entry);
                this.list.selectItem(entry);
                return;
            }
        }
    }

    private static boolean shared(Entry entry) {
        return entry != null && entry.path().toAbsolutePath().normalize().startsWith(SyncmaticaClient.cacheDirectory());
    }

    private void openPlaceEditor() {
        if (this.selected == null || this.selected.directory() || this.metadata == null || shared(this.selected)) {
            return;
        }
        EmbeddedPlacement saved = this.metadata.placement;
        if (saved != null) {
            this.placeFields = new String[] {Integer.toString(saved.x()), Integer.toString(saved.y()),
                    Integer.toString(saved.z())};
            this.placeRotation = saved.rotation();
            this.placeMirror = saved.mirror();
        } else {
            fillPlaceFromPlayer();
            this.placeRotation = Rotation.NONE;
            this.placeMirror = Mirror.NONE;
        }
        this.drawer = Drawer.NONE;
        this.editingPlace = true;
        this.screen.refresh();
    }

    private void fillPlaceFromPlayer() {
        if (this.minecraft.player == null) {
            this.placeFields = new String[] {"", "", ""};
            return;
        }
        BlockPos pos = this.minecraft.player.blockPosition();
        this.placeFields = new String[] {Integer.toString(pos.getX()), Integer.toString(pos.getY()),
                Integer.toString(pos.getZ())};
    }

    private void closePlaceEditor() {
        this.editingPlace = false;
        this.screen.refresh();
    }

    private int placeEditorTop() {
        return this.top + 8 + 13 + 11;
    }

    private void addPlaceEditor(int panelHeight) {
        int x = this.detailX + 8;
        int inner = this.detailWidth - 16;
        int y = placeEditorTop();
        int cell = (inner - Theme.GAP * 2) / 3;
        for (int axis = 0; axis < 3; axis++) {
            int index = axis;
            int width = axis == 2 ? inner - (cell + Theme.GAP) * 2 : cell;
            EditBox field = field(x + axis * (cell + Theme.GAP), y, width, this.placeFields[axis],
                    Component.literal(axis == 0 ? "X" : axis == 1 ? "Y" : "Z"), 9);
            field.setResponder(value -> {
                this.placeFields[index] = value;
                coordinate(field);
            });
            coordinate(field);
        }
        y += Theme.CONTROL_HEIGHT + 4;
        FlatButton here = add(FlatButton.secondary(x, y, cell, tr("litematicaplus.schematics.place_editor.here"),
                button -> {
                    fillPlaceFromPlayer();
                    this.screen.refresh();
                }));
        here.active = this.minecraft.player != null;
        add(FlatButton.secondary(x + cell + Theme.GAP, y, cell,
                tr("litematicaplus.rotation." + this.placeRotation.name().toLowerCase(Locale.ROOT)), button -> {
                    this.placeRotation = this.placeRotation.getRotated(Rotation.CLOCKWISE_90);
                    this.screen.refresh();
                }));
        add(FlatButton.secondary(x + (cell + Theme.GAP) * 2, y, inner - (cell + Theme.GAP) * 2,
                tr("litematicaplus.mirror." + this.placeMirror.name().toLowerCase(Locale.ROOT)), button -> {
                    Mirror[] values = Mirror.values();
                    this.placeMirror = values[(this.placeMirror.ordinal() + 1) % values.length];
                    this.screen.refresh();
                }));
        int buttonsY = this.top + panelHeight - Theme.CONTROL_HEIGHT - 8;
        FlatButton save = add(FlatButton.primary(x, buttonsY, cell, tr("litematicaplus.schematics.place_editor.save"),
                button -> savePlace(false)));
        save.active = !this.placeSaving;
        FlatButton remove = add(FlatButton.danger(x + cell + Theme.GAP, buttonsY, cell,
                tr("litematicaplus.schematics.place_editor.remove"), button -> savePlace(true)));
        remove.active = !this.placeSaving && this.metadata != null && this.metadata.placement != null;
        add(FlatButton.secondary(x + (cell + Theme.GAP) * 2, buttonsY, inner - (cell + Theme.GAP) * 2,
                tr("litematicaplus.schematics.place_editor.cancel"), button -> closePlaceEditor()));
    }

    private static Integer coordinate(EditBox field) {
        try {
            int value = Integer.parseInt(field.getValue().strip());
            if (value < -30000000 || value > 30000000) {
                throw new NumberFormatException();
            }
            field.setTextColor(Theme.TEXT);
            return value;
        } catch (NumberFormatException exception) {
            field.setTextColor(Theme.DANGER);
            return null;
        }
    }

    private static Integer coordinate(String text) {
        try {
            int value = Integer.parseInt(text.strip());
            return value < -30000000 || value > 30000000 ? null : value;
        } catch (NumberFormatException exception) {
            return null;
        }
    }

    private void savePlace(boolean remove) {
        Entry entry = this.selected;
        if (entry == null || entry.directory() || this.placeSaving || shared(entry)) {
            return;
        }
        EmbeddedPlacement saved = null;
        if (!remove) {
            Integer x = coordinate(this.placeFields[0]);
            Integer y = coordinate(this.placeFields[1]);
            Integer z = coordinate(this.placeFields[2]);
            if (x == null || y == null || z == null) {
                status(tr("litematicaplus.area.place_invalid"));
                return;
            }
            boolean inWorld = this.minecraft.level != null;
            String dimension = inWorld ? Session.dimension(this.minecraft) : "";
            String world = inWorld ? Session.world(this.minecraft) : "";
            EmbeddedPlacement current = this.metadata == null ? null : this.metadata.placement;
            saved = current == null ? EmbeddedPlacement.at(x, y, z, this.placeRotation, this.placeMirror, dimension, world)
                    : current.withPose(x, y, z, this.placeRotation, this.placeMirror, dimension, world);
        }
        EmbeddedPlacement written = saved;
        Path file = entry.path();
        this.placeSaving = true;
        this.screen.refresh();
        try {
            Workers.save().execute(() -> {
                Component message;
                boolean done;
                try {
                    SchematicIo.embedPlacement(file, written);
                    message = tr(written == null ? "litematicaplus.schematics.place_editor.removed"
                            : "litematicaplus.schematics.place_editor.saved", entry.name());
                    done = true;
                } catch (IOException | RuntimeException exception) {
                    LitematicaPlusClient.LOGGER.warn("Could not write the placement into {}", file, exception);
                    message = tr("litematicaplus.placements.embed_failed", Notify.describe(exception));
                    done = false;
                }
                Component result = message;
                boolean success = done;
                this.minecraft.execute(() -> {
                    this.placeSaving = false;
                    status(result);
                    if (success) {
                        this.editingPlace = false;
                        this.reselect = file;
                        reload();
                    }
                    this.screen.refresh();
                });
            });
        } catch (RejectedExecutionException exception) {
            this.placeSaving = false;
            status(tr("litematicaplus.placements.embed_failed", Notify.describe(exception)));
            this.screen.refresh();
        }
    }

    private void select(Entry entry) {
        if (this.editingPlace && entry != this.selected) {
            this.editingPlace = false;
            this.screen.refresh();
        }
        if (entry != this.deleteArmed) {
            disarmDelete();
        }
        this.selected = entry;
        this.placeRequest++;
        this.placing = false;
        this.metadata = null;
        this.metadataError = null;
        if (this.preview != null) {
            this.preview.setSource(previewSource(entry), previewName(entry));
        }
        updateButtons();
        if (entry == null || entry.directory()) {
            return;
        }
        String key = key(entry);
        SchematicMetadata cached = METADATA.get(key);
        if (cached != null) {
            this.metadata = cached;
            updateButtons();
            return;
        }
        try {
            Workers.io().execute(() -> {
                SchematicMetadata loaded = null;
                Component error = null;
                try {
                    loaded = SchematicIo.readMetadata(entry.path());
                    if (METADATA.size() > 512) {
                        METADATA.clear();
                    }
                    METADATA.put(key, loaded);
                } catch (IOException | RuntimeException exception) {
                    error = Notify.describe(exception);
                }
                SchematicMetadata result = loaded;
                Component message = error;
                this.minecraft.execute(() -> {
                    if (this.selected == entry) {
                        this.metadata = result;
                        if (this.metadataError == null) {
                            this.metadataError = message;
                        }
                        updateButtons();
                    }
                });
            });
        } catch (RejectedExecutionException exception) {
            this.metadataError = Notify.describe(exception);
            updateButtons();
        }
    }

    private void activate(Entry entry) {
        if (entry.directory()) {
            currentDirectory = entry.path();
            select(null);
            this.entries = List.of();
            if (this.list != null) {
                this.list.setItems(List.of());
                this.list.setScroll(0);
            }
            reload();
        } else if (savedPlacement() != null && savedWarning(savedPlacement()) == null) {
            placeSaved();
        } else {
            place();
        }
    }

    private EmbeddedPlacement savedPlacement() {
        return this.selected == null || this.selected.directory() || this.metadata == null ? null
                : this.metadata.placement;
    }

    private Component savedTooltip(EmbeddedPlacement saved) {
        Component text = tr("litematicaplus.schematics.place_saved.tip", saved.x(), saved.y(), saved.z(),
                tr("litematicaplus.rotation." + saved.rotation().name().toLowerCase(Locale.ROOT)),
                tr("litematicaplus.mirror." + saved.mirror().name().toLowerCase(Locale.ROOT)));
        Component warning = savedWarning(saved);
        return warning == null ? text : text.copy().append("\n").append(warning);
    }

    private Component savedWarning(EmbeddedPlacement saved) {
        if (this.minecraft.level == null) {
            return null;
        }
        if (!saved.matchesDimension(Session.dimension(this.minecraft))) {
            return tr("litematicaplus.schematics.place_saved.other_dimension", saved.dimension());
        }
        if (!saved.matchesWorld(Session.world(this.minecraft))) {
            return tr("litematicaplus.schematics.place_saved.other_world", saved.world());
        }
        return null;
    }

    private void placeSaved() {
        EmbeddedPlacement saved = savedPlacement();
        if (saved != null) {
            placeValidated(saved);
        }
    }

    private void place() {
        placeValidated(null);
    }

    private void placeValidated(EmbeddedPlacement saved) {
        Entry entry = this.selected;
        var player = this.minecraft.player;
        var level = this.minecraft.level;
        if (entry == null || entry.directory() || player == null || level == null || this.placing
                || this.editingPlace || this.placeSaving || this.metadataError != null) {
            return;
        }
        BlockPos origin = player.blockPosition();
        int requestId = ++this.placeRequest;
        this.placing = true;
        status(tr("litematicaplus.schematics.placing", entry.name()));
        updateButtons();
        try {
            Workers.io().execute(() -> {
                Schematic loaded = null;
                Component failure = null;
                try {
                    loaded = SchematicIo.read(entry.path());
                } catch (IOException | RuntimeException exception) {
                    failure = Notify.describe(exception);
                }
                Schematic result = loaded;
                Component error = failure;
                this.minecraft.execute(() -> {
                    if (requestId != this.placeRequest) {
                        return;
                    }
                    this.placing = false;
                    if (this.selected != entry || this.minecraft.player != player || this.minecraft.level != level
                            || this.minecraft.gui.screen() != this.screen || !this.screen.owns(this)) {
                        updateButtons();
                        return;
                    }
                    if (error != null) {
                        this.metadataError = error;
                        status(tr("litematicaplus.schematics.unreadable", error));
                        updateButtons();
                        return;
                    }
                    if (saved != null && !Objects.equals(saved, result.metadata().placement)) {
                        // The file changed since its saved coordinates were shown.
                        METADATA.remove(key(entry));
                        select(entry);
                        status(tr("litematicaplus.schematics.placement_changed"));
                        return;
                    }
                    SchematicPlacement placement = PlacementManager.get().createLoaded(entry.path(), origin, saved, result);
                    if (saved != null) {
                        Component warning = savedWarning(saved);
                        if (warning != null) {
                            Notify.chat(warning);
                        }
                        Notify.actionBar("litematicaplus.message.placement_restored", placement.name(), saved.x(), saved.y(), saved.z());
                    } else {
                        Notify.actionBar("litematicaplus.message.placement_created", placement.name());
                    }
                    this.minecraft.gui.setScreen(new PlacementEditorScreen(null, placement));
                });
            });
        } catch (RejectedExecutionException exception) {
            this.placing = false;
            status(tr("litematicaplus.schematics.unreadable", Notify.describe(exception)));
            updateButtons();
        }
    }

    @Override
    void tick() {
        if (this.statusTicks > 0 && --this.statusTicks == 0) {
            this.status = null;
        }
        if (this.deleteTicks > 0 && --this.deleteTicks == 0) {
            disarmDelete();
            updateButtons();
        }
    }

    private void status(Component message) {
        this.status = message;
        this.statusTicks = 160;
    }

    private void export(SchematicExport.Format format) {
        Entry entry = this.selected;
        if (entry == null || entry.directory() || this.exporting) {
            return;
        }
        boolean includePlacement = InputConstants.isKeyDown(InputConstants.KEY_LSHIFT)
                || InputConstants.isKeyDown(InputConstants.KEY_RSHIFT);
        this.exporting = true;
        updateButtons();
        status(tr("litematicaplus.schematics.exporting", entry.name()));
        try {
            Workers.io().execute(() -> {
                Component message;
                try {
                    Path directory = format == SchematicExport.Format.BLUEPRINT && AxiomBridge.installed()
                            ? AxiomBridge.blueprintsDirectory() : entry.path().toAbsolutePath().getParent();
                    Path target = SchematicIo.export(entry.path(), format, directory, includePlacement);
                    message = tr("litematicaplus.schematics.exported", target.getFileName().toString());
                } catch (IOException | RuntimeException exception) {
                    LitematicaPlusClient.LOGGER.warn("Could not export schematic {}", entry.path(), exception);
                    message = tr("litematicaplus.schematics.export_failed", Notify.describe(exception));
                }
                Component result = message;
                this.minecraft.execute(() -> {
                    this.exporting = false;
                    status(result);
                    updateButtons();
                    reload();
                });
            });
        } catch (RejectedExecutionException exception) {
            this.exporting = false;
            status(tr("litematicaplus.schematics.export_failed", Notify.describe(exception)));
            updateButtons();
        }
    }

    private void openFolder() {
        try {
            Blaze3D.openPath(directory());
        } catch (RuntimeException exception) {
            LitematicaPlusClient.LOGGER.warn("Could not open the schematics folder {}", directory(), exception);
        }
    }

    private void renderRow(GuiGraphicsExtractor graphics, net.minecraft.client.gui.Font rowFont, Entry entry, int x, int y,
            int rowWidth, int rowHeight, boolean isSelected, boolean hovered) {
        int textY = y + (rowHeight - 8) / 2;
        if (entry.directory()) {
            graphics.fill(x + 8, y + 7, x + 18, y + rowHeight - 6, Theme.WARNING);
            graphics.fill(x + 8, y + 5, x + 13, y + 7, Theme.WARNING);
            Ui.clipped(graphics, rowFont, entry.parent() ? parentLabel() : entry.name(),
                    x + 24, textY, rowWidth - 30, Theme.TEXT_BRIGHT);
            return;
        }
        graphics.fill(x + 9, y + 5, x + 17, y + rowHeight - 5, Theme.ACCENT_DARK);
        graphics.fill(x + 11, y + 8, x + 15, y + 9, Theme.TEXT_BRIGHT);
        graphics.fill(x + 11, y + 11, x + 15, y + 12, Theme.TEXT_BRIGHT);
        String size = rowValue(entry);
        int sizeWidth = rowFont.width(size);
        boolean showSize = rowWidth >= 36 + sizeWidth + 52;
        Ui.clipped(graphics, rowFont, entry.name(), x + 24, textY, rowWidth - 30 - (showSize ? sizeWidth + 6 : 0), Theme.TEXT);
        if (showSize) {
            Ui.right(graphics, rowFont, size, x + rowWidth - 6, textY, Theme.TEXT_DIM);
        }
        if (hovered && (!showSize || rowFont.width(entry.name()) > rowWidth - 36 - sizeWidth)) {
            graphics.setTooltipForNextFrame(rowFont.split(Component.literal(entry.name() + "\n" + size), 240),
                    x + rowWidth / 2, y + rowHeight);
        }
    }

    private static String rowValue(Entry entry) {
        return switch (sort) {
            case SIZE -> {
                SchematicMetadata meta = METADATA.get(key(entry));
                yield meta != null && meta.enclosingX > 0
                        ? meta.enclosingX + "x" + meta.enclosingY + "x" + meta.enclosingZ
                        : VOLUMES.containsKey(key(entry)) ? "?" : "...";
            }
            case DATE -> DAY_TIME.format(Instant.ofEpochMilli(entry.modified()));
            default -> entry.sizeText();
        };
    }

    private String parentLabel() {
        return this.parentText.stale(null) ? this.parentText.set(tr("litematicaplus.schematics.parent").getString())
                : this.parentText.text();
    }

    private static String formatSize(long bytes) {
        if (bytes < 1024L) {
            return bytes + " B";
        }
        if (bytes < 1024L * 1024L) {
            return String.format(Locale.ROOT, "%.1f KB", bytes / 1024.0);
        }
        return String.format(Locale.ROOT, "%.1f MB", bytes / (1024.0 * 1024.0));
    }

    @Override
    void extract(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
        int panelHeight = panelHeight();
        Ui.panel(graphics, this.detailX, this.top, this.detailWidth, panelHeight);
        int x = this.detailX + 8;
        int inner = this.detailWidth - 16;
        int y = this.top + 8;
        if (this.preview != null && this.preview.isVisible()) {
            y += this.previewSide + 8;
        }
        if (this.loading && this.entries.isEmpty()) {
            graphics.text(this.font, tr("litematicaplus.schematics.loading"), x, y, Theme.TEXT_DIM, false);
            return;
        }
        if (this.selected == null || this.selected.directory()) {
            graphics.textWithWordWrap(this.font, tr("litematicaplus.schematics.pick_hint"), x, y, inner, Theme.TEXT_DIM, false);
            return;
        }
        if (this.editingPlace) {
            extractPlaceEditor(graphics, x, inner, panelHeight, mouseX, mouseY);
            return;
        }
        String title = this.metadata != null && !this.metadata.name.isBlank() ? this.metadata.name
                : SchematicIo.baseName(this.selected.path());
        Ui.clipped(graphics, this.font, title, x, y, inner, Theme.TEXT_BRIGHT);
        y += 13;
        if (this.metadataError != null) {
            Ui.wrapped(graphics, this.font, tr("litematicaplus.schematics.unreadable", this.metadataError), x, y,
                    inner, (this.top + panelHeight - y - 2) / 10, Theme.DANGER, mouseX, mouseY);
            return;
        }
        if (this.metadata == null) {
            graphics.text(this.font, tr("litematicaplus.schematics.loading"), x, y, Theme.TEXT_DIM, false);
            return;
        }
        SchematicMetadata meta = this.metadata;
        if (this.preview == null || !this.preview.isVisible()) {
            Ui.chip(graphics, this.font, x, y, Component.literal(meta.format.toUpperCase(Locale.ROOT)), Theme.ACCENT);
            y += 19;
        }
        int limit = this.top + panelHeight - 10;
        if (meta.enclosingX > 0) {
            y = row(graphics, x, y, inner, limit, "litematicaplus.schematics.size",
                    meta.enclosingX + " x " + meta.enclosingY + " x " + meta.enclosingZ);
            if (meta.totalBlocks > 0L) {
                y = row(graphics, x, y, inner, limit, "litematicaplus.schematics.blocks", Long.toString(meta.totalBlocks));
            }
            if (meta.regionCount > 1 || meta.totalBlocks > 0L) {
                y = row(graphics, x, y, inner, limit, "litematicaplus.schematics.regions", Integer.toString(meta.regionCount));
            }
        }
        if (!meta.author.isBlank()) {
            y = row(graphics, x, y, inner, limit, "litematicaplus.schematics.author", meta.author);
        }
        if (meta.timeCreated > 0L) {
            y = row(graphics, x, y, inner, limit, "litematicaplus.schematics.created",
                    DATE.format(Instant.ofEpochMilli(meta.timeCreated)));
        }
        if (meta.dataVersion > 0) {
            y = row(graphics, x, y, inner, limit, "litematicaplus.schematics.data_version", Integer.toString(meta.dataVersion));
        }
        y = row(graphics, x, y, inner, limit, "litematicaplus.schematics.file_size", this.selected.sizeText());
        if (meta.placement != null) {
            y = row(graphics, x, y, inner, limit, "litematicaplus.schematics.saved_place",
                    meta.placement.x() + " " + meta.placement.y() + " " + meta.placement.z());
            Component warning = savedWarning(meta.placement);
            if (warning != null && y + 10 <= limit) {
                Ui.clipped(graphics, this.font, warning.getString(), x, y, inner, Theme.WARNING);
                y += 12;
            }
        }
        if (!meta.description.isBlank() && y + 12 < limit) {
            graphics.enableScissor(this.detailX + 1, y, this.detailX + this.detailWidth - 1, limit);
            graphics.textWithWordWrap(this.font, Component.literal(meta.description), x, y + 4, inner, Theme.TEXT_DIM, false);
            graphics.disableScissor();
        }
    }

    private void extractPlaceEditor(GuiGraphicsExtractor graphics, int x, int inner, int panelHeight, int mouseX,
            int mouseY) {
        Ui.clipped(graphics, this.font, tr("litematicaplus.schematics.place_editor.title", this.selected.name()).getString(),
                x, this.top + 8, inner, Theme.TEXT_BRIGHT);
        Ui.label(graphics, this.font, tr("litematicaplus.schematics.place_editor.corner"), x, placeEditorTop() - 11);
        int textTop = placeEditorTop() + (Theme.CONTROL_HEIGHT + 4) * 2 + 2;
        int textBottom = this.top + panelHeight - Theme.CONTROL_HEIGHT - 12;
        boolean inWorld = this.minecraft.level != null;
        Component where = inWorld ? tr("litematicaplus.schematics.place_editor.where", Session.dimension(this.minecraft),
                Session.world(this.minecraft)) : tr("litematicaplus.schematics.place_editor.anywhere");
        EmbeddedPlacement current = this.metadata == null ? null : this.metadata.placement;
        if (current != null && (!current.regions().isEmpty() || current.grid().active() || current.hasWorkSettings())) {
            where = where.copy().append(" ").append(tr("litematicaplus.schematics.place_editor.keeps"));
        }
        int lines = Math.max(0, (textBottom - textTop) / 10);
        if (lines > 0) {
            Ui.wrapped(graphics, this.font, where, x, textTop, inner, lines, Theme.TEXT_DIM, mouseX, mouseY);
        }
    }

    private int row(GuiGraphicsExtractor graphics, int x, int y, int inner, int limit, String key, String value) {
        if (y + 10 > limit) {
            return y;
        }
        Component label = tr(key);
        int labelWidth = Math.min(this.font.width(label), inner / 2);
        Ui.clipped(graphics, this.font, label.getString(), x, y, labelWidth, Theme.TEXT_DIM);
        String shown = Ui.fit(this.font, value, inner - labelWidth - 6);
        Ui.right(graphics, this.font, shown, x + inner, y, Theme.TEXT);
        return y + 12;
    }
}
