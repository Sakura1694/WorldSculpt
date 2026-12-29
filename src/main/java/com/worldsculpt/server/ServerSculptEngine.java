package com.worldsculpt.server;

import com.worldsculpt.WorldSculptMod;
import com.worldsculpt.common.BuilderCapabilities;
import com.worldsculpt.common.DeformUtil;
import com.worldsculpt.common.ExtrudeUtil;
import com.worldsculpt.common.GeometryParams;
import com.worldsculpt.common.NatureGenUtil;
import com.worldsculpt.common.ShatterUtil;
import com.worldsculpt.common.SplineUtil;
import com.worldsculpt.common.TransformUtil;
import com.worldsculpt.network.C2SActionPacket;
import com.worldsculpt.network.S2CLoanStatePacket;
import com.worldsculpt.network.S2CMaterialStockPacket;
import com.worldsculpt.network.S2CPreviewDataPacket;
import com.worldsculpt.network.S2CProjectionSyncPacket;
import com.worldsculpt.network.S2CSelectionAttrsPacket;
import com.worldsculpt.network.S2CSelectionScanPacket;
import com.worldsculpt.network.S2CSharedProjectionPacket;
import com.worldsculpt.network.S2CSyncStatePacket;
import com.worldsculpt.network.SculptNetwork;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.ChunkStatus;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.blending.Blender;
import net.minecraftforge.registries.ForgeRegistries;

import javax.annotation.Nullable;
import java.io.File;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Queue;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;

/**
 * 100% pure native Forge 1.20.1 building & sculpting engine (zero external mod dependencies).
 */
public final class ServerSculptEngine {
    private static final long SCAN_EXACT_LIMIT = 500_000L;
    private static final int MAX_REGEN_CHUNKS = 64;

    public static final class PlayerSession {
        public final SculptRegion region = new SculptRegion();
        @Nullable public SculptClipboard clipboard = null;
        public String clipboardName = "剪贴板";
        public int projectionId=-1;
        public String projectionName = "";
        private UUID sharedBy;
        private int shareId;
        private long sharedUntil;
        private void invite(ServerPlayer owner, int id) {
            sharedBy = owner.getUUID();
            shareId = id;
            sharedUntil = owner.serverLevel().getGameTime() + 20 * 300;
        }
        @Nullable public SculptClipboard projectionSource;
        @Nullable public SculptRegion pendingMoveSource = null;
        @Nullable public net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> moveDimension;
    }

    private static final Map<UUID, PlayerSession> SESSIONS = new ConcurrentHashMap<>();

    private ServerSculptEngine() {}

    public static PlayerSession getSession(ServerPlayer player) {
        return SESSIONS.computeIfAbsent(player.getUUID(), id -> new PlayerSession());
    }

    static void clearDimensionSelection(ServerPlayer player) {
        PlayerSession session = SESSIONS.get(player.getUUID());
        if (session == null) return;
        session.region.clear();
        session.pendingMoveSource = null;
        session.moveDimension = null;
        sendMagicPreview(player, session.region);
        syncState(player, "", false);
    }

    public static void cleanupPlayer(UUID id) {
        SESSIONS.remove(id);
        SculptHistory.cleanupPlayer(id);
    }

    public static boolean hasPermission(ServerPlayer player) {
        return player.hasPermissions(2) || player.isCreative();
    }

    public static void syncState(ServerPlayer player, String statusMsg, boolean isError) {
        try {
            PlayerSession session = getSession(player);
            SculptRegion reg = session.region;
            boolean perm = hasPermission(player);
            boolean hasSel = reg.isDefined();
            BlockPos pos1 = reg.getPos1();
            BlockPos pos2 = reg.getPos2();
            BlockPos min = reg.getMin();
            BlockPos max = reg.getMax();
            long volume = hasSel ? reg.getVolume() : 0L;
            List<BlockPos> extraPoints = reg.getExtraPoints();

            BuilderCapabilities caps = ServerEvents.getCaps(player);
            CompoundTag capsTag = caps.toTag();
            if (session.clipboard != null && session.clipboard.hasMissingBlocks()) {
                ListTag missList = new ListTag();
                for (String row : session.clipboard.buildMissingSummaryList()) {
                    missList.add(net.minecraft.nbt.StringTag.valueOf(row));
                }
                capsTag.put("wsMissingBlocks", missList);
            }
            SculptNetwork.sendToPlayer(player, new S2CSyncStatePacket(
                    true, perm, reg.getShape(), reg.getMagicMode(),
                    reg.getMagicSelectType(), reg.getMagicGap(), reg.getMagicRangeXZ(), reg.getMagicRangeY(),
                    reg.canUndoPoint(),
                    hasSel, pos1, pos2, min, max, volume,
                    extraPoints, SchemCodec.listSchematics(), ServerEvents.getHistory(player),
                    capsTag, statusMsg, isError
            ));
        } catch (Throwable t) {
            WorldSculptMod.LOGGER.error("Failed to sync WorldSculpt state", t);
            SculptNetwork.sendToPlayer(player, new S2CSyncStatePacket(
                    true, hasPermission(player), 0, 0, 0, 1, 8, 4, false, false, null, null, null, null, 0L,
                    List.of(), SchemCodec.listSchematics(), ServerEvents.getHistory(player),
                    ServerEvents.getCaps(player).toTag(), "同步状态失败: " + t.getMessage(), true
            ));
        }
    }

    private static void sendMagicPreview(ServerPlayer player, SculptRegion region) {
        SculptNetwork.sendToPlayer(player, region.buildMagicPreviewPacket());
    }

    public static void handleAction(ServerPlayer player, C2SActionPacket pkt) {
        if (pkt.action == C2SActionPacket.ActionType.REQUEST_SYNC
                || pkt.action == C2SActionPacket.ActionType.SCHEM_LIST) {
            syncState(player, "", false);
            if (player.getServer() != null) {
                syncLoanState(player, ProjectionLoanStorage.get(player.getServer()));
            }
            return;
        }
        if (pkt.action==C2SActionPacket.ActionType.PROJECTION_FILL_LAYER &&
                (!player.isCreative() || pkt.data.getBoolean("survival") || pkt.data.getBoolean("autoStock"))) {
            if (pkt.data.getBoolean("autoStock")) {
                SurvivalAutoStocking.start(player,getSession(player),pkt.data);
            } else {
                SurvivalProjectionFill.start(player,getSession(player),pkt.data);
            }
            return;
        }
        // Survival players can safely use Blueprint Projections and Projection Loans (with anti-dupe ledger)!
        if (pkt.action == C2SActionPacket.ActionType.REQUEST_PROJECTION
                || pkt.action == C2SActionPacket.ActionType.PROJECTION_LOAN_PLACE
                || pkt.action == C2SActionPacket.ActionType.PROJECTION_LOAN_SYNC
                || pkt.action == C2SActionPacket.ActionType.PROJECTION_LOAN_REPAY
                || pkt.action == C2SActionPacket.ActionType.PROJECTION_LOAN_SET_LIMIT
                || pkt.action == C2SActionPacket.ActionType.PROJECTION_LOAN_RECONCILE
                || pkt.action == C2SActionPacket.ActionType.PROJECTION_COUNT_STOCK
                || pkt.action == C2SActionPacket.ActionType.PROJECTION_SHARE) {
            try {
                switch (pkt.action) {
                    case REQUEST_PROJECTION -> handleRequestProjection(player, getSession(player), pkt.data);
                    case PROJECTION_LOAN_PLACE -> handleProjectionLoanPlace(player, player.serverLevel(), pkt.data);
                    case PROJECTION_LOAN_SYNC -> {
                        if (player.getServer() != null) {
                            syncLoanState(player, ProjectionLoanStorage.get(player.getServer()));
                        }
                    }
                    case PROJECTION_LOAN_REPAY -> handleProjectionLoanRepay(player, pkt.data);
                    case PROJECTION_LOAN_SET_LIMIT -> handleProjectionLoanSetLimit(player, pkt.data);
                    case PROJECTION_LOAN_RECONCILE -> handleProjectionLoanReconcile(player, pkt.data);
                    case PROJECTION_COUNT_STOCK -> handleProjectionCountStock(player, pkt.data);
                    case PROJECTION_SHARE -> handleProjectionShare(player, player.serverLevel(), pkt.data);
                    default -> {}
                }
            } catch (Throwable t) {
                WorldSculptMod.LOGGER.error("Projection/Loan error: " + pkt.action, t);
                syncState(player, "操作失败: " + (t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName()), true);
            }
            return;
        }
        // Read-only selection, measurement, bounds adjustment, and material scanning never mutate the world -> safe for survival!
        if (pkt.action == C2SActionPacket.ActionType.SET_SELECTION_SHAPE
                || pkt.action == C2SActionPacket.ActionType.SELECT_POINT
                || pkt.action == C2SActionPacket.ActionType.SELECT_UNDO_POINT
                || pkt.action == C2SActionPacket.ActionType.SET_MAGIC_MODE
                || pkt.action == C2SActionPacket.ActionType.DESELECT
                || pkt.action == C2SActionPacket.ActionType.EXPAND
                || pkt.action == C2SActionPacket.ActionType.CONTRACT
                || pkt.action == C2SActionPacket.ActionType.SHIFT
                || pkt.action == C2SActionPacket.ActionType.SCAN_SELECTION) {
            try {
                ServerLevel level = player.serverLevel();
                PlayerSession session = getSession(player);
                CompoundTag d = pkt.data;
                switch (pkt.action) {
                    case SET_SELECTION_SHAPE -> handleSetSelectionShape(player, session, d.getInt("shape"));
                    case SET_MAGIC_MODE -> {
                        if (d.contains("magicMode")) session.region.setMagicMode(d.getInt("magicMode"));
                        if (d.contains("magicSelectType")) session.region.setMagicSelectType(d.getInt("magicSelectType"));
                        if (d.contains("magicGap")) session.region.setMagicGap(d.getInt("magicGap"));
                        if (d.contains("magicRangeXZ")) session.region.setMagicRangeXZ(d.getInt("magicRangeXZ"));
                        if (d.contains("magicRangeY")) session.region.setMagicRangeY(d.getInt("magicRangeY"));
                        String toast = d.getString("toast");
                        if (toast.isEmpty()) toast = "选区条件已更新";
                        syncState(player, toast, false);
                    }
                    case SELECT_POINT -> handleSelectPoint(player, level, session, d);
                    case SELECT_UNDO_POINT -> {
                        if (session.region.undoLastPoint()) {
                            if (session.region.getShape() == SculptRegion.SHAPE_MAGIC) sendMagicPreview(player, session.region);
                            syncState(player, "已撤回上一个选点", false);
                        } else {
                            syncState(player, "没有可撤回的选点", true);
                        }
                    }
                    case DESELECT -> {
                        session.region.clear();
                        session.pendingMoveSource = null;
                        sendMagicPreview(player, session.region);
                        syncState(player, "已取消选区", false);
                    }
                    case EXPAND -> handleAdjustRegion(player, session, d.getInt("dir"), d.getInt("amt"), 0);
                    case CONTRACT -> handleAdjustRegion(player, session, d.getInt("dir"), d.getInt("amt"), 1);
                    case SHIFT -> handleAdjustRegion(player, session, d.getInt("dir"), d.getInt("amt"), 2);
                    case SCAN_SELECTION -> handleScanSelection(player, level, session);
                    default -> {}
                }
            } catch (Throwable t) {
                syncState(player, "选区操作失败: " + (t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName()), true);
            }
            return;
        }
        if (!hasPermission(player)) {
            syncState(player, "需要创造模式或 OP 权限才能执行世界修改（生存模式可使用蓝图投影、只读选区测距与外观属性微调）", true);
            return;
        }

        try {
            ServerLevel level = player.serverLevel();
            PlayerSession session = getSession(player);
            CompoundTag d = pkt.data;

            switch (pkt.action) {
                case SET_SELECTION_SHAPE -> handleSetSelectionShape(player, session, d.getInt("shape"));
                case SET_MAGIC_MODE -> {
                    if (d.contains("magicMode")) session.region.setMagicMode(d.getInt("magicMode"));
                    if (d.contains("magicSelectType")) session.region.setMagicSelectType(d.getInt("magicSelectType"));
                    if (d.contains("magicGap")) session.region.setMagicGap(d.getInt("magicGap"));
                    if (d.contains("magicRangeXZ")) session.region.setMagicRangeXZ(d.getInt("magicRangeXZ"));
                    if (d.contains("magicRangeY")) session.region.setMagicRangeY(d.getInt("magicRangeY"));
                    String toast = d.getString("toast");
                    if (toast.isEmpty()) {
                        String[] mNames = {"单材质", "全非空", "混色白名单"};
                        String typeName = session.region.getMagicSelectType() == SculptRegion.MAGIC_SELECT_RANGE
                                ? ("范围 XZ±" + session.region.getMagicRangeXZ() + " Y±" + session.region.getMagicRangeY())
                                : ("连通[" + new String[]{"仅面邻", "含斜连", "隔1格", "隔2格"}[session.region.getMagicGap()] + "]");
                        toast = "魔棒已更新: " + typeName + " / " + mNames[session.region.getMagicMode()];
                    }
                    syncState(player, toast, false);
                }
                case SELECT_POINT -> handleSelectPoint(player, level, session, d);
                case SELECT_UNDO_POINT -> {
                    if (session.region.undoLastPoint()) {
                        if (session.region.getShape() == SculptRegion.SHAPE_MAGIC) {
                            sendMagicPreview(player, session.region);
                        }
                        syncState(player, "已撤回上一个选点", false);
                    } else {
                        syncState(player, "没有可撤回的选点", true);
                    }
                }
                case DESELECT -> {
                    session.region.clear();
                    session.pendingMoveSource = null;
                    sendMagicPreview(player, session.region);
                    syncState(player, "已取消选区", false);
                }
                case SCAN_SELECTION -> handleScanSelection(player, level, session);
                case SCAN_SELECTION_ATTRS -> {
                    try {
                        handleScanSelectionAttrs(player, level, session);
                    } catch (RuntimeException ex) {
                        SculptNetwork.sendToPlayer(player, new S2CSelectionAttrsPacket(List.of()));
                        throw ex;
                    }
                }
                case BATCH_EDIT_BLOCK_STATE -> handleBatchEditBlockState(player, level, session, d);
                case REQUEST_SEL_SNAPSHOT -> handleSelectionSnapshot(player, level, session);
                case FILL -> handleFill(player, level, session, d.getString("pattern"));
                case REPLACE -> handleReplace(player, level, session, d.getString("from"), d.getString("to"),
                        !d.contains("preserveStates") || d.getBoolean("preserveStates"));
                case WALLS -> handleWallsOrFaces(player, level, session, d.getString("pattern"), false);
                case FACES -> handleWallsOrFaces(player, level, session, d.getString("pattern"), true);
                case FRAME -> handleFrame(player, level, session, d.getString("pattern"));
                case CLEAR -> handleClear(player, level, session);
                case STACK -> handleStack(player, level, session, d.getInt("dir"), d.getInt("count"));
                case SMOOTH -> handleSmoothRegion(player, level, session, Math.max(1, Math.min(20, d.getInt("iter"))));
                case REGEN -> handleRegen(player, level, session);
                case EXPAND -> handleAdjustRegion(player, session, d.getInt("dir"), d.getInt("amt"), 0);
                case CONTRACT -> handleAdjustRegion(player, session, d.getInt("dir"), d.getInt("amt"), 1);
                case SHIFT -> handleAdjustRegion(player, session, d.getInt("dir"), d.getInt("amt"), 2);
                case SET_BIOME -> handleSetBiome(player, level, session, d.getString("biome"));
                case UNDO -> handleUndoRedo(player, true);
                case REDO -> handleUndoRedo(player, false);
                case COPY -> handleCopy(player, level, session, false);
                case PREPARE_MOVE -> handleCopy(player, level, session, true);
                case PASTE -> handlePaste(player, level, session, d);
                case SCHEM_SAVE -> handleSchemSave(player, level, session, d.getString("name"));
                case SCHEM_LOAD -> handleSchemLoad(player, session, d.getString("name"));
                case SCHEM_DELETE -> handleSchemDelete(player, d.getString("name"));
                case SCHEM_RANDOM_STAMP -> handleSchemRandomStamp(player, level, d);
                case PROJECTION_FILL_LAYER -> handleProjectionFillLayer(player, level, session, d);
                case GEOMETRY_APPLY -> handleGeometryApply(player, level, d);
                case EXTRUDE_APPLY -> handleExtrudeApply(player, level, d);
                case ROTATE_COPIES_APPLY -> handleRotateCopiesApply(player, level, session, d);
                case DEFORM_APPLY -> handleDeformApply(player, level, session, d);
                case BRUSH_APPLY -> handleBrushApply(player, level, d);
                case SHATTER_APPLY -> handleShatterApply(player, level, session, d);
                case SPLINE_APPLY -> handleSplineApply(player, level, session, d);
                case FLOOD_FILL_APPLY -> handleFloodFillApply(player, level, d);
                case NATURE_GEN_APPLY -> handleNatureGenApply(player, level, d);
                case GRADIENT_FILL_APPLY -> handleGradientFillApply(player, level, session, d);
                case UNDO_TO_INDEX -> handleUndoToIndex(player, d.getInt("steps"));
                case CLEAN_ILLEGAL_BLOCKS -> handleCleanIllegalBlocks(player, level, session, d);
                case REPAINT_BLUEPRINT -> repaint(player,session,d);
                case REMAP_MISSING_BLOCKS -> handleRemapMissingBlocks(player, session, d);
                default -> {}
            }
        } catch (IllegalStateException | IllegalArgumentException e) {
            syncState(player, e.getMessage(), true);
        } catch (Throwable t) {
            WorldSculptMod.LOGGER.error("WorldSculpt action error: " + pkt.action, t);
            syncState(player, "操作失败: " + (t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName()), true);
        }
    }

    private static SculptRegion requireDefinedSelection(PlayerSession session) {
        if (!session.region.isDefined()) {
            throw new IllegalStateException("请先进入选区模式并框选区域！");
        }
        return session.region;
    }

    private static SculptHistory.EditBatch newBatch(ServerPlayer player, ServerLevel level) {
        return new SculptHistory.EditBatch(level, ServerEvents.getCaps(player).noUpdates).owner(player);
    }

    // ==================== MULTI-SHAPE SELECTIONS ====================

    private static void handleSetSelectionShape(ServerPlayer player, PlayerSession session, int shape) {
        int s = Math.max(0, Math.min(5, shape));
        session.region.setShape(s);
        session.pendingMoveSource = null;
        sendMagicPreview(player, session.region);
        String[] names = {"长方体", "多边形(2D柱)", "凸多面体(3D)", "椭球体", "圆柱体", "魔棒选区"};
        syncState(player, "选区形状已切换为: " + names[s], false);
    }

    private static void handleSelectPoint(ServerPlayer player, ServerLevel level, PlayerSession session, CompoundTag d) {
        if (!d.contains("pos", Tag.TAG_LONG)) return;
        boolean primary = d.getBoolean("primary");
        BlockPos pos = BlockPos.of(d.getLong("pos"));
        if (!level.isInWorldBounds(pos) || !level.getWorldBorder().isWithinBounds(pos)) return;
        int magicOp = d.getInt("magicOp");
        boolean singleBlock = d.getBoolean("magicSingleBlock");
        if (d.contains("magicMode")) session.region.setMagicMode(d.getInt("magicMode"));
        if (d.contains("magicSelectType")) session.region.setMagicSelectType(d.getInt("magicSelectType"));
        if (d.contains("magicGap")) session.region.setMagicGap(d.getInt("magicGap"));
        if (d.contains("magicRangeXZ")) session.region.setMagicRangeXZ(d.getInt("magicRangeXZ"));
        if (d.contains("magicRangeY")) session.region.setMagicRangeY(d.getInt("magicRangeY"));
        Set<String> whitelist = new HashSet<>();
        if (d.contains("whitelist", 9)) {
            ListTag wl = d.getList("whitelist", 8);
            for (int i = 0; i < wl.size(); i++) whitelist.add(wl.getString(i));
        }

        String msg = session.region.selectPoint(level, primary, pos, magicOp, singleBlock, whitelist);
        if (session.region.getShape() == SculptRegion.SHAPE_MAGIC) {
            sendMagicPreview(player, session.region);
        }
        syncState(player, msg, false);
    }

    // ==================== SCAN, BATCH ATTRIBUTES & SNAPSHOT ====================

    private static void handleScanSelection(ServerPlayer player, ServerLevel level, PlayerSession session) {
        SculptRegion region = requireDefinedSelection(session);
        Map<Block, Long> counts = new HashMap<>();
        long volume;
        boolean sampled = false;

        if (region.getShape() == SculptRegion.SHAPE_MAGIC) {
            Set<BlockPos> magic = region.getMagicBlocks();
            volume = magic.size();
            for (BlockPos bp : magic) counts.merge(level.getBlockState(bp).getBlock(), 1L, Long::sum);
        } else {
            BlockPos min = region.getMin();
            BlockPos max = region.getMax();
            volume = region.getVolume();
            sampled = volume > SCAN_EXACT_LIMIT;
            int step = sampled ? Math.max(2, (int) Math.ceil(Math.cbrt((double) volume / SCAN_EXACT_LIMIT))) : 1;
            long strideW = (long) step * step * step;
            BlockPos.MutableBlockPos mpos = new BlockPos.MutableBlockPos();
            for (int x = min.getX(); x <= max.getX(); x += step) {
                for (int y = min.getY(); y <= max.getY(); y += step) {
                    for (int z = min.getZ(); z <= max.getZ(); z += step) {
                        if (!region.contains(x, y, z)) continue;
                        mpos.set(x, y, z);
                        counts.merge(level.getBlockState(mpos).getBlock(), strideW, Long::sum);
                    }
                }
            }
        }

        List<S2CSelectionScanPacket.BlockCount> list = new ArrayList<>();
        for (Map.Entry<Block, Long> e : counts.entrySet()) {
            ResourceLocation id = ForgeRegistries.BLOCKS.getKey(e.getKey());
            if (id != null) list.add(new S2CSelectionScanPacket.BlockCount(id.toString(), e.getValue()));
        }
        list.sort(Comparator.comparingLong(S2CSelectionScanPacket.BlockCount::count).reversed());
        if (list.size() > 64) list = new ArrayList<>(list.subList(0, 64));
        SculptNetwork.sendToPlayer(player, new S2CSelectionScanPacket(volume, sampled, list));
    }

    static void sortAttributes(List<S2CSelectionAttrsPacket.AttrBlockEntry> list) {
        list.sort(Comparator.comparingLong(S2CSelectionAttrsPacket.AttrBlockEntry::count).reversed()
                .thenComparing(S2CSelectionAttrsPacket.AttrBlockEntry::blockId));
    }

    // Only an explicit empty legacy blockId means "all". Malformed filters fail closed.
    @Nullable static Set<Block> attributeFilter(CompoundTag d) {
        Set<Block> filters = new HashSet<>();
        if (d.contains("blockIds")) {
            ListTag ids = d.getList("blockIds", 8);
            if (ids.isEmpty()) return null;
            for (int i=0; i<ids.size(); i++) {
                Block block = resolveAttributeBlock(ids.getString(i));
                if (block == null) return null;
                filters.add(block);
            }
        } else {
            if (!d.contains("blockId", 8)) return null;
            String name = d.getString("blockId");
            if (!name.isEmpty()) {
                Block block = resolveAttributeBlock(name);
                if (block == null) return null;
                filters.add(block);
            }
        }
        return filters;
    }

    @Nullable private static Block resolveAttributeBlock(String name) {
        ResourceLocation id = ResourceLocation.tryParse(name);
        return id == null ? null : net.minecraft.core.registries.BuiltInRegistries.BLOCK.getOptional(id).orElse(null);
    }

    private static void checkBatchSize(SculptRegion region) {
        if (region.getVolume() > SculptHistory.MAX_CHANGED_BLOCKS)
            throw new IllegalArgumentException("选区过大，请缩小后再批量修改属性");
    }

    private static void handleScanSelectionAttrs(ServerPlayer player, ServerLevel level, PlayerSession session) {
        if (!session.region.isDefined()) {
            SculptNetwork.sendToPlayer(player, new S2CSelectionAttrsPacket(List.of()));
            return;
        }
        checkBatchSize(session.region);
        Map<Block, Long> counts = new HashMap<>();
        Map<Block, BlockState> samples = new HashMap<>();
        boolean complete = session.region.forEachBlock(SculptHistory.MAX_CHANGED_BLOCKS, bp -> {
            BlockState st = level.getBlockState(bp);
            if (st.isAir() || st.getProperties().isEmpty()) return;
            Block b = st.getBlock();
            counts.merge(b, 1L, Long::sum);
            samples.putIfAbsent(b, st);
        });
        if (!complete) throw new IllegalArgumentException("选区过大，无法完整列出属性");

        List<S2CSelectionAttrsPacket.AttrBlockEntry> list = new ArrayList<>();
        for (Map.Entry<Block, Long> e : counts.entrySet()) {
            ResourceLocation id = ForgeRegistries.BLOCKS.getKey(e.getKey());
            if (id == null) continue;
            list.add(new S2CSelectionAttrsPacket.AttrBlockEntry(
                    id.toString(),
                    BlockStateParser.serialize(samples.get(e.getKey())),
                    e.getValue()
            ));
        }
        sortAttributes(list);
        // Keep the existing packet format and bound encoded bytes, not the first 32 block types.
        int bytes = 5;
        for (int n=0; n<list.size(); n++) {
            var e = list.get(n);
            bytes += 16 + e.blockId().getBytes(java.nio.charset.StandardCharsets.UTF_8).length
                    + e.sampleStateStr().getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
            if (bytes > 1_800_000 || e.blockId().length()>128 || e.sampleStateStr().length()>512) {
                syncState(player,"属性列表过大或方块状态过长，请缩小选区后重试",true);
                SculptNetwork.sendToPlayer(player,new S2CSelectionAttrsPacket(List.of()));
                return;
            }
        }
        SculptNetwork.sendToPlayer(player, new S2CSelectionAttrsPacket(list));
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static void handleBatchEditBlockState(ServerPlayer player, ServerLevel level, PlayerSession session, CompoundTag d) {
        SculptRegion region = requireDefinedSelection(session);
        String propName = d.getString("propName");
        String propValStr = d.getString("propValue");
        if (propName.isEmpty() || propValStr.isEmpty()) return;

        Set<Block> filters = attributeFilter(d);
        if (filters == null) throw new IllegalArgumentException("无效的方块列表，请重新扫描");
        checkBatchSize(region);

        SculptHistory.EditBatch batch = newBatch(player, level);
        region.forEachBlock(SculptHistory.MAX_CHANGED_BLOCKS, bp -> {
            BlockState st = level.getBlockState(bp);
            if (st.isAir()) return;
            if (!filters.isEmpty() && !filters.contains(st.getBlock())) return;
            Property prop = st.getBlock().getStateDefinition().getProperty(propName);
            if (prop == null || !st.hasProperty(prop) || !com.worldsculpt.common.BlockTinker.editable(prop)) return;
            if (!level.getWorldBorder().isWithinBounds(bp) || !level.mayInteract(player,bp)) return;
            Optional parsedVal = prop.getValue(propValStr);
            if (parsedVal.isPresent()) {
                BlockState next = st.setValue(prop, (Comparable) parsedVal.get());
                if (next != st) {
                    batch.editProperties(bp,next);
                }
            }
        });

        int affected = batch.commit(player, "批量改属性 " + propName + "=" + propValStr + " (" + batch.getChangedCount() + " 格)");
        syncState(player, "已批量修改 " + affected + " 个方块的 " + propName + " = " + propValStr, false);
    }

    private static void handleSelectionSnapshot(ServerPlayer player, ServerLevel level, PlayerSession session) {
        SculptRegion region = requireDefinedSelection(session);
        SculptClipboard snap = SculptClipboard.captureFromRegion(level, region, false, player.blockPosition());
        SculptNetwork.sendToPlayer(player, snap.buildPreviewPacket(S2CPreviewDataPacket.KIND_SELECTION_SNAPSHOT));
    }

    // ==================== REGION OPERATIONS ====================

    private static void handleFill(ServerPlayer player, ServerLevel level, PlayerSession session, String patternStr) {
        SculptRegion region = requireDefinedSelection(session);
        SculptPattern pattern = SculptPattern.parse(patternStr);
        Random rnd = new Random();
        SculptHistory.EditBatch batch = newBatch(player, level);

        region.forEachBlock(SculptHistory.MAX_CHANGED_BLOCKS, bp -> batch.setBlock(bp, pattern.sample(rnd)));
        int affected = batch.commit(player, "填充选区 (" + batch.getChangedCount() + " 格)");
        String suffix = batch.hasHitLimit() ? "（已达单次 " + SculptHistory.MAX_CHANGED_BLOCKS + " 格上限）" : "";
        syncState(player, "已填充 " + affected + " 个方块" + suffix, false);
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    static BlockState copyMatchingProperties(BlockState source, BlockState target) {
        BlockState out = target;
        // First pass: exact same Property instance (facing, half, axis, shape, waterlogged, etc.)
        for (Property prop : source.getProperties()) {
            if (out.hasProperty(prop)) {
                Comparable val = source.getValue(prop);
                if (prop.getPossibleValues().contains(val)) {
                    out = out.setValue(prop, val);
                }
            }
        }
        // Second pass: properties with identical name & compatible serialized value (e.g. facing/axis/north/south/east/west)
        for (Property srcProp : source.getProperties()) {
            Property dstProp = out.getBlock().getStateDefinition().getProperty(srcProp.getName());
            if (dstProp != null && dstProp != srcProp && out.hasProperty(dstProp)) {
                String valName = srcProp.getName(source.getValue(srcProp));
                Optional parsed = dstProp.getValue(valName);
                if (parsed.isPresent()) {
                    out = out.setValue(dstProp, (Comparable) parsed.get());
                }
            }
        }
        return out;
    }

    private static boolean hasConnectableProperty(BlockState state) {
        var def = state.getBlock().getStateDefinition();
        return def.getProperty("north") != null
                || def.getProperty("south") != null
                || def.getProperty("east") != null
                || def.getProperty("west") != null
                || def.getProperty("shape") != null
                || def.getProperty("in_wall") != null;
    }

    private static void handleReplace(ServerPlayer player, ServerLevel level, PlayerSession session,
                                      String fromMaskStr, String toPatternStr, boolean preserveStates) {
        SculptRegion region = requireDefinedSelection(session);
        Predicate<BlockState> mask = SculptPattern.parseMask(fromMaskStr);
        SculptPattern pattern = SculptPattern.parse(toPatternStr);
        Random rnd = new Random();
        SculptHistory.EditBatch batch = newBatch(player, level);
        boolean noUpdates = ServerEvents.getCaps(player).noUpdates;

        List<BlockPos> reconnectList = preserveStates ? new ArrayList<>() : null;

        region.forEachBlock(SculptHistory.MAX_CHANGED_BLOCKS * 2, bp -> {
            if (batch.hasHitLimit()) return;
            BlockState oldState = level.getBlockState(bp);
            if (mask.test(oldState)) {
                BlockState next = pattern.sample(rnd);
                if (preserveStates) {
                    next = copyMatchingProperties(oldState, next);
                }
                boolean changed=oldState.is(next.getBlock()) && oldState.hasBlockEntity()
                        ? batch.editProperties(bp,next) : batch.setBlock(bp,next);
                if (changed && reconnectList != null && !noUpdates && hasConnectableProperty(next)) {
                    reconnectList.add(bp.immutable());
                }
            }
        });

        // Reconnect fences, glass panes, iron bars, walls, and stairs cleanly to all neighbors!
        if (reconnectList != null && !reconnectList.isEmpty()) {
            for (BlockPos bp : reconnectList) {
                BlockState cur = level.getBlockState(bp);
                BlockState updated = cur;
                for (Direction dir : Direction.values()) {
                    BlockPos nbPos = bp.relative(dir);
                    updated = updated.updateShape(dir, level.getBlockState(nbPos), level, bp, nbPos);
                }
                if (updated != cur) {
                    if (cur.is(updated.getBlock())) batch.editProperties(bp,updated);
                    else batch.setBlock(bp,updated);
                }
            }
        }

        int affected = batch.commit(player, "替换方块 (" + batch.getChangedCount() + " 格)");
        syncState(player, "已替换 " + affected + " 个方块" + (preserveStates ? "（已保留朝向与连接状态）" : ""), false);
    }

    private static void handleWallsOrFaces(ServerPlayer player, ServerLevel level, PlayerSession session,
                                           String patternStr, boolean includeTopBottom) {
        SculptRegion region = requireDefinedSelection(session);
        SculptPattern pattern = SculptPattern.parse(patternStr);
        Random rnd = new Random();
        SculptHistory.EditBatch batch = newBatch(player, level);

        BlockPos min = region.getMin();
        BlockPos max = region.getMax();
        boolean isCuboid = region.getShape() == SculptRegion.SHAPE_CUBOID;

        region.forEachBlock(SculptHistory.MAX_CHANGED_BLOCKS * 2, bp -> {
            if (batch.hasHitLimit()) return;
            int x = bp.getX(), y = bp.getY(), z = bp.getZ();
            boolean onBoundary;
            if (isCuboid) {
                onBoundary = (x == min.getX() || x == max.getX() || z == min.getZ() || z == max.getZ())
                        || (includeTopBottom && (y == min.getY() || y == max.getY()));
            } else {
                onBoundary = !region.contains(x + 1, y, z) || !region.contains(x - 1, y, z)
                        || !region.contains(x, y, z + 1) || !region.contains(x, y, z - 1)
                        || (includeTopBottom && (!region.contains(x, y + 1, z) || !region.contains(x, y - 1, z)));
            }
            if (onBoundary) batch.setBlock(bp, pattern.sample(rnd));
        });
        String label = includeTopBottom ? "生成空心外框" : "生成四面墙";
        int affected = batch.commit(player, label + " (" + batch.getChangedCount() + " 格)");
        syncState(player, "已" + label + "，共 " + affected + " 个方块", false);
    }

    /**
     * Fills ONLY the 12 outer edges (skeleton wireframe / pillars + beams) of the selection, leaving all 6 faces empty!
     */
    private static void handleFrame(ServerPlayer player, ServerLevel level, PlayerSession session, String patternStr) {
        SculptRegion region = requireDefinedSelection(session);
        SculptPattern pattern = SculptPattern.parse(patternStr);
        Random rnd = new Random();
        SculptHistory.EditBatch batch = newBatch(player, level);

        BlockPos min = region.getMin();
        BlockPos max = region.getMax();
        boolean isCuboid = region.getShape() == SculptRegion.SHAPE_CUBOID;

        region.forEachBlock(SculptHistory.MAX_CHANGED_BLOCKS * 2, bp -> {
            if (batch.hasHitLimit()) return;
            int x = bp.getX(), y = bp.getY(), z = bp.getZ();
            boolean onEdge;
            if (isCuboid) {
                int boundaryAxes = 0;
                if (x == min.getX() || x == max.getX()) boundaryAxes++;
                if (y == min.getY() || y == max.getY()) boundaryAxes++;
                if (z == min.getZ() || z == max.getZ()) boundaryAxes++;
                onEdge = boundaryAxes >= 2;
            } else {
                int boundaryAxes = 0;
                if (!region.contains(x + 1, y, z) || !region.contains(x - 1, y, z)) boundaryAxes++;
                if (!region.contains(x, y + 1, z) || !region.contains(x, y - 1, z)) boundaryAxes++;
                if (!region.contains(x, y, z + 1) || !region.contains(x, y, z - 1)) boundaryAxes++;
                onEdge = boundaryAxes >= 2;
            }
            if (onEdge) batch.setBlock(bp, pattern.sample(rnd));
        });

        int affected = batch.commit(player, "生成棱边框架 (" + batch.getChangedCount() + " 格)");
        syncState(player, "已生成纯棱边框架，共 " + affected + " 个方块", false);
    }

    private static void handleClear(ServerPlayer player, ServerLevel level, PlayerSession session) {
        SculptRegion region = requireDefinedSelection(session);
        SculptHistory.EditBatch batch = newBatch(player, level);
        BlockState air = Blocks.AIR.defaultBlockState();
        region.forEachBlock(SculptHistory.MAX_CHANGED_BLOCKS, bp -> batch.setBlock(bp, air));
        int affected = batch.commit(player, "清空选区 (" + batch.getChangedCount() + " 格)");
        syncState(player, "已清空 " + affected + " 个方块", false);
    }

    private static void handleStack(ServerPlayer player, ServerLevel level, PlayerSession session,
                                    int dirOrdinal, int count) {
        SculptRegion region = requireDefinedSelection(session);
        int safeCount = Math.max(1, Math.min(64, count));
        Direction dir = directionFromOrdinalOrLook(player, dirOrdinal);
        SculptClipboard snap = SculptClipboard.captureFromRegion(level, region, true, player.blockPosition());
        BlockPos min = region.getMin();

        int stepX = dir.getStepX() * snap.sizeX;
        int stepY = dir.getStepY() * snap.sizeY;
        int stepZ = dir.getStepZ() * snap.sizeZ;

        SculptHistory.EditBatch batch = newBatch(player, level);
        for (int c = 1; c <= safeCount; c++) {
            BlockPos destMin = min.offset(stepX * c, stepY * c, stepZ * c);
            snap.paste(batch, level, destMin, 0, false, false, false, player.isCreative(), BlockPos.ZERO);
            if (batch.hasHitLimit()) break;
        }
        int affected = batch.commit(player, "沿" + directionNameCn(dir) + "堆叠×" + safeCount);
        syncState(player, "已沿 " + directionNameCn(dir) + " 堆叠 " + safeCount + " 次（" + affected + " 格）", false);
    }

    private static void handleSmoothRegion(ServerPlayer player, ServerLevel level, PlayerSession session, int iterations) {
        SculptRegion region = requireDefinedSelection(session);
        BlockPos min = region.getMin();
        BlockPos max = region.getMax();
        SculptHistory.EditBatch batch = newBatch(player, level);
        applyGaussianSmooth(batch, level, min.getX(), min.getY(), min.getZ(), max.getX(), max.getY(), max.getZ(),
                iterations, -1, 0, 0, 0);
        int affected = batch.commit(player, "平滑选区 (" + iterations + " 次)");
        syncState(player, "已平滑地形（迭代 " + iterations + " 次，改动 " + affected + " 格）", false);
    }

    /**
     * 100% pure-native //regen using vanilla 1.20.1 ChunkGenerator on temporary ProtoChunks.
     * Generates fresh biomes, noise terrain, surface rules, caves/carvers, and biome decorations,
     * then writes ONLY blocks & biomes inside the player's selection into a single Undo/Redo EditBatch!
     */
    private static void handleRegen(ServerPlayer player, ServerLevel level, PlayerSession session) {
        SculptRegion region = requireDefinedSelection(session);
        BlockPos min = region.getMin();
        BlockPos max = region.getMax();
        int minCx = min.getX() >> 4;
        int maxCx = max.getX() >> 4;
        int minCz = min.getZ() >> 4;
        int maxCz = max.getZ() >> 4;

        int spanCx = maxCx - minCx + 1;
        int spanCz = maxCz - minCz + 1;
        if (spanCx * spanCz > MAX_REGEN_CHUNKS) {
            throw new IllegalStateException("重生成范围过大（最多 " + MAX_REGEN_CHUNKS + " 个区块，请缩小选区）");
        }

        ServerChunkCache chunkSource = level.getChunkSource();
        ChunkGenerator generator = chunkSource.getGenerator();
        RandomState randomState = chunkSource.randomState();
        Registry<Biome> biomeRegistry = level.registryAccess().registryOrThrow(Registries.BIOME);
        long seed = level.getSeed();

        // Build a 1-chunk padded ProtoChunk grid so buildSurface, applyCarvers, and applyBiomeDecoration have neighbors!
        int padMinCx = minCx - 1, padMaxCx = maxCx + 1;
        int padMinCz = minCz - 1, padMaxCz = maxCz + 1;
        Map<Long, ProtoChunk> protoMap = new HashMap<>();

        for (int cx = padMinCx; cx <= padMaxCx; cx++) {
            for (int cz = padMinCz; cz <= padMaxCz; cz++) {
                ChunkPos cp = new ChunkPos(cx, cz);
                ProtoChunk pc = new ProtoChunk(cp, UpgradeData.EMPTY, level, biomeRegistry, null);
                generator.createBiomes(Runnable::run, randomState, Blender.empty(), level.structureManager(), pc).join();
                pc.setStatus(ChunkStatus.BIOMES);
                generator.fillFromNoise(Runnable::run, Blender.empty(), randomState, level.structureManager(), pc).join();
                pc.setStatus(ChunkStatus.NOISE);
                protoMap.put(cp.toLong(), pc);
            }
        }

        // Surface & Carvers on target + padding chunks
        for (int cx = padMinCx; cx <= padMaxCx; cx++) {
            for (int cz = padMinCz; cz <= padMaxCz; cz++) {
                ProtoChunk pc = protoMap.get(ChunkPos.asLong(cx, cz));
                WorldGenRegion singleRegion = new WorldGenRegion(level, List.of(pc), ChunkStatus.SURFACE, 0);
                generator.buildSurface(singleRegion, level.structureManager(), randomState, pc);
                pc.setStatus(ChunkStatus.SURFACE);
                WorldGenRegion carverRegion = new WorldGenRegion(level, List.of(pc), ChunkStatus.CARVERS, 0);
                generator.applyCarvers(carverRegion, seed, randomState, level.getBiomeManager(),
                        level.structureManager(), pc, GenerationStep.Carving.AIR);
                generator.applyCarvers(carverRegion, seed, randomState, level.getBiomeManager(),
                        level.structureManager(), pc, GenerationStep.Carving.LIQUID);
                pc.setStatus(ChunkStatus.CARVERS);
            }
        }

        // Biome decoration (trees, grass, ores, flowers, lakes) on each target chunk using its 3x3 neighbor grid!
        for (int cx = minCx; cx <= maxCx; cx++) {
            for (int cz = minCz; cz <= maxCz; cz++) {
                List<ChunkAccess> grid3x3 = new ArrayList<>(9);
                for (int dz = -1; dz <= 1; dz++) {
                    for (int dx = -1; dx <= 1; dx++) {
                        grid3x3.add(protoMap.get(ChunkPos.asLong(cx + dx, cz + dz)));
                    }
                }
                ProtoChunk center = protoMap.get(ChunkPos.asLong(cx, cz));
                try {
                    WorldGenRegion decoRegion = new WorldGenRegion(level, grid3x3, ChunkStatus.FEATURES, 1);
                    generator.applyBiomeDecoration(decoRegion, center, level.structureManager());
                    center.setStatus(ChunkStatus.FEATURES);
                } catch (Throwable ignored) {
                    // Some modded features may require full chunk structures; terrain/surface/caves remain intact
                }
            }
        }

        SculptHistory.EditBatch batch = newBatch(player, level);
        region.forEachBlock(SculptHistory.MAX_CHANGED_BLOCKS, bp -> {
            ProtoChunk pc = protoMap.get(ChunkPos.asLong(bp.getX() >> 4, bp.getZ() >> 4));
            if (pc == null) return;
            BlockState regenState = pc.getBlockState(bp);
            batch.setBlock(bp, regenState);
        });

        // Also restore original biomes inside selection
        int qMinX = QuartPos.fromBlock(min.getX()), qMaxX = QuartPos.fromBlock(max.getX());
        int qMinY = QuartPos.fromBlock(min.getY()), qMaxY = QuartPos.fromBlock(max.getY());
        int qMinZ = QuartPos.fromBlock(min.getZ()), qMaxZ = QuartPos.fromBlock(max.getZ());
        for (int qx = qMinX; qx <= qMaxX; qx++) {
            int cx = QuartPos.toBlock(qx) >> 4;
            for (int qz = qMinZ; qz <= qMaxZ; qz++) {
                int cz = QuartPos.toBlock(qz) >> 4;
                ProtoChunk pc = protoMap.get(ChunkPos.asLong(cx, cz));
                if (pc == null) continue;
                for (int qy = qMinY; qy <= qMaxY; qy++) {
                    Holder<Biome> origBiome = pc.getNoiseBiome(qx, qy, qz);
                    batch.setBiomeAtQuart(qx, qy, qz, origBiome);
                }
            }
        }

        int affected = batch.commit(player, "重生成自然地形 (" + batch.getChangedCount() + " 格)");
        syncState(player, "已按世界种子重生成选区自然地形（更新 " + affected + " 格，支持撤销）", false);
    }

    private static void handleAdjustRegion(ServerPlayer player, PlayerSession session,
                                           int dirOrdinal, int amount, int mode) {
        SculptRegion region = requireDefinedSelection(session);
        int safeAmt = Math.max(1, Math.min(256, amount));
        Direction dir = directionFromOrdinalOrLook(player, dirOrdinal);
        boolean ok = region.adjust(dir, safeAmt, mode);
        if (!ok) {
            syncState(player, "当前选区形状不支持该方向的调整操作", true);
            return;
        }
        if (region.getShape() == SculptRegion.SHAPE_MAGIC) {
            sendMagicPreview(player, region);
        }
        String verb = mode == 0 ? "扩张" : (mode == 1 ? "收缩" : "平移");
        syncState(player, "选区已向 " + directionNameCn(dir) + " " + verb + " " + safeAmt + " 格", false);
    }

    private static void handleSetBiome(ServerPlayer player, ServerLevel level, PlayerSession session, String biomeId) {
        SculptRegion region = requireDefinedSelection(session);
        String idStr = biomeId.contains(":") ? biomeId : "minecraft:" + biomeId;
        ResourceLocation rl = ResourceLocation.tryParse(idStr);
        if (rl == null) {
            syncState(player, "无效的生物群系 ID: " + idStr, true);
            return;
        }
        Registry<Biome> biomeRegistry = level.registryAccess().registryOrThrow(Registries.BIOME);
        Optional<Holder.Reference<Biome>> holderOpt = biomeRegistry.getHolder(ResourceKey.create(Registries.BIOME, rl));
        if (holderOpt.isEmpty()) {
            syncState(player, "未找到生物群系: " + idStr, true);
            return;
        }
        Holder<Biome> targetBiome = holderOpt.get();

        BlockPos min = region.getMin();
        BlockPos max = region.getMax();
        int qMinX = QuartPos.fromBlock(min.getX()), qMaxX = QuartPos.fromBlock(max.getX());
        int qMinY = QuartPos.fromBlock(min.getY()), qMaxY = QuartPos.fromBlock(max.getY());
        int qMinZ = QuartPos.fromBlock(min.getZ()), qMaxZ = QuartPos.fromBlock(max.getZ());

        SculptHistory.EditBatch batch = newBatch(player, level);
        int changedQuarts = 0;
        for (int qx = qMinX; qx <= qMaxX; qx++) {
            int bx = QuartPos.toBlock(qx) + 2;
            for (int qz = qMinZ; qz <= qMaxZ; qz++) {
                int bz = QuartPos.toBlock(qz) + 2;
                for (int qy = qMinY; qy <= qMaxY; qy++) {
                    int by = QuartPos.toBlock(qy) + 2;
                    if (region.getShape() != SculptRegion.SHAPE_CUBOID
                            && !region.contains(bx, by, bz)
                            && !region.contains(QuartPos.toBlock(qx), QuartPos.toBlock(qy), QuartPos.toBlock(qz))) {
                        continue;
                    }
                    if (batch.setBiomeAtQuart(qx, qy, qz, targetBiome)) changedQuarts++;
                }
            }
        }
        batch.commit(player, "设置群系: " + idStr);
        syncState(player, "已将选区生物群系实时更新为 " + idStr + "（更新 " + changedQuarts + " 处群系格）", false);
    }

    private static void handleUndoRedo(ServerPlayer player, boolean isUndo) {
        String msg = isUndo ? SculptHistory.undo(player) : SculptHistory.redo(player);
        if (msg != null) {
            syncState(player, msg, false);
        } else {
            syncState(player, isUndo ? "没有可撤销的操作了" : "没有可重做的操作了", true);
        }
    }

    // ==================== COPY, CUT-MOVE & .SCHEM LIBRARY ====================

    private static void handleCopy(ServerPlayer player, ServerLevel level, PlayerSession session, boolean isMoveMode) {
        SculptRegion region = requireDefinedSelection(session);
        SculptClipboard clipboard = SculptClipboard.captureFromRegion(level, region, true, player.blockPosition());
        session.clipboard = clipboard;
        session.pendingMoveSource = isMoveMode ? region.copy() : null;
        session.moveDimension = isMoveMode ? level.dimension() : null;
        session.clipboardName = "剪贴板";

        int kind = isMoveMode ? S2CPreviewDataPacket.KIND_CLIPBOARD_MOVE : S2CPreviewDataPacket.KIND_CLIPBOARD_PASTE;
        S2CPreviewDataPacket preview = clipboard.buildPreviewPacket(kind);
        SculptNetwork.sendToPlayer(player, preview);

        String actionName = isMoveMode ? "已进入移动预览（原位将在确认后清除）" : "已复制选区";
        syncState(player, actionName + "（非空气 " + preview.totalNonAir + " 格）", false);
    }

    private static void handlePaste(ServerPlayer player, ServerLevel level, PlayerSession session, CompoundTag d) {
        if (session.clipboard == null) {
            throw new IllegalStateException("剪贴板为空，请先复制选区或加载蓝图！");
        }
        if (LargeEditScheduler.hasActiveTask(player.getUUID())) {
            syncState(player, "上一个大型分帧任务仍在执行（" + LargeEditScheduler.getActivePercent(player.getUUID()) + "%），请稍候完成", true);
            return;
        }
        SculptClipboard cb = session.clipboard;
        if (!d.contains("pos", Tag.TAG_LONG)) return;
        BlockPos targetPos = BlockPos.of(d.getLong("pos"));
        int rotYSteps = d.getInt("rotY");
        boolean flipX = d.getBoolean("flipX");
        boolean flipZ = d.getBoolean("flipZ");
        boolean ignoreAir = d.getBoolean("ignoreAir");
        boolean cutMove = d.getBoolean("cutMove");
        String anchorStr = d.getString("anchor");

        int ax = cb.sizeX / 2, ay = 0, az = cb.sizeZ / 2;
        if (anchorStr != null && !anchorStr.isEmpty()) {
            String[] parts = anchorStr.split(",");
            if (parts.length == 3) {
                try {
                    ax = Integer.parseInt(parts[0].trim());
                    ay = Integer.parseInt(parts[1].trim());
                    az = Integer.parseInt(parts[2].trim());
                } catch (NumberFormatException ignored) {}
            }
        }

        long estBlocks = ignoreAir ? cb.getNonAirCount() : cb.getVolume();
        if (cutMove) {
            if (session.pendingMoveSource == null || session.moveDimension == null
                    || !session.moveDimension.equals(level.dimension())) {
                syncState(player, "剪切移动只能在原维度完成，请重新选择，未修改世界", true);
                return;
            }
            if (cb.getBlockEntities().values().stream().anyMatch(BlueprintPlacement::hasInventoryData)) {
                syncState(player, "分帧移动前请先取出容器物品，未知库存和战利品不参与移动", true);
                return;
            }
            estBlocks += cb.getNonAirCount();
        }
        if (estBlocks > SculptHistory.MAX_CHANGED_BLOCKS) {
            syncState(player, "预计改动超过单次撤销上限，请分区操作，未修改世界", true);
            return;
        }

        // Automatically use tick-sliced placement for massive builds (> 100k blocks) to prevent lag/disconnects!
        if (cutMove || estBlocks > SculptHistory.TICK_SLICE_THRESHOLD || cb.getVolume() > 500_000L) {
            SculptRegion cutSrc = cutMove ? session.pendingMoveSource : null;
            LargeEditScheduler.enqueuePaste(player, level, cb, targetPos, rotYSteps, flipX, flipZ,
                    ignoreAir, cutMove, cutSrc, new BlockPos(ax, ay, az));
            if (cutMove) session.pendingMoveSource = null;
            String verb = cutMove ? "移动建筑" : "粘贴大型蓝图";
            syncState(player, "已启动分帧" + verb + "（约 " + estBlocks + " 格，完成后支持 100% 完整撤销）", false);
            return;
        }

        SculptHistory.EditBatch batch = newBatch(player, level);
        cb.paste(batch, level, targetPos, rotYSteps, flipX, flipZ, ignoreAir, player.isCreative(), new BlockPos(ax, ay, az));
        String verb = cutMove ? "已移动建筑到 " : "已粘贴蓝图到 ";
        int placed = batch.commit(player, verb + "(" + targetPos.getX() + "," + targetPos.getY() + "," + targetPos.getZ() + ")");
        syncState(player, verb + "(" + targetPos.getX() + ", " + targetPos.getY() + ", " + targetPos.getZ() + ")（" + placed + " 格" + batch.pasteReport() + "）", false);
    }

    private static void handleSchemSave(ServerPlayer player, ServerLevel level, PlayerSession session, String rawName)
            throws Exception {
        String clean = SchemCodec.sanitizeName(rawName);
        if (clean.isEmpty()) {
            syncState(player, "请输入有效的蓝图名称", true);
            return;
        }
        SculptClipboard cb;
        if (session.region.isDefined()) {
            cb = SculptClipboard.captureFromRegion(level, session.region, true, player.blockPosition());
        } else if (session.clipboard != null) {
            cb = session.clipboard;
        } else {
            throw new IllegalStateException("请先框选区域或复制蓝图后再保存！");
        }
        File outFile = SchemCodec.resolveSaveFile(clean);
        SchemCodec.writeSchem(cb, outFile);
        syncState(player, "已永久保存蓝图: " + clean + ".schem", false);
    }

    private static void handleSchemLoad(ServerPlayer player, PlayerSession session, String fileName) throws Exception {
        File file = SchemCodec.resolveExistingFile(fileName);
        if (file == null || !file.exists()) {
            syncState(player, "找不到蓝图文件: " + fileName, true);
            return;
        }
        SculptClipboard cb = SchemCodec.readSchem(file);
        session.clipboard = cb;
        session.clipboardName = file.getName();
        session.pendingMoveSource = null;

        S2CPreviewDataPacket preview = cb.buildPreviewPacket(S2CPreviewDataPacket.KIND_CLIPBOARD_PASTE);
        SculptNetwork.sendToPlayer(player, preview);
        String missWarn = cb.hasMissingBlocks()
                ? " ⚠ 含 " + cb.getMissingTypeCount() + " 种/" + cb.getTotalMissingBlockCount() + " 格不支持方块，可一键替换"
                : "";
        syncState(player, "已加载蓝图 " + file.getName() + "（非空气 " + preview.totalNonAir + " 格）" + missWarn, false);
    }

    private static void handleRequestProjection(ServerPlayer player, PlayerSession session, CompoundTag d) throws Exception {
        String fileName = d.getString("name");
        if (d.getBoolean("shared")) {
            ServerPlayer owner = session.sharedBy == null ? null : player.server.getPlayerList().getPlayer(session.sharedBy);
            PlayerSession from = owner == null ? null : getSession(owner);
            if (from == null || owner.serverLevel() != player.serverLevel()
                    || player.serverLevel().getGameTime() > session.sharedUntil
                    || from.projectionId != session.shareId || from.projectionSource == null
                    || from.projectionSource != from.clipboard || !fileName.equals(from.projectionName)
                    || !owner.getScoreboardName().equals(d.getString("sender"))) {
                syncState(player, "共享投影已变更或过期，请队友重新共享", true);
                return;
            }
            session.clipboard = from.projectionSource.projectionCopy();
            session.clipboardName = fileName;
            session.pendingMoveSource = null;
            session.sharedBy = null;
        } else if (fileName != null && !fileName.isEmpty()) {
            File file = SchemCodec.resolveExistingFile(fileName);
            if (file == null || !file.exists()) {
                syncState(player, "找不到蓝图文件: " + fileName, true);
                return;
            }
            SculptClipboard cb = SchemCodec.readSchem(file);
            session.clipboard = cb;
            session.clipboardName = file.getName();
            session.pendingMoveSource = null;
        }
        if (session.clipboard == null) {
            syncState(player, "请先在蓝图库选择一个蓝图或复制选区，再开启蓝图投影", true);
            return;
        }
        SculptClipboard cb = session.clipboard;
        int bytes = S2CProjectionSyncPacket.sendClipboard(player, session.clipboardName, cb);
        String missWarn = cb.hasMissingBlocks()
                ? " ⚠ 含 " + cb.getMissingTypeCount() + " 种/" + cb.getTotalMissingBlockCount() + " 格不支持方块，可一键替换"
                : "";
        syncState(player, "已同步蓝图投影「" + session.clipboardName + "」（" + cb.sizeX + "×" + cb.sizeY + "×" + cb.sizeZ
                + "，非空气 " + cb.getNonAirCount() + " 格，传输 " + Math.max(1, bytes / 1024) + " KB）" + missWarn, false);
    }

    private static void repaint(ServerPlayer player,PlayerSession session,CompoundTag d) throws Exception {
        var cb=session.clipboard;
        if (cb==null || LargeEditScheduler.hasActiveTask(player.getUUID())) {
            syncState(player,"请先加载蓝图，并等待当前任务完成",true); return;
        }
        if (!d.getBoolean("scan")) {
            if (d.getBoolean("undo")) {
                if (!cb.undoRepaint()) { syncState(player,"没有可撤销的换材",true); return; }
            } else {
                CompoundTag pairs=d.getCompound("pairs");
                if (pairs.size()>256) throw new IllegalArgumentException("一次最多替换 256 种画材");
                Map<String,BlockState> mapping=new HashMap<>();
                for (String key:pairs.getAllKeys()) {
                    String spec=pairs.getString(key);
                    var state=BlockStateParser.parseForBlock(net.minecraft.core.registries.BuiltInRegistries.BLOCK.asLookup(),spec,false).blockState();
                    if (state.isAir()) throw new IllegalArgumentException("换材目标不可为空气");
                    mapping.put(key,state);
                }
                if (!cb.repaint(mapping)) { syncState(player,"未找到可替换的不同材质",true); return; }
            }
            SculptNetwork.sendToPlayer(player,cb.buildPreviewPacket(S2CPreviewDataPacket.KIND_REPAINT));
            if (d.getBoolean("project") && session.clipboardName.equals(d.getString("projectionName"))) S2CProjectionSyncPacket.sendClipboard(player,session.clipboardName,cb,true);
            syncState(player,d.getBoolean("undo")?"已撤销换材":"已替换蓝图画材，原文件未修改",false);
        }
        var list=cb.counts().entrySet().stream().map(e->new S2CSelectionScanPacket.BlockCount(e.getKey(),e.getValue())).toList();
        var reply=new S2CSelectionScanPacket(cb.getVolume(),false,list);
        reply.blueprint=true;
        SculptNetwork.sendToPlayer(player,reply);
    }

    private static void handleRemapMissingBlocks(ServerPlayer player, PlayerSession session, CompoundTag d) throws Exception {
        if (session.clipboard == null || !session.clipboard.hasMissingBlocks()) {
            syncState(player, "当前蓝图没有缺失/不支持的方块需要替换", false);
            return;
        }
        if (LargeEditScheduler.hasActiveTask(player.getUUID())) {
            syncState(player, "等待当前任务完成后再替换方块", true);
            return;
        }
        boolean refreshProj = d.getBoolean("refreshProjection");
        int updated = 0;
        String summaryMsg;
        if (d.contains("batch", 10)) {
            CompoundTag batch = d.getCompound("batch");
            int types = 0;
            for (String mId : batch.getAllKeys()) {
                String repSpec = batch.getString(mId);
                BlockState repState = null;
                if (repSpec != null && !repSpec.isEmpty() && !"minecraft:air".equals(repSpec)) {
                    repState = SchemCodec.parseBlockSpecLenient(repSpec);
                    if (repState == null) continue;
                }
                int u = session.clipboard.remapMissingBlock(mId, repState, repSpec);
                if (u > 0) {
                    updated += u;
                    types++;
                }
            }
            summaryMsg = "已批量替换 " + types + " 种缺失方块（更新 " + updated + " 格）";
        } else {
            String missingId = d.getString("missingId");
            if (missingId == null || missingId.isEmpty()) missingId = "*";
            String replacementSpec = d.getString("replacement");
            BlockState repState = null;
            if (replacementSpec != null && !replacementSpec.isEmpty() && !"minecraft:air".equals(replacementSpec)) {
                repState = SchemCodec.parseBlockSpecLenient(replacementSpec);
                if (repState == null) {
                    syncState(player, "替换目标方块无效: " + replacementSpec, true);
                    return;
                }
            }
            updated = session.clipboard.remapMissingBlock(missingId, repState, replacementSpec);
            String targetLabel = "*".equals(missingId) ? "全部缺失方块" : missingId;
            String repLabel = (repState == null || repState.isAir()) ? "空气（跳过）" : replacementSpec;
            summaryMsg = "已将「" + targetLabel + "」替换为 " + repLabel + "（更新 " + updated + " 格）";
        }

        if (refreshProj) {
            // In-place projection refresh: preserves anchored origin/rotation and NEVER forces [蓝图预览] paste mode!
            S2CProjectionSyncPacket.sendClipboard(player, session.clipboardName, session.clipboard, true);
        } else {
            S2CPreviewDataPacket preview = session.clipboard.buildPreviewPacket(S2CPreviewDataPacket.KIND_CLIPBOARD_PASTE);
            SculptNetwork.sendToPlayer(player, preview);
        }
        syncState(player, summaryMsg, false);
    }

    private static void handleProjectionFillLayer(ServerPlayer player, ServerLevel level, PlayerSession session, CompoundTag d) {
        if (session.clipboard == null) {
            syncState(player, "服务端当前没有已载入的投影蓝图，请重新加载一次", true);
            return;
        }
        if (LargeEditScheduler.hasActiveTask(player.getUUID())) {
            syncState(player, "上一个大型分帧任务仍在执行（" + LargeEditScheduler.getActivePercent(player.getUUID()) + "%），请稍候", true);
            return;
        }
        SculptClipboard cb = session.clipboard;
        if (!d.contains("originX", Tag.TAG_INT) || !d.contains("originY", Tag.TAG_INT)
                || !d.contains("originZ", Tag.TAG_INT) || !d.contains("mode", Tag.TAG_INT)
                || d.getInt("mode") < 0 || d.getInt("mode") > 2) return;
        int originX = d.getInt("originX");
        int originY = d.getInt("originY");
        int originZ = d.getInt("originZ");
        int rotY = Math.floorMod(d.getInt("rotY"), 4);
        boolean flipX = d.getBoolean("flipX");
        boolean flipZ = d.getBoolean("flipZ");
        boolean ignoreAir = !d.contains("ignoreAir") || d.getBoolean("ignoreAir");
        int mode = d.getInt("mode"); // 0 = all layers, 1 = single layer Y, 2 = layers 0..Y
        int layerY = Math.max(0, Math.min(cb.sizeY - 1, d.getInt("layerY")));

        if (mode == 0) {
            // Full projection paste: compute targetPos so origin matches (originX, originY, originZ) with anchor (0,0,0)
            BlockPos originPos = new BlockPos(originX, originY, originZ);
            long est = ignoreAir ? cb.getNonAirCount() : cb.getVolume();
            if (est > SculptHistory.TICK_SLICE_THRESHOLD || cb.getVolume() > 500_000L) {
                LargeEditScheduler.enqueuePaste(player, level, cb, originPos, rotY, flipX, flipZ,
                        ignoreAir, false, null, BlockPos.ZERO);
                syncState(player, "已启动分帧一键粘贴整座投影（约 " + est + " 格，支持完整撤销）", false);
                return;
            }
            SculptHistory.EditBatch batch = newBatch(player, level);
            cb.paste(batch, level, originPos, rotY, flipX, flipZ, ignoreAir, player.isCreative(), BlockPos.ZERO);
            int placed = batch.commit(player, "投影一键粘贴整座: " + session.clipboardName);
            syncState(player, "投影粘贴完成（放置 " + placed + " 格" + batch.pasteReport() + "）", false);
            return;
        }

        int yStart = (mode == 1) ? layerY : 0;
        int yEnd = layerY;
        SculptHistory.EditBatch batch = newBatch(player, level);
        BlockPos.MutableBlockPos worldPos = new BlockPos.MutableBlockPos();
        for (int pass = 0; pass < 2; pass++) {
            boolean deferredPass = (pass == 1);
            for (int dy = yStart; dy <= yEnd; dy++) {
                for (int dz = 0; dz < cb.sizeZ; dz++) {
                    for (int dx = 0; dx < cb.sizeX; dx++) {
                        if (ignoreAir && cb.isAirAt(dx, dy, dz)) continue;
                        BlockState st = cb.getBlock(dx, dy, dz);
                        if (ignoreAir && st.isAir()) continue;
                        if (BlueprintPlacement.isDeferredPlacement(st) != deferredPass) continue;
                        BlockPos t = TransformUtil.apply(dx, dy, dz, rotY, flipX, flipZ);
                        worldPos.set(originX + t.getX(), originY + t.getY(), originZ + t.getZ());
                        BlockState transformed = TransformUtil.transformBlockState(st, rotY, flipX, flipZ);
                        CompoundTag beNbt = cb.getBlockEntity(dx, dy, dz);
                        batch.pasteBlock(worldPos, transformed, beNbt, rotY != 0 || flipX || flipZ, false);
                    }
                }
            }
        }
        String desc = (mode == 1)
                ? ("投影补全第 " + (layerY + 1) + " 层: " + session.clipboardName)
                : ("投影补全 1~" + (layerY + 1) + " 层: " + session.clipboardName);
        int placed = batch.commit(player, desc);
        syncState(player, "已完成" + desc + "（更新 " + placed + " 格" + batch.pasteReport() + "）", false);
    }

    public static void syncLoanState(ServerPlayer player, ProjectionLoanStorage loans) {
        UUID id = player.getUUID();
        ProjectionLoanStorage.SettlementTx unresolved = loans.getUnresolvedTransaction(id);
        SculptNetwork.sendToPlayer(player, new S2CLoanStatePacket(
                loans.getCreditLimit(),
                loans.getTotalDebt(id),
                player.hasPermissions(2),
                loans.getDebtsCopy(id),
                unresolved != null ? unresolved.txId() : "",
                unresolved != null ? unresolved.reason() : ""
        ));
    }

    public record RepayOutcome(
            boolean paused,
            boolean replayed,
            int totalPaid,
            int typesPaid,
            String message,
            boolean isError
    ) {}

    /**
     * Transactional server-side repayment settlement shared by network handler and unit tests.
     * - Enforces replay deduplication by clientReqId and blocks blind retries when an UNCERTAIN tx exists.
     * - Creates a persisted server-side transaction ID before every inventory debit.
     * - Verifies exact returned debit count before crediting the ledger.
     * - Never falls back to vanilla or treats INCOMPLETE/UNCERTAIN PocketPages failures as 0 stock.
     */
    static RepayOutcome executeRepaySettlement(ServerPlayer player, ProjectionLoanStorage loans,
                                               @Nullable String specificId, @Nullable String clientReqId) {
        UUID pid = player.getUUID();
        String reqId = clientReqId != null ? clientReqId : "";

        if (loans.isRequestReplayed(pid, reqId)) {
            return new RepayOutcome(false, true, 0, 0, "该笔还款请求已处理，已自动拦截重复提交", false);
        }

        ProjectionLoanStorage.SettlementTx stuck = loans.getUnresolvedTransaction(pid);
        if (stuck != null) {
            return new RepayOutcome(true, false, 0, 0,
                    "存在未对账事务 [" + stuck.txId() + "]（" + stuck.reason()
                            + "），已暂停结算并保留欠款，请核对后由 OP 确认对账", true);
        }

        Map<String, Integer> debts = loans.getDebtsCopy(pid);
        if (debts.isEmpty()) {
            return new RepayOutcome(false, false, 0, 0, "你当前没有未还清的投影贷款！", false);
        }

        int totalPaid = 0;
        int typesPaid = 0;
        long totalLockedHint = 0L;
        long totalNestedHint = 0L;

        for (Map.Entry<String, Integer> entry : debts.entrySet()) {
            String blockId = entry.getKey();
            int owed = entry.getValue();
            if (owed <= 0) continue;
            if (specificId != null && !specificId.isEmpty() && !specificId.equals(blockId)) continue;

            net.minecraft.world.item.Item item = com.worldsculpt.common.BlockItemResolver.resolveItemFromKey(blockId);
            if (item == net.minecraft.world.item.Items.AIR) continue;

            // Server generates a unique persisted txId before touching inventory
            ProjectionLoanStorage.SettlementTx tx = loans.beginTransaction(pid, "", "REPAY", blockId, owed);
            if (tx == null) {
                return new RepayOutcome(true, false, totalPaid, typesPaid,
                        "检测到并发或未对账结算事务，已暂停本轮还款并保留剩余欠款", true);
            }

            PlayerInventoryHelper.ConsumeResult res = PlayerInventoryHelper.consumeForLoan(player, item, owed, true);

            if (res.status() == PlayerInventoryHelper.Status.INCOMPLETE) {
                // Guaranteed 0 debit happened: abort pending tx, keep all debt intact, pause settlement!
                loans.abortIncompleteTransaction(pid, tx.txId());
                WorldSculptMod.LOGGER.warn("Projection loan repay paused (INCOMPLETE) tx={} player={} block={}: {}",
                        tx.txId(), pid, blockId, res.message());
                String prefix = totalPaid > 0 ? ("已先还清 " + totalPaid + " 个；") : "";
                return new RepayOutcome(true, false, totalPaid, typesPaid,
                        prefix + "库存状态不完整，已暂停结算并保留欠款: " + res.message(), true);
            }

            if (res.status() == PlayerInventoryHelper.Status.UNCERTAIN) {
                // Ambiguous outcome during debit: persist UNCERTAIN, prohibit blind retry!
                loans.markTransactionUncertain(pid, tx.txId(), res.message());
                WorldSculptMod.LOGGER.error("Projection loan repay UNCERTAIN tx={} player={} block={} reqAmount={}: {}",
                        tx.txId(), pid, blockId, owed, res.message());
                return new RepayOutcome(true, false, totalPaid, typesPaid,
                        "扣款结果不明（事务 " + tx.txId() + "），已暂停结算并保留欠款等待对账，请勿盲目重试: " + res.message(), true);
            }

            // Status.OK: strictly verify actual returned debit count before settling ledger
            int actualConsumed = res.consumed();
            if (actualConsumed < 0 || actualConsumed > owed) {
                loans.markTransactionUncertain(pid, tx.txId(),
                        "异常扣除返回值 " + actualConsumed + "（欠款 " + owed + "）");
                WorldSculptMod.LOGGER.error("Projection loan repay abnormal count tx={} player={} block={} actual={} owed={}",
                        tx.txId(), pid, blockId, actualConsumed, owed);
                return new RepayOutcome(true, false, totalPaid, typesPaid,
                        "扣款返回值异常（事务 " + tx.txId() + "），已暂停结算等待对账", true);
            }

            if (actualConsumed > 0) {
                int paid = loans.applyRepayment(pid, blockId, actualConsumed);
                totalPaid += paid;
                if (paid > 0) typesPaid++;
                loans.completeTransaction(pid, tx.txId(), "");
            } else {
                loans.abortIncompleteTransaction(pid, tx.txId());
                totalLockedHint += res.lockedMatchedHint();
                totalNestedHint += res.nestedReadOnlyHint();
            }
        }

        // Record outer clientReqId once the entire request finished cleanly without INCOMPLETE/UNCERTAIN
        if (totalPaid > 0 && !reqId.isEmpty()) {
            loans.recordCompletedRequestId(pid, reqId);
        }

        if (totalPaid > 0) {
            int rem = loans.getTotalDebt(pid);
            return new RepayOutcome(false, false, totalPaid, typesPaid,
                    "已成功还款 " + totalPaid + " 个方块（" + typesPaid + " 种材质），剩余总欠款: " + rem, false);
        }
        if (totalLockedHint > 0) {
            return new RepayOutcome(false, false, 0, 0,
                    "检测到对应材料均位于已锁定槽位或冻结页中（" + totalLockedHint + " 个），无法自动扣除，请先解锁后再还款", true);
        }
        if (totalNestedHint > 0) {
            return new RepayOutcome(false, false, 0, 0,
                    "检测到 PocketPages 隐藏页潜影盒中含有该材料（" + totalNestedHint + " 个），无法直接安全写回，请取出到普通格或副手后再还款", true);
        }
        return new RepayOutcome(false, false, 0, 0,
                "背包/分页中未找到可扣除的对应材料", true);
    }

    private static void handleProjectionLoanPlace(ServerPlayer player, ServerLevel level, CompoundTag d) {
        if (level.getServer() == null) return;
        if (!ServerEvents.placementMode(player.gameMode.getGameModeForPlayer())) {
            syncState(player, "仅生存或创造模式可放置投影", true);
            return;
        }
        UUID pid = player.getUUID();
        String reqId = d.getString("reqId");
        if (reqId.isBlank() || reqId.length() > 64 || (!d.contains("chain", Tag.TAG_LIST) && !d.contains("pos", Tag.TAG_LONG))) return;
        ProjectionLoanStorage loans = ProjectionLoanStorage.get(level.getServer());

        if (loans.isRequestReplayed(pid, reqId)) {
            syncLoanState(player, loans);
            syncState(player, "该次放置请求已处理，已拦截重复提交", false);
            return;
        }
        ProjectionLoanStorage.SettlementTx stuck = loans.getUnresolvedTransaction(pid);
        if (stuck != null) {
            syncLoanState(player, loans);
            syncState(player, "存在未对账事务 [" + stuck.txId() + "]，已暂停投影扣款与贷款，请由 OP 确认对账", true);
            return;
        }

        // Branch 1: Same-Material Magic-Wand Chain Fill ("chain" list of up to 256 same-block targets)
        if (d.contains("chain", 9)) {
            handleProjectionLoanChainPlace(player, level, loans, d, reqId);
            return;
        }

        BlockPos pos = BlockPos.of(d.getLong("pos"));
        String stateStr = d.getString("state");
        if (!level.isInWorldBounds(pos)) {
            syncState(player, "目标位置超出世界高度范围", true);
            return;
        }
        double distSq = player.getEyePosition().distanceToSqr(pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5);
        double maxReach = player.isCreative() ? 64.0 : 12.0;
        if (distSq > maxReach * maxReach) {
            syncState(player, "目标方块距离过远（生存模式下需在 12 格以内）", true);
            return;
        }

        BlockState targetState;
        try {
            targetState = BlockStateParser.parseForBlock(
                    net.minecraft.core.registries.BuiltInRegistries.BLOCK.asLookup(), stateStr, false).blockState();
        } catch (Exception e) {
            syncState(player, "无效的投影方块状态: " + stateStr, true);
            return;
        }
        if (targetState.isAir()) {
            syncState(player, "该位置投影为空气，无需填充", true);
            return;
        }

        if (!level.isLoaded(pos) || !level.getWorldBorder().isWithinBounds(pos) || !level.mayInteract(player, pos)) {
            syncState(player, "目标区块尚未加载或无权在此放置", true);
            return;
        }
        if (loans.outstanding(level.dimension(),pos)) {
            syncState(player, "该位置已有未结清的贷款，请先还款或拆除", true);
            return;
        }
        BlockState current = level.getBlockState(pos);
        if (current.equals(targetState)) {
            syncState(player, "该格方块已经与投影完全一致", false);
            return;
        }

        // Case A: Same block, only facing/state differs -> adjust orientation/state in-place for free!
        if (current.getBlock() == targetState.getBlock()) {
            if (!player.isCreative() && (SurvivalProjectionFill.cost(current) != SurvivalProjectionFill.cost(targetState)
                    || current.hasBlockEntity() || current.getFluidState().getType() != targetState.getFluidState().getType()
                    || current.hasProperty(net.minecraft.world.level.block.state.properties.BlockStateProperties.DOUBLE_BLOCK_HALF)
                    || current.hasProperty(net.minecraft.world.level.block.state.properties.BlockStateProperties.BED_PART))) {
                syncState(player, "修正涉及材料、含水、双格或方块数据，请手动调整", true);
                return;
            }
            if (!(player.isCreative() ? level.setBlock(pos, targetState, Block.UPDATE_ALL)
                    : SurvivalProjectionFill.placeSingle(player, level, pos, targetState, current))) {
                syncState(player, "方块朝向/状态修改失败（可能受保护区或权限限制）", true);
                return;
            }
            syncState(player, "已自动修正朝向/状态: " + targetState.getBlock().getName().getString(), false);
            return;
        }

        // Case B: Occupied by another solid non-replaceable block
        if (!current.isAir() && !current.canBeReplaced()) {
            syncState(player, "该格已有其他方块 (" + current.getBlock().getName().getString() + ")，请先挖掉再填充", true);
            return;
        }

        // Case C: Creative mode -> free instant placement
        if (player.isCreative()) {
            SculptHistory.EditBatch batch = newBatch(player, level);
            batch.setBlock(pos, targetState);
            int placed = batch.commit(player, "投影快捷放置: " + targetState.getBlock().getName().getString());
            if (placed <= 0) {
                syncState(player, "方块放置失败（可能受保护区或区块状态限制）", true);
                return;
            }
            syncState(player, "已放置投影方块: " + targetState.getBlock().getName().getString(), false);
            return;
        }

        // Case D: Survival mode -> validate obtainable item, compute exact multi-unit cost, debit first then loan deficit
        Block targetBlock = targetState.getBlock();
        net.minecraft.world.item.Item blockItem = com.worldsculpt.common.BlockItemResolver.resolveSurvivalItem(
                targetBlock, level.enabledFeatures());
        if (blockItem == net.minecraft.world.item.Items.AIR) {
            syncState(player, "「" + targetBlock.getName().getString()
                    + "」在生存模式下不可直接获取或需多件组合，请手动放置（未产生贷款）", true);
            return;
        }
        if (targetBlock instanceof net.minecraft.world.level.block.DoorBlock
                || targetBlock instanceof net.minecraft.world.level.block.BedBlock
                || targetBlock instanceof net.minecraft.world.level.block.DoublePlantBlock) {
            syncState(player, "双格方块（门/床/高花）请使用「生存一键填充」或手动放置，避免只放出一半", true);
            return;
        }

        BlockState placeState = com.worldsculpt.common.BlockItemResolver.stripWaterlogged(targetState);
        int unitCost = com.worldsculpt.common.BlockItemResolver.cost(placeState);
        String blockId = com.worldsculpt.common.BlockItemResolver.canonicalKey(targetBlock);
        String itemDisp = blockItem.getDescription().getString();

        ProjectionLoanStorage.SettlementTx tx = loans.beginTransaction(pid, reqId, "PLACE", blockId, unitCost);
        if (tx == null) {
            syncLoanState(player, loans);
            syncState(player, "检测到重复或并发事务，已暂停放置", true);
            return;
        }

        PlayerInventoryHelper.ConsumeResult res = PlayerInventoryHelper.consumeForLoan(player, blockItem, unitCost, true);

        if (res.status() == PlayerInventoryHelper.Status.INCOMPLETE) {
            loans.abortIncompleteTransaction(pid, tx.txId());
            syncLoanState(player, loans);
            syncState(player, "库存检测未完成，已暂停放置与记账: " + res.message(), true);
            return;
        }
        if (res.status() == PlayerInventoryHelper.Status.UNCERTAIN) {
            loans.markTransactionUncertain(pid, tx.txId(), res.message());
            WorldSculptMod.LOGGER.error("Projection loan place UNCERTAIN tx={} player={} block={}: {}",
                    tx.txId(), pid, blockId, res.message());
            syncLoanState(player, loans);
            syncState(player, "扣款结果不明（事务 " + tx.txId() + "），已暂停放置等待对账", true);
            return;
        }

        int consumed = res.consumed();
        if (consumed < 0 || consumed > unitCost) {
            loans.markTransactionUncertain(pid, tx.txId(), "异常扣除返回值: " + consumed + "/" + unitCost);
            syncLoanState(player, loans);
            syncState(player, "扣款数量异常（事务 " + tx.txId() + "），已暂停放置等待对账", true);
            return;
        }

        int deficit = unitCost - consumed;
        if (deficit > 0 && !loans.canBorrow(pid, deficit)) {
            if (consumed > 0) refundPlayerItems(player, blockItem, consumed);
            loans.abortIncompleteTransaction(pid, tx.txId());
            syncLoanState(player, loans);
            String extra = res.lockedMatchedHint() > 0 ? "（你有匹配材料被锁定在槽位/冻结页中）"
                    : (res.nestedReadOnlyHint() > 0 ? "（PocketPages 隐藏页潜影盒中检测到材料，请取出使用）" : "");
            syncState(player, "信用额度已满 (" + loans.getTotalDebt(pid) + "/" + loans.getCreditLimit()
                    + ")！" + extra + "请先在「贷款账本」还款，或由 OP 调高额度", true);
            return;
        }

        if (!SurvivalProjectionFill.placeSingle(player, level, pos, placeState, null)) {
            if (consumed > 0) refundPlayerItems(player, blockItem, consumed);
            loans.abortIncompleteTransaction(pid, tx.txId());
            syncLoanState(player, loans);
            syncState(player, "方块放置失败（可能受保护区或权限限制）"
                    + (consumed > 0 ? ("，已自动退还 " + consumed + " 个「" + itemDisp + "」") : "，未产生贷款"), true);
            return;
        }

        if (deficit > 0) {
            loans.recordLoan(pid, level.dimension(), pos, blockId, deficit, consumed, null);
        }
        loans.completeTransaction(pid, tx.txId(), reqId);
        syncLoanState(player, loans);

        if (deficit == 0) {
            syncState(player, "已消耗背包放置: " + itemDisp + (unitCost > 1 ? (" ×" + unitCost) : ""), false);
        } else {
            String limStr = loans.getCreditLimit() <= 0 ? "不限" : String.valueOf(loans.getCreditLimit());
            syncState(player, "§e已贷款放置 " + itemDisp + (consumed > 0 ? ("（背包 " + consumed + " + 贷 " + deficit + "）") : (" ×" + deficit))
                    + "（总欠款 " + loans.getTotalDebt(pid) + "/" + limStr + "）", false);
        }
    }

    static void refundPlayerItems(ServerPlayer player, net.minecraft.world.item.Item item, int count) {
        if (item == null || item == net.minecraft.world.item.Items.AIR || count <= 0) return;
        int maxStack = Math.max(1, item.getMaxStackSize());
        int left = count;
        while (left > 0) {
            int chunk = Math.min(left, maxStack);
            net.minecraft.world.item.ItemStack stack = new net.minecraft.world.item.ItemStack(item, chunk);
            if (!player.getInventory().add(stack) && !stack.isEmpty()) {
                player.drop(stack, false);
            }
            left -= chunk;
        }
        player.getInventory().setChanged();
        if (player.inventoryMenu != null) {
            player.inventoryMenu.broadcastChanges();
        }
    }

    static void refundPlayerExactStack(ServerPlayer player, net.minecraft.world.item.ItemStack template, int count) {
        if (template == null || template.isEmpty() || count <= 0) return;
        int maxStack = Math.max(1, template.getMaxStackSize());
        int left = count;
        while (left > 0) {
            int chunk = Math.min(left, maxStack);
            net.minecraft.world.item.ItemStack stack = template.copyWithCount(chunk);
            if (!player.getInventory().add(stack) && !stack.isEmpty()) {
                player.drop(stack, false);
            }
            left -= chunk;
        }
        player.getInventory().setChanged();
        if (player.inventoryMenu != null) {
            player.inventoryMenu.broadcastChanges();
        }
    }

    private static void handleProjectionLoanChainPlace(ServerPlayer player, ServerLevel level,
                                                       ProjectionLoanStorage loans, CompoundTag d, String reqId) {
        UUID pid = player.getUUID();
        ListTag chainTag = d.getList("chain", 10);
        if (chainTag.isEmpty()) {
            syncState(player, "连锁补齐目标列表为空", true);
            return;
        }

        double maxReach = player.isCreative() ? 96.0 : 40.0;
        double maxReachSq = maxReach * maxReach;
        Block requiredBlock = null;
        List<BlockPos> validPos = new ArrayList<>();
        List<BlockState> validStates = new ArrayList<>();
        Set<BlockPos> seen = new HashSet<>();

        int limit = Math.min(256, chainTag.size());
        for (int i = 0; i < limit; i++) {
            CompoundTag item = chainTag.getCompound(i);
            if (!item.contains("pos", Tag.TAG_LONG)) continue;
            BlockPos bp = BlockPos.of(item.getLong("pos"));
            if (!level.isInWorldBounds(bp) || !level.isLoaded(bp) || !seen.add(bp)
                    || !level.getWorldBorder().isWithinBounds(bp) || !level.mayInteract(player, bp)) continue;
            if (player.getEyePosition().distanceToSqr(bp.getX() + 0.5, bp.getY() + 0.5, bp.getZ() + 0.5) > maxReachSq) {
                continue;
            }
            BlockState st;
            try {
                st = BlockStateParser.parseForBlock(
                        net.minecraft.core.registries.BuiltInRegistries.BLOCK.asLookup(), item.getString("state"), false).blockState();
            } catch (Exception e) {
                continue;
            }
            if (st.isAir()) continue;
            if (requiredBlock == null) requiredBlock = st.getBlock();
            else if (st.getBlock() != requiredBlock) continue; // Strictly enforce same-material!

            BlockState cur = level.getBlockState(bp);
            if (loans.outstanding(level.dimension(),bp) || !cur.isAir() && !cur.canBeReplaced()) continue;
            validPos.add(bp);
            validStates.add(st);
        }

        if (validPos.isEmpty() || requiredBlock == null) {
            syncState(player, "没有可连锁补齐的缺失同材质方块", true);
            return;
        }

        String dispName = requiredBlock.getName().getString();
        if (player.isCreative()) {
            SculptHistory.EditBatch batch = newBatch(player, level);
            for (int i = 0; i < validPos.size(); i++) {
                batch.setBlock(validPos.get(i), validStates.get(i));
            }
            int placed = batch.commit(player, "投影同材质连锁补齐: " + dispName + " x" + validPos.size());
            syncState(player, "已连锁补齐 " + dispName + " × " + placed + " 格（创造模式，支持撤销）", false);
            return;
        }

        net.minecraft.world.item.Item blockItem = com.worldsculpt.common.BlockItemResolver.resolveSurvivalItem(
                requiredBlock, level.enabledFeatures());
        if (blockItem == net.minecraft.world.item.Items.AIR) {
            syncState(player, "「" + dispName + "」在生存模式下不可直接获取或需多件组合，请手动放置（未产生贷款）", true);
            return;
        }
        if (requiredBlock instanceof net.minecraft.world.level.block.DoorBlock
                || requiredBlock instanceof net.minecraft.world.level.block.BedBlock
                || requiredBlock instanceof net.minecraft.world.level.block.DoublePlantBlock) {
            syncState(player, "双格方块（门/床/高花）请使用「生存一键填充」或手动放置，不支持单格连锁", true);
            return;
        }

        String blockId = com.worldsculpt.common.BlockItemResolver.canonicalKey(requiredBlock);
        String itemDisp = blockItem.getDescription().getString();
        int[] cellCosts = new int[validStates.size()];
        int totalUnitsNeed = 0;
        for (int i = 0; i < validStates.size(); i++) {
            BlockState clean = com.worldsculpt.common.BlockItemResolver.stripWaterlogged(validStates.get(i));
            validStates.set(i, clean);
            cellCosts[i] = com.worldsculpt.common.BlockItemResolver.cost(clean);
            totalUnitsNeed += cellCosts[i];
        }

        ProjectionLoanStorage.SettlementTx tx = loans.beginTransaction(pid, reqId, "PLACE_CHAIN", blockId, totalUnitsNeed);
        if (tx == null) {
            syncLoanState(player, loans);
            syncState(player, "检测到重复或并发事务，已暂停连锁补齐", true);
            return;
        }

        PlayerInventoryHelper.ConsumeResult res = PlayerInventoryHelper.consumeForLoan(player, blockItem, totalUnitsNeed, true);

        if (res.status() == PlayerInventoryHelper.Status.INCOMPLETE) {
            loans.abortIncompleteTransaction(pid, tx.txId());
            syncLoanState(player, loans);
            syncState(player, "库存检测未完成，已暂停连锁补齐: " + res.message(), true);
            return;
        }
        if (res.status() == PlayerInventoryHelper.Status.UNCERTAIN) {
            loans.markTransactionUncertain(pid, tx.txId(), res.message());
            WorldSculptMod.LOGGER.error("Projection chain place UNCERTAIN tx={} player={} block={} need={}: {}",
                    tx.txId(), pid, blockId, totalUnitsNeed, res.message());
            syncLoanState(player, loans);
            syncState(player, "扣款结果不明（事务 " + tx.txId() + "），已暂停连锁补齐等待对账", true);
            return;
        }

        int consumed = res.consumed();
        if (consumed < 0 || consumed > totalUnitsNeed) {
            loans.markTransactionUncertain(pid, tx.txId(), "异常扣除返回值: " + consumed + "/" + totalUnitsNeed);
            syncLoanState(player, loans);
            syncState(player, "扣款数量异常（事务 " + tx.txId() + "），已暂停等待对账", true);
            return;
        }

        int creditLim = loans.getCreditLimit();
        int remainingInv = consumed;
        int actualPlaced = 0;
        int actualPaidUnits = 0;
        int actualBorrowedUnits = 0;
        int failedCount = 0;
        int skippedCredit = 0;

        for (int i = 0; i < validPos.size(); i++) {
            int cost = cellCosts[i];
            int fromInv = Math.min(remainingInv, cost);
            int deficit = cost - fromInv;
            if (deficit > 0 && !loans.canBorrow(pid, deficit)) {
                skippedCredit++;
                continue;
            }
            BlockPos bp = validPos.get(i);
            if (!SurvivalProjectionFill.placeSingle(player, level, bp, validStates.get(i), null)) {
                failedCount++;
                continue;
            }
            actualPlaced++;
            remainingInv -= fromInv;
            actualPaidUnits += fromInv;
            if (deficit > 0) {
                loans.recordLoan(pid, level.dimension(), bp, blockId, deficit, fromInv, null);
                actualBorrowedUnits += deficit;
            }
        }

        int refunded = remainingInv;
        if (refunded > 0) {
            refundPlayerItems(player, blockItem, refunded);
        }

        if (actualPlaced == 0) {
            loans.abortIncompleteTransaction(pid, tx.txId());
            syncLoanState(player, loans);
            if (skippedCredit > 0 && failedCount == 0) {
                syncState(player, "背包无可用「" + itemDisp + "」且信用额度已满 (" + loans.getTotalDebt(pid) + "/" + creditLim + ")，请先还款", true);
            } else {
                syncState(player, "连锁补齐全部放置失败（可能受保护区或权限限制）"
                        + (refunded > 0 ? ("，已自动退还 " + refunded + " 个「" + itemDisp + "」") : "，未产生贷款"), true);
            }
            return;
        }

        loans.completeTransaction(pid, tx.txId(), reqId);
        syncLoanState(player, loans);

        String limStr = creditLim <= 0 ? "不限" : String.valueOf(creditLim);
        String msg = "连锁补齐 " + itemDisp + " × " + actualPlaced + " 格（扣背包 " + actualPaidUnits
                + (actualBorrowedUnits > 0 ? (" + §e贷款 " + actualBorrowedUnits + "§r") : "") + "，总欠款 "
                + loans.getTotalDebt(pid) + "/" + limStr + "）";
        if (failedCount > 0) {
            msg += " §6[失败 " + failedCount + " 格" + (refunded > 0 ? ("，已退还 " + refunded) : "") + "]";
        }
        if (skippedCredit > 0) {
            msg += " §c[额度达上限，余 " + skippedCredit + " 格未放]";
        }
        syncState(player, msg, false);
    }

    private static void handleProjectionCountStock(ServerPlayer player, CompoundTag d) {
        ListTag idsTag = d.getList("ids", 8);
        boolean append = d.getBoolean("append");
        // Support up to 2048 distinct block IDs per batch (client chunks larger blueprints into multiple batches)
        int lim = Math.min(2048, idsTag.size());
        Map<net.minecraft.world.item.Item, List<String>> itemToBlockIds = new java.util.LinkedHashMap<>();
        for (int i = 0; i < lim; i++) {
            String blockId = idsTag.getString(i);
            net.minecraft.world.item.Item item = com.worldsculpt.common.BlockItemResolver.resolveItemFromKey(blockId);
            if (item == net.minecraft.world.item.Items.AIR) continue;
            itemToBlockIds.computeIfAbsent(item, k -> new ArrayList<>(1)).add(blockId);
        }

        PlayerInventoryHelper.BatchCountResult batchRes =
                PlayerInventoryHelper.countPlainItemsBatch(player, itemToBlockIds.keySet());
        if (batchRes.status() != PlayerInventoryHelper.Status.OK) {
            SculptNetwork.sendToPlayer(player, new S2CMaterialStockPacket(
                    append, true, batchRes.message(), Map.of()));
            return;
        }

        Map<String, S2CMaterialStockPacket.StockEntry> stock = new java.util.LinkedHashMap<>();
        for (Map.Entry<net.minecraft.world.item.Item, PocketPagesAdapter.StockBreakdown> e : batchRes.stockByItem().entrySet()) {
            PocketPagesAdapter.StockBreakdown b = e.getValue();
            if (b.total() <= 0) continue;
            List<String> blockIds = itemToBlockIds.get(e.getKey());
            if (blockIds == null) continue;
            S2CMaterialStockPacket.StockEntry entry = new S2CMaterialStockPacket.StockEntry(b.available(), b.locked());
            for (String bid : blockIds) {
                stock.put(bid, entry);
            }
        }
        SculptNetwork.sendToPlayer(player, new S2CMaterialStockPacket(append, false, batchRes.advisory(), stock));
    }

    private static void handleProjectionShare(ServerPlayer player, ServerLevel level, CompoundTag d) {
        String fileName = d.getString("file");
        PlayerSession owner = getSession(player);
        if (fileName.isEmpty() || !fileName.equals(owner.projectionName)
                || owner.projectionSource == null || owner.projectionSource != owner.clipboard) {
            syncState(player, "请先重新激活当前蓝图投影再共享", true);
            return;
        }
        int shareOx = d.contains("ox") ? d.getInt("ox") : d.getInt("originX");
        int shareOy = d.contains("oy") ? d.getInt("oy") : d.getInt("originY");
        int shareOz = d.contains("oz") ? d.getInt("oz") : d.getInt("originZ");
        S2CSharedProjectionPacket pkt = new S2CSharedProjectionPacket(
                player.getScoreboardName(),
                fileName,
                shareOx, shareOy, shareOz,
                d.getInt("rotY"), d.getBoolean("flipX"), d.getBoolean("flipZ"),
                d.getInt("layerMode"), d.getInt("layerY"), d.getInt("phaseMode")
        );
        net.minecraft.world.scores.Team senderTeam = player.getTeam();
        int sent = 0;
        if (senderTeam != null) {
            for (ServerPlayer other : level.players()) {
                if (other == player) continue;
                if (senderTeam.equals(other.getTeam())) {
                    getSession(other).invite(player, owner.projectionId);
                    SculptNetwork.sendToPlayer(other, pkt);
                    sent++;
                }
            }
            syncState(player, sent > 0
                    ? ("已向同队伍[" + senderTeam.getName() + "]同维度 " + sent + " 位队友共享蓝图投影「" + fileName + "」")
                    : ("同维度当前没有同队伍[" + senderTeam.getName() + "]的在线队友"), sent == 0);
        } else {
            double maxDistSq = 64.0 * 64.0;
            for (ServerPlayer other : level.players()) {
                if (other == player) continue;
                if (other.getTeam() != null) continue;
                if (other.distanceToSqr(player) <= maxDistSq) {
                    getSession(other).invite(player, owner.projectionId);
                    SculptNetwork.sendToPlayer(other, pkt);
                    sent++;
                }
            }
            syncState(player, sent > 0
                    ? ("未加入队伍，已仅向周围 64 格内 " + sent + " 位玩家共享投影「" + fileName + "」（建议用 /team 组队精准共享）")
                    : ("你尚未加入队伍，且周围 64 格内没有可接收玩家（请先用 /team 加入队伍）"), sent == 0);
        }
    }

    private static void handleSplineApply(ServerPlayer player, ServerLevel level, PlayerSession session, CompoundTag d) {
        List<BlockPos> points = new ArrayList<>();
        if (d.contains("pointsLong", 12)) {
            for (long packed : d.getLongArray("pointsLong")) {
                points.add(BlockPos.of(packed));
            }
        }
        if (points.size() < 2) {
            syncState(player, "样条曲线至少需要 2 个控制点（左键添加控制点，右键生成）", true);
            return;
        }

        int mode = d.getInt("mode");
        int width = Math.max(1, Math.min(31, d.getInt("width")));
        int height = Math.max(1, Math.min(32, d.getInt("height")));
        boolean hollow = d.getBoolean("hollow");
        boolean scatter = d.getBoolean("scatter");
        String patternStr = d.getString("pattern");

        SculptHistory.EditBatch batch = newBatch(player, level);
        if (mode == SplineUtil.MODE_SWEEP) {
            if (session.clipboard == null) {
                syncState(player, "截面放样需要先复制一段建筑横截面到剪贴板（选区 → Ctrl+C）！", true);
                return;
            }
            SculptClipboard cb = session.clipboard;
            List<SplineUtil.SweepVoxel> swept = SplineUtil.generateSweep(
                    points, cb.sizeX, cb.sizeY, cb.sizeZ,
                    (sx, sy, sz) -> !cb.isAirAt(sx, sy, sz),
                    250_000);
            for (SplineUtil.SweepVoxel sv : swept) {
                BlockState st = cb.getBlock(sv.srcX(), sv.srcY(), sv.srcZ());
                if (!st.isAir()) {
                    batch.setBlock(sv.worldPos(), TransformUtil.transformBlockState(st, sv.rotStepsY(), false, false));
                }
            }
            int count = batch.commit(player, "样条截面放样 (" + points.size() + "点)");
            syncState(player, "已完成截面放样（" + count + " 格，可撤销）", false);
            return;
        }

        SculptPattern pat = SculptPattern.parse(patternStr);
        Random rnd = new Random();
        int refY = points.get(0).getY();
        List<BlockPos> path = SplineUtil.generatePathBlocks(
                points, mode, width, height, hollow, scatter,
                (wx, wz) -> findLocalSurfaceY(level, wx, refY, wz, 24),
                250_000);
        for (BlockPos p : path) {
            batch.setBlock(p, pat.sample(rnd));
        }
        String label = mode == SplineUtil.MODE_ROAD ? "贴地样条道路" : "3D样条桥墙";
        int count = batch.commit(player, label + " (" + points.size() + "点, 宽" + width + ")");
        syncState(player, "已生成" + label + "（" + count + " 格，可撤销）", false);
    }

    private static void handleFloodFillApply(ServerPlayer player, ServerLevel level, CompoundTag d) {
        BlockPos start = BlockPos.of(d.getLong("pos"));
        int mode = d.getInt("mode"); // 0 = Flood Fill Water, 1 = Connected Drain Water
        int radius = Math.max(4, Math.min(64, d.getInt("radius")));
        int depth = d.contains("depth") ? Math.max(1, Math.min(32, d.getInt("depth"))) : (mode == 0 ? 8 : 16);
        boolean clearPlants = !d.contains("clearPlants") || d.getBoolean("clearPlants");
        boolean clearWaterlogged = d.getBoolean("clearWaterlogged");
        int maxRadSq = radius * radius;
        int maxBlocks = 25_000;

        SculptHistory.EditBatch batch = newBatch(player, level);
        ArrayDeque<BlockPos> queue = new ArrayDeque<>();
        Set<BlockPos> visited = new HashSet<>();

        if (mode == 0) {
            // Horizontal + downward flood fill water capped at start.getY() and depth
            queue.add(start);
            visited.add(start);
            int waterY = start.getY();
            int minY = Math.max(level.getMinBuildHeight(), waterY - depth + 1);
            BlockState water = Blocks.WATER.defaultBlockState();
            int filled = 0;
            boolean hitBoundary = false;
            while (!queue.isEmpty() && filled < maxBlocks) {
                BlockPos cur = queue.poll();
                if (!level.isInWorldBounds(cur) || cur.getY() > waterY || cur.getY() < minY) continue;
                int dx = cur.getX() - start.getX(), dz = cur.getZ() - start.getZ();
                if (dx * dx + dz * dz > maxRadSq) {
                    hitBoundary = true;
                    continue;
                }
                BlockState st = level.getBlockState(cur);
                if (!st.isAir() && !st.canBeReplaced() && st.getBlock() != Blocks.WATER) continue;

                if (st.getBlock() != Blocks.WATER) {
                    batch.setBlock(cur, water);
                    filled++;
                }
                BlockPos[] nexts = {cur.north(), cur.south(), cur.east(), cur.west(), cur.below()};
                for (BlockPos n : nexts) {
                    if (n.getY() >= minY && visited.add(n)) queue.add(n);
                }
            }
            int committed = batch.commit(player, "注水 (" + filled + " 格, Y=" + waterY + ")");
            String warn = hitBoundary ? "（已达半径边界截断，若需撤销可一键回退）" : "（支持撤销）";
            syncState(player, "注水完成：填充 " + committed + " 格水源，深度上限 " + depth + " 格" + warn, false);
        } else {
            // Connected-domain 6-neighbor BFS drain: ONLY drains the connected water body clicked!
            // Never jumps through walls into neighboring pools, aquariums, or unrelated waterlogged decor!
            BlockPos seed = findDrainSeed(level, start, clearPlants, clearWaterlogged);
            if (seed == null) {
                syncState(player, "准星处及相邻格未检测到可抽取的水域，未修改任何方块", true);
                return;
            }
            queue.add(seed);
            visited.add(seed);
            BlockState air = Blocks.AIR.defaultBlockState();
            int drained = 0;
            int minY = Math.max(level.getMinBuildHeight(), seed.getY() - depth);
            int maxY = Math.min(level.getMaxBuildHeight() - 1, seed.getY() + depth);
            while (!queue.isEmpty() && drained < maxBlocks) {
                BlockPos cur = queue.poll();
                if (!level.isInWorldBounds(cur) || cur.getY() < minY || cur.getY() > maxY) continue;
                int dx = cur.getX() - seed.getX(), dz = cur.getZ() - seed.getZ();
                if (dx * dx + dz * dz > maxRadSq) continue;
                BlockState st = level.getBlockState(cur);
                if (!isDrainableBlock(st, clearPlants, clearWaterlogged)) continue;

                if (st.getBlock() == Blocks.WATER || isWaterPlant(st)) {
                    batch.setBlock(cur, air);
                    drained++;
                } else if (clearWaterlogged
                        && st.hasProperty(net.minecraft.world.level.block.state.properties.BlockStateProperties.WATERLOGGED)
                        && st.getValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.WATERLOGGED)) {
                    if (batch.editProperties(cur, st.setValue(
                            net.minecraft.world.level.block.state.properties.BlockStateProperties.WATERLOGGED, false))) drained++;
                }

                BlockPos[] nexts = {cur.north(), cur.south(), cur.east(), cur.west(), cur.above(), cur.below()};
                for (BlockPos n : nexts) {
                    if (n.getY() >= minY && n.getY() <= maxY && visited.add(n)) {
                        queue.add(n);
                    }
                }
            }
            int committed = batch.commit(player, "连通抽水 (" + drained + " 格)");
            syncState(player, "连通抽水完成：清除 " + committed + " 格连通水域"
                    + (clearWaterlogged ? "（含解水）" : "（已保护含水装饰方块）") + "，支持撤销", false);
        }
    }

    private static boolean isWaterPlant(BlockState st) {
        Block b = st.getBlock();
        return b == Blocks.KELP || b == Blocks.KELP_PLANT || b == Blocks.SEAGRASS || b == Blocks.TALL_SEAGRASS;
    }

    private static boolean isDrainableBlock(BlockState st, boolean clearPlants, boolean clearWaterlogged) {
        if (st.getBlock() == Blocks.WATER) return true;
        if (clearPlants && isWaterPlant(st)) return true;
        return clearWaterlogged
                && st.hasProperty(net.minecraft.world.level.block.state.properties.BlockStateProperties.WATERLOGGED)
                && st.getValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.WATERLOGGED);
    }

    @javax.annotation.Nullable
    private static BlockPos findDrainSeed(ServerLevel level, BlockPos start, boolean clearPlants, boolean clearWaterlogged) {
        if (isDrainableBlock(level.getBlockState(start), clearPlants, clearWaterlogged)) return start;
        for (Direction dir : Direction.values()) {
            BlockPos n = start.relative(dir);
            if (level.isInWorldBounds(n) && isDrainableBlock(level.getBlockState(n), clearPlants, clearWaterlogged)) {
                return n;
            }
        }
        return null;
    }

    private static void handleNatureGenApply(ServerPlayer player, ServerLevel level, CompoundTag d) {
        BlockPos origin = BlockPos.of(d.getLong("pos"));
        int type = d.getInt("type");
        int size = Math.max(4, Math.min(28, d.getInt("size")));
        long seed = d.getLong("seed");
        String trunkPatStr = d.getString("trunkPattern");
        String leafStr = d.getString("leafBlock");

        SculptPattern trunkPat = SculptPattern.parse(trunkPatStr);
        BlockState leafState = Blocks.SPRUCE_LEAVES.defaultBlockState();
        try {
            if (!leafStr.isEmpty()) {
                leafState = BlockStateParser.parseForBlock(
                        net.minecraft.core.registries.BuiltInRegistries.BLOCK.asLookup(), leafStr, false).blockState();
                if (leafState.hasProperty(net.minecraft.world.level.block.LeavesBlock.PERSISTENT)) {
                    leafState = leafState.setValue(net.minecraft.world.level.block.LeavesBlock.PERSISTENT, true);
                }
            }
        } catch (Exception ignored) {}

        List<NatureGenUtil.GenVoxel> voxels = NatureGenUtil.generate(type, size, seed);
        SculptHistory.EditBatch batch = newBatch(player, level);
        Random rnd = new Random(seed);
        for (NatureGenUtil.GenVoxel v : voxels) {
            BlockPos wp = origin.offset(v.dx(), v.dy(), v.dz());
            if (!level.isInWorldBounds(wp)) continue;
            BlockState st = v.isTrunk() ? trunkPat.sample(rnd) : leafState;
            if (!st.isAir()) batch.setBlock(wp, st);
        }
        String[] names = {"自然雪松", "阔叶/樱花树", "古榕/奇木", "自然巨石"};
        String label = (type >= 0 && type < names.length) ? names[type] : "自然景物";
        int placed = batch.commit(player, "生态生成: " + label);
        syncState(player, "已生成" + label + "（" + placed + " 格，支持撤销）", false);
    }

    private static void handleGradientFillApply(ServerPlayer player, ServerLevel level, PlayerSession session, CompoundTag d) {
        SculptRegion reg = requireDefinedSelection(session);
        SculptPattern bottomPat = SculptPattern.parse(d.getString("bottomPattern"));
        SculptPattern topPat = SculptPattern.parse(d.getString("topPattern"));
        BlockPos min = reg.getMin();
        BlockPos max = reg.getMax();
        int minY = min.getY(), maxY = max.getY();
        int spanY = Math.max(1, maxY - minY);
        Random rnd = new Random();
        long seed = level.getSeed() ^ 0x517CC1B727220A95L;

        SculptHistory.EditBatch batch = newBatch(player, level);
        reg.forEachBlock(SculptHistory.MAX_CHANGED_BLOCKS, p -> {
            double t = (double) (p.getY() - minY) / spanY;
            double noise = (valueNoise3D(p.getX() * 0.22, p.getY() * 0.22, p.getZ() * 0.22, seed) - 0.5) * 0.35;
            double pTop = Math.max(0.0, Math.min(1.0, t + noise));
            BlockState st = (rnd.nextDouble() < pTop) ? topPat.sample(rnd) : bottomPat.sample(rnd);
            batch.setBlock(p, st);
        });
        int count = batch.commit(player, "高度渐变填充 (" + batch.getChangedCount() + " 格)");
        syncState(player, "高度渐变填充完成（" + count + " 格，支持撤销）", false);
    }

    private static void handleUndoToIndex(ServerPlayer player, int steps) {
        int n = Math.max(1, Math.min(25, steps));
        int done = 0;
        String lastDesc = "";
        for (int i = 0; i < n; i++) {
            if (LargeEditScheduler.hasActiveTask(player.getUUID())) break;
            String res = SculptHistory.undo(player);
            if (res == null) break;
            if (LargeEditScheduler.hasActiveTask(player.getUUID())) {
                syncState(player, "已回退 " + done + " 步，下一步" + res + "。后续步骤请完成后再选", false);
                return;
            }
            lastDesc = res;
            done++;
        }
        if (done > 0) {
            syncState(player, "已连续回退 " + done + " 步（最后撤销: " + lastDesc + "）", false);
        } else {
            syncState(player, "没有可撤销的历史记录", true);
        }
    }

    private static void handleProjectionLoanRepay(ServerPlayer player, CompoundTag d) {
        if (player.getServer() == null) return;
        ProjectionLoanStorage loans = ProjectionLoanStorage.get(player.getServer());
        String specificId = d.getString("blockId");
        String reqId = d.getString("reqId");
        RepayOutcome outcome = executeRepaySettlement(player, loans, specificId, reqId);
        syncLoanState(player, loans);
        syncState(player, outcome.message(), outcome.isError());
    }

    private static void handleProjectionLoanSetLimit(ServerPlayer player, CompoundTag d) {
        if (player.getServer() == null) return;
        if (!player.hasPermissions(2)) {
            syncState(player, "修改服务器投影贷款额度需要 OP 权限", true);
            return;
        }
        int newLimit = Math.max(0, Math.min(100_000, d.getInt("limit")));
        ProjectionLoanStorage loans = ProjectionLoanStorage.get(player.getServer());
        loans.setCreditLimit(newLimit);
        for (ServerPlayer sp : player.getServer().getPlayerList().getPlayers()) {
            syncLoanState(sp, loans);
        }
        String desc = newLimit <= 0 ? "不限额度 (0)" : (newLimit + " 格");
        syncState(player, "已将服务器投影贷款额度调整为: " + desc, false);
    }

    private static void handleProjectionLoanReconcile(ServerPlayer player, CompoundTag d) {
        if (player.getServer() == null) return;
        ProjectionLoanStorage loans = ProjectionLoanStorage.get(player.getServer());
        if (d != null && d.getBoolean("clearAll")) {
            if (!player.hasPermissions(2) && !player.isCreative()) {
                syncState(player, "清空投影贷款欠款需要 OP / 管理员权限或创造模式", true);
                return;
            }
            int cleared = loans.clearPlayerDebt(player.getUUID());
            syncLoanState(player, loans);
            WorldSculptMod.LOGGER.info("Player {} (op={}, creative={}) cleared own projection loan debt ({} units)",
                    player.getScoreboardName(), player.hasPermissions(2), player.isCreative(), cleared);
            syncState(player, cleared > 0
                    ? ("已清空投影贷款欠款（共 " + cleared + " 件）并解除全部锁定")
                    : "当前欠款已清空（无残留欠款或未结事务）", false);
            return;
        }
        if (!player.hasPermissions(2)) {
            syncState(player, "解除未对账结算锁定需要 OP 权限（请先核对服务端日志与背包库存）", true);
            return;
        }
        ProjectionLoanStorage.SettlementTx cleared = loans.reconcileClearTransaction(player.getUUID());
        syncLoanState(player, loans);
        if (cleared != null) {
            WorldSculptMod.LOGGER.info("OP {} reconciled loan settlement tx={} ({} {} x{})",
                    player.getScoreboardName(), cleared.txId(), cleared.kind(), cleared.blockId(), cleared.requestedAmount());
            syncState(player, "已确认对账并解除事务锁定 [" + cleared.txId() + "]", false);
        } else {
            syncState(player, "当前没有待对账的异常事务", false);
        }
    }

    private static void handleSchemDelete(ServerPlayer player, String fileName) {
        File file = SchemCodec.resolveExistingFile(fileName);
        if (file != null && file.exists() && file.delete()) {
            syncState(player, "已删除蓝图: " + file.getName(), false);
        } else {
            syncState(player, "删除蓝图失败", true);
        }
    }

    private static void handleSchemRandomStamp(ServerPlayer player, ServerLevel level, CompoundTag d) throws Exception {
        ListTag names = d.getList("names", 8);
        if (names.isEmpty()) {
            syncState(player, "请先在蓝图库勾选至少 1 个随机撒点蓝图", true);
            return;
        }
        Random rnd = new Random();
        String chosen = names.getString(rnd.nextInt(names.size()));
        File file = SchemCodec.resolveExistingFile(chosen);
        if (file == null || !file.exists()) {
            syncState(player, "蓝图不存在: " + chosen, true);
            return;
        }
        SculptClipboard cb = SchemCodec.readSchem(file);
        int rotSteps = d.getBoolean("randomRot") ? rnd.nextInt(4) : 0;
        BlockPos target = BlockPos.of(d.getLong("pos"));
        BlockPos anchor = new BlockPos(cb.sizeX / 2, 0, cb.sizeZ / 2);

        SculptHistory.EditBatch batch = newBatch(player, level);
        cb.paste(batch, level, target, rotSteps, false, false, true, false, anchor);
        batch.commit(player, "随机盖章: " + chosen);
        syncState(player, "已随机盖章: " + chosen + "（旋转 " + (rotSteps * 90) + "°）", false);
    }

    // ==================== PARAMETRIC 3D GEOMETRY, CURVES & EXTRUDE ====================

    private static void handleGeometryApply(ServerPlayer player, ServerLevel level, CompoundTag d) {
        GeometryParams gp = GeometryParams.fromTag(d.getCompound("geo"));
        SculptPattern pattern = SculptPattern.parse(d.getString("pattern"));
        List<BlockPos> points = gp.generate(GeometryParams.MAX_VOXELS+1);
        if (points.size()>GeometryParams.MAX_VOXELS) {
            syncState(player,"几何体超过 25 万格，请缩小尺寸或改为空心，未生成残缺部分",true);
            return;
        }
        Random rnd = new Random();

        SculptHistory.EditBatch batch = newBatch(player, level);
        for (BlockPos p : points) {
            BlockPos target = p;
            if (gp.shapeType == GeometryParams.SHAPE_LINE_CURVE && gp.terrainHug) {
                int topY = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, p.getX(), p.getZ()) - 1;
                target = new BlockPos(p.getX(), topY, p.getZ());
            }
            batch.setBlock(target, pattern.sample(rnd));
        }
        int affected = batch.commit(player, "生成3D几何/曲线 (" + batch.getChangedCount() + " 格)");
        syncState(player, "已生成立体几何/曲线（共 " + affected + " 格）", false);
    }

    private static void handleExtrudeApply(ServerPlayer player, ServerLevel level, CompoundTag d) {
        BlockPos start = BlockPos.of(d.getLong("pos"));
        Direction face = Direction.from3DDataValue(d.getInt("face"));
        int depth = Math.max(-24, Math.min(24, d.getInt("depth")));
        if (depth == 0) return;

        BlockState seedState = level.getBlockState(start);
        if (seedState.isAir()) return;

        Set<BlockPos> surface = ExtrudeUtil.findCoplanarSurface(
                level, start, face, ExtrudeUtil.DEFAULT_SERVER_SURFACE_LIMIT);
        List<BlockPos> targets = ExtrudeUtil.computeExtrudePositions(
                surface, face, depth, SculptHistory.MAX_CHANGED_BLOCKS);

        SculptHistory.EditBatch batch = newBatch(player, level);
        BlockState fillState = depth > 0 ? seedState : Blocks.AIR.defaultBlockState();
        for (BlockPos tp : targets) {
            batch.setBlock(tp, fillState);
        }
        int affected = batch.commit(player, "面推拉挤出 " + (depth > 0 ? "+" : "") + depth + " (" + batch.getChangedCount() + " 格)");
        syncState(player, "面推拉完成（共 " + affected + " 格）", false);
    }

    // ==================== RADIAL ARRAY (ROTATE COPIES) & 3D DEFORM ====================

    private static void handleRotateCopiesApply(ServerPlayer player, ServerLevel level, PlayerSession session, CompoundTag d) {
        SculptRegion region = requireDefinedSelection(session);
        DeformUtil.Params params = DeformUtil.Params.fromTag(d.getCompound("deform"));
        SculptClipboard snap = SculptClipboard.captureFromRegion(level, region, false);

        Map<BlockPos, BlockState> localSource = snap.extractNonAirStates();
        Map<BlockPos, BlockState> output = DeformUtil.computeRotateCopies(
                localSource, snap.sourceMin, snap.sizeX, snap.sizeY, snap.sizeZ, params, 300_000);

        SculptHistory.EditBatch batch = newBatch(player, level);
        for (Map.Entry<BlockPos, BlockState> e : output.entrySet()) {
            batch.setBlock(e.getKey(), e.getValue());
        }
        int affected = batch.commit(player, "环形旋转阵列×" + params.copyCount + " (" + batch.getChangedCount() + " 格)");
        syncState(player, "环形旋转阵列完成（共 " + params.copyCount + " 份，放置 " + affected + " 格）", false);
    }

    private static void handleDeformApply(ServerPlayer player, ServerLevel level, PlayerSession session, CompoundTag d) {
        SculptRegion region = requireDefinedSelection(session);
        DeformUtil.Params params = DeformUtil.Params.fromTag(d.getCompound("deform"));
        boolean clearOriginal = d.getBoolean("clearOriginal");
        SculptClipboard snap = SculptClipboard.captureFromRegion(level, region, false);

        Map<BlockPos, BlockState> localSource = snap.extractNonAirStates();
        Map<BlockPos, BlockState> output = DeformUtil.computeDeform(
                localSource, snap.sourceMin, snap.sizeX, snap.sizeY, snap.sizeZ, params, 300_000);

        SculptHistory.EditBatch batch = newBatch(player, level);
        if (clearOriginal) {
            BlockState air = Blocks.AIR.defaultBlockState();
            for (BlockPos rel : localSource.keySet()) batch.setBlock(snap.sourceMin.offset(rel), air);
        }
        for (Map.Entry<BlockPos, BlockState> e : output.entrySet()) {
            batch.setBlock(e.getKey(), e.getValue());
        }
        String[] modeNames = {"旋转阵列", "扭转", "锥化", "弯曲", "错切", "任意角旋转"};
        String mn = params.mode >= 0 && params.mode < modeNames.length ? modeNames[params.mode] : "变形";
        int affected = batch.commit(player, "3D" + mn + " (" + batch.getChangedCount() + " 格)");
        syncState(player, "3D " + mn + " 完成（共 " + affected + " 格）", false);
    }

    // ==================== AXIOM-STYLE SHATTER TOOL (破碎工具) ====================

    private static void handleShatterApply(ServerPlayer player, ServerLevel level, PlayerSession session, CompoundTag d) {
        ShatterUtil.Params sp = ShatterUtil.Params.fromTag(d.getCompound("shatter"));
        boolean applyToSelection = d.getBoolean("toSelection");
        int maskMode = d.getInt("mask");
        SculptPattern pattern = sp.useSelectedBlock ? SculptPattern.parse(d.getString("pattern")) : null;
        Random rnd = new Random();
        BlockState air = Blocks.AIR.defaultBlockState();

        SculptHistory.EditBatch batch = newBatch(player, level);

        if (applyToSelection) {
            SculptRegion region = requireDefinedSelection(session);
            region.forEachBlock(SculptHistory.MAX_CHANGED_BLOCKS, bp -> {
                BlockState st = level.getBlockState(bp);
                if (st.isAir()) return;
                if (ShatterUtil.isOnCrack(bp.getX(), bp.getY(), bp.getZ(), sp)) {
                    batch.setBlock(bp, sp.useSelectedBlock && pattern != null ? pattern.sample(rnd) : air);
                }
            });
            int affected = batch.commit(player, "选区破碎 (" + batch.getChangedCount() + " 格)");
            syncState(player, "选区破碎完成（裂纹影响 " + affected + " 格）", false);
            return;
        }

        BlockPos center = BlockPos.of(d.getLong("pos"));
        int radius = Math.max(1, Math.min(24, d.getInt("radius")));
        double rSq = (radius + 0.5) * (radius + 0.5);

        for (int dx = -radius; dx <= radius; dx++) {
            for (int dy = -radius; dy <= radius; dy++) {
                for (int dz = -radius; dz <= radius; dz++) {
                    if (sp.shape == ShatterUtil.SHAPE_SPHERE && (dx * dx + dy * dy + dz * dz > rSq)) continue;
                    BlockPos bp = center.offset(dx, dy, dz);
                    BlockState st = level.getBlockState(bp);
                    if (st.isAir()) continue;
                    if (!allowBrushMask(level, bp, maskMode)) continue;
                    if (ShatterUtil.isOnCrack(bp.getX(), bp.getY(), bp.getZ(), sp)) {
                        batch.setBlock(bp, sp.useSelectedBlock && pattern != null ? pattern.sample(rnd) : air);
                    }
                }
            }
        }
        int affected = batch.commit(player, "破碎笔刷 (" + batch.getChangedCount() + " 格)");
        syncState(player, "破碎工具生效（半径 " + radius + "，裂纹 " + affected + " 格）", false);
    }

    // ==================== 12 NATIVE TERRAIN SCULPTING BRUSHES ====================

    private static void handleBrushApply(ServerPlayer player, ServerLevel level, CompoundTag d) {
        BlockPos centerPos = BlockPos.of(d.getLong("pos"));
        if (LargeEditScheduler.hasActiveTask(player.getUUID())) return;
        int brushType = d.getInt("type");
        if (brushType == 13) {
            handleBiomeBrushApply(player, level, centerPos, d);
            return;
        }
        int radius = Math.max(1, Math.min(24, d.getInt("radius")));
        int maskMode = d.getInt("mask");
        int strength = Math.max(1, Math.min(brushType==11 ? 10 : 8, d.contains("strength") ? d.getInt("strength") : 2));
        String patternStr = d.getString("pattern");
        boolean maskSteep = d.getBoolean("maskSteep");
        boolean maskSurface = d.getBoolean("maskSurface");
        boolean maskTargetOnly = d.getBoolean("maskTargetOnly");
        boolean maskTerrainOnly = d.getBoolean("maskTerrainOnly");
        int illegalMode = d.contains("illegalMode") ? Math.max(0, Math.min(2, d.getInt("illegalMode"))) : 0; // 0=不生成, 1=物理沉降, 2=允许非法
        boolean gradientMode = d.getBoolean("gradientMode");
        String topPatternStr = d.getString("topPattern");
        Block targetBlock = maskTargetOnly ? level.getBlockState(centerPos).getBlock() : null;
        SculptPattern topPat = (gradientMode && topPatternStr != null && !topPatternStr.isEmpty())
                ? SculptPattern.parse(topPatternStr) : null;
        long gradSeed = level.getSeed() ^ 0x517CC1B727220A95L;
        Random rnd = new Random();

        SculptHistory.EditBatch batch = newBatch(player, level);
        BlockState air = Blocks.AIR.defaultBlockState();

        var brush = new com.worldsculpt.common.BrushShape(d.getInt("shape"),centerPos.getX(),centerPos.getZ(),radius);
        switch (brushType) {
            case 0 -> { // Sphere
                SculptPattern pat = SculptPattern.parse(patternStr);
                double rSq = (radius + 0.5) * (radius + 0.5);
                for (int dx = -radius; dx <= radius; dx++) {
                    for (int dy = -radius; dy <= radius; dy++) {
                        for (int dz = -radius; dz <= radius; dz++) {
                            if (brush.mode()==0 ? dx * dx + dy * dy + dz * dz > rSq : !brush.contains(dx,dy,dz)) continue;
                            BlockPos p = centerPos.offset(dx, dy, dz);
                            if (allowBrushMaskV2(level, p, maskMode, maskSteep, maskSurface, maskTerrainOnly, targetBlock)) {
                                batch.setBlock(p, sampleBrushState(pat, topPat, p, centerPos.getY() - radius, centerPos.getY() + radius, gradSeed, rnd));
                            }
                        }
                    }
                }
            }
            case 1 -> { // Cylinder
                SculptPattern pat = SculptPattern.parse(patternStr);
                double rSq = (radius + 0.5) * (radius + 0.5);
                int h = Math.max(1, radius / 2 + 1);
                for (int dx = -radius; dx <= radius; dx++) {
                    for (int dz = -radius; dz <= radius; dz++) {
                        if (brush.mode()==0 ? dx * dx + dz * dz > rSq : !brush.contains(dx,0,dz)) continue;
                        for (int dy = 0; dy < h; dy++) {
                            BlockPos p = centerPos.offset(dx, dy, dz);
                            if (allowBrushMaskV2(level, p, maskMode, maskSteep, maskSurface, maskTerrainOnly, targetBlock)) {
                                batch.setBlock(p, sampleBrushState(pat, topPat, p, centerPos.getY(), centerPos.getY() + h - 1, gradSeed, rnd));
                            }
                        }
                    }
                }
            }
            case 2 -> { // Smooth
                applyGaussianSmooth(batch, level,
                        centerPos.getX() - radius, centerPos.getY() - radius, centerPos.getZ() - radius,
                        centerPos.getX() + radius, centerPos.getY() + radius, centerPos.getZ() + radius,
                        Math.max(1, strength), maskMode, maskTerrainOnly, centerPos.getX(), centerPos.getZ(), radius,brush);
            }
            case 3, 4 -> { // Raise / Lower
                boolean raise = (brushType == 3);
                double sigma = Math.max(1.2, radius * 0.45);
                for (int dx = -radius; dx <= radius; dx++) {
                    for (int dz = -radius; dz <= radius; dz++) {
                        double distSq = dx * dx + dz * dz;
                        if (!brush.contains(dx,0,dz)) continue;
                        double falloff = Math.exp(-distSq / (2.0 * sigma * sigma));
                        int delta = (int) Math.round(falloff * strength * 1.4);
                        if (delta <= 0) continue;
                        int wx = centerPos.getX() + dx;
                        int wz = centerPos.getZ() + dz;
                        int topY = findLocalSurfaceY(level, wx, centerPos.getY(), wz, radius + 8);
                        if (topY == Integer.MIN_VALUE) continue;
                        if (raise) {
                            BlockState topState = level.getBlockState(new BlockPos(wx, topY, wz));
                            BlockState subState = level.getBlockState(new BlockPos(wx, topY - 1, wz));
                            if (subState.isAir()) subState = topState;
                            for (int k = 1; k <= delta; k++) {
                                BlockPos p = new BlockPos(wx, topY + k, wz);
                                if (allowBrushMask(level, p, maskMode)) batch.setBlock(p, (k == delta) ? topState : subState);
                            }
                        } else {
                            for (int k = 0; k < delta; k++) {
                                BlockPos p = new BlockPos(wx, topY - k, wz);
                                if (allowBrushMaskV2(level, p, maskMode, maskSteep, false, maskTerrainOnly, targetBlock)) batch.setBlock(p, air);
                            }
                        }
                    }
                }
            }
            case 5 -> { // Erosion
                List<BlockPos> toRemove = new ArrayList<>();
                Map<BlockPos, BlockState> toFill = new HashMap<>();
                for (int dx = -radius; dx <= radius; dx++) {
                    for (int dy = -radius; dy <= radius; dy++) {
                        for (int dz = -radius; dz <= radius; dz++) {
                            if (!brush.contains(dx,dy,dz)) continue;
                            BlockPos p = centerPos.offset(dx, dy, dz);
                            if (!allowBrushMaskV2(level, p, maskMode, maskSteep, maskSurface, maskTerrainOnly, targetBlock)) continue;
                            BlockState st = level.getBlockState(p);
                            boolean isAir = st.isAir();
                            int solidNeighbors = 0;
                            BlockState sampleSolid = null;
                            for (Direction dir : Direction.values()) {
                                BlockState nb = level.getBlockState(p.relative(dir));
                                if (!nb.isAir() && nb.getFluidState().isEmpty()) {
                                    solidNeighbors++;
                                    sampleSolid = nb;
                                }
                            }
                            if (!isAir && solidNeighbors <= 2) toRemove.add(p);
                            else if (isAir && solidNeighbors >= 5 && sampleSolid != null) toFill.put(p, sampleSolid);
                        }
                    }
                }
                for (BlockPos p : toRemove) batch.setBlock(p, air);
                for (Map.Entry<BlockPos, BlockState> e : toFill.entrySet()) batch.setBlock(e.getKey(), e.getValue());
            }
            case 6 -> { // Flatten
                int targetY = centerPos.getY();
                for (int dx = -radius; dx <= radius; dx++) {
                    for (int dz = -radius; dz <= radius; dz++) {
                        if (!brush.contains(dx,0,dz)) continue;
                        int wx = centerPos.getX() + dx;
                        int wz = centerPos.getZ() + dz;
                        int topY = findLocalSurfaceY(level, wx, targetY, wz, radius + 12);
                        if (topY == Integer.MIN_VALUE) continue;
                        if (topY > targetY) {
                            for (int y = targetY + 1; y <= topY; y++) {
                                BlockPos p = new BlockPos(wx, y, wz);
                                if (allowBrushMask(level, p, maskMode)) batch.setBlock(p, air);
                            }
                        } else if (topY < targetY) {
                            BlockState surf = level.getBlockState(new BlockPos(wx, topY, wz));
                            for (int y = topY + 1; y <= targetY; y++) {
                                BlockPos p = new BlockPos(wx, y, wz);
                                if (allowBrushMask(level, p, maskMode)) batch.setBlock(p, surf);
                            }
                        }
                    }
                }
            }
            case 7 -> { // Surface Painter
                SculptPattern pat = SculptPattern.parse(patternStr);
                int depth = Math.max(1, Math.min(6, strength));
                List<BlockPos> targets = new ArrayList<>();
                for (int dx = -radius; dx <= radius; dx++) {
                    for (int dy = -radius; dy <= radius; dy++) {
                        for (int dz = -radius; dz <= radius; dz++) {
                            if (!brush.contains(dx,dy,dz)) continue;
                            BlockPos p = centerPos.offset(dx, dy, dz);
                            if (level.getBlockState(p).isAir()) continue;
                            if (!allowBrushMaskV2(level, p, maskMode, maskSteep, maskSurface, maskTerrainOnly, targetBlock)) continue;
                            int overlay=d.getInt("overlay");
                            if (overlay==0) {
                                if (isWithinAirDepth(level, p, depth)) targets.add(p);
                            } else {
                                var above=level.getBlockState(p.above());
                                if (level.getBlockState(p).isFaceSturdy(level,p,Direction.UP)
                                        && (above.isAir() || (overlay==2 && above.canBeReplaced() && above.getFluidState().isEmpty())))
                                    targets.add(p.above());
                            }
                        }
                    }
                }
                for (BlockPos p : targets) {
                    batch.setBlock(p, sampleBrushState(pat, topPat, p, centerPos.getY() - radius, centerPos.getY() + radius, gradSeed, rnd));
                }
            }
            case 8 -> { // Slope Paint
                SculptPattern pat = SculptPattern.parse(patternStr);
                int minSlope = Math.max(1, strength);
                for (int dx = -radius; dx <= radius; dx++) {
                    for (int dz = -radius; dz <= radius; dz++) {
                        if (!brush.contains(dx,0,dz)) continue;
                        int wx = centerPos.getX() + dx;
                        int wz = centerPos.getZ() + dz;
                        int yC = findLocalSurfaceY(level, wx, centerPos.getY(), wz, radius + 8);
                        if (yC == Integer.MIN_VALUE) continue;
                        int yE = findLocalSurfaceY(level, wx + 1, yC, wz, 8);
                        int yW = findLocalSurfaceY(level, wx - 1, yC, wz, 8);
                        int yS = findLocalSurfaceY(level, wx, yC, wz + 1, 8);
                        int yN = findLocalSurfaceY(level, wx, yC, wz - 1, 8);
                        int maxDiff = 0;
                        if (yE != Integer.MIN_VALUE) maxDiff = Math.max(maxDiff, Math.abs(yC - yE));
                        if (yW != Integer.MIN_VALUE) maxDiff = Math.max(maxDiff, Math.abs(yC - yW));
                        if (yS != Integer.MIN_VALUE) maxDiff = Math.max(maxDiff, Math.abs(yC - yS));
                        if (yN != Integer.MIN_VALUE) maxDiff = Math.max(maxDiff, Math.abs(yC - yN));
                        if (maxDiff >= minSlope) {
                            for (int k = 0; k <= Math.min(3, maxDiff); k++) {
                                BlockPos p = new BlockPos(wx, yC - k, wz);
                                if (allowBrushMaskV2(level, p, maskMode, false, maskSurface, maskTerrainOnly, targetBlock)) {
                                    batch.setBlock(p, sampleBrushState(pat, topPat, p, centerPos.getY() - radius, centerPos.getY() + radius, gradSeed, rnd));
                                }
                            }
                        }
                    }
                }
            }
            case 9 -> { // Noise Rock
                SculptPattern pat = SculptPattern.parse(patternStr);
                long seed = centerPos.asLong() ^ System.nanoTime();
                for (int dx = -radius; dx <= radius; dx++) {
                    for (int dy = -radius; dy <= radius; dy++) {
                        for (int dz = -radius; dz <= radius; dz++) {
                            double dist = Math.sqrt(dx * dx + dy * dy + dz * dz) / Math.max(1.0, radius);
                            double noise = valueNoise3D((centerPos.getX() + dx) * 0.35, (centerPos.getY() + dy) * 0.35, (centerPos.getZ() + dz) * 0.35, seed);
                            if (brush.mode()==0 ? dist + (noise - 0.5) * 0.55 <= 0.88 : brush.contains(dx,dy,dz)) {
                                BlockPos p = centerPos.offset(dx, dy, dz);
                                if (allowBrushMaskV2(level, p, maskMode, maskSteep, maskSurface, maskTerrainOnly, targetBlock)) {
                                    batch.setBlock(p, sampleBrushState(pat, topPat, p, centerPos.getY() - radius, centerPos.getY() + radius, gradSeed, rnd));
                                }
                            }
                        }
                    }
                }
            }
            case 10 -> { // Flood Fill
                SculptPattern pat = SculptPattern.parse(patternStr);
                int face=d.getInt("face");
                if (face<0 || face>=6) return;
                BlockPos start=centerPos.relative(Direction.from3DDataValue(face));
                int depth=Math.max(1,Math.min(64,d.getInt("depth")));
                double maxFloodR = Math.max(140.0, ServerEvents.getCaps(player).reachDistance + 24.0);
                if (player.distanceToSqr(net.minecraft.world.phys.Vec3.atCenterOf(start)) > maxFloodR * maxFloodR) return;
                LargeEditScheduler.enqueueFlood(player,level,batch,start,radius,depth,p -> {
                    BlockState cur=level.getBlockState(p);
                    if (cur.hasBlockEntity() || !allowBrushMask(level,p,maskMode)) return false;
                    if (!cur.getFluidState().isEmpty()) return d.getBoolean("liquids") && cur.is(Blocks.WATER);
                    return cur.isAir() || cur.canBeReplaced();
                }, p -> batch.setBlock(p,pat.sample(rnd)));
                return;
            }
            case 11 -> { // Surface Scatter
                SculptPattern pat = SculptPattern.parse(patternStr);
                double chance = com.worldsculpt.common.BrushShape.density(strength);
                int spacing=Math.max(0,Math.min(6,d.getInt("spacing")));
                var candidates=new ArrayList<BlockPos>();
                for (int dx = -radius; dx <= radius; dx++) {
                    for (int dz = -radius; dz <= radius; dz++) {
                        if (!brush.contains(dx,0,dz)) continue;
                        if (rnd.nextDouble() > chance) continue;
                        int wx = centerPos.getX() + dx;
                        int wz = centerPos.getZ() + dz;
                        int topY = findLocalSurfaceY(level, wx, centerPos.getY(), wz, radius + 6);
                        if (topY == Integer.MIN_VALUE) continue;
                        BlockPos above = new BlockPos(wx, topY + 1, wz);
                        if (level.getBlockState(above).isAir()
                                && allowBrushMaskV2(level,above.below(),maskMode==1?0:maskMode,
                                    maskSteep,maskSurface,maskTerrainOnly,targetBlock)) candidates.add(above);
                    }
                }
                // Random order prevents the minimum spacing from producing rows.
                java.util.Collections.shuffle(candidates,rnd);
                Set<Long> occupied=new HashSet<>();
                for (var pos:candidates) {
                    if (occupied.contains(net.minecraft.world.level.ChunkPos.asLong(pos.getX(),pos.getZ()))
                            || nearPaint(level,pos,pat,spacing)) continue;
                    var state=pat.sample(rnd);
                    if (illegalMode==0 && !state.canSurvive(level,pos)) continue;
                    if (batch.setBlock(pos,state)) {
                        for (int x=1-spacing;x<spacing;x++) for (int z=1-spacing;z<spacing;z++)
                            if (x*x+z*z<spacing*spacing)
                                occupied.add(net.minecraft.world.level.ChunkPos.asLong(pos.getX()+x,pos.getZ()+z));
                    }
                }
            }
            case 14 -> { // Weathering / Aging Brush (v3.3.0)
                double chance = Math.max(0.08, Math.min(0.85, strength * 0.085));
                for (int dy = -radius; dy <= radius; dy++) {
                    for (int dz = -radius; dz <= radius; dz++) {
                        for (int dx = -radius; dx <= radius; dx++) {
                            if (!brush.contains(dx, dy, dz)) continue;
                            BlockPos p = centerPos.offset(dx, dy, dz);
                            if (!level.isInWorldBounds(p) || !allowBrushMask(level, p, maskMode)) continue;
                            BlockState cur = level.getBlockState(p);
                            if (cur.isAir() || cur.hasBlockEntity()) continue;
                            BlockState next = com.worldsculpt.common.WeatheringUtil.weather(cur, rnd, chance);
                            if (next != null && !next.equals(cur)) {
                                batch.setBlock(p, next);
                            }
                        }
                    }
                }
            }
            default -> {}
        }

        String[] bNames = {"球体", "圆柱", "平滑", "抬升", "下凹", "侵蚀", "压平", "表面涂色", "坡度涂色", "噪点岩石", "灌填", "表面撒点", "破碎", "群系", "风化做旧"};
        String bn = (brushType >= 0 && brushType < bNames.length) ? bNames[brushType] : "笔刷";
        int cleanedOrSettled = applyBrushIllegalPostProcess(level, batch, illegalMode);
        int affected = batch.commitBrushStroke(player, "brush:" + brushType, bn + "笔刷 (" + batch.getChangedCount() + " 格)");
        String extra = cleanedOrSettled > 0
                ? (illegalMode == 1 ? ("，沉降/处理 " + cleanedOrSettled + " 格") : ("，自动清理悬空 " + cleanedOrSettled + " 格"))
                : "";
        syncState(player, bn + "笔刷生效（半径 " + radius + "，影响 " + affected + " 格" + extra + "）", false);
    }

    /**
     * In-place Region Rotate 90° CW or Mirror X / Z around the selection center (v3.3.0).
     * Captures blocks + block entities, clears source region, writes transformed blocks back in a single undoable batch,
     * and updates selection bounds when rotating non-square regions!
     */
    public static void handleRegionInPlaceTransform(ServerPlayer player, String mode) {
        if (!hasPermission(player)) {
            syncState(player, "需要创造模式或 OP 权限才能原地旋转/镜像选区", true);
            return;
        }
        ServerLevel level = player.serverLevel();
        PlayerSession session = getSession(player);
        SculptRegion region = requireDefinedSelection(session);
        long vol = region.getVolume();
        if (vol > 250_000L) {
            syncState(player, "选区过大（" + vol + " 格，原地变换上限 25 万格），请先使用「剪切移动」或缩小选区", true);
            return;
        }

        int rotY = "rot90".equals(mode) ? 1 : ("rot270".equals(mode) ? 3 : 0);
        boolean flipX = "flip_x".equals(mode);
        boolean flipZ = "flip_z".equals(mode);

        SculptClipboard cb = SculptClipboard.captureFromRegion(level, region, true, player.blockPosition());
        BlockPos oldMin = region.getMin();
        BlockPos oldMax = region.getMax();
        int cx = Math.floorDiv(oldMin.getX() + oldMax.getX(), 2);
        int cz = Math.floorDiv(oldMin.getZ() + oldMax.getZ(), 2);

        // Compute new transformed bounding box centered on (cx, oldMin.y, cz)
        BlockPos tMinRel = TransformUtil.computeMinTransformedCorner(cb.sizeX, cb.sizeY, cb.sizeZ, rotY, flipX, flipZ);
        BlockPos tSize = TransformUtil.computeTransformedSize(cb.sizeX, cb.sizeY, cb.sizeZ, rotY);
        int targetOriginX = cx - (tSize.getX() - 1) / 2 - tMinRel.getX();
        int targetOriginY = oldMin.getY();
        int targetOriginZ = cz - (tSize.getZ() - 1) / 2 - tMinRel.getZ();

        SculptHistory.EditBatch batch = newBatch(player, level);
        BlockState air = Blocks.AIR.defaultBlockState();
        // Validate the entire destination before erasing even one source block.
        for (int y = 0; y < cb.sizeY; y++) for (int z = 0; z < cb.sizeZ; z++) for (int x = 0; x < cb.sizeX; x++) {
            if (cb.isAirAt(x, y, z)) continue;
            if (cb.getBlock(x,y,z).hasBlockEntity() && cb.getBlockEntity(x,y,z) == null) {
                syncState(player, "无法保存方块实体数据，已取消变换", true);
                return;
            }
            BlockPos pos = TransformUtil.apply(x, y, z, rotY, flipX, flipZ)
                    .offset(targetOriginX, targetOriginY, targetOriginZ);
            if (!level.isInWorldBounds(pos) || !region.contains(pos) && !level.getBlockState(pos).isAir()) {
                syncState(player, "变换会越界或覆盖选区外方块，已取消：" + pos.toShortString(), true);
                return;
            }
        }
        int placed = 0;
        try {
            // 1. Clear source region
            region.forEachBlock(SculptHistory.MAX_CHANGED_BLOCKS, p -> {
                if (!level.isInWorldBounds(p)) return;
                if (!level.getBlockState(p).isAir()) {
                    if (!batch.setBlock(p, air) || !level.getBlockState(p).isAir())
                        throw new IllegalStateException("无法清除原位置");
                }
            });
            // 2. Place transformed blocks + block entity NBT
            for (int dy = 0; dy < cb.sizeY; dy++) {
                for (int dz = 0; dz < cb.sizeZ; dz++) {
                    for (int dx = 0; dx < cb.sizeX; dx++) {
                        BlockState st = cb.getBlock(dx, dy, dz);
                        if (st.isAir()) continue;
                        BlockPos t = TransformUtil.apply(dx, dy, dz, rotY, flipX, flipZ);
                        BlockPos wp = new BlockPos(targetOriginX + t.getX(), targetOriginY + t.getY(), targetOriginZ + t.getZ());
                        if (!level.isInWorldBounds(wp)) continue;
                        BlockState transformed = TransformUtil.transformBlockState(st, rotY, flipX, flipZ);
                        CompoundTag be = cb.getBlockEntity(dx, dy, dz);
                        batch.setBlock(wp, transformed, be);
                        if (!level.getBlockState(wp).equals(transformed)
                                || be != null && !cb.matchesBlockEntity(level, wp, dx, dy, dz))
                            throw new IllegalStateException("方块或容器数据无法完整写回");
                        placed++;
                    }
                }
            }

        } catch (RuntimeException failure) {
            batch.rollback();
            syncState(player, "变换已取消并回退：" + failure.getMessage(), true);
            return;
        }

        String label = switch (mode) {
            case "rot90" -> "选区原地顺时针旋转90°";
            case "flip_x" -> "选区原地X轴镜像";
            case "flip_z" -> "选区原地Z轴镜像";
            default -> "选区原地变换";
        };
        batch.commit(player, label + " (" + placed + " 格)");
        // Update cuboid bounds cleanly if dimensions swapped on 90° rotation
        String extraNote = "";
        if (rotY != 0) {
            if (region.getShape() == SculptRegion.SHAPE_CUBOID) {
                BlockPos newMin = new BlockPos(targetOriginX + tMinRel.getX(), targetOriginY, targetOriginZ + tMinRel.getZ());
                BlockPos newMax = new BlockPos(newMin.getX() + tSize.getX() - 1, oldMax.getY(), newMin.getZ() + tSize.getZ() - 1);
                region.selectPoint(level, true, newMin, 0, false, Set.of());
                region.selectPoint(level, false, newMax, 0, false, Set.of());
            } else {
                extraNote = "；非长方体选区框保持原位";
            }
        }
        syncState(player, "已完成" + label + "（" + placed + " 格，支持一键撤销" + extraNote + "）", false);
    }

    /**
     * Biome Brush (v2.2.0): paints 4x4x4 QuartPos biome cells either across the full vertical column (default)
     * or within a 3D sphere (ideal for underground Lush Caves / Deep Dark without affecting the surface).
     * Fully undoable via SculptHistory and refreshes client chunk biome colors immediately!
     */
    private static boolean nearPaint(ServerLevel level, BlockPos pos, SculptPattern pattern, int spacing) {
        if (spacing<=0) return false;
        var check=new BlockPos.MutableBlockPos();
        for (int i=1-spacing;i<spacing;i++) for (int j=1-spacing;j<spacing;j++) {
            if (i*i+j*j>=spacing*spacing) continue;
            for (int y=-spacing;y<=spacing;y++)
                if (pattern.contains(level.getBlockState(check.setWithOffset(pos,i,y,j)).getBlock())) return true;
        }
        return false;
    }

    private static void handleBiomeBrushApply(ServerPlayer player, ServerLevel level, BlockPos centerPos, CompoundTag d) {
        String biomeId = d.getString("biome");
        if (biomeId == null || biomeId.isEmpty()) biomeId = "minecraft:plains";
        String idStr = biomeId.contains(":") ? biomeId : "minecraft:" + biomeId;
        ResourceLocation rl = ResourceLocation.tryParse(idStr);
        if (rl == null) {
            syncState(player, "无效的生物群系 ID: " + idStr, true);
            return;
        }
        Registry<Biome> biomeRegistry = level.registryAccess().registryOrThrow(Registries.BIOME);
        Optional<Holder.Reference<Biome>> holderOpt = biomeRegistry.getHolder(ResourceKey.create(Registries.BIOME, rl));
        if (holderOpt.isEmpty()) {
            syncState(player, "未找到生物群系: " + idStr, true);
            return;
        }
        Holder<Biome> targetBiome = holderOpt.get();
        int radius = Math.max(2, Math.min(32, d.getInt("radius")));
        boolean is3D = d.getBoolean("biome3D");

        int cx = centerPos.getX(), cy = centerPos.getY(), cz = centerPos.getZ();
        int qMinX = QuartPos.fromBlock(cx - radius), qMaxX = QuartPos.fromBlock(cx + radius);
        int qMinZ = QuartPos.fromBlock(cz - radius), qMaxZ = QuartPos.fromBlock(cz + radius);
        int qMinY = is3D ? QuartPos.fromBlock(Math.max(level.getMinBuildHeight(), cy - radius))
                : QuartPos.fromBlock(level.getMinBuildHeight());
        int qMaxY = is3D ? QuartPos.fromBlock(Math.min(level.getMaxBuildHeight() - 1, cy + radius))
                : QuartPos.fromBlock(level.getMaxBuildHeight() - 1);

        var footprint=new com.worldsculpt.common.BrushShape(d.getInt("shape"),cx,cz,radius+2);
        double rEffSq = (radius + 2.0) * (radius + 2.0);
        SculptHistory.EditBatch batch = newBatch(player, level);
        int changed = 0;
        for (int qx = qMinX; qx <= qMaxX; qx++) {
            double dx = (QuartPos.toBlock(qx) + 2.0) - cx;
            for (int qz = qMinZ; qz <= qMaxZ; qz++) {
                double dz = (QuartPos.toBlock(qz) + 2.0) - cz;
                double horizSq = dx * dx + dz * dz;
                if (footprint.mode()==0 ? horizSq>rEffSq : !footprint.contains((int)dx,0,(int)dz)) continue;
                for (int qy = qMinY; qy <= qMaxY; qy++) {
                    if (is3D) {
                        double dy = (QuartPos.toBlock(qy) + 2.0) - cy;
                        if (footprint.mode()==0 ? horizSq+dy*dy>rEffSq : !footprint.contains((int)dx,(int)dy,(int)dz)) continue;
                    }
                    if (batch.setBiomeAtQuart(qx, qy, qz, targetBiome)) {
                        changed++;
                    }
                }
            }
        }
        batch.commit(player, "群系笔刷: " + idStr);
        syncState(player, "群系笔刷生效（" + (is3D ? "3D球体" : "整柱") + " R" + radius + " → " + idStr + "，更新 " + changed + " 处）", false);
    }

    private static BlockState sampleBrushState(SculptPattern bottomPat, @Nullable SculptPattern topPat,
                                               BlockPos p, int minY, int maxY, long seed, Random rnd) {
        if (topPat == null) return bottomPat.sample(rnd);
        int span = Math.max(1, maxY - minY);
        double t = (double) (p.getY() - minY) / span;
        double noise = (valueNoise3D(p.getX() * 0.24, p.getY() * 0.24, p.getZ() * 0.24, seed) - 0.5) * 0.35;
        double probTop = Math.max(0.0, Math.min(1.0, t + noise));
        return (rnd.nextDouble() < probTop) ? topPat.sample(rnd) : bottomPat.sample(rnd);
    }

    private static boolean allowBrushMaskV2(ServerLevel level, BlockPos pos, int maskMode,
                                            boolean maskSteep, boolean maskSurface, @Nullable Block targetBlock) {
        return allowBrushMaskV2(level, pos, maskMode, maskSteep, maskSurface, false, targetBlock);
    }

    private static boolean allowBrushMaskV2(ServerLevel level, BlockPos pos, int maskMode,
                                            boolean maskSteep, boolean maskSurface, boolean maskTerrainOnly,
                                            @Nullable Block targetBlock) {
        if (!allowBrushMask(level, pos, maskMode)) return false;
        BlockState st = level.getBlockState(pos);
        if (maskTerrainOnly && !st.isAir() && !isNaturalTerrainBlock(st)) return false;
        if (targetBlock != null && st.getBlock() != targetBlock) return false;
        if (maskSurface && (st.isAir() || !isWithinAirDepth(level, pos, 1))) return false;
        if (maskSteep) {
            int wx = pos.getX(), wy = pos.getY(), wz = pos.getZ();
            int yC = findLocalSurfaceY(level, wx, wy, wz, 6);
            if (yC == Integer.MIN_VALUE) return false;
            int yE = findLocalSurfaceY(level, wx + 1, yC, wz, 6);
            int yW = findLocalSurfaceY(level, wx - 1, yC, wz, 6);
            int yS = findLocalSurfaceY(level, wx, yC, wz + 1, 6);
            int yN = findLocalSurfaceY(level, wx, yC, wz - 1, 6);
            int maxDiff = 0;
            if (yE != Integer.MIN_VALUE) maxDiff = Math.max(maxDiff, Math.abs(yC - yE));
            if (yW != Integer.MIN_VALUE) maxDiff = Math.max(maxDiff, Math.abs(yC - yW));
            if (yS != Integer.MIN_VALUE) maxDiff = Math.max(maxDiff, Math.abs(yC - yS));
            if (yN != Integer.MIN_VALUE) maxDiff = Math.max(maxDiff, Math.abs(yC - yN));
            if (maxDiff < 2) return false;
        }
        return true;
    }

    // ==================== ILLEGAL / FLOATING BLOCK CLEANER & PHYSICS SETTLER (v2.1.0) ====================

    public static boolean isNaturalTerrainBlock(BlockState st) {
        if (st == null || st.isAir()) return false;
        Block b = st.getBlock();
        if (b instanceof net.minecraft.world.level.block.SnowLayerBlock) return true;
        if (st.is(net.minecraft.tags.BlockTags.DIRT)
                || st.is(net.minecraft.tags.BlockTags.BASE_STONE_OVERWORLD)
                || st.is(net.minecraft.tags.BlockTags.BASE_STONE_NETHER)
                || st.is(net.minecraft.tags.BlockTags.SAND)
                || st.is(net.minecraft.tags.BlockTags.SNOW)
                || st.is(net.minecraft.tags.BlockTags.ICE)
                || st.is(net.minecraft.tags.BlockTags.TERRACOTTA)) {
            return true;
        }
        return b == Blocks.GRAVEL || b == Blocks.CLAY || b == Blocks.SANDSTONE || b == Blocks.RED_SANDSTONE
                || b == Blocks.CALCITE || b == Blocks.DRIPSTONE_BLOCK || b == Blocks.SOUL_SAND
                || b == Blocks.SOUL_SOIL || b == Blocks.BASALT || b == Blocks.BLACKSTONE
                || b == Blocks.END_STONE || b == Blocks.MYCELIUM || b == Blocks.PODZOL
                || b == Blocks.COARSE_DIRT || b == Blocks.ROOTED_DIRT || b == Blocks.MUD
                || b == Blocks.PACKED_MUD || b == Blocks.MOSS_BLOCK || b == Blocks.COBBLESTONE
                || b == Blocks.MOSSY_COBBLESTONE;
    }

    public static boolean isNaturalSurfaceBlock(BlockState st) {
        if (st == null || st.isAir()) return false;
        Block b = st.getBlock();
        return b instanceof net.minecraft.world.level.block.SnowLayerBlock
                || b instanceof net.minecraft.world.level.block.BushBlock
                || b instanceof net.minecraft.world.level.block.VineBlock
                || b instanceof net.minecraft.world.level.block.MultifaceBlock
                || b instanceof net.minecraft.world.level.block.SugarCaneBlock
                || b instanceof net.minecraft.world.level.block.CactusBlock
                || b instanceof net.minecraft.world.level.block.BambooStalkBlock
                || b instanceof net.minecraft.world.level.block.BambooSaplingBlock
                || b instanceof net.minecraft.world.level.block.GrowingPlantBlock
                || b instanceof net.minecraft.world.level.block.CarpetBlock && b == Blocks.MOSS_CARPET
                || b == Blocks.HANGING_ROOTS
                || b == Blocks.SPORE_BLOSSOM;
    }

    private static boolean isFloatingLiquid(ServerLevel level, BlockPos pos, BlockState st) {
        net.minecraft.world.level.material.FluidState fs = st.getFluidState();
        if (fs.isEmpty()) return false;
        // Pure liquid block (not a waterlogged solid block)
        if (!st.getCollisionShape(level, pos).isEmpty()) return false;
        BlockState below = level.getBlockState(pos.below());
        if (below.isAir()) return true;
        if (!fs.isSource()) {
            // Non-source flowing liquid with no adjacent source or higher-level liquid
            for (Direction d : Direction.Plane.HORIZONTAL) {
                net.minecraft.world.level.material.FluidState nfs = level.getBlockState(pos.relative(d)).getFluidState();
                if (nfs.getType() == fs.getType() && (nfs.isSource() || nfs.getAmount() > fs.getAmount())) {
                    return false;
                }
            }
            net.minecraft.world.level.material.FluidState aboveFs = level.getBlockState(pos.above()).getFluidState();
            return aboveFs.getType() != fs.getType();
        }
        return false;
    }

    /**
     * Settles a floating SnowLayerBlock downward onto the nearest solid surface or existing snow layer,
     * stacking layers cleanly (merging up to 8 layers per block and overflowing upward if needed).
     */
    private static int settleSnowLayer(ServerLevel level, BlockPos pos, int layers, SculptHistory.EditBatch batch) {
        BlockState air = Blocks.AIR.defaultBlockState();
        batch.setBlock(pos, air);
        int minY = level.getMinBuildHeight();
        int curY = pos.getY() - 1;
        BlockPos.MutableBlockPos m = new BlockPos.MutableBlockPos(pos.getX(), curY, pos.getZ());
        while (curY >= minY) {
            m.setY(curY);
            BlockState st = level.getBlockState(m);
            if (st.isAir()) {
                curY--;
                continue;
            }
            if (!st.getFluidState().isEmpty()) {
                // Snow melts when falling into water/lava
                return 1;
            }
            if (st.getBlock() instanceof net.minecraft.world.level.block.SnowLayerBlock) {
                int existing = st.getValue(net.minecraft.world.level.block.SnowLayerBlock.LAYERS);
                if (existing < 8) {
                    int total = existing + layers;
                    int bottomLayers = Math.min(8, total);
                    batch.setBlock(m.immutable(), Blocks.SNOW.defaultBlockState()
                            .setValue(net.minecraft.world.level.block.SnowLayerBlock.LAYERS, bottomLayers));
                    int overflow = total - 8;
                    if (overflow > 0) {
                        BlockPos above = m.above();
                        if (level.getBlockState(above).isAir()) {
                            batch.setBlock(above, Blocks.SNOW.defaultBlockState()
                                    .setValue(net.minecraft.world.level.block.SnowLayerBlock.LAYERS, Math.min(8, overflow)));
                        }
                    }
                    return 1;
                }
                // Full 8-layer snow block underneath -> place on top of it
                BlockPos target = m.above();
                BlockState candidate = Blocks.SNOW.defaultBlockState()
                        .setValue(net.minecraft.world.level.block.SnowLayerBlock.LAYERS, Math.max(1, Math.min(8, layers)));
                if (level.getBlockState(target).isAir() && candidate.canSurvive(level, target)) {
                    batch.setBlock(target, candidate);
                }
                return 1;
            }
            // Hit a solid or other block -> try placing snow directly above it
            BlockPos target = m.above();
            BlockState candidate = Blocks.SNOW.defaultBlockState()
                    .setValue(net.minecraft.world.level.block.SnowLayerBlock.LAYERS, Math.max(1, Math.min(8, layers)));
            if (level.getBlockState(target).isAir() && candidate.canSurvive(level, target)) {
                batch.setBlock(target, candidate);
            }
            return 1;
        }
        return 1;
    }

    private static int settleFallingBlock(ServerLevel level, BlockPos pos, BlockState st, SculptHistory.EditBatch batch) {
        int minY = level.getMinBuildHeight();
        int curY = pos.getY() - 1;
        BlockPos.MutableBlockPos m = new BlockPos.MutableBlockPos(pos.getX(), curY, pos.getZ());
        while (curY >= minY) {
            m.setY(curY);
            BlockState below = level.getBlockState(m);
            if (!below.isAir() && !below.canBeReplaced()) {
                BlockPos dest = m.above();
                if (!dest.equals(pos) && (level.getBlockState(dest).isAir() || level.getBlockState(dest).canBeReplaced())) {
                    batch.setBlock(pos, Blocks.AIR.defaultBlockState());
                    batch.setBlock(dest, st);
                    return 1;
                }
                return 0;
            }
            curY--;
        }
        return 0;
    }

    /**
     * Runs O(changed) post-processing after a brush stroke according to illegalMode:
     * 0 = Do not generate / auto-clean illegal surface blocks (default)
     * 1 = Physics settle (stack floating snow downward, wake liquids, settle falling blocks, clean dead plants)
     * 2 = Allow illegal blocks (no-op)
     */
    private static int applyBrushIllegalPostProcess(ServerLevel level, SculptHistory.EditBatch batch, int illegalMode) {
        if (illegalMode == 2 || batch.getChangedCount() == 0) return 0;
        List<BlockPos> touched = batch.snapshotChangedPositions();
        Set<BlockPos> candidates = new LinkedHashSet<>();
        for (BlockPos p : touched) {
            candidates.add(p);
            candidates.add(p.above());
            candidates.add(p.above(2));
        }
        BlockState air = Blocks.AIR.defaultBlockState();
        int count = 0;

        if (illegalMode == 0) {
            // Mode 0: prevent/clean illegal placements & floating natural surface blocks
            for (int pass = 0; pass < 3; pass++) {
                boolean any = false;
                for (BlockPos bp : candidates) {
                    if (!level.isInWorldBounds(bp)) continue;
                    BlockState st = level.getBlockState(bp);
                    if (st.isAir()) continue;
                    if (isNaturalSurfaceBlock(st) && !st.canSurvive(level, bp)) {
                        batch.setBlock(bp, air);
                        count++;
                        any = true;
                    } else if (isFloatingLiquid(level, bp, st)) {
                        batch.setBlock(bp, air);
                        count++;
                        any = true;
                    }
                }
                if (!any) break;
            }
        } else if (illegalMode == 1) {
            // Mode 1: Physics settle — sort bottom-up so stacked snow settles in order
            List<BlockPos> sorted = new ArrayList<>(candidates);
            sorted.sort(Comparator.comparingInt(BlockPos::getY));
            Set<BlockPos> liquidWake = new HashSet<>();
            for (BlockPos bp : sorted) {
                if (!level.isInWorldBounds(bp)) continue;
                BlockState st = level.getBlockState(bp);
                if (st.isAir()) continue;
                if (st.getBlock() instanceof net.minecraft.world.level.block.SnowLayerBlock && !st.canSurvive(level, bp)) {
                    int layers = st.getValue(net.minecraft.world.level.block.SnowLayerBlock.LAYERS);
                    count += settleSnowLayer(level, bp, layers, batch);
                } else if (st.getBlock() instanceof net.minecraft.world.level.block.FallingBlock
                        && level.getBlockState(bp.below()).isAir()) {
                    count += settleFallingBlock(level, bp, st, batch);
                } else if (isNaturalSurfaceBlock(st) && !st.canSurvive(level, bp)) {
                    batch.setBlock(bp, air);
                    count++;
                } else if (!st.getFluidState().isEmpty()) {
                    liquidWake.add(bp);
                }
            }
            // Also wake adjacent border liquids so no frozen water walls remain
            for (BlockPos p : touched) {
                for (Direction d : Direction.values()) {
                    BlockPos nb = p.relative(d);
                    if (level.isInWorldBounds(nb) && !level.getBlockState(nb).getFluidState().isEmpty()) {
                        liquidWake.add(nb);
                    }
                }
            }
            for (BlockPos lp : liquidWake) {
                net.minecraft.world.level.material.FluidState fs = level.getBlockState(lp).getFluidState();
                if (!fs.isEmpty()) {
                    level.scheduleTick(lp, fs.getType(), fs.getType().getTickDelay(level));
                    count++;
                }
            }
        }
        return count;
    }

    /**
     * Selection-wide Illegal / Floating Block Cleaner & Physics Recalculator (v2.1.0).
     * mode=0: Direct clear to air (no item drops).
     * mode=1: Physics settle (stack floating snow downward, settle falling blocks, wake liquids, reconnect fences/stairs/panes).
     * allAttached=false: Only natural surface blocks & floating liquids (preserves intentional builder torches/carpets).
     * allAttached=true: All blocks failing canSurvive(level, pos) + floating liquids.
     */
    private static void handleCleanIllegalBlocks(ServerPlayer player, ServerLevel level, PlayerSession session, CompoundTag d) {
        SculptRegion region = requireDefinedSelection(session);
        int mode = Math.max(0, Math.min(1, d.getInt("mode")));
        boolean allAttached = d.getBoolean("allAttached");
        boolean resetCosmetic = d.getBoolean("resetCosmetic");
        SculptHistory.EditBatch batch = newBatch(player, level);
        BlockState air = Blocks.AIR.defaultBlockState();

        List<BlockPos> allPos = new ArrayList<>();
        region.forEachBlock(Math.min(SculptHistory.MAX_CHANGED_BLOCKS, 2_000_000), bp -> {
            if (level.isInWorldBounds(bp)) allPos.add(bp.immutable());
        });
        // Sort bottom-up for cascading snow/falling-block settlement & double-plant pairing
        allPos.sort(Comparator.comparingInt(BlockPos::getY));

        int snowSettled = 0;
        int blocksCleaned = 0;
        int liquidsHandled = 0;
        int reconnected = 0;
        int structuresRepaired = 0;

        if (mode == 0) {
            // Direct clear (iterative up to 6 passes for multi-block vines/tall plants)
            for (int pass = 0; pass < 6; pass++) {
                boolean any = false;
                for (BlockPos bp : allPos) {
                    BlockState st = level.getBlockState(bp);
                    if (st.isAir()) continue;
                    if (isFloatingLiquid(level, bp, st)) {
                        batch.setBlock(bp, air);
                        liquidsHandled++;
                        any = true;
                    } else if ((allAttached || isNaturalSurfaceBlock(st)) && !st.canSurvive(level, bp)) {
                        batch.setBlock(bp, air);
                        blocksCleaned++;
                        any = true;
                    }
                }
                if (!any) break;
            }
        } else {
            // Step 1: Legalize broken multi-block structures BEFORE canSurvive cleanup so repaired tall plants survive!
            BlockLegalityUtil.RepairStats repaired = BlockLegalityUtil.repairStructures(new BlockLegalityUtil.WorldGrid() {
                @Override
                public BlockState get(BlockPos pos) {
                    return level.isInWorldBounds(pos) && level.isLoaded(pos) ? level.getBlockState(pos) : air;
                }

                @Override
                public void set(BlockPos pos, BlockState state) {
                    batch.setBlock(pos, state);
                }
            }, allPos);
            structuresRepaired = repaired.total();

            // Step 2: Settle floating snow/falling blocks and clear genuinely unsupportable blocks
            for (int pass = 0; pass < 3; pass++) {
                boolean any = false;
                for (BlockPos bp : allPos) {
                    BlockState st = level.getBlockState(bp);
                    if (st.isAir()) continue;
                    if (st.getBlock() instanceof net.minecraft.world.level.block.SnowLayerBlock && !st.canSurvive(level, bp)) {
                        int layers = st.getValue(net.minecraft.world.level.block.SnowLayerBlock.LAYERS);
                        snowSettled += settleSnowLayer(level, bp, layers, batch);
                        any = true;
                    } else if (st.getBlock() instanceof net.minecraft.world.level.block.FallingBlock
                            && level.getBlockState(bp.below()).isAir()) {
                        blocksCleaned += settleFallingBlock(level, bp, st, batch);
                        any = true;
                    } else if ((allAttached || isNaturalSurfaceBlock(st)) && !st.canSurvive(level, bp)) {
                        batch.setBlock(bp, air);
                        blocksCleaned++;
                        any = true;
                    }
                }
                if (!any) break;
            }

            // Step 3: Wake liquids; ONLY reset cosmetic neighbor shapes (fences/walls/panes/snowy) when explicitly requested!
            for (BlockPos bp : allPos) {
                BlockState st = level.getBlockState(bp);
                if (st.isAir()) continue;
                net.minecraft.world.level.material.FluidState fs = st.getFluidState();
                if (!fs.isEmpty()) {
                    level.scheduleTick(bp, fs.getType(), fs.getType().getTickDelay(level));
                    liquidsHandled++;
                }
                if (resetCosmetic && (hasConnectableProperty(st) || st.getBlock() instanceof net.minecraft.world.level.block.SnowyDirtBlock)) {
                    BlockState updated = Block.updateFromNeighbourShapes(st, level, bp);
                    if (updated != st && !updated.equals(st)) {
                        batch.setBlock(bp, updated);
                        reconnected++;
                    }
                }
            }
        }

        String label = mode == 0 ? "清理非法方块(清空)" : (resetCosmetic ? "合法化(含重连)" : "合法化");
        int affected = batch.commit(player, label + " (" + batch.getChangedCount() + " 格)");
        if (mode == 0) {
            syncState(player, "选区清空非法方块完成：清除 " + blocksCleaned + " 格悬空块 + " + liquidsHandled + " 格悬空液体（支持撤销）", false);
        } else {
            syncState(player, "合法化完成：修复多格结构 " + structuresRepaired + " 格，积雪沉降 " + snowSettled
                    + " 格，清理/落底 " + blocksCleaned + " 格，唤醒液体 " + liquidsHandled + " 格"
                    + (reconnected > 0 ? ("，重连外观 " + reconnected + " 格") : "（已保护手动装饰属性）")
                    + "（共改 " + affected + " 格）", false);
        }
    }

    // ==================== GAUSSIAN TERRAIN SMOOTHER & HELPERS ====================

    private static void applyGaussianSmooth(SculptHistory.EditBatch batch, ServerLevel level,
                                            int minX, int minY, int minZ, int maxX, int maxY, int maxZ,
                                            int iterations, int maskMode, int circleCx, int circleCz, int circleRadius) {
        applyGaussianSmooth(batch, level, minX, minY, minZ, maxX, maxY, maxZ, iterations, maskMode, false, circleCx, circleCz, circleRadius,null);
    }

    private static void applyGaussianSmooth(SculptHistory.EditBatch batch, ServerLevel level,
                                            int minX, int minY, int minZ, int maxX, int maxY, int maxZ,
                                            int iterations, int maskMode, boolean maskTerrainOnly,
                                            int circleCx, int circleCz, int circleRadius, com.worldsculpt.common.BrushShape brush) {
        int w = maxX - minX + 1;
        int l = maxZ - minZ + 1;
        if (w <= 0 || l <= 0 || (long) w * l > 200_000L) return;

        int[] origH = new int[w * l];
        double[] curH = new double[w * l];
        BlockState[] topStates = new BlockState[w * l];
        BlockState[] subStates = new BlockState[w * l];

        int clampedMinY = Math.max(level.getMinBuildHeight(), minY);
        int clampedMaxY = Math.min(level.getMaxBuildHeight() - 1, maxY);

        for (int ix = 0; ix < w; ix++) {
            int wx = minX + ix;
            for (int iz = 0; iz < l; iz++) {
                int wz = minZ + iz;
                int idx = ix * l + iz;
                int found = Integer.MIN_VALUE;
                for (int y = clampedMaxY; y >= clampedMinY; y--) {
                    BlockState st = level.getBlockState(new BlockPos(wx, y, wz));
                    // Treat thin snow layers (< 8) and non-solid surface plants as surface decor, not full terrain height!
                    if (st.isAir() || !st.getFluidState().isEmpty()) continue;
                    if (st.getBlock() instanceof net.minecraft.world.level.block.SnowLayerBlock
                            && st.getValue(net.minecraft.world.level.block.SnowLayerBlock.LAYERS) < 8) {
                        continue;
                    }
                    if (isNaturalSurfaceBlock(st)) continue;
                    if (maskTerrainOnly && !isNaturalTerrainBlock(st)) {
                        // Do not smooth buildings when terrain-only mask is active!
                        break;
                    }
                    found = y;
                    topStates[idx] = st;
                    BlockState below = level.getBlockState(new BlockPos(wx, y - 1, wz));
                    subStates[idx] = (!below.isAir() && below.getFluidState().isEmpty()) ? below : st;
                    break;
                }
                origH[idx] = found;
                curH[idx] = found;
            }
        }

        double[][] kernel = new double[5][5];
        for (int dx = -2; dx <= 2; dx++) {
            for (int dz = -2; dz <= 2; dz++) {
                kernel[dx + 2][dz + 2] = Math.exp(-(dx * dx + dz * dz) / 2.0);
            }
        }

        double[] nextH = new double[w * l];
        for (int it = 0; it < iterations; it++) {
            for (int ix = 0; ix < w; ix++) {
                for (int iz = 0; iz < l; iz++) {
                    int idx = ix * l + iz;
                    if (origH[idx] == Integer.MIN_VALUE) {
                        nextH[idx] = Integer.MIN_VALUE;
                        continue;
                    }
                    double sum = 0.0, wSum = 0.0;
                    for (int kx = -2; kx <= 2; kx++) {
                        int nx = ix + kx;
                        if (nx < 0 || nx >= w) continue;
                        for (int kz = -2; kz <= 2; kz++) {
                            int nz = iz + kz;
                            if (nz < 0 || nz >= l) continue;
                            int nIdx = nx * l + nz;
                            if (origH[nIdx] == Integer.MIN_VALUE) continue;
                            double kw = kernel[kx + 2][kz + 2];
                            sum += curH[nIdx] * kw;
                            wSum += kw;
                        }
                    }
                    nextH[idx] = wSum > 0.0 ? (sum / wSum) : curH[idx];
                }
            }
            System.arraycopy(nextH, 0, curH, 0, curH.length);
        }

        BlockState air = Blocks.AIR.defaultBlockState();
        for (int ix = 0; ix < w; ix++) {
            int wx = minX + ix;
            for (int iz = 0; iz < l; iz++) {
                int wz = minZ + iz;
                if (circleRadius > 0) {
                    int dx = wx - circleCx, dz = wz - circleCz;
                    if (brush!=null ? !brush.contains(dx,0,dz) : dx * dx + dz * dz > circleRadius * circleRadius) continue;
                }
                int idx = ix * l + iz;
                int oldY = origH[idx];
                if (oldY == Integer.MIN_VALUE) continue;
                int newY = Math.max(clampedMinY, Math.min(clampedMaxY, (int) Math.round(curH[idx])));
                if (newY == oldY) continue;

                if (newY > oldY) {
                    BlockState top = topStates[idx];
                    BlockState sub = subStates[idx];
                    for (int y = oldY; y <= newY; y++) {
                        BlockPos p = new BlockPos(wx, y, wz);
                        if (maskMode < 0 || allowBrushMask(level, p, maskMode)) batch.setBlock(p, (y == newY) ? top : sub);
                    }
                } else {
                    for (int y = newY + 1; y <= oldY; y++) {
                        BlockPos p = new BlockPos(wx, y, wz);
                        if (maskMode < 0 || allowBrushMask(level, p, maskMode)) batch.setBlock(p, air);
                    }
                    BlockPos capPos = new BlockPos(wx, newY, wz);
                    if (topStates[idx] != null && (maskMode < 0 || allowBrushMask(level, capPos, maskMode))) {
                        batch.setBlock(capPos, topStates[idx]);
                    }
                }
            }
        }
    }

    private static int findLocalSurfaceY(ServerLevel level, int x, int hintY, int z, int searchHalfRange) {
        int yHigh = Math.min(level.getMaxBuildHeight() - 2, hintY + searchHalfRange);
        int yLow = Math.max(level.getMinBuildHeight(), hintY - searchHalfRange);
        BlockPos.MutableBlockPos m = new BlockPos.MutableBlockPos();
        for (int y = yHigh; y >= yLow; y--) {
            m.set(x, y, z);
            BlockState cur = level.getBlockState(m);
            if (!cur.isAir() && cur.getFluidState().isEmpty()) {
                m.set(x, y + 1, z);
                BlockState above = level.getBlockState(m);
                if (above.isAir() || !above.getFluidState().isEmpty()) return y;
            }
        }
        return Integer.MIN_VALUE;
    }

    private static boolean isWithinAirDepth(ServerLevel level, BlockPos pos, int depth) {
        for (int d = 1; d <= depth; d++) {
            if (level.getBlockState(pos.offset(0, d, 0)).isAir()
                    || level.getBlockState(pos.offset(d, 0, 0)).isAir()
                    || level.getBlockState(pos.offset(-d, 0, 0)).isAir()
                    || level.getBlockState(pos.offset(0, 0, d)).isAir()
                    || level.getBlockState(pos.offset(0, 0, -d)).isAir()) {
                return true;
            }
        }
        return false;
    }

    private static boolean allowBrushMask(ServerLevel level, BlockPos pos, int maskMode) {
        if (maskMode == 0) return true;
        BlockState st = level.getBlockState(pos);
        return switch (maskMode) {
            case 1 -> st.isAir();
            case 2 -> !st.isAir();
            case 3 -> !st.isAir() && isWithinAirDepth(level, pos, 1);
            case 4 -> st.getFluidState().isEmpty();
            default -> true;
        };
    }

    private static double valueNoise3D(double x, double y, double z, long seed) {
        int xi = (int) Math.floor(x), yi = (int) Math.floor(y), zi = (int) Math.floor(z);
        double xf = x - xi, yf = y - yi, zf = z - zi;
        double u = xf * xf * (3 - 2 * xf), v = yf * yf * (3 - 2 * yf), w = zf * zf * (3 - 2 * zf);
        double c000 = hash01(xi, yi, zi, seed), c100 = hash01(xi + 1, yi, zi, seed);
        double c010 = hash01(xi, yi + 1, zi, seed), c110 = hash01(xi + 1, yi + 1, zi, seed);
        double c001 = hash01(xi, yi, zi + 1, seed), c101 = hash01(xi + 1, yi, zi + 1, seed);
        double c011 = hash01(xi, yi + 1, zi + 1, seed), c111 = hash01(xi + 1, yi + 1, zi + 1, seed);
        double x00 = c000 + u * (c100 - c000), x10 = c010 + u * (c110 - c010);
        double x01 = c001 + u * (c101 - c001), x11 = c011 + u * (c111 - c011);
        double y0 = x00 + v * (x10 - x00), y1 = x01 + v * (x11 - x01);
        return y0 + w * (y1 - y0);
    }

    private static double hash01(int x, int y, int z, long seed) {
        long h = seed ^ (x * 374761393L) ^ (y * 668265263L) ^ (z * 2147483647L);
        h = (h ^ (h >>> 13)) * 1274126177L;
        return ((h ^ (h >>> 16)) & 0xFFFFL) / 65535.0;
    }

    private static Direction directionFromOrdinalOrLook(ServerPlayer player, int ordinal) {
        if (ordinal >= 0 && ordinal < Direction.values().length) return Direction.values()[ordinal];
        return Direction.orderedByNearest(player)[0];
    }

    private static String directionNameCn(Direction d) {
        return switch (d) {
            case UP -> "上方";
            case DOWN -> "下方";
            case NORTH -> "北方(-Z)";
            case SOUTH -> "南方(+Z)";
            case WEST -> "西方(-X)";
            case EAST -> "东方(+X)";
        };
    }
}
