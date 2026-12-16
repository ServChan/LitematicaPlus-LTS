package org.lts.litematicaplus.schematic;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SchematicTrashTest {
    private static final long DAY = 24L * 60L * 60L * 1000L;

    @Test
    void trashedFilesComeBackWhereTheyWere(@TempDir Path directory) throws IOException {
        Path schematics = Files.createDirectories(directory.resolve("schematics/builds"));
        Path file = Files.writeString(schematics.resolve("castle.litematic"), "castle");
        SchematicTrash trash = new SchematicTrash(directory.resolve("trash"));
        SchematicTrash.Item item = trash.trash(file, 1_000_000L);
        assertFalse(Files.exists(file));
        assertEquals(1, trash.items().size());
        assertEquals(SchematicTrash.KEEP_DAYS, item.daysLeft(1_000_000L));
        Files.writeString(file, "new castle");
        Path restored = trash.restore(item, directory.resolve("schematics"));
        assertEquals(schematics.resolve("castle (2).litematic"), restored);
        assertEquals("castle", Files.readString(restored));
        assertTrue(trash.items().isEmpty());
    }

    @Test
    void sameSecondDeletionsDoNotCollide(@TempDir Path directory) throws IOException {
        SchematicTrash trash = new SchematicTrash(directory.resolve("trash"));
        Path a = Files.writeString(directory.resolve("a.litematic"), "a");
        Path b = Files.writeString(directory.resolve("b.litematic"), "b");
        SchematicTrash.Item first = trash.trash(a, 5_000L);
        SchematicTrash.Item second = trash.trash(b, 5_000L);
        assertFalse(first.id.equals(second.id));
        assertEquals(2, new SchematicTrash(directory.resolve("trash")).items().size());
    }

    @Test
    void expiredAndEmptiedItemsAreRemoved(@TempDir Path directory) throws IOException {
        SchematicTrash trash = new SchematicTrash(directory.resolve("trash"));
        trash.trash(Files.writeString(directory.resolve("old.nbt"), "old"), 0L);
        trash.trash(Files.writeString(directory.resolve("fresh.nbt"), "fresh"), 40L * DAY);
        assertEquals(1, trash.purgeExpired(31L * DAY + 1L));
        List<SchematicTrash.Item> left = trash.items();
        assertEquals(1, left.size());
        assertEquals("fresh.nbt", left.getFirst().name);
        assertEquals(1, trash.empty());
        assertTrue(trash.items().isEmpty());
    }

    @Test
    void restoreFallsBackWhenTheFolderIsGone(@TempDir Path directory) throws IOException {
        Path gone = Files.createDirectories(directory.resolve("gone"));
        Path file = Files.writeString(gone.resolve("tower.schem"), "tower");
        SchematicTrash trash = new SchematicTrash(directory.resolve("trash"));
        SchematicTrash.Item item = trash.trash(file, 1L);
        Files.delete(gone);
        Path fallback = directory.resolve("schematics");
        assertEquals(fallback.resolve("tower.schem"), trash.restore(item, fallback));
    }

    @Test
    void cleanupOnlyTouchesIndexedSchematics(@TempDir Path directory) throws IOException {
        Path root = directory.resolve("trash");
        SchematicTrash trash = new SchematicTrash(root);
        SchematicTrash.Item old = trash.trash(Files.writeString(directory.resolve("old.nbt"), "old"), 0L);
        Path extra = Files.writeString(trash.stored(old).resolveSibling("other.nbt"), "other");
        SchematicTrash.Item fresh = trash.trash(Files.writeString(directory.resolve("fresh.nbt"), "fresh"), 40L * DAY);
        Path notes = Files.writeString(trash.stored(fresh).resolveSibling("notes.txt"), "keep");
        assertEquals(1, trash.purgeExpired(31L * DAY));
        assertEquals("other", Files.readString(extra));
        assertFalse(Files.exists(trash.stored(old)));
        assertEquals(1, trash.empty());
        assertEquals("keep", Files.readString(notes));
        assertFalse(Files.exists(trash.stored(fresh)));
    }

    @Test
    void failedIndexWriteLeavesTheSourceInPlace(@TempDir Path directory) throws IOException {
        Path root = directory.resolve("trash");
        Path blocker = Files.createDirectories(root.resolve("index.json.tmp"));
        Files.writeString(blocker.resolve("block"), "busy");
        Path source = Files.writeString(directory.resolve("keep.litematic"), "schematic");
        SchematicTrash trash = new SchematicTrash(root);
        assertThrows(IOException.class, () -> trash.trash(source, 42L));
        assertEquals("schematic", Files.readString(source));
        assertTrue(trash.items().isEmpty());
    }

    @Test
    void damagedMainIndexKeepsBackupAndRecoversTheMostRecentFile(@TempDir Path directory) throws IOException {
        Path schematics = Files.createDirectories(directory.resolve("schematics"));
        Path root = directory.resolve("trash");
        SchematicTrash original = new SchematicTrash(root);
        SchematicTrash.Item first = original.trash(Files.writeString(schematics.resolve("a.litematic"), "a"), 1_000L);
        SchematicTrash.Item second = original.trash(Files.writeString(schematics.resolve("b.nbt"), "b"), 2_000L);
        Path backup = root.resolve("index.json.bak");
        byte[] goodBackup = Files.readAllBytes(backup);
        Files.writeString(root.resolve("index.json"), "[");
        SchematicTrash repaired = new SchematicTrash(root);
        assertEquals(2, repaired.count());
        assertTrue(Files.isRegularFile(repaired.stored(first)));
        assertTrue(Files.isRegularFile(repaired.stored(second)));
        repaired.trash(Files.writeString(schematics.resolve("c.schem"), "c"), 3_000L);
        org.junit.jupiter.api.Assertions.assertArrayEquals(goodBackup, Files.readAllBytes(backup));
        SchematicTrash reloaded = new SchematicTrash(root);
        assertEquals(3, reloaded.count());
        Path fallback = directory.resolve("recovered");
        SchematicTrash.Item storedA = reloaded.items().stream().filter(entry -> entry.name.equals("a.litematic")).findFirst().orElseThrow();
        SchematicTrash.Item storedB = reloaded.items().stream().filter(entry -> entry.name.equals("b.nbt")).findFirst().orElseThrow();
        assertEquals(schematics.resolve("a.litematic"), reloaded.restore(storedA, fallback));
        assertEquals(fallback.resolve("b.nbt"), reloaded.restore(storedB, fallback));
        assertEquals("b", Files.readString(fallback.resolve("b.nbt")));
    }

    @Test
    void recoveryLeavesAmbiguousSlotAlone(@TempDir Path directory) throws IOException {
        Path root = directory.resolve("trash");
        Path slot = Files.createDirectories(root.resolve("2026-01-02_03-04-05"));
        Path first = Files.writeString(slot.resolve("a.litematic"), "a");
        Path second = Files.writeString(slot.resolve("b.litematic"), "b");
        Files.writeString(root.resolve("index.json"), "[");
        SchematicTrash trash = new SchematicTrash(root);
        assertEquals(0, trash.count());
        assertEquals(0, trash.purgeExpired(Long.MAX_VALUE / 2));
        assertEquals("a", Files.readString(first));
        assertEquals("b", Files.readString(second));
    }

    @Test
    void invalidIndexRowsAndStaleSelectionsAreIgnored(@TempDir Path directory) throws IOException {
        Path root = Files.createDirectories(directory.resolve("trash"));
        Files.writeString(root.resolve("index.json"), """
                [{"id":"not-an-item","name":"old.nbt"},{"id":"2026-01-02_03-04-05","name":"."}]
                """);
        Files.writeString(Files.createDirectories(root.resolve("not-an-item")).resolve("old.nbt"), "other");
        SchematicTrash trash = new SchematicTrash(root);
        assertTrue(trash.items().isEmpty());
        assertEquals(0, trash.purgeExpired(50L * DAY));
        Path source = Files.writeString(directory.resolve("keep.litematic"), "schematic");
        SchematicTrash.Item stale = trash.trash(source, 42L);
        trash.restore(stale, directory);
        SchematicTrash.Item current = trash.trash(source, 43L);
        assertThrows(IOException.class, () -> trash.deleteForever(stale));
        assertEquals("schematic", Files.readString(trash.stored(current)));
    }
}
