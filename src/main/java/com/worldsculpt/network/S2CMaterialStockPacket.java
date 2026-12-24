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
 * to the client's MaterialListScreen with separated available vs locked counts and batch append support.
 */
public final class S2CMaterialStockPacket {
    public record StockEntry(long available, long locked) {
        public long total() {
            return available + locked;
        }
    }

    public final boolean append;
    public final boolean incomplete;
    public final String warningMsg;
    public final Map<String, StockEntry> stockByBlockId;

    public S2CMaterialStockPacket(boolean append, boolean incomplete, String warningMsg,
                                  Map<String, StockEntry> stockByBlockId) {
        this.append = append;
        this.incomplete = incomplete;
        this.warningMsg = warningMsg != null ? warningMsg : "";
        this.stockByBlockId = stockByBlockId != null ? stockByBlockId : Map.of();
    }

    public static void encode(S2CMaterialStockPacket pkt, FriendlyByteBuf buf) {
        buf.writeBoolean(pkt.append);
        buf.writeBoolean(pkt.incomplete);
        buf.writeUtf(pkt.warningMsg, 256);
        buf.writeVarInt(pkt.stockByBlockId.size());
        for (Map.Entry<String, StockEntry> e : pkt.stockByBlockId.entrySet()) {
            buf.writeUtf(e.getKey(), 256);
            buf.writeVarLong(Math.max(0L, e.getValue().available()));
            buf.writeVarLong(Math.max(0L, e.getValue().locked()));
        }
    }

    public static S2CMaterialStockPacket decode(FriendlyByteBuf buf) {
        boolean append = buf.readBoolean();
        boolean inc = buf.readBoolean();
        String warn = buf.readUtf(256);
        int n = buf.readVarInt();
        Map<String, StockEntry> map = new LinkedHashMap<>(n);
        for (int i = 0; i < n; i++) {
            String key = buf.readUtf(256);
            long avail = buf.readVarLong();
            long locked = buf.readVarLong();
            map.put(key, new StockEntry(avail, locked));
        }
        return new S2CMaterialStockPacket(append, inc, warn, map);
    }

    public static void handle(S2CMaterialStockPacket pkt, Supplier<NetworkEvent.Context> ctxSupplier) {
        NetworkEvent.Context ctx = ctxSupplier.get();
        ctx.enqueueWork(() -> DistExecutor.unsafeRunWhenOn(Dist.CLIENT, () -> () ->
                ClientProjection.get().applyMaterialStock(pkt.append, pkt.incomplete, pkt.warningMsg, pkt.stockByBlockId)));
        ctx.setPacketHandled(true);
    }
}
