package org.lts.litematicaplus.materials;

import it.unimi.dsi.fastutil.objects.Reference2ObjectOpenHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.world.item.Item;
import org.lts.litematicaplus.engine.GhostEngine;
import org.lts.litematicaplus.engine.PlacementRuntime;
import org.lts.litematicaplus.placement.PlacementManager;
import org.lts.litematicaplus.placement.SchematicPlacement;
import org.lts.litematicaplus.tool.TickQueue;

public final class MaterialCache {
    private static final long TTL_TICKS = 5L;

    public record Snapshot(SchematicPlacement placement, List<MaterialList.Entry> entries,
            Map<Item, MaterialList.Entry> byItem) {
        public static final Snapshot EMPTY = new Snapshot(null, List.of(), Map.of());

        public MaterialList.Entry entry(Item item) {
            return this.byItem.get(item);
        }
    }

    private static Snapshot current = Snapshot.EMPTY;
    private static long computedAt;
    private static boolean stale = true;
    private static UUID collectionTarget;

    private MaterialCache() {
    }

    public static void invalidate() {
        stale = true;
    }

    public static SchematicPlacement collectionTarget() {
        PlacementManager placements = PlacementManager.get();
        SchematicPlacement target = collectionTarget == null ? null : placements.byId(collectionTarget);
        return target != null ? target : placements.selected();
    }

    public static void selectCollectionTarget(SchematicPlacement target) {
        collectionTarget = target.id();
    }

    public static SchematicPlacement nextTarget(List<SchematicPlacement> choices, SchematicPlacement current,
            boolean previous) {
        int index = choices.indexOf(current);
        return index < 0 ? choices.getFirst() : choices.get(Math.floorMod(index + (previous ? -1 : 1), choices.size()));
    }

    static Snapshot get() {
        return get(collectionTarget());
    }

    static Snapshot get(SchematicPlacement placement) {
        Minecraft minecraft = Minecraft.getInstance();
        long now = TickQueue.now();
        if (!stale && placement != null && placement == current.placement() && now >= computedAt && now - computedAt < TTL_TICKS) {
            return current;
        }
        stale = false;
        computedAt = now;
        current = compute(minecraft, placement);
        return current;
    }

    private static Snapshot compute(Minecraft minecraft, SchematicPlacement placement) {
        if (placement == null || minecraft.player == null) {
            return Snapshot.EMPTY;
        }
        PlacementRuntime runtime = GhostEngine.get().runtime(placement.id());
        if (runtime == null || runtime.volume() == null) {
            return new Snapshot(placement, List.of(), Map.of());
        }
        List<MaterialList.Entry> entries = MaterialList.compute(runtime, minecraft.player.getInventory(),
                MaterialList.Sort.SHORTFALL, false);
        Reference2ObjectOpenHashMap<Item, MaterialList.Entry> byItem = new Reference2ObjectOpenHashMap<>();
        for (MaterialList.Entry entry : entries) {
            byItem.put(entry.item(), entry);
        }
        return new Snapshot(placement, List.copyOf(entries), byItem);
    }
}
