package com.worldsculpt.server;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.saveddata.SavedData;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Persistent crash-recovery journal for tick-sliced large build / undo / redo operations.
 * Any entry still marked RUNNING when loaded after a server restart is promoted to CRASH_INTERRUPTED
 * so players and operators are warned before editing or replaying over a potentially half-written region.
 */
public final class LargeEditJournalStorage extends SavedData {
    private static final String DATA_NAME = "worldsculpt_large_edit_journal";
    private static final int MAX_ENTRIES = 256;

    public enum EntryStatus {
        RUNNING,
        CRASH_INTERRUPTED,
        PARTIAL_ROLLBACK_CONFLICT
    }

    public record JournalEntry(
            String taskId,
            UUID playerId,
            String kind,
            ResourceKey<Level> dimension,
            BlockPos minPos,
            BlockPos maxPos,
            boolean cutMove,
            int writtenBlocks,
            EntryStatus status,
            String note,
            long updatedAtMs
    ) {
        public boolean intersects(ResourceKey<Level> dim, int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
            if (!dimension.equals(dim)) return false;
            return minPos.getX() <= maxX && maxPos.getX() >= minX
                    && minPos.getY() <= maxY && maxPos.getY() >= minY
                    && minPos.getZ() <= maxZ && maxPos.getZ() >= minZ;
        }
    }

    private final Map<String, JournalEntry> entries = new LinkedHashMap<>();

    public LargeEditJournalStorage() {}

    @Nullable
    public static LargeEditJournalStorage get(@Nullable MinecraftServer server) {
        if (server == null) return null;
        ServerLevel overworld = server.overworld();
        if (overworld == null) return null;
        return overworld.getDataStorage().computeIfAbsent(
                LargeEditJournalStorage::load, LargeEditJournalStorage::new, DATA_NAME);
    }

    public synchronized void recordStart(JournalEntry entry) {
        if (entry == null || entry.taskId() == null || entry.taskId().isEmpty()) return;
        entries.put(entry.taskId(), entry);
        trimOverflow();
        setDirty();
    }

    public synchronized void updateProgress(String taskId, int writtenBlocks) {
        JournalEntry existing = entries.get(taskId);
        if (existing == null || existing.status() != EntryStatus.RUNNING) return;
        if (existing.writtenBlocks() == writtenBlocks) return;
        entries.put(taskId, new JournalEntry(
                existing.taskId(), existing.playerId(), existing.kind(), existing.dimension(),
                existing.minPos(), existing.maxPos(), existing.cutMove(), Math.max(0, writtenBlocks),
                existing.status(), existing.note(), System.currentTimeMillis()
        ));
        setDirty();
    }

    public synchronized void markCompleted(String taskId) {
        if (entries.remove(taskId) != null) {
            setDirty();
        }
    }

    public synchronized void markRolledBack(String taskId, int skippedConflicts, int skippedUnloaded, String reason) {
        JournalEntry existing = entries.get(taskId);
        if (existing == null) return;
        if (skippedConflicts <= 0 && skippedUnloaded <= 0) {
            entries.remove(taskId);
            setDirty();
            return;
        }
        String detail = (reason != null && !reason.isEmpty() ? reason + "；" : "")
                + "回退跳过外部变动 " + skippedConflicts + " 格、未加载 " + skippedUnloaded + " 格，请人工核对区域";
        entries.put(taskId, new JournalEntry(
                existing.taskId(), existing.playerId(), existing.kind(), existing.dimension(),
                existing.minPos(), existing.maxPos(), existing.cutMove(), existing.writtenBlocks(),
                EntryStatus.PARTIAL_ROLLBACK_CONFLICT, detail, System.currentTimeMillis()
        ));
        setDirty();
    }

    public synchronized List<JournalEntry> getUnreconciledEntries() {
        List<JournalEntry> out = new ArrayList<>();
        for (JournalEntry e : entries.values()) {
            if (e.status() != EntryStatus.RUNNING) {
                out.add(e);
            }
        }
        return out;
    }

    public synchronized List<JournalEntry> getUnreconciledForPlayer(UUID playerId) {
        List<JournalEntry> out = new ArrayList<>();
        for (JournalEntry e : entries.values()) {
            if (e.status() != EntryStatus.RUNNING && e.playerId().equals(playerId)) {
                out.add(e);
            }
        }
        return out;
    }

    public synchronized boolean hasUnreconciledInRegion(ResourceKey<Level> dim,
                                                        int minX, int minY, int minZ,
                                                        int maxX, int maxY, int maxZ) {
        for (JournalEntry e : entries.values()) {
            if (e.status() != EntryStatus.RUNNING && e.intersects(dim, minX, minY, minZ, maxX, maxY, maxZ)) {
                return true;
            }
        }
        return false;
    }

    public synchronized int clearForPlayer(UUID playerId) {
        int removed = 0;
        var it = entries.entrySet().iterator();
        while (it.hasNext()) {
            JournalEntry e = it.next().getValue();
            if (e.status() != EntryStatus.RUNNING && e.playerId().equals(playerId)) {
                it.remove();
                removed++;
            }
        }
        if (removed > 0) setDirty();
        return removed;
    }

    public synchronized int clearAllUnreconciled() {
        int removed = 0;
        var it = entries.entrySet().iterator();
        while (it.hasNext()) {
            if (it.next().getValue().status() != EntryStatus.RUNNING) {
                it.remove();
                removed++;
            }
        }
        if (removed > 0) setDirty();
        return removed;
    }

    public synchronized int size() {
        return entries.size();
    }

    private void trimOverflow() {
        while (entries.size() > MAX_ENTRIES) {
            var it = entries.entrySet().iterator();
            if (!it.hasNext()) break;
            it.next();
            it.remove();
        }
    }

    @Override
    public synchronized CompoundTag save(CompoundTag tag) {
        ListTag list = new ListTag();
        for (JournalEntry e : entries.values()) {
            CompoundTag ct = new CompoundTag();
            ct.putString("TaskId", e.taskId());
            ct.putUUID("Player", e.playerId());
            ct.putString("Kind", e.kind());
            ct.putString("Dim", e.dimension().location().toString());
            ct.putLong("Min", e.minPos().asLong());
            ct.putLong("Max", e.maxPos().asLong());
            ct.putBoolean("CutMove", e.cutMove());
            ct.putInt("Written", e.writtenBlocks());
            ct.putString("Status", e.status().name());
            ct.putString("Note", e.note() != null ? e.note() : "");
            ct.putLong("UpdatedAt", e.updatedAtMs());
            list.add(ct);
        }
        tag.put("Entries", list);
        return tag;
    }

    public static LargeEditJournalStorage load(CompoundTag tag) {
        LargeEditJournalStorage storage = new LargeEditJournalStorage();
        ListTag list = tag.getList("Entries", Tag.TAG_COMPOUND);
        for (int i = 0; i < list.size(); i++) {
            CompoundTag ct = list.getCompound(i);
            if (!ct.hasUUID("Player")) continue;
            String taskId = ct.getString("TaskId");
            if (taskId.isEmpty()) continue;
            ResourceLocation dimLoc = ResourceLocation.tryParse(ct.getString("Dim"));
            if (dimLoc == null) continue;
            ResourceKey<Level> dim = ResourceKey.create(Registries.DIMENSION, dimLoc);
            EntryStatus status = EntryStatus.CRASH_INTERRUPTED;
            String rawStatus = ct.getString("Status");
            if (EntryStatus.PARTIAL_ROLLBACK_CONFLICT.name().equals(rawStatus)) {
                status = EntryStatus.PARTIAL_ROLLBACK_CONFLICT;
            }
            // Any RUNNING entry found after restart indicates an abnormal shutdown/crash before completion or rollback.
            String note = ct.getString("Note");
            if (EntryStatus.RUNNING.name().equals(rawStatus) || note.isEmpty()) {
                note = "服务端异常停止或崩溃导致分帧任务未完成，请核对区域并执行 /ws recovery clear 确认";
            }
            storage.entries.put(taskId, new JournalEntry(
                    taskId,
                    ct.getUUID("Player"),
                    ct.getString("Kind"),
                    dim,
                    BlockPos.of(ct.getLong("Min")),
                    BlockPos.of(ct.getLong("Max")),
                    ct.getBoolean("CutMove"),
                    Math.max(0, ct.getInt("Written")),
                    status,
                    note,
                    ct.getLong("UpdatedAt")
            ));
        }
        return storage;
    }
}
