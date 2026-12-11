package org.lts.litematicaplus.gui;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import org.lts.litematicaplus.Session;
import org.lts.litematicaplus.engine.GhostEngine;
import org.lts.litematicaplus.engine.PlacementRuntime;
import org.lts.litematicaplus.materials.MaterialList;
import org.lts.litematicaplus.materials.MaterialReport;
import org.lts.litematicaplus.placement.PlacementManager;
import org.lts.litematicaplus.preview.PreviewService;
import org.lts.litematicaplus.placement.SchematicPlacement;
import org.lts.litematicaplus.schematic.EmbeddedPlacement;
import org.lts.litematicaplus.schematic.Schematic;
import org.lts.litematicaplus.schematic.SchematicIo;
import org.lts.litematicaplus.util.AtomicFilePersistence;
import org.lts.litematicaplus.verify.MismatchType;

final class DeltaSchematics {
    record Publication(String name, Schematic schematic, EmbeddedPlacement placement, long total,
            List<Map<String, Object>> materials) {
        Map<String, Object> payload(String request) throws IOException {
            Path file = Files.createTempFile("delta-upload-", ".litematic");
            try {
                SchematicIo.write(file, this.schematic);
                SchematicIo.embedPlacement(file, this.placement);
                if (Files.size(file) > DeltaApi.SCHEMATIC_LIMIT) {
                    throw new DeltaApi.Rejected("invalid_schematic");
                }
                return Map.of("request", request, "name", this.name, "world", this.placement.world(),
                        "dimension", this.placement.dimension(), "x", this.placement.x(), "y", this.placement.y(),
                        "z", this.placement.z(), "total", this.total, "materials", this.materials,
                        "schematic", Base64.getEncoder().encodeToString(Files.readAllBytes(file)));
            } finally {
                Files.deleteIfExists(file);
            }
        }
    }

    record Download(Path file, EmbeddedPlacement placement) {}

    private DeltaSchematics() {}

    static boolean canPublish(SchematicPlacement placement) {
        PlacementRuntime runtime = runtime(placement);
        return runtime != null && placement.schematic() != null && runtime.totalBlocks() > 0
                && !placement.name().isBlank() && plainCells(placement);
    }

    static Publication capture(Minecraft minecraft, SchematicPlacement placement) throws DeltaApi.Rejected {
        if (minecraft.level == null || !canPublish(placement)) {
            throw new DeltaApi.Rejected("placement_unready");
        }
        PlacementRuntime runtime = runtime(placement);
        EmbeddedPlacement snapshot = geometry(minecraft, placement);
        List<MaterialList.Entry> entries = MaterialList.compute(runtime, null, MaterialList.Sort.TOTAL);
        if (entries.isEmpty()) {
            throw new DeltaApi.Rejected("placement_unready");
        }
        List<Map<String, Object>> rows = MaterialReport.of(placement.name(), entries, java.time.LocalDateTime.now())
                .rows().stream().map(item -> Map.<String, Object>of("item", item.id(), "name", item.name(),
                        "required", item.total())).toList();
        String name = placement.name().strip();
        return new Publication(name.substring(0, Math.min(name.length(), 100)), placement.schematic(), snapshot,
                runtime.totalBlocks(), rows);
    }

    static long checkedProgress(Minecraft minecraft, DeltaApi.Project project, Path file) throws DeltaApi.Rejected {
        for (SchematicPlacement placement : PlacementManager.get().placements()) {
            if (!PlacementManager.resolve(placement.file()).equals(file) || placement.schematic() == null
                    || !plainCells(placement) || placement.schematic().metadata().placement == null) {
                continue;
            }
            EmbeddedPlacement current = PlacementManager.embedded(placement, true, Session.dimension(minecraft), project.world());
            if (!current.equals(effectivePlacement(project, placement.schematic().metadata().placement))) {
                continue;
            }
            PlacementRuntime runtime = runtime(placement);
            if (runtime != null && runtime.totalBlocks() == project.total() && runtime.pendingSections() == 0
                    && runtime.slotCount() > 0 && runtime.knownSections() == runtime.slotCount()) {
                return runtime.fullCount(MismatchType.CORRECT);
            }
        }
        throw new DeltaApi.Rejected("verification_unready");
    }

    static boolean sameWorld(Minecraft minecraft, DeltaApi.Project project) {
        return minecraft.level != null && DeltaWorld.matches(project.world(), Session.world(minecraft))
                && project.dimension().equals(Session.dimension(minecraft));
    }

    private static EmbeddedPlacement geometry(Minecraft minecraft, SchematicPlacement placement) {
        return PlacementManager.embedded(placement, true, Session.dimension(minecraft), Session.world(minecraft));
    }

    static EmbeddedPlacement effectivePlacement(DeltaApi.Project project, EmbeddedPlacement stored) {
        DeltaApi.Placement location = project.location();
        Rotation rotation = location.rotation().isEmpty() ? stored.rotation() : Rotation.valueOf(location.rotation());
        Mirror mirror = location.mirror().isEmpty() ? stored.mirror() : Mirror.valueOf(location.mirror());
        return new EmbeddedPlacement(location.x(), location.y(), location.z(), rotation, mirror,
                stored.dimension(), stored.world(), stored.regions(), stored.disabledRegions(), stored.grid(),
                stored.replacements(), stored.zoneColumns(), stored.zoneRows(), stored.zoneFloors());
    }

    static void selectPlacement(DeltaApi.Project project, SchematicPlacement placement) throws DeltaApi.Rejected {
        if (project.placement() != null) {
            if (placement.schematic() == null || placement.schematic().metadata().placement == null || !plainCells(placement)) {
                throw new DeltaApi.Rejected("verification_unready");
            }
            EmbeddedPlacement expected = effectivePlacement(project, placement.schematic().metadata().placement);
            if (placement.x() != expected.x() || placement.y() != expected.y() || placement.z() != expected.z()
                    || placement.rotation() != expected.rotation() || placement.mirror() != expected.mirror()) {
                PlacementManager manager = PlacementManager.get();
                manager.setLocked(placement, false);
                try {
                    manager.move(placement, expected.x(), expected.y(), expected.z());
                    manager.rotate(placement, expected.rotation());
                    manager.mirror(placement, expected.mirror());
                } finally {
                    manager.setLocked(placement, true);
                }
            }
        }
        PlacementManager manager = PlacementManager.get();
        if (!placement.name().equals(project.name())) {
            manager.rename(placement, project.name());
        }
        manager.select(placement);
    }

    private static boolean plainCells(SchematicPlacement placement) {
        return placement.removedCells().isEmpty() && placement.editedCells().isEmpty();
    }

    private static PlacementRuntime runtime(SchematicPlacement placement) {
        if (placement == null || !placement.enabled()) {
            return null;
        }
        PlacementRuntime runtime = GhostEngine.get().runtime(placement.id());
        return runtime == null || runtime.volume() == null || runtime.building() || runtime.scoped()
                || runtime.scopePending() ? null : runtime;
    }

    static Path file(DeltaApi.Profile profile, DeltaApi.Project project) {
        String scope = digest(profile.url().getBytes(StandardCharsets.UTF_8)).substring(0, 20);
        return PlacementManager.schematicsDirectory().resolve("Delta").resolve(scope)
                .resolve(UUID.fromString(project.id()) + ".litematic").toAbsolutePath().normalize();
    }

    static PreviewService.Source preview(DeltaApi.Profile profile, DeltaApi.Project project)
            throws IOException, InterruptedException {
        Path placed = file(profile, project);
        Path cache = FabricLoader.getInstance().getConfigDir().resolve("litematicaplus").resolve("delta-previews")
                .resolve(placed.getParent().getFileName()).resolve(placed.getFileName());
        Path source = cachedSchematic(placed, project) ? placed : cache;
        if (source.equals(cache) && !cachedSchematic(cache, project)) {
            fetch(profile, project, cache, (received, total) -> {}, () -> {}, () -> false);
        }
        var attributes = Files.readAttributes(source, java.nio.file.attribute.BasicFileAttributes.class);
        return PreviewService.Source.file(source, attributes.size(), attributes.lastModifiedTime().toMillis());
    }

    private static boolean cachedSchematic(Path path, DeltaApi.Project project) throws IOException {
        if (!Files.isRegularFile(path)) {
            return false;
        }
        try (var input = Files.newInputStream(path)) {
            byte[] bytes = input.readNBytes(DeltaApi.SCHEMATIC_LIMIT + 1);
            return bytes.length <= DeltaApi.SCHEMATIC_LIMIT && project.digest().equals(digest(bytes));
        }
    }

    static Download fetch(DeltaApi.Profile profile, DeltaApi.Project project, Path file, BiConsumer<Long, Long> progress,
            Runnable verifying, BooleanSupplier cancelled) throws IOException, InterruptedException {
        byte[] bytes = DeltaApi.download(profile, project.id(), progress, cancelled);
        verifying.run();
        if (cancelled.getAsBoolean()) {
            throw new InterruptedIOException("Delta download cancelled");
        }
        if (!digest(bytes).equals(project.digest())) {
            throw new IOException("Delta schematic checksum mismatch");
        }
        Files.createDirectories(file.getParent());
        Path temp = Files.createTempFile(file.getParent(), "delta-", ".litematic");
        try {
            Files.write(temp, bytes);
            EmbeddedPlacement embedded = SchematicIo.readMetadata(temp).placement;
            if (embedded == null || !embedded.world().equals(project.world())
                    || !embedded.dimension().equals(project.dimension()) || embedded.x() != project.x()
                    || embedded.y() != project.y() || embedded.z() != project.z()) {
                throw new DeltaApi.Rejected("invalid_schematic");
            }
            if (cancelled.getAsBoolean()) {
                throw new InterruptedIOException("Delta download cancelled");
            }
            AtomicFilePersistence.replace(temp, file);
            return new Download(file, effectivePlacement(project, embedded));
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    private static String digest(byte[] data) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }
}
