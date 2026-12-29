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

import javax.annotation.Nullable;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Pure server-side structural legality repair engine for "合法化" (CLEAN_ILLEGAL_BLOCKS mode=1).
 *
 * Safety invariants:
 * - NEVER mutates any block outside the player's selection ({@code grid.inRegion(pos)}).
 * - NEVER treats an unloaded chunk ({@code grid.get(pos) == null}) as AIR, preventing false dismantling
 *   of healthy double chests, pistons, beds, doors, or plants on chunk borders.
 * - Preserves normal pairs, single-half orphans, ambiguous (>=3) stacks, and intentional cosmetic properties.
 */
public final class BlockLegalityUtil {
    private BlockLegalityUtil() {}

    public interface WorldGrid {
        /** Returns null if {@code pos} is out of world bounds or in an unloaded chunk. */
        @Nullable
        BlockState get(BlockPos pos);

        /** Returns true iff {@code pos} is inside the player's active selection region. */
        boolean inRegion(BlockPos pos);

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
            if (!grid.inRegion(bp)) continue;
            BlockState st = grid.get(bp);
            if (st == null || st.isAir()) continue;
            Block block = st.getBlock();

            // 1. Double plants (tall grass, large fern, double flowers, pitcher plant, tall seagrass)
            if (!(block instanceof DoorBlock) && st.hasProperty(BlockStateProperties.DOUBLE_BLOCK_HALF)) {
                if (visited.contains(bp)) continue;
                BlockState below = grid.get(bp.below());
                if (below == null || below.is(block)) continue; // unloaded neighbor or not bottom-most
                int runLen = 1;
                boolean hitUnloaded = false;
                while (runLen <= 3) {
                    BlockState up = grid.get(bp.above(runLen));
                    if (up == null) {
                        hitUnloaded = true;
                        break;
                    }
                    if (up.is(block)) runLen++;
                    else break;
                }
                for (int i = 0; i < runLen; i++) visited.add(bp.above(i));
                if (!hitUnloaded && runLen == 2) {
                    BlockPos topPos = bp.above();
                    // Strictly refuse to mutate outside the player's selection!
                    if (!grid.inRegion(topPos)) continue;
                    BlockState topSt = grid.get(topPos);
                    if (topSt == null) continue;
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

            // 2. Doors (2-block vertical run of exact same DoorBlock, both inside selection and loaded)
            if (block instanceof DoorBlock) {
                if (visited.contains(bp)) continue;
                BlockState below = grid.get(bp.below());
                if (below == null || below.is(block)) continue;
                int runLen = 1;
                boolean hitUnloaded = false;
                while (runLen <= 3) {
                    BlockState up = grid.get(bp.above(runLen));
                    if (up == null) {
                        hitUnloaded = true;
                        break;
                    }
                    if (up.is(block)) runLen++;
                    else break;
                }
                for (int i = 0; i < runLen; i++) visited.add(bp.above(i));
                if (!hitUnloaded && runLen == 2) {
                    BlockPos topPos = bp.above();
                    if (!grid.inRegion(topPos)) continue;
                    BlockState topSt = grid.get(topPos);
                    if (topSt == null) continue;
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

            // 3. Beds (unambiguous 2-block horizontal pair along FACING, both inside selection and loaded)
            if (block instanceof BedBlock) {
                if (visited.contains(bp)) continue;
                Direction facing = st.getValue(BedBlock.FACING);
                BlockPos headPos = bp.relative(facing);
                BlockPos backPos = bp.relative(facing.getOpposite());
                BlockState headSt = grid.get(headPos);
                BlockState backSt = grid.get(backPos);
                if (headSt == null || backSt == null) continue; // unloaded neighbor -> do not guess
                if (headSt.is(block) && headSt.getValue(BedBlock.FACING) == facing && !backSt.is(block)) {
                    BlockState beyondSt = grid.get(headPos.relative(facing));
                    if (beyondSt == null) continue; // unloaded beyond -> do not guess
                    if (!beyondSt.is(block)) {
                        visited.add(bp);
                        visited.add(headPos);
                        if (!grid.inRegion(headPos)) continue;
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

            // 4. Double Chests (NEVER dismantle if partner chunk is unloaded!)
            if (block instanceof ChestBlock) {
                ChestType type = st.getValue(ChestBlock.TYPE);
                if (type != ChestType.SINGLE) {
                    Direction partnerDir = ChestBlock.getConnectedDirection(st);
                    BlockState partner = grid.get(bp.relative(partnerDir));
                    if (partner == null) continue; // partner chunk unloaded -> keep intact!
                    boolean validPair = partner.is(block)
                            && partner.getValue(ChestBlock.FACING) == st.getValue(ChestBlock.FACING)
                            && partner.getValue(ChestBlock.TYPE) == type.getOpposite();
                    if (!validPair) {
                        grid.set(bp, st.setValue(ChestBlock.TYPE, ChestType.SINGLE));
                        chests++;
                    }
                }
                continue;
            }

            // 5. Pistons & Piston Heads (skip if neighbor chunk is unloaded!)
            if (block instanceof PistonBaseBlock) {
                if (st.getValue(PistonBaseBlock.EXTENDED)) {
                    Direction facing = st.getValue(PistonBaseBlock.FACING);
                    BlockState front = grid.get(bp.relative(facing));
                    if (front == null) continue; // unloaded -> keep intact
                    boolean validHead = front.getBlock() instanceof PistonHeadBlock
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
                if (back == null) continue; // unloaded -> keep intact
                boolean validBase = back.getBlock() instanceof PistonBaseBlock
                        && back.getValue(PistonBaseBlock.FACING) == facing
                        && back.getValue(PistonBaseBlock.EXTENDED);
                if (!validBase) {
                    grid.set(bp, Blocks.AIR.defaultBlockState());
                    pistons++;
                }
                continue;
            }

            // 6. Multi-segment growing plants (tip vs body alignment, skipping unloaded boundaries)
            BlockState fixedMulti = repairMultiSegmentPlant(grid, bp, st);
            if (fixedMulti != null && !fixedMulti.equals(st)) {
                grid.set(bp, fixedMulti);
                multiPlants++;
            }
        }

        return new RepairStats(doublePlants, doors, beds, chests, pistons, multiPlants);
    }

    @Nullable
    private static BlockState repairMultiSegmentPlant(WorldGrid grid, BlockPos bp, BlockState st) {
        Block b = st.getBlock();
        if (b == Blocks.KELP || b == Blocks.KELP_PLANT) {
            return alignFamily(st, grid.get(bp.above()), Blocks.KELP, Blocks.KELP_PLANT);
        }
        if (b == Blocks.TWISTING_VINES || b == Blocks.TWISTING_VINES_PLANT) {
            return alignFamily(st, grid.get(bp.above()), Blocks.TWISTING_VINES, Blocks.TWISTING_VINES_PLANT);
        }
        if (b == Blocks.BIG_DRIPLEAF || b == Blocks.BIG_DRIPLEAF_STEM) {
            return alignFamily(st, grid.get(bp.above()), Blocks.BIG_DRIPLEAF, Blocks.BIG_DRIPLEAF_STEM);
        }
        if (b == Blocks.WEEPING_VINES || b == Blocks.WEEPING_VINES_PLANT) {
            return alignFamily(st, grid.get(bp.below()), Blocks.WEEPING_VINES, Blocks.WEEPING_VINES_PLANT);
        }
        if (b == Blocks.CAVE_VINES || b == Blocks.CAVE_VINES_PLANT) {
            return alignFamily(st, grid.get(bp.below()), Blocks.CAVE_VINES, Blocks.CAVE_VINES_PLANT);
        }
        return null;
    }

    /**
     * Settles a floating snow layer strictly within {@code grid.inRegion}.
     * Never clears the source block unless a legal in-region landing spot is verified.
     */
    public static int settleSnowLayer(WorldGrid grid, BlockPos pos, int layers, int minY,
                                      java.util.function.BiPredicate<BlockState, BlockPos> canSurvive) {
        if (!grid.inRegion(pos)) return 0;
        BlockState air = Blocks.AIR.defaultBlockState();
        int clampedLayers = Math.max(1, Math.min(8, layers));
        for (int curY = pos.getY() - 1; curY >= minY; curY--) {
            BlockPos m = new BlockPos(pos.getX(), curY, pos.getZ());
            BlockState st = grid.get(m);
            if (st == null) return 0; // unloaded / out-of-bounds -> preserve original
            if (st.isAir()) {
                if (!grid.inRegion(m)) return 0; // left selection without hitting support -> preserve original
                continue;
            }
            if (st.liquid() || !st.getFluidState().isEmpty()) {
                return 0; // cannot settle onto fluid cleanly -> preserve original
            }
            if (st.getBlock() instanceof net.minecraft.world.level.block.SnowLayerBlock) {
                int existing = st.getValue(net.minecraft.world.level.block.SnowLayerBlock.LAYERS);
                if (existing < 8) {
                    if (!grid.inRegion(m)) return 0; // partial snow outside selection -> preserve original
                    int total = existing + clampedLayers;
                    int bottomLayers = Math.min(8, total);
                    int overflow = total - 8;
                    if (overflow > 0) {
                        BlockPos above = m.above();
                        if (!grid.inRegion(above)) return 0;
                        BlockState aboveSt = grid.get(above);
                        if (!above.equals(pos) && (aboveSt == null || !aboveSt.isAir())) return 0;
                        if (!above.equals(pos)) grid.set(pos, air);
                        grid.set(m, Blocks.SNOW.defaultBlockState()
                                .setValue(net.minecraft.world.level.block.SnowLayerBlock.LAYERS, bottomLayers));
                        grid.set(above, Blocks.SNOW.defaultBlockState()
                                .setValue(net.minecraft.world.level.block.SnowLayerBlock.LAYERS, Math.min(8, overflow)));
                        return 1;
                    }
                    grid.set(pos, air);
                    grid.set(m, Blocks.SNOW.defaultBlockState()
                            .setValue(net.minecraft.world.level.block.SnowLayerBlock.LAYERS, bottomLayers));
                    return 1;
                }
            }
            BlockPos target = m.above();
            if (target.equals(pos) || !grid.inRegion(target)) return 0;
            BlockState targetSt = grid.get(target);
            BlockState candidate = Blocks.SNOW.defaultBlockState()
                    .setValue(net.minecraft.world.level.block.SnowLayerBlock.LAYERS, clampedLayers);
            if (targetSt != null && targetSt.isAir() && canSurvive.test(candidate, target)) {
                grid.set(pos, air);
                grid.set(target, candidate);
                return 1;
            }
            return 0;
        }
        return 0;
    }

    /**
     * Settles a falling block (sand/gravel/concrete powder) strictly within {@code grid.inRegion}.
     * Preserves the original block if no loaded in-region landing position exists.
     */
    public static int settleFallingBlock(WorldGrid grid, BlockPos pos, BlockState st, int minY) {
        if (!grid.inRegion(pos)) return 0;
        for (int curY = pos.getY() - 1; curY >= minY; curY--) {
            BlockPos m = new BlockPos(pos.getX(), curY, pos.getZ());
            BlockState below = grid.get(m);
            if (below == null) return 0; // unloaded / out-of-bounds -> preserve original
            if (!below.isAir() && !below.canBeReplaced()) {
                BlockPos dest = m.above();
                if (dest.equals(pos) || !grid.inRegion(dest)) return 0;
                BlockState destSt = grid.get(dest);
                if (destSt != null && (destSt.isAir() || destSt.canBeReplaced())) {
                    grid.set(pos, Blocks.AIR.defaultBlockState());
                    grid.set(dest, st);
                    return 1;
                }
                return 0;
            }
            if (!grid.inRegion(m)) return 0; // fell outside selection without support -> preserve original
        }
        return 0;
    }

    @Nullable
    private static BlockState alignFamily(BlockState current, @Nullable BlockState growthNeighbor,
                                          Block tipBlock, Block bodyBlock) {
        if (growthNeighbor == null) return null; // unloaded neighbor -> do not alter
        boolean hasContinuation = growthNeighbor.is(tipBlock) || growthNeighbor.is(bodyBlock);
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
