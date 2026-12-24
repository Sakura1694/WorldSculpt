package com.worldsculpt.mixin;

import com.worldsculpt.common.DisplayIndex;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import java.util.List;

@Mixin(Entity.class)
abstract class EntityCollisionMixin {
    // Official and Forge SRG names for 1.20.1. Include each of vanilla's raised and
    // downward trial sweeps, so Forge's actual step-height attribute governs movement.
    @ModifyVariable(method = {"collideBoundingBox", "m_198894_"}, at = @At("HEAD"),
            argsOnly = true, index = 4, remap = false, require = 1, allow = 1)
    private static List<VoxelShape> worldsculpt$colliders(List<VoxelShape> original, Entity entity,
            Vec3 motion, AABB bounds, Level level, List<VoxelShape> supplied) {
        if (!(entity instanceof Player p) || p.noPhysics || p.isSpectator()) return original;
        return DisplayIndex.of(level).append(original, bounds.expandTowards(motion).inflate(1e-7));
    }
}
