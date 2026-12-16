package org.lts.litematicaplus.tool;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;
import org.lts.litematicaplus.LitematicaPlusConfig.PasteReplace;

final class PastePolicyTest {
    @Test
    void airOnlyMustBeCheckedByServerForSingleAndBatchedPlacement() {
        assertEquals("setblock 3 4 5 minecraft:gold_block keep",
                PasteController.pasteCommand(3, 4, 5, 1, "minecraft:gold_block", PasteReplace.INTO_AIR_ONLY));
        assertEquals("fill 3 4 5 5 4 5 minecraft:gold_block keep",
                PasteController.pasteCommand(3, 4, 5, 3, "minecraft:gold_block", PasteReplace.INTO_AIR_ONLY));
    }

    @Test
    void normalModesStillUseStrictPlacement() {
        assertEquals("setblock 3 4 5 minecraft:gold_block strict",
                PasteController.pasteCommand(3, 4, 5, 1, "minecraft:gold_block", PasteReplace.ALL));
        assertEquals("fill 3 4 5 5 4 5 minecraft:gold_block strict",
                PasteController.pasteCommand(3, 4, 5, 3, "minecraft:gold_block", PasteReplace.NON_AIR_ONLY));
    }
}
