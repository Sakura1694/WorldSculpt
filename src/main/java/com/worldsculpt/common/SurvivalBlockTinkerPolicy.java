package com.worldsculpt.common;

import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.CrossCollisionBlock;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.HugeMushroomBlock;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.SnowyDirtBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.block.WallBlock;
import net.minecraft.world.level.block.piston.PistonBaseBlock;
import net.minecraft.world.level.block.piston.PistonHeadBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.ChestType;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.level.block.state.properties.SlabType;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Shared client/server zero-exploit whitelist for Survival-mode block state tweaking.
 *
 * Allows non-OP survival players to adjust purely cosmetic/orientation properties
 * (stair facing/half/shape, single slab top<->bottom, log axis, door hinge, fence/wall/pane links,
 * grass snowy, mushroom block faces, sign/banner rotation) while strictly blocking EVERY property
 * that could duplicate items, skip progression, spawn water, or bypass redstone locks
 * (double slabs, crop age, waterlogged, snow layers, candles/eggs/pickles, honey, open, power, extended, eye, etc.).
 */
public final class SurvivalBlockTinkerPolicy {
    public static final double MAX_SURVIVAL_REACH = 6.0;
    public static final double MAX_SURVIVAL_REACH_SQ = MAX_SURVIVAL_REACH * MAX_SURVIVAL_REACH;
    private static final List<String> SIDES = List.of("north", "east", "south", "west");

    private SurvivalBlockTinkerPolicy() {}

    public static boolean isBlockAllowedInSurvival(BlockState state) {
        if (state == null || state.isAir()) return false;
        Block b = state.getBlock();
        if (b instanceof BedBlock || b instanceof PistonHeadBlock) return false;
        if (b instanceof PistonBaseBlock && state.getValue(PistonBaseBlock.EXTENDED)) return false;
        if (b instanceof ChestBlock && state.getValue(ChestBlock.TYPE) != ChestType.SINGLE) return false;
        return true;
    }

    public static boolean isPropertyAllowedInSurvival(BlockState state, Property<?> prop) {
        if (!isBlockAllowedInSurvival(state) || prop == null || !BlockTinker.editable(prop)) return false;
        Block b = state.getBlock();

        // Orientation & axis (purely cosmetic, zero duplication risk)
        if (prop == BlockStateProperties.FACING
                || prop == BlockStateProperties.HORIZONTAL_FACING
                || prop == BlockStateProperties.FACING_HOPPER
                || prop == BlockStateProperties.AXIS
                || prop == BlockStateProperties.HORIZONTAL_AXIS
                || prop == BlockStateProperties.ROTATION_16) {
            return true;
        }

        // Stairs & trapdoors
        if (prop == BlockStateProperties.HALF && (b instanceof StairBlock || b instanceof TrapDoorBlock)) {
            return true;
        }
        if (prop == BlockStateProperties.STAIRS_SHAPE && b instanceof StairBlock) {
            return true;
        }

        // Single slabs: TOP <-> BOTTOM only (DOUBLE is strictly blocked in isTransitionAllowedInSurvival / cycleSurvival!)
        if (prop == BlockStateProperties.SLAB_TYPE && b instanceof SlabBlock) {
            return state.getValue(BlockStateProperties.SLAB_TYPE) != SlabType.DOUBLE;
        }

        // Door hinge (left/right only; does not open iron doors)
        if (prop == BlockStateProperties.DOOR_HINGE && b instanceof DoorBlock) {
            return true;
        }

        // Snowy dirt blocks (grass block, mycelium, podzol)
        if (prop == BlockStateProperties.SNOWY && b instanceof SnowyDirtBlock) {
            return true;
        }

        // Fences, iron bars, glass panes horizontal links
        if (b instanceof CrossCollisionBlock
                && (prop == BlockStateProperties.NORTH || prop == BlockStateProperties.SOUTH
                || prop == BlockStateProperties.EAST || prop == BlockStateProperties.WEST)) {
            return true;
        }

        // Walls cosmetic shapes
        if (b instanceof WallBlock
                && (prop == BlockStateProperties.UP
                || prop == BlockStateProperties.NORTH_WALL || prop == BlockStateProperties.SOUTH_WALL
                || prop == BlockStateProperties.EAST_WALL || prop == BlockStateProperties.WEST_WALL)) {
            return true;
        }

        // Huge mushroom block 6-face textures
        if (b instanceof HugeMushroomBlock
                && (prop == BlockStateProperties.UP || prop == BlockStateProperties.DOWN
                || prop == BlockStateProperties.NORTH || prop == BlockStateProperties.SOUTH
                || prop == BlockStateProperties.EAST || prop == BlockStateProperties.WEST)) {
            return true;
        }

        return false;
    }

    /**
     * Authoritative server check for arbitrary oldState -> newState edits in survival mode.
     * Guarantees zero item duplication (never enters or leaves SlabType.DOUBLE), zero waterlogging,
     * zero crop/age/egg/candle/layer/redstone manipulation.
     */
    public static boolean isTransitionAllowedInSurvival(BlockState oldState, BlockState newState) {
        if (oldState == null || newState == null || !oldState.is(newState.getBlock())) return false;
        if (!isBlockAllowedInSurvival(oldState) || !isBlockAllowedInSurvival(newState)) return false;

        boolean anyChanged = false;
        for (Property<?> prop : oldState.getProperties()) {
            Object oldVal = oldState.getValue(prop);
            Object newVal = newState.getValue(prop);
            if (!Objects.equals(oldVal, newVal)) {
                anyChanged = true;
                if (!isPropertyAllowedInSurvival(oldState, prop)) return false;
                if (prop == BlockStateProperties.SLAB_TYPE) {
                    if (oldVal == SlabType.DOUBLE || newVal == SlabType.DOUBLE) return false;
                }
            }
        }
        return anyChanged;
    }

    /** Filtered list of survival-allowed tinker keys (same ordering as BlockTinker.keys). */
    public static List<String> survivalKeys(BlockState state) {
        if (!isBlockAllowedInSurvival(state)) return List.of();
        List<String> all = BlockTinker.keys(state);
        List<String> out = new ArrayList<>(all.size());
        for (String key : all) {
            if (BlockTinker.LINKS.equals(key)) {
                boolean allSidesOk = true;
                for (String side : SIDES) {
                    Property<?> p = state.getBlock().getStateDefinition().getProperty(side);
                    if (!isPropertyAllowedInSurvival(state, p)) {
                        allSidesOk = false;
                        break;
                    }
                }
                if (allSidesOk) out.add(key);
            } else {
                Property<?> p = state.getBlock().getStateDefinition().getProperty(key);
                if (isPropertyAllowedInSurvival(state, p)) out.add(key);
            }
        }
        return List.copyOf(out);
    }

    /**
     * Cycles a single survival-allowed property safely.
     * For single slabs, flips directly BOTTOM <-> TOP and NEVER produces SlabType.DOUBLE.
     */
    public static BlockState cycleSurvival(BlockState state, String key, boolean reverse) {
        if (state == null || key == null || !survivalKeys(state).contains(key)) return state;
        if ("type".equals(key) && state.getBlock() instanceof SlabBlock
                && state.hasProperty(BlockStateProperties.SLAB_TYPE)) {
            SlabType cur = state.getValue(BlockStateProperties.SLAB_TYPE);
            if (cur == SlabType.DOUBLE) return state;
            return state.setValue(BlockStateProperties.SLAB_TYPE,
                    cur == SlabType.BOTTOM ? SlabType.TOP : SlabType.BOTTOM);
        }
        BlockState next = BlockTinker.cycle(state, key, reverse);
        return isTransitionAllowedInSurvival(state, next) ? next : state;
    }
}
