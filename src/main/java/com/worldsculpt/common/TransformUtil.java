package com.worldsculpt.common;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.BaseRailBlock;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.Half;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.level.block.state.properties.RailShape;
import net.minecraft.world.level.block.state.properties.SlabType;

/**
 * Exact integer transform for rotations and mirrors (X/Z/Y).
 */
public final class TransformUtil {
    private TransformUtil() {}

    public static BlockPos apply(int x, int y, int z, int rotYSteps, boolean flipX, boolean flipZ) {
        int steps = Math.floorMod(rotYSteps, 4);
        int rx;
        int rz;
        switch (steps) {
            case 1 -> { rx = -z; rz = x; }
            case 2 -> { rx = -x; rz = -z; }
            case 3 -> { rx = z; rz = -x; }
            default -> { rx = x; rz = z; }
        }
        if (flipX) rx = -rx;
        if (flipZ) rz = -rz;
        return new BlockPos(rx, y, rz);
    }

    /**
     * Exact floating-point entity coordinate transform shared by entity paste, entity cut-move,
     * and the 3D ProjectionList locator (eliminating 1-block mirror drift).
     */
    public static double[] transformEntityPos(double relX, double relY, double relZ,
                                              int originX, int originY, int originZ,
                                              int rotYSteps, boolean flipX, boolean flipZ) {
        int steps = Math.floorMod(rotYSteps, 4);
        double rx = relX - 0.5;
        double rz = relZ - 0.5;
        double tx;
        double tz;
        switch (steps) {
            case 1 -> { tx = -rz; tz = rx; }
            case 2 -> { tx = -rx; tz = -rz; }
            case 3 -> { tx = rz; tz = -rx; }
            default -> { tx = rx; tz = rz; }
        }
        if (flipX) tx = -tx;
        if (flipZ) tz = -tz;
        return new double[]{originX + tx + 0.5, originY + relY, originZ + tz + 0.5};
    }

    public static BlockPos computeMinTransformedCorner(int sizeX, int sizeY, int sizeZ, int rotYSteps, boolean flipX, boolean flipZ) {
        int maxX = Math.max(0, sizeX - 1);
        int maxY = Math.max(0, sizeY - 1);
        int maxZ = Math.max(0, sizeZ - 1);
        int minX = Integer.MAX_VALUE;
        int minY = Integer.MAX_VALUE;
        int minZ = Integer.MAX_VALUE;
        int[] xs = {0, maxX};
        int[] ys = {0, maxY};
        int[] zs = {0, maxZ};
        for (int x : xs) {
            for (int y : ys) {
                for (int z : zs) {
                    BlockPos p = apply(x, y, z, rotYSteps, flipX, flipZ);
                    if (p.getX() < minX) minX = p.getX();
                    if (p.getY() < minY) minY = p.getY();
                    if (p.getZ() < minZ) minZ = p.getZ();
                }
            }
        }
        return new BlockPos(minX, minY, minZ);
    }

    public static BlockPos computeTransformedSize(int sizeX, int sizeY, int sizeZ, int rotYSteps) {
        int steps = Math.floorMod(rotYSteps, 4);
        if (steps == 1 || steps == 3) {
            return new BlockPos(sizeZ, sizeY, sizeX);
        }
        return new BlockPos(sizeX, sizeY, sizeZ);
    }

    public static Rotation toMcRotation(int rotYSteps) {
        return switch (Math.floorMod(rotYSteps, 4)) {
            case 1 -> Rotation.CLOCKWISE_90;
            case 2 -> Rotation.CLOCKWISE_180;
            case 3 -> Rotation.COUNTERCLOCKWISE_90;
            default -> Rotation.NONE;
        };
    }

    public static BlockState transformBlockState(BlockState state, int rotYSteps, boolean flipX, boolean flipZ) {
        return transformBlockState(state, rotYSteps, flipX, flipZ, false);
    }

    public static BlockState transformBlockState(BlockState state, int rotYSteps, boolean flipX, boolean flipZ, boolean flipY) {
        if (state == null) return null;
        BlockState st = state;
        try {
            BlockState rotated = st.rotate(toMcRotation(rotYSteps));
            if (rotated != null) st = rotated;
        } catch (Throwable ignored) {}
        if (flipX) {
            try {
                BlockState mirrored = st.mirror(Mirror.FRONT_BACK);
                if (mirrored != null) st = mirrored;
            } catch (Throwable ignored) {}
        }
        if (flipZ) {
            try {
                BlockState mirrored = st.mirror(Mirror.LEFT_RIGHT);
                if (mirrored != null) st = mirrored;
            } catch (Throwable ignored) {}
        }
        // Vanilla 1.20.1 DetectorRailBlock.rotate(CLOCKWISE_180) has a known bug turning NORTH_SOUTH into EAST_WEST.
        // Compute the exact RailShape directly from transformed endpoint vectors for all BaseRailBlock types.
        if (state.getBlock() instanceof BaseRailBlock rail) {
            Property<RailShape> shapeProp = rail.getShapeProperty();
            if (state.hasProperty(shapeProp) && st.hasProperty(shapeProp)) {
                RailShape exact = transformRailShape(state.getValue(shapeProp), rotYSteps, flipX, flipZ);
                if (exact != null && shapeProp.getPossibleValues().contains(exact)) {
                    st = st.setValue(shapeProp, exact);
                }
            }
        }
        if (flipY) {
            if (st.hasProperty(BlockStateProperties.HALF)) {
                Half h = st.getValue(BlockStateProperties.HALF);
                st = st.setValue(BlockStateProperties.HALF, h == Half.TOP ? Half.BOTTOM : Half.TOP);
            }
            if (st.hasProperty(BlockStateProperties.SLAB_TYPE)) {
                SlabType t = st.getValue(BlockStateProperties.SLAB_TYPE);
                if (t == SlabType.TOP) st = st.setValue(BlockStateProperties.SLAB_TYPE, SlabType.BOTTOM);
                else if (t == SlabType.BOTTOM) st = st.setValue(BlockStateProperties.SLAB_TYPE, SlabType.TOP);
            }
            if (st.hasProperty(BlockStateProperties.FACING)) {
                Direction f = st.getValue(BlockStateProperties.FACING);
                if (f == Direction.UP) st = st.setValue(BlockStateProperties.FACING, Direction.DOWN);
                else if (f == Direction.DOWN) st = st.setValue(BlockStateProperties.FACING, Direction.UP);
            }
            if (st.hasProperty(BlockStateProperties.VERTICAL_DIRECTION)) {
                Direction f = st.getValue(BlockStateProperties.VERTICAL_DIRECTION);
                st = st.setValue(BlockStateProperties.VERTICAL_DIRECTION, f == Direction.UP ? Direction.DOWN : Direction.UP);
            }
        }
        return st;
    }

    public static RailShape transformRailShape(RailShape shape, int rotYSteps, boolean flipX, boolean flipZ) {
        BlockPos a, b;
        switch (shape) {
            case NORTH_SOUTH -> { a = new BlockPos(0, 0, -1); b = new BlockPos(0, 0, 1); }
            case EAST_WEST -> { a = new BlockPos(-1, 0, 0); b = new BlockPos(1, 0, 0); }
            case ASCENDING_EAST -> { a = new BlockPos(-1, 0, 0); b = new BlockPos(1, 1, 0); }
            case ASCENDING_WEST -> { a = new BlockPos(-1, 1, 0); b = new BlockPos(1, 0, 0); }
            case ASCENDING_NORTH -> { a = new BlockPos(0, 1, -1); b = new BlockPos(0, 0, 1); }
            case ASCENDING_SOUTH -> { a = new BlockPos(0, 0, -1); b = new BlockPos(0, 1, 1); }
            case SOUTH_EAST -> { a = new BlockPos(0, 0, 1); b = new BlockPos(1, 0, 0); }
            case SOUTH_WEST -> { a = new BlockPos(0, 0, 1); b = new BlockPos(-1, 0, 0); }
            case NORTH_WEST -> { a = new BlockPos(0, 0, -1); b = new BlockPos(-1, 0, 0); }
            case NORTH_EAST -> { a = new BlockPos(0, 0, -1); b = new BlockPos(1, 0, 0); }
            default -> { return shape; }
        }
        BlockPos ta = apply(a.getX(), a.getY(), a.getZ(), rotYSteps, flipX, flipZ);
        BlockPos tb = apply(b.getX(), b.getY(), b.getZ(), rotYSteps, flipX, flipZ);
        if (ta.getY() == 1 || tb.getY() == 1) {
            BlockPos high = ta.getY() == 1 ? ta : tb;
            if (high.getX() == 1) return RailShape.ASCENDING_EAST;
            if (high.getX() == -1) return RailShape.ASCENDING_WEST;
            if (high.getZ() == -1) return RailShape.ASCENDING_NORTH;
            if (high.getZ() == 1) return RailShape.ASCENDING_SOUTH;
        }
        boolean north = ta.getZ() == -1 || tb.getZ() == -1;
        boolean south = ta.getZ() == 1 || tb.getZ() == 1;
        boolean east = ta.getX() == 1 || tb.getX() == 1;
        boolean west = ta.getX() == -1 || tb.getX() == -1;
        if (north && south) return RailShape.NORTH_SOUTH;
        if (east && west) return RailShape.EAST_WEST;
        if (south && east) return RailShape.SOUTH_EAST;
        if (south && west) return RailShape.SOUTH_WEST;
        if (north && west) return RailShape.NORTH_WEST;
        if (north && east) return RailShape.NORTH_EAST;
        return shape;
    }
}
