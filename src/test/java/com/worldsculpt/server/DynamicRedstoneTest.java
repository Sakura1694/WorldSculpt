package com.worldsculpt.server;

import com.worldsculpt.common.TransformUtil;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.ComparatorMode;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.level.block.state.properties.RailShape;

import java.util.List;
import java.util.Set;

/**
 * Exhaustive Phase 2 verification for dynamic redstone timing, ordering, and 16-transform geometry:
 * - Pass 0 (support blocks) vs Pass 1 (attached / rails / redstone / pistons / observers) classification
 * - All 4 rail blocks x all valid RailShapes x all 16 (rotY x flipX x flipZ) transforms verified
 *   against exact geometric endpoint vector transformations
 * - Pistons, sticky pistons, observers, repeaters, comparators, hoppers, dispensers, droppers
 *   across all 16 transforms + idle() signal reset & transient piston-head filtering
 */
final class DynamicRedstoneTest {
    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError("DynamicRedstoneTest FAILED: " + msg);
    }

    private static Direction expectedDirection(Direction d, int rotY, boolean flipX, boolean flipZ) {
        if (d.getAxis() == Direction.Axis.Y) return d;
        BlockPos v = TransformUtil.apply(d.getStepX(), 0, d.getStepZ(), rotY, flipX, flipZ);
        for (Direction cand : Direction.Plane.HORIZONTAL) {
            if (cand.getStepX() == v.getX() && cand.getStepZ() == v.getZ()) return cand;
        }
        throw new IllegalStateException("No direction for " + v);
    }

    /** Returns the two normalized endpoint vectors (x,y,z) representing a RailShape. */
    private static Set<BlockPos> railEndpoints(RailShape shape) {
        return switch (shape) {
            case NORTH_SOUTH -> Set.of(new BlockPos(0, 0, -1), new BlockPos(0, 0, 1));
            case EAST_WEST -> Set.of(new BlockPos(-1, 0, 0), new BlockPos(1, 0, 0));
            case ASCENDING_EAST -> Set.of(new BlockPos(-1, 0, 0), new BlockPos(1, 1, 0));
            case ASCENDING_WEST -> Set.of(new BlockPos(-1, 1, 0), new BlockPos(1, 0, 0));
            case ASCENDING_NORTH -> Set.of(new BlockPos(0, 1, -1), new BlockPos(0, 0, 1));
            case ASCENDING_SOUTH -> Set.of(new BlockPos(0, 0, -1), new BlockPos(0, 1, 1));
            case SOUTH_EAST -> Set.of(new BlockPos(0, 0, 1), new BlockPos(1, 0, 0));
            case SOUTH_WEST -> Set.of(new BlockPos(0, 0, 1), new BlockPos(-1, 0, 0));
            case NORTH_WEST -> Set.of(new BlockPos(0, 0, -1), new BlockPos(-1, 0, 0));
            case NORTH_EAST -> Set.of(new BlockPos(0, 0, -1), new BlockPos(1, 0, 0));
        };
    }

    private static Set<BlockPos> transformEndpoints(Set<BlockPos> endpoints, int rotY, boolean flipX, boolean flipZ) {
        var out = new java.util.HashSet<BlockPos>();
        for (BlockPos p : endpoints) {
            out.add(TransformUtil.apply(p.getX(), p.getY(), p.getZ(), rotY, flipX, flipZ));
        }
        return out;
    }

    static void run() {
        // 1. Two-pass support vs deferred classification
        for (Block support : List.of(Blocks.STONE, Blocks.OAK_PLANKS, Blocks.REDSTONE_BLOCK, Blocks.CHEST, Blocks.OBSIDIAN, Blocks.SLIME_BLOCK)) {
            check(!BlueprintPlacement.isDeferredPlacement(support.defaultBlockState()), "support must be Pass 0: " + support);
        }
        for (Block deferred : List.of(
                Blocks.RAIL, Blocks.POWERED_RAIL, Blocks.DETECTOR_RAIL, Blocks.ACTIVATOR_RAIL,
                Blocks.REDSTONE_WIRE, Blocks.REPEATER, Blocks.COMPARATOR, Blocks.REDSTONE_TORCH,
                Blocks.PISTON, Blocks.STICKY_PISTON, Blocks.OBSERVER, Blocks.DISPENSER, Blocks.DROPPER,
                Blocks.HOPPER, Blocks.LEVER, Blocks.STONE_BUTTON, Blocks.OAK_DOOR, Blocks.REDSTONE_LAMP)) {
            check(BlueprintPlacement.isDeferredPlacement(deferred.defaultBlockState()), "dynamic/attached must be Pass 1: " + deferred);
        }

        // 2. Transient parts skipped, idle() strips running power/extension/triggered states
        check(BlueprintPlacement.transientPart(Blocks.MOVING_PISTON.defaultBlockState()), "moving piston transient");
        check(BlueprintPlacement.transientPart(Blocks.PISTON_HEAD.defaultBlockState()), "piston head transient");
        check(!BlueprintPlacement.idle(Blocks.PISTON.defaultBlockState().setValue(BlockStateProperties.EXTENDED, true))
                .getValue(BlockStateProperties.EXTENDED), "piston idle unextended");
        check(!BlueprintPlacement.idle(Blocks.STICKY_PISTON.defaultBlockState().setValue(BlockStateProperties.EXTENDED, true))
                .getValue(BlockStateProperties.EXTENDED), "sticky piston idle unextended");
        check(!BlueprintPlacement.idle(Blocks.OBSERVER.defaultBlockState().setValue(BlockStateProperties.POWERED, true))
                .getValue(BlockStateProperties.POWERED), "observer idle unpowered");
        check(!BlueprintPlacement.idle(Blocks.POWERED_RAIL.defaultBlockState().setValue(BlockStateProperties.POWERED, true))
                .getValue(BlockStateProperties.POWERED), "powered rail idle unpowered");
        check(!BlueprintPlacement.idle(Blocks.ACTIVATOR_RAIL.defaultBlockState().setValue(BlockStateProperties.POWERED, true))
                .getValue(BlockStateProperties.POWERED), "activator rail idle unpowered");
        check(!BlueprintPlacement.idle(Blocks.DETECTOR_RAIL.defaultBlockState().setValue(BlockStateProperties.POWERED, true))
                .getValue(BlockStateProperties.POWERED), "detector rail idle unpowered");
        check(!BlueprintPlacement.idle(Blocks.DISPENSER.defaultBlockState().setValue(BlockStateProperties.TRIGGERED, true))
                .getValue(BlockStateProperties.TRIGGERED), "dispenser idle untriggered");
        check(!BlueprintPlacement.idle(Blocks.DROPPER.defaultBlockState().setValue(BlockStateProperties.TRIGGERED, true))
                .getValue(BlockStateProperties.TRIGGERED), "dropper idle untriggered");

        // 3. Exhaustive 16-transform geometric check for all 4 rail types x all valid RailShapes
        int railCases = 0;
        for (BaseRailBlock rail : List.of(
                (BaseRailBlock) Blocks.RAIL,
                (BaseRailBlock) Blocks.POWERED_RAIL,
                (BaseRailBlock) Blocks.DETECTOR_RAIL,
                (BaseRailBlock) Blocks.ACTIVATOR_RAIL)) {
            Property<RailShape> prop = rail.getShapeProperty();
            for (RailShape shape : prop.getPossibleValues()) {
                BlockState base = rail.defaultBlockState().setValue(prop, shape);
                Set<BlockPos> basePts = railEndpoints(shape);
                for (int rot = 0; rot < 4; rot++) {
                    for (boolean fx : new boolean[]{false, true}) {
                        for (boolean fz : new boolean[]{false, true}) {
                            BlockState transformed = TransformUtil.transformBlockState(base, rot, fx, fz);
                            RailShape actualShape = transformed.getValue(prop);
                            Set<BlockPos> expectedPts = transformEndpoints(basePts, rot, fx, fz);
                            Set<BlockPos> actualPts = railEndpoints(actualShape);
                            check(expectedPts.equals(actualPts),
                                    "RailShape mismatch for " + rail + " shape=" + shape
                                            + " rot=" + (rot * 90) + " fx=" + fx + " fz=" + fz
                                            + " expectedPts=" + expectedPts + " got=" + actualShape + actualPts);
                            railCases++;
                        }
                    }
                }
            }
        }

        // 4. Exhaustive 16-transform direction & property check for Pistons, Observers, Repeaters, Comparators, Dispensers, Droppers, Hoppers
        int componentCases = 0;
        for (int rot = 0; rot < 4; rot++) {
            for (boolean fx : new boolean[]{false, true}) {
                for (boolean fz : new boolean[]{false, true}) {
                    for (Direction d : Direction.values()) {
                        Direction exp = expectedDirection(d, rot, fx, fz);
                        for (Block b : List.of(Blocks.PISTON, Blocks.STICKY_PISTON, Blocks.OBSERVER, Blocks.DISPENSER, Blocks.DROPPER)) {
                            BlockState st = b.defaultBlockState().setValue(BlockStateProperties.FACING, d);
                            BlockState tr = TransformUtil.transformBlockState(st, rot, fx, fz);
                            check(tr.getValue(BlockStateProperties.FACING) == exp,
                                    "Facing mismatch " + b + " " + d + " rot=" + rot + " fx=" + fx + " fz=" + fz + " got=" + tr);
                            componentCases++;
                        }
                    }
                    for (Direction d : Direction.Plane.HORIZONTAL) {
                        Direction exp = expectedDirection(d, rot, fx, fz);
                        BlockState rep = Blocks.REPEATER.defaultBlockState()
                                .setValue(BlockStateProperties.HORIZONTAL_FACING, d)
                                .setValue(BlockStateProperties.DELAY, 3);
                        BlockState trRep = TransformUtil.transformBlockState(rep, rot, fx, fz);
                        check(trRep.getValue(BlockStateProperties.HORIZONTAL_FACING) == exp
                                && trRep.getValue(BlockStateProperties.DELAY) == 3, "Repeater transform");

                        BlockState cmp = Blocks.COMPARATOR.defaultBlockState()
                                .setValue(BlockStateProperties.HORIZONTAL_FACING, d)
                                .setValue(ComparatorBlock.MODE, ComparatorMode.SUBTRACT);
                        BlockState trCmp = TransformUtil.transformBlockState(cmp, rot, fx, fz);
                        check(trCmp.getValue(BlockStateProperties.HORIZONTAL_FACING) == exp
                                && trCmp.getValue(ComparatorBlock.MODE) == ComparatorMode.SUBTRACT, "Comparator transform");

                        BlockState hop = Blocks.HOPPER.defaultBlockState().setValue(HopperBlock.FACING, d);
                        BlockState trHop = TransformUtil.transformBlockState(hop, rot, fx, fz);
                        check(trHop.getValue(HopperBlock.FACING) == exp, "Hopper transform");
                        componentCases += 3;
                    }
                }
            }
        }

        // 5. Circuit classification sanity: observers isolated from passive/actuator, rails and passive circuits recognized
        check(BlueprintPlacement.isObserver(Blocks.OBSERVER.defaultBlockState())
                && !BlueprintPlacement.isPassiveCircuit(Blocks.OBSERVER.defaultBlockState())
                && !BlueprintPlacement.isActuator(Blocks.OBSERVER.defaultBlockState()),
                "Observer must not be triggered as passive or actuator");
        check(BlueprintPlacement.isActuator(Blocks.PISTON.defaultBlockState())
                && BlueprintPlacement.isActuator(Blocks.STICKY_PISTON.defaultBlockState()),
                "Pistons classified as actuators");

        System.out.println("PASS Phase 2 dynamic redstone: 2-pass ordering, " + railCases
                + " rail shape transforms (4 types x 16 transforms), " + componentCases + " piston/observer/diode/hopper transforms");
    }
}
