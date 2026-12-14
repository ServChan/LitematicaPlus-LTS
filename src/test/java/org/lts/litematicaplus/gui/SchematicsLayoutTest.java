package org.lts.litematicaplus.gui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class SchematicsLayoutTest {
    @Test
    void searchSortAndDetailFitScaledScreensAndLongTranslations() {
        for (int screen : new int[]{320, 427, 640, 854, 1920}) {
            int width = screen - Math.min(Math.max(Theme.SIDEBAR_WIDTH, 130), screen * 29 / 100) - 2 * Theme.PADDING;
            for (int sort : new int[]{42, 105, 240}) {
                for (boolean preview : new boolean[]{true, false}) {
                    var layout = SchematicsView.Layout.of(width, preview, sort);
                    assertEquals(width, layout.listWidth() + Theme.GAP + layout.detailWidth());
                    assertTrue(layout.searchWidth() >= 72);
                    assertTrue(layout.detailWidth() >= 96);
                    assertTrue(layout.sortWidth() > 0);
                    int sortLeft = layout.listWidth() - SchematicsView.Layout.DIRECTION - Theme.GAP - layout.sortWidth();
                    if (layout.sortOffset() == 0) {
                        assertEquals(layout.searchWidth() + Theme.GAP, sortLeft);
                    } else {
                        assertTrue(layout.sortOffset() >= Theme.CONTROL_HEIGHT);
                        assertEquals(layout.listWidth(), layout.searchWidth());
                        assertEquals(0, sortLeft);
                    }
                }
            }
        }
    }
}
