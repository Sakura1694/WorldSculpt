package com.worldsculpt.server;

import com.worldsculpt.common.TransformUtil;
import com.worldsculpt.network.S2CFillReport;
import com.worldsculpt.network.SculptNetwork;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.entity.BaseContainerBlockEntity;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraftforge.items.IItemHandler;
import net.minecraftforge.items.wrapper.InvWrapper;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;

/**
 * Survival-mode transactional auto-stocking for blueprint containers (evolving from manual checklist).
 *
 * Conservation & security guarantees:
 * - Strictly atomic per-slot two-phase settlement within a single tick (never carries a debit across ticks).
 * - Pre-validates target container permission, ownership, lock state, and simulate=true acceptance before touching sources.
 * - Supports world supply containers (via SafeItemHandler / ForgeCapabilities.ITEM_HANDLER) and player inventory
 *   (via PocketPagesAPI v1 + non-overlapping offhand, respecting locked slots and frozen pages).
 * - Never overwrites existing different items or overfills already-stocked slots.
 * - Rolls back source debits if target insertion fails or detects a virtual/black-hole slot; marks UNCERTAIN
 *   in ProjectionLoanStorage if rollback itself cannot be confirmed.
 * - Safely downgrades unsupported NBT (LootTable / ForgeCaps / malformed entries), insufficient stock,
 *   or interrupted tasks into the manual checklist report (S2CFillReport).
 */
public final class SurvivalAutoStocking implements LargeEditScheduler.TickTask {
    public static final double MAX_SUPPLY_DISTANCE = 16.0;
    private static final double MAX_SUPPLY_DISTANCE_SQ = MAX_SUPPLY_DISTANCE * MAX_SUPPLY_DISTANCE;
    private static final int MAX_SLOT_INDEX = 511;

    public record SlotDemand(int slot, ItemStack desired) {}

    public record ParseResult(boolean safe, List<SlotDemand> demands, List<String> warnings, String reason) {}

    public record SourceDebit(PlayerInventoryHelper.Status status, int taken, BooleanSupplier rollback, String reason) {
        public static SourceDebit ok(int taken, BooleanSupplier rollback) {
            return new SourceDebit(PlayerInventoryHelper.Status.OK, taken, rollback != null ? rollback : () -> true, "");
        }

        public static SourceDebit incomplete(String reason) {
            return new SourceDebit(PlayerInventoryHelper.Status.INCOMPLETE, 0, () -> true, reason != null ? reason : "");
        }

        public static SourceDebit uncertain(String reason) {
            return new SourceDebit(PlayerInventoryHelper.Status.UNCERTAIN, 0, () -> false, reason != null ? reason : "");
        }
    }

    @FunctionalInterface
    public interface StockSource {
        SourceDebit debit(ItemStack templateUnit, int needed);
    }

    public static final class StockReport {
        public int stockedSlots;
        public int stockedItems;
        public int alreadyStocked;
        public int skippedOccupied;
        public int skippedRefused;
        public int skippedUnsafeContainer;
        public int rolledBackCount;
        public final Map<String, Integer> manualRemaining = new TreeMap<>();

        public int totalSkipped() {
            return skippedOccupied + skippedRefused + skippedUnsafeContainer;
        }

        public void addManual(ItemStack stack, int count) {
            if (stack == null || stack.isEmpty() || count <= 0) return;
            String key = BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
            manualRemaining.merge(key, count, Integer::sum);
        }
    }

    private record ContainerJob(BlockPos worldPos, BlockState expectedState, CompoundTag blueprintNbt,
                                List<SlotDemand> demands) {}

    private final String taskId;
    private final ServerPlayer player;
    private final ServerLevel level;
    private final SculptClipboard source;
    private final ProjectionLoanStorage loans;
    private final int projection;
    @Nullable private final BlockPos supplyPos;
    private final List<LargeEditScheduler.RegionLease> leases;
    private final List<ContainerJob> jobs;
    private final StockReport report = new StockReport();
    private int jobIndex = 0;
    private int demandIndex = 0;
    private boolean finished = false;

    public static void start(ServerPlayer player, ServerSculptEngine.PlayerSession session, CompoundTag request) {
        UUID id = player.getUUID();
        String req = request.getString("reqId");
        if (player.gameMode.getGameModeForPlayer() != GameType.SURVIVAL
                || req.isEmpty() || req.length() > 64) {
            ServerEvents.syncPlayerState(player, "请在生存模式并使用有效请求编号启动安全自动装填", true);
            return;
        }
        if (session.projectionSource == null || request.getInt("projection") != session.projectionId
                || session.projectionSource != session.clipboard) {
            ServerEvents.syncPlayerState(player, "投影已变更，请重新载入蓝图后再执行自动装填", true);
            return;
        }
        if (session.projectionSource.sharedBlocksOnly) {
            ServerEvents.syncPlayerState(player, "共享投影不包含容器清单，请按手动清单装填", true);
            return;
        }
        ServerLevel level = player.serverLevel();
        ProjectionLoanStorage loans = ProjectionLoanStorage.get(level.getServer());
        if (loans.getUnresolvedTransaction(id) != null || loans.isRequestReplayed(id, req)) {
            ServerEvents.syncPlayerState(player, "重复请求或存在未对账事务，已阻止自动装填", true);
            return;
        }

        BlockPos supplyPos = null;
        if (request.getBoolean("hasSource")) {
            supplyPos = new BlockPos(request.getInt("sourceX"), request.getInt("sourceY"), request.getInt("sourceZ"));
            String supplyErr = validateSupplyContainer(player, level, loans, supplyPos, null);
            if (supplyErr != null) {
                ServerEvents.syncPlayerState(player, supplyErr, true);
                return;
            }
        }

        SurvivalAutoStocking task = new SurvivalAutoStocking(player, session, request, loans, supplyPos);
        if (task.jobs.isEmpty()) {
            task.finish(task.report.skippedUnsafeContainer > 0
                    ? "容器含不可安全自动装填的数据（如战利品表/扩展能力），已降级为手动清单"
                    : "当前投影范围内没有需要自动装填的容器清单");
            return;
        }

        try {
            if (!LargeEditScheduler.enqueue(id, task)) {
                ServerEvents.syncPlayerState(player, "已有任务进行中，请等待当前任务结算", true);
                return;
            }
        } catch (IllegalStateException conflict) {
            ServerEvents.syncPlayerState(player, conflict.getMessage(), true);
            return;
        }

        loans.recordCompletedRequestId(id, req);
        ServerEvents.syncPlayerState(player, "开始安全自动装填（严格事务校验，异常自动回滚并降级手动清单）", false);
    }

    private SurvivalAutoStocking(ServerPlayer p, ServerSculptEngine.PlayerSession session, CompoundTag t,
                                 ProjectionLoanStorage ledger, @Nullable BlockPos supplyPos) {
        this.taskId = "astock-" + UUID.randomUUID().toString().substring(0, 8);
        this.player = p;
        this.level = p.serverLevel();
        this.source = session.projectionSource;
        this.loans = ledger;
        this.projection = session.projectionId;
        this.supplyPos = supplyPos != null ? supplyPos.immutable() : null;

        int rotation = Math.floorMod(t.getInt("rotY"), 4);
        boolean flipX = t.getBoolean("flipX");
        boolean flipZ = t.getBoolean("flipZ");
        BlockPos origin = new BlockPos(t.getInt("originX"), t.getInt("originY"), t.getInt("originZ"));

        int mode = t.contains("mode") ? Math.max(0, Math.min(2, t.getInt("mode"))) : 0;
        int[] yRange = SurvivalProjectionFill.bounds(mode, t.getInt("layerY"), source.sizeY);

        BlockPos minCorner = TransformUtil.computeMinTransformedCorner(
                source.sizeX, source.sizeY, source.sizeZ, rotation, flipX, flipZ).offset(origin);
        BlockPos size = TransformUtil.computeTransformedSize(source.sizeX, source.sizeY, source.sizeZ, rotation);
        BlockPos maxCorner = minCorner.offset(size.getX() - 1, size.getY() - 1, size.getZ() - 1);

        List<LargeEditScheduler.RegionLease> leaseList = new ArrayList<>(2);
        leaseList.add(new LargeEditScheduler.RegionLease(
                taskId, p.getUUID(), level.dimension(),
                minCorner.getX(), minCorner.getY(), minCorner.getZ(),
                maxCorner.getX(), maxCorner.getY(), maxCorner.getZ(), "AUTO_STOCK"));
        if (this.supplyPos != null) {
            leaseList.add(new LargeEditScheduler.RegionLease(
                    taskId, p.getUUID(), level.dimension(),
                    this.supplyPos.getX(), this.supplyPos.getY(), this.supplyPos.getZ(),
                    this.supplyPos.getX(), this.supplyPos.getY(), this.supplyPos.getZ(), "AUTO_STOCK_SRC"));
        }
        this.leases = List.copyOf(leaseList);

        List<ContainerJob> parsedJobs = new ArrayList<>();
        List<Map.Entry<BlockPos, CompoundTag>> entries = new ArrayList<>(source.getBlockEntities().entrySet());
        entries.sort(Comparator.comparingInt((Map.Entry<BlockPos, CompoundTag> e) -> e.getKey().getY())
                .thenComparingInt(e -> e.getKey().getZ())
                .thenComparingInt(e -> e.getKey().getX()));

        for (Map.Entry<BlockPos, CompoundTag> entry : entries) {
            BlockPos rel = entry.getKey();
            if (rel.getY() < yRange[0] || rel.getY() >= yRange[1]) continue;
            BlockState localState = source.getBlock(rel.getX(), rel.getY(), rel.getZ());
            if (localState.isAir()) continue;
            BlockState expectedState = TransformUtil.transformBlockState(localState, rotation, flipX, flipZ);
            BlockPos worldPos = origin.offset(TransformUtil.apply(rel.getX(), rel.getY(), rel.getZ(), rotation, flipX, flipZ));
            CompoundTag beNbt = entry.getValue();
            if (!BlueprintPlacement.hasInventoryData(beNbt)) continue;

            ParseResult pr = parseContainerDemands(expectedState, beNbt);
            if (!pr.safe()) {
                report.skippedUnsafeContainer++;
                for (SlotDemand d : pr.demands()) {
                    report.addManual(d.desired(), d.desired().getCount());
                }
                continue;
            }
            if (!pr.demands().isEmpty()) {
                parsedJobs.add(new ContainerJob(worldPos, expectedState, beNbt.copy(), pr.demands()));
            }
        }
        this.jobs = parsedJobs;
    }

    /**
     * Parses blueprint container NBT into strict, verified per-slot demands.
     * Any LootTable, ForgeCaps, single-item custom BE tag, duplicate slot, or invalid count downgrades
     * the container to manual checklist instead of risking unsafe writes.
     */
    public static ParseResult parseContainerDemands(@Nullable BlockState expectedState, @Nullable CompoundTag nbt) {
        if (nbt == null) {
            return new ParseResult(false, List.of(), List.of("空容器 NBT"), "容器 NBT 为空");
        }
        if (expectedState != null && !BlueprintPlacement.validType(expectedState, nbt)) {
            return new ParseResult(false, List.of(), List.of("方块实体类型与方块不匹配"), "方块实体类型不匹配");
        }
        if (nbt.contains("LootTable")) {
            return new ParseResult(false, List.of(), List.of("包含战利品表 LootTable，禁止自动装填"), "包含 LootTable");
        }
        if (nbt.contains("ForgeCaps")) {
            return new ParseResult(false, List.of(), List.of("包含模组扩展能力 ForgeCaps，降级手动清单"), "包含 ForgeCaps");
        }
        if (nbt.contains("Item") || nbt.contains("RecordItem") || nbt.contains("Book")) {
            return new ParseResult(false, List.of(), List.of("特殊单槽方块实体，降级手动清单"), "非标准多槽容器");
        }
        if (!nbt.contains("Items")) {
            return new ParseResult(true, List.of(), List.of(), "");
        }
        if (!nbt.contains("Items", Tag.TAG_LIST)) {
            return new ParseResult(false, List.of(), List.of("Items 字段格式损坏"), "Items 非列表");
        }

        ListTag list = nbt.getList("Items", Tag.TAG_COMPOUND);
        List<SlotDemand> demands = new ArrayList<>(list.size());
        List<String> warnings = new ArrayList<>();
        BitSet seenSlots = new BitSet();
        boolean unsafe = false;

        for (int i = 0; i < list.size(); i++) {
            CompoundTag itemTag = list.getCompound(i);
            if (!itemTag.contains("Slot", Tag.TAG_ANY_NUMERIC)) {
                unsafe = true;
                warnings.add("缺少槽位索引 Slot");
                continue;
            }
            int slot = itemTag.getInt("Slot") & 0xFF;
            if (slot > MAX_SLOT_INDEX || seenSlots.get(slot)) {
                unsafe = true;
                warnings.add("槽位越界或重复: " + slot);
                continue;
            }
            seenSlots.set(slot);

            ItemStack parsed;
            try {
                parsed = ItemStack.of(itemTag);
            } catch (RuntimeException ex) {
                unsafe = true;
                warnings.add("解析物品 NBT 失败: " + ex.getMessage());
                continue;
            }
            if (parsed.isEmpty() || parsed.getCount() <= 0) {
                unsafe = true;
                warnings.add("槽位 " + slot + " 含无效或未知物品");
                continue;
            }
            if (parsed.getCount() > parsed.getMaxStackSize()) {
                unsafe = true;
                warnings.add("槽位 " + slot + " 堆叠超过上限");
                demands.add(new SlotDemand(slot, parsed.copyWithCount(parsed.getMaxStackSize())));
                continue;
            }
            demands.add(new SlotDemand(slot, parsed.copy()));
        }

        if (unsafe) {
            return new ParseResult(false, List.copyOf(demands), List.copyOf(warnings), "存在不可自动验证的物品槽位");
        }
        demands.sort(Comparator.comparingInt(SlotDemand::slot));
        return new ParseResult(true, List.copyOf(demands), List.of(), "");
    }

    /**
     * Validates a world supply container before reading or extracting items from it.
     * Returns null if valid, or a user-facing error message if blocked.
     */
    @Nullable
    public static String validateSupplyContainer(ServerPlayer player, ServerLevel level,
                                                 ProjectionLoanStorage loans, BlockPos supplyPos,
                                                 @Nullable BlockPos targetPos) {
        if (supplyPos == null) return "无效的来源容器坐标";
        if (targetPos != null && supplyPos.equals(targetPos)) {
            return "来源容器不能与目标容器重叠";
        }
        if (!level.isInWorldBounds(supplyPos) || !level.isLoaded(supplyPos)
                || !level.getWorldBorder().isWithinBounds(supplyPos)) {
            return "来源容器未加载或超出边界";
        }
        if (player.getEyePosition().distanceToSqr(
                supplyPos.getX() + 0.5, supplyPos.getY() + 0.5, supplyPos.getZ() + 0.5) > MAX_SUPPLY_DISTANCE_SQ) {
            return "来源容器距离过远（上限 " + (int) MAX_SUPPLY_DISTANCE + " 格）";
        }
        if (!level.mayInteract(player, supplyPos)) {
            return "无权访问该来源容器";
        }
        if (LargeEditScheduler.isLockedByOther(level.dimension(), supplyPos, player.getUUID())) {
            return "来源容器正被其他玩家的施工任务锁定";
        }
        if (loans.outstanding(level.dimension(), supplyPos)) {
            return "未还清贷款的容器不可作为自动装填来源";
        }
        BlockEntity be = level.getBlockEntity(supplyPos);
        if (be == null || be.isRemoved()) {
            return "来源坐标处没有有效容器";
        }
        if (be instanceof BaseContainerBlockEntity locked && !locked.canOpen(player)) {
            return "来源容器已上锁，无法访问";
        }
        if (resolveTargetHandler(be) == null) {
            return "来源方块不支持标准库存接口";
        }
        return null;
    }

    @Nullable
    private static IItemHandler resolveTargetHandler(@Nullable BlockEntity be) {
        if (be == null || be.isRemoved()) return null;
        IItemHandler cap = SafeItemHandler.resolveBlockEntityHandler(be, null);
        if (cap != null) return cap;
        if (be instanceof Container c) {
            return new InvWrapper(c);
        }
        return null;
    }

    /**
     * Pure, deterministic, single-slot transactional settlement engine.
     * Guaranteed:
     * - Zero cross-tick debit (begins and finishes/marks UNCERTAIN in this call).
     * - Zero overwrite of occupied non-matching slots.
     * - Target simulate=true check before any source debit.
     * - Full rollback on target write failure or virtual/black-hole detection.
     * - Returns null to continue processing, or non-null fatal message to halt the task immediately.
     */
    @Nullable
    public static String settleSlot(UUID owner, ProjectionLoanStorage loans,
                                    IItemHandler targetHandler, SlotDemand demand,
                                    StockSource source, StockReport report) {
        int slot = demand.slot();
        ItemStack desired = demand.desired();
        if (targetHandler == null || desired == null || desired.isEmpty() || desired.getCount() <= 0) {
            return null;
        }
        if (slot < 0 || slot >= targetHandler.getSlots()) {
            report.skippedRefused++;
            report.addManual(desired, desired.getCount());
            return null;
        }

        ItemStack existing;
        try {
            existing = targetHandler.getStackInSlot(slot).copy();
        } catch (RuntimeException ex) {
            report.skippedRefused++;
            report.addManual(desired, desired.getCount());
            return null;
        }

        ItemStack desiredUnit = desired.copyWithCount(1);
        int existingCount = existing.isEmpty() ? 0 : existing.getCount();
        int delta;
        if (existing.isEmpty()) {
            delta = desired.getCount();
        } else if (SafeItemHandler.exactEqual(existing.copyWithCount(1), desiredUnit)) {
            delta = desired.getCount() - existingCount;
            if (delta <= 0) {
                report.alreadyStocked++;
                return null;
            }
        } else {
            // Protect existing contents: never overwrite a slot containing a different item or NBT!
            report.skippedOccupied++;
            report.addManual(desired, desired.getCount());
            return null;
        }

        // Phase 1: pre-simulate target acceptance BEFORE touching any source
        int canAccept = 0;
        try {
            ItemStack probe = desired.copyWithCount(delta);
            if (targetHandler.getSlotLimit(slot) > existingCount && targetHandler.isItemValid(slot, probe.copy())) {
                ItemStack simRem = targetHandler.insertItem(slot, probe.copy(), true);
                if (simRem.getCount() <= delta
                        && (simRem.isEmpty() || SafeItemHandler.exactEqual(simRem.copyWithCount(1), desiredUnit))) {
                    canAccept = delta - simRem.getCount();
                }
            }
        } catch (RuntimeException ex) {
            canAccept = 0;
        }

        if (canAccept <= 0) {
            report.skippedRefused++;
            report.addManual(desired, delta);
            return null;
        }
        if (canAccept < delta) {
            report.addManual(desired, delta - canAccept);
        }

        String itemKey = BuiltInRegistries.ITEM.getKey(desired.getItem()).toString();
        ProjectionLoanStorage.SettlementTx tx = loans.beginTransaction(owner, null, "AUTO_STOCK", itemKey, canAccept);
        if (tx == null) {
            report.addManual(desired, canAccept);
            return "存在未对账事务，自动装填已停止";
        }

        SourceDebit debit = null;
        try {
            debit = source.debit(desiredUnit, canAccept);
            if (debit == null || debit.status() == PlayerInventoryHelper.Status.INCOMPLETE) {
                loans.abortIncompleteTransaction(owner, tx.txId());
                report.addManual(desired, canAccept);
                String detail = (debit == null || debit.reason().isBlank()) ? "库存检测未完成" : debit.reason();
                return "库存状态未完成，自动装填已安全中止（零扣料）：" + detail;
            }
            if (debit.status() != PlayerInventoryHelper.Status.OK || debit.taken() < 0 || debit.taken() > canAccept) {
                String detail = debit.reason().isBlank() ? "扣料结果不确定" : debit.reason();
                loans.markTransactionUncertain(owner, tx.txId(), detail);
                report.addManual(desired, canAccept);
                return "扣料待对账，自动装填已停止：" + detail;
            }

            int taken = debit.taken();
            if (taken == 0) {
                loans.completeTransaction(owner, tx.txId(), null);
                report.addManual(desired, canAccept);
                return null;
            }
            if (taken < canAccept) {
                report.addManual(desired, canAccept - taken);
            }

            ItemStack payload = desired.copyWithCount(taken);
            SafeItemHandler.InsertResult ins = SafeItemHandler.insertTransactional(targetHandler, slot, payload, false);
            if (ins.ok() && ins.inserted() == taken) {
                ItemStack after = targetHandler.getStackInSlot(slot).copy();
                boolean verified = !after.isEmpty()
                        && after.getCount() == existingCount + taken
                        && SafeItemHandler.exactEqual(after.copyWithCount(1), desiredUnit);
                if (verified) {
                    loans.completeTransaction(owner, tx.txId(), null);
                    report.stockedItems += taken;
                    report.stockedSlots++;
                    return null;
                }
                // Post-verification mismatch: attempt to pull back and roll back source
                boolean targetUndone = false;
                try {
                    ItemStack back = targetHandler.extractItem(slot, taken, false);
                    targetUndone = !back.isEmpty() && back.getCount() == taken
                            && SafeItemHandler.exactEqual(targetHandler.getStackInSlot(slot), existing);
                } catch (RuntimeException ignored) {}
                boolean sourceUndone = debit.rollback().getAsBoolean();
                if (targetUndone && sourceUndone) {
                    loans.completeTransaction(owner, tx.txId(), null);
                    report.rolledBackCount++;
                    report.skippedRefused++;
                    report.addManual(desired, taken);
                    return null;
                }
                loans.markTransactionUncertain(owner, tx.txId(),
                        "装填后校验失败且回滚不完整: target=" + targetUndone + ", source=" + sourceUndone);
                return "目标装填校验异常且回滚未完全确认，已暂停等待对账";
            }

            // Target insertion failed (or virtual/black-hole detected): roll back source!
            boolean sourceRestored = debit.rollback().getAsBoolean();
            if (ins.rolledBack() && sourceRestored) {
                loans.completeTransaction(owner, tx.txId(), null);
                report.rolledBackCount++;
                report.skippedRefused++;
                report.addManual(desired, taken);
                return null;
            }

            loans.markTransactionUncertain(owner, tx.txId(),
                    "装填失败回滚异常: targetRolledBack=" + ins.rolledBack()
                            + ", sourceRestored=" + sourceRestored + ", " + ins.reason());
            return "目标装填失败且回滚未完全确认，已暂停等待对账";
        } catch (RuntimeException ex) {
            boolean restored = false;
            if (debit != null && debit.status() == PlayerInventoryHelper.Status.OK && debit.taken() > 0) {
                try {
                    restored = debit.rollback().getAsBoolean();
                } catch (RuntimeException ignored) {}
            } else if (debit == null) {
                // Exception happened before debit returned -> uncertain
                restored = false;
            }
            if (restored) {
                loans.completeTransaction(owner, tx.txId(), null);
                report.rolledBackCount++;
                report.addManual(desired, canAccept);
                return null;
            }
            loans.markTransactionUncertain(owner, tx.txId(), ex.toString());
            com.worldsculpt.WorldSculptMod.LOGGER.error("SurvivalAutoStocking tx {} failed", tx.txId(), ex);
            return "自动装填发生异常，已暂停等待对账";
        }
    }

    private StockSource createLiveSource(BlockPos targetPos) {
        return (templateUnit, needed) -> {
            int remaining = needed;
            int fromSupply = 0;
            IItemHandler supplyHandlerRef = null;
            BlockEntity supplyBeRef = null;
            List<ItemStack> supplyTakenStacks = new ArrayList<>();

            Predicate<ItemStack> exactMatcher = st -> st != null && !st.isEmpty()
                    && SafeItemHandler.exactEqual(st.copyWithCount(1), templateUnit);

            // 1. Optional authorized world supply container (checked live every slot!)
            if (supplyPos != null && remaining > 0) {
                String err = validateSupplyContainer(player, level, loans, supplyPos, targetPos);
                if (err == null) {
                    supplyBeRef = level.getBlockEntity(supplyPos);
                    supplyHandlerRef = resolveTargetHandler(supplyBeRef);
                    if (supplyHandlerRef != null) {
                        SafeItemHandler.ExtractResult ext = SafeItemHandler.extractTransactional(
                                supplyHandlerRef, exactMatcher, remaining, false);
                        if (ext.ok() && ext.extracted() > 0) {
                            fromSupply = ext.extracted();
                            supplyTakenStacks.addAll(ext.stacks());
                            remaining -= fromSupply;
                            if (supplyBeRef != null) supplyBeRef.setChanged();
                        } else if (!ext.rolledBack()) {
                            return SourceDebit.uncertain("来源容器提取回滚未确认: " + ext.reason());
                        }
                    }
                }
            }

            // 2. Player inventory (PocketPagesAPI v1 + non-overlapping offhand)
            int fromPlayer = 0;
            if (remaining > 0) {
                PlayerInventoryHelper.ConsumeResult res = PlayerInventoryHelper.consumeForLoan(
                        player, exactMatcher, remaining, false);
                if (res.status() == PlayerInventoryHelper.Status.INCOMPLETE) {
                    boolean supplyRestored = rollbackSupplyStacks(supplyHandlerRef, supplyBeRef, supplyTakenStacks);
                    if (!supplyRestored) {
                        return SourceDebit.uncertain("背包检测未完成且来源容器回滚失败: " + res.message());
                    }
                    return SourceDebit.incomplete(res.message());
                }
                if (res.status() != PlayerInventoryHelper.Status.OK || res.consumed() < 0 || res.consumed() > remaining) {
                    rollbackSupplyStacks(supplyHandlerRef, supplyBeRef, supplyTakenStacks);
                    return SourceDebit.uncertain(res.message());
                }
                fromPlayer = res.consumed();
                remaining -= fromPlayer;
            }

            final int takenTotal = fromSupply + fromPlayer;
            final int takenPlayerFinal = fromPlayer;
            final IItemHandler supplyHandlerFinal = supplyHandlerRef;
            final BlockEntity supplyBeFinal = supplyBeRef;
            final List<ItemStack> supplyStacksFinal = List.copyOf(supplyTakenStacks);

            BooleanSupplier rollback = () -> {
                boolean ok = true;
                if (takenPlayerFinal > 0) {
                    if (player.isAlive() && !player.hasDisconnected()) {
                        ServerSculptEngine.refundPlayerExactStack(player, templateUnit, takenPlayerFinal);
                    } else {
                        ok = false;
                    }
                }
                if (!supplyStacksFinal.isEmpty()) {
                    boolean backToSupply = rollbackSupplyStacks(supplyHandlerFinal, supplyBeFinal, supplyStacksFinal);
                    if (!backToSupply) {
                        if (player.isAlive() && !player.hasDisconnected()) {
                            for (ItemStack st : supplyStacksFinal) {
                                ServerSculptEngine.refundPlayerExactStack(player, st, st.getCount());
                            }
                        } else {
                            ok = false;
                        }
                    }
                }
                return ok;
            };

            return SourceDebit.ok(takenTotal, rollback);
        };
    }

    private static boolean rollbackSupplyStacks(@Nullable IItemHandler handler, @Nullable BlockEntity be,
                                                List<ItemStack> stacks) {
        if (stacks.isEmpty()) return true;
        if (handler == null || (be != null && be.isRemoved())) return false;
        boolean allOk = true;
        for (int i = stacks.size() - 1; i >= 0; i--) {
            ItemStack st = stacks.get(i);
            if (st.isEmpty()) continue;
            SafeItemHandler.InsertResult ins = SafeItemHandler.insertTransactional(handler, -1, st.copy(), false);
            if (!ins.ok() || ins.inserted() != st.getCount()) {
                allOk = false;
            }
        }
        if (be != null) be.setChanged();
        return allOk;
    }

    private void recordRemainingToManual() {
        for (int j = jobIndex; j < jobs.size(); j++) {
            ContainerJob job = jobs.get(j);
            int startD = (j == jobIndex) ? demandIndex : 0;
            for (int d = startD; d < job.demands().size(); d++) {
                SlotDemand sd = job.demands().get(d);
                report.addManual(sd.desired(), sd.desired().getCount());
            }
        }
    }

    @Override
    public String taskId() {
        return taskId;
    }

    @Override
    public List<LargeEditScheduler.RegionLease> leases() {
        return leases;
    }

    @Override
    public int percent() {
        if (jobs.isEmpty()) return 100;
        return (int) (100L * jobIndex / Math.max(1, jobs.size()));
    }

    @Override
    public void onAbort(MinecraftServer server) {
        if (!finished) {
            recordRemainingToManual();
            finish("自动装填已安全中断（已完成槽位独立结算，剩余物品已降级至手动清单）");
        }
    }

    @Override
    public boolean step(MinecraftServer server) {
        ServerSculptEngine.PlayerSession session = ServerSculptEngine.getSession(player);
        if (!player.isAlive() || player.hasDisconnected() || player.serverLevel() != level
                || player.gameMode.getGameModeForPlayer() != GameType.SURVIVAL
                || session.projectionId != projection || session.clipboard != source) {
            recordRemainingToManual();
            return finish("玩家状态或投影已变化，自动装填已中止并降级手动清单");
        }
        if (loans.getUnresolvedTransaction(player.getUUID()) != null) {
            recordRemainingToManual();
            return finish("存在未对账事务，自动装填已暂停");
        }

        long until = System.nanoTime() + 5_000_000L;
        int slotsProcessed = 0;

        while (jobIndex < jobs.size() && slotsProcessed < 8 && System.nanoTime() < until) {
            ContainerJob job = jobs.get(jobIndex);
            BlockPos pos = job.worldPos();

            if (!level.isInWorldBounds(pos) || !level.isLoaded(pos)
                    || !level.getWorldBorder().isWithinBounds(pos)
                    || !level.mayInteract(player, pos)
                    || LargeEditScheduler.isLockedByOther(level.dimension(), pos, player.getUUID())
                    || loans.outstanding(level.dimension(), pos)) {
                report.skippedUnsafeContainer++;
                for (int d = demandIndex; d < job.demands().size(); d++) {
                    SlotDemand sd = job.demands().get(d);
                    report.addManual(sd.desired(), sd.desired().getCount());
                }
                jobIndex++;
                demandIndex = 0;
                continue;
            }

            BlockState liveState = level.getBlockState(pos);
            BlockEntity targetBe = level.getBlockEntity(pos);
            if (!liveState.is(job.expectedState().getBlock())
                    || targetBe == null || targetBe.isRemoved()
                    || !BlueprintPlacement.validType(liveState, job.blueprintNbt())
                    || (targetBe instanceof BaseContainerBlockEntity locked && !locked.canOpen(player))) {
                report.skippedUnsafeContainer++;
                for (int d = demandIndex; d < job.demands().size(); d++) {
                    SlotDemand sd = job.demands().get(d);
                    report.addManual(sd.desired(), sd.desired().getCount());
                }
                jobIndex++;
                demandIndex = 0;
                continue;
            }

            IItemHandler targetHandler = resolveTargetHandler(targetBe);
            if (targetHandler == null) {
                report.skippedUnsafeContainer++;
                for (int d = demandIndex; d < job.demands().size(); d++) {
                    SlotDemand sd = job.demands().get(d);
                    report.addManual(sd.desired(), sd.desired().getCount());
                }
                jobIndex++;
                demandIndex = 0;
                continue;
            }

            StockSource liveSource = createLiveSource(pos);
            boolean modifiedBe = false;
            while (demandIndex < job.demands().size() && slotsProcessed < 8 && System.nanoTime() < until) {
                SlotDemand demand = job.demands().get(demandIndex);
                int beforeItems = report.stockedItems;
                String fatal = settleSlot(player.getUUID(), loans, targetHandler, demand, liveSource, report);
                demandIndex++;
                slotsProcessed++;
                if (report.stockedItems > beforeItems) {
                    modifiedBe = true;
                }
                if (fatal != null) {
                    if (modifiedBe) targetBe.setChanged();
                    recordRemainingToManual();
                    return finish(fatal);
                }
            }
            if (modifiedBe) {
                targetBe.setChanged();
            }
            if (demandIndex >= job.demands().size()) {
                jobIndex++;
                demandIndex = 0;
            }
        }

        if (jobIndex >= jobs.size()) {
            String summary = report.manualRemaining.isEmpty()
                    ? "安全自动装填完成（装入 " + report.stockedItems + " 件 / " + report.stockedSlots + " 槽）"
                    : "自动装填完成（已装 " + report.stockedItems + " 件，缺料或跳过项已降级至手动清单）";
            return finish(summary);
        }

        if (server.getTickCount() % 10 == 0) {
            player.displayClientMessage(Component.literal(
                    "安全自动装填 " + percent() + "% · 已装 " + report.stockedItems + " 件"), true);
        }
        return false;
    }

    private boolean finish(String status) {
        if (finished) return true;
        finished = true;
        List<S2CFillReport.Row> rows = report.manualRemaining.entrySet().stream()
                .filter(e -> e.getValue() != null && e.getValue() > 0)
                .map(e -> new S2CFillReport.Row(e.getKey(), e.getValue(), 0))
                .toList();
        if (player.connection != null && !player.hasDisconnected()) {
            for (int i = 0; i < Math.max(1, rows.size()); i += 128) {
                int stop = Math.min(i + 128, rows.size());
                SculptNetwork.sendToPlayer(player, new S2CFillReport(
                        projection, i == 0, stop == rows.size(),
                        report.stockedSlots, report.stockedItems, 0,
                        report.totalSkipped(), status, rows.subList(i, stop)));
            }
            ServerSculptEngine.syncLoanState(player, loans);
        }
        return true;
    }
}
