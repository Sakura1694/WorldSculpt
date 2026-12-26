package com.worldsculpt.client.gui;

import com.worldsculpt.client.ClientState;
import com.worldsculpt.client.CompassHudRenderer;
import com.worldsculpt.client.PaletteStorage;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractButton;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import javax.annotation.Nullable;

/**
 * v4.0.0 Dark-Glass Interactive WYSIWYG HUD & Compass Editor:
 * - Drag HUD card AND Compass freely anywhere on screen (with magnetic horizontal center snap for Compass)
 * - Toggle Minimal HUD (hide bottom keybind help line), Compass style (Classic Card / 1-Line Minimalist),
 *   and Compass content (Direction+XYZ / Direction only / XYZ only)
 * - Tune HUD scale (0.6x..1.6x), background transparency (0%..100%), or reset to default.
 */
public final class HudEditorScreen extends Screen {
    @Nullable private final Screen parent;

    private enum DragTarget { NONE, HUD, COMPASS }
    private DragTarget dragTarget = DragTarget.NONE;
    private double dragOffsetX = 0;
    private double dragOffsetY = 0;
    private boolean compassSnappedCenter = false;

    private static final int SAMPLE_W = 216;
    private static final int SAMPLE_H_FULL = 56;
    private static final int SAMPLE_H_MIN = 44;

    public HudEditorScreen(@Nullable Screen parent) {
        super(Component.literal("HUD 与指南针自由编辑器"));
        this.parent = parent;
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    private int sampleHeight(PaletteStorage.StorageData cfg) {
        return cfg.hudMinimal ? SAMPLE_H_MIN : SAMPLE_H_FULL;
    }

    private void addGlassBtn(int x, int y, int w, int h, String label, boolean active, Runnable action) {
        addRenderableWidget(new GlassButton(x, y, w, h, label, active, action));
    }

    @Override
    protected void init() {
        clearWidgets();
        PaletteStorage.StorageData cfg = PaletteStorage.get();

        int barW = 388;
        int barX = (width - barW) / 2;
        int row1Y = height - 60;
        int row2Y = height - 38;

        // Row 1 (388px exact): HUD controls
        int x = barX;
        addGlassBtn(x, row1Y, 56, 18, cfg.hudVisible ? "§aHUD:开" : "§cHUD:关", cfg.hudVisible, () -> {
            cfg.hudVisible = !cfg.hudVisible;
            PaletteStorage.save();
            init();
        });
        x += 58;
        addGlassBtn(x, row1Y, 66, 18, cfg.hudMinimal ? "§b极简HUD" : "§7完整HUD", cfg.hudMinimal, () -> {
            cfg.hudMinimal = !cfg.hudMinimal;
            PaletteStorage.save();
            init();
        });
        x += 68;
        addGlassBtn(x, row1Y, 38, 18, "缩放-", false, () -> {
            cfg.hudScale = Math.max(0.6f, Math.round((cfg.hudScale - 0.1f) * 10f) / 10f);
            PaletteStorage.save();
        });
        x += 40;
        addGlassBtn(x, row1Y, 38, 18, "缩放+", false, () -> {
            cfg.hudScale = Math.min(1.6f, Math.round((cfg.hudScale + 0.1f) * 10f) / 10f);
            PaletteStorage.save();
        });
        x += 40;
        addGlassBtn(x, row1Y, 38, 18, "透明-", false, () -> {
            cfg.hudAlpha = Math.max(0.0f, Math.round((cfg.hudAlpha - 0.1f) * 10f) / 10f);
            PaletteStorage.save();
        });
        x += 40;
        addGlassBtn(x, row1Y, 38, 18, "透明+", false, () -> {
            cfg.hudAlpha = Math.min(1.0f, Math.round((cfg.hudAlpha + 0.1f) * 10f) / 10f);
            PaletteStorage.save();
        });
        x += 40;
        addGlassBtn(x, row1Y, 52, 18, "恢复默认", false, () -> {
            cfg.hudVisible = true;
            cfg.hudMinimal = false;
            cfg.hudUseCustomPos = false;
            cfg.hudPosition = 0;
            cfg.hudRelX = 0.22f;
            cfg.hudRelY = 0.02f;
            cfg.hudScale = 1.0f;
            cfg.hudAlpha = 0.74f;
            cfg.compassVisible = true;
            cfg.compassUseCustomPos = false;
            cfg.compassRelX = 0.5f;
            cfg.compassRelY = 0.01f;
            cfg.compassMinimalLine = false;
            cfg.compassContentMode = CompassHudRenderer.CONTENT_BOTH;
            PaletteStorage.save();
            init();
        });
        x += 54;
        addGlassBtn(x, row1Y, 48, 18, "§b完成", true, () -> {
            PaletteStorage.save();
            Minecraft.getInstance().setScreen(parent);
        });

        // Row 2 (388px exact): HUD corner presets + Compass style/content controls (no Jade preset)
        int x2 = barX;
        String[] presets = {"地图右", "右上", "右下", "左下"};
        int[] presetWs = {46, 36, 36, 36};
        for (int i = 0; i < presets.length; i++) {
            final int pIdx = i;
            boolean sel = !cfg.hudUseCustomPos && cfg.hudPosition == pIdx;
            addGlassBtn(x2, row2Y, presetWs[i], 18, presets[i], sel, () -> {
                cfg.hudUseCustomPos = false;
                cfg.hudPosition = pIdx;
                cfg.hudVisible = true;
                PaletteStorage.save();
                init();
            });
            x2 += presetWs[i] + 2;
        }
        x2 += 4; // subtle visual gap between HUD presets and Compass controls

        addGlassBtn(x2, row2Y, 66, 18, cfg.compassVisible ? "§a指南针:开" : "§7指南针:关", cfg.compassVisible, () -> {
            cfg.compassVisible = !cfg.compassVisible;
            PaletteStorage.save();
            init();
        });
        x2 += 68;
        addGlassBtn(x2, row2Y, 74, 18, cfg.compassMinimalLine ? "§b款:极简线" : "§f款:卡片", cfg.compassMinimalLine, () -> {
            cfg.compassMinimalLine = !cfg.compassMinimalLine;
            PaletteStorage.save();
            init();
        });
        x2 += 76;
        String contentLbl = "显:" + CompassHudRenderer.getContentModeLabel(cfg.compassContentMode);
        addGlassBtn(x2, row2Y, 78, 18, contentLbl, cfg.compassVisible, () -> {
            cfg.compassContentMode = (cfg.compassContentMode + 1) % 3;
            PaletteStorage.save();
            init();
        });
    }

    private int[] computeHudPreviewRect() {
        PaletteStorage.StorageData cfg = PaletteStorage.get();
        int scaledW = Math.round(SAMPLE_W * cfg.hudScale);
        int scaledH = Math.round(sampleHeight(cfg) * cfg.hudScale);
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
            PaletteStorage.StorageData cfg = PaletteStorage.get();
            // Check Compass hit box first so dragging it near HUD card is effortless
            if (cfg.compassVisible) {
                int[] cr = CompassHudRenderer.computeBounds(width, height, cfg);
                if (mx >= cr[0] - 4 && mx <= cr[0] + cr[2] + 4 && my >= cr[1] - 4 && my <= cr[1] + cr[3] + 4) {
                    dragTarget = DragTarget.COMPASS;
                    dragOffsetX = mx - (cr[0] + cr[2] / 2.0);
                    dragOffsetY = my - cr[1];
                    compassSnappedCenter = Math.abs((cr[0] + cr[2] / 2.0) - width / 2.0) <= 1.5;
                    return true;
                }
            }
            int[] r = computeHudPreviewRect();
            if (mx >= r[0] && mx <= r[0] + r[2] && my >= r[1] && my <= r[1] + r[3]) {
                dragTarget = DragTarget.HUD;
                dragOffsetX = mx - r[0];
                dragOffsetY = my - r[1];
                return true;
            }
        }
        return false;
    }

    @Override
    public boolean mouseDragged(double mx, double my, int button, double dx, double dy) {
        if (button == 0 && dragTarget != DragTarget.NONE) {
            PaletteStorage.StorageData cfg = PaletteStorage.get();
            if (dragTarget == DragTarget.COMPASS) {
                int barW = CompassHudRenderer.BAR_W;
                int barH = cfg.compassMinimalLine ? CompassHudRenderer.BAR_H_LINE : CompassHudRenderer.BAR_H_CARD;
                double rawCx = mx - dragOffsetX;
                double minCx = barW / 2.0 + 2.0;
                double maxCx = Math.max(minCx, width - barW / 2.0 - 2.0);
                double clampedCx = Math.max(minCx, Math.min(maxCx, rawCx));
                if (Math.abs(clampedCx - width / 2.0) <= 8.0) {
                    clampedCx = width / 2.0;
                    compassSnappedCenter = true;
                } else {
                    compassSnappedCenter = false;
                }
                double ny = Math.max(2.0, Math.min(Math.max(2.0, height - barH - 2.0), my - dragOffsetY));
                cfg.compassUseCustomPos = true;
                cfg.compassRelX = (float) (clampedCx / Math.max(1, width));
                cfg.compassRelY = (float) (ny / Math.max(1, height));
                return true;
            }
            if (dragTarget == DragTarget.HUD) {
                int scaledW = Math.round(SAMPLE_W * cfg.hudScale);
                int scaledH = Math.round(sampleHeight(cfg) * cfg.hudScale);
                float nx = (float) Math.max(2.0, Math.min(Math.max(2.0, width - scaledW - 2), mx - dragOffsetX));
                float ny = (float) Math.max(2.0, Math.min(Math.max(2.0, height - scaledH - 2), my - dragOffsetY));
                cfg.hudUseCustomPos = true;
                cfg.hudRelX = nx / Math.max(1, width);
                cfg.hudRelY = ny / Math.max(1, height);
                return true;
            }
        }
        return super.mouseDragged(mx, my, button, dx, dy);
    }

    @Override
    public boolean mouseReleased(double mx, double my, int button) {
        if (dragTarget != DragTarget.NONE && button == 0) {
            dragTarget = DragTarget.NONE;
            compassSnappedCenter = false;
            PaletteStorage.save();
            return true;
        }
        return super.mouseReleased(mx, my, button);
    }

    @Override
    public void render(GuiGraphics g, int mx, int my, float partialTick) {
        g.fill(0, 0, width, height, 0x44080C12);

        PaletteStorage.StorageData cfg = PaletteStorage.get();

        // Magnetic horizontal center guide line while dragging compass
        if (dragTarget == DragTarget.COMPASS && compassSnappedCenter) {
            g.fill(width / 2, 0, width / 2 + 1, height, 0x665AE2FF);
        }

        // 1. Live draggable Compass preview
        if (cfg.compassVisible) {
            CompassHudRenderer.render(g, font, Minecraft.getInstance(), width, height, cfg,
                    true, dragTarget == DragTarget.COMPASS);
            int[] cr = CompassHudRenderer.computeBounds(width, height, cfg);
            String cTip = dragTarget == DragTarget.COMPASS
                    ? (compassSnappedCenter ? "§b已吸附水平居中" : "§e拖拽指南针中")
                    : "§7拖拽移动指南针";
            int tw = font.width(cTip);
            int ty = cr[1] + cr[3] + 3;
            if (ty + 10 > height - 86) ty = Math.max(2, cr[1] - 11);
            g.drawString(font, cTip, cr[0] + (cr[2] - tw) / 2, ty, 0xCC9AB8D4, true);
        }

        // 2. Live draggable HUD card preview
        int[] r = computeHudPreviewRect();
        int sampleH = sampleHeight(cfg);
        g.pose().pushPose();
        g.pose().translate(r[0], r[1], 0);
        g.pose().scale(cfg.hudScale, cfg.hudScale, 1.0f);

        int alphaByte = Math.round(cfg.hudAlpha * 255f) & 0xFF;
        int bgCol = (alphaByte << 24) | 0x101622;
        int borderCol = dragTarget == DragTarget.HUD ? 0xFFFFD84D : (cfg.hudVisible ? 0xFF5AE2FF : 0xFF707A8A);
        g.fill(0, 0, SAMPLE_W, sampleH, bgCol);
        g.fill(0, 0, 3, sampleH, borderCol);
        g.renderOutline(0, 0, SAMPLE_W, sampleH, borderCol);

        ClientState st = ClientState.get();
        g.drawString(font, "塑界工坊 | " + st.toolMode.label + (cfg.hudVisible ? "" : " (已隐藏)"), 8, 5, st.toolMode.accentColor, false);
        g.drawString(font, "材质: " + st.getActivePatternLabel(), 8, 17, 0xFFEAF2FA, false);
        g.drawString(font, String.format("缩放 %.1fx | 透明 %d%% | 拖拽移动", cfg.hudScale, Math.round(cfg.hudAlpha * 100f)), 8, 29, 0xFF5AE2FF, false);
        if (!cfg.hudMinimal) {
            g.drawString(font, "§7快捷键提示行（开启「极简HUD」可隐藏）", 8, 42, 0xFF8EA4C0, false);
        }
        g.pose().popPose();

        // 3. Sleek dark-glass bottom control bar
        int barW = 404;
        int barX = (width - barW) / 2;
        int barY = height - 78;
        int barH = 66;
        g.fill(barX, barY, barX + barW, barY + barH, 0xDF0E141E);
        g.fill(barX, barY, barX + barW, barY + 1, 0x995AE2FF);
        g.renderOutline(barX, barY, barW, barH, 0xAA2B405C);
        String info = String.format("HUD 与指南针编辑  |  缩放 %.1fx  |  透明 %d%%  |  直接拖拽上方任意卡片调整位置",
                cfg.hudScale, Math.round(cfg.hudAlpha * 100f));
        g.drawCenteredString(font, info, width / 2, barY + 5, 0xFFE8F4FF);

        super.render(g, mx, my, partialTick);
    }

    @Override
    public void onClose() {
        PaletteStorage.save();
        Minecraft.getInstance().setScreen(parent);
    }

    private final class GlassButton extends AbstractButton {
        private final boolean activeState;
        private final Runnable onPress;

        GlassButton(int x, int y, int w, int h, String label, boolean activeState, Runnable onPress) {
            super(x, y, w, h, Component.literal(label));
            this.activeState = activeState;
            this.onPress = onPress;
        }

        @Override
        public void onPress() {
            onPress.run();
        }

        @Override
        protected void renderWidget(GuiGraphics gg, int mx, int my, float pt) {
            int bg = activeState
                    ? (isHovered ? 0xD8204B66 : 0xCC183A52)
                    : (isHovered ? 0xD0243144 : 0xC0151E2C);
            int border = activeState
                    ? (isHovered ? 0xFF7AEAFF : 0xCC42BBE8)
                    : (isHovered ? 0xAA6A8EB4 : 0x88324864);
            gg.fill(getX(), getY(), getX() + width, getY() + height, bg);
            gg.renderOutline(getX(), getY(), width, height, border);
            String txt = getMessage().getString();
            int tw = font.width(txt);
            int tx = getX() + (width - tw) / 2;
            int ty = getY() + (height - 8) / 2;
            gg.drawString(font, txt, tx, ty, activeState ? 0xFFFFFFFF : 0xFFD6E2F0, false);
        }

        @Override
        protected void updateWidgetNarration(NarrationElementOutput out) {
            defaultButtonNarrationText(out);
        }
    }
}

