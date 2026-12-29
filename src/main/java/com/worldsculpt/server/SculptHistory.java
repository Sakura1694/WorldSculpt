package com.worldsculpt.server;

import com.worldsculpt.WorldSculptMod;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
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
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * Unified pure-native Undo & Redo history manager + zero-overhead primitive EditBatch.
 * - Supports up to 20,000,000 changed blocks per operation with 100% complete undo/redo
 * - Stores block diffs in palette-indexed primitive arrays and automatically Gzip-compresses
 *   large records (> 250,000 blocks) down to ~2–8 bytes/block so multi-million-block builds
 *   never cause OutOfMemoryError
 * - Enforces a memory budget while ALWAYS keeping at least the most recent operation undoable
 * - Automatically delegates huge undo/redo (> 100,000 blocks) to LargeEditScheduler (tick-sliced)
 */
public final class SculptHistory {
    public static final int MAX_CHANGED_BLOCKS = 20_000_000;
    public static final int MAX_HISTORY_STEPS = 100;
    public static final int COMPRESS_THRESHOLD = 16_000;
    public static final int TICK_SLICE_THRESHOLD = 100_000;
    private static final long MAX_HISTORY_BYTES_PER_PLAYER = 128L * 1024L * 1024L; // 128 MB soft budget
    private static final int AUTO_COMPRESS_AFTER_DEPTH = 10;
    private static final long BRUSH_COALESCE_WINDOW_MS = 900L;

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

    // A position may occur several times in an overlapping move. Bind the NBT to its exact write.
    public record BeChange(long posLong, @Nullable CompoundTag oldBeNbt, @Nullable CompoundTag newBeNbt, int index) {
        public BeChange(long posLong, @Nullable CompoundTag oldBeNbt, @Nullable CompoundTag newBeNbt) {
            this(posLong, oldBeNbt, newBeNbt, -1);
        }
    }

    public record BiomeChange(int quartX, int quartY, int quartZ, Holder<Biome> oldBiome, Holder<Biome> newBiome) {}

    /**
     * Atomic entity snapshot for Display Entity & Blueprint Entity Undo/Redo:
     * - oldNbt == null -> entity was newly spawned (undo discards, redo respawns)
     * - newNbt == null -> entity was deleted (undo respawns, redo discards)
     * - both non-null  -> entity was modified in-place (undo loads oldNbt, redo loads newNbt)
     */
    public record EntityChange(UUID uuid, @Nullable CompoundTag oldNbt, @Nullable CompoundTag newNbt, boolean blueprint) {
        public EntityChange(UUID uuid, @Nullable CompoundTag oldNbt, @Nullable CompoundTag newNbt) {
            this(uuid, oldNbt, newNbt, false);
        }
    }

    public record RollbackSummary(int totalWritten, int restored, int skippedConflicts, int skippedUnloaded) {
        public boolean clean() {
            return skippedConflicts == 0 && skippedUnloaded == 0;
        }
    }

    /**
     * Unpacked primitive arrays used transiently during Undo/Redo playback.
     */
    public static final class UnpackedBlocks {
        public final BlockState[] palette;
        public final long[] posLongs;
        public final int[] oldIdx;
        public final int[] newIdx;
        public final int count;

        public UnpackedBlocks(BlockState[] palette, long[] posLongs, int[] oldIdx, int[] newIdx, int count) {
            this.palette = palette;
            this.posLongs = posLongs;
            this.oldIdx = oldIdx;
            this.newIdx = newIdx;
            this.count = count;
        }

        @Nullable
        public BlockPos[] computeBounds() {
            if (count <= 0 || posLongs == null || posLongs.length == 0) return null;
            int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
            int maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
            for (int i = 0; i < count; i++) {
                long pl = posLongs[i];
                int x = BlockPos.getX(pl), y = BlockPos.getY(pl), z = BlockPos.getZ(pl);
                if (x < minX) minX = x;
                if (y < minY) minY = y;
                if (z < minZ) minZ = z;
                if (x > maxX) maxX = x;
                if (y > maxY) maxY = y;
                if (z > maxZ) maxZ = z;
            }
            return new BlockPos[]{new BlockPos(minX, minY, minZ), new BlockPos(maxX, maxY, maxZ)};
        }
    }

    /**
     * Compact, optionally Gzip-compressed storage for up to 20M block diffs.
     * Replay is append-only (reverse for Undo, forward for Redo), guaranteeing exact restoration
     * even when the same BlockPos is edited multiple times inside one batch.
     */
    public static final class CompactBlockLog {
        public final BlockState[] palette;
        public final int count;
        @Nullable private final long[] posLongs;
        @Nullable private final int[] oldIdx;
        @Nullable private final int[] newIdx;
        @Nullable private final byte[] compressedBytes;
        public final List<BeChange> beChanges;

        public static final CompactBlockLog EMPTY = new CompactBlockLog(
                new BlockState[0], 0, null, null, null, null, List.of());

        private CompactBlockLog(BlockState[] palette, int count,
                                @Nullable long[] posLongs, @Nullable int[] oldIdx, @Nullable int[] newIdx,
                                @Nullable byte[] compressedBytes, List<BeChange> beChanges) {
            this.palette = palette;
            this.count = count;
            this.posLongs = posLongs;
            this.oldIdx = oldIdx;
            this.newIdx = newIdx;
            this.compressedBytes = compressedBytes;
            this.beChanges = beChanges != null ? beChanges : List.of();
        }

        public static CompactBlockLog fromArrays(List<BlockState> paletteList, long[] pos, int[] oldI, int[] newI,
                                                 int count, List<BeChange> beChanges) {
            if (count <= 0) return EMPTY;
            if (beChanges != null && !beChanges.isEmpty() && beChanges.get(0).index() < 0) {
                // Compatibility with callers using the original sparse, ordered snapshot list.
                List<BeChange> indexed = new ArrayList<>(beChanges.size());
                int i = 0;
                for (BeChange be : beChanges) {
                    while (i < count && pos[i] != be.posLong()) i++;
                    if (i == count) throw new IllegalArgumentException("容器快照与编辑记录不符");
                    indexed.add(new BeChange(be.posLong(), be.oldBeNbt(), be.newBeNbt(), i++));
                }
                beChanges = indexed;
            }
            BlockState[] pal = paletteList.toArray(new BlockState[0]);
            if (count > COMPRESS_THRESHOLD) {
                try {
                    byte[] gz = compress(pos, oldI, newI, count);
                    return new CompactBlockLog(pal, count, null, null, null, gz, beChanges);
                } catch (IOException ignored) {
                    // Fallback to trimmed raw arrays if Gzip fails
                }
            }
            long[] pTrim = pos.length == count ? pos : Arrays.copyOf(pos, count);
            int[] oTrim = oldI.length == count ? oldI : Arrays.copyOf(oldI, count);
            int[] nTrim = newI.length == count ? newI : Arrays.copyOf(newI, count);
            return new CompactBlockLog(pal, count, pTrim, oTrim, nTrim, null, beChanges);
        }

        public static CompactBlockLog fromList(List<BlockChange> list) {
            if (list == null || list.isEmpty()) return EMPTY;
            int n = list.size();
            List<BlockState> pal = new ArrayList<>();
            Map<BlockState, Integer> lookup = new HashMap<>();
            long[] pos = new long[n];
            int[] oldI = new int[n];
            int[] newI = new int[n];
            List<BeChange> bes = new ArrayList<>();
            for (int i = 0; i < n; i++) {
                BlockChange bc = list.get(i);
                long pl = bc.pos.asLong();
                pos[i] = pl;
                oldI[i] = internPalette(pal, lookup, bc.oldState);
                newI[i] = internPalette(pal, lookup, bc.newState);
                if (bc.oldBeNbt != null || bc.newBeNbt != null) {
                    bes.add(new BeChange(pl, bc.oldBeNbt, bc.newBeNbt, i));
                }
            }
            return fromArrays(pal, pos, oldI, newI, n, bes);
        }

        public boolean isEmpty() {
            return count <= 0;
        }

        public long estimatedMemoryBytes() {
            long base = (long) palette.length * 16L + (long) beChanges.size() * 256L;
            if (compressedBytes != null) {
                return base + compressedBytes.length;
            }
            return base + (long) count * 16L;
        }

        public boolean isCompressed() {
            return compressedBytes != null;
        }

        public CompactBlockLog maybeCompressed() {
            if (compressedBytes != null || count < 256 || posLongs == null || oldIdx == null || newIdx == null) {
                return this;
            }
            try {
                byte[] gz = compress(posLongs, oldIdx, newIdx, count);
                if (gz.length < count * 12) {
                    return new CompactBlockLog(palette, count, null, null, null, gz, beChanges);
                }
            } catch (IOException ignored) {}
            return this;
        }

        public static CompactBlockLog concat(CompactBlockLog first, CompactBlockLog second) {
            if (first.isEmpty()) return second;
            if (second.isEmpty()) return first;
            UnpackedBlocks a = first.unpack();
            UnpackedBlocks b = second.unpack();
            int total = a.count + b.count;
            List<BlockState> pal = new ArrayList<>(Arrays.asList(a.palette));
            Map<BlockState, Integer> lookup = new HashMap<>(pal.size() * 2);
            for (int i = 0; i < pal.size(); i++) lookup.put(pal.get(i), i);
            int[] bRemap = new int[b.palette.length];
            for (int i = 0; i < b.palette.length; i++) {
                bRemap[i] = internPalette(pal, lookup, b.palette[i]);
            }
            long[] pos = new long[total];
            int[] oldI = new int[total];
            int[] newI = new int[total];
            System.arraycopy(a.posLongs, 0, pos, 0, a.count);
            System.arraycopy(a.oldIdx, 0, oldI, 0, a.count);
            System.arraycopy(a.newIdx, 0, newI, 0, a.count);
            for (int i = 0; i < b.count; i++) {
                pos[a.count + i] = b.posLongs[i];
                oldI[a.count + i] = bRemap[b.oldIdx[i]];
                newI[a.count + i] = bRemap[b.newIdx[i]];
            }
            List<BeChange> bes = first.beChanges.isEmpty() && second.beChanges.isEmpty()
                    ? List.of()
                    : new ArrayList<>(first.beChanges.size() + second.beChanges.size());
            if (!bes.isEmpty() || !first.beChanges.isEmpty() || !second.beChanges.isEmpty()) {
                bes.addAll(first.beChanges);
                for (BeChange be : second.beChanges) {
                    bes.add(new BeChange(be.posLong(), be.oldBeNbt(), be.newBeNbt(), a.count + be.index()));
                }
            }
            return fromArrays(pal, pos, oldI, newI, total, bes);
        }

        public UnpackedBlocks unpack() {
            if (count <= 0) {
                return new UnpackedBlocks(palette, new long[0], new int[0], new int[0], 0);
            }
            if (compressedBytes == null) {
                return new UnpackedBlocks(palette, posLongs, oldIdx, newIdx, count);
            }
            try {
                return decompress(palette, compressedBytes, count);
            } catch (IOException e) {
                return new UnpackedBlocks(palette, new long[0], new int[0], new int[0], 0);
            }
        }

        private static byte[] compress(long[] pos, int[] oldI, int[] newI, int count) throws IOException {
            ByteArrayOutputStream baos = new ByteArrayOutputStream(Math.min(count * 2, 1_048_576));
            try (java.io.BufferedOutputStream bos = new java.io.BufferedOutputStream(
                    new GZIPOutputStream(baos, 65536) {{ def.setLevel(java.util.zip.Deflater.BEST_SPEED); }}, 65536);
                 DataOutputStream dos = new DataOutputStream(bos)) {
                long prevPos = 0L;
                for (int i = 0; i < count; i++) {
                    long delta = pos[i] - prevPos;
                    prevPos = pos[i];
                    writeSignedVarLong(dos, delta);
                    writeUnsignedVarInt(dos, oldI[i]);
                    writeUnsignedVarInt(dos, newI[i]);
                }
            }
            return baos.toByteArray();
        }

        private static UnpackedBlocks decompress(BlockState[] pal, byte[] gz, int count) throws IOException {
            long[] pos = new long[count];
            int[] oldI = new int[count];
            int[] newI = new int[count];
            try (java.io.BufferedInputStream bis = new java.io.BufferedInputStream(
                    new GZIPInputStream(new ByteArrayInputStream(gz), 65536), 65536);
                 DataInputStream dis = new DataInputStream(bis)) {
                long prevPos = 0L;
                for (int i = 0; i < count; i++) {
                    prevPos += readSignedVarLong(dis);
                    pos[i] = prevPos;
                    oldI[i] = readUnsignedVarInt(dis);
                    newI[i] = readUnsignedVarInt(dis);
                }
            }
            return new UnpackedBlocks(pal, pos, oldI, newI, count);
        }

        private static void writeUnsignedVarInt(DataOutputStream out, int v) throws IOException {
            while ((v & ~0x7F) != 0) {
                out.writeByte((v & 0x7F) | 0x80);
                v >>>= 7;
            }
            out.writeByte(v);
        }

        private static int readUnsignedVarInt(DataInputStream in) throws IOException {
            int result = 0, shift = 0;
            while (true) {
                int b = in.readUnsignedByte();
                result |= (b & 0x7F) << shift;
                if ((b & 0x80) == 0) return result;
                shift += 7;
            }
        }

        private static void writeSignedVarLong(DataOutputStream out, long v) throws IOException {
            long zz = (v << 1) ^ (v >> 63);
            while ((zz & ~0x7FL) != 0L) {
                out.writeByte((int) ((zz & 0x7FL) | 0x80L));
                zz >>>= 7;
            }
            out.writeByte((int) zz);
        }

        private static long readSignedVarLong(DataInputStream in) throws IOException {
            long zz = 0L;
            int shift = 0;
            while (true) {
                long b = in.readUnsignedByte();
                zz |= (b & 0x7FL) << shift;
                if ((b & 0x80L) == 0L) break;
                shift += 7;
            }
            return (zz >>> 1) ^ -(zz & 1L);
        }
    }

    private static int internPalette(List<BlockState> pal, Map<BlockState, Integer> lookup, BlockState state) {
        Integer existing = lookup.get(state);
        if (existing != null) return existing;
        int idx = pal.size();
        pal.add(state);
        lookup.put(state, idx);
        return idx;
    }

    public static final class EditRecord {
        public final ResourceKey<Level> dimension;
        public final String label;
        public final CompactBlockLog blockLog;
        public final List<BiomeChange> biomes;
        public final List<EntityChange> entities;

        public EditRecord(ResourceKey<Level> dimension, String label, CompactBlockLog blockLog,
                          List<BiomeChange> biomes, List<EntityChange> entities) {
            this.dimension = dimension;
            this.label = label;
            this.blockLog = blockLog != null ? blockLog : CompactBlockLog.EMPTY;
            this.biomes = biomes != null ? biomes : List.of();
            this.entities = entities != null ? entities : List.of();
        }

        public EditRecord(ResourceKey<Level> dimension, String label, List<BlockChange> blocks,
                          List<BiomeChange> biomes, List<EntityChange> entities) {
            this(dimension, label, CompactBlockLog.fromList(blocks), biomes, entities);
        }

        public int totalChanges() {
            return blockLog.count + biomes.size() + entities.size();
        }

        public long estimatedBytes() {
            return blockLog.estimatedMemoryBytes() + biomes.size() * 48L + entities.size() * 512L;
        }
    }

    public static final class PlayerHistory {
        final Deque<EditRecord> undoStack = new ArrayDeque<>();
        final Deque<EditRecord> redoStack = new ArrayDeque<>();
        String lastBrushKey = "";
        long lastBrushTimeMs = 0L;
    }

    private static final Map<UUID, PlayerHistory> HISTORIES = new ConcurrentHashMap<>();

    private SculptHistory() {}

    static List<String> labels(UUID id) {
        PlayerHistory h = get(id);
        synchronized (h) {
            return h.undoStack.stream().limit(24).map(r -> r.label)
                    .map(label -> label.substring(0, Math.min(128, label.length()))).toList();
        }
    }

    public static void cleanupPlayer(UUID id) {
        HISTORIES.remove(id);
    }

    private static PlayerHistory get(UUID id) {
        return HISTORIES.computeIfAbsent(id, k -> new PlayerHistory());
    }

    private static final long VANILLA_BURST_COALESCE_MS = 450L;

    public static void pushRecord(ServerPlayer player, EditRecord record) {
        pushRecordInternal(player, record, null, 0L);
    }

    public static void pushBrushRecord(ServerPlayer player, EditRecord record, String brushKey) {
        pushRecordInternal(player, record, brushKey, BRUSH_COALESCE_WINDOW_MS);
    }

    private static void pushRecordInternal(ServerPlayer player, EditRecord record, @Nullable String coalesceKey, long windowMs) {
        if (record == null || record.totalChanges() == 0) return;
        PlayerHistory h = get(player.getUUID());
        long now = System.currentTimeMillis();
        synchronized (h) {
            boolean merged = false;
            if (coalesceKey != null && !coalesceKey.isEmpty() && windowMs > 0L
                    && coalesceKey.equals(h.lastBrushKey)
                    && (now - h.lastBrushTimeMs) <= windowMs
                    && !h.undoStack.isEmpty()) {
                EditRecord prev = h.undoStack.peek();
                if (prev != null && prev.dimension.equals(record.dimension)
                        && prev.biomes.isEmpty() && record.biomes.isEmpty()
                        && prev.entities.isEmpty() && record.entities.isEmpty()
                        && (prev.blockLog.count + record.blockLog.count) <= 250_000) {
                    CompactBlockLog combined = CompactBlockLog.concat(prev.blockLog, record.blockLog);
                    String baseLabel = record.label;
                    int paren = baseLabel.indexOf(" (");
                    if (paren > 0) baseLabel = baseLabel.substring(0, paren);
                    h.undoStack.pop();
                    h.undoStack.push(new EditRecord(prev.dimension,
                            baseLabel + " (合并 " + combined.count + " 格)",
                            combined, List.of(), List.of()));
                    merged = true;
                }
            }
            if (!merged) {
                h.undoStack.push(record);
            }
            h.lastBrushKey = coalesceKey != null ? coalesceKey : "";
            h.lastBrushTimeMs = coalesceKey != null ? now : 0L;
            h.redoStack.clear();

            // Auto-compress older records beyond the newest AUTO_COMPRESS_AFTER_DEPTH steps to save RAM
            if (h.undoStack.size() > AUTO_COMPRESS_AFTER_DEPTH) {
                List<EditRecord> rebuilt = new ArrayList<>(h.undoStack.size());
                int idx = 0;
                for (EditRecord r : h.undoStack) {
                    if (idx >= AUTO_COMPRESS_AFTER_DEPTH && !r.blockLog.isCompressed() && r.blockLog.count >= 256) {
                        rebuilt.add(new EditRecord(r.dimension, r.label, r.blockLog.maybeCompressed(), r.biomes, r.entities));
                    } else {
                        rebuilt.add(r);
                    }
                    idx++;
                }
                h.undoStack.clear();
                for (EditRecord r : rebuilt) h.undoStack.addLast(r);
            }

            while (h.undoStack.size() > MAX_HISTORY_STEPS) {
                h.undoStack.removeLast();
            }
            // Enforce RAM budget across older steps while ALWAYS guaranteeing the latest edit stays undoable!
            long totalBytes = 0L;
            for (EditRecord r : h.undoStack) totalBytes += r.estimatedBytes();
            while (h.undoStack.size() > 1 && totalBytes > MAX_HISTORY_BYTES_PER_PLAYER) {
                EditRecord evicted = h.undoStack.removeLast();
                totalBytes -= evicted.estimatedBytes();
            }
        }
    }

    /** Convenience helper for single/symmetry manual edits that already modified the level. */
    public static void pushManualChanges(ServerPlayer player, ServerLevel level, String label, List<BlockChange> changes) {
        if (changes == null || changes.isEmpty()) return;
        String burstKey = null;
        if (label != null) {
            if (label.startsWith("原版放置:")) burstKey = "vanilla_place";
            else if (label.startsWith("原版破坏:")) burstKey = "vanilla_break";
            else if (label.startsWith("原版工具修改:")) burstKey = "vanilla_tool";
        }
        EditRecord rec = new EditRecord(level.dimension(), label, changes, List.of(), List.of());
        if (burstKey != null) {
            pushRecordInternal(player, rec, burstKey, VANILLA_BURST_COALESCE_MS);
        } else {
            pushRecord(player, rec);
        }
    }

    /** Atomic helper for Display Entity operations (with optional linked barrier block changes). */
    public static void pushEntityChanges(ServerPlayer player, ServerLevel level, String label,
                                         List<BlockChange> blockChanges, List<EntityChange> entityChanges) {
        if ((blockChanges == null || blockChanges.isEmpty()) && (entityChanges == null || entityChanges.isEmpty())) return;
        pushRecord(player, new EditRecord(level.dimension(), label,
                blockChanges != null ? blockChanges : List.of(),
                List.of(),
                entityChanges != null ? entityChanges : List.of()));
    }

    public static String undo(ServerPlayer player) {
        if (LargeEditScheduler.hasActiveTask(player.getUUID())) {
            return "当前有大型任务正在执行，请等待完成或先取消后再撤销";
        }
        PlayerHistory h = get(player.getUUID());
        EditRecord rec;
        ServerLevel level;
        synchronized (h) {
            if (h.undoStack.isEmpty()) return null;
            rec = h.undoStack.peek();
            level = player.server.getLevel(rec.dimension);
            if (level == null) throw new IllegalStateException("原维度未加载，操作已取消");
            UnpackedBlocks preUnpack = rec.blockLog.count > 0 ? rec.blockLog.unpack() : null;
            BlockPos[] bounds = preUnpack != null ? preUnpack.computeBounds() : null;
            if (bounds != null && LargeEditScheduler.hasRegionConflict(rec.dimension, bounds[0], bounds[1], player.getUUID())) {
                throw new IllegalStateException("该区域正有其他大型建造/回放任务执行，已取消撤销以防冲突");
            }
            if (rec.blockLog.count > TICK_SLICE_THRESHOLD) {
                LargeEditScheduler.enqueueUndoRedo(player, level, rec, false);
            } else {
                applyRecordSync(level, rec, false);
            }
            h.redoStack.push(h.undoStack.pop());
            h.lastBrushKey = "";
        }
        if (rec.blockLog.count > TICK_SLICE_THRESHOLD) {
            return "正在分帧撤销：" + rec.label + "（共 " + rec.totalChanges() + " 处，防卡死队列执行中...）";
        }
        return "已撤销：" + rec.label + "（恢复 " + rec.totalChanges() + " 处）";
    }

    public static String redo(ServerPlayer player) {
        if (LargeEditScheduler.hasActiveTask(player.getUUID())) {
            return "当前有大型任务正在执行，请等待完成或先取消后再重做";
        }
        PlayerHistory h = get(player.getUUID());
        EditRecord rec;
        ServerLevel level;
        synchronized (h) {
            if (h.redoStack.isEmpty()) return null;
            rec = h.redoStack.peek();
            level = player.server.getLevel(rec.dimension);
            if (level == null) throw new IllegalStateException("原维度未加载，操作已取消");
            UnpackedBlocks preUnpack = rec.blockLog.count > 0 ? rec.blockLog.unpack() : null;
            BlockPos[] bounds = preUnpack != null ? preUnpack.computeBounds() : null;
            if (bounds != null && LargeEditScheduler.hasRegionConflict(rec.dimension, bounds[0], bounds[1], player.getUUID())) {
                throw new IllegalStateException("该区域正有其他大型建造/回放任务执行，已取消重做以防冲突");
            }
            if (rec.blockLog.count > TICK_SLICE_THRESHOLD) {
                LargeEditScheduler.enqueueUndoRedo(player, level, rec, true);
            } else {
                applyRecordSync(level, rec, true);
            }
            h.undoStack.push(h.redoStack.pop());
            h.lastBrushKey = "";
        }
        if (rec.blockLog.count > TICK_SLICE_THRESHOLD) {
            return "正在分帧重做：" + rec.label + "（共 " + rec.totalChanges() + " 处，防卡死队列执行中...）";
        }
        return "已重做：" + rec.label + "（应用 " + rec.totalChanges() + " 处）";
    }

    static void replayAborted(UUID id, EditRecord record, boolean redo) {
        PlayerHistory history = get(id);
        synchronized (history) {
            var moved = redo ? history.undoStack : history.redoStack;
            var original = redo ? history.redoStack : history.undoStack;
            if (moved.peek() == record) original.push(moved.pop());
        }
    }

    static boolean sameSnapshot(@Nullable CompoundTag live, @Nullable CompoundTag expected) {
        if (live == null || expected == null) return false;
        if (live.equals(expected)) return true;
        CompoundTag a = live.copy(), b = expected.copy();
        for (String key : List.of("x", "y", "z")) {
            a.remove(key);
            b.remove(key);
        }
        return a.equals(b);
    }

    @Nullable
    static BeChange snapshotAt(List<BeChange> snapshots, int index) {
        int low = 0, high = snapshots.size() - 1;
        while (low <= high) {
            int mid = (low + high) >>> 1;
            BeChange be = snapshots.get(mid);
            if (be.index() == index) return be;
            if (be.index() < index) low = mid + 1;
            else high = mid - 1;
        }
        return null;
    }

    private static boolean matchesSource(ServerLevel level, BlockPos pos, BlockState from, BlockState to,
                                         @Nullable BeChange be, boolean redo) {
        if (!level.isInWorldBounds(pos) || !level.isLoaded(pos) || level.getBlockState(pos) != from) return false;
        if (!from.hasBlockEntity()) return true;
        // A pure property edit deliberately does not own the live inventory.
        if (be == null) return from.is(to.getBlock());
        return sameSnapshot(captureBlockEntityNbt(level, pos), redo ? be.oldBeNbt() : be.newBeNbt());
    }

    private static IllegalStateException conflict(BlockPos pos) {
        return new IllegalStateException("方块或容器已变化，已停止回放：" + pos.toShortString());
    }

    static boolean replayBlock(ServerLevel level, BlockPos pos, BlockState from, BlockState to, int flags,
                               @Nullable BeChange be, boolean redo, boolean verify) {
        if (verify && !matchesSource(level, pos, from, to, be, redo)) return false;
        setBlockStateFast(level, pos, to, flags);
        if (be != null) restoreBlockEntityOnly(level, pos, redo ? be.newBeNbt() : be.oldBeNbt());
        return true;
    }

    public static void applyRecordSync(ServerLevel level, EditRecord rec, boolean isRedo) {
        int flags = Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE;
        BlueprintEntities.checkReplay(level, rec.entities, isRedo);
        UnpackedBlocks ub = rec.blockLog.unpack();
        var snapshots = rec.blockLog.beChanges;
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        // Check the whole edit before the first write. Repeated positions start on the outermost side.
        var seen = new LongOpenHashSet(ub.count);
        var seenNbt = new LongOpenHashSet(snapshots.size());
        for (int n = 0; n < ub.count; n++) {
            int i = isRedo ? n : ub.count - 1 - n;
            long key = ub.posLongs[i];
            pos.set(key);
            BlockState from = ub.palette[isRedo ? ub.oldIdx[i] : ub.newIdx[i]];
            BlockState to = ub.palette[isRedo ? ub.newIdx[i] : ub.oldIdx[i]];
            BeChange be = snapshotAt(snapshots, i);
            boolean firstSnapshot = be != null && seenNbt.add(key);
            if (seen.add(key)) {
                if (!matchesSource(level, pos, from, to, be, isRedo)) throw conflict(pos);
            } else if (firstSnapshot && from.hasBlockEntity() &&
                    !sameSnapshot(captureBlockEntityNbt(level, pos), isRedo ? be.oldBeNbt() : be.newBeNbt())) {
                throw conflict(pos);
            }
        }
        for (int n = 0; n < ub.count; n++) {
            int i = isRedo ? n : ub.count - 1 - n;
            pos.set(ub.posLongs[i]);
            replayBlock(level, pos, ub.palette[isRedo ? ub.oldIdx[i] : ub.newIdx[i]],
                    ub.palette[isRedo ? ub.newIdx[i] : ub.oldIdx[i]], flags, snapshotAt(snapshots, i), isRedo, false);
        }
        applyAuxRecordChanges(level, rec, isRedo);
    }

    /** Block entities are replayed with their block, never onto a later replacement. */
    public static void applyAuxRecordChanges(ServerLevel level, EditRecord rec, boolean isRedo) {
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
                    applyEntityChange(level, ec, ec.newNbt());
                }
            } else {
                for (int i = rec.entities.size() - 1; i >= 0; i--) {
                    EntityChange ec = rec.entities.get(i);
                    applyEntityChange(level, ec, ec.oldNbt());
                }
            }
        }
    }

    public static void setBlockStateFast(ServerLevel level, BlockPos pos, BlockState state, int flags) {
        if (!level.isInWorldBounds(pos)) return;
        BlockState cur = level.getBlockState(pos);
        if (cur.hasBlockEntity() && !cur.is(state.getBlock())) {
            BlockEntity existing = level.getBlockEntity(pos);
            if (existing != null) {
                Clearable.tryClear(existing);
                level.removeBlockEntity(pos);
            }
        }
        level.setBlock(pos, state, flags);
    }

    private static void restoreBlockEntityOnly(ServerLevel level, BlockPos pos, @Nullable CompoundTag beNbt) {
        if (beNbt == null || !level.isInWorldBounds(pos)) return;
        BlockEntity created = level.getBlockEntity(pos);
        if (created != null) {
            CompoundTag copy = beNbt.copy();
            copy.putInt("x", pos.getX());
            copy.putInt("y", pos.getY());
            copy.putInt("z", pos.getZ());
            created.load(copy);
            created.setChanged();
            BlockState state = level.getBlockState(pos);
            level.sendBlockUpdated(pos, state, state, Block.UPDATE_CLIENTS);
        }
    }

    private static void applyEntityChange(ServerLevel level, EntityChange change, @Nullable CompoundTag targetNbt) {
        UUID uuid = change.uuid();
        Entity existing = level.getEntity(uuid);
        if (change.blueprint() && change.oldNbt()!=null && targetNbt!=null) {
            // Reverse the transform only. Reloading a full snapshot would restore extracted cargo.
            if (existing==null || existing.isRemoved()) return;
            var pos = targetNbt.getList("Pos", Tag.TAG_DOUBLE);
            var rot = targetNbt.getList("Rotation", Tag.TAG_FLOAT);
            existing.moveTo(pos.getDouble(0),pos.getDouble(1),pos.getDouble(2),rot.getFloat(0),rot.getFloat(1));
            if (existing instanceof net.minecraft.world.entity.Display display) DisplayCollisionUtil.refresh(display);
            return;
        }
        if (targetNbt == null) {
            if (existing instanceof net.minecraft.world.entity.Display d) DisplayCollisionUtil.forget(d);
            if (existing != null) existing.discard();
            return;
        }
        CompoundTag copy = targetNbt.copy();
        if (existing != null) {
            if (existing instanceof net.minecraft.world.entity.Display && !copy.contains("ForgeData"))
                copy.put("ForgeData",new CompoundTag());
            existing.load(copy);
            if (existing instanceof net.minecraft.world.entity.Display d) DisplayCollisionUtil.refresh(d);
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

    /** State-only edits keep the live block entity. Only replacements own a snapshot. */
    static void setManualBlock(ServerLevel level, BlockPos pos, BlockState state, int flags,
                               List<BlockChange> changes) {
        BlockState old = level.getBlockState(pos);
        if (old == state) return;
        boolean sameBlock = old.is(state.getBlock());
        CompoundTag before = !sameBlock && old.hasBlockEntity() ? captureBlockEntityNbt(level, pos) : null;
        if (old.hasBlockEntity() && !sameBlock && before == null) return;
        setBlockRaw(level, pos, state, null, flags);
        BlockState after = level.getBlockState(pos);
        if (after == old) return;
        CompoundTag placed = !sameBlock && after.hasBlockEntity() ? captureBlockEntityNbt(level, pos) : null;
        changes.add(new BlockChange(pos, old, before, after, placed));
    }

    /**
     * Safely writes a BlockState (+ optional BlockEntity NBT) without spilling container loot on the ground.
     */
    public static void setBlockRaw(ServerLevel level, BlockPos pos, BlockState state,
                                   @Nullable CompoundTag beNbt, int flags) {
        trySetBlockRaw(level, pos, state, beNbt, flags);
    }

    private static boolean trySetBlockRaw(ServerLevel level, BlockPos pos, BlockState state,
                                          @Nullable CompoundTag beNbt, int flags) {
        if (state == null || !level.isInWorldBounds(pos)) return false;
        if (beNbt != null && !BlueprintPlacement.validType(state, beNbt)) return false;
        BlockState cur = level.getBlockState(pos);
        try {
            if (cur.hasBlockEntity() && !cur.is(state.getBlock())) {
                BlockEntity existing = level.getBlockEntity(pos);
                if (existing == null) return false;
                Clearable.tryClear(existing);
                level.removeBlockEntity(pos);
            }
            if (cur != state && !level.setBlock(pos, state, flags)) return false;
            if (level.getBlockState(pos) != state) return false;
            if (state.hasBlockEntity() && level.getBlockEntity(pos) == null) return false;
            if (beNbt != null) {
                restoreBlockEntityOnly(level, pos, beNbt);
                if (!BlueprintPlacement.verified(beNbt, captureBlockEntityNbt(level, pos))) return false;
            }
            return true;
        } catch (RuntimeException badData) {
            WorldSculptMod.LOGGER.warn("WorldSculpt write failed at {} ({})", pos, state, badData);
            return false;
        }
    }

    @Nullable
    public static CompoundTag captureBlockEntityNbt(ServerLevel level, BlockPos pos) {
        BlockEntity be = level.getBlockEntity(pos);
        if (be == null) return null;
        try {
            return be.saveWithFullMetadata();
        } catch (Throwable t) {
            WorldSculptMod.LOGGER.warn("WorldSculpt captureBlockEntityNbt failed at {}: {}", pos, t.toString());
            return null;
        }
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
     * Zero-object-overhead primitive EditBatch:
     * appends (posLong, oldPaletteIdx, newPaletteIdx) into dynamic primitive arrays,
     * prevents container loot spills, supports up to 20M blocks, and auto-Gzip-compresses on commit!
     */
    public static final class EditBatch {
        private final ServerLevel level;
        private final int flags;
        private final List<BlockState> palette = new ArrayList<>(64);
        private final Map<BlockState, Integer> paletteLookup = new HashMap<>(64);
        private long[] posArr = new long[1024];
        private int[] oldIdxArr = new int[1024];
        private int[] newIdxArr = new int[1024];
        private int count = 0;

        private final List<BeChange> beChanges = new ArrayList<>();
        private final List<BiomeChange> biomeChanges = new ArrayList<>();
        private final List<EntityChange> entityChanges = new ArrayList<>();
        private final Set<LevelChunk> dirtyBiomeChunks = new HashSet<>();
        private boolean hitLimit = false;
        private int protectedCells, failedWrites, unsupported;
        private final boolean updateCircuit;
        private boolean pastedCircuit;
        @Nullable private ServerPlayer actor;

        EditBatch owner(ServerPlayer owner) {
            actor = owner;
            return this;
        }

        @Nullable
        UUID actorId() {
            return actor != null ? actor.getUUID() : null;
        }

        private int spawned, entityTotal;
        void entityResult(int count, int total) { spawned = count; entityTotal = total; }

        String pasteReport() {
            return (protectedCells == 0 ? "" : "，保留原方块实体 " + protectedCells + " 格")
                    + (unsupported == 0 ? "" : "，跳过瞬态或不兼容数据 " + unsupported + " 格")
                    + (failedWrites == 0 ? "" : "，写入失败 " + failedWrites + " 格")
                    + (entityTotal == 0 ? "" : "，实体 " + spawned + "/" + entityTotal);
        }

        boolean pasteBlock(BlockPos pos, BlockState state, @Nullable CompoundTag nbt, boolean transformed, boolean sliced) {
            UUID actorId = actor != null ? actor.getUUID() : null;
            if (!level.isInWorldBounds(pos) || !level.isLoaded(pos) || !level.getWorldBorder().isWithinBounds(pos)
                    || LargeEditScheduler.isLockedByOther(level.dimension(), pos, actorId)
                    || actor != null && !level.mayInteract(actor, pos)) {
                failedWrites++;
                return false;
            }
            var old = level.getBlockState(pos);
            // Even an empty destination may be the result of extraction from a previous paste.
            if (old.hasBlockEntity()) {
                protectedCells++;
                return false;
            }
            if (BlueprintPlacement.transientPart(state) || BlueprintPlacement.transientPart(old)
                    || transformed && !net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(state.getBlock()).getNamespace().equals("minecraft")
                    || nbt != null && (nbt.contains("LootTable") || nbt.contains("ForgeCaps")
                        || (sliced || actor == null || !actor.isCreative()) && BlueprintPlacement.hasInventoryData(nbt))) {
                unsupported++;
                return false;
            }
            state = BlueprintPlacement.idle(state);
            if (state.is(net.minecraft.world.level.block.Blocks.COMPARATOR) && nbt != null) {
                nbt = nbt.copy();
                nbt.putInt("OutputSignal", 0);
            }
            if (old == state && nbt == null) return false;
            if (!setBlock(pos, state, nbt)) {
                failedWrites++;
                return false;
            }
            pastedCircuit |= updateCircuit && BlueprintPlacement.circuit(state);
            return true;
        }

        private void finishCircuit() {
            if (!pastedCircuit) return;
            pastedCircuit = false;
            BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
            // Step 1: Resolve redstone wire connections before evaluating signals
            for (int i = 0; i < count; i++) {
                var state = palette.get(newIdxArr[i]);
                if (!state.is(net.minecraft.world.level.block.Blocks.REDSTONE_WIRE)) continue;
                pos.set(posArr[i]);
                if (level.isLoaded(pos) && level.getBlockState(pos).is(state.getBlock())) {
                    BlueprintPlacement.refreshWireShape(level, pos.immutable(), level.getBlockState(pos));
                }
            }
            // Step 2: Refresh passive circuits and powered/activator/detector rails while locking blueprint RailShape
            for (int i = 0; i < count; i++) {
                var state = palette.get(newIdxArr[i]);
                if (!BlueprintPlacement.isPassiveCircuit(state) && !BlueprintPlacement.isRail(state)) continue;
                pos.set(posArr[i]);
                if (level.isLoaded(pos) && level.getBlockState(pos).is(state.getBlock())) {
                    BlueprintPlacement.refreshPassive(level, pos.immutable(), state);
                }
            }
            // Step 3: Keep pasted observers quiet so neighbor updates from paste do not trigger false pulses
            for (int i = 0; i < count; i++) {
                var state = palette.get(newIdxArr[i]);
                if (!BlueprintPlacement.isObserver(state)) continue;
                pos.set(posArr[i]);
                if (level.isLoaded(pos)) {
                    BlueprintPlacement.stabilizeObserver(level, pos.immutable());
                }
            }
            // Step 4: Refresh actuators (pistons/dispensers/droppers) only after passive signals and observers settle
            for (int i = 0; i < count; i++) {
                var state = palette.get(newIdxArr[i]);
                if (!BlueprintPlacement.isActuator(state)) continue;
                pos.set(posArr[i]);
                if (level.isLoaded(pos) && level.getBlockState(pos).is(state.getBlock())) {
                    BlueprintPlacement.refreshActuator(level, pos.immutable(), state);
                }
            }
            // Keep immediate connection changes in history; later external changes still veto replay.
            for (int i = 0; i < count; i++) {
                var state = palette.get(newIdxArr[i]);
                if (!BlueprintPlacement.circuit(state)) continue;
                pos.set(posArr[i]);
                if (!level.isLoaded(pos)) continue;
                var live = level.getBlockState(pos);
                if (live.is(state.getBlock())) newIdxArr[i] = internPalette(palette, paletteLookup, live);
            }
        }

        public EditBatch(ServerLevel level, boolean suppressNeighborUpdates) {
            this.level = level;
            this.updateCircuit = !suppressNeighborUpdates;
            this.flags = Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE;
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
            return count;
        }

        public List<BlockPos> snapshotChangedPositions() {
            List<BlockPos> out = new ArrayList<>(count);
            for (int i = 0; i < count; i++) {
                out.add(BlockPos.of(posArr[i]));
            }
            return out;
        }

        public void addEntityChange(EntityChange ec) {
            if (ec != null) entityChanges.add(ec);
        }

        /** Change only the state of a live container, without clearing its inventory or capabilities. */
        boolean editProperties(BlockPos pos, BlockState dry) {
            UUID actorId = actor != null ? actor.getUUID() : null;
            if (!level.isInWorldBounds(pos) || !level.isLoaded(pos)
                    || LargeEditScheduler.isLockedByOther(level.dimension(), pos, actorId)) return false;
            BlockState old = level.getBlockState(pos);
            if (!old.is(dry.getBlock()) || old == dry || count >= MAX_CHANGED_BLOCKS) return false;
            if (!old.hasBlockEntity()) return setBlock(pos, dry);
            if (level.getBlockEntity(pos) == null || !level.setBlock(pos, dry, flags)) return false;
            ensureCapacity(count + 1);
            posArr[count] = pos.asLong();
            oldIdxArr[count] = internPalette(palette, paletteLookup, old);
            newIdxArr[count++] = internPalette(palette, paletteLookup, dry);
            // Replay the property only. Inventory changes made after the edit must survive undo.
            return true;
        }

        public boolean setBlock(BlockPos pos, BlockState newState) {
            return setBlock(pos, newState, null);
        }

        public boolean setBlock(BlockPos pos, BlockState newState, @Nullable CompoundTag newBeNbt) {
            UUID actorId = actor != null ? actor.getUUID() : null;
            if (!level.isInWorldBounds(pos) || !level.isLoaded(pos)
                    || LargeEditScheduler.isLockedByOther(level.dimension(), pos, actorId)) return false;
            if (count >= MAX_CHANGED_BLOCKS) {
                hitLimit = true;
                return false;
            }
            BlockState oldState = level.getBlockState(pos);
            if (newBeNbt == null && oldState.is(newState.getBlock())) {
                if (oldState == newState) return false;
                if (oldState.hasBlockEntity()) return editProperties(pos, newState);
            }
            CompoundTag oldBe = oldState.hasBlockEntity() ? captureBlockEntityNbt(level, pos) : null;
            if (oldState.hasBlockEntity() && oldBe == null) return false;
            long posLong = pos.asLong();
            if (!trySetBlockRaw(level, pos, newState, newBeNbt, flags)) {
                BlockState live = level.getBlockState(pos);
                if (live == newState || live == oldState) {
                    if (live != oldState) setBlockStateFast(level, pos, oldState, flags);
                    if (oldBe != null && !sameSnapshot(captureBlockEntityNbt(level, pos), oldBe))
                        restoreBlockEntityOnly(level, pos, oldBe);
                }
                return false;
            }

            ensureCapacity(count + 1);
            posArr[count] = posLong;
            oldIdxArr[count] = internPalette(palette, paletteLookup, oldState);
            newIdxArr[count] = internPalette(palette, paletteLookup, newState);
            count++;

            // Use the actual saved form (including defaults inserted by the block entity).
            CompoundTag placed = newState.hasBlockEntity() ? captureBlockEntityNbt(level, pos) : null;
            if (oldBe != null || placed != null) {
                beChanges.add(new BeChange(posLong, oldBe, placed, count - 1));
            }
            return true;
        }

        private void ensureCapacity(int needed) {
            if (needed <= posArr.length) return;
            int nextCap = Math.min(MAX_CHANGED_BLOCKS, Math.max(needed, posArr.length + (posArr.length >> 1)));
            if (nextCap < needed) nextCap = needed;
            posArr = Arrays.copyOf(posArr, nextCap);
            oldIdxArr = Arrays.copyOf(oldIdxArr, nextCap);
            newIdxArr = Arrays.copyOf(newIdxArr, nextCap);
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

        void rollback() {
            rollbackDetailed();
        }

        RollbackSummary rollbackDetailed() {
            int restored = 0;
            int skippedConflicts = 0;
            int skippedUnloaded = 0;
            // Reverse the actual prefix, including repeated positions in overlapping moves.
            for (int i = count - 1; i >= 0; --i) {
                BlockPos p = BlockPos.of(posArr[i]);
                try {
                    if (!level.isLoaded(p)) {
                        skippedUnloaded++;
                        continue;
                    }
                    if (replayBlock(level, p, palette.get(newIdxArr[i]), palette.get(oldIdxArr[i]), flags,
                            snapshotAt(beChanges, i), false, true)) {
                        restored++;
                    } else {
                        skippedConflicts++;
                    }
                } catch (RuntimeException ex) {
                    skippedConflicts++;
                    WorldSculptMod.LOGGER.warn("Rollback skipped conflict at {}: {}", p, ex.toString());
                }
            }
            for (int i = entityChanges.size() - 1; i >= 0; --i) {
                try {
                    EntityChange change = entityChanges.get(i);
                    applyEntityChange(level, change, change.oldNbt());
                } catch (RuntimeException ex) {
                    WorldSculptMod.LOGGER.warn("Rollback skipped entity change {}: {}", i, ex.toString());
                }
            }
            return new RollbackSummary(count, restored, skippedConflicts, skippedUnloaded);
        }

        public int commitBrushStroke(ServerPlayer player, String brushKey, String historyLabel) {
            if (!dirtyBiomeChunks.isEmpty()) {
                level.getChunkSource().chunkMap.resendBiomesForChunks(new ArrayList<>(dirtyBiomeChunks));
            }
            if (count > 0 || !biomeChanges.isEmpty() || !entityChanges.isEmpty()) {
                CompactBlockLog log = CompactBlockLog.fromArrays(palette, posArr, oldIdxArr, newIdxArr, count, beChanges);
                EditRecord rec = new EditRecord(
                        level.dimension(),
                        historyLabel,
                        log,
                        new ArrayList<>(biomeChanges),
                        new ArrayList<>(entityChanges)
                );
                pushBrushRecord(player, rec, brushKey);
            }
            return count;
        }

        public int commit(ServerPlayer player, String historyLabel) {
            finishCircuit();
            if (!dirtyBiomeChunks.isEmpty()) {
                level.getChunkSource().chunkMap.resendBiomesForChunks(new ArrayList<>(dirtyBiomeChunks));
            }
            if (count > 0 || !biomeChanges.isEmpty() || !entityChanges.isEmpty()) {
                CompactBlockLog log = CompactBlockLog.fromArrays(palette, posArr, oldIdxArr, newIdxArr, count, beChanges);
                EditRecord rec = new EditRecord(
                        level.dimension(),
                        historyLabel,
                        log,
                        new ArrayList<>(biomeChanges),
                        new ArrayList<>(entityChanges)
                );
                pushRecord(player, rec);
            }
            return count;
        }
    }
}
