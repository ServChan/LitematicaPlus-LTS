package org.lts.litematicaplus.gui;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class AreaCoordinateTest {
    @Test
    void unitAndShiftStepsCrossZeroInEitherDirection() {
        assertEquals(0, AreaView.nudged(-1, 1, false));
        assertEquals(-1, AreaView.nudged(0, -1, false));
        assertEquals(9, AreaView.nudged(-7, 1, true));
        assertEquals(-9, AreaView.nudged(7, -1, true));
    }

    @Test
    void coordinateLimitsDoNotWrap() {
        assertEquals(30000000, AreaView.nudged(29999999, 1, true));
        assertEquals(-30000000, AreaView.nudged(-29999999, -1, true));
    }
}
