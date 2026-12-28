package com.worldsculpt.server;

import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import sun.misc.Unsafe;

import java.lang.reflect.Field;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Automated verification for Phase 1:
 * - Cross-player overlapping region lease rejection & dimension isolation
 * - Mid-task disconnect/dimension-change abort & lease release
 * - Chunk-unload targeted abort & rollback
 * - Server-stop graceful abort with exception isolation
 * - Crash-recovery journal persistence (RUNNING -> CRASH_INTERRUPTED, PARTIAL_ROLLBACK_CONFLICT)
 * - UnpackedBlocks bounding box calculation for tick-sliced Undo/Redo locking
 */
final class LargeEditResilienceTest {
    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError("LargeEditResilienceTest FAILED: " + msg);
    }

    private static ServerLevel fakeLevelWithDimension(ResourceKey<Level> dim) throws Exception {
        Field uf = Unsafe.class.getDeclaredField("theUnsafe");
        uf.setAccessible(true);
        Unsafe unsafe = (Unsafe) uf.get(null);
        ServerLevel level = (ServerLevel) unsafe.allocateInstance(ServerLevel.class);
        for (Class<?> c = ServerLevel.class; c != null; c = c.getSuperclass()) {
            for (Field f : c.getDeclaredFields()) {
                if (!java.lang.reflect.Modifier.isStatic(f.getModifiers()) && f.getType() == ResourceKey.class) {
                    f.setAccessible(true);
                    f.set(level, dim);
                    if (level.dimension() == dim) return level;
                    f.set(level, null);
                }
            }
        }
        throw new IllegalStateException("Could not find ResourceKey field on Level");
    }

    private static final class FakeTask implements LargeEditScheduler.TickTask {
        final String id;
        final List<LargeEditScheduler.RegionLease> leases;
        final AtomicInteger steps = new AtomicInteger();
        final AtomicInteger aborts = new AtomicInteger();
        final int finishAfter;
        final boolean throwOnStep;
        final boolean throwOnAbort;

        FakeTask(String id, List<LargeEditScheduler.RegionLease> leases, int finishAfter,
                 boolean throwOnStep, boolean throwOnAbort) {
            this.id = id;
            this.leases = leases;
            this.finishAfter = finishAfter;
            this.throwOnStep = throwOnStep;
            this.throwOnAbort = throwOnAbort;
        }

        @Override public String taskId() { return id; }
        @Override public List<LargeEditScheduler.RegionLease> leases() { return leases; }
        @Override public int percent() { return Math.min(99, steps.get() * 25); }

        @Override
        public boolean step(MinecraftServer server) {
            int n = steps.incrementAndGet();
            if (throwOnStep && n == 2) throw new IllegalStateException("Simulated mid-tick failure");
            return n >= finishAfter;
        }

        @Override
        public void onAbort(MinecraftServer server) {
            aborts.incrementAndGet();
            if (throwOnAbort) throw new RuntimeException("Simulated abort error");
        }
    }

    static void run() throws Exception {
        LargeEditScheduler.clearAllForTest();
        try {
            UUID playerA = UUID.randomUUID();
            UUID playerB = UUID.randomUUID();
            UUID playerC = UUID.randomUUID();

            // 1. Overlapping region lease conflict & non-overlapping / cross-dimension allowance
            var leaseA = new LargeEditScheduler.RegionLease("t-a", playerA, Level.OVERWORLD, 0, 64, 0, 31, 80, 31, "PASTE");
            var taskA = new FakeTask("t-a", List.of(leaseA), 5, false, false);
            check(LargeEditScheduler.enqueue(playerA, taskA), "playerA enqueue");
            check(LargeEditScheduler.activeLeaseCount() == 1, "activeLeaseCount == 1");

            // Same player double enqueue rejected
            check(!LargeEditScheduler.enqueue(playerA, taskA), "same player duplicate rejected");

            // Overlapping region by playerB rejected with IllegalStateException
            var leaseBOverlap = new LargeEditScheduler.RegionLease("t-b1", playerB, Level.OVERWORLD, 20, 70, 20, 45, 90, 45, "PASTE");
            boolean conflictThrown = false;
            try {
                LargeEditScheduler.enqueue(playerB, new FakeTask("t-b1", List.of(leaseBOverlap), 5, false, false));
            } catch (IllegalStateException expected) {
                conflictThrown = true;
            }
            check(conflictThrown, "overlapping region by playerB must be rejected");
            check(!LargeEditScheduler.hasActiveTask(playerB) && LargeEditScheduler.activeLeaseCount() == 1, "failed enqueue leaves no stale lease");

            // Point lock check: owner allowed, other player blocked inside, allowed outside or in Nether
            check(!LargeEditScheduler.isLockedByOther(Level.OVERWORLD, new BlockPos(10, 70, 10), playerA), "owner not blocked");
            check(LargeEditScheduler.isLockedByOther(Level.OVERWORLD, new BlockPos(10, 70, 10), playerB), "other blocked inside");
            check(!LargeEditScheduler.isLockedByOther(Level.OVERWORLD, new BlockPos(32, 70, 10), playerB), "other allowed outside");
            check(!LargeEditScheduler.isLockedByOther(Level.NETHER, new BlockPos(10, 70, 10), playerB), "nether isolated");
            check(LargeEditScheduler.hasRegionConflict(Level.OVERWORLD, new BlockPos(31, 80, 31), new BlockPos(40, 90, 40), playerB), "corner touch conflict");
            check(!LargeEditScheduler.hasRegionConflict(Level.OVERWORLD, new BlockPos(32, 81, 32), new BlockPos(40, 90, 40), playerB), "disjoint region ok");

            // Non-overlapping in Overworld (playerB) and same coords in Nether (playerC) both allowed
            var leaseBDisjoint = new LargeEditScheduler.RegionLease("t-b2", playerB, Level.OVERWORLD, 100, 64, 100, 115, 70, 115, "UNDO");
            var taskB = new FakeTask("t-b2", List.of(leaseBDisjoint), 3, false, false);
            var leaseCNether = new LargeEditScheduler.RegionLease("t-c", playerC, Level.NETHER, 0, 64, 0, 31, 80, 31, "PASTE");
            var taskC = new FakeTask("t-c", List.of(leaseCNether), 4, false, false);
            check(LargeEditScheduler.enqueue(playerB, taskB), "disjoint playerB enqueue");
            check(LargeEditScheduler.enqueue(playerC, taskC), "cross-dimension playerC enqueue");
            check(LargeEditScheduler.activeLeaseCount() == 3, "3 concurrent non-overlapping leases");

            // 2. Chunk unload selectively aborts ONLY tasks overlapping the unloaded chunk
            ServerLevel overworld = fakeLevelWithDimension(Level.OVERWORLD);
            LargeEditScheduler.onChunkUnload(overworld, 5, 5); // unrelated chunk
            check(taskA.aborts.get() == 0 && taskB.aborts.get() == 0 && taskC.aborts.get() == 0, "unrelated chunk unload ignored");
            LargeEditScheduler.onChunkUnload(overworld, 1, 0); // intersects [0..31] x [0..31]
            check(taskA.aborts.get() == 1 && !LargeEditScheduler.hasActiveTask(playerA), "overlapping chunk unload aborted taskA");
            check(taskB.aborts.get() == 0 && taskC.aborts.get() == 0 && LargeEditScheduler.activeLeaseCount() == 2, "unaffected tasks stay alive");

            // 3. Mid-tick exception triggers onAbort and releases lease
            var leaseErr = new LargeEditScheduler.RegionLease("t-err", playerA, Level.OVERWORLD, 0, 64, 0, 15, 70, 15, "PASTE");
            var taskErr = new FakeTask("t-err", List.of(leaseErr), 5, true, false);
            check(LargeEditScheduler.enqueue(playerA, taskErr), "re-enqueue after chunk-unload release");
            LargeEditScheduler.tick(null); // tick 1 ok
            check(taskErr.steps.get() == 1 && taskErr.aborts.get() == 0, "tick 1 progressed");
            LargeEditScheduler.tick(null); // tick 2 throws -> aborts and releases
            check(taskErr.aborts.get() == 1 && !LargeEditScheduler.hasActiveTask(playerA), "mid-tick exception triggered abort");
            check(!LargeEditScheduler.isLockedByOther(Level.OVERWORLD, new BlockPos(5, 65, 5), playerB), "lease released after exception");

            // 4. Server stopping aborts all remaining tasks with exception isolation
            var taskThrowOnAbort = new FakeTask("t-stop", List.of(
                    new LargeEditScheduler.RegionLease("t-stop", playerA, Level.OVERWORLD, 200, 64, 200, 210, 70, 210, "PASTE")),
                    10, false, true);
            check(LargeEditScheduler.enqueue(playerA, taskThrowOnAbort), "enqueue stop test task");
            LargeEditScheduler.onServerStopping(null);
            check(taskThrowOnAbort.aborts.get() == 1 && taskB.aborts.get() == 1 && taskC.aborts.get() == 1,
                    "server stopping aborted all tasks despite exception");
            check(LargeEditScheduler.activeLeaseCount() == 0 && !LargeEditScheduler.hasActiveTask(playerA)
                    && !LargeEditScheduler.hasActiveTask(playerB) && !LargeEditScheduler.hasActiveTask(playerC),
                    "server stopping cleared all tasks and leases");

            // 5. Crash recovery journal persistence: RUNNING -> CRASH_INTERRUPTED on reload
            var journal = new LargeEditJournalStorage();
            journal.recordStart(new LargeEditJournalStorage.JournalEntry(
                    "paste-crash1", playerA, "PASTE", Level.OVERWORLD,
                    new BlockPos(10, 60, 10), new BlockPos(50, 90, 50), false, 0,
                    LargeEditJournalStorage.EntryStatus.RUNNING, "", 1000L));
            journal.updateProgress("paste-crash1", 42000);
            journal.recordStart(new LargeEditJournalStorage.JournalEntry(
                    "paste-clean", playerB, "PASTE", Level.OVERWORLD,
                    new BlockPos(200, 60, 200), new BlockPos(210, 70, 210), false, 500,
                    LargeEditJournalStorage.EntryStatus.RUNNING, "", 1001L));
            journal.markCompleted("paste-clean");
            journal.recordStart(new LargeEditJournalStorage.JournalEntry(
                    "undo-conflict", playerC, "UNDO", Level.NETHER,
                    new BlockPos(0, 30, 0), new BlockPos(5, 35, 5), false, 120,
                    LargeEditJournalStorage.EntryStatus.RUNNING, "", 1002L));
            journal.markRolledBack("undo-conflict", 2, 1, "区块卸载");

            CompoundTag saved = journal.save(new CompoundTag());
            LargeEditJournalStorage reloaded = LargeEditJournalStorage.load(saved);
            check(reloaded.size() == 2, "completed removed, running+conflict persisted");
            var pAEntries = reloaded.getUnreconciledForPlayer(playerA);
            check(pAEntries.size() == 1
                    && pAEntries.get(0).status() == LargeEditJournalStorage.EntryStatus.CRASH_INTERRUPTED
                    && pAEntries.get(0).writtenBlocks() == 42000, "RUNNING promoted to CRASH_INTERRUPTED on reload");
            var pCEntries = reloaded.getUnreconciledForPlayer(playerC);
            check(pCEntries.size() == 1
                    && pCEntries.get(0).status() == LargeEditJournalStorage.EntryStatus.PARTIAL_ROLLBACK_CONFLICT
                    && pCEntries.get(0).note().contains("2") && pCEntries.get(0).note().contains("1"),
                    "PARTIAL_ROLLBACK_CONFLICT preserved across restart");
            check(reloaded.hasUnreconciledInRegion(Level.OVERWORLD, 40, 80, 40, 60, 100, 60), "crash region guard hits overlap");
            check(!reloaded.hasUnreconciledInRegion(Level.OVERWORLD, 60, 80, 60, 70, 100, 70), "crash region guard allows disjoint");
            check(reloaded.clearForPlayer(playerA) == 1 && reloaded.getUnreconciledForPlayer(playerA).isEmpty(), "playerA recovery cleared");
            check(reloaded.clearAllUnreconciled() == 1 && reloaded.getUnreconciledEntries().isEmpty(), "clearAllUnreconciled");

            // 6. UnpackedBlocks bounding-box calculation
            long[] pos = new long[]{
                    new BlockPos(-5, 12, 30).asLong(),
                    new BlockPos(22, 64, -10).asLong(),
                    new BlockPos(3, 40, 7).asLong()
            };
            var unpacked = new SculptHistory.UnpackedBlocks(new net.minecraft.world.level.block.state.BlockState[0],
                    pos, new int[]{0, 0, 0}, new int[]{0, 0, 0}, 3);
            BlockPos[] bounds = unpacked.computeBounds();
            check(bounds != null && bounds[0].equals(new BlockPos(-5, 12, -10)) && bounds[1].equals(new BlockPos(22, 64, 30)),
                    "UnpackedBlocks bounds exact");

            System.out.println("PASS Phase 1 large edit resilience: leases, chunk unload, mid-tick error, server stop, crash recovery journal");
        } finally {
            LargeEditScheduler.clearAllForTest();
        }
    }
}
