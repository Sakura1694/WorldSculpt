package com.worldsculpt.common;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

/**
 * Deterministic procedural generator for organic natural trees (Pine, Broadleaf/Sakura, Ancient Banyan)
 * and weathered Boulders. Pure common math so client VBO preview matches server placement 100% identically!
 */
public final class NatureGenUtil {
    public static final int TYPE_PINE = 0;       // 自然雪松/冷杉
    public static final int TYPE_BROADLEAF = 1;  // 阔叶/樱花巨树
    public static final int TYPE_BANYAN = 2;     // 古榕/枯木奇树
    public static final int TYPE_BOULDER = 3;    // 自然风化巨石

    public record GenVoxel(int dx, int dy, int dz, boolean isTrunk) {}

    private NatureGenUtil() {}

    public static List<GenVoxel> generate(int type, int size, long seed) {
        int s = Math.max(4, Math.min(28, size));
        Random rng = new Random(seed ^ (type * 0x9E3779B97F4A7C15L));
        // Key = packed (dx,dy,dz), value = isTrunk (trunk overrides leaves!)
        Map<Long, GenVoxel> map = new LinkedHashMap<>();

        switch (type) {
            case TYPE_PINE -> genPine(map, s, rng);
            case TYPE_BROADLEAF -> genBroadleaf(map, s, rng);
            case TYPE_BANYAN -> genBanyan(map, s, rng);
            default -> genBoulder(map, s, rng);
        }
        return new ArrayList<>(map.values());
    }

    private static void put(Map<Long, GenVoxel> map, int dx, int dy, int dz, boolean trunk) {
        if (Math.abs(dx) > 48 || Math.abs(dz) > 48 || dy < -8 || dy > 64) return;
        long key = (((long) (dx + 64) & 0xFFFFL) << 32) | (((long) (dy + 32) & 0xFFFFL) << 16) | ((long) (dz + 64) & 0xFFFFL);
        GenVoxel existing = map.get(key);
        if (existing == null || (trunk && !existing.isTrunk())) {
            map.put(key, new GenVoxel(dx, dy, dz, trunk));
        }
    }

    private static void genPine(Map<Long, GenVoxel> map, int height, Random rng) {
        int h = Math.max(7, height);
        int baseRadius = h >= 14 ? 2 : (h >= 9 ? 1 : 0);

        // Tapered trunk + organic root flare
        for (int y = -1; y < h; y++) {
            double r = (y <= 1) ? baseRadius * 0.85 : (y < h * 0.45 ? baseRadius * 0.55 : 0.45);
            int ir = (int) Math.ceil(r);
            for (int x = -ir; x <= ir; x++) {
                for (int z = -ir; z <= ir; z++) {
                    double d = Math.hypot(x, z);
                    if (d <= r + (y <= 0 ? rng.nextDouble() * 0.45 : 0.05)) {
                        put(map, x, y, z, true);
                    }
                }
            }
        }

        // Tiered conical pine boughs with slight downward droop
        int foliageStart = Math.max(2, h / 4);
        double maxR = Math.max(2.5, h * 0.34);
        for (int y = foliageStart; y <= h + 2; y++) {
            double t = (double) (y - foliageStart) / Math.max(1.0, (h + 2 - foliageStart));
            double wave = 0.80 + 0.25 * Math.sin(y * 1.85);
            double layerR = maxR * (1.0 - t * 0.92) * wave;
            int ir = (int) Math.ceil(layerR + 0.6);
            for (int x = -ir; x <= ir; x++) {
                for (int z = -ir; z <= ir; z++) {
                    double d = Math.hypot(x, z);
                    double ang = Math.atan2(z, x);
                    double lobe = 1.0 + 0.18 * Math.sin(ang * 5.0 + y * 0.9);
                    if (d <= layerR * lobe + (rng.nextDouble() - 0.5) * 0.45) {
                        if (d < 0.7 && y < h) continue;
                        put(map, x, y, z, false);
                    }
                }
            }
        }
        put(map, 0, h + 1, 0, false);
        put(map, 0, h + 2, 0, false);
    }

    private static void genBroadleaf(Map<Long, GenVoxel> map, int size, Random rng) {
        int h = Math.max(6, size);
        double leanX = (rng.nextDouble() - 0.5) * 2.2;
        double leanZ = (rng.nextDouble() - 0.5) * 2.2;
        int trunkTop = (int) Math.round(h * 0.65);

        // Gently curved trunk + root flares
        for (int y = -1; y <= trunkTop; y++) {
            double t = Math.max(0.0, (double) y / Math.max(1, trunkTop));
            int cx = (int) Math.round(leanX * t * t);
            int cz = (int) Math.round(leanZ * t * t);
            double r = (y <= 1) ? Math.max(1.0, h * 0.12) : Math.max(0.55, (1.0 - t * 0.5) * (h >= 12 ? 1.35 : 0.8));
            fillDisk(map, cx, y, cz, r, true, rng);
        }

        // Main limbs + multi-lobe airy canopy clusters
        int branches = 4 + rng.nextInt(3);
        int topX = (int) Math.round(leanX);
        int topZ = (int) Math.round(leanZ);
        double crownR = Math.max(2.2, h * 0.28);
        fillCanopyBlob(map, topX, h - 1, topZ, crownR * 1.15, crownR * 0.78, rng);

        for (int b = 0; b < branches; b++) {
            double ang = (Math.PI * 2.0 * b) / branches + (rng.nextDouble() - 0.5) * 0.55;
            double bLen = Math.max(2.5, h * (0.30 + rng.nextDouble() * 0.22));
            int startY = (int) Math.round(trunkTop * (0.65 + rng.nextDouble() * 0.30));
            int endX = topX + (int) Math.round(Math.cos(ang) * bLen);
            int endZ = topZ + (int) Math.round(Math.sin(ang) * bLen);
            int endY = Math.min(h + 1, startY + Math.max(2, (int) Math.round(bLen * 0.65)));
            drawBranch(map, topX, startY, topZ, endX, endY, endZ, h >= 14 ? 0.85 : 0.55);
            fillCanopyBlob(map, endX, endY + 1, endZ, crownR * (0.75 + rng.nextDouble() * 0.35),
                    crownR * 0.62, rng);
        }
    }

    private static void genBanyan(Map<Long, GenVoxel> map, int size, Random rng) {
        int h = Math.max(7, size);
        int trunkH = (int) Math.round(h * 0.58);

        // Buttressed root arches
        for (int rIdx = 0; rIdx < 5; rIdx++) {
            double ang = (Math.PI * 2.0 * rIdx) / 5.0 + rng.nextDouble() * 0.35;
            double rootSpan = Math.max(2.2, h * 0.28);
            int rx = (int) Math.round(Math.cos(ang) * rootSpan);
            int rz = (int) Math.round(Math.sin(ang) * rootSpan);
            drawBranch(map, rx, -1, rz, 0, Math.max(2, trunkH / 2), 0, 0.85);
        }

        // Twisting central trunk
        for (int y = 0; y <= trunkH; y++) {
            double t = (double) y / Math.max(1, trunkH);
            int cx = (int) Math.round(Math.sin(t * Math.PI) * 1.2);
            int cz = (int) Math.round(Math.cos(t * Math.PI) * 0.8 - 0.8);
            fillDisk(map, cx, y, cz, Math.max(0.85, (1.0 - t * 0.35) * (h * 0.14)), true, rng);
        }

        // Wide spreading boughs + hanging foliage drapes
        int boughs = 6;
        double span = Math.max(3.5, h * 0.48);
        for (int b = 0; b < boughs; b++) {
            double ang = (Math.PI * 2.0 * b) / boughs + (rng.nextDouble() - 0.5) * 0.4;
            int ex = (int) Math.round(Math.cos(ang) * span);
            int ez = (int) Math.round(Math.sin(ang) * span);
            int ey = trunkH + 1 + rng.nextInt(Math.max(2, h / 4));
            drawBranch(map, 0, trunkH - 1, 0, ex, ey, ez, 0.72);
            double cr = Math.max(2.0, h * 0.25);
            fillCanopyBlob(map, ex, ey + 1, ez, cr, cr * 0.55, rng);

            // Hanging aerial tendrils
            int drops = 2 + rng.nextInt(3);
            for (int d = 0; d < drops; d++) {
                int vx = ex + rng.nextInt(3) - 1;
                int vz = ez + rng.nextInt(3) - 1;
                int dropLen = 2 + rng.nextInt(Math.max(2, h / 3));
                for (int k = 0; k < dropLen; k++) {
                    put(map, vx, ey - k, vz, false);
                }
            }
        }
        fillCanopyBlob(map, 0, trunkH + 3, 0, span * 0.55, Math.max(2.0, h * 0.22), rng);
    }

    private static void genBoulder(Map<Long, GenVoxel> map, int size, Random rng) {
        double rx = Math.max(2.0, size * 0.55);
        double ry = Math.max(1.8, size * 0.42);
        double rz = Math.max(2.0, size * 0.52);

        // 3 overlapping organic noise-warped lobes
        double[][] lobes = new double[3][6];
        lobes[0] = new double[]{0, ry * 0.45, 0, rx, ry, rz};
        for (int i = 1; i < 3; i++) {
            double ang = rng.nextDouble() * Math.PI * 2.0;
            lobes[i] = new double[]{
                    Math.cos(ang) * rx * 0.42,
                    ry * (0.28 + rng.nextDouble() * 0.35),
                    Math.sin(ang) * rz * 0.42,
                    rx * (0.55 + rng.nextDouble() * 0.3),
                    ry * (0.55 + rng.nextDouble() * 0.3),
                    rz * (0.55 + rng.nextDouble() * 0.3)
            };
        }

        int bx = (int) Math.ceil(rx * 1.5);
        int by = (int) Math.ceil(ry * 1.6);
        int bz = (int) Math.ceil(rz * 1.5);
        double p1 = rng.nextDouble() * 10.0, p2 = rng.nextDouble() * 10.0;

        for (int y = -1; y <= by; y++) {
            for (int z = -bz; z <= bz; z++) {
                for (int x = -bx; x <= bx; x++) {
                    boolean inside = false;
                    double warp = 0.16 * Math.sin(x * 0.7 + p1) * Math.cos(z * 0.7 + p2)
                            + 0.12 * Math.sin((x + y - z) * 0.55);
                    for (double[] l : lobes) {
                        double nx = (x - l[0]) / l[3];
                        double ny = (y - l[1]) / l[4];
                        double nz = (z - l[2]) / l[5];
                        if (nx * nx + ny * ny + nz * nz <= 1.0 + warp) {
                            inside = true;
                            break;
                        }
                    }
                    if (inside) {
                        // Use isTrunk=true for core rock and isTrunk=false for mossy/accent top cap
                        boolean cap = y >= by * 0.62 && rng.nextDouble() < 0.35;
                        put(map, x, y, z, !cap);
                    }
                }
            }
        }
    }

    private static void fillDisk(Map<Long, GenVoxel> map, int cx, int y, int cz, double r, boolean trunk, Random rng) {
        int ir = (int) Math.ceil(r);
        for (int x = -ir; x <= ir; x++) {
            for (int z = -ir; z <= ir; z++) {
                if (Math.hypot(x, z) <= r + rng.nextDouble() * 0.15) {
                    put(map, cx + x, y, cz + z, trunk);
                }
            }
        }
    }

    private static void drawBranch(Map<Long, GenVoxel> map, int x0, int y0, int z0,
                                   int x1, int y1, int z1, double radius) {
        int steps = Math.max(4, (int) Math.ceil(Math.sqrt((x1 - x0) * (x1 - x0) + (y1 - y0) * (y1 - y0) + (z1 - z0) * (z1 - z0)) * 2.0));
        int ir = (int) Math.floor(radius);
        for (int i = 0; i <= steps; i++) {
            double t = (double) i / steps;
            int bx = (int) Math.round(x0 + (x1 - x0) * t);
            int by = (int) Math.round(y0 + (y1 - y0) * t);
            int bz = (int) Math.round(z0 + (z1 - z0) * t);
            for (int dx = -ir; dx <= ir; dx++) {
                for (int dy = -ir; dy <= ir; dy++) {
                    for (int dz = -ir; dz <= ir; dz++) {
                        if (dx * dx + dy * dy + dz * dz <= radius * radius + 0.15) {
                            put(map, bx + dx, by + dy, bz + dz, true);
                        }
                    }
                }
            }
        }
    }

    private static void fillCanopyBlob(Map<Long, GenVoxel> map, int cx, int cy, int cz,
                                       double rx, double ry, Random rng) {
        int irx = (int) Math.ceil(rx + 0.5);
        int iry = (int) Math.ceil(ry + 0.5);
        for (int dy = -iry; dy <= iry; dy++) {
            for (int dz = -irx; dz <= irx; dz++) {
                for (int dx = -irx; dx <= irx; dx++) {
                    double d = (dx * dx) / (rx * rx) + (dy * dy) / (ry * ry) + (dz * dz) / (rx * rx);
                    if (d <= 1.0 + (rng.nextDouble() - 0.45) * 0.28) {
                        // Slightly airy outer shell
                        if (d > 0.78 && rng.nextDouble() < 0.22) continue;
                        put(map, cx + dx, cy + dy, cz + dz, false);
                    }
                }
            }
        }
    }
}
