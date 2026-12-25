package com.worldsculpt.network;

import com.worldsculpt.client.gui.SurvivalFillScreen;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.network.NetworkEvent;
import java.util.List;
import java.util.function.Supplier;

/** Transfer one page of a server-settled bill, independent of client render filters. */
public record S2CFillReport(int projection, boolean first, boolean last, int placed, int paid, int borrowed,
                            int skipped, String status, List<Row> rows) {
    public record Row(String id,int missing,int borrowed) {}
    public static void encode(S2CFillReport r,FriendlyByteBuf b) {
        b.writeInt(r.projection).writeBoolean(r.first).writeBoolean(r.last);
        b.writeVarInt(r.placed).writeVarInt(r.paid).writeVarInt(r.borrowed).writeVarInt(r.skipped);
        b.writeUtf(r.status);
        b.writeCollection(r.rows,(buf,row)->{
            buf.writeUtf(row.id);
            buf.writeVarInt(row.missing).writeVarInt(row.borrowed);
        });
    }

    public static S2CFillReport decode(FriendlyByteBuf b) {
        return new S2CFillReport(b.readInt(),b.readBoolean(),b.readBoolean(),b.readVarInt(),b.readVarInt(),
                b.readVarInt(),b.readVarInt(),b.readUtf(),b.readList(buf->new Row(buf.readUtf(),buf.readVarInt(),buf.readVarInt())));
    }

    public static void handle(S2CFillReport report,Supplier<NetworkEvent.Context> supplier) {
        var ctx=supplier.get();
        ctx.enqueueWork(()->DistExecutor.unsafeRunWhenOn(Dist.CLIENT,()->()->SurvivalFillScreen.receive(report)));
        ctx.setPacketHandled(true);
    }
}
