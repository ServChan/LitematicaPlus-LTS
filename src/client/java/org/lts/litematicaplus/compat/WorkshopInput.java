package org.lts.litematicaplus.compat;

import java.util.List;
import java.util.function.BooleanSupplier;
import net.fabricmc.loader.api.FabricLoader;

public final class WorkshopInput {
    private static final List<BooleanSupplier> SOURCES =
            FabricLoader.getInstance().getEntrypoints("blockworkshop:owns_input", BooleanSupplier.class);

    private WorkshopInput() {}

    public static boolean active() {
        for (BooleanSupplier source : SOURCES) {
            if (source.getAsBoolean()) return true;
        }
        return false;
    }
}
