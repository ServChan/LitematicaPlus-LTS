package org.lts.litematicaplus.gui;

import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.lts.litematicaplus.hud.InfoHud;

class HudLayoutTest {
    @Test
    void cornerPanelAndControlsDoNotCoverEachOtherAtMinimumHeight() {
        for (int height : new int[]{240, 480}) {
            for (float edge : new float[]{0, 1}) {
                int y = InfoHud.top(height, 112, edge);
                int top = HudLayoutScreen.toolbarY(height, y, 112) - 8;
                assertTrue(top >= 0 && top + 108 <= height);
                assertTrue(y + 112 < top || top + 108 < y);
            }
        }
    }
}
