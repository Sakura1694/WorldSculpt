package com.worldsculpt.network;

import com.worldsculpt.client.ClientProjection;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.network.NetworkEvent;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Syncs authoritative server-counted inventory stock (PocketPagesAPI v1 + offhand, or vanilla)
 * to the client's MaterialListScreen so players see "背包已有 / 还需采购" per block type!
 */
public final class S2CMaterialStockPacket {
    public final boolean incomplete;
    public final String warningMsg;
    public final Map<String, Long> stockByBlockId;

    public S2CMaterialStockPacket(boolean incomplete, String warningMsg, Map<String, Long> stockByBlockId) {
        this.incomplete = incomplete;
        this.warningMsg = warningMsg != null ? warningMsg : "";
        this.stockByBlockId = stockByBlockId != null ? stockByBlockId : Map.of();
    }

    public static void encode(S2CMaterialStockPacket pkt, FriendlyByteBuf buf) {
        buf.writeBoolean(pkt.incomplete);
        buf.writeUtf(pkt.warningMsg, 256);
        buf.writeVarInt(pkt.stockByBlockId.size());
        for (Map.Entry<String, Long> e : pkt.stockByBlockId.entrySet()) {
            buf.writeUtf(e.getKey(), 256);
            buf.writeVarLong(e.getValue());
        }
    }

    public static S2CMaterialStockPacket decode(FriendlyByteBuf buf) {
        boolean inc = buf.readBoolean();
        String warn = buf.readUtf(256);
        int n = buf.readVarInt();
        Map<String, Long> map = new LinkedHashMap<>(n);
        for (int i = 0; i < n; i++) {
            map.put(buf.readUtf(256), buf.readVarLong());
        }
        return new S2CMaterialStockPacket(inc, warn, map);
    }

    public static void handle(S2CMaterialStockPacket pkt, Supplier<NetworkEvent.Context> ctxSupplier) {
        NetworkEvent.Context ctx = ctxSupplier.get();
        ctx.enqueueWork(() -> DistExecutor.unsafeRunWhenOn(Dist.CLIENT, () -> () ->
                ClientProjection.get().applyMaterialStock(pkt.incomplete, pkt.warningMsg, pkt.stockByBlockId)));
        ctx.setPacketHandled(true);
    }
}
