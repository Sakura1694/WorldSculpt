package com.worldsculpt.server;

import com.worldsculpt.common.TransformUtil;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.phys.AABB;

import java.util.List;
import java.util.Objects;
import java.util.Set;

/** Copy decorations, vehicles, and (in Creative paste) non-boss mobs with automatic pet ownership claim. */
final class BlueprintEntities {
    private BlueprintEntities() {}
    private static final Set<String> PLACEABLE = Set.of("armor_stand", "painting", "item_frame", "glow_item_frame",
            "minecart", "chest_minecart", "hopper_minecart", "furnace_minecart", "boat", "chest_boat",
            "block_display", "item_display", "text_display");

    static boolean placeable(String id) {
        return id.startsWith("minecraft:") && PLACEABLE.contains(id.substring(10));
    }

    static boolean hasOwnerField(@javax.annotation.Nullable CompoundTag nbt) {
        return nbt != null && (nbt.contains("Owner") || nbt.contains("OwnerUUID")
                || nbt.contains("OwnerUUIDMost") || nbt.contains("OwnerUUIDLeast"));
    }

    /**
     * Automatically rewrites existing pet/mount ownership fields to {@code newOwnerId} on import/spawn,
     * so imported tamed wolves/cats/parrots/horses/modded pets belong to the pasting player instead of "???".
     * Wild entities without any owner field are NEVER modified (never falsely tamed).
     */
    static boolean claimOwnershipForPlayer(@javax.annotation.Nullable CompoundTag nbt,
                                           @javax.annotation.Nullable java.util.UUID newOwnerId) {
        if (nbt == null || newOwnerId == null || !hasOwnerField(nbt)) return false;
        boolean hadStringUuid = nbt.contains("OwnerUUID", Tag.TAG_STRING);
        nbt.remove("OwnerUUIDMost");
        nbt.remove("OwnerUUIDLeast");
        nbt.putUUID("Owner", newOwnerId);
        if (hadStringUuid) {
            nbt.putString("OwnerUUID", newOwnerId.toString());
        }
        return true;
    }

    static void applyClaimToLiveEntity(@javax.annotation.Nullable Entity entity,
                                         @javax.annotation.Nullable java.util.UUID newOwnerId,
                                         boolean hadOwner) {
        if (entity == null || newOwnerId == null || !hadOwner) return;
        if (entity instanceof net.minecraft.world.entity.TamableAnimal tame) {
            tame.setOwnerUUID(newOwnerId);
            tame.setTame(true);
        } else if (entity instanceof net.minecraft.world.entity.animal.horse.AbstractHorse horse) {
            horse.setOwnerUUID(newOwnerId);
            horse.setTamed(true);
        }
    }

    private static final Set<String> BOSS_MOBS = Set.of(
            "minecraft:ender_dragon", "minecraft:wither", "minecraft:warden", "minecraft:elder_guardian");

    static boolean isNonBossMob(String id) {
        if (id == null || id.isEmpty() || BOSS_MOBS.contains(id) || placeable(id)) return false;
        ResourceLocation key = ResourceLocation.tryParse(id);
        return key != null && BuiltInRegistries.ENTITY_TYPE.getOptional(key)
                .filter(type -> type.getCategory() != MobCategory.MISC).isPresent();
    }

    /**
     * Creative-mode player paste may spawn decorations, vehicles, and non-boss living mobs
     * (so tamed pets are actually imported and claimed for the pasting player).
     */
    static boolean canPasteInCreative(CompoundTag nbt) {
        if (!included(nbt)) return false;
        String id = nbt.getString("id");
        return placeable(id) || isNonBossMob(id);
    }

    static boolean included(CompoundTag nbt) {
        if (nbt == null || nbt.contains("Passengers") || nbt.contains("Leash") || nbt.contains("RootVehicle")) return false;
        String id = nbt.getString("id");
        if (placeable(id)) return true;
        ResourceLocation key = ResourceLocation.tryParse(id);
        return key != null && BuiltInRegistries.ENTITY_TYPE.getOptional(key)
                .filter(type -> type.getCategory() != MobCategory.MISC).isPresent();
    }

    static void unlink(CompoundTag tag) {
        for (String key : List.of("UUID", "UUIDMost", "UUIDLeast", "LoveCause", "AngryAt", "HurtBy", "Brain"))
            tag.remove(key);
    }

    static float yaw(float original, int steps, boolean flipX, boolean flipZ) {
        float yaw = original + steps * 90f;
        if (flipX) yaw = -yaw;
        if (flipZ) yaw = 180f - yaw;
        return net.minecraft.util.Mth.wrapDegrees(yaw);
    }

    static boolean anchor(CompoundTag tag, SculptClipboard cb, int ox, int oy, int oz, int steps,
                          boolean flipX, boolean flipZ) {
        String id = tag.getString("id");
        boolean painting = id.equals("minecraft:painting");
        if (!painting && !id.equals("minecraft:item_frame") && !id.equals("minecraft:glow_item_frame")) return true;
        String key = painting ? "facing" : "Facing";
        if (!tag.contains(key,Tag.TAG_ANY_NUMERIC) || !tag.contains("TileX") || !tag.contains("TileY") || !tag.contains("TileZ"))
            return false;
        int x = tag.getInt("TileX"), y = tag.getInt("TileY"), z = tag.getInt("TileZ");
        if (!cb.inBounds(x,y,z)) return false;
        var at = TransformUtil.apply(x,y,z,steps,flipX,flipZ).offset(ox,oy,oz);
        tag.putInt("TileX", at.getX()); tag.putInt("TileY", at.getY()); tag.putInt("TileZ", at.getZ());
        Direction facing = painting ? Direction.from2DDataValue(tag.getByte(key)) : Direction.from3DDataValue(tag.getByte(key));
        if (facing.getAxis().isHorizontal()) {
            facing = TransformUtil.toMcRotation(steps).rotate(facing);
            if (flipX && facing.getAxis() == Direction.Axis.X || flipZ && facing.getAxis() == Direction.Axis.Z)
                facing = facing.getOpposite();
            tag.putByte(key, (byte) (painting ? facing.get2DDataValue() : facing.get3DDataValue()));
        }
        if (!painting && flipX != flipZ) tag.putByte("ItemRotation", (byte) Math.floorMod(-tag.getByte("ItemRotation"), 8));
        return true;
    }

    static boolean occupied(ServerLevel level, String id, double x, double y, double z) {
        BlockPos p = BlockPos.containing(x,y,z);
        if (!level.isInWorldBounds(p) || !level.getWorldBorder().isWithinBounds(p) || !level.isLoaded(p)) return true;
        var box = new AABB(x-.15,y-.15,z-.15,x+.15,y+.15,z+.15);
        return !level.getEntities((Entity) null, box, e -> !e.isRemoved() &&
                BuiltInRegistries.ENTITY_TYPE.getKey(e.getType()).toString().equals(id)
                && e.distanceToSqr(x,y,z) < .0225).isEmpty();
    }

    private static final List<String> ENTITY_GUARD_KEYS = List.of(
            "id", "Items", "Item", "item", "ArmorItems", "HandItems", "Inventory",
            "SaddleItem", "Saddle", "ArmorItem", "DecorItem", "ChestedHorse",
            "CustomName", "Owner", "OwnerUUID", "Tame", "CollarColor",
            "Offers", "Xp", "Leash", "ForgeCaps", "ForgeData"
    );

    static boolean isEntityStateModified(CompoundTag expected, CompoundTag live) {
        for (String key : ENTITY_GUARD_KEYS) {
            if (!Objects.equals(live.get(key), expected.get(key))) {
                return true;
            }
        }
        return false;
    }

    static void checkReplay(ServerLevel level, List<SculptHistory.EntityChange> changes, boolean redo) {
        for (var change : changes) {
            if (!change.blueprint()) continue;
            Entity current = level.getEntity(change.uuid());
            boolean move = change.oldNbt() != null;
            var expected = move && redo ? change.oldNbt() : change.newNbt();
            if (expected == null) continue;
            String expectedId = expected.getString("id");
            boolean stationary = placeable(expectedId);
            var pos = expected.getList("Pos", Tag.TAG_DOUBLE);
            double x = pos.getDouble(0), y = pos.getDouble(1), z = pos.getDouble(2);
            if (redo && !move) {
                if (current != null || occupied(level, expectedId, x, y, z))
                    throw new IllegalStateException("实体位置已占用，已停止重做");
            } else {
                var live = new CompoundTag();
                if (current == null || current.isRemoved() || !current.save(live))
                    throw new IllegalStateException(stationary ? "实体已移动或丢失，已停止撤销" : "蓝图生物已消失或离开加载区，无法安全撤销");
                if (current.isPassenger() || current.isVehicle())
                    throw new IllegalStateException("实体正在骑乘或承载其他实体，无法安全撤销");
                if (stationary && current.distanceToSqr(x, y, z) > .0225)
                    throw new IllegalStateException("实体已移动，已停止撤销");
                if (!stationary && current.distanceToSqr(x, y, z) > 16.0)
                    throw new IllegalStateException("蓝图生物已远离原位，无法安全撤销");
                // Moving a live entity never restores its old inventory or replaces it.
                if (move) continue;
                if (isEntityStateModified(expected, live))
                    throw new IllegalStateException("实体物品或生物状态已被修改，已停止撤销以防丢失");
            }
        }
    }
}
