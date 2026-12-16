package org.lts.litematicaplus.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.Map;
import net.minecraft.core.Direction;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.lts.litematicaplus.TestBootstrap;
import org.lts.litematicaplus.verify.MismatchType;
import org.lts.litematicaplus.verify.SectionVerdict;
import org.lts.litematicaplus.world.GhostSection;
import org.lts.litematicaplus.world.LayerRange;

class ScopedMaterialCreditsTest {
    @BeforeAll
    static void bootstrap() {
        TestBootstrap.ensure();
    }

    private static BlockState snow(int layers) {
        return Blocks.SNOW.defaultBlockState().setValue(BlockStateProperties.LAYERS, layers);
    }

    private static final boolean[] SOLID = {false, true};

    private static GhostSection section() {
        GhostSection result = new GhostSection();
        result.set(GhostSection.index(0, 0, 0), (short) 1);
        result.set(GhostSection.index(0, 1, 0), (short) 1);
        result.set(GhostSection.index(1, 0, 0), (short) 1);
        result.set(GhostSection.index(1, 1, 0), (short) 1);
        result.set(GhostSection.index(2, 1, 0), (short) 0);
        result.recount(SOLID);
        return result;
    }

    private static int[] ids() {
        return new int[]{Block.getId(Blocks.AIR.defaultBlockState()), Block.getId(snow(4))};
    }

    private static BlockState[] observed() {
        BlockState[] world = new BlockState[GhostSection.VOLUME];
        Arrays.fill(world, Blocks.AIR.defaultBlockState());
        world[GhostSection.index(0, 0, 0)] = snow(2);
        world[GhostSection.index(0, 1, 0)] = snow(1);
        world[GhostSection.index(1, 0, 0)] = snow(4);
        world[GhostSection.index(1, 1, 0)] = Blocks.DIRT.defaultBlockState();
        world[GhostSection.index(2, 1, 0)] = snow(1);
        return world;
    }

    private static LayerRange slice(int y) {
        return new LayerRange(LayerRange.Mode.SINGLE, Direction.Axis.Y, y, 0, 0);
    }

    @Test
    void creditsOnlyUsableMismatchUnitsAndRetainsCorrectTotals() {
        SectionVerdict verdict = SectionVerdict.compute(section(), ids(), SOLID, observed(), false);
        assertEquals(1, verdict.correctFor(1));
        assertEquals(2, verdict.count(MismatchType.WRONG_STATE));
        assertEquals(1, verdict.count(MismatchType.WRONG_BLOCK));
        assertEquals(1, verdict.count(MismatchType.EXTRA));
        assertEquals(Map.of(Items.SNOW, 3L), verdict.creditedMaterials());

        var unknown = SectionVerdict.compute(section(), ids(), SOLID, null, false);
        assertTrue(unknown.creditedMaterials().isEmpty());
    }

    @Test
    void layerReportsOnlyItsCreditsAndCanRollThemBack() {
        var section = section();
        var verdict = SectionVerdict.compute(section, ids(), SOLID, observed(), false);
        var lower = ScopeTally.compute(section, SOLID, verdict, slice(0), 0, 0, 0);
        var upper = ScopeTally.compute(section, SOLID, verdict, slice(1), 0, 0, 0);
        assertEquals(Map.of(Items.SNOW, 2L), lower.creditedMaterials);
        assertEquals(Map.of(Items.SNOW, 1L), upper.creditedMaterials);
        assertTrue(ScopeTally.compute(section, SOLID, verdict, slice(2), 0, 0, 0).creditedMaterials.isEmpty());

        var runtime = new PlacementRuntime(null);
        runtime.resetTotals(SOLID.length);
        runtime.add(verdict);
        assertEquals(Map.of(Items.SNOW, 3L), runtime.creditedMaterials());
        runtime.scope = slice(0);
        runtime.addTally(lower, 1);
        assertEquals(Map.of(Items.SNOW, 2L), runtime.creditedMaterials());
        assertThrows(UnsupportedOperationException.class, () -> runtime.creditedMaterials().clear());
        runtime.addTally(lower, -1);
        assertTrue(runtime.creditedMaterials().isEmpty());
        runtime.scope = null;
        runtime.subtract(verdict);
        assertTrue(runtime.creditedMaterials().isEmpty());
    }
}
