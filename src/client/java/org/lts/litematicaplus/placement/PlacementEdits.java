package org.lts.litematicaplus.placement;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;
import org.lts.litematicaplus.schematic.SchematicRegion;
import org.lts.litematicaplus.world.PlacementVolume;

final class PlacementEdits {
    private record Frame(PlacementTransform from, PlacementTransform to, Rotation inverse) {
        Frame(PlacementTransform from, PlacementTransform to) {
            this(from, to, switch (from.rotation()) {
                case CLOCKWISE_90 -> Rotation.COUNTERCLOCKWISE_90;
                case COUNTERCLOCKWISE_90 -> Rotation.CLOCKWISE_90;
                default -> from.rotation();
            });
        }

        BlockState turn(BlockState state) {
            if (from.rotation() == to.rotation() && from.mirror() == to.mirror()) {
                return state;
            }
            return to.apply(state.rotate(inverse).mirror(from.mirror()));
        }
    }

    private record Owner(PlacementVolume.RegionBox box, Frame frame, boolean visible) {
    }

    private record Mapped(long key, Frame frame) {
    }

    private final Frame main;
    private final PlacementGrid grid;
    private final PlacementGrid nextGrid;
    private final List<Owner> owners = new ArrayList<>();
    private final int[] oldStep;
    private final int[] newStep;

    private PlacementEdits(SchematicPlacement placement, PlacementLayout previous, Set<String> oldDisabled) {
        PlacementLayout current = placement.layout();
        this.main = new Frame(previous.transform(), current.transform());
        this.grid = previous.grid();
        this.nextGrid = current.grid();
        List<SchematicRegion> regions = placement.schematic() != null
                && (this.grid.active() || !previous.regions().equals(current.regions()))
                ? List.copyOf(placement.schematic().regions().values()) : List.of();
        for (SchematicRegion region : regions) {
            RegionMapping before = previous.mapping(region);
            Frame frame = previous.region(region.name()).equals(current.region(region.name())) ? this.main
                    : new Frame(frameOf(before), frameOf(current.mapping(region)));
            this.owners.add(new Owner(PlacementVolume.regionBox(region, before), frame,
                    !oldDisabled.contains(region.name())));
        }
        this.oldStep = PlacementVolume.gridSteps(previous, regions.stream()
                .filter(region -> !oldDisabled.contains(region.name())).toList());
        this.newStep = PlacementVolume.gridSteps(current, regions.stream()
                .filter(region -> !placement.disabledRegions().contains(region.name())).toList());
    }

    private static PlacementTransform frameOf(RegionMapping mapping) {
        return new PlacementTransform(mapping.worldX(0, 0), mapping.worldY(0), mapping.worldZ(0, 0),
                mapping.rotation(), mapping.mirror());
    }

    static void transform(SchematicPlacement placement, PlacementLayout previous) {
        transform(placement, previous, placement.disabledRegions());
    }

    static void transform(SchematicPlacement placement, PlacementLayout previous, Set<String> oldDisabled) {
        PlacementTransform old = previous.transform();
        if (placement.editedCells().isEmpty() && placement.removedCells().isEmpty()
                || old.rotation() == placement.rotation() && old.mirror() == placement.mirror()
                && previous.grid().equals(placement.grid()) && previous.regions().equals(placement.regionPlacements())
                && oldDisabled.equals(placement.disabledRegions())) {
            return;
        }
        PlacementEdits transform = new PlacementEdits(placement, previous, oldDisabled);
        Map<Long, BlockState> edits = new LinkedHashMap<>();
        placement.editedCells().forEach((cell, state) -> {
            Mapped mapped = transform.map(cell);
            edits.put(mapped.key(), mapped.frame().turn(state));
        });
        placement.editedCells().clear();
        placement.editedCells().putAll(edits);
        placement.removedCells().replaceAll(cell -> transform.map(cell).key());
    }

    private Mapped map(long key) {
        BlockPos offset = BlockPos.of(key);
        int x = this.main.from().originX() + offset.getX();
        int y = this.main.from().originY() + offset.getY();
        int z = this.main.from().originZ() + offset.getZ();
        Owner owner = null;
        int gx = 0;
        int gy = 0;
        int gz = 0;
        for (Owner candidate : this.owners) {
            if (owner != null && owner.visible() && !candidate.visible()) {
                continue;
            }
            PlacementVolume.RegionBox box = candidate.box();
            int cx = Math.min(this.grid.positiveX(), Math.floorDiv(x - box.minX(), this.oldStep[0]));
            int cy = Math.min(this.grid.positiveY(), Math.floorDiv(y - box.minY(), this.oldStep[1]));
            int cz = Math.min(this.grid.positiveZ(), Math.floorDiv(z - box.minZ(), this.oldStep[2]));
            if (cx < -this.grid.negativeX() || cy < -this.grid.negativeY() || cz < -this.grid.negativeZ()
                    || x - cx * this.oldStep[0] > box.maxX() || y - cy * this.oldStep[1] > box.maxY()
                    || z - cz * this.oldStep[2] > box.maxZ()) {
                continue;
            }
            // Match the order in PlacementVolume.build: Y, Z, X, then region.
            if (owner == null || candidate.visible() && !owner.visible() || cy > gy
                    || cy == gy && (cz > gz || cz == gz && cx >= gx)) {
                owner = candidate;
                gx = cx;
                gy = cy;
                gz = cz;
            }
        }
        if (gx < -this.nextGrid.negativeX() || gx > this.nextGrid.positiveX()
                || gy < -this.nextGrid.negativeY() || gy > this.nextGrid.positiveY()
                || gz < -this.nextGrid.negativeZ() || gz > this.nextGrid.positiveZ()) {
            // Keep the dormant entry at its previous offset so restoring the grid restores the edit.
            return new Mapped(key, this.main);
        }
        Frame frame = owner == null ? this.main : owner.frame();
        x -= frame.from().originX() + gx * this.oldStep[0];
        y -= frame.from().originY() + gy * this.oldStep[1];
        z -= frame.from().originZ() + gz * this.oldStep[2];
        int localX = PlacementTransform.rotateX(frame.inverse(), x, z);
        int localZ = PlacementTransform.rotateZ(frame.inverse(), x, z);
        if (frame.from().mirror() == Mirror.FRONT_BACK) {
            localX = -localX;
        }
        if (frame.from().mirror() == Mirror.LEFT_RIGHT) {
            localZ = -localZ;
        }
        return new Mapped(BlockPos.asLong(
                frame.to().worldX(localX, localZ) - this.main.to().originX() + gx * this.newStep[0],
                frame.to().worldY(y) - this.main.to().originY() + gy * this.newStep[1],
                frame.to().worldZ(localX, localZ) - this.main.to().originZ() + gz * this.newStep[2]), frame);
    }
}
