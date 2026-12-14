package org.lts.litematicaplus.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.lts.litematicaplus.TestBootstrap;
import org.lts.litematicaplus.render.MeshResult;

class MeshInvalidationTest {
    @BeforeAll
    static void init() {
        TestBootstrap.ensure();
    }

    @Test
    void layerOrAtlasChangeDetachesDrawableAndDiscardsOldWorkerResult() {
        var runtime = new PlacementRuntime(null);
        var slot = new SectionSlot(42, 0, 0, 0, true);
        slot.inFlight = slot.ghostBuilt = slot.built = true;
        slot.specials = new int[] {12, 1};
        slot.specialIndex = slot.drawIndex = 0;
        runtime.drawable.add(slot);
        runtime.specialSlots.add(slot);
        var old = MeshResult.failed(42, 0, 0, null);
        GhostEngine.invalidateMesh(runtime, slot);
        assertTrue(runtime.drawable.isEmpty());
        assertTrue(runtime.specialSlots.isEmpty());
        assertTrue(slot.inFlight);
        assertFalse(slot.built);
        assertFalse(GhostEngine.acceptMesh(runtime, slot, old));
        assertFalse(slot.inFlight);
        assertTrue(runtime.dirty.contains(42));
        assertEquals(42, runtime.dequeueUrgent());
        assertTrue(GhostEngine.acceptMesh(runtime, slot, MeshResult.failed(42, 0, 1, null)));
    }

    @Test
    void oldWorldCannotClearNewJobAndOrdinaryUpdatesDoNotStarve() {
        var runtime = new PlacementRuntime(null);
        var slot = new SectionSlot(42, 0, 0, 0, true);
        runtime.generation = 1;
        slot.revision = 2;
        slot.inFlight = true;
        assertFalse(GhostEngine.acceptMesh(runtime, slot, MeshResult.failed(42, 0, 2, null)));
        assertTrue(slot.inFlight);
        assertTrue(GhostEngine.acceptMesh(runtime, slot, MeshResult.failed(42, 1, 1, null)));
        assertFalse(slot.inFlight);
        assertTrue(runtime.dirty.contains(42));
    }
}
