package com.worldsculpt.client;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.worldsculpt.WorldSculptMod;
import net.minecraftforge.fml.loading.FMLPaths;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

public final class PaletteStorage {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final int MAX_RECENTS = 16;

    public static class WeightedBlock {
        public String blockId;
        public double weight;

        public WeightedBlock() {}

        public WeightedBlock(String blockId, double weight) {
            this.blockId = blockId;
            this.weight = Math.max(0.1, Math.round(weight * 10.0) / 10.0);
        }
    }

    public static class SavedPalette {
        public String name;
        public List<WeightedBlock> entries = new ArrayList<>();

        public SavedPalette() {}

        public SavedPalette(String name, List<WeightedBlock> entries) {
            this.name = name;
            this.entries = new ArrayList<>();
            for (WeightedBlock wb : entries) {
                this.entries.add(new WeightedBlock(wb.blockId, wb.weight));
            }
        }
    }

    public static class SavedProjectionAnchor {
        public String fileName = "";
        public int originX, originY, originZ;
        public int rotY;
        public boolean flipX, flipZ;
        public int layerMode;
        public int layerY;
        public int phaseMode;
        public int renderRadius;
        public int anchorMode;
    }

    public static class StorageData {
        public boolean rightCollapsed;
        public int tab, preset = -1;
        public int biomeRadius=48, shape, spacing, overlay, floodDepth=16;
        public boolean floodLiquids;
        public int lightRadius = 16, lightHeight = 8;
        public int previewQuality = 0; // 0 = 纹理+外框(同时展示), 1 = 仅真纹理, 2 = 仅外框/彩块, 3 = 关闭
        public int hudPosition = 0;    // 0 = 地图右(默认 x=112,y=8), 1 = 右上, 2 = 右下, 3 = 左下, 4 = 隐藏
        public int hudConfigVersion = 2;
        public boolean hudVisible = true;
        public boolean hudUseCustomPos = false;
        public float hudRelX = 0.22f;
        public float hudRelY = 0.02f;
        public float hudScale = 1.0f;
        public float hudAlpha = 0.74f;

        // v2.0.0+ UI opacity, Peek-Hide mode, Placement Preview, Projection alpha/LOD & multi-blueprint bookmarks
        public float uiAlpha = 0.92f;          // 0.00 .. 1.00 main GUI transparency (0%..100%)
        public boolean peekToggleMode = false; // false = hold key to peek-hide; true = tap to toggle
        public boolean leftRailCollapsed = false; // v2.3.0 collapsible left quick-rail
        public boolean placePreviewEnabled = false; // v2.1.0 primary block placement preview (default OFF)
        public boolean compassVisible = true;  // v3.2.0 sleek top cardinal/XYZ compass bar (default ON)
        public boolean compassUseCustomPos = false; // v4.0.0 draggable compass custom position
        public float compassRelX = 0.5f;            // v4.0.0 horizontal center ratio (0..1)
        public float compassRelY = 0.01f;           // v4.0.0 top ratio (0..0.95)
        public boolean compassMinimalLine = false;  // v4.0.0 false=卡片款, true=极简一线款
        public int compassContentMode = 0;          // v4.0.0 0=方向+XYZ, 1=仅方向, 2=仅XYZ
        public boolean hudMinimal = false;          // v4.0.0 hide bottom keybind help line on HUD card
        public boolean attrUseCustomPos = false;    // v4.0.0 draggable attribute editor position
        public float attrRelX = 0.5f;               // v4.0.0 attribute panel center X ratio
        public float attrRelY = 0.5f;               // v4.0.0 attribute panel center Y ratio
        public float attrAlpha = 0.86f;             // v4.0.0 attribute panel transparency (0.0..1.0)
        public boolean materialMergeByItem = true; // v3.2.0 merge material list rows by real consumed item (default ON)
        public float projectionAlpha = 0.58f;  // 0.15 .. 0.95 independent hologram alpha
        public boolean projectionFarLod = true;
        public int projectionNearTexRadius = 96;
        public SavedProjectionAnchor lastProjection = null;
        public java.util.LinkedHashMap<String, SavedProjectionAnchor> projectionBookmarks = new java.util.LinkedHashMap<>();
        public java.util.LinkedHashMap<String, String> crossVersionRemaps = new java.util.LinkedHashMap<>();

        public List<String> recentBlocks = new ArrayList<>();
        public List<String> recentBiomes = new ArrayList<>();
        public java.util.Map<String,String> paintPreset=new java.util.LinkedHashMap<>();
        public List<SavedPalette> savedPalettes = new ArrayList<>();
    }

    private static StorageData data;

    private PaletteStorage() {}

    public static void addRecentBiome(String biomeId) {
        if (biomeId == null || biomeId.isEmpty()) return;
        StorageData d = get();
        if (d.recentBiomes == null) d.recentBiomes = new ArrayList<>();
        d.recentBiomes.remove(biomeId);
        d.recentBiomes.add(0, biomeId);
        while (d.recentBiomes.size() > 8) d.recentBiomes.remove(d.recentBiomes.size() - 1);
        save();
    }

    private static Path getFilePath() {
        Path cfgDir = FMLPaths.CONFIGDIR.get();
        return cfgDir != null ? cfgDir.resolve("worldsculpt_config.json") : null;
    }

    public static StorageData get() {
        if (data == null) load();
        return data;
    }

    public static void load() {
        Path path = getFilePath();
        if (path != null && Files.exists(path)) {
            try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
                StorageData loaded = GSON.fromJson(reader, StorageData.class);
                if (loaded != null) {
                    if (loaded.recentBlocks == null) loaded.recentBlocks = new ArrayList<>();
                    if (loaded.recentBiomes == null) loaded.recentBiomes = new ArrayList<>();
                    if (loaded.savedPalettes == null) loaded.savedPalettes = new ArrayList<>();
                    if (loaded.projectionBookmarks == null) loaded.projectionBookmarks = new java.util.LinkedHashMap<>();
                    if (loaded.crossVersionRemaps == null) loaded.crossVersionRemaps = new java.util.LinkedHashMap<>();
                    if (loaded.hudConfigVersion < 2) {
                        loaded.hudVisible = (loaded.hudPosition != 4);
                        loaded.hudUseCustomPos = false;
                        loaded.hudRelX = 0.22f;
                        loaded.hudRelY = 0.02f;
                        loaded.hudScale = 1.0f;
                        loaded.hudAlpha = 0.74f;
                        loaded.hudConfigVersion = 2;
                    }
                    loaded.hudScale = Math.max(0.6f, Math.min(1.6f, loaded.hudScale <= 0f ? 1.0f : loaded.hudScale));
                    loaded.hudAlpha = Math.max(0.0f, Math.min(1.0f, loaded.hudAlpha));
                    loaded.hudRelX = Math.max(0.0f, Math.min(0.95f, loaded.hudRelX));
                    loaded.hudRelY = Math.max(0.0f, Math.min(0.95f, loaded.hudRelY));
                    loaded.compassRelX = Float.isNaN(loaded.compassRelX) ? 0.5f : Math.max(0.0f, Math.min(1.0f, loaded.compassRelX));
                    loaded.compassRelY = Float.isNaN(loaded.compassRelY) ? 0.01f : Math.max(0.0f, Math.min(0.95f, loaded.compassRelY));
                    loaded.compassContentMode = Math.max(0, Math.min(2, loaded.compassContentMode));
                    loaded.attrRelX = Float.isNaN(loaded.attrRelX) ? 0.5f : Math.max(0.0f, Math.min(1.0f, loaded.attrRelX));
                    loaded.attrRelY = Float.isNaN(loaded.attrRelY) ? 0.5f : Math.max(0.0f, Math.min(1.0f, loaded.attrRelY));
                    loaded.attrAlpha = Float.isNaN(loaded.attrAlpha) ? 0.86f : Math.max(0.0f, Math.min(1.0f, loaded.attrAlpha));
                    loaded.uiAlpha = Float.isNaN(loaded.uiAlpha) ? 0.92f : Math.max(0.0f, Math.min(1.0f, loaded.uiAlpha));
                    loaded.projectionAlpha = Float.isNaN(loaded.projectionAlpha) ? 0.58f : Math.max(0.0f, Math.min(1.0f, loaded.projectionAlpha));
                    loaded.projectionNearTexRadius = (loaded.projectionNearTexRadius <= 0 || loaded.projectionNearTexRadius == 56) ? 96 : Math.max(24, Math.min(256, loaded.projectionNearTexRadius));
                    data = loaded;
                    return;
                }
            } catch (Exception e) {
                WorldSculptMod.LOGGER.warn("Failed to load worldsculpt config, creating defaults", e);
            }
        }
        data = createDefaults();
        if (path != null) save();
    }

    public static void save() {
        if (data == null) return;
        Path path = getFilePath();
        if (path == null) return;
        try {
            Files.createDirectories(path.getParent());
            try (Writer writer = Files.newBufferedWriter(path, StandardCharsets.UTF_8)) {
                GSON.toJson(data, writer);
            }
        } catch (IOException e) {
            WorldSculptMod.LOGGER.warn("Failed to save worldsculpt config", e);
        }
    }

    public static void recordRecent(String blockId) {
        if (blockId == null || blockId.isEmpty()) return;
        StorageData d = get();
        d.recentBlocks.remove(blockId);
        d.recentBlocks.add(0, blockId);
        while (d.recentBlocks.size() > MAX_RECENTS) {
            d.recentBlocks.remove(d.recentBlocks.size() - 1);
        }
        save();
    }

    public static void addPalette(String name, List<WeightedBlock> entries) {
        if (entries == null || entries.isEmpty()) return;
        String cleanName = (name == null || name.trim().isEmpty()) ? ("色板 " + (get().savedPalettes.size() + 1)) : name.trim();
        get().savedPalettes.add(0, new SavedPalette(cleanName, entries));
        save();
    }

    public static void removePalette(int index) {
        StorageData d = get();
        if (index >= 0 && index < d.savedPalettes.size()) {
            d.savedPalettes.remove(index);
            save();
        }
    }

    private static StorageData createDefaults() {
        StorageData d = new StorageData();
        d.recentBlocks.add("minecraft:stone_bricks");
        d.recentBlocks.add("minecraft:spruce_planks");
        d.recentBlocks.add("minecraft:deepslate_bricks");
        d.recentBlocks.add("minecraft:grass_block");
        d.recentBlocks.add("minecraft:glass");
        d.recentBlocks.add("minecraft:smooth_quartz");

        d.savedPalettes.add(new SavedPalette("古风石墙", List.of(
                new WeightedBlock("minecraft:stone_bricks", 50),
                new WeightedBlock("minecraft:mossy_stone_bricks", 25),
                new WeightedBlock("minecraft:cracked_stone_bricks", 15),
                new WeightedBlock("minecraft:cobblestone", 10)
        )));
        d.savedPalettes.add(new SavedPalette("自然草地", List.of(
                new WeightedBlock("minecraft:grass_block", 65),
                new WeightedBlock("minecraft:moss_block", 20),
                new WeightedBlock("minecraft:coarse_dirt", 15)
        )));
        d.savedPalettes.add(new SavedPalette("深板岩城墙", List.of(
                new WeightedBlock("minecraft:deepslate_bricks", 55),
                new WeightedBlock("minecraft:cracked_deepslate_bricks", 25),
                new WeightedBlock("minecraft:deepslate_tiles", 20)
        )));
        d.savedPalettes.add(new SavedPalette("中式黛瓦", List.of(
                new WeightedBlock("minecraft:deepslate_tile_stairs", 60),
                new WeightedBlock("minecraft:deepslate_tiles", 40)
        )));
        d.savedPalettes.add(new SavedPalette("雪山岩壁", List.of(
                new WeightedBlock("minecraft:stone", 45),
                new WeightedBlock("minecraft:andesite", 30),
                new WeightedBlock("minecraft:snow_block", 25)
        )));
        return d;
    }
}
