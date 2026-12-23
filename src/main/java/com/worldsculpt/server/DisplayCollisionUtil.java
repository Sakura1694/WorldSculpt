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

/**
 * 100% vanilla-multiplayer-compatible collision box manager for Display entities.
 * Uses invisible minecraft:barrier blocks placed ONLY in air cells matching the entity's
 * transformed 3D OBB (position + translation + left_rotation + scale + right_rotation).
 * Linked barrier coordinates are stored on the entity's Forge persistent data so moving,
 * scaling, rotating, or deleting the entity automatically updates/cleans up its barriers!
 */
public final class DisplayCollisionUtil {
    public static final String TAG_COLLISION_ENABLED = "ws_collision";
    public static final String TAG_BARRIER_POSITIONS = "ws_barriers";
    private static final int MAX_BARRIERS_PER_ENTITY = 2048;

    private DisplayCollisionUtil() {}

    public static boolean hasCollision(Display disp) {
        return disp != null && disp.getPersistentData().getBoolean(TAG_COLLISION_ENABLED);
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
     * Rebuilds linked barrier collision voxels for {@code disp} if collision is enabled.
     * Replaces ONLY air cells so existing architecture is never overwritten!
     */
    public static int syncBarriers(ServerLevel level, Display disp, List<SculptHistory.BlockChange> blockChanges) {
        clearBarriers(level, disp, blockChanges);
        if (!hasCollision(disp)) return 0;

        Set<BlockPos> occupied = computeOccupiedVoxels(disp);
        List<Long> placedLongs = new ArrayList<>(occupied.size());
        int flags = Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE;
        BlockState barrier = Blocks.BARRIER.defaultBlockState();

        for (BlockPos bp : occupied) {
            if (!level.isInWorldBounds(bp)) continue;
            BlockState cur = level.getBlockState(bp);
            if (cur.isAir()) {
                SculptHistory.setBlockRaw(level, bp, barrier, null, flags);
                blockChanges.add(new SculptHistory.BlockChange(bp, cur, null, barrier, null));
                placedLongs.add(bp.asLong());
                if (placedLongs.size() >= MAX_BARRIERS_PER_ENTITY) break;
            }
        }

        long[] packed = new long[placedLongs.size()];
        for (int i = 0; i < placedLongs.size(); i++) packed[i] = placedLongs.get(i);
        disp.getPersistentData().putLongArray(TAG_BARRIER_POSITIONS, packed);
        return packed.length;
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
