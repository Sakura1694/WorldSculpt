package com.worldsculpt.client;

import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;
import com.worldsculpt.network.C2SActionPacket;
import com.worldsculpt.network.SculptNetwork;

/** Two clicks pin the line. Looking away or holding use never advances the start. */
public final class SurveyRuler {
    private BlockPos start, end;
    private ResourceKey<Level> dimension;
    private boolean held;

    public BlockPos start() { return start; }
    public boolean locked() { return end != null; }
    public boolean held() { return held; }
    public boolean press() {
        if (held) return false;
        held = true;
        return true;
    }
    public void tick(ResourceKey<Level> world, boolean down) {
        if (dimension != null && !dimension.equals(world)) clear();
        if (!down) held = false;
    }
    public void pin(BlockPos pos, ResourceKey<Level> world) {
        if (dimension != null && !dimension.equals(world)) clear();
        dimension = world;
        if (start == null) start = pos.immutable();
        else if (!locked()) end = pos.immutable();
    }
    public CuboidMeasure measure(BlockPos aim) {
        BlockPos b = locked() ? end : aim;
        return start == null || b == null ? null : new CuboidMeasure(start, b);
    }
    public void undo() {
        if (locked()) end = null;
        else clear();
    }
    public void clear() {
        start = end = null;
        dimension = null;
    }
    public void convert(ClientState state) {
        if (!locked()) return;
        if (!state.hasPermission) {
            state.showToast("测距已保留，转选区需要创造模式或 OP", true);
            return;
        }
        // Existing protocol-7 selection operations, with the normal server permission checks.
        CompoundTag shape = new CompoundTag();
        shape.putInt("shape", 0);
        SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.SET_SELECTION_SHAPE, shape));
        SculptNetwork.sendToServer(C2SActionPacket.selectPoint(true, start));
        SculptNetwork.sendToServer(C2SActionPacket.selectPoint(false, end));
        clear();
        state.quickBuildMode = ClientState.QUICK_NONE;
        state.toolMode = ClientState.ToolMode.SELECTION;
    }
}
