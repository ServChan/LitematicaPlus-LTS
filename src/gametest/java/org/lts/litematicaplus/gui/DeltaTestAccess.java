package org.lts.litematicaplus.gui;

import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.Minecraft;

public final class DeltaTestAccess {
    private static int logins;

    private DeltaTestAccess() {}

    public static void register() {
        logins = 0;
        ClientTickEvents.END_CLIENT_TICK.register(DeltaOutbox::tick);
        HubScreen.registerDelta(screen -> new DeltaView(screen, challenge -> logins++));
        DeltaContainerResources.register();
    }

    public static boolean receiving(Minecraft minecraft) {
        return minecraft.gui.screen() instanceof DeltaDownloadScreen screen && screen.receiving();
    }

    public static int logins() {
        return logins;
    }
}
