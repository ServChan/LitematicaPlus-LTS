package org.lts.litematicaplus.tool;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import net.minecraft.core.BlockPos;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.lts.litematicaplus.LitematicaPlusConfig;
import org.lts.litematicaplus.TestBootstrap;

class EasyPlacePolicyTest {
    @BeforeAll
    static void bootstrap() {
        TestBootstrap.ensure();
    }

    @Test
    void placementGuardAloneDoesNotEnforceTheEasyPlaceMarginOrBlockTheRightItem() {
        LitematicaPlusConfig config = new LitematicaPlusConfig();
        config.placementRestriction = true;
        config.easyPlaceRestrictArea = false;
        for (boolean active : new boolean[]{true, false}) {
            EasyPlace.Guard guard = EasyPlace.Guard.select(config, active);
            assertFalse(guard.blocks(null, Items.DIRT, true));
            assertFalse(guard.blocks(Blocks.STONE.defaultBlockState(), Items.STONE, true));
            assertTrue(guard.blocks(Blocks.STONE.defaultBlockState(), Items.DIRT, true));
            assertFalse(guard.blocks(Blocks.AIR.defaultBlockState(), Items.CHEST, true));
            assertTrue(guard.blocks(Blocks.AIR.defaultBlockState(), Items.DIRT, true));
        }
    }

    @Test
    void noStraysRetainsItsMarginAndRequiresActiveEasyPlace() {
        LitematicaPlusConfig config = new LitematicaPlusConfig();
        config.easyPlaceRestrictArea = true;
        config.placementRestriction = false;
        EasyPlace.Guard area = EasyPlace.Guard.select(config, true);
        assertTrue(area.blocks(null, Items.DIRT, true));
        assertFalse(area.blocks(null, Items.DIRT, false));
        assertTrue(area.blocks(Blocks.STONE.defaultBlockState(), Items.STONE, true));
        assertFalse(area.blocks(null, Items.SHULKER_BOX, true));
        assertFalse(EasyPlace.Guard.select(config, false).blocks(Blocks.STONE.defaultBlockState(), Items.DIRT, true));
    }

    @Test
    void snowLayerWaitsForItsMissingSnowBlockSupport() {
        BlockPos top = new BlockPos(7, 64, 3);
        BlockState layer = Blocks.SNOW.defaultBlockState();
        BlockState solid = Blocks.SNOW_BLOCK.defaultBlockState();
        LevelReader empty = supportAt(top.below(), Blocks.AIR.defaultBlockState());
        assertFalse(EasyPlace.hasWorldSupport(empty, top, layer));
        assertTrue(EasyPlace.hasWorldSupport(empty, top.below(), solid));
        assertTrue(EasyPlace.hasWorldSupport(supportAt(top.below(), solid), top, layer));
        assertTrue(layer.canBeReplaced());
        assertFalse(solid.canBeReplaced());
    }

    private static LevelReader supportAt(BlockPos support, BlockState state) {
        return (LevelReader) Proxy.newProxyInstance(LevelReader.class.getClassLoader(), new Class<?>[]{LevelReader.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getBlockState" -> support.equals(args[0]) ? state : Blocks.AIR.defaultBlockState();
                    case "getMinY" -> -64;
                    default -> throw new AssertionError(method);
                });
    }
}
