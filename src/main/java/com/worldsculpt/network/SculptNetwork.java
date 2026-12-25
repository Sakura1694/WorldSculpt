package com.worldsculpt.network;

import com.worldsculpt.WorldSculptMod;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.network.NetworkDirection;
import net.minecraftforge.network.NetworkRegistry;
import net.minecraftforge.network.PacketDistributor;
import net.minecraftforge.network.simple.SimpleChannel;

import java.util.Optional;

public final class SculptNetwork {
    private static final String PROTOCOL_VERSION = "7";

    public static final SimpleChannel CHANNEL = NetworkRegistry.newSimpleChannel(
            new ResourceLocation(WorldSculptMod.MODID, "main"),
            () -> PROTOCOL_VERSION,
            PROTOCOL_VERSION::equals,
            PROTOCOL_VERSION::equals
    );

    private static int packetId = 0;

    private SculptNetwork() {}

    public static void register() {
        CHANNEL.registerMessage(packetId++, C2SActionPacket.class,
                C2SActionPacket::encode, C2SActionPacket::decode, C2SActionPacket::handle,
                Optional.of(NetworkDirection.PLAY_TO_SERVER));

        CHANNEL.registerMessage(packetId++, S2CSyncStatePacket.class,
                S2CSyncStatePacket::encode, S2CSyncStatePacket::decode, S2CSyncStatePacket::handle,
                Optional.of(NetworkDirection.PLAY_TO_CLIENT));

        CHANNEL.registerMessage(packetId++, S2CPreviewDataPacket.class,
                S2CPreviewDataPacket::encode, S2CPreviewDataPacket::decode, S2CPreviewDataPacket::handle,
                Optional.of(NetworkDirection.PLAY_TO_CLIENT));

        CHANNEL.registerMessage(packetId++, S2CSelectionScanPacket.class,
                S2CSelectionScanPacket::encode, S2CSelectionScanPacket::decode, S2CSelectionScanPacket::handle,
                Optional.of(NetworkDirection.PLAY_TO_CLIENT));

        CHANNEL.registerMessage(packetId++, S2CSelectionAttrsPacket.class,
                S2CSelectionAttrsPacket::encode, S2CSelectionAttrsPacket::decode, S2CSelectionAttrsPacket::handle,
                Optional.of(NetworkDirection.PLAY_TO_CLIENT));

        CHANNEL.registerMessage(packetId++, S2CDisplayStatePacket.class,
                S2CDisplayStatePacket::encode, S2CDisplayStatePacket::decode, S2CDisplayStatePacket::handle,
                Optional.of(NetworkDirection.PLAY_TO_CLIENT));

        CHANNEL.registerMessage(packetId++, S2CProjectionSyncPacket.class,
                S2CProjectionSyncPacket::encode, S2CProjectionSyncPacket::decode, S2CProjectionSyncPacket::handle,
                Optional.of(NetworkDirection.PLAY_TO_CLIENT));

        CHANNEL.registerMessage(packetId++, S2CLoanStatePacket.class,
                S2CLoanStatePacket::encode, S2CLoanStatePacket::decode, S2CLoanStatePacket::handle,
                Optional.of(NetworkDirection.PLAY_TO_CLIENT));

        CHANNEL.registerMessage(packetId++, S2CMaterialStockPacket.class,
                S2CMaterialStockPacket::encode, S2CMaterialStockPacket::decode, S2CMaterialStockPacket::handle,
                Optional.of(NetworkDirection.PLAY_TO_CLIENT));

        CHANNEL.registerMessage(packetId++, S2CFillReport.class,
                S2CFillReport::encode,S2CFillReport::decode,S2CFillReport::handle,Optional.of(NetworkDirection.PLAY_TO_CLIENT));

        CHANNEL.registerMessage(packetId++, S2CSharedProjectionPacket.class,
                S2CSharedProjectionPacket::encode, S2CSharedProjectionPacket::decode, S2CSharedProjectionPacket::handle,
                Optional.of(NetworkDirection.PLAY_TO_CLIENT));
    }

    public static void sendToServer(Object msg) {
        CHANNEL.sendToServer(msg);
    }

    public static void sendToPlayer(ServerPlayer player, Object msg) {
        CHANNEL.send(PacketDistributor.PLAYER.with(() -> player), msg);
    }
}
