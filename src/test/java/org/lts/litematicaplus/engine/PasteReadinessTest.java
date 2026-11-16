package org.lts.litematicaplus.engine;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.block.Blocks;
import org.junit.jupiter.api.Test;
import org.lts.litematicaplus.TestBootstrap;
import org.lts.litematicaplus.placement.SchematicPlacement;
import org.lts.litematicaplus.schematic.RegionBuilder;
import org.lts.litematicaplus.schematic.Schematic;
import org.lts.litematicaplus.schematic.SchematicMetadata;
import org.lts.litematicaplus.tool.PasteController;
import org.lts.litematicaplus.world.PlacementVolume;

class PasteReadinessTest {
    @Test
    void editedVolumeMustFinishBuildingBeforePasteAndFailedBuildCannotUseOldVolume() {
        TestBootstrap.ensure();
        RegionBuilder builder = new RegionBuilder("Main", 0, 0, 0, 1, 1, 1);
        builder.set(0, 0, 0, Blocks.STONE.defaultBlockState());
        Schematic schematic = new Schematic(new SchematicMetadata(), Map.of("Main", builder.build()));
        SchematicPlacement placement = new SchematicPlacement(UUID.randomUUID(), "Sample", "sample.litematic", BlockPos.ZERO);
        placement.markReady(schematic);
        PlacementRuntime runtime = new PlacementRuntime(placement);
        runtime.volume = PlacementVolume.build(schematic, placement.layout(), Set.of(), Map.of());
        assertTrue(PasteController.upToDate(runtime));
        placement.editedCells().put(0L, Blocks.GOLD_BLOCK.defaultBlockState());
        runtime.building = true;
        assertFalse(PasteController.upToDate(runtime));
        runtime.building = false;
        placement.markBuildFailed(Component.literal("Build failed"));
        assertFalse(PasteController.upToDate(runtime));
        runtime.volume = PlacementVolume.build(schematic, placement.layout(), Set.of(), Map.of(), null,
                placement.editedCells());
        placement.markReady(schematic);
        assertTrue(PasteController.upToDate(runtime));
        placement.markLoading();
        assertFalse(PasteController.upToDate(runtime));
    }
}
