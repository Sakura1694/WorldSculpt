package com.worldsculpt.client.gui;

import com.worldsculpt.client.ClientProjection;
import com.worldsculpt.client.ClientState;
import com.worldsculpt.client.PinyinHelper;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Searchable Material List & Missing-Block Progress Screen for Blueprint Projections.
 * Matches WorldSculpt's dark-slate glass (#141923 + #5AE2FF) aesthetic.
 */
public class MaterialListScreen extends Screen {
    private final Screen parent;
    private boolean currentLayerOnly = false;
    private boolean missingOnly = true;
    private String searchQuery = "";
    private int scrollOffset = 0;

    private ClientProjection.MaterialReport report = new ClientProjection.MaterialReport(0, 0, 0, 0, 0, List.of());
    private List<ClientProjection.MaterialRow> filteredRows = List.of();

    private int px, py, pw, ph;
    private int listX, listY, listW, listH;
    private static final int ROW_H = 20;

    public MaterialListScreen(Screen parent) {
        super(Component.literal("蓝图投影 — 材料清单"));
        this.parent = parent;
        ClientProjection proj = ClientProjection.get();
        this.currentLayerOnly = (proj.layerMode == ClientProjection.LAYER_SINGLE);
        recomputeReport();
    }

    private void recomputeReport() {
        Minecraft mc = Minecraft.getInstance();
        this.report = ClientProjection.get().computeMaterialList(mc.level, currentLayerOnly);
        applyFilter();
    }

    private void applyFilter() {
        String q = searchQuery.trim().toLowerCase(Locale.ROOT);
        List<ClientProjection.MaterialRow> out = new ArrayList<>();
        for (ClientProjection.MaterialRow r : report.rows()) {
            if (missingOnly && r.missing() <= 0) continue;
            if (!q.isEmpty()) {
                String dispLow = r.displayName().toLowerCase(Locale.ROOT);
                String idLow = r.blockId().toLowerCase(Locale.ROOT);
                if (!dispLow.contains(q) && !idLow.contains(q)
                        && PinyinHelper.matchScore(q, dispLow, PinyinHelper.toSyllableOptions(r.displayName()), idLow) <= 0) {
                    continue;
                }
            }
            out.add(r);
        }
        this.filteredRows = out;
        int maxScroll = Math.max(0, filteredRows.size() - visibleRows());
        if (scrollOffset > maxScroll) scrollOffset = maxScroll;
    }

    @Override
    protected void init() {
        clearWidgets();
        pw = Math.min(400, width - 28);
        ph = Math.min(316, height - 28);
        px = (width - pw) / 2;
        py = (height - ph) / 2;

        ClientProjection proj = ClientProjection.get();
        int topBarY = py + 38;
        addRenderableWidget(Button.builder(Component.literal(
                        currentLayerOnly ? ("§e范围:仅第" + (proj.layerY + 1) + "层") : "§b范围:整座建筑"), b -> {
            currentLayerOnly = !currentLayerOnly;
            scrollOffset = 0;
            recomputeReport();
            init();
        }).bounds(px + 10, topBarY, 96, 17).build());

        addRenderableWidget(Button.builder(Component.literal(missingOnly ? "§a仅看缺料" : "显示全部"), b -> {
            missingOnly = !missingOnly;
            scrollOffset = 0;
            applyFilter();
            init();
        }).bounds(px + 110, topBarY, 62, 17).build());

        addRenderableWidget(Button.builder(Component.literal("刷新"), b -> {
            recomputeReport();
            ClientState.get().showToast("已重新扫描当前已加载区块的材料进度", false);
        }).bounds(px + 176, topBarY, 42, 17).build());

        int boxW = Math.max(80, pw - 232);
        EditBox searchBox = new EditBox(font, px + 222, topBarY, boxW, 17, Component.literal("搜索材料"));
        searchBox.setValue(searchQuery);
        searchBox.setHint(Component.literal(font.plainSubstrByWidth("搜材料(中文/拼音)", Math.max(30, boxW - 10))));
        searchBox.setResponder(s -> {
            searchQuery = s;
            scrollOffset = 0;
            applyFilter();
        });
        addRenderableWidget(searchBox);

        listX = px + 10;
        listY = py + 62;
        listW = pw - 20;
        listH = ph - 92;

        addRenderableWidget(Button.builder(Component.literal("返回面板"), b -> onClose())
                .bounds(px + pw - 74, py + ph - 24, 64, 18).build());
    }

    private int visibleRows() {
        return Math.max(1, listH / ROW_H);
    }

    @Override
    public void render(GuiGraphics gg, int mouseX, int mouseY, float partialTick) {
        gg.fill(0, 0, width, height, 0x77000000);
        gg.fill(px, py, px + pw, py + ph, 0xF0141923);
        gg.fill(px, py, px + pw, py + 34, 0xFF1B2333);
        gg.renderOutline(px, py, pw, ph, 0xFF5AE2FF);

        ClientProjection proj = ClientProjection.get();
        String title = "§b材料清单 — §f" + font.plainSubstrByWidth(proj.name, pw - 110);
        gg.drawString(font, title, px + 10, py + 6, 0xFFFFFFFF, false);

        int pct = report.totalRequired() > 0 ? (int) ((report.totalCorrect() * 100L) / report.totalRequired()) : 0;
        String stats = String.format("§a完成 %d/%d (%d%%) §7| §f缺 %d §7| §c错块 %d §7| §6朝向 %d",
                report.totalCorrect(), report.totalRequired(), pct,
                report.totalMissing(), report.totalWrongBlock(), report.totalWrongState());
        gg.drawString(font, font.plainSubstrByWidth(stats, pw - 20), px + 10, py + 20, 0xFFD0DCEB, false);

        // Progress bar under header
        gg.fill(px + 1, py + 33, px + pw - 1, py + 35, 0xFF10151F);
        int barW = (int) ((pw - 2) * (pct / 100.0));
        if (barW > 0) gg.fill(px + 1, py + 33, px + 1 + barW, py + 35, 0xFF55FF88);

        // List container
        gg.fill(listX, listY, listX + listW, listY + listH, 0xCC0A0E16);
        gg.renderOutline(listX, listY, listW, listH, 0xFF23344A);

        int vis = visibleRows();
        for (int i = 0; i < vis; i++) {
            int idx = scrollOffset + i;
            if (idx >= filteredRows.size()) break;
            ClientProjection.MaterialRow row = filteredRows.get(idx);
            int ry = listY + i * ROW_H;
            boolean hov = mouseX >= listX && mouseX < listX + listW && mouseY >= ry && mouseY < ry + ROW_H;
            if (hov) {
                gg.fill(listX + 1, ry + 1, listX + listW - 1, ry + ROW_H - 1, 0x445AE2FF);
            } else if (i % 2 == 1) {
                gg.fill(listX + 1, ry, listX + listW - 1, ry + ROW_H, 0x22FFFFFF);
            }

            ItemStack icon = new ItemStack(row.block());
            if (!icon.isEmpty()) {
                gg.renderFakeItem(icon, listX + 4, ry + 2);
            }

            String nameStr = font.plainSubstrByWidth(row.displayName(), 135);
            gg.drawString(font, nameStr, listX + 24, ry + 6, 0xFFFFFFFF, false);

            String countText;
            if (row.missing() <= 0) {
                countText = "§a✓ 已齐 (" + row.totalNeeded() + ")";
            } else {
                countText = "§e缺 " + row.missing() + " §7(" + ClientProjection.formatStackCount(row.missing())
                        + ") §8/ 共" + row.totalNeeded();
            }
            int cw = font.width(countText);
            gg.drawString(font, countText, listX + listW - cw - 8, ry + 6, 0xFFD0DCEB, false);
        }

        if (filteredRows.isEmpty()) {
            String empty = missingOnly ? "§a当前范围内所有方块均已放置完毕！" : "§7没有匹配的材料";
            gg.drawString(font, empty, listX + 12, listY + 12, 0xFF9FB4CC, false);
        }

        String footer = "§7共 " + filteredRows.size() + " 种方块 | 点击任意行设为选块器当前材质 | 滚轮翻页";
        gg.drawString(font, font.plainSubstrByWidth(footer, pw - 96), px + 10, py + ph - 19, 0xFF8FA6C0, false);

        super.render(gg, mouseX, mouseY, partialTick);
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (button == 0 && mouseX >= listX && mouseX < listX + listW && mouseY >= listY && mouseY < listY + listH) {
            int rowIdx = scrollOffset + (int) ((mouseY - listY) / ROW_H);
            if (rowIdx >= 0 && rowIdx < filteredRows.size()) {
                ClientProjection.MaterialRow row = filteredRows.get(rowIdx);
                ClientState.get().setSingleBlock(row.blockId());
                ClientState.get().showToast("已选中材料: " + row.displayName(), false);
                return true;
            }
        }
        return super.mouseClicked(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double delta) {
        int maxScroll = Math.max(0, filteredRows.size() - visibleRows());
        scrollOffset = Math.max(0, Math.min(maxScroll, scrollOffset - (delta > 0 ? 2 : -2)));
        return true;
    }

    @Override
    public void onClose() {
        Minecraft.getInstance().setScreen(parent);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
