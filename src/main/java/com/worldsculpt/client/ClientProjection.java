package com.worldsculpt.client;

import com.worldsculpt.common.TransformUtil;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

import javax.annotation.Nullable;
import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPInputStream;

/**
 * Client-side Persistent Blueprint Projection (Hologram) engine:
 * - Receives RLE + Gzip chunked full-blueprint streams (supports 4M+ block .litematic files at ~2 bytes/cell)
 * - Supports Permanent World Anchoring, Layer Modes (ALL / SINGLE / BELOW), Rotation & X/Z Mirror
 * - View-distance clipped cached slice validation (Missing / Wrong Block RED / Wrong State ORANGE / Extra PURPLE)
 * - Exact Material List computation (per-layer or full build) & Crosshair Raytrace + Pick Block
 */
public final class ClientProjection {
    public static final int LAYER_ALL = 0;
    public static final int LAYER_SINGLE = 1;
    public static final int LAYER_BELOW = 2;

    public static final int STATUS_CORRECT = 0;
    public static final int STATUS_MISSING = 1;
    public static final int STATUS_WRONG_BLOCK = 2;
    public static final int STATUS_WRONG_STATE = 3;
    public static final int STATUS_EXTRA = 4;

    public static final int MAX_RENDER_MISSING = 12_000;
    public static final int MAX_RENDER_FULL_TEX = 5_000;
    public static final int MAX_RENDER_ERRORS = 4_000;

    public record DecodedData(String name, int sizeX, int sizeY, int sizeZ,
                              BlockState[] palette, @Nullable short[] blocksShort, @Nullable int[] blocksInt,
                              int nonAirCount) {}

    public record RenderEntry(BlockPos worldPos, BlockState expectedState) {}

    public record HoverInfo(BlockPos worldPos, BlockState expectedState, BlockState actualState, int status) {}

    public record MaterialRow(Block block, String blockId, String displayName, int totalNeeded, int placedCorrect, int missing) {}

    public record MaterialReport(int totalRequired, int totalCorrect, int totalMissing,
                                 int totalWrongBlock, int totalWrongState, List<MaterialRow> rows) {}

    private static final ClientProjection INSTANCE = new ClientProjection();

    public static ClientProjection get() {
        return INSTANCE;
    }

    // Chunk reassembly buffer
    private int incomingTransferId = -1;
    private int incomingTotalChunks = 0;
    private int incomingReceived = 0;
    @Nullable private byte[][] incomingChunks = null;

    // Active blueprint data
    public boolean active = false;
    public boolean visible = true;
    public boolean positioningMode = false;
    public String name = "";
    public int sizeX = 0, sizeY = 0, sizeZ = 0;
    public int totalNonAir = 0;
    private BlockState[] palette = new BlockState[0];
    @Nullable private short[] blocksShort = null;
    @Nullable private int[] blocksInt = null;

    // World placement & transform
    public int originX = 0, originY = 64, originZ = 0;
    public int rotY = 0;
    public boolean flipX = false;
    public boolean flipZ = false;
    public int layerMode = LAYER_ALL;
    public int layerY = 0; // local 0 .. sizeY-1
    public boolean validationEnabled = true;
    public boolean showExtraBlocks = false;
    public int renderRadius = 48; // 16 .. 128

    // Cached transformed palette for O(1) lookup without reallocating states
    private BlockState[] transformedPalette = new BlockState[0];
    private int cachedTransformKey = -1;

    // Cached visible render slice
    public final List<RenderEntry> cachedMissing = new ArrayList<>();
    public final List<BlockPos> cachedWrongBlock = new ArrayList<>();
    public final List<BlockPos> cachedWrongState = new ArrayList<>();
    public final List<BlockPos> cachedExtra = new ArrayList<>();
    public int sliceCorrectCount = 0;
    public int sliceMissingCount = 0;
    public int sliceWrongBlockCount = 0;
    public int sliceWrongStateCount = 0;

    private boolean sliceDirty = true;
    private int lastScanPlayerX = Integer.MIN_VALUE;
    private int lastScanPlayerY = Integer.MIN_VALUE;
    private int lastScanPlayerZ = Integer.MIN_VALUE;
    private int tickCounter = 0;

    // Crosshair hover info
    @Nullable public HoverInfo hoveredBlock = null;

    // Synced Projection Loan Ledger
    public int loanCreditLimit = 1024;
    public int loanTotalDebt = 0;
    public boolean loanCanEditLimit = false;
    public final Map<String, Integer> loanDebts = new java.util.LinkedHashMap<>();
    public String loanUnresolvedTxId = "";
    public String loanUnresolvedTxReason = "";

    private ClientProjection() {}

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
        this.sliceDirty = true;
    }

    public void resetAll() {
        active = false;
        positioningMode = false;
        name = "";
        sizeX = sizeY = sizeZ = totalNonAir = 0;
        palette = new BlockState[0];
        transformedPalette = new BlockState[0];
        blocksShort = null;
        blocksInt = null;
        incomingTransferId = -1;
        incomingChunks = null;
        cachedMissing.clear();
        cachedWrongBlock.clear();
        cachedWrongState.clear();
        cachedExtra.clear();
        hoveredBlock = null;
        loanDebts.clear();
        loanTotalDebt = 0;
        loanUnresolvedTxId = "";
        loanUnresolvedTxReason = "";
        sliceDirty = true;
    }

    public void markDirty() {
        sliceDirty = true;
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
                applyDecoded(decoded);
            } catch (Exception e) {
                ClientState.get().showToast("蓝图投影解压失败: " + e.getMessage(), true);
            }
        }
    }

    /**
     * Pure static RLE + Gzip decoder (callable in headless unit tests too!).
     */
    public static DecodedData decodePayload(byte[] compressed) throws IOException {
        try (BufferedInputStream bis = new BufferedInputStream(
                new GZIPInputStream(new ByteArrayInputStream(compressed), 65536), 65536);
             DataInputStream dis = new DataInputStream(bis)) {
            String bpName = dis.readUTF();
            int sx = dis.readInt();
            int sy = dis.readInt();
            int sz = dis.readInt();
            long vol = (long) sx * sy * sz;
            if (sx <= 0 || sy <= 0 || sz <= 0 || vol > 50_000_000L) {
                throw new IOException("无效的投影尺寸: " + sx + "x" + sy + "x" + sz);
            }
            int palSize = readVarInt(dis);
            BlockState[] pal = new BlockState[Math.max(1, palSize)];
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
                if (pid < 0 || pid >= pal.length) pid = 0;
                int end = Math.min(total, cursor + Math.max(1, run));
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
            return new DecodedData(bpName, sx, sy, sz, pal, sArr, iArr, nonAir);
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
            res |= (b & 0x7F) << shift;
            if ((b & 0x80) == 0) return res;
            shift += 7;
        }
    }

    private void applyDecoded(DecodedData d) {
        this.name = d.name();
        this.sizeX = d.sizeX();
        this.sizeY = d.sizeY();
        this.sizeZ = d.sizeZ();
        this.palette = d.palette();
        this.blocksShort = d.blocksShort();
        this.blocksInt = d.blocksInt();
        this.totalNonAir = d.nonAirCount();
        this.active = true;
        this.visible = true;
        this.cachedTransformKey = -1;
        this.layerY = Math.max(0, Math.min(sizeY - 1, layerY));

        // Inherit current blueprint preview placement/rotation if available, else place near player!
        ClientState cs = ClientState.get();
        this.rotY = Math.floorMod(cs.pasteRotY, 4);
        this.flipX = cs.pasteFlipX;
        this.flipZ = cs.pasteFlipZ;

        Minecraft mc = Minecraft.getInstance();
        if (cs.pasteLocked && cs.lockedPasteTarget != null) {
            setOriginFromTargetCenter(cs.lockedPasteTarget.offset(cs.pasteOffset));
            this.positioningMode = false;
            cs.showToast("蓝图投影「" + name + "」已锁定在目标位置（" + sizeX + "×" + sizeY + "×" + sizeZ + "）", false);
        } else if (mc.player != null) {
            BlockHitResult hit = ClientState.raytraceBlock(48.0);
            BlockPos anchor = hit != null ? hit.getBlockPos().above() : mc.player.blockPosition();
            setOriginFromTargetCenter(anchor);
            this.positioningMode = true;
            cs.showToast("蓝图投影「" + name + "」就绪：移动准星选址，右键锚定到世界（←/→旋转，Shift+滚轮调高度）", false);
        }
        rebuildTransformedPalette();
        this.sliceDirty = true;
    }

    /** Places projection so its bottom-center (sizeX/2, 0, sizeZ/2) lands cleanly on targetPos. */
    public void setOriginFromTargetCenter(BlockPos targetPos) {
        BlockPos tCenter = TransformUtil.apply(sizeX / 2, 0, sizeZ / 2, rotY, flipX, flipZ);
        this.originX = targetPos.getX() - tCenter.getX();
        this.originY = targetPos.getY() - tCenter.getY();
        this.originZ = targetPos.getZ() - tCenter.getZ();
        this.sliceDirty = true;
    }

    public void moveOrigin(int dx, int dy, int dz) {
        this.originX += dx;
        this.originY += dy;
        this.originZ += dz;
        this.sliceDirty = true;
    }

    public void rotateCW() {
        rotY = (rotY + 1) % 4;
        rebuildTransformedPalette();
        sliceDirty = true;
    }

    public void rotateCCW() {
        rotY = (rotY + 3) % 4;
        rebuildTransformedPalette();
        sliceDirty = true;
    }

    public void toggleFlipX() {
        flipX = !flipX;
        rebuildTransformedPalette();
        sliceDirty = true;
    }

    public void toggleFlipZ() {
        flipZ = !flipZ;
        rebuildTransformedPalette();
        sliceDirty = true;
    }

    public void stepLayer(int delta) {
        if (!active || sizeY <= 0) return;
        if (layerMode == LAYER_ALL) {
            layerMode = LAYER_SINGLE;
        }
        layerY = Math.max(0, Math.min(sizeY - 1, layerY + delta));
        sliceDirty = true;
    }

    public String getLayerModeLabel() {
        return switch (layerMode) {
            case LAYER_SINGLE -> "单层 Y=" + (layerY + 1) + "/" + sizeY;
            case LAYER_BELOW -> "以下 1~" + (layerY + 1) + "/" + sizeY;
            default -> "全层 (" + sizeY + "层)";
        };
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
        if (blocksInt != null) return blocksInt[idx];
        return blocksShort != null ? (blocksShort[idx] & 0xFFFF) : 0;
    }

    /** Exact O(1) world-coordinate lookup returning transformed BlockState (or null if outside projection bounds). */
    @Nullable
    public BlockState getExpectedStateAt(int wx, int wy, int wz) {
        if (!active || sizeX <= 0) return null;
        int dy = wy - originY;
        if (dy < 0 || dy >= sizeY) return null;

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
        if (dx < 0 || dx >= sizeX || dz < 0 || dz >= sizeZ) return null;

        int pid = getRawPaletteIndex(dx, dy, dz);
        rebuildTransformedPalette();
        return (pid >= 0 && pid < transformedPalette.length) ? transformedPalette[pid] : Blocks.AIR.defaultBlockState();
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

        // In positioning mode, follow player's crosshair live until right-clicked to pin!
        if (positioningMode) {
            BlockHitResult hit = ClientState.raytraceBlock(48.0);
            BlockPos aim = hit != null ? hit.getBlockPos().above() : mc.player.blockPosition();
            BlockPos tCenter = TransformUtil.apply(sizeX / 2, 0, sizeZ / 2, rotY, flipX, flipZ);
            int nx = aim.getX() - tCenter.getX();
            int ny = aim.getY() - tCenter.getY() + ClientState.get().pasteOffset.getY();
            int nz = aim.getZ() - tCenter.getZ();
            if (nx != originX || ny != originY || nz != originZ) {
                originX = nx;
                originY = ny;
                originZ = nz;
                sliceDirty = true;
            }
        }

        tickCounter++;
        int px = mc.player.blockPosition().getX();
        int py = mc.player.blockPosition().getY();
        int pz = mc.player.blockPosition().getZ();
        boolean movedFar = Math.abs(px - lastScanPlayerX) >= 2
                || Math.abs(py - lastScanPlayerY) >= 2
                || Math.abs(pz - lastScanPlayerZ) >= 2;

        if (visible && (sliceDirty || movedFar || (tickCounter % 10 == 0))) {
            refreshVisibleSlice(mc.level, px, py, pz);
            lastScanPlayerX = px;
            lastScanPlayerY = py;
            lastScanPlayerZ = pz;
            sliceDirty = false;
        }

        hoveredBlock = (visible && !positioningMode) ? raytraceProjection(mc, 8.0) : null;
    }

    /**
     * Scans only the view-distance clipped slice around the player (and active layer range)
     * so even 4M+ block projections stay smooth under Embeddium + Oculus + Com shaders!
     */
    private void refreshVisibleSlice(ClientLevel level, int px, int py, int pz) {
        rebuildTransformedPalette();
        cachedMissing.clear();
        cachedWrongBlock.clear();
        cachedWrongState.clear();
        cachedExtra.clear();
        sliceCorrectCount = 0;
        sliceMissingCount = 0;
        sliceWrongBlockCount = 0;
        sliceWrongStateCount = 0;

        BlockPos wMin = getWorldMinCorner();
        BlockPos wSize = getWorldSize();
        int wMaxX = wMin.getX() + wSize.getX() - 1;
        int wMaxZ = wMin.getZ() + wSize.getZ() - 1;

        int rad = Math.max(16, Math.min(128, renderRadius));
        int x0 = Math.max(wMin.getX(), px - rad);
        int x1 = Math.min(wMaxX, px + rad);
        int z0 = Math.max(wMin.getZ(), pz - rad);
        int z1 = Math.min(wMaxZ, pz + rad);

        int yMinLocal = getActiveMinLocalY();
        int yMaxLocal = getActiveMaxLocalY();
        int y0 = originY + yMinLocal;
        int y1 = originY + yMaxLocal;
        if (layerMode == LAYER_ALL) {
            y0 = Math.max(y0, py - rad);
            y1 = Math.min(y1, py + rad);
        }
        if (x0 > x1 || y0 > y1 || z0 > z1) return;

        // If the clipped slice itself is huge (> 350k cells), tighten stride in positioning mode only
        long sliceCells = (long) (x1 - x0 + 1) * (y1 - y0 + 1) * (z1 - z0 + 1);
        int step = (positioningMode && sliceCells > 250_000L) ? 2 : 1;

        BlockPos.MutableBlockPos mpos = new BlockPos.MutableBlockPos();
        for (int wy = y0; wy <= y1; wy += step) {
            for (int wz = z0; wz <= z1; wz += step) {
                for (int wx = x0; wx <= x1; wx += step) {
                    BlockState expected = getExpectedStateAt(wx, wy, wz);
                    if (expected == null) continue;
                    boolean expAir = expected.isAir();
                    if (expAir && (!showExtraBlocks || positioningMode)) continue;

                    mpos.set(wx, wy, wz);
                    BlockState actual = level.getBlockState(mpos);
                    if (expAir) {
                        if (!actual.isAir() && cachedExtra.size() < MAX_RENDER_ERRORS) {
                            cachedExtra.add(mpos.immutable());
                        }
                        continue;
                    }

                    if (actual.equals(expected)) {
                        sliceCorrectCount++;
                    } else if (actual.isAir() || actual.canBeReplaced()) {
                        sliceMissingCount++;
                        if (cachedMissing.size() < MAX_RENDER_MISSING) {
                            cachedMissing.add(new RenderEntry(mpos.immutable(), expected));
                        }
                    } else if (validationEnabled) {
                        if (actual.getBlock() == expected.getBlock()) {
                            sliceWrongStateCount++;
                            if (cachedWrongState.size() < MAX_RENDER_ERRORS) {
                                cachedWrongState.add(mpos.immutable());
                            }
                        } else {
                            sliceWrongBlockCount++;
                            if (cachedWrongBlock.size() < MAX_RENDER_ERRORS) {
                                cachedWrongBlock.add(mpos.immutable());
                            }
                        }
                    }
                }
            }
        }
    }

    @Nullable
    private HoverInfo raytraceProjection(Minecraft mc, double reach) {
        if (mc.player == null || mc.level == null) return null;
        Vec3 eye = mc.player.getEyePosition(1.0f);
        Vec3 look = mc.player.getViewVector(1.0f);
        int minWy = originY + getActiveMinLocalY();
        int maxWy = originY + getActiveMaxLocalY();

        int lastX = Integer.MIN_VALUE, lastY = Integer.MIN_VALUE, lastZ = Integer.MIN_VALUE;
        BlockPos.MutableBlockPos mpos = new BlockPos.MutableBlockPos();
        for (double dist = 0.25; dist <= reach; dist += 0.18) {
            int wx = (int) Math.floor(eye.x + look.x * dist);
            int wy = (int) Math.floor(eye.y + look.y * dist);
            int wz = (int) Math.floor(eye.z + look.z * dist);
            if (wx == lastX && wy == lastY && wz == lastZ) continue;
            lastX = wx; lastY = wy; lastZ = wz;

            mpos.set(wx, wy, wz);
            BlockState actual = mc.level.getBlockState(mpos);
            boolean inLayer = (wy >= minWy && wy <= maxWy);
            BlockState expected = inLayer ? getExpectedStateAt(wx, wy, wz) : null;

            if (expected != null && !expected.isAir()) {
                if (actual.isAir() || actual.canBeReplaced()) {
                    return new HoverInfo(mpos.immutable(), expected, actual, STATUS_MISSING);
                } else if (!actual.equals(expected)) {
                    int st = (actual.getBlock() == expected.getBlock()) ? STATUS_WRONG_STATE : STATUS_WRONG_BLOCK;
                    return new HoverInfo(mpos.immutable(), expected, actual, st);
                }
            }
            // Stop ray if we hit an opaque solid real block that isn't an error
            if (!actual.isAir() && actual.canOcclude()) {
                return null;
            }
        }
        return null;
    }

    /**
     * Computes exact Material List for either the current Y layer or the entire blueprint!
     * Compares loaded chunks in ClientLevel so already-placed blocks are subtracted accurately.
     */
    public MaterialReport computeMaterialList(@Nullable ClientLevel level, boolean currentLayerOnly) {
        if (!active || sizeX <= 0) {
            return new MaterialReport(0, 0, 0, 0, 0, List.of());
        }
        rebuildTransformedPalette();
        int dyStart = currentLayerOnly ? Math.max(0, Math.min(sizeY - 1, layerY)) : 0;
        int dyEnd = currentLayerOnly ? dyStart : (sizeY - 1);

        Map<Block, int[]> counts = new HashMap<>(); // [0]=totalNeeded, [1]=placedCorrect
        int totalReq = 0, totalCor = 0, totalMiss = 0, totalWrongB = 0, totalWrongS = 0;
        BlockPos.MutableBlockPos mpos = new BlockPos.MutableBlockPos();

        for (int dy = dyStart; dy <= dyEnd; dy++) {
            for (int dz = 0; dz < sizeZ; dz++) {
                for (int dx = 0; dx < sizeX; dx++) {
                    int pid = getRawPaletteIndex(dx, dy, dz);
                    if (pid == 0) continue;
                    BlockState expected = transformedPalette[pid];
                    if (expected.isAir()) continue;

                    totalReq++;
                    int[] arr = counts.computeIfAbsent(expected.getBlock(), k -> new int[2]);
                    arr[0]++;

                    if (level != null) {
                        BlockPos t = TransformUtil.apply(dx, dy, dz, rotY, flipX, flipZ);
                        mpos.set(originX + t.getX(), originY + t.getY(), originZ + t.getZ());
                        if (level.isLoaded(mpos)) {
                            BlockState actual = level.getBlockState(mpos);
                            if (actual.equals(expected)) {
                                arr[1]++;
                                totalCor++;
                            } else if (actual.isAir() || actual.canBeReplaced()) {
                                totalMiss++;
                            } else if (actual.getBlock() == expected.getBlock()) {
                                totalWrongS++;
                            } else {
                                totalWrongB++;
                            }
                        } else {
                            totalMiss++;
                        }
                    } else {
                        totalMiss++;
                    }
                }
            }
        }

        List<MaterialRow> rows = new ArrayList<>(counts.size());
        for (Map.Entry<Block, int[]> e : counts.entrySet()) {
            Block b = e.getKey();
            int needed = e.getValue()[0];
            int placed = e.getValue()[1];
            int missing = Math.max(0, needed - placed);
            ResourceLocation rl = BuiltInRegistries.BLOCK.getKey(b);
            String id = rl != null ? rl.toString() : "minecraft:air";
            String disp = b.getName().getString();
            rows.add(new MaterialRow(b, id, disp, needed, placed, missing));
        }
        rows.sort(Comparator.comparingInt(MaterialRow::missing).reversed()
                .thenComparingInt(MaterialRow::totalNeeded).reversed());
        return new MaterialReport(totalReq, totalCor, totalMiss, totalWrongB, totalWrongS, rows);
    }

    public static String formatStackCount(int count) {
        if (count <= 0) return "已齐";
        int shulkers = count / 1728;
        int rem = count % 1728;
        int stacks = rem / 64;
        int items = rem % 64;
        StringBuilder sb = new StringBuilder();
        if (shulkers > 0) sb.append(shulkers).append("盒");
        if (stacks > 0) {
            if (!sb.isEmpty()) sb.append("+");
            sb.append(stacks).append("组");
        }
        if (items > 0 || sb.isEmpty()) {
            if (!sb.isEmpty()) sb.append("+");
            sb.append(items).append("个");
        }
        return sb.toString();
    }
}
