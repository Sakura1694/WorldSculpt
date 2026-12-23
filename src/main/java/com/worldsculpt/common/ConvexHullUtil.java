package com.worldsculpt.common;

import net.minecraft.core.BlockPos;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Shared exact 3D Convex Hull plane, face, and edge extractor used identically on:
 * - Server (SculptRegion containment)
 * - Client (WorldPreviewRenderer crisp 3D hull wireframe + translucent faces)
 */
public final class ConvexHullUtil {
    public record HullFace(BlockPos a, BlockPos b, BlockPos c, double nx, double ny, double nz, double d) {}
    public record HullEdge(BlockPos a, BlockPos b) {}

    public static final class HullData {
        public final List<double[]> planes = new ArrayList<>();
        public final List<HullFace> faces = new ArrayList<>();
        public final List<HullEdge> edges = new ArrayList<>();
    }

    private ConvexHullUtil() {}

    public static HullData compute(List<BlockPos> vertices) {
        HullData data = new HullData();
        if (vertices == null || vertices.size() < 2) return data;

        int n = Math.min(vertices.size(), 48);
        if (n == 2) {
            data.edges.add(new HullEdge(vertices.get(0), vertices.get(1)));
            return data;
        }
        if (n == 3) {
            BlockPos a = vertices.get(0), b = vertices.get(1), c = vertices.get(2);
            data.edges.add(new HullEdge(a, b));
            data.edges.add(new HullEdge(b, c));
            data.edges.add(new HullEdge(c, a));
            data.faces.add(new HullFace(a, b, c, 0, 1, 0, 0));
            return data;
        }

        double cx = 0, cy = 0, cz = 0;
        for (int i = 0; i < n; i++) {
            BlockPos v = vertices.get(i);
            cx += v.getX(); cy += v.getY(); cz += v.getZ();
        }
        cx /= n; cy /= n; cz /= n;

        // Collect unique supporting planes first
        List<double[]> uniquePlanes = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            BlockPos a = vertices.get(i);
            for (int j = i + 1; j < n; j++) {
                BlockPos b = vertices.get(j);
                double abx = b.getX() - a.getX();
                double aby = b.getY() - a.getY();
                double abz = b.getZ() - a.getZ();
                for (int k = j + 1; k < n; k++) {
                    BlockPos c = vertices.get(k);
                    double acx = c.getX() - a.getX();
                    double acy = c.getY() - a.getY();
                    double acz = c.getZ() - a.getZ();

                    double nx = aby * acz - abz * acy;
                    double ny = abz * acx - abx * acz;
                    double nz = abx * acy - aby * acx;
                    double len = Math.sqrt(nx * nx + ny * ny + nz * nz);
                    if (len < 1e-6) continue;
                    nx /= len; ny /= len; nz /= len;
                    double d = nx * a.getX() + ny * a.getY() + nz * a.getZ();

                    if (nx * cx + ny * cy + nz * cz > d + 1e-6) {
                        nx = -nx; ny = -ny; nz = -nz; d = -d;
                    }

                    boolean allInside = true;
                    for (int m = 0; m < n; m++) {
                        BlockPos v = vertices.get(m);
                        if (nx * v.getX() + ny * v.getY() + nz * v.getZ() > d + 1e-4) {
                            allInside = false;
                            break;
                        }
                    }
                    if (!allInside) continue;

                    boolean dup = false;
                    for (double[] existing : uniquePlanes) {
                        if (existing[0] * nx + existing[1] * ny + existing[2] * nz > 0.9995
                                && Math.abs(existing[3] - d) < 1e-2) {
                            dup = true;
                            break;
                        }
                    }
                    if (!dup) {
                        uniquePlanes.add(new double[]{nx, ny, nz, d});
                    }
                }
            }
        }

        if (uniquePlanes.isEmpty()) {
            // Coplanar / degenerate fallback: connect sequential perimeter
            for (int i = 0; i < n; i++) {
                data.edges.add(new HullEdge(vertices.get(i), vertices.get((i + 1) % n)));
            }
            return data;
        }

        data.planes.addAll(uniquePlanes);
        Set<Long> edgeKeys = new LinkedHashSet<>();

        // For each supporting plane, gather all coplanar hull vertices, sort them angularly in 2D plane, and build fan faces + perimeter edges!
        for (double[] pl : uniquePlanes) {
            double nx = pl[0], ny = pl[1], nz = pl[2], d = pl[3];
            List<BlockPos> onPlane = new ArrayList<>();
            for (int i = 0; i < n; i++) {
                BlockPos v = vertices.get(i);
                if (Math.abs(nx * v.getX() + ny * v.getY() + nz * v.getZ() - d) < 1e-2) {
                    onPlane.add(v);
                }
            }
            if (onPlane.size() < 3) continue;

            // Compute face centroid and orthonormal basis (u, v) in plane
            double fcx = 0, fcy = 0, fcz = 0;
            for (BlockPos p : onPlane) {
                fcx += p.getX(); fcy += p.getY(); fcz += p.getZ();
            }
            fcx /= onPlane.size(); fcy /= onPlane.size(); fcz /= onPlane.size();

            // Pick a vector not parallel to normal
            double ax = Math.abs(nx) < 0.8 ? 1.0 : 0.0;
            double ay = Math.abs(nx) < 0.8 ? 0.0 : 1.0;
            double az = 0.0;
            // u = normalize(n x a)
            double ux = ny * az - nz * ay;
            double uy = nz * ax - nx * az;
            double uz = nx * ay - ny * ax;
            double uLen = Math.sqrt(ux * ux + uy * uy + uz * uz);
            ux /= uLen; uy /= uLen; uz /= uLen;
            // v = n x u
            double vx = ny * uz - nz * uy;
            double vy = nz * ux - nx * uz;
            double vz = nx * uy - ny * ux;

            final double fux = ux, fuy = uy, fuz = uz;
            final double fvx = vx, fvy = vy, fvz = vz;
            final double rcx = fcx, rcy = fcy, rcz = fcz;

            onPlane.sort((p1, p2) -> {
                double a1 = Math.atan2(
                        (p1.getX() - rcx) * fvx + (p1.getY() - rcy) * fvy + (p1.getZ() - rcz) * fvz,
                        (p1.getX() - rcx) * fux + (p1.getY() - rcy) * fuy + (p1.getZ() - rcz) * fuz);
                double a2 = Math.atan2(
                        (p2.getX() - rcx) * fvx + (p2.getY() - rcy) * fvy + (p2.getZ() - rcz) * fvz,
                        (p2.getX() - rcx) * fux + (p2.getY() - rcy) * fuy + (p2.getZ() - rcz) * fuz);
                return Double.compare(a1, a2);
            });

            // Filter to 2D convex perimeter of coplanar points
            List<BlockPos> poly = onPlane;
            int m = poly.size();
            for (int i = 0; i < m; i++) {
                BlockPos pA = poly.get(i);
                BlockPos pB = poly.get((i + 1) % m);
                int idxA = vertices.indexOf(pA);
                int idxB = vertices.indexOf(pB);
                long key = idxA < idxB ? (((long) idxA << 32) | (idxB & 0xFFFFFFFFL)) : (((long) idxB << 32) | (idxA & 0xFFFFFFFFL));
                if (edgeKeys.add(key)) {
                    data.edges.add(new HullEdge(pA, pB));
                }
            }
            BlockPos anchor = poly.get(0);
            for (int i = 1; i + 1 < m; i++) {
                data.faces.add(new HullFace(anchor, poly.get(i), poly.get(i + 1), nx, ny, nz, d));
            }
        }
        return data;
    }
}
