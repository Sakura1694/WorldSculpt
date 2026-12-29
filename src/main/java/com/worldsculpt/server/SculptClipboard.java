package com.worldsculpt.server;

import com.worldsculpt.common.TransformUtil;
import com.worldsculpt.network.S2CPreviewDataPacket;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.DoubleTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Pure native 3D Clipboard storing BlockStates (compact palette-indexed short[]),
 * BlockEntity NBT, and Entities.
 * - Supports bounding boxes up to 50,000,000 blocks with ~2 bytes/cell memory footprint
 * - Produces 3-tier anti-lag LOD + strided silhouette preview for multi-million block builds
 */
public final class SculptClipboard {
    public static final int PREVIEW_FULL_LIMIT = 6_000;
    public static final int PREVIEW_COLOR_LIMIT = 20_000;
    public static final int PREVIEW_SILHOUETTE_LIMIT = 12_000;
    public static final int MAX_CAPTURE_VOLUME = 50_000_000;

    public record SavedEntity(double relX, double relY, double relZ, CompoundTag nbt) {}

    public final int sizeX;
    public final int sizeY;
    public final int sizeZ;
    public final BlockPos sourceMin;
    public final int pos1RelX;
    public final int pos1RelY;
    public final int pos1RelZ;
    public final int playerRelX;
    public final int playerRelY;
    public final int playerRelZ;

    private final List<BlockState> palette = new ArrayList<>();
    private final Map<BlockState, Integer> paletteLookup = new HashMap<>();
    private short[] blocksShort;
    @Nullable private int[] blocksInt;
    private int nonAirCount = 0;

    private final Map<BlockPos, CompoundTag> blockEntities = new HashMap<>();
    private final List<SavedEntity> entities = new ArrayList<>();
    private final Map<String, Integer> overflowMobs = new java.util.TreeMap<>();
    private final Map<String, Integer> overflowOwnedMobs = new java.util.TreeMap<>();
    private int overflowPlaceableEntities = 0;
    // Only the local move operation may use these identities. Never serialize into exported files.
    private final List<java.util.UUID> moveIds = new ArrayList<>();
    private final Map<String, List<Integer>> missingBlockPositions = new LinkedHashMap<>();
    private final Map<String, String> remappedMissingBlocks = new LinkedHashMap<>();

    public SculptClipboard(int sizeX, int sizeY, int sizeZ, BlockPos sourceMin,
                           int pos1RelX, int pos1RelY, int pos1RelZ) {
        this(sizeX, sizeY, sizeZ, sourceMin, pos1RelX, pos1RelY, pos1RelZ, sizeX / 2, 0, sizeZ / 2);
    }

    public SculptClipboard(int sizeX, int sizeY, int sizeZ, BlockPos sourceMin,
                           int pos1RelX, int pos1RelY, int pos1RelZ,
                           int playerRelX, int playerRelY, int playerRelZ) {
        this.sizeX = Math.max(1, sizeX);
        this.sizeY = Math.max(1, sizeY);
        this.sizeZ = Math.max(1, sizeZ);
        long vol = (long) this.sizeX * this.sizeY * this.sizeZ;
        if (vol > MAX_CAPTURE_VOLUME || vol > Integer.MAX_VALUE - 8) {
            throw new IllegalStateException("选区/蓝图包围盒体积过大（" + this.sizeX + "×" + this.sizeY + "×" + this.sizeZ
                    + " = " + vol + " 格，上限 " + MAX_CAPTURE_VOLUME + " 格）");
        }
        this.sourceMin = sourceMin != null ? sourceMin.immutable() : BlockPos.ZERO;
        this.pos1RelX = Math.max(0, Math.min(this.sizeX - 1, pos1RelX));
        this.pos1RelY = Math.max(0, Math.min(this.sizeY - 1, pos1RelY));
        this.pos1RelZ = Math.max(0, Math.min(this.sizeZ - 1, pos1RelZ));
        this.playerRelX = playerRelX;
        this.playerRelY = playerRelY;
        this.playerRelZ = playerRelZ;

        BlockState air = Blocks.AIR.defaultBlockState();
        palette.add(air);
        paletteLookup.put(air, 0);
        // Zero-initialized by JVM => all AIR! Takes only 2 bytes/cell (4.2M cells = ~8.4 MB).
        this.blocksShort = new short[(int) vol];
    }

    /** Detach the projected blocks only. Do not share inventory NBT or spawnable entities. */
    boolean sharedBlocksOnly;
    SculptClipboard projectionCopy() {
        var copy = new SculptClipboard(sizeX, sizeY, sizeZ, BlockPos.ZERO, pos1RelX, pos1RelY, pos1RelZ);
        copy.sharedBlocksOnly=true;
        copy.palette.clear();
        copy.palette.addAll(palette);
        copy.paletteLookup.putAll(paletteLookup);
        if (blocksInt == null) System.arraycopy(blocksShort, 0, copy.blocksShort, 0, blocksShort.length);
        else {
            copy.blocksShort = null;
            copy.blocksInt = blocksInt.clone();
        }
        copy.nonAirCount = nonAirCount;
        missingBlockPositions.forEach((key, positions) ->
                copy.missingBlockPositions.put(key, new ArrayList<>(positions)));
        copy.remappedMissingBlocks.putAll(remappedMissingBlocks);
        return copy;
    }

    private int index(int dx, int dy, int dz) {
        return (dy * sizeZ + dz) * sizeX + dx;
    }

    public boolean inBounds(int dx, int dy, int dz) {
        return dx >= 0 && dx < sizeX && dy >= 0 && dy < sizeY && dz >= 0 && dz < sizeZ;
    }

    public int getNonAirCount() {
        return nonAirCount;
    }

    public long getVolume() {
        return (long) sizeX * sizeY * sizeZ;
    }

    public List<BlockState> getPaletteList() {
        return palette;
    }

    public int getRawPaletteIndex(int flatIndex) {
        return blocksInt != null ? blocksInt[flatIndex] : (blocksShort[flatIndex] & 0xFFFF);
    }

    public boolean isAirAt(int dx, int dy, int dz) {
        if (!inBounds(dx, dy, dz)) return true;
        int idx = index(dx, dy, dz);
        int pid = blocksInt != null ? blocksInt[idx] : (blocksShort[idx] & 0xFFFF);
        if (pid == 0) return true;
        return palette.get(pid).isAir();
    }

    public BlockState getBlock(int dx, int dy, int dz) {
        if (!inBounds(dx, dy, dz)) return Blocks.AIR.defaultBlockState();
        int idx = index(dx, dy, dz);
        int pid = blocksInt != null ? blocksInt[idx] : (blocksShort[idx] & 0xFFFF);
        return palette.get(pid);
    }

    public void setBlock(int dx, int dy, int dz, BlockState state) {
        if (!inBounds(dx, dy, dz)) return;
        BlockState target = state != null ? state : Blocks.AIR.defaultBlockState();
        int idx = index(dx, dy, dz);
        int oldPid = blocksInt != null ? blocksInt[idx] : (blocksShort[idx] & 0xFFFF);
        boolean wasAir = (oldPid == 0) || palette.get(oldPid).isAir();

        int newPid;
        if (target == Blocks.AIR.defaultBlockState()) {
            newPid = 0;
        } else {
            Integer existing = paletteLookup.get(target);
            if (existing != null) {
                newPid = existing;
            } else {
                newPid = palette.size();
                palette.add(target);
                paletteLookup.put(target, newPid);
                if (newPid > 65535 && blocksInt == null) {
                    int[] widened = new int[blocksShort.length];
                    for (int i = 0; i < blocksShort.length; i++) {
                        widened[i] = blocksShort[i] & 0xFFFF;
                    }
                    blocksInt = widened;
                    blocksShort = null;
                }
            }
        }

        boolean isAir = (newPid == 0) || target.isAir();
        if (wasAir && !isAir) nonAirCount++;
        else if (!wasAir && isAir) nonAirCount--;

        if (blocksInt != null) {
            blocksInt[idx] = newPid;
        } else {
            blocksShort[idx] = (short) newPid;
        }
    }

    @Nullable
    public CompoundTag getBlockEntity(int dx, int dy, int dz) {
        if (blockEntities.isEmpty()) return null;
        return blockEntities.get(new BlockPos(dx, dy, dz));
    }

    public void putBlockEntity(int dx, int dy, int dz, CompoundTag nbt) {
        if (!inBounds(dx, dy, dz) || nbt == null) return;
        CompoundTag clean = nbt.copy();
        clean.remove("x");
        clean.remove("y");
        clean.remove("z");
        blockEntities.put(new BlockPos(dx, dy, dz), clean);
    }

    boolean matchesBlockEntity(ServerLevel level, BlockPos pos, int x, int y, int z) {
        CompoundTag live = SculptHistory.captureBlockEntityNbt(level, pos);
        if (live == null) return false;
        live.remove("x");
        live.remove("y");
        live.remove("z");
        return live.equals(getBlockEntity(x, y, z));
    }

    public Map<BlockPos, CompoundTag> getBlockEntities() {
        return blockEntities;
    }

    public void addEntity(SavedEntity entity) {
        if (entity == null || !BlueprintEntities.included(entity.nbt())
                || !Double.isFinite(entity.relX()) || !Double.isFinite(entity.relY()) || !Double.isFinite(entity.relZ())
                || entity.relX() < 0 || entity.relY() < 0 || entity.relZ() < 0
                || entity.relX() >= sizeX || entity.relY() >= sizeY || entity.relZ() >= sizeZ) return;
        String id = entity.nbt().getString("id");
        boolean isPlaceable = BlueprintEntities.placeable(id);
        if (entities.size() >= 4096) {
            if (!isPlaceable) {
                overflowMobs.merge(id, 1, Integer::sum);
                if (BlueprintEntities.hasOwnerField(entity.nbt())) {
                    overflowOwnedMobs.merge(id, 1, Integer::sum);
                }
                return;
            }
            // Still retain up to 512 placeable decorations/vehicles even after 4096 mobs so they are never starved
            if (entities.size() >= 4608) {
                overflowPlaceableEntities++;
                return;
            }
        }
        CompoundTag safe = entity.nbt().copy();
        BlueprintEntities.unlink(safe);
        entities.add(new SavedEntity(entity.relX(), entity.relY(), entity.relZ(), safe));
    }

    public List<SavedEntity> getEntities() {
        return entities;
    }

    public Map<String, Integer> getOverflowMobs() {
        return overflowMobs;
    }

    public Map<String, Integer> getOverflowOwnedMobs() {
        return overflowOwnedMobs;
    }

    public int getOverflowPlaceableEntities() {
        return overflowPlaceableEntities;
    }

    public void recordMissingBlock(String rawBlockId, int dx, int dy, int dz) {
        if (rawBlockId == null || rawBlockId.isEmpty() || !inBounds(dx, dy, dz)) return;
        int idx = index(dx, dy, dz);
        missingBlockPositions.computeIfAbsent(rawBlockId, k -> new ArrayList<>()).add(idx);
        remappedMissingBlocks.putIfAbsent(rawBlockId, "");
    }

    public boolean hasMissingBlocks() {
        return !missingBlockPositions.isEmpty();
    }

    public int getMissingTypeCount() {
        return missingBlockPositions.size();
    }

    public int getTotalMissingBlockCount() {
        int sum = 0;
        for (List<Integer> list : missingBlockPositions.values()) sum += list.size();
        return sum;
    }

    public List<String> buildMissingSummaryList() {
        List<String> out = new ArrayList<>(missingBlockPositions.size());
        int strideY = Math.max(1, sizeX * sizeZ);
        for (Map.Entry<String, List<Integer>> e : missingBlockPositions.entrySet()) {
            String rep = remappedMissingBlocks.getOrDefault(e.getKey(), "");
            List<Integer> flats = e.getValue();
            StringBuilder coords = new StringBuilder();
            int cap = Math.min(64, flats.size());
            int step = cap > 0 ? Math.max(1, flats.size() / cap) : 1;
            int added = 0;
            for (int i = 0; i < flats.size() && added < cap; i += step) {
                int flat = flats.get(i);
                int dy = flat / strideY;
                int rem = flat % strideY;
                int dz = rem / Math.max(1, sizeX);
                int dx = rem % Math.max(1, sizeX);
                if (added > 0) coords.append(';');
                coords.append(dx).append(',').append(dy).append(',').append(dz);
                added++;
            }
            out.add(e.getKey() + "|" + flats.size() + "|" + rep + "|" + coords);
        }
        return out;
    }

    /**
     * Remaps one missing block ID (or "*" for all missing IDs) to {@code replacement} (or AIR when null).
     * Returns total cells updated.
     */
    private List<BlockState> priorPalette;
    private Map<BlockPos, CompoundTag> removedNbt;

    public Map<String,Long> counts() {
        long[] n=new long[palette.size()];
        for (int i=0;i<getVolume();i++) n[getRawPaletteIndex(i)]++;
        Map<String,Long> totals=new java.util.TreeMap<>();
        for (int i=1;i<n.length;i++) if (n[i]>0 && !palette.get(i).isAir())
            totals.merge(id(palette.get(i)),n[i],Long::sum);
        return totals;
    }

    private static String id(BlockState s) {
        return net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(s.getBlock()).toString();
    }

    // Stable palette indices allow simultaneous A->B / B->A swaps and a compact undo.
    boolean repaint(Map<String,BlockState> mapping) {
        var next=new ArrayList<>(palette);
        for (int i=1;i<palette.size();i++) {
            var old=palette.get(i);
            var target=mapping.get(id(old));
            if (target!=null && !target.isAir() && !old.isAir())
                next.set(i,ServerSculptEngine.copyMatchingProperties(old,target));
        }
        if (next.equals(palette)) return false;
        priorPalette=new ArrayList<>(palette);
        removedNbt=new HashMap<>();
        blockEntities.entrySet().removeIf(e->{
            var p=e.getKey();
            int i=getRawPaletteIndex(index(p.getX(),p.getY(),p.getZ()));
            if (next.get(i).getBlock()==palette.get(i).getBlock()) return false;
            removedNbt.put(p,e.getValue());
            return true;
        });
        replacePalette(next);
        return true;
    }

    private void replacePalette(List<BlockState> next) {
        palette.clear(); palette.addAll(next); paletteLookup.clear();
        for (int i=0;i<palette.size();i++) paletteLookup.putIfAbsent(palette.get(i),i);
    }

    boolean undoRepaint() {
        if (priorPalette==null) return false;
        replacePalette(priorPalette);
        blockEntities.putAll(removedNbt);
        priorPalette=null; removedNbt=null;
        return true;
    }

    public int remapMissingBlock(String targetMissingId, @Nullable BlockState replacement, @Nullable String replacementSpec) {
        if (missingBlockPositions.isEmpty()) return 0;
        priorPalette=null; removedNbt=null;
        BlockState targetState = replacement != null ? replacement : Blocks.AIR.defaultBlockState();
        String repStr = (replacement != null && !targetState.isAir() && replacementSpec != null) ? replacementSpec : "";
        int updated = 0;
        int strideY = sizeX * sizeZ;
        for (Map.Entry<String, List<Integer>> e : missingBlockPositions.entrySet()) {
            String id = e.getKey();
            if (!"*".equals(targetMissingId) && !id.equals(targetMissingId)) continue;
            for (int flat : e.getValue()) {
                int dy = flat / strideY;
                int rem = flat % strideY;
                int dz = rem / sizeX;
                int dx = rem % sizeX;
                setBlock(dx, dy, dz, targetState);
                updated++;
            }
            remappedMissingBlocks.put(id, repStr);
        }
        return updated;
    }

    public static SculptClipboard captureFromRegion(ServerLevel level, SculptRegion region, boolean copyEntities) {
        return captureFromRegion(level, region, copyEntities, null);
    }

    public static SculptClipboard captureFromRegion(ServerLevel level, SculptRegion region, boolean copyEntities,
                                                    @Nullable BlockPos playerPos) {
        BlockPos min = region.getMin();
        BlockPos max = region.getMax();
        if (min == null || max == null) {
            throw new IllegalStateException("选区尚未完成");
        }
        int sx = max.getX() - min.getX() + 1;
        int sy = max.getY() - min.getY() + 1;
        int sz = max.getZ() - min.getZ() + 1;
        long vol = (long) sx * sy * sz;
        if (vol > MAX_CAPTURE_VOLUME) {
            throw new IllegalStateException("选区包围盒体积过大（超过 " + MAX_CAPTURE_VOLUME + " 格上限）");
        }

        int p1x = 0, p1y = 0, p1z = 0;
        BlockPos p1 = region.getPos1();
        if (p1 != null) {
            p1x = Math.max(0, Math.min(sx - 1, p1.getX() - min.getX()));
            p1y = Math.max(0, Math.min(sy - 1, p1.getY() - min.getY()));
            p1z = Math.max(0, Math.min(sz - 1, p1.getZ() - min.getZ()));
        }

        int prx = playerPos != null ? (playerPos.getX() - min.getX()) : sx / 2;
        int pry = playerPos != null ? (playerPos.getY() - min.getY()) : 0;
        int prz = playerPos != null ? (playerPos.getZ() - min.getZ()) : sz / 2;

        SculptClipboard cb = new SculptClipboard(sx, sy, sz, min, p1x, p1y, p1z, prx, pry, prz);
        region.forEachBlock(MAX_CAPTURE_VOLUME, bp -> {
            int dx = bp.getX() - min.getX();
            int dy = bp.getY() - min.getY();
            int dz = bp.getZ() - min.getZ();
            BlockState st = level.getBlockState(bp);
            cb.setBlock(dx, dy, dz, st);
            if (st.hasBlockEntity()) {
                CompoundTag beNbt = SculptHistory.captureBlockEntityNbt(level, bp);
                if (beNbt != null) cb.putBlockEntity(dx, dy, dz, beNbt);
            }
        });

        if (copyEntities) {
            AABB box = new AABB(min.getX(), min.getY(), min.getZ(), max.getX() + 1.0, max.getY() + 1.0, max.getZ() + 1.0);
            for (Entity e : level.getEntities((Entity) null, box, ent -> !(ent instanceof Player))) {
                BlockPos ep = e.blockPosition();
                if (!region.contains(ep) || e.isVehicle() || e.isPassenger() || cb.entities.size() >= 4096) continue;
                CompoundTag tag = new CompoundTag();
                if (e.save(tag)) {
                    if (e instanceof net.minecraft.world.entity.decoration.HangingEntity hanging) {
                        BlockPos local = hanging.getPos().subtract(min);
                        tag.putInt("TileX", local.getX());
                        tag.putInt("TileY", local.getY());
                        tag.putInt("TileZ", local.getZ());
                    }
                    int before = cb.entities.size();
                    cb.addEntity(new SavedEntity(
                            e.getX() - min.getX(),
                            e.getY() - min.getY(),
                            e.getZ() - min.getZ(),
                            tag
                    ));
                    if (cb.entities.size() > before) cb.moveIds.add(e.getUUID());
                }
            }
        }
        return cb;
    }

    public Map<BlockPos, BlockState> extractNonAirStates() {
        Map<BlockPos, BlockState> map = new HashMap<>();
        for (int dx = 0; dx < sizeX; dx++) {
            for (int dy = 0; dy < sizeY; dy++) {
                for (int dz = 0; dz < sizeZ; dz++) {
                    BlockState st = getBlock(dx, dy, dz);
                    if (!st.isAir()) {
                        map.put(new BlockPos(dx, dy, dz), st);
                    }
                }
            }
        }
        return map;
    }

    /**
     * Pastes this clipboard into the EditBatch at targetPos using exact TransformUtil math
     * matching the client-side 3D translucent ghost preview.
     */
    public int paste(SculptHistory.EditBatch batch, ServerLevel level, BlockPos targetPos,
                     int rotYSteps, boolean flipX, boolean flipZ,
                     boolean ignoreAir, boolean copyEntities, BlockPos anchorLocal) {
        int steps = Math.floorMod(rotYSteps, 4);
        BlockPos tAnchor = TransformUtil.apply(
                anchorLocal.getX(), anchorLocal.getY(), anchorLocal.getZ(), steps, flipX, flipZ);
        int originX = targetPos.getX() - tAnchor.getX();
        int originY = targetPos.getY() - tAnchor.getY();
        int originZ = targetPos.getZ() - tAnchor.getZ();

        int placed = 0;
        for (int pass = 0; pass < 2; pass++) {
            boolean deferredPass = (pass == 1);
            for (int dy = 0; dy < sizeY; dy++) {
                for (int dz = 0; dz < sizeZ; dz++) {
                    for (int dx = 0; dx < sizeX; dx++) {
                        if (ignoreAir && isAirAt(dx, dy, dz)) continue;
                        BlockState st = getBlock(dx, dy, dz);
                        if (st == null || (ignoreAir && st.isAir())) continue;
                        if (BlueprintPlacement.isDeferredPlacement(st) != deferredPass) continue;
                        BlockPos t = TransformUtil.apply(dx, dy, dz, steps, flipX, flipZ);
                        BlockPos worldPos = new BlockPos(originX + t.getX(), originY + t.getY(), originZ + t.getZ());
                        BlockState transformedState = TransformUtil.transformBlockState(st, steps, flipX, flipZ);
                        if (transformedState == null) continue;
                        CompoundTag beNbt = getBlockEntity(dx, dy, dz);
                        if (batch.pasteBlock(worldPos, transformedState, beNbt, steps != 0 || flipX || flipZ, false)) {
                            placed++;
                        }
                    }
                }
            }
        }

        if (copyEntities && !entities.isEmpty()) {
            List<SculptHistory.EntityChange> spawned = new ArrayList<>();
            int added = pasteEntities(level, originX, originY, originZ, steps, flipX, flipZ, spawned, batch.actorId());
            batch.entityResult(added, entities.size());
            for (SculptHistory.EntityChange ec : spawned) {
                batch.addEntityChange(ec);
            }
        }
        return placed;
    }

    /**
     * Spawns saved entities at the transformed paste origin and optionally records them for Undo.
     */
    void moveEntities(ServerLevel level, int ox, int oy, int oz, int steps,
                      boolean flipX, boolean flipZ, SculptHistory.EditBatch batch) {
        for (int i = 0; i < moveIds.size(); ++i) {
            Entity live = level.getEntity(moveIds.get(i));
            if (live == null || live.isRemoved() || live.isPassenger() || live.isVehicle()
                    || live instanceof Player || live instanceof net.minecraft.world.entity.decoration.HangingEntity) continue;
            SavedEntity saved = entities.get(i);
            // A mob that walked away or a picked-up item must never be recreated.
            if (live.distanceToSqr(sourceMin.getX() + saved.relX(), sourceMin.getY() + saved.relY(),
                    sourceMin.getZ() + saved.relZ()) > 0.01) continue;
            CompoundTag before = DisplayCollisionUtil.captureFullNbt(live);
            if (before.isEmpty()) continue;
            double x = saved.relX() - .5, z = saved.relZ() - .5;
            float yaw = live.getYRot() + steps * 90f;
            for (int step = 0; step < steps; ++step) {
                double tmp = x;
                x = -z;
                z = tmp;
            }
            if (flipX) { x = -x; yaw = -yaw; }
            if (flipZ) { z = -z; yaw = 180f - yaw; }
            live.moveTo(ox + x + .5, oy + saved.relY(), oz + z + .5, yaw, live.getXRot());
            if (live instanceof net.minecraft.world.entity.Display display) DisplayCollisionUtil.refresh(display);
            batch.addEntityChange(new SculptHistory.EntityChange(live.getUUID(), before,
                    DisplayCollisionUtil.captureFullNbt(live), true));
        }
    }

    public int pasteEntities(ServerLevel level, int originX, int originY, int originZ,
                             int steps, boolean flipX, boolean flipZ,
                             @Nullable List<SculptHistory.EntityChange> outUndo) {
        return pasteEntities(level, originX, originY, originZ, steps, flipX, flipZ, outUndo, null);
    }

    public int pasteEntities(ServerLevel level, int originX, int originY, int originZ,
                             int steps, boolean flipX, boolean flipZ,
                             @Nullable List<SculptHistory.EntityChange> outUndo,
                             @Nullable java.util.UUID actorId) {
        if (entities.isEmpty()) return 0;
        int count = 0;
        for (SavedEntity se : entities) {
            if (count >= 4096) break; // safety guard against corrupted schematics with 100k items
            if (se == null || se.nbt() == null) continue;
            try {
                double rx = se.relX() - 0.5;
                double ry = se.relY();
                double rz = se.relZ() - 0.5;
                double tx, tz;
                switch (steps) {
                    case 1 -> { tx = -rz; tz = rx; }
                    case 2 -> { tx = -rx; tz = -rz; }
                    case 3 -> { tx = rz; tz = -rx; }
                    default -> { tx = rx; tz = rz; }
                }
                if (flipX) tx = -tx;
                if (flipZ) tz = -tz;

                double wx = originX + tx + 0.5;
                double wy = originY + ry;
                double wz = originZ + tz + 0.5;

                String id = se.nbt().getString("id");
                if (!BlueprintEntities.placeable(id) || !BlueprintEntities.included(se.nbt())
                        || se.nbt().contains("LootTable") || BlueprintEntities.occupied(level, id, wx, wy, wz)) continue;
                CompoundTag copyTag = se.nbt().copy();
                BlueprintEntities.unlink(copyTag);
                boolean claimedOwner = BlueprintEntities.claimOwnershipForPlayer(copyTag, actorId);
                copyTag.remove("Motion");
                if (!BlueprintEntities.anchor(copyTag, this, originX, originY, originZ, steps, flipX, flipZ)) continue;
                ListTag posList = new ListTag();
                posList.add(DoubleTag.valueOf(wx));
                posList.add(DoubleTag.valueOf(wy));
                posList.add(DoubleTag.valueOf(wz));
                copyTag.put("Pos", posList);

                Entity created = EntityType.loadEntityRecursive(copyTag, level, ent -> {
                    if (!(ent instanceof net.minecraft.world.entity.decoration.HangingEntity))
                        ent.moveTo(wx, wy, wz, BlueprintEntities.yaw(ent.getYRot(), steps, flipX, flipZ), ent.getXRot());
                    BlueprintEntities.applyClaimToLiveEntity(ent, actorId, claimedOwner);
                    return ent;
                });
                if (created instanceof net.minecraft.world.entity.decoration.HangingEntity hanging && !hanging.survives()) continue;
                if (created == null || created instanceof Player || !level.addFreshEntity(created)) continue;
                try {
                    if (outUndo != null) {
                        CompoundTag fullNbt = new CompoundTag();
                        if (!created.save(fullNbt)) { created.discard(); continue; }
                        outUndo.add(new SculptHistory.EntityChange(created.getUUID(), null, fullNbt, true));
                    }
                    count++;
                } catch (RuntimeException failure) {
                    created.discard();
                    throw failure;
                }
            } catch (RuntimeException incompatible) {
                com.worldsculpt.WorldSculptMod.LOGGER.warn("Skipped incompatible blueprint entity: {}", incompatible.toString());
            }
        }
        return count;
    }

    /**
     * Builds the 3-tier surface-culled S2CPreviewDataPacket for client Prefab-style rendering.
     * For massive builds (> 2M volume or > 20,000 exposed surface blocks), automatically builds
     * a fast strided 3D silhouette (up to 12,000 representative surface voxels) so orientation
     * and ground alignment remain immediately visible without FPS drop.
     */
    public S2CPreviewDataPacket buildPreviewPacket(int kind) {
        long totalCells = (long) sizeX * sizeY * sizeZ;
        if (sizeX > 30000 || sizeY > 30000 || sizeZ > 30000) {
            return new S2CPreviewDataPacket(kind, true, sourceMin, sizeX, sizeY, sizeZ,
                    pos1RelX, pos1RelY, pos1RelZ, playerRelX, playerRelY, playerRelZ,
                    this.nonAirCount, S2CPreviewDataPacket.DETAIL_BOX_ONLY, List.of(), new short[0]);
        }
        if (totalCells > 2_000_000L) {
            return buildStridedSilhouettePreview(kind);
        }

        Map<String, Integer> paletteMap = new LinkedHashMap<>();
        List<String> paletteList = new ArrayList<>();
        int[] dxArr = new int[PREVIEW_COLOR_LIMIT + 1];
        int[] dyArr = new int[PREVIEW_COLOR_LIMIT + 1];
        int[] dzArr = new int[PREVIEW_COLOR_LIMIT + 1];
        int[] pIdxArr = new int[PREVIEW_COLOR_LIMIT + 1];

        int countedNonAir = 0;
        int visibleCount = 0;
        boolean overflowed = false;

        for (int dx = 0; dx < sizeX; dx++) {
            for (int dy = 0; dy < sizeY; dy++) {
                for (int dz = 0; dz < sizeZ; dz++) {
                    if (isAirAt(dx, dy, dz)) continue;
                    BlockState state = getBlock(dx, dy, dz);
                    if (state.isAir()) continue;
                    countedNonAir++;
                    if (overflowed) continue;

                    if (isExposedSurface(dx, dy, dz)) {
                        if (visibleCount >= PREVIEW_COLOR_LIMIT) {
                            overflowed = true;
                            continue;
                        }
                        String stateKey = BlockStateParser.serialize(state);
                        Integer pIdx = paletteMap.get(stateKey);
                        if (pIdx == null) {
                            pIdx = paletteList.size();
                            paletteMap.put(stateKey, pIdx);
                            paletteList.add(stateKey);
                        }
                        dxArr[visibleCount] = dx;
                        dyArr[visibleCount] = dy;
                        dzArr[visibleCount] = dz;
                        pIdxArr[visibleCount] = pIdx;
                        visibleCount++;
                    }
                }
            }
        }

        if (overflowed) {
            return buildStridedSilhouettePreview(kind);
        }

        int detailLevel = visibleCount <= PREVIEW_FULL_LIMIT
                ? S2CPreviewDataPacket.DETAIL_FULL_BLOCKS
                : S2CPreviewDataPacket.DETAIL_COLOR_BOXES;

        short[] packed = new short[visibleCount * 4];
        for (int i = 0; i < visibleCount; i++) {
            packed[i * 4] = (short) dxArr[i];
            packed[i * 4 + 1] = (short) dyArr[i];
            packed[i * 4 + 2] = (short) dzArr[i];
            packed[i * 4 + 3] = (short) pIdxArr[i];
        }
        return new S2CPreviewDataPacket(kind, true, sourceMin, sizeX, sizeY, sizeZ,
                pos1RelX, pos1RelY, pos1RelZ, playerRelX, playerRelY, playerRelZ,
                countedNonAir, detailLevel, paletteList, packed);
    }

    /**
     * Strided 3D silhouette sampler for multi-million-block schematics:
     * picks up to PREVIEW_SILHOUETTE_LIMIT exposed surface blocks across the entire volume
     * in O(volume / stride^3) time (< 5 ms even on 50M-block builds).
     */
    private S2CPreviewDataPacket buildStridedSilhouettePreview(int kind) {
        long vol = getVolume();
        int stride = Math.max(2, (int) Math.ceil(Math.cbrt(Math.max(1.0, vol / 160_000.0))));
        Map<String, Integer> paletteMap = new LinkedHashMap<>();
        List<String> paletteList = new ArrayList<>();
        int[] dxArr = new int[PREVIEW_SILHOUETTE_LIMIT];
        int[] dyArr = new int[PREVIEW_SILHOUETTE_LIMIT];
        int[] dzArr = new int[PREVIEW_SILHOUETTE_LIMIT];
        int[] pIdxArr = new int[PREVIEW_SILHOUETTE_LIMIT];
        int count = 0;

        for (int s = stride; s <= stride + 6; s++) {
            count = 0;
            paletteMap.clear();
            paletteList.clear();
            boolean exceeded = false;
            outer:
            for (int dy = 0; dy < sizeY; dy += s) {
                for (int dz = 0; dz < sizeZ; dz += s) {
                    for (int dx = 0; dx < sizeX; dx += s) {
                        if (isAirAt(dx, dy, dz)) continue;
                        if (!isExposedSurface(dx, dy, dz)) continue;
                        if (count >= PREVIEW_SILHOUETTE_LIMIT) {
                            exceeded = true;
                            break outer;
                        }
                        BlockState st = getBlock(dx, dy, dz);
                        String key = BlockStateParser.serialize(st);
                        Integer pIdx = paletteMap.get(key);
                        if (pIdx == null) {
                            pIdx = paletteList.size();
                            paletteMap.put(key, pIdx);
                            paletteList.add(key);
                        }
                        dxArr[count] = dx;
                        dyArr[count] = dy;
                        dzArr[count] = dz;
                        pIdxArr[count] = pIdx;
                        count++;
                    }
                }
            }
            if (!exceeded || s == stride + 6) break;
        }

        if (count == 0) {
            return new S2CPreviewDataPacket(kind, true, sourceMin, sizeX, sizeY, sizeZ,
                    pos1RelX, pos1RelY, pos1RelZ, playerRelX, playerRelY, playerRelZ,
                    this.nonAirCount, S2CPreviewDataPacket.DETAIL_BOX_ONLY, List.of(), new short[0]);
        }
        short[] packed = new short[count * 4];
        for (int i = 0; i < count; i++) {
            packed[i * 4] = (short) dxArr[i];
            packed[i * 4 + 1] = (short) dyArr[i];
            packed[i * 4 + 2] = (short) dzArr[i];
            packed[i * 4 + 3] = (short) pIdxArr[i];
        }
        return new S2CPreviewDataPacket(kind, true, sourceMin, sizeX, sizeY, sizeZ,
                pos1RelX, pos1RelY, pos1RelZ, playerRelX, playerRelY, playerRelZ,
                this.nonAirCount, S2CPreviewDataPacket.DETAIL_COLOR_BOXES, paletteList, packed);
    }

    private boolean isExposedSurface(int dx, int dy, int dz) {
        if (dx == 0 || dx == sizeX - 1 || dy == 0 || dy == sizeY - 1 || dz == 0 || dz == sizeZ - 1) return true;
        return isTransparentOrAir(dx + 1, dy, dz) || isTransparentOrAir(dx - 1, dy, dz)
                || isTransparentOrAir(dx, dy + 1, dz) || isTransparentOrAir(dx, dy - 1, dz)
                || isTransparentOrAir(dx, dy, dz + 1) || isTransparentOrAir(dx, dy, dz - 1);
    }

    private boolean isTransparentOrAir(int dx, int dy, int dz) {
        if (isAirAt(dx, dy, dz)) return true;
        BlockState st = getBlock(dx, dy, dz);
        return st.isAir() || !st.canOcclude();
    }
}
