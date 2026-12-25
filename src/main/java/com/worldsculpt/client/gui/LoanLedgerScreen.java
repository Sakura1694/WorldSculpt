package com.worldsculpt.client.gui;

import com.worldsculpt.client.ClientProjection;
import com.worldsculpt.client.ClientState;
import com.worldsculpt.network.C2SActionPacket;
import com.worldsculpt.network.SculptNetwork;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Projection Loan Ledger & Repayment Screen ("先盖后还" 账本与还款面板).
 * - Shows owed blocks with icons and shulker/stack formatting
 * - One-click Repay All / Repay Single with per-request UUID replay protection
 * - Supports PocketPages 3.1.0+ API v1 (cross-page / scrolled rows) and vanilla inventories
 * - Displays unresolved/uncertain settlement banner and OP reconcile button when needed
 * - OP-adjustable server credit limit (0 = unlimited, default 1024)
 */
public class LoanLedgerScreen extends Screen {
    private final Screen parent;
    private int px, py, pw, ph;
    private int listX, listY, listW, listH;
    private int scrollOffset = 0;
    private String limitInputText;
    private boolean lastHasUnresolvedTx = false;
    private boolean confirmClearDebt = false;
    private static final int ROW_H = 22;

    public LoanLedgerScreen(Screen parent) {
        super(Component.literal("投影贷款账本"));
        this.parent = parent;
        this.limitInputText = String.valueOf(ClientProjection.get().loanCreditLimit);
        SculptNetwork.sendToServer(C2SActionPacket.simple(C2SActionPacket.ActionType.PROJECTION_LOAN_SYNC));
    }

    private boolean canClearDebt(ClientProjection proj) {
        Minecraft mc = Minecraft.getInstance();
        return proj.loanCanEditLimit || (mc.player != null && mc.player.isCreative());
    }

    @Override
    protected void init() {
        clearWidgets();
        pw = Math.min(410, width - 24);
        ph = Math.min(316, height - 28);
        px = (width - pw) / 2;
        py = (height - ph) / 2;

        ClientProjection proj = ClientProjection.get();
        lastHasUnresolvedTx = !proj.loanUnresolvedTxId.isEmpty();

        int barY = py + 36;
        addRenderableWidget(Button.builder(Component.literal("§a★ 一键用背包材料还款"), b -> {
            confirmClearDebt = false;
            CompoundTag t = new CompoundTag();
            t.putString("reqId", UUID.randomUUID().toString());
            SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.PROJECTION_LOAN_REPAY, t));
        }).bounds(px + 10, barY, 124, 18).build());

        addRenderableWidget(Button.builder(Component.literal("刷新"), b -> {
            confirmClearDebt = false;
            SculptNetwork.sendToServer(C2SActionPacket.simple(C2SActionPacket.ActionType.PROJECTION_LOAN_SYNC));
        }).bounds(px + 137, barY, 34, 18).build());

        if (proj.loanCanEditLimit) {
            EditBox limBox = new EditBox(font, px + 175, barY + 1, 48, 16, Component.literal("额度"));
            limBox.setValue(limitInputText);
            limBox.setMaxLength(6);
            limBox.setFilter(s -> s.isEmpty() || s.matches("\\d+"));
            limBox.setResponder(s -> limitInputText = s);
            addRenderableWidget(limBox);

            addRenderableWidget(Button.builder(Component.literal("§e设额度"), b -> {
                confirmClearDebt = false;
                try {
                    int val = limitInputText.isEmpty() ? 0 : Integer.parseInt(limitInputText);
                    CompoundTag t = new CompoundTag();
                    t.putInt("limit", Math.max(0, Math.min(100_000, val)));
                    SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.PROJECTION_LOAN_SET_LIMIT, t));
                } catch (NumberFormatException ignored) {
                    ClientState.get().showToast("请输入有效的非负整数额度", true);
                }
            }).bounds(px + 226, barY, 46, 18).build());
        }

        if (canClearDebt(proj)) {
            int clearX = proj.loanCanEditLimit ? (px + 276) : (px + 175);
            int clearW = Math.min(124, (px + pw - 10) - clearX);
            String clearLbl = confirmClearDebt ? "§c确认清空欠款?" : "§c清空欠款";
            addRenderableWidget(Button.builder(Component.literal(clearLbl), b -> {
                if (!confirmClearDebt) {
                    confirmClearDebt = true;
                    ClientState.get().showToast("再次点击「确认清空欠款」将清零当前欠款并解除锁定（OP/创造可用）", false);
                    init();
                    return;
                }
                confirmClearDebt = false;
                CompoundTag t = new CompoundTag();
                t.putBoolean("clearAll", true);
                SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.PROJECTION_LOAN_RECONCILE, t));
                init();
            }).bounds(clearX, barY, clearW, 18).build());
        }

        int listTopOffset = 60;
        if (lastHasUnresolvedTx) {
            listTopOffset = 84;
            if (proj.loanCanEditLimit) {
                addRenderableWidget(Button.builder(Component.literal("§cOP确认对账"), b -> {
                    SculptNetwork.sendToServer(C2SActionPacket.simple(C2SActionPacket.ActionType.PROJECTION_LOAN_RECONCILE));
                }).bounds(px + pw - 92, py + 59, 82, 18).build());
            }
        }

        listX = px + 10;
        listY = py + listTopOffset;
        listW = pw - 20;
        listH = ph - listTopOffset - 38;

        addRenderableWidget(Button.builder(Component.literal("返回面板"), b -> onClose())
                .bounds(px + pw - 74, py + ph - 24, 64, 18).build());
    }

    private int visibleRows() {
        return Math.max(1, listH / ROW_H);
    }

    private List<Map.Entry<String, Integer>> getDebtEntries() {
        List<Map.Entry<String, Integer>> list = new ArrayList<>(ClientProjection.get().loanDebts.entrySet());
        list.sort((a, b) -> Integer.compare(b.getValue(), a.getValue()));
        return list;
    }

    @Override
    public void render(GuiGraphics gg, int mouseX, int mouseY, float partialTick) {
        ClientProjection proj = ClientProjection.get();
        boolean hasUnresolved = !proj.loanUnresolvedTxId.isEmpty();
        if (hasUnresolved != lastHasUnresolvedTx) {
            init();
        }

        gg.fill(0, 0, width, height, 0x77000000);
        gg.fill(px, py, px + pw, py + ph, 0xF0141923);
        gg.fill(px, py, px + pw, py + 32, 0xFF1B2333);
        gg.renderOutline(px, py, pw, ph, 0xFFFFD84D);

        String limStr = proj.loanCreditLimit <= 0 ? "不限" : String.valueOf(proj.loanCreditLimit);
        gg.drawString(font, "§6投影贷款账本（先盖后还）", px + 10, py + 6, 0xFFFFFFFF, false);
        String summary = "§e当前总欠款: §f" + proj.loanTotalDebt + " §7/ 额度 " + limStr
                + " §7| 共 " + proj.loanDebts.size() + " 种材料";
        gg.drawString(font, summary, px + 10, py + 19, 0xFFD0DCEB, false);

        if (hasUnresolved) {
            gg.fill(px + 10, py + 58, px + pw - 10, py + 79, 0xCC4A1616);
            gg.renderOutline(px + 10, py + 58, pw - 20, 21, 0xFFFF5555);
            String warn = "§c⚠ 待对账事务[" + proj.loanUnresolvedTxId + "]: §f" + proj.loanUnresolvedTxReason;
            int maxW = proj.loanCanEditLimit ? (pw - 110) : (pw - 28);
            gg.drawString(font, font.plainSubstrByWidth(warn, maxW), px + 14, py + 65, 0xFFFFD0D0, false);
        }

        gg.fill(listX, listY, listX + listW, listY + listH, 0xCC0A0E16);
        gg.renderOutline(listX, listY, listW, listH, 0xFF2B3548);

        List<Map.Entry<String, Integer>> rows = getDebtEntries();
        int maxScr = Math.max(0, rows.size() - visibleRows());
        if (scrollOffset > maxScr) scrollOffset = maxScr;

        for (int i = 0; i < visibleRows(); i++) {
            int idx = scrollOffset + i;
            if (idx >= rows.size()) break;
            Map.Entry<String, Integer> e = rows.get(idx);
            String blockId = e.getKey();
            int owed = e.getValue();
            int ry = listY + i * ROW_H;

            boolean hov = mouseX >= listX && mouseX < listX + listW && mouseY >= ry && mouseY < ry + ROW_H;
            if (hov) {
                gg.fill(listX + 1, ry + 1, listX + listW - 1, ry + ROW_H - 1, 0x38FFD84D);
            } else if (i % 2 == 1) {
                gg.fill(listX + 1, ry, listX + listW - 1, ry + ROW_H, 0x1EFFFFFF);
            }

            ItemStack icon = com.worldsculpt.common.BlockItemResolver.resolveDisplayStack(blockId);
            if (!icon.isEmpty()) gg.renderFakeItem(icon, listX + 4, ry + 3);

            String disp = font.plainSubstrByWidth(com.worldsculpt.common.BlockItemResolver.resolveDisplayName(blockId), 145);
            gg.drawString(font, disp, listX + 24, ry + 7, 0xFFFFFFFF, false);

            String owedTxt = "§e欠 " + owed + " §7(" + ClientProjection.formatStackCount(owed) + ")";
            int ow = font.width(owedTxt);
            gg.drawString(font, owedTxt, listX + listW - ow - 58, ry + 7, 0xFFFFE599, false);

            // Inline clickable [还此项] button box
            int bx = listX + listW - 50;
            int by = ry + 3;
            boolean bHov = mouseX >= bx && mouseX < bx + 44 && mouseY >= by && mouseY < by + 16;
            gg.fill(bx, by, bx + 44, by + 16, bHov ? 0xCC2A5B3E : 0xAA1C3A2B);
            gg.renderOutline(bx, by, 44, 16, 0xFF55FF88);
            gg.drawCenteredString(font, "§a还此项", bx + 22, by + 4, 0xFFFFFFFF);
        }

        if (rows.isEmpty()) {
            gg.drawString(font, "§a目前无欠款！按投影贷款键可优先扣背包、缺料自动赊账。", listX + 10, listY + 14, 0xFF88E8A8, false);
        }

        String tip1 = "§7防刷保护: 挖掉未还清的贷款方块不掉落物品，并自动核销欠款（OP/创造可用「清空欠款」或 /ws loan clear）";
        String tip2 = "§7已支持 PocketPages 跨页扣料及植株/墙挂方块自动对应物品还款";
        gg.drawString(font, font.plainSubstrByWidth(tip1, pw - 90), px + 10, py + ph - 32, 0xFF8FA6C0, false);
        gg.drawString(font, font.plainSubstrByWidth(tip2, pw - 90), px + 10, py + ph - 20, 0xFF748CA6, false);

        super.render(gg, mouseX, mouseY, partialTick);
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (button == 0 && mouseX >= listX && mouseX < listX + listW && mouseY >= listY && mouseY < listY + listH) {
            int rowIdx = scrollOffset + (int) ((mouseY - listY) / ROW_H);
            List<Map.Entry<String, Integer>> rows = getDebtEntries();
            if (rowIdx >= 0 && rowIdx < rows.size()) {
                int bx = listX + listW - 50;
                if (mouseX >= bx && mouseX < bx + 44) {
                    CompoundTag t = new CompoundTag();
                    t.putString("blockId", rows.get(rowIdx).getKey());
                    t.putString("reqId", UUID.randomUUID().toString());
                    SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.PROJECTION_LOAN_REPAY, t));
                    return true;
                }
            }
        }
        return super.mouseClicked(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double delta) {
        int maxScr = Math.max(0, ClientProjection.get().loanDebts.size() - visibleRows());
        scrollOffset = Math.max(0, Math.min(maxScr, scrollOffset - (delta > 0 ? 2 : -2)));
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
