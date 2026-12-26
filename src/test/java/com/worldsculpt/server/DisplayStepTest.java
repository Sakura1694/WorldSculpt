package com.worldsculpt.server;

import com.worldsculpt.common.DisplayIndex;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.border.WorldBorder;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;
import sun.misc.Unsafe;
import java.util.List;

/** Uses Forge's transformed Entity.collide. Only world queries and player input are stubbed. */
public final class DisplayStepTest {
    static final class Floor extends ServerLevel {
        private Floor() { super(null,null,null,null,null,null,null,false,0,List.of(),false,null); }
        @Override public net.minecraft.core.RegistryAccess registryAccess() {
            return net.minecraft.core.RegistryAccess.fromRegistryOfRegistries(
                    net.minecraft.core.registries.BuiltInRegistries.REGISTRY);
        }
        @Override public net.minecraft.world.flag.FeatureFlagSet enabledFeatures() {
            return net.minecraft.world.flag.FeatureFlags.DEFAULT_FLAGS;
        }
        public WorldBorder getWorldBorder() { return new WorldBorder(); }
        public List<VoxelShape> getEntityCollisions(Entity entity, AABB b) { return List.of(); }
        public Iterable<VoxelShape> getBlockCollisions(Entity entity, AABB b) { return List.of(); }
    }

    static final class Walker extends ServerPlayer {
        float height;
        boolean grounded;
        private Walker() { super(null,null,null); }
        public float getStepHeight() { return height; }
        public boolean isSpectator() { return false; }
        public boolean onGround() { return grounded; }
    }

    public static void main(String[] args) throws Exception {
        net.minecraft.SharedConstants.tryDetectVersion();
        net.minecraft.server.Bootstrap.bootStrap();
        var f=Unsafe.class.getDeclaredField("theUnsafe");
        f.setAccessible(true);
        var unsafe=(Unsafe)f.get(null);
        var floor=(Floor)unsafe.allocateInstance(Floor.class);
        var player=(Walker)unsafe.allocateInstance(Walker.class);
        var level=Entity.class.getDeclaredField("level");
        level.setAccessible(true);
        level.set(player,floor);
        var pos=Entity.class.getDeclaredField("position");
        pos.setAccessible(true);
        pos.set(player,Vec3.ZERO);
        player.setBoundingBox(new AABB(-.3,0,-.3,.3,1.8,.3));
        var collide=Entity.class.getDeclaredMethod("collide",Vec3.class);
        collide.setAccessible(true);
        var idx=DisplayIndex.of(floor);
        for (double[] test : new double[][] {
                // step, obstacle, ceiling, grounded, expected x and y
                {.6,.5,0,1,.4,.5}, {.6,1,0,1,.1,0}, {3,1,0,1,.4,1},
                {3,2.5,0,1,.4,2.5}, {3,3,0,1,.4,3}, {3,3.01,0,1,.1,0},
                {3,1,2,1,.1,0}, {3,1,0,0,.1,0}, {3,0,0,1,.4,0}
        }) {
            player.height=(float)test[0];
            player.grounded=test[3]>0;
            idx.replace(1,test[1]>0?List.of(new AABB(.4,0,-1,2,test[1],1)):List.of());
            idx.replace(2,test[2]>0?List.of(new AABB(-1,test[2],-1,2,5,1)):List.of());
            var v=(Vec3)collide.invoke(player,new Vec3(.4,0,0));
            System.out.println(java.util.Arrays.toString(test)+" -> "+v);
            if (Math.abs(v.x-test[4])>1e-5 || Math.abs(v.y-test[5])>1e-5) throw new AssertionError(v);
        }
        // Probe outside the old half-block cube. One sweep crosses the blade and one crosses empty space.
        var sword = WorldSculptV3Test.sword();
        idx.replace(3,sword);
        var tip = sword.stream().max(java.util.Comparator.comparingDouble(b->b.maxY)).orElseThrow().getCenter();
        player.grounded = false;
        for (int side : new int[]{1,-1}) {
            double x = tip.x*side;
            player.setBoundingBox(new AABB(x-.01,tip.y-.01,-.42,x+.01,tip.y+.01,-.40));
            var movement = (Vec3)collide.invoke(player,new Vec3(0,0,.8));
            double expected = side>0 ? .4-1.0/32 : .8;
            if (Math.abs(movement.z-expected)>1e-5) throw new AssertionError("sword sweep: "+movement);
            System.out.println((side>0 ? "Sword blade" : "Sword gap")+" sweep: "+movement.z);
        }

        // v3.3.0: Verify real Mixin-transformed Level.getEntityCollisions & Level.noCollision for Shift-sneaking!
        var sneakFloor = (SneakFloor) unsafe.allocateInstance(SneakFloor.class);
        DisplayIndex.of(sneakFloor).replace(99, List.of(new AABB(0, 0, 0, 2, 1, 2)));
        AABB probeOnPlatform = new AABB(0.7, 0.4, 0.7, 1.3, 2.2, 1.3);
        AABB probeOffEdge = new AABB(3.0, 0.4, 0.7, 3.6, 2.2, 1.3);
        if (sneakFloor.noCollision(player, probeOnPlatform)) {
            throw new AssertionError("Expected noCollision==false when sneaking over Display platform!");
        }
        if (!sneakFloor.noCollision(player, probeOffEdge)) {
            throw new AssertionError("Expected noCollision==true when sneaking off Display edge!");
        }
        System.out.println("Sneak Level.noCollision passed: platform=solid, edge=air");
    }

    static final class SneakFloor extends ServerLevel {
        private SneakFloor() { super(null, null, null, null, null, null, null, false, 0, List.of(), false, null); }
        @Override public net.minecraft.world.flag.FeatureFlagSet enabledFeatures() {
            return net.minecraft.world.flag.FeatureFlags.DEFAULT_FLAGS;
        }
        @Override public WorldBorder getWorldBorder() { return new WorldBorder(); }
        @Override public Iterable<VoxelShape> getBlockCollisions(Entity entity, AABB b) { return List.of(); }
        @Override public List<Entity> getEntities(Entity except, AABB box, java.util.function.Predicate<? super Entity> pred) { return List.of(); }
    }
}

