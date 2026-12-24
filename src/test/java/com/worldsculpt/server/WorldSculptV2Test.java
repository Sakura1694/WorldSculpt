package com.worldsculpt.server;

import com.worldsculpt.common.NatureGenUtil;
import com.worldsculpt.common.SplineUtil;
import net.minecraft.core.BlockPos;

import java.util.List;

/**
 * Automated verification tests for WorldSculpt v2.0.0 core engines:
 * 1) PocketPages humanized Chinese error translation (page/row/col mapping)
 * 2) Multi-point Catmull-Rom Spline (Road / Bridge-Wall / Clipboard Section Sweep)
 * 3) Procedural Nature Trees & Boulders determinism and geometry validity
 */
public final class WorldSculptV2Test {
    public static void main(String[] args) {
        testHumanizePocketPagesErrors();
        testSplineGeneration();
        testNatureGeneration();
        System.out.println("ALL WorldSculpt v2.0.0 UNIT TESTS PASSED (3/3)!");
    }

    private static void testHumanizePocketPagesErrors() {
        String msg1 = PocketPagesAdapter.describeThrowable(new IllegalStateException("Unreadable saved stack 5/9"));
        assertTrue(msg1.contains("第 6 页") && msg1.contains("第 1 行第 1 格"),
                "Expected 1-based page 6 row 1 col 1 in: " + msg1);

        String msg2 = PocketPagesAdapter.describeThrowable(new IllegalStateException("Unreadable saved stack 0/19"));
        assertTrue(msg2.contains("第 1 页") && msg2.contains("第 2 行第 2 格"),
                "Expected 1-based page 1 row 2 col 2 in: " + msg2);

        String msg3 = PocketPagesAdapter.describeThrowable(new IllegalStateException("Invalid page data"));
        assertTrue(msg3.contains("分页存档数据异常"), "Expected humanized page data error in: " + msg3);

        System.out.println("[PASS] PocketPages humanized error translation: " + msg1);
    }

    private static void testSplineGeneration() {
        List<BlockPos> pts = List.of(
                new BlockPos(0, 64, 0),
                new BlockPos(10, 66, 4),
                new BlockPos(20, 64, -4),
                new BlockPos(30, 68, 2)
        );
        List<BlockPos> road = SplineUtil.generatePathBlocks(
                pts, SplineUtil.MODE_ROAD, 5, 1, false, true, (x, z) -> 64, 100_000);
        assertTrue(road.size() >= 100, "Road spline should generate >= 100 blocks, got " + road.size());

        List<BlockPos> tunnel = SplineUtil.generatePathBlocks(
                pts, SplineUtil.MODE_BRIDGE_WALL, 5, 4, true, false, null, 100_000);
        assertTrue(tunnel.size() >= 200, "Hollow bridge/tunnel spline should generate >= 200 blocks, got " + tunnel.size());

        List<SplineUtil.SweepVoxel> sweep = SplineUtil.generateSweep(
                pts, 3, 4, 2, (x, y, z) -> (x == 0 || x == 2 || y == 3), 100_000);
        assertTrue(sweep.size() >= 100, "Section sweep should generate >= 100 voxels, got " + sweep.size());
        System.out.println("[PASS] SplineUtil: road=" + road.size() + ", tunnel=" + tunnel.size() + ", sweep=" + sweep.size());
    }

    private static void testNatureGeneration() {
        for (int type = 0; type <= 3; type++) {
            List<NatureGenUtil.GenVoxel> a = NatureGenUtil.generate(type, 12, 2026L);
            List<NatureGenUtil.GenVoxel> b = NatureGenUtil.generate(type, 12, 2026L);
            assertTrue(!a.isEmpty(), "Nature type " + type + " should not be empty");
            assertTrue(a.size() == b.size(), "Nature type " + type + " must be deterministic for same seed");
            long trunks = a.stream().filter(NatureGenUtil.GenVoxel::isTrunk).count();
            long leaves = a.stream().filter(v -> !v.isTrunk()).count();
            assertTrue(trunks > 0, "Nature type " + type + " must have trunk/stone blocks");
            if (type != NatureGenUtil.TYPE_BOULDER) {
                assertTrue(leaves > 0, "Tree type " + type + " must have leaf blocks");
            }
            System.out.println("[PASS] NatureGenUtil type=" + type + ": total=" + a.size()
                    + " (trunk=" + trunks + ", leaves=" + leaves + ")");
        }
    }

    private static void assertTrue(boolean cond, String msg) {
        if (!cond) throw new AssertionError(msg);
    }
}
