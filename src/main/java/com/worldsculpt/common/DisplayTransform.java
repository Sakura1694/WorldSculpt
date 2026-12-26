package com.worldsculpt.common;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.world.entity.Display;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/** Convert a local displacement into world space. Translation belongs to the model, not the displacement. */
public final class DisplayTransform {
    private DisplayTransform() {}

    private static Quaternionf rotation(ListTag q) {
        return q.size()==4 ? new Quaternionf(q.getFloat(0),q.getFloat(1),q.getFloat(2),q.getFloat(3)) : new Quaternionf();
    }

    public static Vec3 vector(Display d, Vec3 v) {
        var tr = d.saveWithoutId(new CompoundTag()).getCompound("transformation");
        var p = new Vector3f((float)v.x,(float)v.y,(float)v.z);
        rotation(tr.getList("right_rotation",5)).transform(p);
        var scale = tr.getList("scale",5);
        if (scale.size()==3) p.mul(scale.getFloat(0),scale.getFloat(1),scale.getFloat(2));
        rotation(tr.getList("left_rotation",5)).transform(p);
        new Quaternionf().rotationYXZ((float)-Math.toRadians(d.getYRot()),(float)Math.toRadians(d.getXRot()),0).transform(p);
        return new Vec3(p);
    }
}
