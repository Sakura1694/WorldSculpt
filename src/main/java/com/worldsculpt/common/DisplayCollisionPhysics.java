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

/** Server builds a world-space snapshot on edit, load or undo. Both sides use that snapshot. */
public final class DisplayCollisionPhysics {
    private DisplayCollisionPhysics() {}

    public static boolean aimed(Player player,List<AABB> boxes) {
        var eye=player.getEyePosition();
        var end=eye.add(player.getLookAngle().scale(5));
        var block=player.level().clip(new net.minecraft.world.level.ClipContext(eye,end,
                net.minecraft.world.level.ClipContext.Block.OUTLINE,net.minecraft.world.level.ClipContext.Fluid.NONE,player));
        for (var b:boxes) if (b.contains(eye) || b.clip(eye,block.getLocation()).isPresent()) return true;
        return false;
    }

    private static <T extends Comparable<T>> BlockState withProperty(BlockState state,
            net.minecraft.world.level.block.state.properties.Property<T> property,String value) {
        return property.getValue(value).map(v -> state.setValue(property,v)).orElse(state);
    }

    public static List<AABB> getWorldCollisionBoxes(Display disp) {
        CompoundTag nbt = new CompoundTag();
        disp.saveWithoutId(nbt);
        return build(nbt,disp.getPersistentData(),disp.position(),disp.getYRot(),disp.getXRot());
    }

    public static List<AABB> build(CompoundTag nbt, CompoundTag data, Vec3 origin, float yaw, float pitch) {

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
        if (nbt.contains("block_state", 10)) {
            displayBlockState = net.minecraft.nbt.NbtUtils.readBlockState(
                    net.minecraft.core.registries.BuiltInRegistries.BLOCK.asLookup(),
                    nbt.getCompound("block_state"));
        }
        // Build exact local AABBs from the real BlockState collision shape (ignoring dynamic Billboard!)
        List<AABB> localBoxes = new ArrayList<>();
        ListTag custom = data.getList("ws_boxes", 9);
        if (custom.isEmpty() && nbt.contains("item",10)) {
            custom = data.getList("ws_item_boxes",9);
            if (custom.isEmpty() && net.minecraft.world.item.ItemStack.of(nbt.getCompound("item")).getItem()
                    instanceof net.minecraft.world.item.SwordItem) custom = ItemOutline.swordFallback();
        }
        for (int i=0; i<Math.min(ItemOutline.LIMIT, custom.size()); i++) {
            var b = custom.getList(i);
            if (b.size()==6) localBoxes.add(new AABB(b.getFloat(0), b.getFloat(1), b.getFloat(2),
                    b.getFloat(3), b.getFloat(4), b.getFloat(5)));
        }
        if (localBoxes.isEmpty() && displayBlockState != null) {
            VoxelShape shape = displayBlockState.getCollisionShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO);
            if (shape.isEmpty()) shape = displayBlockState.getShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO);
            if (!shape.isEmpty()) {
                localBoxes.addAll(shape.toAabbs());
            } else {
                localBoxes.add(new AABB(0, 0, 0, 1, 1, 1));
            }
            if (displayBlockState.getBlock() instanceof net.minecraft.world.level.block.BedBlock) {
                var dir = net.minecraft.world.level.block.BedBlock.getConnectedDirection(displayBlockState);
                localBoxes.add(new AABB(0,0,0,1,9/16.0,1).move(dir.getStepX(),0,dir.getStepZ()));
            }
        } else if (localBoxes.isEmpty() && nbt.contains("item", 10)) {
            var item = net.minecraft.world.item.ItemStack.of(nbt.getCompound("item"));
            if (item.getItem() instanceof net.minecraft.world.item.BlockItem bi) {
                var state=bi.getBlock().defaultBlockState();
                var properties=item.getTagElement("BlockStateTag");
                if (properties!=null) for (var prop:state.getProperties())
                    if (properties.contains(prop.getName())) state=withProperty(state,prop,properties.getString(prop.getName()));
                for (AABB b : state.getCollisionShape(EmptyBlockGetter.INSTANCE,BlockPos.ZERO).toAabbs())
                    localBoxes.add(new AABB((b.minX-.5)/2,(b.minY-.5)/2,(b.minZ-.5)/2,(b.maxX-.5)/2,(b.maxY-.5)/2,(b.maxZ-.5)/2));
            }
            if (localBoxes.isEmpty()) localBoxes.add(new AABB(-.25,-.25,-.25,.25,.25,.25));
        } else if (localBoxes.isEmpty()) {
            localBoxes.add(new AABB(-0.5, -0.25, -0.1, 0.5, 0.25, 0.1));
        }

        Quaternionf base = new Quaternionf().rotationYXZ((float)-Math.toRadians(yaw),
                (float)Math.toRadians(pitch), 0);
        Matrix4f mat = new Matrix4f().rotate(base).translate(tx,ty,tz)
                .rotate(leftQ)
                .scale(sx,sy,sz)
                .rotate(rightQ);

        Quaternionf combinedRot = new Quaternionf(base).mul(leftQ).mul(rightQ);
        boolean axisAligned = isNearlyAxisAligned(combinedRot);

        List<AABB> worldBoxes = new ArrayList<>();
        int sliceBudget = Math.max(1, Math.min(24, 384 / Math.max(1, localBoxes.size())));
        for (AABB lb : localBoxes) {
            if (axisAligned) {
                AABB wb = transformAabb(mat, lb.minX, lb.minY, lb.minZ, lb.maxX, lb.maxY, lb.maxZ);
                worldBoxes.add(wb);
            } else {
                // Subdivide angled boxes along long scaled axes for tight stepped collision
                double wx = (lb.maxX - lb.minX) * Math.abs(sx);
                double wy = (lb.maxY - lb.minY) * Math.abs(sy);
                double wz = (lb.maxZ - lb.minZ) * Math.abs(sz);
                int nx = wx > 0.7 ? Math.min(4, (int) Math.ceil(wx / 0.7)) : 1;
                int ny = wy > 0.7 ? Math.min(4, (int) Math.ceil(wy / 0.7)) : 1;
                int nz = wz > 0.7 ? Math.min(4, (int) Math.ceil(wz / 0.7)) : 1;
                while (nx * ny * nz > sliceBudget) {
                    if (nx >= ny && nx >= nz && nx > 1) nx--;
                    else if (ny >= nz && ny > 1) ny--;
                    else if (nz > 1) nz--;
                    else break;
                }
                double stepX = (lb.maxX - lb.minX) / nx;
                double stepY = (lb.maxY - lb.minY) / ny;
                double stepZ = (lb.maxZ - lb.minZ) / nz;
                for (int ix = 0; ix < nx; ix++) {
                    for (int iy = 0; iy < ny; iy++) {
                        for (int iz = 0; iz < nz; iz++) {
                            double x0 = lb.minX + ix * stepX, x1 = x0 + stepX;
                            double y0 = lb.minY + iy * stepY, y1 = y0 + stepY;
                            double z0 = lb.minZ + iz * stepZ, z1 = z0 + stepZ;
                            worldBoxes.add(transformAabb(mat, x0, y0, z0, x1, y1, z1));
                        }
                    }
                }
            }
        }

        worldBoxes.removeIf(b -> !Double.isFinite(b.getSize()) || Math.min(b.getXsize(),
                Math.min(b.getYsize(),b.getZsize()))<1e-7);
        worldBoxes.replaceAll(b -> b.move(origin));
        return List.copyOf(worldBoxes);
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
