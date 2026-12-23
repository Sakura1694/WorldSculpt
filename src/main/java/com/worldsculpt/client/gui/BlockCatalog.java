package com.worldsculpt.client.gui;

import com.worldsculpt.client.PinyinHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraftforge.registries.ForgeRegistries;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Indexed client-side catalog of all registered blocks (vanilla + all mods on the server),
 * with verified full-Pinyin relevance-ranked search and architectural family suggestions.
 */
public final class BlockCatalog {
    public record BlockEntry(
            String id,
            String idLower,
            String namespace,
            String path,
            Block block,
            ItemStack icon,
            String displayName,
            String displayNameLower,
            String[][] pinyinSyllableOpts,
            String familyKey
    ) {}

    private record ScoredEntry(BlockEntry entry, int score) {}

    private static final String[] PINNED_IDS = {
            "minecraft:air",
            "minecraft:water",
            "minecraft:grass_block",
            "minecraft:stone",
            "minecraft:stone_bricks",
            "minecraft:oak_planks",
            "minecraft:glass",
            "minecraft:barrier"
    };

    private static final String[] SUFFIXES = {
            "_stairs", "_slab", "_wall", "_fence_gate", "_fence", "_door", "_trapdoor",
            "_button", "_pressure_plate", "_planks", "_log", "_wood", "_bricks", "_brick",
            "_tiles", "_tile", "_pillar", "_block", "_glass_pane", "_glass", "_wool",
            "_carpet", "_concrete_powder", "_concrete", "_terracotta", "_leaves", "_sign"
    };

    private static final String[] PREFIXES = {
            "mossy_", "cracked_", "chiseled_", "polished_", "smooth_", "cut_",
            "stripped_", "waxed_", "oxidized_", "weathered_", "exposed_", "infested_", "cobbled_"
    };

    private static List<BlockEntry> ALL_ENTRIES = null;
    private static List<String> NAMESPACES = null;
    private static String LAST_LANG = "";

    private BlockCatalog() {}

    public static void ensureBuilt(String langCode) {
        if (ALL_ENTRIES != null && langCode.equals(LAST_LANG)) return;
        LAST_LANG = langCode;
        PinyinHelper.ensureLoaded();

        List<BlockEntry> entries = new ArrayList<>();
        Set<String> nsSet = new LinkedHashSet<>();
        nsSet.add("");
        nsSet.add("minecraft");

        for (Block block : ForgeRegistries.BLOCKS.getValues()) {
            ResourceLocation key = ForgeRegistries.BLOCKS.getKey(block);
            if (key == null) continue;
            String id = key.toString();
            Item item = block.asItem();

            boolean isSpecial = block == Blocks.AIR || block == Blocks.WATER || block == Blocks.LAVA || block == Blocks.BARRIER;
            if (item == Items.AIR && !isSpecial) continue;

            ItemStack icon;
            if (block == Blocks.WATER) icon = new ItemStack(Items.WATER_BUCKET);
            else if (block == Blocks.LAVA) icon = new ItemStack(Items.LAVA_BUCKET);
            else if (block == Blocks.AIR) icon = ItemStack.EMPTY;
            else icon = new ItemStack(item);

            String display = block.getName().getString();
            String displayLower = PinyinHelper.lower(display);
            String[][] sylOpts = PinyinHelper.toSyllableOptions(display);
            String family = extractFamilyKey(key.getPath());

            entries.add(new BlockEntry(
                    id,
                    id.toLowerCase(Locale.ROOT),
                    key.getNamespace(),
                    key.getPath(),
                    block,
                    icon,
                    display,
                    displayLower,
                    sylOpts,
                    family
            ));
            nsSet.add(key.getNamespace());
        }

        entries.sort(Comparator
                .comparing((BlockEntry e) -> !e.namespace().equals("minecraft"))
                .thenComparing(BlockEntry::namespace)
                .thenComparing(BlockEntry::path));

        ALL_ENTRIES = entries;
        NAMESPACES = new ArrayList<>(nsSet);
    }

    public static List<String> getNamespaces(String langCode) {
        ensureBuilt(langCode);
        return NAMESPACES;
    }

    public static List<BlockEntry> getPinned(String langCode) {
        ensureBuilt(langCode);
        List<BlockEntry> out = new ArrayList<>(PINNED_IDS.length);
        for (String id : PINNED_IDS) {
            BlockEntry e = findById(langCode, id);
            if (e != null) out.add(e);
        }
        return out;
    }

    public static BlockEntry findById(String langCode, String blockId) {
        ensureBuilt(langCode);
        if (blockId == null) return null;
        for (BlockEntry e : ALL_ENTRIES) {
            if (e.id().equals(blockId)) return e;
        }
        return null;
    }

    public static List<BlockEntry> search(String langCode, String query, String modFilter) {
        ensureBuilt(langCode);
        String q = PinyinHelper.lower(query == null ? "" : query.trim());
        if (q.isEmpty()) {
            List<BlockEntry> res = new ArrayList<>();
            for (BlockEntry e : ALL_ENTRIES) {
                if (modFilter != null && !modFilter.isEmpty() && !e.namespace().equals(modFilter)) continue;
                res.add(e);
            }
            return res;
        }

        List<ScoredEntry> scored = new ArrayList<>();
        for (BlockEntry e : ALL_ENTRIES) {
            if (modFilter != null && !modFilter.isEmpty() && !e.namespace().equals(modFilter)) continue;
            int sc = PinyinHelper.matchScore(q, e.displayNameLower(), e.pinyinSyllableOpts(), e.idLower());
            if (sc > 0) scored.add(new ScoredEntry(e, sc));
        }
        scored.sort(Comparator.comparingInt(ScoredEntry::score).reversed());

        List<BlockEntry> res = new ArrayList<>(scored.size());
        for (ScoredEntry s : scored) res.add(s.entry());
        return res;
    }

    public static List<BlockEntry> getRelatedBlocks(String langCode, String blockId, int limit) {
        ensureBuilt(langCode);
        BlockEntry base = findById(langCode, blockId);
        if (base == null) return List.of();
        String fam = base.familyKey();
        if (fam.isEmpty()) return List.of();

        List<BlockEntry> exactFamily = new ArrayList<>();
        List<BlockEntry> partialFamily = new ArrayList<>();

        for (BlockEntry e : ALL_ENTRIES) {
            if (e.id().equals(base.id())) continue;
            if (e.familyKey().equals(fam)) {
                exactFamily.add(e);
            } else if (fam.length() >= 4 && (e.path().contains(fam) || fam.contains(e.familyKey()) && e.familyKey().length() >= 4)) {
                partialFamily.add(e);
            }
        }

        List<BlockEntry> combined = new ArrayList<>(limit);
        for (BlockEntry e : exactFamily) {
            if (combined.size() >= limit) break;
            combined.add(e);
        }
        for (BlockEntry e : partialFamily) {
            if (combined.size() >= limit) break;
            combined.add(e);
        }
        return combined;
    }

    private static String extractFamilyKey(String path) {
        String s = path;
        boolean changed = true;
        while (changed) {
            changed = false;
            for (String pre : PREFIXES) {
                if (s.startsWith(pre) && s.length() > pre.length() + 2) {
                    s = s.substring(pre.length());
                    changed = true;
                }
            }
            for (String suf : SUFFIXES) {
                if (s.endsWith(suf) && s.length() > suf.length() + 2) {
                    s = s.substring(0, s.length() - suf.length());
                    changed = true;
                }
            }
        }
        return s;
    }
}
