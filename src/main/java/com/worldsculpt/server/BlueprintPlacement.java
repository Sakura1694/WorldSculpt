package com.worldsculpt.server;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.piston.PistonBaseBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.level.block.state.properties.RailShape;

import javax.annotation.Nullable;

/** Paste imports a design, not the source world's running signal or a second live inventory. */
final class BlueprintPlacement {
    private BlueprintPlacement() {}

    static boolean transientPart(BlockState state) {
        return state.is(Blocks.MOVING_PISTON) || state.is(Blocks.PISTON_HEAD);
    }

    /**
     * Two-pass placement ordering:
     * - Pass 0 (false): solid / structural support blocks, full blocks, terrain, containers.
     * - Pass 1 (true): attached blocks, rails, redstone logic, observers, pistons, doors/beds.
     * Placing Pass 0 before Pass 1 ensures every supporting block exists before fragile or
     * dynamic redstone components are written, preventing pop-offs, rail bending, and misfires.
     */
    static boolean isDeferredPlacement(BlockState state) {
        if (state == null || state.isAir()) return false;
        Block b = state.getBlock();
        return b instanceof BaseRailBlock
                || b instanceof RedStoneWireBlock
                || b instanceof DiodeBlock
                || b instanceof TorchBlock
                || b instanceof LeverBlock
                || b instanceof ButtonBlock
                || b instanceof BasePressurePlateBlock
                || b instanceof TripWireBlock
                || b instanceof TripWireHookBlock
                || b instanceof DoorBlock
                || b instanceof TrapDoorBlock
                || b instanceof DoublePlantBlock
                || b instanceof BedBlock
                || b instanceof CarpetBlock
                || b instanceof SnowLayerBlock
                || b instanceof LadderBlock
                || b instanceof VineBlock
                || b instanceof SignBlock
                || b instanceof BannerBlock
                || b instanceof AbstractBannerBlock
                || b instanceof PistonBaseBlock
                || b instanceof ObserverBlock
                || b instanceof DispenserBlock
                || b instanceof HopperBlock
                || state.is(Blocks.REDSTONE_LAMP)
                || state.is(Blocks.TARGET)
                || state.is(Blocks.DAYLIGHT_DETECTOR)
                || state.is(Blocks.NOTE_BLOCK)
                || state.is(Blocks.BELL);
    }

    static BlockState idle(BlockState state) {
        if (state.is(Blocks.REDSTONE_WIRE)) return state.setValue(RedStoneWireBlock.POWER, 0);
        if (state.is(Blocks.PISTON) || state.is(Blocks.STICKY_PISTON))
            return state.setValue(BlockStateProperties.EXTENDED, false);
        if (state.is(Blocks.DISPENSER) || state.is(Blocks.DROPPER))
            return state.setValue(BlockStateProperties.TRIGGERED, false);
        if (state.is(Blocks.HOPPER)) return state.setValue(BlockStateProperties.ENABLED, true);
        if (state.is(Blocks.REDSTONE_LAMP)) return state.setValue(BlockStateProperties.LIT, false);
        if (state.is(Blocks.REPEATER)) state = state.setValue(BlockStateProperties.LOCKED, false);
        if (state.is(Blocks.REPEATER) || state.is(Blocks.COMPARATOR) || state.is(Blocks.OBSERVER)
                || state.is(Blocks.POWERED_RAIL) || state.is(Blocks.ACTIVATOR_RAIL) || state.is(Blocks.DETECTOR_RAIL))
            return state.setValue(BlockStateProperties.POWERED, false);
        return state;
    }

    static boolean isRail(BlockState state) {
        return state.getBlock() instanceof BaseRailBlock;
    }

    static boolean isObserver(BlockState state) {
        return state.is(Blocks.OBSERVER);
    }

    static boolean isActuator(BlockState state) {
        return state.is(Blocks.PISTON) || state.is(Blocks.STICKY_PISTON)
                || state.is(Blocks.DISPENSER) || state.is(Blocks.DROPPER);
    }

    static boolean isPassiveCircuit(BlockState state) {
        return state.is(Blocks.REDSTONE_WIRE) || state.is(Blocks.REPEATER) || state.is(Blocks.COMPARATOR)
                || state.is(Blocks.HOPPER) || state.is(Blocks.REDSTONE_LAMP)
                || state.is(Blocks.POWERED_RAIL) || state.is(Blocks.ACTIVATOR_RAIL)
                || state.is(Blocks.DETECTOR_RAIL);
    }

    static boolean circuit(BlockState state) {
        return isPassiveCircuit(state) || isActuator(state) || isRail(state) || isObserver(state);
    }

    static void refreshWireShape(ServerLevel level, BlockPos pos, BlockState state) {
        if (!state.is(Blocks.REDSTONE_WIRE)) return;
        var connected = Block.updateFromNeighbourShapes(state, level, pos);
        if (connected != state && connected.is(Blocks.REDSTONE_WIRE)) {
            level.setBlock(pos, connected, Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE);
        }
    }

    /**
     * Refreshes passive redstone components and powered rails while locking transformed RailShape
     * so vanilla neighbor updates never bend curves/slopes during blueprint paste.
     */
    static void refreshPassive(ServerLevel level, BlockPos pos, BlockState expectedBlueprintState) {
        BlockState live = level.getBlockState(pos);
        if (!live.is(expectedBlueprintState.getBlock())) return;
        if (live.getBlock() instanceof BaseRailBlock railBlock) {
            Property<RailShape> shapeProp = railBlock.getShapeProperty();
            RailShape blueprintShape = expectedBlueprintState.getValue(shapeProp);
            // Only powered/activator/detector rails need redstone power evaluation; plain rails keep exact shape.
            if (live.is(Blocks.POWERED_RAIL) || live.is(Blocks.ACTIVATOR_RAIL) || live.is(Blocks.DETECTOR_RAIL)) {
                level.neighborChanged(pos, Blocks.AIR, pos);
            }
            BlockState after = level.getBlockState(pos);
            if (after.is(expectedBlueprintState.getBlock()) && after.getValue(shapeProp) != blueprintShape) {
                level.setBlock(pos, after.setValue(shapeProp, blueprintShape), Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE);
            }
            return;
        }
        if (isPassiveCircuit(live)) {
            level.neighborChanged(pos, Blocks.AIR, pos);
        }
    }

    /**
     * Ensures newly pasted observers start quiet (POWERED=false) without emitting a spurious
     * neighbor-triggered pulse caused by our own blueprint placement order.
     */
    static void stabilizeObserver(ServerLevel level, BlockPos pos) {
        BlockState live = level.getBlockState(pos);
        if (live.is(Blocks.OBSERVER) && live.getValue(BlockStateProperties.POWERED)) {
            level.setBlock(pos, live.setValue(BlockStateProperties.POWERED, false),
                    Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE);
        }
    }

    /**
     * Refreshes actuators (pistons, dispensers, droppers) AFTER passive signals settle and observers
     * are quiet, avoiding false piston pushes or premature dispenser firing on paste.
     */
    static void refreshActuator(ServerLevel level, BlockPos pos, BlockState expectedBlueprintState) {
        BlockState live = level.getBlockState(pos);
        if (!live.is(expectedBlueprintState.getBlock()) || !isActuator(live)) return;
        level.neighborChanged(pos, Blocks.AIR, pos);
    }

    static void refresh(ServerLevel level, BlockPos pos, BlockState state) {
        refreshWireShape(level, pos, state);
        if (isObserver(state)) {
            stabilizeObserver(level, pos);
            return;
        }
        if (isActuator(state)) {
            refreshActuator(level, pos, state);
            return;
        }
        refreshPassive(level, pos, state);
    }

    static boolean validType(BlockState state, CompoundTag tag) {
        var id = ResourceLocation.tryParse(tag.getString("id"));
        return state.hasBlockEntity() && id != null &&
                BuiltInRegistries.BLOCK_ENTITY_TYPE.getOptional(id).filter(t -> t.isValid(state)).isPresent();
    }

    static boolean hasInventoryData(CompoundTag tag) {
        return tag.contains("LootTable") || tag.contains("ForgeCaps") || tag.contains("Item")
                || tag.contains("RecordItem") || tag.contains("Book")
                || tag.contains("Items") && (!tag.contains("Items", Tag.TAG_LIST) || !tag.getList("Items", Tag.TAG_COMPOUND).isEmpty());
    }

    static boolean verified(CompoundTag requested, @Nullable CompoundTag stored) {
        if (stored == null) return false;
        // Vanilla adds default fields. A supplied field, including the full item list, must survive.
        for (String key : requested.getAllKeys()) {
            if (key.equals("x") || key.equals("y") || key.equals("z")) continue;
            if (!requested.get(key).equals(stored.get(key))) return false;
        }
        return true;
    }
}
