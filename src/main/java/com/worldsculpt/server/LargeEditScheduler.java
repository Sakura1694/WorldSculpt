package com.worldsculpt.server;

import com.worldsculpt.common.TransformUtil;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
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

/**
 * Tick-sliced server task scheduler for multi-million-block Blueprint Paste and Undo/Redo.
 * - Keeps server tick time under ~28ms (up to 60,000 block writes/tick) so multiplayer players
 *   never suffer Watchdog freezes or connection timeouts
 * - Displays live ActionBar progress percentage and pushes 100% atomic Gzip-compressed Undo records
 */
public final class LargeEditScheduler {
    private static final int MAX_OPS_PER_TICK = 60_000;
    private static final long MAX_NANOS_PER_TICK = 28_000_000L; // 28 ms budget per server tick

    interface TickTask {
        /** Returns true when finished. */
        boolean step(MinecraftServer server);
        void onAbort(MinecraftServer server);
        int percent();
    }

    private static final Map<UUID, TickTask> ACTIVE_TASKS = new ConcurrentHashMap<>();

    private LargeEditScheduler() {}

    static boolean enqueue(UUID id,TickTask task) {
        return ACTIVE_TASKS.putIfAbsent(id,task)==null;
    }

    public static boolean hasActiveTask(UUID playerId) {
        return ACTIVE_TASKS.containsKey(playerId);
    }

    public static int getActivePercent(UUID playerId) {
        TickTask t = ACTIVE_TASKS.get(playerId);
        return t != null ? t.percent() : 0;
    }

    public static void cleanupPlayer(UUID playerId, @Nullable MinecraftServer server) {
        TickTask t = ACTIVE_TASKS.remove(playerId);
        if (t != null && server != null) {
            t.onAbort(server);
        }
    }

    public static void tick(MinecraftServer server) {
        if (ACTIVE_TASKS.isEmpty()) return;
        Iterator<Map.Entry<UUID, TickTask>> it = ACTIVE_TASKS.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<UUID, TickTask> entry = it.next();
            try {
                if (entry.getValue().step(server)) {
                    it.remove();
                }
            } catch (Throwable ex) {
                it.remove();
                if (entry.getValue() instanceof PasteTask || entry.getValue() instanceof UndoRedoTask) {
                    entry.getValue().onAbort(server);
                }
                ServerPlayer sp = server.getPlayerList().getPlayer(entry.getKey());
                if (sp != null) {
                    ServerEvents.syncPlayerState(sp, "分帧任务异常中断: " + ex.getMessage(), true);
                }
            }
        }
    }

    static void enqueueFlood(ServerPlayer player, ServerLevel level, SculptHistory.EditBatch batch,
                             BlockPos start, int radius, int depth, java.util.function.Predicate<BlockPos> fillable,
                             java.util.function.Consumer<BlockPos> place) {
        ACTIVE_TASKS.putIfAbsent(player.getUUID(),new TickTask() {
            final java.util.ArrayDeque<BlockPos> queue = new java.util.ArrayDeque<>(List.of(start));
            final java.util.Set<BlockPos> seen = new java.util.HashSet<>(List.of(start));
            public int percent() { return Math.min(99, seen.size()*100/((2*radius+1)*(2*radius+1)*depth)); }
            public void onAbort(MinecraftServer server) { batch.rollback(); }
            public boolean step(MinecraftServer server) {
                if (player.serverLevel()!=level || !ServerEvents.hasBuilderPermission(player)) {
                    onAbort(server); return true;
                }
                long until=System.nanoTime()+6_000_000;
                for (int i=0; i<2048 && !queue.isEmpty() && System.nanoTime()<until; i++) {
                    BlockPos p=queue.remove();
                    try {
                        if (!level.isInWorldBounds(p) || !level.hasChunkAt(p) || !fillable.test(p)) continue;
                        place.accept(p);
                    } catch (RuntimeException failure) {
                        onAbort(server);
                        throw failure;
                    }
                    for (var dir : net.minecraft.core.Direction.values()) {
                        if (dir==net.minecraft.core.Direction.UP) continue;
                        BlockPos next=p.relative(dir);
                        int dx=next.getX()-start.getX(), dz=next.getZ()-start.getZ();
                        if (dx*dx+dz*dz<=radius*radius && start.getY()-next.getY()<depth && seen.add(next)) queue.add(next);
                    }
                }
                if (!queue.isEmpty()) return false;
                int count=batch.commit(player,"灌填笔刷");
                ServerEvents.syncPlayerState(player,"灌填完成，共 "+count+" 格",false);
                return true;
            }
        });
    }

    public static void enqueuePaste(ServerPlayer player, ServerLevel level, SculptClipboard clipboard,
                                    BlockPos targetPos, int rotYSteps, boolean flipX, boolean flipZ,
                                    boolean ignoreAir, boolean cutMove, @Nullable SculptRegion cutSource,
                                    BlockPos anchorLocal) {
        if (!enqueue(player.getUUID(), new PasteTask(
                player.getUUID(), level, clipboard, targetPos.immutable(),
                Math.floorMod(rotYSteps, 4), flipX, flipZ, ignoreAir, cutMove, cutSource, anchorLocal.immutable())))
            throw new IllegalStateException("已存在执行中的大型任务");
    }

    public static void enqueueUndoRedo(ServerPlayer player, ServerLevel level,
                                       SculptHistory.EditRecord record, boolean isRedo) {
        if (!enqueue(player.getUUID(), new UndoRedoTask(player.getUUID(), level, record, isRedo)))
            throw new IllegalStateException("已存在执行中的大型任务");
    }

    // ==================== TICK-SLICED BLUEPRINT PASTE TASK ====================

    private static final class PasteTask implements TickTask {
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

        // Phase 0: optional Cut-Move source clear
        private int cutCursor = 0;

        // Phase 1: clipboard (dy, dz, dx) scan
        private final long totalCells;
        private long scannedCells = 0;
        private int curY = 0, curZ = 0, curX = 0;
        private int ticksRun = 0;
        private boolean committed = false;

        PasteTask(UUID playerId, ServerLevel level, SculptClipboard cb, BlockPos targetPos,
                  int steps, boolean flipX, boolean flipZ, boolean ignoreAir, boolean cutMove,
                  @Nullable SculptRegion cutSource, BlockPos anchorLocal) {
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
            this.batch = new SculptHistory.EditBatch(level, true);
            long estimate = (ignoreAir ? cb.getNonAirCount() : cb.getVolume())
                    + (cutMove ? cb.getNonAirCount() : 0L);
            if (estimate > SculptHistory.MAX_CHANGED_BLOCKS)
                throw new IllegalArgumentException("改动超出撤销容量，请分区粘贴");
            if (cutMove) {
                if (cutSource == null || !cutSource.isDefined())
                    throw new IllegalArgumentException("剪切源失效，请重新选择");
                BlockPos min = TransformUtil.computeMinTransformedCorner(cb.sizeX, cb.sizeY, cb.sizeZ, steps, flipX, flipZ)
                        .offset(originX, originY, originZ);
                BlockPos size = TransformUtil.computeTransformedSize(cb.sizeX, cb.sizeY, cb.sizeZ, steps);
                BlockPos max = min.offset(size.getX()-1, size.getY()-1, size.getZ()-1);
                if (!level.isInWorldBounds(min) || !level.isInWorldBounds(max)
                        || !level.getWorldBorder().isWithinBounds(min) || !level.getWorldBorder().isWithinBounds(max))
                    throw new IllegalArgumentException("移动目标越界，未修改世界");
            }

            this.totalCells = Math.max(1L, cb.getVolume() * (cutMove ? 2L : 1L));
        }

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
                    BlockState expected = cb.getBlock(x,y,z);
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

            // Phase 1: Paste clipboard cells
            int sx = cb.sizeX, sy = cb.sizeY, sz = cb.sizeZ;
            BlockPos.MutableBlockPos worldPos = new BlockPos.MutableBlockPos();
            while (curY < sy) {
                while (curZ < sz) {
                    while (curX < sx) {
                        int dx = curX++, dy = curY, dz = curZ;
                        scannedCells++;
                        inspections++;

                        if (!ignoreAir || !cb.isAirAt(dx, dy, dz)) {
                            BlockState st = cb.getBlock(dx, dy, dz);
                            if (st != null && (!ignoreAir || !st.isAir())) {
                                BlockPos t = TransformUtil.apply(dx, dy, dz, steps, flipX, flipZ);
                                worldPos.set(originX + t.getX(), originY + t.getY(), originZ + t.getZ());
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

            // Phase 2: Spawn saved entities & commit atomic Gzip Undo record
            List<SculptHistory.EntityChange> spawned = new ArrayList<>();
            if (cutMove) cb.moveEntities(level, originX, originY, originZ, steps, flipX, flipZ, batch);
            else if (owner.isCreative()) {
                int added = cb.pasteEntities(level, originX, originY, originZ, steps, flipX, flipZ, spawned);
                batch.entityResult(added, cb.getEntities().size());
            }
            for (SculptHistory.EntityChange ec : spawned) {
                batch.addEntityChange(ec);
            }

            finishAndCommit(server);
            return true;
        }

        private void notifyProgress(MinecraftServer server, String label) {
            ticksRun++;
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
            String lim = (batch.hasHitLimit() ? "（已达 2000 万单次上限）" : "") + batch.pasteReport();
            sp.displayClientMessage(Component.literal("§a[塑界工坊] " + verb + "完成！共 " + placed + " 格" + lim), true);
            ServerEvents.syncPlayerState(sp, "已" + verb + "(" + targetPos.getX() + ", " + targetPos.getY()
                    + ", " + targetPos.getZ() + ")，共 " + placed + " 格" + lim, false);
        }

        @Override
        public void onAbort(MinecraftServer server) {
            if (!committed) {
                committed = true;
                batch.rollback();
            }
        }
    }

    // ==================== TICK-SLICED UNDO / REDO TASK ====================

    private static final class UndoRedoTask implements TickTask {
        private final UUID playerId;
        private final ServerLevel level;
        private final SculptHistory.EditRecord record;
        private final boolean isRedo;
        private final SculptHistory.UnpackedBlocks unpacked;
        private final int flags = Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE;
        private int processed = 0;
        private int ticksRun = 0;

        UndoRedoTask(UUID playerId, ServerLevel level, SculptHistory.EditRecord record, boolean isRedo) {
            this.playerId = playerId;
            this.level = level;
            this.record = record;
            this.isRedo = isRedo;
            this.unpacked = record.blockLog.unpack();
        }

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
        public void onAbort(MinecraftServer server) {
            // Restore the processed prefix to the state before the interrupted replay.
            for (int n = processed - 1; n >= 0; --n) {
                int i = isRedo ? n : unpacked.count - 1 - n;
                SculptHistory.replayBlock(level, BlockPos.of(unpacked.posLongs[i]),
                        unpacked.palette[isRedo ? unpacked.newIdx[i] : unpacked.oldIdx[i]],
                        unpacked.palette[isRedo ? unpacked.oldIdx[i] : unpacked.newIdx[i]], flags,
                        SculptHistory.snapshotAt(record.blockLog.beChanges, i), !isRedo, true);
            }
            SculptHistory.replayAborted(playerId, record, isRedo);
        }
    }
}
