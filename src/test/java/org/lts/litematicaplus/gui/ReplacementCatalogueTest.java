package org.lts.litematicaplus.gui;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.lts.litematicaplus.TestBootstrap;

class ReplacementCatalogueTest {
    @BeforeAll
    static void init() {
        TestBootstrap.ensure();
    }

    @Test
    void plainCopperCanBecomeAnEmptyChestButNotTheReverse() {
        Block copper = Blocks.COPPER_BLOCK.weathering().unaffected();
        Block chest = Blocks.COPPER_CHEST.weathering().weathered();
        assertTrue(ReplacementsView.compatibleTargets(copper).test(chest));
        assertTrue(ReplacementsView.compatibleTargets(copper).test(Blocks.CHEST));
        assertTrue(ReplacementsView.compatibleTargets(copper).test(Blocks.STONE));
        assertFalse(ReplacementsView.compatibleTargets(chest).test(copper));
        assertFalse(ReplacementsView.compatibleTargets(Blocks.CHEST).test(Blocks.BARREL));
        assertFalse(ReplacementsView.compatibleTargets(copper).test(Blocks.FURNACE));
    }

    @Test
    void chestVariantsKeepCompatibleEntityType() {
        assertTrue(ReplacementsView.compatibleTargets(Blocks.COPPER_CHEST.weathering().unaffected()).test(
                Blocks.COPPER_CHEST.weathering().weathered()));
        assertFalse(ReplacementsView.compatibleTargets(Blocks.CHEST).test(Blocks.ENDER_CHEST));
    }
}
