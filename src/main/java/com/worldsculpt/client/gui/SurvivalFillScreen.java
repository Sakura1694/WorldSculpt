package com.worldsculpt.client.gui;

import com.worldsculpt.client.ClientProjection;
import com.worldsculpt.client.ClientState;
import com.worldsculpt.network.S2CFillReport;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

import java.util.ArrayList;
import java.util.List;

public final class SurvivalFillScreen extends Screen {
    private static final List<S2CFillReport.Row> rows = new ArrayList<>();
    private static S2CFillReport result;
    private final ClientProjection projection = ClientProjection.get();
    private final Screen parent;
    private boolean loan;
    private int x, y, w, offset, visible;

    SurvivalFillScreen(Screen parent) {
        super(Component.literal("生存填充"));
        this.parent = parent;
    }

    public static void clear() {
        result = null;
        rows.clear();
    }

    private static boolean isFailureStatus(String status) {
        if (status == null || status.isEmpty()) return false;
        return !status.startsWith("结算完成") && !status.startsWith("跳过占用");
    }

    public static void receive(S2CFillReport r) {
        if (r.projection() != ClientProjection.get().projectionId) return;
        if (r.first()) clear();
        rows.addAll(r.rows());
        if (!r.last()) return;
        result = r;
        var proj = ClientProjection.get();
        proj.markDirty();
        proj.materialStockSynced = false;
        if (Minecraft.getInstance().screen instanceof SurvivalFillScreen s) s.offset = 0;
        boolean failed = isFailureStatus(r.status());
        String msg = failed
                ? ("生存填充中止：" + r.status())
                : ("填充 " + r.placed() + " 格 · 缺 " + rows.stream().mapToInt(S2CFillReport.Row::missing).sum()
                   + " 件 · 借 " + r.borrowed() + " 件 · " + r.status());
        ClientState.get().showToast(msg, failed);
    }

    private void button(int dx, int dy, int bw, String label, Runnable action) {
        addRenderableWidget(Button.builder(Component.literal(label), b -> action.run()).bounds(x + dx, y + dy, bw, 18).build());
    }

    @Override
    protected void init() {
        clearWidgets();
        w = Math.min(340, width - 24);
        x = (width - w) / 2;
        visible = Math.max(3, Math.min(10, (height - 190) / 13));
        int h = 176 + 13 * visible;
        y = (height - h) / 2;

        button(8, 26, 56, "上一层", () -> projection.stepLayer(-1));
        button(66, 26, 56, "下一层", () -> projection.stepLayer(1));
        button(124, 26, w - 132, loan ? "§e库存优先 · 缺料贷款" : "§b仅用库存 · 点击允许贷款", () -> {
            loan = !loan;
            init();
        });
        int third = (w - 24) / 3;
        button(8, 48, third, "§a填当前层", () -> fill(1));
        button(12 + third, 48, third, "§a底层至本层", () -> fill(2));
        button(16 + third * 2, 48, w - 24 - third * 2, "§a填整座", () -> fill(0));

        button(w - 134, 6, 62, "§6去还款", () -> Minecraft.getInstance().setScreen(new LoanLedgerScreen(this)));
        button(w - 68, 6, 60, "返回", this::onClose);
    }

    private void fill(int mode) {
        if (!projection.active || projection.positioningMode || minecraft.player.isCreative()) {
            ClientState.get().showToast("请在生存模式下先锚定蓝图", true);
            return;
        }
        projection.layerMode = mode;
        projection.markDirty();
        projection.saveAnchorToConfig();
        WorldSculptScreen.sendProjectionFill(projection, mode, true, loan);
    }

    @Override
    public void render(GuiGraphics g, int mx, int my, float partial) {
        renderBackground(g);
        int h = 176 + visible * 13;
        g.fill(x, y, x + w, y + h, 0xFA101928);
        g.renderOutline(x, y, w, h, 0xFF4587A2);
        g.drawString(font, "§b生存填充  §f第 " + (projection.layerY + 1) + " / " + projection.sizeY + " 层", x + 9, y + 10, 0xFFFFFF);
        g.drawString(font, "按蓝图整层补空位，忽略显示筛选。仅施工已加载区块。", x + 9, y + 72, 0xAFC4D6);
        g.drawString(font, "不覆盖错块，不复制容器内容。生存填充不可撤销。", x + 9, y + 85, 0xAFC4D6);
        g.fill(x + 8, y + 99, x + w - 8, y + 100, 0xFF315572);

        if (result != null) {
            boolean failed = isFailureStatus(result.status());
            g.drawString(font,
                    "上次填 " + result.placed() + " 格 · 扣 " + result.paid() + " · 借 " + result.borrowed() + " · 跳过 " + result.skipped(),
                    x + 9, y + 105, 0xC6E4FC);

            if (failed) {
                int bx = x + 9, by = y + 120, bw = w - 18;
                List<FormattedCharSequence> lines = font.split(Component.literal("§c⚠ " + result.status()), bw - 10);
                int maxLines = Math.max(2, (h - 144) / 11);
                int showLines = Math.min(lines.size(), maxLines);
                int bh = showLines * 11 + 10;
                g.fill(bx, by, bx + bw, by + bh, 0xCC4A1616);
                g.renderOutline(bx, by, bw, bh, 0xFFFF6860);
                for (int i = 0; i < showLines; i++) {
                    g.drawString(font, lines.get(i), bx + 5, by + 5 + i * 11, 0xFFFFDFD8, false);
                }
                g.drawString(font, "§7提示：可输入 /ws invcheck 或 /pocketpages inspect 排查异常格位", x + 9, by + bh + 6, 0xAFC4D6, false);
                if (!rows.isEmpty()) {
                    int ryStart = by + bh + 20;
                    int remH = (y + h - 18) - ryStart;
                    int remRows = Math.max(0, remH / 13);
                    for (int i = 0; i < remRows && i + offset < rows.size(); i++) {
                        drawRow(g, rows.get(i + offset), ryStart + i * 13, mx, my);
                    }
                }
            } else {
                g.drawString(font, "材料（点击聚焦）", x + 9, y + 120, 0x79DEEF);
                g.drawString(font, "仍缺", x + w - 118, y + 120, 0xFFC674);
                g.drawString(font, "已借", x + w - 58, y + 120, 0xFFDA76);
                for (int i = 0; i < visible && i + offset < rows.size(); i++) {
                    drawRow(g, rows.get(i + offset), y + 134 + i * 13, mx, my);
                }
                if (rows.isEmpty()) {
                    g.drawString(font, "§a本次填充正常完成，无缺料或新增贷款记录", x + 9, y + 134, 0x8CE8B2);
                }
                List<FormattedCharSequence> statusLines = font.split(
                        Component.literal(result.status() + (rows.size() > visible ? " · 滚轮翻阅" : "")), w - 18);
                int sy = y + h - Math.min(2, statusLines.size()) * 11 - 5;
                for (int i = 0; i < Math.min(2, statusLines.size()); i++) {
                    g.drawString(font, statusLines.get(i), x + 9, sy + i * 11, 0xAFC4D6, false);
                }
            }
        } else {
            g.drawString(font, "选择上方范围开始填充，结算后在这里查看缺料与借款详情。", x + 9, y + 110, 0x93DBEA);
        }
        super.render(g, mx, my, partial);
    }

    private void drawRow(GuiGraphics g, S2CFillReport.Row row, int ry, int mx, int my) {
        boolean hov = mx >= x + 8 && mx < x + w - 8 && my >= ry - 1 && my < ry + 11;
        boolean focused = row.id().equals(projection.focusBlockId);
        if (focused) g.fill(x + 8, ry - 1, x + w - 8, ry + 11, 0x4440E0A0);
        else if (hov) g.fill(x + 8, ry - 1, x + w - 8, ry + 11, 0x335AE2FF);
        g.drawString(font, font.plainSubstrByWidth(ClientState.getBlockDisplayName(row.id()), w - 132),
                x + 9, ry, focused ? 0x7BFFB0 : 0xE0E9FA);
        g.drawString(font, "" + row.missing(), x + w - 118, ry, row.missing() > 0 ? 0xFF966C : 0x8EABB4);
        g.drawString(font, "" + row.borrowed(), x + w - 58, ry, 0xFFDE80);
    }

    @Override
    public boolean mouseClicked(double mx, double my, int button) {
        if (button == 0 && result != null && !isFailureStatus(result.status()) && !rows.isEmpty()) {
            if (mx >= x + 8 && mx < x + w - 8 && my >= y + 134 && my < y + 134 + visible * 13) {
                int idx = offset + (int) ((my - (y + 134)) / 13);
                if (idx >= 0 && idx < rows.size()) {
                    String bid = rows.get(idx).id();
                    if (bid.equals(projection.focusBlockId)) {
                        projection.focusBlockId = "";
                        ClientState.get().showToast("已取消单一材质聚焦", false);
                    } else {
                        projection.focusBlockId = bid;
                        ClientState.get().showToast("已聚焦缺料材质: " + ClientState.getBlockDisplayName(bid), false);
                    }
                    projection.markDirty();
                    return true;
                }
            }
        }
        return super.mouseClicked(mx, my, button);
    }

    @Override
    public boolean mouseScrolled(double mx, double my, double dy) {
        offset = Math.max(0, Math.min(Math.max(0, rows.size() - visible), offset + (dy > 0 ? -1 : 1)));
        return true;
    }

    @Override
    public void onClose() {
        minecraft.setScreen(parent);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
