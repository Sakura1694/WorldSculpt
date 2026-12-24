package com.worldsculpt.network;

import com.worldsculpt.client.ClientState;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.network.NetworkEvent;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

public final class S2CSelectionScanPacket {
    public record BlockCount(String blockId, long count) {}

    public boolean blueprint;
    public final long totalVolume;
    public final boolean sampled;
    public final List<BlockCount> entries;

    public S2CSelectionScanPacket(long totalVolume, boolean sampled, List<BlockCount> entries) {
        this.totalVolume = totalVolume;
        this.sampled = sampled;
        this.entries = entries;
    }

    public static void encode(S2CSelectionScanPacket pkt, FriendlyByteBuf buf) {
        buf.writeBoolean(pkt.blueprint);
        buf.writeLong(pkt.totalVolume);
        buf.writeBoolean(pkt.sampled);
        buf.writeVarInt(pkt.entries.size());
        for (BlockCount bc : pkt.entries) {
            buf.writeUtf(bc.blockId(), 128);
            buf.writeVarLong(bc.count());
        }
    }

    public static S2CSelectionScanPacket decode(FriendlyByteBuf buf) {
        boolean blueprint=buf.readBoolean();
        long total = buf.readLong();
        boolean sampled = buf.readBoolean();
        int n = buf.readVarInt();
        List<BlockCount> list = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            list.add(new BlockCount(buf.readUtf(128), buf.readVarLong()));
        }
        var packet=new S2CSelectionScanPacket(total,sampled,list);
        packet.blueprint=blueprint; return packet;
    }

    public static void handle(S2CSelectionScanPacket pkt, Supplier<NetworkEvent.Context> ctxSupplier) {
        NetworkEvent.Context ctx = ctxSupplier.get();
        ctx.enqueueWork(() -> DistExecutor.unsafeRunWhenOn(Dist.CLIENT, () -> () -> ClientState.get().applySelectionScan(pkt)));
        ctx.setPacketHandled(true);
    }
}
