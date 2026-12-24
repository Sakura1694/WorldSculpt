package com.worldsculpt.client.gui;

import com.worldsculpt.client.ClientState;
import com.worldsculpt.client.PaletteStorage;
import com.worldsculpt.client.PinyinHelper;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.biome.Biome;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Visual Color-Swatch Biome Picker (v2.2.0):
 * - Displays real grass, foliage, and water color swatches + weather badge (❄/🌧/☀) for EVERY vanilla & modded biome.
 * - 2-column card grid, 8 category tabs, recent biomes quick-strip, one-click pick-at-feet, and Chinese/Pinyin/mod search.
 */
public final class BiomePickerScreen extends Screen {
    public static final int CAT_ALL = 0;
    public static final int CAT_POPULAR = 1;
    public static final int CAT_FOREST = 2;
    public static final int CAT_SNOW = 3;
    public static final int CAT_WATER = 4;
    public static final int CAT_ARID = 5;
    public static final int CAT_CAVE_DIM = 6;
    public static final int CAT_MODDED = 7;

    private static final String[] CAT_NAMES = {"全部", "常用", "花海森林", "雪地高山", "水域海岸", "荒漠恶地", "地下·维度", "模组"};

    private static final Set<String> POPULAR_IDS = Set.of(
            "minecraft:plains", "minecraft:cherry_grove", "minecraft:flower_forest", "minecraft:meadow",
            "minecraft:forest", "minecraft:birch_forest", "minecraft:taiga", "minecraft:jungle",
            "minecraft:bamboo_jungle", "minecraft:swamp", "minecraft:mangrove_swamp", "minecraft:mushroom_fields",
            "minecraft:snowy_plains", "minecraft:snowy_slopes", "minecraft:grove", "minecraft:frozen_peaks",
            "minecraft:desert", "minecraft:savanna", "minecraft:badlands", "minecraft:warm_ocean",
            "minecraft:lush_caves", "minecraft:deep_dark"
    );

    public record BiomeEntry(
            String id,
            String displayName,
            String idLower,
            String[][] pinyinOpts,
            int grassRgb,
            int foliageRgb,
            int waterRgb,
            int weatherType, // 0=dry ☀, 1=rain 🌧, 2=snow ❄
            float baseTemp,
            int category
    ) {}

    @Nullable private final Screen parent;
    private final List<BiomeEntry> allBiomes = new ArrayList<>();
    private final Map<String, BiomeEntry> byId = new LinkedHashMap<>();
    private final List<BiomeEntry> filtered = new ArrayList<>();

    private EditBox searchBox;
    private String searchQuery = "";
    private int activeCategory = CAT_ALL;
    private int scrollRow = 0;

    private int px, py, pw, ph;
    private int gridX, gridY, gridW, gridH;
    private static final int COLS = 2;
    private static final int CARD_H = 22;

    public BiomePickerScreen(@Nullable Screen parent) {
        super(Component.literal("选择生物群系（色卡预览）"));
        this.parent = parent;
        loadBiomes();
    }

    public static String getBiomeDisplayName(String biomeId) {
        if (biomeId == null || biomeId.isEmpty()) return "平原";
        ResourceLocation rl = ResourceLocation.tryParse(biomeId);
        if (rl != null) {
            String key = "biome." + rl.getNamespace() + "." + rl.getPath();
            if (I18n.exists(key)) return I18n.get(key);
            return rl.getPath();
        }
        return biomeId;
    }

    @Nullable
    public static String getBiomeIdAt(BlockPos pos) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || pos == null) return null;
        Holder<Biome> holder = mc.level.getBiome(pos);
        return holder.unwrapKey().map(ResourceKey::location).map(ResourceLocation::toString).orElse(null);
    }

    private void loadBiomes() {
        allBiomes.clear();
        byId.clear();
        Minecraft mc = Minecraft.getInstance();
        if (mc.level != null) {
            Registry<Biome> reg = mc.level.registryAccess().registryOrThrow(Registries.BIOME);
            for (ResourceLocation rl : reg.keySet()) {
                Biome b = reg.get(rl);
                if (b == null) continue;
                String id = rl.toString();
                String name = getBiomeDisplayName(id);
                int grass = 0x79C05A;
                int foliage = 0x59AE30;
                int water = 0x3F76E4;
                int weather = 1;
                float temp = 0.5f;
                try {
                    grass = b.getGrassColor(0.5, 0.5) & 0xFFFFFF;
                    foliage = b.getFoliageColor() & 0xFFFFFF;
                    water = b.getWaterColor() & 0xFFFFFF;
                    temp = b.getBaseTemperature();
                    if (!b.hasPrecipitation()) weather = 0;
                    else if (temp < 0.15f) weather = 2;
                    else weather = 1;
                } catch (Throwable ignored) {}
                int cat = classifyCategory(rl, weather, temp);
                BiomeEntry entry = new BiomeEntry(
                        id, name, id.toLowerCase(Locale.ROOT), PinyinHelper.toSyllableOptions(name),
                        grass, foliage, water, weather, temp, cat
                );
                allBiomes.add(entry);
                byId.put(id, entry);
            }
        }
        allBiomes.sort(Comparator.comparing((BiomeEntry e) -> !e.id.startsWith("minecraft:")).thenComparing(e -> e.displayName));
        applyFilter();
    }

    private static int classifyCategory(ResourceLocation rl, int weather, float temp) {
        if (!"minecraft".equals(rl.getNamespace())) return CAT_MODDED;
        String p = rl.getPath();
        if (p.contains("nether") || p.contains("crimson") || p.contains("warped") || p.contains("soul_sand")
                || p.contains("basalt") || p.contains("end") || p.contains("cave") || p.contains("deep_dark")) {
            return CAT_CAVE_DIM;
        }
        if (p.contains("ocean") || p.contains("river") || p.contains("beach") || p.contains("shore")) {
            return CAT_WATER;
        }
        if (weather == 2 || p.contains("snow") || p.contains("ice") || p.contains("frozen")
                || p.contains("peak") || p.contains("grove") || p.contains("windswept")) {
            return CAT_SNOW;
        }
        if (p.contains("desert") || p.contains("savanna") || p.contains("badlands") || p.contains("mushroom")) {
            return CAT_ARID;
        }
        return CAT_FOREST;
    }

    private void applyFilter() {
        String q = searchQuery == null ? "" : searchQuery.trim().toLowerCase(Locale.ROOT);
        filtered.clear();
        List<BiomeEntry> pool = new ArrayList<>();
        for (BiomeEntry e : allBiomes) {
            if (activeCategory == CAT_POPULAR) {
                if (!POPULAR_IDS.contains(e.id)) continue;
            } else if (activeCategory == CAT_MODDED) {
                if (e.id.startsWith("minecraft:")) continue;
            } else if (activeCategory != CAT_ALL) {
                if (e.category != activeCategory) continue;
            }
            pool.add(e);
        }
        if (q.isEmpty()) {
            filtered.addAll(pool);
        } else {
            record Scored(BiomeEntry e, int score) {}
            List<Scored> scored = new ArrayList<>();
            for (BiomeEntry e : pool) {
                int s = PinyinHelper.matchScore(q, PinyinHelper.lower(e.displayName), e.pinyinOpts, e.idLower);
                if (s > 0) scored.add(new Scored(e, s));
            }
            scored.sort((a, b) -> Integer.compare(b.score, a.score));
            for (Scored s : scored) filtered.add(s.e);
        }
        scrollRow = 0;
    }

    private void selectBiome(String id, String dispName) {
        ClientState.get().selectedBiome = id;
        PaletteStorage.addRecentBiome(id);
        ClientState.get().showToast("已选择群系: " + dispName + " (" + id + ")", false);
        onClose();
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    protected void init() {
        clearWidgets();
        pw = Math.min(460, width - 24);
        ph = Math.min(334, height - 24);
        px = (width - pw) / 2;
        py = (height - ph) / 2;

        // Top search box + Pick at Feet button
        int pickW = 78;
        int boxW = pw - 20 - pickW - 4;
        searchBox = new EditBox(font, px + 10, py + 24, boxW, 17, Component.literal("搜索群系"));
        searchBox.setValue(searchQuery);
        searchBox.setHint(Component.literal(font.plainSubstrByWidth("搜群系: 中文/拼音/首字母/模组名", Math.max(40, boxW - 10))));
        searchBox.setResponder(s -> {
            searchQuery = s;
            applyFilter();
        });
        addRenderableWidget(searchBox);
        setInitialFocus(searchBox);

        addRenderableWidget(Button.builder(Component.literal("§e吸脚下群系"), b -> {
            Minecraft mc = Minecraft.getInstance();
            if (mc.player != null) {
                String id = getBiomeIdAt(mc.player.blockPosition());
                if (id != null) {
                    selectBiome(id, getBiomeDisplayName(id));
                    return;
                }
            }
            ClientState.get().showToast("无法读取当前位置的生物群系", true);
        }).bounds(px + 10 + boxW + 4, py + 24, pickW, 17).build());

        // Category tabs row (8 compact buttons fitting pw - 20)
        int catY = py + 45;
        int availW = pw - 20;
        int catW = (availW - (CAT_NAMES.length - 1) * 2) / CAT_NAMES.length;
        for (int i = 0; i < CAT_NAMES.length; i++) {
            final int ci = i;
            String lbl = activeCategory == ci ? ("§b" + CAT_NAMES[i]) : CAT_NAMES[i];
            addRenderableWidget(Button.builder(Component.literal(lbl), b -> {
                activeCategory = ci;
                applyFilter();
                init();
            }).bounds(px + 10 + i * (catW + 2), catY, catW, 15).build());
        }

        // Recent biomes quick strip (if any)
        List<String> recents = PaletteStorage.get().recentBiomes;
        boolean hasRecents = recents != null && !recents.isEmpty();
        if (hasRecents) {
            int recY = py + 64;
            int maxShow = Math.min(6, recents.size());
            int pillW = (availW - 36 - (maxShow - 1) * 2) / maxShow;
            for (int i = 0; i < maxShow; i++) {
                String rid = recents.get(i);
                String rName = font.plainSubstrByWidth(getBiomeDisplayName(rid), Math.max(24, pillW - 8));
                addRenderableWidget(Button.builder(Component.literal("§a" + rName), b ->
                        selectBiome(rid, getBiomeDisplayName(rid)))
                        .bounds(px + 46 + i * (pillW + 2), recY, pillW, 15).build());
            }
        }

        gridX = px + 10;
        gridY = hasRecents ? (py + 83) : (py + 64);
        gridW = pw - 20;
        gridH = (py + ph - 28) - gridY;

        addRenderableWidget(Button.builder(Component.literal("返回"), b -> onClose())
                .bounds(px + pw - 66, py + ph - 23, 56, 17).build());
    }

    private int visibleRows() {
        return Math.max(1, gridH / CARD_H);
    }

    private int totalRows() {
        return (filtered.size() + COLS - 1) / COLS;
    }

    @Override
    public boolean mouseScrolled(double mx, double my, double delta) {
        int maxScroll = Math.max(0, totalRows() - visibleRows());
        scrollRow = Math.max(0, Math.min(maxScroll, scrollRow + (delta > 0 ? -2 : 2)));
        return true;
    }

    @Override
    public boolean mouseClicked(double mx, double my, int button) {
        if (super.mouseClicked(mx, my, button)) return true;
        if (button == 0 && mx >= gridX && mx < gridX + gridW - 6 && my >= gridY && my < gridY + gridH) {
            int colW = (gridW - 8) / COLS;
            int col = Math.min(COLS - 1, (int) ((mx - gridX) / colW));
            int row = (int) ((my - gridY) / CARD_H);
            int idx = (scrollRow + row) * COLS + col;
            if (idx >= 0 && idx < filtered.size()) {
                BiomeEntry chosen = filtered.get(idx);
                selectBiome(chosen.id, chosen.displayName);
                return true;
            }
        }
        return false;
    }

    @Override
    public void render(GuiGraphics g, int mx, int my, float partialTick) {
        g.fill(0, 0, width, height, 0x8806090F);
        g.fill(px, py, px + pw, py + ph, 0xF0141923);
        g.renderOutline(px, py, pw, ph, 0xFF3A6088);

        g.drawString(font, "选择生物群系（" + filtered.size() + " 项 | 色卡: 草·叶·水 | ❄雪 🌧雨 ☀旱）",
                px + 10, py + 8, 0xFF5AE2FF, false);

        List<String> recents = PaletteStorage.get().recentBiomes;
        if (recents != null && !recents.isEmpty()) {
            g.drawString(font, "§7最近:", px + 10, py + 68, 0xFF8FA6C0, false);
        }

        // Grid container
        g.fill(gridX, gridY, gridX + gridW, gridY + gridH, 0xFF0D121B);
        g.renderOutline(gridX, gridY, gridX + gridW, gridH, 0xFF25374D);

        int rows = visibleRows();
        int colW = (gridW - 8) / COLS;
        String currentId = ClientState.get().selectedBiome;
        BiomeEntry hoveredEntry = null;

        for (int r = 0; r < rows; r++) {
            int ry = gridY + r * CARD_H;
            for (int c = 0; c < COLS; c++) {
                int idx = (scrollRow + r) * COLS + c;
                if (idx >= filtered.size()) break;
                BiomeEntry entry = filtered.get(idx);
                int cx = gridX + 1 + c * colW;
                int cw = colW - 2;
                boolean hovered = mx >= cx && mx < cx + cw && my >= ry + 1 && my < ry + CARD_H - 1;
                if (hovered) hoveredEntry = entry;
                boolean selected = entry.id.equals(currentId);
                int bg = selected ? 0xFF1F4B66 : (hovered ? 0xFF1A2B40 : ((r & 1) == 0 ? 0xFF111824 : 0xFF141C2A));
                g.fill(cx, ry + 1, cx + cw, ry + CARD_H - 1, bg);
                if (selected) {
                    g.renderOutline(cx, ry + 1, cw, CARD_H - 2, 0xFF5AE2FF);
                }

                // 3 real color swatches: Grass, Foliage, Water (8x12 each)
                int swX = cx + 4;
                int swY = ry + 5;
                g.fill(swX, swY, swX + 7, swY + 12, 0xFF000000 | entry.grassRgb);
                g.fill(swX + 8, swY, swX + 15, swY + 12, 0xFF000000 | entry.foliageRgb);
                g.fill(swX + 16, swY, swX + 23, swY + 12, 0xFF000000 | entry.waterRgb);
                g.renderOutline(swX - 1, swY - 1, 25, 14, 0xFF090D14);

                // Weather badge
                String wIcon = entry.weatherType == 2 ? "§b❄" : (entry.weatherType == 0 ? "§e☀" : "§9🌧");
                g.drawString(font, wIcon, swX + 27, ry + 7, 0xFFFFFFFF, false);

                // Biome display name
                int nameX = swX + 38;
                int maxNameW = Math.max(30, cw - (nameX - cx) - 4);
                String shortName = font.plainSubstrByWidth(entry.displayName, maxNameW);
                g.drawString(font, shortName, nameX, ry + 7, selected ? 0xFFFFFFFF : 0xFFE2EEF8, false);
            }
        }

        // Scrollbar
        int totR = totalRows();
        if (totR > rows) {
            int barH = Math.max(16, (int) ((double) rows / totR * gridH));
            int maxScroll = totR - rows;
            int barY = gridY + (int) ((double) scrollRow / Math.max(1, maxScroll) * (gridH - barH));
            g.fill(gridX + gridW - 5, gridY + 1, gridX + gridW - 1, gridY + gridH - 1, 0xFF182230);
            g.fill(gridX + gridW - 5, barY, gridX + gridW - 1, barY + barH, 0xFF5AE2FF);
        }

        String curName = getBiomeDisplayName(currentId);
        g.drawString(font, "§7当前已选: §b" + curName + " §8(" + currentId + ")", px + 10, py + ph - 18, 0xFF9EB5CC, false);
        super.render(g, mx, my, partialTick);

        if (hoveredEntry != null) {
            String weatherDesc = hoveredEntry.weatherType == 2 ? "§b下雪 ❄" : (hoveredEntry.weatherType == 0 ? "§e干旱不下雨 ☀" : "§9降雨 🌧");
            List<Component> tip = List.of(
                    Component.literal("§b" + hoveredEntry.displayName),
                    Component.literal("§7ID: §f" + hoveredEntry.id),
                    Component.literal("§7天气: " + weatherDesc + " §7| 温度: §f" + String.format(Locale.ROOT, "%.2f", hoveredEntry.baseTemp)),
                    Component.literal(String.format(Locale.ROOT, "§7色卡: 草 #%06X · 叶 #%06X · 水 #%06X",
                            hoveredEntry.grassRgb, hoveredEntry.foliageRgb, hoveredEntry.waterRgb))
            );
            g.renderComponentTooltip(font, tip, mx, my);
        }
    }

    @Override
    public void onClose() {
        Minecraft.getInstance().setScreen(parent);
    }
}
