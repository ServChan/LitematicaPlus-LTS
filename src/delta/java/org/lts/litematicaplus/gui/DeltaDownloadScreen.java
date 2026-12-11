package org.lts.litematicaplus.gui;

import java.nio.file.Path;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.lts.litematicaplus.LitematicaPlusClient;
import org.lts.litematicaplus.placement.PlacementManager;
import org.lts.litematicaplus.placement.SchematicPlacement;
import org.lts.litematicaplus.util.Workers;

final class DeltaDownloadScreen extends Screen {
    private enum Phase { CONNECTING, DOWNLOADING, VERIFYING, PLACING, FAILED }

    private record Progress(Phase phase, long received, long total) {}

    private final Screen parent;
    private final DeltaApi.Profile connection;
    private final DeltaApi.Project project;
    private final Path file;
    private final Runnable placed;
    private volatile Progress progress = new Progress(Phase.CONNECTING, 0, -1);
    private volatile boolean cancelled;
    private boolean started;
    private Component error = Component.empty();
    private SchematicPlacement placement;
    private long placingSince;
    private FlatButton back;
    private int panelX;
    private int panelY;
    private int panelWidth;

    DeltaDownloadScreen(Screen parent, DeltaApi.Profile connection, DeltaApi.Project project, Path file,
            Runnable placed) {
        super(label("download_title"));
        this.parent = parent;
        this.connection = connection;
        this.project = project;
        this.file = file;
        this.placed = placed;
    }

    @Override
    protected void init() {
        this.panelWidth = Math.min(380, this.width - 24);
        this.panelX = (this.width - this.panelWidth) / 2;
        this.panelY = (this.height - 104) / 2;
        boolean failed = this.progress.phase() == Phase.FAILED;
        this.back = addRenderableWidget(FlatButton.secondary(this.panelX + 12, this.panelY + 73,
                this.panelWidth - 24, label(failed ? "download_back" : "download_cancel"), button -> onClose()));
        if (!this.started) {
            this.started = true;
            Workers.io().execute(this::download);
        }
    }

    private void download() {
        try {
            DeltaSchematics.Download data = DeltaSchematics.fetch(this.connection, this.project, this.file,
                    (received, total) -> this.progress = new Progress(Phase.DOWNLOADING, received, total),
                    () -> this.progress = new Progress(Phase.VERIFYING, 0, 0), () -> this.cancelled);
            this.minecraft.execute(() -> createPlacement(data));
        } catch (Exception exception) {
            if (exception instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            this.minecraft.execute(() -> {
                if (!this.cancelled) {
                    String code = exception instanceof DeltaApi.Rejected rejected ? rejected.code() : "download_failed";
                    if ("hidden".equals(code)) {
                        DeltaOutbox.revoke(this.connection);
                        DeltaNavigation.clear();
                    }
                    fail(code);
                    LitematicaPlusClient.LOGGER.warn("Delta schematic download failed", exception);
                }
            });
        }
    }

    private void createPlacement(DeltaSchematics.Download data) {
        if (this.cancelled || this.minecraft.gui.screen() != this) {
            return;
        }
        if (!DeltaSchematics.sameWorld(this.minecraft, this.project)) {
            fail("wrong_world");
            return;
        }
        this.progress = new Progress(Phase.PLACING, 0, 0);
        this.placingSince = System.nanoTime();
        this.placement = PlacementManager.get().createEmbedded(data.file(), data.placement());
        PlacementManager.get().rename(this.placement, this.project.name());
        PlacementManager.get().setLocked(this.placement, true);
    }

    @Override
    public void tick() {
        if (this.placement == null || this.progress.phase() != Phase.PLACING) {
            return;
        }
        if (!DeltaSchematics.sameWorld(this.minecraft, this.project)) {
            discardPlacement();
            fail("wrong_world");
            return;
        }
        if (!PlacementManager.get().placements().contains(this.placement)) {
            this.placement = null;
            fail("download_load_failed");
            return;
        }
        switch (this.placement.loadState()) {
            case LOADING -> {
                if (System.nanoTime() - this.placingSince >= java.time.Duration.ofSeconds(60).toNanos()) {
                    discardPlacement();
                    fail("download_load_timeout");
                }
            }
            case FAILED -> {
                discardPlacement();
                fail("download_load_failed");
            }
            case READY -> {
                this.placement = null;
                this.minecraft.gui.setScreen(this.parent);
                this.placed.run();
            }
        }
    }

    private void fail(String code) {
        this.error = label("error." + code);
        this.progress = new Progress(Phase.FAILED, 0, 0);
        this.back.setMessage(label("download_back"));
        this.back.active = true;
    }

    boolean receiving() {
        Progress current = this.progress;
        return current.phase() == Phase.DOWNLOADING && current.received() > 0 && current.received() < current.total();
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics) {
        int mouseX = graphics.mouseX();
        int mouseY = graphics.mouseY();
        float delta = graphics.partialTicks();
        Progress current = this.progress;
        Ui.panel(graphics, this.panelX, this.panelY, this.panelWidth, 104);
        int x = this.panelX + 12;
        int y = this.panelY;
        int width = this.panelWidth - 24;
        Ui.clipped(graphics, this.font, this.title.getString(), x, y + 10, width, Theme.TEXT_BRIGHT);
        Ui.clipped(graphics, this.font, this.project.name(), x, y + 25, width, Theme.TEXT_DIM);
        Component description = switch (current.phase()) {
            case CONNECTING -> label("download_connecting");
            case DOWNLOADING -> current.total() > 0
                    ? label("download_bytes", current.received() * 100 / current.total(), kib(current.received()),
                            kib(current.total()))
                    : label("download_bytes_unknown", kib(current.received()));
            case VERIFYING -> label("download_verifying");
            case PLACING -> label("download_placing");
            case FAILED -> this.error;
        };
        Ui.clipped(graphics, this.font, description.getString(), x, y + 42, width,
                current.phase() == Phase.FAILED ? Theme.WARNING : Theme.TEXT);
        double fraction = switch (current.phase()) {
            case DOWNLOADING -> current.total() > 0 ? (double) current.received() / current.total() : 0;
            case VERIFYING, PLACING -> 1;
            default -> 0;
        };
        Ui.progress(graphics, x, y + 57, width, 5, fraction, Theme.SUCCESS);
        super.extractRenderState(graphics);
    }

    private static String kib(long bytes) {
        return java.text.NumberFormat.getNumberInstance().format(bytes / 1024.0);
    }

    @Override
    public void onClose() {
        this.minecraft.gui.setScreen(this.parent);
    }

    @Override
    public void removed() {
        this.cancelled = true;
        discardPlacement();
        super.removed();
    }

    private void discardPlacement() {
        if (this.placement != null) {
            PlacementManager.get().remove(this.placement);
            this.placement = null;
        }
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    private static Component label(String key, Object... values) {
        return Component.translatable("litematicaplus.delta." + key, values);
    }
}
