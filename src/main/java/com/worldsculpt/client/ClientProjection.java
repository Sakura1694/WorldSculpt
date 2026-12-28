package com.worldsculpt.client;

import com.worldsculpt.common.TransformUtil;
import com.worldsculpt.network.C2SActionPacket;
import com.worldsculpt.network.S2CSharedProjectionPacket;
import com.worldsculpt.network.SculptNetwork;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.BaseEntityBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.BushBlock;
import net.minecraft.world.level.block.ButtonBlock;
import net.minecraft.world.level.block.CarpetBlock;
import net.minecraft.world.level.block.ChainBlock;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.FenceBlock;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.FlowerPotBlock;
import net.minecraft.world.level.block.IronBarsBlock;
import net.minecraft.world.level.block.LanternBlock;
import net.minecraft.world.level.block.PressurePlateBlock;
import net.minecraft.world.level.block.SignBlock;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.TorchBlock;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.block.VineBlock;
import net.minecraft.world.level.block.WallBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

import javax.annotation.Nullable;
import com.worldsculpt.common.ProjectionList;
import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.GZIPInputStream;

/**
 * Client-side Persistent Blueprint Projection 2.0 Engine:
 * - 16x16x16 Chunked GPU VBO (ChunkedProjectionVbo) breaking old 12,000-block caps for full mega-cathedrals!
 * - 4 Construction Phases: ALL / OUTER SHELL CONTOUR (3D exterior BFS) / STRUCTURE / DETAILS ONLY
 * - 3 Zone Modes: FULL / SELECTION BOX CLIP / GRID SUB-REGION
 * - Single-Material Focus Filter & Magic-Wand-style Same-Material BFS Chain Fill (count + radius + 2D/3D)
 * - Persistent local anchor restore, Teammate Shared Projection sync, & PocketPages Material Stock counts
 */
public final class ClientProjection {
    public static final int LAYER_ALL = 0;
    public static final int LAYER_SINGLE = 1;
    public static final int LAYER_BELOW = 2;

    public static final int PHASE_ALL = 0;       // 全部方块
    public static final int PHASE_SHELL = 1;     // 仅外壳轮廓 (3D外部可见表皮，隐藏室内隔断/家具)
    public static final int PHASE_STRUCTURE = 2; // 仅主体结构 (实心大块框架，隐藏楼梯/半砖/栏杆/灯具等细节)
    public static final int PHASE_DETAILS = 3;   // 仅装饰细节 (楼梯/半砖/栏杆/门窗/光源/植物等收尾细节)

    public static final int ZONE_ALL = 0;        // 全图显示
    public static final int ZONE_SELECTION = 1;  // 仅选区框内施工
    public static final int ZONE_GRID = 2;       // 按网格分块施工

    public static final int STATUS_CORRECT = 0;
    public static final int STATUS_MISSING = 1;
    public static final int STATUS_WRONG_BLOCK = 2;
    public static final int STATUS_WRONG_STATE = 3;
    public static final int STATUS_EXTRA = 4;

    public record DecodedData(String name, int sizeX, int sizeY, int sizeZ,
                              BlockState[] palette, @Nullable short[] blocksShort, @Nullable int[] blocksInt,
                              int nonAirCount, ProjectionList contents) {}
    public ProjectionList contents = ProjectionList.NONE;

    public record RenderEntry(BlockPos worldPos, BlockState expectedState) {}

    public record HoverInfo(BlockPos worldPos, BlockState expectedState, BlockState actualState, int status) {}

    public record MaterialRow(Block block, String blockId, String displayName,
                              int totalNeeded, int placedCorrect, int missing) {}

    public record MaterialReport(int totalRequired, int totalCorrect, int totalMissing,
                                 int totalWrongBlock, int totalWrongState, List<MaterialRow> rows) {}

    private static final ClientProjection INSTANCE = new ClientProjection();

    public static ClientProjection get() {
        return INSTANCE;
    }

    // 16x16x16 Chunked GPU VBO Renderer
    public final ChunkedProjectionVbo chunkedVbo = new ChunkedProjectionVbo();

    // Chunk reassembly buffer
    private int incomingTransferId = -1;
    private int incomingTotalChunks = 0;
    private int incomingReceived = 0;
    @Nullable private byte[][] incomingChunks = null;

    // Active blueprint data
    public boolean active = false;
    public boolean visible = true;
    public boolean positioningMode = false;
    public int projectionId=-1;
    public String name = "";
    public int sizeX = 0, sizeY = 0, sizeZ = 0;
    public int totalNonAir = 0;
    private BlockState[] palette = new BlockState[0];
    @Nullable private short[] blocksShort = null;
    @Nullable private int[] blocksInt = null;

    // Cached 3D exterior shell mask (for PHASE_SHELL) & palette classification (for PHASE_STRUCTURE / DETAILS)
    @Nullable private BitSet outerShellMask = null;
    private boolean[] paletteIsDetail = new boolean[0];
    private String[] paletteBlockIds = new String[0];
    private String[] paletteCanonicalIds = new String[0];

    // World placement, transform & rendering settings
    public int originX = 0, originY = 64, originZ = 0;
    public int rotY = 0;
    public boolean flipX = false;
    public boolean flipZ = false;
    public int layerMode = LAYER_ALL;
    public int layerY = 0;
    public int phaseMode = PHASE_ALL;
    public int zoneMode = ZONE_ALL;
    public int gridCellSize = 32; // 16 / 32 / 48 / 64
    public int gridCellX = 0;
    public int gridCellZ = 0;
    public String focusBlockId = ""; // "" = show all materials; non-empty = focus ONLY this material

    public boolean validationEnabled = true;
    public boolean showExtraBlocks = false;
    public int renderRadius = 0; // 0 = FULL BUILDING (unlimited with Chunked VBO!), else 16..256
    public float projectionAlpha = 0.58f;
    public boolean farShellLod = true;
    public int nearTexRadius = 96;

    // Magic-wand-style Same-Material Chain Fill settings
    public boolean chainFillEnabled = false;
    public int chainFillMaxCount = 32; // 1 .. 256
    public int chainFillRadius = 8;    // 1 .. 32
    public boolean chainFill3D = true; // true = 26-neighbor 3D; false = same-layer 8-neighbor

    // v2.1.0 Projection Anchor Mode (0..5), Position Lock (for Shift+Scroll nudge), and Real-Surface-First Raytrace
    public int anchorMode = 0;            // 0=底心, 1=中心, 2=顶心, 3=点1, 4=底角, 5=站位
    public boolean positionLocked = false; // false=🔓可微调(Shift+滚轮), true=🔒已锁定
    public boolean snapToRealSurface = true; // true=贴实景优先(自动穿虚影), false=虚影优先

    // Pending restore / shared teammate projection
    @Nullable public PaletteStorage.SavedProjectionAnchor pendingRestore = null;
    @Nullable public S2CSharedProjectionPacket sharedIncoming = null;
    @Nullable private S2CSharedProjectionPacket pendingSharedApply = null;

    // Cached transformed palette
    private BlockState[] transformedPalette = new BlockState[0];
    private int cachedTransformKey = -1;

    // Aggregate stats updated by ChunkedProjectionVbo
    public int sliceCorrectCount = 0;
    public int sliceMissingCount = 0;
    public int sliceWrongBlockCount = 0;
    public int sliceWrongStateCount = 0;

    // Crosshair hover info
    @Nullable public HoverInfo hoveredBlock = null;

    // Synced Projection Loan Ledger
    public int loanCreditLimit = 1024;
    public int loanTotalDebt = 0;
    public boolean loanCanEditLimit = false;
    public final Map<String, Integer> loanDebts = new LinkedHashMap<>();
    public String loanUnresolvedTxId = "";
    public String loanUnresolvedTxReason = "";

    // Synced Material List stock counts from PocketPagesAPI v1 / Vanilla (separated available vs locked)
    public final Map<String, com.worldsculpt.network.S2CMaterialStockPacket.StockEntry> syncedMaterialStock = new HashMap<>();
    public boolean materialStockSynced = false;
    public boolean materialStockIncomplete = false;
    public String materialStockWarning = "";

    private int tickCounter = 0;

    private ClientProjection() {
        PaletteStorage.StorageData cfg = PaletteStorage.get();
        this.projectionAlpha = cfg.projectionAlpha;
        this.farShellLod = cfg.projectionFarLod;
        this.nearTexRadius = cfg.projectionNearTexRadius;
    }

    public void applyLoanState(int creditLimit, int totalDebt, boolean canEditLimit, Map<String, Integer> debts) {
        applyLoanState(creditLimit, totalDebt, canEditLimit, debts, "", "");
    }

    public void applyLoanState(int creditLimit, int totalDebt, boolean canEditLimit, Map<String, Integer> debts,
                               String unresolvedTxId, String unresolvedTxReason) {
        this.loanCreditLimit = creditLimit;
        this.loanTotalDebt = totalDebt;
        this.loanCanEditLimit = canEditLimit;
        this.loanDebts.clear();
        if (debts != null) this.loanDebts.putAll(debts);
        this.loanUnresolvedTxId = unresolvedTxId != null ? unresolvedTxId : "";
        this.loanUnresolvedTxReason = unresolvedTxReason != null ? unresolvedTxReason : "";
    }

    public void applyMaterialStock(boolean append, boolean incomplete, String warning,
                                   Map<String, com.worldsculpt.network.S2CMaterialStockPacket.StockEntry> stock) {
        if (!append) {
            this.syncedMaterialStock.clear();
            this.materialStockIncomplete = incomplete;
            this.materialStockWarning = warning != null ? warning : "";
            this.materialStockSynced = !incomplete;
        } else {
            if (incomplete) {
                this.materialStockIncomplete = true;
                if (warning != null && !warning.isEmpty()) this.materialStockWarning = warning;
            }
        }
        if (stock != null) this.syncedMaterialStock.putAll(stock);
    }

    public void receiveSharedProjection(S2CSharedProjectionPacket pkt) {
        this.sharedIncoming = pkt;
        ClientState.get().showToast("队友「" + pkt.senderName + "」共享了投影「" + pkt.fileName
                + "」，可在蓝图投影页点击「接收队友投影」同步！", false);
    }

    public void acceptSharedProjection() {
        if (sharedIncoming == null) return;
        pendingSharedApply = sharedIncoming;
        CompoundTag t = new CompoundTag();
        t.putString("name", sharedIncoming.fileName);
        t.putBoolean("shared", true);
        t.putString("sender", sharedIncoming.senderName);
        SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.REQUEST_PROJECTION, t));
        ClientState.get().showToast("正在加载队友共享的投影「" + sharedIncoming.fileName + "」...", false);
    }

    public void saveAnchorToConfig() {
        if (!active || name.isEmpty() || positioningMode) return;
        PaletteStorage.SavedProjectionAnchor a = new PaletteStorage.SavedProjectionAnchor();
        a.fileName = name;
        a.originX = originX;
        a.originY = originY;
        a.originZ = originZ;
        a.rotY = rotY;
        a.flipX = flipX;
        a.flipZ = flipZ;
        a.layerMode = layerMode;
        a.layerY = layerY;
        a.phaseMode = phaseMode;
        a.renderRadius = renderRadius;
        a.anchorMode = anchorMode;
        PaletteStorage.StorageData cfg = PaletteStorage.get();
        cfg.lastProjection = a;
        if (cfg.projectionBookmarks == null) cfg.projectionBookmarks = new java.util.LinkedHashMap<>();
        cfg.projectionBookmarks.remove(name);
        cfg.projectionBookmarks.put(name, a);
        while (cfg.projectionBookmarks.size() > 10) {
            String oldest = cfg.projectionBookmarks.keySet().iterator().next();
            cfg.projectionBookmarks.remove(oldest);
        }
        PaletteStorage.save();
    }

    public void requestRestoreSavedAnchor() {
        PaletteStorage.SavedProjectionAnchor saved = PaletteStorage.get().lastProjection;
        if (saved == null || saved.fileName == null || saved.fileName.isEmpty()) {
            ClientState.get().showToast("没有可恢复的上次投影记录", true);
            return;
        }
        pendingRestore = saved;
        CompoundTag t = new CompoundTag();
        t.putString("name", saved.fileName);
        SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.REQUEST_PROJECTION, t));
        ClientState.get().showToast("正在恢复上次投影「" + saved.fileName + "」...", false);
    }

    public void resetAll() {
        contents=ProjectionList.NONE;
        active = false;
        positioningMode = false;
        name = "";
        sizeX = sizeY = sizeZ = totalNonAir = 0;
        palette = new BlockState[0];
        transformedPalette = new BlockState[0];
        paletteIsDetail = new boolean[0];
        paletteBlockIds = new String[0];
        blocksShort = null;
        blocksInt = null;
        outerShellMask = null;
        incomingTransferId = -1;
        incomingChunks = null;
        hoveredBlock = null;
        loanDebts.clear();
        loanTotalDebt = 0;
        loanUnresolvedTxId = "";
        loanUnresolvedTxReason = "";
        syncedMaterialStock.clear();
        materialStockSynced = false;
        materialStockIncomplete = false;
        materialStockWarning = "";
        sharedIncoming = null;
        pendingSharedApply = null;
        pendingRestore = null;
        focusBlockId = "";
        chunkedVbo.clearAll();
    }

    public void markDirty() {
        chunkedVbo.invalidateAllChunks();
    }

    public void onBlockChanged(BlockPos pos) {
        if (!active || !visible || pos == null) return;
        chunkedVbo.invalidateWorldBlock(pos.getX(), pos.getY(), pos.getZ());
    }

    public boolean autoFollowLayer = false; // v3.3.0 Auto-follow player foot Y in SINGLE / BELOW layer mode

    public void setProjectionAlpha(float alpha) {
        this.projectionAlpha = Math.max(0.0f, Math.min(1.0f, alpha));
        PaletteStorage.get().projectionAlpha = this.projectionAlpha;
        PaletteStorage.save();
    }

    public void setFarShellLod(boolean farLod) {
        this.farShellLod = farLod;
        PaletteStorage.get().projectionFarLod = farLod;
        PaletteStorage.save();
        markDirty();
    }

    public void receiveChunk(int transferId, int chunkIndex, int totalChunks, byte[] data) {
        if (totalChunks <= 0 || chunkIndex < 0 || chunkIndex >= totalChunks) return;
        if (transferId != incomingTransferId) {
            incomingTransferId = transferId;
            incomingTotalChunks = totalChunks;
            incomingReceived = 0;
            incomingChunks = new byte[totalChunks][];
        }
        if (incomingChunks == null || chunkIndex >= incomingChunks.length) return;
        if (incomingChunks[chunkIndex] == null) {
            incomingChunks[chunkIndex] = data;
            incomingReceived++;
        }
        if (incomingReceived >= incomingTotalChunks) {
            ByteArrayOutputStream full = new ByteArrayOutputStream();
            for (byte[] part : incomingChunks) {
                if (part != null) full.write(part, 0, part.length);
            }
            incomingChunks = null;
            incomingTransferId = -1;
            try {
                DecodedData decoded = decodePayload(full.toByteArray());
                applyDecoded(decoded,(transferId & 0x40000000)!=0);
                projectionId=transferId;
                com.worldsculpt.client.gui.SurvivalFillScreen.clear();
            } catch (Exception e) {
                ClientState.get().showToast("蓝图投影解压失败: " + e.getMessage(), true);
            }
        }
    }

    /** Pure static RLE + Gzip decoder (callable in headless unit tests). */
    public static DecodedData decodePayload(byte[] compressed) throws IOException {
        try (BufferedInputStream bis = new BufferedInputStream(
                new GZIPInputStream(new ByteArrayInputStream(compressed), 65536), 65536);
             DataInputStream dis = new DataInputStream(bis)) {
            String bpName = dis.readUTF();
            int sx = dis.readInt();
            int sy = dis.readInt();
            int sz = dis.readInt();
            long vol = (long) sx * sy * sz;
            if (sx <= 0 || sy <= 0 || sz <= 0 || (long)sx*sy > 50_000_000L || vol > 50_000_000L) {
                throw new IOException("无效的投影尺寸: " + sx + "x" + sy + "x" + sz);
            }
            int palSize = readVarInt(dis);
            if (palSize<=0 || palSize>1_000_000) throw new IOException("无效投影调色板");
            BlockState[] pal = new BlockState[palSize];
            BlockState air = Blocks.AIR.defaultBlockState();
            for (int i = 0; i < palSize; i++) {
                String ser = dis.readUTF();
                pal[i] = parseStateSafe(ser, air);
            }
            boolean useInt = palSize > 65535;
            short[] sArr = useInt ? null : new short[(int) vol];
            int[] iArr = useInt ? new int[(int) vol] : null;

            int total = (int) vol;
            int cursor = 0;
            int nonAir = 0;
            while (cursor < total) {
                int pid = readVarInt(dis);
                int run = readVarInt(dis);
                if (pid < 0 || pid >= pal.length || run<=0 || run>total-cursor) throw new IOException("无效投影区段");
                int end = cursor+run;
                boolean isAir = (pid == 0) || pal[pid].isAir();
                if (!isAir) nonAir += (end - cursor);
                if (useInt) {
                    for (int k = cursor; k < end; k++) iArr[k] = pid;
                } else {
                    short sp = (short) pid;
                    if (sp != 0) {
                        for (int k = cursor; k < end; k++) sArr[k] = sp;
                    }
                }
                cursor = end;
            }
            return new DecodedData(bpName, sx, sy, sz, pal, sArr, iArr, nonAir, ProjectionList.read(dis));
        }
    }

    private static BlockState parseStateSafe(String serialized, BlockState fallback) {
        if (serialized == null || serialized.isEmpty() || "minecraft:air".equals(serialized)) return fallback;
        try {
            return BlockStateParser.parseForBlock(BuiltInRegistries.BLOCK.asLookup(), serialized, false).blockState();
        } catch (Exception e) {
            int br = serialized.indexOf('[');
            String base = br >= 0 ? serialized.substring(0, br) : serialized;
            ResourceLocation rl = ResourceLocation.tryParse(base);
            if (rl != null && BuiltInRegistries.BLOCK.containsKey(rl)) {
                return BuiltInRegistries.BLOCK.get(rl).defaultBlockState();
            }
            return fallback;
        }
    }

    private static int readVarInt(DataInputStream in) throws IOException {
        int res = 0, shift = 0;
        while (true) {
            int b = in.readUnsignedByte();
            if (shift==28 && (b&0xf8)!=0) throw new IOException("无效投影编号");
            res |= (b & 0x7F) << shift;
            if ((b & 0x80) == 0) return res;
            shift += 7;
        }
    }

    private void applyDecoded(DecodedData d, boolean repaint) {
        this.name = d.name();
        contents=d.contents();
        this.sizeX = d.sizeX();
        this.sizeY = d.sizeY();
        this.sizeZ = d.sizeZ();
        this.palette = d.palette();
        this.blocksShort = d.blocksShort();
        this.blocksInt = d.blocksInt();
        this.totalNonAir = d.nonAirCount();
        this.outerShellMask = null;
        this.active = true;
        if (!repaint) this.visible = true;
        this.cachedTransformKey = -1;
        this.focusBlockId = "";
        if (!repaint) { this.gridCellX=0; this.gridCellZ=0; }
        this.layerY = Math.max(0, Math.min(sizeY - 1, layerY));

        // Precompute detail classification & registry/canonical IDs once per palette entry (O(paletteSize))
        this.paletteIsDetail = new boolean[palette.length];
        this.paletteBlockIds = new String[palette.length];
        this.paletteCanonicalIds = new String[palette.length];
        for (int i = 0; i < palette.length; i++) {
            BlockState st = palette[i];
            paletteIsDetail[i] = classifyDetailBlock(st);
            ResourceLocation rl = BuiltInRegistries.BLOCK.getKey(st.getBlock());
            paletteBlockIds[i] = rl != null ? rl.toString() : "minecraft:air";
            paletteCanonicalIds[i] = com.worldsculpt.common.BlockItemResolver.canonicalKey(st.getBlock());
        }

        ClientState cs = ClientState.get();
        if (repaint) {
            rebuildTransformedPalette(); chunkedVbo.clearAll(); markDirty();
            if (Minecraft.getInstance().screen instanceof com.worldsculpt.client.gui.MaterialListScreen s)
                s.refreshAfterRepaint();
            return;
        }
        if (pendingSharedApply != null && pendingSharedApply.fileName.equals(name)) {
            S2CSharedProjectionPacket sh = pendingSharedApply;
            pendingSharedApply = null;
            this.originX = sh.originX;
            this.originY = sh.originY;
            this.originZ = sh.originZ;
            this.rotY = Math.floorMod(sh.rotY, 4);
            this.flipX = sh.flipX;
            this.flipZ = sh.flipZ;
            this.layerMode = sh.layerMode;
            this.layerY = Math.max(0, Math.min(sizeY - 1, sh.layerY));
            this.phaseMode = sh.phaseMode;
            this.positioningMode = false;
            cs.showToast("已同步队友「" + sh.senderName + "」的蓝图投影「" + name + "」到原位！", false);
        } else if (pendingRestore != null && pendingRestore.fileName.equals(name)) {
            PaletteStorage.SavedProjectionAnchor saved = pendingRestore;
            pendingRestore = null;
            applySavedAnchor(saved);
            cs.showToast("已恢复投影书签「" + name + "」（" + originX + "," + originY + "," + originZ + "）", false);
        } else {
            PaletteStorage.SavedProjectionAnchor bm = PaletteStorage.get().projectionBookmarks != null
                    ? PaletteStorage.get().projectionBookmarks.get(name) : null;
            if (bm != null && !cs.pasteLocked) {
                applySavedAnchor(bm);
                cs.showToast("已自动回到「" + name + "」上次锚点（" + originX + "," + originY + "," + originZ + "，点「重定位」可改位置）", false);
            } else {
                this.rotY = Math.floorMod(cs.pasteRotY, 4);
                this.flipX = cs.pasteFlipX;
                this.flipZ = cs.pasteFlipZ;
                this.anchorMode = Math.floorMod(cs.pasteAnchorMode, 6);
                Minecraft mc = Minecraft.getInstance();
                if (cs.pasteLocked && cs.lockedPasteTarget != null) {
                    setOriginFromTargetCenter(cs.lockedPasteTarget.offset(cs.pasteOffset));
                    this.positioningMode = false;
                    cs.showToast("蓝图投影「" + name + "」已锁定在目标位置（" + sizeX + "×" + sizeY + "×" + sizeZ + "）", false);
                } else if (mc.player != null) {
                    BlockHitResult hit = ClientState.raytraceBlock(ClientState.getToolReach());
                    BlockPos anchor = (this.anchorMode == 5 || hit == null)
                            ? mc.player.blockPosition() : hit.getBlockPos().above();
                    setOriginFromTargetCenter(anchor);
                    this.positioningMode = true;
                    cs.showToast("蓝图投影「" + name + "」就绪：移动准星选址，右键锚定（←/→旋转，Shift+滚轮沿视角推拉）", false);
                }
            }
        }
        rebuildTransformedPalette();
        chunkedVbo.clearAll();
        if (!positioningMode) saveAnchorToConfig();
    }

    private void applySavedAnchor(PaletteStorage.SavedProjectionAnchor saved) {
        this.originX = saved.originX;
        this.originY = saved.originY;
        this.originZ = saved.originZ;
        this.rotY = Math.floorMod(saved.rotY, 4);
        this.flipX = saved.flipX;
        this.flipZ = saved.flipZ;
        this.layerMode = saved.layerMode;
        this.layerY = Math.max(0, Math.min(sizeY - 1, saved.layerY));
        this.phaseMode = saved.phaseMode;
        this.renderRadius = saved.renderRadius;
        this.anchorMode = Math.floorMod(saved.anchorMode, 6);
        this.positioningMode = false;
    }

    private static boolean classifyDetailBlock(BlockState st) {
        if (st == null || st.isAir()) return false;
        Block b = st.getBlock();
        if (b instanceof StairBlock || b instanceof SlabBlock || b instanceof FenceBlock
                || b instanceof FenceGateBlock || b instanceof WallBlock || b instanceof TrapDoorBlock
                || b instanceof DoorBlock || b instanceof LanternBlock || b instanceof TorchBlock
                || b instanceof BushBlock || b instanceof VineBlock || b instanceof CarpetBlock
                || b instanceof SignBlock || b instanceof ButtonBlock || b instanceof PressurePlateBlock
                || b instanceof IronBarsBlock || b instanceof ChainBlock || b instanceof FlowerPotBlock
                || b instanceof BaseEntityBlock) {
            return true;
        }
        return !st.canOcclude();
    }

    /**
     * Computes 3D Exterior Shell mask via outside-air flood fill from the 6 bounding faces.
     * Any non-air block adjacent to outside air (or on the outer boundary) is marked as shell!
     * Interior rooms, partitions, and furniture remain hidden in PHASE_SHELL mode!
     */
    private void ensureOuterShellMask() {
        if (outerShellMask != null || !active || sizeX <= 0) return;
        int total = sizeX * sizeY * sizeZ;
        BitSet shell = new BitSet(total);
        if (total > 20_000_000) {
            // Ultra-giant fallback: mark any non-air block with at least 1 air neighbor
            for (int y = 0; y < sizeY; y++) {
                for (int z = 0; z < sizeZ; z++) {
                    for (int x = 0; x < sizeX; x++) {
                        int idx = (y * sizeZ + z) * sizeX + x;
                        if (getRawPaletteIndexFlat(idx) == 0) continue;
                        if (x == 0 || x == sizeX - 1 || y == 0 || y == sizeY - 1 || z == 0 || z == sizeZ - 1
                                || isLocalAir(x - 1, y, z) || isLocalAir(x + 1, y, z)
                                || isLocalAir(x, y - 1, z) || isLocalAir(x, y + 1, z)
                                || isLocalAir(x, y, z - 1) || isLocalAir(x, y, z + 1)) {
                            shell.set(idx);
                        }
                    }
                }
            }
            outerShellMask = shell;
            return;
        }

        // Fast primitive-array BFS over outside air cells
        BitSet visitedAir = new BitSet(total);
        int[] queue = new int[Math.min(total, 65536)];
        int qHead = 0, qTail = 0;
        int qMask = 0;

        // Actually use an expandable ring queue via primitive int[]
        int[] ring = new int[Math.max(4096, Math.min(total, 262144))];
        int cap = ring.length;
        int head = 0, tail = 0, count = 0;

        // Seed all 6 boundary faces: non-air boundary blocks are shell; air boundary blocks seed outside-air BFS!
        for (int y = 0; y < sizeY; y++) {
            for (int z = 0; z < sizeZ; z++) {
                for (int x = 0; x < sizeX; x++) {
                    if (x != 0 && x != sizeX - 1 && y != 0 && y != sizeY - 1 && z != 0 && z != sizeZ - 1) continue;
                    int idx = (y * sizeZ + z) * sizeX + x;
                    if (getRawPaletteIndexFlat(idx) == 0) {
                        if (!visitedAir.get(idx)) {
                            visitedAir.set(idx);
                            if (count == cap) {
                                int[] grown = new int[cap * 2];
                                for (int k = 0; k < count; k++) grown[k] = ring[(head + k) % cap];
                                ring = grown; head = 0; tail = count; cap = ring.length;
                            }
                            ring[tail] = idx;
                            tail = (tail + 1) % cap;
                            count++;
                        }
                    } else {
                        shell.set(idx);
                    }
                }
            }
        }

        int strideY = sizeZ * sizeX;
        while (count > 0) {
            int cur = ring[head];
            head = (head + 1) % cap;
            count--;

            int cy = cur / strideY;
            int rem = cur - cy * strideY;
            int cz = rem / sizeX;
            int cx = rem - cz * sizeX;

            // 6 neighbors
            for (int d = 0; d < 6; d++) {
                int nx = cx + (d == 4 ? -1 : d == 5 ? 1 : 0);
                int ny = cy + (d == 0 ? -1 : d == 1 ? 1 : 0);
                int nz = cz + (d == 2 ? -1 : d == 3 ? 1 : 0);
                if (nx < 0 || nx >= sizeX || ny < 0 || ny >= sizeY || nz < 0 || nz >= sizeZ) continue;
                int nIdx = (ny * sizeZ + nz) * sizeX + nx;
                if (getRawPaletteIndexFlat(nIdx) == 0) {
                    if (!visitedAir.get(nIdx)) {
                        visitedAir.set(nIdx);
                        if (count == cap) {
                            int[] grown = new int[cap * 2];
                            for (int k = 0; k < count; k++) grown[k] = ring[(head + k) % cap];
                            ring = grown; head = 0; tail = count; cap = ring.length;
                        }
                        ring[tail] = nIdx;
                        tail = (tail + 1) % cap;
                        count++;
                    }
                } else {
                    // Touched by outside air -> part of the exterior building shell!
                    shell.set(nIdx);
                }
            }
        }
        outerShellMask = shell;
    }

    private boolean isLocalAir(int x, int y, int z) {
        if (x < 0 || x >= sizeX || y < 0 || y >= sizeY || z < 0 || z >= sizeZ) return true;
        return getRawPaletteIndex(x, y, z) == 0;
    }

    private int getRawPaletteIndexFlat(int idx) {
        if (blocksInt != null) return blocksInt[idx];
        return blocksShort != null ? (blocksShort[idx] & 0xFFFF) : 0;
    }

    public BlockPos computeAnchorTransformedOffset() {
        int lx, ly, lz;
        switch (Math.floorMod(anchorMode, 6)) {
            case 1 -> { lx = sizeX / 2; ly = sizeY / 2; lz = sizeZ / 2; } // 中心
            case 2 -> { lx = sizeX / 2; ly = Math.max(0, sizeY - 1); lz = sizeZ / 2; } // 顶心
            case 3, 4 -> { lx = 0; ly = 0; lz = 0; } // 点1 / 底角
            default -> { lx = sizeX / 2; ly = 0; lz = sizeZ / 2; } // 0=底心, 5=站位
        }
        BlockPos off = TransformUtil.apply(lx, ly, lz, rotY, flipX, flipZ);
        if (Math.floorMod(anchorMode, 6) == 4) {
            // Bottom-min corner in transformed space
            BlockPos c0 = TransformUtil.apply(0, 0, 0, rotY, flipX, flipZ);
            BlockPos c1 = TransformUtil.apply(Math.max(0, sizeX - 1), 0, Math.max(0, sizeZ - 1), rotY, flipX, flipZ);
            return new BlockPos(Math.min(c0.getX(), c1.getX()), 0, Math.min(c0.getZ(), c1.getZ()));
        }
        return off;
    }

    public void setOriginFromTargetCenter(BlockPos targetPos) {
        BlockPos tOff = computeAnchorTransformedOffset();
        this.originX = targetPos.getX() - tOff.getX();
        this.originY = targetPos.getY() - tOff.getY();
        this.originZ = targetPos.getZ() - tOff.getZ();
        markDirty();
    }

    public void setOriginExact(int x, int y, int z) {
        if (this.originX == x && this.originY == y && this.originZ == z) return;
        this.originX = x;
        this.originY = y;
        this.originZ = z;
        markDirty();
        saveAnchorToConfig();
    }

    public void setOriginToPlayerFeet(BlockPos feetPos) {
        setOriginFromTargetCenter(feetPos);
        this.positioningMode = false;
        saveAnchorToConfig();
    }

    public void moveOrigin(int dx, int dy, int dz) {
        this.originX += dx;
        this.originY += dy;
        this.originZ += dz;
        markDirty();
        saveAnchorToConfig();
    }

    public void rotateCW() {
        rotY = (rotY + 1) % 4;
        rebuildTransformedPalette();
        markDirty();
        saveAnchorToConfig();
    }

    public void rotateCCW() {
        rotY = (rotY + 3) % 4;
        rebuildTransformedPalette();
        markDirty();
        saveAnchorToConfig();
    }

    public void toggleFlipX() {
        flipX = !flipX;
        rebuildTransformedPalette();
        markDirty();
        saveAnchorToConfig();
    }

    public void toggleFlipZ() {
        flipZ = !flipZ;
        rebuildTransformedPalette();
        markDirty();
        saveAnchorToConfig();
    }

    public void stepLayer(int delta) {
        if (!active || sizeY <= 0) return;
        if (layerMode == LAYER_ALL) layerMode = LAYER_SINGLE;
        layerY = Math.max(0, Math.min(sizeY - 1, layerY + delta));
        markDirty();
        saveAnchorToConfig();
    }

    public String getLayerModeLabel() {
        return switch (layerMode) {
            case LAYER_SINGLE -> "单层 Y=" + (layerY + 1) + "/" + sizeY;
            case LAYER_BELOW -> "以下 1~" + (layerY + 1) + "/" + sizeY;
            default -> "全层 (" + sizeY + "层)";
        };
    }

    public String getPhaseModeLabel() {
        return switch (phaseMode) {
            case PHASE_SHELL -> "仅外壳轮廓";
            case PHASE_STRUCTURE -> "仅主体结构";
            case PHASE_DETAILS -> "仅装饰细节";
            default -> "全部阶段";
        };
    }

    public String getZoneModeLabel() {
        return switch (zoneMode) {
            case ZONE_SELECTION -> "选区施工区";
            case ZONE_GRID -> "网格[" + (gridCellX + 1) + "," + (gridCellZ + 1) + "](" + gridCellSize + "格)";
            default -> "全图";
        };
    }

    public int getGridColsX() {
        BlockPos ws = getWorldSize();
        return Math.max(1, (ws.getX() + gridCellSize - 1) / gridCellSize);
    }

    public int getGridColsZ() {
        BlockPos ws = getWorldSize();
        return Math.max(1, (ws.getZ() + gridCellSize - 1) / gridCellSize);
    }

    public boolean isZoneClipped() {
        return zoneMode != ZONE_ALL;
    }

    public int getActiveZoneMinX() {
        BlockPos wMin = getWorldMinCorner();
        BlockPos wSize = getWorldSize();
        int bx0 = wMin.getX();
        int bx1 = wMin.getX() + wSize.getX() - 1;
        if (zoneMode == ZONE_SELECTION && ClientState.get().hasSelection && ClientState.get().selMin != null) {
            return Math.max(bx0, ClientState.get().selMin.getX());
        }
        if (zoneMode == ZONE_GRID) {
            int cx = Math.max(0, Math.min(getGridColsX() - 1, gridCellX));
            return Math.min(bx1, bx0 + cx * gridCellSize);
        }
        return bx0;
    }

    public int getActiveZoneMaxX() {
        BlockPos wMin = getWorldMinCorner();
        BlockPos wSize = getWorldSize();
        int bx0 = wMin.getX();
        int bx1 = wMin.getX() + wSize.getX() - 1;
        if (zoneMode == ZONE_SELECTION && ClientState.get().hasSelection && ClientState.get().selMax != null) {
            return Math.min(bx1, ClientState.get().selMax.getX());
        }
        if (zoneMode == ZONE_GRID) {
            int cx = Math.max(0, Math.min(getGridColsX() - 1, gridCellX));
            return Math.min(bx1, bx0 + (cx + 1) * gridCellSize - 1);
        }
        return bx1;
    }

    public int getActiveZoneMinZ() {
        BlockPos wMin = getWorldMinCorner();
        BlockPos wSize = getWorldSize();
        int bz0 = wMin.getZ();
        int bz1 = wMin.getZ() + wSize.getZ() - 1;
        if (zoneMode == ZONE_SELECTION && ClientState.get().hasSelection && ClientState.get().selMin != null) {
            return Math.max(bz0, ClientState.get().selMin.getZ());
        }
        if (zoneMode == ZONE_GRID) {
            int cz = Math.max(0, Math.min(getGridColsZ() - 1, gridCellZ));
            return Math.min(bz1, bz0 + cz * gridCellSize);
        }
        return bz0;
    }

    public int getActiveZoneMaxZ() {
        BlockPos wMin = getWorldMinCorner();
        BlockPos wSize = getWorldSize();
        int bz0 = wMin.getZ();
        int bz1 = wMin.getZ() + wSize.getZ() - 1;
        if (zoneMode == ZONE_SELECTION && ClientState.get().hasSelection && ClientState.get().selMax != null) {
            return Math.min(bz1, ClientState.get().selMax.getZ());
        }
        if (zoneMode == ZONE_GRID) {
            int cz = Math.max(0, Math.min(getGridColsZ() - 1, gridCellZ));
            return Math.min(bz1, bz0 + (cz + 1) * gridCellSize - 1);
        }
        return bz1;
    }

    public int getActiveZoneMinY() {
        int y0 = originY + getActiveMinLocalY();
        if (zoneMode == ZONE_SELECTION && ClientState.get().hasSelection && ClientState.get().selMin != null) {
            return Math.max(y0, ClientState.get().selMin.getY());
        }
        return y0;
    }

    public int getActiveZoneMaxY() {
        int y1 = originY + getActiveMaxLocalY();
        if (zoneMode == ZONE_SELECTION && ClientState.get().hasSelection && ClientState.get().selMax != null) {
            return Math.min(y1, ClientState.get().selMax.getY());
        }
        return y1;
    }

    public long computeFilterSignature() {
        long h = 1469598103934665603L;
        h = (h ^ originX) * 1099511628211L;
        h = (h ^ originY) * 1099511628211L;
        h = (h ^ originZ) * 1099511628211L;
        h = (h ^ rotY) * 1099511628211L;
        h = (h ^ (flipX ? 1 : 0)) * 1099511628211L;
        h = (h ^ (flipZ ? 1 : 0)) * 1099511628211L;
        h = (h ^ layerMode) * 1099511628211L;
        h = (h ^ layerY) * 1099511628211L;
        h = (h ^ phaseMode) * 1099511628211L;
        h = (h ^ zoneMode) * 1099511628211L;
        h = (h ^ gridCellSize) * 1099511628211L;
        h = (h ^ gridCellX) * 1099511628211L;
        h = (h ^ gridCellZ) * 1099511628211L;
        h = (h ^ (validationEnabled ? 1 : 0)) * 1099511628211L;
        h = (h ^ (showExtraBlocks ? 1 : 0)) * 1099511628211L;
        h = (h ^ (positioningMode ? 1 : 0)) * 1099511628211L;
        h = (h ^ focusBlockId.hashCode()) * 1099511628211L;
        if (zoneMode == ZONE_SELECTION && ClientState.get().selMin != null && ClientState.get().selMax != null) {
            h = (h ^ ClientState.get().selMin.asLong()) * 1099511628211L;
            h = (h ^ ClientState.get().selMax.asLong()) * 1099511628211L;
        }
        return h;
    }

    private void rebuildTransformedPalette() {
        int key = (Math.floorMod(rotY, 4) << 2) | (flipX ? 2 : 0) | (flipZ ? 1 : 0);
        if (key == cachedTransformKey && transformedPalette.length == palette.length) return;
        transformedPalette = new BlockState[palette.length];
        for (int i = 0; i < palette.length; i++) {
            transformedPalette[i] = TransformUtil.transformBlockState(palette[i], rotY, flipX, flipZ);
        }
        cachedTransformKey = key;
    }

    public int getRawPaletteIndex(int dx, int dy, int dz) {
        if (dx < 0 || dx >= sizeX || dy < 0 || dy >= sizeY || dz < 0 || dz >= sizeZ) return 0;
        int idx = (dy * sizeZ + dz) * sizeX + dx;
        return getRawPaletteIndexFlat(idx);
    }

    /** Exact O(1) world-coordinate lookup (unfiltered by phase/focus/zone). */
    @Nullable
    public BlockState getExpectedStateAt(int wx, int wy, int wz) {
        if (!active || sizeX <= 0) return null;
        int dy = wy - originY;
        if (dy < 0 || dy >= sizeY) return null;
        int localIdx = worldToLocalFlatIndex(wx, dy, wz);
        if (localIdx < 0) return null;
        int pid = getRawPaletteIndexFlat(localIdx);
        rebuildTransformedPalette();
        return (pid >= 0 && pid < transformedPalette.length) ? transformedPalette[pid] : Blocks.AIR.defaultBlockState();
    }

    /**
     * Filtered O(1) lookup applying active Layer, Zone, Phase (Shell/Structure/Details), and Focus Material.
     * Returns null if outside or filtered out; returns AIR state if blueprint explicitly has air there.
     */
    @Nullable
    public BlockState getExpectedStateFiltered(int wx, int wy, int wz) {
        if (!active || sizeX <= 0) return null;
        if (wx < getActiveZoneMinX() || wx > getActiveZoneMaxX()
                || wy < getActiveZoneMinY() || wy > getActiveZoneMaxY()
                || wz < getActiveZoneMinZ() || wz > getActiveZoneMaxZ()) {
            return null;
        }
        int dy = wy - originY;
        if (dy < 0 || dy >= sizeY) return null;
        int localIdx = worldToLocalFlatIndex(wx, dy, wz);
        if (localIdx < 0) return null;

        int pid = getRawPaletteIndexFlat(localIdx);
        if (pid <= 0 || pid >= palette.length) {
            return Blocks.AIR.defaultBlockState();
        }
        rebuildTransformedPalette();
        BlockState st = transformedPalette[pid];
        if (st.isAir()) return st;

        // Focus Material filter
        if (!focusBlockId.isEmpty()
                && !focusBlockId.equals(paletteBlockIds[pid])
                && !(pid < paletteCanonicalIds.length && focusBlockId.equals(paletteCanonicalIds[pid]))) {
            return null;
        }

        // Construction Phase filter
        if (phaseMode == PHASE_SHELL) {
            ensureOuterShellMask();
            if (outerShellMask != null && !outerShellMask.get(localIdx)) return null;
        } else if (phaseMode == PHASE_STRUCTURE) {
            if (paletteIsDetail[pid]) return null;
        } else if (phaseMode == PHASE_DETAILS) {
            if (!paletteIsDetail[pid]) return null;
        }

        return st;
    }

    private int worldToLocalFlatIndex(int wx, int dy, int wz) {
        int tx = wx - originX;
        int tz = wz - originZ;
        int rx = flipX ? -tx : tx;
        int rz = flipZ ? -tz : tz;
        int dx, dz;
        switch (Math.floorMod(rotY, 4)) {
            case 1 -> { dx = rz; dz = -rx; }
            case 2 -> { dx = -rx; dz = -rz; }
            case 3 -> { dx = -rz; dz = rx; }
            default -> { dx = rx; dz = rz; }
        }
        if (dx < 0 || dx >= sizeX || dz < 0 || dz >= sizeZ) return -1;
        return (dy * sizeZ + dz) * sizeX + dx;
    }

    /**
     * Magic-wand-style BFS Same-Material Chain Fill target collector!
     * Starts at `start` and collects up to `chainFillMaxCount` connected missing blocks
     * within `chainFillRadius` sharing the EXACT same Block type (keeping each block's individual orientation!).
     */
    public List<RenderEntry> collectChainFillTargets(ClientLevel level, HoverInfo start) {
        if (start == null || level == null) return List.of();
        if (!chainFillEnabled || start.status() != STATUS_MISSING) {
            return List.of(new RenderEntry(start.worldPos(), start.expectedState()));
        }
        int maxCount = Math.max(1, Math.min(256, chainFillMaxCount));
        int maxRad = Math.max(1, Math.min(32, chainFillRadius));
        int maxRadSq = maxRad * maxRad;
        Block targetBlock = start.expectedState().getBlock();

        List<RenderEntry> result = new ArrayList<>();
        Set<BlockPos> visited = new HashSet<>();
        ArrayDeque<BlockPos> queue = new ArrayDeque<>();
        BlockPos originPos = start.worldPos();
        visited.add(originPos);
        queue.add(originPos);

        int dyMin = chainFill3D ? -1 : 0;
        int dyMax = chainFill3D ? 1 : 0;

        while (!queue.isEmpty() && result.size() < maxCount) {
            BlockPos cur = queue.poll();
            BlockState exp = getExpectedStateFiltered(cur.getX(), cur.getY(), cur.getZ());
            if (exp == null || exp.isAir() || exp.getBlock() != targetBlock) continue;
            BlockState actual = level.getBlockState(cur);
            if (!actual.isAir() && !actual.canBeReplaced()) continue;

            result.add(new RenderEntry(cur, exp));
            if (result.size() >= maxCount) break;

            for (int dy = dyMin; dy <= dyMax; dy++) {
                for (int dz = -1; dz <= 1; dz++) {
                    for (int dx = -1; dx <= 1; dx++) {
                        if (dx == 0 && dy == 0 && dz == 0) continue;
                        BlockPos next = cur.offset(dx, dy, dz);
                        if (next.distSqr(originPos) > maxRadSq) continue;
                        if (!visited.add(next)) continue;
                        BlockState nExp = getExpectedStateFiltered(next.getX(), next.getY(), next.getZ());
                        if (nExp != null && !nExp.isAir() && nExp.getBlock() == targetBlock) {
                            BlockState nAct = level.getBlockState(next);
                            if (nAct.isAir() || nAct.canBeReplaced()) {
                                queue.add(next);
                            }
                        }
                    }
                }
            }
        }
        return result.isEmpty() ? List.of(new RenderEntry(start.worldPos(), start.expectedState())) : result;
    }

    public int getActiveMinLocalY() {
        return layerMode == LAYER_SINGLE ? Math.max(0, Math.min(sizeY - 1, layerY)) : 0;
    }

    public int getActiveMaxLocalY() {
        if (layerMode == LAYER_ALL) return Math.max(0, sizeY - 1);
        return Math.max(0, Math.min(sizeY - 1, layerY));
    }

    public BlockPos getWorldMinCorner() {
        BlockPos minOff = TransformUtil.computeMinTransformedCorner(sizeX, sizeY, sizeZ, rotY, flipX, flipZ);
        return new BlockPos(originX + minOff.getX(), originY + minOff.getY(), originZ + minOff.getZ());
    }

    public BlockPos getWorldSize() {
        return TransformUtil.computeTransformedSize(sizeX, sizeY, sizeZ, rotY);
    }

    public void clientTick() {
        if (!active) {
            hoveredBlock = null;
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null) {
            hoveredBlock = null;
            return;
        }

        if (positioningMode) {
            BlockHitResult hit = ClientState.raytraceBlock(ClientState.getToolReach());
            BlockPos aim = (anchorMode == 5 || hit == null)
                    ? mc.player.blockPosition()
                    : hit.getBlockPos().above();
            BlockPos off = ClientState.get().pasteOffset;
            BlockPos tOff = computeAnchorTransformedOffset();
            int nx = aim.getX() - tOff.getX() + off.getX();
            int ny = aim.getY() - tOff.getY() + off.getY();
            int nz = aim.getZ() - tOff.getZ() + off.getZ();
            if (nx != originX || ny != originY || nz != originZ) {
                originX = nx;
                originY = ny;
                originZ = nz;
                markDirty();
            }
        } else {
            if (autoFollowLayer && visible && sizeY > 0 && (layerMode == LAYER_SINGLE || layerMode == LAYER_BELOW)) {
                int targetY = Math.max(0, Math.min(sizeY - 1, mc.player.blockPosition().getY() - originY));
                if (targetY != layerY) {
                    layerY = targetY;
                    markDirty();
                }
            }
            // Lightweight nearby-chunk check every 15 ticks ONLY around player (handles remote teammate edits without full rescan!)
            tickCounter++;
            if (visible && tickCounter % 15 == 0) {
                BlockPos pp = mc.player.blockPosition();
                chunkedVbo.invalidateWorldBlock(pp.getX(), pp.getY(), pp.getZ());
            }
        }

        hoveredBlock = (visible && !positioningMode) ? raytraceProjection(mc, 10.0) : null;
    }

    public boolean lenientStateCheck = true;

    /**
     * Compares actual world BlockState against expected blueprint BlockState.
     * In lenient mode (default ON), ignores interactive/transient/auto-connected properties such as
     * door/trapdoor/fence-gate OPEN & POWERED, leaf DISTANCE & PERSISTENT, bed OCCUPIED, crop/vine AGE & STAGE,
     * and auto-connecting horizontal/wall edges on fences/walls/panes — while strictly checking facing/half/hinge/type/axis/shape.
     */
    public static boolean statesMatch(BlockState actual, BlockState expected, boolean lenient) {
        if (actual == expected || actual.equals(expected)) return true;
        if (!lenient || actual.getBlock() != expected.getBlock()) return false;
        Block blk = expected.getBlock();
        boolean isConnector = blk instanceof net.minecraft.world.level.block.CrossCollisionBlock
                || blk instanceof net.minecraft.world.level.block.WallBlock;
        for (var prop : expected.getProperties()) {
            if (isIgnoredLenientProperty(prop, isConnector)) continue;
            if (!actual.hasProperty(prop)) return false;
            if (!actual.getValue(prop).equals(expected.getValue(prop))) return false;
        }
        return true;
    }

    private static boolean isIgnoredLenientProperty(net.minecraft.world.level.block.state.properties.Property<?> prop, boolean isConnector) {
        if (prop == net.minecraft.world.level.block.state.properties.BlockStateProperties.OPEN
                || prop == net.minecraft.world.level.block.state.properties.BlockStateProperties.POWERED
                || prop == net.minecraft.world.level.block.state.properties.BlockStateProperties.OCCUPIED
                || prop == net.minecraft.world.level.block.state.properties.BlockStateProperties.DISTANCE
                || prop == net.minecraft.world.level.block.state.properties.BlockStateProperties.PERSISTENT
                || prop == net.minecraft.world.level.block.state.properties.BlockStateProperties.STAGE
                || prop == net.minecraft.world.level.block.state.properties.BlockStateProperties.AGE_1
                || prop == net.minecraft.world.level.block.state.properties.BlockStateProperties.AGE_2
                || prop == net.minecraft.world.level.block.state.properties.BlockStateProperties.AGE_3
                || prop == net.minecraft.world.level.block.state.properties.BlockStateProperties.AGE_4
                || prop == net.minecraft.world.level.block.state.properties.BlockStateProperties.AGE_5
                || prop == net.minecraft.world.level.block.state.properties.BlockStateProperties.AGE_7
                || prop == net.minecraft.world.level.block.state.properties.BlockStateProperties.AGE_15
                || prop == net.minecraft.world.level.block.state.properties.BlockStateProperties.AGE_25) {
            return true;
        }
        if (isConnector && (prop == net.minecraft.world.level.block.state.properties.BlockStateProperties.NORTH
                || prop == net.minecraft.world.level.block.state.properties.BlockStateProperties.SOUTH
                || prop == net.minecraft.world.level.block.state.properties.BlockStateProperties.EAST
                || prop == net.minecraft.world.level.block.state.properties.BlockStateProperties.WEST
                || prop == net.minecraft.world.level.block.state.properties.BlockStateProperties.UP
                || prop == net.minecraft.world.level.block.state.properties.BlockStateProperties.NORTH_WALL
                || prop == net.minecraft.world.level.block.state.properties.BlockStateProperties.SOUTH_WALL
                || prop == net.minecraft.world.level.block.state.properties.BlockStateProperties.EAST_WALL
                || prop == net.minecraft.world.level.block.state.properties.BlockStateProperties.WEST_WALL)) {
            return true;
        }
        return false;
    }

    public boolean statesMatch(BlockState actual, BlockState expected) {
        return statesMatch(actual, expected, this.lenientStateCheck);
    }

    public record IssueEntry(BlockPos pos, int status, double distSq) {}

    public record IssueSummary(List<IssueEntry> wrongBlocks, List<IssueEntry> wrongStates, List<IssueEntry> missing) {}

    public IssueSummary collectIssuesSorted(Minecraft mc, int maxPerCategory) {
        if (!active || mc.player == null || mc.level == null) {
            return new IssueSummary(List.of(), List.of(), List.of());
        }
        rebuildTransformedPalette();
        int minX = getActiveZoneMinX(), maxX = getActiveZoneMaxX();
        int minZ = getActiveZoneMinZ(), maxZ = getActiveZoneMaxZ();
        int minY = originY + getActiveMinLocalY();
        int maxY = originY + getActiveMaxLocalY();
        double px = mc.player.getX(), py = mc.player.getY() + 1.0, pz = mc.player.getZ();

        List<IssueEntry> wb = new ArrayList<>();
        List<IssueEntry> ws = new ArrayList<>();
        List<IssueEntry> ms = new ArrayList<>();
        BlockPos.MutableBlockPos mpos = new BlockPos.MutableBlockPos();
        int stepLimit = 350_000;
        int checked = 0;
        for (int wy = minY; wy <= maxY && checked < stepLimit; wy++) {
            int dy = wy - originY;
            if (dy < 0 || dy >= sizeY) continue;
            for (int wz = minZ; wz <= maxZ && checked < stepLimit; wz++) {
                for (int wx = minX; wx <= maxX && checked < stepLimit; wx++) {
                    checked++;
                    BlockState expected = getExpectedStateFiltered(wx, wy, wz);
                    if (expected == null || expected.isAir()) continue;
                    mpos.set(wx, wy, wz);
                    if (!mc.level.isLoaded(mpos)) continue;
                    BlockState actual = mc.level.getBlockState(mpos);
                    if (statesMatch(actual, expected)) continue;
                    double dx = wx + 0.5 - px, ddy = wy + 0.5 - py, dz = wz + 0.5 - pz;
                    double d2 = dx * dx + ddy * ddy + dz * dz;
                    if (actual.isAir() || actual.canBeReplaced()) {
                        ms.add(new IssueEntry(mpos.immutable(), STATUS_MISSING, d2));
                    } else if (actual.getBlock() == expected.getBlock()) {
                        ws.add(new IssueEntry(mpos.immutable(), STATUS_WRONG_STATE, d2));
                    } else {
                        wb.add(new IssueEntry(mpos.immutable(), STATUS_WRONG_BLOCK, d2));
                    }
                }
            }
        }
        Comparator<IssueEntry> byDist = Comparator.comparingDouble(IssueEntry::distSq);
        wb.sort(byDist);
        ws.sort(byDist);
        ms.sort(byDist);
        if (wb.size() > maxPerCategory) wb = new ArrayList<>(wb.subList(0, maxPerCategory));
        if (ws.size() > maxPerCategory) ws = new ArrayList<>(ws.subList(0, maxPerCategory));
        if (ms.size() > maxPerCategory) ms = new ArrayList<>(ms.subList(0, maxPerCategory));
        return new IssueSummary(wb, ws, ms);
    }

    @Nullable
    private HoverInfo raytraceProjection(Minecraft mc, double reach) {
        if (mc.player == null || mc.level == null) return null;

        // v2.1.0 Snap-to-Real-Surface mode: pass through front floating ghosts to target the exact real block face
        // the player is aiming at (prevents multi-layer front ghosts from blocking back-wall placement!)
        if (snapToRealSurface) {
            BlockHitResult realHit = ClientState.raytraceBlock(reach);
            if (realHit != null) {
                BlockPos hitPos = realHit.getBlockPos();
                BlockState hitActual = mc.level.getBlockState(hitPos);
                // 1) Check if the aimed real block itself is wrong/misoriented in the projection
                BlockState hitExpected = getExpectedStateFiltered(hitPos.getX(), hitPos.getY(), hitPos.getZ());
                if (hitExpected != null && !hitExpected.isAir() && !statesMatch(hitActual, hitExpected)) {
                    int st = (hitActual.getBlock() == hitExpected.getBlock()) ? STATUS_WRONG_STATE : STATUS_WRONG_BLOCK;
                    return new HoverInfo(hitPos.immutable(), hitExpected, hitActual, st);
                }
                // 2) Check the adjacent placement cell directly touching the aimed real face!
                BlockPos adj = hitPos.relative(realHit.getDirection());
                BlockState adjExpected = getExpectedStateFiltered(adj.getX(), adj.getY(), adj.getZ());
                if (adjExpected != null && !adjExpected.isAir()) {
                    BlockState adjActual = mc.level.getBlockState(adj);
                    if (adjActual.isAir() || adjActual.canBeReplaced()) {
                        return new HoverInfo(adj.immutable(), adjExpected, adjActual, STATUS_MISSING);
                    } else if (!statesMatch(adjActual, adjExpected)) {
                        int st = (adjActual.getBlock() == adjExpected.getBlock()) ? STATUS_WRONG_STATE : STATUS_WRONG_BLOCK;
                        return new HoverInfo(adj.immutable(), adjExpected, adjActual, st);
                    }
                }
            }
        }

        // Fallback (or ghost-first mode): march along look ray to hit nearest missing/wrong projection block
        Vec3 eye = mc.player.getEyePosition(1.0f);
        Vec3 look = mc.player.getViewVector(1.0f);

        int lastX = Integer.MIN_VALUE, lastY = Integer.MIN_VALUE, lastZ = Integer.MIN_VALUE;
        BlockPos.MutableBlockPos mpos = new BlockPos.MutableBlockPos();
        for (double dist = 0.25; dist <= reach; dist += 0.16) {
            int wx = (int) Math.floor(eye.x + look.x * dist);
            int wy = (int) Math.floor(eye.y + look.y * dist);
            int wz = (int) Math.floor(eye.z + look.z * dist);
            if (wx == lastX && wy == lastY && wz == lastZ) continue;
            lastX = wx; lastY = wy; lastZ = wz;

            mpos.set(wx, wy, wz);
            BlockState actual = mc.level.getBlockState(mpos);
            BlockState expected = getExpectedStateFiltered(wx, wy, wz);

            if (expected != null && !expected.isAir()) {
                if (actual.isAir() || actual.canBeReplaced()) {
                    return new HoverInfo(mpos.immutable(), expected, actual, STATUS_MISSING);
                } else if (!statesMatch(actual, expected)) {
                    int st = (actual.getBlock() == expected.getBlock()) ? STATUS_WRONG_STATE : STATUS_WRONG_BLOCK;
                    return new HoverInfo(mpos.immutable(), expected, actual, st);
                }
            }
            if (!actual.isAir() && actual.canOcclude()) {
                return null;
            }
        }
        return null;
    }

    /**
     * Computes exact Material List respecting the active Zone (Full / Selection / Grid) and Phase filter!
     */
    public MaterialReport computeMaterialList(boolean layerOnly) {
        if (!active || sizeX <= 0) {
            return new MaterialReport(0, 0, 0, 0, 0, List.of());
        }
        rebuildTransformedPalette();
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;

        int minX = getActiveZoneMinX();
        int maxX = getActiveZoneMaxX();
        int minZ = getActiveZoneMinZ();
        int maxZ = getActiveZoneMaxZ();
        int minY = layerOnly ? (originY + getActiveMinLocalY()) : originY;
        int maxY = layerOnly ? (originY + getActiveMaxLocalY()) : (originY + sizeY - 1);
        if (zoneMode == ZONE_SELECTION && ClientState.get().hasSelection
                && ClientState.get().selMin != null && ClientState.get().selMax != null) {
            minY = Math.max(minY, ClientState.get().selMin.getY());
            maxY = Math.min(maxY, ClientState.get().selMax.getY());
        }

        boolean mergeByItem = PaletteStorage.get().materialMergeByItem;
        Map<String, int[]> counts = new HashMap<>(); // [0]=total, [1]=correct
        Map<String, Block> keyBlock = new HashMap<>();
        int totalReq = 0, totalCor = 0, totalMis = 0, totalWrongB = 0, totalWrongS = 0;

        BlockPos.MutableBlockPos mpos = new BlockPos.MutableBlockPos();
        // Fast path: iterate world bounds clipped to zone
        for (int wy = minY; wy <= maxY; wy++) {
            int dy = wy - originY;
            if (dy < 0 || dy >= sizeY) continue;
            for (int wz = minZ; wz <= maxZ; wz++) {
                for (int wx = minX; wx <= maxX; wx++) {
                    int localIdx = worldToLocalFlatIndex(wx, dy, wz);
                    if (localIdx < 0) continue;
                    int pid = getRawPaletteIndexFlat(localIdx);
                    if (pid <= 0 || pid >= transformedPalette.length) continue;
                    BlockState expected = transformedPalette[pid];
                    if (expected.isAir()) continue;

                    // Respect Phase filter in Material List too!
                    if (phaseMode == PHASE_SHELL) {
                        ensureOuterShellMask();
                        if (outerShellMask != null && !outerShellMask.get(localIdx)) continue;
                    } else if (phaseMode == PHASE_STRUCTURE) {
                        if (paletteIsDetail[pid]) continue;
                    } else if (phaseMode == PHASE_DETAILS) {
                        if (!paletteIsDetail[pid]) continue;
                    }

                    totalReq++;
                    Block blk = expected.getBlock();
                    int unitCost = mergeByItem ? materialUnitCost(expected) : 1;
                    int[] arr = null;
                    if (unitCost > 0) {
                        String key;
                        if (mergeByItem) {
                            key = (pid < paletteCanonicalIds.length && paletteCanonicalIds[pid] != null && !paletteCanonicalIds[pid].isEmpty())
                                    ? paletteCanonicalIds[pid]
                                    : com.worldsculpt.common.BlockItemResolver.canonicalKey(blk);
                        } else {
                            key = (pid < paletteBlockIds.length && paletteBlockIds[pid] != null && !paletteBlockIds[pid].isEmpty())
                                    ? paletteBlockIds[pid]
                                    : String.valueOf(BuiltInRegistries.BLOCK.getKey(blk));
                        }
                        arr = counts.computeIfAbsent(key, k -> new int[2]);
                        keyBlock.putIfAbsent(key, blk);
                        arr[0] += unitCost;
                    }

                    if (level != null) {
                        mpos.set(wx, wy, wz);
                        if (level.isLoaded(mpos)) {
                            BlockState actual = level.getBlockState(mpos);
                            if (statesMatch(actual, expected)) {
                                if (arr != null) arr[1] += unitCost;
                                totalCor++;
                            } else if (actual.isAir() || actual.canBeReplaced()) {
                                totalMis++;
                            } else if (actual.getBlock() == blk) {
                                totalWrongS++;
                            } else {
                                totalWrongB++;
                            }
                        } else {
                            totalMis++;
                        }
                    } else {
                        totalMis++;
                    }
                }
            }
        }

        List<MaterialRow> rows = new ArrayList<>(counts.size());
        for (Map.Entry<String, int[]> e : counts.entrySet()) {
            String key = e.getKey();
            Block b = keyBlock.getOrDefault(key, Blocks.AIR);
            int tot = e.getValue()[0];
            int cor = e.getValue()[1];
            String dispName = mergeByItem
                    ? com.worldsculpt.common.BlockItemResolver.resolveDisplayName(key)
                    : b.getName().getString();
            rows.add(new MaterialRow(b, key, dispName, tot, cor, Math.max(0, tot - cor)));
        }
        rows.sort(Comparator.comparingInt(MaterialRow::missing).reversed()
                .thenComparingInt(MaterialRow::totalNeeded).reversed());
        return new MaterialReport(totalReq, totalCor, totalMis, totalWrongB, totalWrongS, rows);
    }

    /** Exact survival item unit cost for Material List (upper door/double-plant half & bed head = 0). */
    public static int materialUnitCost(BlockState state) {
        if (state == null || state.isAir()) return 0;
        if (state.hasProperty(net.minecraft.world.level.block.state.properties.BlockStateProperties.DOUBLE_BLOCK_HALF)
                && state.getValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.DOUBLE_BLOCK_HALF)
                == net.minecraft.world.level.block.state.properties.DoubleBlockHalf.UPPER) {
            return 0;
        }
        if (state.hasProperty(net.minecraft.world.level.block.state.properties.BlockStateProperties.BED_PART)
                && state.getValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.BED_PART)
                == net.minecraft.world.level.block.state.properties.BedPart.HEAD) {
            return 0;
        }
        return com.worldsculpt.common.BlockItemResolver.cost(state);
    }

    public static String formatStackCount(int count) {
        if (count <= 0) return "0";
        int shulkers = count / 1728;
        int remAfterShulker = count % 1728;
        int stacks = remAfterShulker / 64;
        int singles = remAfterShulker % 64;
        StringBuilder sb = new StringBuilder();
        if (shulkers > 0) sb.append(shulkers).append("盒");
        if (stacks > 0) {
            if (sb.length() > 0) sb.append("+");
            sb.append(stacks).append("组");
        }
        if (singles > 0 || sb.length() == 0) {
            if (sb.length() > 0) sb.append("+");
            sb.append(singles);
        }
        return sb.toString();
    }
}
