package org.lts.litematicaplus;

import com.mojang.brigadier.arguments.StringArgumentType;
import java.util.Locale;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.ClientCommands;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;

final class WorldProfileCommand {
    private static final String DEFAULT = "default";

    private WorldProfileCommand() {
    }

    static String current(Minecraft client) {
        return LitematicaPlusConfig.current().remoteWorldProfiles.getOrDefault(Session.address(client), DEFAULT);
    }

    static void register() {
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, registry) ->
                dispatcher.register(ClientCommands.literal("ltsworld")
                        .executes(context -> show(context.getSource()))
                        .then(ClientCommands.literal("use")
                                .then(ClientCommands.argument("profile", StringArgumentType.greedyString())
                                        .executes(context -> select(context.getSource(),
                                                StringArgumentType.getString(context, "profile")))))));
    }

    private static int show(FabricClientCommandSource source) {
        Minecraft client = source.getClient();
        if (client.getCurrentServer() == null) {
            source.sendError(Component.translatable("litematicaplus.world_profile.multiplayer"));
            return 0;
        }
        String available = String.join(", ", SessionStore.get().worldProfiles(Session.address(client)));
        source.sendFeedback(Component.translatable("litematicaplus.world_profile.current", current(client)));
        if (!available.isEmpty()) {
            source.sendFeedback(Component.translatable("litematicaplus.world_profile.available", available));
        }
        return 1;
    }

    private static int select(FabricClientCommandSource source, String raw) {
        Minecraft client = source.getClient();
        if (client.getCurrentServer() == null) {
            source.sendError(Component.translatable("litematicaplus.world_profile.multiplayer"));
            return 0;
        }
        String address = Session.address(client);
        String profile = raw.strip().toLowerCase(Locale.ROOT);
        if (profile.equals("legacy") || profile.startsWith("seed:")) {
            if (!SessionStore.get().worldProfiles(address).contains(profile)) {
                source.sendError(Component.translatable("litematicaplus.world_profile.missing", profile));
                return 0;
            }
        } else if (!profile.matches("[a-z0-9._-]{1,48}")) {
            source.sendError(Component.translatable("litematicaplus.world_profile.invalid"));
            return 0;
        }
        LitematicaPlusConfig updated = LitematicaPlusConfig.currentCopy();
        updated.remoteWorldProfiles.put(address, profile);
        LitematicaPlusConfig.save(updated);
        source.sendFeedback(Component.translatable("litematicaplus.world_profile.current", profile));
        return 1;
    }
}
