package com.worldsculpt.common;

import net.minecraft.core.Direction;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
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

    /** Relative to the selected half, before the display's rotation and scale. */
    public static Vec3 offset(BlockState anchor, DoubleBlockHalf half, boolean otherLeaf) {
        int y = half == anchor.getValue(DoorBlock.HALF) ? 0 : half == DoubleBlockHalf.UPPER ? 1 : -1;
        return (otherLeaf ? Vec3.atLowerCornerOf(beside(anchor).getNormal()) : Vec3.ZERO).add(0, y, 0);
    }

    public static BlockState opposite(BlockState state) {
        return state.cycle(DoorBlock.HINGE);
    }
}
