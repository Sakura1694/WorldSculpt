package com.worldsculpt.common;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.flag.FeatureFlagSet;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.FlowerPotBlock;
import net.minecraft.world.level.block.GameMasterBlock;
import net.minecraft.world.level.block.GrowingPlantBodyBlock;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.SlabType;

import javax.annotation.Nullable;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Unified Block <-> Survival Item resolver shared by Material List, Survival Fill,
 * Single/Chain Projection Loan Place, Loan Ledger display, Repayment, and Break Refund.
 *
 * Solves vanilla & modded mismatches where a placed block's ID differs from its obtainable item
 * (e.g. twisting_vines_plant -> twisting_vines, weeping_vines_plant -> weeping_vines,
 * kelp_plant -> kelp, cave_vines_plant -> glow_berries, wall_torch -> torch, redstone_wire -> redstone),
 * and blocks unobtainable/creative-only blocks from creating unpayable survival debt.
 */
public final class BlockItemResolver {
    private BlockItemResolver() {}

    /**
     * Explicit vanilla overrides for blocks whose Block.asItem() returns Items.AIR
     * (or maps to an unintended item) despite having a real single survival item.
     */
    private static final Map<Block, Item> EXPLICIT_BLOCK_TO_ITEM = Map.ofEntries(
            // Multi-part growing plants / stems
            Map.entry(Blocks.TWISTING_VINES_PLANT, Items.TWISTING_VINES),
            Map.entry(Blocks.WEEPING_VINES_PLANT, Items.WEEPING_VINES),
            Map.entry(Blocks.KELP_PLANT, Items.KELP),
            Map.entry(Blocks.CAVE_VINES, Items.GLOW_BERRIES),
            Map.entry(Blocks.CAVE_VINES_PLANT, Items.GLOW_BERRIES),
            Map.entry(Blocks.BIG_DRIPLEAF_STEM, Items.BIG_DRIPLEAF),
            Map.entry(Blocks.BAMBOO_SAPLING, Items.BAMBOO),
            Map.entry(Blocks.TALL_SEAGRASS, Items.SEAGRASS),
            // Redstone / string / cauldron / crops / powder snow
            Map.entry(Blocks.REDSTONE_WIRE, Items.REDSTONE),
            Map.entry(Blocks.TRIPWIRE, Items.STRING),
            Map.entry(Blocks.WATER_CAULDRON, Items.CAULDRON),
            Map.entry(Blocks.LAVA_CAULDRON, Items.CAULDRON),
            Map.entry(Blocks.POWDER_SNOW_CAULDRON, Items.CAULDRON),
            Map.entry(Blocks.SWEET_BERRY_BUSH, Items.SWEET_BERRIES),
            Map.entry(Blocks.WHEAT, Items.WHEAT_SEEDS),
            Map.entry(Blocks.CARROTS, Items.CARROT),
            Map.entry(Blocks.POTATOES, Items.POTATO),
            Map.entry(Blocks.BEETROOTS, Items.BEETROOT_SEEDS),
            Map.entry(Blocks.COCOA, Items.COCOA_BEANS),
            Map.entry(Blocks.MELON_STEM, Items.MELON_SEEDS),
            Map.entry(Blocks.ATTACHED_MELON_STEM, Items.MELON_SEEDS),
            Map.entry(Blocks.PUMPKIN_STEM, Items.PUMPKIN_SEEDS),
            Map.entry(Blocks.ATTACHED_PUMPKIN_STEM, Items.PUMPKIN_SEEDS),
            Map.entry(Blocks.TORCHFLOWER_CROP, Items.TORCHFLOWER_SEEDS),
            Map.entry(Blocks.PITCHER_CROP, Items.PITCHER_POD),
            Map.entry(Blocks.POWDER_SNOW, Items.POWDER_SNOW_BUCKET)
    );

    /**
     * Blocks that are unobtainable or creative/technical-only in Survival mode and must NEVER
     * be placed via Survival projection loan (would either dupe unobtainables or create dead debt).
     */
    private static final Set<Block> SURVIVAL_FORBIDDEN_BLOCKS = Set.of(
            Blocks.AIR, Blocks.CAVE_AIR, Blocks.VOID_AIR,
            Blocks.BEDROCK, Blocks.BARRIER, Blocks.LIGHT,
            Blocks.SPAWNER, Blocks.END_PORTAL_FRAME, Blocks.END_PORTAL,
            Blocks.NETHER_PORTAL, Blocks.END_GATEWAY,
            Blocks.REINFORCED_DEEPSLATE, Blocks.BUDDING_AMETHYST,
            Blocks.PETRIFIED_OAK_SLAB,
            Blocks.PISTON_HEAD, Blocks.MOVING_PISTON,
            Blocks.FIRE, Blocks.SOUL_FIRE,
            Blocks.WATER, Blocks.LAVA, Blocks.BUBBLE_COLUMN,
            Blocks.FROSTED_ICE,
            Blocks.WATER_CAULDRON, Blocks.LAVA_CAULDRON, Blocks.POWDER_SNOW_CAULDRON,
            Blocks.POWDER_SNOW
    );

    private static volatile Method growingPlantGetHeadMethod;
    private static volatile boolean growingPlantMethodSearched = false;

    /**
     * Resolves the real obtainable Item for any Block (vanilla or modded), including
     * plant body blocks (e.g. twisting_vines_plant -> twisting_vines), wall variants
     * (wall_torch -> torch), and modded GrowingPlantBodyBlock subclasses.
     * Returns Items.AIR if the block has no obtainable item.
     */
    public static Item resolveItem(@Nullable Block block) {
        if (block == null || block == Blocks.AIR) return Items.AIR;
        Item mapped = EXPLICIT_BLOCK_TO_ITEM.get(block);
        if (mapped != null && mapped != Items.AIR) return mapped;

        Item direct = block.asItem();
        if (direct != Items.AIR) return direct;

        // Modded GrowingPlantBodyBlock fallback (reflect getHeadBlock() safely, works in MCP & SRG)
        if (block instanceof GrowingPlantBodyBlock) {
            Item headItem = resolveGrowingPlantHeadItem(block);
            if (headItem != Items.AIR) return headItem;
        }
        return Items.AIR;
    }

    /**
     * Resolves the obtainable survival Item for placing a block in Survival mode.
     * Rejects creative/technical blocks, liquids, filled flower pots (which require 2 distinct items),
     * and feature-disabled items. Returns Items.AIR if this block must be placed manually.
     */
    public static Item resolveSurvivalItem(@Nullable Block block, @Nullable FeatureFlagSet enabledFeatures) {
        if (block == null || isSurvivalForbidden(block)) return Items.AIR;
        Item item = resolveItem(block);
        if (item == Items.AIR) return Items.AIR;
        if (enabledFeatures != null && !item.isEnabled(enabledFeatures)) return Items.AIR;
        return item;
    }

    public static boolean isSurvivalForbidden(@Nullable Block block) {
        if (block == null) return true;
        if (block instanceof GameMasterBlock || block instanceof LiquidBlock) return true;
        if (block instanceof FlowerPotBlock && block != Blocks.FLOWER_POT) return true;
        return SURVIVAL_FORBIDDEN_BLOCKS.contains(block);
    }

    /**
     * Canonical ledger key for a block/item pair.
     * - If the resolved item is a BlockItem, uses its primary block ID (e.g. minecraft:twisting_vines, minecraft:torch).
     * - Otherwise uses the item's registry ID (e.g. minecraft:glow_berries, minecraft:redstone, minecraft:string).
     */
    public static String canonicalKey(@Nullable Block block) {
        if (block == null) return "minecraft:air";
        Item item = resolveItem(block);
        if (item != Items.AIR) {
            if (item instanceof BlockItem bi) {
                ResourceLocation bk = BuiltInRegistries.BLOCK.getKey(bi.getBlock());
                if (bk != null) return bk.toString();
            }
            ResourceLocation ik = BuiltInRegistries.ITEM.getKey(item);
            if (ik != null) return ik.toString();
        }
        ResourceLocation raw = BuiltInRegistries.BLOCK.getKey(block);
        return raw != null ? raw.toString() : "minecraft:air";
    }

    /**
     * Resolves an obtainable Item from a persisted ledger/material key (supports both block IDs
     * like legacy "minecraft:twisting_vines_plant" and item IDs like "minecraft:glow_berries").
     */
    public static Item resolveItemFromKey(@Nullable String key) {
        if (key == null || key.isEmpty()) return Items.AIR;
        ResourceLocation rl = ResourceLocation.tryParse(key);
        if (rl == null) return Items.AIR;
        if (BuiltInRegistries.BLOCK.containsKey(rl)) {
            Block b = BuiltInRegistries.BLOCK.get(rl);
            Item mapped = resolveItem(b);
            if (mapped != Items.AIR) return mapped;
        }
        if (BuiltInRegistries.ITEM.containsKey(rl)) {
            Item it = BuiltInRegistries.ITEM.get(rl);
            if (it != Items.AIR) return it;
        }
        return Items.AIR;
    }

    /** Returns an ItemStack suitable for GUI icons from either a block ID or an item ID. */
    public static ItemStack resolveDisplayStack(@Nullable String key) {
        Item item = resolveItemFromKey(key);
        return item != Items.AIR ? new ItemStack(item) : ItemStack.EMPTY;
    }

    /** Returns a localized display name for either a block ID or an item ID (with plant-to-item fallback). */
    public static String resolveDisplayName(@Nullable String key) {
        if (key == null || key.isEmpty()) return "未知方块";
        ResourceLocation rl = ResourceLocation.tryParse(key);
        if (rl != null) {
            Item resolved = resolveItemFromKey(key);
            if (resolved != Items.AIR) {
                return resolved.getDescription().getString();
            }
            if (BuiltInRegistries.BLOCK.containsKey(rl)) {
                return BuiltInRegistries.BLOCK.get(rl).getName().getString();
            }
        }
        return key;
    }

    /**
     * Checks whether a mined world block matches a persisted LoanedBlock key
     * (handles both canonical keys like minecraft:twisting_vines AND legacy keys like minecraft:twisting_vines_plant).
     */
    public static boolean matchesLedgerKey(Block minedBlock, String ledgerKey) {
        if (minedBlock == null || ledgerKey == null || ledgerKey.isEmpty()) return false;
        ResourceLocation rawKey = BuiltInRegistries.BLOCK.getKey(minedBlock);
        if (rawKey != null && ledgerKey.equals(rawKey.toString())) return true;
        return ledgerKey.equals(canonicalKey(minedBlock));
    }

    /**
     * Calculates exact item units required for a single BlockState (double slabs = 2,
     * stacked snow layers / candles / sea pickles / turtle eggs / pink petals = actual count).
     */
    public static int cost(BlockState state) {
        if (state == null || state.isAir()) return 0;
        if (state.hasProperty(SlabBlock.TYPE) && state.getValue(SlabBlock.TYPE) == SlabType.DOUBLE) return 2;
        for (var property : List.of(
                BlockStateProperties.LAYERS,
                BlockStateProperties.CANDLES,
                BlockStateProperties.PICKLES,
                BlockStateProperties.EGGS,
                BlockStateProperties.FLOWER_AMOUNT)) {
            if (state.hasProperty(property)) return Math.max(1, state.getValue(property));
        }
        return 1;
    }

    /**
     * Strips WATERLOGGED=true for Survival placement so auto-loan never conjures free water sources.
     */
    public static BlockState stripWaterlogged(BlockState state) {
        if (state != null && state.hasProperty(BlockStateProperties.WATERLOGGED)
                && state.getValue(BlockStateProperties.WATERLOGGED)) {
            return state.setValue(BlockStateProperties.WATERLOGGED, false);
        }
        return state;
    }

    private static Item resolveGrowingPlantHeadItem(Block bodyBlock) {
        try {
            Method m = growingPlantGetHeadMethod;
            if (!growingPlantMethodSearched) {
                for (Class<?> c = bodyBlock.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
                    for (Method dm : c.getDeclaredMethods()) {
                        if (dm.getParameterCount() == 0
                                && net.minecraft.world.level.block.GrowingPlantHeadBlock.class.isAssignableFrom(dm.getReturnType())) {
                            dm.setAccessible(true);
                            m = dm;
                            break;
                        }
                    }
                    if (m != null) break;
                }
                growingPlantGetHeadMethod = m;
                growingPlantMethodSearched = true;
            }
            if (m != null) {
                Object head = m.invoke(bodyBlock);
                if (head instanceof Block headBlock) {
                    Item direct = headBlock.asItem();
                    if (direct != Items.AIR) return direct;
                    Item explicit = EXPLICIT_BLOCK_TO_ITEM.get(headBlock);
                    if (explicit != null) return explicit;
                }
            }
        } catch (Throwable ignored) {}
        return Items.AIR;
    }
}
