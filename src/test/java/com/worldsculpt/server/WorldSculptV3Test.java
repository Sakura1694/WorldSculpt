package com.worldsculpt.server;

import com.worldsculpt.client.CuboidMeasure;
import com.worldsculpt.client.SurveyRuler;
import com.worldsculpt.client.LightSurvey;
import com.worldsculpt.client.HudFrame;
import com.worldsculpt.client.PaletteStorage;
import com.worldsculpt.client.CompassHudRenderer;
import com.worldsculpt.network.S2CSelectionAttrsPacket;
import com.worldsculpt.network.S2CSelectionAttrsPacket.AttrBlockEntry;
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
import com.worldsculpt.common.*;
import com.worldsculpt.network.S2CFillReport;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.state.properties.*;
import net.minecraft.world.level.Level;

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

    static void testProjection() {
        check(Arrays.equals(SurvivalProjectionFill.bounds(0,2,6),new int[]{0,6}),"all layers");
        check(Arrays.equals(SurvivalProjectionFill.bounds(1,2,6),new int[]{2,3}),"single layer");
        check(Arrays.equals(SurvivalProjectionFill.bounds(2,2,6),new int[]{0,3}),"through layer");
        check(Arrays.equals(SurvivalProjectionFill.bounds(1,8,6),new int[]{5,6}),"clamped top");
        check(SurvivalProjectionFill.cost(Blocks.STONE_SLAB.defaultBlockState().setValue(SlabBlock.TYPE,SlabType.DOUBLE))==2,"double slab cost");
        check(SurvivalProjectionFill.cost(Blocks.CANDLE.defaultBlockState().setValue(BlockStateProperties.CANDLES,4))==4,"candle cost");
        var owner=UUID.randomUUID();
        var dim=Level.OVERWORLD;
        var pos=BlockPos.ZERO;
        var ledger=new ProjectionLoanStorage();
        ledger.recordLoan(owner,dim,pos,"minecraft:oak_door",1,0,pos.above());
        ledger.recordLoan(owner,dim,pos.east(),"minecraft:stone_slab",2,0,null);
        check(ledger.applyRepayment(owner,"minecraft:stone_slab",1)==1,"part repayment");
        ledger=ProjectionLoanStorage.load(ledger.save(new CompoundTag()));
        check(ledger.getTotalDebt(owner)==2 && ledger.lookup(dim,pos.east()).paid()==1,"reload part payment");
        check(ledger.consumeUnpaidOnBreak(dim,pos.above()).units()==1 && !ledger.outstanding(dim,pos)
                && ledger.consumeUnpaidOnBreak(dim,pos)==null,"both halves release only once");
        check(ledger.applyRepayment(owner,"minecraft:stone_slab",2)==1 && !ledger.outstanding(dim,pos.east())
                && ledger.getTotalDebt(owner)==0,"release on payment");
        var report=new S2CFillReport(11,true,true,42,32,10,4,"完成",List.of(new S2CFillReport.Row("minecraft:stone",15,10)));
        var buf=new FriendlyByteBuf(Unpooled.buffer());
        S2CFillReport.encode(report,buf);
        check(report.equals(S2CFillReport.decode(buf)),"server report roundtrip");
        buf.release();
        System.out.println("Projection passed: layer ranges, ledger, paired blocks, repayment and report");
    }

    static void testPreview() {
        check(VoxelOutline.build(Set.of(BlockPos.ZERO,BlockPos.ZERO.east())).size()==12,"no coplanar seams");
        check(VoxelOutline.build(Set.of(BlockPos.ZERO,BlockPos.ZERO.east(),BlockPos.ZERO.south())).size()==18,"concave outline");
        var p=new GeometryParams();
        p.shapeType=GeometryParams.SHAPE_TORUS;
        for (p.axis=0;p.axis<3;p.axis++) {
            var surface=new GeometrySurface(p);
            check(!surface.faces.isEmpty() && !surface.edges.isEmpty(),"missing torus");
            double high=0,outer=0,inner=100;
            for (var f:surface.faces) {
                var v=f.a();
                double y=switch(p.axis) { case 1->v.x; case 2->v.z; default->v.y; };
                double r=Math.sqrt(v.lengthSqr()-y*y);
                check(Math.abs(Math.hypot(r-10,y)-3.35)<1e-6,"tube contour");
                outer=Math.max(outer,r); inner=Math.min(inner,r); high=Math.max(high,y);
            }
            check(high>3.34 && outer>13.34 && inner<6.66,"tube thickness and hole");
        }
        for (var dir:Direction.Plane.HORIZONTAL) {
            var sign=Blocks.OAK_DOOR.defaultBlockState().setValue(DoorBlock.FACING,dir);
            var other=DoorLayout.opposite(sign);
            check(DoorLayout.beside(other)==DoorLayout.beside(sign).getOpposite() &&
                    other.getValue(DoorBlock.HINGE)!=sign.getValue(DoorBlock.HINGE),"matching leaf");
        }
        var stack=new net.minecraft.world.item.ItemStack(Blocks.OAK_DOOR);
        stack.getOrCreateTagElement("BlockStateTag").putString("hinge","right");
        check(DisplayStudio.fromItem((net.minecraft.world.item.BlockItem)stack.getItem(),stack)
                .getValue(DoorBlock.HINGE)==DoorHingeSide.RIGHT,"held block state");
        System.out.println("Preview passed: three torus axes, held state, four door orientations");
    }

    static void surveyTools() {
        var a = new BlockPos(-3,1,4);
        var b = new BlockPos(0,5,4);
        var m = new CuboidMeasure(a,b);
        check(m.width()==4 && m.height()==5 && m.depth()==1 && m.area()==4 && m.volume()==20,"inclusive size");
        check(m.distance()==5 && m.horizontal()==3 && m.center().equals(new Vec3(-1,3.5,4.5)),"center and lengths");
        check(new CuboidMeasure(BlockPos.ZERO,new BlockPos(100000,255,100000)).volume()==100001L*100001*256,"long volume");
        for (var box : List.of(m,new CuboidMeasure(a,a),new CuboidMeasure(b,new BlockPos(5,-3,-6)))) {
            var mid = box.edgeCenters();
            check(mid.size()==12 && new HashSet<>(mid).size()==12,"12 distinct edge midpoints");
            check(mid.equals(new CuboidMeasure(box.b(),box.a()).edgeCenters()),"reverse order");
            int x=0,y=0,z=0;
            for (Vec3 p : mid) {
                Vec3 delta=p.subtract(box.center());
                double dx=Math.abs(delta.x)*2, dy=Math.abs(delta.y)*2, dz=Math.abs(delta.z)*2;
                if (dx==0 && dy==box.height() && dz==box.depth()) x++;
                if (dy==0 && dx==box.width() && dz==box.depth()) y++;
                if (dz==0 && dx==box.width() && dy==box.height()) z++;
            }
            check(x==4 && y==4 && z==4,"four true edge centers per axis");
        }
        var r=new SurveyRuler();
        check(r.press() && !r.press(),"held use");
        r.pin(a,Level.OVERWORLD);
        r.tick(Level.OVERWORLD,false);
        check(r.press() && r.measure(b).equals(m) && !r.locked(),"live ruler");
        r.pin(b,Level.OVERWORLD);
        r.pin(BlockPos.ZERO,Level.OVERWORLD);
        check(r.locked() && r.measure(null).equals(m) && r.measure(a).equals(m),"fixed independent of aim");
        r.undo();
        check(!r.locked() && r.start().equals(a),"keep first point");
        r.tick(Level.NETHER,false);
        check(r.start()==null,"dimension reset");
        check(LightSurvey.radius(200)==96 && LightSurvey.radius(0)==8 &&
                LightSurvey.height(50)==32 && LightSurvey.height(-1)==2,"light settings bounds");
        for (int h=2; h<=32; h++)
            check(LightSurvey.tilesPerTick(h)>0 && LightSurvey.tilesPerTick(h)*64*(2*h+1)<=32768,"light budget");
    }

    static void attributeTargets() {
        var entries=new ArrayList<AttrBlockEntry>();
        for(int n=0;n<80;n++) entries.add(new AttrBlockEntry("test:block_"+n,"test:block_"+n,n+1));
        ServerSculptEngine.sortAttributes(entries);
        var buf=new FriendlyByteBuf(Unpooled.buffer());
        S2CSelectionAttrsPacket.encode(new S2CSelectionAttrsPacket(entries),buf);
        var decoded=S2CSelectionAttrsPacket.decode(buf).entries;
        buf.release();
        check(decoded.size()==80 && decoded.get(0).count()==80 && decoded.get(79).count()==1,"full list round trip");
        var d=new CompoundTag();
        check(ServerSculptEngine.attributeFilter(d)==null,"no implicit all");
        d.putString("blockId","");
        check(ServerSculptEngine.attributeFilter(d).isEmpty(),"explicit all");
        d.putString("blockId","minecraft:oak_log");
        check(ServerSculptEngine.attributeFilter(d).equals(Set.of(Blocks.OAK_LOG)),"single");
        var ids=new ListTag();
        d.put("blockIds",ids);
        check(ServerSculptEngine.attributeFilter(d)==null,"empty list must not edit all");
        ids.add(net.minecraft.nbt.StringTag.valueOf("minecraft:oak_log"));
        ids.add(net.minecraft.nbt.StringTag.valueOf("minecraft:birch_log"));
        check(ServerSculptEngine.attributeFilter(d).equals(Set.of(Blocks.OAK_LOG,Blocks.BIRCH_LOG)),"two targets");
        ids.add(net.minecraft.nbt.StringTag.valueOf("missing:bad"));
        check(ServerSculptEngine.attributeFilter(d)==null,"invalid target rejects whole request");
    }

    static void testTinker() throws IllegalAccessException {
        for (Block block : List.of(Blocks.OAK_FENCE,Blocks.GLASS_PANE,Blocks.IRON_BARS,Blocks.COBBLESTONE_WALL)) {
            var initial=block.defaultBlockState().setValue(BlockStateProperties.WATERLOGGED,true);
            int combinations=block==Blocks.COBBLESTONE_WALL ? 81 : 16;
            check(BlockTinker.keys(initial).get(0).equals(BlockTinker.LINKS),"links first");
            var current=initial;
            Set<net.minecraft.world.level.block.state.BlockState> seen=new HashSet<>();
            for (int n=0;n<combinations;n++) {
                check(seen.add(current),"no two-state loop "+block);
                check(current.getValue(BlockStateProperties.WATERLOGGED),"preserves water");
                check(BlockTinker.describe(current,BlockTinker.LINKS).contains("/"+combinations),"localized combination count");
                var next=BlockTinker.cycle(current,BlockTinker.LINKS,false);
                check(BlockTinker.cycle(next,BlockTinker.LINKS,true)==current,"inverse");
                current=next;
            }
            check(current==initial,"wrap");
            for (String side:List.of("north","east","south","west")) {
                var next=BlockTinker.cycle(initial,side,false);
                check(next!=initial,"side changed");
                for (var prop:initial.getProperties()) if (!prop.getName().equals(side))
                    check(next.getValue(prop).equals(initial.getValue(prop)),"isolated property");
            }
        }
        check(BlockTinker.keys(Blocks.STONE.defaultBlockState()).isEmpty(),"stone");
        check(BlockTinker.keys(Blocks.OAK_STAIRS.defaultBlockState()).get(0).equals("facing"),"stairs");
        check(BlockTinker.keys(Blocks.OAK_LOG.defaultBlockState()).get(0).equals("axis"),"log");
        check(!BlockTinker.keys(Blocks.OAK_DOOR.defaultBlockState()).contains("half"),"door partner");
        check(!BlockTinker.keys(Blocks.CHEST.defaultBlockState()).contains("type"),"chest partner");
        var fence=Blocks.OAK_FENCE.defaultBlockState();
        check(BlockTinker.cycle(fence,"invalid",false)==fence,"unknown key");
        for (Block block : List.of(Blocks.OAK_LOG,Blocks.OAK_SLAB,Blocks.OAK_STAIRS,Blocks.STONE_BUTTON,Blocks.OAK_DOOR)) {
            var initial=block.defaultBlockState();
            for (String key:BlockTinker.keys(initial)) {
                var current=initial;
                for (int i=0;i<block.getStateDefinition().getProperty(key).getPossibleValues().size();i++)
                    current=BlockTinker.cycle(current,key,false);
                check(current==initial,"ordinary cycle "+key);
            }
        }
        int wetCount = 0;
        // Forge does not populate its live registry in the standalone JavaExec test.
        Set<Block> vanilla = new HashSet<>();
        for (var field : Blocks.class.getFields()) {
            if (Block.class.isAssignableFrom(field.getType()) && java.lang.reflect.Modifier.isStatic(field.getModifiers()))
                vanilla.add((Block) field.get(null));
        }
        for (Block block : vanilla) {
            for (var state : block.getStateDefinition().getPossibleStates()) {
                if (!state.hasProperty(BlockStateProperties.WATERLOGGED)
                        || !state.getValue(BlockStateProperties.WATERLOGGED)) continue;
                var dry = ServerStandaloneHandler.drained(state);
                check(dry == state.setValue(BlockStateProperties.WATERLOGGED, false), "drain preserves all other properties");
                check(ServerStandaloneHandler.drained(dry) == dry, "repeat drain");
                wetCount++;
            }
        }
        check(wetCount > 100, "vanilla traversal " + vanilla.size() + " blocks, " + wetCount + " wet states");
        check(ServerStandaloneHandler.drained(Blocks.WATER.defaultBlockState()).isAir(), "remove free water");
        check(ServerStandaloneHandler.drained(Blocks.BARREL.defaultBlockState()).is(Blocks.BARREL), "dry barrel");
        System.out.println("PASS drain preserves unrelated properties for " + wetCount + " wet states");
        System.out.println("PASS tinker links, inverse, waterlogging, independent sides, structures and normal properties");
    }

    static void testReplaySnapshots() {
        var snapshot = new CompoundTag();
        snapshot.putString("id", "minecraft:chest");
        var item = new CompoundTag();
        item.putIntArray("payload", new int[] { -1, 0, Integer.MAX_VALUE });
        item.putByte("Count", (byte) 17);
        snapshot.put("nested", item);
        var atDest = snapshot.copy();
        atDest.putInt("x", 500); atDest.putInt("y", 63); atDest.putInt("z", -1);
        check(SculptHistory.sameSnapshot(atDest, snapshot), "clipboard ignores top-level coordinates");
        atDest.getCompound("nested").putByte("Count", (byte) 29);
        check(!SculptHistory.sameSnapshot(atDest, snapshot), "refuse modified inventory");
        check(!SculptHistory.sameSnapshot(null, snapshot), "missing container");
        check(atDest.contains("x") && !snapshot.contains("x"), "snapshot comparison is read only");
        var air = Blocks.AIR.defaultBlockState();
        var chest = Blocks.CHEST.defaultBlockState();
        var entries = new ArrayList<SculptHistory.BlockChange>();
        Random random = new Random(20261227);
        int total = 0;
        for (int i = 0; i < SculptHistory.COMPRESS_THRESHOLD + 1; i++) {
            var p = new BlockPos(random.nextInt(9), 100, 3);
            boolean be = random.nextInt(32) == 0;
            if (be) total++;
            entries.add(new SculptHistory.BlockChange(p, air, null, be ? chest : Blocks.STONE.defaultBlockState(), be ? snapshot : null));
        }
        var first = SculptHistory.CompactBlockLog.fromList(entries);
        check(first.isCompressed(), "large record compressed");
        var both = SculptHistory.CompactBlockLog.concat(first, first);
        check(both.beChanges.size() == 2 * total, "concatenation preserves sparse snapshots");
        var blocks = both.unpack();
        for (int i = 0; i < blocks.count; i++) {
            var change = entries.get(i % entries.size());
            var be = SculptHistory.snapshotAt(both.beChanges, i);
            check((be != null) == (change.newBeNbt != null), "sparse lookup order");
            if (be != null) check(be.posLong() == blocks.posLongs[i] && be.newBeNbt().equals(snapshot), "indexed NBT");
        }
        System.out.println("PASS replay conflict snapshot and compressed overlap, seed 20261227, "
                + blocks.count + " writes, " + both.beChanges.size() + " container records");
    }

    static void testHudFrames() {
        var cfg=new PaletteStorage.StorageData();
        int checked=0;
        for (int width:new int[]{320,360,480,854,1920}) for(int height:new int[]{240,270,480,1080})
        for(int corner=0;corner<4;corner++) for(int scale=6;scale<=16;scale++)
        for(boolean minimal:new boolean[]{true,false}) for (boolean custom:new boolean[]{true,false}) {
            cfg.hudPosition=corner;
            cfg.hudScale=scale/10f;
            cfg.hudMinimal=minimal;
            cfg.hudUseCustomPos=custom;
            cfg.hudRelX=.99f;
            cfg.hudRelY=.98f;
            var r=HudFrame.fit(cfg,width,height,HudFrame.baseHeight(cfg)+15,56);
            check(r.x()>=2 && r.y()>=2 && r.x()+r.width()<=width-2 && r.y()+r.height()<=height-2,"HUD bounds");
            int[] compass=CompassHudRenderer.computeBounds(width,height,cfg);
            if (!custom) check(r.y()>=compass[1]+compass[3] || r.x()>=compass[0]+compass[2]
                    || r.x()+r.width()<=compass[0],"automatic HUD avoids compass");
            checked++;
        }
        System.out.println("PASS HUD geometry "+checked+" layouts");
    }

    public static void main(String[] args) throws Exception {
        net.minecraft.SharedConstants.tryDetectVersion();
        net.minecraft.server.Bootstrap.bootStrap();
        ProjectionSafetyTest.run();
        LargeEditResilienceTest.run();
        DynamicRedstoneTest.run();
        ThirdPartyInventoryTest.run();
        SurvivalAutoStockingTest.run();
        ServerMultiPlayerGuardTest.run();
        FollowupFeatureTest.run();
        testTinker();
        testReplaySnapshots();
        for (var mode : net.minecraft.world.level.GameType.values()) {
            check(ServerEvents.placementMode(mode) == (mode == net.minecraft.world.level.GameType.CREATIVE
                    || mode == net.minecraft.world.level.GameType.SURVIVAL), "quick build / projection mode " + mode);
        }
        System.out.println("PASS survival and creative placement only");
        testHudFrames();
        surveyTools();
        attributeTargets();
        System.out.println("4.1 survey, 12 edge centers, lighting and batch targets passed");

        check(com.worldsculpt.client.ItemContours.fixed("fixed")
                && com.worldsculpt.client.ItemContours.fixed("minecraft:fixed")
                && !com.worldsculpt.client.ItemContours.fixed("gui"),"fixed display names");
        sword();
        draft();
        testProjection();
        testPreview();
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

        // v3.1.1: Lenient projection state check (ignores door/gate open/powered, leaves distance, bed occupied, auto-connections)
        var doorClosed = Blocks.OAK_DOOR.defaultBlockState().setValue(DoorBlock.FACING, Direction.NORTH).setValue(DoorBlock.OPEN, false);
        var doorOpen = doorClosed.setValue(DoorBlock.OPEN, true).setValue(DoorBlock.POWERED, true);
        var doorWrongFacing = doorClosed.setValue(DoorBlock.FACING, Direction.SOUTH);
        check(com.worldsculpt.client.ClientProjection.statesMatch(doorClosed, doorOpen, true), "lenient door open/powered");
        check(!com.worldsculpt.client.ClientProjection.statesMatch(doorClosed, doorOpen, false), "strict door open");
        check(!com.worldsculpt.client.ClientProjection.statesMatch(doorClosed, doorWrongFacing, true), "lenient still catches wrong facing");
        var paneA = Blocks.GLASS_PANE.defaultBlockState();
        var paneB = paneA.setValue(BlockStateProperties.NORTH, true).setValue(BlockStateProperties.EAST, true);
        check(com.worldsculpt.client.ClientProjection.statesMatch(paneA, paneB, true), "lenient pane auto-connect");
        var leavesA = Blocks.OAK_LEAVES.defaultBlockState().setValue(LeavesBlock.DISTANCE, 1).setValue(LeavesBlock.PERSISTENT, false);
        var leavesB = Blocks.OAK_LEAVES.defaultBlockState().setValue(LeavesBlock.DISTANCE, 7).setValue(LeavesBlock.PERSISTENT, true);
        check(com.worldsculpt.client.ClientProjection.statesMatch(leavesA, leavesB, true), "lenient leaves distance/persistent");

        // v3.1.1: 100-step undo history + auto-compression + CompactBlockLog concat
        check(SculptHistory.MAX_HISTORY_STEPS == 100, "100-step undo cap");
        SculptHistory.CompactBlockLog logA = SculptHistory.CompactBlockLog.fromList(List.of(
                new SculptHistory.BlockChange(new BlockPos(1, 64, 1), Blocks.STONE.defaultBlockState(), null, Blocks.OAK_PLANKS.defaultBlockState(), null)));
        SculptHistory.CompactBlockLog logB = SculptHistory.CompactBlockLog.fromList(List.of(
                new SculptHistory.BlockChange(new BlockPos(2, 64, 1), Blocks.DIRT.defaultBlockState(), null, Blocks.GRASS_BLOCK.defaultBlockState(), null)));
        SculptHistory.CompactBlockLog merged = SculptHistory.CompactBlockLog.concat(logA, logB);
        SculptHistory.UnpackedBlocks unpacked = merged.unpack();
        check(merged.count == 2 && unpacked.posLongs[0] == new BlockPos(1, 64, 1).asLong()
                && unpacked.posLongs[1] == new BlockPos(2, 64, 1).asLong(), "CompactBlockLog concat");
        List<SculptHistory.BlockChange> many = new ArrayList<>();
        for (int i = 0; i < 300; i++) {
            many.add(new SculptHistory.BlockChange(new BlockPos(i, 64, 0), Blocks.STONE.defaultBlockState(), null, Blocks.OAK_PLANKS.defaultBlockState(), null));
        }
        SculptHistory.CompactBlockLog gzLog = SculptHistory.CompactBlockLog.fromList(many).maybeCompressed();
        check(gzLog.isCompressed() && gzLog.unpack().count == 300, "CompactBlockLog auto-compress roundtrip");

        // v3.1.1: 0.1 decimal mix weights
        SculptPattern decPat = SculptPattern.parse("0.1%minecraft:gold_block,99.9%minecraft:stone");
        Random rng = new Random(42L);
        int goldHits = 0;
        for (int i = 0; i < 10_000; i++) {
            if (decPat.sample(rng).is(Blocks.GOLD_BLOCK)) goldHits++;
        }
        check(goldHits > 0 && goldHits < 50, "0.1% decimal weight sampling: goldHits=" + goldHits);

        // v3.1.2: BlockItemResolver mappings, unobtainable guards, break ledger matching, and BuilderCapabilities.vanillaUndo
        check(BlockItemResolver.resolveItem(Blocks.TWISTING_VINES_PLANT) == net.minecraft.world.item.Items.TWISTING_VINES, "twisting_vines_plant");
        check(BlockItemResolver.resolveItem(Blocks.WEEPING_VINES_PLANT) == net.minecraft.world.item.Items.WEEPING_VINES, "weeping_vines_plant");
        check(BlockItemResolver.resolveItem(Blocks.KELP_PLANT) == net.minecraft.world.item.Items.KELP, "kelp_plant");
        check(BlockItemResolver.resolveItem(Blocks.CAVE_VINES_PLANT) == net.minecraft.world.item.Items.GLOW_BERRIES, "cave_vines_plant");
        check(BlockItemResolver.resolveItem(Blocks.BIG_DRIPLEAF_STEM) == net.minecraft.world.item.Items.BIG_DRIPLEAF, "big_dripleaf_stem");
        check(BlockItemResolver.resolveItem(Blocks.WALL_TORCH) == net.minecraft.world.item.Items.TORCH, "wall_torch");
        check(BlockItemResolver.resolveItem(Blocks.REDSTONE_WIRE) == net.minecraft.world.item.Items.REDSTONE, "redstone_wire");
        check(BlockItemResolver.resolveItem(Blocks.TRIPWIRE) == net.minecraft.world.item.Items.STRING, "tripwire");
        check("minecraft:twisting_vines".equals(BlockItemResolver.canonicalKey(Blocks.TWISTING_VINES_PLANT)), "canonical twisting_vines");
        check("minecraft:torch".equals(BlockItemResolver.canonicalKey(Blocks.WALL_TORCH)), "canonical wall_torch");
        check(BlockItemResolver.matchesLedgerKey(Blocks.TWISTING_VINES_PLANT, "minecraft:twisting_vines")
                && BlockItemResolver.matchesLedgerKey(Blocks.TWISTING_VINES_PLANT, "minecraft:twisting_vines_plant"), "ledger match");
        check(BlockItemResolver.resolveSurvivalItem(Blocks.BEDROCK, null) == net.minecraft.world.item.Items.AIR, "bedrock forbidden");
        check(BlockItemResolver.resolveSurvivalItem(Blocks.COMMAND_BLOCK, null) == net.minecraft.world.item.Items.AIR, "cmd forbidden");
        check(BlockItemResolver.resolveSurvivalItem(Blocks.WATER, null) == net.minecraft.world.item.Items.AIR, "water forbidden");
        check(BlockItemResolver.resolveSurvivalItem(Blocks.POTTED_POPPY, null) == net.minecraft.world.item.Items.AIR, "potted flower forbidden");
        var capsDefault = new BuilderCapabilities();
        check(capsDefault.vanillaUndo, "vanillaUndo default ON");
        var oldCaps = new BuilderCapabilities();
        oldCaps.readFromTag(new CompoundTag()); // legacy NBT without vanUndo key
        check(oldCaps.vanillaUndo, "vanillaUndo legacy NBT defaults ON");
        capsDefault.vanillaUndo = false;
        var rtCaps = new BuilderCapabilities();
        rtCaps.readFromTag(capsDefault.toTag());
        check(!rtCaps.vanillaUndo, "vanillaUndo NBT roundtrip false");

        // v3.2.0: CrossVersionCatalog Chinese dictionary, modded word-root translator, dynamic same-category candidates
        var firefly = com.worldsculpt.client.CrossVersionCatalog.describe("minecraft:firefly_bush");
        check(firefly.zhName().contains("萤火虫") && firefly.category() == com.worldsculpt.client.CrossVersionCatalog.Category.BUSH_FLORA,
                "firefly_bush zhName & category: " + firefly);
        var palePlanks = com.worldsculpt.client.CrossVersionCatalog.describe("minecraft:pale_oak_planks");
        check("苍白橡木木板".equals(palePlanks.zhName()) && palePlanks.category() == com.worldsculpt.client.CrossVersionCatalog.Category.PLANKS,
                "pale_oak_planks zhName & category");
        var plankCands = com.worldsculpt.client.CrossVersionCatalog.getCategoryCandidates("minecraft:pale_oak_planks");
        check(plankCands.size() >= 8 && plankCands.contains("minecraft:birch_planks") && plankCands.contains("minecraft:oak_planks")
                && plankCands.contains("minecraft:spruce_planks"), "all planks candidates: " + plankCands.size());
        var moddedSlab = com.worldsculpt.client.CrossVersionCatalog.describe("somemod:marble_brick_slab");
        check(moddedSlab.category() == com.worldsculpt.client.CrossVersionCatalog.Category.SLABS
                && moddedSlab.zhName().contains("台阶"), "modded slab word-root inference: " + moddedSlab);

        // v3.2.0: Material List accurate item unit cost (double slab=2, candles=count, upper door/bed head=0)
        check(com.worldsculpt.client.ClientProjection.materialUnitCost(
                Blocks.STONE_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.DOUBLE)) == 2, "double slab cost 2");
        check(com.worldsculpt.client.ClientProjection.materialUnitCost(
                Blocks.OAK_DOOR.defaultBlockState().setValue(BlockStateProperties.DOUBLE_BLOCK_HALF, net.minecraft.world.level.block.state.properties.DoubleBlockHalf.UPPER)) == 0,
                "door upper half cost 0");
        check(com.worldsculpt.client.ClientProjection.materialUnitCost(
                Blocks.OAK_DOOR.defaultBlockState().setValue(BlockStateProperties.DOUBLE_BLOCK_HALF, net.minecraft.world.level.block.state.properties.DoubleBlockHalf.LOWER)) == 1,
                "door lower half cost 1");
        check(com.worldsculpt.client.ClientProjection.materialUnitCost(
                Blocks.RED_BED.defaultBlockState().setValue(BlockStateProperties.BED_PART, net.minecraft.world.level.block.state.properties.BedPart.HEAD)) == 0,
                "bed head cost 0");
        check(com.worldsculpt.client.ClientProjection.materialUnitCost(
                Blocks.CANDLE.defaultBlockState().setValue(BlockStateProperties.CANDLES, 4)) == 4, "4 candles cost 4");

        // v3.2.0: Missing summary list includes sample local coordinates as 4th pipe field
        var missCb = new SculptClipboard(4, 2, 4, BlockPos.ZERO, 0, 0, 0);
        missCb.recordMissingBlock("minecraft:firefly_bush", 1, 0, 2);
        missCb.recordMissingBlock("minecraft:firefly_bush", 3, 1, 0);
        var summary = missCb.buildMissingSummaryList();
        check(summary.size() == 1 && summary.get(0).split("\\|", -1).length == 4
                && summary.get(0).contains("1,0,2;3,1,0"), "missing summary 4th-field coords: " + summary);

        // v3.2.0: Direction Chinese formatting
        check("北(-Z)".equals(com.worldsculpt.client.ClientState.formatDirectionCN(Direction.NORTH))
                && "上(+Y)".equals(com.worldsculpt.client.ClientState.formatDirectionCN(Direction.UP)), "direction CN labels");

        // v3.3.0: QuickBuildUtil line, plane, and Display Entity Spiral Array math
        var linePts = com.worldsculpt.common.QuickBuildUtil.computeLine(new BlockPos(0, 0, 0), new BlockPos(4, 2, 0), 128);
        check(linePts.size() == 5 && linePts.get(0).equals(new BlockPos(0, 0, 0))
                && linePts.get(linePts.size() - 1).equals(new BlockPos(4, 2, 0)), "quick line 3D: " + linePts.size());
        var planePts = com.worldsculpt.common.QuickBuildUtil.computePlane(new BlockPos(1, 5, 1), new BlockPos(4, 5, 3), 256);
        check(planePts.size() == 12 && planePts.stream().allMatch(p -> p.getY() == 5), "quick plane 4x3: " + planePts.size());
        var snapped = com.worldsculpt.common.QuickBuildUtil.computePlane(BlockPos.ZERO, new BlockPos(2,2,2), 256);
        check(snapped.size()==9 && snapped.stream().allMatch(pos -> pos.getY()==0), "flat plane at first corner");
        check(com.worldsculpt.common.QuickBuildUtil.spiralCopies(129, 2) == 0
                && com.worldsculpt.common.QuickBuildUtil.spiralCopies(128, 64) == 2
                && com.worldsculpt.common.QuickBuildUtil.spiralCopies(100, 3) == 2, "spiral count cap");
        var spiralRes = com.worldsculpt.common.QuickBuildUtil.computeDisplaySpiralStep(
                new net.minecraft.world.phys.Vec3(2.0, 0.0, 0.0),
                new net.minecraft.world.phys.Vec3(0.0, 0.0, 0.0),
                3, 12, 0, 360f, 0.5f, 0f, true, true, 15f, 0);
        // Step 3 of 12 around 360 deg = 90 deg around Y: (2,0,0) -> (0, 1.5, -2) (right-hand Y rotation)
        check(Math.abs(spiralRes.position().y - 1.5) < 1e-4
                && Math.abs(Math.hypot(spiralRes.position().x, spiralRes.position().z) - 2.0) < 1e-4,
                "display spiral orbit+rise: " + spiralRes.position());
        check(Math.abs(spiralRes.deltaRotation().lengthSquared() - 1.0f) < 1e-3, "display spiral unit quaternion");

        // v3.3.0: WeatheringUtil preserves stair properties & advances copper oxidation
        var sbStair = Blocks.STONE_BRICK_STAIRS.defaultBlockState()
                .setValue(StairBlock.FACING, Direction.EAST)
                .setValue(StairBlock.HALF, net.minecraft.world.level.block.state.properties.Half.TOP)
                .setValue(StairBlock.WATERLOGGED, true);
        var weatheredStair = com.worldsculpt.common.WeatheringUtil.weather(sbStair, new java.util.Random(42), 1.0);
        check(weatheredStair != null && weatheredStair.getBlock() != Blocks.STONE_BRICK_STAIRS
                && weatheredStair.getValue(StairBlock.FACING) == Direction.EAST
                && weatheredStair.getValue(StairBlock.HALF) == net.minecraft.world.level.block.state.properties.Half.TOP
                && weatheredStair.getValue(StairBlock.WATERLOGGED), "weathering stair preserves state: " + weatheredStair);
        var oxCopper = com.worldsculpt.common.WeatheringUtil.weather(Blocks.COPPER_BLOCK.defaultBlockState(), new java.util.Random(1), 1.0);
        check(oxCopper != null && oxCopper.getBlock() == Blocks.EXPOSED_COPPER, "copper oxidizes to exposed");
        check(com.worldsculpt.common.WeatheringUtil.weather(Blocks.AIR.defaultBlockState(), new java.util.Random(1), 1.0) == null, "air not weathered");

        // v3.3.0: Selection parity formatting & 256-block reach cap
        String parityStr = com.worldsculpt.client.ClientState.formatSelectionParity(new BlockPos(0, 0, 0), new BlockPos(4, 3, 5));
        check(parityStr.contains("5×4×6") && parityStr.contains("X奇数(有中心)·Z偶数"),
                "selection parity readout: " + parityStr);
        var caps256 = new BuilderCapabilities();
        var tag256 = new CompoundTag();
        tag256.putInt("reachDist", 256);
        caps256.readFromTag(tag256);
        check(caps256.reachDistance == 256, "reach cap 256: " + caps256.reachDistance);

        // v3.3.1: Spiral on-axis radial push (entity sitting on pivot with radOff > 0 expands outward cleanly)
        var onAxis0 = com.worldsculpt.common.QuickBuildUtil.computeDisplaySpiralStep(
                new net.minecraft.world.phys.Vec3(5.5, 64.5, 5.5),
                new net.minecraft.world.phys.Vec3(5.5, 64.5, 5.5),
                0, 8, 0, 360f, 0.25f, 2.0f, true, false, 0f, 0);
        check(Math.abs(onAxis0.position().distanceTo(new net.minecraft.world.phys.Vec3(5.5, 64.5, 5.5)) - 2.0) < 1e-4,
                "spiral on-axis radOff push: " + onAxis0.position());

        // v4.0.0: BlockAttributeLocalization Chinese dictionary, CompassHudRenderer 3 content modes & bounds, PaletteStorage defaults
        check("含水".equals(com.worldsculpt.common.BlockAttributeLocalization.translatePropName("waterlogged"))
                && "红石强度".equals(com.worldsculpt.common.BlockAttributeLocalization.translatePropName("power"))
                && "内角左".equals(com.worldsculpt.common.BlockAttributeLocalization.translatePropValue("shape", "inner_left"))
                && "双层".equals(com.worldsculpt.common.BlockAttributeLocalization.translatePropValue("type", "double"))
                && "4 (90°)".equals(com.worldsculpt.common.BlockAttributeLocalization.translatePropValue("rotation", "4")),
                "BlockAttributeLocalization translations");

        check("北(-Z)".equals(com.worldsculpt.client.CompassHudRenderer.getCardinalLabel(0, com.worldsculpt.client.CompassHudRenderer.CONTENT_BOTH))
                && "北".equals(com.worldsculpt.client.CompassHudRenderer.getCardinalLabel(0, com.worldsculpt.client.CompassHudRenderer.CONTENT_DIR_ONLY))
                && "-Z".equals(com.worldsculpt.client.CompassHudRenderer.getCardinalLabel(0, com.worldsculpt.client.CompassHudRenderer.CONTENT_XYZ_ONLY))
                && "".equals(com.worldsculpt.client.CompassHudRenderer.getCardinalLabel(1, com.worldsculpt.client.CompassHudRenderer.CONTENT_XYZ_ONLY)),
                "CompassHudRenderer 3 cardinal content modes");
        check("§b↑上(+Y)".equals(com.worldsculpt.client.CompassHudRenderer.getPitchBadge(-60f, 0))
                && "§b↑上".equals(com.worldsculpt.client.CompassHudRenderer.getPitchBadge(-60f, 1))
                && "§6↓-Y".equals(com.worldsculpt.client.CompassHudRenderer.getPitchBadge(60f, 2))
                && "".equals(com.worldsculpt.client.CompassHudRenderer.getPitchBadge(0f, 0)),
                "CompassHudRenderer pitch badges");

        var cfgDefaults = new com.worldsculpt.client.PaletteStorage.StorageData();
        check(!cfgDefaults.compassUseCustomPos && !cfgDefaults.compassMinimalLine && cfgDefaults.compassContentMode == 0
                && !cfgDefaults.hudMinimal && !cfgDefaults.attrUseCustomPos
                && Math.abs(cfgDefaults.attrAlpha - 0.86f) < 1e-4f,
                "PaletteStorage v4.0.0 defaults");
        int[] defaultCompassBounds = com.worldsculpt.client.CompassHudRenderer.computeBounds(480, 270, cfgDefaults);
        check(defaultCompassBounds[0] == (480 - com.worldsculpt.client.CompassHudRenderer.BAR_W) / 2
                && defaultCompassBounds[1] == 4
                && defaultCompassBounds[3] == com.worldsculpt.client.CompassHudRenderer.BAR_H_CARD,
                "CompassHudRenderer default centered bounds");
        cfgDefaults.compassMinimalLine = true;
        cfgDefaults.compassUseCustomPos = true;
        cfgDefaults.compassRelX = 0.25f;
        cfgDefaults.compassRelY = 0.20f;
        int[] customCompassBounds = com.worldsculpt.client.CompassHudRenderer.computeBounds(480, 270, cfgDefaults);
        check(customCompassBounds[3] == com.worldsculpt.client.CompassHudRenderer.BAR_H_LINE
                && customCompassBounds[1] == Math.round(0.20f * 270),
                "CompassHudRenderer custom line bounds");

        checkDoorPreviewAndHud();
        System.out.println("WorldSculpt v3+v4 tests passed");
    }

    private static void checkDoorPreviewAndHud() {
        for (int width : new int[]{280, 320, 360, 388, 404, 408, 480, 854}) {
            var bar = com.worldsculpt.client.HudControlLayout.fit(width, 240);
            check(bar.slots().size() == 15 && bar.top() >= 0 && bar.top()+bar.height() <= 240, "HUD bounds");
            int lastY = -1, right = 0;
            for (var slot : bar.slots()) {
                check(slot.x() >= bar.left() && slot.x()+slot.width() <= bar.left()+bar.width()
                        && slot.y()+36 <= bar.height(), "HUD clipping " + width);
                check(slot.y() > lastY || slot.x() >= right, "HUD overlap " + width);
                right = slot.x()+slot.width();
                lastY = slot.y();
            }
        }
        for (var facing : Direction.Plane.HORIZONTAL) for (var hinge : DoorHingeSide.values())
            for (var anchor : DoubleBlockHalf.values()) for (var half : DoubleBlockHalf.values()) {
                var door = Blocks.OAK_DOOR.defaultBlockState().setValue(DoorBlock.HALF, anchor)
                        .setValue(DoorBlock.FACING, facing).setValue(DoorBlock.HINGE, hinge);
                var local = DoorLayout.offset(door, half, true);
                var pose = new org.joml.Matrix4f().translation(.25f, 1.125f, -.75f)
                        .rotateY((float)Math.PI/4).scale(-2f, 3f, .5f);
                var p = pose.transformPosition(local.toVector3f());
                var side = DoorLayout.beside(door);
                int dy = (half == DoubleBlockHalf.UPPER ? 1 : 0) - (anchor == DoubleBlockHalf.UPPER ? 1 : 0);
                double dx = side.getStepX()*-2, dz = side.getStepZ()*.5;
                check(Math.abs(p.x-(.25+(dx+dz)/Math.sqrt(2))) < 1e-5
                        && Math.abs(p.z-(-.75+(dz-dx)/Math.sqrt(2))) < 1e-5
                        && Math.abs(p.y-(1.125+dy*3)) < 1e-5, "door position incl. upper-half anchor");
            }
    }
}
