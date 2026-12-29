package com.worldsculpt.server;

import com.worldsculpt.network.C2SActionPacket;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;

import javax.annotation.Nullable;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Dedicated-server multi-player packet guard for WorldSculpt:
 * - Per-player token bucket rate limiter (separate general + heavy world-edit buckets)
 * - Absorbs legitimate high-latency packet bursts while capping malicious flood storms
 * - Cooldown-throttles rejection notices to prevent outbound sync amplification
 * - Validates packet NBT payload size & top-level key count before dispatch
 * - Provides explicit, auditable permission classification for non-OP survival boundaries
 */
public final class ServerPacketGuard {
    public static final double GENERAL_CAPACITY = 120.0;
    public static final double GENERAL_REFILL_PER_SEC = 40.0;
    public static final double HEAVY_CAPACITY = 12.0;
    public static final double HEAVY_REFILL_PER_SEC = 4.0;
    public static final long WARN_COOLDOWN_NANOS = 1_000_000_000L;
    public static final int MAX_TOP_LEVEL_KEYS = 64;
    public static final int MAX_ESTIMATED_NBT_BYTES = 262_144; // 256 KB

    private static final Set<C2SActionPacket.ActionType> HEAVY_ACTIONS = EnumSet.of(
            C2SActionPacket.ActionType.FILL,
            C2SActionPacket.ActionType.REPLACE,
            C2SActionPacket.ActionType.WALLS,
            C2SActionPacket.ActionType.FACES,
            C2SActionPacket.ActionType.FRAME,
            C2SActionPacket.ActionType.CLEAR,
            C2SActionPacket.ActionType.STACK,
            C2SActionPacket.ActionType.SMOOTH,
            C2SActionPacket.ActionType.REGEN,
            C2SActionPacket.ActionType.SET_BIOME,
            C2SActionPacket.ActionType.UNDO,
            C2SActionPacket.ActionType.REDO,
            C2SActionPacket.ActionType.UNDO_TO_INDEX,
            C2SActionPacket.ActionType.COPY,
            C2SActionPacket.ActionType.PREPARE_MOVE,
            C2SActionPacket.ActionType.PASTE,
            C2SActionPacket.ActionType.SCHEM_SAVE,
            C2SActionPacket.ActionType.SCHEM_LOAD,
            C2SActionPacket.ActionType.SCHEM_DELETE,
            C2SActionPacket.ActionType.SCHEM_RANDOM_STAMP,
            C2SActionPacket.ActionType.PROJECTION_FILL_LAYER,
            C2SActionPacket.ActionType.GEOMETRY_APPLY,
            C2SActionPacket.ActionType.SPLINE_APPLY,
            C2SActionPacket.ActionType.EXTRUDE_APPLY,
            C2SActionPacket.ActionType.ROTATE_COPIES_APPLY,
            C2SActionPacket.ActionType.DEFORM_APPLY,
            C2SActionPacket.ActionType.BRUSH_APPLY,
            C2SActionPacket.ActionType.SHATTER_APPLY,
            C2SActionPacket.ActionType.FLOOD_FILL_APPLY,
            C2SActionPacket.ActionType.NATURE_GEN_APPLY,
            C2SActionPacket.ActionType.GRADIENT_FILL_APPLY,
            C2SActionPacket.ActionType.BATCH_EDIT_BLOCK_STATE,
            C2SActionPacket.ActionType.CLEAN_ILLEGAL_BLOCKS,
            C2SActionPacket.ActionType.REPAINT_BLUEPRINT
    );

    private static final Set<C2SActionPacket.ActionType> SURVIVAL_ALLOWED = EnumSet.of(
            C2SActionPacket.ActionType.REQUEST_SYNC,
            C2SActionPacket.ActionType.SCHEM_LIST,
            // Read-only selection, measurement, bounds adjust & material scan
            C2SActionPacket.ActionType.SET_SELECTION_SHAPE,
            C2SActionPacket.ActionType.SELECT_POINT,
            C2SActionPacket.ActionType.SELECT_UNDO_POINT,
            C2SActionPacket.ActionType.SET_MAGIC_MODE,
            C2SActionPacket.ActionType.DESELECT,
            C2SActionPacket.ActionType.EXPAND,
            C2SActionPacket.ActionType.CONTRACT,
            C2SActionPacket.ActionType.SHIFT,
            C2SActionPacket.ActionType.SCAN_SELECTION,
            // Blueprint projection & survival loan
            C2SActionPacket.ActionType.REQUEST_PROJECTION,
            C2SActionPacket.ActionType.PROJECTION_FILL_LAYER,
            C2SActionPacket.ActionType.PROJECTION_LOAN_PLACE,
            C2SActionPacket.ActionType.PROJECTION_LOAN_SYNC,
            C2SActionPacket.ActionType.PROJECTION_LOAN_REPAY,
            C2SActionPacket.ActionType.PROJECTION_COUNT_STOCK,
            C2SActionPacket.ActionType.PROJECTION_SHARE,
            // Survival-safe cosmetic single-block tinker (strictly filtered by SurvivalBlockTinkerPolicy)
            C2SActionPacket.ActionType.SYNC_CAPABILITIES,
            C2SActionPacket.ActionType.EDIT_BLOCK_STATE,
            C2SActionPacket.ActionType.BUILDER_CLICK_OP
    );

    private static final Set<C2SActionPacket.ActionType> STRICT_OP_ONLY = EnumSet.of(
            C2SActionPacket.ActionType.SET_GAMEMODE,
            C2SActionPacket.ActionType.WORLD_CONTROL,
            C2SActionPacket.ActionType.PROJECTION_LOAN_SET_LIMIT,
            C2SActionPacket.ActionType.PROJECTION_LOAN_RECONCILE
    );

    public record Decision(boolean allowed, boolean notifyPlayer, String reason) {
        static final Decision ALLOW = new Decision(true, false, "");
    }

    private static final class PlayerBucket {
        double generalTokens = GENERAL_CAPACITY;
        double heavyTokens = HEAVY_CAPACITY;
        long lastRefillNanos;
        long lastWarnNanos = Long.MIN_VALUE;

        PlayerBucket(long nowNanos) {
            this.lastRefillNanos = nowNanos;
        }

        synchronized Decision tryAcquire(boolean heavy, long nowNanos) {
            if (nowNanos > lastRefillNanos) {
                double elapsedSec = Math.min(10.0, (nowNanos - lastRefillNanos) / 1_000_000_000.0);
                generalTokens = Math.min(GENERAL_CAPACITY, generalTokens + elapsedSec * GENERAL_REFILL_PER_SEC);
                heavyTokens = Math.min(HEAVY_CAPACITY, heavyTokens + elapsedSec * HEAVY_REFILL_PER_SEC);
                lastRefillNanos = nowNanos;
            }
            if (generalTokens < 1.0) {
                boolean notify = shouldWarn(nowNanos);
                return new Decision(false, notify, "请求过于频繁，已触发服务端限流，请稍候重试");
            }
            if (heavy && heavyTokens < 1.0) {
                boolean notify = shouldWarn(nowNanos);
                return new Decision(false, notify, "大型编辑请求过于频繁，请等待当前操作结算后再试");
            }
            generalTokens -= 1.0;
            if (heavy) heavyTokens -= 1.0;
            return Decision.ALLOW;
        }

        private boolean shouldWarn(long nowNanos) {
            if (lastWarnNanos == Long.MIN_VALUE || nowNanos - lastWarnNanos >= WARN_COOLDOWN_NANOS) {
                lastWarnNanos = nowNanos;
                return true;
            }
            return false;
        }
    }

    private static final Map<UUID, PlayerBucket> BUCKETS = new ConcurrentHashMap<>();

    private ServerPacketGuard() {}

    public static boolean isHeavyAction(C2SActionPacket.ActionType action) {
        return action != null && HEAVY_ACTIONS.contains(action);
    }

    public static boolean isSurvivalAllowed(C2SActionPacket.ActionType action) {
        return action != null && SURVIVAL_ALLOWED.contains(action);
    }

    public static boolean isStrictOpOnly(C2SActionPacket.ActionType action) {
        return action != null && STRICT_OP_ONLY.contains(action);
    }

    @Nullable
    public static String validatePayload(@Nullable C2SActionPacket pkt) {
        if (pkt == null || pkt.action == null) {
            return "无效的网络数据包";
        }
        CompoundTag data = pkt.data;
        if (data == null) return null;
        if (data.size() > MAX_TOP_LEVEL_KEYS) {
            return "数据包字段数量超限，已拒绝处理";
        }
        int[] budget = new int[]{MAX_ESTIMATED_NBT_BYTES};
        if (!withinNbtBudget(data, 0, budget)) {
            return "数据包体积或嵌套深度超限，已拒绝处理";
        }
        return null;
    }

    private static boolean withinNbtBudget(Tag tag, int depth, int[] remainingBytes) {
        if (depth > 16 || remainingBytes[0] <= 0) return false;
        if (tag instanceof CompoundTag c) {
            remainingBytes[0] -= 8 + c.size() * 4;
            if (remainingBytes[0] < 0) return false;
            for (String k : c.getAllKeys()) {
                remainingBytes[0] -= k.length() * 2;
                Tag child = c.get(k);
                if (child != null && !withinNbtBudget(child, depth + 1, remainingBytes)) {
                    return false;
                }
            }
            return remainingBytes[0] >= 0;
        }
        if (tag instanceof ListTag list) {
            remainingBytes[0] -= 8 + list.size() * 4;
            if (remainingBytes[0] < 0) return false;
            for (int i = 0; i < list.size(); i++) {
                if (!withinNbtBudget(list.get(i), depth + 1, remainingBytes)) {
                    return false;
                }
            }
            return remainingBytes[0] >= 0;
        }
        byte id = tag.getId();
        if (id == Tag.TAG_STRING) {
            remainingBytes[0] -= tag.getAsString().length() * 2 + 4;
        } else if (id == Tag.TAG_BYTE_ARRAY) {
            remainingBytes[0] -= ((net.minecraft.nbt.ByteArrayTag) tag).size() + 8;
        } else if (id == Tag.TAG_INT_ARRAY) {
            remainingBytes[0] -= ((net.minecraft.nbt.IntArrayTag) tag).size() * 4 + 8;
        } else if (id == Tag.TAG_LONG_ARRAY) {
            remainingBytes[0] -= ((net.minecraft.nbt.LongArrayTag) tag).size() * 8 + 8;
        } else {
            remainingBytes[0] -= 12;
        }
        return remainingBytes[0] >= 0;
    }

    public static Decision checkRateLimit(UUID playerId, C2SActionPacket.ActionType action) {
        return checkRateLimit(playerId, action, System.nanoTime());
    }

    public static Decision checkRateLimit(UUID playerId, C2SActionPacket.ActionType action, long nowNanos) {
        if (playerId == null || action == null) {
            return new Decision(false, false, "无效的玩家或操作");
        }
        PlayerBucket bucket = BUCKETS.computeIfAbsent(playerId, id -> new PlayerBucket(nowNanos));
        return bucket.tryAcquire(isHeavyAction(action), nowNanos);
    }

    public static void cleanup(UUID playerId) {
        if (playerId != null) {
            BUCKETS.remove(playerId);
        }
    }

    public static void clearAll() {
        BUCKETS.clear();
    }
}
