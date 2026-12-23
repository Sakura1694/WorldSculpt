package com.worldsculpt.common;

import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Unified parametric 3D Geometry & Curve specification + deterministic voxel generator.
 * Used identically on client (real-textured 3D preview) and server (WorldEdit commit).
 */
public final class GeometryParams {
    public static final int SHAPE_NGON_FRUSTUM = 0; // Unified 3D N-gon / Circle / Ellipse: prism, pyramid, cone, sloped frustum, curved roof/dome
    public static final int SHAPE_SPHERE_DOME  = 1; // Sphere / Ellipsoid / Upper Dome / Lower Bowl
    public static final int SHAPE_LINE_CURVE   = 2; // Line / Bezier Arch / Hanging Catenary / Polyline
    public static final int SHAPE_TORUS        = 3; // 3D Torus / Ring / Donut (horizontal Y or vertical X/Z)

    public static final int SLOPE_LINEAR  = 0; // Straight pyramid / frustum slope
    public static final int SLOPE_CONCAVE = 1; // Concave Chinese roof / flared spire
    public static final int SLOPE_CONVEX  = 2; // Convex dome / rounded pagoda

    public static final int CURVE_LINE     = 0;
    public static final int CURVE_BEZIER   = 1;
    public static final int CURVE_CATENARY = 2;

    public static final int MAX_VOXELS = 250_000;

    public int shapeType = SHAPE_NGON_FRUSTUM;

    // N-gon / Circle / Frustum / Pyramid / Cone
    public int sides = 4;               // 0 = Circle/Ellipse, 3..32 = Regular N-gon (4=square pyramid/prism, 6=hex, 8=oct...)
    public int bottomRadiusX = 8;       // 1..64
    public int bottomRadiusZ = 8;       // 1..64 (for ellipse; usually == bottomRadiusX)
    public int topRadiusX = 0;          // 0..64 (0 = pyramid/cone, ==bottom = prism/cylinder, 0<top<bot = frustum/sloped cone)
    public int topRadiusZ = 0;          // 0..64
    public int height = 10;             // 1..96
    public int slopeMode = SLOPE_LINEAR;
    public int rotationDeg = 0;         // 0..359 axial rotation (e.g. 45 deg aligns square edges with X/Z)
    public int axis = 0;                // 0 = Y (vertical), 1 = X, 2 = Z
    public boolean hollow = true;
    public int wallThickness = 1;       // 1..8
    public boolean capBottom = false;
    public boolean capTop = false;

    // Sphere / Dome
    public int domeMode = 0;            // 0 = Full Sphere/Ellipsoid, 1 = Upper Dome, 2 = Lower Bowl

    // Curve / Line (start -> end relative or world)
    public int curveType = CURVE_BEZIER;
    public int curveArchHeight = 6;     // positive = upward arch (Bezier), or sag depth (Catenary)
    public int curveThickness = 1;      // 1..5 radius/width
    public boolean terrainHug = false;  // road mode (server snaps Y to surface)

    // Torus / Ring
    public int torusMajorRadius = 10;   // 2..64 distance from center to tube center
    public int torusMinorRadius = 3;    // 1..20 radius of tube cross-section

    public BlockPos origin = BlockPos.ZERO;
    public BlockPos endPos = BlockPos.ZERO; // for Line/Curve

    public CompoundTag toTag() {
        CompoundTag t = new CompoundTag();
        t.putInt("shapeType", shapeType);
        t.putInt("sides", sides);
        t.putInt("bRx", bottomRadiusX);
        t.putInt("bRz", bottomRadiusZ);
        t.putInt("tRx", topRadiusX);
        t.putInt("tRz", topRadiusZ);
        t.putInt("h", height);
        t.putInt("slopeMode", slopeMode);
        t.putInt("rotDeg", rotationDeg);
        t.putInt("axis", axis);
        t.putBoolean("hollow", hollow);
        t.putInt("thick", wallThickness);
        t.putBoolean("capBot", capBottom);
        t.putBoolean("capTop", capTop);
        t.putInt("domeMode", domeMode);
        t.putInt("curveType", curveType);
        t.putInt("archH", curveArchHeight);
        t.putInt("cThick", curveThickness);
        t.putBoolean("hug", terrainHug);
        t.putInt("torMaj", torusMajorRadius);
        t.putInt("torMin", torusMinorRadius);
        t.putLong("origin", origin.asLong());
        t.putLong("endPos", endPos.asLong());
        return t;
    }

    public static GeometryParams fromTag(CompoundTag t) {
        GeometryParams p = new GeometryParams();
        if (t == null) return p;
        p.shapeType = clamp(t.getInt("shapeType"), 0, 3);
        p.sides = t.getInt("sides");
        p.bottomRadiusX = clamp(t.getInt("bRx"), 1, 64);
        p.bottomRadiusZ = clamp(t.getInt("bRz"), 1, 64);
        p.topRadiusX = clamp(t.getInt("tRx"), 0, 64);
        p.topRadiusZ = clamp(t.getInt("tRz"), 0, 64);
        p.height = clamp(t.getInt("h"), 1, 96);
        p.slopeMode = clamp(t.getInt("slopeMode"), 0, 2);
        p.rotationDeg = Math.floorMod(t.getInt("rotDeg"), 360);
        p.axis = clamp(t.getInt("axis"), 0, 2);
        p.hollow = t.getBoolean("hollow");
        p.wallThickness = clamp(t.getInt("thick"), 1, 8);
        p.capBottom = t.getBoolean("capBot");
        p.capTop = t.getBoolean("capTop");
        p.domeMode = clamp(t.getInt("domeMode"), 0, 2);
        p.curveType = clamp(t.getInt("curveType"), 0, 2);
        p.curveArchHeight = clamp(t.getInt("archH"), -48, 48);
        p.curveThickness = clamp(t.getInt("cThick"), 1, 6);
        p.terrainHug = t.getBoolean("hug");
        p.torusMajorRadius = clamp(t.contains("torMaj") ? t.getInt("torMaj") : 10, 2, 64);
        p.torusMinorRadius = clamp(t.contains("torMin") ? t.getInt("torMin") : 3, 1, 20);
        p.origin = BlockPos.of(t.getLong("origin"));
        p.endPos = BlockPos.of(t.getLong("endPos"));
        return p;
    }

    private static int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    /**
     * Generates all voxel positions in world coordinates for this geometry.
     */
    public List<BlockPos> generate(int maxVoxels) {
        int limit = Math.min(MAX_VOXELS, Math.max(100, maxVoxels));
        return switch (shapeType) {
            case SHAPE_SPHERE_DOME -> generateSphereDome(limit);
            case SHAPE_LINE_CURVE -> generateCurve(limit);
            case SHAPE_TORUS -> generateTorus(limit);
            default -> generateNgonFrustum(limit);
        };
    }

    private List<BlockPos> generateNgonFrustum(int limit) {
        List<BlockPos> out = new ArrayList<>();
        int maxR = Math.max(Math.max(bottomRadiusX, bottomRadiusZ), Math.max(topRadiusX, topRadiusZ)) + 1;
        int h = Math.max(1, height);
        double rotRad = Math.toRadians(rotationDeg);
        double cosR = Math.cos(-rotRad);
        double sinR = Math.sin(-rotRad);

        // Precompute radius profile along layer y = 0..h-1
        double[] rxLayer = new double[h];
        double[] rzLayer = new double[h];
        for (int y = 0; y < h; y++) {
            double t = (h == 1) ? 0.0 : (double) y / (double) (h - 1);
            double ease = switch (slopeMode) {
                case SLOPE_CONCAVE -> Math.pow(t, 0.58);       // fast inward taper -> graceful concave Chinese roof
                case SLOPE_CONVEX  -> 1.0 - Math.sqrt(Math.max(0.0, 1.0 - t * t)); // convex dome/bell profile
                default -> t;                                  // linear pyramid / frustum / cone
            };
            rxLayer[y] = bottomRadiusX + (topRadiusX - bottomRadiusX) * ease;
            rzLayer[y] = bottomRadiusZ + (topRadiusZ - bottomRadiusZ) * ease;
        }

        // For solid or hollow walls: evaluate inside test per voxel; for hollow also check inner shell or 6-neighbor boundary
        for (int y = 0; y < h; y++) {
            double rx = rxLayer[y];
            double rz = rzLayer[y];
            int bound = (int) Math.ceil(Math.max(rx, rz)) + 1;
            if (bound > maxR) bound = maxR;

            boolean isCapLayer = (y == 0 && capBottom) || (y == h - 1 && capTop);

            for (int u = -bound; u <= bound; u++) {
                for (int v = -bound; v <= bound; v++) {
                    if (!isInside2D(u, v, rx, rz, sides, cosR, sinR)) continue;

                    if (hollow && !isCapLayer) {
                        double innerRx = rx - wallThickness;
                        double innerRz = rz - wallThickness;
                        boolean strictlyInsideHorizontal = innerRx > 0.25 && innerRz > 0.25
                                && isInside2D(u, v, innerRx, innerRz, sides, cosR, sinR);
                        if (strictlyInsideHorizontal) {
                            // Also keep sloped surface watertight across Y layers (if layer above/below shrinks past this voxel, keep it!)
                            boolean coveredAbove = (y == h - 1) || isInside2D(u, v, rxLayer[y + 1] - wallThickness * 0.6, rzLayer[y + 1] - wallThickness * 0.6, sides, cosR, sinR);
                            boolean coveredBelow = (y == 0) || isInside2D(u, v, rxLayer[y - 1] - wallThickness * 0.6, rzLayer[y - 1] - wallThickness * 0.6, sides, cosR, sinR);
                            if (coveredAbove && coveredBelow) {
                                continue;
                            }
                        }
                    }

                    out.add(toWorldAxis(origin, u, y, v, axis));
                    if (out.size() >= limit) return out;
                }
            }
        }
        return out;
    }

    /**
     * Tests whether local 2D point (u, v) lies inside either an ellipse (sides < 3)
     * or a regular N-gon inscribed in ellipse (rx, rz) rotated by (cosR, sinR).
     */
    private static boolean isInside2D(double u, double v, double rx, double rz, int sides, double cosR, double sinR) {
        if (rx <= 0.001 && rz <= 0.001) {
            return Math.abs(u) <= 0.5 && Math.abs(v) <= 0.5;
        }
        double effRx = Math.max(0.45, rx + 0.35);
        double effRz = Math.max(0.45, rz + 0.35);

        // Rotate point into shape local frame
        double lu = u * cosR - v * sinR;
        double lv = u * sinR + v * cosR;

        // Normalize into unit circle space
        double nx = lu / effRx;
        double nz = lv / effRz;
        double r = Math.hypot(nx, nz);

        if (sides < 3) {
            // Circle / Ellipse
            return r <= 1.0;
        }

        // Regular N-gon exact polar boundary:
        // Distance to edge at angle theta is cos(pi/N) / cos((theta mod 2pi/N) - pi/N)
        double sector = (Math.PI * 2.0) / sides;
        double halfSector = sector * 0.5;
        double theta = Math.atan2(nz, nx);
        if (theta < 0) theta += Math.PI * 2.0;
        // Align flat edge when sides=4 and rotDeg=0 (offset by halfSector)
        double mod = ((theta + halfSector) % sector) - halfSector;
        double maxRAtTheta = Math.cos(halfSector) / Math.max(1e-5, Math.cos(mod));
        // Scale by 1 / cos(halfSector) so radius matches apothem (flat face distance = rx, rz)
        double polyBoundary = maxRAtTheta / Math.cos(halfSector);
        return r <= polyBoundary + 1e-4;
    }

    private List<BlockPos> generateSphereDome(int limit) {
        List<BlockPos> out = new ArrayList<>();
        double rx = Math.max(0.5, bottomRadiusX + 0.35);
        double ry = Math.max(0.5, height + 0.35);
        double rz = Math.max(0.5, bottomRadiusZ + 0.35);

        int bx = (int) Math.ceil(rx);
        int by = (int) Math.ceil(ry);
        int bz = (int) Math.ceil(rz);

        int yMin = (domeMode == 1) ? 0 : -by;
        int yMax = (domeMode == 2) ? 0 : by;

        double inRx = Math.max(0.0, rx - wallThickness);
        double inRy = Math.max(0.0, ry - wallThickness);
        double inRz = Math.max(0.0, rz - wallThickness);

        for (int y = yMin; y <= yMax; y++) {
            for (int x = -bx; x <= bx; x++) {
                for (int z = -bz; z <= bz; z++) {
                    double d = (x * x) / (rx * rx) + (y * y) / (ry * ry) + (z * z) / (rz * rz);
                    if (d > 1.0) continue;

                    if (hollow && inRx > 0.25 && inRy > 0.25 && inRz > 0.25) {
                        double di = (x * x) / (inRx * inRx) + (y * y) / (inRy * inRy) + (z * z) / (inRz * inRz);
                        boolean isCap = (domeMode == 1 && y == 0 && capBottom) || (domeMode == 2 && y == 0 && capTop);
                        if (di < 1.0 && !isCap) continue;
                    }
                    out.add(origin.offset(x, y, z));
                    if (out.size() >= limit) return out;
                }
            }
        }
        return out;
    }

    private List<BlockPos> generateCurve(int limit) {
        Set<BlockPos> set = new LinkedHashSet<>();
        double x0 = origin.getX();
        double y0 = origin.getY();
        double z0 = origin.getZ();
        double x1 = endPos.getX();
        double y1 = endPos.getY();
        double z1 = endPos.getZ();

        double dist = Math.sqrt((x1 - x0) * (x1 - x0) + (y1 - y0) * (y1 - y0) + (z1 - z0) * (z1 - z0));
        int steps = Math.max(8, (int) Math.ceil(dist * 4.0) + Math.abs(curveArchHeight) * 3);
        int r = Math.max(0, curveThickness - 1);

        // Quadratic Bezier midpoint control
        double cx = (x0 + x1) * 0.5;
        double cy = (y0 + y1) * 0.5 + curveArchHeight * 2.0;
        double cz = (z0 + z1) * 0.5;

        for (int i = 0; i <= steps; i++) {
            double t = (double) i / (double) steps;
            double px, py, pz;
            if (curveType == CURVE_LINE) {
                px = x0 + (x1 - x0) * t;
                py = y0 + (y1 - y0) * t;
                pz = z0 + (z1 - z0) * t;
            } else if (curveType == CURVE_CATENARY) {
                px = x0 + (x1 - x0) * t;
                pz = z0 + (z1 - z0) * t;
                // Smooth hanging catenary-like sag: 4*t*(1-t) parabolic/cosh blend
                double sag = Math.abs(curveArchHeight) * (4.0 * t * (1.0 - t));
                py = y0 + (y1 - y0) * t - sag;
            } else {
                // Quadratic Bezier Arch
                double inv = 1.0 - t;
                px = inv * inv * x0 + 2 * inv * t * cx + t * t * x1;
                py = inv * inv * y0 + 2 * inv * t * cy + t * t * y1;
                pz = inv * inv * z0 + 2 * inv * t * cz + t * t * z1;
            }

            int bx = (int) Math.round(px);
            int by = (int) Math.round(py);
            int bz = (int) Math.round(pz);

            if (r == 0) {
                set.add(new BlockPos(bx, by, bz));
            } else {
                for (int dx = -r; dx <= r; dx++) {
                    for (int dy = -r; dy <= r; dy++) {
                        for (int dz = -r; dz <= r; dz++) {
                            if (dx * dx + dy * dy + dz * dz <= r * r + 0.5) {
                                set.add(new BlockPos(bx + dx, by + dy, bz + dz));
                                if (set.size() >= limit) return new ArrayList<>(set);
                            }
                        }
                    }
                }
            }
            if (set.size() >= limit) break;
        }
        return new ArrayList<>(set);
    }

    private List<BlockPos> generateTorus(int limit) {
        List<BlockPos> out = new ArrayList<>();
        double majorR = Math.max(1.5, torusMajorRadius);
        double minorR = Math.max(0.5, torusMinorRadius + 0.35);
        double innerMinorR = hollow ? Math.max(0.0, minorR - wallThickness) : 0.0;

        int maxUV = (int) Math.ceil(majorR + minorR) + 1;
        int maxH = (int) Math.ceil(minorR) + 1;
        double minorRSq = minorR * minorR;
        double innerMinorRSq = innerMinorR * innerMinorR;

        for (int h = -maxH; h <= maxH; h++) {
            for (int u = -maxUV; u <= maxUV; u++) {
                for (int v = -maxUV; v <= maxUV; v++) {
                    double distRadial = Math.hypot(u, v) - majorR;
                    double tubeDistSq = distRadial * distRadial + h * h;
                    if (tubeDistSq > minorRSq) continue;
                    if (hollow && innerMinorR > 0.25 && tubeDistSq < innerMinorRSq) continue;
                    out.add(toWorldAxis(origin, u, h, v, axis));
                    if (out.size() >= limit) return out;
                }
            }
        }
        return out;
    }

    private static BlockPos toWorldAxis(BlockPos base, int u, int hStep, int v, int axis) {
        return switch (axis) {
            case 1 -> base.offset(hStep, u, v); // X axis
            case 2 -> base.offset(u, v, hStep); // Z axis
            default -> base.offset(u, hStep, v); // Y axis (vertical)
        };
    }
}
