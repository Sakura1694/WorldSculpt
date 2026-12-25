package com.worldsculpt.server;

import net.minecraft.nbt.*;
import net.minecraft.world.entity.Display;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.phys.Vec3;
import net.minecraft.core.registries.BuiltInRegistries;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/** Reflect group positions and each display's local transform. Block models use a mirrored state
 * and two reflections to preserve face winding. Items/text use signed scale. */
final class DisplayMirror {
    private DisplayMirror() {}

    private static Quaternionf rotation(ListTag q) {
        return q.size()==4 ? new Quaternionf(q.getFloat(0),q.getFloat(1),q.getFloat(2),q.getFloat(3)) : new Quaternionf();
    }

    static Vec3 vector(Display d, Vec3 v) {
        var tr = d.saveWithoutId(new CompoundTag()).getCompound("transformation");
        var p = new Vector3f((float)v.x,(float)v.y,(float)v.z);
        rotation(tr.getList("right_rotation",5)).transform(p);
        var scale = tr.getList("scale",5);
        if (scale.size()==3) p.mul(scale.getFloat(0),scale.getFloat(1),scale.getFloat(2));
        rotation(tr.getList("left_rotation",5)).transform(p);
        new Quaternionf().rotationYXZ((float)-Math.toRadians(d.getYRot()),(float)Math.toRadians(d.getXRot()),0).transform(p);
        return new Vec3(p);
    }

    static Vec3 center(Display d) {
        return d instanceof Display.BlockDisplay ? d.position().add(vector(d,new Vec3(.5,.5,.5))) : d.position();
    }

    private static void flip(ListTag list,int index) {
        if (list.size()>index) list.set(index,FloatTag.valueOf(-list.getFloat(index)));
    }

    static void apply(Display d, Vec3 pivot, boolean x) {
        int axis=x?0:2;
        var nbt=d.saveWithoutId(new CompoundTag());
        var tr=nbt.getCompound("transformation");
        var pos=d.position();
        flip(tr.getList("translation",5),axis);
        for (String key:new String[]{"left_rotation","right_rotation"}) {
            var q=tr.getList(key,5);
            for (int i=0;i<3;i++) if (i!=axis) flip(q,i);
        }
        var angles=nbt.getList("Rotation",5);
        flip(angles,0);
        if (!x) flip(angles,1);
        if (d instanceof Display.BlockDisplay) {
            var state=NbtUtils.readBlockState(BuiltInRegistries.BLOCK.asLookup(),nbt.getCompound("block_state"));
            nbt.put("block_state",NbtUtils.writeBlockState(state.mirror(x?Mirror.FRONT_BACK:Mirror.LEFT_RIGHT)));
            pos=pos.add(vector(d,x?new Vec3(1,0,0):new Vec3(0,0,1)));
            var boxes=nbt.getCompound("ForgeData").getList("ws_boxes",9);
            for (int i=0;i<boxes.size();i++) {
                var box=boxes.getList(i);
                if (box.size()!=6) continue;
                float lo=box.getFloat(axis);
                box.set(axis,FloatTag.valueOf(1-box.getFloat(axis+3)));
                box.set(axis+3,FloatTag.valueOf(1-lo));
            }
        } else flip(tr.getList("scale",5),axis);
        d.load(nbt);
        var result=pivot.add(pos.subtract(pivot).multiply(x?-1:1,1,x?1:-1));
        d.setPos(result.x,result.y,result.z);
    }
}
