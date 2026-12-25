package com.worldsculpt.server;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.ShulkerBoxBlock;
import net.minecraftforge.common.capabilities.ForgeCapabilities;
import net.minecraftforge.items.IItemHandler;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Shared server-side Player Inventory service for ALL Blueprint Projection loan counting,
 * inspection, placement consumption, and repayment deduction.
 *
 * Strict separation of paths (per POCKETPAGES_API.md):
 * - When PocketPages ("pocketpages") IS installed:
 *   1. Uses PocketPagesAdapter (dev.pages.PocketPagesAPI v1) as the SOLE source for hotbar (0..8)
 *      and all pages (9+). NEVER overlaps with Inventory.items or player ITEM_HANDLER!
 *   2. Handles vanilla offhand separately (non-overlapping with PocketPagesAPI).
 *   3. NEVER reflects internal player fields, NEVER touches PlayerPersisted.pocketpages NBT,
 *      NEVER calls internal Storage/PageInventory, and NEVER switches the player's active page.
 *   4. If PocketPages is missing API (e.g. 3.0.5), version != 1, or fails, returns INCOMPLETE
 *      or UNCERTAIN — NEVER falls back to vanilla Inventory.items and NEVER treats failure as 0 stock!
 * - When PocketPages is NOT installed:
 *   1. Uses standard vanilla Inventory.items + offhand + writable nested backpack items / Shulker Boxes.
 */
public final class PlayerInventoryHelper {
    private PlayerInventoryHelper() {}

    public enum Status {
        /** Authoritative result; safe to settle ledger. */
        OK,
        /** Inventory state incomplete/unavailable (e.g. PocketPages 3.0.5 without API or version mismatch). Zero debit occurred; pause settlement & preserve debt. */
        INCOMPLETE,
        /** Exception/ambiguous outcome during debit; preserve debt, record UNCERTAIN, prohibit blind retry until reconciled. */
        UNCERTAIN
    }

    public record ConsumeResult(
            Status status,
            int consumed,
            long lockedMatchedHint,
            long nestedReadOnlyHint,
            String message
    ) {
        public static ConsumeResult ok(int consumed, long lockedHint, long nestedHint) {
            return new ConsumeResult(Status.OK, consumed, lockedHint, nestedHint, "");
        }

        public static ConsumeResult incomplete(String message) {
            return new ConsumeResult(Status.INCOMPLETE, 0, 0L, 0L, message);
        }

        public static ConsumeResult uncertain(String message) {
            return new ConsumeResult(Status.UNCERTAIN, 0, 0L, 0L, message);
        }
    }

    public record CountResult(Status status, long count, String message) {
        public static CountResult ok(long count) { return new CountResult(Status.OK, count, ""); }
        public static CountResult incomplete(String message) { return new CountResult(Status.INCOMPLETE, 0L, message); }
    }

    /**
     * Authoritative pure server-side matcher for plain building blocks (no custom NBT/loan tags).
     * Pure & read-only: never touches player inventory or mutates the inspected stack.
     */
    public static Predicate<ItemStack> plainItemMatcher(Item targetItem) {
        return stack -> stack != null && !stack.isEmpty() && stack.getItem() == targetItem && !stack.hasTag();
    }

    /**
     * Counts matching items across the player's inventory (uses PocketPagesAPI v1 exclusively for
     * hotbar + pages when installed, plus non-overlapping offhand).
     */
    public static CountResult countForLoan(ServerPlayer player, Predicate<ItemStack> pureMatcher) {
        if (player == null || pureMatcher == null) {
            return CountResult.incomplete("无效的玩家或物品匹配条件");
        }
        if (PocketPagesAdapter.isModLoaded()) {
            PocketPagesAdapter.CountResult pp = PocketPagesAdapter.count(player, pureMatcher);
            if (pp.status() != PocketPagesAdapter.Status.OK) {
                return CountResult.incomplete(pp.reason());
            }
            long total = pp.count();
            // Add strictly non-overlapping vanilla offhand
            Inventory inv = player.getInventory();
            for (int i = 0; i < inv.offhand.size(); i++) {
                ItemStack st = inv.offhand.get(i);
                if (!st.isEmpty() && pureMatcher.test(st.copy())) {
                    total += st.getCount();
                }
            }
            return CountResult.ok(total);
        }

        // Vanilla path (PocketPages not installed)
        Inventory inv = player.getInventory();
        long total = 0L;
        Set<ItemStack> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        for (int i = 0; i < inv.items.size(); i++) {
            ItemStack st = inv.items.get(i);
            if (!st.isEmpty() && visited.add(st) && pureMatcher.test(st.copy())) {
                total += st.getCount();
            }
        }
        for (int i = 0; i < inv.offhand.size(); i++) {
            ItemStack st = inv.offhand.get(i);
            if (!st.isEmpty() && visited.add(st) && pureMatcher.test(st.copy())) {
                total += st.getCount();
            }
        }
        return CountResult.ok(total);
    }

    public record BatchCountResult(Status status, Map<Item, PocketPagesAdapter.StockBreakdown> stockByItem,
                                   String message, String advisory) {
        public static BatchCountResult ok(Map<Item, PocketPagesAdapter.StockBreakdown> stock) {
            return new BatchCountResult(Status.OK, stock, "", "");
        }
        public static BatchCountResult ok(Map<Item, PocketPagesAdapter.StockBreakdown> stock, String advisory) {
            return new BatchCountResult(Status.OK, stock, "", advisory == null ? "" : advisory);
        }
        public static BatchCountResult incomplete(String message) {
            return new BatchCountResult(Status.INCOMPLETE, Map.of(), message, "");
        }
    }

    /**
     * Single-pass O(slots) batch stock count for MaterialListScreen.
     * Separates extractable (available) vs locked/frozen counts:
     * - PocketPages installed: 1 call to PocketPagesAPI.countBatch/snapshot + non-overlapping vanilla offhand.
     * - Vanilla only: 1 pass over inv.items + inv.offhand (all unlocked/available).
     */
    public static BatchCountResult countPlainItemsBatch(ServerPlayer player, Set<Item> targetItems) {
        if (player == null) {
            return BatchCountResult.incomplete("无效的玩家对象");
        }
        if (targetItems == null || targetItems.isEmpty()) {
            return BatchCountResult.ok(Map.of());
        }
        if (PocketPagesAdapter.isModLoaded()) {
            PocketPagesAdapter.BatchStockResult pp = PocketPagesAdapter.countPlainItemsSinglePass(player, targetItems);
            if (pp.status() != PocketPagesAdapter.Status.OK) {
                return BatchCountResult.incomplete(pp.reason());
            }
            Map<Item, PocketPagesAdapter.StockBreakdown> merged = new HashMap<>(pp.stockByItem());
            // Add strictly non-overlapping vanilla offhand (offhand is always unlocked)
            Inventory inv = player.getInventory();
            for (int i = 0; i < inv.offhand.size(); i++) {
                ItemStack st = inv.offhand.get(i);
                if (st.isEmpty() || st.hasTag()) continue;
                Item item = st.getItem();
                if (!targetItems.contains(item)) continue;
                PocketPagesAdapter.StockBreakdown prev = merged.get(item);
                long avail = (prev != null ? prev.available() : 0L) + st.getCount();
                long locked = prev != null ? prev.locked() : 0L;
                merged.put(item, new PocketPagesAdapter.StockBreakdown(avail, locked));
            }
            return BatchCountResult.ok(merged, pp.advisory());
        }

        // Vanilla path (PocketPages not installed): single O(slots) pass
        Inventory inv = player.getInventory();
        Map<Item, Long> counts = new HashMap<>();
        Set<ItemStack> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        for (int i = 0; i < inv.items.size(); i++) {
            ItemStack st = inv.items.get(i);
            if (!st.isEmpty() && !st.hasTag() && visited.add(st) && targetItems.contains(st.getItem())) {
                counts.merge(st.getItem(), (long) st.getCount(), Long::sum);
            }
        }
        for (int i = 0; i < inv.offhand.size(); i++) {
            ItemStack st = inv.offhand.get(i);
            if (!st.isEmpty() && !st.hasTag() && visited.add(st) && targetItems.contains(st.getItem())) {
                counts.merge(st.getItem(), (long) st.getCount(), Long::sum);
            }
        }
        Map<Item, PocketPagesAdapter.StockBreakdown> out = new HashMap<>(counts.size());
        for (Map.Entry<Item, Long> e : counts.entrySet()) {
            out.put(e.getKey(), new PocketPagesAdapter.StockBreakdown(e.getValue(), 0L));
        }
        return BatchCountResult.ok(out);
    }

    /**
     * Consumes up to `maxCount` matching items using a pure server-side matcher.
     * Shared by both Projection Loan Placement (maxCount = 1) and Loan Repayment (maxCount = owed).
     */
    public static ConsumeResult consumeForLoan(ServerPlayer player, Item targetItem, int maxCount, boolean scanNestedContainers) {
        if (targetItem == null || maxCount <= 0) {
            return ConsumeResult.ok(0, 0L, 0L);
        }
        return consumeForLoan(player, plainItemMatcher(targetItem), maxCount, scanNestedContainers);
    }

    /**
     * Consumes up to `maxCount` items satisfying the pure server-side `pureMatcher`.
     */
    public static ConsumeResult consumeForLoan(ServerPlayer player, Predicate<ItemStack> pureMatcher,
                                               int maxCount, boolean scanNestedContainers) {
        if (player == null || pureMatcher == null) {
            return ConsumeResult.incomplete("无效的玩家或物品匹配条件");
        }
        if (maxCount <= 0) {
            return ConsumeResult.ok(0, 0L, 0L);
        }

        if (PocketPagesAdapter.isModLoaded()) {
            return consumeViaPocketPagesAndOffhand(player, pureMatcher, maxCount, scanNestedContainers);
        }
        return consumeVanillaOnly(player, pureMatcher, maxCount, scanNestedContainers);
    }

    /**
     * PocketPages path:
     * - PocketPagesAPI v1 is the SOLE source for hotbar (0..8) and all pages (9+).
     * - Vanilla offhand is checked separately ONLY if PocketPagesAPI succeeded and more items are still needed.
     * - Never touches Inventory.items or player ITEM_HANDLER!
     */
    private static ConsumeResult consumeViaPocketPagesAndOffhand(ServerPlayer player,
                                                                 Predicate<ItemStack> pureMatcher,
                                                                 int maxCount,
                                                                 boolean scanNestedContainers) {
        // 1. Fresh live simulation (never reuse stale snapshots)
        PocketPagesAdapter.IntResult sim = PocketPagesAdapter.simulateExtract(player, pureMatcher, maxCount);
        if (sim.status() != PocketPagesAdapter.Status.OK) {
            return ConsumeResult.incomplete(sim.reason());
        }

        int takenFromPages = 0;
        int canTake = sim.value();
        if (canTake > 0) {
            PocketPagesAdapter.IntResult ext = PocketPagesAdapter.extractExact(player, pureMatcher, canTake);
            if (ext.status() == PocketPagesAdapter.Status.INCOMPLETE) {
                return ConsumeResult.incomplete(ext.reason());
            }
            if (ext.status() == PocketPagesAdapter.Status.UNCERTAIN) {
                return ConsumeResult.uncertain(ext.reason());
            }
            // Exact debit contract: ext.value() is either canTake (success) or 0 (stock changed before write)
            takenFromPages = ext.value();
        }

        int remaining = maxCount - takenFromPages;
        int takenFromOffhand = 0;

        // 2. Non-overlapping vanilla offhand (separate from PocketPages hotbar 0..8 and pages 9+)
        if (remaining > 0) {
            Inventory inv = player.getInventory();
            Set<ItemStack> visited = Collections.newSetFromMap(new IdentityHashMap<>());
            List<ItemStack> offhandNested = new ArrayList<>();
            for (int i = 0; i < inv.offhand.size() && remaining > 0; i++) {
                ItemStack st = inv.offhand.get(i);
                int got = tryConsumeLiveSlot(inv.offhand, i, st, pureMatcher, remaining, visited, offhandNested);
                takenFromOffhand += got;
                remaining -= got;
            }
            if (remaining > 0 && scanNestedContainers) {
                for (ItemStack containerStack : offhandNested) {
                    if (remaining <= 0) break;
                    int got = consumeFromWritableNestedStack(containerStack, pureMatcher, remaining, visited);
                    takenFromOffhand += got;
                    remaining -= got;
                }
            }
            if (takenFromOffhand > 0) {
                inv.setChanged();
                if (player.inventoryMenu != null) {
                    player.inventoryMenu.broadcastChanges();
                }
            }
        }

        int totalTaken = takenFromPages + takenFromOffhand;

        // 3. Diagnostic read-only hints when nothing was extractable (locked slots or shulker boxes in pages)
        long lockedHint = 0L;
        long nestedReadOnlyHint = 0L;
        if (totalTaken == 0) {
            PocketPagesAdapter.CountResult totalInPages = PocketPagesAdapter.count(player, pureMatcher);
            if (totalInPages.status() == PocketPagesAdapter.Status.OK && totalInPages.count() > 0 && canTake == 0) {
                lockedHint = totalInPages.count();
            }
            if (scanNestedContainers) {
                PocketPagesAdapter.CountResult nested = PocketPagesAdapter.inspectNestedReadOnly(player, pureMatcher);
                if (nested.status() == PocketPagesAdapter.Status.OK) {
                    nestedReadOnlyHint = nested.count();
                }
            }
        }

        return ConsumeResult.ok(totalTaken, lockedHint, nestedReadOnlyHint);
    }

    /**
     * Vanilla path used ONLY when PocketPages is NOT installed.
     */
    private static ConsumeResult consumeVanillaOnly(ServerPlayer player,
                                                    Predicate<ItemStack> pureMatcher,
                                                    int maxCount,
                                                    boolean scanNestedContainers) {
        int remaining = maxCount;
        Set<ItemStack> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        List<ItemStack> nestedCandidates = new ArrayList<>();

        Inventory inv = player.getInventory();
        for (int i = 0; i < inv.items.size() && remaining > 0; i++) {
            ItemStack st = inv.items.get(i);
            remaining -= tryConsumeLiveSlot(inv.items, i, st, pureMatcher, remaining, visited, nestedCandidates);
        }
        for (int i = 0; i < inv.offhand.size() && remaining > 0; i++) {
            ItemStack st = inv.offhand.get(i);
            remaining -= tryConsumeLiveSlot(inv.offhand, i, st, pureMatcher, remaining, visited, nestedCandidates);
        }

        if (remaining > 0 && scanNestedContainers) {
            for (ItemStack containerStack : nestedCandidates) {
                if (remaining <= 0) break;
                remaining -= consumeFromWritableNestedStack(containerStack, pureMatcher, remaining, visited);
            }
        }

        int consumed = maxCount - remaining;
        if (consumed > 0) {
            inv.setChanged();
            if (player.inventoryMenu != null) {
                player.inventoryMenu.broadcastChanges();
            }
        }
        return ConsumeResult.ok(consumed, 0L, 0L);
    }

    private static int tryConsumeLiveSlot(List<ItemStack> slotList, int slotIndex, ItemStack st,
                                          Predicate<ItemStack> pureMatcher, int maxNeed,
                                          Set<ItemStack> visited, List<ItemStack> nestedCandidates) {
        if (st == null || st.isEmpty()) return 0;
        if (!visited.add(st)) return 0;
        if (pureMatcher.test(st.copy())) {
            int take = Math.min(maxNeed, st.getCount());
            st.shrink(take);
            if (st.isEmpty()) {
                slotList.set(slotIndex, ItemStack.EMPTY);
            }
            return take;
        }
        nestedCandidates.add(st);
        return 0;
    }

    private static int consumeFromWritableNestedStack(ItemStack containerStack,
                                                      Predicate<ItemStack> pureMatcher,
                                                      int maxNeed,
                                                      Set<ItemStack> visited) {
        if (containerStack == null || containerStack.isEmpty() || maxNeed <= 0) return 0;

        // A. Writable modded backpack item exposing ForgeCapabilities.ITEM_HANDLER on the live ItemStack
        int[] remBox = {maxNeed};
        try {
            containerStack.getCapability(ForgeCapabilities.ITEM_HANDLER).ifPresent(handler ->
                    remBox[0] -= consumeFromItemHandler(handler, pureMatcher, remBox[0], visited));
        } catch (Throwable ignored) {}
        int taken = maxNeed - remBox[0];
        if (taken >= maxNeed) return taken;

        // B. Vanilla Shulker Box (BlockEntityTag.Items) on the live ItemStack
        if (containerStack.getItem() instanceof BlockItem bi && bi.getBlock() instanceof ShulkerBoxBlock) {
            CompoundTag tag = containerStack.getTag();
            if (tag != null && tag.contains("BlockEntityTag", Tag.TAG_COMPOUND)) {
                CompoundTag bet = tag.getCompound("BlockEntityTag");
                if (bet.contains("Items", Tag.TAG_LIST)) {
                    ListTag items = bet.getList("Items", Tag.TAG_COMPOUND);
                    boolean modified = false;
                    for (int i = items.size() - 1; i >= 0 && taken < maxNeed; i--) {
                        CompoundTag entry = items.getCompound(i);
                        ItemStack inner = ItemStack.of(entry);
                        if (!inner.isEmpty() && pureMatcher.test(inner.copy())) {
                            int take = Math.min(maxNeed - taken, inner.getCount());
                            inner.shrink(take);
                            taken += take;
                            modified = true;
                            if (inner.isEmpty()) {
                                items.remove(i);
                            } else {
                                byte slot = entry.getByte("Slot");
                                CompoundTag updated = new CompoundTag();
                                inner.save(updated);
                                updated.putByte("Slot", slot);
                                items.set(i, updated);
                            }
                        }
                    }
                    if (modified) {
                        bet.put("Items", items);
                    }
                }
            }
        }
        return taken;
    }

    private static int consumeFromItemHandler(IItemHandler handler, Predicate<ItemStack> pureMatcher,
                                              int maxNeed, Set<ItemStack> visited) {
        if (handler == null || maxNeed <= 0) return 0;
        int taken = 0;
        int slots = Math.min(4096, handler.getSlots());
        for (int i = 0; i < slots && taken < maxNeed; i++) {
            ItemStack st = handler.getStackInSlot(i);
            if (st.isEmpty() || !visited.add(st)) continue;
            if (pureMatcher.test(st.copy())) {
                ItemStack extracted = handler.extractItem(i, maxNeed - taken, false);
                taken += extracted.getCount();
            }
        }
        return taken;
    }
}
