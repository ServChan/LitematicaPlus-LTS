package org.lts.litematicaplus.gui;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.locale.Language;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import org.lts.litematicaplus.Session;
import org.lts.litematicaplus.LitematicaPlusClient;
import org.lts.litematicaplus.materials.CountParser;
import org.lts.litematicaplus.placement.PlacementManager;
import org.lts.litematicaplus.placement.SchematicPlacement;
import org.lts.litematicaplus.util.Workers;
import org.lts.litematicaplus.preview.PreviewService;

final class DeltaView extends TabView {
    private enum Page { PROFILE, LIBRARY, OVERVIEW, MATERIALS, ASSIGN, HISTORY, DELIVERIES, REQUESTS, TASKS, POINTS, OUTBOX, PROJECT_SETTINGS, LOCAL_UPLOAD, PROJECT_DELETE, GLOBAL_OUTBOX }
    private enum Filter { ALL, MINE, UNASSIGNED }

    private static final int STEP = Theme.CONTROL_HEIGHT + 4;
    private static final String DEFAULT_URL = "https://45.91.138.13/delta/";
    private static final DateTimeFormatter HISTORY_TIME = DateTimeFormatter.ofPattern("dd.MM HH:mm");
    private static DeltaApi.Profile cachedProfile;
    private static HubSession cachedSession;

    private record HubSession(UUID user, DeltaApi.Profile profile, DeltaApi.Status account, Page page, String projectId,
            String item, Filter filter, String query, boolean hideDone) {}

    private final DeltaApi.Proof proof;
    private DeltaApi.Profile profile;
    private DeltaApi.Status account;
    private DeltaApi.Library library = new DeltaApi.Library(List.of(), List.of(), false);
    private DeltaApi.Details details = new DeltaApi.Details(List.of(), List.of(), List.of(), List.of());
    private Map<String, String> materialNames = Map.of();
    private List<DeltaApi.AccessEntry> accessEntries = List.of();
    private ListPanel<DeltaApi.AccessEntry> accessList;
    private String accessNick = "";
    private String blockTarget;
    private Page page = Page.PROFILE;
    private Component status = Component.empty();
    private String projectId;
    private String itemId;
    private String projectQuery = "";
    private String resourceQuery = "";
    private Filter filter = Filter.ALL;
    private boolean hideDone;
    private final List<Runnable> controls = new ArrayList<>();
    private ListPanel<DeltaApi.Project> projects;
    private final LinkedHashMap<String, PreviewService.Source> atlasPreviews = new LinkedHashMap<>();
    private final LinkedHashMap<String, Long> previewRetries = new LinkedHashMap<>();
    private boolean loadingAtlasPreview;
    private DeltaApi.Delivery preferredCorrection;
    private String atlasSelection;
    private int atlasActionRow;
    private ListPanel<SchematicPlacement> uploads;
    private String uploadQuery = "";
    private ListPanel<DeltaApi.Material> materials;
    private ListPanel<DeltaApi.Delivery> deliveries;
    private FlatButton resourceProjectButton;
    private ListPanel<String> events;
    private ListPanel<String> collectors;
    private EditBox amount;
    private EditBox reduction;
    private ListPanel<DeltaApi.Point> points;
    private ListPanel<DeltaOutbox.Delivery> outbox;
    private EditBox pointName;
    private EditBox goal;
    private Page assignmentSource = Page.MATERIALS;
    private String initialCollector;
    private String assignmentExpected;
    private long outboxVersion;
    private DeltaApi.Project editedProject;
    private String editedRotation;
    private String editedMirror;
    private int ticks;
    private boolean busy;
    private boolean refreshing;
    private long requestGeneration;

    DeltaView(HubScreen screen) {
        this(screen, null);
    }

    DeltaView(HubScreen screen, DeltaApi.Proof proof) {
        super(screen);
        var user = this.minecraft.getUser();
        var sessions = this.minecraft.services().sessionService();
        this.proof = proof == null
                ? challenge -> DeltaMojangAuth.join(sessions, user.getProfileId(), user.getAccessToken(), challenge)
                : proof;
        this.profile = cachedProfile;
        HubSession resumed = cachedSession;
        if (resumed != null && resumed.user().equals(user.getProfileId())) {
            this.profile = resumed.profile();
            this.account = resumed.account();
            this.page = resumed.page();
            this.projectId = resumed.projectId();
            this.itemId = resumed.item();
            this.filter = resumed.filter();
            this.resourceQuery = resumed.query();
            this.hideDone = resumed.hideDone();
        } else {
            cachedSession = null;
            HubScreen.deltaAuthorized(false);
        }
    }

    @Override
    void init() {
        this.controls.clear();
        this.projects = null;
        this.uploads = null;
        this.materials = null;
        this.deliveries = null;
        this.resourceProjectButton = null;
        this.events = null;
        this.collectors = null;
        this.accessList = null;
        this.amount = null;
        this.reduction = null;
        this.points = null;
        this.outbox = null;
        this.pointName = null;
        this.goal = null;
        switch (this.page) {
            case PROFILE -> profile();
            case LIBRARY -> library();
            case OVERVIEW, MATERIALS, HISTORY, DELIVERIES, TASKS, POINTS, OUTBOX -> project();
            case ASSIGN -> collectorPicker();
            case REQUESTS -> accessRequests();
            case PROJECT_SETTINGS -> projectSettings();
            case LOCAL_UPLOAD -> uploadPicker();
            case PROJECT_DELETE -> confirmProjectDeletion();
            case GLOBAL_OUTBOX -> deliveryQueue(this.top + STEP, true);
        }
        updateControls();
    }

    private void profile() {
        int padding = 8;
        EditBox url = field(this.left + padding, this.top + 2 * STEP, this.width - 2 * padding,
                this.profile == null ? "" : this.profile.url(), label("url"), 240);
        url.setHint(Component.literal(DEFAULT_URL));
        action(3, 0, 2, "connect", () -> connect(url.getValue().strip()), () -> !this.busy);
        if (active()) {
            button(3, 1, 2, "atlas_open_hub", () -> navigate(Page.LIBRARY));
        }
    }

    private void library() {
        int searchWidth = slot(2, 4) - this.left - Theme.GAP;
        EditBox search = Ui.hint(field(this.left, this.top, searchWidth, this.projectQuery, label("project_search"), 96),
                label("project_search_hint"));
        search.setResponder(value -> {
            this.projectQuery = value;
            refreshProjects();
            updateControls();
        });
        action(0, 2, 4, "refresh", this::sync, () -> !this.busy);
        button(0, 3, 4, fitted("outbox", "outbox_short", 3, 4), () -> navigate(Page.GLOBAL_OUTBOX))
                .withHint(label("outbox"));
        int actions = this.library.owner() ? 3 : 2;
        action(1, 0, actions, "publish", () -> {
            this.uploadQuery = "";
            navigate(Page.LOCAL_UPLOAD);
        }, () -> !this.busy).withHint(label("publish_hint"));
        button(1, 1, actions, "atlas_access", () -> navigate(Page.PROFILE));
        if (this.library.owner()) {
            action(1, 2, actions, "requests", this::openRequests, () -> !this.busy);
        }
        this.atlasActionRow = Math.max(3, (this.height - STEP) / STEP);
        int columns = this.width >= 420 ? 3 : this.width >= 185 ? 2 : 1;
        int gridHeight = Math.max(26, (this.atlasActionRow - 2) * STEP - 29);
        int rowHeight = Math.min(104, Math.max(44, gridHeight - 2));
        this.projects = add(new ListPanel<DeltaApi.Project>(this.left, this.top + 2 * STEP, this.width,
                gridHeight, rowHeight, label("atlas_title"), this::renderProject)
                .columns(columns).describe(project -> project.name() + " · " + coordinates(project) + " · "
                        + progress(project).getString())
                .onSelect(project -> {
                    this.atlasSelection = project.id();
                    updateControls();
                }).onActivate(project -> openProject()));
        action(this.atlasActionRow, 0, 3, "open", this::openProject, this::atlasReady);
        action(this.atlasActionRow, 1, 3, "place", () -> place(this.projects.selectedItem()), this::atlasReady)
                .withHint(label("place_hint"));
        action(this.atlasActionRow, 2, 3, "copy_coords",
                () -> copyCoordinates(this.projects.selectedItem()), this::atlasReady);
        refreshProjects();
    }

    private boolean atlasReady() {
        return this.projects != null && this.projects.selectedItem() != null && !this.busy;
    }

    private String previewKey(DeltaApi.Project project) {
        return this.profile.url() + "|" + project.id() + "|" + project.digest();
    }

    private void loadVisiblePreview() {
        if (!active() || this.projects == null || this.loadingAtlasPreview || !PreviewService.enabled()) {
            return;
        }
        long now = System.nanoTime();
        DeltaApi.Project project = this.projects.visibleItems().stream().filter(row -> {
            String key = previewKey(row);
            return !this.atlasPreviews.containsKey(key) && now >= this.previewRetries.getOrDefault(key, Long.MIN_VALUE);
        }).findFirst().orElse(null);
        if (project == null) {
            return;
        }
        String key = previewKey(project);
        DeltaApi.Profile connection = this.profile;
        this.loadingAtlasPreview = true;
        Workers.io().execute(() -> {
            PreviewService.Source next = null;
            try {
                next = DeltaSchematics.preview(connection, project);
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
            } catch (Exception error) {
                LitematicaPlusClient.LOGGER.debug("Could not prepare Delta preview {}", project.id(), error);
            }
            PreviewService.Source result = next;
            this.minecraft.execute(() -> {
                this.loadingAtlasPreview = false;
                if (!active() || !connection.equals(this.profile)) {
                    return;
                }
                if (result == null) {
                    this.previewRetries.put(key, System.nanoTime() + java.time.Duration.ofSeconds(30).toNanos());
                    if (this.previewRetries.size() > 48) {
                        this.previewRetries.pollFirstEntry();
                    }
                    return;
                }
                this.previewRetries.remove(key);
                this.atlasPreviews.put(key, result);
                if (this.atlasPreviews.size() > 48) {
                    this.atlasPreviews.pollFirstEntry();
                }
            });
        });
    }

    private void uploadPicker() {
        button(0, 0, 3, "back_projects", () -> navigate(Page.LIBRARY));
        action(0, 2, 3, "confirm_upload", this::publish, this::canPublish)
                .withHint(label("upload_hint"));
        EditBox search = Ui.hint(field(this.left, this.top + STEP, this.width, this.uploadQuery,
                label("upload_search"), 96), label("upload_search"));
        search.setResponder(value -> {
            this.uploadQuery = value;
            refreshUploads();
        });
        this.uploads = add(new ListPanel<SchematicPlacement>(this.left, this.top + 2 * STEP, this.width,
                Math.max(2, this.height - 2 * STEP), 37, label("upload_title"), this::renderUpload)
                .describe(placement -> placement.name() + " · " + placement.file() + " · " + placementCoordinates(placement))
                .onSelect(placement -> updateControls()));
        refreshUploads();
    }

    private void refreshUploads() {
        SchematicPlacement selected = this.uploads.selectedItem();
        this.uploads.setItems(PlacementManager.get().placements().stream()
                .filter(placement -> search(placement.name() + " " + placement.file() + " "
                        + placementCoordinates(placement), this.uploadQuery))
                .toList());
        this.uploads.empty(label(this.uploadQuery.isBlank() ? "upload_empty" : "no_matches"), label("upload_hint"));
        this.uploads.selectItem(selected);
        updateControls();
    }

    private boolean canPublish() {
        SchematicPlacement selected = this.uploads.selectedItem();
        return !this.busy && this.minecraft.level != null && selected != null
                && PlacementManager.get().placements().contains(selected) && DeltaSchematics.canPublish(selected);
    }

    private void renderUpload(GuiGraphicsExtractor graphics, Font font, SchematicPlacement placement,
            int x, int y, int width, int height, boolean selected, boolean hovered) {
        Ui.clipped(graphics, font, placement.name(), x + 7, y + 4, width - 14, Theme.TEXT_BRIGHT);
        Ui.clipped(graphics, font, placement.file(), x + 7, y + 15, width - 14, Theme.TEXT_DIM);
        String detail = placementCoordinates(placement);
        if (!DeltaSchematics.canPublish(placement)) {
            detail += " · " + label("upload_unavailable").getString();
        }
        Ui.clipped(graphics, font, detail, x + 7, y + 26, width - 14, Theme.TEXT_DIM);
    }

    private static String placementCoordinates(SchematicPlacement placement) {
        return placement.x() + " " + placement.y() + " " + placement.z();
    }

    private void project() {
        button(0, 0, 4, "back_projects", () -> navigate(Page.LIBRARY));
        if (this.library.owner()) {
            action(0, 3, 4, "requests", this::openRequests, () -> !this.busy);
        }
        projectTab(0, "overview", Page.OVERVIEW);
        projectTab(1, "materials", Page.MATERIALS);
        projectTab(2, "deliveries", Page.DELIVERIES);
        projectTab(3, "history", Page.HISTORY);
        projectTab(4, "my_tasks", Page.TASKS);
        projectTab(5, "points", Page.POINTS);
        int listTop = this.top + projectContentRow() * STEP;
        if (this.page == Page.OVERVIEW) {
            action(0, 2, 4, "edit_project_short", this::openProjectSettings, () -> canEditProject() && !this.busy)
                    .withHint(label("edit_project"));
            int row = Math.max(4, (this.height - STEP) / STEP);
            action(row, 0, 3, "place", this::place, () -> selectedProject() != null && !this.busy)
                    .withHint(label("place_hint"));
            action(row, 1, 3, "build", this::sendBuild, () -> selectedProject() != null && !this.busy)
                    .withHint(label("build_hint"));
            action(row, 2, 3, "copy_coords", this::copyCoordinates, () -> selectedProject() != null && !this.busy)
                    .withHint(label("copy_coords_hint"));
            return;
        }
        if (this.page == Page.MATERIALS || this.page == Page.TASKS) {
            DeltaApi.Project project = selectedProject();
            if (project != null && this.library.projects().size() > 1) {
                int x = slot(1, 4);
                int right = this.library.owner() ? slot(3, 4) - Theme.GAP : this.left + this.width;
                this.resourceProjectButton = add(FlatButton.secondary(x, this.top, right - x,
                        Component.literal("‹› " + project.name()), button -> cycleResourceProject(button.shiftHeld()))
                        .withHint(label("switch_resource_project")));
                this.controls.add(() -> this.resourceProjectButton.active = !this.busy);
            }
            resourceList(listTop);
        } else if (this.page == Page.POINTS) {
            pointList(listTop);
        } else if (this.page == Page.OUTBOX) {
            deliveryQueue(listTop, false);
        } else if (this.page == Page.DELIVERIES) {
            deliveryList(listTop);
        } else {
            this.events = add(new ListPanel<String>(this.left, listTop, this.width,
                    Math.max(2, this.height - projectContentRow() * STEP), Theme.ROW_HEIGHT, label("history"),
                    (g, f, item, x, y, w, h, selected, hovered) ->
                            Ui.clipped(g, f, item, x + 6, y + 7, w - 12, Theme.TEXT))
                    .empty(label("no_activity"), Component.empty()).describe(item -> item));
            refreshEvents();
        }
    }

    private boolean canEditProject() {
        DeltaApi.Project project = selectedProject();
        return project != null && (this.library.owner() || project.owner().equals(this.account.nick()));
    }

    private void openProjectSettings() {
        this.editedProject = selectedProject();
        this.editedRotation = this.editedProject.location().rotation();
        this.editedMirror = this.editedProject.location().mirror();
        navigate(Page.PROJECT_SETTINGS);
    }

    private void projectSettings() {
        button(0, 0, 3, "back_project", () -> navigate(Page.OVERVIEW));
        if (this.editedProject == null) {
            return;
        }
        action(0, 2, 3, "delete_project_short", () -> navigate(Page.PROJECT_DELETE),
                () -> canEditProject() && !this.busy).withHint(label("delete_project"));
        EditBox name = field(this.left, this.top + STEP, this.width, this.editedProject.name(),
                label("project_name"), 100);
        var location = this.editedProject.location();
        EditBox x = coordinateField(0, "coordinate_x", location.x());
        EditBox y = coordinateField(1, "coordinate_y", location.y());
        EditBox z = coordinateField(2, "coordinate_z", location.z());
        FlatButton rotation = button(3, 0, 2, "placement_original", () -> this.editedRotation = nextSetting(
                this.editedRotation, "", "NONE", "CLOCKWISE_90", "CLOCKWISE_180", "COUNTERCLOCKWISE_90"));
        FlatButton mirror = button(3, 1, 2, "placement_original", () -> this.editedMirror = nextSetting(
                this.editedMirror, "", "NONE", "LEFT_RIGHT", "FRONT_BACK"));
        this.controls.add(() -> rotation.setMessage(transformName("rotation", this.editedRotation)));
        this.controls.add(() -> mirror.setMessage(transformName("mirror", this.editedMirror)));
        action(4, 0, 2, "project_use_position", () -> {
            var pos = this.minecraft.player.blockPosition();
            x.setValue(Integer.toString(pos.getX()));
            y.setValue(Integer.toString(pos.getY()));
            z.setValue(Integer.toString(pos.getZ()));
        }, () -> pointWorld() && !this.busy);
        action(4, 1, 2, "save_project", () -> {
            mutate("project_edit", Map.of("name", name.getValue().strip(), "x", Integer.parseInt(x.getValue().strip()),
                    "y", Integer.parseInt(y.getValue().strip()), "z", Integer.parseInt(z.getValue().strip()),
                    "rotation", this.editedRotation, "mirror", this.editedMirror, "revision", this.editedProject.revision()));
        }, () -> canEditProject() && !this.busy && !name.getValue().isBlank()
                && validCoordinate(x) && validCoordinate(y) && validCoordinate(z)).withHint(label("edit_project_hint"));
    }

    private void confirmProjectDeletion() {
        button(3, 0, 2, "cancel_delete", () -> navigate(Page.PROJECT_SETTINGS));
        action(3, 1, 2, "confirm_delete_project", () -> mutate("project_delete", Map.of()),
                () -> canEditProject() && !this.busy);
    }

    private EditBox coordinateField(int column, String key, int coordinate) {
        return field(slot(column, 3), this.top + 2 * STEP, cell(column, 3), Integer.toString(coordinate), label(key), 10);
    }

    private static boolean validCoordinate(EditBox field) {
        try {
            return Math.abs((long) Integer.parseInt(field.getValue().strip())) <= 30_000_000;
        } catch (NumberFormatException invalid) {
            return false;
        }
    }

    private static String nextSetting(String current, String... settings) {
        return settings[(List.of(settings).indexOf(current) + 1) % settings.length];
    }

    private static Component transformName(String type, String value) {
        return value.isEmpty() ? label("project_" + type, label("placement_original"))
                : Component.translatable("litematicaplus." + type + "." + value.toLowerCase(Locale.ROOT));
    }

    private void pointList(int top) {
        int bottom = (this.height - 2 * STEP) / STEP;
        this.points = add(new ListPanel<DeltaApi.Point>(this.left, top, this.width,
                Math.max(2, this.top + bottom * STEP - top - 4), 29, label("points"), this::renderPoint)
                .describe(point -> point.name() + " · " + point.coordinates())
                .empty(label("no_points"), label("no_points_hint")).onSelect(point -> updateControls()));
        action(bottom, 0, 3, "point_copy", () -> {
            this.minecraft.keyboardHandler.setClipboard(this.points.selectedItem().coordinates());
            this.status = label("coordinates_copied");
        }, () -> this.points.selectedItem() != null).withHint(label("copy_coords_hint"));
        action(bottom, 1, 3, "point_track", this::trackPoint,
                () -> this.points.selectedItem() != null && selectedProject() != null)
                .withState(() -> DeltaNavigation.tracking(this.points.selectedItem()))
                .withHint(label("point_track_hint"));
        action(bottom, 2, 3, "point_remove", this::removePoint, this::canRemovePoint);
        int nameWidth = slot(2, 3) - this.left - Theme.GAP;
        this.pointName = Ui.hint(field(this.left, this.top + (bottom + 1) * STEP, nameWidth, "",
                label("point_name"), 64), label("point_name"));
        action(bottom + 1, 2, 3, "point_add", this::addPoint,
                () -> pointWorld() && !this.busy && !this.pointName.getValue().isBlank())
                .withHint(label("point_add_hint"));
        refreshPoints();
    }

    private void renderPoint(GuiGraphicsExtractor graphics, Font font, DeltaApi.Point point,
            int x, int y, int width, int height, boolean selected, boolean hovered) {
        Ui.clipped(graphics, font, point.name(), x + 7, y + 4, width - 14, Theme.TEXT_BRIGHT);
        String key = "litematicaplus.dimension." + point.dimension().replace(':', '.');
        String dimension = Language.getInstance().has(key) ? Component.translatable(key).getString() : point.dimension();
        Ui.clipped(graphics, font, point.coordinates() + " · " + dimension + " · " + point.creator(),
                x + 7, y + 16, width - 14, Theme.TEXT_DIM);
    }

    private void refreshPoints() {
        if (this.points != null) {
            DeltaApi.Point selection = this.points.selectedItem();
            this.points.setItems(this.details.points());
            if (selection != null) {
                this.points.selectItem(this.details.points().stream()
                        .filter(point -> point.id().equals(selection.id())).findFirst().orElse(null));
            }
        }
    }

    private boolean pointWorld() {
        DeltaApi.Project project = selectedProject();
        return this.minecraft.level != null && this.minecraft.player != null && project != null
                && DeltaWorld.matches(project.world(), Session.world(this.minecraft));
    }

    private void addPoint() {
        var pos = this.minecraft.player.blockPosition();
        mutate("point_add", Map.of("name", this.pointName.getValue().strip(), "world", selectedProject().world(),
                "dimension", Session.dimension(this.minecraft), "x", pos.getX(), "y", pos.getY(), "z", pos.getZ()));
    }

    private void trackPoint() {
        DeltaApi.Point point = this.points.selectedItem();
        DeltaNavigation.toggle(selectedProject(), point);
        this.status = label(DeltaNavigation.tracking(point) ? "point_tracking" : "point_tracking_off");
    }

    private boolean canRemovePoint() {
        DeltaApi.Point point = this.points.selectedItem();
        return point != null && !this.busy && (this.library.owner() || point.creator().equals(this.account.nick()));
    }

    private void removePoint() {
        DeltaApi.Point point = this.points.selectedItem();
        if (DeltaNavigation.tracking(point)) {
            DeltaNavigation.clear();
        }
        mutate("point_remove", Map.of("point", point.id()));
    }

    private List<DeltaOutbox.Delivery> queuedDeliveries() {
        return DeltaOutbox.entries(this.minecraft.getUser().getProfileId(), this.profile, this.projectId);
    }

    private void deliveryQueue(int top, boolean global) {
        int row = (this.height - STEP) / STEP;
        if (global) {
            button(0, 0, 3, "back_projects", () -> navigate(Page.LIBRARY));
        }
        this.outbox = add(new ListPanel<DeltaOutbox.Delivery>(this.left, top, this.width,
                Math.max(2, this.top + row * STEP - top - 4), 29, label("outbox"), this::renderQueuedDelivery)
                .describe(entry -> materialName(entry.item()) + " × " + entry.amount())
                .empty(label("outbox_empty"), label("outbox_hint")).onSelect(entry -> updateControls()));
        if (!global) {
            button(row, 0, 2, "back_resources", () -> navigate(Page.MATERIALS));
        }
        action(row, 1, 2, "outbox_dismiss", this::dismissDelivery, () -> {
            DeltaOutbox.Delivery selected = this.outbox.selectedItem();
            return selected != null && !selected.error().isEmpty() && DeltaOutbox.writable();
        });
        refreshOutbox();
    }

    private void renderQueuedDelivery(GuiGraphicsExtractor graphics, Font font, DeltaOutbox.Delivery entry,
            int x, int y, int width, int height, boolean selected, boolean hovered) {
        boolean pending = entry.error().isEmpty();
        String description = materialName(entry.item()) + " × " + entry.amount();
        if (this.page == Page.GLOBAL_OUTBOX) {
            String project = this.library.projects().stream().filter(row -> row.id().equals(entry.project()))
                    .findFirst().map(DeltaApi.Project::name).orElseGet(() -> label("project_unavailable").getString());
            description = project + " · " + description;
        }
        Ui.clipped(graphics, font, description, x + 7, y + 4, width - 14, Theme.TEXT_BRIGHT);
        Component state = pending ? label("outbox_waiting") : label("error." + entry.error());
        Ui.clipped(graphics, font, state.getString(), x + 7, y + 16, width - 14,
                pending ? Theme.TEXT_DIM : Theme.WARNING);
    }

    private void refreshOutbox() {
        if (this.outbox != null) {
            DeltaOutbox.Delivery selected = this.outbox.selectedItem();
            List<DeltaOutbox.Delivery> queue = displayedDeliveries();
            int scroll = this.outbox.scroll();
            this.outbox.setItems(queue);
            if (selected != null) {
                this.outbox.selectItem(queue.stream().filter(entry -> entry.request().equals(selected.request()))
                        .findFirst().orElse(null));
            }
            this.outbox.setScroll(scroll);
        }
    }

    private List<DeltaOutbox.Delivery> displayedDeliveries() {
        return this.page == Page.GLOBAL_OUTBOX
                ? DeltaOutbox.entries(this.minecraft.getUser().getProfileId(), this.profile, null) : queuedDeliveries();
    }

    private void dismissDelivery() {
        DeltaOutbox.dismiss(this.minecraft, this.outbox.selectedItem(), saved -> {
            if (visible() && !saved) {
                this.status = label("error.queue_save");
            }
        });
    }

    private void deliveryList(int top) {
        int row = (this.height - STEP) / STEP;
        int bottom = this.top + row * STEP - 4;
        this.deliveries = add(new ListPanel<DeltaApi.Delivery>(this.left, top, this.width,
                Math.max(2, bottom - top), Theme.ROW_HEIGHT, label("deliveries"), this::renderDelivery)
                .empty(label("no_activity"), label("delivery_empty"))
                .describe(delivery -> delivery.nick() + " · " + materialName(delivery.item()) + " × " + delivery.amount())
                .onSelect(delivery -> {
                    this.reduction.setValue("");
                    updateControls();
                }));
        int inputWidth = slot(2, 3) - this.left - Theme.GAP;
        this.reduction = field(this.left, this.top + row * STEP, inputWidth, "", label("reduce_amount"), 24);
        Ui.hint(this.reduction, label("reduce_hint"));
        this.controls.add(() -> this.reduction.setEditable(!this.busy && canCorrect(selectedDelivery())));
        action(row, 2, 3, "reduce_delivery", this::reduceDelivery, () -> {
            DeltaApi.Delivery delivery = selectedDelivery();
            return !this.busy && canCorrect(delivery) && reductionAmount(delivery) > 0
                    && reductionAmount(delivery) <= delivery.amount();
        }).withHint(label("reduce_hint"));
        refreshDeliveries();
        if (this.preferredCorrection != null) {
            this.deliveries.selectItem(this.preferredCorrection);
            this.preferredCorrection = null;
        }
    }

    private DeltaApi.Delivery correctionForSelectedMaterial() {
        DeltaApi.Material selected = material();
        return selected == null ? null : this.details.deliveries().stream()
                .filter(row -> row.item().equals(selected.item()) && canCorrect(row))
                .min(java.util.Comparator.comparing(row -> !this.account.nick().equalsIgnoreCase(row.nick())))
                .orElse(null);
    }

    private void openResourceCorrection() {
        this.preferredCorrection = correctionForSelectedMaterial();
        navigate(Page.DELIVERIES);
    }

    private DeltaApi.Delivery selectedDelivery() {
        return this.deliveries == null ? null : this.deliveries.selectedItem();
    }

    private boolean canCorrect(DeltaApi.Delivery delivery) {
        return delivery != null && active() && (this.library.owner() || this.account.nick().equalsIgnoreCase(delivery.nick()));
    }

    private long reductionAmount(DeltaApi.Delivery delivery) {
        return CountParser.parse(this.reduction.getValue(), stackSize(delivery.item()));
    }

    private void reduceDelivery() {
        DeltaApi.Delivery delivery = selectedDelivery();
        mutate("correct_delivery", Map.of("item", delivery.item(), "nick", delivery.nick(), "amount", reductionAmount(delivery)));
    }

    private void refreshDeliveries() {
        if (this.deliveries != null) {
            DeltaApi.Delivery selected = selectedDelivery();
            this.deliveries.setItems(this.details.deliveries());
            DeltaApi.Delivery updated = selected == null ? null : this.details.deliveries().stream()
                    .filter(row -> row.item().equals(selected.item()) && row.nick().equals(selected.nick()))
                    .findFirst().orElse(null);
            this.deliveries.selectItem(updated);
            if (updated == null && this.reduction != null) {
                this.reduction.setValue("");
            }
        }
    }

    private String materialName(String item) {
        return this.materialNames.getOrDefault(item, item);
    }

    private void renderDelivery(GuiGraphicsExtractor graphics, Font font, DeltaApi.Delivery row,
            int x, int y, int width, int height, boolean selected, boolean hovered) {
        String amount = Long.toString(row.amount());
        Ui.right(graphics, font, amount, x + width - 7, y + 7, Theme.TEXT_BRIGHT);
        Ui.clipped(graphics, font, row.nick() + " · " + materialName(row.item()), x + 7, y + 7,
                width - font.width(amount) - 22, Theme.TEXT);
    }

    private void openRequests() {
        if (this.library.owner()) {
            navigate(Page.REQUESTS);
            sync();
        }
    }

    private void accessRequests() {
        button(0, 0, 3, "back_projects", () -> navigate(Page.LIBRARY));
        action(0, 2, 3, "refresh", this::sync, () -> !this.busy);
        EditBox nick = Ui.hint(field(this.left, this.top + STEP, this.width, this.accessNick, label("nick"), 16),
                label("nick"));
        nick.setResponder(value -> {
            this.accessNick = value.strip();
            this.blockTarget = null;
            selectAccessEntry();
            updateControls();
        });
        action(2, 0, 2, "allow_request", () -> moderate("allow", Map.of("nick", this.accessNick)),
                () -> canModerate() && this.accessNick.matches("[A-Za-z0-9_]{3,16}") && accessEntry() == null);
        action(2, 1, 2, "approve_request", () -> moderate("approve", Map.of("nick", this.accessNick)),
                () -> canModerate() && accessStatus("pending"));
        FlatButton block = action(3, 0, 2, "block_member", this::blockMember, this::canBlockMember);
        this.controls.add(() -> block.setMessage(label(this.blockTarget == null ? "block_member" : "confirm_block")));
        action(3, 1, 2, "unblock_member", () -> moderate("unblock", Map.of("nick", this.accessNick)),
                () -> canModerate() && accessStatus("blocked"));
        int top = this.top + 4 * STEP;
        this.accessList = add(new ListPanel<DeltaApi.AccessEntry>(this.left, top, this.width,
                Math.max(2, this.height - 4 * STEP), 26, label("requests"), this::renderAccessEntry)
                .empty(label("no_access_entries"), label("allow_hint"))
                .describe(entry -> entry.nick() + " · " + accessLabel(entry).getString())
                .onSelect(entry -> nick.setValue(entry.nick())));
        refreshAccessList();
    }

    private void refreshAccessList() {
        if (this.accessList != null) {
            this.accessList.setItems(this.accessEntries);
            selectAccessEntry();
        }
    }

    private void selectAccessEntry() {
        if (this.accessList != null) {
            this.accessList.selectItem(accessEntry());
        }
    }

    private DeltaApi.AccessEntry accessEntry() {
        return this.accessEntries.stream().filter(entry -> entry.nick().equalsIgnoreCase(this.accessNick))
                .findFirst().orElse(null);
    }

    private boolean accessStatus(String status) {
        DeltaApi.AccessEntry entry = accessEntry();
        return entry != null && status.equals(entry.status());
    }

    private boolean canModerate() {
        return this.library.owner() && !this.busy;
    }

    private boolean canBlockMember() {
        DeltaApi.AccessEntry entry = accessEntry();
        return canModerate() && entry != null && !entry.owner()
                && ("active".equals(entry.status()) || "pending".equals(entry.status()));
    }

    private void blockMember() {
        if (this.accessNick.equalsIgnoreCase(this.blockTarget)) {
            moderate("block", Map.of("nick", this.accessNick));
        } else {
            this.blockTarget = this.accessNick;
            this.status = label("confirm_block_member", this.accessNick);
            updateControls();
        }
    }

    private void moderate(String action, Map<String, String> values) {
        DeltaApi.Profile connection = this.profile;
        this.blockTarget = null;
        run(() -> DeltaApi.request(connection, "admin_" + action, values, Object.class), ignored -> {
            this.status = label("admin_saved", values.get("nick"));
            if ("approve".equals(action) && this.page == Page.REQUESTS) {
                show(Page.REQUESTS);
            }
            refreshLibrary();
        });
    }

    private static Component accessLabel(DeltaApi.AccessEntry entry) {
        return label(entry.owner() ? "access_status_owner" : "access_status_" + entry.status());
    }

    private void renderAccessEntry(GuiGraphicsExtractor graphics, Font font, DeltaApi.AccessEntry entry,
            int x, int y, int width, int height, boolean selected, boolean hovered) {
        String state = accessLabel(entry).getString();
        int right = x + width - 7;
        int stateWidth = Math.min(width / 2, font.width(state));
        Ui.clipped(graphics, font, entry.nick(), x + 7, y + 8, width - stateWidth - 20, Theme.TEXT_BRIGHT);
        Ui.clipped(graphics, font, state, right - stateWidth, y + 8, stateWidth, Theme.TEXT_DIM);
    }

    private int projectContentRow() {
        return this.width < 280 ? 3 : 2;
    }

    private void projectTab(int position, String key, Page target) {
        int columns = projectContentRow() == 3 ? 3 : 6;
        int col = position % columns;
        String title = switch (target) {
            case OVERVIEW -> fitted(key, "overview_short", col, columns);
            case MATERIALS -> fitted(key, "materials_short", col, columns);
            case TASKS -> fitted(key, "my_tasks_short", col, columns);
            default -> key;
        };
        FlatButton tab = button(1 + position / columns, col, columns, title, () -> navigate(target))
                .withState(() -> this.page == target);
        if (!key.equals(title)) {
            tab.withHint(label(key));
        }
    }

    private void resourceList(int top) {
        int searchWidth = slot(2, 4) - this.left - Theme.GAP;
        EditBox search = Ui.hint(field(this.left, top, searchWidth, this.resourceQuery, label("resource_search"), 96),
                label("resource_search_hint"));
        search.setResponder(value -> {
            this.resourceQuery = value;
            refreshMaterials();
        });
        if (this.page == Page.MATERIALS) {
            button(projectContentRow(), 2, 4, filterKey(), () -> {
                Filter[] values = Filter.values();
                this.filter = values[(this.filter.ordinal() + 1) % values.length];
                show(Page.MATERIALS);
            }).withHint(label("filter_hint"));
        }
        button(projectContentRow(), 3, 4, fitted("hide_done", "hide_done_short", 3, 4), () -> {
            this.hideDone = !this.hideDone;
            refreshMaterials();
        }).withState(() -> this.hideDone).withHint(label("hide_done"));
        int footerRow = (this.height - 2 * STEP) / STEP;
        int listTop = top + STEP;
        int listHeight = this.top + footerRow * STEP - listTop - 4;
        this.materials = add(new ListPanel<DeltaApi.Material>(this.left, listTop, this.width,
                Math.max(2, listHeight), 29, label("materials"), this::renderMaterial)
                .describe(DeltaApi.Material::name)
                .onSelect(item -> {
                    if (!item.item().equals(this.itemId)) {
                        this.amount.setValue("");
                    }
                    this.itemId = item.item();
                    updateControls();
                }));
        if (this.page == Page.TASKS) {
            action(footerRow, 0, 4, fitted("transfer_task", "assign", 0, 4), () -> chooseCollector(null),
                    () -> canAssign() && material() != null);
            action(footerRow, 1, 4, fitted("atlas_return", "return_task", 1, 4),
                    () -> assign("", 0), () -> !this.busy && canReturnTask()).withHint(label("atlas_return_hint"));
        } else {
            FlatButton takeOrReturn = action(footerRow, 0, 4, fitted("assign_self", "atlas_take_short", 0, 4), () -> {
                if (canReturnTask()) {
                    assign("", 0);
                } else {
                    chooseCollector(this.account.nick());
                }
            }, () -> !this.busy && (canReturnTask() || availableResource() && canAssign()));
            this.controls.add(() -> takeOrReturn.setMessage(label(canReturnTask()
                    ? fitted("atlas_return", "return_task", 0, 4) : fitted("assign_self", "atlas_take_short", 0, 4))));
            takeOrReturn.withHint(label("atlas_return_hint"));
            action(footerRow, 1, 4, "assign", () -> chooseCollector(null), () -> material() != null && canAssign()
                    && (this.library.owner() || !material().collector().isEmpty())).withHint(label("assign_hint"));
        }
        action(footerRow, 2, 4, fitted("atlas_correct", "atlas_correct_short", 2, 4),
                this::openResourceCorrection, () -> !this.busy && correctionForSelectedMaterial() != null)
                .withHint(label("atlas_correct"));
        button(footerRow, 3, 4, fitted("outbox", "outbox_short", 3, 4), () -> navigate(Page.OUTBOX))
                .withHint(label("outbox"));
        this.amount = input(footerRow + 1, 0, 5, "amount", 24);
        Ui.hint(this.amount, label("amount_hint"));
        this.controls.add(() -> this.amount.setEditable(availableResource() && !this.busy));
        action(footerRow + 1, 1, 5, "stack", () -> fillAmount(false), this::availableResource);
        action(footerRow + 1, 2, 5, "remaining", () -> fillAmount(true), this::availableResource);
        action(footerRow + 1, 3, 5, "deliver", this::deliver,
                () -> availableResource() && enteredAmount() > 0 && enteredAmount() <= deliverable(material()) && !this.busy && DeltaOutbox.writable());
        action(footerRow + 1, 4, 5, "mark_collected", this::deliverRemaining,
                () -> availableResource() && !this.busy && DeltaOutbox.writable()).withHint(label("mark_collected_hint"));
        refreshMaterials();
    }

    private String filterKey() {
        return switch (this.filter) {
            case ALL -> fitted("filter_all", "filter_all_short", 2, 4);
            case MINE -> fitted("filter_mine", "filter_mine_short", 2, 4);
            case UNASSIGNED -> fitted("filter_unassigned", "filter_unassigned_short", 2, 4);
        };
    }

    private String fitted(String key, String shortKey, int col, int count) {
        return this.font.width(label(key)) + 8 <= cell(col, count) ? key : shortKey;
    }

    private void chooseCollector(String collector) {
        this.assignmentSource = this.page;
        this.initialCollector = collector;
        this.assignmentExpected = selectedMaterial().collector();
        show(Page.ASSIGN);
    }

    private void collectorPicker() {
        button(0, 0, 3, "back_project", () -> show(this.assignmentSource));
        action(0, 1, 3, "assign_confirm", () -> {
            String collector = this.collectors.selectedItem();
            long quantity = taskGoal();
            show(this.assignmentSource);
            assign(collector, quantity, this.assignmentExpected);
        }, () -> this.collectors.selectedItem() != null && canAssign() && taskGoal() > 0
                && taskGoal() <= remaining(selectedMaterial()));
        action(0, 2, 3, "unassign", () -> {
            show(this.assignmentSource);
            assign("", 0, this.assignmentExpected);
        }, () -> canAssign() && !selectedMaterial().collector().isEmpty());
        this.goal = input(2, 0, 1, "task_goal", 24);
        Ui.hint(this.goal, label("task_goal"));
        this.collectors = add(new ListPanel<String>(this.left, this.top + 3 * STEP, this.width,
                Math.max(2, this.height - 3 * STEP), Theme.ROW_HEIGHT, label("assign"),
                (g, f, nick, x, y, w, h, selected, hovered) ->
                        Ui.clipped(g, f, nick, x + 6, y + 7, w - 12, Theme.TEXT))
                .describe(nick -> nick).onSelect(nick -> updateControls()));
        refreshCollectors();
    }

    private void refreshCollectors() {
        if (this.collectors != null) {
            String selected = this.collectors.selectedItem();
            DeltaApi.Material resource = selectedMaterial();
            boolean choosingSelf = resource != null && resource.collector().isEmpty() && !this.library.owner();
            this.collectors.setItems(choosingSelf ? List.of(this.account.nick()) : this.library.members());
            if (selected == null && resource != null) {
                selected = this.initialCollector == null ? resource.collector() : this.initialCollector;
            }
            this.collectors.selectItem(selected);
        }
    }

    private void refreshProjects() {
        if (this.projects != null) {
            DeltaApi.Project selected = this.projects.selectedItem();
            String id = selected == null ? this.atlasSelection : selected.id();
            if (id == null) {
                id = this.projectId;
            }
            String selection = id;
            int scroll = this.projects.scroll();
            this.projects.setItems(this.library.projects().stream()
                    .filter(project -> search(project.name() + " " + project.owner() + " " + coordinates(project), this.projectQuery)).toList());
            this.projects.empty(label(this.projectQuery.isBlank() ? "empty" : "no_matches"),
                    label(this.projectQuery.isBlank() ? "empty_hint" : "search_hint"));
            this.projects.selectItem(this.projects.items().stream().filter(project -> project.id().equals(selection))
                    .findFirst().orElse(null));
            if (selected != null) {
                this.projects.setScroll(scroll);
            }
        }
    }

    private void refreshMaterials() {
        if (this.materials == null) {
            return;
        }
        int scroll = this.materials.scroll();
        boolean hadSelection = this.materials.selectedItem() != null;
        this.materials.setItems(this.details.materials().stream()
                .filter(item -> !this.hideDone || remaining(item) > 0)
                .filter(item -> switch (this.page == Page.TASKS ? Filter.MINE : this.filter) {
                    case ALL -> true;
                    case MINE -> item.collector().equals(this.account.nick());
                    case UNASSIGNED -> item.collector().isEmpty();
                })
                .filter(item -> search(item.name() + " " + item.item() + " " + item.collector(), this.resourceQuery))
                .toList());
        this.materials.empty(label(this.page == Page.TASKS && this.resourceQuery.isBlank() ? "no_tasks" : "no_matches"),
                label(this.page == Page.TASKS && this.resourceQuery.isBlank() ? "no_tasks_hint" : "search_hint"));
        this.materials.selectItem(selectedMaterial());
        if (hadSelection) {
            this.materials.setScroll(scroll);
        }
        updateControls();
    }

    private static boolean search(String text, String query) {
        return query.isBlank() || SettingsView.matches(text, query.strip());
    }

    private void refreshEvents() {
        if (this.events == null) {
            return;
        }
        this.events.setItems(this.details.history().stream().map(change -> historyLine(change, this.materialNames)).toList());
    }

    private static String historyLine(DeltaApi.Change change, Map<String, String> names) {
        String actor = change.actor() + " · " + label("action." + change.action()).getString();
        try {
            String timestamp = LocalDateTime.parse(change.time().replace(' ', 'T')).atOffset(ZoneOffset.UTC)
                    .atZoneSameInstant(ZoneId.systemDefault()).format(HISTORY_TIME);
            JsonObject detail = JsonParser.parseString(change.detail()).getAsJsonObject();
            String item = detail.has("item") ? detail.get("item").getAsString() : "";
            String material = names.getOrDefault(item, item);
            String text = switch (change.action()) {
                case "publish" -> detail.get("name").getAsString();
                case "project_edit" -> detail.get("name").getAsString() + " · "
                        + detail.get("x").getAsInt() + " " + detail.get("y").getAsInt() + " " + detail.get("z").getAsInt();
                case "assign" -> {
                    String collector = detail.get("collector").getAsString();
                    yield material + " → " + (collector.isEmpty() ? label("unassigned").getString() : collector);
                }
                case "deliver" -> material + " × " + detail.get("amount").getAsLong();
                case "correct_delivery" -> detail.get("nick").getAsString() + " · " + material + " −"
                        + detail.get("amount").getAsLong();
                case "point_add", "point_remove" -> detail.get("name").getAsString();
                case "build" -> detail.get("built").getAsLong() + " / " + detail.get("total").getAsLong();
                default -> "";
            };
            return timestamp + " · " + actor + " · " + text;
        } catch (RuntimeException invalidDetail) {
            return actor;
        }
    }

    private void renderProject(GuiGraphicsExtractor graphics, Font font, DeltaApi.Project project,
            int x, int y, int width, int height, boolean selected, boolean hovered) {
        int card = width - 6;
        x += 3;
        y += 3;
        graphics.fill(x, y, x + card, y + height - 6, hovered ? DeltaAtlas.PREVIEW : DeltaAtlas.SURFACE);
        graphics.outline(x, y, card, height - 6, selected ? DeltaAtlas.ACCENT : DeltaAtlas.BORDER);
        boolean compact = height < 60;
        int imageHeight = height - (compact ? 24 : 42);
        if (imageHeight >= 15) {
            DeltaAtlas.preview(graphics, font, this.atlasPreviews.get(previewKey(project)),
                    label(!PreviewService.enabled() ? "atlas_preview_disabled"
                            : this.previewRetries.containsKey(previewKey(project)) ? "atlas_preview_retry"
                            : "atlas_preview_empty").getString(), x + 4, y + 4, card - 8, imageHeight);
        }
        int titleY = y + Math.max(4, imageHeight + 7);
        Ui.clipped(graphics, font, project.name(), x + 5, titleY, card - 10, Theme.TEXT_BRIGHT);
        if (compact) {
            return;
        }
        Ui.clipped(graphics, font, coordinates(project), x + 5, titleY + 11, card - 10, DeltaAtlas.MUTED);
        int meterWidth = (card - 13) / 2;
        Ui.progress(graphics, x + 5, titleY + 21, meterWidth, 2,
                atlasRatio(project.collected(), project.required()), DeltaAtlas.ACCENT);
        Ui.progress(graphics, x + 8 + meterWidth, titleY + 21, meterWidth, 2,
                atlasRatio(project.built(), project.total()), 0xffca7888);
    }

    private static double atlasRatio(long done, long total) {
        return total == 0 ? 0 : (double) done / total;
    }

    private void renderMaterial(GuiGraphicsExtractor graphics, Font font, DeltaApi.Material item,
            int x, int y, int width, int height, boolean selected, boolean hovered) {
        Identifier id = Identifier.tryParse(item.item());
        if (id != null) {
            BuiltInRegistries.ITEM.getOptional(id).ifPresent(value ->
                    graphics.fakeItem(value.getDefaultInstance(), x + 6, y + 6));
        }
        String collector = item.collector().isEmpty() ? label("unassigned").getString() : item.collector();
        String count = label(remaining(item) == 0 ? "done" : "left", remaining(item)).getString();
        int right = x + width - 7;
        int nameWidth = Math.max(35, width - 38 - font.width(count));
        Ui.clipped(graphics, font, item.name(), x + 27, y + 4, nameWidth, Theme.TEXT_BRIGHT);
        String assignment = item.goal() > 0 ? " · " + label("task_progress", item.completed(), item.goal()).getString() : "";
        Ui.clipped(graphics, font, collector + assignment + " · " + item.collected() + " / " + item.required(),
                x + 27, y + 16, width - 35, Theme.TEXT_DIM);
        Ui.right(graphics, font, count, right, y + 4, remaining(item) == 0 ? Theme.SUCCESS : Theme.TEXT);
    }

    private static Component progress(DeltaApi.Project project) {
        return label("progress", percentage(project.built(), project.total()),
                percentage(project.collected(), project.required()));
    }

    private static long percentage(long done, long total) {
        if (total <= 0) {
            return 0;
        }
        return done >= total ? 100 : (long) (100.0 * done / total);
    }

    private void connect(String url) {
        run(() -> DeltaApi.configure(url.isEmpty() ? DEFAULT_URL : url), next -> {
            clearSession();
            this.profile = next;
            cachedProfile = next;
            sync();
        });
    }

    private void sync() {
        DeltaApi.Profile connection = this.profile;
        if (connection == null || this.busy) {
            return;
        }
        if (!active() || this.page == Page.PROFILE) {
            String nick = this.minecraft.getUser().getName();
            run(() -> DeltaApi.login(connection, nick, this.proof),
                    state -> {
                        this.account = state;
                        this.profile = new DeltaApi.Profile(connection.url(), state.token());
                        HubScreen.deltaAuthorized(active());
                        if (active()) {
                            DeltaOutbox.authorize(this.minecraft.getUser().getProfileId(), this.profile);
                        }
                        this.status = switch (state.status()) {
                            case "pending" -> label("pending");
                            case "active" -> Component.empty();
                            default -> label("error.blocked");
                        };
                        if (active()) {
                            show(Page.LIBRARY);
                            rememberSession();
                            refreshLibrary();
                        } else {
                            show(Page.PROFILE);
                        }
                    });
            return;
        }
        refreshLibrary();
    }

    private record Snapshot(DeltaApi.Library library, DeltaApi.Details details, DeltaApi.AccessRoster roster) {}

    private void refreshLibrary() {
        refreshLibrary(false);
    }

    private void refreshLibrary(boolean background) {
        DeltaApi.Profile connection = this.profile;
        boolean requests = this.page == Page.REQUESTS;
        String selected = requests || this.page == Page.GLOBAL_OUTBOX ? null : this.projectId;
        run(() -> {
            DeltaApi.Library snapshot = DeltaApi.request(connection, "list", Map.of(), DeltaApi.Library.class);
            DeltaApi.Details detail = null;
            if (selected != null && snapshot.projects().stream().anyMatch(project -> project.id().equals(selected))) {
                try {
                    detail = DeltaApi.request(connection, "details", Map.of("id", selected), DeltaApi.Details.class);
                } catch (DeltaApi.Rejected error) {
                    if (!"project_missing".equals(error.code())) {
                        throw error;
                    }
                    snapshot = withoutProject(snapshot, selected);
                }
            }
            DeltaApi.AccessRoster roster = requests && snapshot.owner()
                    ? DeltaApi.request(connection, "admin_list", Map.of(), DeltaApi.AccessRoster.class) : null;
            return new Snapshot(snapshot, detail, roster);
        }, snapshot -> {
            boolean roleChanged = this.library.owner() != snapshot.library().owner();
            this.library = snapshot.library();
            DeltaNavigation.reconcileProjects(this.library.projects());
            DeltaApi.Project latest = selectedProject();
            if (this.page == Page.PROJECT_SETTINGS && this.editedProject != null && latest != null
                    && this.editedProject.name().equals(latest.name())
                    && this.editedProject.location().equals(latest.location())) {
                this.editedProject = latest;
            }
            if (selected != null && selected.equals(this.projectId) && selectedProject() == null) {
                boolean projectOpen = this.page != Page.LIBRARY && this.page != Page.PROFILE
                        && this.page != Page.LOCAL_UPLOAD && this.page != Page.GLOBAL_OUTBOX;
                resetSelectedProject();
                if (projectOpen) {
                    this.status = label("error.project_missing");
                    show(Page.LIBRARY);
                }
            }
            if (this.page == Page.REQUESTS) {
                if (!this.library.owner()) {
                    this.accessEntries = List.of();
                    show(Page.LIBRARY);
                } else if (snapshot.roster() != null) {
                    this.accessEntries = snapshot.roster().entries();
                    refreshAccessList();
                }
            } else if (roleChanged && (this.page == Page.LIBRARY || this.page == Page.OVERVIEW
                    || this.page == Page.MATERIALS || this.page == Page.TASKS || this.page == Page.POINTS
                    || this.page == Page.DELIVERIES || this.page == Page.HISTORY || this.page == Page.OUTBOX)) {
                show(this.page);
            }
            refreshProjects();
            if (snapshot.details() != null && selected.equals(this.projectId)) {
                this.details = snapshot.details();
                DeltaNavigation.reconcilePoints(selected, this.details.points());
                Map<String, String> names = new HashMap<>();
                this.details.materials().forEach(item -> names.put(item.item(), item.name()));
                this.materialNames = names;
                refreshMaterials();
                refreshDeliveries();
                refreshCollectors();
                refreshPoints();
                refreshOutbox();
                refreshEvents();
            }
            updateControls();
        }, background);
    }

    private static DeltaApi.Library withoutProject(DeltaApi.Library library, String id) {
        return new DeltaApi.Library(library.projects().stream().filter(project -> !project.id().equals(id)).toList(),
                library.members(), library.owner());
    }

    private void resetSelectedProject() {
        this.projectId = null;
        this.itemId = null;
        this.editedProject = null;
        this.details = new DeltaApi.Details(List.of(), List.of(), List.of(), List.of());
        this.materialNames = Map.of();
        this.resourceQuery = "";
    }

    private void openProject() {
        if (this.projects == null || this.projects.selectedItem() == null || this.busy) {
            return;
        }
        openProject(this.projects.selectedItem().id(), Page.OVERVIEW);
    }

    private void cycleResourceProject(boolean previous) {
        List<DeltaApi.Project> choices = this.library.projects();
        if (this.busy || choices.size() < 2) {
            return;
        }
        int index = choices.indexOf(selectedProject());
        int next = index < 0 ? 0 : Math.floorMod(index + (previous ? -1 : 1), choices.size());
        openProject(choices.get(next).id(), this.page);
    }

    private void openProject(String selected, Page destination) {
        if (!selected.equals(this.projectId)) {
            this.resourceQuery = "";
            this.itemId = null;
        }
        this.projectId = selected;
        this.details = new DeltaApi.Details(List.of(), List.of(), List.of(), List.of());
        this.materialNames = Map.of();
        this.status = Component.empty();
        show(destination);
        sync();
    }

    private DeltaApi.Project selectedProject() {
        return this.library.projects().stream().filter(project -> project.id().equals(this.projectId)).findFirst().orElse(null);
    }

    private void publish() {
        try {
            DeltaSchematics.Publication snapshot = DeltaSchematics.capture(this.minecraft, this.uploads.selectedItem());
            DeltaApi.Profile connection = this.profile;
            String request = UUID.randomUUID().toString();
            run(() -> send(connection, "publish", snapshot.payload(request)), created -> {
                resetSelectedProject();
                this.projectQuery = "";
                this.projectId = created.id();
                this.atlasSelection = created.id();
                this.status = label("project_published", snapshot.name());
                show(Page.OVERVIEW);
                refreshLibrary();
            });
        } catch (DeltaApi.Rejected error) {
            failed(error);
        }
    }

    private void place() {
        place(selectedProject());
    }

    private void place(DeltaApi.Project project) {
        if (project == null || !DeltaSchematics.sameWorld(this.minecraft, project)) {
            this.status = label("error.wrong_world");
            return;
        }
        DeltaApi.Profile connection = this.profile;
        Path file = DeltaSchematics.file(connection, project);
        for (SchematicPlacement placement : PlacementManager.get().placements()) {
            if (PlacementManager.resolve(placement.file()).equals(file)) {
                if (placement.loadState() == SchematicPlacement.LoadState.FAILED) {
                    PlacementManager.get().remove(placement);
                    break;
                }
                try {
                    DeltaSchematics.selectPlacement(project, placement);
                    this.status = label("placed");
                } catch (DeltaApi.Rejected error) {
                    failed(error);
                }
                return;
            }
        }
        this.minecraft.gui.setScreen(new DeltaDownloadScreen(this.screen, connection, project, file,
                () -> this.status = label("placed")));
    }

    private void copyCoordinates() {
        copyCoordinates(selectedProject());
    }

    private void copyCoordinates(DeltaApi.Project project) {
        if (project != null) {
            this.minecraft.keyboardHandler.setClipboard(coordinates(project));
            this.status = label("coordinates_copied");
        }
    }

    private static String coordinates(DeltaApi.Project project) {
        return project.location().coordinates();
    }

    private void sendBuild() {
        DeltaApi.Project project = selectedProject();
        if (project == null || !DeltaSchematics.sameWorld(this.minecraft, project)) {
            this.status = label("error.wrong_world");
            return;
        }
        try {
            long correct = DeltaSchematics.checkedProgress(this.minecraft, project, DeltaSchematics.file(this.profile, project));
            Map<String, Object> values = new HashMap<>(Map.of("revision", project.revision(), "built", correct));
            if (project.placement() != null) {
                values.put("placement", project.placement());
            }
            mutate("build", values);
        } catch (DeltaApi.Rejected error) {
            failed(error);
        }
    }

    private boolean canReturnTask() {
        DeltaApi.Material item = material();
        return item != null && !item.collector().isEmpty()
                && (this.library.owner() || item.collector().equals(this.account.nick()));
    }

    private boolean canAssign() {
        DeltaApi.Material item = selectedMaterial();
        return !this.busy && item != null && (this.library.owner()
                || item.collector().isEmpty() || item.collector().equals(this.account.nick()));
    }

    private long taskGoal() {
        DeltaApi.Material item = selectedMaterial();
        if (item == null) {
            return 0;
        }
        return this.goal.getValue().isBlank() ? remaining(item)
                : CountParser.parse(this.goal.getValue(), stackSize(item));
    }

    private void assign(String nick, long quantity) {
        DeltaApi.Material item = selectedMaterial();
        if (item != null) {
            assign(nick, quantity, item.collector());
        }
    }

    private void assign(String nick, long quantity, String expected) {
        DeltaApi.Material item = selectedMaterial();
        if (item != null) {
            mutate("assign", Map.of("item", item.item(), "collector", nick, "goal", quantity, "expected", expected));
        }
    }

    private void deliver() {
        queueDelivery(material(), enteredAmount());
    }

    private void deliverRemaining() {
        DeltaApi.Material item = material();
        if (item != null) {
            queueDelivery(item, deliverable(item));
        }
    }

    private void queueDelivery(DeltaApi.Material item, long count) {
        String project = this.projectId;
        if (!active() || this.busy || project == null || item == null || count <= 0 || count > deliverable(item)) {
            this.status = label("error.invalid_amount");
            return;
        }
        EditBox field = this.amount;
        DeltaOutbox.enqueue(this.minecraft, this.profile, project, item.item(), count, saved -> {
            if (visible() && project.equals(this.projectId)) {
                if (saved && this.amount == field && item.item().equals(this.itemId)) {
                    field.setValue("");
                }
                this.status = saved ? Component.empty() : label("error.queue_save");
            }
        });
    }

    private DeltaApi.Material selectedMaterial() {
        return this.details.materials().stream().filter(item -> item.item().equals(this.itemId)).findFirst().orElse(null);
    }

    private DeltaApi.Material material() {
        return this.materials == null ? null : this.materials.selectedItem();
    }

    private boolean availableResource() {
        DeltaApi.Material selected = material();
        return selected != null && deliverable(selected) > 0;
    }

    private long deliverable(DeltaApi.Material item) {
        long pending = queuedDeliveries().stream().filter(row -> row.item().equals(item.item()) && row.error().isEmpty())
                .mapToLong(DeltaOutbox.Delivery::amount).sum();
        return Math.max(0, remaining(item) - pending);
    }

    private static long remaining(DeltaApi.Material item) {
        return Math.max(0, item.required() - item.collected());
    }

    private static int stackSize(DeltaApi.Material item) {
        return stackSize(item.item());
    }

    private static int stackSize(String item) {
        Identifier id = Identifier.tryParse(item);
        return id == null ? 64 : BuiltInRegistries.ITEM.getOptional(id)
                .map(value -> value.getDefaultInstance().getMaxStackSize()).orElse(64);
    }

    private long enteredAmount() {
        DeltaApi.Material selected = material();
        return selected == null || this.amount == null ? 0 : CountParser.parse(this.amount.getValue(), stackSize(selected));
    }

    private void fillAmount(boolean all) {
        DeltaApi.Material selected = material();
        long quantity = all ? deliverable(selected) : Math.max(0, enteredAmount()) + stackSize(selected);
        this.amount.setValue(Long.toString(Math.min(quantity, deliverable(selected))));
        updateControls();
    }

    private void mutate(String action, Map<String, ?> values) {
        DeltaApi.Profile connection = this.profile;
        Map<String, Object> request = new HashMap<>(values);
        request.put("id", this.projectId);
        request.put("request", UUID.randomUUID().toString());
        run(() -> send(connection, action, request), ignored -> {
            if ("point_add".equals(action) && this.pointName != null) {
                this.pointName.setValue("");
            }
            if ("correct_delivery".equals(action) && this.reduction != null) {
                this.reduction.setValue("");
            }
            this.status = switch (action) {
                case "project_edit" -> label("project_saved");
                case "project_delete" -> label("project_deleted");
                case "point_add" -> label("point_saved");
                case "point_remove" -> label("point_removed");
                case "correct_delivery" -> label("reduction_saved");
                case "assign" -> label("".equals(values.get("collector")) ? "atlas_task_returned" : "assignment_saved");
                case "build" -> label("build_saved");
                default -> Component.empty();
            };
            if ("project_edit".equals(action)) {
                this.editedProject = null;
                show(Page.OVERVIEW);
            } else if ("project_delete".equals(action)) {
                this.library = withoutProject(this.library, (String) request.get("id"));
                resetSelectedProject();
                show(Page.LIBRARY);
            }
            refreshLibrary();
        });
    }

    private static DeltaApi.Acknowledgment send(DeltaApi.Profile connection, String action, Map<String, ?> request)
            throws IOException, InterruptedException {
        try {
            return DeltaApi.request(connection, action, request, DeltaApi.Acknowledgment.class);
        } catch (IOException first) {
            if (first instanceof DeltaApi.Rejected rejected && !rejected.retryable()) {
                throw first;
            }
            return DeltaApi.request(connection, action, request, DeltaApi.Acknowledgment.class);
        }
    }

    private <T> void run(Callable<T> task, Consumer<T> done) {
        run(task, done, false);
    }

    private <T> void run(Callable<T> task, Consumer<T> done, boolean background) {
        if (this.busy || background && this.refreshing) {
            return;
        }
        if (background) {
            this.refreshing = true;
        } else {
            this.busy = true;
            ++this.requestGeneration;
        }
        long generation = this.requestGeneration;
        Workers.io().execute(() -> {
            try {
                T result = task.call();
                this.minecraft.execute(() -> finishRequest(background, generation, () -> done.accept(result)));
            } catch (Exception error) {
                this.minecraft.execute(() -> finishRequest(background, generation, () -> {
                    if (!background || error instanceof DeltaApi.Rejected rejected
                            && ("hidden".equals(rejected.code()) || "owner_required".equals(rejected.code()))) {
                        failed(error);
                    }
                }));
            }
        });
    }

    private void finishRequest(boolean background, long generation, Runnable completion) {
        if (background) {
            this.refreshing = false;
        } else {
            this.busy = false;
        }
        if (visible() && generation == this.requestGeneration && !this.busy) {
            completion.run();
        }
    }

    private void failed(Exception error) {
        if (error instanceof DeltaApi.Rejected rejection) {
            this.status = label("error." + rejection.code());
            if ("assignment_changed".equals(rejection.code()) || "project_missing".equals(rejection.code())
                    || "refresh_progress".equals(rejection.code())) {
                refreshLibrary(true);
            }
            if ("hidden".equals(rejection.code()) && active()) {
                clearSession();
                show(Page.PROFILE);
                sync();
            } else if ("owner_required".equals(rejection.code()) && this.page == Page.REQUESTS) {
                this.library = new DeltaApi.Library(this.library.projects(), this.library.members(), false);
                this.accessEntries = List.of();
                show(Page.LIBRARY);
            }
        } else {
            this.status = label("error.network");
            LitematicaPlusClient.LOGGER.warn("Delta request failed", error);
        }
    }

    private boolean visible() {
        return this.minecraft.gui.screen() == this.screen && this.screen.owns(this);
    }

    private boolean active() {
        return this.account != null && "active".equals(this.account.status());
    }

    private void rememberSession() {
        Page resumePage = switch (this.page) {
            case PROFILE -> Page.LIBRARY;
            case ASSIGN -> this.assignmentSource;
            case PROJECT_SETTINGS, PROJECT_DELETE -> Page.OVERVIEW;
            case LOCAL_UPLOAD, GLOBAL_OUTBOX -> Page.LIBRARY;
            default -> this.page;
        };
        cachedSession = new HubSession(this.minecraft.getUser().getProfileId(), this.profile, this.account,
                resumePage, this.projectId, this.itemId, this.filter, this.resourceQuery, this.hideDone);
    }

    private void clearSession() {
        cachedSession = null;
        HubScreen.deltaAuthorized(false);
        DeltaOutbox.revoke(this.profile);
        DeltaNavigation.clear();
        this.atlasPreviews.clear();
        this.previewRetries.clear();
        this.atlasSelection = null;
        if (this.profile != null) {
            this.profile = new DeltaApi.Profile(this.profile.url(), "");
        }
        this.account = null;
        this.projectId = null;
        this.itemId = null;
        clearProjectData();
    }

    private void clearProjectData() {
        this.library = new DeltaApi.Library(List.of(), List.of(), false);
        this.details = new DeltaApi.Details(List.of(), List.of(), List.of(), List.of());
        this.materialNames = Map.of();
        this.accessEntries = List.of();
        this.blockTarget = null;
    }

    @Override
    void closed() {
        if (active()) {
            rememberSession();
        }
        clearProjectData();
        this.status = Component.empty();
        this.ticks = 0;
    }

    @Override
    void tick() {
        if (this.ticks == 0) {
            if (this.profile == null) {
                run(DeltaApi::load, loaded -> {
                    cachedProfile = loaded;
                    this.profile = loaded;
                    show(Page.PROFILE);
                    sync();
                });
            } else if (active() && this.page != Page.PROFILE) {
                refreshLibrary();
            }
        }
        if (active() && this.outboxVersion != DeltaOutbox.version()) {
            this.outboxVersion = DeltaOutbox.version();
            refreshOutbox();
            if (this.page != Page.PROFILE && this.profile != null) {
                refreshLibrary(true);
            }
        }
        loadVisiblePreview();
        int cadence = this.page == Page.PROFILE ? 600 : 100;
        if (++this.ticks % cadence == 0 && this.profile != null && (this.page != Page.PROFILE || !active())
                && (this.page != Page.PROFILE || !HubScreen.typing(this.screen.getFocused()))) {
            if (active()) {
                refreshLibrary(true);
            } else {
                sync();
            }
        }
        updateControls();
    }

    @Override
    Component summary() {
        if (this.busy) {
            return label("loading");
        }
        if (this.page == Page.PROFILE || !this.status.getString().isEmpty()) {
            return this.status;
        }
        if (DeltaOutbox.loadFailed()) {
            return label("error.queue_load");
        }
        DeltaApi.Project project = selectedProject();
        List<DeltaOutbox.Delivery> queue = displayedDeliveries();
        if (this.page == Page.LIBRARY) {
            queue = DeltaOutbox.entries(this.minecraft.getUser().getProfileId(), this.profile, null);
        }
        long pending = queue.stream().filter(entry -> entry.error().isEmpty()).count();
        if (!queue.isEmpty()) {
            return label("outbox_summary", pending, queue.size() - pending);
        }
        return project == null || this.page == Page.LIBRARY || this.page == Page.GLOBAL_OUTBOX
                ? label("online", this.account.nick()) : progress(project);
    }

    private void show(Page next) {
        this.page = next;
        this.screen.rebuildNow(() -> null);
    }

    private void navigate(Page next) {
        this.status = Component.empty();
        this.blockTarget = null;
        show(next);
    }

    private EditBox input(int row, int col, int count, String key, int length) {
        return field(slot(col, count), this.top + row * STEP, cell(col, count), "", label(key), length);
    }

    private FlatButton button(int row, int col, int count, String key, Runnable action) {
        return add(FlatButton.secondary(slot(col, count), this.top + row * STEP, cell(col, count), label(key),
                button -> action.run()));
    }

    private FlatButton action(int row, int col, int count, String key, Runnable action, BooleanSupplier enabled) {
        FlatButton widget = button(row, col, count, key, () -> {
            if (enabled.getAsBoolean()) {
                action.run();
            }
        });
        this.controls.add(() -> widget.active = enabled.getAsBoolean());
        return widget;
    }

    private void updateControls() {
        this.controls.forEach(Runnable::run);
    }

    private int slot(int column, int count) {
        return this.left + (this.width + Theme.GAP) * column / count;
    }

    private int cell(int column, int count) {
        return slot(column + 1, count) - slot(column, count) - Theme.GAP;
    }

    @Override
    void extract(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
        if (this.page == Page.PROFILE) {
            DeltaAtlas.surface(graphics, this.left, this.top, this.width, 3 * STEP - 3);
            Ui.clipped(graphics, this.font, label("atlas_access_title").getString(),
                    this.left + 8, this.top + 7, this.width - 16, DeltaAtlas.ACCENT);
            Ui.clipped(graphics, this.font, label("account", this.minecraft.getUser().getName()).getString(),
                    this.left + 8, this.top + STEP + 2, this.width - 16, Theme.TEXT_BRIGHT);
            Component detail = !this.status.getString().isEmpty() ? this.status
                    : active() ? label("atlas_access_ready") : label("connection_hint");
            Ui.wrapped(graphics, this.font, detail, this.left + 8, this.top + 4 * STEP + 3,
                    this.width - 16, 4, DeltaAtlas.MUTED, mouseX, mouseY);
        } else if (this.page == Page.LIBRARY) {
            int y = this.top + this.atlasActionRow * STEP - 25;
            DeltaAtlas.surface(graphics, this.left, y, this.width, 22);
            DeltaApi.Project project = this.projects.selectedItem();
            Ui.clipped(graphics, this.font, project == null ? label("atlas_select").getString() : project.name(),
                    this.left + 6, y + 2, this.width - 12, DeltaAtlas.ACCENT);
            if (project != null) {
                Ui.clipped(graphics, this.font, progress(project).getString() + " · " + coordinates(project),
                        this.left + 6, y + 12, this.width - 12, DeltaAtlas.MUTED);
            }
        } else if (this.page == Page.ASSIGN) {
            DeltaApi.Material resource = selectedMaterial();
            if (resource != null) {
                Ui.clipped(graphics, this.font, label("assign_item", resource.name()).getString(),
                        this.left, this.top + STEP + 4, this.width, Theme.TEXT_BRIGHT);
            }
        } else if (this.page == Page.GLOBAL_OUTBOX) {
            Ui.clipped(graphics, this.font, label("outbox").getString(), slot(1, 3), this.top + 6,
                    this.width - cell(0, 3) - Theme.GAP, Theme.TEXT_BRIGHT);
        } else if (this.page == Page.LOCAL_UPLOAD) {
            Ui.clipped(graphics, this.font, label("upload_title").getString(), slot(1, 3), this.top + 6,
                    cell(1, 3), Theme.TEXT_BRIGHT);
        } else if (this.page == Page.PROJECT_DELETE) {
            DeltaApi.Project project = selectedProject();
            if (project != null) {
                Ui.wrapped(graphics, this.font, label("delete_project_question", project.name()), this.left,
                        this.top + 4, this.width, 2, Theme.TEXT_BRIGHT, mouseX, mouseY);
                Ui.wrapped(graphics, this.font, label("delete_project_hint"), this.left, this.top + STEP + 6,
                        this.width, 3, Theme.TEXT_DIM, mouseX, mouseY);
            }
        } else if (this.page == Page.PROJECT_SETTINGS) {
            Ui.clipped(graphics, this.font, label("edit_project").getString(), slot(1, 3), this.top + 6,
                    cell(1, 3), Theme.TEXT_BRIGHT);
            Ui.wrapped(graphics, this.font, label("edit_project_hint"), this.left, this.top + 5 * STEP + 2,
                    this.width, 3, Theme.TEXT_DIM, mouseX, mouseY);
        } else if (this.page == Page.REQUESTS) {
            int titleX = slot(1, 3);
            Ui.clipped(graphics, this.font, label("requests").getString(), titleX, this.top + 6,
                    cell(1, 3), Theme.TEXT_BRIGHT);
        } else if (this.page != Page.LIBRARY) {
            DeltaApi.Project project = selectedProject();
            if (project != null) {
                int titleX = slot(1, 4);
                int rightEdge = this.page == Page.OVERVIEW ? slot(2, 4) - Theme.GAP
                        : this.library.owner() ? slot(3, 4) - Theme.GAP : this.left + this.width;
                if (this.resourceProjectButton == null) {
                    Ui.clipped(graphics, this.font, project.name(), titleX, this.top + 6, rightEdge - titleX,
                            Theme.TEXT_BRIGHT);
                }
                if (this.page == Page.OVERVIEW) {
                    extractOverview(graphics, project);
                }
            }
        }
    }

    private void extractOverview(GuiGraphicsExtractor graphics, DeltaApi.Project project) {
        boolean compact = projectContentRow() == 3;
        int y = this.top + projectContentRow() * STEP;
        int contentX = this.left + 7;
        int contentWidth = this.width - 14;
        Ui.panel(graphics, this.left, y, this.width, compact ? 67 : 91);
        String dimensionKey = "litematicaplus.dimension." + project.dimension().replace(':', '.');
        Component dimension = Language.getInstance().has(dimensionKey) ? Component.translatable(dimensionKey)
                : Component.literal(project.dimension());
        Ui.clipped(graphics, this.font, label("location", coordinates(project), dimension).getString(),
                contentX, y + 7, contentWidth, Theme.TEXT_BRIGHT);
        String world = project.world();
        int suffix = world.indexOf("|seed:");
        if (suffix >= 0) {
            world = world.substring(0, suffix);
        }
        if (world.startsWith("singleplayer:")) {
            world = world.substring("singleplayer:".length());
        }
        Ui.clipped(graphics, this.font, label("owner", project.owner(), world).getString(),
                contentX, y + 20, contentWidth, Theme.TEXT_DIM);
        progressLine(graphics, "build_progress", project.built(), project.total(), contentX,
                y + (compact ? 31 : 38), contentWidth);
        progressLine(graphics, "resource_progress", project.collected(), project.required(), contentX,
                y + (compact ? 49 : 62), contentWidth);
    }

    private void progressLine(GuiGraphicsExtractor graphics, String key, long done, long total, int x, int y, int width) {
        Ui.clipped(graphics, this.font, label(key, done, total, percentage(done, total)).getString(),
                x, y, width, Theme.TEXT_BRIGHT);
        Ui.progress(graphics, x, y + 12, width, 4, total == 0 ? 0.0 : (double) done / total, Theme.SUCCESS);
    }

    static Component label(String key, Object... args) {
        return Component.translatable("litematicaplus.delta." + key, args);
    }
}
