package com.worldsculpt.server;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.ShulkerBoxBlock;
import net.minecraftforge.fml.ModList;

import javax.annotation.Nullable;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * Optional server-side adapter for PocketPages 3.1.0+ (API v1, mod id "pocketpages").
 *
 * Contract compliance with POCKETPAGES_API.md:
 * 1. Checked lazily via ModList.get().isLoaded("pocketpages"); zero compile-time or runtime hard dependency.
 * 2. Resolves ONLY the documented public static methods on dev.pages.PocketPagesAPI and verifies
 *    getApiVersion() == 1 and exact method signatures before use.
 * 3. NEVER reflects internal PocketPages fields, NEVER touches PlayerPersisted.pocketpages NBT,
 *    NEVER calls internal Storage/PageInventory, and NEVER switches the player's active page.
 * 4. If PocketPages is loaded but the API class is absent (e.g. 3.0.5), version != 1, or a call fails,
 *    reports INCOMPLETE (pre-debit/read) or UNCERTAIN (during extract) — NEVER treats failure as 0 stock
 *    and NEVER falls back to vanilla Inventory.items!
 */
public final class PocketPagesAdapter {
    public static final String MOD_ID = "pocketpages";
    public static final int SUPPORTED_API_VERSION = 1;
    private static final String DEFAULT_API_CLASS = "dev.pages.PocketPagesAPI";
    private static final int MAX_NESTED_SLOTS_SCAN = 512;
    private static final int MAX_NESTED_DEPTH = 2;

    public enum Status {
        /** Completed reliably with authoritative result. */
        OK,
        /**
         * PocketPages is installed, but API is missing (e.g. 3.0.5), version is unsupported,
         * player/thread state is invalid, or a read-only call failed. Guaranteed NO debit happened.
         * Callers MUST pause settlement, preserve debt, and NEVER fall back to vanilla or treat as 0 stock.
         */
        INCOMPLETE,
        /**
         * An exception or unexpected return occurred during extract().
         * Debit state is ambiguous; callers MUST record UNCERTAIN, preserve debt, and prohibit blind retry.
         */
        UNCERTAIN
    }

    public record CountResult(Status status, long count, String reason) {
        public static CountResult ok(long count) { return new CountResult(Status.OK, count, ""); }
        public static CountResult incomplete(String reason) { return new CountResult(Status.INCOMPLETE, 0L, reason); }
    }

    public record IntResult(Status status, int value, String reason) {
        public static IntResult ok(int value) { return new IntResult(Status.OK, value, ""); }
        public static IntResult incomplete(String reason) { return new IntResult(Status.INCOMPLETE, 0, reason); }
        public static IntResult uncertain(String reason) { return new IntResult(Status.UNCERTAIN, 0, reason); }
    }

    public record StockBreakdown(long available, long locked) {
        public long total() { return available + locked; }
    }

    public record RecoveryIssueInfo(
            String source,
            int page,
            int slot,
            String itemId,
            int count,
            boolean blocking,
            String reason,
            String hint
    ) {}

    public record BatchStockResult(Status status, Map<Item, StockBreakdown> stockByItem, String reason, String advisory) {
        public static BatchStockResult ok(Map<Item, StockBreakdown> stock) {
            return new BatchStockResult(Status.OK, stock, "", "");
        }
        public static BatchStockResult ok(Map<Item, StockBreakdown> stock, String advisory) {
            return new BatchStockResult(Status.OK, stock, "", advisory == null ? "" : advisory);
        }
        public static BatchStockResult incomplete(String reason) {
            return new BatchStockResult(Status.INCOMPLETE, Map.of(), reason, "");
        }
    }

    private record ResolvedApi(
            int apiVersion,
            Method getApiVersion,
            Method getPageCount,
            Method snapshot,
            Method forEachStack,
            Method count,
            Method simulateExtract,
            Method extract,
            Method slotPage,
            Method slotIndex,
            Method slotLocked,
            Method slotStack,
            @Nullable Method countBatch,
            @Nullable Method stockAvailable,
            @Nullable Method stockUnavailable,
            @Nullable Method inspectRecoveryIssues,
            @Nullable Method issueSource,
            @Nullable Method issuePage,
            @Nullable Method issueSlot,
            @Nullable Method issueItemId,
            @Nullable Method issueCount,
            @Nullable Method issueBlocking,
            @Nullable Method issueReason,
            @Nullable Method issueHint
    ) {}

    private static volatile boolean resolved = false;
    @Nullable
    private static volatile ResolvedApi cachedApi = null;
    private static volatile String resolutionError = "";

    // Package-private test hooks (always default in production)
    @Nullable
    private static volatile BooleanSupplier testModLoadedOverride = null;
    private static volatile String testApiClassName = DEFAULT_API_CLASS;
    @Nullable
    private static volatile ClassLoader testClassLoader = null;
    private static volatile boolean testSkipLiveServerCheck = false;

    private PocketPagesAdapter() {}

    static synchronized void configureForTest(@Nullable BooleanSupplier modLoadedOverride,
                                              @Nullable String apiClassName,
                                              @Nullable ClassLoader classLoader,
                                              boolean skipLiveServerCheck) {
        testModLoadedOverride = modLoadedOverride;
        testApiClassName = (apiClassName == null || apiClassName.isEmpty()) ? DEFAULT_API_CLASS : apiClassName;
        testClassLoader = classLoader;
        testSkipLiveServerCheck = skipLiveServerCheck;
        resolved = false;
        cachedApi = null;
        resolutionError = "";
    }

    static synchronized void resetTestHooks() {
        configureForTest(null, DEFAULT_API_CLASS, null, false);
    }

    /** Returns true iff the "pocketpages" mod is loaded in Forge (or test override). */
    public static boolean isModLoaded() {
        BooleanSupplier override = testModLoadedOverride;
        if (override != null) {
            return override.getAsBoolean();
        }
        try {
            ModList list = ModList.get();
            return list != null && list.isLoaded(MOD_ID);
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** Lazily resolves and validates dev.pages.PocketPagesAPI v1 once pocketpages is confirmed loaded. */
    @Nullable
    private static ResolvedApi ensureResolved() {
        if (resolved) return cachedApi;
        synchronized (PocketPagesAdapter.class) {
            if (resolved) return cachedApi;
            try {
                ClassLoader loader = testClassLoader != null
                        ? testClassLoader
                        : PocketPagesAdapter.class.getClassLoader();
                Class<?> apiClass = Class.forName(testApiClassName, true, loader);

                Method mVersion = requirePublicStatic(apiClass, "getApiVersion", int.class);
                Method mPageCount = requirePublicStatic(apiClass, "getPageCount", int.class, ServerPlayer.class);
                Method mSnapshot = requirePublicStatic(apiClass, "snapshot", List.class, ServerPlayer.class);
                Method mForEach = requirePublicStatic(apiClass, "forEachStack", void.class, ServerPlayer.class, Consumer.class);
                Method mCount = requirePublicStatic(apiClass, "count", long.class, ServerPlayer.class, Predicate.class);
                Method mSimExtract = requirePublicStatic(apiClass, "simulateExtract", int.class, ServerPlayer.class, Predicate.class, int.class);
                Method mExtract = requirePublicStatic(apiClass, "extract", int.class, ServerPlayer.class, Predicate.class, int.class);

                Class<?> slotClass = Class.forName(testApiClassName + "$Slot", true, loader);
                Method mSlotPage = requirePublicInstance(slotClass, "page", int.class);
                Method mSlotIndex = requirePublicInstance(slotClass, "slot", int.class);
                Method mSlotLocked = requirePublicInstance(slotClass, "locked", boolean.class);
                Method mSlotStack = requirePublicInstance(slotClass, "stack", ItemStack.class);

                // Optional PocketPages 3.1.1+ single-pass batch counter
                Method mCountBatch = null, mStockAvail = null, mStockUnavail = null;
                try {
                    Method cb = requirePublicStatic(apiClass, "countBatch", Map.class, ServerPlayer.class, java.util.function.Function.class);
                    Class<?> stockClass = Class.forName(testApiClassName + "$Stock", true, loader);
                    Method sa = requirePublicInstance(stockClass, "available", long.class);
                    Method su = requirePublicInstance(stockClass, "unavailable", long.class);
                    mCountBatch = cb;
                    mStockAvail = sa;
                    mStockUnavail = su;
                } catch (Throwable ignored) {}

                // Optional PocketPages 3.1.2+ read-only anomaly inspection API
                Method mInspect = null, mSrc = null, mPg = null, mSl = null, mId = null, mCnt = null, mBlk = null, mRsn = null, mHnt = null;
                try {
                    Method ins = requirePublicStatic(apiClass, "inspectRecoveryIssues", List.class, ServerPlayer.class);
                    Class<?> issueClass = Class.forName(testApiClassName + "$RecoveryIssue", true, loader);
                    mSrc = requirePublicInstance(issueClass, "source", String.class);
                    mPg = requirePublicInstance(issueClass, "page", int.class);
                    mSl = requirePublicInstance(issueClass, "slot", int.class);
                    mId = requirePublicInstance(issueClass, "itemId", String.class);
                    mCnt = requirePublicInstance(issueClass, "count", int.class);
                    mBlk = requirePublicInstance(issueClass, "blocking", boolean.class);
                    mRsn = requirePublicInstance(issueClass, "reason", String.class);
                    mHnt = requirePublicInstance(issueClass, "hint", String.class);
                    mInspect = ins;
                } catch (Throwable ignored) {}

                int ver = (int) mVersion.invoke(null);
                if (ver != SUPPORTED_API_VERSION) {
                    resolutionError = "PocketPages API 版本不支持（检测到 v" + ver + "，需要 v" + SUPPORTED_API_VERSION + "）";
                    cachedApi = null;
                } else {
                    cachedApi = new ResolvedApi(
                            ver, mVersion, mPageCount, mSnapshot, mForEach, mCount, mSimExtract, mExtract,
                            mSlotPage, mSlotIndex, mSlotLocked, mSlotStack,
                            mCountBatch, mStockAvail, mStockUnavail,
                            mInspect, mSrc, mPg, mSl, mId, mCnt, mBlk, mRsn, mHnt);
                    resolutionError = "";
                }
            } catch (ClassNotFoundException e) {
                resolutionError = "检测到旧版 PocketPages（如 3.0.5）未提供 PocketPagesAPI，请升级 PocketPages 至 3.1.0+";
                cachedApi = null;
            } catch (NoSuchMethodException e) {
                resolutionError = "PocketPagesAPI 方法签名不兼容: " + e.getMessage();
                cachedApi = null;
            } catch (LinkageError | ReflectiveOperationException | RuntimeException e) {
                resolutionError = "PocketPagesAPI 初始化失败: " + describeThrowable(e);
                cachedApi = null;
            } finally {
                resolved = true;
            }
            return cachedApi;
        }
    }

    private static Method requirePublicStatic(Class<?> cls, String name, Class<?> expectedReturn, Class<?>... params)
            throws NoSuchMethodException {
        Method m = cls.getMethod(name, params);
        int mods = m.getModifiers();
        if (!Modifier.isPublic(mods) || !Modifier.isStatic(mods) || !expectedReturn.equals(m.getReturnType())) {
            throw new NoSuchMethodException(cls.getName() + "#" + name + " signature mismatch");
        }
        return m;
    }

    private static Method requirePublicInstance(Class<?> cls, String name, Class<?> expectedReturn, Class<?>... params)
            throws NoSuchMethodException {
        Method m = cls.getMethod(name, params);
        int mods = m.getModifiers();
        if (!Modifier.isPublic(mods) || Modifier.isStatic(mods) || !expectedReturn.equals(m.getReturnType())) {
            throw new NoSuchMethodException(cls.getName() + "#" + name + " signature mismatch");
        }
        return m;
    }

    @Nullable
    private static String checkLiveServerPlayer(ServerPlayer player) {
        if (player == null) return "玩家对象为空";
        if (testSkipLiveServerCheck) return null;
        MinecraftServer server = player.getServer();
        if (server == null || !server.isSameThread()) {
            return "必须在服务端主线程调用 PocketPagesAPI";
        }
        if (!player.isAlive() || player.isSpectator() || player.isRemoved()
                || server.getPlayerList().getPlayer(player.getUUID()) != player) {
            return "玩家当前不在线、已死亡或处于旁观模式，已暂停结算";
        }
        return null;
    }

    /** Queries current API status without touching player inventory. */
    public static String checkAvailabilityError() {
        if (!isModLoaded()) return "";
        ResolvedApi api = ensureResolved();
        if (api == null) return resolutionError.isEmpty() ? "PocketPagesAPI 不可用" : resolutionError;
        try {
            int ver = (int) api.getApiVersion().invoke(null);
            if (ver != SUPPORTED_API_VERSION) {
                return "PocketPages API 版本不匹配（v" + ver + " != v" + SUPPORTED_API_VERSION + "）";
            }
            return "";
        } catch (Throwable t) {
            return "PocketPagesAPI 版本校验失败: " + describeThrowable(t);
        }
    }

    /** Counts matching stacks across hotbar + all PocketPages pages (includes locked stacks per API contract). */
    public static CountResult count(ServerPlayer player, Predicate<ItemStack> pureMatcher) {
        String playerErr = checkLiveServerPlayer(player);
        if (playerErr != null) return CountResult.incomplete(playerErr);
        ResolvedApi api = ensureResolved();
        if (api == null) return CountResult.incomplete(resolutionError);
        try {
            int ver = (int) api.getApiVersion().invoke(null);
            if (ver != SUPPORTED_API_VERSION) {
                return CountResult.incomplete("PocketPages API 版本不支持（v" + ver + "）");
            }
            long total = (long) api.count().invoke(null, player, pureMatcher);
            if (total < 0) return CountResult.incomplete("PocketPagesAPI.count 返回非法负值");
            return CountResult.ok(total);
        } catch (Throwable t) {
            return CountResult.incomplete("PocketPagesAPI.count 调用失败: " + describeThrowable(t));
        }
    }

    /** Simulates how many unlocked matching items (0..amount) can be extracted right now without mutating inventory. */
    public static IntResult simulateExtract(ServerPlayer player, Predicate<ItemStack> pureMatcher, int amount) {
        if (amount <= 0) return IntResult.ok(0);
        String playerErr = checkLiveServerPlayer(player);
        if (playerErr != null) return IntResult.incomplete(playerErr);
        ResolvedApi api = ensureResolved();
        if (api == null) return IntResult.incomplete(resolutionError);
        try {
            int ver = (int) api.getApiVersion().invoke(null);
            if (ver != SUPPORTED_API_VERSION) {
                return IntResult.incomplete("PocketPages API 版本不支持（v" + ver + "）");
            }
            int avail = (int) api.simulateExtract().invoke(null, player, pureMatcher, amount);
            if (avail < 0 || avail > amount) {
                return IntResult.incomplete("PocketPagesAPI.simulateExtract 返回越界值: " + avail);
            }
            return IntResult.ok(avail);
        } catch (Throwable t) {
            return IntResult.incomplete("PocketPagesAPI.simulateExtract 调用失败: " + describeThrowable(t));
        }
    }

    /**
     * Performs an exact debit via PocketPagesAPI.extract(player, pureMatcher, amount).
     * Returns:
     * - OK(amount): exact full debit succeeded.
     * - OK(0): unlocked stock was insufficient (guaranteed 0 debit).
     * - INCOMPLETE: API unavailable / version mismatch / player state invalid BEFORE calling extract (0 debit).
     * - UNCERTAIN: exception or invalid return occurred DURING extract — MUST pause & reconcile, never blind retry!
     */
    public static IntResult extractExact(ServerPlayer player, Predicate<ItemStack> pureMatcher, int amount) {
        if (amount <= 0) return IntResult.ok(0);
        String playerErr = checkLiveServerPlayer(player);
        if (playerErr != null) return IntResult.incomplete(playerErr);
        ResolvedApi api = ensureResolved();
        if (api == null) return IntResult.incomplete(resolutionError);
        try {
            int ver = (int) api.getApiVersion().invoke(null);
            if (ver != SUPPORTED_API_VERSION) {
                return IntResult.incomplete("PocketPages API 版本不支持（v" + ver + "）");
            }
        } catch (Throwable t) {
            return IntResult.incomplete("PocketPagesAPI 版本校验失败: " + describeThrowable(t));
        }

        try {
            int actual = (int) api.extract().invoke(null, player, pureMatcher, amount);
            if (actual == amount || actual == 0) {
                return IntResult.ok(actual);
            }
            return IntResult.uncertain("PocketPagesAPI.extract 返回异常数量: " + actual + "（期望 " + amount + " 或 0）");
        } catch (Throwable t) {
            return IntResult.uncertain("PocketPagesAPI.extract 执行异常（已暂停结算等待对账）: " + describeThrowable(t));
        }
    }

    /**
     * Read-only bounded inspection of nested containers (e.g. Shulker Boxes) inside PocketPages snapshot copies.
     * Per POCKETPAGES_API.md:
     * - Never mutates copies or assumes they can be extracted via PocketPagesAPI.extract.
     * - Deduplicates by (page, slot) path key and bounds both slot count and recursion depth.
     * - Discards partial counts on any exception.
     */
    public static CountResult inspectNestedReadOnly(ServerPlayer player, Predicate<ItemStack> pureMatcher) {
        String playerErr = checkLiveServerPlayer(player);
        if (playerErr != null) return CountResult.incomplete(playerErr);
        ResolvedApi api = ensureResolved();
        if (api == null) return CountResult.incomplete(resolutionError);
        try {
            int ver = (int) api.getApiVersion().invoke(null);
            if (ver != SUPPORTED_API_VERSION) {
                return CountResult.incomplete("PocketPages API 版本不支持（v" + ver + "）");
            }
            List<?> slots = (List<?>) api.snapshot().invoke(null, player);
            if (slots == null) return CountResult.incomplete("PocketPagesAPI.snapshot 返回 null");

            long found = 0L;
            Set<Long> visitedPaths = new HashSet<>();
            int inspected = 0;
            for (Object slotObj : slots) {
                if (slotObj == null) continue;
                if (++inspected > MAX_NESTED_SLOTS_SCAN) break;
                int page = (int) api.slotPage().invoke(slotObj);
                int slotIdx = (int) api.slotIndex().invoke(slotObj);
                boolean locked = (boolean) api.slotLocked().invoke(slotObj);
                if (locked) continue;
                long pathKey = (((long) page) << 32) | (slotIdx & 0xFFFFFFFFL);
                if (!visitedPaths.add(pathKey)) continue;

                ItemStack stack = (ItemStack) api.slotStack().invoke(slotObj);
                if (stack == null || stack.isEmpty()) continue;
                found += countInsideShulkerNbt(stack, pureMatcher, 0);
            }
            return CountResult.ok(found);
        } catch (Throwable t) {
            // Discard partial counts on any exception
            return CountResult.incomplete("PocketPagesAPI.snapshot 扫描异常: " + describeThrowable(t));
        }
    }

    private static long countInsideShulkerNbt(ItemStack containerStack, Predicate<ItemStack> pureMatcher, int depth) {
        if (depth >= MAX_NESTED_DEPTH || containerStack == null || containerStack.isEmpty()) return 0L;
        if (!(containerStack.getItem() instanceof BlockItem bi) || !(bi.getBlock() instanceof ShulkerBoxBlock)) {
            return 0L;
        }
        CompoundTag tag = containerStack.getTag();
        if (tag == null || !tag.contains("BlockEntityTag", Tag.TAG_COMPOUND)) return 0L;
        CompoundTag bet = tag.getCompound("BlockEntityTag");
        if (!bet.contains("Items", Tag.TAG_LIST)) return 0L;
        ListTag items = bet.getList("Items", Tag.TAG_COMPOUND);
        long total = 0L;
        int limit = Math.min(items.size(), 54);
        for (int i = 0; i < limit; i++) {
            ItemStack inner = ItemStack.of(items.getCompound(i));
            if (inner.isEmpty()) continue;
            if (pureMatcher.test(inner)) {
                total += inner.getCount();
            } else if (depth + 1 < MAX_NESTED_DEPTH) {
                total += countInsideShulkerNbt(inner, pureMatcher, depth + 1);
            }
        }
        return total;
    }

    /**
     * Read-only diagnostic query via PocketPages 3.1.2+ PocketPagesAPI.inspectRecoveryIssues(player).
     * Returns null if PocketPages is older than 3.1.2 (so /ws invcheck can fall back gracefully).
     */
    @Nullable
    public static List<RecoveryIssueInfo> inspectRecoveryIssues(ServerPlayer player) {
        if (checkLiveServerPlayer(player) != null) return null;
        ResolvedApi api = ensureResolved();
        if (api == null || api.inspectRecoveryIssues() == null) return null;
        try {
            List<?> rawList = (List<?>) api.inspectRecoveryIssues().invoke(null, player);
            if (rawList == null) return List.of();
            List<RecoveryIssueInfo> out = new java.util.ArrayList<>(rawList.size());
            for (Object obj : rawList) {
                if (obj == null) continue;
                out.add(new RecoveryIssueInfo(
                        (String) api.issueSource().invoke(obj),
                        (int) api.issuePage().invoke(obj),
                        (int) api.issueSlot().invoke(obj),
                        (String) api.issueItemId().invoke(obj),
                        (int) api.issueCount().invoke(obj),
                        (boolean) api.issueBlocking().invoke(obj),
                        (String) api.issueReason().invoke(obj),
                        (String) api.issueHint().invoke(obj)
                ));
            }
            return List.copyOf(out);
        } catch (Throwable ignored) {
            return null;
        }
    }

    /**
     * Single-pass O(slots) batch stock summary.
     * Prefers PocketPages 3.1.1+ PocketPagesAPI.countBatch(player, classifier), falling back to
     * PocketPages 3.1.0 snapshot(player). Also reports any safely-isolated anomalies as a non-blocking advisory.
     */
    public static BatchStockResult countPlainItemsSinglePass(ServerPlayer player, Set<Item> targetItems) {
        if (targetItems == null || targetItems.isEmpty()) {
            return BatchStockResult.ok(Map.of());
        }
        String playerErr = checkLiveServerPlayer(player);
        if (playerErr != null) return BatchStockResult.incomplete(playerErr);
        ResolvedApi api = ensureResolved();
        if (api == null) return BatchStockResult.incomplete(resolutionError);
        try {
            int ver = (int) api.getApiVersion().invoke(null);
            if (ver != SUPPORTED_API_VERSION) {
                return BatchStockResult.incomplete("PocketPages API 版本不支持（v" + ver + "）");
            }
            Map<Item, StockBreakdown> out = new HashMap<>();
            if (api.countBatch() != null && api.stockAvailable() != null && api.stockUnavailable() != null) {
                java.util.function.Function<ItemStack, Item> classifier = stack ->
                        (stack != null && !stack.isEmpty() && !stack.hasTag() && targetItems.contains(stack.getItem()))
                                ? stack.getItem() : null;
                Map<?, ?> rawMap = (Map<?, ?>) api.countBatch().invoke(null, player, classifier);
                if (rawMap == null) return BatchStockResult.incomplete("PocketPagesAPI.countBatch 返回 null");
                for (Map.Entry<?, ?> e : rawMap.entrySet()) {
                    if (!(e.getKey() instanceof Item item) || e.getValue() == null) continue;
                    long avail = (long) api.stockAvailable().invoke(e.getValue());
                    long unavail = (long) api.stockUnavailable().invoke(e.getValue());
                    out.put(item, new StockBreakdown(avail, unavail));
                }
            } else {
                List<?> slots = (List<?>) api.snapshot().invoke(null, player);
                if (slots == null) return BatchStockResult.incomplete("PocketPagesAPI.snapshot 返回 null");

                Map<Item, long[]> acc = new HashMap<>();
                for (Object slotObj : slots) {
                    if (slotObj == null) continue;
                    ItemStack stack = (ItemStack) api.slotStack().invoke(slotObj);
                    if (stack == null || stack.isEmpty() || stack.hasTag()) continue;
                    Item item = stack.getItem();
                    if (!targetItems.contains(item)) continue;
                    boolean locked = (boolean) api.slotLocked().invoke(slotObj);
                    int cap = Math.max(1, Math.min(64, stack.getMaxStackSize()));
                    boolean extractable = !locked && stack.getCount() <= cap;
                    long[] pair = acc.computeIfAbsent(item, k -> new long[2]);
                    if (extractable) {
                        pair[0] += stack.getCount();
                    } else {
                        pair[1] += stack.getCount();
                    }
                }
                for (Map.Entry<Item, long[]> e : acc.entrySet()) {
                    out.put(e.getKey(), new StockBreakdown(e.getValue()[0], e.getValue()[1]));
                }
            }

            String advisory = "";
            List<RecoveryIssueInfo> issues = inspectRecoveryIssues(player);
            if (issues != null && !issues.isEmpty()) {
                long isolated = issues.stream().filter(i -> !i.blocking()).count();
                if (isolated > 0) {
                    advisory = "已安全隔离 " + isolated + " 组缺失模组/异常物品，正常材料不受影响（输入 /ws invcheck 查看明细）";
                }
            }
            return BatchStockResult.ok(out, advisory);
        } catch (Throwable t) {
            String method = (api.countBatch() != null) ? "countBatch" : "snapshot";
            return BatchStockResult.incomplete("PocketPagesAPI." + method + " 批量统计失败: " + describeThrowable(t));
        }
    }

    static String describeThrowable(Throwable t) {
        Throwable cause = (t instanceof InvocationTargetException ite && ite.getTargetException() != null)
                ? ite.getTargetException()
                : t;
        String msg = cause.getMessage();
        if (msg != null) {
            if (msg.contains("Pending item recovery")) {
                return "分页背包存在待恢复物品（" + msg + "）：请输入 /ws invcheck 查看具体页码与物品 ID；升级 PocketPages 至 3.1.2 可自动隔离缺失模组物品";
            }
            // Translate PocketPagesAPI "Unreadable saved stack <page>/<slot>" into plain 1-based Chinese coordinates
            // WITHOUT advising blind page-switching cleanup (which could permanently delete temporarily unloaded mod items!)
            if (msg.startsWith("Unreadable saved stack ")) {
                String coords = msg.substring("Unreadable saved stack ".length()).trim();
                String[] parts = coords.split("/");
                if (parts.length == 2) {
                    try {
                        int page0 = Integer.parseInt(parts[0].trim());
                        int slotId = Integer.parseInt(parts[1].trim());
                        int pageNum = page0 + 1;
                        if (slotId >= 9) {
                            int rowNum = ((slotId - 9) / 9) + 1;
                            int colNum = ((slotId - 9) % 9) + 1;
                            return "PocketPages 第 " + pageNum + " 页第 " + rowNum + " 行第 " + colNum
                                    + " 格存在无法读取的物品数据（可能是暂时卸载的模组物品）。请先备份存档并输入 /ws invcheck 查看详情";
                        }
                        return "PocketPages 第 " + pageNum + " 页存在无法读取的物品数据（可能是暂时卸载的模组物品）。请先备份存档并输入 /ws invcheck 查看详情";
                    } catch (NumberFormatException ignored) {}
                }
                return "PocketPages 某隐藏页存在无法读取的物品数据（可能是暂时卸载的模组物品）。请先备份存档并输入 /ws invcheck 查看详情";
            }
            if (msg.contains("live online player on the server thread")) {
                return "玩家当前不在线、已死亡或处于旁观模式，已暂停结算";
            }
            if (msg.contains("Invalid page data") || msg.contains("Invalid active page") || msg.contains("Invalid recovery data")) {
                return "PocketPages 分页存档数据异常，请先备份存档并输入 /ws invcheck 检查";
            }
            if (msg.contains("Page changed") || msg.contains("Slot protected") || msg.contains("Stack changed")) {
                return "扣款瞬间背包页面或物品发生变化，请稍后重试";
            }
        }
        return cause.getClass().getSimpleName() + (msg != null && !msg.isEmpty() ? (": " + msg) : "");
    }
}
