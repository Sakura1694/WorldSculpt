package com.worldsculpt.client;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LightBlock;

import java.util.*;

/**
 * Offline Chinese dictionary & same-category BlockTags candidate recommender for
 * cross-version (MC 1.20.3 ~ 1.21.5+) and missing modded blocks in blueprints.
 *
 * - Translates 150+ post-1.20.1 vanilla blocks into official Chinese names & brief visual descriptions
 * - Provides automatic word-root Chinese reference labels for unknown modded blocks
 * - Dynamically queries 1.20.1 BlockTags + BuiltInRegistries so ALL vanilla & installed modded
 *   blocks of the matching category (planks, stairs, slabs, fences, flowers/bushes, lights, etc.)
 *   are offered to the player, with the closest color/material matches sorted to the top!
 */
public final class CrossVersionCatalog {
    private CrossVersionCatalog() {}

    public enum Category {
        PLANKS("木板"),
        LOGS("原木/木头"),
        STAIRS("楼梯"),
        SLABS("台阶/半砖"),
        FENCES("栅栏"),
        FENCE_GATES("栅栏门"),
        DOORS("门"),
        TRAPDOORS("活板门"),
        WALLS("墙/矮墙"),
        LEAVES("树叶"),
        SAPLINGS("树苗"),
        SIGNS("告示牌"),
        BUTTONS("按钮"),
        PRESSURE_PLATES("压力板"),
        BUSH_FLORA("灌木与花草"),
        CARPET_GROUND("地毯与地被"),
        LIGHTS("光源与灯具"),
        GRATES_BARS("格栅与栏杆"),
        COPPER("铜系方块"),
        BRICKS_STONE("砖块与石材"),
        STORAGE("箱子与容器"),
        GENERAL("通用方块");

        public final String label;
        Category(String label) { this.label = label; }
    }

    public record BlockMeta(String zhName, String desc, Category category, List<String> topPicks) {}

    private static final Map<String, BlockMeta> VANILLA_DICT = new LinkedHashMap<>();

    static {
        // === 1.20.3 / 1.20.4 ===
        put("short_grass", "矮草", "原草丛改名（1.20.3+）", Category.BUSH_FLORA, "minecraft:grass", "minecraft:fern");

        // === 1.21 Trial Chambers: Tuff family ===
        put("tuff_stairs", "凝灰岩楼梯", "灰绿色凝灰岩楼梯", Category.STAIRS, "minecraft:andesite_stairs", "minecraft:cobblestone_stairs", "minecraft:cobbled_deepslate_stairs");
        put("tuff_slab", "凝灰岩台阶", "灰绿色凝灰岩半砖", Category.SLABS, "minecraft:andesite_slab", "minecraft:cobblestone_slab", "minecraft:cobbled_deepslate_slab");
        put("tuff_wall", "凝灰岩墙", "灰绿色凝灰岩矮墙", Category.WALLS, "minecraft:andesite_wall", "minecraft:cobblestone_wall", "minecraft:cobbled_deepslate_wall");
        put("chiseled_tuff", "雕纹凝灰岩", "带纹路的灰绿凝灰岩装饰块", Category.BRICKS_STONE, "minecraft:tuff", "minecraft:chiseled_stone_bricks", "minecraft:chiseled_deepslate");
        put("polished_tuff", "磨制凝灰岩", "光滑灰绿色凝灰岩", Category.BRICKS_STONE, "minecraft:polished_andesite", "minecraft:tuff", "minecraft:polished_deepslate");
        put("polished_tuff_stairs", "磨制凝灰岩楼梯", "光滑灰绿凝灰岩楼梯", Category.STAIRS, "minecraft:polished_andesite_stairs", "minecraft:polished_deepslate_stairs");
        put("polished_tuff_slab", "磨制凝灰岩台阶", "光滑灰绿凝灰岩半砖", Category.SLABS, "minecraft:polished_andesite_slab", "minecraft:polished_deepslate_slab");
        put("polished_tuff_wall", "磨制凝灰岩墙", "光滑灰绿凝灰岩矮墙", Category.WALLS, "minecraft:andesite_wall", "minecraft:polished_deepslate_wall");
        put("tuff_bricks", "凝灰岩砖", "灰绿色砖块，试炼密室主材", Category.BRICKS_STONE, "minecraft:stone_bricks", "minecraft:deepslate_bricks", "minecraft:tuff");
        put("tuff_brick_stairs", "凝灰岩砖楼梯", "灰绿色砖楼梯", Category.STAIRS, "minecraft:stone_brick_stairs", "minecraft:deepslate_brick_stairs");
        put("tuff_brick_slab", "凝灰岩砖台阶", "灰绿色砖半砖", Category.SLABS, "minecraft:stone_brick_slab", "minecraft:deepslate_brick_slab");
        put("tuff_brick_wall", "凝灰岩砖墙", "灰绿色砖矮墙", Category.WALLS, "minecraft:stone_brick_wall", "minecraft:deepslate_brick_wall");
        put("chiseled_tuff_bricks", "雕纹凝灰岩砖", "带花纹的凝灰岩砖", Category.BRICKS_STONE, "minecraft:chiseled_stone_bricks", "minecraft:chiseled_deepslate", "minecraft:tuff");

        // === 1.21 Trial Chambers: Copper family (normal + oxidized + waxed) ===
        addCopperFamily("chiseled_copper", "雕纹铜块", "带方框浮雕的铜装饰块", Category.COPPER,
                "minecraft:cut_copper", "minecraft:exposed_cut_copper", "minecraft:weathered_cut_copper", "minecraft:oxidized_cut_copper");
        addCopperFamily("copper_grate", "铜格栅", "镂空透光网格铜块", Category.GRATES_BARS,
                "minecraft:iron_bars", "minecraft:cut_copper", "minecraft:oxidized_cut_copper", "minecraft:glass");
        addCopperFamily("copper_bulb", "铜灯", "红石可切换亮度的铜质灯具", Category.LIGHTS,
                "minecraft:redstone_lamp", "minecraft:ochre_froglight", "minecraft:shroomlight", "minecraft:glowstone", "minecraft:sea_lantern");
        addCopperFamily("copper_door", "铜门", "工业风铜质对开门", Category.DOORS,
                "minecraft:iron_door", "minecraft:acacia_door", "minecraft:warped_door");
        addCopperFamily("copper_trapdoor", "铜活板门", "铜质网格/工业风活板门", Category.TRAPDOORS,
                "minecraft:iron_trapdoor", "minecraft:acacia_trapdoor", "minecraft:warped_trapdoor");
        addCopperFamily("copper_chest", "铜箱子", "铜质储物箱（1.21.9+）", Category.STORAGE,
                "minecraft:chest", "minecraft:barrel", "minecraft:trapped_chest");
        addCopperFamily("copper_bars", "铜栏杆", "铜质金属栏杆（1.21.9+）", Category.GRATES_BARS,
                "minecraft:iron_bars", "minecraft:chain", "minecraft:copper_block");
        addCopperFamily("copper_chain", "铜链", "铜质金属锁链（1.21.9+）", Category.GRATES_BARS,
                "minecraft:chain", "minecraft:iron_bars");
        addCopperFamily("copper_lantern", "铜灯笼", "绿光/铜质悬挂灯笼（1.21.9+）", Category.LIGHTS,
                "minecraft:lantern", "minecraft:soul_lantern");

        put("copper_torch", "铜火把", "青绿色火焰铜火把", Category.LIGHTS, "minecraft:soul_torch", "minecraft:torch");
        put("copper_wall_torch", "墙上的铜火把", "墙挂式铜火把", Category.LIGHTS, "minecraft:soul_torch", "minecraft:torch");
        put("crafter", "合成器", "自动红石合成方块", Category.STORAGE, "minecraft:dropper", "minecraft:dispenser", "minecraft:crafting_table");
        put("trial_spawner", "试炼刷怪笼", "铜铁纹路装饰刷怪笼", Category.GRATES_BARS, "minecraft:spawner", "minecraft:iron_bars", "minecraft:deepslate_tiles");
        put("vault", "宝库", "铜铁装饰宝箱块", Category.STORAGE, "minecraft:barrel", "minecraft:chest", "minecraft:deepslate_tiles");
        put("heavy_core", "沉重核心", "小型深灰金属装饰方块", Category.BRICKS_STONE, "minecraft:polished_deepslate", "minecraft:cobbled_deepslate", "minecraft:anvil");

        // === 1.21.4 Pale Garden: Pale Oak, Moss, Eyeblossom, Resin ===
        put("pale_oak_log", "苍白橡木原木", "灰白色树皮原木", Category.LOGS, "minecraft:birch_log", "minecraft:stripped_birch_log", "minecraft:acacia_log");
        put("pale_oak_wood", "苍白橡木", "六面灰白树皮木块", Category.LOGS, "minecraft:birch_wood", "minecraft:acacia_wood");
        put("stripped_pale_oak_log", "去皮苍白橡木原木", "淡乳白色去皮原木", Category.LOGS, "minecraft:stripped_birch_log", "minecraft:quartz_pillar", "minecraft:bone_block");
        put("stripped_pale_oak_wood", "去皮苍白橡木", "六面淡乳白去皮木", Category.LOGS, "minecraft:stripped_birch_wood", "minecraft:smooth_quartz");
        put("pale_oak_planks", "苍白橡木木板", "淡灰白色木板", Category.PLANKS, "minecraft:birch_planks", "minecraft:oak_planks", "minecraft:cherry_planks");
        put("pale_oak_stairs", "苍白橡木楼梯", "淡灰白色木楼梯", Category.STAIRS, "minecraft:birch_stairs", "minecraft:quartz_stairs", "minecraft:oak_stairs");
        put("pale_oak_slab", "苍白橡木台阶", "淡灰白色木半砖", Category.SLABS, "minecraft:birch_slab", "minecraft:quartz_slab", "minecraft:oak_slab");
        put("pale_oak_fence", "苍白橡木栅栏", "淡灰白色木栅栏", Category.FENCES, "minecraft:birch_fence", "minecraft:oak_fence");
        put("pale_oak_fence_gate", "苍白橡木栅栏门", "淡灰白色木栅栏门", Category.FENCE_GATES, "minecraft:birch_fence_gate", "minecraft:oak_fence_gate");
        put("pale_oak_door", "苍白橡木门", "淡灰白色木门", Category.DOORS, "minecraft:birch_door", "minecraft:iron_door", "minecraft:oak_door");
        put("pale_oak_trapdoor", "苍白橡木活板门", "淡灰白色木活板门", Category.TRAPDOORS, "minecraft:birch_trapdoor", "minecraft:iron_trapdoor", "minecraft:oak_trapdoor");
        put("pale_oak_button", "苍白橡木按钮", "淡灰白色木按钮", Category.BUTTONS, "minecraft:birch_button", "minecraft:stone_button");
        put("pale_oak_pressure_plate", "苍白橡木压力板", "淡灰白色木压力板", Category.PRESSURE_PLATES, "minecraft:birch_pressure_plate", "minecraft:heavy_weighted_pressure_plate");
        put("pale_oak_sign", "苍白橡木告示牌", "淡灰白色木告示牌", Category.SIGNS, "minecraft:birch_sign", "minecraft:oak_sign");
        put("pale_oak_wall_sign", "墙上的苍白橡木告示牌", "墙挂苍白橡木告示牌", Category.SIGNS, "minecraft:birch_sign", "minecraft:oak_sign");
        put("pale_oak_hanging_sign", "悬挂式苍白橡木告示牌", "淡灰白色悬挂告示牌", Category.SIGNS, "minecraft:birch_hanging_sign", "minecraft:oak_hanging_sign");
        put("pale_oak_wall_hanging_sign", "墙上的悬挂式苍白橡木告示牌", "墙挂式苍白橡木悬挂告示牌", Category.SIGNS, "minecraft:birch_hanging_sign", "minecraft:oak_hanging_sign");
        put("pale_oak_leaves", "苍白橡木树叶", "灰白色调树叶", Category.LEAVES, "minecraft:birch_leaves", "minecraft:azalea_leaves", "minecraft:oak_leaves");
        put("pale_oak_sapling", "苍白橡木树苗", "灰白色树苗", Category.SAPLINGS, "minecraft:birch_sapling", "minecraft:oak_sapling");
        put("potted_pale_oak_sapling", "苍白橡木树苗盆栽", "花盆里的苍白橡木树苗", Category.BUSH_FLORA, "minecraft:potted_birch_sapling", "minecraft:flower_pot");
        put("pale_moss_block", "苍白苔藓块", "灰绿苍白色苔藓块", Category.CARPET_GROUND, "minecraft:moss_block", "minecraft:light_gray_wool", "minecraft:clay");
        put("pale_moss_carpet", "苍白苔藓地毯", "浅灰白色薄苔藓地毯", Category.CARPET_GROUND, "minecraft:moss_carpet", "minecraft:light_gray_carpet", "minecraft:snow");
        put("pale_hanging_moss", "垂须苍白苔藓", "下垂的淡灰白色丝状苔藓", Category.BUSH_FLORA, "minecraft:glow_lichen", "minecraft:vine", "minecraft:hanging_roots");
        put("open_eyeblossom", "张开的眼眸花", "夜间发出橙色微光的小花", Category.BUSH_FLORA, "minecraft:torchflower", "minecraft:orange_tulip", "minecraft:dandelion");
        put("closed_eyeblossom", "闭合的眼眸花", "灰白色闭合花苞", Category.BUSH_FLORA, "minecraft:lily_of_the_valley", "minecraft:azure_bluet", "minecraft:white_tulip");
        put("potted_open_eyeblossom", "张开的眼眸花盆栽", "花盆里的橙光花", Category.BUSH_FLORA, "minecraft:potted_torchflower", "minecraft:flower_pot");
        put("potted_closed_eyeblossom", "闭合的眼眸花盆栽", "花盆里的灰白花苞", Category.BUSH_FLORA, "minecraft:potted_lily_of_the_valley", "minecraft:flower_pot");
        put("creaking_heart", "嘎枝之心", "带橙色纹理核心的苍白原木", Category.LOGS, "minecraft:stripped_acacia_log", "minecraft:birch_log", "minecraft:shroomlight");

        put("resin_clump", "树脂团", "贴面附着的橙红色树脂薄层", Category.CARPET_GROUND, "minecraft:glow_lichen", "minecraft:orange_carpet");
        put("resin_block", "树脂块", "明亮橙红色块体", Category.BRICKS_STONE, "minecraft:orange_terracotta", "minecraft:red_sandstone", "minecraft:orange_concrete");
        put("resin_bricks", "树脂砖", "鲜明橙红/赤陶色砖块", Category.BRICKS_STONE, "minecraft:bricks", "minecraft:orange_terracotta", "minecraft:cut_red_sandstone");
        put("resin_brick_stairs", "树脂砖楼梯", "橙红色砖楼梯", Category.STAIRS, "minecraft:brick_stairs", "minecraft:red_sandstone_stairs", "minecraft:acacia_stairs");
        put("resin_brick_slab", "树脂砖台阶", "橙红色砖半砖", Category.SLABS, "minecraft:brick_slab", "minecraft:red_sandstone_slab", "minecraft:acacia_slab");
        put("resin_brick_wall", "树脂砖墙", "橙红色砖矮墙", Category.WALLS, "minecraft:brick_wall", "minecraft:red_sandstone_wall");
        put("chiseled_resin_bricks", "雕纹树脂砖", "带雕纹的橙红色砖块", Category.BRICKS_STONE, "minecraft:chiseled_red_sandstone", "minecraft:bricks");

        // === 1.21.5 Spring to Life ===
        put("firefly_bush", "萤火虫灌木丛", "夜间周围飘散发光萤火虫粒子的小灌木", Category.BUSH_FLORA, "minecraft:flowering_azalea", "minecraft:azalea", "minecraft:fern", "minecraft:glow_lichen", "minecraft:spore_blossom");
        put("bush", "灌木", "矮小浓密的绿色灌木丛", Category.BUSH_FLORA, "minecraft:azalea", "minecraft:fern", "minecraft:grass", "minecraft:oak_leaves");
        put("wildflowers", "野花", "类似粉红花簇的黄白色地被小花", Category.BUSH_FLORA, "minecraft:pink_petals", "minecraft:dandelion", "minecraft:oxeye_daisy", "minecraft:azure_bluet");
        put("leaf_litter", "枯落叶", "铺在地面上的秋日枯黄落叶薄层", Category.CARPET_GROUND, "minecraft:brown_carpet", "minecraft:orange_carpet", "minecraft:moss_carpet", "minecraft:pink_petals");
        put("short_dry_grass", "矮干草", "荒漠/草原枯黄色矮草", Category.BUSH_FLORA, "minecraft:dead_bush", "minecraft:grass", "minecraft:fern");
        put("tall_dry_grass", "高干草", "枯黄色高草丛", Category.BUSH_FLORA, "minecraft:tall_grass", "minecraft:dead_bush", "minecraft:large_fern");
        put("cactus_flower", "仙人掌花", "长在仙人掌顶部的粉红色花朵", Category.BUSH_FLORA, "minecraft:pink_tulip", "minecraft:pink_petals", "minecraft:peony");
        put("dried_ghast", "风干恶魂", "小型白色方形生物装饰块", Category.BRICKS_STONE, "minecraft:bone_block", "minecraft:quartz_block", "minecraft:white_wool");

        // === 1.21.9+ Wooden Shelves ===
        for (String[] wood : new String[][]{
                {"oak", "橡木"}, {"spruce", "云杉木"}, {"birch", "白桦木"}, {"jungle", "丛林木"},
                {"acacia", "金合欢木"}, {"dark_oak", "深色橡木"}, {"mangrove", "红树木"},
                {"cherry", "樱花木"}, {"bamboo", "竹"}, {"crimson", "绯红木"},
                {"warped", "诡异木"}, {"pale_oak", "苍白橡木"}
        }) {
            String fallback = wood[0].equals("pale_oak") ? "minecraft:birch_trapdoor" : ("minecraft:" + wood[0] + "_trapdoor");
            put(wood[0] + "_shelf", wood[1] + "架子", "展示物品的木质置物架（1.21.9+）", Category.STORAGE,
                    "minecraft:chiseled_bookshelf", "minecraft:bookshelf", fallback);
        }
    }

    private static void addCopperFamily(String base, String zhBase, String desc, Category cat, String... picks) {
        String[][] prefixes = {
                {"", ""}, {"exposed_", "斑驳的"}, {"weathered_", "锈蚀的"}, {"oxidized_", "氧化的"},
                {"waxed_", "涂蜡"}, {"waxed_exposed_", "涂蜡斑驳"}, {"waxed_weathered_", "涂蜡锈蚀"}, {"waxed_oxidized_", "涂蜡氧化"}
        };
        for (String[] p : prefixes) {
            put(p[0] + base, p[1] + zhBase, desc, cat, picks);
        }
    }

    private static void put(String path, String zhName, String desc, Category cat, String... topPicks) {
        VANILLA_DICT.put("minecraft:" + path, new BlockMeta(zhName, desc, cat, List.of(topPicks)));
    }

    private static final Map<String, String> WORD_ROOTS = new LinkedHashMap<>();
    static {
        // Materials & wood colors
        WORD_ROOTS.put("pale", "苍白"); WORD_ROOTS.put("dark", "深色"); WORD_ROOTS.put("light", "浅色");
        WORD_ROOTS.put("oak", "橡木"); WORD_ROOTS.put("spruce", "云杉"); WORD_ROOTS.put("birch", "白桦");
        WORD_ROOTS.put("jungle", "丛林"); WORD_ROOTS.put("acacia", "金合欢"); WORD_ROOTS.put("cherry", "樱花");
        WORD_ROOTS.put("mangrove", "红树"); WORD_ROOTS.put("bamboo", "竹"); WORD_ROOTS.put("crimson", "绯红");
        WORD_ROOTS.put("warped", "诡异"); WORD_ROOTS.put("copper", "铜"); WORD_ROOTS.put("iron", "铁");
        WORD_ROOTS.put("gold", "金"); WORD_ROOTS.put("brass", "黄铜"); WORD_ROOTS.put("steel", "钢");
        WORD_ROOTS.put("stone", "石"); WORD_ROOTS.put("cobble", "圆石"); WORD_ROOTS.put("deepslate", "深板岩");
        WORD_ROOTS.put("tuff", "凝灰岩"); WORD_ROOTS.put("andesite", "安山岩"); WORD_ROOTS.put("diorite", "闪长岩");
        WORD_ROOTS.put("granite", "花岗岩"); WORD_ROOTS.put("quartz", "石英"); WORD_ROOTS.put("marble", "大理石");
        WORD_ROOTS.put("resin", "树脂"); WORD_ROOTS.put("moss", "苔藓"); WORD_ROOTS.put("glass", "玻璃");
        WORD_ROOTS.put("wood", "木"); WORD_ROOTS.put("stripped", "去皮"); WORD_ROOTS.put("polished", "磨制");
        WORD_ROOTS.put("chiseled", "雕纹"); WORD_ROOTS.put("waxed", "涂蜡"); WORD_ROOTS.put("oxidized", "氧化");
        WORD_ROOTS.put("weathered", "锈蚀"); WORD_ROOTS.put("exposed", "斑驳");
        // Colors
        WORD_ROOTS.put("white", "白"); WORD_ROOTS.put("black", "黑"); WORD_ROOTS.put("red", "红");
        WORD_ROOTS.put("blue", "蓝"); WORD_ROOTS.put("green", "绿"); WORD_ROOTS.put("yellow", "黄");
        WORD_ROOTS.put("orange", "橙"); WORD_ROOTS.put("pink", "粉"); WORD_ROOTS.put("purple", "紫");
        WORD_ROOTS.put("cyan", "青"); WORD_ROOTS.put("brown", "棕"); WORD_ROOTS.put("gray", "灰");
        // Shapes / structures
        WORD_ROOTS.put("planks", "木板"); WORD_ROOTS.put("log", "原木"); WORD_ROOTS.put("stairs", "楼梯");
        WORD_ROOTS.put("slab", "台阶"); WORD_ROOTS.put("wall", "墙"); WORD_ROOTS.put("fence", "栅栏");
        WORD_ROOTS.put("gate", "栅栏门"); WORD_ROOTS.put("door", "门"); WORD_ROOTS.put("trapdoor", "活板门");
        WORD_ROOTS.put("bricks", "砖"); WORD_ROOTS.put("brick", "砖"); WORD_ROOTS.put("tiles", "瓦砖");
        WORD_ROOTS.put("roof", "屋顶"); WORD_ROOTS.put("window", "窗户"); WORD_ROOTS.put("shutter", "百叶窗");
        WORD_ROOTS.put("pillar", "柱"); WORD_ROOTS.put("beam", "梁"); WORD_ROOTS.put("lamp", "灯");
        WORD_ROOTS.put("lantern", "灯笼"); WORD_ROOTS.put("torch", "火把"); WORD_ROOTS.put("bulb", "灯");
        WORD_ROOTS.put("grate", "格栅"); WORD_ROOTS.put("bars", "栏杆"); WORD_ROOTS.put("chain", "链");
        WORD_ROOTS.put("bush", "灌木"); WORD_ROOTS.put("flower", "花"); WORD_ROOTS.put("flowers", "花");
        WORD_ROOTS.put("leaves", "树叶"); WORD_ROOTS.put("sapling", "树苗"); WORD_ROOTS.put("grass", "草");
        WORD_ROOTS.put("carpet", "地毯"); WORD_ROOTS.put("chest", "箱子"); WORD_ROOTS.put("shelf", "架子");
        WORD_ROOTS.put("table", "桌"); WORD_ROOTS.put("chair", "椅"); WORD_ROOTS.put("sign", "告示牌");
        WORD_ROOTS.put("button", "按钮"); WORD_ROOTS.put("plate", "压力板"); WORD_ROOTS.put("casing", "机壳");
        WORD_ROOTS.put("pane", "板"); WORD_ROOTS.put("block", "块");
    }

    /** Looks up full Chinese metadata & category for any missing block ID (vanilla 1.20.3+ or modded). */
    public static BlockMeta describe(String rawId) {
        if (rawId == null || rawId.isEmpty()) {
            return new BlockMeta("未知方块", "无方块 ID", Category.GENERAL, List.of("minecraft:stone"));
        }
        String norm = rawId.contains(":") ? rawId.toLowerCase(Locale.ROOT) : ("minecraft:" + rawId.toLowerCase(Locale.ROOT));
        BlockMeta known = VANILLA_DICT.get(norm);
        if (known != null) return known;

        int colon = norm.indexOf(':');
        String ns = colon > 0 ? norm.substring(0, colon) : "minecraft";
        String path = colon > 0 ? norm.substring(colon + 1) : norm;

        Category cat = inferCategoryFromPath(path);
        StringBuilder zh = new StringBuilder();
        String[] tokens = path.split("_");
        int hits = 0;
        for (String tok : tokens) {
            String mapped = WORD_ROOTS.get(tok);
            if (mapped != null) {
                if (zh.length() > 0 && hits > 0) zh.append("·");
                zh.append(mapped);
                hits++;
            }
        }
        String name = hits > 0 ? zh.toString() : path;
        String desc = "minecraft".equals(ns)
                ? ("高版本原版方块（推断品类: " + cat.label + "）")
                : ("未安装模组 [" + ns + "] 方块（按词根推断: " + cat.label + "）");
        return new BlockMeta(name, desc, cat, List.of());
    }

    public static Category inferCategoryFromPath(String path) {
        if (path.contains("trapdoor")) return Category.TRAPDOORS;
        if (path.contains("fence_gate")) return Category.FENCE_GATES;
        if (path.contains("fence")) return Category.FENCES;
        if (path.contains("door")) return Category.DOORS;
        if (path.contains("stairs")) return Category.STAIRS;
        if (path.contains("slab")) return Category.SLABS;
        if (path.contains("planks")) return Category.PLANKS;
        if (path.contains("log") || path.contains("wood") || path.contains("stem") || path.contains("hyphae")) return Category.LOGS;
        if (path.contains("sign")) return Category.SIGNS;
        if (path.contains("button")) return Category.BUTTONS;
        if (path.contains("pressure_plate")) return Category.PRESSURE_PLATES;
        if (path.contains("wall")) return Category.WALLS;
        if (path.contains("leaves") || path.contains("foliage")) return Category.LEAVES;
        if (path.contains("sapling")) return Category.SAPLINGS;
        if (path.contains("lamp") || path.contains("lantern") || path.contains("torch") || path.contains("bulb") || path.contains("light")) return Category.LIGHTS;
        if (path.contains("grate") || path.contains("bars") || path.contains("chain") || path.contains("pane")) return Category.GRATES_BARS;
        if (path.contains("carpet") || path.contains("litter") || path.contains("moss_carpet")) return Category.CARPET_GROUND;
        if (path.contains("bush") || path.contains("flower") || path.contains("grass") || path.contains("fern") || path.contains("moss") || path.contains("vine") || path.contains("blossom")) return Category.BUSH_FLORA;
        if (path.contains("chest") || path.contains("barrel") || path.contains("shelf") || path.contains("crate") || path.contains("cabinet") || path.contains("vault")) return Category.STORAGE;
        if (path.contains("copper")) return Category.COPPER;
        if (path.contains("brick") || path.contains("stone") || path.contains("tuff") || path.contains("slate") || path.contains("tile") || path.contains("roof")) return Category.BRICKS_STONE;
        return Category.GENERAL;
    }

    /**
     * Returns ALL real 1.20.1 blocks (vanilla + installed mods!) belonging to the same building category,
     * with the closest recommended picks placed at the very front!
     */
    public static List<String> getCategoryCandidates(String rawMissingId) {
        BlockMeta meta = describe(rawMissingId);
        LinkedHashSet<String> out = new LinkedHashSet<>();

        // 1. Add saved user preference first (if valid in 1.20.1)
        String saved = PaletteStorage.get().crossVersionRemaps != null
                ? PaletteStorage.get().crossVersionRemaps.get(rawMissingId) : null;
        if (saved != null && !saved.isEmpty() && isValidCandidate(saved)) {
            out.add(saved);
        }

        // 2. Add top curated picks first
        for (String pick : meta.topPicks()) {
            if (isValidCandidate(pick)) out.add(pick);
        }

        // 3. Collect ALL matching blocks from 1.20.1 registries via BlockTags + Java class / path fallback (includes modded blocks even without tags!)
        TagKey<Block> tag = tagForCategory(meta.category());
        if (tag != null) {
            for (Block b : BuiltInRegistries.BLOCK) {
                if (!isPlayableCandidate(b)) continue;
                ResourceLocation key = BuiltInRegistries.BLOCK.getKey(b);
                if (key == null) continue;
                if (b.defaultBlockState().is(tag) || matchesCategoryFallback(b, key.getPath(), meta.category())) {
                    out.add(key.toString());
                }
            }
        } else {
            collectCustomCategory(meta.category(), out);
        }

        return new ArrayList<>(out);
    }

    private static boolean matchesCategoryFallback(Block b, String path, Category cat) {
        return switch (cat) {
            case PLANKS -> path.endsWith("_planks");
            case LOGS -> b instanceof net.minecraft.world.level.block.RotatedPillarBlock
                    && (path.endsWith("_log") || path.endsWith("_wood") || path.endsWith("_stem") || path.endsWith("_hyphae"));
            case STAIRS -> b instanceof net.minecraft.world.level.block.StairBlock || path.endsWith("_stairs");
            case SLABS -> b instanceof net.minecraft.world.level.block.SlabBlock || path.endsWith("_slab");
            case FENCES -> b instanceof net.minecraft.world.level.block.FenceBlock || path.endsWith("_fence");
            case FENCE_GATES -> b instanceof net.minecraft.world.level.block.FenceGateBlock || path.endsWith("_fence_gate");
            case DOORS -> b instanceof net.minecraft.world.level.block.DoorBlock || path.endsWith("_door");
            case TRAPDOORS -> b instanceof net.minecraft.world.level.block.TrapDoorBlock || path.endsWith("_trapdoor");
            case WALLS -> b instanceof net.minecraft.world.level.block.WallBlock || path.endsWith("_wall");
            case LEAVES -> b instanceof net.minecraft.world.level.block.LeavesBlock || path.endsWith("_leaves");
            case SAPLINGS -> b instanceof net.minecraft.world.level.block.SaplingBlock || path.endsWith("_sapling");
            case SIGNS -> b instanceof net.minecraft.world.level.block.SignBlock || path.endsWith("_sign");
            case BUTTONS -> b instanceof net.minecraft.world.level.block.ButtonBlock || path.endsWith("_button");
            case PRESSURE_PLATES -> b instanceof net.minecraft.world.level.block.BasePressurePlateBlock || path.endsWith("_pressure_plate");
            default -> false;
        };
    }

    private static TagKey<Block> tagForCategory(Category cat) {
        return switch (cat) {
            case PLANKS -> BlockTags.PLANKS;
            case LOGS -> BlockTags.LOGS;
            case STAIRS -> BlockTags.STAIRS;
            case SLABS -> BlockTags.SLABS;
            case FENCES -> BlockTags.FENCES;
            case FENCE_GATES -> BlockTags.FENCE_GATES;
            case DOORS -> BlockTags.DOORS;
            case TRAPDOORS -> BlockTags.TRAPDOORS;
            case WALLS -> BlockTags.WALLS;
            case LEAVES -> BlockTags.LEAVES;
            case SAPLINGS -> BlockTags.SAPLINGS;
            case SIGNS -> BlockTags.ALL_SIGNS;
            case BUTTONS -> BlockTags.BUTTONS;
            case PRESSURE_PLATES -> BlockTags.PRESSURE_PLATES;
            default -> null;
        };
    }

    private static void collectCustomCategory(Category cat, LinkedHashSet<String> out) {
        switch (cat) {
            case BUSH_FLORA -> {
                for (String s : List.of(
                        "minecraft:flowering_azalea", "minecraft:azalea", "minecraft:fern", "minecraft:large_fern",
                        "minecraft:grass", "minecraft:tall_grass", "minecraft:dead_bush", "minecraft:sweet_berry_bush",
                        "minecraft:glow_lichen", "minecraft:spore_blossom", "minecraft:hanging_roots", "minecraft:vine",
                        "minecraft:pink_petals", "minecraft:moss_block", "minecraft:moss_carpet"
                )) if (isValidCandidate(s)) out.add(s);
                for (Block b : BuiltInRegistries.BLOCK) {
                    var st = b.defaultBlockState();
                    if ((st.is(BlockTags.FLOWERS) || st.is(BlockTags.SAPLINGS)) && isPlayableCandidate(b)) {
                        ResourceLocation key = BuiltInRegistries.BLOCK.getKey(b);
                        if (key != null) out.add(key.toString());
                    }
                }
            }
            case CARPET_GROUND -> {
                for (String s : List.of(
                        "minecraft:moss_carpet", "minecraft:snow", "minecraft:pink_petals", "minecraft:glow_lichen",
                        "minecraft:moss_block"
                )) if (isValidCandidate(s)) out.add(s);
                for (Block b : BuiltInRegistries.BLOCK) {
                    if (b.defaultBlockState().is(BlockTags.WOOL_CARPETS) && isPlayableCandidate(b)) {
                        ResourceLocation key = BuiltInRegistries.BLOCK.getKey(b);
                        if (key != null) out.add(key.toString());
                    }
                }
            }
            case LIGHTS -> {
                for (String s : List.of(
                        "minecraft:lantern", "minecraft:soul_lantern", "minecraft:redstone_lamp",
                        "minecraft:shroomlight", "minecraft:glowstone", "minecraft:sea_lantern",
                        "minecraft:ochre_froglight", "minecraft:verdant_froglight", "minecraft:pearlescent_froglight",
                        "minecraft:end_rod", "minecraft:torch", "minecraft:soul_torch", "minecraft:jack_o_lantern"
                )) if (isValidCandidate(s)) out.add(s);
                for (Block b : BuiltInRegistries.BLOCK) {
                    if (b.defaultBlockState().getLightEmission() >= 8 && !(b instanceof LightBlock) && isPlayableCandidate(b)) {
                        ResourceLocation key = BuiltInRegistries.BLOCK.getKey(b);
                        if (key != null) out.add(key.toString());
                    }
                }
            }
            case GRATES_BARS -> {
                for (String s : List.of(
                        "minecraft:iron_bars", "minecraft:chain", "minecraft:glass", "minecraft:tinted_glass",
                        "minecraft:glass_pane", "minecraft:scaffolding", "minecraft:cut_copper",
                        "minecraft:exposed_cut_copper", "minecraft:weathered_cut_copper", "minecraft:oxidized_cut_copper"
                )) if (isValidCandidate(s)) out.add(s);
                for (Block b : BuiltInRegistries.BLOCK) {
                    ResourceLocation key = BuiltInRegistries.BLOCK.getKey(b);
                    if (key != null && (key.getPath().contains("glass_pane") || key.getPath().contains("bars")
                            || key.getPath().contains("chain") || key.getPath().contains("grate")) && isPlayableCandidate(b)) {
                        out.add(key.toString());
                    }
                }
            }
            case COPPER -> {
                for (Block b : BuiltInRegistries.BLOCK) {
                    ResourceLocation key = BuiltInRegistries.BLOCK.getKey(b);
                    if (key != null && key.getPath().contains("copper") && !key.getPath().contains("ore") && isPlayableCandidate(b)) {
                        out.add(key.toString());
                    }
                }
            }
            case BRICKS_STONE -> {
                for (String s : List.of(
                        "minecraft:stone_bricks", "minecraft:mossy_stone_bricks", "minecraft:cracked_stone_bricks",
                        "minecraft:chiseled_stone_bricks", "minecraft:deepslate_bricks", "minecraft:deepslate_tiles",
                        "minecraft:polished_deepslate", "minecraft:tuff", "minecraft:polished_andesite",
                        "minecraft:polished_diorite", "minecraft:polished_granite", "minecraft:bricks",
                        "minecraft:mud_bricks", "minecraft:prismarine_bricks", "minecraft:polished_blackstone_bricks",
                        "minecraft:quartz_bricks", "minecraft:end_stone_bricks", "minecraft:nether_bricks",
                        "minecraft:red_nether_bricks", "minecraft:smooth_stone", "minecraft:calcite"
                )) if (isValidCandidate(s)) out.add(s);
                for (Block b : BuiltInRegistries.BLOCK) {
                    ResourceLocation key = BuiltInRegistries.BLOCK.getKey(b);
                    if (key != null && (key.getPath().contains("brick") || key.getPath().contains("polished_"))
                            && !key.getPath().contains("stairs") && !key.getPath().contains("slab")
                            && !key.getPath().contains("wall") && isPlayableCandidate(b)) {
                        out.add(key.toString());
                    }
                }
            }
            case STORAGE -> {
                for (String s : List.of(
                        "minecraft:chest", "minecraft:barrel", "minecraft:trapped_chest", "minecraft:ender_chest",
                        "minecraft:bookshelf", "minecraft:chiseled_bookshelf", "minecraft:dropper",
                        "minecraft:dispenser", "minecraft:crafting_table", "minecraft:loom", "minecraft:cartography_table"
                )) if (isValidCandidate(s)) out.add(s);
            }
            default -> {
                for (String s : List.of(
                        "minecraft:stone", "minecraft:stone_bricks", "minecraft:oak_planks", "minecraft:spruce_planks",
                        "minecraft:birch_planks", "minecraft:cobblestone", "minecraft:deepslate_bricks",
                        "minecraft:white_concrete", "minecraft:glass", "minecraft:moss_block", "minecraft:lantern"
                )) if (isValidCandidate(s)) out.add(s);
            }
        }
    }

    private static boolean isValidCandidate(String id) {
        ResourceLocation rl = ResourceLocation.tryParse(id);
        if (rl == null || !BuiltInRegistries.BLOCK.containsKey(rl)) return false;
        return isPlayableCandidate(BuiltInRegistries.BLOCK.get(rl));
    }

    private static boolean isPlayableCandidate(Block b) {
        return b != null && b != Blocks.AIR && b.asItem() != Items.AIR;
    }

    /** Returns the single best default replacement ID (saved preference > top pick > first category candidate). */
    public static String getBestRecommended(String rawMissingId) {
        List<String> cands = getCategoryCandidates(rawMissingId);
        return cands.isEmpty() ? "minecraft:stone" : cands.get(0);
    }
}
