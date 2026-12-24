package com.worldsculpt.network;

import com.worldsculpt.client.ClientState;
import net.minecraft.core.BlockPos;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.network.NetworkEvent;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

/**
 * Unified 3D preview & voxel packet with 3-tier anti-lag LOD:
 * - KIND_CLIPBOARD_PASTE:    standard Copy / Schematic load preview
 * - KIND_CLIPBOARD_MOVE:     Cut-Move preview
 * - KIND_SELECTION_SNAPSHOT: selection snapshot for Stack / Rotate Copies / 3D Deform
 * - KIND_MAGIC_SELECTION:    exact exposed voxels of Magic Select for real-shape 3D highlight!
 */
public final class S2CPreviewDataPacket {
    public static final int KIND_REPAINT = 4;
    public static final int KIND_CLIPBOARD_PASTE    = 0;
    public static final int KIND_CLIPBOARD_MOVE     = 1;
    public static final int KIND_SELECTION_SNAPSHOT = 2;
    public static final int KIND_MAGIC_SELECTION    = 3;

    public static final int DETAIL_FULL_BLOCKS = 0; // <= 6,000 visible surface blocks
    public static final int DETAIL_COLOR_BOXES = 1; // <= 20,000 visible surface blocks
    public static final int DETAIL_BOX_ONLY    = 2; // > 20,000

    public final int kind;
    public final boolean hasData;
    public final BlockPos sourceMin;
    public final int sizeX;
    public final int sizeY;
    public final int sizeZ;
    public final int pos1RelX;
    public final int pos1RelY;
    public final int pos1RelZ;
    public final int playerRelX;
    public final int playerRelY;
    public final int playerRelZ;
    public final int totalNonAir;
    public final int detailLevel;
    public final List<String> palette;
    public final short[] blockData; // packed [dx, dy, dz, paletteIdx] * N

    public S2CPreviewDataPacket(int kind, boolean hasData, BlockPos sourceMin,
                                int sizeX, int sizeY, int sizeZ,
                                int pos1RelX, int pos1RelY, int pos1RelZ,
                                int playerRelX, int playerRelY, int playerRelZ,
                                int totalNonAir, int detailLevel,
                                List<String> palette, short[] blockData) {
        this.kind = kind;
        this.hasData = hasData;
        this.sourceMin = sourceMin != null ? sourceMin : BlockPos.ZERO;
        this.sizeX = sizeX;
        this.sizeY = sizeY;
        this.sizeZ = sizeZ;
        this.pos1RelX = pos1RelX;
        this.pos1RelY = pos1RelY;
        this.pos1RelZ = pos1RelZ;
        this.playerRelX = playerRelX;
        this.playerRelY = playerRelY;
        this.playerRelZ = playerRelZ;
        this.totalNonAir = totalNonAir;
        this.detailLevel = detailLevel;
        this.palette = palette != null ? palette : List.of();
        this.blockData = blockData != null ? blockData : new short[0];
    }

    public static void encode(S2CPreviewDataPacket pkt, FriendlyByteBuf buf) {
        buf.writeVarInt(pkt.kind);
        buf.writeBoolean(pkt.hasData);
        buf.writeBlockPos(pkt.sourceMin);
        buf.writeVarInt(pkt.sizeX);
        buf.writeVarInt(pkt.sizeY);
        buf.writeVarInt(pkt.sizeZ);
        buf.writeVarInt(pkt.pos1RelX);
        buf.writeVarInt(pkt.pos1RelY);
        buf.writeVarInt(pkt.pos1RelZ);
        buf.writeVarInt(pkt.playerRelX);
        buf.writeVarInt(pkt.playerRelY);
        buf.writeVarInt(pkt.playerRelZ);
        buf.writeVarInt(pkt.totalNonAir);
        buf.writeVarInt(pkt.detailLevel);
        buf.writeVarInt(pkt.palette.size());
        for (String s : pkt.palette) buf.writeUtf(s, 256);
        buf.writeVarInt(pkt.blockData.length);
        for (short v : pkt.blockData) buf.writeShort(v);
    }

    public static S2CPreviewDataPacket decode(FriendlyByteBuf buf) {
        int kind = buf.readVarInt();
        boolean hasData = buf.readBoolean();
        BlockPos srcMin = buf.readBlockPos();
        int sx = buf.readVarInt();
        int sy = buf.readVarInt();
        int sz = buf.readVarInt();
        int p1x = buf.readVarInt();
        int p1y = buf.readVarInt();
        int p1z = buf.readVarInt();
        int prx = buf.readVarInt();
        int pry = buf.readVarInt();
        int prz = buf.readVarInt();
        int nonAir = buf.readVarInt();
        int detail = buf.readVarInt();
        int palSize = buf.readVarInt();
        List<String> pal = new ArrayList<>(palSize);
        for (int i = 0; i < palSize; i++) pal.add(buf.readUtf(256));
        int len = buf.readVarInt();
        short[] arr = new short[len];
        for (int i = 0; i < len; i++) arr[i] = buf.readShort();
        return new S2CPreviewDataPacket(kind, hasData, srcMin, sx, sy, sz, p1x, p1y, p1z, prx, pry, prz, nonAir, detail, pal, arr);
    }

    public static void handle(S2CPreviewDataPacket pkt, Supplier<NetworkEvent.Context> ctxSupplier) {
        NetworkEvent.Context ctx = ctxSupplier.get();
        ctx.enqueueWork(() -> DistExecutor.unsafeRunWhenOn(Dist.CLIENT, () -> () -> ClientState.get().applyPreviewData(pkt)));
        ctx.setPacketHandled(true);
    }
}
