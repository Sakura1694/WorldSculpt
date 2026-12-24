package com.worldsculpt.server;

import com.worldsculpt.common.BrushShape;
import com.worldsculpt.common.DisplayCollisionPhysics;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.world.phys.Vec3;
import com.worldsculpt.common.DisplayIndex;
import com.worldsculpt.network.S2CDisplayStatePacket;
import com.worldsculpt.network.C2SActionPacket;
import io.netty.buffer.Unpooled;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.FloatTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.phys.AABB;
import java.util.*;

public final class WorldSculptV3Test {
    static void check(boolean ok, String label) {
        if (!ok) throw new AssertionError(label);
    }

    static List<AABB> sword() throws Exception {
        var stack = new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.DIAMOND_SWORD);
        var nbt = new CompoundTag();
        nbt.put("item",stack.save(new CompoundTag()));
        nbt.putString("item_display","fixed");
        var data = new CompoundTag();
        var legacy = DisplayCollisionPhysics.build(nbt,data,Vec3.ZERO,0,0);
        check(legacy.size()>8 && legacy.stream().allMatch(b->b.getZsize()<.1),"legacy sword fallback");
        try (var stream = WorldSculptV3Test.class.getResourceAsStream("/assets/minecraft/textures/item/diamond_sword.png")) {
            check(stream!=null,"missing Minecraft diamond sword texture");
            var image = com.mojang.blaze3d.platform.NativeImage.read(stream);
            var frames = new net.minecraft.client.resources.metadata.animation.FrameSize(image.getWidth(),image.getHeight());
            try (var sprite = new net.minecraft.client.renderer.texture.SpriteContents(
                    new net.minecraft.resources.ResourceLocation("minecraft","item/diamond_sword"),frames,image,
                    net.minecraft.client.resources.metadata.animation.AnimationMetadataSection.EMPTY)) {
                var fixed = new org.joml.Matrix4f().rotateY((float)Math.PI).rotateY((float)Math.PI);
                var sampled = com.worldsculpt.client.ItemContours.flat(sprite,fixed);
                var request = new CompoundTag();
                request.putString("op","spawn_item");
                request.putString("sampledItem","minecraft:diamond_sword");
                request.put("itemBoxes",sampled);
                var buf = new FriendlyByteBuf(Unpooled.buffer());
                C2SActionPacket.encode(new C2SActionPacket(C2SActionPacket.ActionType.DISPLAY_ENTITY_OP,request),buf);
                DisplayStudio.sampleItem(data,stack,C2SActionPacket.decode(buf).data);
                check(data.contains("ws_item_boxes"),"matched item stores automatic outline");
                var boxes = DisplayCollisionPhysics.build(nbt,data,Vec3.ZERO,0,0);
                check(boxes.size()==sampled.size() && boxes.size()>8 && boxes.stream().allMatch(b->b.getZsize()<.07),"thin sword");
                S2CDisplayStatePacket.encode(S2CDisplayStatePacket.snapshot(3,boxes,null,false),buf);
                var received = S2CDisplayStatePacket.decode(buf).collision;
                buf.release();
                check(boxes.equals(received),"sword snapshot");
                var idx = new DisplayIndex();
                idx.replace(3,received);
                int solid=0, clear=0, extra=0;
                for (int y=0;y<16;y++) for (int x=0;x<16;x++) {
                    var p = new Vec3((x+.5)/16-.5,.5-(y+.5)/16,0);
                    boolean hit = !idx.append(List.of(),new AABB(p,p).inflate(.001)).isEmpty();
                    if (!sprite.isTransparent(0,x,y)) {
                        solid++;
                        check(hit,"blade missed at "+x+","+y);
                    } else if (!hit) clear++;
                    else extra++;
                }
                check(clear>150 && solid>20 && extra==0,"empty space around blade");
                System.out.println("Diamond sword: "+boxes.size()+" spans, "+solid+" opaque pixels hit, "+clear+" clear, "+extra+" extra");
                data.put("ws_boxes",new ListTag());
                data.getList("ws_boxes",9).add(com.worldsculpt.common.ItemOutline.box(0,0,0,1,1,1));
                check(DisplayCollisionPhysics.build(nbt,data,Vec3.ZERO,0,0).size()==1,"manual overrides sampling");
                DisplayStudio.sampleItem(data,new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.APPLE),request);
                check(!data.contains("ws_item_boxes"),"stale item discarded");
                return received;
            }
        }
    }

    static void draft() {
        var draft = new com.worldsculpt.client.RichTextDraft();
        draft.edit("青山绿水");
        draft.apply(2,1,s->s.withColor(0xff0000));
        draft.toggle(1,2,0);
        draft.edit("看青山绿水");
        var result = draft.preview();
        var styles = new ArrayList<net.minecraft.network.chat.Style>();
        result.visit((style,str)->{
            for (int i=0;i<str.length();i++) styles.add(style);
            return Optional.empty();
        },net.minecraft.network.chat.Style.EMPTY);
        check(styles.get(2).isBold() && styles.get(2).getColor().getValue()==0xff0000 && !styles.get(1).isBold(),"single character");
        draft.load(result);
        draft.gradient(0,0,true,0);
        check(draft.preview().getString().equals("看青山绿水"),"rich text roundtrip");
        draft.edit("&a石\\n&l木");
        check(draft.preview().getString().equals("石\n木"),"legacy formatting codes");
    }

    public static void main(String[] args) throws Exception {
        net.minecraft.SharedConstants.tryDetectVersion();
        net.minecraft.server.Bootstrap.bootStrap();

        check(com.worldsculpt.client.ItemContours.fixed("fixed")
                && com.worldsculpt.client.ItemContours.fixed("minecraft:fixed")
                && !com.worldsculpt.client.ItemContours.fixed("gui"),"fixed display names");
        sword();
        draft();
        var index=new DisplayIndex();
        var wide=new AABB(-32,0,-4,40,2,5);
        var edge=new AABB(38,1,0,42,4,2);
        index.replace(5,List.of(wide));
        check(index.append(List.of(),edge).size()==1,"large cross-chunk display");
        check(index.append(List.of(),wide).size()==1,"deduplicate");
        index.replace(5,List.of());
        check(index.append(List.of(),edge).isEmpty(),"disabled collision");

        var group=UUID.randomUUID();
        UUID pair=UUID.randomUUID();
        index.link(1,group,pair);
        index.link(2,group,pair);
        check(index.members(group).equals(Set.of(1,2)),"group");
        index.link(2,null,pair);
        check(index.members(group).equals(Set.of(1)) && index.members(pair).size()==2,"ungroup keeps paired door");
        var copy=new CompoundTag();
        var meta=new CompoundTag();
        meta.putUUID("ws_group",group);
        meta.putUUID("ws_pair",pair);
        copy.put("ForgeData",meta);
        var upper=copy.copy();
        Map<UUID,UUID> ids=new HashMap<>();
        DisplayStudio.remapIds(copy,ids);
        DisplayStudio.remapIds(upper,ids);
        check(upper.equals(copy) && !group.equals(meta.getUUID("ws_group")),"independent group copy");

        var tag=new CompoundTag();
        tag.put("block_state",NbtUtils.writeBlockState(Blocks.STONE_SLAB.defaultBlockState()));
        var origin=new Vec3(20000001.25,70,0);
        var slab=DisplayCollisionPhysics.build(tag,new CompoundTag(),origin,0,0);
        check(slab.size()==1 && slab.get(0).minX==origin.x && slab.get(0).maxY==70.5,"slab and far coordinates");
        tag.put("block_state",NbtUtils.writeBlockState(Blocks.STONE_STAIRS.defaultBlockState()));
        check(DisplayCollisionPhysics.build(tag,new CompoundTag(),origin,0,0).size()>=2,"stair shape");
        tag.put("block_state",NbtUtils.writeBlockState(Blocks.RED_BED.defaultBlockState()));
        check(DisplayCollisionPhysics.build(tag,new CompoundTag(),Vec3.ZERO,0,0).stream()
                .anyMatch(b->b.minZ<0 || b.maxZ>1 || b.minX<0 || b.maxX>1),"double bed");
        tag.put("block_state",NbtUtils.writeBlockState(Blocks.OAK_DOOR.defaultBlockState()));
        var door=DisplayCollisionPhysics.build(tag,new CompoundTag(),Vec3.ZERO,0,0).get(0);
        var turned=DisplayCollisionPhysics.build(tag,new CompoundTag(),Vec3.ZERO,90,0).get(0);
        check(Math.abs(door.getXsize()-turned.getZsize())<1e-5,"entity yaw");
        tag.put("block_state",NbtUtils.writeBlockState(Blocks.OAK_DOOR.defaultBlockState().setValue(BlockStateProperties.OPEN,true)));
        check(!DisplayCollisionPhysics.build(tag,new CompoundTag(),Vec3.ZERO,0,0).get(0).equals(door),"open door");

        var buf=new FriendlyByteBuf(Unpooled.buffer());
        S2CDisplayStatePacket.encode(S2CDisplayStatePacket.snapshot(5,List.of(wide),group,true),buf);
        var decoded=S2CDisplayStatePacket.decode(buf);
        check(decoded.solid && decoded.interactive && group.equals(decoded.group) && decoded.collision.equals(List.of(wide)),"packet roundtrip");
        buf.release();
        var boxes=new ListTag();
        var box=new ListTag();
        for (float f:new float[]{-2,0,0,1,1,1}) box.add(FloatTag.valueOf(f));
        boxes.add(box);
        check(DisplayStudio.validate(boxes).getList(0).getFloat(0)==-1,"clamp bounds");
        box.set(0,FloatTag.valueOf(Float.NaN));
        check(DisplayStudio.validate(boxes).isEmpty(),"NaN rejected");
        check(DisplayStudio.connected(Blocks.GLASS_PANE.defaultBlockState()).getValue(BlockStateProperties.WEST),"pane");

        var masks=new HashSet<Set<Integer>>();
        for(int mode=0;mode<BrushShape.NAMES.length;mode++) {
            var brush=new BrushShape(mode,-22,165,16);
            var points=new HashSet<Integer>();
            for(int i=-17;i<=17;i++) for(int j=-17;j<=17;j++) if (brush.contains(i,0,j)) {
                check(Math.abs(i)<=16 && Math.abs(j)<=16,"radius");
                points.add(100*i+j);
            }
            check(points.size()>10 && masks.add(points),"distinct mask "+mode);
        }
        check(BrushShape.density(1)==.005 && BrushShape.density(9)==.55 && BrushShape.density(10)==.75,"scatter");

        var cb=new SculptClipboard(3,1,1, BlockPos.ZERO,0,0,0);
        var stairs=Blocks.OAK_STAIRS.defaultBlockState().setValue(BlockStateProperties.HORIZONTAL_FACING,Direction.EAST)
                .setValue(BlockStateProperties.WATERLOGGED,true);
        cb.setBlock(0,0,0,stairs);
        cb.setBlock(1,0,0,Blocks.CHEST.defaultBlockState());
        cb.putBlockEntity(1,0,0,new CompoundTag());
        cb.setBlock(2,0,0,Blocks.SPRUCE_STAIRS.defaultBlockState());
        check(cb.repaint(Map.of("minecraft:oak_stairs",Blocks.SPRUCE_STAIRS.defaultBlockState(),
                "minecraft:spruce_stairs",Blocks.OAK_STAIRS.defaultBlockState(),
                "minecraft:chest",Blocks.STONE.defaultBlockState())),"repaint");
        var result=cb.getBlock(0,0,0);
        check(result.is(Blocks.SPRUCE_STAIRS) && result.getValue(BlockStateProperties.WATERLOGGED)
                && result.getValue(BlockStateProperties.HORIZONTAL_FACING)==Direction.EAST,"state");
        check(cb.getBlock(2,0,0).is(Blocks.OAK_STAIRS) && cb.counts().size()==3,"simultaneous swap");
        check(cb.getBlockEntity(1,0,0)==null,"clear incompatible NBT");
        check(cb.undoRepaint() && cb.getBlock(0,0,0)==stairs && cb.getBlockEntity(1,0,0)!=null,"undo");
        System.out.println("WorldSculpt v3 tests passed");
    }
}
