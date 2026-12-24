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
        net.minecraft.SharedConstants.tryDetectVersion();
        net.minecraft.server.Bootstrap.bootStrap();
        testHumanizePocketPagesErrors();
        testSplineGeneration();
        testNatureGeneration();
        testSeamSymmetryAndClassifiers();
        System.out.println("ALL WorldSculpt v2.1.0 UNIT TESTS PASSED (4/4)!");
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

    private static void testSeamSymmetryAndClassifiers() {
        com.worldsculpt.common.BuilderCapabilities caps = new com.worldsculpt.common.BuilderCapabilities();
        caps.symmetryEnabled = true;
        caps.symmetryOrigin = new BlockPos(0, 64, 0);
        caps.symmetryHalfOffset = true;

        // X-mirror across seam x=0: block at (0, 64, 0) mirrors to (-1, 64, 0)
        caps.symmetryMode = 0;
        List<com.worldsculpt.common.BuilderCapabilities.SymmetryTarget> xMir = caps.computeSymmetryTargets(new BlockPos(0, 64, 0));
        assertTrue(xMir.size() == 1 && xMir.get(0).pos().equals(new BlockPos(-1, 64, 0)),
                "Even-width X seam mirror expected (-1,64,0), got " + xMir);

        // 4-fold Y rotation around seam (0,64,0): block at (0,64,0) produces 3 companions forming 2x2 square
        caps.symmetryMode = 4;
        caps.rotSymCount = 4;
        caps.rotSymAxisPreset = 0;
        List<com.worldsculpt.common.BuilderCapabilities.SymmetryTarget> rot4 = caps.computeSymmetryTargets(new BlockPos(0, 64, 0));
        assertTrue(rot4.size() == 3, "Even-width 4-fold seam rotation expected 3 companions, got " + rot4);
        assertTrue(rot4.stream().anyMatch(t -> t.pos().equals(new BlockPos(-1, 64, 0)))
                && rot4.stream().anyMatch(t -> t.pos().equals(new BlockPos(-1, 64, -1)))
                && rot4.stream().anyMatch(t -> t.pos().equals(new BlockPos(0, 64, -1))),
                "Even-width 4-fold seam rotation positions mismatch: " + rot4);

        // NBT roundtrip of new v2.1.0 capability flags
        caps.fluidInteract = true;
        caps.bulldozerSameBlockOnly = true;
        com.worldsculpt.common.BuilderCapabilities copy = new com.worldsculpt.common.BuilderCapabilities();
        copy.readFromTag(caps.toTag());
        assertTrue(copy.symmetryHalfOffset && copy.fluidInteract && copy.bulldozerSameBlockOnly,
                "BuilderCapabilities v2.1.0 NBT roundtrip failed");

        // Natural surface vs building block classification
        assertTrue(ServerSculptEngine.isNaturalSurfaceBlock(net.minecraft.world.level.block.Blocks.SNOW.defaultBlockState()),
                "SnowLayerBlock must be natural surface");
        assertTrue(!ServerSculptEngine.isNaturalSurfaceBlock(net.minecraft.world.level.block.Blocks.TORCH.defaultBlockState()),
                "Torch must NOT be natural surface (preserved by default)");
        assertTrue(ServerSculptEngine.isNaturalTerrainBlock(net.minecraft.world.level.block.Blocks.SNOW.defaultBlockState())
                && ServerSculptEngine.isNaturalTerrainBlock(net.minecraft.world.level.block.Blocks.GRAVEL.defaultBlockState())
                && !ServerSculptEngine.isNaturalTerrainBlock(net.minecraft.world.level.block.Blocks.OAK_PLANKS.defaultBlockState()),
                "Terrain block classifier mismatch");
        System.out.println("[PASS] v2.1.0 Seam Symmetry (X-mirror + 4-fold 2x2) & Terrain/Surface Classifiers");
    }

    private static void assertTrue(boolean cond, String msg) {
        if (!cond) throw new AssertionError(msg);
    }
}
