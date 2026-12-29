package com.worldsculpt.server;

import com.worldsculpt.common.BlockTinker;
import com.worldsculpt.common.ChineseTooltipWrap;
import com.worldsculpt.common.ProjectionList;
import com.worldsculpt.common.SurvivalBlockTinkerPolicy;
import com.worldsculpt.common.TransformUtil;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.DoubleTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtIo;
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
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Regression suite for post-4.5.0 gameplay follow-up items & GPT review fixes:
 * 1. BlockLegalityUtil ("合法化") structural repair + out-of-selection & unloaded-chunk safety
 * 2. ChineseTooltipWrap CJK Kinsoku rules, consecutive punctuation, and high-GUI-scale long ID wrapping
 * 3. BlueprintEntities Creative non-boss paste, owned-pet claim, wild-mob preservation, and boss blocking
 * 4. SchemCodec + ProjectionInventory end-to-end 4097+ entity overflow & independent section budgets
 * 5. TransformUtil.transformEntityPos mirror/rotation consistency
 * 6. SurvivalBlockTinkerPolicy zero-exploit cosmetic whitelist
 */
final class FollowupFeatureTest {
    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError("FollowupFeatureTest FAILED: " + msg);
    }

    private static void testBlockLegality() {
        Map<BlockPos, BlockState> world = new HashMap<>();
        Set<BlockPos> selected = new HashSet<>();
        Set<BlockPos> unloaded = new HashSet<>();
        BlockLegalityUtil.WorldGrid grid = new BlockLegalityUtil.WorldGrid() {
            @Override public BlockState get(BlockPos pos) {
                if (unloaded.contains(pos)) return null;
                return world.getOrDefault(pos, Blocks.AIR.defaultBlockState());
            }
            @Override public void set(BlockPos pos, BlockState state) {
                check(selected.contains(pos), "legality repair MUST NOT modify block outside selection: " + pos);
                world.put(pos.immutable(), state);
            }
            @Override public boolean inRegion(BlockPos pos) { return selected.contains(pos); }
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

        // Unmatched double chest LEFT -> should become SINGLE (when partner chunk IS loaded and empty)
        world.put(new BlockPos(16, 1, 0), Blocks.CHEST.defaultBlockState().setValue(ChestBlock.TYPE, ChestType.LEFT));

        // Extended piston with missing head + orphan head
        world.put(new BlockPos(18, 1, 0), Blocks.PISTON.defaultBlockState().setValue(PistonBaseBlock.FACING, Direction.UP).setValue(PistonBaseBlock.EXTENDED, true));
        world.put(new BlockPos(20, 1, 0), Blocks.PISTON_HEAD.defaultBlockState().setValue(PistonHeadBlock.FACING, Direction.EAST));

        // Multi-segment kelp (tip in middle, plant at top)
        world.put(new BlockPos(22, 1, 0), Blocks.KELP.defaultBlockState());
        world.put(new BlockPos(22, 2, 0), Blocks.KELP_PLANT.defaultBlockState());

        selected.addAll(world.keySet());

        // Partial-selection boundary cases: partner is OUTSIDE selection -> MUST NOT touch outside block!
        BlockPos partGrassIn = new BlockPos(30, 1, 0);
        BlockPos partGrassOut = new BlockPos(30, 2, 0);
        world.put(partGrassIn, lowerGrass);
        world.put(partGrassOut, lowerGrass);
        selected.add(partGrassIn);

        BlockPos partDoorIn = new BlockPos(32, 1, 0);
        BlockPos partDoorOut = new BlockPos(32, 2, 0);
        world.put(partDoorIn, doorBot);
        world.put(partDoorOut, doorBadTop);
        selected.add(partDoorIn);

        BlockPos partBedIn = new BlockPos(34, 1, 0);
        BlockPos partBedOut = new BlockPos(34, 1, -1);
        world.put(partBedIn, bedFoot);
        world.put(partBedOut, bedFoot);
        selected.add(partBedIn);

        // Unloaded chunk border cases: neighbor is UNLOADED (null) -> MUST NOT dismantle healthy blocks!
        BlockPos borderChest = new BlockPos(40, 1, 0);
        BlockState borderChestState = Blocks.CHEST.defaultBlockState()
                .setValue(ChestBlock.FACING, Direction.NORTH).setValue(ChestBlock.TYPE, ChestType.LEFT);
        world.put(borderChest, borderChestState);
        selected.add(borderChest);
        unloaded.add(borderChest.relative(ChestBlock.getConnectedDirection(borderChestState)));

        BlockPos borderPiston = new BlockPos(42, 1, 0);
        world.put(borderPiston, Blocks.PISTON.defaultBlockState().setValue(PistonBaseBlock.FACING, Direction.EAST).setValue(PistonBaseBlock.EXTENDED, true));
        selected.add(borderPiston);
        unloaded.add(borderPiston.east());

        BlockPos borderHead = new BlockPos(44, 1, 0);
        world.put(borderHead, Blocks.PISTON_HEAD.defaultBlockState().setValue(PistonHeadBlock.FACING, Direction.EAST));
        selected.add(borderHead);
        unloaded.add(borderHead.west());

        List<BlockPos> all = new ArrayList<>(selected);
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

        // Verify out-of-selection partners were NEVER modified
        check(world.get(partGrassOut).equals(lowerGrass), "outside tall grass must remain untouched");
        check(world.get(partDoorOut).equals(doorBadTop), "outside door upper half must remain untouched");
        check(world.get(partBedOut).equals(bedFoot), "outside bed partner must remain untouched");

        // Verify unloaded chunk border structures were NEVER dismantled
        check(world.get(borderChest).getValue(ChestBlock.TYPE) == ChestType.LEFT, "double chest on unloaded chunk border must NOT be reset");
        check(world.get(borderPiston).getValue(PistonBaseBlock.EXTENDED), "extended piston on unloaded chunk border must NOT be retracted");
        check(world.get(borderHead).is(Blocks.PISTON_HEAD), "piston head on unloaded chunk border must NOT be deleted");

        // Region-bounded snow & gravel settlement: in-region succeeds, out-of-region / water / unloaded preserves original!
        BlockPos snowOkSrc = new BlockPos(50, 4, 0);
        BlockPos snowOkDst = new BlockPos(50, 2, 0);
        world.put(new BlockPos(50, 1, 0), Blocks.STONE.defaultBlockState());
        world.put(snowOkSrc, Blocks.SNOW.defaultBlockState().setValue(SnowLayerBlock.LAYERS, 3));
        selected.add(new BlockPos(50, 2, 0));
        selected.add(new BlockPos(50, 3, 0));
        selected.add(snowOkSrc);
        check(BlockLegalityUtil.settleSnowLayer(grid, snowOkSrc, 3, 0, (cand, pos) -> world.getOrDefault(pos.below(), Blocks.AIR.defaultBlockState()).is(Blocks.STONE)) == 1,
                "snow must settle onto in-region floor");
        check(world.get(snowOkSrc).isAir() && world.get(snowOkDst).getValue(SnowLayerBlock.LAYERS) == 3, "snow landed cleanly inside selection");

        // Floating snow whose only floor is OUTSIDE selection -> must stay intact at source, never write outside selection!
        BlockPos snowOutSrc = new BlockPos(52, 4, 0);
        world.put(new BlockPos(52, 1, 0), Blocks.STONE.defaultBlockState()); // y=2 is outside selection!
        world.put(snowOutSrc, Blocks.SNOW.defaultBlockState().setValue(SnowLayerBlock.LAYERS, 2));
        selected.add(snowOutSrc);
        selected.add(new BlockPos(52, 3, 0));
        check(BlockLegalityUtil.settleSnowLayer(grid, snowOutSrc, 2, 0, (cand, pos) -> true) == 0,
                "snow with out-of-region landing must not settle");
        check(world.get(snowOutSrc).is(Blocks.SNOW) && world.get(snowOutSrc).getValue(SnowLayerBlock.LAYERS) == 2,
                "un-settleable snow must preserve original block");

        // Floating snow above water inside selection -> must preserve original block (no silent deletion)
        BlockPos snowWaterSrc = new BlockPos(54, 4, 0);
        world.put(new BlockPos(54, 2, 0), Blocks.WATER.defaultBlockState());
        world.put(snowWaterSrc, Blocks.SNOW.defaultBlockState().setValue(SnowLayerBlock.LAYERS, 4));
        selected.add(new BlockPos(54, 2, 0));
        selected.add(new BlockPos(54, 3, 0));
        selected.add(snowWaterSrc);
        check(BlockLegalityUtil.settleSnowLayer(grid, snowWaterSrc, 4, 0, (cand, pos) -> true) == 0,
                "snow over water must not settle");
        check(world.get(snowWaterSrc).is(Blocks.SNOW), "snow over water must remain preserved");

        // Floating gravel with out-of-region landing -> must preserve original block; with in-region floor -> settles cleanly!
        BlockPos gravelOutSrc = new BlockPos(56, 4, 0);
        world.put(new BlockPos(56, 1, 0), Blocks.STONE.defaultBlockState());
        world.put(gravelOutSrc, Blocks.GRAVEL.defaultBlockState());
        selected.add(gravelOutSrc);
        selected.add(new BlockPos(56, 3, 0));
        check(BlockLegalityUtil.settleFallingBlock(grid, gravelOutSrc, Blocks.GRAVEL.defaultBlockState(), 0) == 0,
                "gravel with out-of-region floor must not settle");
        check(world.get(gravelOutSrc).is(Blocks.GRAVEL), "un-settleable gravel must preserve original block");

        BlockPos gravelInSrc = new BlockPos(58, 4, 0);
        BlockPos gravelInDst = new BlockPos(58, 2, 0);
        world.put(new BlockPos(58, 1, 0), Blocks.STONE.defaultBlockState());
        world.put(gravelInSrc, Blocks.GRAVEL.defaultBlockState());
        selected.add(gravelInDst);
        selected.add(new BlockPos(58, 3, 0));
        selected.add(gravelInSrc);
        check(BlockLegalityUtil.settleFallingBlock(grid, gravelInSrc, Blocks.GRAVEL.defaultBlockState(), 0) == 1,
                "gravel with in-region floor must settle");
        check(world.get(gravelInSrc).isAir() && world.get(gravelInDst).is(Blocks.GRAVEL), "gravel landed cleanly inside selection");
    }

    private static void testChineseTooltipWrap() {
        String s1 = "拖动调节整个界面（面板 + 所有按钮 + 右侧物品底色）的透明度 (0% ~ 100%)。\n拉到 0% 时底色与按钮全透明，仅保留文字与细框，彻底不挡视野。";
        String s2 = "建造 · 对称、速建、测距、展示实体和色板。生存速建消耗材料。测距不限模式，转选区需创造或 OP。";
        String s3 = "测试连续标点（补充说明）。以及省略号……还有“引用内容”！";
        String longId = "§8minecraft:waxed_weathered_cut_copper_stairs";

        // Synthetic width estimator: CJK = 9px, ASCII = 6px
        java.util.function.ToIntFunction<String> widthFn = str -> {
            int w = 0;
            for (int i = 0; i < str.length(); i++) {
                if (str.charAt(i) == '§' && i + 1 < str.length()) { i++; continue; }
                w += str.charAt(i) > 127 ? 9 : 6;
            }
            return w;
        };

        for (int maxW : new int[]{90, 100, 120, 150, 170, 200, 240}) {
            for (String sample : List.of(s1, s2, s3)) {
                List<String> lines = ChineseTooltipWrap.wrap(sample, maxW, widthFn);
                check(!lines.isEmpty(), "wrapped lines non-empty");
                for (String ln : lines) {
                    if (ln.isEmpty()) continue;
                    char first = ln.charAt(0);
                    char last = ln.charAt(ln.length() - 1);
                    check(!ChineseTooltipWrap.isForbiddenLineStart(first),
                            "line must never start with forbidden punctuation '" + first + "' in: " + ln + " (maxW=" + maxW + ")");
                    check(!ChineseTooltipWrap.isForbiddenLineEnd(last),
                            "line must never end with opening bracket '" + last + "' in: " + ln + " (maxW=" + maxW + ")");
                    check(!ln.endsWith("0") || !sample.contains("0%"),
                            "must not split '0%' across lines: " + lines);
                }
            }
            List<String> wrappedId = ChineseTooltipWrap.wrap(longId, maxW, widthFn);
            check(wrappedId.size() >= (widthFn.applyAsInt(longId) > maxW ? 2 : 1),
                    "long item ID must wrap under narrow maxW=" + maxW + ": " + wrappedId);
            for (String ln : wrappedId) {
                check(widthFn.applyAsInt(ln) <= maxW,
                        "wrapped long ID line must not overflow maxW=" + maxW + ": " + ln + " (w=" + widthFn.applyAsInt(ln) + ")");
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
        check(BlueprintEntities.included(wolf), "owned wolf should be included in blueprint summary");
        check(BlueprintEntities.canPasteInCreative(wolf), "owned wolf MUST be allowed in Creative paste so claim actually runs");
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
        check(BlueprintEntities.canPasteInCreative(wildWolf), "wild wolf allowed in Creative paste");
        check(!BlueprintEntities.claimOwnershipForPlayer(wildWolf, newOwner), "wild wolf must NOT be falsely tamed");
        check(!wildWolf.contains("Owner") && !wildWolf.contains("OwnerUUID"), "wild wolf remains unowned");

        // Undo safety guard for player-modified mob state & items (saddle, chest, custom name, collar, trades)
        CompoundTag pastedHorse = new CompoundTag();
        pastedHorse.putString("id", "minecraft:donkey");
        pastedHorse.putBoolean("Tame", true);
        pastedHorse.putUUID("Owner", newOwner);
        CompoundTag untouchedHorse = pastedHorse.copy();
        untouchedHorse.putInt("Age", -100); // ticking field only
        check(!BlueprintEntities.isEntityStateModified(pastedHorse, untouchedHorse), "untouched donkey should pass undo guard");

        CompoundTag saddledHorse = pastedHorse.copy();
        CompoundTag saddle = new CompoundTag();
        saddle.putString("id", "minecraft:saddle");
        saddle.putByte("Count", (byte) 1);
        saddledHorse.put("SaddleItem", saddle);
        check(BlueprintEntities.isEntityStateModified(pastedHorse, saddledHorse), "saddled donkey MUST block unsafe undo");

        CompoundTag namedHorse = pastedHorse.copy();
        namedHorse.putString("CustomName", "{\"text\":\"Lucky\"}");
        check(BlueprintEntities.isEntityStateModified(pastedHorse, namedHorse), "renamed donkey MUST block unsafe undo");

        CompoundTag chestedHorse = pastedHorse.copy();
        chestedHorse.putBoolean("ChestedHorse", true);
        check(BlueprintEntities.isEntityStateModified(pastedHorse, chestedHorse), "chested donkey MUST block unsafe undo");

        for (String bossId : List.of("minecraft:ender_dragon", "minecraft:wither", "minecraft:warden", "minecraft:elder_guardian")) {
            CompoundTag boss = new CompoundTag();
            boss.putString("id", bossId);
            check(!BlueprintEntities.canPasteInCreative(boss), "boss mob MUST stay blocked in Creative paste: " + bossId);
        }
    }

    private static void testEntityMirrorParity() {
        // High-precision boundary coordinates (e.g. 3.004) where %.2f rounding drifted by 1 block under flipX/flipZ!
        double[][] coords = {
                {3.0, 1.0, 2.25},
                {3.004, 1.0, 2.004},
                {0.4999, 0.0, 5.9999}
        };
        int ox = 100, oy = 64, oz = -50;
        for (double[] c : coords) {
            double relX = c[0], relY = c[1], relZ = c[2];
            String formatted = Double.toString(relX) + ", " + Double.toString(relY) + ", " + Double.toString(relZ);
            String[] parts = formatted.split(",");
            for (int rot = 0; rot < 4; rot++) {
                for (boolean fx : new boolean[]{false, true}) {
                    for (boolean fz : new boolean[]{false, true}) {
                        double[] wp = TransformUtil.transformEntityPos(relX, relY, relZ, ox, oy, oz, rot, fx, fz);
                        BlockPos pasteCell = BlockPos.containing(wp[0], wp[1], wp[2]);
                        double[] wp2 = TransformUtil.transformEntityPos(
                                Double.parseDouble(parts[0].trim()),
                                Double.parseDouble(parts[1].trim()),
                                Double.parseDouble(parts[2].trim()),
                                ox, oy, oz, rot, fx, fz);
                        BlockPos locatorCell = BlockPos.containing(wp2[0], wp2[1], wp2[2]);
                        check(pasteCell.equals(locatorCell),
                                "entity locator must match pasteEntities cell for (" + relX + "," + relZ + ") rot=" + rot + " fx=" + fx + " fz=" + fz
                                        + ": " + pasteCell + " vs " + locatorCell);
                    }
                }
            }
        }
    }

    private static void testProjectionInventoryBudgets() throws Exception {
        // Scenario 1: End-to-end SchemCodec.readSchem -> summarize -> writeSchem -> readSchem -> summarize consistency
        CompoundTag root = new CompoundTag();
        root.putInt("Version", 2);
        root.putInt("DataVersion", 3465);
        root.putShort("Width", (short) 16);
        root.putShort("Height", (short) 4);
        root.putShort("Length", (short) 16);
        CompoundTag pal = new CompoundTag();
        pal.putInt("minecraft:air", 0);
        pal.putInt("minecraft:stone", 1);
        root.put("Palette", pal);
        byte[] blockData = new byte[16 * 4 * 16];
        blockData[0] = 1;
        root.putByteArray("BlockData", blockData);
        ListTag schemEntities = new ListTag();
        UUID oldOwner = UUID.randomUUID();
        for (int i = 0; i < 4097; i++) {
            CompoundTag e = new CompoundTag();
            e.putString("Id", "minecraft:sheep");
            ListTag pos = new ListTag();
            pos.add(DoubleTag.valueOf(1.5));
            pos.add(DoubleTag.valueOf(1.0));
            pos.add(DoubleTag.valueOf(1.5));
            e.put("Pos", pos);
            schemEntities.add(e);
        }
        for (int i = 0; i < 12; i++) {
            CompoundTag e = new CompoundTag();
            e.putString("Id", "minecraft:wolf");
            e.putUUID("Owner", oldOwner);
            ListTag pos = new ListTag();
            pos.add(DoubleTag.valueOf(2.5));
            pos.add(DoubleTag.valueOf(1.0));
            pos.add(DoubleTag.valueOf(2.5));
            e.put("Pos", pos);
            schemEntities.add(e);
        }
        for (int i = 0; i < 5; i++) {
            CompoundTag e = new CompoundTag();
            e.putString("Id", "minecraft:armor_stand");
            ListTag pos = new ListTag();
            pos.add(DoubleTag.valueOf(i + 0.004));
            pos.add(DoubleTag.valueOf(1.0));
            pos.add(DoubleTag.valueOf(3.25));
            e.put("Pos", pos);
            schemEntities.add(e);
        }
        root.put("Entities", schemEntities);

        Path tmpSchem = Files.createTempFile("ws-overflow-", ".schem");
        Path tmpSaved = Files.createTempFile("ws-resaved-", ".schem");
        try {
            NbtIo.writeCompressed(root, tmpSchem.toFile());
            SculptClipboard loaded = SchemCodec.readSchem(tmpSchem.toFile());
            ProjectionList loadedSum = ProjectionInventory.summarize(loaded);
            List<ProjectionList.Row> lSec2 = loadedSum.rows().stream().filter(r -> r.section() == 2).toList();
            List<ProjectionList.Row> lSec3 = loadedSum.rows().stream().filter(r -> r.section() == 3).toList();
            check(lSec3.stream().anyMatch(r -> r.title().contains("minecraft:sheep") && r.title().contains("×4097")),
                    "SchemCodec.readSchem must count all 4097 sheep end-to-end: " + lSec3);
            check(lSec3.stream().anyMatch(r -> r.title().contains("minecraft:wolf") && r.title().contains("×12") && r.title().contains("12 只有主")),
                    "SchemCodec.readSchem must count all 12 owned wolves beyond 4096 cap: " + lSec3);
            check(lSec2.size() == 5, "SchemCodec.readSchem must retain all 5 armor stands past 4096 mobs, got " + lSec2.size());

            // Save & reload MUST preserve the exact same entity counts and summary (zero silent loss!)
            SchemCodec.writeSchem(loaded, tmpSaved.toFile());
            SculptClipboard reloaded = SchemCodec.readSchem(tmpSaved.toFile());
            ProjectionList reloadedSum = ProjectionInventory.summarize(reloaded);
            check(reloaded.getEntities().size() == loaded.getEntities().size(),
                    "save/reload entity count must match exactly: " + reloaded.getEntities().size() + " vs " + loaded.getEntities().size());
            check(loadedSum.equals(reloadedSum), "ProjectionInventory summary MUST remain identical after save & reload");
        } finally {
            Files.deleteIfExists(tmpSchem);
            Files.deleteIfExists(tmpSaved);
        }

        // Verify exceeding MAX_SAVED_ENTITIES explicitly reports truncation (never silent!)
        SculptClipboard overCap = new SculptClipboard(4, 2, 4, BlockPos.ZERO, 0, 0, 0);
        CompoundTag sheepTag = new CompoundTag();
        sheepTag.putString("id", "minecraft:sheep");
        for (int i = 0; i < SculptClipboard.MAX_SAVED_ENTITIES + 3; i++) {
            overCap.addEntity(new SculptClipboard.SavedEntity(1.0, 0.5, 1.0, sheepTag));
        }
        check(overCap.getEntities().size() == SculptClipboard.MAX_SAVED_ENTITIES, "entities capped at MAX_SAVED_ENTITIES");
        check(overCap.getTruncatedEntityCount() == 3, "exact truncated entity count recorded: " + overCap.getTruncatedEntityCount());
        ProjectionList overSum = ProjectionInventory.summarize(overCap);
        check(overSum.limited(), "over-cap blueprint must set limited=true");
        check(overSum.rows().stream().anyMatch(r -> r.title().contains("另有 3 个实体未载入/未保存")),
                "over-cap blueprint must explicitly notify player about 3 truncated entities: " + overSum.rows());

        // Scenario 2: 4,096 chests (514 stocked x 16 = 8,224 diamonds) + 4,097 sheep + 5 armor stands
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

        // Scenario 3: 16,385 chests -> explicitly reports 1 unscanned container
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
        testEntityMirrorParity();
        testProjectionInventoryBudgets();
        testSurvivalTinkerPolicy();
        System.out.println("FollowupFeatureTest PASSED: BlockLegalityUtil(boundary+unloaded), ChineseTooltipWrap(punct+longId), OwnedPetClaim+CreativePaste, EntityMirrorParity, SchemCodec+ProjectionInventory(4097+/16385), SurvivalBlockTinkerPolicy");
    }
}
