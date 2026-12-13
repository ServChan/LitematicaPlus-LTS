package org.lts.litematicaplus.materials;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.function.Supplier;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.Item;
import org.lts.litematicaplus.placement.SchematicPlacement;

public final class ContainerHub {
    public record Project(String id, String name, boolean matchesPlacement) {}
    public record Storage(String world, String dimension, BlockPos first, BlockPos second) {}
    public record Resources(Map<Item, Long> remaining, Map<Item, Long> credited) {}

    public interface Connection {
        boolean active();

        CompletableFuture<List<Project>> projects(SchematicPlacement placement);

        CompletableFuture<Resources> resources(Project project, Storage storage);

        void submit(Project project, Storage storage, Item item, long amount, long stock, Consumer<Boolean> saved);
    }

    private static Supplier<Connection> connect;
    private final Minecraft minecraft;
    private final Runnable changed;
    private Connection connection;
    private List<Project> projects = List.of();
    private Project project;
    private Map<Item, Long> remaining = Map.of();
    private Map<Item, Long> credited = Map.of();
    private Storage storage;
    private Component status = Component.empty();
    private boolean busy;
    private boolean ready;
    private long generation;

    public static void register(Supplier<Connection> provider) {
        connect = provider;
    }

    static boolean installed() {
        return connect != null;
    }

    ContainerHub(Minecraft minecraft, Runnable changed) {
        this.minecraft = minecraft;
        this.changed = changed;
    }

    void open(SchematicPlacement placement, Storage storage) {
        this.storage = storage;
        this.connection = connect.get();
        this.projects = List.of();
        this.project = null;
        this.remaining = Map.of();
        this.credited = Map.of();
        this.ready = false;
        long request = ++this.generation;
        if (storage == null) {
            status("unknown_storage", false);
            return;
        }
        if (this.connection == null || !this.connection.active()) {
            status("connect", false);
            return;
        }
        status("loading", true);
        this.connection.projects(placement).whenComplete((result, error) -> this.minecraft.execute(() -> {
            if (request != this.generation) {
                return;
            }
            if (error != null) {
                status("error", false);
                return;
            }
            this.projects = result;
            Project linked = result.stream().filter(Project::matchesPlacement).findFirst().orElse(null);
            if (linked != null) {
                select(linked);
            } else {
                status(result.isEmpty() ? "no_projects" : "choose_project", false);
            }
        }));
    }

    void cycle(boolean previous) {
        if (!canSwitch()) {
            return;
        }
        int index = this.projects.indexOf(this.project);
        select(this.projects.get(index < 0 ? (previous ? this.projects.size() - 1 : 0)
                : Math.floorMod(index + (previous ? -1 : 1), this.projects.size())));
    }

    private void select(Project next) {
        this.project = next;
        this.remaining = Map.of();
        this.credited = Map.of();
        this.ready = false;
        long request = ++this.generation;
        status("loading", true);
        this.connection.resources(next, this.storage).whenComplete((result, error) -> this.minecraft.execute(() -> {
            if (request != this.generation) {
                return;
            }
            this.remaining = error == null ? result.remaining() : Map.of();
            this.credited = error == null ? result.credited() : Map.of();
            this.ready = error == null;
            status(error == null ? "pick" : "storage_error", false);
        }));
    }

    void submit(Item item, long amount, long stock) {
        if (this.busy || this.project == null || amount <= 0 || amount != count(item, stock)) {
            return;
        }
        if (!this.connection.active()) {
            status("connect", false);
            return;
        }
        Project selected = this.project;
        status("saving", true);
        this.connection.submit(selected, this.storage, item, amount, stock, saved -> {
            if (saved) {
                Map<Item, Long> totals = new HashMap<>(this.credited);
                totals.merge(item, amount, Long::sum);
                this.credited = Map.copyOf(totals);
                Map<Item, Long> updated = new HashMap<>(this.remaining);
                updated.computeIfPresent(item, (key, value) -> Math.max(0, value - amount));
                this.remaining = Map.copyOf(updated);
            }
            status(saved ? "queued" : "queue_error", false);
        });
    }

    long count(Item item, long stock) {
        if (this.project == null) {
            return 0;
        }
        long available = stock - this.credited.getOrDefault(item, 0L);
        return Math.max(0, Math.min(available, this.remaining.getOrDefault(item, 0L)));
    }

    Map<Item, Long> remaining() {
        return this.remaining;
    }

    boolean canSwitch() {
        return !this.busy && (this.project == null ? !this.projects.isEmpty() : this.projects.size() > 1);
    }

    boolean busy() {
        return this.busy;
    }

    Component title() {
        return this.project == null ? label("open") : label("project", this.project.name());
    }

    Component status() {
        return this.status;
    }

    Component empty() {
        return this.ready ? label("empty") : this.status;
    }

    private void status(String key, boolean pending) {
        this.status = label(key);
        this.busy = pending;
        this.changed.run();
    }

    static Component label(String key, Object... args) {
        return Component.translatable("litematicaplus.panel.hub." + key, args);
    }
}
