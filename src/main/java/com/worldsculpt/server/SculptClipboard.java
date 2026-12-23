package com.worldsculpt.server;

import com.worldsculpt.common.TransformUtil;
import com.worldsculpt.network.S2CPreviewDataPacket;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.DoubleTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Pure native 3D Clipboard storing BlockStates, BlockEntity NBT, and Entities.
 * Produces 3-tier anti-lag LOD S2CPreviewDataPacket matching client Prefab-style rendering.
 */
public final class SculptClipboard {
    public static final int PREVIEW_FULL_LIMIT = 6_000;
    public static final int PREVIEW_COLOR_LIMIT = 20_000;
    public static final int MAX_CAPTURE_VOLUME = 4_000_000;

    public record SavedEntity(double relX, double relY, double relZ, CompoundTag nbt) {}

    public final int sizeX;
    public final int sizeY;
    public final int sizeZ;
    public final BlockPos sourceMin;
    public final int pos1RelX;
    public final int pos1RelY;
    public final int pos1RelZ;
    public final int playerRelX;
    public final int playerRelY;
    public final int playerRelZ;

    private final BlockState[] blocks;
    private final Map<BlockPos, CompoundTag> blockEntities = new HashMap<>();
    private final List<SavedEntity> entities = new ArrayList<>();

    public SculptClipboard(int sizeX, int sizeY, int sizeZ, BlockPos sourceMin,
                           int pos1RelX, int pos1RelY, int pos1RelZ) {
        this(sizeX, sizeY, sizeZ, sourceMin, pos1RelX, pos1RelY, pos1RelZ, sizeX / 2, 0, sizeZ / 2);
    }

    public SculptClipboard(int sizeX, int sizeY, int sizeZ, BlockPos sourceMin,
                           int pos1RelX, int pos1RelY, int pos1RelZ,
                           int playerRelX, int playerRelY, int playerRelZ) {
        this.sizeX = Math.max(1, sizeX);
        this.sizeY = Math.max(1, sizeY);
        this.sizeZ = Math.max(1, sizeZ);
        this.sourceMin = sourceMin != null ? sourceMin.immutable() : BlockPos.ZERO;
        this.pos1RelX = Math.max(0, Math.min(this.sizeX - 1, pos1RelX));
        this.pos1RelY = Math.max(0, Math.min(this.sizeY - 1, pos1RelY));
        this.pos1RelZ = Math.max(0, Math.min(this.sizeZ - 1, pos1RelZ));
        this.playerRelX = playerRelX;
        this.playerRelY = playerRelY;
        this.playerRelZ = playerRelZ;
        this.blocks = new BlockState[this.sizeX * this.sizeY * this.sizeZ];
        Arrays.fill(this.blocks, Blocks.AIR.defaultBlockState());
    }

    private int index(int dx, int dy, int dz) {
        return (dy * sizeZ + dz) * sizeX + dx;
    }

    public boolean inBounds(int dx, int dy, int dz) {
        return dx >= 0 && dx < sizeX && dy >= 0 && dy < sizeY && dz >= 0 && dz < sizeZ;
    }

    public BlockState getBlock(int dx, int dy, int dz) {
        if (!inBounds(dx, dy, dz)) return Blocks.AIR.defaultBlockState();
        return blocks[index(dx, dy, dz)];
    }

    public void setBlock(int dx, int dy, int dz, BlockState state) {
        if (!inBounds(dx, dy, dz)) return;
        blocks[index(dx, dy, dz)] = state != null ? state : Blocks.AIR.defaultBlockState();
    }

    @Nullable
    public CompoundTag getBlockEntity(int dx, int dy, int dz) {
        return blockEntities.get(new BlockPos(dx, dy, dz));
    }

    public void putBlockEntity(int dx, int dy, int dz, CompoundTag nbt) {
        if (!inBounds(dx, dy, dz) || nbt == null) return;
        CompoundTag clean = nbt.copy();
        clean.remove("x");
        clean.remove("y");
        clean.remove("z");
        blockEntities.put(new BlockPos(dx, dy, dz), clean);
    }

    public Map<BlockPos, CompoundTag> getBlockEntities() {
        return blockEntities;
    }

    public void addEntity(SavedEntity entity) {
        entities.add(entity);
    }

    public List<SavedEntity> getEntities() {
        return entities;
    }

    public static SculptClipboard captureFromRegion(ServerLevel level, SculptRegion region, boolean copyEntities) {
        return captureFromRegion(level, region, copyEntities, null);
    }

    public static SculptClipboard captureFromRegion(ServerLevel level, SculptRegion region, boolean copyEntities,
                                                    @Nullable BlockPos playerPos) {
        BlockPos min = region.getMin();
        BlockPos max = region.getMax();
        if (min == null || max == null) {
            throw new IllegalStateException("选区尚未完成");
        }
        int sx = max.getX() - min.getX() + 1;
        int sy = max.getY() - min.getY() + 1;
        int sz = max.getZ() - min.getZ() + 1;
        long vol = (long) sx * sy * sz;
        if (vol > MAX_CAPTURE_VOLUME) {
            throw new IllegalStateException("选区包围盒体积过大（超过 " + MAX_CAPTURE_VOLUME + " 格上限）");
        }

        int p1x = 0, p1y = 0, p1z = 0;
        BlockPos p1 = region.getPos1();
        if (p1 != null) {
            p1x = Math.max(0, Math.min(sx - 1, p1.getX() - min.getX()));
            p1y = Math.max(0, Math.min(sy - 1, p1.getY() - min.getY()));
            p1z = Math.max(0, Math.min(sz - 1, p1.getZ() - min.getZ()));
        }

        int prx = playerPos != null ? (playerPos.getX() - min.getX()) : sx / 2;
        int pry = playerPos != null ? (playerPos.getY() - min.getY()) : 0;
        int prz = playerPos != null ? (playerPos.getZ() - min.getZ()) : sz / 2;

        SculptClipboard cb = new SculptClipboard(sx, sy, sz, min, p1x, p1y, p1z, prx, pry, prz);
        region.forEachBlock(MAX_CAPTURE_VOLUME, bp -> {
            int dx = bp.getX() - min.getX();
            int dy = bp.getY() - min.getY();
            int dz = bp.getZ() - min.getZ();
            BlockState st = level.getBlockState(bp);
            cb.setBlock(dx, dy, dz, st);
            if (st.hasBlockEntity()) {
                CompoundTag beNbt = SculptHistory.captureBlockEntityNbt(level, bp);
                if (beNbt != null) cb.putBlockEntity(dx, dy, dz, beNbt);
            }
        });

        if (copyEntities) {
            AABB box = new AABB(min.getX(), min.getY(), min.getZ(), max.getX() + 1.0, max.getY() + 1.0, max.getZ() + 1.0);
            for (Entity e : level.getEntities((Entity) null, box, ent -> !(ent instanceof Player))) {
                BlockPos ep = e.blockPosition();
                if (!region.contains(ep)) continue;
                CompoundTag tag = new CompoundTag();
                if (e.save(tag)) {
                    tag.remove("UUID");
                    cb.addEntity(new SavedEntity(
                            e.getX() - min.getX(),
                            e.getY() - min.getY(),
                            e.getZ() - min.getZ(),
                            tag
                    ));
                }
            }
        }
        return cb;
    }

    public Map<BlockPos, BlockState> extractNonAirStates() {
        Map<BlockPos, BlockState> map = new HashMap<>();
        for (int dx = 0; dx < sizeX; dx++) {
            for (int dy = 0; dy < sizeY; dy++) {
                for (int dz = 0; dz < sizeZ; dz++) {
                    BlockState st = getBlock(dx, dy, dz);
                    if (!st.isAir()) {
                        map.put(new BlockPos(dx, dy, dz), st);
                    }
                }
            }
        }
        return map;
    }

    /**
     * Pastes this clipboard into the EditBatch at targetPos using exact TransformUtil math
     * matching the client-side 3D translucent ghost preview.
     */
    public int paste(SculptHistory.EditBatch batch, ServerLevel level, BlockPos targetPos,
                     int rotYSteps, boolean flipX, boolean flipZ,
                     boolean ignoreAir, boolean copyEntities, BlockPos anchorLocal) {
        int steps = Math.floorMod(rotYSteps, 4);
        BlockPos tAnchor = TransformUtil.apply(
                anchorLocal.getX(), anchorLocal.getY(), anchorLocal.getZ(), steps, flipX, flipZ);
        int originX = targetPos.getX() - tAnchor.getX();
        int originY = targetPos.getY() - tAnchor.getY();
        int originZ = targetPos.getZ() - tAnchor.getZ();

        int placed = 0;
        for (int dy = 0; dy < sizeY; dy++) {
            for (int dz = 0; dz < sizeZ; dz++) {
                for (int dx = 0; dx < sizeX; dx++) {
                    BlockState st = getBlock(dx, dy, dz);
                    if (ignoreAir && st.isAir()) continue;
                    BlockPos t = TransformUtil.apply(dx, dy, dz, steps, flipX, flipZ);
                    BlockPos worldPos = new BlockPos(originX + t.getX(), originY + t.getY(), originZ + t.getZ());
                    BlockState transformedState = TransformUtil.transformBlockState(st, steps, flipX, flipZ);
                    CompoundTag beNbt = getBlockEntity(dx, dy, dz);
                    if (batch.setBlock(worldPos, transformedState, beNbt)) {
                        placed++;
                    }
                }
            }
        }

        if (copyEntities && !entities.isEmpty()) {
            for (SavedEntity se : entities) {
                double rx = se.relX() - 0.5;
                double ry = se.relY();
                double rz = se.relZ() - 0.5;
                double tx, tz;
                switch (steps) {
                    case 1 -> { tx = -rz; tz = rx; }
                    case 2 -> { tx = -rx; tz = -rz; }
                    case 3 -> { tx = rz; tz = -rx; }
                    default -> { tx = rx; tz = rz; }
                }
                if (flipX) tx = -tx;
                if (flipZ) tz = -tz;

                double wx = originX + tx + 0.5;
                double wy = originY + ry;
                double wz = originZ + tz + 0.5;

                CompoundTag copyTag = se.nbt().copy();
                copyTag.remove("UUID");
                ListTag posList = new ListTag();
                posList.add(DoubleTag.valueOf(wx));
                posList.add(DoubleTag.valueOf(wy));
                posList.add(DoubleTag.valueOf(wz));
                copyTag.put("Pos", posList);

                Entity created = EntityType.loadEntityRecursive(copyTag, level, ent -> {
                    ent.moveTo(wx, wy, wz, ent.getYRot() + steps * 90.0f, ent.getXRot());
                    return ent;
                });
                if (created != null) {
                    level.addFreshEntity(created);
                }
            }
        }
        return placed;
    }

    /**
     * Builds the 3-tier surface-culled S2CPreviewDataPacket for client Prefab-style rendering.
     */
    public S2CPreviewDataPacket buildPreviewPacket(int kind) {
        long totalCells = (long) sizeX * sizeY * sizeZ;
        if (totalCells > 2_000_000L || sizeX > 30000 || sizeY > 30000 || sizeZ > 30000) {
            return new S2CPreviewDataPacket(kind, true, sourceMin, sizeX, sizeY, sizeZ,
                    pos1RelX, pos1RelY, pos1RelZ, playerRelX, playerRelY, playerRelZ,
                    (int) Math.min(Integer.MAX_VALUE, totalCells),
                    S2CPreviewDataPacket.DETAIL_BOX_ONLY, List.of(), new short[0]);
        }

        Map<String, Integer> paletteMap = new LinkedHashMap<>();
        List<String> paletteList = new ArrayList<>();
        int[] dxArr = new int[PREVIEW_COLOR_LIMIT + 1];
        int[] dyArr = new int[PREVIEW_COLOR_LIMIT + 1];
        int[] dzArr = new int[PREVIEW_COLOR_LIMIT + 1];
        int[] pIdxArr = new int[PREVIEW_COLOR_LIMIT + 1];

        int nonAirCount = 0;
        int visibleCount = 0;
        boolean overflowed = false;

        for (int dx = 0; dx < sizeX; dx++) {
            for (int dy = 0; dy < sizeY; dy++) {
                for (int dz = 0; dz < sizeZ; dz++) {
                    BlockState state = getBlock(dx, dy, dz);
                    if (state.isAir()) continue;
                    nonAirCount++;
                    if (overflowed) continue;

                    if (isExposedSurface(dx, dy, dz)) {
                        if (visibleCount >= PREVIEW_COLOR_LIMIT) {
                            overflowed = true;
                            continue;
                        }
                        String stateKey = BlockStateParser.serialize(state);
                        Integer pIdx = paletteMap.get(stateKey);
                        if (pIdx == null) {
                            pIdx = paletteList.size();
                            paletteMap.put(stateKey, pIdx);
                            paletteList.add(stateKey);
                        }
                        dxArr[visibleCount] = dx;
                        dyArr[visibleCount] = dy;
                        dzArr[visibleCount] = dz;
                        pIdxArr[visibleCount] = pIdx;
                        visibleCount++;
                    }
                }
            }
        }

        if (overflowed) {
            return new S2CPreviewDataPacket(kind, true, sourceMin, sizeX, sizeY, sizeZ,
                    pos1RelX, pos1RelY, pos1RelZ, playerRelX, playerRelY, playerRelZ,
                    nonAirCount, S2CPreviewDataPacket.DETAIL_BOX_ONLY, List.of(), new short[0]);
        }

        int detailLevel = visibleCount <= PREVIEW_FULL_LIMIT
                ? S2CPreviewDataPacket.DETAIL_FULL_BLOCKS
                : S2CPreviewDataPacket.DETAIL_COLOR_BOXES;

        short[] packed = new short[visibleCount * 4];
        for (int i = 0; i < visibleCount; i++) {
            packed[i * 4] = (short) dxArr[i];
            packed[i * 4 + 1] = (short) dyArr[i];
            packed[i * 4 + 2] = (short) dzArr[i];
            packed[i * 4 + 3] = (short) pIdxArr[i];
        }
        return new S2CPreviewDataPacket(kind, true, sourceMin, sizeX, sizeY, sizeZ,
                pos1RelX, pos1RelY, pos1RelZ, playerRelX, playerRelY, playerRelZ,
                nonAirCount, detailLevel, paletteList, packed);
    }

    private boolean isExposedSurface(int dx, int dy, int dz) {
        if (dx == 0 || dx == sizeX - 1 || dy == 0 || dy == sizeY - 1 || dz == 0 || dz == sizeZ - 1) return true;
        return isTransparentOrAir(dx + 1, dy, dz) || isTransparentOrAir(dx - 1, dy, dz)
                || isTransparentOrAir(dx, dy + 1, dz) || isTransparentOrAir(dx, dy - 1, dz)
                || isTransparentOrAir(dx, dy, dz + 1) || isTransparentOrAir(dx, dy, dz - 1);
    }

    private boolean isTransparentOrAir(int dx, int dy, int dz) {
        BlockState st = getBlock(dx, dy, dz);
        return st.isAir() || !st.canOcclude();
    }
}
