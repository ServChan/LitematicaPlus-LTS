package org.lts.litematicaplus.preview;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.ChestType;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.lts.litematicaplus.TestBootstrap;

class ChestPreviewTest {
    @BeforeAll
    static void init() {
        TestBootstrap.ensure();
    }

    private static PreviewModel model(BlockState state) {
        var builder = new PreviewModel.Builder();
        assertTrue(PreviewBuilder.isChest(state));
        PreviewBuilder.addChest(builder, BlockPos.ZERO, state);
        return builder.build();
    }

    @Test
    void waterloggedWeatheredChestHasSolidBodyAndDirectionalLatch() {
        BlockState chest = Blocks.COPPER_CHEST.weathering().weathered().defaultBlockState().setValue(ChestBlock.WATERLOGGED, true);
        var east = model(chest.setValue(ChestBlock.FACING, Direction.EAST));
        var west = model(chest.setValue(ChestBlock.FACING, Direction.WEST));
        assertEquals(1.0F, east.maxX);
        assertEquals(0.0F, west.minX);
        assertEquals(14.0F / 16, east.maxY);
        int[] pixels = PreviewRaster.render(east, 128, PreviewRaster.View.DEFAULT);
        assertEquals(255, pixels[64 * 128 + 64] >>> 24);
        assertFalse(Arrays.equals(pixels, PreviewRaster.render(west, 128, PreviewRaster.View.DEFAULT)));
        assertFalse(PreviewBuilder.isChest(Blocks.COPPER_BLOCK.weathering().unaffected().defaultBlockState()));
    }

    @Test
    void pairedChestExtendsOnlyTowardsItsPartner() {
        BlockState single = Blocks.CHEST.defaultBlockState().setValue(ChestBlock.FACING, Direction.NORTH);
        assertEquals(14.0F / 16, model(single).maxX - model(single).minX);
        var left = model(single.setValue(ChestBlock.TYPE, ChestType.LEFT));
        var right = model(single.setValue(ChestBlock.TYPE, ChestType.RIGHT));
        assertEquals(1.0F, left.maxX);
        assertEquals(0.0F, right.minX);
        assertTrue(PreviewBuilder.isChest(Blocks.ENDER_CHEST.defaultBlockState()));
    }
}
