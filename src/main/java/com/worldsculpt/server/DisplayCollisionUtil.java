package com.worldsculpt.server;

import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.joml.Vector4f;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** Authoritative display snapshots and migration of legacy barrier blocks. */
public final class DisplayCollisionUtil {
    public static final String TAG_COLLISION_ENABLED = "ws_collision";
    public static final String TAG_BARRIER_POSITIONS = "ws_barriers";
    private static final int MAX_BARRIERS_PER_ENTITY = 2048;

    private DisplayCollisionUtil() {}

    public static boolean hasCollision(Display disp) {
        return disp != null && disp.getPersistentData().getBoolean(TAG_COLLISION_ENABLED);
    }

    static String facing(Display display) {
        String mode = display.saveWithoutId(new CompoundTag()).getString("billboard");
        return mode.isEmpty() ? "fixed" : mode;
    }

    static boolean requiresFixed(Display display) {
        var data = display.getPersistentData();
        return hasCollision(display) || data.getBoolean("ws_double") || data.hasUUID("ws_pair");
    }

    // A legacy group may already contain a rotating solid. Let the user repair it in one click.
    static String nextFacing(String current, boolean constrained, boolean needsRepair) {
        if (needsRepair) return "fixed";
        String next = switch (current) {
            case "fixed" -> "center";
            case "center" -> "vertical";
            default -> "fixed";
        };
        return constrained && !"fixed".equals(next) ? null : next;
    }

    static boolean canEnableCollision(List<Display> displays) {
        return displays.stream().allMatch(d -> "fixed".equals(facing(d)));
    }

    public static void setCollisionEnabled(Display disp, boolean enabled) {
        if (disp == null) return;
        disp.getPersistentData().putBoolean(TAG_COLLISION_ENABLED, enabled);
    }

    /**
     * Captures complete serializable entity NBT (including "id", "UUID", "Pos", "ForgeData", "transformation", etc.)
     * suitable for exact Undo/Redo and Display Clipboard copy/paste.
     */
    public static CompoundTag captureFullNbt(Entity entity) {
        CompoundTag tag = new CompoundTag();
        entity.save(tag);
        return tag;
    }

    /**
     * Removes all barrier blocks currently owned by {@code disp} (only touching blocks that are still BARRIER).
     */
    public static int clearBarriers(ServerLevel level, Display disp, List<SculptHistory.BlockChange> blockChanges) {
        CompoundTag pd = disp.getPersistentData();
        if (!pd.contains(TAG_BARRIER_POSITIONS)) return 0;
        long[] arr = pd.getLongArray(TAG_BARRIER_POSITIONS);
        int removed = 0;
        int flags = Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE;
        BlockState air = Blocks.AIR.defaultBlockState();
        for (long packed : arr) {
            BlockPos bp = BlockPos.of(packed);
            if (!level.isInWorldBounds(bp)) continue;
            BlockState cur = level.getBlockState(bp);
            if (cur.is(Blocks.BARRIER)) {
                SculptHistory.setBlockRaw(level, bp, air, null, flags);
                blockChanges.add(new SculptHistory.BlockChange(bp, cur, null, air, null));
                removed++;
            }
        }
        pd.remove(TAG_BARRIER_POSITIONS);
        return removed;
    }

    /**
     * Plan B (v2.3.0): Cleans up any legacy barrier blocks from older versions, refreshes exact dual-side
     * sub-block collision cache, and broadcasts collision toggle state to all tracking players.
     */
    public static int syncBarriers(ServerLevel level, Display disp, List<SculptHistory.BlockChange> blockChanges) {
        clearBarriers(level, disp, blockChanges);
        return refresh(disp);
    }

    public static com.worldsculpt.network.S2CDisplayStatePacket snapshot(Display d) {
        var pd = d.getPersistentData();
        // Non-solid outlines let builders inspect the shape before enabling collisions.
        var boxes = hasCollision(d) || pd.getBoolean("ws_use") || pd.contains("ws_item_boxes") ? com.worldsculpt.common.DisplayCollisionPhysics.getWorldCollisionBoxes(d)
                : List.<net.minecraft.world.phys.AABB>of();
        var packet=com.worldsculpt.network.S2CDisplayStatePacket.snapshot(d.getId(), boxes,
                pd.hasUUID("ws_group") ? pd.getUUID("ws_group") : null, pd.getBoolean("ws_use"));
        packet.solid=hasCollision(d);
        packet.doubleDoor=pd.getBoolean("ws_double");
        return packet;
    }

    static void register(Display d,com.worldsculpt.network.S2CDisplayStatePacket packet) {
        var index=com.worldsculpt.common.DisplayIndex.of(d.level());
        var data=d.getPersistentData();
        index.link(d.getId(),packet.group,data.hasUUID("ws_pair")?data.getUUID("ws_pair"):null);
        index.replace(d.getId(),packet.solid?packet.collision:List.of());
    }

    public static int refresh(Display d) {
        var packet = snapshot(d);
        register(d,packet);
        com.worldsculpt.network.SculptNetwork.CHANNEL.send(
                net.minecraftforge.network.PacketDistributor.TRACKING_ENTITY.with(() -> d),packet);
        return packet.solid?packet.collision.size():0;
    }

    public static void forget(Display d) {
        com.worldsculpt.common.DisplayIndex.of(d.level()).replace(d.getId(),List.of());
        com.worldsculpt.network.SculptNetwork.CHANNEL.send(
                net.minecraftforge.network.PacketDistributor.TRACKING_ENTITY.with(() -> d),
                com.worldsculpt.network.S2CDisplayStatePacket.snapshot(d.getId(),List.of(),null,false));
    }

    /**
     * Computes integer world BlockPos cells overlapping the entity's transformed 3D OBB.
     */
    public static Set<BlockPos> computeOccupiedVoxels(Display disp) {
        Set<BlockPos> result = new LinkedHashSet<>();
        CompoundTag nbt = new CompoundTag();
        disp.saveWithoutId(nbt);

        float tx = 0f, ty = 0f, tz = 0f;
        float sx = 1f, sy = 1f, sz = 1f;
        Quaternionf leftQ = new Quaternionf();
        Quaternionf rightQ = new Quaternionf();

        if (nbt.contains("transformation", 10)) {
            CompoundTag tr = nbt.getCompound("transformation");
            ListTag tList = tr.getList("translation", 5);
            if (tList.size() == 3) {
                tx = tList.getFloat(0); ty = tList.getFloat(1); tz = tList.getFloat(2);
            }
            ListTag sList = tr.getList("scale", 5);
            if (sList.size() == 3) {
                sx = sList.getFloat(0); sy = sList.getFloat(1); sz = sList.getFloat(2);
            }
            ListTag lrList = tr.getList("left_rotation", 5);
            if (lrList.size() == 4) {
                leftQ.set(lrList.getFloat(0), lrList.getFloat(1), lrList.getFloat(2), lrList.getFloat(3));
            }
            ListTag rrList = tr.getList("right_rotation", 5);
            if (rrList.size() == 4) {
                rightQ.set(rrList.getFloat(0), rrList.getFloat(1), rrList.getFloat(2), rrList.getFloat(3));
            }
        }

        // Local model bounds: BlockDisplay occupies [0,1]^3; ItemDisplay & TextDisplay occupy [-0.5,0.5]^3
        float loX = (disp instanceof Display.BlockDisplay) ? 0.0f : -0.45f;
        float loY = (disp instanceof Display.BlockDisplay) ? 0.0f : -0.45f;
        float loZ = (disp instanceof Display.BlockDisplay) ? 0.0f : -0.45f;
        float hiX = (disp instanceof Display.BlockDisplay) ? 1.0f : 0.45f;
        float hiY = (disp instanceof Display.BlockDisplay) ? 1.0f : 0.45f;
        float hiZ = (disp instanceof Display.BlockDisplay) ? 1.0f : 0.45f;

        // World transform: T(entityPos) * T(translation) * R(leftQ) * S(scale) * R(rightQ)
        Matrix4f mat = new Matrix4f()
                .translate((float) disp.getX() + tx, (float) disp.getY() + ty, (float) disp.getZ() + tz)
                .rotate(leftQ)
                .scale(Math.max(0.05f, Math.abs(sx)), Math.max(0.05f, Math.abs(sy)), Math.max(0.05f, Math.abs(sz)))
                .rotate(rightQ);

        // Compute world AABB of the 8 OBB corners
        float minX = Float.POSITIVE_INFINITY, minY = Float.POSITIVE_INFINITY, minZ = Float.POSITIVE_INFINITY;
        float maxX = Float.NEGATIVE_INFINITY, maxY = Float.NEGATIVE_INFINITY, maxZ = Float.NEGATIVE_INFINITY;
        float[] xs = {loX, hiX}, ys = {loY, hiY}, zs = {loZ, hiZ};
        Vector4f tmp = new Vector4f();
        for (float lx : xs) {
            for (float ly : ys) {
                for (float lz : zs) {
                    tmp.set(lx, ly, lz, 1.0f).mul(mat);
                    if (tmp.x < minX) minX = tmp.x;
                    if (tmp.y < minY) minY = tmp.y;
                    if (tmp.z < minZ) minZ = tmp.z;
                    if (tmp.x > maxX) maxX = tmp.x;
                    if (tmp.y > maxY) maxY = tmp.y;
                    if (tmp.z > maxZ) maxZ = tmp.z;
                }
            }
        }

        Matrix4f inv = new Matrix4f(mat);
        boolean invertible = Math.abs(inv.determinant()) > 1e-6f;
        if (invertible) inv.invert();

        int bx0 = (int) Math.floor(minX);
        int by0 = (int) Math.floor(minY);
        int bz0 = (int) Math.floor(minZ);
        int bx1 = (int) Math.floor(maxX - 1e-4f);
        int by1 = (int) Math.floor(maxY - 1e-4f);
        int bz1 = (int) Math.floor(maxZ - 1e-4f);
        if (bx1 < bx0) bx1 = bx0;
        if (by1 < by0) by1 = by0;
        if (bz1 < bz0) bz1 = bz0;

        Vector4f localPt = new Vector4f();
        float margin = 0.08f;
        for (int y = by0; y <= by1; y++) {
            for (int x = bx0; x <= bx1; x++) {
                for (int z = bz0; z <= bz1; z++) {
                    if (invertible) {
                        // Test cell center in OBB local space
                        localPt.set(x + 0.5f, y + 0.5f, z + 0.5f, 1.0f).mul(inv);
                        if (localPt.x >= loX - margin && localPt.x <= hiX + margin
                                && localPt.y >= loY - margin && localPt.y <= hiY + margin
                                && localPt.z >= loZ - margin && localPt.z <= hiZ + margin) {
                            result.add(new BlockPos(x, y, z));
                            if (result.size() >= MAX_BARRIERS_PER_ENTITY) return result;
                        }
                    } else {
                        result.add(new BlockPos(x, y, z));
                        if (result.size() >= MAX_BARRIERS_PER_ENTITY) return result;
                    }
                }
            }
        }
        // Always include at least the entity's anchor cell if scaled tiny
        if (result.isEmpty()) {
            result.add(BlockPos.containing((minX + maxX) * 0.5, (minY + maxY) * 0.5, (minZ + maxZ) * 0.5));
        }
        return result;
    }

    /**
     * Helper to extract the current world center of a Display entity (useful for multi-select group orbit/copy).
     */
    public static Vector3f getVisualCenter(Display disp) {
        return new Vector3f((float) disp.getX() + 0.5f, (float) disp.getY() + 0.5f, (float) disp.getZ() + 0.5f);
    }
}
