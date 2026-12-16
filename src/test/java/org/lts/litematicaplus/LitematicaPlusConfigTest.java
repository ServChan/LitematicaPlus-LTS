package org.lts.litematicaplus;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.lts.litematicaplus.verify.MismatchType;

class LitematicaPlusConfigTest {
    @Test
    void missingFileYieldsDefaults(@TempDir Path directory) {
        LitematicaPlusConfig config = LitematicaPlusConfig.load(directory.resolve("absent.json"));
        assertTrue(config.renderEnabled);
        assertFalse(config.easyPlaceStripLogs);
        assertEquals("minecraft:stick", config.toolItem);
        assertEquals("schematics", config.schematicsDirectory);
        assertEquals(LitematicaPlusConfig.PasteReplace.ALL, config.pasteReplace);
    }

    @Test
    void existingProfilesNeedAnExplicitOptInToStripLogs(@TempDir Path directory) throws IOException {
        Path file = directory.resolve("config.json");
        Files.writeString(file, """
                {"easyPlaceEnabled":true, "easyPlaceFinishStates":true}
                """);
        LitematicaPlusConfig profile = LitematicaPlusConfig.load(file);
        assertFalse(profile.easyPlaceStripLogs);
        profile.easyPlaceStripLogs = true;
        LitematicaPlusConfig.writeAtomically(file, profile, true);
        assertTrue(LitematicaPlusConfig.load(file).easyPlaceStripLogs);
    }

    @Test
    void outOfRangeValuesAreClamped(@TempDir Path directory) throws IOException {
        Path file = directory.resolve("config.json");
        Files.writeString(file, """
                {"ghostAlpha": 9.5, "overlayFillAlpha": -3, "renderDistance": 5, "workerThreads": 900,
                 "easyPlaceDelayTicks": -4, "pasteCommandsPerTick": 0, "hudMaterialLines": 99,
                 "remoteWorldProfiles": {"broken.net": null, "good.net": "farm", "empty.net": "  "},
                 "pasteReplace": null, "toolItem": "  Stick ", "schematicsDirectory": "../outside"}
                """);
        LitematicaPlusConfig config = LitematicaPlusConfig.load(file);
        assertEquals(java.util.Map.of("good.net", "farm"), config.remoteWorldProfiles);
        assertEquals(1.0F, config.ghostAlpha);
        assertEquals(0.0F, config.overlayFillAlpha);
        assertEquals(32, config.renderDistance);
        assertEquals(16, config.workerThreads);
        assertEquals(0, config.easyPlaceDelayTicks);
        assertEquals(1, config.pasteCommandsPerTick);
        assertEquals(16, config.hudMaterialLines);
        assertEquals(LitematicaPlusConfig.PasteReplace.ALL, config.pasteReplace);
        assertEquals("minecraft:stick", config.toolItem);
        assertEquals("schematics", config.schematicsDirectory);
    }

    @Test
    void colorsAreNormalizedOrFallBackToDefaults(@TempDir Path directory) throws IOException {
        Path file = directory.resolve("config.json");
        Files.writeString(file, """
                {"ghostColor": " 80c0ff ", "missingColor": "#abc", "extraColor": "purple", "wrongBlockColor": null,
                 "wrongStateColor": "#12345G"}
                """);
        LitematicaPlusConfig config = LitematicaPlusConfig.load(file);
        assertEquals("#80C0FF", config.ghostColor);
        assertEquals(0x80C0FF, config.ghostRgb());
        assertEquals("#AABBCC", config.missingColor);
        assertEquals(0xFFAABBCC, config.mismatchColor(MismatchType.MISSING));
        assertEquals(LitematicaPlusConfig.hex(MismatchType.EXTRA.color()), config.extraColor);
        assertEquals(MismatchType.WRONG_BLOCK.color(), config.mismatchColor(MismatchType.WRONG_BLOCK));
        assertEquals(MismatchType.WRONG_STATE.color(), config.mismatchColor(MismatchType.WRONG_STATE));
        assertEquals(MismatchType.CORRECT.color(), config.mismatchColor(MismatchType.CORRECT));
        assertEquals(LitematicaPlusConfig.DEFAULT_GHOST_COLOR,
                LitematicaPlusConfig.load(directory.resolve("absent.json")).ghostColor);
    }

    @Test
    void hotkeyModifiersKeepOnlyKnownBits(@TempDir Path directory) throws IOException {
        Path file = directory.resolve("config.json");
        Files.writeString(file, """
                {"hotkeyModifiers": {"open_menu": 1, "toggle_render": 13, "layer_up": 0, "layer_down": null}}
                """);
        LitematicaPlusConfig config = LitematicaPlusConfig.load(file);
        assertEquals(1, config.hotkeyModifiers.get("open_menu"));
        assertEquals(5, config.hotkeyModifiers.get("toggle_render"));
        assertFalse(config.hotkeyModifiers.containsKey("layer_up"));
        assertFalse(config.hotkeyModifiers.containsKey("layer_down"));
        assertTrue(LitematicaPlusConfig.load(directory.resolve("absent.json")).hotkeyModifiers.isEmpty());
    }

    @Test
    void invalidToolItemFallsBackToTheStick(@TempDir Path directory) throws IOException {
        Path file = directory.resolve("config.json");
        Files.writeString(file, "{\"toolItem\": \"not an id!\"}");
        assertEquals("minecraft:stick", LitematicaPlusConfig.load(file).toolItem);
    }

    @Test
    void corruptPrimaryFallsBackToBackup(@TempDir Path directory) throws IOException {
        Path file = directory.resolve("config.json");
        LitematicaPlusConfig custom = new LitematicaPlusConfig();
        custom.renderDistance = 320;
        LitematicaPlusConfig.writeAtomically(file, custom, true);
        custom.renderDistance = 480;
        LitematicaPlusConfig.writeAtomically(file, custom, true);
        assertTrue(Files.isRegularFile(file.resolveSibling("config.json.bak")));
        Files.writeString(file, "{ broken");
        assertEquals(320, LitematicaPlusConfig.load(file).renderDistance);
    }

    @Test
    void rightSideHudMigratesToTheRightEdge(@TempDir Path directory) throws IOException {
        Path file = directory.resolve("config.json");
        Files.writeString(file, "{\"configVersion\": 4, \"hudRightSide\": true}");
        LitematicaPlusConfig config = LitematicaPlusConfig.load(file);
        assertEquals(1.0F, config.hudX);
        assertEquals(0.0F, config.hudY);
        assertFalse(config.hudRightSide);
    }

    @Test
    void hudPositionAndLockedSlotsStayInRange(@TempDir Path directory) throws IOException {
        Path file = directory.resolve("config.json");
        Files.writeString(file, "{\"hudX\": 3.5, \"hudY\": -1, \"lockedHotbarSlots\": -1}");
        LitematicaPlusConfig config = LitematicaPlusConfig.load(file);
        assertEquals(1.0F, config.hudX);
        assertEquals(0.0F, config.hudY);
        assertEquals(0x1FF, config.lockedHotbarSlots);
        assertTrue(config.hotbarSlotLocked(8));
        assertFalse(config.hotbarSlotLocked(9));
    }

    @Test
    void workerThreadsResolveToAtLeastOne() {
        LitematicaPlusConfig config = new LitematicaPlusConfig();
        assertTrue(config.resolvedWorkerThreads() >= 1);
        config.workerThreads = 3;
        assertEquals(3, config.resolvedWorkerThreads());
        assertFalse(config.easyPlaceEnabled);
    }
}
