package com.worldsculpt.server;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.ShulkerBoxBlock;
import net.minecraftforge.common.capabilities.CapabilityDispatcher;
import net.minecraftforge.common.capabilities.CapabilityProvider;
import net.minecraftforge.common.capabilities.ForgeCapabilities;
import net.minecraftforge.common.capabilities.ICapabilityProvider;
import net.minecraftforge.items.IItemHandler;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

/**
 * Multi-mod-compatible Player Inventory Scanner & Consumer for Projection Placement & Loan Repayment.
 * Safely supports:
 * 1. Vanilla & Expanded/Paged Inventory.items (iterates full items.size(), never hardcoded to 36!) + offhand
 * 2. Standard ForgeCapabilities.ITEM_HANDLER attached to ServerPlayer
 * 3. Custom paged-backpack / multi-page inventory capabilities attached to ServerPlayer
 *    (reflectively discovers any capability implementing IItemHandler or Container, or holding
 *    ItemStackHandler / NonNullList<ItemStack> / ItemStack[] fields)
 * 4. Modded backpack items exposing ForgeCapabilities.ITEM_HANDLER inside inventory
 * 5. Shulker Boxes (BlockEntityTag.Items) inside inventory
 * Uses IdentityHashMap deduplication so no ItemStack is ever double-counted or double-consumed.
 */
public final class PlayerInventoryHelper {
    private static Field cachedCapDispatcherField = null;
    private static Field cachedCapsArrayField = null;
    private static boolean capReflectionInitialized = false;

    private PlayerInventoryHelper() {}

    /**
     * Consumes up to `maxCount` of `targetItem` across all compatible player inventories/pages/backpacks.
     * Returns actual number of items consumed.
     */
    public static int consumeItem(ServerPlayer player, Item targetItem, int maxCount, boolean scanNestedContainers) {
        if (maxCount <= 0 || targetItem == null) return 0;
        int remaining = maxCount;
        Set<ItemStack> visitedStacks = Collections.newSetFromMap(new IdentityHashMap<>());
        List<ItemStack> nestedCandidates = new ArrayList<>();

        // 1. Full player.getInventory().items (supports expanded/paged Inventory.items beyond 36!) + offhand
        Inventory inv = player.getInventory();
        for (int i = 0; i < inv.items.size() && remaining > 0; i++) {
            ItemStack st = inv.items.get(i);
            remaining -= tryConsumeStack(st, targetItem, remaining, visitedStacks, nestedCandidates);
        }
        for (int i = 0; i < inv.offhand.size() && remaining > 0; i++) {
            ItemStack st = inv.offhand.get(i);
            remaining -= tryConsumeStack(st, targetItem, remaining, visitedStacks, nestedCandidates);
        }

        // 2. Standard Forge player IItemHandler capability
        if (remaining > 0) {
            int[] remBox = {remaining};
            player.getCapability(ForgeCapabilities.ITEM_HANDLER).ifPresent(handler ->
                    remBox[0] -= consumeFromHandler(handler, targetItem, remBox[0], visitedStacks, nestedCandidates));
            remaining = remBox[0];
        }

        // 3. Reflective scan of ALL custom capabilities attached to ServerPlayer (catches custom paged-inventory mods!)
        if (remaining > 0) {
            remaining -= consumeFromCustomPlayerCapabilities(player, targetItem, remaining, visitedStacks, nestedCandidates);
        }

        // 4. Nested backpack items (IItemHandler) & Shulker Boxes inside inventory
        if (remaining > 0 && scanNestedContainers) {
            for (ItemStack containerStack : nestedCandidates) {
                if (remaining <= 0) break;
                remaining -= consumeFromNestedStack(containerStack, targetItem, remaining, visitedStacks);
            }
        }

        int consumed = maxCount - remaining;
        if (consumed > 0) {
            inv.setChanged();
            player.inventoryMenu.broadcastChanges();
        }
        return consumed;
    }

    private static int tryConsumeStack(ItemStack st, Item targetItem, int maxNeed,
                                       Set<ItemStack> visited, List<ItemStack> nestedCandidates) {
        if (st == null || st.isEmpty()) return 0;
        if (!visited.add(st)) return 0;
        if (st.getItem() == targetItem && !st.hasTag()) {
            int take = Math.min(maxNeed, st.getCount());
            st.shrink(take);
            return take;
        }
        nestedCandidates.add(st);
        return 0;
    }

    private static int consumeFromHandler(IItemHandler handler, Item targetItem, int maxNeed,
                                          Set<ItemStack> visited, List<ItemStack> nestedCandidates) {
        if (handler == null || maxNeed <= 0) return 0;
        int taken = 0;
        int slots = Math.min(4096, handler.getSlots());
        for (int i = 0; i < slots && taken < maxNeed; i++) {
            ItemStack st = handler.getStackInSlot(i);
            if (st.isEmpty()) continue;
            if (!visited.add(st)) continue;
            if (st.getItem() == targetItem && !st.hasTag()) {
                ItemStack extracted = handler.extractItem(i, maxNeed - taken, false);
                taken += extracted.getCount();
            } else {
                nestedCandidates.add(st);
            }
        }
        return taken;
    }

    private static int consumeFromContainer(Container cont, Item targetItem, int maxNeed,
                                            Set<ItemStack> visited, List<ItemStack> nestedCandidates) {
        if (cont == null || maxNeed <= 0) return 0;
        int taken = 0;
        int size = Math.min(4096, cont.getContainerSize());
        for (int i = 0; i < size && taken < maxNeed; i++) {
            ItemStack st = cont.getItem(i);
            if (st.isEmpty()) continue;
            if (!visited.add(st)) continue;
            if (st.getItem() == targetItem && !st.hasTag()) {
                int take = Math.min(maxNeed - taken, st.getCount());
                st.shrink(take);
                taken += take;
            } else {
                nestedCandidates.add(st);
            }
        }
        if (taken > 0) cont.setChanged();
        return taken;
    }

    /**
     * Safely discovers custom player-attached capabilities (like paged-inventory / multi-page backpack mods)
     * without hardcoding any mod class names.
     */
    private static int consumeFromCustomPlayerCapabilities(ServerPlayer player, Item targetItem, int maxNeed,
                                                           Set<ItemStack> visited, List<ItemStack> nestedCandidates) {
        int taken = 0;
        try {
            initCapReflection();
            if (cachedCapDispatcherField == null || cachedCapsArrayField == null) return 0;
            Object dispatcher = cachedCapDispatcherField.get(player);
            if (!(dispatcher instanceof CapabilityDispatcher)) return 0;
            Object capsObj = cachedCapsArrayField.get(dispatcher);
            if (!(capsObj instanceof ICapabilityProvider[] providers)) return 0;

            Set<Object> visitedObjs = Collections.newSetFromMap(new IdentityHashMap<>());
            for (ICapabilityProvider prov : providers) {
                if (prov == null || taken >= maxNeed) continue;
                taken += scanCapabilityObject(prov, targetItem, maxNeed - taken, visited, nestedCandidates, visitedObjs, 0);
            }
        } catch (Throwable ignored) {
            // Never crash if Forge internals differ
        }
        return taken;
    }

    private static int scanCapabilityObject(Object obj, Item targetItem, int maxNeed,
                                            Set<ItemStack> visitedStacks, List<ItemStack> nestedCandidates,
                                            Set<Object> visitedObjs, int depth) {
        if (obj == null || maxNeed <= 0 || depth > 3) return 0;
        if (!visitedObjs.add(obj)) return 0;
        // Skip vanilla Inventory (already scanned in step 1) and Minecraft Level/Entity objects
        if (obj instanceof Inventory || obj instanceof ServerPlayer) return 0;

        if (obj instanceof IItemHandler h) {
            return consumeFromHandler(h, targetItem, maxNeed, visitedStacks, nestedCandidates);
        }
        if (obj instanceof Container c) {
            return consumeFromContainer(c, targetItem, maxNeed, visitedStacks, nestedCandidates);
        }
        if (obj instanceof ItemStack st) {
            return tryConsumeStack(st, targetItem, maxNeed, visitedStacks, nestedCandidates);
        }

        int taken = 0;
        if (obj instanceof ItemStack[] arr) {
            for (ItemStack st : arr) {
                if (taken >= maxNeed) break;
                taken += tryConsumeStack(st, targetItem, maxNeed - taken, visitedStacks, nestedCandidates);
            }
            return taken;
        }
        if (obj instanceof Collection<?> col) {
            int lim = 0;
            for (Object elem : col) {
                if (taken >= maxNeed || ++lim > 4096) break;
                if (elem instanceof ItemStack st) {
                    taken += tryConsumeStack(st, targetItem, maxNeed - taken, visitedStacks, nestedCandidates);
                } else if (elem instanceof IItemHandler || elem instanceof Container
                        || elem instanceof Collection<?> || elem instanceof ItemStack[]) {
                    taken += scanCapabilityObject(elem, targetItem, maxNeed - taken, visitedStacks, nestedCandidates, visitedObjs, depth + 1);
                }
            }
            return taken;
        }

        // Inspect fields of custom capability provider objects (e.g. PagedInventoryProvider -> pages / handler / LazyOptional)
        Class<?> cls = obj.getClass();
        String cname = cls.getName();
        if (cname.startsWith("java.") || cname.startsWith("net.minecraft.world.level.")) return 0;
        for (Class<?> cur = cls; cur != null && cur != Object.class; cur = cur.getSuperclass()) {
            for (Field f : cur.getDeclaredFields()) {
                if (taken >= maxNeed) break;
                if (java.lang.reflect.Modifier.isStatic(f.getModifiers())) continue;
                try {
                    f.setAccessible(true);
                    Object val = f.get(obj);
                    if (val == null) continue;
                    // Unwrap Forge LazyOptional if present
                    if (val instanceof net.minecraftforge.common.util.LazyOptional<?> lo) {
                        val = lo.resolve().orElse(null);
                        if (val == null) continue;
                    }
                    if (val instanceof IItemHandler || val instanceof Container
                            || val instanceof Collection<?> || val instanceof ItemStack[]
                            || val.getClass().getName().toLowerCase().contains("inv")
                            || val.getClass().getName().toLowerCase().contains("bag")
                            || val.getClass().getName().toLowerCase().contains("page")
                            || val.getClass().getName().toLowerCase().contains("storage")) {
                        taken += scanCapabilityObject(val, targetItem, maxNeed - taken, visitedStacks, nestedCandidates, visitedObjs, depth + 1);
                    }
                } catch (Throwable ignored) {}
            }
        }
        return taken;
    }

    private static int consumeFromNestedStack(ItemStack containerStack, Item targetItem, int maxNeed, Set<ItemStack> visited) {
        if (containerStack == null || containerStack.isEmpty() || maxNeed <= 0) return 0;

        // A. Modded backpack item exposing ForgeCapabilities.ITEM_HANDLER
        int[] remBox = {maxNeed};
        containerStack.getCapability(ForgeCapabilities.ITEM_HANDLER).ifPresent(handler ->
                remBox[0] -= consumeFromHandler(handler, targetItem, remBox[0], visited, new ArrayList<>()));
        int taken = maxNeed - remBox[0];
        if (taken >= maxNeed) return taken;

        // B. Vanilla Shulker Box (BlockEntityTag.Items)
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
                        if (!inner.isEmpty() && inner.getItem() == targetItem && !inner.hasTag()) {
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

    private static void initCapReflection() {
        if (capReflectionInitialized) return;
        capReflectionInitialized = true;
        try {
            Field f = CapabilityProvider.class.getDeclaredField("capabilities");
            f.setAccessible(true);
            cachedCapDispatcherField = f;
            Field cf = CapabilityDispatcher.class.getDeclaredField("caps");
            cf.setAccessible(true);
            cachedCapsArrayField = cf;
        } catch (Throwable ignored) {}
    }
}
