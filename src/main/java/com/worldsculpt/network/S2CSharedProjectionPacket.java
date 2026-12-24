package com.worldsculpt.network;

import com.worldsculpt.client.ClientProjection;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.network.NetworkEvent;

import java.util.function.Supplier;

/**
 * Broadcasts a teammate's Blueprint Projection placement & alignment to same-dimension teammates
 * so everyone can collaborate on the exact same hologram build!
 */
public final class S2CSharedProjectionPacket {
    public final String senderName;
    public final String fileName;
    public final int originX, originY, originZ;
    public final int rotY;
    public final boolean flipX, flipZ;
    public final int layerMode, layerY, phaseMode;

    public S2CSharedProjectionPacket(String senderName, String fileName,
                                     int originX, int originY, int originZ,
                                     int rotY, boolean flipX, boolean flipZ,
                                     int layerMode, int layerY, int phaseMode) {
        this.senderName = senderName != null ? senderName : "队友";
        this.fileName = fileName != null ? fileName : "";
        this.originX = originX;
        this.originY = originY;
        this.originZ = originZ;
        this.rotY = rotY;
        this.flipX = flipX;
        this.flipZ = flipZ;
        this.layerMode = layerMode;
        this.layerY = layerY;
        this.phaseMode = phaseMode;
    }

    public static void encode(S2CSharedProjectionPacket pkt, FriendlyByteBuf buf) {
        buf.writeUtf(pkt.senderName, 64);
        buf.writeUtf(pkt.fileName, 256);
        buf.writeVarInt(pkt.originX);
        buf.writeVarInt(pkt.originY);
        buf.writeVarInt(pkt.originZ);
        buf.writeByte(pkt.rotY);
        buf.writeBoolean(pkt.flipX);
        buf.writeBoolean(pkt.flipZ);
        buf.writeByte(pkt.layerMode);
        buf.writeVarInt(pkt.layerY);
        buf.writeByte(pkt.phaseMode);
    }

    public static S2CSharedProjectionPacket decode(FriendlyByteBuf buf) {
        return new S2CSharedProjectionPacket(
                buf.readUtf(64),
                buf.readUtf(256),
                buf.readVarInt(),
                buf.readVarInt(),
                buf.readVarInt(),
                buf.readByte(),
                buf.readBoolean(),
                buf.readBoolean(),
                buf.readByte(),
                buf.readVarInt(),
                buf.readByte()
        );
    }

    public static void handle(S2CSharedProjectionPacket pkt, Supplier<NetworkEvent.Context> ctxSupplier) {
        NetworkEvent.Context ctx = ctxSupplier.get();
        ctx.enqueueWork(() -> DistExecutor.unsafeRunWhenOn(Dist.CLIENT, () -> () ->
                ClientProjection.get().receiveSharedProjection(pkt)));
        ctx.setPacketHandled(true);
    }
}
