package com.worldsculpt.server;

import com.worldsculpt.client.ItemContours;
import com.worldsculpt.common.ItemOutline;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraftforge.data.event.GatherDataEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

/** Run with the complete Forge registries. Only the empty level is stubbed. */
@Mod.EventBusSubscriber(modid="worldsculpt",bus=Mod.EventBusSubscriber.Bus.MOD)
public final class ForgeDisplayTest {
    @SubscribeEvent
    public static void roundTrip(GatherDataEvent event) throws Exception {
        var field = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
        field.setAccessible(true);
        var unsafe = (sun.misc.Unsafe)field.get(null);
        var level = (DisplayStepTest.Floor)unsafe.allocateInstance(DisplayStepTest.Floor.class);
        var entity = new Display.ItemDisplay(EntityType.ITEM_DISPLAY,level);
        checkPreviewAndCollision(level, entity);
        var stack = new ItemStack(Items.DIAMOND_SWORD);
        var saved = entity.saveWithoutId(new CompoundTag());
        saved.put("item",stack.save(new CompoundTag()));
        saved.putString("item_display","fixed");
        entity.load(saved);
        String context = entity.saveWithoutId(new CompoundTag()).getString("item_display");
        if (!ItemContours.fixed(context)) throw new AssertionError("Unknown display context: "+context);
        var request = new CompoundTag();
        request.putString("sampledItem","minecraft:diamond_sword");
        var sampled = ItemOutline.swordFallback();
        request.put("itemBoxes",sampled);
        DisplayStudio.sampleItem(entity.getPersistentData(),stack,request);
        var preview = DisplayCollisionUtil.snapshot(entity);
        if (preview.solid || preview.collision.size()!=sampled.size()) throw new AssertionError("Creation outline");
        DisplayCollisionUtil.setCollisionEnabled(entity,true);
        var reloaded = new Display.ItemDisplay(EntityType.ITEM_DISPLAY,level);
        reloaded.load(entity.saveWithoutId(new CompoundTag()));
        var active = DisplayCollisionUtil.snapshot(reloaded);
        if (!active.solid || !active.collision.equals(preview.collision) || !reloaded.getPersistentData().contains("ws_item_boxes"))
            throw new AssertionError("Reloaded sword");
        reloaded.setPos(5,4,2);
        var pivot=new net.minecraft.world.phys.Vec3(2,1,0);
        DisplayMirror.apply(reloaded,pivot,true);
        if (Math.abs(reloaded.getX()+1)>1e-6) throw new AssertionError("mirror position");
        DisplayMirror.apply(reloaded,pivot,true);
        if (Math.abs(reloaded.getX()-5)>1e-6 || DisplayMirror.vector(reloaded,new net.minecraft.world.phys.Vec3(1,0,0)).x<.99)
            throw new AssertionError("mirror twice");
        var exit=com.worldsculpt.client.SculptKeybinds.EXIT_MODE;
        if (!exit.isUnbound() || !exit.getName().equals("key.worldsculpt.exit_mode"))
            throw new AssertionError("The exit shortcut must start unassigned");
        System.out.println("Exit key passed: unassigned by default");
        System.out.println("Forge item display passed: context="+context+", collision survived save/load");
    }

    private static void checkPreviewAndCollision(DisplayStepTest.Floor level, Display fixed) throws Exception {
        // Force transformation even during headless runData and check the actual client target.
        var renderer = Class.forName("net.minecraft.client.renderer.entity.DisplayRenderer$BlockDisplayRenderer",
                false, ForgeDisplayTest.class.getClassLoader());
        if (java.util.Arrays.stream(renderer.getDeclaredMethods())
                .noneMatch(m -> m.getName().contains("worldsculpt$preview")))
            throw new AssertionError("Block display preview mixin not applied");

        var other = new Display.BlockDisplay(EntityType.BLOCK_DISPLAY, level);
        var saved = other.saveWithoutId(new CompoundTag());
        for (String mode : java.util.List.of("center", "vertical", "horizontal", "fixed")) {
            saved.putString("billboard", mode);
            other.load(saved);
            if (DisplayCollisionUtil.canEnableCollision(java.util.List.of(fixed, other)) != mode.equals("fixed")
                    || DisplayCollisionUtil.hasCollision(fixed))
                throw new AssertionError("Collision group preflight: " + mode);
        }
        DisplayCollisionUtil.setCollisionEnabled(other, true);
        if (!DisplayCollisionUtil.requiresFixed(other)
                || DisplayCollisionUtil.nextFacing("fixed", true, false) != null
                || !"fixed".equals(DisplayCollisionUtil.nextFacing("center", true, true))
                || !"center".equals(DisplayCollisionUtil.nextFacing("fixed", false, false)))
            throw new AssertionError("Billboard guard or legacy reset");
        DisplayCollisionUtil.setCollisionEnabled(other, false);
        other.getPersistentData().putUUID("ws_pair", java.util.UUID.randomUUID());
        if (!DisplayCollisionUtil.requiresFixed(other)) throw new AssertionError("Paired door guard");
        System.out.println("Client preview mixin and collision preflight passed");
    }
}
