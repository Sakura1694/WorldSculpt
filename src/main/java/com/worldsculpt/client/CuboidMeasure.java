package com.worldsculpt.client;

import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Distances use the two block centers. Dimensions include both end blocks. */
public record CuboidMeasure(BlockPos a, BlockPos b) {
    public int dx() { return b.getX() - a.getX(); }
    public int dy() { return b.getY() - a.getY(); }
    public int dz() { return b.getZ() - a.getZ(); }
    public int width() { return Math.abs(dx()) + 1; }
    public int height() { return Math.abs(dy()) + 1; }
    public int depth() { return Math.abs(dz()) + 1; }
    public long area() { return (long)width() * depth(); }
    public long volume() { return area() * height(); }
    public double horizontal() { return Math.hypot(dx(), dz()); }
    public double distance() { return Math.hypot(horizontal(), dy()); }
    public Vec3 center() { return Vec3.atCenterOf(a).lerp(Vec3.atCenterOf(b), .5); }

    public List<Vec3> edgeCenters() {
        Vec3 c = center();
        List<Vec3> out = new ArrayList<>(12);
        for (int i = -1; i <= 1; i += 2) {
            for (int j = -1; j <= 1; j += 2) {
                out.add(c.add(0, i * height() * .5, j * depth() * .5));
                out.add(c.add(i * width() * .5, 0, j * depth() * .5));
                out.add(c.add(i * width() * .5, j * height() * .5, 0));
            }
        }
        return out;
    }

    private static String parity(int size) { return size % 2 == 0 ? "缝" : "心"; }
    public List<String> details(String title) {
        Vec3 c = center();
        return List.of(title + "  §f" + width() + "×" + height() + "×" + depth()
                        + "  §7底面 §f" + area() + "  §7体积 §f" + volume(),
                String.format(Locale.ROOT, "§b直线 §f%.2f  §b水平 §f%.2f  §7ΔXYZ §f%+d / %+d / %+d",
                        distance(), horizontal(), dx(), dy(), dz()),
                String.format(Locale.ROOT, "§6中心 §f%.1f  %.1f  %.1f  §7X%s Y%s Z%s",
                        c.x,c.y,c.z,parity(width()),parity(height()),parity(depth())));
    }
}
