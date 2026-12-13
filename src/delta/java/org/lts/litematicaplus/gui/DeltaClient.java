package org.lts.litematicaplus.gui;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.minecraft.resources.Identifier;
import org.lts.litematicaplus.LitematicaPlusClient;

public final class DeltaClient implements ClientModInitializer {
    @Override
    public void onInitializeClient() {
        HubScreen.registerDelta(DeltaView::new);
        DeltaContainerResources.register();
        ClientTickEvents.END_CLIENT_TICK.register(DeltaOutbox::tick);
        HudElementRegistry.addLast(Identifier.fromNamespaceAndPath(LitematicaPlusClient.MOD_ID, "delta_point"),
                (graphics, counter) -> DeltaNavigation.render(graphics));
        LitematicaPlusClient.LOGGER.ready("Delta");
    }
}
