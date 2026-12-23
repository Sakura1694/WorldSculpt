package com.worldsculpt.common;

import net.minecraft.nbt.CompoundTag;

/**
 * Axiom-inspired Voronoi / Worley cellular Shatter (破碎工具) algorithm.
 * Computes F2 - F1 cellular boundary distance in 3D or 2D (XY, XZ, YZ) with deterministic seed.
 */
public final class ShatterUtil {
    public static final int SHAPE_SPHERE = 0;
    public static final int SHAPE_CUBE   = 1;

    public static final int AXIS_3D = 0;
    public static final int AXIS_XY = 1;
    public static final int AXIS_XZ = 2;
    public static final int AXIS_YZ = 3;

    public static final class Params {
        public int shape = SHAPE_SPHERE;        // 0=球体, 1=立方体
        public int scale = 20;                  // 4..64 (Voronoi cell size)
        public int width = 1;                   // 1..6 (crack width in blocks)
        public boolean useSelectedBlock = false; // false=carve AIR, true=fill with active pattern
        public int noiseAxis = AXIS_3D;         // 0=3D, 1=2D(XY), 2=2D(XZ), 3=2D(YZ)
        public long seed = 863344030L;

        public CompoundTag toTag() {
            CompoundTag t = new CompoundTag();
            t.putInt("shape", shape);
            t.putInt("scale", scale);
            t.putInt("width", width);
            t.putBoolean("useBlock", useSelectedBlock);
            t.putInt("axis", noiseAxis);
            t.putLong("seed", seed);
            return t;
        }

        public static Params fromTag(CompoundTag t) {
            Params p = new Params();
            if (t == null) return p;
            p.shape = Math.max(0, Math.min(1, t.getInt("shape")));
            p.scale = Math.max(4, Math.min(64, t.contains("scale") ? t.getInt("scale") : 20));
            p.width = Math.max(1, Math.min(6, t.contains("width") ? t.getInt("width") : 1));
            p.useSelectedBlock = t.getBoolean("useBlock");
            p.noiseAxis = Math.max(0, Math.min(3, t.getInt("axis")));
            p.seed = t.contains("seed") ? t.getLong("seed") : 863344030L;
            return p;
        }
    }

    private ShatterUtil() {}

    /**
     * Tests whether world voxel (wx, wy, wz) lies on a Voronoi fracture seam.
     */
    public static boolean isOnCrack(int wx, int wy, int wz, Params p) {
        double cellSize = Math.max(3.0, p.scale * 0.5);
        double threshold = (p.width * 0.85) / cellSize;

        if (p.noiseAxis == AXIS_3D) {
            return isOnCrack3D(wx / cellSize, wy / cellSize, wz / cellSize, threshold, p.seed);
        }
        double u, v;
        switch (p.noiseAxis) {
            case AXIS_XY -> { u = wx / cellSize; v = wy / cellSize; }
            case AXIS_YZ -> { u = wy / cellSize; v = wz / cellSize; }
            default      -> { u = wx / cellSize; v = wz / cellSize; } // AXIS_XZ
        }
        return isOnCrack2D(u, v, threshold, p.seed);
    }

    private static boolean isOnCrack3D(double x, double y, double z, double threshold, long seed) {
        int ix = (int) Math.floor(x);
        int iy = (int) Math.floor(y);
        int iz = (int) Math.floor(z);

        double f1 = Double.POSITIVE_INFINITY;
        double f2 = Double.POSITIVE_INFINITY;

        for (int dx = -1; dx <= 1; dx++) {
            for (int dy = -1; dy <= 1; dy++) {
                for (int dz = -1; dz <= 1; dz++) {
                    int cx = ix + dx, cy = iy + dy, cz = iz + dz;
                    long h = hash3(cx, cy, cz, seed);
                    double px = cx + 0.1 + 0.8 * ((h & 0xFFFFL) / 65535.0);
                    double py = cy + 0.1 + 0.8 * (((h >>> 16) & 0xFFFFL) / 65535.0);
                    double pz = cz + 0.1 + 0.8 * (((h >>> 32) & 0xFFFFL) / 65535.0);
                    double d = Math.sqrt((x - px) * (x - px) + (y - py) * (y - py) + (z - pz) * (z - pz));
                    if (d < f1) {
                        f2 = f1;
                        f1 = d;
                    } else if (d < f2) {
                        f2 = d;
                    }
                }
            }
        }
        return (f2 - f1) <= threshold;
    }

    private static boolean isOnCrack2D(double x, double y, double threshold, long seed) {
        int ix = (int) Math.floor(x);
        int iy = (int) Math.floor(y);

        double f1 = Double.POSITIVE_INFINITY;
        double f2 = Double.POSITIVE_INFINITY;

        for (int dx = -1; dx <= 1; dx++) {
            for (int dy = -1; dy <= 1; dy++) {
                int cx = ix + dx, cy = iy + dy;
                long h = hash3(cx, cy, 7919, seed);
                double px = cx + 0.1 + 0.8 * ((h & 0xFFFFL) / 65535.0);
                double py = cy + 0.1 + 0.8 * (((h >>> 16) & 0xFFFFL) / 65535.0);
                double d = Math.hypot(x - px, y - py);
                if (d < f1) {
                    f2 = f1;
                    f1 = d;
                } else if (d < f2) {
                    f2 = d;
                }
            }
        }
        return (f2 - f1) <= threshold;
    }

    private static long hash3(int x, int y, int z, long seed) {
        long h = seed ^ (x * 0x9E3779B97F4A7C15L) ^ (y * 0xBF58476D1CE4E5B9L) ^ (z * 0x94D049BB133111EBL);
        h = (h ^ (h >>> 30)) * 0xBF58476D1CE4E5B9L;
        h = (h ^ (h >>> 27)) * 0x94D049BB133111EBL;
        return h ^ (h >>> 31);
    }
}
