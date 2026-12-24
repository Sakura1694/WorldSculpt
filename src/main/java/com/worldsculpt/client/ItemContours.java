package com.worldsculpt.client;

import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.Minecraft;
import net.minecraft.core.Direction;
import net.minecraft.nbt.*;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Display;
import net.minecraft.world.item.*;
import org.joml.Vector3f;

/** Builder-side sampling, only when enabling collision. Custom renderers fall back to server geometry. */
public final class ItemContours {
    private ItemContours() {}

    public static CompoundTag selected(ClientState s) {
        var result=new CompoundTag();
        var mc=Minecraft.getInstance();
        for (int id:s.selectedDisplayIds) {
            if (result.size()>=64) break;
            if (!(mc.level.getEntity(id) instanceof Display.ItemDisplay d)) continue;
            try {
                var tag=new CompoundTag();
                d.saveWithoutId(tag);
                var item=ItemStack.of(tag.getCompound("item"));
                if (!"fixed".equals(tag.getString("item_display")) || item.isEmpty()) continue;
                var model=mc.getItemRenderer().getModel(item,mc.level,null,id);
                if (model.isCustomRenderer()) continue;
                var boxes=new ListTag();
                var pose=new PoseStack();
                pose.mulPose(com.mojang.math.Axis.YP.rotationDegrees(180));
                model.getTransforms().getTransform(ItemDisplayContext.FIXED).apply(false,pose);
                if (!model.isGui3d()) {
                    var sprite=model.getParticleIcon().contents();
                    for(int y=0;y<16;y+=2) {
                        int lo=16,hi=-1;
                        for(int x=0;x<16;x++) for(int row=y;row<y+2;row++) {
                            if (!sprite.isTransparent(0,(2*x+1)*sprite.width()/32,(2*row+1)*sprite.height()/32)) {
                                lo=Math.min(lo,x); hi=Math.max(hi,x);
                            }
                        }
                        if (hi<0) continue;
                        Vector3f min=new Vector3f(Float.POSITIVE_INFINITY), max=new Vector3f(Float.NEGATIVE_INFINITY);
                        for(int i:new int[]{lo,hi+1}) for(int j:new int[]{y,y+2}) {
                            var v=new Vector3f(i/16f-.5f,.5f-j/16f,0).mulPosition(pose.last().pose());
                            min.min(v); max.max(v);
                        }
                        boxes.add(box(min.x,min.y,min.z-.04f,max.x,max.y,max.z+.04f));
                    }
                } else if (!(item.getItem() instanceof BlockItem)) {
                    var min=new Vector3f(Float.POSITIVE_INFINITY);
                    var max=new Vector3f(Float.NEGATIVE_INFINITY);
                    for(int i=-1;i<6;i++) for(var quad:model.getQuads(null,i<0?null:Direction.from3DDataValue(i),RandomSource.create(42))) {
                        var a=quad.getVertices();
                        for(int j=0;j<4;j++) {
                            int k=j*(a.length/4);
                            var v=new Vector3f(Float.intBitsToFloat(a[k]),Float.intBitsToFloat(a[k+1]),
                                    Float.intBitsToFloat(a[k+2])).sub(.5f,.5f,.5f).mulPosition(pose.last().pose());
                            min.min(v); max.max(v);
                        }
                    }
                    if (min.isFinite() && max.isFinite()) boxes.add(box(min.x,min.y,min.z,max.x,max.y,max.z));
                }
                if (!boxes.isEmpty()) result.put(Integer.toString(id),boxes);
            } catch (RuntimeException | LinkageError unsupported) {
                com.worldsculpt.WorldSculptMod.LOGGER.debug("Unsupported display item model {}",id,unsupported);
            }
        }
        return result;
    }

    public static ListTag box(float... values) {
        var list=new ListTag();
        for (float v:values) list.add(FloatTag.valueOf(v));
        return list;
    }
}
