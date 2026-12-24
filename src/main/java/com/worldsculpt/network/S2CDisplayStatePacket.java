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
 * Syncs Display Entity multi-selection IDs, live 3D Display Copy/Cut-Move preview boxes,
 * and saved .wsent Display Entity group template names from server to client.
 */
public final class S2CDisplayStatePacket {
    public static final int KIND_SELECT_IDS        = 0;
    public static final int KIND_CLIPBOARD_PREVIEW = 1;
    public static final int KIND_TEMPLATE_LIST     = 2;
    public static final int KIND_COLLISION_STATE   = 3;

    public record PreviewBox(float relX, float relY, float relZ,
                             float sizeX, float sizeY, float sizeZ, int entityKind) {}

    public final int kind;
    public final int[] entityIds;
    public final boolean isCut;
    public final List<PreviewBox> previewBoxes;
    public final List<String> templateNames;

    private S2CDisplayStatePacket(int kind, int[] entityIds, boolean isCut,
                                  List<PreviewBox> previewBoxes, List<String> templateNames) {
        this.kind = kind;
        this.entityIds = entityIds != null ? entityIds : new int[0];
        this.isCut = isCut;
        this.previewBoxes = previewBoxes != null ? previewBoxes : List.of();
        this.templateNames = templateNames != null ? templateNames : List.of();
    }

    public static S2CDisplayStatePacket selectIds(int[] ids) {
        return new S2CDisplayStatePacket(KIND_SELECT_IDS, ids, false, List.of(), List.of());
    }

    public static S2CDisplayStatePacket clipboardPreview(boolean isCut, List<PreviewBox> boxes) {
        return new S2CDisplayStatePacket(KIND_CLIPBOARD_PREVIEW, new int[0], isCut, boxes, List.of());
    }

    public static S2CDisplayStatePacket templateList(List<String> names) {
        return new S2CDisplayStatePacket(KIND_TEMPLATE_LIST, new int[0], false, List.of(), names);
    }

    public static S2CDisplayStatePacket collisionState(int entityId, boolean enabled) {
        return new S2CDisplayStatePacket(KIND_COLLISION_STATE, new int[]{entityId}, enabled, List.of(), List.of());
    }

    public static void encode(S2CDisplayStatePacket pkt, FriendlyByteBuf buf) {
        buf.writeVarInt(pkt.kind);
        buf.writeVarIntArray(pkt.entityIds);
        buf.writeBoolean(pkt.isCut);
        buf.writeVarInt(pkt.previewBoxes.size());
        for (PreviewBox pb : pkt.previewBoxes) {
            buf.writeFloat(pb.relX());
            buf.writeFloat(pb.relY());
            buf.writeFloat(pb.relZ());
            buf.writeFloat(pb.sizeX());
            buf.writeFloat(pb.sizeY());
            buf.writeFloat(pb.sizeZ());
            buf.writeVarInt(pb.entityKind());
        }
        buf.writeVarInt(pkt.templateNames.size());
        for (String name : pkt.templateNames) {
            buf.writeUtf(name, 128);
        }
    }

    public static S2CDisplayStatePacket decode(FriendlyByteBuf buf) {
        int kind = buf.readVarInt();
        int[] ids = buf.readVarIntArray();
        boolean isCut = buf.readBoolean();
        int count = buf.readVarInt();
        List<PreviewBox> boxes = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            boxes.add(new PreviewBox(
                    buf.readFloat(), buf.readFloat(), buf.readFloat(),
                    buf.readFloat(), buf.readFloat(), buf.readFloat(),
                    buf.readVarInt()
            ));
        }
        List<String> templates = new ArrayList<>();
        if (buf.isReadable()) {
            int tc = buf.readVarInt();
            for (int i = 0; i < tc; i++) templates.add(buf.readUtf(128));
        }
        return new S2CDisplayStatePacket(kind, ids, isCut, boxes, templates);
    }

    public static void handle(S2CDisplayStatePacket pkt, Supplier<NetworkEvent.Context> ctxSupplier) {
        NetworkEvent.Context ctx = ctxSupplier.get();
        ctx.enqueueWork(() -> DistExecutor.unsafeRunWhenOn(Dist.CLIENT, () -> () -> ClientState.get().applyDisplayState(pkt)));
        ctx.setPacketHandled(true);
    }
}
