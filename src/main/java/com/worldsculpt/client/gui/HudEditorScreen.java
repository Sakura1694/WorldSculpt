package com.worldsculpt.client.gui;

import com.worldsculpt.client.ClientState;
import com.worldsculpt.client.PaletteStorage;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import javax.annotation.Nullable;

/**
 * Interactive WYSIWYG HUD editor: drag HUD anywhere on screen, tune scale (0.6x..1.6x),
 * adjust background transparency (0%..100%), toggle visibility, or reset to default.
 */
public final class HudEditorScreen extends Screen {
    @Nullable private final Screen parent;

    private boolean dragging = false;
    private double dragOffsetX = 0;
    private double dragOffsetY = 0;

    private static final int SAMPLE_W = 196;
    private static final int SAMPLE_H = 52;

    public HudEditorScreen(@Nullable Screen parent) {
        super(Component.literal("HUD 自由编辑器"));
        this.parent = parent;
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    protected void init() {
        clearWidgets();
        PaletteStorage.StorageData cfg = PaletteStorage.get();

        int barW = 356;
        int barX = (width - barW) / 2;
        int barY = height - 62;

        addRenderableWidget(Button.builder(Component.literal(cfg.hudVisible ? "§aHUD显示: 开" : "§cHUD显示: 关"), b -> {
            cfg.hudVisible = !cfg.hudVisible;
            PaletteStorage.save();
            init();
        }).bounds(barX, barY, 78, 18).build());

        addRenderableWidget(Button.builder(Component.literal("缩放-"), b -> {
            cfg.hudScale = Math.max(0.6f, Math.round((cfg.hudScale - 0.1f) * 10f) / 10f);
            PaletteStorage.save();
        }).bounds(barX + 82, barY, 38, 18).build());

        addRenderableWidget(Button.builder(Component.literal("缩放+"), b -> {
            cfg.hudScale = Math.min(1.6f, Math.round((cfg.hudScale + 0.1f) * 10f) / 10f);
            PaletteStorage.save();
        }).bounds(barX + 122, barY, 38, 18).build());

        addRenderableWidget(Button.builder(Component.literal("透明-"), b -> {
            cfg.hudAlpha = Math.max(0.0f, Math.round((cfg.hudAlpha - 0.1f) * 10f) / 10f);
            PaletteStorage.save();
        }).bounds(barX + 164, barY, 38, 18).build());

        addRenderableWidget(Button.builder(Component.literal("透明+"), b -> {
            cfg.hudAlpha = Math.min(1.0f, Math.round((cfg.hudAlpha + 0.1f) * 10f) / 10f);
            PaletteStorage.save();
        }).bounds(barX + 204, barY, 38, 18).build());

        addRenderableWidget(Button.builder(Component.literal("恢复默认"), b -> {
            cfg.hudVisible = true;
            cfg.compassVisible = true;
            cfg.hudUseCustomPos = false;
            cfg.hudPosition = 0;
            cfg.hudRelX = 0.22f;
            cfg.hudRelY = 0.02f;
            cfg.hudScale = 1.0f;
            cfg.hudAlpha = 0.74f;
            PaletteStorage.save();
            init();
        }).bounds(barX + 246, barY, 54, 18).build());

        addRenderableWidget(Button.builder(Component.literal("§b完成"), b -> {
            PaletteStorage.save();
            Minecraft.getInstance().setScreen(parent);
        }).bounds(barX + 304, barY, 52, 18).build());

        // Quick preset corners row + Top Compass toggle
        int row2Y = barY + 22;
        String[] presets = {"小地图右侧", "右上角", "右下角", "左下角"};
        for (int i = 0; i < presets.length; i++) {
            final int pIdx = i;
            addRenderableWidget(Button.builder(Component.literal(presets[i]), b -> {
                cfg.hudUseCustomPos = false;
                cfg.hudPosition = pIdx;
                cfg.hudVisible = true;
                PaletteStorage.save();
                init();
            }).bounds(barX + i * 66, row2Y, 63, 16).build());
        }
        addRenderableWidget(Button.builder(Component.literal(cfg.compassVisible ? "§a顶部指南针: 开" : "§7顶部指南针: 关"), b -> {
            cfg.compassVisible = !cfg.compassVisible;
            PaletteStorage.save();
            init();
        }).bounds(barX + 264, row2Y, 92, 16).build());
    }

    private int[] computePreviewRect() {
        PaletteStorage.StorageData cfg = PaletteStorage.get();
        int scaledW = Math.round(SAMPLE_W * cfg.hudScale);
        int scaledH = Math.round(SAMPLE_H * cfg.hudScale);
        int x, y;
        if (cfg.hudUseCustomPos) {
            x = Math.round(cfg.hudRelX * width);
            y = Math.round(cfg.hudRelY * height);
        } else {
            switch (cfg.hudPosition) {
                case 1 -> { x = width - scaledW - 8; y = 8; }
                case 2 -> { x = width - scaledW - 8; y = height - scaledH - 8; }
                case 3 -> { x = 8; y = height - scaledH - 8; }
                default -> { x = 112; y = 8; }
            }
        }
        x = Math.max(2, Math.min(Math.max(2, width - scaledW - 2), x));
        y = Math.max(2, Math.min(Math.max(2, height - scaledH - 2), y));
        return new int[]{x, y, scaledW, scaledH};
    }

    @Override
    public boolean mouseClicked(double mx, double my, int button) {
        if (super.mouseClicked(mx, my, button)) return true;
        if (button == 0) {
            int[] r = computePreviewRect();
            if (mx >= r[0] && mx <= r[0] + r[2] && my >= r[1] && my <= r[1] + r[3]) {
                dragging = true;
                dragOffsetX = mx - r[0];
                dragOffsetY = my - r[1];
                return true;
            }
        }
        return false;
    }

    @Override
    public boolean mouseDragged(double mx, double my, int button, double dx, double dy) {
        if (dragging && button == 0) {
            PaletteStorage.StorageData cfg = PaletteStorage.get();
            int scaledW = Math.round(SAMPLE_W * cfg.hudScale);
            int scaledH = Math.round(SAMPLE_H * cfg.hudScale);
            float nx = (float) Math.max(2.0, Math.min(Math.max(2.0, width - scaledW - 2), mx - dragOffsetX));
            float ny = (float) Math.max(2.0, Math.min(Math.max(2.0, height - scaledH - 2), my - dragOffsetY));
            cfg.hudUseCustomPos = true;
            cfg.hudRelX = nx / Math.max(1, width);
            cfg.hudRelY = ny / Math.max(1, height);
            return true;
        }
        return super.mouseDragged(mx, my, button, dx, dy);
    }

    @Override
    public boolean mouseReleased(double mx, double my, int button) {
        if (dragging && button == 0) {
            dragging = false;
            PaletteStorage.save();
            return true;
        }
        return super.mouseReleased(mx, my, button);
    }

    @Override
    public void render(GuiGraphics g, int mx, int my, float partialTick) {
        g.fill(0, 0, width, height, 0x55080C12);

        PaletteStorage.StorageData cfg = PaletteStorage.get();
        int[] r = computePreviewRect();

        // Draw live draggable HUD card
        g.pose().pushPose();
        g.pose().translate(r[0], r[1], 0);
        g.pose().scale(cfg.hudScale, cfg.hudScale, 1.0f);

        int alphaByte = Math.round(cfg.hudAlpha * 255f) & 0xFF;
        int bgCol = (alphaByte << 24) | 0x101622;
        int borderCol = dragging ? 0xFFFFD84D : (cfg.hudVisible ? 0xFF5AE2FF : 0xFF707A8A);
        g.fill(0, 0, SAMPLE_W, SAMPLE_H, bgCol);
        g.fill(0, 0, 3, SAMPLE_H, borderCol);
        g.renderOutline(0, 0, SAMPLE_W, SAMPLE_H, borderCol);

        ClientState st = ClientState.get();
        g.drawString(font, "塑界工坊 | " + st.toolMode.label + (cfg.hudVisible ? "" : " (已隐藏)"), 8, 5, st.toolMode.accentColor);
        g.drawString(font, "材质: " + st.getActivePatternLabel(), 8, 17, 0xFFEAF2FA);
        g.drawString(font, "按住左键拖拽此框体到屏幕任意位置", 8, 29, 0xFF9FB4CC);
        g.drawString(font, String.format("缩放 %.1fx | 透明度 %d%%", cfg.hudScale, Math.round(cfg.hudAlpha * 100f)), 8, 40, 0xFF5AE2FF);
        g.pose().popPose();

        // Bottom control bar backdrop
        int barW = 370;
        int barX = (width - barW) / 2;
        int barY = height - 78;
        g.fill(barX, barY, barX + barW, height - 12, 0xE6141923);
        g.renderOutline(barX, barY, barW, height - 12 - barY, 0xFF2D4360);
        String info = String.format("HUD 自由编辑  |  缩放: %.1fx  |  背景透明度: %d%%  |  直接拖拽预览卡片移动",
                cfg.hudScale, Math.round(cfg.hudAlpha * 100f));
        g.drawCenteredString(font, info, width / 2, barY + 4, 0xFFE8F4FF);

        super.render(g, mx, my, partialTick);
    }

    @Override
    public void onClose() {
        PaletteStorage.save();
        Minecraft.getInstance().setScreen(parent);
    }
}
