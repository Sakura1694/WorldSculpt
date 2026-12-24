package com.worldsculpt.common;

import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Shared gap-free inverse-voxel-sampling math for:
 * 1. Axiom-style Rotate Copies (环形旋转阵列: arbitrary step degrees, per-copy 3-axis self-spin X/Y/Z,
 *    vertical flip / alternating flip, helical Y step, and per-copy OBB wireframe corners!)
 * 2. 3D Deform Modifiers (Twist 扭转, Taper 锥化, Bend 弯曲, Shear 错切, Free Rotate 任意角旋转)
 *
 * Used identically on client (3D ghost + OBB preview) and server (native commit).
 */
public final class DeformUtil {
    public static final int MODE_ROTATE_COPIES = 0;
    public static final int MODE_TWIST         = 1;
    public static final int MODE_TAPER         = 2;
    public static final int MODE_BEND          = 3;
    public static final int MODE_SHEAR         = 4;
    public static final int MODE_FREE_ROTATE   = 5;

    public static final int FLIP_Y_NONE        = 0;
    public static final int FLIP_Y_ALL         = 1;
    public static final int FLIP_Y_ALTERNATING = 2;

    public static final class Params {
        public int mode = MODE_ROTATE_COPIES;

        // Axiom-style Rotate Copies
        public int copyCount = 6;          // 2..36
        public boolean equidistant = true; // true = 360/N, false = custom stepDegrees
        public double stepDegrees = 30.0;  // -180..180 custom orbit step per copy
        public int helicalStepY = 0;       // -32..32 vertical offset per copy
        public double selfRotX = 0.0;      // -180..180 per-copy cumulative self-spin X
        public double selfRotY = 0.0;      // -180..180 per-copy cumulative self-spin Y
        public double selfRotZ = 0.0;      // -180..180 per-copy cumulative self-spin Z
        public double helicalTwistDeg = 0.0; // -360..360 internal twist applied to each spiral copy (v2.3.0)
        public int flipYMode = FLIP_Y_NONE;// 0=不翻转, 1=全部上下翻转, 2=奇偶交替上下翻转
        public BlockPos pivotPos = BlockPos.ZERO;

        // 3D Deform
        public double degrees = 45.0;      // Twist / Bend / FreeRotate degrees (-360..360)
        public double factor = 0.5;        // Taper top scale (0.0..2.5) or Shear slope (-2.0..2.0)
        public int axis = 1;               // 0 = X, 1 = Y (default vertical), 2 = Z

        public CompoundTag toTag() {
            CompoundTag t = new CompoundTag();
            t.putInt("mode", mode);
            t.putInt("copies", copyCount);
            t.putBoolean("equi", equidistant);
            t.putDouble("stepDeg", stepDegrees);
            t.putInt("helicalY", helicalStepY);
            t.putDouble("sRotX", selfRotX);
            t.putDouble("sRotY", selfRotY);
            t.putDouble("sRotZ", selfRotZ);
            t.putDouble("hTwist", helicalTwistDeg);
            t.putInt("flipY", flipYMode);
            t.putLong("pivot", pivotPos.asLong());
            t.putDouble("deg", degrees);
            t.putDouble("fac", factor);
            t.putInt("axis", axis);
            return t;
        }

        public static Params fromTag(CompoundTag t) {
            Params p = new Params();
            if (t == null) return p;
            p.mode = t.getInt("mode");
            p.copyCount = Math.max(2, Math.min(36, t.getInt("copies")));
            p.equidistant = t.getBoolean("equi");
            p.stepDegrees = Math.max(-180.0, Math.min(180.0, t.contains("stepDeg") ? t.getDouble("stepDeg") : 30.0));
            p.helicalStepY = Math.max(-32, Math.min(32, t.getInt("helicalY")));
            p.selfRotX = Math.max(-180.0, Math.min(180.0, t.getDouble("sRotX")));
            p.selfRotY = Math.max(-180.0, Math.min(180.0, t.getDouble("sRotY")));
            p.selfRotZ = Math.max(-180.0, Math.min(180.0, t.getDouble("sRotZ")));
            p.helicalTwistDeg = Math.max(-360.0, Math.min(360.0, t.getDouble("hTwist")));
            p.flipYMode = Math.max(0, Math.min(2, t.getInt("flipY")));
            p.pivotPos = BlockPos.of(t.getLong("pivot"));
            p.degrees = Math.max(-360.0, Math.min(360.0, t.getDouble("deg")));
            p.factor = Math.max(-2.5, Math.min(2.5, t.getDouble("fac")));
            p.axis = Math.max(0, Math.min(2, t.getInt("axis")));
            return p;
        }
    }

    private DeformUtil() {}

    private static boolean shouldFlipY(int copyIdx, int flipYMode) {
        return switch (flipYMode) {
            case FLIP_Y_ALL -> true;
            case FLIP_Y_ALTERNATING -> (copyIdx & 1) == 1;
            default -> false;
        };
    }

    private static Quaternionf buildSelfRotation(Params p, int copyIdx) {
        return new Quaternionf().rotateXYZ(
                (float) Math.toRadians(p.selfRotX * copyIdx),
                (float) Math.toRadians(p.selfRotY * copyIdx),
                (float) Math.toRadians(p.selfRotZ * copyIdx)
        );
    }

    /**
     * Computes world-space 8 OBB corners for EVERY copy (copy = 1..N-1) so client renderer
     * can draw Axiom-style crisp cyan rotated bounding boxes for each instance!
     */
    public static List<double[][]> computeRotateCopyOBBs(BlockPos sourceOrigin, int sx, int sy, int sz, Params p) {
        List<double[][]> boxes = new ArrayList<>();
        double px = p.pivotPos.getX() + 0.5;
        double pz = p.pivotPos.getZ() + 0.5;
        double stepDeg = p.equidistant ? (360.0 / p.copyCount) : p.stepDegrees;

        double srcCx = sourceOrigin.getX() + sx * 0.5;
        double srcCy = sourceOrigin.getY() + sy * 0.5;
        double srcCz = sourceOrigin.getZ() + sz * 0.5;
        double hx = sx * 0.5, hy = sy * 0.5, hz = sz * 0.5;

        // 8 local corners centered around source center
        double[][] localCorners = {
                {-hx, -hy, -hz}, { hx, -hy, -hz}, { hx, -hy,  hz}, {-hx, -hy,  hz},
                {-hx,  hy, -hz}, { hx,  hy, -hz}, { hx,  hy,  hz}, {-hx,  hy,  hz}
        };

        for (int copy = 1; copy < p.copyCount; copy++) {
            double orbitRad = Math.toRadians(stepDeg * copy);
            double cosF = Math.cos(orbitRad);
            double sinF = Math.sin(orbitRad);
            int dyOffset = p.helicalStepY * copy;
            boolean flipY = shouldFlipY(copy, p.flipYMode);
            Quaternionf selfQ = buildSelfRotation(p, copy);

            // Orbit-rotated copy center
            double offX = srcCx - px;
            double offZ = srcCz - pz;
            double copyCx = offX * cosF - offZ * sinF + px;
            double copyCy = srcCy + dyOffset;
            double copyCz = offX * sinF + offZ * cosF + pz;

            // Total orientation of copy = orbitY(orbitRad) * selfQ
            Quaternionf totalQ = new Quaternionf().rotateY((float) (-orbitRad)).mul(selfQ);
            // Note: our orbit formula (x*cos - z*sin, x*sin + z*cos) corresponds to clockwise around +Y looking from +Y -> rotateY(-orbitRad) in JOML

            double[][] worldCorners = new double[8][3];
            Vector3f tmp = new Vector3f();
            for (int c = 0; c < 8; c++) {
                float lx = (float) localCorners[c][0];
                float ly = (float) (flipY ? -localCorners[c][1] : localCorners[c][1]);
                float lz = (float) localCorners[c][2];
                tmp.set(lx, ly, lz);
                totalQ.transform(tmp);
                worldCorners[c][0] = copyCx + tmp.x;
                worldCorners[c][1] = copyCy + tmp.y;
                worldCorners[c][2] = copyCz + tmp.z;
            }
            boxes.add(worldCorners);
        }
        return boxes;
    }

    /**
     * Generic inverse-sampled Axiom-style Rotate Copies on local (0..size-1) voxels -> T.
     * Supports arbitrary orbit step degrees, per-copy 3-axis self-spin (X/Y/Z), vertical flip, and helical Y!
     */
    public static <T> Map<BlockPos, T> computeRotateCopies(
            Map<BlockPos, T> localSource, BlockPos sourceOrigin, int sx, int sy, int sz,
            Params p, int maxOutputVoxels) {
        Map<BlockPos, T> out = new HashMap<>();
        if (localSource.isEmpty()) return out;

        double px = p.pivotPos.getX() + 0.5;
        double pz = p.pivotPos.getZ() + 0.5;
        double stepDeg = p.equidistant ? (360.0 / p.copyCount) : p.stepDegrees;

        double srcCx = sourceOrigin.getX() + sx * 0.5;
        double srcCy = sourceOrigin.getY() + sy * 0.5;
        double srcCz = sourceOrigin.getZ() + sz * 0.5;
        double hx = sx * 0.5, hy = sy * 0.5, hz = sz * 0.5;

        List<double[][]> obbs = computeRotateCopyOBBs(sourceOrigin, sx, sy, sz, p);
        Vector3f tmp = new Vector3f();

        for (int copy = 1; copy < p.copyCount; copy++) {
            double orbitRad = Math.toRadians(stepDeg * copy);
            double cosF = Math.cos(orbitRad);
            double sinF = Math.sin(orbitRad);
            int dyOffset = p.helicalStepY * copy;
            boolean flipY = shouldFlipY(copy, p.flipYMode);

            double offX = srcCx - px;
            double offZ = srcCz - pz;
            double copyCx = offX * cosF - offZ * sinF + px;
            double copyCy = srcCy + dyOffset;
            double copyCz = offX * sinF + offZ * cosF + pz;

            Quaternionf selfQ = buildSelfRotation(p, copy);
            Quaternionf invTotalQ = new Quaternionf().rotateY((float) (-orbitRad)).mul(selfQ).invert();

            double[][] corners = obbs.get(copy - 1);
            double minX = Double.POSITIVE_INFINITY, maxX = Double.NEGATIVE_INFINITY;
            double minY = Double.POSITIVE_INFINITY, maxY = Double.NEGATIVE_INFINITY;
            double minZ = Double.POSITIVE_INFINITY, maxZ = Double.NEGATIVE_INFINITY;
            for (double[] c : corners) {
                if (c[0] < minX) minX = c[0]; if (c[0] > maxX) maxX = c[0];
                if (c[1] < minY) minY = c[1]; if (c[1] > maxY) maxY = c[1];
                if (c[2] < minZ) minZ = c[2]; if (c[2] > maxZ) maxZ = c[2];
            }

            int twistPad = Math.abs(p.helicalTwistDeg) > 0.01 ? (int) Math.ceil(Math.hypot(hx, hz) * 0.5) + 1 : 0;
            int ix0 = (int) Math.floor(minX) - 1 - twistPad, ix1 = (int) Math.ceil(maxX) + 1 + twistPad;
            int iy0 = (int) Math.floor(minY) - 1, iy1 = (int) Math.ceil(maxY) + 1;
            int iz0 = (int) Math.floor(minZ) - 1 - twistPad, iz1 = (int) Math.ceil(maxZ) + 1 + twistPad;
            double twistRad = Math.toRadians(p.helicalTwistDeg);
            boolean hasTwist = Math.abs(p.helicalTwistDeg) > 0.01;

            for (int wx = ix0; wx <= ix1; wx++) {
                float dx = (float) ((wx + 0.5) - copyCx);
                for (int wy = iy0; wy <= iy1; wy++) {
                    float dy = (float) ((wy + 0.5) - copyCy);
                    for (int wz = iz0; wz <= iz1; wz++) {
                        float dz = (float) ((wz + 0.5) - copyCz);
                        tmp.set(dx, dy, dz);
                        invTotalQ.transform(tmp);

                        double localY = flipY ? (-tmp.y + hy) : (tmp.y + hy);
                        double rx = tmp.x;
                        double rz = tmp.z;
                        if (hasTwist) {
                            double tNorm = (localY / Math.max(1.0, sy)) - 0.5;
                            double ang = -twistRad * tNorm;
                            double cT = Math.cos(ang), sT = Math.sin(ang);
                            double nx = rx * cT - rz * sT;
                            double nz = rx * sT + rz * cT;
                            rx = nx;
                            rz = nz;
                        }
                        int lx = (int) Math.floor(rx + hx);
                        int ly = (int) Math.floor(localY);
                        int lz = (int) Math.floor(rz + hz);
                        if (lx < 0 || lx >= sx || ly < 0 || ly >= sy || lz < 0 || lz >= sz) continue;

                        T val = localSource.get(new BlockPos(lx, ly, lz));
                        if (val != null) {
                            out.put(new BlockPos(wx, wy, wz), val);
                            if (out.size() >= maxOutputVoxels) return out;
                        }
                    }
                }
            }
        }
        return out;
    }

    /**
     * Generic inverse-sampled 3D Deform (Twist, Taper, Bend, Shear, Free Rotate).
     * Operates around the center of the source bounding box, returning world-space BlockPos -> T.
     */
    public static <T> Map<BlockPos, T> computeDeform(
            Map<BlockPos, T> localSource, BlockPos sourceOrigin, int sx, int sy, int sz,
            Params p, int maxOutputVoxels) {
        Map<BlockPos, T> out = new HashMap<>();
        if (localSource.isEmpty()) return out;

        double cx = sx * 0.5;
        double cy = sy * 0.5;
        double cz = sz * 0.5;

        int maxSpan = Math.max(sx, Math.max(sy, sz));
        int padX = sx / 2 + 2;
        int padY = sy / 2 + 2;
        int padZ = sz / 2 + 2;
        if (p.mode == MODE_TWIST || p.mode == MODE_FREE_ROTATE || p.mode == MODE_BEND) {
            int diag = (int) Math.ceil(Math.hypot(maxSpan, maxSpan) * 0.55) + 2;
            padX = Math.max(padX, diag - sx / 2 + 2);
            padY = Math.max(padY, diag - sy / 2 + 2);
            padZ = Math.max(padZ, diag - sz / 2 + 2);
        } else if (p.mode == MODE_TAPER) {
            int extra = (int) Math.ceil(maxSpan * Math.max(0.0, p.factor - 1.0)) + 2;
            padX = extra + 2; padY = extra + 2; padZ = extra + 2;
        } else if (p.mode == MODE_SHEAR) {
            int extra = (int) Math.ceil(maxSpan * Math.abs(p.factor)) + 2;
            padX = extra + 2; padY = extra + 2; padZ = extra + 2;
        }
        padX = Math.min(padX, 64);
        padY = Math.min(padY, 64);
        padZ = Math.min(padZ, 64);

        double totalRad = Math.toRadians(p.degrees);

        for (int dx = -padX; dx < sx + padX; dx++) {
            double rx = (dx + 0.5) - cx;
            for (int dy = -padY; dy < sy + padY; dy++) {
                double ry = (dy + 0.5) - cy;
                for (int dz = -padZ; dz < sz + padZ; dz++) {
                    double rz = (dz + 0.5) - cz;

                    double ax, u, v, axLen;
                    if (p.axis == 0) {
                        ax = rx; u = ry; v = rz; axLen = Math.max(1.0, sx);
                    } else if (p.axis == 2) {
                        ax = rz; u = rx; v = ry; axLen = Math.max(1.0, sz);
                    } else {
                        ax = ry; u = rx; v = rz; axLen = Math.max(1.0, sy);
                    }

                    double sAx = ax, sU = u, sV = v;
                    double tNorm = (ax / axLen) + 0.5;

                    switch (p.mode) {
                        case MODE_TWIST -> {
                            double ang = -totalRad * (tNorm - 0.5);
                            double c = Math.cos(ang), s = Math.sin(ang);
                            sU = u * c - v * s;
                            sV = u * s + v * c;
                        }
                        case MODE_FREE_ROTATE -> {
                            double ang = -totalRad;
                            double c = Math.cos(ang), s = Math.sin(ang);
                            sU = u * c - v * s;
                            sV = u * s + v * c;
                        }
                        case MODE_TAPER -> {
                            double scale = 1.0 + (p.factor - 1.0) * Math.max(0.0, Math.min(1.0, tNorm));
                            if (scale < 0.05) continue;
                            sU = u / scale;
                            sV = v / scale;
                        }
                        case MODE_SHEAR -> {
                            double shift = p.factor * ax;
                            sU = u - shift;
                        }
                        case MODE_BEND -> {
                            if (Math.abs(totalRad) < 1e-4) break;
                            double R = axLen / totalRad;
                            double shiftedU = u - R;
                            double theta = Math.atan2(ax, -shiftedU);
                            double distToCenter = Math.hypot(ax, shiftedU);
                            sAx = theta * R;
                            sU = R - distToCenter;
                        }
                        default -> {}
                    }

                    double srcX, srcY, srcZ;
                    if (p.axis == 0) {
                        srcX = sAx + cx; srcY = sU + cy; srcZ = sV + cz;
                    } else if (p.axis == 2) {
                        srcX = sU + cx; srcY = sV + cy; srcZ = sAx + cz;
                    } else {
                        srcX = sU + cx; srcY = sAx + cy; srcZ = sV + cz;
                    }

                    int lx = (int) Math.floor(srcX);
                    int ly = (int) Math.floor(srcY);
                    int lz = (int) Math.floor(srcZ);
                    if (lx < 0 || lx >= sx || ly < 0 || ly >= sy || lz < 0 || lz >= sz) continue;

                    T val = localSource.get(new BlockPos(lx, ly, lz));
                    if (val != null) {
                        out.put(sourceOrigin.offset(dx, dy, dz), val);
                        if (out.size() >= maxOutputVoxels) return out;
                    }
                }
            }
        }
        return out;
    }

    /**
     * Subdivides the 12 bounding-box edges of the selection and forward-transforms every sample point
     * through the active 3D Deform modifier (Twist / Taper / Bend / Shear / Free Rotate) so the client
     * can render a crisp, curved/twisted 3D wireframe preview!
     */
    public static List<double[][]> computeDeformedWireframeEdges(BlockPos sourceOrigin, int sx, int sy, int sz, Params p) {
        int[][] edgeDefs = {
                {0, 1}, {1, 2}, {2, 3}, {3, 0},
                {4, 5}, {5, 6}, {6, 7}, {7, 4},
                {0, 4}, {1, 5}, {2, 6}, {3, 7}
        };
        double hx = sx * 0.5, hy = sy * 0.5, hz = sz * 0.5;
        double[][] corners = {
                {-hx, -hy, -hz}, { hx, -hy, -hz}, { hx, -hy,  hz}, {-hx, -hy,  hz},
                {-hx,  hy, -hz}, { hx,  hy, -hz}, { hx,  hy,  hz}, {-hx,  hy,  hz}
        };
        double cx = sourceOrigin.getX() + hx;
        double cy = sourceOrigin.getY() + hy;
        double cz = sourceOrigin.getZ() + hz;

        int segs = 16;
        List<double[][]> polylines = new ArrayList<>(12);
        for (int[] e : edgeDefs) {
            double[] a = corners[e[0]];
            double[] b = corners[e[1]];
            double[][] pts = new double[segs + 1][3];
            for (int i = 0; i <= segs; i++) {
                double f = (double) i / segs;
                double rx = a[0] + (b[0] - a[0]) * f;
                double ry = a[1] + (b[1] - a[1]) * f;
                double rz = a[2] + (b[2] - a[2]) * f;
                double[] d = forwardDeformPoint(rx, ry, rz, sx, sy, sz, p);
                pts[i][0] = cx + d[0];
                pts[i][1] = cy + d[1];
                pts[i][2] = cz + d[2];
            }
            polylines.add(pts);
        }
        return polylines;
    }

    private static double[] forwardDeformPoint(double rx, double ry, double rz, int sx, int sy, int sz, Params p) {
        double ax, u, v, axLen;
        if (p.axis == 0) {
            ax = rx; u = ry; v = rz; axLen = Math.max(1.0, sx);
        } else if (p.axis == 2) {
            ax = rz; u = rx; v = ry; axLen = Math.max(1.0, sz);
        } else {
            ax = ry; u = rx; v = rz; axLen = Math.max(1.0, sy);
        }

        double outAx = ax, outU = u, outV = v;
        double tNorm = (ax / axLen) + 0.5;
        double totalRad = Math.toRadians(p.degrees);

        switch (p.mode) {
            case MODE_TWIST -> {
                double ang = totalRad * (tNorm - 0.5);
                double c = Math.cos(ang), s = Math.sin(ang);
                outU = u * c - v * s;
                outV = u * s + v * c;
            }
            case MODE_FREE_ROTATE -> {
                double c = Math.cos(totalRad), s = Math.sin(totalRad);
                outU = u * c - v * s;
                outV = u * s + v * c;
            }
            case MODE_TAPER -> {
                double scale = 1.0 + (p.factor - 1.0) * Math.max(0.0, Math.min(1.0, tNorm));
                outU = u * scale;
                outV = v * scale;
            }
            case MODE_SHEAR -> outU = u + p.factor * ax;
            case MODE_BEND -> {
                if (Math.abs(totalRad) >= 1e-4) {
                    double R = axLen / totalRad;
                    double theta = ax / R;
                    double dist = R - u;
                    outAx = dist * Math.sin(theta);
                    outU = R - dist * Math.cos(theta);
                }
            }
            default -> {}
        }

        if (p.axis == 0) return new double[]{outAx, outU, outV};
        if (p.axis == 2) return new double[]{outU, outV, outAx};
        return new double[]{outU, outAx, outV};
    }
}
