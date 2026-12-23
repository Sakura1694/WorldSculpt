package com.worldsculpt.client.gui;

import com.worldsculpt.client.ClientState;
import com.worldsculpt.client.PinyinHelper;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.biome.Biome;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * Searchable biome picker supporting ALL registered vanilla + modded biomes with Pinyin, Chinese, and ID filtering.
 */
public final class BiomePickerScreen extends Screen {
    public record BiomeEntry(String id, String displayName, String idLower, String[][] pinyinOpts) {}

    @Nullable private final Screen parent;
    private final List<BiomeEntry> allBiomes = new ArrayList<>();
    private final List<BiomeEntry> filtered = new ArrayList<>();

    private EditBox searchBox;
    private int scrollRow = 0;

    private int px, py, pw, ph;
    private int listX, listY, listW, listH;
    private static final int ROW_H = 18;

    public BiomePickerScreen(@Nullable Screen parent) {
        super(Component.literal("选择生物群系"));
        this.parent = parent;
        loadBiomes();
    }

    private void loadBiomes() {
        allBiomes.clear();
        Minecraft mc = Minecraft.getInstance();
        if (mc.level != null) {
            Registry<Biome> reg = mc.level.registryAccess().registryOrThrow(Registries.BIOME);
            for (ResourceLocation rl : reg.keySet()) {
                String id = rl.toString();
                String transKey = "biome." + rl.getNamespace() + "." + rl.getPath();
                String name = I18n.exists(transKey) ? I18n.get(transKey) : rl.getPath();
                allBiomes.add(new BiomeEntry(id, name, id.toLowerCase(Locale.ROOT), PinyinHelper.toSyllableOptions(name)));
            }
        }
        allBiomes.sort(Comparator.comparing((BiomeEntry e) -> !e.id.startsWith("minecraft:")).thenComparing(e -> e.displayName));
        applyFilter("");
    }

    private void applyFilter(String raw) {
        String q = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
        filtered.clear();
        if (q.isEmpty()) {
            filtered.addAll(allBiomes);
        } else {
            record Scored(BiomeEntry e, int score) {}
            List<Scored> scored = new ArrayList<>();
            for (BiomeEntry e : allBiomes) {
                int s = PinyinHelper.matchScore(q, PinyinHelper.lower(e.displayName), e.pinyinOpts, e.idLower);
                if (s > 0) scored.add(new Scored(e, s));
            }
            scored.sort((a, b) -> Integer.compare(b.score, a.score));
            for (Scored s : scored) filtered.add(s.e);
        }
        scrollRow = 0;
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    protected void init() {
        clearWidgets();
        pw = Math.min(360, width - 32);
        ph = Math.min(310, height - 32);
        px = (width - pw) / 2;
        py = (height - ph) / 2;

        searchBox = new EditBox(font, px + 10, py + 26, pw - 20, 18, Component.literal("搜索群系"));
        searchBox.setHint(Component.literal(font.plainSubstrByWidth("搜索群系: 中文/全拼/首字母/@mod", Math.max(40, pw - 32))));
        searchBox.setResponder(this::applyFilter);
        addRenderableWidget(searchBox);
        setInitialFocus(searchBox);

        listX = px + 10;
        listY = py + 50;
        listW = pw - 20;
        listH = ph - 82;

        addRenderableWidget(Button.builder(Component.literal("返回"), b -> onClose())
                .bounds(px + pw - 66, py + ph - 24, 56, 18).build());
    }

    private int visibleRows() {
        return Math.max(1, listH / ROW_H);
    }

    @Override
    public boolean mouseScrolled(double mx, double my, double delta) {
        int maxScroll = Math.max(0, filtered.size() - visibleRows());
        scrollRow = Math.max(0, Math.min(maxScroll, scrollRow + (delta > 0 ? -2 : 2)));
        return true;
    }

    @Override
    public boolean mouseClicked(double mx, double my, int button) {
        if (super.mouseClicked(mx, my, button)) return true;
        if (button == 0 && mx >= listX && mx <= listX + listW && my >= listY && my <= listY + listH) {
            int row = (int) ((my - listY) / ROW_H);
            int idx = scrollRow + row;
            if (idx >= 0 && idx < filtered.size()) {
                BiomeEntry chosen = filtered.get(idx);
                ClientState.get().selectedBiome = chosen.id;
                ClientState.get().showToast("已选择群系: " + chosen.displayName + " (" + chosen.id + ")", false);
                onClose();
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

        g.drawString(font, "选择生物群系（共 " + filtered.size() + " 个，支持拼音/中文/模组搜索）", px + 10, py + 9, 0xFF5AE2FF);

        // List container
        g.fill(listX, listY, listX + listW, listY + listH, 0xFF0D121B);
        g.renderOutline(listX, listY, listW, listH, 0xFF25374D);

        int rows = visibleRows();
        String currentId = ClientState.get().selectedBiome;
        for (int r = 0; r < rows; r++) {
            int idx = scrollRow + r;
            if (idx >= filtered.size()) break;
            BiomeEntry entry = filtered.get(idx);
            int ry = listY + r * ROW_H;
            boolean hovered = mx >= listX && mx <= listX + listW - 6 && my >= ry && my < ry + ROW_H;
            boolean selected = entry.id.equals(currentId);
            int bg = selected ? 0xFF1F4B66 : (hovered ? 0xFF1A293C : ((r & 1) == 0 ? 0xFF101621 : 0xFF131A26));
            g.fill(listX + 1, ry + 1, listX + listW - 6, ry + ROW_H - 1, bg);
            if (selected) {
                g.fill(listX + 1, ry + 1, listX + 4, ry + ROW_H - 1, 0xFF5AE2FF);
            }
            g.drawString(font, entry.displayName, listX + 8, ry + 5, selected ? 0xFFFFFFFF : 0xFFE2EEF8);
            int idW = font.width(entry.id);
            g.drawString(font, entry.id, listX + listW - 10 - idW, ry + 5, 0xFF7E96B2);
        }

        // Scrollbar
        if (filtered.size() > rows) {
            int barH = Math.max(16, (int) ((double) rows / filtered.size() * listH));
            int maxScroll = filtered.size() - rows;
            int barY = listY + (int) ((double) scrollRow / Math.max(1, maxScroll) * (listH - barH));
            g.fill(listX + listW - 5, listY + 1, listX + listW - 1, listY + listH - 1, 0xFF182230);
            g.fill(listX + listW - 5, barY, listX + listW - 1, barY + barH, 0xFF5AE2FF);
        }

        g.drawString(font, "当前已选: " + currentId, px + 10, py + ph - 19, 0xFF9EB5CC);
        super.render(g, mx, my, partialTick);
    }

    @Override
    public void onClose() {
        Minecraft.getInstance().setScreen(parent);
    }
}
