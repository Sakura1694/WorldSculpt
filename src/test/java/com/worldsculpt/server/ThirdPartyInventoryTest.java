package com.worldsculpt.server;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraftforge.items.IItemHandler;

/**
 * Phase 3 regression suite for WorldSculpt third-party tech mod IItemHandler compatibility:
 * - Super-64 Storage Drawer (slotLimit = 4096, >64 count insert/extract)
 * - Filter slot (isItemValid=true, simulate insert rejects wrong item/NBT)
 * - Read-only / output slot (rejects insert, allows conserved extract)
 * - Virtual / ghost / black-hole slot (swallows insert or emits phantom items without decrementing)
 * - Multi-slot partial failure rollback (zero item loss, zero duplication)
 * - Full NBT preservation across extract, insert, and rollback
 */
final class ThirdPartyInventoryTest {
    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError("ThirdPartyInventoryTest FAILED: " + msg);
    }

    private static ItemStack taggedDiamond(int count, String moduleTag) {
        ItemStack stack = new ItemStack(Items.DIAMOND, count);
        CompoundTag tag = stack.getOrCreateTag();
        tag.putString("tech_module", moduleTag);
        tag.putInt("charge", 4200);
        return stack;
    }

    private static class BulkDrawerHandler implements IItemHandler {
        final ItemStack[] slots;
        final int limit;
        int failSlotOnRealWrite = -1;
        int failSlotOnRealExtract = -1;

        BulkDrawerHandler(int size, int limit) {
            this.slots = new ItemStack[size];
            java.util.Arrays.fill(this.slots, ItemStack.EMPTY);
            this.limit = limit;
        }

        @Override public int getSlots() { return slots.length; }
        @Override public ItemStack getStackInSlot(int slot) { return slots[slot].copy(); }
        @Override public int getSlotLimit(int slot) { return limit; }
        @Override public boolean isItemValid(int slot, ItemStack stack) { return !stack.isEmpty(); }

        @Override
        public ItemStack insertItem(int slot, ItemStack stack, boolean simulate) {
            if (stack.isEmpty()) return ItemStack.EMPTY;
            if (!simulate && slot == failSlotOnRealWrite) {
                return stack.copy(); // Reject on real write after simulate succeeded!
            }
            ItemStack cur = slots[slot];
            if (!cur.isEmpty() && !ItemStack.isSameItemSameTags(cur, stack)) return stack.copy();
            int curCount = cur.isEmpty() ? 0 : cur.getCount();
            int accept = Math.min(stack.getCount(), Math.max(0, limit - curCount));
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
            if (!simulate && slot == failSlotOnRealExtract) {
                throw new IllegalStateException("Simulated mid-extract hardware fault");
            }
            int take = Math.min(amount, cur.getCount());
            ItemStack out = cur.copyWithCount(take);
            if (!simulate) {
                int left = cur.getCount() - take;
                slots[slot] = left <= 0 ? ItemStack.EMPTY : cur.copyWithCount(left);
            }
            return out;
        }
    }

    private static final class VirtualGhostHandler implements IItemHandler {
        final ItemStack ghost;

        VirtualGhostHandler(ItemStack ghost) {
            this.ghost = ghost.copy();
        }

        @Override public int getSlots() { return 1; }
        @Override public ItemStack getStackInSlot(int slot) { return ghost.copy(); }
        @Override public int getSlotLimit(int slot) { return 64; }
        @Override public boolean isItemValid(int slot, ItemStack stack) { return true; }
        @Override public ItemStack insertItem(int slot, ItemStack stack, boolean simulate) { return ItemStack.EMPTY; }
        @Override public ItemStack extractItem(int slot, int amount, boolean simulate) { return ghost.copyWithCount(Math.min(amount, ghost.getCount())); }
    }

    private static final class FilterHandler extends BulkDrawerHandler {
        final String allowedModule;

        FilterHandler(String allowedModule) {
            super(1, 64);
            this.allowedModule = allowedModule;
        }

        @Override
        public ItemStack insertItem(int slot, ItemStack stack, boolean simulate) {
            if (!stack.hasTag() || !allowedModule.equals(stack.getTag().getString("tech_module"))) {
                return stack.copy();
            }
            return super.insertItem(slot, stack, simulate);
        }
    }

    private static final class ReadOnlyHandler extends BulkDrawerHandler {
        ReadOnlyHandler(ItemStack initial) {
            super(1, 64);
            slots[0] = initial.copy();
        }

        @Override
        public ItemStack insertItem(int slot, ItemStack stack, boolean simulate) {
            return stack.copy();
        }
    }

    static void run() {
        ItemStack alpha20 = taggedDiamond(20, "alpha");
        ItemStack beta20 = taggedDiamond(20, "beta");

        // 1. Super-64 Storage Drawer (count > 64) count, insert, extract, and full NBT preservation
        var drawer = new BulkDrawerHandler(2, 4096);
        drawer.slots[0] = taggedDiamond(1500, "alpha");
        check(SafeItemHandler.countExtractable(drawer, s -> s.is(Items.DIAMOND)) == 1500L, "drawer count 1500");

        var insRes = SafeItemHandler.insertTransactional(drawer, 0, taggedDiamond(300, "alpha"), false);
        check(insRes.ok() && insRes.inserted() == 300 && insRes.remainder().isEmpty()
                && drawer.getStackInSlot(0).getCount() == 1800, "drawer insert beyond 64");

        var extRes = SafeItemHandler.extractTransactional(drawer, s -> s.is(Items.DIAMOND), 250, true);
        check(extRes.ok() && extRes.extracted() == 250 && drawer.getStackInSlot(0).getCount() == 1550
                && SafeItemHandler.exactEqual(extRes.stacks().get(0), taggedDiamond(250, "alpha")),
                "drawer extract 250 with NBT preserved");

        // 2. Multi-slot partial write failure rolls back slot 0 cleanly (no loss, no dupe)
        var multiWrite = new BulkDrawerHandler(2, 16);
        multiWrite.failSlotOnRealWrite = 1;
        var multiFail = SafeItemHandler.insertTransactional(multiWrite, -1, alpha20, false);
        check(!multiFail.ok() && multiFail.inserted() == 0 && multiFail.rolledBack()
                && SafeItemHandler.exactEqual(multiFail.remainder(), alpha20)
                && multiWrite.getStackInSlot(0).isEmpty() && multiWrite.getStackInSlot(1).isEmpty(),
                "multi-slot partial insert failure rolled back completely");

        // 3. Multi-slot mid-extract fault rolls back slot 0 cleanly
        var multiRead = new BulkDrawerHandler(2, 64);
        multiRead.slots[0] = taggedDiamond(12, "alpha");
        multiRead.slots[1] = taggedDiamond(12, "alpha");
        multiRead.failSlotOnRealExtract = 1;
        var readFail = SafeItemHandler.extractTransactional(multiRead, s -> s.is(Items.DIAMOND), 20, true);
        check(!readFail.ok() && readFail.extracted() == 0 && readFail.rolledBack()
                && SafeItemHandler.exactEqual(multiRead.getStackInSlot(0), taggedDiamond(12, "alpha"))
                && SafeItemHandler.exactEqual(multiRead.getStackInSlot(1), taggedDiamond(12, "alpha")),
                "multi-slot mid-extract fault rolled back completely");

        // 4. Virtual / ghost / black-hole slot rejected on BOTH insert and extract
        var ghost = new VirtualGhostHandler(alpha20);
        var ghostIns = SafeItemHandler.insertTransactional(ghost, 0, alpha20, false);
        check(!ghostIns.ok() && ghostIns.inserted() == 0 && SafeItemHandler.exactEqual(ghostIns.remainder(), alpha20),
                "black-hole virtual insert rejected");
        var ghostExt = SafeItemHandler.extractTransactional(ghost, s -> s.is(Items.DIAMOND), 10, false);
        check(!ghostExt.ok() && ghostExt.extracted() == 0 && ghostExt.stacks().isEmpty(),
                "phantom virtual extract rejected (no dupe)");

        // 5. Filter slot rejects beta via simulate=true and accepts alpha cleanly
        var filter = new FilterHandler("alpha");
        var fReject = SafeItemHandler.insertTransactional(filter, 0, beta20, false);
        check(!fReject.ok() && filter.getStackInSlot(0).isEmpty(), "filter rejected wrong NBT");
        var fAccept = SafeItemHandler.insertTransactional(filter, 0, alpha20, false);
        check(fAccept.ok() && SafeItemHandler.exactEqual(filter.getStackInSlot(0), alpha20), "filter accepted matching NBT");

        // 6. Read-only slot refuses insert, permits conserved extract
        var ro = new ReadOnlyHandler(alpha20);
        var roIns = SafeItemHandler.insertTransactional(ro, 0, alpha20, false);
        check(!roIns.ok() && ro.getStackInSlot(0).getCount() == 20, "read-only refused insert");
        var roExt = SafeItemHandler.extractTransactional(ro, s -> s.is(Items.DIAMOND), 15, true);
        check(roExt.ok() && roExt.extracted() == 15 && ro.getStackInSlot(0).getCount() == 5, "read-only conserved extract");

        System.out.println("PASS Phase 3 third-party IItemHandler: super-64 drawer, multi-slot rollback,"
                + " virtual/ghost defense, filter slot, read-only slot & exact NBT preservation");
    }
}
