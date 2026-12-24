package com.worldsculpt.client;

import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.Minecraft;
import net.minecraft.core.Direction;
import net.minecraft.nbt.*;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Display;
import net.minecraft.world.item.*;
import org.joml.Vector3f;
import com.worldsculpt.common.ItemOutline;
import static com.worldsculpt.common.ItemOutline.box;
import net.minecraft.core.registries.BuiltInRegistries;

/** Builder-side sampling, on creation, replacement and activation. Custom renderers fall back to server geometry. */
public final class ItemContours {
    private ItemContours() {}

    public static boolean fixed(String value) {
        return "fixed".equals(value) || "minecraft:fixed".equals(value);
    }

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
                if (!fixed(tag.getString("item_display")) || item.isEmpty()) continue;
                var boxes=sample(item,id);
                if (!boxes.isEmpty()) result.put(Integer.toString(id),boxes);
            } catch (RuntimeException | LinkageError unsupported) {
                com.worldsculpt.WorldSculptMod.LOGGER.debug("Cannot inspect display {}",id,unsupported);
            }
        }
        return result;
    }

    public static void attach(CompoundTag tag, ItemStack stack) {
        if (stack.isEmpty()) return;
        tag.putString("sampledItem",BuiltInRegistries.ITEM.getKey(stack.getItem()).toString());
        tag.put("itemBoxes",sample(stack,0));
    }

    public static ListTag flat(net.minecraft.client.renderer.texture.SpriteContents sprite, org.joml.Matrix4f pose) {
        return ItemOutline.sample(sprite.width(),sprite.height(),(x,y)->!sprite.isTransparent(0,x,y),pose);
    }

    private static ListTag sample(ItemStack item,int id) {
        var mc=Minecraft.getInstance();
        var boxes=new ListTag();
        if (item.getItem() instanceof BlockItem) return boxes;
        try {
            var model=mc.getItemRenderer().getModel(item,mc.level,null,id);
            if (model.isCustomRenderer()) return boxes;
            var pose=new PoseStack();
            pose.mulPose(com.mojang.math.Axis.YP.rotationDegrees(180));
            model.getTransforms().getTransform(ItemDisplayContext.FIXED).apply(false,pose);
            if (!model.isGui3d() || item.getItem() instanceof SwordItem) {
                var sprite=model.getParticleIcon().contents();
                if (sprite.name().getPath().equals("missingno")) return boxes;
                return flat(sprite,pose.last().pose());
            } else {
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
        } catch (RuntimeException | LinkageError unsupported) {
            com.worldsculpt.WorldSculptMod.LOGGER.debug("Unsupported display item model {}",item,unsupported);
        }
        return boxes;
    }
}
