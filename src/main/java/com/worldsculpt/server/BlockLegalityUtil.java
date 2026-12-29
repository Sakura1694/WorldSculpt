package com.worldsculpt.server;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.piston.PistonBaseBlock;
import net.minecraft.world.level.block.piston.PistonHeadBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.ChestType;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.block.state.properties.Property;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Pure server-side structural legality repair engine for "合法化" (CLEAN_ILLEGAL_BLOCKS mode=1).
 *
 * Repairs unambiguously broken multi-block pairings while strictly preserving:
 * - Normal already-valid pairs
 * - Orphan/single-half or ambiguous (>=3 stacked) double plants (never guesses/deletes)
 * - Intentional decorative cosmetic properties (grass snowy=true, disconnected fences, mushroom faces)
 * - Live container inventories (ChestType repair edits state in place without clearing NBT)
 */
public final class BlockLegalityUtil {
    private BlockLegalityUtil() {}

    public interface WorldGrid {
        BlockState get(BlockPos pos);
        void set(BlockPos pos, BlockState state);
    }

    public record RepairStats(
            int doublePlants,
            int doors,
            int beds,
            int chests,
            int pistons,
            int multiPlants
    ) {
        public int total() {
            return doublePlants + doors + beds + chests + pistons + multiPlants;
        }
    }

    public static RepairStats repairStructures(WorldGrid grid, List<BlockPos> sortedBottomUp) {
        int doublePlants = 0;
        int doors = 0;
        int beds = 0;
        int chests = 0;
        int pistons = 0;
        int multiPlants = 0;

        Set<BlockPos> visited = new HashSet<>();

        for (BlockPos bp : sortedBottomUp) {
            BlockState st = grid.get(bp);
            if (st == null || st.isAir()) continue;
            Block block = st.getBlock();

            // 1. Double plants (tall grass, large fern, double flowers, pitcher plant, tall seagrass)
            if (!(block instanceof DoorBlock) && st.hasProperty(BlockStateProperties.DOUBLE_BLOCK_HALF)) {
                if (visited.contains(bp)) continue;
                BlockState below = grid.get(bp.below());
                if (below != null && below.is(block)) continue; // wait for bottom-most block of the run
                // Measure exact contiguous vertical run of identical block
                int runLen = 1;
                while (runLen <= 3) {
                    BlockState up = grid.get(bp.above(runLen));
                    if (up != null && up.is(block)) runLen++;
                    else break;
                }
                for (int i = 0; i < runLen; i++) visited.add(bp.above(i));
                if (runLen == 2) {
                    BlockPos topPos = bp.above();
                    BlockState topSt = grid.get(topPos);
                    DoubleBlockHalf botHalf = st.getValue(BlockStateProperties.DOUBLE_BLOCK_HALF);
                    DoubleBlockHalf topHalf = topSt.getValue(BlockStateProperties.DOUBLE_BLOCK_HALF);
                    if (botHalf != DoubleBlockHalf.LOWER || topHalf != DoubleBlockHalf.UPPER) {
                        BlockState fixedBot = st.setValue(BlockStateProperties.DOUBLE_BLOCK_HALF, DoubleBlockHalf.LOWER);
                        BlockState fixedTop = topSt.setValue(BlockStateProperties.DOUBLE_BLOCK_HALF, DoubleBlockHalf.UPPER);
                        if (!fixedBot.equals(st)) {
                            grid.set(bp, fixedBot);
                            doublePlants++;
                        }
                        if (!fixedTop.equals(topSt)) {
                            grid.set(topPos, fixedTop);
                            doublePlants++;
                        }
                    }
                }
                continue;
            }

            // 2. Doors (2-block vertical run of exact same DoorBlock)
            if (block instanceof DoorBlock) {
                if (visited.contains(bp)) continue;
                BlockState below = grid.get(bp.below());
                if (below != null && below.is(block)) continue;
                int runLen = 1;
                while (runLen <= 3) {
                    BlockState up = grid.get(bp.above(runLen));
                    if (up != null && up.is(block)) runLen++;
                    else break;
                }
                for (int i = 0; i < runLen; i++) visited.add(bp.above(i));
                if (runLen == 2) {
                    BlockPos topPos = bp.above();
                    BlockState topSt = grid.get(topPos);
                    BlockState fixedBot = st.setValue(DoorBlock.HALF, DoubleBlockHalf.LOWER);
                    BlockState fixedTop = fixedBot.setValue(DoorBlock.HALF, DoubleBlockHalf.UPPER);
                    if (!fixedBot.equals(st)) {
                        grid.set(bp, fixedBot);
                        doors++;
                    }
                    if (!fixedTop.equals(topSt)) {
                        grid.set(topPos, fixedTop);
                        doors++;
                    }
                }
                continue;
            }

            // 3. Beds (unambiguous 2-block horizontal pair along FACING)
            if (block instanceof BedBlock) {
                if (visited.contains(bp)) continue;
                Direction facing = st.getValue(BedBlock.FACING);
                BlockPos headPos = bp.relative(facing);
                BlockPos backPos = bp.relative(facing.getOpposite());
                BlockState headSt = grid.get(headPos);
                BlockState backSt = grid.get(backPos);
                if (headSt != null && headSt.is(block) && headSt.getValue(BedBlock.FACING) == facing
                        && (backSt == null || !backSt.is(block))) {
                    BlockState beyondSt = grid.get(headPos.relative(facing));
                    if (beyondSt == null || !beyondSt.is(block)) {
                        visited.add(bp);
                        visited.add(headPos);
                        BlockState fixedFoot = st.setValue(BedBlock.PART, BedPart.FOOT);
                        BlockState fixedHead = headSt.setValue(BedBlock.PART, BedPart.HEAD);
                        if (!fixedFoot.equals(st)) {
                            grid.set(bp, fixedFoot);
                            beds++;
                        }
                        if (!fixedHead.equals(headSt)) {
                            grid.set(headPos, fixedHead);
                            beds++;
                        }
                    }
                }
                continue;
            }

            // 4. Double Chests (unmatched LEFT/RIGHT reset to SINGLE without touching inventory)
            if (block instanceof ChestBlock) {
                ChestType type = st.getValue(ChestBlock.TYPE);
                if (type != ChestType.SINGLE) {
                    Direction partnerDir = ChestBlock.getConnectedDirection(st);
                    BlockState partner = grid.get(bp.relative(partnerDir));
                    boolean validPair = partner != null && partner.is(block)
                            && partner.getValue(ChestBlock.FACING) == st.getValue(ChestBlock.FACING)
                            && partner.getValue(ChestBlock.TYPE) == type.getOpposite();
                    if (!validPair) {
                        grid.set(bp, st.setValue(ChestBlock.TYPE, ChestType.SINGLE));
                        chests++;
                    }
                }
                continue;
            }

            // 5. Pistons & Piston Heads
            if (block instanceof PistonBaseBlock) {
                if (st.getValue(PistonBaseBlock.EXTENDED)) {
                    Direction facing = st.getValue(PistonBaseBlock.FACING);
                    BlockState front = grid.get(bp.relative(facing));
                    boolean validHead = front != null && front.getBlock() instanceof PistonHeadBlock
                            && front.getValue(PistonHeadBlock.FACING) == facing;
                    if (!validHead) {
                        grid.set(bp, st.setValue(PistonBaseBlock.EXTENDED, false));
                        pistons++;
                    }
                }
                continue;
            }
            if (block instanceof PistonHeadBlock) {
                Direction facing = st.getValue(PistonHeadBlock.FACING);
                BlockState back = grid.get(bp.relative(facing.getOpposite()));
                boolean validBase = back != null && back.getBlock() instanceof PistonBaseBlock
                        && back.getValue(PistonBaseBlock.FACING) == facing
                        && back.getValue(PistonBaseBlock.EXTENDED);
                if (!validBase) {
                    grid.set(bp, Blocks.AIR.defaultBlockState());
                    pistons++;
                }
                continue;
            }

            // 6. Multi-segment growing plants (tip vs body alignment)
            BlockState fixedMulti = repairMultiSegmentPlant(grid, bp, st);
            if (fixedMulti != null && !fixedMulti.equals(st)) {
                grid.set(bp, fixedMulti);
                multiPlants++;
            }
        }

        return new RepairStats(doublePlants, doors, beds, chests, pistons, multiPlants);
    }

    private static BlockState repairMultiSegmentPlant(WorldGrid grid, BlockPos bp, BlockState st) {
        Block b = st.getBlock();
        // Upward-growing families: tip at top, plant/stem below
        if (b == Blocks.KELP || b == Blocks.KELP_PLANT) {
            return alignFamily(st, grid.get(bp.above()), Blocks.KELP, Blocks.KELP_PLANT);
        }
        if (b == Blocks.TWISTING_VINES || b == Blocks.TWISTING_VINES_PLANT) {
            return alignFamily(st, grid.get(bp.above()), Blocks.TWISTING_VINES, Blocks.TWISTING_VINES_PLANT);
        }
        if (b == Blocks.BIG_DRIPLEAF || b == Blocks.BIG_DRIPLEAF_STEM) {
            return alignFamily(st, grid.get(bp.above()), Blocks.BIG_DRIPLEAF, Blocks.BIG_DRIPLEAF_STEM);
        }
        // Downward-growing families: tip at bottom, plant above
        if (b == Blocks.WEEPING_VINES || b == Blocks.WEEPING_VINES_PLANT) {
            return alignFamily(st, grid.get(bp.below()), Blocks.WEEPING_VINES, Blocks.WEEPING_VINES_PLANT);
        }
        if (b == Blocks.CAVE_VINES || b == Blocks.CAVE_VINES_PLANT) {
            return alignFamily(st, grid.get(bp.below()), Blocks.CAVE_VINES, Blocks.CAVE_VINES_PLANT);
        }
        return null;
    }

    private static BlockState alignFamily(BlockState current, BlockState growthNeighbor, Block tipBlock, Block bodyBlock) {
        boolean hasContinuation = growthNeighbor != null && (growthNeighbor.is(tipBlock) || growthNeighbor.is(bodyBlock));
        Block desired = hasContinuation ? bodyBlock : tipBlock;
        if (current.is(desired)) return null;
        return copyCommonProperties(current, desired.defaultBlockState());
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static BlockState copyCommonProperties(BlockState from, BlockState to) {
        BlockState out = to;
        for (Property prop : from.getProperties()) {
            if (out.hasProperty(prop)) {
                out = out.setValue(prop, from.getValue(prop));
            }
        }
        return out;
    }
}
