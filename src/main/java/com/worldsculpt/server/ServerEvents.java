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
    private static final Map<UUID, List<String>> PLAYER_HISTORY = new ConcurrentHashMap<>();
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

    public static void recordHistory(ServerPlayer player, String entry) {
        List<String> list = PLAYER_HISTORY.computeIfAbsent(player.getUUID(), id -> new ArrayList<>());
        synchronized (list) {
            list.add(0, entry);
            while (list.size() > 24) list.remove(list.size() - 1);
        }
    }

    public static List<String> getHistory(ServerPlayer player) {
        List<String> list = PLAYER_HISTORY.get(player.getUUID());
        if (list == null) return List.of();
        synchronized (list) {
            return new ArrayList<>(list);
        }
    }

    public static boolean hasBuilderPermission(ServerPlayer player) {
        return player.hasPermissions(2) || player.isCreative();
    }

    public static void syncPlayerState(ServerPlayer player, String statusMsg, boolean isError) {
        ServerSculptEngine.syncState(player, statusMsg, isError);
    }

    public static void handlePacket(ServerPlayer player, C2SActionPacket pkt) {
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
    public void onServerTick(TickEvent.ServerTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;
        LargeEditScheduler.tick(event.getServer());
    }

    @SubscribeEvent
    public void onPlayerLogout(PlayerEvent.PlayerLoggedOutEvent event) {
        if (event.getEntity() instanceof ServerPlayer sp) {
            LargeEditScheduler.cleanupPlayer(sp.getUUID(), sp.getServer());
            PLAYER_CAPS.remove(sp.getUUID());
            PLAYER_HISTORY.remove(sp.getUUID());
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

    @SubscribeEvent
    public void onPlayerTick(TickEvent.PlayerTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;
        if (!(event.player instanceof ServerPlayer sp)) return;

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

    @SubscribeEvent
    public void onBlockPlace(BlockEvent.EntityPlaceEvent event) {
        if (IN_SYMMETRY_OP.get()) return;
        if (!(event.getEntity() instanceof ServerPlayer sp)) return;
        if (!(event.getLevel() instanceof ServerLevel level)) return;

        BuilderCapabilities caps = PLAYER_CAPS.get(sp.getUUID());
        if (caps == null || !hasBuilderPermission(sp)) return;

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
                            placedPos, event.getBlockSnapshot().getReplacedBlock(), null, placedState, null));
                    for (BuilderCapabilities.SymmetryTarget t : targets) {
                        if (!level.isInWorldBounds(t.pos())) continue;
                        BlockState prev = level.getBlockState(t.pos());
                        CompoundTag prevBe = prev.hasBlockEntity() ? SculptHistory.captureBlockEntityNbt(level, t.pos()) : null;
                        BlockState symState = TransformUtil.transformBlockState(placedState, t.rotYSteps(), t.flipX(), t.flipZ(), t.flipY());
                        SculptHistory.setBlockRaw(level, t.pos(), symState, null, flags);
                        changes.add(new SculptHistory.BlockChange(t.pos(), prev, prevBe, symState, null));
                    }
                    SculptHistory.pushManualChanges(sp, level, "对称放置 (" + changes.size() + " 格)", changes);
                } finally {
                    IN_SYMMETRY_OP.set(false);
                }
            }
        }
    }

    @SubscribeEvent
    public void onBlockBreak(BlockEvent.BreakEvent event) {
        if (IN_SYMMETRY_OP.get()) return;
        if (!(event.getPlayer() instanceof ServerPlayer sp)) return;
        if (!(event.getLevel() instanceof ServerLevel level)) return;

        // Anti-dupe safeguard for unpaid Blueprint Projection Loan blocks (works for ALL players including Survival!):
        // Cancel only outstanding units. A previously paid portion may be returned.
        BlockPos brokenPos = event.getPos();
        if (level.getServer() != null) {
            ProjectionLoanStorage loans = ProjectionLoanStorage.get(level.getServer());
            var marker=loans.lookup(level.dimension(),brokenPos);
            if (marker!=null && !marker.blockId().equals(net.minecraft.core.registries.BuiltInRegistries.BLOCK
                    .getKey(event.getState().getBlock()).toString())) return;
            if (marker!=null && marker.partner()!=null &&
                    (!level.isLoaded(marker.primary()) || !level.isLoaded(marker.partner())
                     || !level.mayInteract(sp,marker.primary()) || !level.mayInteract(sp,marker.partner()))) {
                event.setCanceled(true);
                return;
            }
            ProjectionLoanStorage.LoanedBlock unpaid = loans.consumeUnpaidOnBreak(level.dimension(), brokenPos);
            if (unpaid != null) {
                event.setCanceled(true);
                if (unpaid.partner()!=null) {
                    var other=brokenPos.equals(unpaid.primary())?unpaid.partner():unpaid.primary();
                    if (level.getBlockState(other).is(event.getState().getBlock()))
                        SculptHistory.setBlockRaw(level,other,Blocks.AIR.defaultBlockState(),null,Block.UPDATE_CLIENTS|Block.UPDATE_KNOWN_SHAPE);
                }
                SculptHistory.setBlockRaw(level, brokenPos, Blocks.AIR.defaultBlockState(), null, Block.UPDATE_ALL);
                if (unpaid.paid()>0) {
                    var block=net.minecraft.core.registries.BuiltInRegistries.BLOCK.get(new net.minecraft.resources.ResourceLocation(unpaid.blockId()));
                    Block.popResource(level,brokenPos,new net.minecraft.world.item.ItemStack(block,unpaid.paid()));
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

        BuilderCapabilities caps = PLAYER_CAPS.get(sp.getUUID());
        if (caps == null || !hasBuilderPermission(sp)) return;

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
            }
        }
    }
}
