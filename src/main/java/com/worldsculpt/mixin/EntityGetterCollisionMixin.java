package com.worldsculpt.mixin;

import com.google.common.collect.ImmutableList;
import com.worldsculpt.common.DisplayIndex;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySelector;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.spongepowered.asm.mixin.Mixin;

import javax.annotation.Nullable;
import java.util.List;
import java.util.function.Predicate;

/**
 * Exposes Display Entity custom collision boxes to Level.noCollision / CollisionGetter.getCollisions
 * by overriding LevelAccessor.getEntityCollisions on concrete Level.class without interface invokespecial.
 * Fixes Shift-sneaking movement freeze on top of Display Entities, enables vanilla-accurate sneak
 * edge-protection, and keeps players crouched under low Display Entity ceilings.
 */
@Mixin(Level.class)
public abstract class EntityGetterCollisionMixin implements LevelAccessor {
    @Override
    public List<VoxelShape> getEntityCollisions(@Nullable Entity entity, AABB box) {
        Level self = (Level) (Object) this;
        List<VoxelShape> base;
        if (box.getSize() < 1.0E-7D) {
            base = List.of();
        } else {
            Predicate<Entity> pred = entity == null
                    ? EntitySelector.CAN_BE_COLLIDED_WITH
                    : EntitySelector.NO_SPECTATORS.and(entity::canCollideWith);
            List<Entity> list = self.getEntities(entity, box.inflate(1.0E-7D), pred);
            if (list.isEmpty()) {
                base = List.of();
            } else {
                ImmutableList.Builder<VoxelShape> builder = ImmutableList.builderWithExpectedSize(list.size());
                for (Entity other : list) {
                    builder.add(Shapes.create(other.getBoundingBox()));
                }
                base = builder.build();
            }
        }
        if (!(entity instanceof Player p) || p.noPhysics || p.isSpectator()) return base;
        return DisplayIndex.of(self).append(base, box.inflate(1e-7));
    }
}


