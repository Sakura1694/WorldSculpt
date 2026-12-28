package com.worldsculpt.server;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;

import javax.annotation.Nullable;

/** Paste imports a design, not the source world's running signal or a second live inventory. */
final class BlueprintPlacement {
    private BlueprintPlacement() {}

    static boolean transientPart(BlockState state) {
        return state.is(Blocks.MOVING_PISTON) || state.is(Blocks.PISTON_HEAD);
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

    static boolean circuit(BlockState state) {
        return state.is(Blocks.REDSTONE_WIRE) || state.is(Blocks.REPEATER) || state.is(Blocks.COMPARATOR)
                || state.is(Blocks.PISTON) || state.is(Blocks.STICKY_PISTON) || state.is(Blocks.HOPPER)
                || state.is(Blocks.DISPENSER) || state.is(Blocks.DROPPER) || state.is(Blocks.REDSTONE_LAMP)
                || state.is(Blocks.POWERED_RAIL) || state.is(Blocks.ACTIVATOR_RAIL);
    }

    static void refresh(ServerLevel level, BlockPos pos, BlockState state) {
        if (state.is(Blocks.REDSTONE_WIRE)) {
            var connected = Block.updateFromNeighbourShapes(state, level, pos);
            if (connected != state && connected.is(Blocks.REDSTONE_WIRE))
                level.setBlock(pos, connected, Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE);
        }
        level.neighborChanged(pos, Blocks.AIR, pos);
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
