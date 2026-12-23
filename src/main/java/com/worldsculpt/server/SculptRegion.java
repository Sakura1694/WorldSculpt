package com.worldsculpt.server;

import com.worldsculpt.common.ConvexHullUtil;
import com.worldsculpt.network.S2CPreviewDataPacket;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraftforge.registries.ForgeRegistries;

import javax.annotation.Nullable;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Queue;
import java.util.Set;
import java.util.function.Consumer;

/**
 * Pure native 6-shape selection region engine:
 * 0 = Cuboid, 1 = Polygonal 2D Prism, 2 = 3D Convex Polyhedron (exact ConvexHullUtil),
 * 3 = Ellipsoid, 4 = Cylinder, 5 = Magic Connected Flood-Fill (single/all/whitelist + new/add/sub + real voxel preview).
 * Supports per-point selection undo for multi-point shapes and Magic Select!
 */
public final class SculptRegion {
    public static final int SHAPE_CUBOID    = 0;
    public static final int SHAPE_POLY2D    = 1;
    public static final int SHAPE_CONVEX    = 2;
    public static final int SHAPE_ELLIPSOID = 3;
    public static final int SHAPE_CYLINDER  = 4;
    public static final int SHAPE_MAGIC     = 5;

    public static final int MAGIC_MODE_SINGLE    = 0; // Connected same block
    public static final int MAGIC_MODE_ALL_SOLID = 1; // Connected any non-air block
    public static final int MAGIC_MODE_WHITELIST = 2; // Connected blocks matching active mix palette

    public static final int MAGIC_OP_NEW      = 0;
    public static final int MAGIC_OP_ADD      = 1;
    public static final int MAGIC_OP_SUBTRACT = 2;

    public static final int MAGIC_SELECT_LIMIT = 18_000;
    private static final int MAX_POINT_UNDO = 24;

    private record PointSnapshot(
            @Nullable BlockPos pos1,
            @Nullable BlockPos pos2,
            List<BlockPos> vertices,
            int polyMinY, int polyMaxY,
            @Nullable BlockPos center,
            int radiusX, int radiusY, int radiusZ,
            int cylMinY, int cylMaxY,
            boolean radialSecondarySet,
            Set<BlockPos> magicBlocks
    ) {}

    public static final int MAGIC_SELECT_CONNECTED = 0; // 连通模式 (BFS)
    public static final int MAGIC_SELECT_RANGE     = 1; // 范围模式 (横向XZ × 纵向Y 盒选同材质)

    public static final int MAGIC_GAP_FACE     = 0; // 仅6向面邻
    public static final int MAGIC_GAP_DIAGONAL = 1; // 26向含斜连 (默认)
    public static final int MAGIC_GAP_SKIP1    = 2; // 允许隔1格连接 (切比雪夫<=2)
    public static final int MAGIC_GAP_SKIP2    = 3; // 允许隔2格连接 (切比雪夫<=3)

    private int shape = SHAPE_CUBOID;
    private int magicMode = MAGIC_MODE_SINGLE;
    private int magicSelectType = MAGIC_SELECT_CONNECTED;
    private int magicGap = MAGIC_GAP_DIAGONAL;
    private int magicRangeXZ = 8;
    private int magicRangeY = 4;

    @Nullable private BlockPos pos1;
    @Nullable private BlockPos pos2;

    private final List<BlockPos> vertices = new ArrayList<>();
    private int polyMinY = 0;
    private int polyMaxY = 0;

    private final List<double[]> convexPlanes = new ArrayList<>();
    private boolean convexDirty = true;

    @Nullable private BlockPos center;
    private int radiusX = 0;
    private int radiusY = 0;
    private int radiusZ = 0;
    private int cylMinY = 0;
    private int cylMaxY = 0;
    private boolean radialSecondarySet = false;

    private final Set<BlockPos> magicBlocks = new LinkedHashSet<>();
    private final Deque<PointSnapshot> pointUndoStack = new ArrayDeque<>();

    public int getShape() {
        return shape;
    }

    public int getMagicMode() {
        return magicMode;
    }

    public void setMagicMode(int mode) {
        this.magicMode = Math.max(0, Math.min(2, mode));
    }

    public int getMagicSelectType() {
        return magicSelectType;
    }

    public void setMagicSelectType(int type) {
        this.magicSelectType = Math.max(0, Math.min(1, type));
    }

    public int getMagicGap() {
        return magicGap;
    }

    public void setMagicGap(int gap) {
        this.magicGap = Math.max(0, Math.min(3, gap));
    }

    public int getMagicRangeXZ() {
        return magicRangeXZ;
    }

    public void setMagicRangeXZ(int r) {
        this.magicRangeXZ = Math.max(1, Math.min(48, r));
    }

    public int getMagicRangeY() {
        return magicRangeY;
    }

    public void setMagicRangeY(int r) {
        this.magicRangeY = Math.max(0, Math.min(32, r));
    }

    public boolean canUndoPoint() {
        return !pointUndoStack.isEmpty();
    }

    public void setShape(int newShape) {
        this.shape = Math.max(0, Math.min(5, newShape));
        clear();
    }

    public void clear() {
        pos1 = null;
        pos2 = null;
        vertices.clear();
        convexPlanes.clear();
        convexDirty = true;
        center = null;
        radiusX = radiusY = radiusZ = 0;
        cylMinY = cylMaxY = 0;
        radialSecondarySet = false;
        magicBlocks.clear();
        pointUndoStack.clear();
    }

    private void pushPointSnapshot() {
        pointUndoStack.push(new PointSnapshot(
                pos1, pos2,
                new ArrayList<>(vertices),
                polyMinY, polyMaxY,
                center, radiusX, radiusY, radiusZ,
                cylMinY, cylMaxY, radialSecondarySet,
                new LinkedHashSet<>(magicBlocks)
        ));
        while (pointUndoStack.size() > MAX_POINT_UNDO) {
            pointUndoStack.removeLast();
        }
    }

    public boolean undoLastPoint() {
        if (pointUndoStack.isEmpty()) return false;
        PointSnapshot s = pointUndoStack.pop();
        this.pos1 = s.pos1();
        this.pos2 = s.pos2();
        this.vertices.clear();
        this.vertices.addAll(s.vertices());
        this.polyMinY = s.polyMinY();
        this.polyMaxY = s.polyMaxY();
        this.convexDirty = true;
        this.center = s.center();
        this.radiusX = s.radiusX();
        this.radiusY = s.radiusY();
        this.radiusZ = s.radiusZ();
        this.cylMinY = s.cylMinY();
        this.cylMaxY = s.cylMaxY();
        this.radialSecondarySet = s.radialSecondarySet();
        this.magicBlocks.clear();
        this.magicBlocks.addAll(s.magicBlocks());
        return true;
    }

    public SculptRegion copy() {
        SculptRegion r = new SculptRegion();
        r.shape = this.shape;
        r.magicMode = this.magicMode;
        r.magicSelectType = this.magicSelectType;
        r.magicGap = this.magicGap;
        r.magicRangeXZ = this.magicRangeXZ;
        r.magicRangeY = this.magicRangeY;
        r.pos1 = this.pos1;
        r.pos2 = this.pos2;
        r.vertices.addAll(this.vertices);
        r.polyMinY = this.polyMinY;
        r.polyMaxY = this.polyMaxY;
        r.convexDirty = true;
        r.center = this.center;
        r.radiusX = this.radiusX;
        r.radiusY = this.radiusY;
        r.radiusZ = this.radiusZ;
        r.cylMinY = this.cylMinY;
        r.cylMaxY = this.cylMaxY;
        r.radialSecondarySet = this.radialSecondarySet;
        r.magicBlocks.addAll(this.magicBlocks);
        return r;
    }

    public String selectPoint(ServerLevel level, boolean primary, BlockPos pos,
                              int magicOp, boolean magicSingleBlock, Set<String> magicWhitelist) {
        pushPointSnapshot();

        if (shape == SHAPE_MAGIC) {
            return handleMagicClick(level, pos, magicOp, magicSingleBlock, magicWhitelist);
        }

        switch (shape) {
            case SHAPE_CUBOID -> {
                if (primary) pos1 = pos;
                else pos2 = pos;
            }
            case SHAPE_POLY2D -> {
                if (primary) {
                    vertices.clear();
                    vertices.add(pos);
                    pos1 = pos;
                    pos2 = null;
                    polyMinY = pos.getY();
                    polyMaxY = pos.getY();
                } else {
                    if (vertices.isEmpty()) {
                        vertices.add(pos);
                        pos1 = pos;
                        polyMinY = pos.getY();
                        polyMaxY = pos.getY();
                    } else {
                        vertices.add(pos);
                        pos2 = pos;
                        polyMinY = Math.min(polyMinY, pos.getY());
                        polyMaxY = Math.max(polyMaxY, pos.getY());
                    }
                }
            }
            case SHAPE_CONVEX -> {
                if (primary) {
                    vertices.clear();
                    vertices.add(pos);
                    pos1 = pos;
                    pos2 = null;
                } else {
                    if (vertices.isEmpty()) {
                        vertices.add(pos);
                        pos1 = pos;
                    } else if (!vertices.contains(pos)) {
                        vertices.add(pos);
                        pos2 = pos;
                    }
                }
                convexDirty = true;
            }
            case SHAPE_ELLIPSOID -> {
                if (primary || center == null) {
                    center = pos;
                    pos1 = pos;
                    pos2 = null;
                    radiusX = radiusY = radiusZ = 0;
                    radialSecondarySet = false;
                } else {
                    radiusX = Math.max(radiusX, Math.abs(pos.getX() - center.getX()));
                    radiusY = Math.max(radiusY, Math.abs(pos.getY() - center.getY()));
                    radiusZ = Math.max(radiusZ, Math.abs(pos.getZ() - center.getZ()));
                    pos2 = pos;
                    radialSecondarySet = true;
                }
            }
            case SHAPE_CYLINDER -> {
                if (primary || center == null) {
                    center = pos;
                    pos1 = pos;
                    pos2 = null;
                    radiusX = radiusZ = 0;
                    cylMinY = pos.getY();
                    cylMaxY = pos.getY();
                    radialSecondarySet = false;
                } else {
                    radiusX = Math.max(radiusX, Math.abs(pos.getX() - center.getX()));
                    radiusZ = Math.max(radiusZ, Math.abs(pos.getZ() - center.getZ()));
                    cylMinY = Math.min(cylMinY, pos.getY());
                    cylMaxY = Math.max(cylMaxY, pos.getY());
                    pos2 = pos;
                    radialSecondarySet = true;
                }
            }
        }
        String extra = (shape == SHAPE_POLY2D || shape == SHAPE_CONVEX) ? " [共 " + vertices.size() + " 点]" : "";
        return (primary ? "已设定主选点" : "已设定次选点") + " (" + pos.getX() + ", " + pos.getY() + ", " + pos.getZ() + ")" + extra;
    }

    private String handleMagicClick(ServerLevel level, BlockPos pos, int magicOp, boolean singleBlock, Set<String> whitelist) {
        BlockPos imm = pos.immutable();
        boolean isSubtract = (magicOp == MAGIC_OP_SUBTRACT);

        // Shift + Left/Right: single-block fine-tuning!
        if (singleBlock) {
            if (isSubtract) {
                if (!magicBlocks.remove(imm)) {
                    pointUndoStack.pop();
                    return "该方块不在当前魔棒选区中";
                }
                pos1 = magicBlocks.isEmpty() ? null : magicBlocks.iterator().next();
                pos2 = magicBlocks.isEmpty() ? null : getMax();
                return "魔棒单格减选 -1（当前共 " + magicBlocks.size() + " 格）";
            } else {
                magicBlocks.add(imm);
                pos1 = magicBlocks.iterator().next();
                pos2 = getMax();
                return "魔棒单格增选 +1（当前共 " + magicBlocks.size() + " 格）";
            }
        }

        BlockState startState = level.getBlockState(imm);
        Block startBlock = startState.getBlock();

        // Build allowed block set for whitelist mode
        Set<Block> allowedBlocks = null;
        if (magicMode == MAGIC_MODE_WHITELIST && whitelist != null && !whitelist.isEmpty()) {
            allowedBlocks = new HashSet<>();
            for (String raw : whitelist) {
                int br = raw.indexOf('[');
                String id = br >= 0 ? raw.substring(0, br) : raw;
                ResourceLocation rl = ResourceLocation.tryParse(id);
                if (rl != null) {
                    Block b = ForgeRegistries.BLOCKS.getValue(rl);
                    if (b != null) allowedBlocks.add(b);
                }
            }
            if (allowedBlocks.isEmpty()) allowedBlocks = null;
        }

        if (isSubtract && !magicBlocks.contains(imm) && magicSelectType == MAGIC_SELECT_CONNECTED) {
            pointUndoStack.pop();
            return "右键减选请点击已高亮选中的方块（或切换范围模式）";
        }

        int cap = isSubtract ? MAGIC_SELECT_LIMIT
                : (magicOp == MAGIC_OP_ADD ? Math.max(1, MAGIC_SELECT_LIMIT - magicBlocks.size()) : MAGIC_SELECT_LIMIT);
        Set<BlockPos> found = new LinkedHashSet<>();

        if (magicSelectType == MAGIC_SELECT_RANGE) {
            // Range mode: scan horizontal XZ ± magicRangeXZ and vertical Y ± magicRangeY
            int rxz = Math.max(1, Math.min(48, magicRangeXZ));
            int ry = Math.max(0, Math.min(32, magicRangeY));
            for (int dy = -ry; dy <= ry && found.size() < cap; dy++) {
                for (int dx = -rxz; dx <= rxz && found.size() < cap; dx++) {
                    for (int dz = -rxz; dz <= rxz && found.size() < cap; dz++) {
                        BlockPos nb = imm.offset(dx, dy, dz);
                        if (!level.isInWorldBounds(nb)) continue;
                        if (isSubtract && !magicBlocks.contains(nb)) continue;
                        if (!isSubtract && magicOp == MAGIC_OP_ADD && magicBlocks.contains(nb)) continue;
                        BlockState nbState = level.getBlockState(nb);
                        if (matchesMagicRule(nbState, startBlock, allowedBlocks)) {
                            found.add(nb);
                        }
                    }
                }
            }
            if (found.isEmpty()) {
                pointUndoStack.pop();
                return isSubtract ? "范围内没有匹配的可减选方块" : "范围内没有新的匹配方块";
            }
        } else {
            // Connected BFS mode with configurable connectivity:
            // gap 0 = 6 face neighbors; gap 1 = 26 diagonal; gap 2 = Chebyshev<=2 (skip 1 block); gap 3 = Chebyshev<=3 (skip 2 blocks)
            Queue<BlockPos> queue = new ArrayDeque<>();
            queue.add(imm);
            found.add(imm);

            int reach = switch (magicGap) {
                case MAGIC_GAP_SKIP2 -> 3;
                case MAGIC_GAP_SKIP1 -> 2;
                default -> 1;
            };
            boolean faceOnly = (magicGap == MAGIC_GAP_FACE);

            while (!queue.isEmpty() && found.size() < cap) {
                BlockPos cur = queue.poll();
                if (faceOnly) {
                    for (Direction dir : Direction.values()) {
                        BlockPos nb = cur.relative(dir);
                        if (found.contains(nb) || !level.isInWorldBounds(nb)) continue;
                        if (isSubtract && !magicBlocks.contains(nb)) continue;
                        if (matchesMagicRule(level.getBlockState(nb), startBlock, allowedBlocks)) {
                            found.add(nb);
                            queue.add(nb);
                            if (found.size() >= cap) break;
                        }
                    }
                } else {
                    for (int dx = -reach; dx <= reach && found.size() < cap; dx++) {
                        for (int dy = -reach; dy <= reach && found.size() < cap; dy++) {
                            for (int dz = -reach; dz <= reach && found.size() < cap; dz++) {
                                if (dx == 0 && dy == 0 && dz == 0) continue;
                                BlockPos nb = cur.offset(dx, dy, dz);
                                if (found.contains(nb) || !level.isInWorldBounds(nb)) continue;
                                if (isSubtract && !magicBlocks.contains(nb)) continue;
                                if (matchesMagicRule(level.getBlockState(nb), startBlock, allowedBlocks)) {
                                    found.add(nb);
                                    queue.add(nb);
                                    if (found.size() >= cap) break;
                                }
                            }
                        }
                    }
                }
            }
        }

        if (magicOp == MAGIC_OP_NEW) {
            magicBlocks.clear();
            magicBlocks.addAll(found);
        } else if (magicOp == MAGIC_OP_ADD) {
            magicBlocks.addAll(found);
        } else {
            magicBlocks.removeAll(found);
        }

        pos1 = magicBlocks.isEmpty() ? null : magicBlocks.iterator().next();
        pos2 = magicBlocks.isEmpty() ? null : getMax();

        String verb = magicOp == MAGIC_OP_ADD ? "增选 +" + found.size()
                : (isSubtract ? "减选 -" + found.size() : "选中 " + found.size());
        return "魔棒" + verb + " 格（当前共 " + magicBlocks.size() + " 格）";
    }

    private boolean matchesMagicRule(BlockState state, Block startBlock, @Nullable Set<Block> allowedBlocks) {
        return switch (magicMode) {
            case MAGIC_MODE_ALL_SOLID -> !state.isAir();
            case MAGIC_MODE_WHITELIST -> allowedBlocks != null
                    ? allowedBlocks.contains(state.getBlock())
                    : state.getBlock() == startBlock;
            default -> state.getBlock() == startBlock;
        };
    }

    /**
     * Builds a compact surface-culled voxel packet of the Magic Selection for real-shape 3D client highlight!
     */
    public S2CPreviewDataPacket buildMagicPreviewPacket() {
        if (shape != SHAPE_MAGIC || magicBlocks.isEmpty()) {
            return new S2CPreviewDataPacket(S2CPreviewDataPacket.KIND_MAGIC_SELECTION, false,
                    BlockPos.ZERO, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
                    S2CPreviewDataPacket.DETAIL_BOX_ONLY, List.of(), new short[0]);
        }
        BlockPos min = getMin();
        BlockPos max = getMax();
        int sx = max.getX() - min.getX() + 1;
        int sy = max.getY() - min.getY() + 1;
        int sz = max.getZ() - min.getZ() + 1;

        List<BlockPos> exposed = new ArrayList<>();
        for (BlockPos bp : magicBlocks) {
            if (!magicBlocks.contains(bp.above()) || !magicBlocks.contains(bp.below())
                    || !magicBlocks.contains(bp.north()) || !magicBlocks.contains(bp.south())
                    || !magicBlocks.contains(bp.east()) || !magicBlocks.contains(bp.west())) {
                exposed.add(bp);
                if (exposed.size() >= SculptClipboard.PREVIEW_COLOR_LIMIT) break;
            }
        }

        short[] packed = new short[exposed.size() * 4];
        for (int i = 0; i < exposed.size(); i++) {
            BlockPos bp = exposed.get(i);
            packed[i * 4] = (short) (bp.getX() - min.getX());
            packed[i * 4 + 1] = (short) (bp.getY() - min.getY());
            packed[i * 4 + 2] = (short) (bp.getZ() - min.getZ());
            packed[i * 4 + 3] = 0;
        }
        return new S2CPreviewDataPacket(
                S2CPreviewDataPacket.KIND_MAGIC_SELECTION, true,
                min, sx, sy, sz, 0, 0, 0, 0, 0, 0,
                magicBlocks.size(), S2CPreviewDataPacket.DETAIL_COLOR_BOXES,
                List.of(), packed
        );
    }

    public boolean isDefined() {
        return switch (shape) {
            case SHAPE_CUBOID -> pos1 != null && pos2 != null;
            case SHAPE_POLY2D -> vertices.size() >= 3;
            case SHAPE_CONVEX -> vertices.size() >= 2;
            case SHAPE_ELLIPSOID, SHAPE_CYLINDER -> center != null && radialSecondarySet;
            case SHAPE_MAGIC -> !magicBlocks.isEmpty();
            default -> false;
        };
    }

    @Nullable
    public BlockPos getPos1() {
        if (shape == SHAPE_MAGIC) return magicBlocks.isEmpty() ? null : magicBlocks.iterator().next();
        if (shape == SHAPE_ELLIPSOID || shape == SHAPE_CYLINDER) return center;
        return pos1;
    }

    @Nullable
    public BlockPos getPos2() {
        if (shape == SHAPE_MAGIC) return getMax();
        return pos2;
    }

    public List<BlockPos> getExtraPoints() {
        return switch (shape) {
            case SHAPE_POLY2D -> {
                List<BlockPos> out = new ArrayList<>(vertices.size());
                for (BlockPos v : vertices) out.add(new BlockPos(v.getX(), polyMinY, v.getZ()));
                yield out;
            }
            case SHAPE_CONVEX -> new ArrayList<>(vertices);
            case SHAPE_ELLIPSOID, SHAPE_CYLINDER -> center != null ? List.of(center) : List.of();
            default -> List.of();
        };
    }

    public Set<BlockPos> getMagicBlocks() {
        return Collections.unmodifiableSet(magicBlocks);
    }

    @Nullable
    public BlockPos getMin() {
        if (!isDefined()) {
            if (shape == SHAPE_POLY2D && !vertices.isEmpty()) return computeListMin(vertices, polyMinY);
            return null;
        }
        return switch (shape) {
            case SHAPE_CUBOID -> new BlockPos(
                    Math.min(pos1.getX(), pos2.getX()),
                    Math.min(pos1.getY(), pos2.getY()),
                    Math.min(pos1.getZ(), pos2.getZ()));
            case SHAPE_POLY2D -> computeListMin(vertices, polyMinY);
            case SHAPE_CONVEX -> computeListMin(vertices, Integer.MAX_VALUE);
            case SHAPE_ELLIPSOID -> new BlockPos(center.getX() - radiusX, center.getY() - radiusY, center.getZ() - radiusZ);
            case SHAPE_CYLINDER -> new BlockPos(center.getX() - radiusX, cylMinY, center.getZ() - radiusZ);
            case SHAPE_MAGIC -> computeSetMin(magicBlocks);
            default -> null;
        };
    }

    @Nullable
    public BlockPos getMax() {
        if (!isDefined()) {
            if (shape == SHAPE_POLY2D && !vertices.isEmpty()) return computeListMax(vertices, polyMaxY);
            return null;
        }
        return switch (shape) {
            case SHAPE_CUBOID -> new BlockPos(
                    Math.max(pos1.getX(), pos2.getX()),
                    Math.max(pos1.getY(), pos2.getY()),
                    Math.max(pos1.getZ(), pos2.getZ()));
            case SHAPE_POLY2D -> computeListMax(vertices, polyMaxY);
            case SHAPE_CONVEX -> computeListMax(vertices, Integer.MIN_VALUE);
            case SHAPE_ELLIPSOID -> new BlockPos(center.getX() + radiusX, center.getY() + radiusY, center.getZ() + radiusZ);
            case SHAPE_CYLINDER -> new BlockPos(center.getX() + radiusX, cylMaxY, center.getZ() + radiusZ);
            case SHAPE_MAGIC -> computeSetMax(magicBlocks);
            default -> null;
        };
    }

    public long getVolume() {
        if (!isDefined()) return 0L;
        if (shape == SHAPE_MAGIC) return magicBlocks.size();
        BlockPos min = getMin();
        BlockPos max = getMax();
        if (min == null || max == null) return 0L;
        long sx = (long) max.getX() - min.getX() + 1;
        long sy = (long) max.getY() - min.getY() + 1;
        long sz = (long) max.getZ() - min.getZ() + 1;
        if (shape == SHAPE_CUBOID) return sx * sy * sz;

        long boxVol = sx * sy * sz;
        if (boxVol <= 150_000L) {
            long count = 0L;
            if (shape == SHAPE_CONVEX) ensureConvexPlanes();
            for (int x = min.getX(); x <= max.getX(); x++) {
                for (int y = min.getY(); y <= max.getY(); y++) {
                    for (int z = min.getZ(); z <= max.getZ(); z++) {
                        if (contains(x, y, z)) count++;
                    }
                }
            }
            return count;
        }
        return switch (shape) {
            case SHAPE_ELLIPSOID -> Math.round((4.0 / 3.0) * Math.PI * (radiusX + 0.5) * (radiusY + 0.5) * (radiusZ + 0.5));
            case SHAPE_CYLINDER -> Math.round(Math.PI * (radiusX + 0.5) * (radiusZ + 0.5) * sy);
            default -> boxVol;
        };
    }

    public boolean contains(int x, int y, int z) {
        if (!isDefined()) return false;
        return switch (shape) {
            case SHAPE_CUBOID -> {
                int mnX = Math.min(pos1.getX(), pos2.getX()), mxX = Math.max(pos1.getX(), pos2.getX());
                int mnY = Math.min(pos1.getY(), pos2.getY()), mxY = Math.max(pos1.getY(), pos2.getY());
                int mnZ = Math.min(pos1.getZ(), pos2.getZ()), mxZ = Math.max(pos1.getZ(), pos2.getZ());
                yield x >= mnX && x <= mxX && y >= mnY && y <= mxY && z >= mnZ && z <= mxZ;
            }
            case SHAPE_POLY2D -> y >= polyMinY && y <= polyMaxY && isInsidePolygon2D(x, z);
            case SHAPE_CONVEX -> isInsideConvex3D(x, y, z);
            case SHAPE_ELLIPSOID -> {
                double rx = radiusX + 0.5, ry = radiusY + 0.5, rz = radiusZ + 0.5;
                double dx = (x - center.getX()) / rx;
                double dy = (y - center.getY()) / ry;
                double dz = (z - center.getZ()) / rz;
                yield dx * dx + dy * dy + dz * dz <= 1.0;
            }
            case SHAPE_CYLINDER -> {
                if (y < cylMinY || y > cylMaxY) yield false;
                double rx = radiusX + 0.5, rz = radiusZ + 0.5;
                double dx = (x - center.getX()) / rx;
                double dz = (z - center.getZ()) / rz;
                yield dx * dx + dz * dz <= 1.0;
            }
            case SHAPE_MAGIC -> magicBlocks.contains(new BlockPos(x, y, z));
            default -> false;
        };
    }

    public boolean contains(BlockPos pos) {
        return contains(pos.getX(), pos.getY(), pos.getZ());
    }

    public boolean forEachBlock(int maxLimit, Consumer<BlockPos> consumer) {
        if (!isDefined()) return true;
        int visited = 0;
        if (shape == SHAPE_MAGIC) {
            for (BlockPos bp : magicBlocks) {
                if (visited >= maxLimit) return false;
                consumer.accept(bp);
                visited++;
            }
            return true;
        }
        if (shape == SHAPE_CONVEX) ensureConvexPlanes();
        BlockPos min = getMin();
        BlockPos max = getMax();
        if (min == null || max == null) return true;
        BlockPos.MutableBlockPos mpos = new BlockPos.MutableBlockPos();
        for (int y = min.getY(); y <= max.getY(); y++) {
            for (int z = min.getZ(); z <= max.getZ(); z++) {
                for (int x = min.getX(); x <= max.getX(); x++) {
                    if (shape != SHAPE_CUBOID && !contains(x, y, z)) continue;
                    if (visited >= maxLimit) return false;
                    mpos.set(x, y, z);
                    consumer.accept(mpos);
                    visited++;
                }
            }
        }
        return true;
    }

    public boolean adjust(Direction dir, int amount, int mode) {
        if (!isDefined()) return false;
        int dx = dir.getStepX() * amount;
        int dy = dir.getStepY() * amount;
        int dz = dir.getStepZ() * amount;

        if (mode == 2) {
            shiftBy(dx, dy, dz);
            return true;
        }

        switch (shape) {
            case SHAPE_CUBOID -> {
                BlockPos min = getMin();
                BlockPos max = getMax();
                int mnX = min.getX(), mnY = min.getY(), mnZ = min.getZ();
                int mxX = max.getX(), mxY = max.getY(), mxZ = max.getZ();
                if (mode == 0) {
                    if (dx > 0) mxX += dx; else mnX += dx;
                    if (dy > 0) mxY += dy; else mnY += dy;
                    if (dz > 0) mxZ += dz; else mnZ += dz;
                } else {
                    if (dx > 0) mnX = Math.min(mxX, mnX + dx); else if (dx < 0) mxX = Math.max(mnX, mxX + dx);
                    if (dy > 0) mnY = Math.min(mxY, mnY + dy); else if (dy < 0) mxY = Math.max(mnY, mxY + dy);
                    if (dz > 0) mnZ = Math.min(mxZ, mnZ + dz); else if (dz < 0) mxZ = Math.max(mnZ, mxZ + dz);
                }
                pos1 = new BlockPos(mnX, mnY, mnZ);
                pos2 = new BlockPos(mxX, mxY, mxZ);
                return true;
            }
            case SHAPE_POLY2D -> {
                if (dy != 0) {
                    if (mode == 0) {
                        if (dy > 0) polyMaxY += dy; else polyMinY += dy;
                    } else {
                        if (dy > 0) polyMinY = Math.min(polyMaxY, polyMinY + dy);
                        else polyMaxY = Math.max(polyMinY, polyMaxY + dy);
                    }
                    return true;
                }
                return false;
            }
            case SHAPE_ELLIPSOID -> {
                int sign = (mode == 0) ? 1 : -1;
                radiusX = Math.max(0, radiusX + sign * Math.abs(dx));
                radiusY = Math.max(0, radiusY + sign * Math.abs(dy));
                radiusZ = Math.max(0, radiusZ + sign * Math.abs(dz));
                return true;
            }
            case SHAPE_CYLINDER -> {
                if (dy != 0) {
                    if (mode == 0) {
                        if (dy > 0) cylMaxY += dy; else cylMinY += dy;
                    } else {
                        if (dy > 0) cylMinY = Math.min(cylMaxY, cylMinY + dy);
                        else cylMaxY = Math.max(cylMinY, cylMaxY + dy);
                    }
                } else {
                    int sign = (mode == 0) ? 1 : -1;
                    radiusX = Math.max(0, radiusX + sign * Math.abs(dx));
                    radiusZ = Math.max(0, radiusZ + sign * Math.abs(dz));
                }
                return true;
            }
            default -> {
                return false;
            }
        }
    }

    private void shiftBy(int dx, int dy, int dz) {
        if (pos1 != null) pos1 = pos1.offset(dx, dy, dz);
        if (pos2 != null) pos2 = pos2.offset(dx, dy, dz);
        if (center != null) center = center.offset(dx, dy, dz);
        polyMinY += dy;
        polyMaxY += dy;
        cylMinY += dy;
        cylMaxY += dy;
        if (!vertices.isEmpty()) {
            for (int i = 0; i < vertices.size(); i++) vertices.set(i, vertices.get(i).offset(dx, dy, dz));
            convexDirty = true;
        }
        if (!magicBlocks.isEmpty()) {
            List<BlockPos> shifted = new ArrayList<>(magicBlocks.size());
            for (BlockPos bp : magicBlocks) shifted.add(bp.offset(dx, dy, dz));
            magicBlocks.clear();
            magicBlocks.addAll(shifted);
        }
    }

    private boolean isInsidePolygon2D(int px, int pz) {
        int n = vertices.size();
        if (n < 3) return false;

        boolean inside = false;
        for (int i = 0, j = n - 1; i < n; j = i++) {
            int xi = vertices.get(i).getX(), zi = vertices.get(i).getZ();
            int xj = vertices.get(j).getX(), zj = vertices.get(j).getZ();
            if (isPointOnSegment2D(px, pz, xi, zi, xj, zj)) return true;
            boolean intersect = ((zi > pz) != (zj > pz))
                    && (px < (double) (xj - xi) * (pz - zi) / (double) (zj - zi) + xi);
            if (intersect) inside = !inside;
        }
        return inside;
    }

    private static boolean isPointOnSegment2D(int px, int pz, int x1, int z1, int x2, int z2) {
        if (px < Math.min(x1, x2) || px > Math.max(x1, x2) || pz < Math.min(z1, z2) || pz > Math.max(z1, z2)) {
            return false;
        }
        long cross = (long) (px - x1) * (z2 - z1) - (long) (pz - z1) * (x2 - x1);
        return Math.abs(cross) <= Math.max(Math.abs(x2 - x1), Math.abs(z2 - z1)) / 2L;
    }

    private void ensureConvexPlanes() {
        if (!convexDirty) return;
        convexDirty = false;
        convexPlanes.clear();
        ConvexHullUtil.HullData hull = ConvexHullUtil.compute(vertices);
        convexPlanes.addAll(hull.planes);
    }

    private boolean isInsideConvex3D(int x, int y, int z) {
        ensureConvexPlanes();
        if (convexPlanes.isEmpty()) {
            BlockPos min = getMin();
            BlockPos max = getMax();
            if (min == null || max == null) return false;
            return x >= min.getX() && x <= max.getX()
                    && y >= min.getY() && y <= max.getY()
                    && z >= min.getZ() && z <= max.getZ();
        }
        for (double[] p : convexPlanes) {
            if (p[0] * x + p[1] * y + p[2] * z > p[3] + 0.5) return false;
        }
        return true;
    }

    private static BlockPos computeListMin(List<BlockPos> pts, int overrideY) {
        int mnX = Integer.MAX_VALUE, mnY = Integer.MAX_VALUE, mnZ = Integer.MAX_VALUE;
        for (BlockPos p : pts) {
            if (p.getX() < mnX) mnX = p.getX();
            if (p.getY() < mnY) mnY = p.getY();
            if (p.getZ() < mnZ) mnZ = p.getZ();
        }
        if (overrideY != Integer.MAX_VALUE) mnY = overrideY;
        return new BlockPos(mnX, mnY, mnZ);
    }

    private static BlockPos computeListMax(List<BlockPos> pts, int overrideY) {
        int mxX = Integer.MIN_VALUE, mxY = Integer.MIN_VALUE, mxZ = Integer.MIN_VALUE;
        for (BlockPos p : pts) {
            if (p.getX() > mxX) mxX = p.getX();
            if (p.getY() > mxY) mxY = p.getY();
            if (p.getZ() > mxZ) mxZ = p.getZ();
        }
        if (overrideY != Integer.MIN_VALUE) mxY = overrideY;
        return new BlockPos(mxX, mxY, mxZ);
    }

    private static BlockPos computeSetMin(Set<BlockPos> pts) {
        int mnX = Integer.MAX_VALUE, mnY = Integer.MAX_VALUE, mnZ = Integer.MAX_VALUE;
        for (BlockPos p : pts) {
            if (p.getX() < mnX) mnX = p.getX();
            if (p.getY() < mnY) mnY = p.getY();
            if (p.getZ() < mnZ) mnZ = p.getZ();
        }
        return new BlockPos(mnX, mnY, mnZ);
    }

    private static BlockPos computeSetMax(Set<BlockPos> pts) {
        int mxX = Integer.MIN_VALUE, mxY = Integer.MIN_VALUE, mxZ = Integer.MIN_VALUE;
        for (BlockPos p : pts) {
            if (p.getX() > mxX) mxX = p.getX();
            if (p.getY() > mxY) mxY = p.getY();
            if (p.getZ() > mxZ) mxZ = p.getZ();
        }
        return new BlockPos(mxX, mxY, mxZ);
    }
}
