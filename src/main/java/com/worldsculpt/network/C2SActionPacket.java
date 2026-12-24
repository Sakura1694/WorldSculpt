package com.worldsculpt.network;

import com.worldsculpt.server.ServerEvents;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.network.NetworkEvent;

import java.util.function.Supplier;

public final class C2SActionPacket {
    public enum ActionType {
        // Sync & Selection
        REQUEST_SYNC,
        SET_SELECTION_SHAPE,   // shape: 0=Cuboid, 1=Poly2D, 2=Convex, 3=Ellipsoid, 4=Cylinder, 5=Magic
        SELECT_POINT,          // primary(bool), pos(long), magicOp(int: 0=new,1=add,2=sub), magicMode(int), whitelist(ListTag)
        SELECT_UNDO_POINT,     // undo last vertex or magic add/sub step
        SET_MAGIC_MODE,        // magicMode(int: 0=single, 1=allNonAir, 2=whitelist)
        DESELECT,
        SCAN_SELECTION,
        REQUEST_SEL_SNAPSHOT,  // snapshot selection blocks to client for real-textured Stack / Array / Deform preview

        // Region operations
        FILL,
        REPLACE,
        WALLS,
        FACES,
        FRAME,                 // 12-edge hollow wireframe skeleton
        CLEAR,
        STACK,
        SMOOTH,
        REGEN,                 // native ChunkGenerator terrain regeneration
        EXPAND,
        CONTRACT,
        SHIFT,
        SET_BIOME,
        UNDO,
        REDO,

        // Copy / Move / Blueprint Library
        COPY,
        PREPARE_MOVE,          // copies selection and enters Cut-Move preview mode
        PASTE,                 // supports paste or cut-move (cutMove=true clears source in same EditBatch!)
        SCHEM_SAVE,
        SCHEM_LOAD,
        SCHEM_DELETE,
        SCHEM_LIST,
        SCHEM_RANDOM_STAMP,
        REQUEST_PROJECTION,    // streams full RLE+Gzip blueprint to client for persistent hologram projection
        PROJECTION_FILL_LAYER, // Creative/OP helper: auto-fill current projection layer (or all layers) with Undo
        PROJECTION_LOAN_PLACE, // Survival/Creative: place aimed projection block (consume inventory or borrow on credit)
        PROJECTION_LOAN_SYNC,  // Request player's current loan ledger & server credit limit
        PROJECTION_LOAN_REPAY, // Repay specific or all owed blocks from expanded/paged inventory + backpacks/shulkers
        PROJECTION_LOAN_SET_LIMIT, // OP-only: adjust server projection credit limit (0 = unlimited)
        PROJECTION_LOAN_RECONCILE, // OP-only: clear an UNCERTAIN/PENDING settlement after audit
        PROJECTION_COUNT_STOCK,    // Request PocketPages/vanilla stock count for MaterialListScreen
        PROJECTION_SHARE,          // Broadcast active projection placement to teammates in same dimension

        // Geometry, Curves, Spline/Sweep & Extrude
        GEOMETRY_APPLY,
        SPLINE_APPLY,              // Multi-point Catmull-Rom road / curved bridge-wall / clipboard section sweep
        EXTRUDE_APPLY,

        // Radial Array & 3D Deform
        ROTATE_COPIES_APPLY,
        DEFORM_APPLY,

        // Terrain Brushes (12 brushes + masks/gradient), Flood Fill/Drain, Nature Trees/Boulders + Shatter tool
        BRUSH_APPLY,
        SHATTER_APPLY,
        FLOOD_FILL_APPLY,          // Horizontal flood-fill water or drain water/kelp
        NATURE_GEN_APPLY,          // Procedural pine / broadleaf / banyan / boulder generator
        GRADIENT_FILL_APPLY,       // Selection Y-height gradient fill (bottom pattern -> top pattern with noise)

        // Builder Capabilities, Quick World Controls, Attributes, Undo Jump & Display Entities
        SYNC_CAPABILITIES,
        SET_GAMEMODE,
        WORLD_CONTROL,         // time / weather quick buttons
        EDIT_BLOCK_STATE,
        SCAN_SELECTION_ATTRS,  // scan block types & properties in selection for batch attribute edit
        BATCH_EDIT_BLOCK_STATE,// batch set property on matching blocks in selection
        BUILDER_CLICK_OP,      // Tinker / ReplaceMode / ForcePlace / AngelPlace / Bulldozer break
        DISPLAY_ENTITY_OP,     // spawn / move / scale / rotate / duplicate / snap / delete / setText / linearArray
        ENTITY_TEMPLATE_OP,    // save / list / load / delete .wsent display-entity group templates
        UNDO_TO_INDEX,         // jump undo back N steps from visual history panel
        CLEAN_ILLEGAL_BLOCKS,  // clean or physically settle floating snow / illegal attached blocks / liquids in selection
        REMAP_MISSING_BLOCKS,   // remap unsupported/missing cross-version blocks in active clipboard or projection
        REPAINT_BLUEPRINT
    }

    public final ActionType action;
    public final CompoundTag data;

    public C2SActionPacket(ActionType action, CompoundTag data) {
        this.action = action;
        this.data = data != null ? data : new CompoundTag();
    }

    public static C2SActionPacket simple(ActionType action) {
        return new C2SActionPacket(action, new CompoundTag());
    }

    public static C2SActionPacket withPattern(ActionType action, String pattern) {
        CompoundTag t = new CompoundTag();
        t.putString("pattern", pattern != null ? pattern : "");
        return new C2SActionPacket(action, t);
    }

    public static C2SActionPacket selectPoint(boolean primary, BlockPos pos) {
        CompoundTag t = new CompoundTag();
        t.putBoolean("primary", primary);
        t.putLong("pos", pos.asLong());
        return new C2SActionPacket(ActionType.SELECT_POINT, t);
    }

    public static void encode(C2SActionPacket pkt, FriendlyByteBuf buf) {
        buf.writeEnum(pkt.action);
        buf.writeNbt(pkt.data);
    }

    public static C2SActionPacket decode(FriendlyByteBuf buf) {
        ActionType act = buf.readEnum(ActionType.class);
        CompoundTag tag = buf.readNbt();
        return new C2SActionPacket(act, tag);
    }

    public static void handle(C2SActionPacket pkt, Supplier<NetworkEvent.Context> ctxSupplier) {
        NetworkEvent.Context ctx = ctxSupplier.get();
        ctx.enqueueWork(() -> {
            ServerPlayer player = ctx.getSender();
            if (player != null) {
                ServerEvents.handlePacket(player, pkt);
            }
        });
        ctx.setPacketHandled(true);
    }
}
