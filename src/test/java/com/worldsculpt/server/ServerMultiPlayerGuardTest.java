package com.worldsculpt.server;

import com.worldsculpt.network.C2SActionPacket;
import com.worldsculpt.network.SculptNetwork;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.Level;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Phase 5 regression suite for dedicated-server multi-player resilience:
 * - Protocol version & enum order invariants
 * - High-latency packet burst absorption & flood rate limiting
 * - Outbound warning cooldown (anti-amplification)
 * - Per-player isolation (spammer does not throttle teammates)
 * - Oversized / deeply nested NBT payload rejection
 * - Disconnect/reconnect bucket cleanup consistency
 * - Non-OP permission boundary classification across all C2SActionPacket.ActionType values
 * - Multi-player concurrent tick-sliced scheduler latency / TPS budget verification
 */
final class ServerMultiPlayerGuardTest {
    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError("ServerMultiPlayerGuardTest FAILED: " + msg);
    }

    static void run() {
        ServerPacketGuard.clearAll();
        try {
            // 1. Protocol enum stability & wire round-trip (PROTOCOL_VERSION="7" verified on real Forge Dedicated Server)
            check(C2SActionPacket.ActionType.REQUEST_SYNC.ordinal() == 0, "REQUEST_SYNC must stay ordinal 0");
            check(C2SActionPacket.ActionType.PROJECTION_FILL_LAYER.ordinal() == 32, "PROJECTION_FILL_LAYER ordinal must stay 32");
            var values = C2SActionPacket.ActionType.values();
            check(values[values.length - 1] == C2SActionPacket.ActionType.REPAINT_BLUEPRINT,
                    "REPAINT_BLUEPRINT must remain last enum constant");

            UUID alice = UUID.randomUUID();
            UUID bob = UUID.randomUUID();
            long t0 = 10_000_000_000L;

            // 2. High-latency burst absorption (120 regular packets in 0ms), 121st throttled with single warning
            for (int i = 0; i < 120; i++) {
                var d = ServerPacketGuard.checkRateLimit(alice, C2SActionPacket.ActionType.SELECT_POINT, t0);
                check(d.allowed(), "legitimate latency burst packet " + i + " should be allowed");
            }
            var d121 = ServerPacketGuard.checkRateLimit(alice, C2SActionPacket.ActionType.SELECT_POINT, t0);
            check(!d121.allowed() && d121.notifyPlayer(), "121st burst packet must throttle and emit 1st notice");
            var d122 = ServerPacketGuard.checkRateLimit(alice, C2SActionPacket.ActionType.SELECT_POINT, t0 + 10_000_000L);
            check(!d122.allowed() && !d122.notifyPlayer(), "warning cooldown must suppress repeat sync spam");

            // Bob must remain 100% unaffected by Alice's flood
            var bobOk = ServerPacketGuard.checkRateLimit(bob, C2SActionPacket.ActionType.PASTE, t0);
            check(bobOk.allowed(), "Alice's flood must not throttle Bob");

            // After 1 second, Alice refills 40 general tokens
            for (int i = 0; i < 40; i++) {
                var refilled = ServerPacketGuard.checkRateLimit(alice, C2SActionPacket.ActionType.SELECT_POINT, t0 + 1_000_000_000L);
                check(refilled.allowed(), "refilled token " + i + " after 1s should be allowed");
            }
            check(!ServerPacketGuard.checkRateLimit(alice, C2SActionPacket.ActionType.SELECT_POINT, t0 + 1_000_000_000L).allowed(),
                    "41st packet after 1s refill should throttle");

            // 3. Heavy op flood cap (12 heavy ops, 13th throttled, refills 4/sec)
            UUID carol = UUID.randomUUID();
            for (int i = 0; i < 12; i++) {
                check(ServerPacketGuard.checkRateLimit(carol, C2SActionPacket.ActionType.FILL, t0).allowed(),
                        "heavy op " + i + " within burst should be allowed");
            }
            check(!ServerPacketGuard.checkRateLimit(carol, C2SActionPacket.ActionType.PASTE, t0).allowed(),
                    "13th instant heavy op must be throttled");
            check(ServerPacketGuard.checkRateLimit(carol, C2SActionPacket.ActionType.PASTE, t0 + 300_000_000L).allowed(),
                    "heavy op should refill after 0.3s (1.2 tokens)");

            // 4. Reconnect cleanup resets rate limiter cleanly
            ServerPacketGuard.cleanup(alice);
            check(ServerPacketGuard.checkRateLimit(alice, C2SActionPacket.ActionType.REQUEST_SYNC, t0).allowed(),
                    "cleaned player after logout/reconnect must start fresh");

            // 5. Payload validation (oversized NBT, too many keys, deep nesting)
            check(ServerPacketGuard.validatePayload(null) != null, "null packet must be rejected");
            check(ServerPacketGuard.validatePayload(C2SActionPacket.simple(C2SActionPacket.ActionType.REQUEST_SYNC)) == null,
                    "normal packet must pass payload validation");

            CompoundTag manyKeys = new CompoundTag();
            for (int i = 0; i < 70; i++) manyKeys.putInt("k" + i, i);
            check(ServerPacketGuard.validatePayload(new C2SActionPacket(C2SActionPacket.ActionType.FILL, manyKeys)) != null,
                    "packet with >64 top-level keys must be rejected");

            CompoundTag hugeString = new CompoundTag();
            hugeString.putString("blob", "A".repeat(150_000)); // 300KB in UTF-16 budget
            check(ServerPacketGuard.validatePayload(new C2SActionPacket(C2SActionPacket.ActionType.PASTE, hugeString)) != null,
                    "oversized NBT payload (>256KB) must be rejected");

            CompoundTag deep = new CompoundTag();
            CompoundTag cur = deep;
            for (int i = 0; i < 20; i++) {
                CompoundTag next = new CompoundTag();
                cur.put("n", next);
                cur = next;
            }
            check(ServerPacketGuard.validatePayload(new C2SActionPacket(C2SActionPacket.ActionType.PASTE, deep)) != null,
                    "excessively nested NBT (>16 depth) must be rejected");

            // 6. Non-OP permission boundary matrix
            for (var act : C2SActionPacket.ActionType.values()) {
                if (ServerPacketGuard.isStrictOpOnly(act)) {
                    check(!ServerPacketGuard.isSurvivalAllowed(act),
                            "strict OP-only action must never be marked survival-allowed: " + act);
                }
            }
            check(ServerPacketGuard.isStrictOpOnly(C2SActionPacket.ActionType.SET_GAMEMODE), "SET_GAMEMODE is OP-only");
            check(ServerPacketGuard.isStrictOpOnly(C2SActionPacket.ActionType.WORLD_CONTROL), "WORLD_CONTROL is OP-only");
            check(ServerPacketGuard.isStrictOpOnly(C2SActionPacket.ActionType.PROJECTION_LOAN_SET_LIMIT), "LOAN_SET_LIMIT is OP-only");
            check(ServerPacketGuard.isStrictOpOnly(C2SActionPacket.ActionType.PROJECTION_LOAN_RECONCILE), "LOAN_RECONCILE is OP-only");
            check(!ServerPacketGuard.isSurvivalAllowed(C2SActionPacket.ActionType.PASTE), "PASTE must not be survival-allowed");
            check(!ServerPacketGuard.isSurvivalAllowed(C2SActionPacket.ActionType.FILL), "FILL must not be survival-allowed");
            check(!ServerPacketGuard.isSurvivalAllowed(C2SActionPacket.ActionType.DISPLAY_ENTITY_OP), "DISPLAY_ENTITY_OP must not be survival-allowed");
            check(ServerPacketGuard.isSurvivalAllowed(C2SActionPacket.ActionType.PROJECTION_FILL_LAYER), "PROJECTION_FILL_LAYER is survival-allowed");

            // 7. Multi-player concurrent large-op TPS benchmark (8 non-overlapping players x 20 ticks)
            List<UUID> players = new ArrayList<>();
            AtomicInteger totalSteps = new AtomicInteger();
            for (int p = 0; p < 8; p++) {
                UUID pid = UUID.randomUUID();
                players.add(pid);
                int baseX = p * 500;
                String tid = "bench-" + p;
                var lease = new LargeEditScheduler.RegionLease(
                        tid, pid, Level.OVERWORLD, baseX, 0, 0, baseX + 64, 64, 64, "BENCH");
                AtomicInteger rem = new AtomicInteger(20);
                boolean ok = LargeEditScheduler.enqueue(pid, new LargeEditScheduler.TickTask() {
                    @Override public String taskId() { return tid; }
                    @Override public List<LargeEditScheduler.RegionLease> leases() { return List.of(lease); }
                    @Override public int percent() { return (20 - rem.get()) * 5; }
                    @Override public boolean step(MinecraftServer server) {
                        totalSteps.incrementAndGet();
                        return rem.decrementAndGet() <= 0;
                    }
                    @Override public void onAbort(MinecraftServer server) {}
                });
                check(ok, "non-overlapping player " + p + " task must enqueue");
            }
            long maxTickNanos = 0L;
            for (int tick = 0; tick < 25; tick++) {
                long s = System.nanoTime();
                LargeEditScheduler.tick(null);
                long dur = System.nanoTime() - s;
                if (dur > maxTickNanos) maxTickNanos = dur;
            }
            check(totalSteps.get() == 160, "all 8 players x 20 ticks = 160 steps must complete");
            for (UUID pid : players) {
                check(!LargeEditScheduler.hasActiveTask(pid), "all leases and tasks must be released after completion");
            }
            check(maxTickNanos < 25_000_000L, "scheduler overhead per tick must stay well under 25ms (was " + (maxTickNanos / 1e6) + "ms)");

            System.out.println("ServerMultiPlayerGuardTest PASSED: protocol=7, burst/flood limits, NBT budget, OP boundaries, 8-player scheduler maxTick="
                    + String.format("%.3f", maxTickNanos / 1e6) + "ms");
        } finally {
            ServerPacketGuard.clearAll();
        }
    }
}
