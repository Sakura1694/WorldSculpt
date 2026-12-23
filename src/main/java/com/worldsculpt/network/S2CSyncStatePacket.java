package com.worldsculpt.network;

import com.worldsculpt.client.ClientState;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.network.NetworkEvent;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

public final class S2CSyncStatePacket {
    public final boolean engineReady;
    public final boolean hasPermission;
    public final int selectionShape; // 0=Cuboid, 1=Poly2D, 2=Convex, 3=Ellipsoid, 4=Cylinder, 5=Magic
    public final int magicMode;      // 0=单材质, 1=全非空气, 2=混色表白名单
    public final int magicSelectType;// 0=连通模式, 1=范围模式
    public final int magicGap;       // 0=面邻(6向), 1=含斜连(26向), 2=隔1格, 3=隔2格
    public final int magicRangeXZ;
    public final int magicRangeY;
    public final boolean canUndoSelPoint;
    public final boolean hasSelection;
    @Nullable public final BlockPos pos1;
    @Nullable public final BlockPos pos2;
    @Nullable public final BlockPos min;
    @Nullable public final BlockPos max;
    public final long volume;
    public final List<BlockPos> extraPoints;
    public final List<String> schematics;
    public final List<String> historyEntries;
    public final CompoundTag capabilitiesTag;
    public final String statusMessage;
    public final boolean statusIsError;

    public S2CSyncStatePacket(
            boolean engineReady,
            boolean hasPermission,
            int selectionShape,
            int magicMode,
            int magicSelectType,
            int magicGap,
            int magicRangeXZ,
            int magicRangeY,
            boolean canUndoSelPoint,
            boolean hasSelection,
            @Nullable BlockPos pos1,
            @Nullable BlockPos pos2,
            @Nullable BlockPos min,
            @Nullable BlockPos max,
            long volume,
            List<BlockPos> extraPoints,
            List<String> schematics,
            List<String> historyEntries,
            CompoundTag capabilitiesTag,
            String statusMessage,
            boolean statusIsError
    ) {
        this.engineReady = engineReady;
        this.hasPermission = hasPermission;
        this.selectionShape = selectionShape;
        this.magicMode = magicMode;
        this.magicSelectType = magicSelectType;
        this.magicGap = magicGap;
        this.magicRangeXZ = magicRangeXZ;
        this.magicRangeY = magicRangeY;
        this.canUndoSelPoint = canUndoSelPoint;
        this.hasSelection = hasSelection;
        this.pos1 = pos1;
        this.pos2 = pos2;
        this.min = min;
        this.max = max;
        this.volume = volume;
        this.extraPoints = extraPoints != null ? extraPoints : List.of();
        this.schematics = schematics != null ? schematics : List.of();
        this.historyEntries = historyEntries != null ? historyEntries : List.of();
        this.capabilitiesTag = capabilitiesTag != null ? capabilitiesTag : new CompoundTag();
        this.statusMessage = statusMessage != null ? statusMessage : "";
        this.statusIsError = statusIsError;
    }

    public static void encode(S2CSyncStatePacket pkt, FriendlyByteBuf buf) {
        buf.writeBoolean(pkt.engineReady);
        buf.writeBoolean(pkt.hasPermission);
        buf.writeVarInt(pkt.selectionShape);
        buf.writeVarInt(pkt.magicMode);
        buf.writeVarInt(pkt.magicSelectType);
        buf.writeVarInt(pkt.magicGap);
        buf.writeVarInt(pkt.magicRangeXZ);
        buf.writeVarInt(pkt.magicRangeY);
        buf.writeBoolean(pkt.canUndoSelPoint);
        buf.writeBoolean(pkt.hasSelection);
        writeNullablePos(buf, pkt.pos1);
        writeNullablePos(buf, pkt.pos2);
        writeNullablePos(buf, pkt.min);
        writeNullablePos(buf, pkt.max);
        buf.writeLong(pkt.volume);

        buf.writeVarInt(pkt.extraPoints.size());
        for (BlockPos p : pkt.extraPoints) buf.writeBlockPos(p);

        buf.writeVarInt(pkt.schematics.size());
        for (String s : pkt.schematics) buf.writeUtf(s, 128);

        buf.writeVarInt(pkt.historyEntries.size());
        for (String h : pkt.historyEntries) buf.writeUtf(h, 128);

        buf.writeNbt(pkt.capabilitiesTag);
        buf.writeUtf(pkt.statusMessage, 256);
        buf.writeBoolean(pkt.statusIsError);
    }

    public static S2CSyncStatePacket decode(FriendlyByteBuf buf) {
        boolean ready = buf.readBoolean();
        boolean perm = buf.readBoolean();
        int shape = buf.readVarInt();
        int mMode = buf.readVarInt();
        int mType = buf.readVarInt();
        int mGap = buf.readVarInt();
        int mRXZ = buf.readVarInt();
        int mRY = buf.readVarInt();
        boolean canUndoPt = buf.readBoolean();
        boolean hasSel = buf.readBoolean();
        BlockPos p1 = readNullablePos(buf);
        BlockPos p2 = readNullablePos(buf);
        BlockPos mn = readNullablePos(buf);
        BlockPos mx = readNullablePos(buf);
        long vol = buf.readLong();

        int epCount = buf.readVarInt();
        List<BlockPos> ep = new ArrayList<>(epCount);
        for (int i = 0; i < epCount; i++) ep.add(buf.readBlockPos());

        int scCount = buf.readVarInt();
        List<String> sc = new ArrayList<>(scCount);
        for (int i = 0; i < scCount; i++) sc.add(buf.readUtf(128));

        int hCount = buf.readVarInt();
        List<String> hist = new ArrayList<>(hCount);
        for (int i = 0; i < hCount; i++) hist.add(buf.readUtf(128));

        CompoundTag cap = buf.readNbt();
        String msg = buf.readUtf(256);
        boolean err = buf.readBoolean();
        return new S2CSyncStatePacket(ready, perm, shape, mMode, mType, mGap, mRXZ, mRY,
                canUndoPt, hasSel, p1, p2, mn, mx, vol, ep, sc, hist, cap, msg, err);
    }

    private static void writeNullablePos(FriendlyByteBuf buf, @Nullable BlockPos pos) {
        buf.writeBoolean(pos != null);
        if (pos != null) buf.writeBlockPos(pos);
    }

    @Nullable
    private static BlockPos readNullablePos(FriendlyByteBuf buf) {
        return buf.readBoolean() ? buf.readBlockPos() : null;
    }

    public static void handle(S2CSyncStatePacket pkt, Supplier<NetworkEvent.Context> ctxSupplier) {
        NetworkEvent.Context ctx = ctxSupplier.get();
        ctx.enqueueWork(() -> DistExecutor.unsafeRunWhenOn(Dist.CLIENT, () -> () -> ClientState.get().applySync(pkt)));
        ctx.setPacketHandled(true);
    }
}
