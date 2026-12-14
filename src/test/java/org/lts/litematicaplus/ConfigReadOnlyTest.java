package org.lts.litematicaplus;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class ConfigReadOnlyTest {
    @Test
    void newerPrimaryIsPreserved(@TempDir Path directory) throws Exception {
        Path path = directory.resolve("litematicaplus.json");
        String raw = "{\"configVersion\":999,\"futureOption\":true}";
        Files.writeString(path, raw);
        Path backup = path.resolveSibling(path.getFileName() + ".bak");
        Files.writeString(backup, "{\"configVersion\":998,\"backupFutureOption\":true}");
        byte[] before = MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path));
        byte[] backupBefore = MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(backup));
        var loaded = LitematicaPlusConfig.loadPersistent(path);
        assertFalse(loaded.writable());
        var writable = LitematicaPlusConfig.class.getDeclaredField("configWritable");
        writable.setAccessible(true);
        var config = LitematicaPlusConfig.class.getDeclaredField("current");
        config.setAccessible(true);
        boolean previousWritable = writable.getBoolean(null);
        Object previous = config.get(null);
        try {
            writable.setBoolean(null, loaded.writable());
            config.set(null, loaded.config());
            LitematicaPlusConfig edited = LitematicaPlusConfig.currentCopy();
            edited.defaultAuthor = "temporary test change";
            assertFalse(LitematicaPlusConfig.save(edited).join());
            assertEquals(edited.defaultAuthor, LitematicaPlusConfig.current().defaultAuthor);
            assertArrayEquals(before, MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path)));
            assertArrayEquals(backupBefore, MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(backup)));
        } finally {
            config.set(null, previous);
            writable.setBoolean(null, previousWritable);
        }
    }

    @Test
    void newerBackupDoesNotSilentlyCreateADowngradedPrimary(@TempDir Path directory) throws Exception {
        Path path = directory.resolve("litematicaplus.json");
        Path backup = path.resolveSibling(path.getFileName() + ".bak");
        String raw = "{\"configVersion\":999,\"futureOption\":true}";
        Files.writeString(backup, raw);
        assertFalse(LitematicaPlusConfig.loadPersistent(path).writable());
        assertFalse(Files.exists(path));
        assertEquals(raw, Files.readString(backup));
    }

    @Test
    void incompatibleFutureFieldsCannotTriggerBackupRecovery(@TempDir Path directory) throws Exception {
        Path path = directory.resolve("litematicaplus.json");
        Path backup = directory.resolve("litematicaplus.json.bak");
        String future = "{\"configVersion\":999,\"renderDistance\":{\"blocks\":500}}";
        String previous = "{\"configVersion\":6,\"renderDistance\":400}";
        Files.writeString(path, future);
        Files.writeString(backup, previous);
        assertFalse(LitematicaPlusConfig.loadPersistent(path).writable());
        assertEquals(future, Files.readString(path));
        assertEquals(previous, Files.readString(backup));
        assertFalse(Files.exists(directory.resolve("litematicaplus.json.corrupt")));
    }
}
