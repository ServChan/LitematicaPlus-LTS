package org.lts.litematicaplus.mixin;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.game.ClientboundContainerSetSlotPacket;
import net.minecraft.network.protocol.game.ClientboundLoginPacket;
import net.minecraft.network.protocol.game.ClientboundOpenScreenPacket;
import net.minecraft.network.protocol.game.ClientboundOpenSignEditorPacket;
import net.minecraft.network.protocol.game.ClientboundRespawnPacket;
import org.lts.litematicaplus.Session;
import org.lts.litematicaplus.tool.BlockEntityAssist;
import org.lts.litematicaplus.tool.StripLogs;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ClientPacketListener.class)
public abstract class ClientPacketListenerMixin {
    @Inject(method = "handleContainerSetSlot", at = @At("RETURN"))
    private void litematicaplus$confirmLogUse(ClientboundContainerSetSlotPacket packet, CallbackInfo ci) {
        StripLogs.verifySlot((ClientPacketListener) (Object) this, packet.getContainerId(), packet.getSlot(), packet.getItem());
    }

    @Inject(method = "handleLogin", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/network/protocol/PacketUtils;ensureRunningOnSameThread(Lnet/minecraft/network/protocol/Packet;Lnet/minecraft/network/PacketListener;Lnet/minecraft/network/PacketProcessor;)V",
            shift = At.Shift.AFTER))
    private void litematicaplus$loginWorld(ClientboundLoginPacket packet, CallbackInfo ci) {
        Session.setSeed(packet.commonPlayerSpawnInfo().seed());
    }

    @Inject(method = "handleRespawn", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/network/protocol/PacketUtils;ensureRunningOnSameThread(Lnet/minecraft/network/protocol/Packet;Lnet/minecraft/network/PacketListener;Lnet/minecraft/network/PacketProcessor;)V",
            shift = At.Shift.AFTER))
    private void litematicaplus$respawnWorld(ClientboundRespawnPacket packet, CallbackInfo ci) {
        Session.setSeed(packet.commonPlayerSpawnInfo().seed());
    }

    @Inject(method = "handleOpenSignEditor", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/network/protocol/PacketUtils;ensureRunningOnSameThread(Lnet/minecraft/network/protocol/Packet;Lnet/minecraft/network/PacketListener;Lnet/minecraft/network/PacketProcessor;)V",
            shift = At.Shift.AFTER), cancellable = true)
    private void litematicaplus$signEditor(ClientboundOpenSignEditorPacket packet, CallbackInfo ci) {
        if (BlockEntityAssist.onOpenSignEditor(Minecraft.getInstance(), packet)) {
            ci.cancel();
        }
    }

    @Inject(method = "handleOpenScreen", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/network/protocol/PacketUtils;ensureRunningOnSameThread(Lnet/minecraft/network/protocol/Packet;Lnet/minecraft/network/PacketListener;Lnet/minecraft/network/PacketProcessor;)V",
            shift = At.Shift.AFTER), cancellable = true)
    private void litematicaplus$openScreen(ClientboundOpenScreenPacket packet, CallbackInfo ci) {
        if (BlockEntityAssist.onOpenScreen(Minecraft.getInstance(), packet)) {
            ci.cancel();
        }
    }
}
