package com.worldsculpt.server;

import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraftforge.registries.ForgeRegistries;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.function.Predicate;

/**
 * Pure native weighted BlockState pattern & mask parser (zero WorldEdit dependency).
 * Supports single blocks, full BlockState properties (e.g. minecraft:oak_stairs[facing=north]),
 * and weighted mixes (e.g. 50.0%minecraft:stone_bricks,25.0%minecraft:mossy_stone_bricks).
 */
public final class SculptPattern {
    public record Entry(BlockState state, double weight) {}

    private final List<Entry> entries;
    private final double totalWeight;

    private SculptPattern(List<Entry> entries) {
        this.entries = entries;
        double sum = 0.0;
        for (Entry e : entries) sum += e.weight();
        this.totalWeight = Math.max(1e-6, sum);
    }

    boolean contains(Block block) {
        for (Entry e : entries) if (e.state().getBlock() == block) return true;
        return false;
    }

    public BlockState sample(Random random) {
        if (entries.size() == 1) return entries.get(0).state();
        double r = random.nextDouble() * totalWeight;
        double acc = 0.0;
        for (Entry e : entries) {
            acc += e.weight();
            if (r <= acc) return e.state();
        }
        return entries.get(entries.size() - 1).state();
    }

    public static SculptPattern parse(String input) throws IllegalArgumentException {
        if (input == null || input.trim().isEmpty()) {
            throw new IllegalArgumentException("未选择任何方块材质");
        }
        List<String> tokens = splitTopLevelCommas(input.trim());
        List<Entry> entries = new ArrayList<>(tokens.size());
        for (String raw : tokens) {
            String token = raw.trim();
            if (token.isEmpty()) continue;

            double weight = 100.0;
            int pctIdx = token.indexOf('%');
            if (pctIdx > 0) {
                String numStr = token.substring(0, pctIdx).trim();
                try {
                    weight = Math.max(0.01, Double.parseDouble(numStr));
                    token = token.substring(pctIdx + 1).trim();
                } catch (NumberFormatException ignored) {
                    // Treat as block string if prefix isn't a number
                }
            }
            BlockState state = parseSingleBlockState(token);
            entries.add(new Entry(state, weight));
        }
        if (entries.isEmpty()) {
            throw new IllegalArgumentException("无法解析材质: " + input);
        }
        return new SculptPattern(entries);
    }

    public static Predicate<BlockState> parseMask(String maskStr) throws IllegalArgumentException {
        if (maskStr == null || maskStr.trim().isEmpty()) {
            return st -> !st.isAir();
        }
        List<String> tokens = splitTopLevelCommas(maskStr.trim());
        List<Predicate<BlockState>> predicates = new ArrayList<>();
        for (String raw : tokens) {
            String token = raw.trim();
            if (token.isEmpty()) continue;
            if (token.equalsIgnoreCase("#air") || token.equalsIgnoreCase("air") || token.equalsIgnoreCase("minecraft:air")) {
                predicates.add(BlockState::isAir);
                continue;
            }
            if (token.equalsIgnoreCase("#existing") || token.equalsIgnoreCase("!air")) {
                predicates.add(st -> !st.isAir());
                continue;
            }
            if (token.contains("[")) {
                try {
                    BlockStateParser.BlockResult parsed = BlockStateParser.parseForBlock(
                            BuiltInRegistries.BLOCK.asLookup(), token, false);
                    Block targetBlock = parsed.blockState().getBlock();
                    Map<Property<?>, Comparable<?>> reqProps = parsed.properties();
                    predicates.add(st -> {
                        if (st.getBlock() != targetBlock) return false;
                        for (Map.Entry<Property<?>, Comparable<?>> e : reqProps.entrySet()) {
                            if (!st.hasProperty(e.getKey()) || !st.getValue(e.getKey()).equals(e.getValue())) {
                                return false;
                            }
                        }
                        return true;
                    });
                } catch (Exception e) {
                    throw new IllegalArgumentException("无法解析替换目标: " + token);
                }
            } else {
                Block block = resolveBlock(token);
                if (block == null) throw new IllegalArgumentException("找不到方块: " + token);
                predicates.add(st -> st.getBlock() == block);
            }
        }
        if (predicates.isEmpty()) return st -> !st.isAir();
        return st -> {
            for (Predicate<BlockState> p : predicates) {
                if (p.test(st)) return true;
            }
            return false;
        };
    }

    public static BlockState parseSingleBlockState(String token) throws IllegalArgumentException {
        if (token == null || token.trim().isEmpty()) {
            throw new IllegalArgumentException("方块名称为空");
        }
        String clean = token.trim();
        try {
            return BlockStateParser.parseForBlock(BuiltInRegistries.BLOCK.asLookup(), clean, false).blockState();
        } catch (Exception e) {
            Block b = resolveBlock(clean);
            if (b != null) return b.defaultBlockState();
            throw new IllegalArgumentException("无法识别的方块: " + clean);
        }
    }

    private static Block resolveBlock(String raw) {
        String id = raw.contains(":") ? raw : "minecraft:" + raw;
        ResourceLocation rl = ResourceLocation.tryParse(id);
        if (rl == null) return null;
        return ForgeRegistries.BLOCKS.getValue(rl);
    }

    /** Splits comma-separated items while ignoring commas inside [...] blockstate property lists. */
    private static List<String> splitTopLevelCommas(String input) {
        List<String> out = new ArrayList<>();
        int depth = 0;
        int start = 0;
        for (int i = 0; i < input.length(); i++) {
            char c = input.charAt(i);
            if (c == '[') depth++;
            else if (c == ']' && depth > 0) depth--;
            else if (c == ',' && depth == 0) {
                out.add(input.substring(start, i));
                start = i + 1;
            }
        }
        out.add(input.substring(start));
        return out;
    }
}
