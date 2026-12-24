package com.worldsculpt.server;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.fml.loading.FMLPaths;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;

/**
 * Persistent .wsent Display Entity Group Template storage under config/worldsculpt/entity_templates/.
 * Saves selected Display Entities (BlockDisplay / ItemDisplay / TextDisplay) with relative offsets,
 * full transforms, scales, rotations & colors so complex decorations (chandeliers, signs, carriages)
 * can be stamped anywhere with group rotation and uniform scaling!
 */
public final class EntityTemplateCodec {
    private EntityTemplateCodec() {}

    public static Path getTemplateDir() {
        return FMLPaths.CONFIGDIR.get().resolve("worldsculpt").resolve("entity_templates");
    }

    public static String sanitizeName(String raw) {
        if (raw == null) return "";
        String clean = raw.trim().replaceAll("[\\\\/:*?\"<>|]", "_");
        if (clean.endsWith(".wsent")) clean = clean.substring(0, clean.length() - 6);
        return clean.length() > 48 ? clean.substring(0, 48) : clean;
    }

    public static List<String> listTemplates() {
        Path dir = getTemplateDir();
        if (!Files.isDirectory(dir)) return List.of();
        File[] files = dir.toFile().listFiles((d, name) -> name.toLowerCase().endsWith(".wsent"));
        if (files == null || files.length == 0) return List.of();
        List<String> names = new ArrayList<>(files.length);
        for (File f : files) {
            String n = f.getName();
            names.add(n.endsWith(".wsent") ? n.substring(0, n.length() - 6) : n);
        }
        Collections.sort(names);
        return names;
    }

    public static int saveGroup(String rawName, List<Display> entities) throws IOException {
        if (entities == null || entities.isEmpty()) return 0;
        String clean = sanitizeName(rawName);
        if (clean.isEmpty()) clean = "template_" + System.currentTimeMillis();

        // Compute group anchor center (min Y, average XZ)
        double sumX = 0, sumZ = 0, minY = Double.MAX_VALUE;
        for (Display d : entities) {
            sumX += d.getX();
            sumZ += d.getZ();
            if (d.getY() < minY) minY = d.getY();
        }
        double cx = sumX / entities.size();
        double cy = minY;
        double cz = sumZ / entities.size();

        CompoundTag root = new CompoundTag();
        root.putInt("Version", 1);
        root.putString("Name", clean);
        ListTag list = new ListTag();

        for (Display disp : entities) {
            CompoundTag entry = new CompoundTag();
            entry.putDouble("rx", disp.getX() - cx);
            entry.putDouble("ry", disp.getY() - cy);
            entry.putDouble("rz", disp.getZ() - cz);
            entry.putFloat("yaw", disp.getYRot());
            entry.putFloat("pitch", disp.getXRot());

            CompoundTag entityNbt = new CompoundTag();
            disp.save(entityNbt);
            entityNbt.remove("UUID");
            entityNbt.remove("Pos");
            entry.put("Entity", entityNbt);
            list.add(entry);
        }
        root.put("Entities", list);

        Path dir = getTemplateDir();
        Files.createDirectories(dir);
        File target = dir.resolve(clean + ".wsent").toFile();
        NbtIo.writeCompressed(root, target);
        return entities.size();
    }

    public static List<Display> spawnGroup(ServerLevel level, String rawName, Vec3 targetOrigin,
                                           float groupYawDeg, float uniformScale) throws IOException {
        String clean = sanitizeName(rawName);
        if (clean.isEmpty()) return List.of();
        File file = getTemplateDir().resolve(clean + ".wsent").toFile();
        if (!file.isFile()) return List.of();

        CompoundTag root = NbtIo.readCompressed(file);
        ListTag list = root.getList("Entities", Tag.TAG_COMPOUND);
        if (list.isEmpty()) return List.of();

        double rad = Math.toRadians(groupYawDeg);
        double cos = Math.cos(rad), sin = Math.sin(rad);
        float scale = Math.max(0.1f, Math.min(8.0f, uniformScale));

        var groups=new java.util.HashMap<java.util.UUID,java.util.UUID>();
        List<Display> spawned = new ArrayList<>(list.size());
        for (int i = 0; i < list.size(); i++) {
            CompoundTag entry = list.getCompound(i);
            double rx = entry.getDouble("rx") * scale;
            double ry = entry.getDouble("ry") * scale;
            double rz = entry.getDouble("rz") * scale;

            double nx = rx * cos - rz * sin;
            double nz = rx * sin + rz * cos;

            CompoundTag entityNbt = entry.getCompound("Entity").copy();
            entityNbt.remove("UUID");

            DisplayStudio.remapIds(entityNbt,groups);
            // Scale transformation matrix if uniformScale != 1
            if (Math.abs(scale - 1.0f) > 1e-3f && entityNbt.contains("transformation", Tag.TAG_COMPOUND)) {
                CompoundTag tr = entityNbt.getCompound("transformation");
                if (tr.contains("scale", Tag.TAG_LIST)) {
                    ListTag sc = tr.getList("scale", Tag.TAG_FLOAT);
                    if (sc.size() == 3) {
                        ListTag scaled = new ListTag();
                        scaled.add(net.minecraft.nbt.FloatTag.valueOf(sc.getFloat(0) * scale));
                        scaled.add(net.minecraft.nbt.FloatTag.valueOf(sc.getFloat(1) * scale));
                        scaled.add(net.minecraft.nbt.FloatTag.valueOf(sc.getFloat(2) * scale));
                        tr.put("scale", scaled);
                    }
                }
            }

            Optional<Entity> opt = EntityType.create(entityNbt, level);
            if (opt.isPresent() && opt.get() instanceof Display disp) {
                disp.setPos(targetOrigin.x + nx, targetOrigin.y + ry, targetOrigin.z + nz);
                disp.setYRot(entry.getFloat("yaw") + groupYawDeg);
                disp.setXRot(entry.getFloat("pitch"));
                level.addFreshEntity(disp);
                spawned.add(disp);
            }
        }
        return spawned;
    }

    public static boolean deleteTemplate(String rawName) {
        String clean = sanitizeName(rawName);
        if (clean.isEmpty()) return false;
        File file = getTemplateDir().resolve(clean + ".wsent").toFile();
        return file.isFile() && file.delete();
    }
}
