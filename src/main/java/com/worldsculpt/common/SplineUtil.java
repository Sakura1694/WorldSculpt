package com.worldsculpt.common;

import net.minecraft.core.BlockPos;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.IntBinaryOperator;

/**
 * Multi-control-point Catmull-Rom 3D Spline Path, Bridge/Wall, and Clipboard Section Sweep engine.
 * Pure common math (zero client references) shared by client GPU VBO preview & server placement.
 */
public final class SplineUtil {
    public static final int MODE_ROAD = 0;        // 贴地自然道路 (terrain-hugging with edge scatter)
    public static final int MODE_BRIDGE_WALL = 1; // 3D 弧形桥/城墙/河道 (cross-section width x height)
    public static final int MODE_SWEEP = 2;       // 截面放样 (sweep clipboard cross-section along curve)

    public record SamplePoint(double x, double y, double z, double tx, double ty, double tz, double arcLen) {}

    public record SweepVoxel(BlockPos worldPos, int srcX, int srcY, int srcZ, int rotStepsY) {}

    private SplineUtil() {}

    /**
     * Evaluates a smooth Catmull-Rom spline through 2..16 control points with dense uniform-ish sampling.
     */
    public static List<SamplePoint> sampleSpline(List<BlockPos> controlPoints, double stepBlocks) {
        List<SamplePoint> out = new ArrayList<>();
        if (controlPoints == null || controlPoints.size() < 2) return out;
        double step = Math.max(0.25, Math.min(2.0, stepBlocks));
        int n = controlPoints.size();
        double totalArc = 0.0;
        double prevX = controlPoints.get(0).getX() + 0.5;
        double prevY = controlPoints.get(0).getY() + 0.5;
        double prevZ = controlPoints.get(0).getZ() + 0.5;

        for (int seg = 0; seg < n - 1; seg++) {
            BlockPos p0 = controlPoints.get(Math.max(0, seg - 1));
            BlockPos p1 = controlPoints.get(seg);
            BlockPos p2 = controlPoints.get(seg + 1);
            BlockPos p3 = controlPoints.get(Math.min(n - 1, seg + 2));

            double dist = Math.sqrt(p1.distSqr(p2));
            int subSteps = Math.max(4, Math.min(256, (int) Math.ceil(dist / step)));
            int startJ = (seg == 0) ? 0 : 1;
            for (int j = startJ; j <= subSteps; j++) {
                double t = (double) j / subSteps;
                double x = catmull(p0.getX() + 0.5, p1.getX() + 0.5, p2.getX() + 0.5, p3.getX() + 0.5, t);
                double y = catmull(p0.getY() + 0.5, p1.getY() + 0.5, p2.getY() + 0.5, p3.getY() + 0.5, t);
                double z = catmull(p0.getZ() + 0.5, p1.getZ() + 0.5, p2.getZ() + 0.5, p3.getZ() + 0.5, t);

                double dx = catmullDeriv(p0.getX() + 0.5, p1.getX() + 0.5, p2.getX() + 0.5, p3.getX() + 0.5, t);
                double dy = catmullDeriv(p0.getY() + 0.5, p1.getY() + 0.5, p2.getY() + 0.5, p3.getY() + 0.5, t);
                double dz = catmullDeriv(p0.getZ() + 0.5, p1.getZ() + 0.5, p2.getZ() + 0.5, p3.getZ() + 0.5, t);
                double len = Math.sqrt(dx * dx + dy * dy + dz * dz);
                if (len < 1e-5) { dx = 1.0; dy = 0.0; dz = 0.0; }
                else { dx /= len; dy /= len; dz /= len; }

                totalArc += Math.sqrt((x - prevX) * (x - prevX) + (y - prevY) * (y - prevY) + (z - prevZ) * (z - prevZ));
                prevX = x; prevY = y; prevZ = z;
                out.add(new SamplePoint(x, y, z, dx, dy, dz, totalArc));
            }
        }
        return out;
    }

    private static double catmull(double p0, double p1, double p2, double p3, double t) {
        double t2 = t * t;
        double t3 = t2 * t;
        return 0.5 * ((2.0 * p1)
                + (-p0 + p2) * t
                + (2.0 * p0 - 5.0 * p1 + 4.0 * p2 - p3) * t2
                + (-p0 + 3.0 * p1 - 3.0 * p2 + p3) * t3);
    }

    private static double catmullDeriv(double p0, double p1, double p2, double p3, double t) {
        double t2 = t * t;
        return 0.5 * ((-p0 + p2)
                + 2.0 * (2.0 * p0 - 5.0 * p1 + 4.0 * p2 - p3) * t
                + 3.0 * (-p0 + 3.0 * p1 - 3.0 * p2 + p3) * t2);
    }

    /**
     * Generates road or bridge/wall block positions along the spline.
     * For MODE_ROAD, surfaceYResolver(wx, wz) returns the ground surface block Y (or Integer.MIN_VALUE to skip).
     */
    public static List<BlockPos> generatePathBlocks(List<BlockPos> controlPoints, int mode,
                                                    int width, int height, boolean hollow,
                                                    boolean edgeScatter, IntBinaryOperator surfaceYResolver,
                                                    int maxBlocks) {
        List<SamplePoint> samples = sampleSpline(controlPoints, 0.35);
        if (samples.isEmpty()) return List.of();
        int w = Math.max(1, Math.min(31, width));
        int h = Math.max(1, Math.min(32, height));
        double halfW = (w - 1) * 0.5;
        Set<BlockPos> set = new LinkedHashSet<>();

        for (SamplePoint sp : samples) {
            // Horizontal right vector perpendicular to tangent
            double hLen = Math.hypot(sp.tx(), sp.tz());
            double rx = hLen > 1e-4 ? (-sp.tz() / hLen) : 1.0;
            double rz = hLen > 1e-4 ? (sp.tx() / hLen) : 0.0;

            for (double off = -halfW; off <= halfW + 0.01; off += 0.5) {
                double wxD = sp.x() + rx * off;
                double wzD = sp.z() + rz * off;
                int wx = (int) Math.floor(wxD);
                int wz = (int) Math.floor(wzD);
                boolean isEdge = Math.abs(off) >= halfW - 0.55 && w >= 3;

                if (mode == MODE_ROAD) {
                    if (isEdge && edgeScatter) {
                        long hash = (wx * 73856093L) ^ (wz * 19349663L);
                        if ((Math.floorMod(hash, 100)) < 38) continue;
                    }
                    int sy = surfaceYResolver != null ? surfaceYResolver.applyAsInt(wx, wz) : (int) Math.floor(sp.y());
                    if (sy == Integer.MIN_VALUE) continue;
                    for (int dy = 0; dy < h; dy++) {
                        set.add(new BlockPos(wx, sy - dy, wz));
                        if (set.size() >= maxBlocks) return new ArrayList<>(set);
                    }
                } else {
                    int baseY = (int) Math.floor(sp.y());
                    for (int dy = 0; dy < h; dy++) {
                        if (hollow && !isEdge && dy > 0 && dy < h - 1 && w >= 3 && h >= 3) continue;
                        set.add(new BlockPos(wx, baseY + dy, wz));
                        if (set.size() >= maxBlocks) return new ArrayList<>(set);
                    }
                }
            }
        }
        return new ArrayList<>(set);
    }

    /**
     * Sweeps a 3D cross-section template (sizeX x sizeY x sizeZ) along the spline.
     * Local X = lateral across curve, Local Y = vertical, Local Z = repeated/tiled along spline arc length.
     */
    public static List<SweepVoxel> generateSweep(List<BlockPos> controlPoints,
                                                 int sizeX, int sizeY, int sizeZ,
                                                 TriPredicate nonAirCheck,
                                                 int maxBlocks) {
        if (controlPoints == null || controlPoints.size() < 2 || sizeX <= 0 || sizeY <= 0 || sizeZ <= 0) {
            return List.of();
        }
        List<SamplePoint> samples = sampleSpline(controlPoints, 0.35);
        if (samples.isEmpty()) return List.of();

        double halfX = (sizeX - 1) * 0.5;
        Map<BlockPos, SweepVoxel> map = new LinkedHashMap<>();

        for (SamplePoint sp : samples) {
            double hLen = Math.hypot(sp.tx(), sp.tz());
            double fx = hLen > 1e-4 ? (sp.tx() / hLen) : 0.0;
            double fz = hLen > 1e-4 ? (sp.tz() / hLen) : 1.0;
            double rx = -fz;
            double rz = fx;

            // Nearest 90-deg Y rotation for directional block states (stairs/logs/etc.)
            int rotStepsY = nearestQuarterTurn(fx, fz);
            int srcZ = Math.floorMod((int) Math.floor(sp.arcLen()), sizeZ);

            for (int sy = 0; sy < sizeY; sy++) {
                int wy = (int) Math.floor(sp.y()) + sy;
                for (int sx = 0; sx < sizeX; sx++) {
                    if (!nonAirCheck.test(sx, sy, srcZ)) continue;
                    double lat = sx - halfX;
                    int wx = (int) Math.floor(sp.x() + rx * lat);
                    int wz = (int) Math.floor(sp.z() + rz * lat);
                    BlockPos pos = new BlockPos(wx, wy, wz);
                    if (!map.containsKey(pos)) {
                        map.put(pos, new SweepVoxel(pos, sx, sy, srcZ, rotStepsY));
                        if (map.size() >= maxBlocks) return new ArrayList<>(map.values());
                    }
                }
            }
        }
        return new ArrayList<>(map.values());
    }

    private static int nearestQuarterTurn(double fx, double fz) {
        // Original template forward is +Z (rot=0)
        if (Math.abs(fx) >= Math.abs(fz)) {
            return fx >= 0 ? 3 : 1;
        }
        return fz >= 0 ? 0 : 2;
    }

    @FunctionalInterface
    public interface TriPredicate {
        boolean test(int x, int y, int z);
    }
}
