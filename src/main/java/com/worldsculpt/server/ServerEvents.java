package com.worldsculpt.server;

import com.worldsculpt.common.BuilderCapabilities;
import com.worldsculpt.common.TransformUtil;
import com.worldsculpt.network.C2SActionPacket;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraftforge.common.ForgeMod;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.living.LivingEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.event.level.BlockEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

public final class ServerEvents {
    private static final UUID REACH_MODIFIER_UUID = UUID.fromString("9e8c3e12-4a2b-41a9-9f44-82c5319f0042");

    private static final Map<UUID, BuilderCapabilities> PLAYER_CAPS = new ConcurrentHashMap<>();
    private static final ThreadLocal<Boolean> IN_SYMMETRY_OP = ThreadLocal.withInitial(() -> false);

    static boolean allowProjectionPlace(ServerPlayer player,java.util.List<net.minecraftforge.common.util.BlockSnapshot> snapshots) {
        boolean before=IN_SYMMETRY_OP.get();
        IN_SYMMETRY_OP.set(true);
        try {
            return snapshots.size()==1 ?
                    !net.minecraftforge.event.ForgeEventFactory.onBlockPlace(player,snapshots.get(0),net.minecraft.core.Direction.UP) :
                    !net.minecraftforge.event.ForgeEventFactory.onMultiBlockPlace(player,snapshots,net.minecraft.core.Direction.UP);
        } finally {
            IN_SYMMETRY_OP.set(before);
        }
    }

    public static BuilderCapabilities getCaps(ServerPlayer player) {
        return PLAYER_CAPS.computeIfAbsent(player.getUUID(), id -> new BuilderCapabilities());
    }

    public static List<String> getHistory(ServerPlayer player) {
        return SculptHistory.labels(player.getUUID());
    }

    public static boolean hasBuilderPermission(ServerPlayer player) {
        return player.hasPermissions(2) || player.isCreative();
    }

    public static void syncPlayerState(ServerPlayer player, String statusMsg, boolean isError) {
        ServerSculptEngine.syncState(player, statusMsg, isError);
    }

    static boolean placementMode(GameType mode) {
        return mode == GameType.SURVIVAL || mode == GameType.CREATIVE;
    }

    public static void handlePacket(ServerPlayer player, C2SActionPacket pkt) {
        if (!player.isAlive() || player.isRemoved() || player.server.getPlayerList().getPlayer(player.getUUID()) != player) return;
        String payloadErr = ServerPacketGuard.validatePayload(pkt);
        if (payloadErr != null) {
            syncPlayerState(player, payloadErr, true);
            return;
        }
        ServerPacketGuard.Decision limit = ServerPacketGuard.checkRateLimit(player.getUUID(), pkt.action);
        if (!limit.allowed()) {
            if (limit.notifyPlayer()) {
                syncPlayerState(player, limit.reason(), true);
            }
            return;
        }
        switch (pkt.action) {
            case SYNC_CAPABILITIES -> ServerStandaloneHandler.handleSyncCapabilities(player, pkt.data);
            case SET_GAMEMODE -> ServerStandaloneHandler.handleSetGamemode(player, pkt.data);
            case WORLD_CONTROL -> ServerStandaloneHandler.handleWorldControl(player, pkt.data);
            case EDIT_BLOCK_STATE -> ServerStandaloneHandler.handleEditBlockState(player, pkt.data);
            case BUILDER_CLICK_OP -> ServerStandaloneHandler.handleBuilderClickOp(player, pkt.data);
            case DISPLAY_ENTITY_OP -> ServerStandaloneHandler.handleDisplayEntityOp(player, pkt.data);
            case ENTITY_TEMPLATE_OP -> ServerStandaloneHandler.handleEntityTemplateOp(player, pkt.data);
            default -> ServerSculptEngine.handleAction(player, pkt);
        }
    }

    @SubscribeEvent
    public void onRegisterCommands(net.minecraftforge.event.RegisterCommandsEvent event) {
        for (String root : List.of("ws", "worldsculpt")) {
            event.getDispatcher().register(
                    net.minecraft.commands.Commands.literal(root)
                            .then(net.minecraft.commands.Commands.literal("invcheck")
                                    .executes(ctx -> runInventoryCheck(ctx.getSource(), ctx.getSource().getPlayerOrException()))
                                    .then(net.minecraft.commands.Commands.argument("player",
                                                    net.minecraft.commands.arguments.EntityArgument.player())
                                            .requires(src -> src.hasPermission(2))
                                            .executes(ctx -> runInventoryCheck(ctx.getSource(),
                                                    net.minecraft.commands.arguments.EntityArgument.getPlayer(ctx, "player")))))
                            .then(net.minecraft.commands.Commands.literal("loan")
                                    .then(net.minecraft.commands.Commands.literal("clear")
                                            .executes(ctx -> runLoanClear(ctx.getSource(), ctx.getSource().getPlayerOrException(), false))
                                            .then(net.minecraft.commands.Commands.argument("player",
                                                            net.minecraft.commands.arguments.EntityArgument.player())
                                                    .requires(src -> src.hasPermission(2))
                                                    .executes(ctx -> runLoanClear(ctx.getSource(),
                                                            net.minecraft.commands.arguments.EntityArgument.getPlayer(ctx, "player"), true)))))
                            .then(net.minecraft.commands.Commands.literal("recovery")
                                    .executes(ctx -> runRecoveryCheck(ctx.getSource()))
                                    .then(net.minecraft.commands.Commands.literal("clear")
                                            .executes(ctx -> runRecoveryClear(ctx.getSource(), false))
                                            .then(net.minecraft.commands.Commands.literal("all")
                                                    .requires(src -> src.hasPermission(2))
                                                    .executes(ctx -> runRecoveryClear(ctx.getSource(), true)))))
            );
        }
    }

    private static int runRecoveryCheck(net.minecraft.commands.CommandSourceStack source) {
        LargeEditJournalStorage journal = LargeEditJournalStorage.get(source.getServer());
        if (journal == null) return 0;
        ServerPlayer caller = source.getPlayer();
        boolean isOp = source.hasPermission(2);
        List<LargeEditJournalStorage.JournalEntry> list = (isOp || caller == null)
                ? journal.getUnreconciledEntries()
                : journal.getUnreconciledForPlayer(caller.getUUID());
        if (list.isEmpty()) {
            source.sendSuccess(() -> net.minecraft.network.chat.Component.literal(
                    "§a[塑界工坊] 未发现待核对的分帧崩溃/异常中断记录。"), false);
            return 1;
        }
        source.sendSuccess(() -> net.minecraft.network.chat.Component.literal(
                "§e[塑界工坊] 检测到 " + list.size() + " 条未核对的分帧中断记录（核对现场后可执行 /ws recovery clear）："), false);
        int limit = Math.min(20, list.size());
        for (int i = 0; i < limit; i++) {
            var e = list.get(i);
            String line = (i + 1) + ". [" + e.status() + "] " + e.kind() + " | 维度 " + e.dimension().location()
                    + " | 区域 " + e.minPos().toShortString() + " ~ " + e.maxPos().toShortString()
                    + " | 已写入 " + e.writtenBlocks() + " | " + e.note();
            source.sendSuccess(() -> net.minecraft.network.chat.Component.literal("§7" + line), false);
        }
        return list.size();
    }

    private static int runRecoveryClear(net.minecraft.commands.CommandSourceStack source, boolean all) {
        LargeEditJournalStorage journal = LargeEditJournalStorage.get(source.getServer());
        if (journal == null) return 0;
        int cleared;
        if (all) {
            if (!source.hasPermission(2)) {
                source.sendFailure(net.minecraft.network.chat.Component.literal("§c[塑界工坊] 清除全部玩家恢复记录需要 OP 权限"));
                return 0;
            }
            cleared = journal.clearAllUnreconciled();
        } else {
            ServerPlayer caller = source.getPlayer();
            if (caller == null) cleared = journal.clearAllUnreconciled();
            else cleared = journal.clearForPlayer(caller.getUUID());
        }
        int finalCleared = cleared;
        source.sendSuccess(() -> net.minecraft.network.chat.Component.literal(
                "§a[塑界工坊] 已确认并清除 " + finalCleared + " 条分帧恢复记录。"), true);
        return Math.max(1, finalCleared);
    }

    private static int runLoanClear(net.minecraft.commands.CommandSourceStack source, ServerPlayer target, boolean targetingOther) {
        if (targetingOther) {
            if (!source.hasPermission(2)) {
                source.sendFailure(net.minecraft.network.chat.Component.literal("§c[塑界工坊] 清空其他玩家的贷款需要 OP / 管理员权限"));
                return 0;
            }
        } else {
            ServerPlayer caller = source.getPlayer();
            boolean allowed = source.hasPermission(2) || (caller != null && caller.isCreative());
            if (!allowed) {
                source.sendFailure(net.minecraft.network.chat.Component.literal("§c[塑界工坊] 清空投影贷款欠款需要 OP / 管理员权限或创造模式"));
                return 0;
            }
        }
        if (target.getServer() == null) return 0;
        ProjectionLoanStorage loans = ProjectionLoanStorage.get(target.getServer());
        int cleared = loans.clearPlayerDebt(target.getUUID());
        ServerSculptEngine.syncLoanState(target, loans);
        String targetName = target.getName().getString();
        source.sendSuccess(() -> net.minecraft.network.chat.Component.literal(
                "§a[塑界工坊] 已清空玩家 " + targetName + " 的投影贷款欠款（共 " + cleared + " 件）并解除全部锁定。"), true);
        if (source.getPlayer() != target) {
            ServerEvents.syncPlayerState(target, "管理员已清空你的投影贷款欠款（共 " + cleared + " 件）", false);
        }
        return Math.max(1, cleared);
    }

    private static int runInventoryCheck(net.minecraft.commands.CommandSourceStack source, ServerPlayer target) {
        String name = target.getName().getString();
        if (!PocketPagesAdapter.isModLoaded()) {
            source.sendSuccess(() -> net.minecraft.network.chat.Component.literal(
                    "§a[塑界工坊] 当前未安装 PocketPages 分页背包，玩家 " + name + " 使用原版背包路径。"), false);
            return 1;
        }
        String apiErr = PocketPagesAdapter.checkAvailabilityError();
        if (!apiErr.isEmpty()) {
            source.sendFailure(net.minecraft.network.chat.Component.literal("§c[塑界工坊] PocketPages API 异常: " + apiErr));
            return 0;
        }
        List<PocketPagesAdapter.RecoveryIssueInfo> issues = PocketPagesAdapter.inspectRecoveryIssues(target);
        boolean usedLegacyFallback = false;
        if (issues == null) {
            // Read-only diagnostic fallback ONLY for /ws invcheck when server runs PocketPages < 3.1.2
            issues = inspectPocketPagesNbtReadOnlyFallback(target);
            usedLegacyFallback = true;
        }
        if (issues.isEmpty()) {
            source.sendSuccess(() -> net.minecraft.network.chat.Component.literal(
                    "§a[塑界工坊] 玩家 " + name + " 的分页背包未检测到异常或待恢复物品，跨页统计与蓝图施工正常。"), false);
            return 1;
        }
        long blocking = issues.stream().filter(PocketPagesAdapter.RecoveryIssueInfo::blocking).count();
        long isolated = issues.size() - blocking;
        String suffix = usedLegacyFallback
                ? "（当前 PocketPages 版本低于 3.1.2，请升级至 3.1.2 以自动隔离缺失模组物品）"
                : "（已安全隔离 " + isolated + " 条，待重登恢复 " + blocking + " 条；所有原始 NBT 均完整保留）";
        int total = issues.size();
        source.sendSuccess(() -> net.minecraft.network.chat.Component.literal(
                "§e[塑界工坊] 玩家 " + name + " 检测到 " + total + " 条分页背包异常/待恢复物品 " + suffix), false);
        int limit = Math.min(20, issues.size());
        for (int i = 0; i < limit; i++) {
            PocketPagesAdapter.RecoveryIssueInfo item = issues.get(i);
            String loc = formatSlotLocation(item.page(), item.slot());
            String srcLbl = switch (item.source()) {
                case "unreadableStacks" -> "隔离库";
                case "hidden_slot" -> "隐藏页";
                case "legacy_extra" -> "旧储备";
                default -> item.source();
            };
            String line = (i + 1) + ". [" + srcLbl + "] " + loc
                    + " | ID: " + item.itemId() + " x" + item.count()
                    + " | 原因: " + item.reason()
                    + " | 恢复: " + item.hint();
            source.sendSuccess(() -> net.minecraft.network.chat.Component.literal("§7" + line), false);
        }
        if (issues.size() > limit) {
            int more = issues.size() - limit;
            source.sendSuccess(() -> net.minecraft.network.chat.Component.literal("§8... 还有 " + more + " 条未显示"), false);
        }
        return total;
    }

    private static String formatSlotLocation(int page, int slot) {
        if (page == -1 && slot >= 0 && slot < 9) return "快捷栏第 " + (slot + 1) + " 格";
        if (page >= 0 && slot >= 9) {
            int row = ((slot - 9) / 9) + 1;
            int col = ((slot - 9) % 9) + 1;
            return "第 " + (page + 1) + " 页 第 " + row + " 行 第 " + col + " 格";
        }
        if (page >= 0) return "第 " + (page + 1) + " 页" + (slot >= 0 ? (" 槽位 " + slot) : "");
        return "未知位置";
    }

    private static List<PocketPagesAdapter.RecoveryIssueInfo> inspectPocketPagesNbtReadOnlyFallback(ServerPlayer target) {
        List<PocketPagesAdapter.RecoveryIssueInfo> out = new ArrayList<>();
        CompoundTag root = target.getPersistentData();
        if (!root.contains("PlayerPersisted", net.minecraft.nbt.Tag.TAG_COMPOUND)) return out;
        CompoundTag keep = root.getCompound("PlayerPersisted");
        if (!keep.contains("pocketpages", net.minecraft.nbt.Tag.TAG_COMPOUND)) return out;
        CompoundTag d = keep.getCompound("pocketpages");
        if (d.contains("unreadableStacks", net.minecraft.nbt.Tag.TAG_COMPOUND)) {
            CompoundTag vault = d.getCompound("unreadableStacks");
            for (String key : new java.util.TreeSet<>(vault.getAllKeys())) {
                int page = -1, slot = -1;
                String[] parts = key.split("/");
                if (parts.length >= 2) {
                    try { page = Integer.parseInt(parts[0]); } catch (NumberFormatException ignored) {}
                    try { slot = Integer.parseInt(parts[1]); } catch (NumberFormatException ignored) {}
                }
                CompoundTag raw = vault.getCompound(key);
                String id = raw.getString("id");
                if (id.isEmpty()) id = "<missing id>";
                int cnt = raw.getInt("Count");
                net.minecraft.world.item.ItemStack decoded;
                try {
                    decoded = net.minecraft.world.item.ItemStack.of(raw.copy());
                } catch (RuntimeException ex) {
                    decoded = net.minecraft.world.item.ItemStack.EMPTY;
                }
                boolean valid = !decoded.isEmpty() && decoded.getCount() <= Math.max(1, Math.min(64, decoded.getMaxStackSize()));
                String reason = decoded.isEmpty()
                        ? "缺失模组或物品 ID 未注册"
                        : (valid ? "可恢复的有效物品（待重登拆入冻结页）" : "超出单格堆叠上限");
                String hint = valid
                        ? "重新登录即可自动恢复到末尾冻结页"
                        : "装回对应模组并重登可恢复；升级 PocketPages 3.1.2 可自动隔离不阻断施工";
                out.add(new PocketPagesAdapter.RecoveryIssueInfo("unreadableStacks", page, slot, id, cnt, valid, reason, hint));
            }
        }
        return out;
    }

    @SubscribeEvent
    public void onServerTick(TickEvent.ServerTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;
        LargeEditScheduler.tick(event.getServer());
    }

    @SubscribeEvent
    public void onChunkUnload(net.minecraftforge.event.level.ChunkEvent.Unload event) {
        if (event.getLevel() instanceof ServerLevel level && event.getChunk() != null) {
            net.minecraft.world.level.ChunkPos cp = event.getChunk().getPos();
            LargeEditScheduler.onChunkUnload(level, cp.x, cp.z);
        }
    }

    @SubscribeEvent
    public void onServerStopping(net.minecraftforge.event.server.ServerStoppingEvent event) {
        LargeEditScheduler.onServerStopping(event.getServer());
        ServerPacketGuard.clearAll();
    }

    @SubscribeEvent
    public void onPlayerLogin(PlayerEvent.PlayerLoggedInEvent event) {
        if (event.getEntity() instanceof ServerPlayer sp && sp.getServer() != null) {
            LargeEditJournalStorage journal = LargeEditJournalStorage.get(sp.getServer());
            if (journal == null) return;
            List<LargeEditJournalStorage.JournalEntry> issues = sp.hasPermissions(2)
                    ? journal.getUnreconciledEntries()
                    : journal.getUnreconciledForPlayer(sp.getUUID());
            if (!issues.isEmpty()) {
                sp.displayClientMessage(net.minecraft.network.chat.Component.literal(
                        "§e[塑界工坊] 检测到 " + issues.size()
                                + " 条上次异常停服/回退冲突遗留的分帧记录，请执行 /ws recovery 查看并核对后再继续操作"), false);
            }
        }
    }

    @SubscribeEvent
    public void onDimensionChanged(PlayerEvent.PlayerChangedDimensionEvent event) {
        if (event.getEntity() instanceof ServerPlayer sp) {
            LargeEditScheduler.cleanupPlayer(sp.getUUID(), sp.getServer());
            PENDING_BUCKET_OPS.remove(sp.getUUID());
            ServerSculptEngine.clearDimensionSelection(sp);
        }
    }

    @SubscribeEvent
    public void onPlayerLogout(PlayerEvent.PlayerLoggedOutEvent event) {
        if (event.getEntity() instanceof ServerPlayer sp) {
            LargeEditScheduler.cleanupPlayer(sp.getUUID(), sp.getServer());
            PLAYER_CAPS.remove(sp.getUUID());
            PENDING_BUCKET_OPS.remove(sp.getUUID());
            ServerPacketGuard.cleanup(sp.getUUID());
            ServerSculptEngine.cleanupPlayer(sp.getUUID());
            ServerStandaloneHandler.cleanupPlayer(sp.getUUID());
        }
    }

    /**
     * Runs inside LivingEntity.tick() AFTER Player.tick() resets noPhysics=isSpectator()
     * and BEFORE aiStep()/move() collision handling — fixing NoClip completely!
     */
    @SubscribeEvent
    public void onLivingTick(LivingEvent.LivingTickEvent event) {
        if (!(event.getEntity() instanceof ServerPlayer sp)) return;
        BuilderCapabilities caps = PLAYER_CAPS.get(sp.getUUID());
        if (caps == null) return;
        if (caps.noClip && (sp.isCreative() || sp.isSpectator()) && sp.getAbilities().flying) {
            sp.noPhysics = true;
            sp.setOnGround(false);
        }
    }

    @SubscribeEvent
    public void join(net.minecraftforge.event.entity.EntityJoinLevelEvent e) {
        if (!e.getLevel().isClientSide && e.getEntity() instanceof net.minecraft.world.entity.Display d)
            DisplayCollisionUtil.register(d,DisplayCollisionUtil.snapshot(d));
    }

    @SubscribeEvent
    public void leave(net.minecraftforge.event.entity.EntityLeaveLevelEvent e) {
        if (e.getEntity() instanceof net.minecraft.world.entity.Display d) {
            var index=com.worldsculpt.common.DisplayIndex.of(e.getLevel());
            index.link(d.getId(),null,null);
            index.replace(d.getId(),java.util.List.of());
        }
    }

    @SubscribeEvent
    public void unload(net.minecraftforge.event.level.LevelEvent.Unload e) {
        if (e.getLevel() instanceof net.minecraft.world.level.Level level)
            com.worldsculpt.common.DisplayIndex.unload(level);
    }

    @SubscribeEvent
    public void onStartTracking(net.minecraftforge.event.entity.player.PlayerEvent.StartTracking event) {
        if (!(event.getEntity() instanceof ServerPlayer sp)) return;
        if (event.getTarget() instanceof net.minecraft.world.entity.Display disp) {
            com.worldsculpt.network.SculptNetwork.sendToPlayer(sp, DisplayCollisionUtil.snapshot(disp));
        }
    }

    private record PendingBucketOp(net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> dim,
                                   String itemName, BlockPos posA, BlockState stateA,
                                   @javax.annotation.Nullable BlockPos posB, @javax.annotation.Nullable BlockState stateB) {}

    private static final Map<UUID, List<PendingBucketOp>> PENDING_BUCKET_OPS = new ConcurrentHashMap<>();

    @SubscribeEvent(priority = net.minecraftforge.eventbus.api.EventPriority.LOWEST)
    public void onFillBucket(net.minecraftforge.event.entity.player.FillBucketEvent event) {
        if (event.isCanceled() || IN_SYMMETRY_OP.get()) return;
        if (!(event.getEntity() instanceof ServerPlayer sp) || !sp.isCreative()) return;
        if (!(event.getLevel() instanceof ServerLevel level)) return;
        BuilderCapabilities caps = getCaps(sp);
        if (!caps.vanillaUndo) return;
        if (!(event.getTarget() instanceof net.minecraft.world.phys.BlockHitResult bhr)) return;
        net.minecraft.world.item.ItemStack bucket = event.getEmptyBucket();
        if (bucket.isEmpty()) return;
        net.minecraft.world.item.Item item = bucket.getItem();
        if (!(item instanceof net.minecraft.world.item.BucketItem)
                && !(item instanceof net.minecraft.world.item.SolidBucketItem)) {
            return;
        }
        BlockPos pA = bhr.getBlockPos().immutable();
        BlockPos pB = pA.relative(bhr.getDirection()).immutable();
        BlockState sA = level.isLoaded(pA) ? level.getBlockState(pA) : null;
        BlockState sB = level.isLoaded(pB) ? level.getBlockState(pB) : null;
        if (sA == null && sB == null) return;
        String label = bucket.getHoverName().getString();
        PENDING_BUCKET_OPS.computeIfAbsent(sp.getUUID(), k -> new ArrayList<>())
                .add(new PendingBucketOp(level.dimension(), label, pA, sA, pB, sB));
    }

    @SubscribeEvent
    public void onPlayerTick(TickEvent.PlayerTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;
        if (!(event.player instanceof ServerPlayer sp)) return;

        // Flush any creative vanilla bucket pour/pickup snapshots recorded this tick
        List<PendingBucketOp> bucketOps = PENDING_BUCKET_OPS.remove(sp.getUUID());
        if (bucketOps != null && !bucketOps.isEmpty() && sp.isCreative()) {
            ServerLevel level = sp.serverLevel();
            for (PendingBucketOp op : bucketOps) {
                if (!level.dimension().equals(op.dim())) continue;
                List<SculptHistory.BlockChange> changes = new ArrayList<>(2);
                if (op.stateA() != null && level.isLoaded(op.posA())) {
                    BlockState nowA = level.getBlockState(op.posA());
                    if (!nowA.equals(op.stateA())) {
                        changes.add(new SculptHistory.BlockChange(op.posA(), op.stateA(), null, nowA, null));
                    }
                }
                if (op.posB() != null && op.stateB() != null && level.isLoaded(op.posB())) {
                    BlockState nowB = level.getBlockState(op.posB());
                    if (!nowB.equals(op.stateB())) {
                        changes.add(new SculptHistory.BlockChange(op.posB(), op.stateB(), null, nowB, null));
                    }
                }
                if (!changes.isEmpty()) {
                    SculptHistory.pushManualChanges(sp, level, "原版桶操作: " + op.itemName(), changes);
                }
            }
        }

        BuilderCapabilities caps = PLAYER_CAPS.get(sp.getUUID());
        if (caps == null) return;

        // Keep noPhysics active between ticks so ServerGamePacketListenerImpl.handleMovePlayer won't rubberband!
        boolean shouldNoClip = caps.noClip && (sp.isCreative() || sp.isSpectator()) && sp.getAbilities().flying;
        if (shouldNoClip) {
            sp.noPhysics = true;
            sp.setOnGround(false);
        } else if (!sp.isSpectator() && sp.noPhysics) {
            sp.noPhysics = false;
        }

        // 2. Flight Speed multiplier (0.5x .. 4.0x)
        if (sp.isCreative() || sp.isSpectator()) {
            float targetSpeed = 0.05f * caps.flightSpeedMult;
            if (Math.abs(sp.getAbilities().getFlyingSpeed() - targetSpeed) > 0.001f) {
                sp.getAbilities().setFlyingSpeed(targetSpeed);
                sp.onUpdateAbilities();
            }
        }

        // 3. Infinite Reach (无限手长) via ForgeMod.BLOCK_REACH attribute
        AttributeInstance reachAttr = sp.getAttribute(ForgeMod.BLOCK_REACH.get());
        if (reachAttr != null) {
            AttributeModifier existing = reachAttr.getModifier(REACH_MODIFIER_UUID);
            if (caps.infiniteReach && hasBuilderPermission(sp)) {
                double bonus = Math.max(4.0, caps.reachDistance - 4.5);
                if (existing == null || Math.abs(existing.getAmount() - bonus) > 0.1) {
                    reachAttr.removeModifier(REACH_MODIFIER_UUID);
                    reachAttr.addTransientModifier(new AttributeModifier(
                            REACH_MODIFIER_UUID, "WorldSculpt Infinite Reach", bonus, AttributeModifier.Operation.ADDITION));
                }
            } else if (existing != null) {
                reachAttr.removeModifier(REACH_MODIFIER_UUID);
            }
        }
    }

    @SubscribeEvent(priority = net.minecraftforge.eventbus.api.EventPriority.LOWEST)
    public void onBlockPlace(BlockEvent.EntityPlaceEvent event) {
        if (event.isCanceled() || IN_SYMMETRY_OP.get()) return;
        if (!(event.getEntity() instanceof ServerPlayer sp)) return;
        if (!(event.getLevel() instanceof ServerLevel level)) return;

        BuilderCapabilities caps = getCaps(sp);
        if (!hasBuilderPermission(sp)) return;

        BlockPos placedPos = event.getPos();
        BlockState placedState = event.getPlacedBlock();
        int flags = caps.noUpdates ? (Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE) : Block.UPDATE_ALL;

        if (caps.symmetryEnabled) {
            List<BuilderCapabilities.SymmetryTarget> targets = caps.computeSymmetryTargets(placedPos);
            if (!targets.isEmpty()) {
                IN_SYMMETRY_OP.set(true);
                try {
                    List<SculptHistory.BlockChange> changes = new ArrayList<>();
                    changes.add(new SculptHistory.BlockChange(
                            placedPos, event.getBlockSnapshot().getReplacedBlock(), null, placedState,
                            placedState.hasBlockEntity() ? SculptHistory.captureBlockEntityNbt(level, placedPos) : null));
                    for (BuilderCapabilities.SymmetryTarget t : targets) {
                        if (!level.isInWorldBounds(t.pos())) continue;
                        BlockState symState = TransformUtil.transformBlockState(placedState, t.rotYSteps(), t.flipX(), t.flipZ(), t.flipY());
                        SculptHistory.setManualBlock(level, t.pos(), symState, flags, changes);
                    }
                    SculptHistory.pushManualChanges(sp, level, "对称放置 (" + changes.size() + " 格)", changes);
                } finally {
                    IN_SYMMETRY_OP.set(false);
                }
                return;
            }
        }

        // Creative Vanilla Undo (enabled by default; shared timeline with mod Undo/Redo & mouse side buttons!)
        if (sp.isCreative() && caps.vanillaUndo) {
            List<SculptHistory.BlockChange> changes = new ArrayList<>();
            if (event instanceof BlockEvent.EntityMultiPlaceEvent multi) {
                for (net.minecraftforge.common.util.BlockSnapshot snap : multi.getReplacedBlockSnapshots()) {
                    BlockPos bp = snap.getPos().immutable();
                    BlockState oldSt = snap.getReplacedBlock();
                    BlockState newSt = level.getBlockState(bp);
                    if (oldSt.equals(newSt)) continue;
                    CompoundTag newBe = newSt.hasBlockEntity() ? SculptHistory.captureBlockEntityNbt(level, bp) : null;
                    changes.add(new SculptHistory.BlockChange(bp, oldSt, null, newSt, newBe));
                }
            } else {
                BlockState oldSt = event.getBlockSnapshot().getReplacedBlock();
                if (!oldSt.equals(placedState)) {
                    CompoundTag newBe = placedState.hasBlockEntity() ? SculptHistory.captureBlockEntityNbt(level, placedPos) : null;
                    changes.add(new SculptHistory.BlockChange(placedPos, oldSt, null, placedState, newBe));
                }
            }
            if (!changes.isEmpty()) {
                String name = placedState.getBlock().getName().getString();
                String label = "原版放置: " + name + (changes.size() > 1 ? (" (" + changes.size() + " 格)") : "");
                SculptHistory.pushManualChanges(sp, level, label, changes);
            }
        }
    }

    @SubscribeEvent(priority = net.minecraftforge.eventbus.api.EventPriority.LOWEST)
    public void onBlockBreak(BlockEvent.BreakEvent event) {
        if (event.isCanceled() || IN_SYMMETRY_OP.get()) return;
        if (!(event.getPlayer() instanceof ServerPlayer sp)) return;
        if (!(event.getLevel() instanceof ServerLevel level)) return;

        // Anti-dupe safeguard for unpaid Blueprint Projection Loan blocks (works for ALL players including Survival!):
        // Cancel only outstanding units. A previously paid portion may be returned.
        BlockPos brokenPos = event.getPos();
        if (level.getServer() != null) {
            ProjectionLoanStorage loans = ProjectionLoanStorage.get(level.getServer());
            var marker=loans.lookup(level.dimension(),brokenPos);
            if (marker!=null && !com.worldsculpt.common.BlockItemResolver.matchesLedgerKey(
                    event.getState().getBlock(), marker.blockId())) return;
            if (marker!=null && marker.partner()!=null &&
                    (!level.isLoaded(marker.primary()) || !level.isLoaded(marker.partner())
                     || !level.mayInteract(sp,marker.primary()) || !level.mayInteract(sp,marker.partner()))) {
                event.setCanceled(true);
                return;
            }
            if (marker != null) {
                event.setCanceled(true);
                if (!level.mayInteract(sp, brokenPos)) return;
                var other = marker.partner() == null ? null :
                        (brokenPos.equals(marker.primary()) ? marker.partner() : marker.primary());
                if (event.getState().hasBlockEntity() || level.getBlockEntity(brokenPos) != null
                        || other != null && level.getBlockState(other).hasBlockEntity()) {
                    ServerEvents.syncPlayerState(sp, "请先还清该方块的贷款再拆除，以保护容器和方块数据", true);
                    return;
                }
                int flags = Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE;
                var previous = other == null ? null : level.getBlockState(other);
                if (other != null && (!previous.is(event.getState().getBlock())
                        || !level.setBlock(other, Blocks.AIR.defaultBlockState(), flags))) return;
                if (!level.setBlock(brokenPos, Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL)
                        || !level.getBlockState(brokenPos).isAir()) {
                    if (other != null) level.setBlock(other, previous, flags);
                    return;
                }
                var unpaid = loans.consumeUnpaidOnBreak(level.dimension(), brokenPos);
                if (unpaid == null) return;
                if (unpaid.paid()>0) {
                    var refundItem=com.worldsculpt.common.BlockItemResolver.resolveItemFromKey(unpaid.blockId());
                    if (refundItem != net.minecraft.world.item.Items.AIR) {
                        Block.popResource(level,brokenPos,new net.minecraft.world.item.ItemStack(refundItem,unpaid.paid()));
                    }
                }
                ServerPlayer ownerPlayer = level.getServer().getPlayerList().getPlayer(unpaid.owner());
                if (ownerPlayer != null) {
                    ServerSculptEngine.syncLoanState(ownerPlayer, loans);
                    if (ownerPlayer == sp) {
                        ServerEvents.syncPlayerState(sp, "已拆除未还清的贷款方块：退回已付部分，核销 "+unpaid.units()+" 件欠款（剩余 " + loans.getTotalDebt(sp.getUUID()) + "）", false);
                    }
                }
                return;
            }
        }

        BuilderCapabilities caps = getCaps(sp);
        if (!hasBuilderPermission(sp)) return;

        int flags = caps.noUpdates ? (Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE) : Block.UPDATE_ALL;
        BlockState air = Blocks.AIR.defaultBlockState();

        if (caps.noUpdates && !event.isCanceled()) {
            event.setCanceled(true);
            List<SculptHistory.BlockChange> changes = new ArrayList<>();
            BlockState oldMain = level.getBlockState(brokenPos);
            CompoundTag oldMainBe = oldMain.hasBlockEntity() ? SculptHistory.captureBlockEntityNbt(level, brokenPos) : null;
            SculptHistory.setBlockRaw(level, brokenPos, air, null, flags);
            changes.add(new SculptHistory.BlockChange(brokenPos, oldMain, oldMainBe, air, null));
            if (caps.symmetryEnabled) {
                for (BuilderCapabilities.SymmetryTarget t : caps.computeSymmetryTargets(brokenPos)) {
                    if (!level.isInWorldBounds(t.pos())) continue;
                    BlockState prev = level.getBlockState(t.pos());
                    CompoundTag prevBe = prev.hasBlockEntity() ? SculptHistory.captureBlockEntityNbt(level, t.pos()) : null;
                    SculptHistory.setBlockRaw(level, t.pos(), air, null, flags);
                    changes.add(new SculptHistory.BlockChange(t.pos(), prev, prevBe, air, null));
                }
            }
            SculptHistory.pushManualChanges(sp, level, "无更新破坏 (" + changes.size() + " 格)", changes);
            return;
        }

        if (caps.symmetryEnabled) {
            List<BuilderCapabilities.SymmetryTarget> targets = caps.computeSymmetryTargets(brokenPos);
            if (!targets.isEmpty()) {
                IN_SYMMETRY_OP.set(true);
                try {
                    List<SculptHistory.BlockChange> changes = new ArrayList<>();
                    CompoundTag oldMainBe = event.getState().hasBlockEntity()
                            ? SculptHistory.captureBlockEntityNbt(level, brokenPos) : null;
                    changes.add(new SculptHistory.BlockChange(brokenPos, event.getState(), oldMainBe, air, null));
                    for (BuilderCapabilities.SymmetryTarget t : targets) {
                        if (!level.isInWorldBounds(t.pos())) continue;
                        BlockState prev = level.getBlockState(t.pos());
                        CompoundTag prevBe = prev.hasBlockEntity() ? SculptHistory.captureBlockEntityNbt(level, t.pos()) : null;
                        SculptHistory.setBlockRaw(level, t.pos(), air, null, flags);
                        changes.add(new SculptHistory.BlockChange(t.pos(), prev, prevBe, air, null));
                    }
                    SculptHistory.pushManualChanges(sp, level, "对称破坏 (" + changes.size() + " 格)", changes);
                } finally {
                    IN_SYMMETRY_OP.set(false);
                }
                return;
            }
        }

        // Creative Vanilla Undo: capture full BlockState + BlockEntity NBT (and double-block partner half) before break!
        if (sp.isCreative() && caps.vanillaUndo) {
            BlockState oldMain = event.getState();
            if (!oldMain.isAir()) {
                List<SculptHistory.BlockChange> changes = new ArrayList<>(2);
                CompoundTag oldMainBe = oldMain.hasBlockEntity()
                        ? SculptHistory.captureBlockEntityNbt(level, brokenPos) : null;
                changes.add(new SculptHistory.BlockChange(brokenPos, oldMain, oldMainBe, air, null));

                BlockPos partner = findDoubleBlockPartner(brokenPos, oldMain);
                if (partner != null && level.isLoaded(partner)) {
                    BlockState pState = level.getBlockState(partner);
                    if (pState.is(oldMain.getBlock())) {
                        CompoundTag pBe = pState.hasBlockEntity()
                                ? SculptHistory.captureBlockEntityNbt(level, partner) : null;
                        changes.add(new SculptHistory.BlockChange(partner, pState, pBe, air, null));
                    }
                }
                String label = "原版破坏: " + oldMain.getBlock().getName().getString();
                SculptHistory.pushManualChanges(sp, level, label, changes);
            }
        }
    }

    @SubscribeEvent(priority = net.minecraftforge.eventbus.api.EventPriority.LOWEST)
    public void onBlockToolModify(BlockEvent.BlockToolModificationEvent event) {
        if (event.isCanceled() || event.isSimulated() || IN_SYMMETRY_OP.get()) return;
        if (!(event.getPlayer() instanceof ServerPlayer sp)) return;
        if (!sp.isCreative() || !hasBuilderPermission(sp)) return;
        BuilderCapabilities caps = getCaps(sp);
        if (!caps.vanillaUndo) return;
        if (!(event.getLevel() instanceof ServerLevel level)) return;

        BlockState oldState = event.getState();
        BlockState newState = event.getFinalState();
        if (oldState == null || newState == null || oldState.equals(newState)) return;

        BlockPos pos = event.getPos().immutable();
        CompoundTag oldBe = oldState.hasBlockEntity() ? SculptHistory.captureBlockEntityNbt(level, pos) : null;
        String label = "原版工具修改: " + oldState.getBlock().getName().getString();
        SculptHistory.pushManualChanges(sp, level, label,
                List.of(new SculptHistory.BlockChange(pos, oldState, oldBe, newState, oldBe)));
    }

    @javax.annotation.Nullable
    private static BlockPos findDoubleBlockPartner(BlockPos pos, BlockState state) {
        if (state.hasProperty(net.minecraft.world.level.block.state.properties.BlockStateProperties.DOUBLE_BLOCK_HALF)) {
            var half = state.getValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.DOUBLE_BLOCK_HALF);
            return half == net.minecraft.world.level.block.state.properties.DoubleBlockHalf.LOWER ? pos.above() : pos.below();
        }
        if (state.getBlock() instanceof net.minecraft.world.level.block.BedBlock
                && state.hasProperty(net.minecraft.world.level.block.BedBlock.PART)
                && state.hasProperty(net.minecraft.world.level.block.BedBlock.FACING)) {
            var dir = state.getValue(net.minecraft.world.level.block.BedBlock.FACING);
            var part = state.getValue(net.minecraft.world.level.block.BedBlock.PART);
            return part == net.minecraft.world.level.block.state.properties.BedPart.FOOT
                    ? pos.relative(dir) : pos.relative(dir.getOpposite());
        }
        return null;
    }
}
