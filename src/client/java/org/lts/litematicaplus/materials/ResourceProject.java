package org.lts.litematicaplus.materials;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public record ResourceProject(List<Resource> resources, List<String> collectors, List<Change> history) {
    private static final int HISTORY_LIMIT = 100;
    public static final int MAX_COLLECTORS = 64;
    public static final int MAX_NAME = 32;

    public enum Action {
        ADDED, RENAMED, REMOVED, ASSIGNED, DISTRIBUTED, DELIVERED, UNDONE
    }

    public record Resource(String id, String name, long required, int stackSize, long collected,
            String collector, double weight) {
        public Resource {
            if (id == null || id.isBlank() || name == null || required <= 0L || stackSize <= 0 || collector == null
                    || !validWeight(weight)) {
                throw new IllegalArgumentException("Invalid resource");
            }
            collected = Math.clamp(collected, 0L, required);
        }

        public long remaining() {
            return this.required - this.collected;
        }

        private Resource withProgress(long amount) {
            return new Resource(this.id, this.name, this.required, this.stackSize, amount, this.collector, this.weight);
        }

        private Resource withCollector(String name) {
            return new Resource(this.id, this.name, this.required, this.stackSize, this.collected, name, this.weight);
        }
    }

    public record Change(Action action, long time, String subject, String detail, long amount, long collectedAfter) {
    }

    public record Progress(long required, long collected) {
    }

    public ResourceProject {
        resources = List.copyOf(resources);
        collectors = List.copyOf(collectors);
        history = List.copyOf(history);
    }

    public static ResourceProject empty() {
        return new ResourceProject(List.of(), List.of(), List.of());
    }

    public ResourceProject withMaterials(List<MaterialReport.Row> materials) {
        Map<String, Resource> previous = new HashMap<>();
        for (Resource resource : this.resources) {
            previous.put(resource.id(), resource);
        }
        List<Resource> next = new ArrayList<>(materials.size());
        for (MaterialReport.Row row : materials) {
            if (row.total() <= 0L) {
                continue;
            }
            Resource old = previous.get(row.id());
            next.add(new Resource(row.id(), row.name(), row.total(), row.stackSize(),
                    old == null ? 0L : old.collected(), old == null ? "" : old.collector(), old == null ? 1.0 : old.weight()));
        }
        return new ResourceProject(next, this.collectors, this.history);
    }

    public Resource resource(String id) {
        for (Resource resource : this.resources) {
            if (resource.id().equals(id)) {
                return resource;
            }
        }
        return null;
    }

    public Progress progress(String collector) {
        long required = 0L;
        long collected = 0L;
        for (Resource resource : this.resources) {
            if (collector == null || collector.equals(resource.collector())) {
                required += resource.required();
                collected += resource.collected();
            }
        }
        return new Progress(required, collected);
    }

    public boolean canAddCollector(String name) {
        return this.collectors.size() < MAX_COLLECTORS && availableName(name);
    }

    public boolean availableName(String name) {
        return !name.isBlank() && name.length() <= MAX_NAME
                && this.collectors.stream().noneMatch(name::equalsIgnoreCase);
    }

    public ResourceProject addCollector(String name) {
        if (!canAddCollector(name)) {
            return this;
        }
        List<String> next = new ArrayList<>(this.collectors);
        next.add(name);
        return changed(this.resources, next, Action.ADDED, name, "", 0L, 0L);
    }

    public ResourceProject renameCollector(String previous, String name) {
        if (!this.collectors.contains(previous) || previous.equals(name)
                || (!previous.equalsIgnoreCase(name) && !availableName(name))) {
            return this;
        }
        List<String> next = new ArrayList<>(this.collectors);
        next.set(next.indexOf(previous), name);
        return changed(reassign(previous, name), next, Action.RENAMED, previous, name, 0L, 0L);
    }

    public ResourceProject removeCollector(String name) {
        if (!this.collectors.contains(name)) {
            return this;
        }
        List<String> next = new ArrayList<>(this.collectors);
        next.remove(name);
        return changed(reassign(name, ""), next, Action.REMOVED, name, "", 0L, 0L);
    }

    private List<Resource> reassign(String previous, String name) {
        return this.resources.stream().map(resource -> previous.equals(resource.collector())
                ? resource.withCollector(name) : resource).toList();
    }

    public ResourceProject assign(Resource resource, String collector) {
        if (resource.collector().equals(collector) || (!collector.isEmpty() && !this.collectors.contains(collector))) {
            return this;
        }
        return changed(replace(resource, resource.withCollector(collector)), this.collectors,
                Action.ASSIGNED, resource.name(), collector, 0L, 0L);
    }

    public static boolean validWeight(double weight) {
        return Double.isFinite(weight) && weight >= 0.01 && weight <= 1000.0;
    }

    public ResourceProject weight(Resource resource, double weight) {
        if (!validWeight(weight) || resource.weight() == weight) {
            return this;
        }
        Resource updated = new Resource(resource.id(), resource.name(), resource.required(), resource.stackSize(),
                resource.collected(), resource.collector(), weight);
        return new ResourceProject(replace(resource, updated), this.collectors, this.history);
    }

    public boolean canDistribute() {
        return !this.collectors.isEmpty() && this.resources.stream().anyMatch(ResourceProject::unassigned);
    }

    public ResourceProject distribute() {
        if (!canDistribute()) {
            return this;
        }
        Map<String, Double> loads = new LinkedHashMap<>();
        this.collectors.forEach(collector -> loads.put(collector, 0.0));
        for (Resource resource : this.resources) {
            loads.computeIfPresent(resource.collector(), (collector, load) -> load + loadOf(resource));
        }
        List<Resource> free = this.resources.stream().filter(ResourceProject::unassigned)
                .sorted(Comparator.comparingDouble(ResourceProject::loadOf).reversed().thenComparing(Resource::id)).toList();
        Map<String, Resource> assigned = new HashMap<>();
        Comparator<String> byLoad = Comparator.comparingDouble(loads::get);
        for (Resource resource : free) {
            String collector = this.collectors.stream().min(byLoad).orElseThrow();
            assigned.put(resource.id(), resource.withCollector(collector));
            loads.compute(collector, (name, load) -> load + loadOf(resource));
        }
        List<Resource> next = this.resources.stream().map(resource -> assigned.getOrDefault(resource.id(), resource)).toList();
        return changed(next, this.collectors, Action.DISTRIBUTED, "", "", assigned.size(), 0L);
    }

    private static boolean unassigned(Resource resource) {
        return resource.collector().isEmpty() && resource.remaining() > 0L;
    }

    private static double loadOf(Resource resource) {
        return resource.remaining() * resource.weight();
    }

    public ResourceProject deliver(Resource resource, long amount) {
        long delivered = Math.min(amount, resource.remaining());
        if (delivered <= 0L) {
            return this;
        }
        Resource updated = resource.withProgress(resource.collected() + delivered);
        return changed(replace(resource, updated), this.collectors, Action.DELIVERED, resource.id(),
                resource.name(), delivered, updated.collected());
    }

    public boolean canUndo() {
        return lastDelivery() != null;
    }

    public ResourceProject undo() {
        Change delivery = lastDelivery();
        if (delivery == null) {
            return this;
        }
        Resource resource = resource(delivery.subject());
        return changed(replace(resource, resource.withProgress(resource.collected() - delivery.amount())),
                this.collectors, Action.UNDONE, resource.id(), resource.name(), delivery.amount(), 0L);
    }

    private Change lastDelivery() {
        for (Change change : this.history) {
            if (change.action() == Action.UNDONE) {
                break;
            }
            if (change.action() == Action.DELIVERED) {
                Resource resource = resource(change.subject());
                return resource != null && resource.collected() == change.collectedAfter() ? change : null;
            }
        }
        return null;
    }

    private List<Resource> replace(Resource previous, Resource updated) {
        return this.resources.stream().map(resource -> resource.id().equals(previous.id()) ? updated : resource).toList();
    }

    private ResourceProject changed(List<Resource> next, List<String> team, Action action, String subject,
            String detail, long amount, long collectedAfter) {
        List<Change> changes = new ArrayList<>(Math.min(HISTORY_LIMIT, this.history.size() + 1));
        changes.add(new Change(action, System.currentTimeMillis(), subject, detail, amount, collectedAfter));
        changes.addAll(this.history.subList(0, Math.min(HISTORY_LIMIT - 1, this.history.size())));
        return new ResourceProject(next, team, changes);
    }
}
