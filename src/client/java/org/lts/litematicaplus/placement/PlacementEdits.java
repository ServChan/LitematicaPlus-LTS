package org.lts.litematicaplus.placement;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;
import org.lts.litematicaplus.schematic.SchematicRegion;
import org.lts.litematicaplus.world.PlacementVolume;

final class PlacementEdits {
    private final PlacementTransform from;
    private final PlacementTransform to;
    private final Rotation inverse;
    private final PlacementGrid grid;
    private final List<PlacementVolume.RegionBox> boxes;
    private final int[] oldStep;
    private final int[] newStep;

    private PlacementEdits(SchematicPlacement placement, PlacementLayout previous) {
        PlacementLayout current = placement.layout();
        this.from = previous.transform();
        this.to = current.transform();
        Rotation[] rotations = Rotation.values();
        this.inverse = rotations[Math.floorMod(-this.from.rotation().ordinal(), rotations.length)];
        this.grid = previous.grid();
        List<SchematicRegion> regions = this.grid.active() && placement.schematic() != null
                ? placement.schematic().regions().values().stream()
                        .filter(region -> !placement.disabledRegions().contains(region.name())).toList()
                : List.of();
        this.boxes = regions.stream().map(region -> PlacementVolume.regionBox(region, previous.mapping(region))).toList();
        this.oldStep = PlacementVolume.gridSteps(previous, regions);
        this.newStep = PlacementVolume.gridSteps(current, regions);
    }

    static void transform(SchematicPlacement placement, PlacementLayout previous) {
        PlacementTransform old = previous.transform();
        if (placement.editedCells().isEmpty() && placement.removedCells().isEmpty()
                || old.rotation() == placement.rotation() && old.mirror() == placement.mirror()) {
            return;
        }
        PlacementEdits transform = new PlacementEdits(placement, previous);
        Map<Long, BlockState> edits = new LinkedHashMap<>();
        placement.editedCells().forEach((cell, state) -> edits.put(transform.cell(cell),
                transform.to.apply(state.rotate(transform.inverse).mirror(transform.from.mirror()))));
        placement.editedCells().clear();
        placement.editedCells().putAll(edits);
        placement.removedCells().replaceAll(transform::cell);
    }

    private long cell(long key) {
        BlockPos offset = BlockPos.of(key);
        BlockPos copy = copyOf(this.from.originX() + offset.getX(), this.from.originY() + offset.getY(),
                this.from.originZ() + offset.getZ());
        int x = offset.getX() - copy.getX() * this.oldStep[0];
        int z = offset.getZ() - copy.getZ() * this.oldStep[2];
        int localX = PlacementTransform.rotateX(this.inverse, x, z);
        int localZ = PlacementTransform.rotateZ(this.inverse, x, z);
        if (this.from.mirror() == Mirror.FRONT_BACK) {
            localX = -localX;
        }
        if (this.from.mirror() == Mirror.LEFT_RIGHT) {
            localZ = -localZ;
        }
        return BlockPos.asLong(this.to.worldX(localX, localZ) - this.to.originX() + copy.getX() * this.newStep[0],
                offset.getY() + copy.getY() * (this.newStep[1] - this.oldStep[1]),
                this.to.worldZ(localX, localZ) - this.to.originZ() + copy.getZ() * this.newStep[2]);
    }

    private BlockPos copyOf(int x, int y, int z) {
        BlockPos copy = null;
        for (PlacementVolume.RegionBox box : this.boxes) {
            int gx = Math.min(this.grid.positiveX(), Math.floorDiv(x - box.minX(), this.oldStep[0]));
            int gy = Math.min(this.grid.positiveY(), Math.floorDiv(y - box.minY(), this.oldStep[1]));
            int gz = Math.min(this.grid.positiveZ(), Math.floorDiv(z - box.minZ(), this.oldStep[2]));
            if (gx < -this.grid.negativeX() || gy < -this.grid.negativeY() || gz < -this.grid.negativeZ()
                    || x - gx * this.oldStep[0] > box.maxX() || y - gy * this.oldStep[1] > box.maxY()
                    || z - gz * this.oldStep[2] > box.maxZ()) {
                continue;
            }
            if (copy == null || gy > copy.getY() || gy == copy.getY()
                    && (gz > copy.getZ() || gz == copy.getZ() && gx > copy.getX())) {
                copy = new BlockPos(gx, gy, gz);
            }
        }
        return copy == null ? BlockPos.ZERO : copy;
    }
}
