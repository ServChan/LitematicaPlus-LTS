package org.lts.litematicaplus.render;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class GhostRetryTest {
    @Test
    void successfulDrawRestoresBudgetWithoutResumingSpecials() {
        var draw = new GhostRenderer.Retry();
        var specials = new GhostRenderer.Retry();
        Object level = new Object();
        Object models = new Object();
        specials.suspend(level, models);
        for (int i = 0; i < 8; i++) {
            draw.suspend(level, models);
            assertFalse(draw.retry(level, models));
            assertTrue(draw.retry(level, new Object()));
            assertFalse(draw.failed());
            draw.succeeded();
            assertTrue(specials.failed());
        }
        assertTrue(specials.retry(new Object(), models));
    }

    @Test
    void repeatedFailuresStillStopAfterThreeContextRetries() {
        var state = new GhostRenderer.Retry();
        Object models = new Object();
        for (int i = 0; i < 3; i++) {
            state.suspend(new Object(), models);
            assertTrue(state.retry(new Object(), models));
        }
        state.suspend(new Object(), models);
        assertFalse(state.retry(new Object(), models));
        assertTrue(state.failed());
    }
}
