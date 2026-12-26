package com.worldsculpt.server;

import com.worldsculpt.common.DisplayCollisionPhysics;
import com.worldsculpt.network.S2CDisplayStatePacket;
import com.worldsculpt.network.SculptNetwork;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.*;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.*;
import net.minecraft.world.phys.Vec3;
import java.util.*;

final class DisplayStudio {
    private DisplayStudio() {}

    static void remapIds(CompoundTag nbt,Map<UUID,UUID> ids) {
        var data=nbt.getCompound("ForgeData");
        for (String key:List.of("ws_group","ws_pair"))
            if (data.hasUUID(key)) data.putUUID(key,ids.computeIfAbsent(data.getUUID(key),u->UUID.randomUUID()));
    }

    static BlockState read(Display d) {
        CompoundTag tag=new CompoundTag();
        d.saveWithoutId(tag);
        return NbtUtils.readBlockState(BuiltInRegistries.BLOCK.asLookup(),tag.getCompound("block_state"));
    }

    static void write(Display d, BlockState state) {
        var tag=new CompoundTag();
        d.saveWithoutId(tag);
        tag.put("block_state",NbtUtils.writeBlockState(state));
        d.load(tag);
        DisplayCollisionUtil.refresh(d);
    }

    static BlockState connected(BlockState s) {
        if (s.getBlock() instanceof IronBarsBlock || s.getBlock() instanceof FenceBlock)
            return s.setValue(BlockStateProperties.EAST,true).setValue(BlockStateProperties.WEST,true);
        if (s.getBlock() instanceof WallBlock)
            return s.setValue(WallBlock.EAST_WALL,WallSide.LOW).setValue(WallBlock.WEST_WALL,WallSide.LOW)
                    .setValue(WallBlock.UP,false);
        return s;
    }

    static BlockState fromItem(net.minecraft.world.item.BlockItem item,net.minecraft.world.item.ItemStack stack) {
        var state=connected(item.getBlock().defaultBlockState());
        var props=stack.getTagElement("BlockStateTag");
        if (props!=null) for (var p:state.getProperties())
            if (props.contains(p.getName())) state=withValue(state,p,props.getString(p.getName()));
        return state;
    }

    private static <T extends Comparable<T>> BlockState withValue(BlockState s,Property<T> p,String value) {
        return p.getValue(value).map(v->s.setValue(p,v)).orElse(s);
    }

    static void spawn(ServerPlayer player, BlockState state, Vec3 pos) {
        var level=player.serverLevel();
        boolean pair=state.getBlock() instanceof DoorBlock || state.getBlock() instanceof DoublePlantBlock;
        UUID id=UUID.randomUUID(),pairId=UUID.randomUUID();
        var changes=new ArrayList<SculptHistory.EntityChange>();
        int[] ids=new int[pair?2:1];
        for(int i=0;i<ids.length;i++) {
            Display.BlockDisplay d=new Display.BlockDisplay(EntityType.BLOCK_DISPLAY,level);
            d.setPos(pos.x,pos.y+i,pos.z);
            var tag=new CompoundTag();
            d.saveWithoutId(tag);
            if (pair) state=state.setValue(BlockStateProperties.DOUBLE_BLOCK_HALF,i==0?DoubleBlockHalf.LOWER:DoubleBlockHalf.UPPER);
            tag.put("block_state",NbtUtils.writeBlockState(state));
            tag.putInt("interpolation_duration",2);
            d.load(tag);
            if (pair) {
                d.getPersistentData().putUUID("ws_group",id);
                d.getPersistentData().putUUID("ws_pair",pairId);
            }
            level.addFreshEntity(d);
            changes.add(new SculptHistory.EntityChange(d.getUUID(),null,DisplayCollisionUtil.captureFullNbt(d)));
            ids[i]=d.getId();
        }
        SculptHistory.pushEntityChanges(player,level,"创建方块展示",List.of(),changes);
        SculptNetwork.sendToPlayer(player,S2CDisplayStatePacket.selectIds(ids));
    }

    private static BooleanProperty toggle(BlockState s) {
        Block b=s.getBlock();
        if (b instanceof DoorBlock || b instanceof TrapDoorBlock || b instanceof FenceGateBlock)
            return BlockStateProperties.OPEN;
        if (b instanceof RedstoneLampBlock || b instanceof CampfireBlock) return BlockStateProperties.LIT;
        if (b instanceof LeverBlock) return BlockStateProperties.POWERED;
        return null;
    }

    static void use(ServerPlayer p,int id) {
        if (p.isSpectator() || !(p.serverLevel().getEntity(id) instanceof Display.BlockDisplay d)) return;
        var data=d.getPersistentData();
        if (!data.getBoolean("ws_use") || !DisplayCollisionPhysics.aimed(p,DisplayCollisionPhysics.getWorldCollisionBoxes(d))) return;
        var state=read(d);
        var prop=toggle(state);
        if (prop==null) return;
        long tick=p.level().getGameTime();
        if (data.contains("ws_lastUse") && Math.abs(tick-data.getLong("ws_lastUse"))<4) return;
        boolean on=!state.getValue(prop);
        List<Display> targets=new ArrayList<>(List.of(d));
        if (state.getBlock() instanceof DoorBlock && data.hasUUID("ws_pair")) {
            for(int member:com.worldsculpt.common.DisplayIndex.of(p.level()).members(data.getUUID("ws_pair")))
                if (p.level().getEntity(member) instanceof Display.BlockDisplay other && other!=d
                    && other.getPersistentData().hasUUID("ws_pair")
                    && data.getUUID("ws_pair").equals(other.getPersistentData().getUUID("ws_pair"))
                    && read(other).is(state.getBlock())) targets.add(other);
        }
        for (var member:targets) {
            member.getPersistentData().putLong("ws_lastUse",tick);
            write(member,read(member).setValue(prop,on));
        }
        var sound=SoundEvents.LEVER_CLICK;
        if (state.getBlock() instanceof DoorBlock) sound=on?SoundEvents.WOODEN_DOOR_OPEN:SoundEvents.WOODEN_DOOR_CLOSE;
        if (state.getBlock() instanceof TrapDoorBlock) sound=on?SoundEvents.WOODEN_TRAPDOOR_OPEN:SoundEvents.WOODEN_TRAPDOOR_CLOSE;
        if (state.getBlock() instanceof FenceGateBlock) sound=on?SoundEvents.FENCE_GATE_OPEN:SoundEvents.FENCE_GATE_CLOSE;
        if (state.getBlock() instanceof CampfireBlock) sound=on?SoundEvents.FLINTANDSTEEL_USE:SoundEvents.FIRE_EXTINGUISH;
        p.level().playSound(null,d.blockPosition(),sound,SoundSource.BLOCKS,.8f,on?1f:.85f);
    }

    static void attribute(ServerPlayer player,Display anchor,BlockState next,boolean doubleDoor) {
        var level=player.serverLevel();
        var original=read(anchor);
        var data=anchor.getPersistentData();
        var changes=new ArrayList<SculptHistory.EntityChange>();
        boolean door=original.getBlock() instanceof DoorBlock;
        boolean linked=door && data.hasUUID("ws_pair");
        boolean already=linked && data.getBoolean("ws_double");
        boolean paired=door && (already || doubleDoor);
        var members=new ArrayList<Display>();
        members.add(anchor);
        if (linked) {
            var pair=data.getUUID("ws_pair");
            for (int id:com.worldsculpt.common.DisplayIndex.of(level).members(pair))
                if (id!=anchor.getId() && level.getEntity(id) instanceof Display.BlockDisplay other
                        && other.getPersistentData().hasUUID("ws_pair") && pair.equals(other.getPersistentData().getUUID("ws_pair"))
                        && read(other).is(original.getBlock())) members.add(other);
        }
        if ((linked && members.size()!=(already?4:2)) || paired && !linked) {
            ServerEvents.syncPlayerState(player,"门扇不完整，请先加载整扇门或从方块重新创建",true);
            return;
        }
        Vec3 offset=paired ? DisplayMirror.vector(anchor,com.worldsculpt.common.DoorLayout.offset(
                next, next.getValue(DoorBlock.HALF), true)) : Vec3.ZERO;
        Vec3 up=linked ? DisplayMirror.vector(anchor,new Vec3(0,1,0)) : Vec3.ZERO;
        Vec3 foot=linked && original.getValue(DoorBlock.HALF)==DoubleBlockHalf.UPPER ?
                anchor.position().subtract(up) : anchor.position();
        List<Integer> selected=new ArrayList<>();
        for (var member:members) {
            var old=DisplayCollisionUtil.captureFullNbt(member);
            var current=read(member);
            var state=next;
            if (linked) {
                boolean opposite=already && current.getValue(DoorBlock.HINGE)!=original.getValue(DoorBlock.HINGE);
                if (opposite) state=com.worldsculpt.common.DoorLayout.opposite(state);
                state=state.setValue(DoorBlock.HALF,current.getValue(DoorBlock.HALF));
                var p=state.getValue(DoorBlock.HALF)==DoubleBlockHalf.UPPER ? foot.add(up) : foot;
                if (opposite) p=p.add(offset);
                member.teleportTo(p.x,p.y,p.z);
                if (paired) member.getPersistentData().putBoolean("ws_double",true);
            }
            write(member,state);
            selected.add(member.getId());
            changes.add(new SculptHistory.EntityChange(member.getUUID(),old,DisplayCollisionUtil.captureFullNbt(member)));
            if (paired && !already) {
                var clone=DisplayCollisionUtil.captureFullNbt(member).copy();
                clone.remove("UUID");
                clone.getCompound("ForgeData").remove(DisplayCollisionUtil.TAG_BARRIER_POSITIONS);
                clone.put("block_state",NbtUtils.writeBlockState(com.worldsculpt.common.DoorLayout.opposite(state)));
                var other=new Display.BlockDisplay(EntityType.BLOCK_DISPLAY,level);
                other.load(clone);
                var p=member.position().add(offset);
                other.setPos(p.x,p.y,p.z);
                level.addFreshEntity(other);
                selected.add(other.getId());
                changes.add(new SculptHistory.EntityChange(other.getUUID(),null,DisplayCollisionUtil.captureFullNbt(other)));
            }
        }
        SculptHistory.pushEntityChanges(player,level,paired?"编辑双开门":"展示方块属性",List.of(),changes);
        if (paired && !already)
            SculptNetwork.sendToPlayer(player,S2CDisplayStatePacket.selectIds(selected.stream().mapToInt(Integer::intValue).toArray()));
        ServerEvents.syncPlayerState(player,paired?"已更新双开门":"已更新展示属性",false);
    }

    static void sampleItem(CompoundTag data, net.minecraft.world.item.ItemStack item, CompoundTag request) {
        data.remove("ws_item_boxes");
        String key = net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(item.getItem()).toString();
        if (!key.equals(request.getString("sampledItem"))) return;
        var boxes = validateItem(request.getList("itemBoxes",9));
        if (!boxes.isEmpty() || item.getItem() instanceof net.minecraft.world.item.SwordItem)
            data.put("ws_item_boxes",boxes);
    }

    static ListTag validate(ListTag boxes) {
        return boxes.size()>16 ? new ListTag() : validateItem(boxes);
    }

    static ListTag validateItem(ListTag boxes) {
        ListTag result=new ListTag();
        if (boxes.size()>com.worldsculpt.common.ItemOutline.LIMIT) return result;
        for(int i=0;i<boxes.size();i++) {
            var coords=boxes.getList(i);
            if (coords.size()!=6 || coords.getElementType()!=Tag.TAG_FLOAT) return new ListTag();
            var box=new ListTag();
            for(int j=0;j<6;j++) {
                float f=coords.getFloat(j);
                if (!Float.isFinite(f)) return new ListTag();
                float v=Math.max(-1,Math.min(1,f));
                if (j>=3 && v<=box.getFloat(j-3)) return new ListTag();
                box.add(FloatTag.valueOf(v));
            }
            result.add(box);
        }
        return result;
    }

    static void edit(ServerPlayer player,List<Display> displays,CompoundTag tag,String action) {
        var changes=new ArrayList<SculptHistory.EntityChange>();
        UUID group=UUID.randomUUID();
        for (var d:displays) {
            var old=DisplayCollisionUtil.captureFullNbt(d);
            var data=d.getPersistentData();
            switch(action) {
                case "group" -> data.putUUID("ws_group",group);
                case "ungroup" -> data.remove("ws_group");
                case "use_toggle" -> {
                    if (!(d instanceof Display.BlockDisplay) || toggle(read(d))==null) continue;
                    data.putBoolean("ws_use",!data.getBoolean("ws_use"));
                }
                case "boxes" -> {
                    ListTag boxes=validate(tag.getList("boxes",9));
                    if (boxes.isEmpty()) data.remove("ws_boxes");
                    else data.put("ws_boxes",boxes);
                }
                default -> throw new IllegalArgumentException(action);
            }
            DisplayCollisionUtil.refresh(d);
            changes.add(new SculptHistory.EntityChange(d.getUUID(),old,DisplayCollisionUtil.captureFullNbt(d)));
        }
        if (!changes.isEmpty()) SculptHistory.pushEntityChanges(player,player.serverLevel(),"编辑展示实体",List.of(),changes);
        ServerEvents.syncPlayerState(player,"已更新 "+changes.size()+" 个展示实体",changes.isEmpty());
    }

    static Vec3 pivot(List<Display> displays,CompoundTag tag) {
        if (tag.getInt("pivot")==1) return displays.get(0).position();
        if (tag.getInt("pivot")==2 && tag.contains("anchor"))
            return Vec3.atCenterOf(BlockPos.of(tag.getLong("anchor")));
        Vec3 sum=Vec3.ZERO;
        for (var d:displays) sum=sum.add(d.position());
        return sum.scale(1.0/displays.size());
    }
}
