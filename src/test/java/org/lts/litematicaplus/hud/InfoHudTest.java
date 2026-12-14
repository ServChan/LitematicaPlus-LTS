package org.lts.litematicaplus.hud;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Set;
import net.minecraft.core.Direction;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.RotatedPillarBlock;
import net.minecraft.world.level.block.state.BlockState;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.lts.litematicaplus.TestBootstrap;

class InfoHudTest {
    @BeforeAll
    static void init() {
        TestBootstrap.ensure();
    }

    @Test
    void manualHideKeepsSharedItemsNeededByVisibleBlocks() {
        var palette = new BlockState[] {Blocks.STONE.defaultBlockState(), Blocks.TORCH.defaultBlockState(),
                Blocks.WALL_TORCH.defaultBlockState()};
        assertTrue(InfoHud.hiddenMaterials(palette, Set.of()).isEmpty());
        assertEquals(Set.of(Items.STONE), InfoHud.hiddenMaterials(palette, Set.of(Blocks.STONE, Blocks.TORCH)));
        assertEquals(Set.of(Items.TORCH), InfoHud.hiddenMaterials(palette, Set.of(Blocks.WALL_TORCH, Blocks.TORCH)));
    }

    @Test
    void orientationUsesSchematicDirectionAndOmitsUnorientedBlocks() {
        var chest = Blocks.CHEST.defaultBlockState();
        assertEquals("Z-", InfoHud.orientation(chest.setValue(ChestBlock.FACING, Direction.NORTH)));
        assertEquals("X+", InfoHud.orientation(chest.setValue(ChestBlock.FACING, Direction.EAST)));
        assertEquals("Y", InfoHud.orientation(Blocks.OAK_LOG.defaultBlockState().setValue(RotatedPillarBlock.AXIS, Direction.Axis.Y)));
        assertEquals("", InfoHud.orientation(Blocks.STONE.defaultBlockState()));
    }
}
