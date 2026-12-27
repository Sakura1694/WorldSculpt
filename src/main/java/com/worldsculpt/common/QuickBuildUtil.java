package com.worldsculpt.common;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Shared deterministic geometry & spiral-array math used by BOTH client 3D preview
 * and server execution so live previews match placed blocks and entities 100%.
 */
public final class QuickBuildUtil {
    private QuickBuildUtil() {}

    public static final int MAX_LINE_BLOCKS = 2048;
    public static final int MAX_PLANE_BLOCKS = 4096;
    public static final int MAX_EXTEND_WAND_BLOCKS = 256;

    /** 3D Bresenham line between a and b (inclusive). */
    public static List<BlockPos> computeLine(BlockPos a, BlockPos b, int maxCount) {
        if (a == null || b == null) return List.of();
        int cap = Math.max(1, Math.min(MAX_LINE_BLOCKS, maxCount));
        int x1 = a.getX(), y1 = a.getY(), z1 = a.getZ();
        int x2 = b.getX(), y2 = b.getY(), z2 = b.getZ();
        int dx = Math.abs(x2 - x1), dy = Math.abs(y2 - y1), dz = Math.abs(z2 - z1);
        int xs = x2 >= x1 ? 1 : -1;
        int ys = y2 >= y1 ? 1 : -1;
        int zs = z2 >= z1 ? 1 : -1;

        List<BlockPos> out = new ArrayList<>(Math.min(cap, Math.max(dx, Math.max(dy, dz)) + 1));
        out.add(new BlockPos(x1, y1, z1));
        if (dx >= dy && dx >= dz) {
            int p1 = 2 * dy - dx;
            int p2 = 2 * dz - dx;
            while (x1 != x2 && out.size() < cap) {
                x1 += xs;
                if (p1 >= 0) { y1 += ys; p1 -= 2 * dx; }
                if (p2 >= 0) { z1 += zs; p2 -= 2 * dx; }
                p1 += 2 * dy;
                p2 += 2 * dz;
                out.add(new BlockPos(x1, y1, z1));
            }
        } else if (dy >= dx && dy >= dz) {
            int p1 = 2 * dx - dy;
            int p2 = 2 * dz - dy;
            while (y1 != y2 && out.size() < cap) {
                y1 += ys;
                if (p1 >= 0) { x1 += xs; p1 -= 2 * dy; }
                if (p2 >= 0) { z1 += zs; p2 -= 2 * dy; }
                p1 += 2 * dx;
                p2 += 2 * dz;
                out.add(new BlockPos(x1, y1, z1));
            }
        } else {
            int p1 = 2 * dy - dz;
            int p2 = 2 * dx - dz;
            while (z1 != z2 && out.size() < cap) {
                z1 += zs;
                if (p1 >= 0) { y1 += ys; p1 -= 2 * dz; }
                if (p2 >= 0) { x1 += xs; p2 -= 2 * dz; }
                p1 += 2 * dy;
                p2 += 2 * dx;
                out.add(new BlockPos(x1, y1, z1));
            }
        }
        return out;
    }

    public static int spiralCopies(int sources, int requested) {
        if (sources <= 0 || sources > 128) return 0;
        return Math.min(256 / sources, Math.max(2, Math.min(64, requested)));
    }

    public static boolean supportedSurvivalState(BlockState state) {
        return state != null && BlockItemResolver.cost(state) == 1
                && !state.hasProperty(net.minecraft.world.level.block.state.properties.BlockStateProperties.DOUBLE_BLOCK_HALF)
                && !state.hasProperty(net.minecraft.world.level.block.state.properties.BlockStateProperties.BED_PART);
    }

    /** Snap the shortest axis to the first point. Prefer a horizontal floor on ties. */
    public static List<BlockPos> computePlane(BlockPos a, BlockPos b, int maxCount) {
        if (a == null || b == null) return List.of();
        int cap = Math.max(1, Math.min(MAX_PLANE_BLOCKS, maxCount));
        int minX = Math.min(a.getX(), b.getX()), maxX = Math.max(a.getX(), b.getX());
        int minY = Math.min(a.getY(), b.getY()), maxY = Math.max(a.getY(), b.getY());
        int minZ = Math.min(a.getZ(), b.getZ()), maxZ = Math.max(a.getZ(), b.getZ());
        int dx = maxX - minX, dy = maxY - minY, dz = maxZ - minZ;
        if (dy <= dx && dy <= dz) minY = maxY = a.getY();
        else if (dx <= dz) minX = maxX = a.getX();
        else minZ = maxZ = a.getZ();
        long est = (long) (maxX - minX + 1) * (maxY - minY + 1) * (maxZ - minZ + 1);
        List<BlockPos> out = new ArrayList<>((int) Math.min(cap, est));
        for (int y = minY; y <= maxY && out.size() < cap; y++) {
            for (int z = minZ; z <= maxZ && out.size() < cap; z++) {
                for (int x = minX; x <= maxX && out.size() < cap; x++) {
                    out.add(new BlockPos(x, y, z));
                }
            }
        }
        return out;
    }

    /**
     * Builder's Wand coplanar face extrusion:
     * BFS over connected blocks of the same type on the plane perpendicular to `face`
     * whose adjacent cell along `face` is air/replaceable, returning the extruded target positions.
     */
    public static List<BlockPos> computeExtendWand(Level level, BlockPos clicked, Direction face, int maxCount) {
        if (level == null || clicked == null || face == null) return List.of();
        if (!level.isInWorldBounds(clicked) || !level.isLoaded(clicked)) return List.of();
        BlockState seed = level.getBlockState(clicked);
        if (seed.isAir()) return List.of();
        Block targetBlock = seed.getBlock();
        int cap = Math.max(1, Math.min(MAX_EXTEND_WAND_BLOCKS, maxCount));

        BlockPos firstOut = clicked.relative(face);
        if (!level.isInWorldBounds(firstOut) || !level.isLoaded(firstOut)) return List.of();
        BlockState firstOutState = level.getBlockState(firstOut);
        if (!firstOutState.isAir() && !firstOutState.canBeReplaced()) return List.of();

        // Determine the 4 coplanar neighbor directions perpendicular to `face`
        Direction[] planar = switch (face.getAxis()) {
            case Y -> new Direction[]{Direction.NORTH, Direction.SOUTH, Direction.EAST, Direction.WEST};
            case X -> new Direction[]{Direction.UP, Direction.DOWN, Direction.NORTH, Direction.SOUTH};
            case Z -> new Direction[]{Direction.UP, Direction.DOWN, Direction.EAST, Direction.WEST};
        };

        List<BlockPos> result = new ArrayList<>();
        Set<BlockPos> visited = new HashSet<>();
        ArrayDeque<BlockPos> queue = new ArrayDeque<>();
        visited.add(clicked);
        queue.add(clicked);

        while (!queue.isEmpty() && result.size() < cap) {
            BlockPos cur = queue.poll();
            BlockPos extruded = cur.relative(face);
            if (!level.isInWorldBounds(extruded) || !level.isLoaded(extruded)) continue;
            BlockState extSt = level.getBlockState(extruded);
            if (!extSt.isAir() && !extSt.canBeReplaced()) continue;

            result.add(extruded);
            if (result.size() >= cap) break;

            for (Direction d : planar) {
                BlockPos next = cur.relative(d);
                if (!visited.add(next)) continue;
                if (next.distManhattan(clicked) > 32) continue;
                if (level.isInWorldBounds(next) && level.isLoaded(next) && level.getBlockState(next).is(targetBlock)) {
                    queue.add(next);
                }
            }
        }
        return result;
    }

    public record SpiralStepResult(Vec3 position, Quaternionf deltaRotation) {}

    /**
     * Computes exact floating-point world position and smooth quaternion rotation for copy `stepIndex`
     * (1..count-1) of a Display Entity Spiral-Ascending Array with optional tangent follow & local twist!
     *
     * @param srcPos         Original entity position
     * @param pivot          Center pivot of the spiral axis
     * @param stepIndex      1-based copy index (0 = original)
     * @param count          Total items in the spiral (including original, >= 2)
     * @param axis           0=Y (vertical spiral tower/stairs), 1=X, 2=Z
     * @param totalAngleDeg  Total sweep angle in degrees (e.g. 360, 720)
     * @param risePerStep    Offset along the spiral axis per step (can be decimal/negative)
     * @param radiusOffset   Extra radial outward offset from pivot
     * @param followTangent  If true, rotates the entity around the spiral axis along with its orbit
     * @param twistEnabled   If true, applies cumulative local twist rotation per step
     * @param twistDeg       Degrees of twist per step
     * @param twistAxis      0=tangent (forward), 1=radial (outward), 2=axis-aligned
     */
    public static SpiralStepResult computeDisplaySpiralStep(
            Vec3 srcPos, Vec3 pivot, int stepIndex, int count,
            int axis, float totalAngleDeg, float risePerStep, float radiusOffset,
            boolean followTangent, boolean twistEnabled, float twistDeg, int twistAxis) {
        int denom = Math.max(1, (Math.abs(totalAngleDeg - 360f) < 0.01f || Math.abs(totalAngleDeg % 360f) < 0.01f)
                ? count : Math.max(1, count - 1));
        double angleRad = Math.toRadians((double) totalAngleDeg * stepIndex / denom);

        Vector3f axisVec = switch (axis) {
            case 1 -> new Vector3f(1f, 0f, 0f);
            case 2 -> new Vector3f(0f, 0f, 1f);
            default -> new Vector3f(0f, 1f, 0f);
        };

        // Relative offset from pivot + optional outward radial push
        Vector3f rel = new Vector3f((float) (srcPos.x - pivot.x), (float) (srcPos.y - pivot.y), (float) (srcPos.z - pivot.z));
        Vector3f radialProj = new Vector3f(rel);
        float axialComp = radialProj.dot(axisVec);
        radialProj.fma(-axialComp, axisVec);
        if (Math.abs(radiusOffset) > 1e-4f) {
            if (radialProj.lengthSquared() < 1e-6f) {
                // Entity is right on the axis: push along a deterministic perpendicular axis
                Vector3f fallback = (axis == 0) ? new Vector3f(1f, 0f, 0f)
                        : (axis == 1 ? new Vector3f(0f, 0f, 1f) : new Vector3f(1f, 0f, 0f));
                rel.fma(radiusOffset, fallback);
                radialProj.set(fallback).mul(radiusOffset);
            } else {
                Vector3f rDir = new Vector3f(radialProj).normalize();
                rel.fma(radiusOffset, rDir);
                radialProj.fma(radiusOffset, rDir);
            }
        }

        // Orbit rotation around spiral axis
        Quaternionf orbitQ = new Quaternionf().fromAxisAngleRad(axisVec, (float) angleRad);
        Vector3f rotatedRel = new Vector3f(rel);
        orbitQ.transform(rotatedRel);

        // Axial spiral rise
        float rise = risePerStep * stepIndex;
        Vec3 newPos = new Vec3(
                pivot.x + rotatedRel.x + axisVec.x * rise,
                pivot.y + rotatedRel.y + axisVec.y * rise,
                pivot.z + rotatedRel.z + axisVec.z * rise
        );

        // Compose entity orientation delta: optional orbit tangent rotation + optional cumulative twist
        Quaternionf deltaRot = new Quaternionf();
        if (followTangent) {
            deltaRot.mul(orbitQ);
        }
        if (twistEnabled && Math.abs(twistDeg) > 1e-4f) {
            float twistRad = (float) Math.toRadians(twistDeg * stepIndex);
            Vector3f radNow = new Vector3f(radialProj);
            if (radNow.lengthSquared() < 1e-6f) {
                radNow.set(axis == 0 ? 1f : 0f, axis == 1 ? 1f : 0f, axis == 2 ? 1f : 0f);
                if (radNow.dot(axisVec) > 0.9f) radNow.set(1f, 0f, 0f);
            } else {
                orbitQ.transform(radNow).normalize();
            }
            Vector3f tanNow = new Vector3f(axisVec).cross(radNow);
            if (tanNow.lengthSquared() < 1e-6f) tanNow.set(0f, 0f, 1f);
            else tanNow.normalize();

            Vector3f chosenTwistAxis = switch (twistAxis) {
                case 1 -> radNow;
                case 2 -> axisVec;
                default -> tanNow;
            };
            Quaternionf twistQ = new Quaternionf().fromAxisAngleRad(chosenTwistAxis, twistRad);
            // Pre-multiply world-space twist around the entity's local center
            deltaRot = new Quaternionf(twistQ).mul(deltaRot);
        }
        return new SpiralStepResult(newPos, deltaRot);
    }

    /**
     * Exact world-space vector from a Display entity's origin {@code d.position()} to its true
     * geometric visual center (accounting for BlockDisplay (0.5,0.5,0.5) anchor, translation,
     * right_rotation, scale, left_rotation, optional {@code extraLeftRot}, and entity yaw/pitch).
     * Shared by both client 3D preview and server spiral spawning so rotated BlockDisplays never drift!
     */
    public static Vec3 computeDisplayCenterOffset(net.minecraft.world.entity.Display d,
                                                  @javax.annotation.Nullable Quaternionf extraLeftRot) {
        net.minecraft.nbt.CompoundTag nbt = new net.minecraft.nbt.CompoundTag();
        d.saveWithoutId(nbt);
        net.minecraft.nbt.CompoundTag tr = nbt.getCompound("transformation");

        Vector3f local = (d instanceof net.minecraft.world.entity.Display.BlockDisplay)
                ? new Vector3f(0.5f, 0.5f, 0.5f)
                : new Vector3f(0f, 0f, 0f);

        net.minecraft.nbt.ListTag rList = tr.getList("right_rotation", 5);
        if (rList.size() == 4) {
            new Quaternionf(rList.getFloat(0), rList.getFloat(1), rList.getFloat(2), rList.getFloat(3)).transform(local);
        }
        net.minecraft.nbt.ListTag sList = tr.getList("scale", 5);
        if (sList.size() == 3) {
            local.mul(sList.getFloat(0), sList.getFloat(1), sList.getFloat(2));
        }
        net.minecraft.nbt.ListTag lList = tr.getList("left_rotation", 5);
        if (lList.size() == 4) {
            new Quaternionf(lList.getFloat(0), lList.getFloat(1), lList.getFloat(2), lList.getFloat(3)).transform(local);
        }
        if (extraLeftRot != null) {
            extraLeftRot.transform(local);
        }
        net.minecraft.nbt.ListTag tList = tr.getList("translation", 5);
        if (tList.size() == 3) {
            local.add(tList.getFloat(0), tList.getFloat(1), tList.getFloat(2));
        }
        if (Math.abs(d.getYRot()) > 1e-4f || Math.abs(d.getXRot()) > 1e-4f) {
            new Quaternionf().rotationYXZ((float) -Math.toRadians(d.getYRot()), (float) Math.toRadians(d.getXRot()), 0f)
                    .transform(local);
        }
        return new Vec3(local.x, local.y, local.z);
    }

    /** Exact world-space visual center of a Display entity. */
    public static Vec3 computeDisplayVisualCenter(net.minecraft.world.entity.Display d) {
        return d.position().add(computeDisplayCenterOffset(d, null));
    }
}

