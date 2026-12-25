package com.worldsculpt.common;

import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;

import java.util.List;
import java.util.Map;
import java.util.Random;

/**
 * Natural material weathering & aging degradation chains for the Weathering Brush (v3.3.0).
 * Preserves stair/slab/wall/pillar orientation, waterlogging, and all shared BlockState properties!
 */
public final class WeatheringUtil {
    private WeatheringUtil() {}

    private static final Map<Block, List<Block>> DEGRADE_MAP = Map.ofEntries(
            // Stone Bricks family
            Map.entry(Blocks.STONE_BRICKS, List.of(Blocks.CRACKED_STONE_BRICKS, Blocks.MOSSY_STONE_BRICKS, Blocks.COBBLESTONE, Blocks.ANDESITE)),
            Map.entry(Blocks.CRACKED_STONE_BRICKS, List.of(Blocks.MOSSY_STONE_BRICKS, Blocks.COBBLESTONE)),
            Map.entry(Blocks.STONE_BRICK_STAIRS, List.of(Blocks.MOSSY_STONE_BRICK_STAIRS, Blocks.COBBLESTONE_STAIRS, Blocks.ANDESITE_STAIRS)),
            Map.entry(Blocks.STONE_BRICK_SLAB, List.of(Blocks.MOSSY_STONE_BRICK_SLAB, Blocks.COBBLESTONE_SLAB, Blocks.ANDESITE_SLAB)),
            Map.entry(Blocks.STONE_BRICK_WALL, List.of(Blocks.MOSSY_STONE_BRICK_WALL, Blocks.COBBLESTONE_WALL, Blocks.ANDESITE_WALL)),

            // Stone & Cobblestone
            Map.entry(Blocks.STONE, List.of(Blocks.COBBLESTONE, Blocks.ANDESITE, Blocks.TUFF)),
            Map.entry(Blocks.STONE_STAIRS, List.of(Blocks.COBBLESTONE_STAIRS, Blocks.ANDESITE_STAIRS)),
            Map.entry(Blocks.STONE_SLAB, List.of(Blocks.COBBLESTONE_SLAB, Blocks.ANDESITE_SLAB)),
            Map.entry(Blocks.COBBLESTONE, List.of(Blocks.MOSSY_COBBLESTONE, Blocks.ANDESITE, Blocks.GRAVEL)),
            Map.entry(Blocks.COBBLESTONE_STAIRS, List.of(Blocks.MOSSY_COBBLESTONE_STAIRS, Blocks.ANDESITE_STAIRS)),
            Map.entry(Blocks.COBBLESTONE_SLAB, List.of(Blocks.MOSSY_COBBLESTONE_SLAB, Blocks.ANDESITE_SLAB)),
            Map.entry(Blocks.COBBLESTONE_WALL, List.of(Blocks.MOSSY_COBBLESTONE_WALL, Blocks.ANDESITE_WALL)),

            // Deepslate family
            Map.entry(Blocks.DEEPSLATE_BRICKS, List.of(Blocks.CRACKED_DEEPSLATE_BRICKS, Blocks.DEEPSLATE_TILES, Blocks.COBBLED_DEEPSLATE)),
            Map.entry(Blocks.DEEPSLATE_TILES, List.of(Blocks.CRACKED_DEEPSLATE_TILES, Blocks.COBBLED_DEEPSLATE)),
            Map.entry(Blocks.POLISHED_DEEPSLATE, List.of(Blocks.COBBLED_DEEPSLATE, Blocks.TUFF)),
            Map.entry(Blocks.DEEPSLATE_BRICK_STAIRS, List.of(Blocks.DEEPSLATE_TILE_STAIRS, Blocks.COBBLED_DEEPSLATE_STAIRS)),
            Map.entry(Blocks.DEEPSLATE_BRICK_SLAB, List.of(Blocks.DEEPSLATE_TILE_SLAB, Blocks.COBBLED_DEEPSLATE_SLAB)),
            Map.entry(Blocks.DEEPSLATE_BRICK_WALL, List.of(Blocks.DEEPSLATE_TILE_WALL, Blocks.COBBLED_DEEPSLATE_WALL)),

            // Bricks & Terracotta
            Map.entry(Blocks.BRICKS, List.of(Blocks.GRANITE, Blocks.TERRACOTTA, Blocks.MUD_BRICKS)),
            Map.entry(Blocks.BRICK_STAIRS, List.of(Blocks.GRANITE_STAIRS, Blocks.MUD_BRICK_STAIRS)),
            Map.entry(Blocks.BRICK_SLAB, List.of(Blocks.GRANITE_SLAB, Blocks.MUD_BRICK_SLAB)),
            Map.entry(Blocks.BRICK_WALL, List.of(Blocks.GRANITE_WALL, Blocks.MUD_BRICK_WALL)),

            // Blackstone & Nether Bricks
            Map.entry(Blocks.POLISHED_BLACKSTONE_BRICKS, List.of(Blocks.CRACKED_POLISHED_BLACKSTONE_BRICKS, Blocks.BLACKSTONE)),
            Map.entry(Blocks.NETHER_BRICKS, List.of(Blocks.CRACKED_NETHER_BRICKS, Blocks.RED_NETHER_BRICKS)),

            // Copper progressive oxidation chains (plain + cut + stairs + slabs)
            Map.entry(Blocks.COPPER_BLOCK, List.of(Blocks.EXPOSED_COPPER)),
            Map.entry(Blocks.EXPOSED_COPPER, List.of(Blocks.WEATHERED_COPPER)),
            Map.entry(Blocks.WEATHERED_COPPER, List.of(Blocks.OXIDIZED_COPPER)),
            Map.entry(Blocks.CUT_COPPER, List.of(Blocks.EXPOSED_CUT_COPPER)),
            Map.entry(Blocks.EXPOSED_CUT_COPPER, List.of(Blocks.WEATHERED_CUT_COPPER)),
            Map.entry(Blocks.WEATHERED_CUT_COPPER, List.of(Blocks.OXIDIZED_CUT_COPPER)),
            Map.entry(Blocks.CUT_COPPER_STAIRS, List.of(Blocks.EXPOSED_CUT_COPPER_STAIRS)),
            Map.entry(Blocks.EXPOSED_CUT_COPPER_STAIRS, List.of(Blocks.WEATHERED_CUT_COPPER_STAIRS)),
            Map.entry(Blocks.WEATHERED_CUT_COPPER_STAIRS, List.of(Blocks.OXIDIZED_CUT_COPPER_STAIRS)),
            Map.entry(Blocks.CUT_COPPER_SLAB, List.of(Blocks.EXPOSED_CUT_COPPER_SLAB)),
            Map.entry(Blocks.EXPOSED_CUT_COPPER_SLAB, List.of(Blocks.WEATHERED_CUT_COPPER_SLAB)),
            Map.entry(Blocks.WEATHERED_CUT_COPPER_SLAB, List.of(Blocks.OXIDIZED_CUT_COPPER_SLAB)),

            // Wood weathering accents
            Map.entry(Blocks.OAK_LOG, List.of(Blocks.STRIPPED_OAK_LOG)),
            Map.entry(Blocks.SPRUCE_LOG, List.of(Blocks.STRIPPED_SPRUCE_LOG)),
            Map.entry(Blocks.BIRCH_LOG, List.of(Blocks.STRIPPED_BIRCH_LOG)),
            Map.entry(Blocks.DARK_OAK_LOG, List.of(Blocks.STRIPPED_DARK_OAK_LOG)),
            Map.entry(Blocks.OAK_WOOD, List.of(Blocks.STRIPPED_OAK_WOOD)),
            Map.entry(Blocks.SPRUCE_WOOD, List.of(Blocks.STRIPPED_SPRUCE_WOOD)),

            // Sandstone & Prismarine
            Map.entry(Blocks.SMOOTH_SANDSTONE, List.of(Blocks.SANDSTONE, Blocks.CUT_SANDSTONE)),
            Map.entry(Blocks.SANDSTONE, List.of(Blocks.SMOOTH_SANDSTONE, Blocks.SAND)),
            Map.entry(Blocks.PRISMARINE_BRICKS, List.of(Blocks.PRISMARINE, Blocks.DARK_PRISMARINE))
    );

    /** Returns a weathered variant preserving shared properties, or null if this block has no chain or RNG skipped. */
    @javax.annotation.Nullable
    public static BlockState weather(BlockState current, Random rnd, double chance) {
        if (current == null || current.isAir()) return null;
        List<Block> candidates = DEGRADE_MAP.get(current.getBlock());
        if (candidates == null || candidates.isEmpty()) return null;
        if (rnd.nextDouble() > chance) return null;
        Block next = candidates.get(rnd.nextInt(candidates.size()));
        return copySharedProperties(current, next.defaultBlockState());
    }

    public static boolean isWeatherable(BlockState state) {
        return state != null && DEGRADE_MAP.containsKey(state.getBlock());
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static BlockState copySharedProperties(BlockState from, BlockState to) {
        BlockState out = to;
        for (Property prop : from.getProperties()) {
            if (out.hasProperty(prop)) {
                out = out.setValue(prop, from.getValue(prop));
            }
        }
        return out;
    }
}
