package com.worldsculpt.client;

import com.worldsculpt.common.BuilderCapabilities;
import com.worldsculpt.common.DeformUtil;
import com.worldsculpt.common.ExtrudeUtil;
import com.worldsculpt.common.GeometryParams;
import com.worldsculpt.common.NatureGenUtil;
import com.worldsculpt.common.ShatterUtil;
import com.worldsculpt.common.SplineUtil;
import com.worldsculpt.common.TransformUtil;
import com.worldsculpt.network.C2SActionPacket;
import com.worldsculpt.network.S2CDisplayStatePacket;
import com.worldsculpt.network.S2CPreviewDataPacket;
import com.worldsculpt.network.S2CSelectionAttrsPacket;
import com.worldsculpt.network.S2CSelectionScanPacket;
import com.worldsculpt.network.S2CSyncStatePacket;
import com.worldsculpt.network.SculptNetwork;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.block.BlockRenderDispatcher;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.client.model.data.ModelData;
import net.minecraftforge.registries.ForgeRegistries;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class ClientState {
    public static final int BRUSH_SHATTER = 12;
    public static final int BRUSH_BIOME = 13;
    public static final int BRUSH_WEATHER = 14;

    public static final int QUICK_NONE = 0;
    public static final int QUICK_LINE = 1;        // 快捷拉线
    public static final int QUICK_PLANE = 2;       // 快捷铺面
    public static final int QUICK_EXTEND_WAND = 3; // 同面延展魔棒
    public static final int QUICK_RULER = 4;       // 3D 测距尺

    public enum ToolMode {
        NORMAL("常规建造", 0xFF8FA8C8),
        SELECTION("选区模式", 0xFF38D9F5),
        BLUEPRINT("蓝图预览", 0xFF5EA8FF),
        BRUSH("地形笔刷", 0xFF42E68A),
        LIVE_PREVIEW("立体预览", 0xFFC078FF);

        public final String label;
        public final int accentColor;
        ToolMode(String label, int accentColor) {
            this.label = label;
            this.accentColor = accentColor;
        }
    }

    public enum LiveSubMode {
        GEOMETRY("3D几何/曲线"),
        STACK("堆叠预览"),
        ROTATE_COPIES("环形阵列"),
        DEFORM("3D变形"),
        EXTRUDE("面推拉"),
        SPLINE("样条/截面放样"),
        NATURE("生态树/巨石");

        public final String label;
        LiveSubMode(String label) { this.label = label; }
    }

    public record PreviewVoxel(int dx, int dy, int dz, int argbColor) {}
    public record TintedQuad(BakedQuad quad, @Nullable Direction cullFace, float r, float g, float b) {}
    public record CachedGhostBlock(int dx, int dy, int dz, boolean opaqueCube, List<TintedQuad> quads) {}

    public static final class GhostMesh {
        public List<com.worldsculpt.common.VoxelOutline.Edge> outline=List.of();
        public int detailLevel = S2CPreviewDataPacket.DETAIL_FULL_BLOCKS;
        public List<CachedGhostBlock> fullBlocks = List.of();
        public List<PreviewVoxel> colorVoxels = List.of();
        @Nullable public BlockPos minBound = null;
        @Nullable public BlockPos maxBound = null;
    }

    private static final ClientState INSTANCE = new ClientState();

    // Synced server state
    public boolean serverSynced = false;
    public boolean engineReady = true;
    public boolean hasPermission = true;
    public int selectionShape = 0; // 0=Cuboid, 1=Poly2D, 2=Convex, 3=Ellipsoid, 4=Cylinder, 5=Magic
    public int magicMode = 0;      // 0=单材质, 1=全非空气, 2=混色表白名单
    public int magicSelectType = 0;// 0=连通模式, 1=范围模式
    public int magicGap = 1;       // 0=仅面邻, 1=含斜连(默认), 2=隔1格, 3=隔2格
    public int magicRangeXZ = 8;
    public int magicRangeY = 4;
    public boolean canUndoSelPoint = false;
    public boolean hasSelection = false;
    @Nullable public BlockPos pos1 = null;
    @Nullable public BlockPos pos2 = null;
    @Nullable public BlockPos selMin = null;
    @Nullable public BlockPos selMax = null;
    public long selVolume = 0L;
    public List<BlockPos> selExtraPoints = new ArrayList<>();
    public List<String> schematics = new ArrayList<>();
    public List<String> historyEntries = new ArrayList<>();

    // Real-shape Magic Select surface voxels synced from server
    @Nullable public BlockPos magicSurfaceOrigin = null;
    public List<BlockPos> magicSurfaceRelBlocks = List.of();

    // Builder Capabilities & Symmetry
    public final BuilderCapabilities caps = new BuilderCapabilities();

    // Tool mode & active paint
    public ToolMode toolMode = ToolMode.NORMAL;
    public LiveSubMode liveSubMode = LiveSubMode.GEOMETRY;
    public final List<PaletteStorage.WeightedBlock> activePattern = new ArrayList<>();
    public boolean mixAppendMode = false; // Toggle in right pane: left-click appends to mix!

    // Replace scan state & Batch Attribute scan state
    public long scanTotalVolume = 0L;
    public boolean replaceTargetsChanged;
    public boolean scanSampled = false;
    public List<S2CSelectionScanPacket.BlockCount> scannedBlocks = new ArrayList<>();
    public final Set<String> selectedReplaceSources = new LinkedHashSet<>();
    public boolean replacePreserveStates = true;
    public List<S2CSelectionAttrsPacket.AttrBlockEntry> selectionAttrEntries = new ArrayList<>();
    public long selectionAttrVersion = 0L;

    // Blueprint / Cut-Move preview state
    @Nullable public S2CPreviewDataPacket clipboardPreview = null;
    public boolean isMovePreview = false;
    public int pasteRotY = 0;
    public boolean pasteFlipX = false;
    public boolean pasteFlipZ = false;
    public boolean pasteIgnoreAir = true;
    public int pasteAnchorMode = 0; // 0=底面中心, 1=几何中心, 2=顶面中心, 3=点1(Pos1), 4=最小角, 5=复制站位
    public BlockPos pasteOffset = BlockPos.ZERO;
    public boolean pasteLocked = false;
    @Nullable public BlockPos lockedPasteTarget = null;
    public int previewFloatDist = 8;
    public boolean blueprintAutoContinue = false; // If true, skip post-paste confirm popup

    // Random Stamp mode
    public boolean randomStampActive = false;
    public boolean randomStampRotate = true;
    public final Set<String> randomStampSelection = new LinkedHashSet<>();

    // Selection snapshot for Stack / RotateCopies / Deform previews
    @Nullable public S2CPreviewDataPacket selectionSnapshot = null;

    // Live Geometry / Curve / Extrude / Stack / Deform params
    public final GeometryParams geoParams = new GeometryParams();
    public boolean geoLocked = false;
    public BlockPos geoLockedOrigin = BlockPos.ZERO;
    public boolean geoCurveHasStart = false;
    public BlockPos geoCurveStart = BlockPos.ZERO;
    public int geoScrollTarget = 0; // 0=半径, 1=高度, 2=拱高/弧度

    public final DeformUtil.Params deformParams = new DeformUtil.Params();
    public boolean deformClearOriginal = true;
    public boolean rotatePivotLocked = false;

    public int stackCount = 3;
    public int stackDirOrdinal = -1; // -1 = look direction
    public int extrudeDepth = 3;

    // Brush state (12 terrain brushes + 13th Shatter tool = index 12)
    public int brushType = 0;
    public int brushRadius = 6;
    public int brushStrength = 2;
    public int brushMaskMode = 0;
    public boolean brushMaskSteep = false;      // Only slope > 45 deg
    public boolean brushMaskSurface = false;    // Only exposed surface adjacent to air
    public boolean brushMaskTargetOnly = false; // Only replace target block (first scanned/selected block)
    public boolean brushGradientMode = false;   // Y-height smooth noisy gradient from bottom -> top
    public String brushTopBlockId = "minecraft:snow_block";
    public final ShatterUtil.Params shatterParams = new ShatterUtil.Params();

    // v2.0 Multi-point Spline / Sweep state
    public final List<BlockPos> splinePoints = new ArrayList<>();
    public int splineMode = SplineUtil.MODE_ROAD; // 0=贴地道路, 1=3D桥墙, 2=截面放样
    public int splineWidth = 5;
    public int splineHeight = 3;
    public boolean splineHollow = false;
    public boolean splineScatter = true;

    // v2.0 Flood Fill Water / Drain state
    public int floodMode = 0;   // 0=注水成湖, 1=一键抽水
    public int floodRadius = 24; // 4..64

    // v2.0 Procedural Nature Tree / Boulder generator state
    public int natureType = NatureGenUtil.TYPE_PINE; // 0=雪松, 1=阔叶/樱花, 2=古榕/枯木, 3=自然巨石
    public int natureSize = 11;                      // 4..28
    public long natureSeed = 2026L;
    public String natureLeafBlock = "minecraft:spruce_leaves";

    // v2.0 Light Level (Mob-Spawn) Overlay toggle
    public final LightSurvey lightSurvey = new LightSurvey();
    public boolean lightOverlayEnabled = false;

    // v2.0 Display Entity templates & linear array
    public List<String> entityTemplates = new ArrayList<>();
    public int entityArrayCount = 4;
    public float entityArrayStep = 2.0f;
    public String entityTemplateNameInput = "模板1";

    // Display Entity multi-selection, hover highlight, 3D Copy/Cut-Move preview & Text styling
    public final Set<Integer> doubleDoors = new java.util.HashSet<>();
    public final Set<Integer> selectedDisplayIds = new LinkedHashSet<>();
    public int hoveredDisplayEntityId = -1;
    public int pivot;
    public BlockPos customPivot;
    public void putPivot(CompoundTag t) {
        t.putBoolean("orbit",displayOrbitRotate);
        t.putInt("pivot",pivot);
        if (customPivot!=null) t.putLong("anchor",customPivot.asLong());
    }
    public void selectGroup(int id,boolean select) {
        if (select) selectedDisplayIds.add(id); else selectedDisplayIds.remove(id);
        var group=groups.get(id);
        if (group!=null) groups.forEach((key,g)->{
            if (g.equals(group)) { if (select) selectedDisplayIds.add(key); else selectedDisplayIds.remove(key); }
        });
    }
    public int aimedSwitch() {
        var mc=Minecraft.getInstance();
        if (isDisplayWorkshopActive() || toolMode!=ToolMode.NORMAL || mc.player==null || interactive.isEmpty()) return -1;
        int result=-1;
        double distance=Double.POSITIVE_INFINITY;
        var eye=mc.player.getEyePosition();
        var end=mc.player.pick(5,1,false).getLocation();
        for (var entry:interactive.entrySet()) {
            if (mc.level.getEntity(entry.getKey())==null) continue;
            for (var box:entry.getValue()) {
                var hit=box.clip(eye,end);
                if (hit.isEmpty()) continue;
                double t=eye.distanceToSqr(hit.get());
                if (t<distance) { result=entry.getKey(); distance=t; }
            }
        }
        return result;
    }
    public boolean displayOrbitRotate = true; // true = orbit around group center; false = spin in-place
    public double displayMoveStep = 0.25;
    public float displayScaleStep = 0.2f; // 0.05, 0.1, 0.2, 0.5, 1.0 (synced with Alt+Scroll!)
    public float displayRotStep = 15.0f;

    // v3.3.0 Display Entity Spiral-Ascending Array parameters & live 3D preview
    public boolean displaySpiralPreviewActive = false;
    public int displaySpiralCount = 12;          // 2..64
    public int displaySpiralAxis = 0;            // 0=Y, 1=X, 2=Z
    public float displaySpiralTotalAngle = 360f; // 45..1440 deg
    public float displaySpiralRise = 0.25f;      // -4.0 .. +4.0 per step
    public float displaySpiralRadiusOffset = 0f; // 0 .. 16 radial push from pivot
    public boolean displaySpiralFollowTangent = true;
    public boolean displaySpiralTwistEnabled = false;
    public float displaySpiralTwistDeg = 15f;    // -90 .. +90 deg per step
    public int displaySpiralTwistAxis = 0;       // 0=切线(前向), 1=径向, 2=竖直

    // v3.3.0 Quick-Build Tools (Line / Plane / Extend Wand / 3D Ruler)
    public int quickBuildMode = QUICK_NONE;
    @Nullable public BlockPos quickBuildStart = null;
    public boolean quickBuildUsePalette = false; // false=主手方块, true=右侧混色池
    public final SurveyRuler ruler = new SurveyRuler();

    public boolean measuring() {
        return toolMode == ToolMode.NORMAL && quickBuildMode == QUICK_RULER;
    }

    public CuboidMeasure selectionMeasure() {
        if (selectionShape != 0 || !hasSelection || pos1 == null || pos2 == null) return null;
        return new CuboidMeasure(pos1, pos2);
    }

    public void stopQuickTool() {
        quickBuildMode = QUICK_NONE;
        quickBuildStart = null;
        ruler.clear();
    }

    // v3.3.0 Placement preview live validation state (consumed by HUD card & crosshair pill)
    public boolean placePreviewInvalid = false;
    public boolean placePreviewNeedsShift = false;
    public String placePreviewInvalidReason = "";

    public final RichTextDraft textDraft = new RichTextDraft();
    public boolean displayBillboard = false;
    public int displayTextColorIndex = 0; // Index into TEXT_COLORS
    public int displayTextBgMode = 0;

    // Live 3D Display Copy / Cut-Move preview
    public boolean displayPreviewActive = false;
    public boolean displayPreviewIsCut = false;
    public List<S2CDisplayStatePacket.PreviewBox> displayPreviewBoxes = List.of();
    public float displayPreviewRotYDeg = 0f;
    public boolean displayPreviewFlipX = false;
    public boolean displayPreviewFlipZ = false;
    public Vec3 displayPreviewOffset = Vec3.ZERO;
    public float displayPreviewScale = 1;
    public boolean displayPreviewLocked = false;
    public Vec3 lockedDisplayPreviewTarget = Vec3.ZERO;

    // Tinker property index
    final TinkerControl tinker = new TinkerControl();

    public boolean tinkering() {
        return caps.tinker && toolMode==ToolMode.NORMAL && quickBuildMode==QUICK_NONE
                && !displayPreviewActive && !ClientProjection.get().positioningMode;
    }

    // Persistent UI memory (prevents sub-tabs from resetting on screen reopen!)
    public int lastTab = 0;
    public int lastBlueprintSubTab = 0;
    public int lastProjectionSubTab = 0; // 0=施工控制, 1=定位与分区
    public int lastBuildSubTab = 0;
    public int displaySubMode = 0;
    public int lastArraySubTab = 0;
    public int lastGeometrySubTab = 0; // 0=参数几何, 1=样条/放样, 2=生态树石
    public int lastBrushSubTab = 0;    // 0=地形笔刷, 1=遮罩/注水/渐变
    public int lastAdjustMode = 0;
    public boolean lastShowRelatedStrip = false;
    public int adjustAmount = 1;
    public int smoothIterations = 2;
    public String selectedBiome = "minecraft:plains";
    public boolean materialListSortAscending = false; // false=多→少(默认), true=少→多
    public double mixWeightStep = 5.0; // Weight scroll step: 0.1, 0.5, 1, 5, 10
    public int floodDepth = 8; // Safe default flood water max depth (1..32)
    public boolean drainClearPlants = true; // Drain kelp/seagrass
    public boolean drainClearWaterlogged = false; // Protect decorative waterlogged blocks by default
    public boolean waterToolActive = false; // Active 3D water flood/drain preview & click mode

    // Cached Ghost Meshes & OBBs
    private GhostMesh blueprintMesh = new GhostMesh();
    private boolean blueprintMeshDirty = true;

    private GhostMesh liveMesh = new GhostMesh();
    private boolean liveMeshDirty = true;
    private long lastLiveKeyHash = 0L;

    // Toast banner
    public String toastMessage = "";
    public boolean toastIsError = false;
    public long toastExpireMs = 0L;

    // v2.1.0 Primary Placement Preview, Brush Illegal-Block Mode, Terrain Mask & Selection Illegal Cleaner
    public boolean placePreviewEnabled = false;
    public int brushIllegalMode = 0;           // 0=不生成(默认), 1=物理沉降, 2=允许非法
    public boolean brushMaskTerrainOnly = false;
    public int cleanIllegalMode = 1;           // 0=直接清空, 1=合法化(修复多格结构并保护装饰属性), 2=合法化+重置邻居连接/雪顶
    public boolean cleanIllegalAllAttached = false; // false=仅自然地表与液体, true=全部非法方块

    // v2.2.0 Biome Brush & 3D Biome Boundary Overlay
    public boolean biomeBrush3D = false;       // false=整柱(默认), true=3D球体(地下洞穴专用)
    public boolean biomeOverlayEnabled = false; // 3D Biome Boundary lines overlay

    // v4.0.0 Display manual collision box foldout (collapsed by default for minimalist grid)
    public boolean displayManualBoxExpanded = false;

    private ClientState() {
        activePattern.add(new PaletteStorage.WeightedBlock("minecraft:stone_bricks", 100));
        this.placePreviewEnabled = PaletteStorage.get().placePreviewEnabled;
    }

    public static ClientState get() {
        return INSTANCE;
    }

    /** Explicit Display Entity Edit Mode: must be actively enabled (or have selected/preview displays) to show hover hints! */
    public boolean displayEditMode = false;

    /**
     * Display Entity hover highlight & crosshair pill ONLY appear when explicit Display Edit Mode is ON,
     * or the user currently has selected / pasting display entities — NEVER during normal gameplay!
     */
    public boolean isDisplayWorkshopActive() {
        return displayEditMode || hasSelectedDisplays() || displayPreviewActive;
    }

    public boolean hasSelectedDisplays() {
        return !selectedDisplayIds.isEmpty();
    }

    public int[] getSelectedDisplayIdArray() {
        int[] arr = new int[selectedDisplayIds.size()];
        int i = 0;
        for (Integer id : selectedDisplayIds) arr[i++] = id;
        return arr;
    }

    public void clearSelectedDisplays() {
        selectedDisplayIds.clear();
        displaySpiralPreviewActive = false;
    }

    public void clearDisplayPreview() {
        displayPreviewActive = false;
        displayPreviewIsCut = false;
        displayPreviewBoxes = List.of();
        displayPreviewRotYDeg = 0f;
        displayPreviewFlipX = false;
        displayPreviewFlipZ = false;
        displayPreviewOffset = Vec3.ZERO;
        displayPreviewScale = 1;
        displayPreviewLocked = false;
    }

    /** Closes the active display paste preview; if keepClipboard=true (copy mode), Ctrl+V can re-summon it anytime. */
    public void exitToolMode() {
        toolMode=ToolMode.NORMAL;
        waterToolActive = false;
        stopQuickTool();
        displaySpiralPreviewActive = false;
        dismissDisplayPreview(false);
        showToast("已回到常规建造模式",false);
    }

    /** Unified tool crosshair reach (128 blocks baseline, scales up to 256 when Infinite Reach is set higher!). */
    public static double getToolReach() {
        ClientState s = get();
        if (s.caps.infiniteReach) {
            return Math.max(128.0, Math.min(256.0, s.caps.reachDistance));
        }
        return 128.0;
    }

    /** Formats selection dimensions and odd/even center parity for builders (e.g. "15×8×15 · X/Z有正中心"). */
    public static String formatSelectionParity(@Nullable BlockPos min, @Nullable BlockPos max) {
        if (min == null || max == null) return "";
        int sx = Math.abs(max.getX() - min.getX()) + 1;
        int sy = Math.abs(max.getY() - min.getY()) + 1;
        int sz = Math.abs(max.getZ() - min.getZ()) + 1;
        boolean ox = (sx & 1) == 1;
        boolean oz = (sz & 1) == 1;
        String parity = (ox && oz) ? "X/Z均有单格中心"
                : ox ? "X奇数(有中心)·Z偶数"
                : oz ? "X偶数·Z奇数(有中心)"
                : "X/Z均为偶数(双格中心)";
        return sx + "×" + sy + "×" + sz + " · " + parity;
    }

    public void dismissDisplayPreview(boolean clearCache) {
        if (clearCache || displayPreviewIsCut) {
            clearDisplayPreview();
        } else {
            displayPreviewActive = false;
            displayPreviewLocked = false;
            displayPreviewOffset = Vec3.ZERO;
            displayPreviewScale = 1;
        }
    }

    public record MissingBlockEntry(String blockId, int count, String replacement, List<BlockPos> sampleLocalPositions) {}

    // v3.2.0 Missing-block X-ray location highlighting
    public String highlightMissingId = "";
    public long highlightMissingUntilMs = 0L;
    public boolean showAllMissingOverlay = false;

    // v3.2.0 Display Entity transform clipboard (copy scale + rotation across entities!)
    public boolean hasCopiedDisplayTransform = false;
    public float[] copiedDisplayScale = {1f, 1f, 1f};
    public float[] copiedDisplayLeftRot = {0f, 0f, 0f, 1f};
    public float[] copiedDisplayRightRot = {0f, 0f, 0f, 1f};

    /**
     * Smooth 6-axis look direction for Shift+Scroll nudging & 3D Shift direction arrow.
     * Uses a 52-degree pitch threshold so slightly looking down at ground builds stays firmly
     * locked on horizontal N/S/E/W instead of jittering to Y-axis!
     */
    public static Direction getLookCardinalDirection(net.minecraft.world.entity.player.Player player) {
        if (player == null) return Direction.NORTH;
        float pitch = player.getXRot();
        if (pitch > 52.0f) return Direction.DOWN;
        if (pitch < -52.0f) return Direction.UP;
        return player.getDirection();
    }

    public static String formatDirectionCN(Direction d) {
        if (d == null) return "北(-Z)";
        return switch (d) {
            case NORTH -> "北(-Z)";
            case SOUTH -> "南(+Z)";
            case EAST -> "东(+X)";
            case WEST -> "西(-X)";
            case UP -> "上(+Y)";
            case DOWN -> "下(-Y)";
        };
    }

    public record ShiftNudgeTarget(Vec3 center, Direction pushAxis, String targetLabel, String stepDesc, boolean isAltExpand) {
        public ShiftNudgeTarget(Vec3 center, Direction pushAxis, String targetLabel, String stepDesc) {
            this(center, pushAxis, targetLabel, stepDesc, false);
        }
    }

    /**
     * Single source of truth for Shift+Scroll nudge context, shared by:
     * - WorldPreviewRenderer (X-ray 3D Direction Arrow Gizmo)
     * - ClientInit (Crosshair Shift+Scroll direction hint pill)
     */
    @Nullable
    public static ShiftNudgeTarget getActiveShiftNudgeTarget(Minecraft mc) {
        if (mc == null || mc.player == null || mc.level == null) return null;
        ClientState state = get();
        ClientProjection proj = ClientProjection.get();
        Direction axis = getLookCardinalDirection(mc.player);

        // 1. Display Entity Paste/Move Preview OR Selected Display Entities
        if (state.displayPreviewActive) {
            String step = formatCleanStep(state.displayMoveStep);
            return new ShiftNudgeTarget(state.getCurrentDisplayPreviewTarget(), axis, "展示实体粘贴", "步长 " + step + "格");
        }
        if (state.isDisplayWorkshopActive() && state.hasSelectedDisplays()) {
            double sx = 0, sy = 0, sz = 0;
            int cnt = 0;
            for (int id : state.selectedDisplayIds) {
                Entity e = mc.level.getEntity(id);
                if (e != null && !e.isRemoved()) {
                    sx += e.getX();
                    sy += e.getY() + e.getBbHeight() * 0.5;
                    sz += e.getZ();
                    cnt++;
                }
            }
            if (cnt > 0) {
                String step = formatCleanStep(state.displayMoveStep);
                return new ShiftNudgeTarget(new Vec3(sx / cnt, sy / cnt, sz / cnt), axis, "展示实体", "步长 " + step + "格");
            }
        }

        // 2. Active Blueprint Projection (Positioning OR Unlocked)
        if (proj.active && (proj.positioningMode
                || (!proj.positionLocked && proj.visible && state.toolMode == ToolMode.NORMAL))) {
            BlockPos wMin = proj.getWorldMinCorner();
            BlockPos wSize = proj.getWorldSize();
            Vec3 center = new Vec3(wMin.getX() + wSize.getX() * 0.5,
                    wMin.getY() + wSize.getY() * 0.5,
                    wMin.getZ() + wSize.getZ() * 0.5);
            return new ShiftNudgeTarget(center, axis, proj.positioningMode ? "蓝图投影定位" : "蓝图投影", "步长 1格");
        }

        // 3. Blueprint Paste / Cut-Move Preview
        if (state.toolMode == ToolMode.BLUEPRINT && state.clipboardPreview != null && state.clipboardPreview.hasData) {
            BlockPos base = state.getCurrentPasteTarget();
            Vec3 center;
            if (state.blueprintMesh != null && state.blueprintMesh.minBound != null && state.blueprintMesh.maxBound != null) {
                center = new Vec3(
                        base.getX() + (state.blueprintMesh.minBound.getX() + state.blueprintMesh.maxBound.getX() + 1) * 0.5,
                        base.getY() + (state.blueprintMesh.minBound.getY() + state.blueprintMesh.maxBound.getY() + 1) * 0.5,
                        base.getZ() + (state.blueprintMesh.minBound.getZ() + state.blueprintMesh.maxBound.getZ() + 1) * 0.5
                );
            } else {
                center = Vec3.atCenterOf(base);
            }
            return new ShiftNudgeTarget(center, axis, state.isMovePreview ? "剪切移动" : "蓝图粘贴", "步长 1格");
        }

        // 4. Selection Nudge (with live size & odd/even center parity!)
        if (state.toolMode == ToolMode.SELECTION && state.hasSelection && state.selMin != null && state.selMax != null) {
            Vec3 center = new Vec3(
                    (state.selMin.getX() + state.selMax.getX() + 1) * 0.5,
                    (state.selMin.getY() + state.selMax.getY() + 1) * 0.5,
                    (state.selMin.getZ() + state.selMax.getZ() + 1) * 0.5
            );
            return new ShiftNudgeTarget(center, axis, "当前选区", formatSelectionParity(state.selMin, state.selMax));
        }
        return null;
    }

    /** Alt+Scroll Selection Expand/Contract context for 3D X-Ray arrow & crosshair pill. */
    @Nullable
    public static ShiftNudgeTarget getActiveAltExpandTarget(Minecraft mc) {
        if (mc == null || mc.player == null || mc.level == null) return null;
        ClientState state = get();
        if (state.displayPreviewActive || state.hasSelectedDisplays()) return null;
        if (state.toolMode == ToolMode.SELECTION && state.hasSelection && state.selMin != null && state.selMax != null) {
            Direction axis = getLookCardinalDirection(mc.player);
            Vec3 center = new Vec3(
                    (state.selMin.getX() + state.selMax.getX() + 1) * 0.5,
                    (state.selMin.getY() + state.selMax.getY() + 1) * 0.5,
                    (state.selMin.getZ() + state.selMax.getZ() + 1) * 0.5
            );
            return new ShiftNudgeTarget(center, axis, "选区扩缩", formatSelectionParity(state.selMin, state.selMax), true);
        }
        return null;
    }

    public record PlacementEvaluation(
            boolean valid,
            boolean occupiedBySolid,
            boolean needsShiftToPlace,
            String invalidReason,
            @Nullable BlockState primaryState,
            @Nullable BlockPos secondaryPos,
            @Nullable BlockState secondaryState
    ) {}

    /** Detects common vanilla/modded interactive blocks that open a GUI or toggle on bare right-click without Shift. */
    public static boolean isInteractiveBlock(BlockState st) {
        if (st == null || st.isAir()) return false;
        Block b = st.getBlock();
        return b instanceof net.minecraft.world.level.block.BaseEntityBlock
                || b instanceof net.minecraft.world.level.block.DoorBlock
                || b instanceof net.minecraft.world.level.block.TrapDoorBlock
                || b instanceof net.minecraft.world.level.block.FenceGateBlock
                || b instanceof net.minecraft.world.level.block.CraftingTableBlock
                || b instanceof net.minecraft.world.level.block.AnvilBlock
                || b instanceof net.minecraft.world.level.block.CartographyTableBlock
                || b instanceof net.minecraft.world.level.block.GrindstoneBlock
                || b instanceof net.minecraft.world.level.block.LoomBlock
                || b instanceof net.minecraft.world.level.block.StonecutterBlock
                || b instanceof net.minecraft.world.level.block.SmithingTableBlock
                || b instanceof net.minecraft.world.level.block.BedBlock
                || b instanceof net.minecraft.world.level.block.LeverBlock
                || b instanceof net.minecraft.world.level.block.ButtonBlock
                || b instanceof net.minecraft.world.level.block.DiodeBlock
                || b instanceof net.minecraft.world.level.block.NoteBlock
                || b instanceof net.minecraft.world.level.block.ComposterBlock;
    }

    /**
     * Full vanilla-accurate placement legality evaluation (Plan B):
     * - Occupied non-replaceable cell (flower pot, fence, torch, etc.) -> occupiedBySolid=true (hide preview)
     * - Empty cell but invalid support/collision/height/double-block space without forcePlace -> valid=false (red preview + HUD hint)
     * - Interactive aimed block without Shift -> needsShiftToPlace=true (dimmed preview + Shift hint)
     * - Double blocks (Door, Bed, Tall Plant) -> resolves and validates BOTH halves!
     */
    public static PlacementEvaluation evaluatePlacement(Minecraft mc, net.minecraft.world.item.ItemStack held,
                                                        BlockHitResult hit, BlockPos basePos,
                                                        BuilderCapabilities caps, boolean aimedFullHitboxDecor) {
        if (mc == null || mc.player == null || mc.level == null || held == null || held.isEmpty()
                || !(held.getItem() instanceof net.minecraft.world.item.BlockItem bi)) {
            return new PlacementEvaluation(false, true, false, "", null, null, null);
        }
        net.minecraft.world.item.context.BlockPlaceContext ctx = new net.minecraft.world.item.context.BlockPlaceContext(
                mc.player, net.minecraft.world.InteractionHand.MAIN_HAND, held, hit);
        Block block = bi.getBlock();
        BlockState placed = null;
        try {
            placed = block.getStateForPlacement(ctx);
        } catch (Throwable ignored) {}

        // Plan B: If not forcePlace and not replaceMode, check if target cell is already occupied by a non-replaceable block (e.g. flower pot, fence, torch)!
        BlockState existing = mc.level.getBlockState(basePos);
        boolean cellCanPlace = caps.forcePlace || caps.replaceMode || aimedFullHitboxDecor
                || existing.isAir() || existing.canBeReplaced(ctx);
        if (!cellCanPlace) {
            return new PlacementEvaluation(false, true, false, "", null, null, null);
        }

        // Check if player is aiming at an interactive block (Barrel/Chest/Trapdoor/etc.) without holding Shift
        boolean needsShift = false;
        if (!caps.forcePlace && !caps.replaceMode && !aimedFullHitboxDecor && !mc.player.isShiftKeyDown()) {
            BlockState aimedState = mc.level.getBlockState(hit.getBlockPos());
            if (isInteractiveBlock(aimedState)) {
                needsShift = true;
            }
        }

        boolean valid = true;
        String reason = "";
        if (placed == null) {
            placed = block.defaultBlockState();
            if (!caps.forcePlace) {
                valid = false;
                reason = "该面无法附着";
            }
        }

        // Compute second half for double-block items (Door, DoublePlant, Bed)
        BlockPos secPos = null;
        BlockState secState = null;
        if (placed.hasProperty(net.minecraft.world.level.block.state.properties.BlockStateProperties.DOUBLE_BLOCK_HALF)) {
            secPos = basePos.above();
            secState = placed.setValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.DOUBLE_BLOCK_HALF,
                    net.minecraft.world.level.block.state.properties.DoubleBlockHalf.UPPER);
        } else if (placed.getBlock() instanceof net.minecraft.world.level.block.BedBlock
                && placed.hasProperty(net.minecraft.world.level.block.BedBlock.PART)
                && placed.hasProperty(net.minecraft.world.level.block.BedBlock.FACING)) {
            Direction bedFacing = placed.getValue(net.minecraft.world.level.block.BedBlock.FACING);
            secPos = basePos.relative(bedFacing);
            secState = placed.setValue(net.minecraft.world.level.block.BedBlock.PART,
                    net.minecraft.world.level.block.state.properties.BedPart.HEAD);
        }

        if (!caps.forcePlace && valid) {
            if (!mc.level.isInWorldBounds(basePos)) {
                valid = false;
                reason = "超出建筑高度";
            } else if (!placed.canSurvive(mc.level, basePos)) {
                valid = false;
                reason = "缺少有效支撑";
            } else if (!caps.replaceMode && !mc.level.isUnobstructed(placed, basePos,
                    net.minecraft.world.phys.shapes.CollisionContext.of(mc.player))) {
                valid = false;
                reason = "与实体碰撞阻挡";
            } else if (secPos != null) {
                if (!mc.level.isInWorldBounds(secPos)) {
                    valid = false;
                    reason = "第二格超出高度";
                } else {
                    BlockState secExisting = mc.level.getBlockState(secPos);
                    if (!secExisting.isAir() && !secExisting.canBeReplaced(ctx)) {
                        valid = false;
                        reason = "第二格空间被阻挡";
                    } else if (secState != null && !caps.replaceMode
                            && !mc.level.isUnobstructed(secState, secPos,
                                    net.minecraft.world.phys.shapes.CollisionContext.of(mc.player))) {
                        valid = false;
                        reason = "第二格有实体阻挡";
                    }
                }
            }
        }
        return new PlacementEvaluation(valid, false, needsShift, reason, placed, secPos, secState);
    }

    private static String formatCleanStep(double v) {
        if (Math.abs(v - Math.rint(v)) < 1e-4) return String.valueOf((int) Math.rint(v));
        return String.format(java.util.Locale.ROOT, "%.2f", v).replaceAll("0+$", "").replaceAll("\\.$", "");
    }

    public final java.util.Map<Integer, java.util.UUID> groups = new java.util.LinkedHashMap<>();
    public final java.util.Map<Integer,List<AABB>> interactive = new java.util.HashMap<>();
    public void clearDisplays() {
        groups.clear();
        selectedDisplayIds.clear();
        hoveredDisplayEntityId=-1;
        customPivot=null;
        pivot=0;
        materials=List.of();
        interactive.clear();
        collisionBoxes.clear();
        doubleDoors.clear();
        pendingOutlines.clear();
    }
    public final java.util.Map<Integer,List<AABB>> collisionBoxes = new java.util.HashMap<>();

    private final java.util.Map<Integer,List<AABB>> pendingOutlines = new java.util.HashMap<>();

    public void removeOutline(int id) {
        collisionBoxes.remove(id);
        doubleDoors.remove(id);
        pendingOutlines.remove(id);
    }

    public List<AABB> selectionBoxes(Display d, double margin) {
        var solid = collisionBoxes.getOrDefault(d.getId(), pendingOutlines.get(d.getId()));
        return solid == null || solid.isEmpty() ? List.of(getDisplayVisualAABB(d).inflate(margin)) : solid;
    }
    public final List<MissingBlockEntry> missingBlocks = new ArrayList<>();
    @Nullable public BlockPos nearestProjectionTarget = null;
    public long nearestProjectionTargetUntilMs = 0L;
    public boolean projectionShowAllErrors = false;
    public int projectionLocateCycleIdx = 0;
    public long projectionLocateLastClickMs = 0L;

    public void applyDisplayState(S2CDisplayStatePacket pkt) {
        if (pkt.kind == S2CDisplayStatePacket.KIND_SELECT_IDS) {
            selectedDisplayIds.clear();
            for (int id : pkt.entityIds) selectedDisplayIds.add(id);
        } else if (pkt.kind == S2CDisplayStatePacket.KIND_CLIPBOARD_PREVIEW) {
            displayPreviewBoxes = new ArrayList<>(pkt.previewBoxes);
            displayPreviewIsCut = pkt.isCut;
            displayPreviewActive = !displayPreviewBoxes.isEmpty();
            displayPreviewRotYDeg = 0f;
            displayPreviewFlipX = false;
            displayPreviewFlipZ = false;
            displayPreviewOffset = Vec3.ZERO;
            displayPreviewScale = 1;
            displayPreviewLocked = false;
        } else if (pkt.kind == S2CDisplayStatePacket.KIND_TEMPLATE_LIST) {
            entityTemplates = new ArrayList<>(pkt.templateNames);
        } else if (pkt.kind == S2CDisplayStatePacket.KIND_COLLISION_STATE) {
            for (int id : pkt.entityIds) {
                removeOutline(id);
                if (pkt.doubleDoor) doubleDoors.add(id);
                if (pkt.solid) collisionBoxes.put(id,pkt.collision);
                else if (!pkt.interactive && !pkt.collision.isEmpty()) pendingOutlines.put(id,pkt.collision);
                if (pkt.group != null) groups.put(id,pkt.group); else groups.remove(id);
                if (pkt.interactive) interactive.put(id,pkt.collision); else interactive.remove(id);
                var level = Minecraft.getInstance().level;
                if (level != null) com.worldsculpt.common.DisplayIndex.of(level).replace(id,pkt.solid?pkt.collision:List.of());
            }
        }
    }

    public Vec3 getCurrentDisplayPreviewTarget() {
        if (displayPreviewLocked) {
            return lockedDisplayPreviewTarget.add(displayPreviewOffset);
        }
        Minecraft mc = Minecraft.getInstance();
        BlockHitResult hit = raytraceBlock(getToolReach());
        if (hit != null) {
            BlockPos bp = hit.getBlockPos().relative(hit.getDirection());
            return new Vec3(bp.getX(), bp.getY(), bp.getZ()).add(displayPreviewOffset);
        }
        if (mc.player != null) {
            Vec3 p = mc.player.getEyePosition(1.0f).add(mc.player.getViewVector(1.0f).scale(6.0));
            return new Vec3(Math.round(p.x * 4.0) / 4.0, Math.round(p.y * 4.0) / 4.0, Math.round(p.z * 4.0) / 4.0).add(displayPreviewOffset);
        }
        return Vec3.ZERO;
    }

    public void clearClipboardPreview() {
        this.clipboardPreview = null;
        this.isMovePreview = false;
        this.pasteLocked = false;
        this.lockedPasteTarget = null;
        this.pasteOffset = BlockPos.ZERO;
        this.blueprintMesh = new GhostMesh();
        this.blueprintMeshDirty = true;
        if (this.toolMode == ToolMode.BLUEPRINT) {
            this.toolMode = ToolMode.NORMAL;
        }
    }

    public void resetOnDisconnect() {
        tinker.reset();
        stopQuickTool();
        serverSynced = false;
        hasSelection = false;
        canUndoSelPoint = false;
        pos1 = null; pos2 = null; selMin = null; selMax = null; selVolume = 0L;
        selExtraPoints.clear();
        magicSurfaceOrigin = null;
        magicSurfaceRelBlocks = List.of();
        schematics.clear();
        historyEntries.clear();
        clipboardPreview = null;
        selectionSnapshot = null;
        isMovePreview = false;
        randomStampActive = false;
        toolMode = ToolMode.NORMAL;
        pasteLocked = false;
        lockedPasteTarget = null;
        geoLocked = false;
        geoCurveHasStart = false;
        rotatePivotLocked = false;
        displayEditMode = false;
        selectedDisplayIds.clear();
        hoveredDisplayEntityId = -1;
        clearDisplayPreview();
        splinePoints.clear();
        entityTemplates.clear();
        lightSurvey.reset();
        lightOverlayEnabled = false;
        biomeOverlayEnabled = false;
        ClientProjection.get().resetAll();
        GhostMeshVbo.clearAll();
        blueprintMesh = new GhostMesh();
        liveMesh = new GhostMesh();
        blueprintMeshDirty = true;
        liveMeshDirty = true;
        scannedBlocks.clear();
        selectedReplaceSources.clear();
        replaceTargetsChanged=false;
        selectionAttrEntries.clear();
    }

    public void applySync(S2CSyncStatePacket pkt) {
        this.serverSynced = true;
        this.engineReady = pkt.engineReady;
        this.hasPermission = pkt.hasPermission;
        this.selectionShape = pkt.selectionShape;
        this.magicMode = pkt.magicMode;
        this.magicSelectType = pkt.magicSelectType;
        this.magicGap = pkt.magicGap;
        this.magicRangeXZ = pkt.magicRangeXZ;
        this.magicRangeY = pkt.magicRangeY;
        this.canUndoSelPoint = pkt.canUndoSelPoint;
        this.hasSelection = pkt.hasSelection;
        this.pos1 = pkt.pos1;
        this.pos2 = pkt.pos2;
        this.selMin = pkt.min;
        this.selMax = pkt.max;
        this.selVolume = pkt.volume;
        this.selExtraPoints = new ArrayList<>(pkt.extraPoints);
        this.schematics = new ArrayList<>(pkt.schematics);
        this.historyEntries = new ArrayList<>(pkt.historyEntries);
        this.caps.readFromTag(pkt.capabilitiesTag);
        if (!caps.tinker) tinker.reset();
        this.missingBlocks.clear();
        if (pkt.capabilitiesTag != null && pkt.capabilitiesTag.contains("wsMissingBlocks", 9)) {
            net.minecraft.nbt.ListTag ml = pkt.capabilitiesTag.getList("wsMissingBlocks", 8);
            for (int i = 0; i < ml.size(); i++) {
                String[] parts = ml.getString(i).split("\\|", -1);
                if (parts.length >= 2) {
                    int cnt = 0;
                    try { cnt = Integer.parseInt(parts[1]); } catch (NumberFormatException ignored) {}
                    String rep = parts.length >= 3 ? parts[2] : "";
                    List<BlockPos> sampleCoords = List.of();
                    if (parts.length >= 4 && !parts[3].isEmpty()) {
                        String[] coordTokens = parts[3].split(";");
                        List<BlockPos> parsed = new ArrayList<>(coordTokens.length);
                        for (String ct : coordTokens) {
                            String[] xyz = ct.split(",");
                            if (xyz.length == 3) {
                                try {
                                    parsed.add(new BlockPos(Integer.parseInt(xyz[0]), Integer.parseInt(xyz[1]), Integer.parseInt(xyz[2])));
                                } catch (NumberFormatException ignored) {}
                            }
                        }
                        sampleCoords = List.copyOf(parsed);
                    }
                    this.missingBlocks.add(new MissingBlockEntry(parts[0], cnt, rep, sampleCoords));
                }
            }
        }
        if (!pkt.statusMessage.isEmpty()) {
            showToast(pkt.statusMessage, pkt.statusIsError);
        }
    }

    public List<S2CSelectionScanPacket.BlockCount> materials=List.of();
    public void applySelectionScan(S2CSelectionScanPacket pkt) {
        if (pkt.blueprint) {
            materials=pkt.entries;
            if (Minecraft.getInstance().screen instanceof com.worldsculpt.client.gui.WorldSculptScreen s)
                s.refreshMaterials();
            return;
        }
        this.scanTotalVolume = pkt.totalVolume;
        this.scanSampled = pkt.sampled;
        this.scannedBlocks = new ArrayList<>(pkt.entries);
        Set<String> validIds = new LinkedHashSet<>();
        for (S2CSelectionScanPacket.BlockCount bc : pkt.entries) validIds.add(bc.blockId());
        // An empty replacement mask means every non-air block. A refresh must never broaden scope.
        if (this.selectedReplaceSources.retainAll(validIds)) replaceTargetsChanged=true;
        if (Minecraft.getInstance().screen instanceof com.worldsculpt.client.gui.WorldSculptScreen screen)
            screen.refreshReplacement();
    }

    public void applySelectionAttrs(S2CSelectionAttrsPacket pkt) {
        this.selectionAttrEntries = new ArrayList<>(pkt.entries);
        this.selectionAttrVersion++;
    }

    public void applyPreviewData(S2CPreviewDataPacket pkt) {
        if (pkt.kind == S2CPreviewDataPacket.KIND_MAGIC_SELECTION) {
            if (!pkt.hasData || pkt.blockData.length == 0) {
                this.magicSurfaceOrigin = null;
                this.magicSurfaceRelBlocks = List.of();
            } else {
                this.magicSurfaceOrigin = pkt.sourceMin;
                List<BlockPos> list = new ArrayList<>(pkt.blockData.length / 4);
                for (int i = 0; i + 3 < pkt.blockData.length; i += 4) {
                    list.add(new BlockPos(pkt.blockData[i], pkt.blockData[i + 1], pkt.blockData[i + 2]));
                }
                this.magicSurfaceRelBlocks = list;
            }
            return;
        }
        if (pkt.kind == S2CPreviewDataPacket.KIND_SELECTION_SNAPSHOT) {
            this.selectionSnapshot = pkt;
            this.liveMeshDirty = true;
            return;
        }
        this.clipboardPreview = pkt;
        if (pkt.kind==S2CPreviewDataPacket.KIND_REPAINT) { blueprintMeshDirty=true; return; }
        this.isMovePreview = (pkt.kind == S2CPreviewDataPacket.KIND_CLIPBOARD_MOVE);
        this.randomStampActive = false;
        this.pasteRotY = 0;
        this.pasteFlipX = false;
        this.pasteFlipZ = false;
        this.pasteOffset = BlockPos.ZERO;
        this.pasteLocked = false;
        this.lockedPasteTarget = null;
        this.blueprintMeshDirty = true;
        if (pkt.hasData) {
            this.toolMode = ToolMode.BLUEPRINT;
        }
    }

    public void pushCapabilitiesToServer(String toast) {
        CompoundTag tag = caps.toTag();
        if (toast != null && !toast.isEmpty()) tag.putString("toast", toast);
        SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.SYNC_CAPABILITIES, tag));
    }

    public void markBlueprintDirty() { this.blueprintMeshDirty = true; }
    public void markLiveDirty() { this.liveMeshDirty = true; }

    public void showToast(String message, boolean isError) {
        this.toastMessage = message;
        this.toastIsError = isError;
        this.toastExpireMs = System.currentTimeMillis() + 3400L;
    }

    // ==================== ACTIVE MATERIAL PATTERN ====================

    public void setSingleBlock(String blockId) {
        if (blockId == null || blockId.isEmpty()) return;
        activePattern.clear();
        activePattern.add(new PaletteStorage.WeightedBlock(blockId, 100));
        PaletteStorage.recordRecent(blockId);
        markLiveDirty();
    }

    public void addOrIncrementBlock(String blockId) {
        if (blockId == null || blockId.isEmpty()) return;
        for (PaletteStorage.WeightedBlock wb : activePattern) {
            if (wb.blockId.equals(blockId)) {
                wb.weight = Math.min(200.0, Math.round((wb.weight + mixWeightStep) * 10.0) / 10.0);
                PaletteStorage.recordRecent(blockId);
                markLiveDirty();
                return;
            }
        }
        if (activePattern.size() < 8) {
            activePattern.add(new PaletteStorage.WeightedBlock(blockId, 50.0));
            PaletteStorage.recordRecent(blockId);
            markLiveDirty();
        }
    }

    public void applySavedPalette(PaletteStorage.SavedPalette palette) {
        if (palette == null || palette.entries.isEmpty()) return;
        activePattern.clear();
        for (PaletteStorage.WeightedBlock wb : palette.entries) {
            activePattern.add(new PaletteStorage.WeightedBlock(wb.blockId, wb.weight));
        }
        markLiveDirty();
    }

    public String buildPatternString() {
        if (activePattern.isEmpty()) return "minecraft:stone";
        if (activePattern.size() == 1) return activePattern.get(0).blockId;
        double totalWeight = 0.0;
        for (PaletteStorage.WeightedBlock wb : activePattern) totalWeight += Math.max(0.1, wb.weight);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < activePattern.size(); i++) {
            PaletteStorage.WeightedBlock wb = activePattern.get(i);
            if (i > 0) sb.append(',');
            double pct = (Math.max(0.1, wb.weight) * 100.0) / totalWeight;
            sb.append(String.format(java.util.Locale.ROOT, "%.2f%%%s", pct, wb.blockId));
        }
        return sb.toString();
    }

    public String getActivePatternLabel() {
        if (activePattern.isEmpty()) return "未选择";
        if (activePattern.size() == 1) return getBlockDisplayName(activePattern.get(0).blockId);
        return "混色(" + activePattern.size() + "种): " + getBlockDisplayName(activePattern.get(0).blockId) + "等";
    }

    public BlockState sampleActivePatternState(BlockPos pos) {
        if (activePattern.isEmpty()) return Blocks.STONE_BRICKS.defaultBlockState();
        if (activePattern.size() == 1) return parseBlockState(activePattern.get(0).blockId);
        double total = 0.0;
        for (PaletteStorage.WeightedBlock wb : activePattern) total += Math.max(0.1, wb.weight);
        long h = pos.getX() * 73428767L ^ pos.getY() * 912931L ^ pos.getZ() * 19349663L;
        int totalTenths = Math.max(1, (int) Math.round(total * 10.0));
        double r = Math.floorMod((int) (h ^ (h >>> 16)), totalTenths) / 10.0;
        double acc = 0.0;
        for (PaletteStorage.WeightedBlock wb : activePattern) {
            acc += Math.max(0.1, wb.weight);
            if (r < acc) return parseBlockState(wb.blockId);
        }
        return parseBlockState(activePattern.get(0).blockId);
    }

    public static Block getBlockById(String blockId) {
        if (blockId == null) return Blocks.STONE;
        int bracket = blockId.indexOf('[');
        String clean = bracket >= 0 ? blockId.substring(0, bracket) : blockId;
        ResourceLocation rl = ResourceLocation.tryParse(clean);
        if (rl == null) return Blocks.STONE;
        Block b = ForgeRegistries.BLOCKS.getValue(rl);
        return b == null ? Blocks.STONE : b;
    }

    public static BlockState parseBlockState(String stateStr) {
        try {
            return BlockStateParser.parseForBlock(BuiltInRegistries.BLOCK.asLookup(), stateStr, false).blockState();
        } catch (Throwable ignored) {
            return getBlockById(stateStr).defaultBlockState();
        }
    }

    public static String getBlockDisplayName(String blockId) {
        return getBlockById(blockId).getName().getString();
    }

    @Nullable
    public static BlockHitResult raytraceBlock(double maxDist) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null) return null;
        Vec3 eye = mc.player.getEyePosition(1.0f);
        Vec3 look = mc.player.getViewVector(1.0f);
        Vec3 end = eye.add(look.scale(maxDist));
        BlockHitResult hit = mc.level.clip(new ClipContext(eye, end, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, mc.player));
        return hit.getType() == HitResult.Type.BLOCK ? hit : null;
    }

    public static BlockHitResult raytraceBlockWithFluids(double maxDist) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null) return null;
        Vec3 eye = mc.player.getEyePosition(1.0f);
        Vec3 look = mc.player.getViewVector(1.0f);
        Vec3 end = eye.add(look.scale(maxDist));
        BlockHitResult hit = mc.level.clip(new ClipContext(eye, end, ClipContext.Block.OUTLINE, ClipContext.Fluid.ANY, mc.player));
        return hit.getType() == HitResult.Type.BLOCK ? hit : null;
    }

    /**
     * Smart filter for Full Hitbox ("满盒"): returns true ONLY for non-full decorative blocks
     * (glass panes, iron bars, fences, walls, torches, lanterns, end rods, slabs, stairs, trapdoors,
     * vines, snow layers, carpets, buttons, signs, banners, flowers, etc.) while excluding interactive
     * containers/workstations (chests, barrels, furnaces, crafting tables, doors, levers, etc.).
     */
    public static boolean isFullHitboxDecorativeBlock(BlockState st, net.minecraft.world.level.BlockGetter level, BlockPos pos) {
        if (st == null || st.isAir() || !st.getFluidState().isEmpty()) return false;
        if (st.isCollisionShapeFullBlock(level, pos)) return false;
        if (st.hasBlockEntity()) return false; // Exclude chests, barrels, furnaces, shulkers, signs with UI, modded containers
        net.minecraft.world.level.block.Block b = st.getBlock();
        if (b instanceof net.minecraft.world.level.block.DoorBlock
                || b instanceof net.minecraft.world.level.block.LeverBlock
                || b instanceof net.minecraft.world.level.block.CraftingTableBlock
                || b instanceof net.minecraft.world.level.block.AnvilBlock
                || b instanceof net.minecraft.world.level.block.BedBlock
                || b instanceof net.minecraft.world.level.block.StonecutterBlock
                || b instanceof net.minecraft.world.level.block.LoomBlock
                || b instanceof net.minecraft.world.level.block.CartographyTableBlock
                || b instanceof net.minecraft.world.level.block.SmithingTableBlock
                || b instanceof net.minecraft.world.level.block.GrindstoneBlock
                || b instanceof net.minecraft.world.level.block.ComposterBlock) {
            return false;
        }
        return true;
    }

    /**
     * Raycasts treating non-full decorative blocks as full 1x1x1 unit cubes (Voxim-style Full Hitbox).
     */
    @Nullable
    public static BlockHitResult raytraceBlockFullHitbox(double maxDist) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null) return null;
        Vec3 eye = mc.player.getEyePosition(1.0f);
        Vec3 look = mc.player.getViewVector(1.0f);
        Vec3 end = eye.add(look.scale(maxDist));
        BlockHitResult vanillaHit = mc.level.clip(new ClipContext(eye, end, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, mc.player));
        double maxT = vanillaHit.getType() == HitResult.Type.BLOCK ? eye.distanceTo(vanillaHit.getLocation()) : maxDist;

        // DDA / step march along ray to test 1x1x1 full unit boxes for decorative non-full blocks
        int steps = Math.max(1, (int) Math.ceil(maxT * 6.0));
        BlockPos lastChecked = null;
        for (int i = 1; i <= steps; i++) {
            double dist = (maxT * i) / steps;
            Vec3 p = eye.add(look.scale(dist));
            BlockPos bp = BlockPos.containing(p);
            if (bp.equals(lastChecked)) continue;
            lastChecked = bp;
            BlockState st = mc.level.getBlockState(bp);
            if (!isFullHitboxDecorativeBlock(st, mc.level, bp)) continue;

            net.minecraft.world.phys.AABB unitBox = new net.minecraft.world.phys.AABB(bp);
            java.util.Optional<Vec3> hitLoc = unitBox.clip(eye, end);
            if (hitLoc.isPresent()) {
                Vec3 loc = hitLoc.get();
                double d = eye.distanceTo(loc);
                if (d < maxT - 1e-4) {
                    Direction face = computeHitFace(bp, loc);
                    return new BlockHitResult(loc, face, bp, false);
                }
            }
        }
        return vanillaHit.getType() == HitResult.Type.BLOCK ? vanillaHit : null;
    }

    private static Direction computeHitFace(BlockPos bp, Vec3 loc) {
        double dx = loc.x - (bp.getX() + 0.5);
        double dy = loc.y - (bp.getY() + 0.5);
        double dz = loc.z - (bp.getZ() + 0.5);
        double ax = Math.abs(dx), ay = Math.abs(dy), az = Math.abs(dz);
        if (ay >= ax && ay >= az) return dy >= 0 ? Direction.UP : Direction.DOWN;
        if (ax >= az) return dx >= 0 ? Direction.EAST : Direction.WEST;
        return dz >= 0 ? Direction.SOUTH : Direction.NORTH;
    }

    /**
     * Resolves the real directional BlockState a held BlockItem would place given player view + BlockHitResult
     * (stairs facing/half, slab top/bottom, log axis, trapdoor, etc.).
     */
    @Nullable
    public static net.minecraft.world.level.block.state.BlockState resolvePlacementState(
            Minecraft mc, net.minecraft.world.item.ItemStack held, BlockHitResult hit) {
        if (mc == null || mc.player == null || held == null || held.isEmpty()
                || !(held.getItem() instanceof net.minecraft.world.item.BlockItem bi)) {
            return null;
        }
        try {
            net.minecraft.world.item.context.BlockPlaceContext ctx =
                    new net.minecraft.world.item.context.BlockPlaceContext(
                            mc.player, net.minecraft.world.InteractionHand.MAIN_HAND, held, hit);
            net.minecraft.world.level.block.state.BlockState placed = bi.getBlock().getStateForPlacement(ctx);
            if (placed != null) return placed;
        } catch (Throwable ignored) {}
        return bi.getBlock().defaultBlockState();
    }

    /**
     * Computes a scale-aware visual/clickable AABB for any Display entity (Block, Item, or Text).
     */
    public static AABB getDisplayVisualAABB(Display d) {
        double sx = 1.0, sy = 1.0, sz = 1.0;
        double tx = 0.0, ty = 0.0, tz = 0.0;
        try {
            CompoundTag nbt = new CompoundTag();
            d.saveWithoutId(nbt);
            if (nbt.contains("transformation", 10)) {
                CompoundTag tr = nbt.getCompound("transformation");
                ListTag tList = tr.getList("translation", 5);
                if (tList.size() == 3) {
                    tx = tList.getFloat(0); ty = tList.getFloat(1); tz = tList.getFloat(2);
                }
                ListTag sList = tr.getList("scale", 5);
                if (sList.size() == 3) {
                    sx = Math.max(0.45, Math.min(16.0, Math.abs(sList.getFloat(0))));
                    sy = Math.max(0.45, Math.min(16.0, Math.abs(sList.getFloat(1))));
                    sz = Math.max(0.45, Math.min(16.0, Math.abs(sList.getFloat(2))));
                }
            }
        } catch (Throwable ignored) {}

        double bx = d.getX() + tx;
        double by = d.getY() + ty;
        double bz = d.getZ() + tz;
        if (d instanceof Display.BlockDisplay) {
            return new AABB(bx - 0.06, by - 0.06, bz - 0.06,
                    bx + sx + 0.06, by + sy + 0.06, bz + sz + 0.06);
        }
        double hx = Math.max(0.45, sx * 0.55);
        double hy = Math.max(0.45, sy * 0.55);
        double hz = Math.max(0.45, sz * 0.55);
        return new AABB(bx - hx, by - hy, bz - hz, bx + hx, by + hy, bz + hz);
    }

    public static String getDisplayShortName(Display d) {
        if (d instanceof Display.BlockDisplay) return "方块展示#" + d.getId();
        if (d instanceof Display.ItemDisplay) return "物品展示#" + d.getId();
        if (d instanceof Display.TextDisplay) return "悬浮文字#" + d.getId();
        return "展示实体#" + d.getId();
    }

    @Nullable
    public static Display raytraceDisplayEntity(double maxDist) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null) return null;
        Vec3 eye = mc.player.getEyePosition(1.0f);
        Vec3 look = mc.player.getViewVector(1.0f);
        Vec3 end = eye.add(look.scale(maxDist));
        AABB searchBox = mc.player.getBoundingBox().expandTowards(look.scale(maxDist)).inflate(4.0);
        Display best = null;
        double bestDistSq = maxDist * maxDist;
        for (Entity e : mc.level.getEntities(mc.player, searchBox, ent -> ent instanceof Display && !ent.isRemoved())) {
            Display disp = (Display) e;
            for (AABB box : ClientState.get().selectionBoxes(disp,0.08)) {
                var hit = box.clip(eye, end);
                if (hit.isEmpty()) continue;
                double d2 = eye.distanceToSqr(hit.get());
                if (d2 < bestDistSq) {
                    bestDistSq = d2;
                    best = disp;
                }
            }
        }
        return best;
    }

    // ==================== BLUEPRINT / MOVE TARGET, 6 ANCHORS & MESH ====================

    public static String getAnchorLabel(int mode) {
        return switch (Math.floorMod(mode, 6)) {
            case 1 -> "锚:中心";
            case 2 -> "锚:顶心";
            case 3 -> "锚:点1";
            case 4 -> "锚:底角";
            case 5 -> "锚:站位";
            default -> "锚:底心";
        };
    }

    public BlockPos getCurrentPasteTarget() {
        if (pasteLocked && lockedPasteTarget != null) {
            return lockedPasteTarget.offset(pasteOffset);
        }
        Minecraft mc = Minecraft.getInstance();
        if (pasteAnchorMode == 5 && mc.player != null) {
            // Player stance anchor follows player feet directly!
            return mc.player.blockPosition().offset(pasteOffset);
        }
        BlockHitResult hit = raytraceBlock(getToolReach());
        if (hit != null) {
            return hit.getBlockPos().relative(hit.getDirection()).offset(pasteOffset);
        }
        if (mc.player != null) {
            Vec3 pos = mc.player.getEyePosition(1.0f).add(mc.player.getViewVector(1.0f).scale(previewFloatDist));
            return BlockPos.containing(pos).offset(pasteOffset);
        }
        return BlockPos.ZERO;
    }

    public BlockPos getCurrentAnchorLocal() {
        if (clipboardPreview == null) return BlockPos.ZERO;
        return switch (Math.floorMod(pasteAnchorMode, 6)) {
            case 1 -> new BlockPos(clipboardPreview.sizeX / 2, clipboardPreview.sizeY / 2, clipboardPreview.sizeZ / 2);
            case 2 -> new BlockPos(clipboardPreview.sizeX / 2, Math.max(0, clipboardPreview.sizeY - 1), clipboardPreview.sizeZ / 2);
            case 3 -> new BlockPos(clipboardPreview.pos1RelX, clipboardPreview.pos1RelY, clipboardPreview.pos1RelZ);
            case 4 -> BlockPos.ZERO;
            case 5 -> new BlockPos(clipboardPreview.playerRelX, clipboardPreview.playerRelY, clipboardPreview.playerRelZ);
            default -> new BlockPos(clipboardPreview.sizeX / 2, 0, clipboardPreview.sizeZ / 2);
        };
    }

    public BlockPos getTransformedAnchor() {
        BlockPos local = getCurrentAnchorLocal();
        return TransformUtil.apply(local.getX(), local.getY(), local.getZ(), pasteRotY, pasteFlipX, pasteFlipZ);
    }

    public GhostMesh getBlueprintGhostMesh() {
        if (!blueprintMeshDirty) return blueprintMesh;
        blueprintMeshDirty = false;
        blueprintMesh = new GhostMesh();
        if (clipboardPreview == null || !clipboardPreview.hasData) return blueprintMesh;
        if (clipboardPreview.detailLevel == S2CPreviewDataPacket.DETAIL_BOX_ONLY) {
            blueprintMesh.detailLevel = S2CPreviewDataPacket.DETAIL_BOX_ONLY;
            return blueprintMesh;
        }

        BlockState[] parsed = new BlockState[clipboardPreview.palette.size()];
        for (int i = 0; i < clipboardPreview.palette.size(); i++) {
            parsed[i] = TransformUtil.transformBlockState(
                    parseBlockState(clipboardPreview.palette.get(i)), pasteRotY, pasteFlipX, pasteFlipZ);
        }
        BlockPos tAnchor = getTransformedAnchor();
        short[] data = clipboardPreview.blockData;
        Map<BlockPos, BlockState> relMap = new HashMap<>(data.length / 4);
        for (int i = 0; i + 3 < data.length; i += 4) {
            BlockPos t = TransformUtil.apply(data[i], data[i + 1], data[i + 2], pasteRotY, pasteFlipX, pasteFlipZ);
            BlockPos rel = new BlockPos(t.getX() - tAnchor.getX(), t.getY() - tAnchor.getY(), t.getZ() - tAnchor.getZ());
            int pIdx = data[i + 3];
            BlockState st = (pIdx >= 0 && pIdx < parsed.length) ? parsed[pIdx] : Blocks.STONE.defaultBlockState();
            relMap.put(rel, st);
        }
        blueprintMesh = buildGhostMeshFromMap(relMap, clipboardPreview.detailLevel);
        return blueprintMesh;
    }

    // ==================== UNIVERSAL LIVE PREVIEW MESH ====================

    public BlockPos getCurrentGeoOrigin() {
        if (geoLocked) return geoLockedOrigin;
        BlockHitResult hit = raytraceBlock(getToolReach());
        if (hit != null) return hit.getBlockPos().relative(hit.getDirection());
        Minecraft mc = Minecraft.getInstance();
        if (mc.player != null) {
            return BlockPos.containing(mc.player.getEyePosition(1.0f).add(mc.player.getViewVector(1.0f).scale(previewFloatDist)));
        }
        return BlockPos.ZERO;
    }

    public Direction getEffectiveStackDirection() {
        if (stackDirOrdinal >= 0 && stackDirOrdinal < Direction.values().length) {
            return Direction.values()[stackDirOrdinal];
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.player != null) return Direction.orderedByNearest(mc.player)[0];
        return Direction.NORTH;
    }

    public BlockPos getEffectiveRotatePivot() {
        if (rotatePivotLocked) return deformParams.pivotPos;
        BlockHitResult hit = raytraceBlock(getToolReach());
        if (hit != null) return hit.getBlockPos();
        if (selMin != null && selMax != null) {
            return new BlockPos((selMin.getX() + selMax.getX()) / 2 + 12, selMin.getY(), (selMin.getZ() + selMax.getZ()) / 2);
        }
        return deformParams.pivotPos;
    }

    public GhostMesh getLiveGhostMesh() {
        long keyHash = computeLivePreviewKeyHash();
        if (!liveMeshDirty && keyHash == lastLiveKeyHash) return liveMesh;
        liveMeshDirty = false;
        lastLiveKeyHash = keyHash;

        // If preview mode is wireframe-only (2) or off (3), skip expensive full-block mesh baking!
        int q = PaletteStorage.get().previewQuality;
        if (q == 3) {
            liveMesh = new GhostMesh();
            return liveMesh;
        }

        Map<BlockPos, BlockState> worldVoxels = new HashMap<>();

        switch (liveSubMode) {
            case GEOMETRY -> {
                if (geoParams.shapeType == GeometryParams.SHAPE_LINE_CURVE) {
                    BlockPos curEnd = getCurrentGeoOrigin();
                    geoParams.origin = geoCurveHasStart ? geoCurveStart : curEnd;
                    geoParams.endPos = curEnd;
                } else {
                    geoParams.origin = getCurrentGeoOrigin();
                }
                if (q!=2) {
                    List<BlockPos> pts=geoParams.generate(18_001);
                    if (pts.size()<=18_000) for (BlockPos p:pts) {
                        if (geoParams.shapeType==GeometryParams.SHAPE_LINE_CURVE && geoParams.terrainHug) {
                            var level=Minecraft.getInstance().level;
                            int y=level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,p.getX(),p.getZ())-1;
                            p=new BlockPos(p.getX(),y,p.getZ());
                        }
                        worldVoxels.put(p,sampleActivePatternState(p));
                    }
                }
            }
            case STACK -> {
                if (q != 2 && selectionSnapshot != null && selectionSnapshot.hasData && selectionSnapshot.blockData.length > 0) {
                    Map<BlockPos, BlockState> src = unpackSnapshotToLocal(selectionSnapshot);
                    Direction dir = getEffectiveStackDirection();
                    BlockPos baseMin = selectionSnapshot.sourceMin;
                    int stepX = dir.getStepX() * selectionSnapshot.sizeX;
                    int stepY = dir.getStepY() * selectionSnapshot.sizeY;
                    int stepZ = dir.getStepZ() * selectionSnapshot.sizeZ;
                    int maxCopies = Math.min(stackCount, 16);
                    for (int c = 1; c <= maxCopies; c++) {
                        int ox = baseMin.getX() + stepX * c;
                        int oy = baseMin.getY() + stepY * c;
                        int oz = baseMin.getZ() + stepZ * c;
                        for (Map.Entry<BlockPos, BlockState> e : src.entrySet()) {
                            worldVoxels.put(e.getKey().offset(ox, oy, oz), e.getValue());
                            if (worldVoxels.size() >= 18_000) break;
                        }
                        if (worldVoxels.size() >= 18_000) break;
                    }
                }
            }
            case ROTATE_COPIES -> {
                deformParams.pivotPos = getEffectiveRotatePivot();
                if (q != 2 && selectionSnapshot != null && selectionSnapshot.hasData && selectionSnapshot.blockData.length > 0) {
                    Map<BlockPos, BlockState> src = unpackSnapshotToLocal(selectionSnapshot);
                    worldVoxels = DeformUtil.computeRotateCopies(
                            src, selectionSnapshot.sourceMin,
                            selectionSnapshot.sizeX, selectionSnapshot.sizeY, selectionSnapshot.sizeZ,
                            deformParams, 16_000);
                }
            }
            case DEFORM -> {
                if (selectionSnapshot != null && selectionSnapshot.hasData && selectionSnapshot.blockData.length > 0) {
                    Map<BlockPos, BlockState> src = unpackSnapshotToLocal(selectionSnapshot);
                    worldVoxels = DeformUtil.computeDeform(
                            src, selectionSnapshot.sourceMin,
                            selectionSnapshot.sizeX, selectionSnapshot.sizeY, selectionSnapshot.sizeZ,
                            deformParams, 16_000);
                }
            }
            case EXTRUDE -> {
                BlockHitResult hit = raytraceBlock(getToolReach());
                Minecraft mc = Minecraft.getInstance();
                if (hit != null && mc.level != null && extrudeDepth != 0) {
                    BlockPos start = hit.getBlockPos();
                    Direction face = hit.getDirection();
                    BlockState seed = mc.level.getBlockState(start);
                    if (!seed.isAir()) {
                        Set<BlockPos> surface = ExtrudeUtil.findCoplanarSurface(
                                mc.level, start, face, ExtrudeUtil.DEFAULT_CLIENT_SURFACE_LIMIT);
                        List<BlockPos> targets = ExtrudeUtil.computeExtrudePositions(
                                surface, face, extrudeDepth, 16_000);
                        for (BlockPos p : targets) {
                            worldVoxels.put(p, seed);
                        }
                    }
                }
            }
            case SPLINE -> {
                List<BlockPos> pts = new ArrayList<>(splinePoints);
                BlockPos aim = getCurrentGeoOrigin();
                if (pts.isEmpty() || !pts.get(pts.size() - 1).equals(aim)) {
                    pts.add(aim);
                }
                if (pts.size() >= 2) {
                    Minecraft mc = Minecraft.getInstance();
                    if (splineMode == SplineUtil.MODE_SWEEP && clipboardPreview != null && clipboardPreview.hasData
                            && clipboardPreview.blockData.length > 0) {
                        Map<BlockPos, BlockState> src = unpackSnapshotToLocal(clipboardPreview);
                        List<SplineUtil.SweepVoxel> swept = SplineUtil.generateSweep(
                                pts, clipboardPreview.sizeX, clipboardPreview.sizeY, clipboardPreview.sizeZ,
                                (sx, sy, sz) -> src.containsKey(new BlockPos(sx, sy, sz)),
                                16_000);
                        for (SplineUtil.SweepVoxel sv : swept) {
                            BlockState st = src.get(new BlockPos(sv.srcX(), sv.srcY(), sv.srcZ()));
                            if (st != null && !st.isAir()) {
                                worldVoxels.put(sv.worldPos(), TransformUtil.transformBlockState(st, sv.rotStepsY(), false, false));
                            }
                        }
                    } else {
                        List<BlockPos> path = SplineUtil.generatePathBlocks(
                                pts, splineMode == SplineUtil.MODE_SWEEP ? SplineUtil.MODE_BRIDGE_WALL : splineMode,
                                splineWidth, splineHeight, splineHollow, splineScatter,
                                (wx, wz) -> {
                                    if (mc.level == null) return aim.getY();
                                    int base = aim.getY();
                                    BlockPos.MutableBlockPos mp = new BlockPos.MutableBlockPos();
                                    for (int dy = 12; dy >= -12; dy--) {
                                        mp.set(wx, base + dy, wz);
                                        BlockState st = mc.level.getBlockState(mp);
                                        if (!st.isAir() && st.canOcclude()) return base + dy;
                                    }
                                    return base;
                                },
                                16_000);
                        for (BlockPos p : path) {
                            worldVoxels.put(p, sampleActivePatternState(p));
                        }
                    }
                }
            }
            case NATURE -> {
                BlockPos origin = getCurrentGeoOrigin();
                List<NatureGenUtil.GenVoxel> vox = NatureGenUtil.generate(natureType, natureSize, natureSeed);
                BlockState leafState = parseBlockState(natureLeafBlock);
                if (leafState.isAir() && natureType != NatureGenUtil.TYPE_BANYAN) {
                    leafState = Blocks.SPRUCE_LEAVES.defaultBlockState();
                }
                for (NatureGenUtil.GenVoxel v : vox) {
                    BlockPos wp = origin.offset(v.dx(), v.dy(), v.dz());
                    BlockState st = v.isTrunk() ? sampleActivePatternState(wp) : leafState;
                    if (!st.isAir()) worldVoxels.put(wp, st);
                }
            }
        }

        int autoTier = (q == 2) ? S2CPreviewDataPacket.DETAIL_BOX_ONLY
                : (liveSubMode == LiveSubMode.EXTRUDE && extrudeDepth < 0 ? S2CPreviewDataPacket.DETAIL_COLOR_BOXES
                : (worldVoxels.size() <= 8_000 ? S2CPreviewDataPacket.DETAIL_FULL_BLOCKS
                : (worldVoxels.size() <= 24_000 ? S2CPreviewDataPacket.DETAIL_COLOR_BOXES : S2CPreviewDataPacket.DETAIL_BOX_ONLY)));
        liveMesh = buildGhostMeshFromMap(worldVoxels, autoTier);
        if (q!=1 && (liveSubMode==LiveSubMode.SPLINE || liveSubMode==LiveSubMode.NATURE || liveSubMode==LiveSubMode.EXTRUDE)) {
            liveMesh.outline=com.worldsculpt.common.VoxelOutline.build(worldVoxels.keySet());
        }
        if (liveSubMode == LiveSubMode.EXTRUDE && extrudeDepth < 0 && !liveMesh.colorVoxels.isEmpty()) {
            List<PreviewVoxel> redVoxels = new ArrayList<>(liveMesh.colorVoxels.size());
            for (PreviewVoxel v : liveMesh.colorVoxels) {
                redVoxels.add(new PreviewVoxel(v.dx(), v.dy(), v.dz(), 0xFFFF4040));
            }
            liveMesh.colorVoxels = redVoxels;
        }
        return liveMesh;
    }

    private long computeLivePreviewKeyHash() {
        long h = liveSubMode.ordinal() * 31L + PaletteStorage.get().previewQuality * 7L;
        switch (liveSubMode) {
            case GEOMETRY -> {
                BlockPos o = getCurrentGeoOrigin();
                h = h * 31 + o.asLong();
                h = h * 31 + (geoLocked ? 1 : 0) * 13L;
                h = h * 31 + (geoCurveHasStart ? geoCurveStart.asLong() : 0L);
                h = h * 31 + geoParams.shapeType * 17L + geoParams.sides * 37L
                        + geoParams.bottomRadiusX * 73L + geoParams.bottomRadiusZ * 97L
                        + geoParams.topRadiusX * 131L + geoParams.topRadiusZ * 157L
                        + geoParams.height * 193L + geoParams.slopeMode * 227L
                        + geoParams.rotationDeg * 257L + geoParams.axis * 283L
                        + (geoParams.hollow ? 1 : 0) * 311L + geoParams.wallThickness * 337L
                        + (geoParams.capBottom ? 1 : 0) * 353L + (geoParams.capTop ? 1 : 0) * 373L
                        + geoParams.domeMode * 401L + geoParams.curveType * 431L
                        + geoParams.curveArchHeight * 457L + geoParams.curveThickness * 479L
                        + geoParams.torusMajorRadius * 503L + geoParams.torusMinorRadius * 521L + (geoParams.terrainHug ? 541L : 0L);
            }
            case STACK -> {
                h = h * 31 + stackCount * 17L + getEffectiveStackDirection().ordinal();
                if (selectionSnapshot != null) h = h * 31 + selectionSnapshot.sourceMin.asLong() + selectionSnapshot.totalNonAir;
            }
            case ROTATE_COPIES -> {
                h = h * 31 + getEffectiveRotatePivot().asLong();
                h = h * 31 + deformParams.copyCount * 31L + (deformParams.equidistant ? 1 : 0) * 19L
                        + Double.doubleToLongBits(deformParams.stepDegrees)
                        + Double.doubleToLongBits(deformParams.selfRotX) * 3L
                        + Double.doubleToLongBits(deformParams.selfRotY) * 5L
                        + Double.doubleToLongBits(deformParams.selfRotZ) * 7L
                        + deformParams.flipYMode * 61L
                        + deformParams.helicalStepY * 41L;
            }
            case DEFORM -> {
                h = h * 31 + deformParams.mode * 29L + deformParams.axis * 53L
                        + Double.doubleToLongBits(deformParams.degrees)
                        + Double.doubleToLongBits(deformParams.factor);
            }
            case EXTRUDE -> {
                BlockHitResult hit = raytraceBlock(getToolReach());
                h = h * 31 + (hit != null ? hit.getBlockPos().asLong() * 7 + hit.getDirection().ordinal() : 0L) + extrudeDepth;
            }
            case SPLINE -> {
                h = h * 31 + getCurrentGeoOrigin().asLong() + splinePoints.size() * 97L
                        + splineMode * 19L + splineWidth * 37L + splineHeight * 53L
                        + (splineHollow ? 7L : 0L) + (splineScatter ? 11L : 0L);
                for (BlockPos p : splinePoints) h = h * 31 + p.asLong();
            }
            case NATURE -> {
                h = h * 31 + getCurrentGeoOrigin().asLong() + natureType * 41L + natureSize * 73L
                        + natureSeed * 13L + natureLeafBlock.hashCode();
            }
        }
        return h;
    }

    private static Map<BlockPos, BlockState> unpackSnapshotToLocal(S2CPreviewDataPacket pkt) {
        BlockState[] parsed = new BlockState[pkt.palette.size()];
        for (int i = 0; i < pkt.palette.size(); i++) parsed[i] = parseBlockState(pkt.palette.get(i));
        short[] data = pkt.blockData;
        Map<BlockPos, BlockState> map = new HashMap<>(data.length / 4);
        for (int i = 0; i + 3 < data.length; i += 4) {
            int pIdx = data[i + 3];
            BlockState st = (pIdx >= 0 && pIdx < parsed.length) ? parsed[pIdx] : Blocks.STONE.defaultBlockState();
            map.put(new BlockPos(data[i], data[i + 1], data[i + 2]), st);
        }
        return map;
    }

    private static GhostMesh buildGhostMeshFromMap(Map<BlockPos, BlockState> posToState, int requestedDetail) {
        GhostMesh mesh = new GhostMesh();
        if (posToState.isEmpty()) return mesh;

        int mnX = Integer.MAX_VALUE, mnY = Integer.MAX_VALUE, mnZ = Integer.MAX_VALUE;
        int mxX = Integer.MIN_VALUE, mxY = Integer.MIN_VALUE, mxZ = Integer.MIN_VALUE;
        for (BlockPos p : posToState.keySet()) {
            if (p.getX() < mnX) mnX = p.getX();
            if (p.getY() < mnY) mnY = p.getY();
            if (p.getZ() < mnZ) mnZ = p.getZ();
            if (p.getX() > mxX) mxX = p.getX();
            if (p.getY() > mxY) mxY = p.getY();
            if (p.getZ() > mxZ) mxZ = p.getZ();
        }
        mesh.minBound = new BlockPos(mnX, mnY, mnZ);
        mesh.maxBound = new BlockPos(mxX, mxY, mxZ);
        mesh.detailLevel = requestedDetail;

        if (requestedDetail == S2CPreviewDataPacket.DETAIL_BOX_ONLY) return mesh;

        Minecraft mc = Minecraft.getInstance();
        Set<BlockPos> opaqueSet = new HashSet<>(posToState.size());
        for (Map.Entry<BlockPos, BlockState> e : posToState.entrySet()) {
            BlockState st = e.getValue();
            if (mc.level != null && st.canOcclude() && st.isSolidRender(mc.level, BlockPos.ZERO)) {
                opaqueSet.add(e.getKey());
            }
        }

        List<Map.Entry<BlockPos, BlockState>> exposed = new ArrayList<>(Math.min(posToState.size(), 24_576));
        for (Map.Entry<BlockPos, BlockState> e : posToState.entrySet()) {
            BlockPos pos = e.getKey();
            if (opaqueSet.contains(pos)) {
                boolean anyExposed = false;
                for (Direction dir : Direction.values()) {
                    if (!opaqueSet.contains(pos.relative(dir))) {
                        anyExposed = true;
                        break;
                    }
                }
                if (!anyExposed) continue;
            }
            exposed.add(e);
        }

        if (requestedDetail == S2CPreviewDataPacket.DETAIL_COLOR_BOXES || exposed.size() > 24_000) {
            mesh.detailLevel = S2CPreviewDataPacket.DETAIL_COLOR_BOXES;
            List<PreviewVoxel> voxels = new ArrayList<>(exposed.size());
            for (Map.Entry<BlockPos, BlockState> e : exposed) {
                int col = e.getValue().getBlock().defaultMapColor().col;
                if (col == 0) col = 0x8FA8C8;
                voxels.add(new PreviewVoxel(e.getKey().getX(), e.getKey().getY(), e.getKey().getZ(), 0xFF000000 | col));
            }
            mesh.colorVoxels = voxels;
            return mesh;
        }

        BlockRenderDispatcher dispatcher = mc.getBlockRenderer();
        RandomSource rand = RandomSource.create(42L);

        List<CachedGhostBlock> full = new ArrayList<>(exposed.size());
        for (Map.Entry<BlockPos, BlockState> e : exposed) {
            BlockPos pos = e.getKey();
            BlockState st = e.getValue();
            boolean selfOpaque = opaqueSet.contains(pos);
            BakedModel model = dispatcher.getBlockModel(st);
            List<TintedQuad> quadList = new ArrayList<>();

            for (Direction dir : Direction.values()) {
                if (selfOpaque && opaqueSet.contains(pos.relative(dir))) continue;
                rand.setSeed(42L);
                appendTintedQuads(mc, st, model.getQuads(st, dir, rand, ModelData.EMPTY, null), dir, quadList);
            }
            rand.setSeed(42L);
            appendTintedQuads(mc, st, model.getQuads(st, null, rand, ModelData.EMPTY, null), null, quadList);

            if (!quadList.isEmpty()) {
                full.add(new CachedGhostBlock(pos.getX(), pos.getY(), pos.getZ(), selfOpaque, quadList));
            }
        }
        mesh.fullBlocks = full;
        return mesh;
    }

    private static void appendTintedQuads(Minecraft mc, BlockState st, List<BakedQuad> quads,
                                          @Nullable Direction cullDir, List<TintedQuad> out) {
        if (quads.isEmpty()) return;
        for (BakedQuad q : quads) {
            float r = 1.0f, g = 1.0f, b = 1.0f;
            if (q.isTinted()) {
                int tint = mc.getBlockColors().getColor(st, mc.level,
                        mc.player != null ? mc.player.blockPosition() : BlockPos.ZERO, q.getTintIndex());
                if (tint != -1) {
                    r = ((tint >> 16) & 0xFF) / 255.0f;
                    g = ((tint >> 8) & 0xFF) / 255.0f;
                    b = (tint & 0xFF) / 255.0f;
                }
            }
            Direction d = cullDir != null ? cullDir : q.getDirection();
            float shade = switch (d) {
                case UP -> 1.0f;
                case DOWN -> 0.62f;
                case NORTH, SOUTH -> 0.86f;
                case EAST, WEST -> 0.76f;
            };
            out.add(new TintedQuad(q, cullDir, r * shade, g * shade, b * shade));
        }
    }
}
