package org.lts.litematicaplus.materials;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CompletionException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ResourceProjectStoreTest {
    @TempDir Path directory;

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"version\":2,\"project\":{\"resources\":[],\"collectors\":[],\"history\":[]}}",
            "{\"version\":99,\"project\":{\"resources\":{},\"history\":\"new format\"}}"
    })
    void newerProjectIsNotRestoredOverOrSavedOver(String future) throws IOException {
        Path path = directory.resolve("project.json");
        Path backup = directory.resolve("project.json.bak");
        ResourceProjectStore store = new ResourceProjectStore(path);
        store.save(ResourceProject.empty().addCollector("Alex")).join();
        Files.move(path, backup);
        String previous = Files.readString(backup);
        Files.writeString(path, future);

        assertThrows(CompletionException.class, () -> store.load().join());
        assertThrows(CompletionException.class, () -> store.save(ResourceProject.empty()).join());
        assertEquals(future, Files.readString(path));
        assertEquals(previous, Files.readString(backup));
        assertFalse(Files.exists(directory.resolve("project.json.corrupt")));
    }

    @Test
    void missingProjectStartsEmptyAndCorruptProjectRecoversValidBackup() throws IOException {
        Path path = directory.resolve("project.json");
        ResourceProjectStore store = new ResourceProjectStore(path);
        assertEquals(ResourceProject.empty(), store.load().join());
        assertFalse(Files.exists(path));
        ResourceProject original = ResourceProject.empty().addCollector("Alex");
        store.save(original).join();
        store.save(original.addCollector("Sam")).join();
        Files.writeString(path, "{broken");
        assertEquals(original, store.load().join());
        assertEquals("{broken", Files.readString(directory.resolve("project.json.corrupt")));
        assertEquals(original, new ResourceProjectStore(path).load().join());
    }

    @Test
    void unknownHistoryActionDoesNotReachTheScreen() throws IOException {
        Path path = directory.resolve("project.json");
        ResourceProjectStore store = new ResourceProjectStore(path);
        store.save(ResourceProject.empty().addCollector("Alex")).join();
        String unknown = Files.readString(path).replace("ADDED", "UNSUPPORTED");
        assertTrue(unknown.contains("UNSUPPORTED"));
        Files.writeString(path, unknown);
        assertThrows(CompletionException.class, () -> store.load().join());
        assertEquals(unknown, Files.readString(path));
    }
}
