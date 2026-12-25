package com.worldsculpt.common;

import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.List;

/**
 * Shared state for Axiom-style 9 Builder Capabilities, Flight Speed, and 3D Symmetry Building.
 */
public final class BuilderCapabilities {
    public boolean noClip = false;           // 1. 穿块飞行
    public boolean angelPlacement = false;   // 2. 凌空放置
    public boolean fastPlace = false;        // 3. 快速放置
    public boolean infiniteReach = false;    // 4. 无限手长
    public int reachDistance = 32;           // 8..96
    public boolean tinker = false;           // 5. 方块微调
    public boolean noUpdates = false;        // 6. 禁止方块更新
    public boolean forcePlace = false;       // 7. 强制放置
    public boolean replaceMode = false;      // 8. 替换模式
    public boolean bulldozer = false;        // 9. 推土机
    public boolean bulldozerSameBlockOnly = false; // 推土机仅拆同材质
    public boolean fluidInteract = false;    // 10. 流体交互（单格破坏/放置水与岩浆）
    public boolean fullHitbox = false;       // 11. 满盒（临时将玻璃板/栅栏/火把等非完整装饰方块视为完整1x1x1碰撞选框）
    public boolean vanillaUndo = true;       // 12. 创造原版撤销（默认开启：记录原版拆/放方块与桶操作）
    public float flightSpeedMult = 1.0f;     // 0.5 .. 4.0

    // Symmetry & Array manual building
    public boolean symmetryEnabled = false;
    // 0=X镜像, 1=Z镜像, 2=XZ四象限, 3=Y镜像(上下倒影), 4=3D旋转对称(N折任意轴), 5=线性阵列
    public int symmetryMode = 0;
    public BlockPos symmetryOrigin = BlockPos.ZERO;
    public boolean symmetryHalfOffset = false; // false=方块中心(奇数宽), true=方块接缝(偶数宽)

    // Mode 4: Arbitrary-axis 3D N-fold rotational symmetry
    public int rotSymCount = 4;              // 2..16 fold
    // 0=Y竖直轴, 1=X水平轴, 2=Z水平轴, 3=45°斜轴, 4=自定义Pitch/Yaw
    public int rotSymAxisPreset = 0;
    public float rotSymPitch = 90.0f;        // -90..90 deg (90 = vertical Y)
    public float rotSymYaw = 0.0f;           // -180..180 deg

    // Mode 5: Linear array
    public int arrayCount = 3;
    public int arrayStepX = 4;
    public int arrayStepY = 0;
    public int arrayStepZ = 0;

    public CompoundTag toTag() {
        CompoundTag t = new CompoundTag();
        t.putBoolean("noClip", noClip);
        t.putBoolean("angel", angelPlacement);
        t.putBoolean("fastPlace", fastPlace);
        t.putBoolean("infReach", infiniteReach);
        t.putInt("reachDist", reachDistance);
        t.putBoolean("tinker", tinker);
        t.putBoolean("noUpdates", noUpdates);
        t.putBoolean("forcePlace", forcePlace);
        t.putBoolean("replaceMode", replaceMode);
        t.putBoolean("bulldozer", bulldozer);
        t.putBoolean("bdSameOnly", bulldozerSameBlockOnly);
        t.putBoolean("fluidInt", fluidInteract);
        t.putBoolean("fullHitbox", fullHitbox);
        t.putBoolean("vanUndo", vanillaUndo);
        t.putFloat("flySpd", flightSpeedMult);

        t.putBoolean("symOn", symmetryEnabled);
        t.putInt("symMode", symmetryMode);
        t.putLong("symOrig", symmetryOrigin.asLong());
        t.putBoolean("symHalf", symmetryHalfOffset);
        t.putInt("rotSymCnt", rotSymCount);
        t.putInt("rotSymAxis", rotSymAxisPreset);
        t.putFloat("rotSymPitch", rotSymPitch);
        t.putFloat("rotSymYaw", rotSymYaw);
        t.putInt("arrCnt", arrayCount);
        t.putInt("arrX", arrayStepX);
        t.putInt("arrY", arrayStepY);
        t.putInt("arrZ", arrayStepZ);
        return t;
    }

    public void readFromTag(CompoundTag t) {
        if (t == null) return;
        noClip = t.getBoolean("noClip");
        angelPlacement = t.getBoolean("angel");
        fastPlace = t.getBoolean("fastPlace");
        infiniteReach = t.getBoolean("infReach");
        reachDistance = Math.max(6, Math.min(256, t.contains("reachDist") ? t.getInt("reachDist") : 32));
        tinker = t.getBoolean("tinker");
        noUpdates = t.getBoolean("noUpdates");
        forcePlace = t.getBoolean("forcePlace");
        replaceMode = t.getBoolean("replaceMode");
        bulldozer = t.getBoolean("bulldozer");
        bulldozerSameBlockOnly = t.getBoolean("bdSameOnly");
        fluidInteract = t.getBoolean("fluidInt");
        fullHitbox = t.getBoolean("fullHitbox");
        vanillaUndo = !t.contains("vanUndo") || t.getBoolean("vanUndo");
        flightSpeedMult = Math.max(0.5f, Math.min(4.0f, t.contains("flySpd") ? t.getFloat("flySpd") : 1.0f));

        symmetryEnabled = t.getBoolean("symOn");
        symmetryMode = Math.max(0, Math.min(5, t.getInt("symMode")));
        symmetryOrigin = BlockPos.of(t.getLong("symOrig"));
        symmetryHalfOffset = t.getBoolean("symHalf");
        rotSymCount = Math.max(2, Math.min(16, t.contains("rotSymCnt") ? t.getInt("rotSymCnt") : 4));
        rotSymAxisPreset = Math.max(0, Math.min(4, t.contains("rotSymAxis") ? t.getInt("rotSymAxis") : 0));
        rotSymPitch = Math.max(-90.0f, Math.min(90.0f, t.contains("rotSymPitch") ? t.getFloat("rotSymPitch") : 90.0f));
        rotSymYaw = Math.max(-180.0f, Math.min(180.0f, t.contains("rotSymYaw") ? t.getFloat("rotSymYaw") : 0.0f));
        arrayCount = Math.max(2, Math.min(24, t.contains("arrCnt") ? t.getInt("arrCnt") : 3));
        arrayStepX = Math.max(-32, Math.min(32, t.contains("arrX") ? t.getInt("arrX") : 4));
        arrayStepY = Math.max(-32, Math.min(32, t.getInt("arrY")));
        arrayStepZ = Math.max(-32, Math.min(32, t.getInt("arrZ")));
    }

    /**
     * Returns a unit vector representing the active 3D rotation axis for Mode 4.
     */
    public Vector3f getRotationAxisVector() {
        return switch (rotSymAxisPreset) {
            case 1 -> new Vector3f(1f, 0f, 0f);
            case 2 -> new Vector3f(0f, 0f, 1f);
            case 3 -> new Vector3f(1f, 1f, 0f).normalize();
            case 4 -> {
                double pRad = Math.toRadians(rotSymPitch);
                double yRad = Math.toRadians(rotSymYaw);
                float cosP = (float) Math.cos(pRad);
                Vector3f v = new Vector3f(
                        (float) (Math.cos(yRad) * cosP),
                        (float) Math.sin(pRad),
                        (float) (Math.sin(yRad) * cosP)
                );
                if (v.lengthSquared() < 1e-6f) yield new Vector3f(0f, 1f, 0f);
                yield v.normalize();
            }
            default -> new Vector3f(0f, 1f, 0f);
        };
    }

    public record SymmetryTarget(BlockPos pos, int rotYSteps, boolean flipX, boolean flipZ, boolean flipY) {}

    /**
     * Computes all mirrored/rotated/arrayed companion positions for a single placed/broken block.
     * Supports both odd-width block-center axis (symmetryHalfOffset=false) and even-width seam axis (symmetryHalfOffset=true).
     */
    public List<SymmetryTarget> computeSymmetryTargets(BlockPos placed) {
        List<SymmetryTarget> list = new ArrayList<>();
        if (!symmetryEnabled) return list;
        int ox = symmetryOrigin.getX();
        int oy = symmetryOrigin.getY();
        int oz = symmetryOrigin.getZ();
        int dx = placed.getX() - ox;
        int dy = placed.getY() - oy;
        int dz = placed.getZ() - oz;
        int mx = symmetryHalfOffset ? (2 * ox - 1 - placed.getX()) : (ox - dx);
        int my = symmetryHalfOffset ? (2 * oy - 1 - placed.getY()) : (oy - dy);
        int mz = symmetryHalfOffset ? (2 * oz - 1 - placed.getZ()) : (oz - dz);

        switch (symmetryMode) {
            case 0 -> { // Mirror X
                BlockPos mp = new BlockPos(mx, placed.getY(), placed.getZ());
                if (!mp.equals(placed)) list.add(new SymmetryTarget(mp, 0, true, false, false));
            }
            case 1 -> { // Mirror Z
                BlockPos mp = new BlockPos(placed.getX(), placed.getY(), mz);
                if (!mp.equals(placed)) list.add(new SymmetryTarget(mp, 0, false, true, false));
            }
            case 2 -> { // 4-quadrant X+Z mirror
                addIfUnique(list, placed, new BlockPos(mx, placed.getY(), placed.getZ()), 0, true, false, false);
                addIfUnique(list, placed, new BlockPos(placed.getX(), placed.getY(), mz), 0, false, true, false);
                addIfUnique(list, placed, new BlockPos(mx, placed.getY(), mz), 0, true, true, false);
            }
            case 3 -> { // Mirror Y (vertical reflection)
                BlockPos mp = new BlockPos(placed.getX(), my, placed.getZ());
                if (!mp.equals(placed)) list.add(new SymmetryTarget(mp, 0, false, false, true));
            }
            case 4 -> { // 3D arbitrary-axis N-fold rotational symmetry
                int n = Math.max(2, Math.min(16, rotSymCount));
                Vector3f axis = getRotationAxisVector();
                boolean isVerticalY = Math.abs(axis.y) > 0.99f;
                for (int k = 1; k < n; k++) {
                    double angleRad = (Math.PI * 2.0 * k) / n;
                    Quaternionf q = new Quaternionf().fromAxisAngleRad(axis, (float) angleRad);
                    BlockPos rp;
                    if (symmetryHalfOffset) {
                        Vector3f v = new Vector3f(dx + 0.5f, dy + 0.5f, dz + 0.5f);
                        q.transform(v);
                        rp = new BlockPos(
                                ox + (int) Math.floor(v.x),
                                oy + (int) Math.floor(v.y),
                                oz + (int) Math.floor(v.z)
                        );
                    } else {
                        Vector3f v = new Vector3f(dx, dy, dz);
                        q.transform(v);
                        rp = new BlockPos(
                                ox + Math.round(v.x),
                                oy + Math.round(v.y),
                                oz + Math.round(v.z)
                        );
                    }
                    int rotYSteps = isVerticalY ? Math.floorMod((int) Math.round((angleRad * 2.0) / Math.PI), 4) : 0;
                    addIfUnique(list, placed, rp, rotYSteps, false, false, false);
                }
            }
            case 5 -> { // Linear array
                if (arrayStepX == 0 && arrayStepY == 0 && arrayStepZ == 0) return list;
                for (int i = 1; i < arrayCount; i++) {
                    BlockPos ap = placed.offset(arrayStepX * i, arrayStepY * i, arrayStepZ * i);
                    list.add(new SymmetryTarget(ap, 0, false, false, false));
                }
            }
        }
        return list;
    }

    private static void addIfUnique(List<SymmetryTarget> list, BlockPos original, BlockPos candidate,
                                    int rot, boolean fx, boolean fz, boolean fy) {
        if (candidate.equals(original)) return;
        for (SymmetryTarget t : list) {
            if (t.pos().equals(candidate)) return;
        }
        list.add(new SymmetryTarget(candidate, rot, fx, fz, fy));
    }
}
