package org.lts.litematicaplus.tool;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.component.DataComponentMap;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.lts.litematicaplus.TestBootstrap;

class StripLogsTest {
    @BeforeAll
    static void bootstrap() {
        TestBootstrap.ensure();
    }

    @Test
    void everyVanillaStrippedBlockKeepsItsSpeciesFormAndAxis() {
        int count = 0;
        for (Block block : BuiltInRegistries.BLOCK) {
            String id = BuiltInRegistries.BLOCK.getKey(block).toString();
            if (!id.startsWith("minecraft:stripped_")) {
                assertNull(StripLogs.rawState(block.defaultBlockState()), id);
                continue;
            }
            for (Direction.Axis axis : Direction.Axis.values()) {
                BlockState target = block.defaultBlockState().setValue(BlockStateProperties.AXIS, axis);
                BlockState source = StripLogs.rawState(target);
                assertEquals(id.replace("stripped_", ""), BuiltInRegistries.BLOCK.getKey(source.getBlock()).toString());
                assertEquals(axis, source.getValue(BlockStateProperties.AXIS));
            }
            count++;
        }
        assertEquals(25, count);
    }

    @Test
    void predictionAndDuplicateUpdatesNeedAnAckAndAContradictionCannotBeReversed() {
        BlockState raw = Blocks.OAK_LOG.defaultBlockState();
        StripLogs.Confirmation confirmation = new StripLogs.Confirmation();
        confirmation.observe(raw, raw, false);
        confirmation.observe(raw, raw, false);
        assertFalse(confirmation.ready());
        confirmation.observe(raw, raw, true);
        assertFalse(confirmation.ready());
        ItemStack remaining = new ItemStack(Holder.direct(Items.OAK_LOG, DataComponentMap.EMPTY), 2);
        confirmation.inventory(remaining, remaining.copy());
        assertTrue(confirmation.ready());
        confirmation.observe(raw, raw.setValue(BlockStateProperties.AXIS, Direction.Axis.X), false);
        confirmation.observe(raw, raw, true);
        assertFalse(confirmation.ready());

        StripLogs.Confirmation denied = new StripLogs.Confirmation();
        denied.observe(raw, Blocks.AIR.defaultBlockState(), true);
        denied.observe(raw, raw, false);
        denied.inventory(remaining, remaining.copy());
        assertFalse(denied.ready());

        StripLogs.Confirmation wrongCount = new StripLogs.Confirmation();
        wrongCount.inventory(remaining, remaining.copyWithCount(3));
        wrongCount.observe(raw, raw, true);
        wrongCount.inventory(remaining, remaining.copy());
        assertFalse(wrongCount.ready());

        StripLogs.Confirmation last = new StripLogs.Confirmation();
        last.inventory(ItemStack.EMPTY, ItemStack.EMPTY);
        assertFalse(last.ready());
        last.observe(raw, raw, true);
        assertTrue(last.ready());
    }
}
