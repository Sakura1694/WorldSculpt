package com.worldsculpt.server;

import com.worldsculpt.WorldSculptMod;
import com.worldsculpt.common.TransformUtil;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Tick-sliced server task scheduler for multi-million-block Blueprint Paste, Flood Fill,
 * Survival Projection Fill, and Undo/Redo.
 * - Keeps server tick time under ~28ms (up to 60,000 block writes/tick)
 * - Enforces cross-player / cross-task region write leases to prevent overlapping corruption
 * - Safely aborts and rolls back on disconnect, dimension change, chunk unload, exception, or server stop
 * - Records active jobs in LargeEditJournalStorage so abnormal crashes are surfaced on restart
 */
public final class LargeEditScheduler {
    private static final int MAX_OPS_PER_TICK = 60_000;
    private static final long MAX_NANOS_PER_TICK = 28_000_000L; // 28 ms budget per server tick

    public record RegionLease(
            String taskId,
            UUID ownerId,
            ResourceKey<Level> dimension,
            int minX, int minY, int minZ,
            int maxX, int maxY, int maxZ,
            String kind
    ) {
        public RegionLease {
            int x0 = Math.min(minX, maxX), x1 = Math.max(minX, maxX);
            int y0 = Math.min(minY, maxY), y1 = Math.max(minY, maxY);
            int z0 = Math.min(minZ, maxZ), z1 = Math.max(minZ, maxZ);
            minX = x0; maxX = x1;
            minY = y0; maxY = y1;
            minZ = z0; maxZ = z1;
        }

        public BlockPos minPos() { return new BlockPos(minX, minY, minZ); }
        public BlockPos maxPos() { return new BlockPos(maxX, maxY, maxZ); }

        public boolean intersects(ResourceKey<Level> dim, int aMinX, int aMinY, int aMinZ,
                                  int aMaxX, int aMaxY, int aMaxZ) {
            if (!dimension.equals(dim)) return false;
            return minX <= aMaxX && maxX >= aMinX
                    && minY <= aMaxY && maxY >= aMinY
                    && minZ <= aMaxZ && maxZ >= aMinZ;
        }

        public boolean intersects(RegionLease other) {
            return intersects(other.dimension, other.minX, other.minY, other.minZ,
                    other.maxX, other.maxY, other.maxZ);
        }

        public boolean containsPoint(ResourceKey<Level> dim, BlockPos pos) {
            if (!dimension.equals(dim)) return false;
            int x = pos.getX(), y = pos.getY(), z = pos.getZ();
            return x >= minX && x <= maxX && y >= minY && y <= maxY && z >= minZ && z <= maxZ;
        }

        public boolean intersectsChunk(ResourceKey<Level> dim, int chunkX, int chunkZ) {
            if (!dimension.equals(dim)) return false;
            int cMinX = chunkX << 4;
            int cMaxX = cMinX + 15;
            int cMinZ = chunkZ << 4;
            int cMaxZ = cMinZ + 15;
            return minX <= cMaxX && maxX >= cMinX && minZ <= cMaxZ && maxZ >= cMinZ;
        }
    }

    interface TickTask {
        /** Returns true when finished. */
        boolean step(MinecraftServer server);
        void onAbort(MinecraftServer server);
        int percent();
        default List<RegionLease> leases() { return List.of(); }
        @Nullable default String taskId() { return null; }
    }

    private static final Object LOCK = new Object();
    private static final Map<UUID, TickTask> ACTIVE_TASKS = new ConcurrentHashMap<>();
    private static final List<RegionLease> ACTIVE_LEASES = new CopyOnWriteArrayList<>();

    private LargeEditScheduler() {}

    static boolean enqueue(UUID id, TickTask task) {
        synchronized (LOCK) {
            if (ACTIVE_TASKS.containsKey(id)) return false;
            List<RegionLease> requested = task.leases();
            for (RegionLease req : requested) {
                for (RegionLease active : ACTIVE_LEASES) {
                    if (active.intersects(req)) {
                        throw new IllegalStateException("该区域正有其他分帧建造/回放任务执行，已拒绝重叠编辑");
                    }
                }
            }
            ACTIVE_TASKS.put(id, task);
            if (!requested.isEmpty()) {
                ACTIVE_LEASES.addAll(requested);
            }
            return true;
        }
    }

    private static void removeTaskAndLeases(UUID id, TickTask task) {
        synchronized (LOCK) {
            ACTIVE_TASKS.remove(id, task);
            String tid = task.taskId();
            if (tid != null && !tid.isEmpty()) {
                ACTIVE_LEASES.removeIf(l -> tid.equals(l.taskId()));
            } else {
                List<RegionLease> taskLeases = task.leases();
                if (!taskLeases.isEmpty()) {
                    ACTIVE_LEASES.removeAll(taskLeases);
                }
            }
        }
    }

    public static boolean hasActiveTask(UUID playerId) {
        return ACTIVE_TASKS.containsKey(playerId);
    }

    public static int getActivePercent(UUID playerId) {
        TickTask t = ACTIVE_TASKS.get(playerId);
        return t != null ? t.percent() : 0;
    }

    public static boolean hasRegionConflict(ResourceKey<Level> dim, BlockPos min, BlockPos max, @Nullable UUID ignoreOwner) {
        if (ACTIVE_LEASES.isEmpty() || dim == null || min == null || max == null) return false;
        int x0 = Math.min(min.getX(), max.getX()), x1 = Math.max(min.getX(), max.getX());
        int y0 = Math.min(min.getY(), max.getY()), y1 = Math.max(min.getY(), max.getY());
        int z0 = Math.min(min.getZ(), max.getZ()), z1 = Math.max(min.getZ(), max.getZ());
        for (RegionLease lease : ACTIVE_LEASES) {
            if (ignoreOwner != null && lease.ownerId().equals(ignoreOwner)) continue;
            if (lease.intersects(dim, x0, y0, z0, x1, y1, z1)) return true;
        }
        return false;
    }

    public static boolean isLockedByOther(ResourceKey<Level> dim, BlockPos pos, @Nullable UUID actorId) {
        if (ACTIVE_LEASES.isEmpty() || dim == null || pos == null) return false;
        for (RegionLease lease : ACTIVE_LEASES) {
            if (actorId != null && lease.ownerId().equals(actorId)) continue;
            if (lease.containsPoint(dim, pos)) return true;
        }
        return false;
    }

    static int activeLeaseCount() {
        return ACTIVE_LEASES.size();
    }

    static void clearAllForTest() {
        synchronized (LOCK) {
            ACTIVE_TASKS.clear();
            ACTIVE_LEASES.clear();
        }
    }

    public static void cleanupPlayer(UUID playerId, @Nullable MinecraftServer server) {
        TickTask t;
        synchronized (LOCK) {
            t = ACTIVE_TASKS.remove(playerId);
            if (t != null) {
                String tid = t.taskId();
                if (tid != null && !tid.isEmpty()) {
                    ACTIVE_LEASES.removeIf(l -> tid.equals(l.taskId()));
                } else {
                    ACTIVE_LEASES.removeIf(l -> playerId.equals(l.ownerId()));
                }
            }
        }
        if (t != null && server != null) {
            try {
                t.onAbort(server);
            } catch (Throwable ex) {
                WorldSculptMod.LOGGER.error("Failed to abort tick task for player {}", playerId, ex);
            }
        }
    }

    /**
     * Aborts and rolls back any active tick-sliced task whose leased region overlaps an unloading chunk.
     */
    public static void onChunkUnload(ServerLevel level, int chunkX, int chunkZ) {
        if (ACTIVE_LEASES.isEmpty() || level == null) return;
        ResourceKey<Level> dim = level.dimension();
        List<Map.Entry<UUID, TickTask>> impacted = new ArrayList<>();
        synchronized (LOCK) {
            Iterator<Map.Entry<UUID, TickTask>> it = ACTIVE_TASKS.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<UUID, TickTask> entry = it.next();
                TickTask task = entry.getValue();
                boolean hit = false;
                for (RegionLease lease : task.leases()) {
                    if (lease.intersectsChunk(dim, chunkX, chunkZ)) {
                        hit = true;
                        break;
                    }
                }
                if (hit) {
                    it.remove();
                    String tid = task.taskId();
                    if (tid != null && !tid.isEmpty()) {
                        ACTIVE_LEASES.removeIf(l -> tid.equals(l.taskId()));
                    } else {
                        ACTIVE_LEASES.removeAll(task.leases());
                    }
                    impacted.add(entry);
                }
            }
        }
        MinecraftServer server = level.getServer();
        for (Map.Entry<UUID, TickTask> entry : impacted) {
            try {
                entry.getValue().onAbort(server);
            } catch (Throwable ex) {
                WorldSculptMod.LOGGER.error("Chunk-unload abort failed for task owned by {}", entry.getKey(), ex);
            }
            if (server != null && server.getPlayerList() != null) {
                ServerPlayer sp = server.getPlayerList().getPlayer(entry.getKey());
                if (sp != null) {
                    ServerEvents.syncPlayerState(sp, "分帧任务所涉区块已卸载，已安全中止并回退已写入部分", true);
                }
            }
        }
    }

    /**
     * Cleanly aborts and rolls back every active tick-sliced task before server shutdown.
     */
    public static void onServerStopping(@Nullable MinecraftServer server) {
        List<Map.Entry<UUID, TickTask>> remaining;
        synchronized (LOCK) {
            if (ACTIVE_TASKS.isEmpty() && ACTIVE_LEASES.isEmpty()) return;
            remaining = new ArrayList<>(ACTIVE_TASKS.entrySet());
            ACTIVE_TASKS.clear();
            ACTIVE_LEASES.clear();
        }
        for (Map.Entry<UUID, TickTask> entry : remaining) {
            try {
                entry.getValue().onAbort(server);
            } catch (Throwable ex) {
                WorldSculptMod.LOGGER.error("Server-stop abort failed for task owned by {}", entry.getKey(), ex);
            }
        }
    }

    public static void tick(MinecraftServer server) {
        if (ACTIVE_TASKS.isEmpty()) return;
        List<Map.Entry<UUID, TickTask>> snapshot;
        synchronized (LOCK) {
            snapshot = new ArrayList<>(ACTIVE_TASKS.entrySet());
        }
        for (Map.Entry<UUID, TickTask> entry : snapshot) {
            UUID playerId = entry.getKey();
            TickTask task = entry.getValue();
            if (ACTIVE_TASKS.get(playerId) != task) continue;
            try {
                if (task.step(server)) {
                    removeTaskAndLeases(playerId, task);
                }
            } catch (Throwable ex) {
                removeTaskAndLeases(playerId, task);
                try {
                    task.onAbort(server);
                } catch (Throwable abortEx) {
                    WorldSculptMod.LOGGER.error("Abort handler failed for player {}", playerId, abortEx);
                }
                if (server != null && server.getPlayerList() != null) {
                    ServerPlayer sp = server.getPlayerList().getPlayer(playerId);
                    if (sp != null) {
                        ServerEvents.syncPlayerState(sp, "分帧任务异常中断: " + ex.getMessage(), true);
                    }
                }
            }
        }
    }

    private static void checkUnreconciledJournal(@Nullable MinecraftServer server, List<RegionLease> leases) {
        LargeEditJournalStorage journal = LargeEditJournalStorage.get(server);
        if (journal == null) return;
        for (RegionLease lease : leases) {
            if (journal.hasUnreconciledInRegion(lease.dimension(), lease.minX(), lease.minY(), lease.minZ(),
                    lease.maxX(), lease.maxY(), lease.maxZ())) {
                throw new IllegalStateException("该区域存在上次异常停服未核对的分帧记录，请检查现场并执行 /ws recovery clear 后再操作");
            }
        }
    }

    static void enqueueFlood(ServerPlayer player, ServerLevel level, SculptHistory.EditBatch batch,
                             BlockPos start, int radius, int depth, java.util.function.Predicate<BlockPos> fillable,
                             java.util.function.Consumer<BlockPos> place) {
        String taskId = "flood-" + UUID.randomUUID().toString().substring(0, 8);
        RegionLease lease = new RegionLease(
                taskId, player.getUUID(), level.dimension(),
                start.getX() - radius, start.getY() - depth, start.getZ() - radius,
                start.getX() + radius, start.getY(), start.getZ() + radius,
                "FLOOD"
        );
        checkUnreconciledJournal(level.getServer(), List.of(lease));
        TickTask floodTask = new TickTask() {
            final java.util.ArrayDeque<BlockPos> queue = new java.util.ArrayDeque<>(List.of(start));
            final java.util.Set<BlockPos> seen = new java.util.HashSet<>(List.of(start));
            boolean closed = false;

            @Override public String taskId() { return taskId; }
            @Override public List<RegionLease> leases() { return List.of(lease); }
            @Override public int percent() { return Math.min(99, seen.size() * 100 / Math.max(1, (2 * radius + 1) * (2 * radius + 1) * Math.max(1, depth))); }

            @Override
            public void onAbort(@Nullable MinecraftServer server) {
                if (closed) return;
                closed = true;
                SculptHistory.RollbackSummary rb = batch.rollbackDetailed();
                LargeEditJournalStorage journal = LargeEditJournalStorage.get(server != null ? server : level.getServer());
                if (journal != null) {
                    journal.markRolledBack(taskId, rb.skippedConflicts(), rb.skippedUnloaded(), "灌填任务中止");
                }
            }

            @Override
            public boolean step(MinecraftServer server) {
                if (player.serverLevel() != level || !player.isAlive() || !ServerEvents.hasBuilderPermission(player)) {
                    onAbort(server);
                    return true;
                }
                long until = System.nanoTime() + 6_000_000;
                for (int i = 0; i < 2048 && !queue.isEmpty() && System.nanoTime() < until; i++) {
                    BlockPos p = queue.remove();
                    try {
                        if (!level.isInWorldBounds(p) || !level.isLoaded(p) || !fillable.test(p)) continue;
                        place.accept(p);
                    } catch (RuntimeException failure) {
                        onAbort(server);
                        throw failure;
                    }
                    for (var dir : net.minecraft.core.Direction.values()) {
                        if (dir == net.minecraft.core.Direction.UP) continue;
                        BlockPos next = p.relative(dir);
                        int dx = next.getX() - start.getX(), dz = next.getZ() - start.getZ();
                        if (dx * dx + dz * dz <= radius * radius && start.getY() - next.getY() < depth && seen.add(next)) queue.add(next);
                    }
                }
                if (!queue.isEmpty()) return false;
                closed = true;
                int count = batch.commit(player, "灌填笔刷");
                LargeEditJournalStorage journal = LargeEditJournalStorage.get(server);
                if (journal != null) journal.markCompleted(taskId);
                ServerEvents.syncPlayerState(player, "灌填完成，共 " + count + " 格", false);
                return true;
            }
        };
        if (!enqueue(player.getUUID(), floodTask)) {
            throw new IllegalStateException("已存在执行中的大型任务");
        }
        LargeEditJournalStorage journal = LargeEditJournalStorage.get(level.getServer());
        if (journal != null) {
            journal.recordStart(new LargeEditJournalStorage.JournalEntry(
                    taskId, player.getUUID(), "FLOOD", level.dimension(),
                    lease.minPos(), lease.maxPos(), false, 0,
                    LargeEditJournalStorage.EntryStatus.RUNNING, "", System.currentTimeMillis()
            ));
        }
    }

    public static void enqueuePaste(ServerPlayer player, ServerLevel level, SculptClipboard clipboard,
                                    BlockPos targetPos, int rotYSteps, boolean flipX, boolean flipZ,
                                    boolean ignoreAir, boolean cutMove, @Nullable SculptRegion cutSource,
                                    BlockPos anchorLocal) {
        boolean suppressUpdates = ServerEvents.getCaps(player).noUpdates;
        PasteTask task = new PasteTask(
                player.getUUID(), level, clipboard, targetPos.immutable(),
                Math.floorMod(rotYSteps, 4), flipX, flipZ, ignoreAir, cutMove, cutSource, anchorLocal.immutable(), suppressUpdates);
        checkUnreconciledJournal(level.getServer(), task.leases());
        if (!enqueue(player.getUUID(), task)) {
            throw new IllegalStateException("已存在执行中的大型任务");
        }
        task.recordJournalStart(level.getServer());
    }

    public static void enqueueUndoRedo(ServerPlayer player, ServerLevel level,
                                       SculptHistory.EditRecord record, boolean isRedo) {
        UndoRedoTask task = new UndoRedoTask(player.getUUID(), level, record, isRedo);
        checkUnreconciledJournal(level.getServer(), task.leases());
        if (!enqueue(player.getUUID(), task)) {
            throw new IllegalStateException("已存在执行中的大型任务");
        }
        task.recordJournalStart(level.getServer());
    }

    // ==================== TICK-SLICED BLUEPRINT PASTE TASK ====================

    private static final class PasteTask implements TickTask {
        private final String taskId;
        private final UUID playerId;
        private final ServerLevel level;
        private final SculptClipboard cb;
        private final BlockPos targetPos;
        private final int steps;
        private final boolean flipX;
        private final boolean flipZ;
        private final boolean ignoreAir;
        private final boolean cutMove;
        private final int originX, originY, originZ;
        private final SculptHistory.EditBatch batch;
        private final List<RegionLease> leases;

        // Phase 0: optional Cut-Move source clear
        private int cutCursor = 0;

        // Phase 1: two-pass clipboard (pass 0 = support blocks, pass 1 = attached/dynamic redstone)
        private final long totalCells;
        private long scannedCells = 0;
        private int pastePass = 0;
        private int curY = 0, curZ = 0, curX = 0;
        private int ticksRun = 0;
        private boolean committed = false;

        PasteTask(UUID playerId, ServerLevel level, SculptClipboard cb, BlockPos targetPos,
                  int steps, boolean flipX, boolean flipZ, boolean ignoreAir, boolean cutMove,
                  @Nullable SculptRegion cutSource, BlockPos anchorLocal, boolean suppressUpdates) {
            this.taskId = (cutMove ? "move-" : "paste-") + UUID.randomUUID().toString().substring(0, 8);
            this.playerId = playerId;
            this.level = level;
            this.cb = cb;
            this.targetPos = targetPos;
            this.steps = steps;
            this.flipX = flipX;
            this.flipZ = flipZ;
            this.ignoreAir = ignoreAir;
            this.cutMove = cutMove;

            BlockPos tAnchor = TransformUtil.apply(
                    anchorLocal.getX(), anchorLocal.getY(), anchorLocal.getZ(), steps, flipX, flipZ);
            this.originX = targetPos.getX() - tAnchor.getX();
            this.originY = targetPos.getY() - tAnchor.getY();
            this.originZ = targetPos.getZ() - tAnchor.getZ();
            this.batch = new SculptHistory.EditBatch(level, suppressUpdates);
            long estimate = (ignoreAir ? cb.getNonAirCount() : cb.getVolume())
                    + (cutMove ? cb.getNonAirCount() : 0L);
            if (estimate > SculptHistory.MAX_CHANGED_BLOCKS)
                throw new IllegalArgumentException("改动超出撤销容量，请分区粘贴");

            BlockPos min = TransformUtil.computeMinTransformedCorner(cb.sizeX, cb.sizeY, cb.sizeZ, steps, flipX, flipZ)
                    .offset(originX, originY, originZ);
            BlockPos size = TransformUtil.computeTransformedSize(cb.sizeX, cb.sizeY, cb.sizeZ, steps);
            BlockPos max = min.offset(size.getX() - 1, size.getY() - 1, size.getZ() - 1);

            List<RegionLease> leaseList = new ArrayList<>(cutMove ? 2 : 1);
            leaseList.add(new RegionLease(taskId, playerId, level.dimension(),
                    min.getX(), min.getY(), min.getZ(), max.getX(), max.getY(), max.getZ(),
                    cutMove ? "CUT_MOVE_DEST" : "PASTE"));

            if (cutMove) {
                if (cutSource == null || !cutSource.isDefined())
                    throw new IllegalArgumentException("剪切源失效，请重新选择");
                if (!level.isInWorldBounds(min) || !level.isInWorldBounds(max)
                        || !level.getWorldBorder().isWithinBounds(min) || !level.getWorldBorder().isWithinBounds(max))
                    throw new IllegalArgumentException("移动目标越界，未修改世界");
                BlockPos srcMax = cb.sourceMin.offset(cb.sizeX - 1, cb.sizeY - 1, cb.sizeZ - 1);
                leaseList.add(new RegionLease(taskId, playerId, level.dimension(),
                        cb.sourceMin.getX(), cb.sourceMin.getY(), cb.sourceMin.getZ(),
                        srcMax.getX(), srcMax.getY(), srcMax.getZ(), "CUT_MOVE_SRC"));
            }
            this.leases = List.copyOf(leaseList);
            this.totalCells = Math.max(1L, cb.getVolume() * (cutMove ? 3L : 2L));
        }

        void recordJournalStart(@Nullable MinecraftServer server) {
            LargeEditJournalStorage journal = LargeEditJournalStorage.get(server);
            if (journal == null || leases.isEmpty()) return;
            RegionLease primary = leases.get(0);
            journal.recordStart(new LargeEditJournalStorage.JournalEntry(
                    taskId, playerId, cutMove ? "CUT_MOVE" : "PASTE", level.dimension(),
                    primary.minPos(), primary.maxPos(), cutMove, 0,
                    LargeEditJournalStorage.EntryStatus.RUNNING, "", System.currentTimeMillis()
            ));
        }

        @Override public String taskId() { return taskId; }
        @Override public List<RegionLease> leases() { return leases; }

        @Override
        public int percent() {
            long done = scannedCells + cutCursor;
            return (int) Math.min(99, (done * 100L) / totalCells);
        }

        @Override
        public boolean step(MinecraftServer server) {
            ServerPlayer owner = server.getPlayerList().getPlayer(playerId);
            if (owner == null || !owner.isAlive() || owner.serverLevel() != level || !ServerEvents.hasBuilderPermission(owner))
                throw new IllegalStateException("玩家已离开或编辑权限已变化");
            long startNs = System.nanoTime();
            int writes = 0;
            int inspections = 0;

            batch.owner(owner);
            // Phase 0: Clear cut source if Cut-Move
            if (cutMove) {
                BlockState air = Blocks.AIR.defaultBlockState();
                // Walk the captured palette incrementally instead of allocating millions of positions.
                while (cutCursor < cb.getVolume()) {
                    if (cutCursor > 0 && (cutCursor & 4095) == 0 && System.nanoTime() - startNs >= MAX_NANOS_PER_TICK) {
                        notifyProgress(server, "正在检查原位置");
                        return false;
                    }
                    int index = cutCursor++;
                    int x = index % cb.sizeX, z = index / cb.sizeX % cb.sizeZ, y = index / cb.sizeX / cb.sizeZ;
                    if (cb.isAirAt(x, y, z)) continue;
                    BlockPos src = cb.sourceMin.offset(x, y, z);
                    if (!level.isLoaded(src)) {
                        throw new IllegalStateException("原位置区块未加载，已取消移动并回退");
                    }
                    BlockState expected = cb.getBlock(x, y, z);
                    if (!level.getBlockState(src).equals(expected) || (expected.hasBlockEntity()
                            && !cb.matchesBlockEntity(level, src, x, y, z))) {
                        throw new IllegalStateException("原位置已变化，已取消移动并回退");
                    }
                    if (!batch.setBlock(src, air) || !level.getBlockState(src).isAir())
                        throw new IllegalStateException("原位置无法清除，已取消移动");
                    writes++;
                    if (writes >= MAX_OPS_PER_TICK || (writes & 1023) == 0 && (System.nanoTime() - startNs) >= MAX_NANOS_PER_TICK) {
                        notifyProgress(server, "正在分帧清除原位置");
                        return false;
                    }
                }
            }

            // Phase 1: Two-pass clipboard cells (Pass 0 = support blocks, Pass 1 = attached/dynamic redstone)
            int sx = cb.sizeX, sy = cb.sizeY, sz = cb.sizeZ;
            BlockPos.MutableBlockPos worldPos = new BlockPos.MutableBlockPos();
            while (pastePass < 2) {
                boolean deferredPass = (pastePass == 1);
                while (curY < sy) {
                    while (curZ < sz) {
                        while (curX < sx) {
                            int dx = curX++, dy = curY, dz = curZ;
                            scannedCells++;
                            inspections++;

                            if (!ignoreAir || !cb.isAirAt(dx, dy, dz)) {
                                BlockState st = cb.getBlock(dx, dy, dz);
                                if (st != null && (!ignoreAir || !st.isAir())
                                        && BlueprintPlacement.isDeferredPlacement(st) == deferredPass) {
                                    BlockPos t = TransformUtil.apply(dx, dy, dz, steps, flipX, flipZ);
                                    worldPos.set(originX + t.getX(), originY + t.getY(), originZ + t.getZ());
                                    if (!level.isLoaded(worldPos)) {
                                        throw new IllegalStateException("目标区块未加载，已安全中止并回退");
                                    }
                                    BlockState transformedState = TransformUtil.transformBlockState(st, steps, flipX, flipZ);
                                    if (transformedState != null) {
                                        CompoundTag beNbt = cb.getBlockEntity(dx, dy, dz);
                                        if (cutMove && level.getBlockState(worldPos).hasBlockEntity())
                                            throw new IllegalStateException("目标含容器或方块实体，已取消移动");
                                        if (cutMove ? batch.setBlock(worldPos, transformedState, beNbt)
                                                : batch.pasteBlock(worldPos, transformedState, beNbt, steps != 0 || flipX || flipZ, true)) writes++;
                                        if (cutMove && (batch.hasHitLimit() || !level.getBlockState(worldPos).equals(transformedState)
                                                || beNbt != null && !cb.matchesBlockEntity(level, worldPos, dx, dy, dz)))
                                            throw new IllegalStateException("目标写入失败，已取消移动");
                                    }
                                }
                            }

                            if (writes >= MAX_OPS_PER_TICK
                                    || ((inspections & 4095) == 0 && (System.nanoTime() - startNs) >= MAX_NANOS_PER_TICK)) {
                                notifyProgress(server, cutMove ? "正在分帧移动建筑" : "正在分帧粘贴蓝图");
                                return false;
                            }
                        }
                        curX = 0;
                        curZ++;
                    }
                    curZ = 0;
                    curY++;
                }
                curY = 0;
                curZ = 0;
                curX = 0;
                pastePass++;
            }

            // Phase 2: Spawn saved entities & commit atomic Gzip Undo record
            List<SculptHistory.EntityChange> spawned = new ArrayList<>();
            if (cutMove) cb.moveEntities(level, originX, originY, originZ, steps, flipX, flipZ, batch);
            else if (owner.isCreative()) {
                int added = cb.pasteEntities(level, originX, originY, originZ, steps, flipX, flipZ, spawned, owner.getUUID());
                batch.entityResult(added, cb.getEntities().size() + cb.getTruncatedEntityCount());
            }
            for (SculptHistory.EntityChange ec : spawned) {
                batch.addEntityChange(ec);
            }

            finishAndCommit(server);
            return true;
        }

        private void notifyProgress(MinecraftServer server, String label) {
            ticksRun++;
            if (ticksRun % 10 == 1) {
                LargeEditJournalStorage journal = LargeEditJournalStorage.get(server);
                if (journal != null) journal.updateProgress(taskId, batch.getChangedCount());
            }
            if (ticksRun % 5 != 1) return;
            ServerPlayer sp = server.getPlayerList().getPlayer(playerId);
            if (sp != null) {
                sp.displayClientMessage(Component.literal(
                        "§b[塑界工坊] " + label + "：" + percent() + "%（已放置 " + batch.getChangedCount() + " 格）"), true);
            }
        }

        private void finishAndCommit(MinecraftServer server) {
            if (committed) return;
            ServerPlayer sp = server.getPlayerList().getPlayer(playerId);
            if (sp == null) {
                onAbort(server);
                return;
            }
            String verb = cutMove ? "移动建筑到 " : "粘贴蓝图到 ";
            String histLabel = verb + "(" + targetPos.getX() + "," + targetPos.getY() + "," + targetPos.getZ() + ")";
            int placed = batch.commit(sp, histLabel);
            committed = true;
            LargeEditJournalStorage journal = LargeEditJournalStorage.get(server);
            if (journal != null) journal.markCompleted(taskId);
            String lim = (batch.hasHitLimit() ? "（已达 2000 万单次上限）" : "") + batch.pasteReport();
            sp.displayClientMessage(Component.literal("§a[塑界工坊] " + verb + "完成！共 " + placed + " 格" + lim), true);
            ServerEvents.syncPlayerState(sp, "已" + verb + "(" + targetPos.getX() + ", " + targetPos.getY()
                    + ", " + targetPos.getZ() + ")，共 " + placed + " 格" + lim, false);
        }

        @Override
        public void onAbort(@Nullable MinecraftServer server) {
            if (!committed) {
                committed = true;
                SculptHistory.RollbackSummary rb = batch.rollbackDetailed();
                LargeEditJournalStorage journal = LargeEditJournalStorage.get(server != null ? server : level.getServer());
                if (journal != null) {
                    journal.markRolledBack(taskId, rb.skippedConflicts(), rb.skippedUnloaded(),
                            cutMove ? "分帧移动中止" : "分帧粘贴中止");
                }
            }
        }
    }

    // ==================== TICK-SLICED UNDO / REDO TASK ====================

    private static final class UndoRedoTask implements TickTask {
        private final String taskId;
        private final UUID playerId;
        private final ServerLevel level;
        private final SculptHistory.EditRecord record;
        private final boolean isRedo;
        private final SculptHistory.UnpackedBlocks unpacked;
        private final List<RegionLease> leases;
        private final int flags = Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE;
        private int processed = 0;
        private int ticksRun = 0;
        private boolean closed = false;

        UndoRedoTask(UUID playerId, ServerLevel level, SculptHistory.EditRecord record, boolean isRedo) {
            this.taskId = (isRedo ? "redo-" : "undo-") + UUID.randomUUID().toString().substring(0, 8);
            this.playerId = playerId;
            this.level = level;
            this.record = record;
            this.isRedo = isRedo;
            this.unpacked = record.blockLog.unpack();
            BlockPos[] bounds = unpacked.computeBounds();
            if (bounds != null) {
                this.leases = List.of(new RegionLease(
                        taskId, playerId, level.dimension(),
                        bounds[0].getX(), bounds[0].getY(), bounds[0].getZ(),
                        bounds[1].getX(), bounds[1].getY(), bounds[1].getZ(),
                        isRedo ? "REDO" : "UNDO"
                ));
            } else {
                this.leases = List.of();
            }
        }

        void recordJournalStart(@Nullable MinecraftServer server) {
            LargeEditJournalStorage journal = LargeEditJournalStorage.get(server);
            if (journal == null || leases.isEmpty()) return;
            RegionLease primary = leases.get(0);
            journal.recordStart(new LargeEditJournalStorage.JournalEntry(
                    taskId, playerId, isRedo ? "REDO" : "UNDO", level.dimension(),
                    primary.minPos(), primary.maxPos(), false, 0,
                    LargeEditJournalStorage.EntryStatus.RUNNING, "", System.currentTimeMillis()
            ));
        }

        @Override public String taskId() { return taskId; }
        @Override public List<RegionLease> leases() { return leases; }

        @Override
        public int percent() {
            return unpacked.count <= 0 ? 100 : (int) Math.min(99, (processed * 100L) / unpacked.count);
        }

        @Override
        public boolean step(MinecraftServer server) {
            ServerPlayer owner = server.getPlayerList().getPlayer(playerId);
            if (owner == null || !owner.isAlive() || owner.serverLevel() != level || !ServerEvents.hasBuilderPermission(owner))
                throw new IllegalStateException("玩家已离开或编辑权限已变化");
            long startNs = System.nanoTime();
            int writes = 0;
            int total = unpacked.count;
            BlockPos.MutableBlockPos mpos = new BlockPos.MutableBlockPos();

            while (processed < total) {
                int idx = isRedo ? processed : (total - 1 - processed);
                mpos.set(unpacked.posLongs[idx]);
                if (!level.isLoaded(mpos)) {
                    throw new IllegalStateException("回放区域区块未加载：" + mpos.toShortString());
                }
                BlockState st = unpacked.palette[isRedo ? unpacked.newIdx[idx] : unpacked.oldIdx[idx]];
                BlockState from = unpacked.palette[isRedo ? unpacked.oldIdx[idx] : unpacked.newIdx[idx]];
                if (!SculptHistory.replayBlock(level, mpos, from, st, flags,
                        SculptHistory.snapshotAt(record.blockLog.beChanges, idx), isRedo, true)) {
                    throw new IllegalStateException("方块或容器已变化：" + mpos.toShortString());
                }
                processed++;
                writes++;
                if (writes >= MAX_OPS_PER_TICK || ((writes & 1023) == 0 && (System.nanoTime() - startNs) >= MAX_NANOS_PER_TICK)) {
                    ticksRun++;
                    if (ticksRun % 10 == 1) {
                        LargeEditJournalStorage journal = LargeEditJournalStorage.get(server);
                        if (journal != null) journal.updateProgress(taskId, processed);
                    }
                    if (ticksRun % 5 == 1) {
                        ServerPlayer sp = server.getPlayerList().getPlayer(playerId);
                        if (sp != null) {
                            sp.displayClientMessage(Component.literal(
                                    "§e[塑界工坊] 正在分帧" + (isRedo ? "重做" : "撤销") + "：" + percent()
                                            + "%（" + processed + " / " + total + " 格）"), true);
                        }
                    }
                    return false;
                }
            }

            BlueprintEntities.checkReplay(level, record.entities, isRedo);
            SculptHistory.applyAuxRecordChanges(level, record, isRedo);
            closed = true;
            LargeEditJournalStorage journal = LargeEditJournalStorage.get(server);
            if (journal != null) journal.markCompleted(taskId);
            ServerPlayer sp = server.getPlayerList().getPlayer(playerId);
            if (sp != null) {
                String msg = (isRedo ? "已重做：" : "已撤销：") + record.label
                        + "（" + (isRedo ? "应用 " : "恢复 ") + record.totalChanges() + " 处）";
                sp.displayClientMessage(Component.literal("§a[塑界工坊] " + msg), true);
                ServerEvents.syncPlayerState(sp, msg, false);
            }
            return true;
        }

        @Override
        public void onAbort(@Nullable MinecraftServer server) {
            if (closed) return;
            closed = true;
            int skippedConflicts = 0;
            int skippedUnloaded = 0;
            // Restore the processed prefix to the state before the interrupted replay.
            for (int n = processed - 1; n >= 0; --n) {
                int i = isRedo ? n : unpacked.count - 1 - n;
                BlockPos pos = BlockPos.of(unpacked.posLongs[i]);
                try {
                    if (!level.isLoaded(pos)) {
                        skippedUnloaded++;
                        continue;
                    }
                    if (!SculptHistory.replayBlock(level, pos,
                            unpacked.palette[isRedo ? unpacked.newIdx[i] : unpacked.oldIdx[i]],
                            unpacked.palette[isRedo ? unpacked.oldIdx[i] : unpacked.newIdx[i]], flags,
                            SculptHistory.snapshotAt(record.blockLog.beChanges, i), !isRedo, true)) {
                        skippedConflicts++;
                    }
                } catch (RuntimeException ex) {
                    skippedConflicts++;
                    WorldSculptMod.LOGGER.warn("UndoRedo rollback skipped conflict at {}: {}", pos, ex.toString());
                }
            }
            SculptHistory.replayAborted(playerId, record, isRedo);
            LargeEditJournalStorage journal = LargeEditJournalStorage.get(server != null ? server : level.getServer());
            if (journal != null) {
                journal.markRolledBack(taskId, skippedConflicts, skippedUnloaded,
                        isRedo ? "分帧重做中止" : "分帧撤销中止");
            }
        }
    }
}
