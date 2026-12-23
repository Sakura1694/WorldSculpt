package com.worldsculpt.client.gui;

import com.worldsculpt.client.ClientState;
import com.worldsculpt.network.C2SActionPacket;
import com.worldsculpt.network.SculptNetwork;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/**
 * Lightweight post-paste confirmation modal:
 * Lets the player continue pasting, finish & clear blueprint preview, or undo the paste cleanly.
 */
public final class BlueprintConfirmScreen extends Screen {
    private int px, py;
    private static final int PW = 290;
    private static final int PH = 114;

    public BlueprintConfirmScreen() {
        super(Component.literal("蓝图粘贴确认"));
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    protected void init() {
        clearWidgets();
        px = (width - PW) / 2;
        py = (height - PH) / 2;
        ClientState st = ClientState.get();

        // 1. Continue pasting (keep preview active)
        addRenderableWidget(Button.builder(Component.literal("§a继续复制粘贴"), b -> {
            onClose();
        }).bounds(px + 12, py + 40, 84, 22).build());

        // 2. Finish & clear clipboard preview so it won't interfere
        addRenderableWidget(Button.builder(Component.literal("§b完成并清理"), b -> {
            st.clearClipboardPreview();
            st.showToast("已完成粘贴并清理蓝图预览", false);
            onClose();
        }).bounds(px + 102, py + 40, 84, 22).build());

        // 3. Undo this paste (keeps blueprint preview so player can realign & re-paste!)
        addRenderableWidget(Button.builder(Component.literal("§e撤回本次粘贴"), b -> {
            SculptNetwork.sendToServer(C2SActionPacket.simple(C2SActionPacket.ActionType.UNDO));
            st.showToast("已撤回本次粘贴（蓝图预览已保留，可重新对齐）", false);
            onClose();
        }).bounds(px + 192, py + 40, 86, 22).build());

        // 4. Auto-continue toggle
        addRenderableWidget(Button.builder(
                Component.literal(st.blueprintAutoContinue ? "§a☑ 连贴模式（本次会话不再弹窗）" : "☐ 连贴模式（本次会话不再弹窗）"),
                b -> {
                    st.blueprintAutoContinue = !st.blueprintAutoContinue;
                    init();
                }).bounds(px + 12, py + 72, PW - 24, 20).build());
    }

    @Override
    public void render(GuiGraphics g, int mx, int my, float partialTick) {
        g.fill(0, 0, width, height, 0x5506090F);
        g.fill(px, py, px + PW, py + PH, 0xEE141923);
        g.fill(px, py, px + PW, py + 2, 0xFF5AE2FF);
        g.renderOutline(px, py, PW, PH, 0xFF3A6088);

        g.drawCenteredString(font, "蓝图已粘贴完成 — 是否继续复制？", px + PW / 2, py + 12, 0xFFEAF6FF);
        g.drawCenteredString(font, "选择「完成并清理」将退出蓝图模式，避免干扰后续建造", px + PW / 2, py + 25, 0xFF90A8C2);
        g.drawCenteredString(font, "提示：按 ESC 键等同于「继续复制粘贴」", px + PW / 2, py + 98, 0xFF7088A4);

        super.render(g, mx, my, partialTick);
    }

    @Override
    public void onClose() {
        Minecraft.getInstance().setScreen(null);
    }
}
