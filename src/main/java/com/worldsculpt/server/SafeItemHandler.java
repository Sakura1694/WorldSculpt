package com.worldsculpt.server;

import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraftforge.common.capabilities.ForgeCapabilities;
import net.minecraftforge.items.IItemHandler;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;

/**
 * Conservation-first transaction helper for ForgeCapabilities.ITEM_HANDLER / IItemHandler.
 * - Always runs simulate=true before mutating any third-party inventory
 * - Supports super-64 stacks (drawers / bulk storage), filter slots, read-only slots
 * - Detects and rejects virtual / ghost / black-hole / duping slots via before/after delta checks
 * - Preserves full ItemStack NBT and ForgeCaps across insert, extract, and rollback
 */
public final class SafeItemHandler {
    private static final int MAX_SLOTS_SCAN = 4096;

    private SafeItemHandler() {}

    public record ExtractResult(boolean ok, int extracted, List<ItemStack> stacks, boolean rolledBack, String reason) {}

    public record InsertResult(boolean ok, int inserted, ItemStack remainder, boolean rolledBack, String reason) {}

    private record PlannedPull(int slot, int amount, ItemStack expectedBefore) {}

    private record ExecutedPull(int slot, ItemStack taken, ItemStack before) {}

    private record ExecutedPush(int slot, int delta, ItemStack before) {}

    public static boolean exactEqual(@Nullable ItemStack a, @Nullable ItemStack b) {
        if (a == b) return true;
        boolean aEmpty = a == null || a.isEmpty();
        boolean bEmpty = b == null || b.isEmpty();
        if (aEmpty || bEmpty) return aEmpty == bEmpty;
        if (!ItemStack.matches(a, b)) return false;
        return a.save(new CompoundTag()).equals(b.save(new CompoundTag()));
    }

    @Nullable
    public static IItemHandler resolveBlockEntityHandler(@Nullable BlockEntity be, @Nullable Direction side) {
        if (be == null || be.isRemoved()) return null;
        try {
            var cap = be.getCapability(ForgeCapabilities.ITEM_HANDLER, side);
            if (cap.isPresent()) {
                return cap.orElse(null);
            }
            if (side != null) {
                var unsided = be.getCapability(ForgeCapabilities.ITEM_HANDLER, null);
                if (unsided.isPresent()) {
                    return unsided.orElse(null);
                }
            }
        } catch (Throwable ignored) {}
        return null;
    }

    /**
     * Counts extractable items matching {@code pureMatcher} using simulate=true per slot.
     * Supports super-64 slots (e.g. Storage Drawers) via long accumulation.
     */
    public static long countExtractable(@Nullable IItemHandler handler, Predicate<ItemStack> pureMatcher) {
        if (handler == null || pureMatcher == null) return 0L;
        long total = 0L;
        int slots = Math.min(MAX_SLOTS_SCAN, Math.max(0, handler.getSlots()));
        for (int i = 0; i < slots; i++) {
            ItemStack st;
            try {
                st = handler.getStackInSlot(i);
            } catch (RuntimeException ex) {
                continue;
            }
            if (st.isEmpty() || !pureMatcher.test(st.copy())) continue;
            int want = st.getCount();
            if (want <= 0) continue;
            try {
                ItemStack sim = handler.extractItem(i, want, true);
                if (!sim.isEmpty() && sim.getCount() > 0 && sim.getCount() <= want && pureMatcher.test(sim.copy())) {
                    total += sim.getCount();
                }
            } catch (RuntimeException ignored) {}
        }
        return total;
    }

    /**
     * Transactionally extracts up to {@code maxNeed} matching items from {@code handler}:
     * 1) Pre-simulates across slots with simulate=true.
     * 2) Executes real extractions while verifying stored count actually decreased by the exact returned amount
     *    (defeating virtual/ghost/infinite slots that would otherwise duplicate items).
     * 3) Rolls back all prior slots if any slot fails or breaks conservation.
     */
    public static ExtractResult extractTransactional(@Nullable IItemHandler handler,
                                                     Predicate<ItemStack> pureMatcher,
                                                     int maxNeed,
                                                     boolean requireExact) {
        if (handler == null || pureMatcher == null || maxNeed <= 0) {
            return new ExtractResult(false, 0, List.of(), true, "无效的提取请求");
        }
        int slots = Math.min(MAX_SLOTS_SCAN, Math.max(0, handler.getSlots()));
        List<PlannedPull> plan = new ArrayList<>();
        int plannedTotal = 0;

        for (int i = 0; i < slots && plannedTotal < maxNeed; i++) {
            ItemStack before;
            try {
                before = handler.getStackInSlot(i).copy();
            } catch (RuntimeException ex) {
                continue;
            }
            if (before.isEmpty() || !pureMatcher.test(before.copy())) continue;
            int want = Math.min(maxNeed - plannedTotal, before.getCount());
            ItemStack sim;
            try {
                sim = handler.extractItem(i, want, true);
            } catch (RuntimeException ex) {
                continue;
            }
            if (sim.isEmpty() || sim.getCount() <= 0 || sim.getCount() > want
                    || sim.getCount() > before.getCount()
                    || !ItemStack.isSameItemSameTags(sim, before)
                    || !pureMatcher.test(sim.copy())) {
                continue;
            }
            plan.add(new PlannedPull(i, sim.getCount(), before));
            plannedTotal += sim.getCount();
        }

        if (plannedTotal == 0 || (requireExact && plannedTotal < maxNeed)) {
            return new ExtractResult(false, 0, List.of(), true, "可用库存不足");
        }

        List<ExecutedPull> executed = new ArrayList<>(plan.size());
        List<ItemStack> collected = new ArrayList<>(plan.size());
        int totalTaken = 0;
        String failReason = "";

        for (PlannedPull p : plan) {
            ItemStack liveBefore;
            try {
                liveBefore = handler.getStackInSlot(p.slot()).copy();
            } catch (RuntimeException ex) {
                failReason = "读取容器槽位异常: " + ex.getMessage();
                break;
            }
            if (!exactEqual(liveBefore, p.expectedBefore())) {
                failReason = "容器内容在提取前已变化";
                break;
            }
            ItemStack actual;
            try {
                actual = handler.extractItem(p.slot(), p.amount(), false);
            } catch (RuntimeException ex) {
                failReason = "容器提取异常: " + ex.getMessage();
                break;
            }
            ItemStack liveAfter;
            try {
                liveAfter = handler.getStackInSlot(p.slot()).copy();
            } catch (RuntimeException ex) {
                failReason = "容器写后校验异常: " + ex.getMessage();
                if (!actual.isEmpty()) executed.add(new ExecutedPull(p.slot(), actual.copy(), liveBefore));
                break;
            }
            int beforeCount = liveBefore.getCount();
            int afterCount = liveAfter.isEmpty() ? 0 : liveAfter.getCount();
            int storedDelta = beforeCount - afterCount;

            if (actual.isEmpty() || actual.getCount() != p.amount()
                    || !ItemStack.isSameItemSameTags(actual, liveBefore)
                    || !pureMatcher.test(actual.copy())
                    || storedDelta != actual.getCount()) {
                // Virtual/ghost slot (storedDelta == 0) -> discard phantom output without crediting!
                if (storedDelta > 0) {
                    executed.add(new ExecutedPull(p.slot(), liveBefore.copyWithCount(storedDelta), liveBefore));
                }
                failReason = storedDelta == 0
                        ? "检测到虚拟或只读槽位（未实际扣减库存），已拒绝提取"
                        : "容器提取数量与实际库存变动不一致，已回滚";
                break;
            }
            executed.add(new ExecutedPull(p.slot(), actual.copy(), liveBefore));
            collected.add(actual.copy());
            totalTaken += actual.getCount();
        }

        if (failReason.isEmpty() && (!requireExact || totalTaken == maxNeed)) {
            return new ExtractResult(true, totalTaken, List.copyOf(collected), false, "");
        }

        boolean rolledBack = rollbackPulls(handler, executed);
        return new ExtractResult(false, 0, List.of(), rolledBack, failReason);
    }

    private static boolean rollbackPulls(IItemHandler handler, List<ExecutedPull> executed) {
        boolean allOk = true;
        for (int i = executed.size() - 1; i >= 0; i--) {
            ExecutedPull ep = executed.get(i);
            try {
                ItemStack rem = handler.insertItem(ep.slot(), ep.taken().copy(), false);
                if (!rem.isEmpty() || !exactEqual(handler.getStackInSlot(ep.slot()), ep.before())) {
                    allOk = false;
                }
            } catch (RuntimeException ex) {
                allOk = false;
            }
        }
        return allOk;
    }

    /**
     * Transactionally inserts {@code stack} into either a specific {@code targetSlot} (>= 0) or across
     * {@code handler} slots (< 0), enforcing simulate=true pre-checks, stored-count delta verification,
     * and full rollback if a partial insert fails or a virtual/black-hole slot swallows items.
     */
    public static InsertResult insertTransactional(@Nullable IItemHandler handler,
                                                   int targetSlot,
                                                   @Nullable ItemStack stack,
                                                   boolean allowPartial) {
        if (handler == null || stack == null || stack.isEmpty()) {
            return new InsertResult(false, 0, stack == null ? ItemStack.EMPTY : stack.copy(), true, "无效的写入请求");
        }
        int slots = Math.min(MAX_SLOTS_SCAN, Math.max(0, handler.getSlots()));
        if (targetSlot >= slots) {
            return new InsertResult(false, 0, stack.copy(), true, "目标槽位越界");
        }

        int start = targetSlot >= 0 ? targetSlot : 0;
        int end = targetSlot >= 0 ? targetSlot + 1 : slots;

        // Phase 1: simulate=true plan
        int remainingToPlan = stack.getCount();
        List<int[]> planned = new ArrayList<>(); // {slot, acceptCount}
        for (int i = start; i < end && remainingToPlan > 0; i++) {
            int limit;
            try {
                limit = handler.getSlotLimit(i);
            } catch (RuntimeException ex) {
                continue;
            }
            if (limit <= 0) continue;
            ItemStack probe = stack.copyWithCount(remainingToPlan);
            try {
                if (!handler.isItemValid(i, probe.copy())) continue;
                ItemStack simRem = handler.insertItem(i, probe.copy(), true);
                if (simRem.getCount() > remainingToPlan) continue;
                int accepted = remainingToPlan - simRem.getCount();
                if (accepted <= 0) continue;
                if (!simRem.isEmpty() && !ItemStack.isSameItemSameTags(simRem, stack)) continue;
                planned.add(new int[]{i, accepted});
                remainingToPlan -= accepted;
            } catch (RuntimeException ignored) {}
        }

        int plannedTotal = stack.getCount() - remainingToPlan;
        if (plannedTotal <= 0 || (!allowPartial && plannedTotal < stack.getCount())) {
            return new InsertResult(false, 0, stack.copy(), true, "目标容器空间不足或槽位拒绝写入");
        }

        // Phase 2: real insert with per-slot before/after count conservation check
        List<ExecutedPush> executed = new ArrayList<>(planned.size());
        int totalInserted = 0;
        String failReason = "";

        for (int[] step : planned) {
            int slot = step[0];
            int want = step[1];
            ItemStack before;
            try {
                before = handler.getStackInSlot(slot).copy();
            } catch (RuntimeException ex) {
                failReason = "读取目标槽位异常: " + ex.getMessage();
                break;
            }
            int beforeCount = before.isEmpty() ? 0 : before.getCount();
            ItemStack attempt = stack.copyWithCount(want);
            ItemStack actualRem;
            try {
                actualRem = handler.insertItem(slot, attempt.copy(), false);
            } catch (RuntimeException ex) {
                failReason = "写入目标槽位异常: " + ex.getMessage();
                break;
            }
            ItemStack after;
            try {
                after = handler.getStackInSlot(slot).copy();
            } catch (RuntimeException ex) {
                failReason = "目标写后校验异常: " + ex.getMessage();
                break;
            }
            int afterCount = after.isEmpty() ? 0 : after.getCount();
            int storedDelta = afterCount - beforeCount;
            int claimedInserted = want - actualRem.getCount();

            boolean remOk = actualRem.isEmpty() || (ItemStack.isSameItemSameTags(actualRem, stack) && actualRem.getCount() <= want);
            boolean afterOk = storedDelta == 0 || (!after.isEmpty() && ItemStack.isSameItemSameTags(after, stack));

            if (storedDelta > 0) {
                executed.add(new ExecutedPush(slot, storedDelta, before));
            }
            if (!remOk || !afterOk || claimedInserted <= 0 || storedDelta != claimedInserted
                    || (!allowPartial && claimedInserted < want)) {
                failReason = storedDelta != claimedInserted
                        ? "检测到虚拟/黑洞或异常槽位（写入量与库存增量不一致），已回滚"
                        : "目标槽位部分写入失败，已回滚";
                break;
            }
            totalInserted += claimedInserted;
        }

        if (failReason.isEmpty() && (allowPartial ? totalInserted > 0 : totalInserted == stack.getCount())) {
            int left = stack.getCount() - totalInserted;
            return new InsertResult(true, totalInserted,
                    left > 0 ? stack.copyWithCount(left) : ItemStack.EMPTY, false, "");
        }

        boolean rolledBack = rollbackPushes(handler, executed);
        return new InsertResult(false, 0, stack.copy(), rolledBack, failReason);
    }

    private static boolean rollbackPushes(IItemHandler handler, List<ExecutedPush> executed) {
        boolean allOk = true;
        for (int i = executed.size() - 1; i >= 0; i--) {
            ExecutedPush ep = executed.get(i);
            try {
                ItemStack back = handler.extractItem(ep.slot(), ep.delta(), false);
                if (back.isEmpty() || back.getCount() != ep.delta()
                        || !exactEqual(handler.getStackInSlot(ep.slot()), ep.before())) {
                    allOk = false;
                }
            } catch (RuntimeException ex) {
                allOk = false;
            }
        }
        return allOk;
    }
}
