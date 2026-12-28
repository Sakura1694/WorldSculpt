package com.worldsculpt.client.gui;

import com.worldsculpt.client.ClientProjection;
import com.worldsculpt.client.ClientState;
import com.worldsculpt.client.PaletteStorage;
import com.worldsculpt.client.PinyinHelper;
import com.worldsculpt.network.C2SActionPacket;
import com.worldsculpt.network.SculptNetwork;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Searchable Material List & Missing-Block Progress Screen for Blueprint Projections (v2.0).
 * Integrates live PocketPages 3.1.0+ server-side inventory stock count & one-click Single-Material Focus.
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
    private static final int FOCUS_BTN_W = 46;

    public MaterialListScreen(Screen parent) {
        super(Component.literal("蓝图投影 — 材料清单"));
        this.parent = parent;
        ClientProjection proj = ClientProjection.get();
        this.currentLayerOnly = (proj.layerMode == ClientProjection.LAYER_SINGLE);
        recomputeReport();
    }

    public void refreshAfterRepaint() {
        recomputeReport();
    }
    private void recomputeReport() {
        this.report = ClientProjection.get().computeMaterialList(currentLayerOnly);
        applyFilter();
        requestServerStockCount();
    }

    private void requestServerStockCount() {
        if (report.rows().isEmpty()) return;
        final int batchSize = 1024;
        int total = report.rows().size();
        for (int start = 0; start < total; start += batchSize) {
            int end = Math.min(total, start + batchSize);
            CompoundTag t = new CompoundTag();
            t.putBoolean("append", start > 0);
            ListTag list = new ListTag();
            for (int i = start; i < end; i++) {
                list.add(StringTag.valueOf(report.rows().get(i).blockId()));
            }
            t.put("ids", list);
            SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.PROJECTION_COUNT_STOCK, t));
        }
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
        boolean asc = ClientState.get().materialListSortAscending;
        out.sort((a, b) -> {
            int pa = missingOnly ? a.missing() : a.totalNeeded();
            int pb = missingOnly ? b.missing() : b.totalNeeded();
            int cmp = asc ? Integer.compare(pa, pb) : Integer.compare(pb, pa);
            if (cmp != 0) return cmp;
            int cmp2 = asc ? Integer.compare(a.totalNeeded(), b.totalNeeded()) : Integer.compare(b.totalNeeded(), a.totalNeeded());
            if (cmp2 != 0) return cmp2;
            return a.displayName().compareTo(b.displayName());
        });
        this.filteredRows = out;
        int maxScroll = Math.max(0, filteredRows.size() - visibleRows());
        if (scrollOffset > maxScroll) scrollOffset = maxScroll;
    }

    private List<net.minecraft.util.FormattedCharSequence> currentBannerLines(ClientProjection proj) {
        if (proj.materialStockWarning == null || proj.materialStockWarning.isEmpty()) return List.of();
        String prefix = proj.materialStockIncomplete ? "§c⚠ " : "§eℹ ";
        return font.split(Component.literal(prefix + proj.materialStockWarning), Math.max(80, pw - 28));
    }

    private int updateDynamicListBounds(ClientProjection proj) {
        List<net.minecraft.util.FormattedCharSequence> lines = currentBannerLines(proj);
        int bannerH = lines.isEmpty() ? 0 : (lines.size() * 10 + 8);
        listX = px + 10;
        listY = py + (bannerH > 0 ? (60 + bannerH + 4) : 60);
        listW = pw - 20;
        listH = Math.max(ROW_H * 2, (py + ph - 30) - listY);
        int maxScroll = Math.max(0, filteredRows.size() - visibleRows());
        if (scrollOffset > maxScroll) scrollOffset = maxScroll;
        return bannerH;
    }

    @Override
    protected void init() {
        clearWidgets();
        pw = Math.min(460, width - 20);
        ph = Math.min(336, height - 20);
        px = (width - pw) / 2;
        py = (height - ph) / 2;

        ClientProjection proj = ClientProjection.get();
        int topBarY = py + 38;
        int x = px + 10;
        addRenderableWidget(Button.builder(Component.literal(
                        currentLayerOnly ? ("§e第" + (proj.layerY + 1) + "层") : "§b整座建筑"), b -> {
            currentLayerOnly = !currentLayerOnly;
            scrollOffset = 0;
            recomputeReport();
            init();
        }).bounds(x, topBarY, 58, 17).build());
        x += 61;

        addRenderableWidget(Button.builder(Component.literal(missingOnly ? "§a仅缺料" : "全部"), b -> {
            missingOnly = !missingOnly;
            scrollOffset = 0;
            applyFilter();
            init();
        }).bounds(x, topBarY, 46, 17).build());
        x += 49;

        boolean asc = ClientState.get().materialListSortAscending;
        addRenderableWidget(Button.builder(Component.literal(asc ? "§e少→多" : "§b多→少"), b -> {
            ClientState.get().materialListSortAscending = !ClientState.get().materialListSortAscending;
            scrollOffset = 0;
            applyFilter();
            init();
        }).bounds(x, topBarY, 44, 17).build());
        x += 47;

        boolean mergeItem = PaletteStorage.get().materialMergeByItem;
        addRenderableWidget(Button.builder(Component.literal(mergeItem ? "§a按物合并" : "按块拆开"), b -> {
            PaletteStorage.get().materialMergeByItem = !PaletteStorage.get().materialMergeByItem;
            PaletteStorage.save();
            scrollOffset = 0;
            recomputeReport();
            init();
        }).bounds(x, topBarY, 54, 17).build());
        x += 57;

        addRenderableWidget(Button.builder(Component.literal("刷新"), b -> {
            recomputeReport();
            ClientState.get().showToast("已重新扫描建筑进度与全部背包/PocketPages库存", false);
        }).bounds(x, topBarY, 34, 17).build());
        x += 37;

        if (!proj.focusBlockId.isEmpty()) {
            addRenderableWidget(Button.builder(Component.literal("§e消聚焦"), b -> {
                proj.focusBlockId = "";
                proj.markDirty();
                init();
            }).bounds(x, topBarY, 44, 17).build());
            x += 47;
        }

        int boxW = Math.max(66, (px + pw - 10) - x);
        EditBox searchBox = new EditBox(font, x, topBarY, boxW, 17, Component.literal("搜索材料"));
        searchBox.setValue(searchQuery);
        searchBox.setHint(Component.literal(font.plainSubstrByWidth("搜材料(中文/拼音)", Math.max(30, boxW - 10))));
        searchBox.setResponder(s -> {
            searchQuery = s;
            scrollOffset = 0;
            applyFilter();
        });
        addRenderableWidget(searchBox);

        updateDynamicListBounds(proj);

        addRenderableWidget(Button.builder(Component.literal("装填明细"), b ->
                minecraft.setScreen(new ProjectionListScreen(this)))
                .bounds(px+pw-143,py+ph-24,65,18).build()).active=!proj.contents.rows().isEmpty();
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

        // Dynamically recompute list bounds every frame so async stock responses NEVER overlap row 1!
        int bannerH = updateDynamicListBounds(proj);
        List<net.minecraft.util.FormattedCharSequence> bannerLines = currentBannerLines(proj);
        if (bannerH > 0 && !bannerLines.isEmpty()) {
            int bx0 = px + 10, by0 = py + 58, bw = pw - 20;
            int bg = proj.materialStockIncomplete ? 0xDD4B1C16 : 0xCC3E2B0D;
            int bd = proj.materialStockIncomplete ? 0xFFFF6E5E : 0xFFFFC14D;
            gg.fill(bx0, by0, bx0 + bw, by0 + bannerH, bg);
            gg.renderOutline(bx0, by0, bw, bannerH, bd);
            for (int li = 0; li < bannerLines.size(); li++) {
                gg.drawString(font, bannerLines.get(li), bx0 + 5, by0 + 4 + li * 10, 0xFFFFEED0, false);
            }
        }

        // List container
        gg.fill(listX, listY, listX + listW, listY + listH, 0xCC0A0E16);
        gg.renderOutline(listX, listY, listW, listH, 0xFF23344A);

        int vis = visibleRows();
        int focusBtnX = listX + listW - FOCUS_BTN_W - 4;
        ClientProjection.MaterialRow hoveredRow = null;
        for (int i = 0; i < vis; i++) {
            int idx = scrollOffset + i;
            if (idx >= filteredRows.size()) break;
            ClientProjection.MaterialRow row = filteredRows.get(idx);
            int ry = listY + i * ROW_H;
            boolean focused = row.blockId().equals(proj.focusBlockId);
            boolean hov = mouseX >= listX && mouseX < listX + listW && mouseY >= ry && mouseY < ry + ROW_H;
            if (hov) hoveredRow = row;
            if (focused) {
                gg.fill(listX + 1, ry + 1, listX + listW - 1, ry + ROW_H - 1, 0x4440E0A0);
            } else if (hov) {
                gg.fill(listX + 1, ry + 1, listX + listW - 1, ry + ROW_H - 1, 0x445AE2FF);
            } else if (i % 2 == 1) {
                gg.fill(listX + 1, ry, listX + listW - 1, ry + ROW_H, 0x22FFFFFF);
            }

            ItemStack icon = com.worldsculpt.common.BlockItemResolver.resolveDisplayStack(row.blockId());
            if (!icon.isEmpty()) {
                gg.renderFakeItem(icon, listX + 4, ry + 2);
            }

            String nameStr = font.plainSubstrByWidth(row.displayName(), 114);
            gg.drawString(font, nameStr, listX + 24, ry + 6, focused ? 0xFF7BFFB0 : 0xFFFFFFFF, false);

            // Stock & missing summary (strictly computed from AVAILABLE unlocked stock, never locked/frozen stock!)
            com.worldsculpt.network.S2CMaterialStockPacket.StockEntry stock = proj.syncedMaterialStock.get(row.blockId());
            String countText;
            if (row.missing() <= 0) {
                countText = "§a✓ 已齐 (" + row.totalNeeded() + ")";
            } else if (proj.materialStockSynced) {
                long avail = stock != null ? stock.available() : 0L;
                long locked = stock != null ? stock.locked() : 0L;
                long needBuy = Math.max(0L, row.missing() - avail);
                String stockPart;
                if (needBuy == 0L) {
                    stockPart = locked > 0L
                            ? ("§a可用够(" + avail + ") §6锁" + locked)
                            : ("§a可用够(" + avail + ")");
                } else {
                    stockPart = locked > 0L
                            ? ("§7可用" + avail + " §6锁" + locked + " §c采" + needBuy)
                            : ("§7可用" + avail + " §c采" + needBuy);
                }
                countText = "§e缺" + row.missing() + " " + stockPart;
            } else {
                countText = "§e缺 " + row.missing() + " §7(" + ClientProjection.formatStackCount(row.missing()) + ")";
            }
            int maxCountW = focusBtnX - (listX + 140);
            String clipped = font.plainSubstrByWidth(countText, Math.max(40, maxCountW));
            int cw = font.width(clipped);
            gg.drawString(font, clipped, focusBtnX - cw - 6, ry + 6, 0xFFD0DCEB, false);

            // Per-row Single-Material Focus button
            boolean btnHov = mouseX >= focusBtnX && mouseX < focusBtnX + FOCUS_BTN_W
                    && mouseY >= ry + 2 && mouseY < ry + ROW_H - 2;
            int btnBg = focused ? 0xCC1E5C3E : (btnHov ? 0xCC2C4968 : 0xCC1B2638);
            int btnBorder = focused ? 0xFF55FF88 : 0xFF476A8F;
            gg.fill(focusBtnX, ry + 2, focusBtnX + FOCUS_BTN_W, ry + ROW_H - 2, btnBg);
            gg.renderOutline(focusBtnX, ry + 2, FOCUS_BTN_W, ROW_H - 4, btnBorder);
            gg.drawCenteredString(font, focused ? "§a聚焦中" : "聚焦", focusBtnX + FOCUS_BTN_W / 2, ry + 6, 0xFFFFFFFF);
        }

        if (filteredRows.isEmpty()) {
            String empty = missingOnly ? "§a当前范围内所有方块均已放置完毕！" : "§7没有匹配的材料";
            gg.drawString(font, empty, listX + 12, listY + 12, 0xFF9FB4CC, false);
        }

        String footer = "§7共 " + filteredRows.size() + " 种 | 右键全局换为 "+ClientState.getBlockDisplayName(WorldSculptScreen.paintTarget())+" · 左键聚焦";
        gg.drawString(font, font.plainSubstrByWidth(footer, pw - 158), px + 10, py + ph - 19, 0xFF8FA6C0, false);

        super.render(gg, mouseX, mouseY, partialTick);

        if (hoveredRow != null && mouseX < focusBtnX) {
            com.worldsculpt.network.S2CMaterialStockPacket.StockEntry stock = proj.syncedMaterialStock.get(hoveredRow.blockId());
            List<Component> tip = new ArrayList<>();
            tip.add(Component.literal("§b" + hoveredRow.displayName() + " §8(" + hoveredRow.blockId() + ")"));
            tip.add(Component.literal("§7蓝图需求: §f" + hoveredRow.totalNeeded()
                    + " §7| 仍缺: §e" + hoveredRow.missing()
                    + " §8(" + ClientProjection.formatStackCount(hoveredRow.missing()) + ")"));
            if (proj.materialStockSynced) {
                long avail = stock != null ? stock.available() : 0L;
                long locked = stock != null ? stock.locked() : 0L;
                long total = avail + locked;
                long needBuy = Math.max(0L, hoveredRow.missing() - avail);
                tip.add(Component.literal("§7背包总量: §f" + total));
                tip.add(Component.literal("§7可用数量: §a" + avail));
                tip.add(Component.literal("§7锁定数量: " + (locked > 0 ? ("§6" + locked + " §8(锁定格/冻结页不自动扣除)") : "§80")));
                tip.add(Component.literal("§7仍需采购: " + (needBuy > 0 ? ("§c" + needBuy) : "§a0 (可用库存充足)")));
            } else if (proj.materialStockIncomplete) {
                tip.add(Component.literal("§e库存统计未完成，请先处理上方提示"));
            }
            gg.renderComponentTooltip(font, tip, mouseX, mouseY);
        }
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if ((button==0 || button==1) && mouseX >= listX && mouseX < listX + listW && mouseY >= listY && mouseY < listY + listH) {
            int rowIdx = scrollOffset + (int) ((mouseY - listY) / ROW_H);
            if (rowIdx >= 0 && rowIdx < filteredRows.size()) {
                ClientProjection.MaterialRow row = filteredRows.get(rowIdx);
                if (button==1) {
                    WorldSculptScreen.paint(java.util.Map.of(row.blockId(),WorldSculptScreen.paintTarget()),false,false);
                    return true;
                }
                int focusBtnX = listX + listW - FOCUS_BTN_W - 4;
                if (mouseX >= focusBtnX && mouseX < focusBtnX + FOCUS_BTN_W) {
                    ClientProjection proj = ClientProjection.get();
                    if (row.blockId().equals(proj.focusBlockId)) {
                        proj.focusBlockId = "";
                        proj.markDirty();
                        ClientState.get().showToast("已取消单一材质聚焦，恢复全部材料显示", false);
                    } else {
                        proj.focusBlockId = row.blockId();
                        proj.markDirty();
                        ClientState.get().showToast("已聚焦投影材质: " + row.displayName() + "（3D中仅高亮此方块）", false);
                    }
                    init();
                    return true;
                }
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
