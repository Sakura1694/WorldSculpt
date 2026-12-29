package com.worldsculpt.client;

import com.worldsculpt.common.BlockTinker;
import com.worldsculpt.network.C2SActionPacket;
import com.worldsculpt.network.SculptNetwork;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;

final class TinkerControl {
    private Block block;
    private int index;
    private List<String> keys = List.of();
    private boolean held;

    void reset() { block=null; held=false; }
    void release() { held=false; }

    private boolean lastPerm;

    private void focus(ClientState client, BlockState state) {
        if (block == state.getBlock() && lastPerm == client.hasPermission) return;
        block = state.getBlock();
        lastPerm = client.hasPermission;
        keys = client.hasPermission
                ? BlockTinker.keys(state)
                : com.worldsculpt.common.SurvivalBlockTinkerPolicy.survivalKeys(state);
        index = 0;
    }

    String info(ClientState client) {
        double reach = (client.hasPermission && client.caps.infiniteReach) ? client.caps.reachDistance : 6;
        var hit = (client.hasPermission && client.caps.fullHitbox)
                ? ClientState.raytraceBlockFullHitbox(reach) : ClientState.raytraceBlock(reach);
        if (hit == null) return "微调 · 请对准方块";
        var state = Minecraft.getInstance().level.getBlockState(hit.getBlockPos());
        focus(client, state);
        return keys.isEmpty() ? (client.hasPermission ? "无可调属性" : "生存无外观可调属性") : label(state);
    }

    private String label(BlockState state) {
        return "微调 "+(index+1)+"/"+keys.size()+"   "+BlockTinker.describe(state,keys.get(index));
    }

    void use(ClientState client,BlockPos pos,BlockState state) {
        if (held) return;
        held=true;
        focus(client, state);
        if (keys.isEmpty()) {
            client.showToast(client.hasPermission ? "该方块没有可微调的属性" : "该方块在生存模式下没有可安全微调的外观属性",true);
            return;
        }
        boolean reverse=Screen.hasControlDown();
        if (Screen.hasShiftDown()) {
            index=Math.floorMod(index+(reverse ? -1 : 1),keys.size());
            client.showToast(label(state),false);
            return;
        }
        String key=keys.get(index);
        CompoundTag tag=new CompoundTag();
        tag.putString("op","tinker");
        tag.putLong("pos",pos.asLong());
        tag.putString("property",key);
        tag.putBoolean("reverse",reverse);
        tag.putString("expectedBlock",BlockStateParser.serialize(state));
        // A previous protocol-7 server understands only a single property.
        String fallback=BlockTinker.LINKS.equals(key) ? "north" : key;
        tag.putInt("propIdx",new java.util.ArrayList<>(state.getProperties()).indexOf(
                state.getBlock().getStateDefinition().getProperty(fallback)));
        SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.BUILDER_CLICK_OP,tag));
    }
}
