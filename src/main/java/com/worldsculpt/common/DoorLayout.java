package com.worldsculpt.common;

import net.minecraft.core.Direction;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.DoorHingeSide;

/** Both GUI and server use the selected leaf as the anchor, including when editing the upper half. */
public final class DoorLayout {
    private DoorLayout() {}

    public static Direction beside(BlockState state) {
        var facing=state.getValue(DoorBlock.FACING);
        return state.getValue(DoorBlock.HINGE)==DoorHingeSide.LEFT ? facing.getClockWise() : facing.getCounterClockWise();
    }

    public static BlockState opposite(BlockState state) {
        return state.cycle(DoorBlock.HINGE);
    }
}
