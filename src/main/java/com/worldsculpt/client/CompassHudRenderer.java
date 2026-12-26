package com.worldsculpt.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.util.Mth;

/**
 * v4.0.0 Dedicated Compass HUD Renderer.
 * Supports:
 * - Free drag-to-position (custom X/Y persisted in PaletteStorage)
 * - 2 visual styles: Classic Card vs 1-Line Minimalist (no box)
 * - 3 configurable content modes: Direction+XYZ, Direction only, XYZ only
 */
public final class CompassHudRenderer {
    public static final int CONTENT_BOTH = 0;
    public static final int CONTENT_DIR_ONLY = 1;
    public static final int CONTENT_XYZ_ONLY = 2;

    public static final int BAR_W = 196;
    public static final int BAR_H_CARD = 15;
    public static final int BAR_H_LINE = 14;

    private static final float[] COMPASS_DEGS = {-180f, -135f, -90f, -45f, 0f, 45f, 90f, 135f};
    private static final String[] LABELS_BOTH = {"北(-Z)", "东北", "东(+X)", "东南", "南(+Z)", "西南", "西(-X)", "西北"};
    private static final String[] LABELS_DIR = {"北", "东北", "东", "东南", "南", "西南", "西", "西北"};
    private static final String[] LABELS_XYZ = {"-Z", "", "+X", "", "+Z", "", "-X", ""};
    private static final int[] COMPASS_COLORS = {
            0xFF5AE2FF, 0xFF9AB2C8, 0xFFFFD866, 0xFF9AB2C8,
            0xFFFF8C69, 0xFF9AB2C8, 0xFF7BE89A, 0xFF9AB2C8
    };

    private CompassHudRenderer() {}

    public static String getCardinalLabel(int idx, int contentMode) {
        if (idx < 0 || idx >= COMPASS_DEGS.length) return "";
        return switch (contentMode) {
            case CONTENT_DIR_ONLY -> LABELS_DIR[idx];
            case CONTENT_XYZ_ONLY -> LABELS_XYZ[idx];
            default -> LABELS_BOTH[idx];
        };
    }

    public static String getPitchBadge(float pitch, int contentMode) {
        if (pitch < -52.0f) {
            return switch (contentMode) {
                case CONTENT_DIR_ONLY -> "§b↑上";
                case CONTENT_XYZ_ONLY -> "§b↑+Y";
                default -> "§b↑上(+Y)";
            };
        }
        if (pitch > 52.0f) {
            return switch (contentMode) {
                case CONTENT_DIR_ONLY -> "§6↓下";
                case CONTENT_XYZ_ONLY -> "§6↓-Y";
                default -> "§6↓下(-Y)";
            };
        }
        return "";
    }

    public static String getContentModeLabel(int contentMode) {
        return switch (contentMode) {
            case CONTENT_DIR_ONLY -> "仅方向";
            case CONTENT_XYZ_ONLY -> "仅XYZ";
            default -> "方向+XYZ";
        };
    }

    /** Returns {bx, by, barW, barH} clamped within the current screen. */
    public static int[] computeBounds(int screenW, int screenH, PaletteStorage.StorageData cfg) {
        int barW = BAR_W;
        int barH = cfg.compassMinimalLine ? BAR_H_LINE : BAR_H_CARD;
        int bx, by;
        if (cfg.compassUseCustomPos) {
            int cx = Math.round(cfg.compassRelX * screenW);
            bx = cx - barW / 2;
            by = Math.round(cfg.compassRelY * screenH);
        } else {
            bx = (screenW - barW) / 2;
            by = 4;
        }
        bx = Math.max(2, Math.min(Math.max(2, screenW - barW - 2), bx));
        by = Math.max(2, Math.min(Math.max(2, screenH - barH - 2), by));
        return new int[]{bx, by, barW, barH};
    }

    public static void render(GuiGraphics gg, Font font, Minecraft mc, int screenW, int screenH,
                              PaletteStorage.StorageData cfg) {
        render(gg, font, mc, screenW, screenH, cfg, false, false);
    }

    public static void render(GuiGraphics gg, Font font, Minecraft mc, int screenW, int screenH,
                              PaletteStorage.StorageData cfg, boolean editHighlight, boolean dragging) {
        int[] r = computeBounds(screenW, screenH, cfg);
        int bx = r[0], by = r[1], barW = r[2], barH = r[3];
        int cx = bx + barW / 2;

        float yaw = mc != null && mc.player != null ? Mth.wrapDegrees(mc.player.getYRot()) : 180f;
        float pitch = mc != null && mc.player != null ? mc.player.getXRot() : 0f;
        float pxPerDeg = 1.05f;
        int mode = Math.max(0, Math.min(2, cfg.compassContentMode));

        if (cfg.compassMinimalLine) {
            // Minimalist 1-Line style: no card box, sleek hairline + fine ticks + shadowed labels
            gg.fill(bx + 6, by + 1, bx + barW - 6, by + 2, 0x777694B4);
            gg.fill(cx - 28, by + 1, cx + 28, by + 2, 0xBB5AE2FF);

            gg.enableScissor(bx + 2, by, bx + barW - 2, by + barH);
            for (int deg = -180; deg < 180; deg += 15) {
                float diff = Mth.wrapDegrees(deg - yaw);
                if (Math.abs(diff) > 100f) continue;
                int tx = Math.round(cx + diff * pxPerDeg);
                boolean major = (deg % 45 == 0);
                gg.fill(tx, by + 1, tx + 1, by + (major ? 4 : 3), major ? 0xCC9CC4E4 : 0x66708AA6);
            }
            for (int i = 0; i < COMPASS_DEGS.length; i++) {
                String lbl = getCardinalLabel(i, mode);
                if (lbl.isEmpty()) continue;
                float diff = Mth.wrapDegrees(COMPASS_DEGS[i] - yaw);
                if (Math.abs(diff) > 96f) continue;
                int lx = Math.round(cx + diff * pxPerDeg);
                int lw = font.width(lbl);
                gg.drawString(font, lbl, lx - lw / 2, by + 5, COMPASS_COLORS[i], true);
            }
            gg.disableScissor();

            // Sleek cyan center notch on the hairline
            gg.fill(cx - 1, by, cx + 2, by + 2, 0xFF5AE2FF);
            gg.fill(cx, by + 2, cx + 1, by + 4, 0xFF5AE2FF);

            if (editHighlight) {
                gg.renderOutline(bx - 1, by - 1, barW + 2, barH + 2, dragging ? 0xDDFFD84D : 0x775AE2FF);
            }
        } else {
            // Classic Card style
            gg.fill(bx, by, bx + barW, by + barH, 0xB80E1420);
            int outlineCol = dragging ? 0xFFFFD84D : (editHighlight ? 0xCC5AE2FF : 0x883A5270);
            gg.renderOutline(bx, by, barW, barH, outlineCol);

            gg.enableScissor(bx + 2, by + 1, bx + barW - 2, by + barH - 1);
            for (int deg = -180; deg < 180; deg += 15) {
                float diff = Mth.wrapDegrees(deg - yaw);
                if (Math.abs(diff) > 100f) continue;
                int tx = Math.round(cx + diff * pxPerDeg);
                boolean major = (deg % 45 == 0);
                gg.fill(tx, by + 1, tx + 1, by + (major ? 4 : 3), major ? 0x9980A0C0 : 0x55586C82);
            }
            for (int i = 0; i < COMPASS_DEGS.length; i++) {
                String lbl = getCardinalLabel(i, mode);
                if (lbl.isEmpty()) continue;
                float diff = Mth.wrapDegrees(COMPASS_DEGS[i] - yaw);
                if (Math.abs(diff) > 96f) continue;
                int lx = Math.round(cx + diff * pxPerDeg);
                int lw = font.width(lbl);
                gg.drawString(font, lbl, lx - lw / 2, by + 4, COMPASS_COLORS[i], false);
            }
            gg.disableScissor();

            // Crisp cyan center pointer
            gg.fill(cx, by - 1, cx + 1, by + 3, 0xFF5AE2FF);
            gg.fill(cx, by + barH - 2, cx + 1, by + barH + 1, 0xFF5AE2FF);
        }

        // Pitch indicator badge when player crosses the 52-degree vertical Shift+Scroll threshold
        String vBadge = getPitchBadge(pitch, mode);
        if (!vBadge.isEmpty()) {
            int vw = font.width(vBadge) + 8;
            int vx = (bx + barW + 4 + vw <= screenW - 2) ? (bx + barW + 4) : Math.max(2, bx - vw - 4);
            if (cfg.compassMinimalLine) {
                gg.drawString(font, vBadge, vx + 4, by + 4, 0xFFFFFFFF, true);
                gg.fill(vx + 3, by + barH - 1, vx + vw - 3, by + barH, pitch < -52.0f ? 0xAA5AE2FF : 0xAAFFA84D);
            } else {
                gg.fill(vx, by, vx + vw, by + barH, 0xC8101826);
                gg.renderOutline(vx, by, vw, barH, pitch < -52.0f ? 0xFF5AE2FF : 0xFFFFA84D);
                gg.drawString(font, vBadge, vx + 4, by + 4, 0xFFFFFFFF, false);
            }
        }
    }
}
