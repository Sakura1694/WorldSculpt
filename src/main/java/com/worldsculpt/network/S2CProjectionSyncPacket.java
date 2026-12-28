package com.worldsculpt.network;

import com.worldsculpt.client.ClientProjection;
import com.worldsculpt.server.SculptClipboard;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.network.NetworkEvent;

import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import java.util.zip.Deflater;
import java.util.zip.GZIPOutputStream;

/**
 * Chunked RLE + Gzip full-blueprint transfer packet (Server -> Client) for Persistent Blueprint Projection.
 * Safely streams multi-million-block .litematic / .schem files in <= 60 KB Forge network slices
 * without ever hitting Forge's 1 MB packet cap.
 */
public final class S2CProjectionSyncPacket {
    public static final int MAX_CHUNK_BYTES = 60_000;
    private static final AtomicInteger NEXT_TRANSFER_ID = new AtomicInteger(1);

    public final int transferId;
    public final int chunkIndex;
    public final int totalChunks;
    public final byte[] chunkData;

    public S2CProjectionSyncPacket(int transferId, int chunkIndex, int totalChunks, byte[] chunkData) {
        this.transferId = transferId;
        this.chunkIndex = chunkIndex;
        this.totalChunks = totalChunks;
        this.chunkData = chunkData != null ? chunkData : new byte[0];
    }

    public static void encode(S2CProjectionSyncPacket pkt, FriendlyByteBuf buf) {
        buf.writeVarInt(pkt.transferId);
        buf.writeVarInt(pkt.chunkIndex);
        buf.writeVarInt(pkt.totalChunks);
        buf.writeByteArray(pkt.chunkData);
    }

    public static S2CProjectionSyncPacket decode(FriendlyByteBuf buf) {
        int id = buf.readVarInt();
        int idx = buf.readVarInt();
        int total = buf.readVarInt();
        byte[] data = buf.readByteArray(MAX_CHUNK_BYTES + 1024);
        return new S2CProjectionSyncPacket(id, idx, total, data);
    }

    public static void handle(S2CProjectionSyncPacket pkt, Supplier<NetworkEvent.Context> ctxSupplier) {
        NetworkEvent.Context ctx = ctxSupplier.get();
        ctx.enqueueWork(() -> DistExecutor.unsafeRunWhenOn(Dist.CLIENT, () -> () ->
                ClientProjection.get().receiveChunk(pkt.transferId, pkt.chunkIndex, pkt.totalChunks, pkt.chunkData)));
        ctx.setPacketHandled(true);
    }

    /**
     * Compresses a full SculptClipboard via RLE + Gzip (BEST_SPEED) into a compact byte array.
     * Pure static method (server & unit-test friendly, zero client class refs).
     */
    public static byte[] encodeClipboardPayload(String name, SculptClipboard cb) throws IOException {
        return encodeClipboardPayload(name, cb, false);
    }

    private static byte[] encodeClipboardPayload(String name, SculptClipboard cb, boolean authorized) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream(65536);
        try (BufferedOutputStream bos = new BufferedOutputStream(
                new GZIPOutputStream(baos, 65536) {{ def.setLevel(Deflater.BEST_SPEED); }}, 65536);
             DataOutputStream dos = new DataOutputStream(bos)) {

            dos.writeUTF(name != null ? name : "蓝图投影");
            dos.writeInt(cb.sizeX);
            dos.writeInt(cb.sizeY);
            dos.writeInt(cb.sizeZ);

            List<BlockState> pal = cb.getPaletteList();
            writeVarInt(dos, pal.size());
            for (BlockState bs : pal) {
                dos.writeUTF(BlockStateParser.serialize(bs));
            }

            // Run-Length Encode raw palette indices in flat (dy, dz, dx) order
            int total = (int) cb.getVolume();
            int i = 0;
            while (i < total) {
                int pid = cb.getRawPaletteIndex(i);
                int run = 1;
                while (i + run < total && cb.getRawPaletteIndex(i + run) == pid && run < 1_000_000) {
                    run++;
                }
                writeVarInt(dos, pid);
                writeVarInt(dos, run);
                i += run;
            }
            if (authorized) com.worldsculpt.server.ProjectionInventory.summarize(cb).write(dos);
        }
        return baos.toByteArray();
    }

    /**
     * Streams a full SculptClipboard to the player in <= 60 KB slices.
     * Returns total compressed byte length for logging/feedback.
     */
    public static int sendClipboard(ServerPlayer player, String name, SculptClipboard cb) throws IOException {
        return sendClipboard(player,name,cb,false);
    }
    public static int sendClipboard(ServerPlayer player, String name, SculptClipboard cb, boolean repaint) throws IOException {
        boolean authorized = player.hasPermissions(2) ||
                player.server.isSingleplayerOwner(player.getGameProfile());
        byte[] payload = encodeClipboardPayload(name, cb, authorized);
        int transferId = NEXT_TRANSFER_ID.getAndIncrement() & 0x3fffffff;
        if (repaint) transferId |= 0x40000000;
        int totalChunks = Math.max(1, (payload.length + MAX_CHUNK_BYTES - 1) / MAX_CHUNK_BYTES);
        for (int c = 0; c < totalChunks; c++) {
            int offset = c * MAX_CHUNK_BYTES;
            int len = Math.min(MAX_CHUNK_BYTES, payload.length - offset);
            byte[] slice = new byte[len];
            System.arraycopy(payload, offset, slice, 0, len);
            SculptNetwork.sendToPlayer(player, new S2CProjectionSyncPacket(transferId, c, totalChunks, slice));
        }
        var session=com.worldsculpt.server.ServerSculptEngine.getSession(player);
        session.projectionName = name;
        session.projectionId=transferId;
        session.projectionSource=cb;
        return payload.length;
    }

    private static void writeVarInt(DataOutputStream out, int v) throws IOException {
        while ((v & ~0x7F) != 0) {
            out.writeByte((v & 0x7F) | 0x80);
            v >>>= 7;
        }
        out.writeByte(v);
    }
}
