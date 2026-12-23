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
 * Syncs a player's Blueprint Projection Loan ledger & server credit limit to the client.
 */
public final class S2CLoanStatePacket {
    public final int creditLimit;
    public final int totalDebt;
    public final boolean canEditLimit;
    public final Map<String, Integer> debts;

    public S2CLoanStatePacket(int creditLimit, int totalDebt, boolean canEditLimit, Map<String, Integer> debts) {
        this.creditLimit = creditLimit;
        this.totalDebt = totalDebt;
        this.canEditLimit = canEditLimit;
        this.debts = debts != null ? debts : Map.of();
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
        return new S2CLoanStatePacket(lim, tot, canEdit, map);
    }

    public static void handle(S2CLoanStatePacket pkt, Supplier<NetworkEvent.Context> ctxSupplier) {
        NetworkEvent.Context ctx = ctxSupplier.get();
        ctx.enqueueWork(() -> DistExecutor.unsafeRunWhenOn(Dist.CLIENT, () -> () ->
                ClientProjection.get().applyLoanState(pkt.creditLimit, pkt.totalDebt, pkt.canEditLimit, pkt.debts)));
        ctx.setPacketHandled(true);
    }
}
