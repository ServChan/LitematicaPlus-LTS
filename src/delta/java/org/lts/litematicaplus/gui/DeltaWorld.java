package org.lts.litematicaplus.gui;

import java.util.Locale;
import java.util.regex.Pattern;

final class DeltaWorld {
    private static final Pattern VANILLASQUAD = Pattern.compile(
            "(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\\.)*vanillasquad\\.com\\.?(?::[0-9]{1,5})?(?:\\|seed:[0-9a-f]+)?",
            Pattern.CASE_INSENSITIVE);

    private DeltaWorld() {}

    static boolean matches(String stored, String connected) {
        return stored.equals(connected)
                || VANILLASQUAD.matcher(stored).matches() && VANILLASQUAD.matcher(connected).matches();
    }

    static String storageWorld(String connected) {
        if (VANILLASQUAD.matcher(connected).matches()) {
            return "vanillasquad.com";
        }
        String world = connected.strip().toLowerCase(Locale.ROOT);
        if (world.endsWith(":25565")) {
            world = world.substring(0, world.length() - 6);
        }
        return world.endsWith(".") ? world.substring(0, world.length() - 1) : world;
    }
}
