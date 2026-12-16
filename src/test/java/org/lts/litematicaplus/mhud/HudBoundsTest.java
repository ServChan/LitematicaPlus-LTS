package org.lts.litematicaplus.mhud;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class HudBoundsTest {
    @Test
    void freePanelFitsSmallWindowsAndKeepsChosenCornerAtAllScales() {
        for (int[] screen : new int[][] {{320, 240}, {427, 240}, {854, 480}}) {
            for (float scale : new float[] {0.5F, 1.0F, 1.5F, 3.0F}) {
                var bounds = HudPanel.FreeBounds.fit(241, 183, screen[0], screen[1], scale, 0, 1);
                assertEquals(6, bounds.x());
                assertEquals(screen[1] - 6, bounds.y() + bounds.height());
                assertTrue(bounds.x() + bounds.width() <= screen[0] - 6);
                assertTrue(bounds.y() >= 6);
                assertTrue(bounds.scale() <= scale);
                assertEquals(Math.round(241 * bounds.scale()), bounds.width());
                assertEquals(Math.round(183 * bounds.scale()), bounds.height());
            }
        }
    }
}
