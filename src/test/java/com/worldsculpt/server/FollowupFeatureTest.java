package com.worldsculpt.server;

import com.worldsculpt.common.BlockTinker;
import com.worldsculpt.common.ChineseTooltipWrap;
import com.worldsculpt.common.ProjectionList;
import com.worldsculpt.common.SurvivalBlockTinkerPolicy;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.FenceBlock;
import net.minecraft.world.level.block.GrassBlock;
import net.minecraft.world.level.block.RotatedPillarBlock;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.SnowLayerBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.piston.PistonBaseBlock;
import net.minecraft.world.level.block.piston.PistonHeadBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.ChestType;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.block.state.properties.DoorHingeSide;
import net.minecraft.world.level.block.state.properties.Half;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.level.block.state.properties.StairsShape;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Regression suite for post-4.5.0 gameplay follow-up items:
 * 1. BlockLegalityUtil ("合法化") structural multi-block repair + cosmetic protection
 * 2. ChineseTooltipWrap CJK Kinsoku line-break rules
 * 3. BlueprintEntities owned-pet automatic ownership claim (wild mobs untouched)
 * 4. ProjectionInventory independent section budgets (4096+ chests, 8224 items, 4097 mobs, 16385 unscanned)
 * 5. SurvivalBlockTinkerPolicy zero-exploit cosmetic whitelist
 */
final class FollowupFeatureTest {
    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError("FollowupFeatureTest FAILED: " + msg);
    }

    private static void testBlockLegality() {
        Map<BlockPos, BlockState> world = new HashMap<>();
        BlockLegalityUtil.WorldGrid grid = new BlockLegalityUtil.WorldGrid() {
            @Override public BlockState get(BlockPos pos) { return world.getOrDefault(pos, Blocks.AIR.defaultBlockState()); }
            @Override public void set(BlockPos pos, BlockState state) { world.put(pos.immutable(), state); }
        };

        BlockState lowerGrass = Blocks.TALL_GRASS.defaultBlockState().setValue(BlockStateProperties.DOUBLE_BLOCK_HALF, DoubleBlockHalf.LOWER);
        BlockState upperGrass = Blocks.TALL_GRASS.defaultBlockState().setValue(BlockStateProperties.DOUBLE_BLOCK_HALF, DoubleBlockHalf.UPPER);

        // Pair A: broken LOWER+LOWER (user screenshot scenario!)
        world.put(new BlockPos(0, 1, 0), lowerGrass);
        world.put(new BlockPos(0, 2, 0), lowerGrass);
        // Pair B: broken UPPER+UPPER
        world.put(new BlockPos(2, 1, 0), upperGrass);
        world.put(new BlockPos(2, 2, 0), upperGrass);
        // Pair C: already normal LOWER+UPPER
        world.put(new BlockPos(4, 1, 0), lowerGrass);
        world.put(new BlockPos(4, 2, 0), upperGrass);
        // Single orphan half (must NOT be invented/deleted by structural repair)
        world.put(new BlockPos(6, 1, 0), lowerGrass);
        // Ambiguous 3-tall stack (must remain untouched)
        world.put(new BlockPos(8, 1, 0), lowerGrass);
        world.put(new BlockPos(8, 2, 0), lowerGrass);
        world.put(new BlockPos(8, 3, 0), lowerGrass);

        // Intentional cosmetic snowy grass & disconnected fence (must be 100% preserved)
        BlockState snowyGrass = Blocks.GRASS_BLOCK.defaultBlockState().setValue(GrassBlock.SNOWY, true);
        BlockState disconnFence = Blocks.OAK_FENCE.defaultBlockState();
        world.put(new BlockPos(0, 0, 0), snowyGrass);
        world.put(new BlockPos(10, 1, 0), disconnFence);

        // Broken door (both halves LOWER + wrong facing on upper)
        BlockState doorBot = Blocks.OAK_DOOR.defaultBlockState().setValue(DoorBlock.HALF, DoubleBlockHalf.LOWER)
                .setValue(DoorBlock.FACING, Direction.EAST).setValue(DoorBlock.HINGE, DoorHingeSide.RIGHT);
        BlockState doorBadTop = Blocks.OAK_DOOR.defaultBlockState().setValue(DoorBlock.HALF, DoubleBlockHalf.LOWER)
                .setValue(DoorBlock.FACING, Direction.NORTH).setValue(DoorBlock.HINGE, DoorHingeSide.LEFT);
        world.put(new BlockPos(12, 1, 0), doorBot);
        world.put(new BlockPos(12, 2, 0), doorBadTop);

        // Broken bed (two FOOT halves along NORTH)
        BlockState bedFoot = Blocks.RED_BED.defaultBlockState().setValue(BedBlock.FACING, Direction.NORTH).setValue(BedBlock.PART, BedPart.FOOT);
        world.put(new BlockPos(14, 1, 0), bedFoot);
        world.put(new BlockPos(14, 1, -1), bedFoot);

        // Unmatched double chest LEFT -> should become SINGLE
        world.put(new BlockPos(16, 1, 0), Blocks.CHEST.defaultBlockState().setValue(ChestBlock.TYPE, ChestType.LEFT));

        // Extended piston with missing head + orphan head
        world.put(new BlockPos(18, 1, 0), Blocks.PISTON.defaultBlockState().setValue(PistonBaseBlock.FACING, Direction.UP).setValue(PistonBaseBlock.EXTENDED, true));
        world.put(new BlockPos(20, 1, 0), Blocks.PISTON_HEAD.defaultBlockState().setValue(PistonHeadBlock.FACING, Direction.EAST));

        // Multi-segment kelp (tip in middle, plant at top)
        world.put(new BlockPos(22, 1, 0), Blocks.KELP.defaultBlockState());
        world.put(new BlockPos(22, 2, 0), Blocks.KELP_PLANT.defaultBlockState());

        List<BlockPos> all = new ArrayList<>(world.keySet());
        all.sort(Comparator.comparingInt(BlockPos::getY));

        var stats = BlockLegalityUtil.repairStructures(grid, all);
        check(stats.doublePlants() == 2, "expected 2 double-plant block repairs, got " + stats.doublePlants());
        check(world.get(new BlockPos(0, 1, 0)).equals(lowerGrass) && world.get(new BlockPos(0, 2, 0)).equals(upperGrass),
                "broken LOWER+LOWER tall grass must become LOWER+UPPER");
        check(world.get(new BlockPos(2, 1, 0)).equals(lowerGrass) && world.get(new BlockPos(2, 2, 0)).equals(upperGrass),
                "broken UPPER+UPPER tall grass must become LOWER+UPPER");
        check(world.get(new BlockPos(6, 1, 0)).equals(lowerGrass), "orphan tall grass preserved");
        check(world.get(new BlockPos(8, 2, 0)).equals(lowerGrass), "ambiguous 3-tall grass preserved");
        check(world.get(new BlockPos(0, 0, 0)).equals(snowyGrass), "intentional snowy grass preserved");
        check(world.get(new BlockPos(10, 1, 0)).equals(disconnFence), "intentional disconnected fence preserved");
        check(world.get(new BlockPos(12, 2, 0)).getValue(DoorBlock.HALF) == DoubleBlockHalf.UPPER
                && world.get(new BlockPos(12, 2, 0)).getValue(DoorBlock.FACING) == Direction.EAST, "door upper half synced");
        check(world.get(new BlockPos(14, 1, 0)).getValue(BedBlock.PART) == BedPart.FOOT
                && world.get(new BlockPos(14, 1, -1)).getValue(BedBlock.PART) == BedPart.HEAD, "bed foot/head paired");
        check(world.get(new BlockPos(16, 1, 0)).getValue(ChestBlock.TYPE) == ChestType.SINGLE, "unmatched double chest reset to SINGLE");
        check(!world.get(new BlockPos(18, 1, 0)).getValue(PistonBaseBlock.EXTENDED), "extended piston without head retracted");
        check(world.get(new BlockPos(20, 1, 0)).isAir(), "orphan piston head cleared");
        check(world.get(new BlockPos(22, 1, 0)).is(Blocks.KELP_PLANT) && world.get(new BlockPos(22, 2, 0)).is(Blocks.KELP),
                "kelp body/tip aligned");
    }

    private static void testChineseTooltipWrap() {
        String s1 = "拖动调节整个界面（面板 + 所有按钮 + 右侧物品底色）的透明度 (0% ~ 100%)。\n拉到 0% 时底色与按钮全透明，仅保留文字与细框，彻底不挡视野。";
        String s2 = "建造 · 对称、速建、测距、展示实体和色板。生存速建消耗材料。测距不限模式，转选区需创造或 OP。";

        // Synthetic width estimator: CJK = 9px, ASCII = 6px
        java.util.function.ToIntFunction<String> widthFn = str -> {
            int w = 0;
            for (int i = 0; i < str.length(); i++) {
                if (str.charAt(i) == '§' && i + 1 < str.length()) { i++; continue; }
                w += str.charAt(i) > 127 ? 9 : 6;
            }
            return w;
        };

        for (int maxW : new int[]{120, 150, 170, 200, 240}) {
            for (String sample : List.of(s1, s2)) {
                List<String> lines = ChineseTooltipWrap.wrap(sample, maxW, widthFn);
                check(!lines.isEmpty(), "wrapped lines non-empty");
                for (String ln : lines) {
                    if (ln.isEmpty()) continue;
                    char first = ln.charAt(0);
                    char last = ln.charAt(ln.length() - 1);
                    check(!ChineseTooltipWrap.isForbiddenLineStart(first),
                            "line must never start with forbidden punctuation '" + first + "' in: " + ln);
                    check(!ChineseTooltipWrap.isForbiddenLineEnd(last),
                            "line must never end with opening bracket '" + last + "' in: " + ln);
                    check(!ln.endsWith("0") || !sample.contains("0%"),
                            "must not split '0%' across lines: " + lines);
                }
            }
        }
    }

    private static void testOwnedPetClaim() {
        UUID oldOwner = UUID.randomUUID();
        UUID newOwner = UUID.randomUUID();

        CompoundTag wolf = new CompoundTag();
        wolf.putString("id", "minecraft:wolf");
        wolf.putUUID("Owner", oldOwner);
        wolf.putLong("OwnerUUIDMost", 123L);
        wolf.putLong("OwnerUUIDLeast", 456L);
        check(BlueprintEntities.included(wolf), "owned wolf should now be included in blueprint summary");
        check(BlueprintEntities.claimOwnershipForPlayer(wolf, newOwner), "owned wolf must be claimed");
        check(newOwner.equals(wolf.getUUID("Owner")), "Owner UUID must be rewritten to importing player");
        check(!wolf.contains("OwnerUUIDMost") && !wolf.contains("OwnerUUIDLeast"), "legacy OwnerUUID fields stripped");

        CompoundTag moddedPet = new CompoundTag();
        moddedPet.putString("id", "examplemod:pet_fox");
        moddedPet.putString("OwnerUUID", oldOwner.toString());
        check(BlueprintEntities.claimOwnershipForPlayer(moddedPet, newOwner), "modded pet with OwnerUUID must be claimed");
        check(newOwner.toString().equals(moddedPet.getString("OwnerUUID")), "OwnerUUID string rewritten");
        check(newOwner.equals(moddedPet.getUUID("Owner")), "Owner int-array UUID also set");

        CompoundTag wildWolf = new CompoundTag();
        wildWolf.putString("id", "minecraft:wolf");
        check(!BlueprintEntities.claimOwnershipForPlayer(wildWolf, newOwner), "wild wolf must NOT be falsely tamed");
        check(!wildWolf.contains("Owner") && !wildWolf.contains("OwnerUUID"), "wild wolf remains unowned");
    }

    private static void testProjectionInventoryBudgets() throws Exception {
        // Scenario 1: 4,096 chests (514 stocked x 16 = 8,224 diamonds) + 4,097 sheep + 5 armor stands
        SculptClipboard cb = new SculptClipboard(64, 1, 64, BlockPos.ZERO, 0, 0, 0);
        BlockState chest = Blocks.CHEST.defaultBlockState();
        int idx = 0;
        for (int z = 0; z < 64; z++) {
            for (int x = 0; x < 64; x++) {
                cb.setBlock(x, 0, z, chest);
                CompoundTag be = new CompoundTag();
                be.putString("id", "minecraft:chest");
                ListTag items = new ListTag();
                if (idx < 514) {
                    CompoundTag it = new CompoundTag();
                    it.putByte("Slot", (byte) 0);
                    it.putString("id", "minecraft:diamond");
                    it.putByte("Count", (byte) 16);
                    items.add(it);
                }
                be.put("Items", items);
                cb.putBlockEntity(x, 0, z, be);
                idx++;
            }
        }
        for (int i = 0; i < 4097; i++) {
            CompoundTag sheep = new CompoundTag();
            sheep.putString("id", "minecraft:sheep");
            cb.addEntity(new SculptClipboard.SavedEntity(1.0, 0.5, 1.0, sheep));
        }
        for (int i = 0; i < 5; i++) {
            CompoundTag stand = new CompoundTag();
            stand.putString("id", "minecraft:armor_stand");
            cb.addEntity(new SculptClipboard.SavedEntity(i + 0.5, 0.5, 0.5, stand));
        }

        ProjectionList summary = ProjectionInventory.summarize(cb);
        List<ProjectionList.Row> sec0 = summary.rows().stream().filter(r -> r.section() == 0).toList();
        List<ProjectionList.Row> sec1 = summary.rows().stream().filter(r -> r.section() == 1).toList();
        List<ProjectionList.Row> sec2 = summary.rows().stream().filter(r -> r.section() == 2).toList();
        List<ProjectionList.Row> sec3 = summary.rows().stream().filter(r -> r.section() == 3).toList();

        check(sec1.stream().anyMatch(r -> r.title().contains("minecraft:diamond") && r.title().endsWith("×8224")),
                "514 chests x 16 = 8224 diamonds must be accurately totaled without container starvation: " + sec1);
        check(sec3.stream().anyMatch(r -> r.title().contains("minecraft:sheep") && r.title().contains("×4097")),
                "4097 sheep must be preserved in Mobs tab: " + sec3);
        check(sec2.size() == 5, "all 5 armor stands must be preserved in Entities tab, got " + sec2.size());
        check(!sec0.isEmpty() && !sec0.get(0).lines().contains("空库存"),
                "non-empty chests must be prioritized ahead of empty chests");

        // Must serialize & deserialize cleanly under ProjectionList wire format v1
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        summary.write(new DataOutputStream(baos));
        ProjectionList roundTrip = ProjectionList.read(new DataInputStream(new ByteArrayInputStream(baos.toByteArray())));
        check(summary.equals(roundTrip), "ProjectionList wire v1 round-trip must succeed even with 4096 chests");

        // Scenario 2: 16,385 chests -> explicitly reports 1 unscanned container
        SculptClipboard huge = new SculptClipboard(129, 1, 128, BlockPos.ZERO, 0, 0, 0);
        int placed = 0;
        for (int z = 0; z < 128 && placed < 16385; z++) {
            for (int x = 0; x < 129 && placed < 16385; x++) {
                huge.setBlock(x, 0, z, chest);
                placed++;
            }
        }
        ProjectionList hugeSum = ProjectionInventory.summarize(huge);
        check(hugeSum.limited(), "16385 chests must set limited=true");
        check(hugeSum.rows().stream().anyMatch(r -> r.title().contains("另有 1 个容器未扫描")),
                "16385 chests must explicitly report 1 unscanned container");
    }

    private static void testSurvivalTinkerPolicy() {
        // Allowed cosmetic transitions
        BlockState stair = Blocks.OAK_STAIRS.defaultBlockState();
        check(SurvivalBlockTinkerPolicy.isTransitionAllowedInSurvival(stair, stair.setValue(StairBlock.HALF, Half.TOP)),
                "survival stair half flip allowed");
        check(SurvivalBlockTinkerPolicy.isTransitionAllowedInSurvival(stair, stair.setValue(StairBlock.SHAPE, StairsShape.INNER_LEFT)),
                "survival stair shape tweak allowed");
        check(!SurvivalBlockTinkerPolicy.isTransitionAllowedInSurvival(stair, stair.setValue(StairBlock.WATERLOGGED, true)),
                "survival stair waterlogged MUST be blocked");

        BlockState bottomSlab = Blocks.OAK_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.BOTTOM);
        BlockState topSlab = bottomSlab.setValue(SlabBlock.TYPE, SlabType.TOP);
        BlockState doubleSlab = bottomSlab.setValue(SlabBlock.TYPE, SlabType.DOUBLE);
        check(SurvivalBlockTinkerPolicy.isTransitionAllowedInSurvival(bottomSlab, topSlab),
                "survival single slab BOTTOM -> TOP allowed");
        check(!SurvivalBlockTinkerPolicy.isTransitionAllowedInSurvival(bottomSlab, doubleSlab),
                "survival single slab -> DOUBLE MUST be blocked (anti-dupe!)");
        check(!SurvivalBlockTinkerPolicy.isTransitionAllowedInSurvival(doubleSlab, bottomSlab),
                "survival DOUBLE slab -> BOTTOM MUST be blocked");
        check(SurvivalBlockTinkerPolicy.cycleSurvival(bottomSlab, "type", false).equals(topSlab),
                "cycleSurvival on BOTTOM slab must jump directly to TOP, skipping DOUBLE");
        check(SurvivalBlockTinkerPolicy.cycleSurvival(topSlab, "type", false).equals(bottomSlab),
                "cycleSurvival on TOP slab must jump directly to BOTTOM, skipping DOUBLE");

        BlockState log = Blocks.OAK_LOG.defaultBlockState().setValue(RotatedPillarBlock.AXIS, Direction.Axis.Y);
        check(SurvivalBlockTinkerPolicy.isTransitionAllowedInSurvival(log, log.setValue(RotatedPillarBlock.AXIS, Direction.Axis.X)),
                "survival log axis allowed");

        BlockState grass = Blocks.GRASS_BLOCK.defaultBlockState();
        check(SurvivalBlockTinkerPolicy.isTransitionAllowedInSurvival(grass, grass.setValue(GrassBlock.SNOWY, true)),
                "survival grass snowy allowed");

        BlockState fence = Blocks.OAK_FENCE.defaultBlockState();
        check(SurvivalBlockTinkerPolicy.survivalKeys(fence).contains(BlockTinker.LINKS),
                "survival fence @links allowed");
        check(SurvivalBlockTinkerPolicy.isTransitionAllowedInSurvival(fence, fence.setValue(FenceBlock.NORTH, true)),
                "survival fence north connection allowed");

        // Strictly blocked exploit properties
        BlockState wheat = Blocks.WHEAT.defaultBlockState();
        check(!SurvivalBlockTinkerPolicy.isTransitionAllowedInSurvival(wheat, wheat.setValue(BlockStateProperties.AGE_7, 7)),
                "survival crop age MUST be blocked");
        BlockState snow = Blocks.SNOW.defaultBlockState();
        check(!SurvivalBlockTinkerPolicy.isTransitionAllowedInSurvival(snow, snow.setValue(SnowLayerBlock.LAYERS, 8)),
                "survival snow layers MUST be blocked");
        BlockState ironDoor = Blocks.IRON_DOOR.defaultBlockState();
        check(!SurvivalBlockTinkerPolicy.isTransitionAllowedInSurvival(ironDoor, ironDoor.setValue(DoorBlock.OPEN, true)),
                "survival iron door open MUST be blocked");
        check(SurvivalBlockTinkerPolicy.isTransitionAllowedInSurvival(ironDoor, ironDoor.setValue(DoorBlock.HINGE, DoorHingeSide.RIGHT)),
                "survival door hinge is cosmetic and allowed");
        BlockState frame = Blocks.END_PORTAL_FRAME.defaultBlockState();
        check(!SurvivalBlockTinkerPolicy.isTransitionAllowedInSurvival(frame, frame.setValue(BlockStateProperties.EYE, true)),
                "survival end portal frame eye MUST be blocked");
    }

    static void run() throws Exception {
        testBlockLegality();
        testChineseTooltipWrap();
        testOwnedPetClaim();
        testProjectionInventoryBudgets();
        testSurvivalTinkerPolicy();
        System.out.println("FollowupFeatureTest PASSED: BlockLegalityUtil, ChineseTooltipWrap, OwnedPetClaim, ProjectionInventory(4096/8224/4097/16385), SurvivalBlockTinkerPolicy");
    }
}
