package com.worldsculpt.server;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.SectionPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Clearable;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;

import javax.annotation.Nullable;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Unified pure-native Undo & Redo history manager + atomic EditBatch.
 * Handles large region/brush/blueprint edits, single-block symmetry/builder ops,
 * live biome edits, AND Display Entity creation/modify/delete + linked barrier collisions!
 */
public final class SculptHistory {
    public static final int MAX_CHANGED_BLOCKS = 1_500_000;
    public static final int MAX_HISTORY_STEPS = 30;

    public static final class BlockChange {
        public final BlockPos pos;
        public final BlockState oldState;
        @Nullable public final CompoundTag oldBeNbt;
        public BlockState newState;
        @Nullable public CompoundTag newBeNbt;

        public BlockChange(BlockPos pos, BlockState oldState, @Nullable CompoundTag oldBeNbt,
                           BlockState newState, @Nullable CompoundTag newBeNbt) {
            this.pos = pos.immutable();
            this.oldState = oldState;
            this.oldBeNbt = oldBeNbt;
            this.newState = newState;
            this.newBeNbt = newBeNbt;
        }
    }

    public record BiomeChange(int quartX, int quartY, int quartZ, Holder<Biome> oldBiome, Holder<Biome> newBiome) {}

    /**
     * Atomic entity snapshot for Display Entity Undo/Redo:
     * - oldNbt == null -> entity was newly spawned (undo discards, redo respawns)
     * - newNbt == null -> entity was deleted (undo respawns, redo discards)
     * - both non-null  -> entity was modified in-place (undo loads oldNbt, redo loads newNbt)
     */
    public record EntityChange(UUID uuid, @Nullable CompoundTag oldNbt, @Nullable CompoundTag newNbt) {}

    public static final class EditRecord {
        public final ResourceKey<Level> dimension;
        public final String label;
        public final List<BlockChange> blocks;
        public final List<BiomeChange> biomes;
        public final List<EntityChange> entities;

        public EditRecord(ResourceKey<Level> dimension, String label, List<BlockChange> blocks, List<BiomeChange> biomes) {
            this(dimension, label, blocks, biomes, List.of());
        }

        public EditRecord(ResourceKey<Level> dimension, String label, List<BlockChange> blocks,
                          List<BiomeChange> biomes, List<EntityChange> entities) {
            this.dimension = dimension;
            this.label = label;
            this.blocks = blocks != null ? blocks : List.of();
            this.biomes = biomes != null ? biomes : List.of();
            this.entities = entities != null ? entities : List.of();
        }
    }

    public static final class PlayerHistory {
        final Deque<EditRecord> undoStack = new ArrayDeque<>();
        final Deque<EditRecord> redoStack = new ArrayDeque<>();
    }

    private static final Map<UUID, PlayerHistory> HISTORIES = new ConcurrentHashMap<>();

    private SculptHistory() {}

    public static void cleanupPlayer(UUID id) {
        HISTORIES.remove(id);
    }

    private static PlayerHistory get(UUID id) {
        return HISTORIES.computeIfAbsent(id, k -> new PlayerHistory());
    }

    public static void pushRecord(ServerPlayer player, EditRecord record) {
        if (record == null || (record.blocks.isEmpty() && record.biomes.isEmpty() && record.entities.isEmpty())) return;
        PlayerHistory h = get(player.getUUID());
        synchronized (h) {
            h.undoStack.push(record);
            h.redoStack.clear();
            while (h.undoStack.size() > MAX_HISTORY_STEPS) {
                h.undoStack.removeLast();
            }
        }
    }

    /** Convenience helper for single/symmetry manual edits that already modified the level. */
    public static void pushManualChanges(ServerPlayer player, ServerLevel level, String label, List<BlockChange> changes) {
        if (changes == null || changes.isEmpty()) return;
        pushRecord(player, new EditRecord(level.dimension(), label, changes, List.of(), List.of()));
    }

    /** Atomic helper for Display Entity operations (with optional linked barrier block changes). */
    public static void pushEntityChanges(ServerPlayer player, ServerLevel level, String label,
                                         List<BlockChange> blockChanges, List<EntityChange> entityChanges) {
        if ((blockChanges == null || blockChanges.isEmpty()) && (entityChanges == null || entityChanges.isEmpty())) return;
        pushRecord(player, new EditRecord(level.dimension(), label,
                blockChanges != null ? blockChanges : List.of(),
                List.of(),
                entityChanges != null ? entityChanges : List.of()));
        ServerEvents.recordHistory(player, label);
    }

    public static String undo(ServerPlayer player) {
        PlayerHistory h = get(player.getUUID());
        EditRecord rec;
        synchronized (h) {
            if (h.undoStack.isEmpty()) return null;
            rec = h.undoStack.pop();
            h.redoStack.push(rec);
        }
        ServerLevel level = player.server.getLevel(rec.dimension);
        if (level == null) level = player.serverLevel();
        applyRecord(level, rec, false);
        int total = rec.blocks.size() + rec.biomes.size() + rec.entities.size();
        return "已撤销：" + rec.label + "（恢复 " + total + " 处）";
    }

    public static String redo(ServerPlayer player) {
        PlayerHistory h = get(player.getUUID());
        EditRecord rec;
        synchronized (h) {
            if (h.redoStack.isEmpty()) return null;
            rec = h.redoStack.pop();
            h.undoStack.push(rec);
        }
        ServerLevel level = player.server.getLevel(rec.dimension);
        if (level == null) level = player.serverLevel();
        applyRecord(level, rec, true);
        int total = rec.blocks.size() + rec.biomes.size() + rec.entities.size();
        return "已重做：" + rec.label + "（应用 " + total + " 处）";
    }

    private static void applyRecord(ServerLevel level, EditRecord rec, boolean isRedo) {
        int flags = Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE;
        if (isRedo) {
            for (int i = 0; i < rec.blocks.size(); i++) {
                BlockChange bc = rec.blocks.get(i);
                setBlockRaw(level, bc.pos, bc.newState, bc.newBeNbt, flags);
            }
        } else {
            for (int i = rec.blocks.size() - 1; i >= 0; i--) {
                BlockChange bc = rec.blocks.get(i);
                setBlockRaw(level, bc.pos, bc.oldState, bc.oldBeNbt, flags);
            }
        }
        if (!rec.biomes.isEmpty()) {
            Set<LevelChunk> dirtyChunks = new HashSet<>();
            for (BiomeChange bc : rec.biomes) {
                Holder<Biome> target = isRedo ? bc.newBiome() : bc.oldBiome();
                LevelChunk chunk = setBiomeQuart(level, bc.quartX(), bc.quartY(), bc.quartZ(), target);
                if (chunk != null) dirtyChunks.add(chunk);
            }
            if (!dirtyChunks.isEmpty()) {
                level.getChunkSource().chunkMap.resendBiomesForChunks(new ArrayList<>(dirtyChunks));
            }
        }
        if (!rec.entities.isEmpty()) {
            if (isRedo) {
                for (EntityChange ec : rec.entities) {
                    applyEntityChange(level, ec.uuid(), ec.newNbt());
                }
            } else {
                for (int i = rec.entities.size() - 1; i >= 0; i--) {
                    EntityChange ec = rec.entities.get(i);
                    applyEntityChange(level, ec.uuid(), ec.oldNbt());
                }
            }
        }
    }

    private static void applyEntityChange(ServerLevel level, UUID uuid, @Nullable CompoundTag targetNbt) {
        Entity existing = level.getEntity(uuid);
        if (targetNbt == null) {
            if (existing != null) existing.discard();
            return;
        }
        CompoundTag copy = targetNbt.copy();
        if (existing != null) {
            existing.load(copy);
            if (copy.contains("Pos", Tag.TAG_LIST)) {
                ListTag posList = copy.getList("Pos", Tag.TAG_DOUBLE);
                if (posList.size() == 3) {
                    existing.teleportTo(posList.getDouble(0), posList.getDouble(1), posList.getDouble(2));
                }
            }
        } else {
            Entity respawned = EntityType.loadEntityRecursive(copy, level, e -> e);
            if (respawned != null) {
                respawned.setUUID(uuid);
                level.addFreshEntity(respawned);
            }
        }
    }

    /**
     * Safely writes a BlockState (+ optional BlockEntity NBT) without spilling container loot on the ground.
     */
    public static void setBlockRaw(ServerLevel level, BlockPos pos, BlockState state,
                                   @Nullable CompoundTag beNbt, int flags) {
        if (!level.isInWorldBounds(pos)) return;
        BlockEntity existing = level.getBlockEntity(pos);
        if (existing != null) {
            Clearable.tryClear(existing);
            level.removeBlockEntity(pos);
        }
        level.setBlock(pos, state, flags);
        if (beNbt != null && state.hasBlockEntity()) {
            BlockEntity created = level.getBlockEntity(pos);
            if (created != null) {
                CompoundTag copy = beNbt.copy();
                copy.putInt("x", pos.getX());
                copy.putInt("y", pos.getY());
                copy.putInt("z", pos.getZ());
                created.load(copy);
                created.setChanged();
            }
        }
    }

    @Nullable
    public static CompoundTag captureBlockEntityNbt(ServerLevel level, BlockPos pos) {
        BlockEntity be = level.getBlockEntity(pos);
        return be != null ? be.saveWithFullMetadata() : null;
    }

    @Nullable
    public static LevelChunk setBiomeQuart(ServerLevel level, int qx, int qy, int qz, Holder<Biome> biome) {
        int chunkX = SectionPos.blockToSectionCoord(qx << 2);
        int chunkZ = SectionPos.blockToSectionCoord(qz << 2);
        LevelChunk chunk = level.getChunk(chunkX, chunkZ);
        int sectionIdx = chunk.getSectionIndex(qy << 2);
        if (sectionIdx < 0 || sectionIdx >= chunk.getSectionsCount()) return null;
        LevelChunkSection section = chunk.getSection(sectionIdx);
        if (section.getBiomes() instanceof PalettedContainer<Holder<Biome>> container) {
            container.set(qx & 3, qy & 3, qz & 3, biome);
            chunk.setUnsaved(true);
            return chunk;
        }
        return null;
    }

    @Nullable
    public static Holder<Biome> getBiomeQuart(ServerLevel level, int qx, int qy, int qz) {
        int chunkX = SectionPos.blockToSectionCoord(qx << 2);
        int chunkZ = SectionPos.blockToSectionCoord(qz << 2);
        LevelChunk chunk = level.getChunk(chunkX, chunkZ);
        int sectionIdx = chunk.getSectionIndex(qy << 2);
        if (sectionIdx < 0 || sectionIdx >= chunk.getSectionsCount()) return null;
        LevelChunkSection section = chunk.getSection(sectionIdx);
        return section.getBiomes().get(qx & 3, qy & 3, qz & 3);
    }

    /**
     * Atomic edit accumulator: deduplicates edits at the same position, enforces block limit,
     * prevents container drops, and pushes a single Undo/Redo record on commit.
     */
    public static final class EditBatch {
        private final ServerLevel level;
        private final int flags;
        private final Map<Long, BlockChange> changeMap = new LinkedHashMap<>();
        private final List<BiomeChange> biomeChanges = new ArrayList<>();
        private final Set<LevelChunk> dirtyBiomeChunks = new HashSet<>();
        private boolean hitLimit = false;

        public EditBatch(ServerLevel level, boolean suppressNeighborUpdates) {
            this.level = level;
            this.flags = suppressNeighborUpdates
                    ? (Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE)
                    : (Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE);
        }

        public ServerLevel getLevel() {
            return level;
        }

        public BlockState getBlock(BlockPos pos) {
            return level.getBlockState(pos);
        }

        public boolean hasHitLimit() {
            return hitLimit;
        }

        public int getChangedCount() {
            return changeMap.size();
        }

        public boolean setBlock(BlockPos pos, BlockState newState) {
            return setBlock(pos, newState, null);
        }

        public boolean setBlock(BlockPos pos, BlockState newState, @Nullable CompoundTag newBeNbt) {
            if (!level.isInWorldBounds(pos)) return false;
            long key = pos.asLong();
            BlockChange existing = changeMap.get(key);
            if (existing == null) {
                if (changeMap.size() >= MAX_CHANGED_BLOCKS) {
                    hitLimit = true;
                    return false;
                }
                BlockState oldState = level.getBlockState(pos);
                if (oldState == newState && newBeNbt == null && !oldState.hasBlockEntity()) {
                    return false;
                }
                CompoundTag oldBe = oldState.hasBlockEntity() ? captureBlockEntityNbt(level, pos) : null;
                BlockPos imm = pos.immutable();
                setBlockRaw(level, imm, newState, newBeNbt, flags);
                changeMap.put(key, new BlockChange(imm, oldState, oldBe, newState, newBeNbt != null ? newBeNbt.copy() : null));
                return true;
            } else {
                setBlockRaw(level, existing.pos, newState, newBeNbt, flags);
                existing.newState = newState;
                existing.newBeNbt = newBeNbt != null ? newBeNbt.copy() : null;
                return true;
            }
        }

        public boolean setBiomeAtQuart(int qx, int qy, int qz, Holder<Biome> newBiome) {
            Holder<Biome> oldBiome = getBiomeQuart(level, qx, qy, qz);
            if (oldBiome == null || oldBiome.equals(newBiome)) return false;
            LevelChunk chunk = setBiomeQuart(level, qx, qy, qz, newBiome);
            if (chunk != null) {
                biomeChanges.add(new BiomeChange(qx, qy, qz, oldBiome, newBiome));
                dirtyBiomeChunks.add(chunk);
                return true;
            }
            return false;
        }

        public int commit(ServerPlayer player, String historyLabel) {
            if (!dirtyBiomeChunks.isEmpty()) {
                level.getChunkSource().chunkMap.resendBiomesForChunks(new ArrayList<>(dirtyBiomeChunks));
            }
            if (!changeMap.isEmpty() || !biomeChanges.isEmpty()) {
                EditRecord rec = new EditRecord(
                        level.dimension(),
                        historyLabel,
                        new ArrayList<>(changeMap.values()),
                        new ArrayList<>(biomeChanges)
                );
                pushRecord(player, rec);
                ServerEvents.recordHistory(player, historyLabel);
            }
            return changeMap.size();
        }
    }
}
