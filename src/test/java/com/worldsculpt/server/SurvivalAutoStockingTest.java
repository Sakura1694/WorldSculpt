package com.worldsculpt.server;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraftforge.items.IItemHandler;

import java.util.Arrays;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Phase 4 regression suite for SurvivalAutoStocking:
 * - Strict blueprint container NBT parsing (LootTable / ForgeCaps / malformed / mismatched BE downgraded to manual)
 * - Atomic two-phase slot settlement with exact NBT preservation and zero cross-tick debit
 * - Existing occupied slot protection & partial top-up idempotency
 * - Pre-simulate rejection (zero source debit), mid-write failure rollback, and virtual black-hole rollback
 * - Unrecoverable rollback -> UNCERTAIN ledger lock blocking blind retries
 * - PocketPages INCOMPLETE / UNCERTAIN handling and insufficient-stock safe downgrade to manual checklist
 * - Replay protection and cross-player region/supply lease conflict detection
 */
final class SurvivalAutoStockingTest {
    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError("SurvivalAutoStockingTest FAILED: " + msg);
    }

    private static ItemStack taggedIron(int count, String label) {
        ItemStack st = new ItemStack(Items.IRON_INGOT, count);
        CompoundTag tag = st.getOrCreateTag();
        tag.putString("ws_batch", label);
        tag.putInt("grade", 7);
        return st;
    }

    private static CompoundTag chestNbt(ItemStack... slotPairs) {
        CompoundTag root = new CompoundTag();
        root.putString("id", "minecraft:chest");
        ListTag items = new ListTag();
        for (int i = 0; i < slotPairs.length; i++) {
            ItemStack st = slotPairs[i];
            if (st == null || st.isEmpty()) continue;
            CompoundTag entry = new CompoundTag();
            entry.putByte("Slot", (byte) i);
            st.save(entry);
            items.add(entry);
        }
        root.put("Items", items);
        return root;
    }

    private static class SimpleHandler implements IItemHandler {
        final ItemStack[] slots;
        final int limit;
        int failRealWriteSlot = -1;
        boolean readOnly = false;
        boolean blackHole = false;

        SimpleHandler(int size, int limit) {
            this.slots = new ItemStack[size];
            Arrays.fill(this.slots, ItemStack.EMPTY);
            this.limit = limit;
        }

        @Override public int getSlots() { return slots.length; }
        @Override public ItemStack getStackInSlot(int slot) { return slots[slot].copy(); }
        @Override public int getSlotLimit(int slot) { return limit; }
        @Override public boolean isItemValid(int slot, ItemStack stack) { return !readOnly && !stack.isEmpty(); }

        @Override
        public ItemStack insertItem(int slot, ItemStack stack, boolean simulate) {
            if (stack.isEmpty() || readOnly) return stack.copy();
            if (blackHole) return ItemStack.EMPTY; // Claims accepted, never stores!
            if (!simulate && slot == failRealWriteSlot) return stack.copy();
            ItemStack cur = slots[slot];
            if (!cur.isEmpty() && !ItemStack.isSameItemSameTags(cur, stack)) return stack.copy();
            int curCount = cur.isEmpty() ? 0 : cur.getCount();
            int cap = Math.min(limit, stack.getMaxStackSize() == 1 ? 1 : limit);
            int accept = Math.min(stack.getCount(), Math.max(0, cap - curCount));
            if (accept <= 0) return stack.copy();
            if (!simulate) {
                slots[slot] = stack.copyWithCount(curCount + accept);
            }
            int rem = stack.getCount() - accept;
            return rem <= 0 ? ItemStack.EMPTY : stack.copyWithCount(rem);
        }

        @Override
        public ItemStack extractItem(int slot, int amount, boolean simulate) {
            ItemStack cur = slots[slot];
            if (cur.isEmpty() || amount <= 0) return ItemStack.EMPTY;
            int take = Math.min(amount, cur.getCount());
            ItemStack out = cur.copyWithCount(take);
            if (!simulate) {
                int left = cur.getCount() - take;
                slots[slot] = left <= 0 ? ItemStack.EMPTY : cur.copyWithCount(left);
            }
            return out;
        }
    }

    private static SurvivalAutoStocking.StockSource handlerSource(IItemHandler supply) {
        return (templateUnit, needed) -> {
            SafeItemHandler.ExtractResult ext = SafeItemHandler.extractTransactional(
                    supply,
                    st -> !st.isEmpty() && SafeItemHandler.exactEqual(st.copyWithCount(1), templateUnit),
                    needed,
                    false);
            if (!ext.ok()) {
                if (!ext.rolledBack()) {
                    return SurvivalAutoStocking.SourceDebit.uncertain(ext.reason());
                }
                return SurvivalAutoStocking.SourceDebit.ok(0, () -> true);
            }
            return SurvivalAutoStocking.SourceDebit.ok(ext.extracted(), () -> {
                for (ItemStack st : ext.stacks()) {
                    SafeItemHandler.InsertResult back = SafeItemHandler.insertTransactional(supply, -1, st.copy(), false);
                    if (!back.ok() || back.inserted() != st.getCount()) return false;
                }
                return true;
            });
        };
    }

    static void run() {
        UUID alice = UUID.randomUUID();
        UUID bob = UUID.randomUUID();
        ProjectionLoanStorage loans = new ProjectionLoanStorage();

        // 1. Blueprint NBT parser safety checks
        CompoundTag goodChest = chestNbt(taggedIron(24, "alpha"), new ItemStack(Items.REDSTONE, 16));
        var parsedGood = SurvivalAutoStocking.parseContainerDemands(Blocks.CHEST.defaultBlockState(), goodChest);
        check(parsedGood.safe() && parsedGood.demands().size() == 2, "valid chest NBT should parse safely");
        check(SafeItemHandler.exactEqual(parsedGood.demands().get(0).desired(), taggedIron(24, "alpha")),
                "parsed demand must preserve exact NBT");

        CompoundTag lootChest = chestNbt(new ItemStack(Items.DIAMOND, 4));
        lootChest.putString("LootTable", "minecraft:chests/simple_dungeon");
        check(!SurvivalAutoStocking.parseContainerDemands(Blocks.CHEST.defaultBlockState(), lootChest).safe(),
                "LootTable container must downgrade to manual");

        CompoundTag capsChest = chestNbt(new ItemStack(Items.DIAMOND, 4));
        capsChest.put("ForgeCaps", new CompoundTag());
        check(!SurvivalAutoStocking.parseContainerDemands(Blocks.CHEST.defaultBlockState(), capsChest).safe(),
                "ForgeCaps container must downgrade to manual");

        CompoundTag wrongBe = chestNbt(new ItemStack(Items.STONE, 8));
        check(!SurvivalAutoStocking.parseContainerDemands(Blocks.FURNACE.defaultBlockState(), wrongBe).safe(),
                "mismatched BlockEntity type must downgrade to manual");

        CompoundTag dupSlot = new CompoundTag();
        dupSlot.putString("id", "minecraft:chest");
        ListTag dupItems = new ListTag();
        for (int i = 0; i < 2; i++) {
            CompoundTag e = new CompoundTag();
            e.putByte("Slot", (byte) 3);
            new ItemStack(Items.STONE, 4).save(e);
            dupItems.add(e);
        }
        dupSlot.put("Items", dupItems);
        check(!SurvivalAutoStocking.parseContainerDemands(Blocks.CHEST.defaultBlockState(), dupSlot).safe(),
                "duplicate slot NBT must downgrade to manual");

        // 2. Transactional stocking from super-64 supply drawer + exact NBT conservation
        SimpleHandler supplyDrawer = new SimpleHandler(4, 4096);
        supplyDrawer.slots[0] = taggedIron(500, "alpha");
        supplyDrawer.slots[1] = new ItemStack(Items.REDSTONE, 200);
        SimpleHandler targetChest = new SimpleHandler(27, 64);

        var report = new SurvivalAutoStocking.StockReport();
        for (var d : parsedGood.demands()) {
            String fatal = SurvivalAutoStocking.settleSlot(alice, loans, targetChest, d, handlerSource(supplyDrawer), report);
            check(fatal == null, "normal stocking must not halt: " + fatal);
        }
        check(report.stockedSlots == 2 && report.stockedItems == 40, "expected 2 slots / 40 items stocked");
        check(supplyDrawer.slots[0].getCount() == 476 && supplyDrawer.slots[1].getCount() == 184,
                "supply drawer must decrement by exact amount");
        check(SafeItemHandler.exactEqual(targetChest.slots[0], taggedIron(24, "alpha")),
                "target slot 0 must hold exact NBT stack");
        check(targetChest.slots[1].getCount() == 16 && targetChest.slots[1].getItem() == Items.REDSTONE,
                "target slot 1 must hold 16 redstone");
        check(loans.getUnresolvedTransaction(alice) == null, "no unresolved tx after clean settlement");

        // 3. Idempotent top-up + occupied non-matching slot protection
        targetChest.slots[2] = taggedIron(10, "alpha"); // already has 10, demand 25 -> delta 15
        targetChest.slots[3] = taggedIron(5, "beta");   // different NBT -> MUST NOT overwrite
        var topUpReport = new SurvivalAutoStocking.StockReport();
        check(SurvivalAutoStocking.settleSlot(alice, loans, targetChest,
                new SurvivalAutoStocking.SlotDemand(0, taggedIron(24, "alpha")),
                handlerSource(supplyDrawer), topUpReport) == null, "already stocked slot should succeed");
        check(topUpReport.alreadyStocked == 1 && supplyDrawer.slots[0].getCount() == 476,
                "already stocked slot must not double-debit");
        check(SurvivalAutoStocking.settleSlot(alice, loans, targetChest,
                new SurvivalAutoStocking.SlotDemand(2, taggedIron(25, "alpha")),
                handlerSource(supplyDrawer), topUpReport) == null, "partial top-up should succeed");
        check(targetChest.slots[2].getCount() == 25 && supplyDrawer.slots[0].getCount() == 461,
                "partial top-up must only consume exact delta (15)");
        check(SurvivalAutoStocking.settleSlot(alice, loans, targetChest,
                new SurvivalAutoStocking.SlotDemand(3, taggedIron(12, "alpha")),
                handlerSource(supplyDrawer), topUpReport) == null, "occupied mismatch slot should skip safely");
        check(SafeItemHandler.exactEqual(targetChest.slots[3], taggedIron(5, "beta")),
                "occupied slot with different NBT must never be overwritten");
        check(topUpReport.skippedOccupied == 1 && topUpReport.manualRemaining.getOrDefault("minecraft:iron_ingot", 0) == 12,
                "occupied mismatch must be downgraded to manual checklist");

        // 4. Target read-only pre-simulate rejection -> ZERO source touch
        SimpleHandler readOnlyTarget = new SimpleHandler(9, 64);
        readOnlyTarget.readOnly = true;
        AtomicInteger sourceCalls = new AtomicInteger();
        var roReport = new SurvivalAutoStocking.StockReport();
        SurvivalAutoStocking.settleSlot(alice, loans, readOnlyTarget,
                new SurvivalAutoStocking.SlotDemand(0, taggedIron(8, "alpha")),
                (u, n) -> {
                    sourceCalls.incrementAndGet();
                    return SurvivalAutoStocking.SourceDebit.ok(n, () -> true);
                }, roReport);
        check(sourceCalls.get() == 0 && roReport.skippedRefused == 1,
                "read-only target rejected in simulate must never touch source");

        // 5. Target mid-write failure + virtual black-hole rollback -> ZERO loss, ZERO dupe
        int supplyBeforeFail = supplyDrawer.slots[0].getCount();
        SimpleHandler flakyTarget = new SimpleHandler(9, 64);
        flakyTarget.failRealWriteSlot = 0;
        var failReport = new SurvivalAutoStocking.StockReport();
        String failRes = SurvivalAutoStocking.settleSlot(alice, loans, flakyTarget,
                new SurvivalAutoStocking.SlotDemand(0, taggedIron(20, "alpha")),
                handlerSource(supplyDrawer), failReport);
        check(failRes == null && failReport.rolledBackCount == 1, "flaky target should roll back cleanly");
        check(supplyDrawer.slots[0].getCount() == supplyBeforeFail && flakyTarget.slots[0].isEmpty(),
                "mid-write failure must restore supply drawer 100%");
        check(failReport.manualRemaining.getOrDefault("minecraft:iron_ingot", 0) == 20,
                "rolled-back items must downgrade to manual checklist");

        SimpleHandler blackHoleTarget = new SimpleHandler(9, 64);
        blackHoleTarget.blackHole = true;
        var bhReport = new SurvivalAutoStocking.StockReport();
        String bhRes = SurvivalAutoStocking.settleSlot(alice, loans, blackHoleTarget,
                new SurvivalAutoStocking.SlotDemand(0, taggedIron(15, "alpha")),
                handlerSource(supplyDrawer), bhReport);
        check(bhRes == null && bhReport.rolledBackCount == 1, "black-hole target must be caught and rolled back");
        check(supplyDrawer.slots[0].getCount() == supplyBeforeFail,
                "black-hole target must not swallow items from supply drawer");

        // 6. Insufficient stock safe downgrade
        SimpleHandler lowSupply = new SimpleHandler(1, 64);
        lowSupply.slots[0] = new ItemStack(Items.COPPER_INGOT, 10);
        SimpleHandler copperTarget = new SimpleHandler(9, 64);
        var lowReport = new SurvivalAutoStocking.StockReport();
        String lowRes = SurvivalAutoStocking.settleSlot(alice, loans, copperTarget,
                new SurvivalAutoStocking.SlotDemand(0, new ItemStack(Items.COPPER_INGOT, 32)),
                handlerSource(lowSupply), lowReport);
        check(lowRes == null && copperTarget.slots[0].getCount() == 10 && lowSupply.slots[0].isEmpty(),
                "insufficient stock should transfer available 10 cleanly");
        check(lowReport.manualRemaining.getOrDefault("minecraft:copper_ingot", 0) == 22,
                "shortfall of 22 must be downgraded to manual checklist");

        // 7. PocketPages INCOMPLETE halts cleanly with zero stuck transaction
        var incReport = new SurvivalAutoStocking.StockReport();
        String incRes = SurvivalAutoStocking.settleSlot(alice, loans, copperTarget,
                new SurvivalAutoStocking.SlotDemand(1, new ItemStack(Items.GOLD_INGOT, 16)),
                (u, n) -> SurvivalAutoStocking.SourceDebit.incomplete("PocketPages API 不可用"),
                incReport);
        check(incRes != null && loans.getUnresolvedTransaction(alice) == null,
                "INCOMPLETE must halt safely and abort PENDING tx without locking ledger");
        check(incReport.manualRemaining.getOrDefault("minecraft:gold_ingot", 0) == 16,
                "INCOMPLETE shortfall must appear in manual checklist");

        // 8. Unrecoverable rollback locks ledger in UNCERTAIN and blocks blind retry
        SimpleHandler brokenRollbackTarget = new SimpleHandler(9, 64);
        brokenRollbackTarget.failRealWriteSlot = 0;
        var uncReport = new SurvivalAutoStocking.StockReport();
        String uncRes = SurvivalAutoStocking.settleSlot(alice, loans, brokenRollbackTarget,
                new SurvivalAutoStocking.SlotDemand(0, new ItemStack(Items.EMERALD, 8)),
                (u, n) -> SurvivalAutoStocking.SourceDebit.ok(n, () -> false),
                uncReport);
        check(uncRes != null && loans.getUnresolvedTransaction(alice) != null
                && loans.getUnresolvedTransaction(alice).state() == ProjectionLoanStorage.TxState.UNCERTAIN,
                "failed rollback must persist UNCERTAIN tx");
        String blockedRetry = SurvivalAutoStocking.settleSlot(alice, loans, copperTarget,
                new SurvivalAutoStocking.SlotDemand(2, new ItemStack(Items.STONE, 4)),
                (u, n) -> SurvivalAutoStocking.SourceDebit.ok(n, () -> true),
                uncReport);
        check(blockedRetry != null && copperTarget.slots[2].isEmpty(),
                "unresolved UNCERTAIN tx must block blind retries");
        loans.reconcileClearTransaction(alice);
        check(loans.getUnresolvedTransaction(alice) == null, "OP reconciliation clears UNCERTAIN tx");

        // 9. Replay protection + RegionLease concurrency check
        loans.recordCompletedRequestId(alice, "auto-stock-req-001");
        check(loans.isRequestReplayed(alice, "auto-stock-req-001"), "replayed reqId must be rejected");
        check(!loans.isRequestReplayed(bob, "auto-stock-req-001"), "reqId replay scope is per-player");

        var supplyLease = new LargeEditScheduler.RegionLease(
                "astock-1", alice, Level.OVERWORLD, 100, 64, 100, 100, 64, 100, "AUTO_STOCK_SRC");
        var bobEdit = new LargeEditScheduler.RegionLease(
                "paste-2", bob, Level.OVERWORLD, 98, 60, 98, 105, 70, 105, "PASTE");
        check(supplyLease.intersects(bobEdit), "world supply container lease must conflict with overlapping edits by other players");

        System.out.println("SurvivalAutoStockingTest PASSED: parser safety, atomic NBT stocking, occupied protection, rollback, INCOMPLETE/UNCERTAIN, replay & leases");
    }
}
