package org.lts.litematicaplus.compat;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;
import net.minecraft.client.Minecraft;
import net.minecraft.nbt.CompoundTag;
import org.lts.litematicaplus.Session;
import org.lts.litematicaplus.placement.PlacementManager;
import org.lts.litematicaplus.placement.SchematicPlacement;
import org.lts.litematicaplus.schematic.EmbeddedPlacement;
import org.lts.litematicaplus.schematic.LitematicCodec;
import org.lts.litematicaplus.schematic.SchematicIo;
import org.lts.litematicaplus.schematic.SchematicRegion;

public final class WorkshopLitematic implements Function<Path, CompoundTag> {
    @Override
    public CompoundTag apply(Path file) {
        try {
            var schematic = SchematicIo.read(file);
            if (schematic.metadata().unknownStates > 0) throw new IOException("Unknown block states in schematic");
            long volume = schematic.regions().values().stream().mapToLong(SchematicRegion::volume).sum();
            if (volume > 262_144L || schematic.regions().size() > 128) throw new IOException("Schematic exceeds Workshop limits");
            EmbeddedPlacement current = currentPlacement(file);
            if (current != null) schematic.metadata().placement = current;
            return LitematicCodec.write(schematic);
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    private static EmbeddedPlacement currentPlacement(Path file) {
        Minecraft client = Minecraft.getInstance();
        Path absolute = file.toAbsolutePath().normalize();
        if (client.isSameThread()) return currentPlacement(client, absolute);
        try {
            return client.submit(() -> currentPlacement(client, absolute)).get(3, TimeUnit.SECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return null;
        } catch (ExecutionException | TimeoutException unavailable) {
            return null;
        }
    }

    private static EmbeddedPlacement currentPlacement(Minecraft client, Path file) {
        if (client.level == null) return null;
        PlacementManager manager = PlacementManager.get();
        SchematicPlacement match = manager.selected();
        if (matches(file, match)) return snapshot(client, match);
        match = null;
        for (SchematicPlacement candidate : manager.placements()) {
            if (!matches(file, candidate)) continue;
            if (match != null) return null;
            match = candidate;
        }
        return match == null ? null : snapshot(client, match);
    }

    private static boolean matches(Path file, SchematicPlacement placement) {
        return placement != null && PlacementManager.resolve(placement.file()).toAbsolutePath().normalize().equals(file);
    }

    private static EmbeddedPlacement snapshot(Minecraft client, SchematicPlacement placement) {
        return PlacementManager.embedded(placement, true, Session.dimension(client), Session.world(client));
    }
}
