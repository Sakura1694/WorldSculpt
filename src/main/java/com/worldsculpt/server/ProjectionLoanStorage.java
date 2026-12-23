package com.worldsculpt.server;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.saveddata.SavedData;

import javax.annotation.Nullable;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.UUID;

/**
 * Persistent World SavedData for Blueprint Projection Loan ("先盖后还"):
 * - Stores adjustable credit limit (default 1024; 0 = unlimited), per-player block debts,
 *   and unpaid loaned block coordinates so breaking an unpaid block drops nothing & cancels 1 debt!
 * - Stores per-settlement unique transaction IDs, pending/uncertain state across restarts,
 *   and completed client request IDs for strict replay/idempotency protection.
 */
public final class ProjectionLoanStorage extends SavedData {
    private static final String DATA_NAME = "worldsculpt_projection_loans";
    public static final int DEFAULT_CREDIT_LIMIT = 1024;
    private static final int MAX_COMPLETED_REQ_HISTORY = 128;

    public record LoanedBlock(UUID owner, String blockId) {}

    public enum TxState {
        PENDING,
        UNCERTAIN
    }

    public record SettlementTx(
            String txId,
            String clientReqId,
            UUID playerId,
            String kind,
            String blockId,
            int requestedAmount,
            TxState state,
            String reason,
            long timestampMs
    ) {}

    private int creditLimit = DEFAULT_CREDIT_LIMIT;
    private final Map<UUID, Map<String, Integer>> playerDebts = new HashMap<>();
    private final Map<ResourceKey<Level>, Map<Long, LoanedBlock>> unpaidWorldBlocks = new HashMap<>();
    private final Map<UUID, SettlementTx> activeTxByPlayer = new HashMap<>();
    private final Map<UUID, LinkedHashSet<String>> completedReqIds = new HashMap<>();

    public ProjectionLoanStorage() {}

    public static ProjectionLoanStorage get(MinecraftServer server) {
        return server.overworld().getDataStorage().computeIfAbsent(
                ProjectionLoanStorage::load, ProjectionLoanStorage::new, DATA_NAME);
    }

    public synchronized int getCreditLimit() {
        return creditLimit;
    }

    public synchronized void setCreditLimit(int limit) {
        this.creditLimit = Math.max(0, Math.min(100_000, limit));
        setDirty();
    }

    public synchronized int getTotalDebt(UUID playerId) {
        Map<String, Integer> map = playerDebts.get(playerId);
        if (map == null) return 0;
        int sum = 0;
        for (int v : map.values()) sum += v;
        return sum;
    }

    public synchronized Map<String, Integer> getDebtsCopy(UUID playerId) {
        Map<String, Integer> map = playerDebts.get(playerId);
        if (map == null || map.isEmpty()) return Map.of();
        return new LinkedHashMap<>(map);
    }

    public synchronized boolean canBorrow(UUID playerId, int amount) {
        if (creditLimit <= 0) return true;
        return getTotalDebt(playerId) + amount <= creditLimit;
    }

    // ==================== Settlement Transaction & Replay Protection ====================

    public synchronized boolean isRequestReplayed(UUID playerId, @Nullable String clientReqId) {
        if (clientReqId == null || clientReqId.isEmpty()) return false;
        LinkedHashSet<String> set = completedReqIds.get(playerId);
        if (set != null && set.contains(clientReqId)) return true;
        SettlementTx active = activeTxByPlayer.get(playerId);
        return active != null && clientReqId.equals(active.clientReqId());
    }

    @Nullable
    public synchronized SettlementTx getUnresolvedTransaction(UUID playerId) {
        return activeTxByPlayer.get(playerId);
    }

    /**
     * Begins a persisted PENDING settlement transaction with a server-generated unique txId.
     * Returns null if the player already has an unresolved transaction or the clientReqId was replayed.
     */
    @Nullable
    public synchronized SettlementTx beginTransaction(UUID playerId, @Nullable String clientReqId,
                                                      String kind, String blockId, int requestedAmount) {
        String req = clientReqId != null ? clientReqId : "";
        if (activeTxByPlayer.containsKey(playerId)) return null;
        if (!req.isEmpty() && isRequestReplayed(playerId, req)) return null;
        String txId = UUID.randomUUID().toString().substring(0, 12);
        SettlementTx tx = new SettlementTx(
                txId, req, playerId, kind, blockId != null ? blockId : "",
                requestedAmount, TxState.PENDING, "", System.currentTimeMillis());
        activeTxByPlayer.put(playerId, tx);
        setDirty();
        return tx;
    }

    /** Marks a PENDING transaction cleanly finished and records its clientReqId against replay. */
    public synchronized void completeTransaction(UUID playerId, String txId, @Nullable String clientReqId) {
        SettlementTx active = activeTxByPlayer.get(playerId);
        if (active != null && active.txId().equals(txId)) {
            activeTxByPlayer.remove(playerId);
        }
        recordCompletedRequestId(playerId, clientReqId);
        setDirty();
    }

    /** Records a completed clientReqId for replay deduplication (e.g., after a multi-item repay batch finishes cleanly). */
    public synchronized void recordCompletedRequestId(UUID playerId, @Nullable String clientReqId) {
        if (clientReqId == null || clientReqId.isEmpty()) return;
        LinkedHashSet<String> set = completedReqIds.computeIfAbsent(playerId, k -> new LinkedHashSet<>());
        set.add(clientReqId);
        while (set.size() > MAX_COMPLETED_REQ_HISTORY) {
            Iterator<String> it = set.iterator();
            if (it.hasNext()) {
                it.next();
                it.remove();
            } else {
                break;
            }
        }
        setDirty();
    }

    /**
     * Aborts a PENDING transaction ONLY when guaranteed zero inventory debit happened (e.g., Status.INCOMPLETE).
     * Does NOT add clientReqId to completed history so the user can retry after fixing the precondition.
     */
    public synchronized void abortIncompleteTransaction(UUID playerId, String txId) {
        SettlementTx active = activeTxByPlayer.get(playerId);
        if (active != null && active.txId().equals(txId) && active.state() == TxState.PENDING) {
            activeTxByPlayer.remove(playerId);
            setDirty();
        }
    }

    /**
     * Transitions a PENDING transaction to UNCERTAIN (persisted in SavedData).
     * Prohibits blind retry until reconciled after inspecting logs/inventory.
     */
    public synchronized void markTransactionUncertain(UUID playerId, String txId, String reason) {
        SettlementTx active = activeTxByPlayer.get(playerId);
        if (active != null && active.txId().equals(txId)) {
            SettlementTx updated = new SettlementTx(
                    active.txId(), active.clientReqId(), active.playerId(), active.kind(),
                    active.blockId(), active.requestedAmount(), TxState.UNCERTAIN,
                    reason != null ? reason : "unknown", System.currentTimeMillis());
            activeTxByPlayer.put(playerId, updated);
            setDirty();
        }
    }

    /** OP reconciliation: clears a stuck PENDING/UNCERTAIN transaction after manual audit. */
    @Nullable
    public synchronized SettlementTx reconcileClearTransaction(UUID playerId) {
        SettlementTx removed = activeTxByPlayer.remove(playerId);
        if (removed != null) {
            recordCompletedRequestId(playerId, removed.clientReqId());
            setDirty();
        }
        return removed;
    }

    // ==================== Debt & Unpaid Block Ledger ====================

    /** Records a loaned block placement at (dim, pos) and increments owner's debt by 1. */
    public synchronized void recordLoan(UUID owner, ResourceKey<Level> dim, BlockPos pos, String blockId) {
        Map<String, Integer> debts = playerDebts.computeIfAbsent(owner, k -> new LinkedHashMap<>());
        debts.merge(blockId, 1, Integer::sum);
        unpaidWorldBlocks.computeIfAbsent(dim, k -> new HashMap<>())
                .put(pos.asLong(), new LoanedBlock(owner, blockId));
        setDirty();
    }

    /**
     * Checks if (dim, pos) is an unpaid loaned block. If so, removes it from the world ledger,
     * decrements the owner's debt by 1, and returns the LoanedBlock so caller cancels item drops!
     */
    @Nullable
    public synchronized LoanedBlock consumeUnpaidOnBreak(ResourceKey<Level> dim, BlockPos pos) {
        Map<Long, LoanedBlock> dimMap = unpaidWorldBlocks.get(dim);
        if (dimMap == null) return null;
        LoanedBlock entry = dimMap.remove(pos.asLong());
        if (entry == null) return null;

        Map<String, Integer> debts = playerDebts.get(entry.owner());
        if (debts != null) {
            int rem = debts.getOrDefault(entry.blockId(), 0) - 1;
            if (rem <= 0) debts.remove(entry.blockId());
            else debts.put(entry.blockId(), rem);
            if (debts.isEmpty()) playerDebts.remove(entry.owner());
        }
        setDirty();
        return entry;
    }

    /**
     * Repays `amount` of `blockId` for `owner`, clearing up to `amount` unpaid world block markers
     * (converting them into normal player-owned blocks that drop items normally when mined).
     */
    public synchronized int applyRepayment(UUID owner, String blockId, int amount) {
        if (amount <= 0) return 0;
        Map<String, Integer> debts = playerDebts.get(owner);
        if (debts == null) return 0;
        int owed = debts.getOrDefault(blockId, 0);
        if (owed <= 0) return 0;
        int paid = Math.min(owed, amount);
        int remaining = owed - paid;
        if (remaining <= 0) {
            debts.remove(blockId);
            if (debts.isEmpty()) playerDebts.remove(owner);
        } else {
            debts.put(blockId, remaining);
        }

        // Release up to `paid` unpaid world markers (or all if debt for this block reached 0)
        int toRelease = remaining <= 0 ? Integer.MAX_VALUE : paid;
        for (Map<Long, LoanedBlock> dimMap : unpaidWorldBlocks.values()) {
            Iterator<Map.Entry<Long, LoanedBlock>> it = dimMap.entrySet().iterator();
            while (it.hasNext() && toRelease > 0) {
                LoanedBlock lb = it.next().getValue();
                if (lb.owner().equals(owner) && lb.blockId().equals(blockId)) {
                    it.remove();
                    toRelease--;
                }
            }
        }
        setDirty();
        return paid;
    }

    @Override
    public synchronized CompoundTag save(CompoundTag tag) {
        tag.putInt("CreditLimit", creditLimit);

        ListTag playersList = new ListTag();
        for (Map.Entry<UUID, Map<String, Integer>> pe : playerDebts.entrySet()) {
            if (pe.getValue().isEmpty()) continue;
            CompoundTag pt = new CompoundTag();
            pt.putUUID("UUID", pe.getKey());
            CompoundTag dt = new CompoundTag();
            for (Map.Entry<String, Integer> de : pe.getValue().entrySet()) {
                if (de.getValue() > 0) dt.putInt(de.getKey(), de.getValue());
            }
            pt.put("Debts", dt);
            playersList.add(pt);
        }
        tag.put("PlayerDebts", playersList);

        ListTag dimsList = new ListTag();
        for (Map.Entry<ResourceKey<Level>, Map<Long, LoanedBlock>> dimEntry : unpaidWorldBlocks.entrySet()) {
            if (dimEntry.getValue().isEmpty()) continue;
            CompoundTag dt = new CompoundTag();
            dt.putString("Dim", dimEntry.getKey().location().toString());
            ListTag blocks = new ListTag();
            for (Map.Entry<Long, LoanedBlock> be : dimEntry.getValue().entrySet()) {
                CompoundTag bt = new CompoundTag();
                bt.putLong("P", be.getKey());
                bt.putUUID("O", be.getValue().owner());
                bt.putString("B", be.getValue().blockId());
                blocks.add(bt);
            }
            dt.put("Blocks", blocks);
            dimsList.add(dt);
        }
        tag.put("UnpaidBlocks", dimsList);

        ListTag pendingList = new ListTag();
        for (SettlementTx tx : activeTxByPlayer.values()) {
            CompoundTag tt = new CompoundTag();
            tt.putString("TxId", tx.txId());
            tt.putString("ReqId", tx.clientReqId());
            tt.putUUID("Player", tx.playerId());
            tt.putString("Kind", tx.kind());
            tt.putString("BlockId", tx.blockId());
            tt.putInt("Amount", tx.requestedAmount());
            tt.putString("State", tx.state().name());
            tt.putString("Reason", tx.reason());
            tt.putLong("Time", tx.timestampMs());
            pendingList.add(tt);
        }
        tag.put("PendingSettlements", pendingList);

        ListTag completedList = new ListTag();
        for (Map.Entry<UUID, LinkedHashSet<String>> ce : completedReqIds.entrySet()) {
            if (ce.getValue().isEmpty()) continue;
            CompoundTag ct = new CompoundTag();
            ct.putUUID("UUID", ce.getKey());
            ListTag ids = new ListTag();
            for (String rid : ce.getValue()) {
                ids.add(StringTag.valueOf(rid));
            }
            ct.put("Ids", ids);
            completedList.add(ct);
        }
        tag.put("CompletedReqIds", completedList);
        return tag;
    }

    public static ProjectionLoanStorage load(CompoundTag tag) {
        ProjectionLoanStorage st = new ProjectionLoanStorage();
        if (tag.contains("CreditLimit")) {
            st.creditLimit = Math.max(0, Math.min(100_000, tag.getInt("CreditLimit")));
        }
        ListTag playersList = tag.getList("PlayerDebts", Tag.TAG_COMPOUND);
        for (int i = 0; i < playersList.size(); i++) {
            CompoundTag pt = playersList.getCompound(i);
            if (!pt.hasUUID("UUID")) continue;
            UUID id = pt.getUUID("UUID");
            CompoundTag dt = pt.getCompound("Debts");
            Map<String, Integer> map = new LinkedHashMap<>();
            for (String k : dt.getAllKeys()) {
                int v = dt.getInt(k);
                if (v > 0) map.put(k, v);
            }
            if (!map.isEmpty()) st.playerDebts.put(id, map);
        }
        ListTag dimsList = tag.getList("UnpaidBlocks", Tag.TAG_COMPOUND);
        for (int i = 0; i < dimsList.size(); i++) {
            CompoundTag dt = dimsList.getCompound(i);
            ResourceLocation rl = ResourceLocation.tryParse(dt.getString("Dim"));
            if (rl == null) continue;
            ResourceKey<Level> dimKey = ResourceKey.create(Registries.DIMENSION, rl);
            Map<Long, LoanedBlock> bMap = new HashMap<>();
            ListTag blocks = dt.getList("Blocks", Tag.TAG_COMPOUND);
            for (int j = 0; j < blocks.size(); j++) {
                CompoundTag bt = blocks.getCompound(j);
                if (!bt.hasUUID("O")) continue;
                bMap.put(bt.getLong("P"), new LoanedBlock(bt.getUUID("O"), bt.getString("B")));
            }
            if (!bMap.isEmpty()) st.unpaidWorldBlocks.put(dimKey, bMap);
        }
        ListTag pendingList = tag.getList("PendingSettlements", Tag.TAG_COMPOUND);
        for (int i = 0; i < pendingList.size(); i++) {
            CompoundTag tt = pendingList.getCompound(i);
            if (!tt.hasUUID("Player")) continue;
            UUID pid = tt.getUUID("Player");
            TxState txState = TxState.UNCERTAIN;
            try {
                // Any PENDING transaction loaded after a server restart must be treated as UNCERTAIN until reconciled!
                String raw = tt.getString("State");
                if ("UNCERTAIN".equals(raw) || "PENDING".equals(raw)) {
                    txState = TxState.UNCERTAIN;
                }
            } catch (Exception ignored) {}
            String reason = tt.getString("Reason");
            if (reason.isEmpty()) reason = "服务端重启前存在未完成结算，需对账确认";
            st.activeTxByPlayer.put(pid, new SettlementTx(
                    tt.getString("TxId"),
                    tt.getString("ReqId"),
                    pid,
                    tt.getString("Kind"),
                    tt.getString("BlockId"),
                    tt.getInt("Amount"),
                    txState,
                    reason,
                    tt.getLong("Time")
            ));
        }
        ListTag completedList = tag.getList("CompletedReqIds", Tag.TAG_COMPOUND);
        for (int i = 0; i < completedList.size(); i++) {
            CompoundTag ct = completedList.getCompound(i);
            if (!ct.hasUUID("UUID")) continue;
            UUID pid = ct.getUUID("UUID");
            ListTag ids = ct.getList("Ids", Tag.TAG_STRING);
            LinkedHashSet<String> set = new LinkedHashSet<>();
            for (int j = 0; j < ids.size(); j++) {
                String rid = ids.getString(j);
                if (!rid.isEmpty()) set.add(rid);
            }
            if (!set.isEmpty()) st.completedReqIds.put(pid, set);
        }
        return st;
    }
}
