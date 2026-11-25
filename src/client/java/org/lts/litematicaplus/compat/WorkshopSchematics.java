package org.lts.litematicaplus.compat;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.concurrent.Callable;
import java.util.function.Function;
import net.minecraft.nbt.CompoundTag;
import org.lts.litematicaplus.placement.PlacementManager;
import org.lts.litematicaplus.schematic.SchematicExport;
import org.lts.litematicaplus.schematic.SchematicIo;

public final class WorkshopSchematics implements Callable<Path>, Function<Path, CompoundTag> {
    @Override
    public Path call() {
        return PlacementManager.schematicsDirectory();
    }

    @Override
    public CompoundTag apply(Path path) {
        try {
            var schematic = SchematicIo.read(path);
            if (schematic.metadata().unknownStates > 0) throw new IOException("Unknown block states in schematic");
            return SchematicExport.sponge(schematic, 16_384);
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }
}
