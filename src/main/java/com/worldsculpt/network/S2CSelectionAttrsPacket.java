package com.worldsculpt.network;

import com.worldsculpt.client.ClientState;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.network.NetworkEvent;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

/**
 * Carries the list of block types (with editable properties) present in the player's current selection,
 * enabling batch Block Attribute editing across an entire selection.
 */
public final class S2CSelectionAttrsPacket {
    public record AttrBlockEntry(String blockId, String sampleStateStr, long count) {}

    public final List<AttrBlockEntry> entries;

    public S2CSelectionAttrsPacket(List<AttrBlockEntry> entries) {
        this.entries = entries != null ? entries : List.of();
    }

    public static void encode(S2CSelectionAttrsPacket pkt, FriendlyByteBuf buf) {
        buf.writeVarInt(pkt.entries.size());
        for (AttrBlockEntry e : pkt.entries) {
            buf.writeUtf(e.blockId(), 128);
            buf.writeUtf(e.sampleStateStr(), 512);
            buf.writeVarLong(e.count());
        }
    }

    public static S2CSelectionAttrsPacket decode(FriendlyByteBuf buf) {
        int n = buf.readVarInt();
        List<AttrBlockEntry> list = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            list.add(new AttrBlockEntry(buf.readUtf(128), buf.readUtf(512), buf.readVarLong()));
        }
        return new S2CSelectionAttrsPacket(list);
    }

    public static void handle(S2CSelectionAttrsPacket pkt, Supplier<NetworkEvent.Context> ctxSupplier) {
        NetworkEvent.Context ctx = ctxSupplier.get();
        ctx.enqueueWork(() -> DistExecutor.unsafeRunWhenOn(Dist.CLIENT, () -> () -> ClientState.get().applySelectionAttrs(pkt)));
        ctx.setPacketHandled(true);
    }
}
