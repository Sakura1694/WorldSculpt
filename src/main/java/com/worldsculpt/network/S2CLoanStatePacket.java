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
 * Syncs a player's Blueprint Projection Loan ledger, server credit limit,
 * and any unresolved/uncertain settlement transaction requiring reconciliation.
 */
public final class S2CLoanStatePacket {
    public final int creditLimit;
    public final int totalDebt;
    public final boolean canEditLimit;
    public final Map<String, Integer> debts;
    public final String unresolvedTxId;
    public final String unresolvedTxReason;

    public S2CLoanStatePacket(int creditLimit, int totalDebt, boolean canEditLimit, Map<String, Integer> debts) {
        this(creditLimit, totalDebt, canEditLimit, debts, "", "");
    }

    public S2CLoanStatePacket(int creditLimit, int totalDebt, boolean canEditLimit, Map<String, Integer> debts,
                              String unresolvedTxId, String unresolvedTxReason) {
        this.creditLimit = creditLimit;
        this.totalDebt = totalDebt;
        this.canEditLimit = canEditLimit;
        this.debts = debts != null ? debts : Map.of();
        this.unresolvedTxId = unresolvedTxId != null ? unresolvedTxId : "";
        this.unresolvedTxReason = unresolvedTxReason != null ? unresolvedTxReason : "";
    }

    public static void encode(S2CLoanStatePacket pkt, FriendlyByteBuf buf) {
        buf.writeVarInt(pkt.creditLimit);
        buf.writeVarInt(pkt.totalDebt);
        buf.writeBoolean(pkt.canEditLimit);
        buf.writeVarInt(pkt.debts.size());
        for (Map.Entry<String, Integer> e : pkt.debts.entrySet()) {
            buf.writeUtf(e.getKey(), 256);
            buf.writeVarInt(e.getValue());
        }
        buf.writeUtf(pkt.unresolvedTxId, 64);
        buf.writeUtf(pkt.unresolvedTxReason, 256);
    }

    public static S2CLoanStatePacket decode(FriendlyByteBuf buf) {
        int lim = buf.readVarInt();
        int tot = buf.readVarInt();
        boolean canEdit = buf.readBoolean();
        int n = buf.readVarInt();
        Map<String, Integer> map = new LinkedHashMap<>(n);
        for (int i = 0; i < n; i++) {
            map.put(buf.readUtf(256), buf.readVarInt());
        }
        String txId = buf.isReadable() ? buf.readUtf(64) : "";
        String txReason = buf.isReadable() ? buf.readUtf(256) : "";
        return new S2CLoanStatePacket(lim, tot, canEdit, map, txId, txReason);
    }

    public static void handle(S2CLoanStatePacket pkt, Supplier<NetworkEvent.Context> ctxSupplier) {
        NetworkEvent.Context ctx = ctxSupplier.get();
        ctx.enqueueWork(() -> DistExecutor.unsafeRunWhenOn(Dist.CLIENT, () -> () ->
                ClientProjection.get().applyLoanState(
                        pkt.creditLimit, pkt.totalDebt, pkt.canEditLimit, pkt.debts,
                        pkt.unresolvedTxId, pkt.unresolvedTxReason)));
        ctx.setPacketHandled(true);
    }
}
