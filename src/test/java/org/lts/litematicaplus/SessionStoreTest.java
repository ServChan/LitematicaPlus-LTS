package org.lts.litematicaplus;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class SessionStoreTest {
    private static SessionStore.ScopeData sample() {
        SessionStore.ScopeData data = new SessionStore.ScopeData();
        SessionStore.PlacementData placement = new SessionStore.PlacementData();
        placement.id = "5b0f9c43-5d5c-4a39-9c39-0a1d1f5d2c11";
        placement.name = "Castle";
        placement.file = "builds/castle.litematic";
        placement.x = 12;
        placement.y = 70;
        placement.z = -8;
        placement.rotation = "CLOCKWISE_90";
        placement.disabledRegions.add("Roof");
        data.placements.add(placement);
        data.selectedPlacement = placement.id;
        data.layer.mode = "SINGLE";
        data.layer.single = 71;
        SessionStore.BoxData box = new SessionStore.BoxData();
        box.name = "Box 1";
        box.a = new int[]{1, 2, 3};
        box.b = null;
        data.area.boxes.add(box);
        return data;
    }

    @Test
    void allPlacementsSurviveReopeningLargeSession(@TempDir Path directory) {
        Path file = directory.resolve("session.json");
        SessionStore.ScopeData scope = new SessionStore.ScopeData();
        for (int i = 0; i < 300; i++) {
            SessionStore.PlacementData placement = new SessionStore.PlacementData();
            placement.id = java.util.UUID.randomUUID().toString();
            placement.file = "sample.litematic";
            placement.x = i;
            placement.editedCells.put("0", "minecraft:gold_block");
            scope.placements.add(placement);
        }
        for (int i = 0; i < 300; i++) {
            SessionStore.BoxData box = new SessionStore.BoxData();
            box.a = new int[] {i, -60, 0};
            scope.area.boxes.add(box);
        }
        scope.area.selected = 299;
        scope.selectedPlacement = scope.placements.getLast().id;
        new SessionStore(file).saveBlocking("world", scope);
        SessionStore.ScopeData restored = new SessionStore(file).scope("world");
        assertEquals(300, restored.placements.size());
        assertEquals(300, restored.area.boxes.size());
        assertEquals(299, restored.area.selected);
        assertEquals(299, restored.area.boxes.getLast().a[0]);
        assertEquals(scope.selectedPlacement, restored.selectedPlacement);
        for (int i = 0; i < scope.placements.size(); i++) {
            assertEquals(scope.placements.get(i).id, restored.placements.get(i).id);
            assertEquals(i, restored.placements.get(i).x);
            assertEquals("minecraft:gold_block", restored.placements.get(i).editedCells.get("0"));
        }
    }

    @Test
    void worldsOnOneAddressKeepTheirOwnPlacements(@TempDir Path directory) {
        SessionStore store = new SessionStore(directory.resolve("session.json"));
        store.load();
        String legacy = "vanillasquad.com|minecraft:overworld";
        String farms = "vanillasquad.com|seed:1a|minecraft:overworld";
        String builds = "vanillasquad.com|seed:2b|minecraft:overworld";
        store.saveBlocking(legacy, sample());
        assertEquals(1, store.scope(farms, legacy).placements.size());
        assertEquals(1, store.scope(builds, legacy).placements.size());
        store.saveBlocking(builds, new SessionStore.ScopeData());
        assertTrue(store.scope(builds, legacy).placements.isEmpty());
        assertEquals(1, store.scope(farms, legacy).placements.size());
        assertTrue(store.scope("other.net|seed:3c|minecraft:overworld", "other.net|minecraft:overworld").placements.isEmpty());
    }

    @Test
    void scopesRoundTripThroughTheFile(@TempDir Path directory) {
        Path file = directory.resolve("session.json");
        SessionStore store = new SessionStore(file);
        store.saveBlocking("server|minecraft:overworld", sample());
        new SessionStore(file).saveBlocking("server|minecraft:the_nether", sample());
        SessionStore reopened = new SessionStore(file);
        reopened.load();
        assertEquals(1, reopened.scope("server|minecraft:the_nether").placements.size());
        SessionStore.ScopeData data = reopened.scope("server|minecraft:overworld");
        assertEquals(1, data.placements.size());
        assertEquals("Castle", data.placements.get(0).name);
        assertEquals(-8, data.placements.get(0).z);
        assertEquals("CLOCKWISE_90", data.placements.get(0).rotation);
        assertEquals("Roof", data.placements.get(0).disabledRegions.get(0));
        assertEquals("SINGLE", data.layer.mode);
        assertEquals(71, data.layer.single);
        assertEquals(1, data.area.boxes.size());
        assertEquals(3, data.area.boxes.get(0).a[2]);
        assertTrue(reopened.scope("other|minecraft:the_nether").placements.isEmpty());
    }

    @ParameterizedTest
    @ValueSource(strings = {"{ not json", "{}", "{\"schemaVersion\":1,\"scopes\":null}"})
    void corruptPrimaryIsRecoveredFromBackup(String primary, @TempDir Path directory) throws IOException {
        Path file = directory.resolve("session.json");
        SessionStore store = new SessionStore(file);
        store.saveBlocking("a", sample());
        store.saveBlocking("b", sample());
        Files.writeString(file, primary);
        SessionStore reopened = new SessionStore(file);
        reopened.load();
        assertEquals(1, reopened.scope("a").placements.size());
        assertTrue(Files.isRegularFile(file.resolveSibling("session.json.corrupt")));
    }

    @Test
    void pendingSessionIsSavedWhenTheWriteObstructionClears(@TempDir Path directory) throws IOException {
        Path parent = directory.resolve("sessions");
        Files.createFile(parent);
        Path file = parent.resolve("session.json");
        SessionStore store = new SessionStore(file);
        store.saveBlocking("world", sample());
        assertFalse(Files.exists(file));
        Files.delete(parent);
        store.flushBlocking();
        assertEquals("Castle", new SessionStore(file).scope("world").placements.getFirst().name);
    }

    @Test
    void corruptPrimaryWithoutBackupIsSetAsideBeforeSaving(@TempDir Path directory) throws IOException {
        Path file = directory.resolve("session.json");
        Files.writeString(file, "{ not json");
        SessionStore store = new SessionStore(file);
        store.load();
        assertFalse(store.readOnly());
        store.saveBlocking("a", sample());
        store.saveBlocking("b", sample());
        assertEquals("{ not json", Files.readString(file.resolveSibling("session.json.corrupt")));
        assertEquals(1, store.scope("a").placements.size());
    }

    @Test
    void newerSchemaIsKeptReadOnly(@TempDir Path directory) throws IOException {
        Path file = directory.resolve("session.json");
        String newer = "{\"schemaVersion\": 99, \"scopes\": {\"a\": {\"placements\": []}}}";
        Files.writeString(file, newer);
        SessionStore store = new SessionStore(file);
        store.load();
        assertTrue(store.readOnly());
        store.saveBlocking("a", sample());
        assertEquals(newer, Files.readString(file));
    }

    @Test
    void invalidRowsAreDroppedOnLoad(@TempDir Path directory) throws IOException {
        Path file = directory.resolve("session.json");
        Files.writeString(file, """
                {"schemaVersion": 1, "scopes": {"a": {
                  "placements": [{"id": "", "file": "x.litematic"}, {"id": "1", "file": ""}, null,
                                 {"id": "ok", "file": "y.litematic", "rotation": null, "disabledRegions": null}],
                  "area": {"boxes": [{"name": "bad", "a": [1, 2]}, {"name": "good", "a": [1, 2, 3], "b": [4, 5, 6]}], "selected": 9},
                  "layer": null}}}
                """);
        SessionStore store = new SessionStore(file);
        store.load();
        SessionStore.ScopeData data = store.scope("a");
        assertEquals(1, data.placements.size());
        assertEquals("NONE", data.placements.get(0).rotation);
        assertTrue(data.placements.get(0).disabledRegions.isEmpty());
        assertEquals(1, data.area.boxes.size());
        assertEquals("good", data.area.boxes.get(0).name);
        assertEquals(0, data.area.selected);
        assertEquals("ALL", data.layer.mode);
        assertFalse(store.readOnly());
    }

    @Test
    void futurePlacementFormatCannotBeReplacedByOldBackup(@TempDir Path directory) throws IOException {
        Path file = directory.resolve("session.json");
        Path backup = directory.resolve("session.json.bak");
        String future = "{\"schemaVersion\":2,\"scopes\":{\"world\":{\"placements\":{\"different\":true}}}}";
        new SessionStore(backup).saveBlocking("world", sample());
        String previous = Files.readString(backup);
        Files.writeString(file, future);
        SessionStore reopened = new SessionStore(file);
        reopened.load();
        assertTrue(reopened.readOnly());
        reopened.saveBlocking("world", sample());
        assertEquals(future, Files.readString(file));
        assertEquals(previous, Files.readString(backup));
        assertFalse(Files.exists(directory.resolve("session.json.corrupt")));
    }
}
