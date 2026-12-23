package com.worldsculpt.common;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Queue;
import java.util.Set;

/**
 * Shared deterministic coplanar face-extrude BFS used identically by both client preview and server execution.
 */
public final class ExtrudeUtil {
    public static final int DEFAULT_SERVER_SURFACE_LIMIT = 4096;
    public static final int DEFAULT_CLIENT_SURFACE_LIMIT = 2048;

    private ExtrudeUtil() {}

    /**
     * Finds the connected coplanar exposed face of the same block type starting at {@code start}
     * with face normal {@code face}.
     */
    public static Set<BlockPos> findCoplanarSurface(Level level, BlockPos start, Direction face, int maxSurfaceBlocks) {
        Set<BlockPos> surface = new LinkedHashSet<>();
        if (level == null || start == null || face == null || !level.isInWorldBounds(start)) {
            return surface;
        }
        BlockState seedState = level.getBlockState(start);
        if (seedState.isAir()) return surface;
        Block seedBlock = seedState.getBlock();

        Direction[] planar = switch (face.getAxis()) {
            case Y -> new Direction[]{Direction.NORTH, Direction.SOUTH, Direction.EAST, Direction.WEST};
            case X -> new Direction[]{Direction.UP, Direction.DOWN, Direction.NORTH, Direction.SOUTH};
            case Z -> new Direction[]{Direction.UP, Direction.DOWN, Direction.EAST, Direction.WEST};
        };

        Queue<BlockPos> queue = new ArrayDeque<>();
        queue.add(start.immutable());
        surface.add(start.immutable());

        int cap = Math.max(1, maxSurfaceBlocks);
        while (!queue.isEmpty() && surface.size() < cap) {
            BlockPos cur = queue.poll();
            for (Direction dir : planar) {
                BlockPos nb = cur.relative(dir);
                if (surface.contains(nb) || !level.isInWorldBounds(nb)) continue;
                BlockState nbState = level.getBlockState(nb);
                if (nbState.getBlock() != seedBlock) continue;
                BlockState frontState = level.getBlockState(nb.relative(face));
                if (frontState.isAir() || frontState.canBeReplaced()) {
                    surface.add(nb);
                    queue.add(nb);
                    if (surface.size() >= cap) break;
                }
            }
        }
        return surface;
    }

    /**
     * Computes the exact world positions affected by extruding {@code surface} along {@code face} by {@code depth}.
     * Positive depth pushes outward (layers 1..depth); negative depth carves inward (layers 0..|depth|-1).
     */
    public static List<BlockPos> computeExtrudePositions(Set<BlockPos> surface, Direction face, int depth, int maxBlocks) {
        List<BlockPos> out = new ArrayList<>();
        if (surface == null || surface.isEmpty() || face == null || depth == 0) return out;
        int cap = Math.max(1, maxBlocks);
        if (depth > 0) {
            for (BlockPos sp : surface) {
                for (int step = 1; step <= depth; step++) {
                    out.add(sp.relative(face, step));
                    if (out.size() >= cap) return out;
                }
            }
        } else {
            int carve = -depth;
            Direction inward = face.getOpposite();
            for (BlockPos sp : surface) {
                for (int step = 0; step < carve; step++) {
                    out.add(sp.relative(inward, step));
                    if (out.size() >= cap) return out;
                }
            }
        }
        return out;
    }
}
