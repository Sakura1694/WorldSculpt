package com.worldsculpt.common;

import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector4f;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.IntPredicate;

/**
 * Dual-side (client + server) exact sub-block collision engine for Display entities (Plan B).
 * - Reads real BlockState collision shapes (glass panes = thin sheets, slabs = half height, stairs = 2 steps, fences = slender posts)
 * - Applies entity transformation (translation, left_rotation, scale, right_rotation) while ignoring dynamic Billboard camera rotation
 *   so multiplayer physics stays 100% consistent and never traps players when turning their camera
 * - Axis-aligned entities get 1:1 exact sub-block AABBs; angled entities get finely subdivided AABB slices
 * - Cached per entity ID with transform signature -> microsecond-level runtime cost, zero barrier blocks polluting the world!
 */
public final class DisplayCollisionPhysics {
    private static final int MAX_SLICES_PER_ENTITY = 48;
    private static final Map<Integer, CachedEntry> CACHE = new ConcurrentHashMap<>();

    private record CachedEntry(long sig, List<AABB> boxes, AABB broadBounds) {}

    private DisplayCollisionPhysics() {}

    public static void invalidate(int entityId) {
        CACHE.remove(entityId);
    }

    public static void clearCache() {
        CACHE.clear();
    }

    /**
     * Resolves player collision against all nearby Display entities matching {@code isCollisionEnabled}.
     * Called identically on both client and server during PlayerTickEvent.END.
     */
    public static void resolvePlayerCollision(Player player, IntPredicate isCollisionEnabled) {
        if (player == null || player.isSpectator() || player.noPhysics) return;
        AABB search = player.getBoundingBox().inflate(8.0);
        List<Display> displays = player.level().getEntitiesOfClass(Display.class, search,
                d -> d.isAlive() && isCollisionEnabled.test(d.getId()));
        if (displays.isEmpty()) return;

        Vec3 pos = player.position();
        Vec3 vel = player.getDeltaMovement();
        double px = pos.x, py = pos.y, pz = pos.z;
        double vx = vel.x, vy = vel.y, vz = vel.z;
        double halfW = player.getBbWidth() * 0.5;
        double height = player.getBbHeight();
        boolean moved = false;
        boolean stoodOnTop = false;

        for (int pass = 0; pass < 2; pass++) {
            AABB pBox = new AABB(px - halfW, py, pz - halfW, px + halfW, py + height, pz + halfW);
            boolean hitAny = false;

            for (Display disp : displays) {
                CachedEntry entry = getOrBuild(disp);
                if (entry.boxes.isEmpty() || !pBox.inflate(0.05).intersects(entry.broadBounds)) continue;

                for (AABB box : entry.boxes) {
                    // Check standing cleanly on top surface (within 0.04 blocks)
                    if (vy <= 0.01 && pBox.maxX > box.minX + 0.01 && pBox.minX < box.maxX - 0.01
                            && pBox.maxZ > box.minZ + 0.01 && pBox.minZ < box.maxZ - 0.01
                            && py >= box.maxY - 0.06 && py <= box.maxY + 0.04) {
                        py = box.maxY;
                        if (vy < 0) vy = 0;
                        stoodOnTop = true;
                        moved = true;
                        pBox = new AABB(px - halfW, py, pz - halfW, px + halfW, py + height, pz + halfW);
                        continue;
                    }

                    if (!pBox.intersects(box)) continue;
                    double ox1 = box.maxX - pBox.minX;
                    double ox2 = pBox.maxX - box.minX;
                    double oy1 = box.maxY - pBox.minY;
                    double oy2 = pBox.maxY - box.minY;
                    double oz1 = box.maxZ - pBox.minZ;
                    double oz2 = pBox.maxZ - box.minZ;

                    double minXPen = Math.min(ox1, ox2);
                    double minYPen = Math.min(oy1, oy2);
                    double minZPen = Math.min(oz1, oz2);

                    // Favor stepping up onto low ledges (<= 0.62 blocks, standard MC step height)
                    if (oy1 > 0 && oy1 <= 0.62 && vy <= 0.08) {
                        py = box.maxY;
                        if (vy < 0) vy = 0;
                        stoodOnTop = true;
                    } else if (minYPen <= minXPen && minYPen <= minZPen) {
                        if (oy1 <= oy2) {
                            py = box.maxY;
                            if (vy < 0) vy = 0;
                            stoodOnTop = true;
                        } else {
                            py = box.minY - height;
                            if (vy > 0) vy = 0;
                        }
                    } else if (minXPen <= minZPen) {
                        if (ox1 <= ox2) {
                            px = box.maxX + halfW;
                            if (vx < 0) vx = 0;
                        } else {
                            px = box.minX - halfW;
                            if (vx > 0) vx = 0;
                        }
                    } else {
                        if (oz1 <= oz2) {
                            pz = box.maxZ + halfW;
                            if (vz < 0) vz = 0;
                        } else {
                            pz = box.minZ - halfW;
                            if (vz > 0) vz = 0;
                        }
                    }
                    moved = true;
                    hitAny = true;
                    pBox = new AABB(px - halfW, py, pz - halfW, px + halfW, py + height, pz + halfW);
                }
            }
            if (!hitAny) break;
        }

        if (moved) {
            player.setPos(px, py, pz);
            player.setDeltaMovement(vx, vy, vz);
            if (stoodOnTop) {
                player.setOnGround(true);
                player.resetFallDistance();
            }
        }
    }

    public static List<AABB> getWorldCollisionBoxes(Display disp) {
        return getOrBuild(disp).boxes;
    }

    private static CachedEntry getOrBuild(Display disp) {
        CompoundTag nbt = new CompoundTag();
        disp.saveWithoutId(nbt);

        float tx = 0f, ty = 0f, tz = 0f;
        float sx = 1f, sy = 1f, sz = 1f;
        Quaternionf leftQ = new Quaternionf();
        Quaternionf rightQ = new Quaternionf();

        if (nbt.contains("transformation", 10)) {
            CompoundTag tr = nbt.getCompound("transformation");
            ListTag tList = tr.getList("translation", 5);
            if (tList.size() == 3) {
                tx = tList.getFloat(0); ty = tList.getFloat(1); tz = tList.getFloat(2);
            }
            ListTag sList = tr.getList("scale", 5);
            if (sList.size() == 3) {
                sx = sList.getFloat(0); sy = sList.getFloat(1); sz = sList.getFloat(2);
            }
            ListTag lq = tr.getList("left_rotation", 5);
            if (lq.size() == 4) {
                leftQ.set(lq.getFloat(0), lq.getFloat(1), lq.getFloat(2), lq.getFloat(3));
            }
            ListTag rq = tr.getList("right_rotation", 5);
            if (rq.size() == 4) {
                rightQ.set(rq.getFloat(0), rq.getFloat(1), rq.getFloat(2), rq.getFloat(3));
            }
        }

        BlockState displayBlockState = null;
        if (disp instanceof Display.BlockDisplay && nbt.contains("block_state", 10)) {
            displayBlockState = net.minecraft.nbt.NbtUtils.readBlockState(
                    net.minecraft.core.registries.BuiltInRegistries.BLOCK.asLookup(),
                    nbt.getCompound("block_state"));
        }
        int stateHash = displayBlockState != null ? displayBlockState.hashCode() : 0;
        long sig = Double.doubleToLongBits(disp.getX()) * 31L
                ^ Double.doubleToLongBits(disp.getY()) * 131L
                ^ Double.doubleToLongBits(disp.getZ()) * 997L
                ^ ((long) Float.floatToIntBits(tx) << 1)
                ^ ((long) Float.floatToIntBits(ty) << 7)
                ^ ((long) Float.floatToIntBits(tz) << 13)
                ^ ((long) Float.floatToIntBits(sx) << 19)
                ^ ((long) Float.floatToIntBits(sy) << 25)
                ^ ((long) Float.floatToIntBits(sz) << 31)
                ^ ((long) Float.floatToIntBits(leftQ.x) * 17L + Float.floatToIntBits(leftQ.y) * 37L
                + Float.floatToIntBits(leftQ.z) * 73L + Float.floatToIntBits(leftQ.w) * 151L)
                ^ ((long) stateHash * 2654435761L);

        CachedEntry existing = CACHE.get(disp.getId());
        if (existing != null && existing.sig == sig) {
            return existing;
        }

        // Build exact local AABBs from the real BlockState collision shape (ignoring dynamic Billboard!)
        List<AABB> localBoxes = new ArrayList<>();
        if (displayBlockState != null) {
            VoxelShape shape = displayBlockState.getCollisionShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO);
            if (shape.isEmpty()) shape = displayBlockState.getShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO);
            if (!shape.isEmpty()) {
                localBoxes.addAll(shape.toAabbs());
            } else {
                localBoxes.add(new AABB(0, 0, 0, 1, 1, 1));
            }
        } else if (disp instanceof Display.ItemDisplay) {
            localBoxes.add(new AABB(-0.5, -0.5, -0.5, 0.5, 0.5, 0.5));
        } else {
            localBoxes.add(new AABB(-0.5, -0.25, -0.1, 0.5, 0.25, 0.1));
        }

        Matrix4f mat = new Matrix4f()
                .translate((float) disp.getX() + tx, (float) disp.getY() + ty, (float) disp.getZ() + tz)
                .rotate(leftQ)
                .scale(Math.max(0.05f, Math.abs(sx)), Math.max(0.05f, Math.abs(sy)), Math.max(0.05f, Math.abs(sz)))
                .rotate(rightQ);

        Quaternionf combinedRot = new Quaternionf(leftQ).mul(rightQ);
        boolean axisAligned = isNearlyAxisAligned(combinedRot);

        List<AABB> worldBoxes = new ArrayList<>();
        double broadMinX = Double.POSITIVE_INFINITY, broadMinY = Double.POSITIVE_INFINITY, broadMinZ = Double.POSITIVE_INFINITY;
        double broadMaxX = Double.NEGATIVE_INFINITY, broadMaxY = Double.NEGATIVE_INFINITY, broadMaxZ = Double.NEGATIVE_INFINITY;

        for (AABB lb : localBoxes) {
            if (axisAligned) {
                AABB wb = transformAabb(mat, lb.minX, lb.minY, lb.minZ, lb.maxX, lb.maxY, lb.maxZ);
                worldBoxes.add(wb);
            } else {
                // Subdivide angled boxes along long scaled axes for tight stepped collision (capped at MAX_SLICES_PER_ENTITY)
                double wx = (lb.maxX - lb.minX) * Math.abs(sx);
                double wy = (lb.maxY - lb.minY) * Math.abs(sy);
                double wz = (lb.maxZ - lb.minZ) * Math.abs(sz);
                int nx = wx > 0.7 ? Math.min(4, (int) Math.ceil(wx / 0.7)) : 1;
                int ny = wy > 0.7 ? Math.min(4, (int) Math.ceil(wy / 0.7)) : 1;
                int nz = wz > 0.7 ? Math.min(4, (int) Math.ceil(wz / 0.7)) : 1;
                while (nx * ny * nz > 24) {
                    if (nx >= ny && nx >= nz && nx > 1) nx--;
                    else if (ny >= nz && ny > 1) ny--;
                    else if (nz > 1) nz--;
                    else break;
                }
                double stepX = (lb.maxX - lb.minX) / nx;
                double stepY = (lb.maxY - lb.minY) / ny;
                double stepZ = (lb.maxZ - lb.minZ) / nz;
                for (int ix = 0; ix < nx && worldBoxes.size() < MAX_SLICES_PER_ENTITY; ix++) {
                    for (int iy = 0; iy < ny && worldBoxes.size() < MAX_SLICES_PER_ENTITY; iy++) {
                        for (int iz = 0; iz < nz && worldBoxes.size() < MAX_SLICES_PER_ENTITY; iz++) {
                            double x0 = lb.minX + ix * stepX, x1 = x0 + stepX;
                            double y0 = lb.minY + iy * stepY, y1 = y0 + stepY;
                            double z0 = lb.minZ + iz * stepZ, z1 = z0 + stepZ;
                            worldBoxes.add(transformAabb(mat, x0, y0, z0, x1, y1, z1));
                        }
                    }
                }
            }
        }

        for (AABB wb : worldBoxes) {
            if (wb.minX < broadMinX) broadMinX = wb.minX;
            if (wb.minY < broadMinY) broadMinY = wb.minY;
            if (wb.minZ < broadMinZ) broadMinZ = wb.minZ;
            if (wb.maxX > broadMaxX) broadMaxX = wb.maxX;
            if (wb.maxY > broadMaxY) broadMaxY = wb.maxY;
            if (wb.maxZ > broadMaxZ) broadMaxZ = wb.maxZ;
        }
        AABB broad = worldBoxes.isEmpty()
                ? new AABB(disp.getX(), disp.getY(), disp.getZ(), disp.getX(), disp.getY(), disp.getZ())
                : new AABB(broadMinX, broadMinY, broadMinZ, broadMaxX, broadMaxY, broadMaxZ);

        CachedEntry built = new CachedEntry(sig, worldBoxes, broad);
        if (CACHE.size() > 2048) CACHE.clear();
        CACHE.put(disp.getId(), built);
        return built;
    }

    private static boolean isNearlyAxisAligned(Quaternionf q) {
        org.joml.Matrix3f r = new org.joml.Matrix3f().rotation(q);
        float[] vals = {r.m00, r.m01, r.m02, r.m10, r.m11, r.m12, r.m20, r.m21, r.m22};
        for (float v : vals) {
            float a = Math.abs(v);
            if (a > 0.03f && Math.abs(a - 1.0f) > 0.03f) return false;
        }
        return true;
    }

    private static AABB transformAabb(Matrix4f mat, double x0, double y0, double z0, double x1, double y1, double z1) {
        double minX = Double.POSITIVE_INFINITY, minY = Double.POSITIVE_INFINITY, minZ = Double.POSITIVE_INFINITY;
        double maxX = Double.NEGATIVE_INFINITY, maxY = Double.NEGATIVE_INFINITY, maxZ = Double.NEGATIVE_INFINITY;
        double[] xs = {x0, x1}, ys = {y0, y1}, zs = {z0, z1};
        Vector4f v = new Vector4f();
        for (double x : xs) {
            for (double y : ys) {
                for (double z : zs) {
                    v.set((float) x, (float) y, (float) z, 1.0f).mul(mat);
                    if (v.x < minX) minX = v.x;
                    if (v.y < minY) minY = v.y;
                    if (v.z < minZ) minZ = v.z;
                    if (v.x > maxX) maxX = v.x;
                    if (v.y > maxY) maxY = v.y;
                    if (v.z > maxZ) maxZ = v.z;
                }
            }
        }
        return new AABB(minX, minY, minZ, maxX, maxY, maxZ);
    }
}
