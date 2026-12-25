package com.worldsculpt.client.gui;

import com.worldsculpt.client.ClientProjection;
import com.worldsculpt.client.ClientState;
import com.worldsculpt.client.CrossVersionCatalog;
import com.worldsculpt.client.PaletteStorage;
import com.worldsculpt.client.PinyinHelper;
import com.worldsculpt.common.TransformUtil;
import com.worldsculpt.network.C2SActionPacket;
import com.worldsculpt.network.SculptNetwork;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;

import java.util.*;

/**
 * Dedicated Cross-Version / Missing Modded Block Manager Screen (v3.2.0).
 * - Shows ALL missing blocks with official MC 1.20.3~1.21.5+ Chinese names, visual descriptions,
 *   and modded word-root reference names
 * - Lists ALL real 1.20.1 vanilla & modded blocks of the matching BlockTags category (e.g. ALL planks
 *   for pale_oak_planks, ALL flora/bushes for firefly_bush) + live Chinese/Pinyin search for any block
 * - Individual per-type replacement, skip, X-ray magenta location highlighting, saved preference memory,
 *   one-click smart recommendation batch, and Save-as-1.20.1 blueprint!
 */
public class MissingBlocksScreen extends Screen {
    private final Screen parent;
    private int px, py, pw, ph;
    private int leftX, leftY, leftW, leftH;
    private int rightX, rightY, rightW, rightH;

    private int selectedIdx = 0;
    private int listScroll = 0;
    private int gridScrollRow = 0;
    private String searchQuery = "";
    private EditBox searchBox;

    private static final int ROW_H = 26;
    private static final int GRID_COLS = 7;
    private static final int TILE_W = 30;
    private static final int TILE_H = 30;

    private List<String> currentCandidates = List.of();
    private String lastCandidateKey = "";

    public MissingBlocksScreen(Screen parent) {
        super(Component.literal("跨版本缺失方块管理"));
        this.parent = parent;
    }

    @Override
    protected void init() {
        clearWidgets();
        pw = Math.min(476, width - 20);
        ph = Math.min(316, height - 20);
        px = (width - pw) / 2;
        py = (height - ph) / 2;

        leftX = px + 10;
        leftY = py + 36;
        leftW = 222;
        leftH = ph - 74;

        rightX = leftX + leftW + 10;
        rightY = py + 36;
        rightW = pw - leftW - 30;
        rightH = ph - 74;

        ClientState state = ClientState.get();
        if (selectedIdx >= state.missingBlocks.size()) selectedIdx = Math.max(0, state.missingBlocks.size() - 1);

        searchBox = new EditBox(font, rightX, rightY + 34, rightW, 16, Component.literal("搜索替换方块"));
        searchBox.setValue(searchQuery);
        searchBox.setHint(Component.literal("§8搜全部方块(中文/拼音)，留空看同品类全部候选"));
        searchBox.setResponder(s -> {
            searchQuery = s;
            gridScrollRow = 0;
            refreshCandidates();
        });
        addRenderableWidget(searchBox);

        int by = py + ph - 26;
        addRenderableWidget(Button.builder(Component.literal("§a★ 一键推荐平替"), b -> applyAllRecommended())
                .bounds(px + 10, by, 96, 18).build());
        addRenderableWidget(Button.builder(Component.literal("§7全部跳过"), b -> sendRemap("*", "minecraft:air"))
                .bounds(px + 110, by, 62, 18).build());
        addRenderableWidget(Button.builder(Component.literal(state.showAllMissingOverlay ? "§d透视缺失:开✓" : "§d透视缺失位"), b -> {
            state.showAllMissingOverlay = !state.showAllMissingOverlay;
            state.highlightMissingId = state.showAllMissingOverlay ? "*" : "";
            state.highlightMissingUntilMs = state.showAllMissingOverlay ? (System.currentTimeMillis() + 120_000L) : 0L;
            state.showToast(state.showAllMissingOverlay
                    ? "已开启穿墙洋红框标注全部缺失方块位置！"
                    : "已关闭缺失位置穿墙高亮", false);
            init();
        }).bounds(px + 176, by, 86, 18).build());
        addRenderableWidget(Button.builder(Component.literal("§b另存为1.20.1蓝图"), b -> saveFixedBlueprint())
                .bounds(px + 266, by, 108, 18).build());
        addRenderableWidget(Button.builder(Component.literal("返回"), b -> onClose())
                .bounds(px + pw - 58, by, 48, 18).build());

        refreshCandidates();
    }

    private void refreshCandidates() {
        ClientState state = ClientState.get();
        if (state.missingBlocks.isEmpty()) {
            currentCandidates = List.of();
            lastCandidateKey = "";
            return;
        }
        int idx = Math.max(0, Math.min(state.missingBlocks.size() - 1, selectedIdx));
        String missId = state.missingBlocks.get(idx).blockId();
        String q = searchQuery.trim().toLowerCase(Locale.ROOT);
        String key = missId + "|" + q;
        if (key.equals(lastCandidateKey)) return;
        lastCandidateKey = key;

        if (q.isEmpty()) {
            currentCandidates = CrossVersionCatalog.getCategoryCandidates(missId);
        } else {
            String lang = Minecraft.getInstance().getLanguageManager().getSelected();
            List<BlockCatalog.BlockEntry> hits = BlockCatalog.search(lang, q, "全部");
            List<String> ids = new ArrayList<>(Math.min(140, hits.size()));
            for (BlockCatalog.BlockEntry e : hits) {
                if (ids.size() >= 140) break;
                ids.add(e.id());
            }
            currentCandidates = ids;
        }
    }

    private void applyAllRecommended() {
        ClientState state = ClientState.get();
        if (state.missingBlocks.isEmpty()) return;
        CompoundTag batch = new CompoundTag();
        var saved = PaletteStorage.get().crossVersionRemaps;
        for (ClientState.MissingBlockEntry me : state.missingBlocks) {
            String pick = CrossVersionCatalog.getBestRecommended(me.blockId());
            batch.putString(me.blockId(), pick);
            if (saved != null) saved.put(me.blockId(), pick);
        }
        PaletteStorage.save();
        CompoundTag t = new CompoundTag();
        t.put("batch", batch);
        t.putBoolean("refreshProjection", ClientProjection.get().active);
        SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.REMAP_MISSING_BLOCKS, t));
    }

    private void sendRemap(String missingId, String replacement) {
        if (!"*".equals(missingId) && replacement != null && !replacement.isEmpty() && !"minecraft:air".equals(replacement)) {
            if (PaletteStorage.get().crossVersionRemaps == null) {
                PaletteStorage.get().crossVersionRemaps = new LinkedHashMap<>();
            }
            PaletteStorage.get().crossVersionRemaps.put(missingId, replacement);
            PaletteStorage.save();
        }
        CompoundTag t = new CompoundTag();
        t.putString("missingId", missingId);
        t.putString("replacement", replacement);
        t.putBoolean("refreshProjection", ClientProjection.get().active);
        SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.REMAP_MISSING_BLOCKS, t));
    }

    private void saveFixedBlueprint() {
        ClientProjection proj = ClientProjection.get();
        String base = (proj.active && proj.name != null && !proj.name.isEmpty()) ? proj.name : "fixed_blueprint";
        base = base.replaceAll("\\.(litematic|schem|schematic)$", "");
        String outName = base + "_1201";
        CompoundTag t = new CompoundTag();
        t.putString("name", outName);
        SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.SCHEM_SAVE, t));
        ClientState.get().showToast("正在另存为已修复蓝图: " + outName + ".schem", false);
    }

    private void locateMissing(ClientState.MissingBlockEntry entry) {
        ClientState state = ClientState.get();
        ClientProjection proj = ClientProjection.get();
        state.highlightMissingId = entry.blockId();
        state.highlightMissingUntilMs = System.currentTimeMillis() + 30_000L;
        CrossVersionCatalog.BlockMeta meta = CrossVersionCatalog.describe(entry.blockId());

        if (!proj.active) {
            state.showToast("已记录「" + meta.zhName() + "」高亮，开启蓝图投影后将穿墙洋红框标出位置", false);
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        BlockPos best = null;
        double bestDistSq = Double.MAX_VALUE;
        if (mc.player != null && entry.sampleLocalPositions() != null) {
            BlockPos pPos = mc.player.blockPosition();
            for (BlockPos local : entry.sampleLocalPositions()) {
                BlockPos rel = TransformUtil.apply(local.getX(), local.getY(), local.getZ(), proj.rotY, proj.flipX, proj.flipZ);
                BlockPos wp = new BlockPos(proj.originX + rel.getX(), proj.originY + rel.getY(), proj.originZ + rel.getZ());
                double d2 = wp.distSqr(pPos);
                if (d2 < bestDistSq) {
                    bestDistSq = d2;
                    best = wp;
                }
            }
        }
        if (best != null && mc.player != null) {
            state.nearestProjectionTarget = best;
            state.nearestProjectionTargetUntilMs = System.currentTimeMillis() + 20_000L;
            int dist = (int) Math.round(Math.sqrt(bestDistSq));
            BlockPos pPos = mc.player.blockPosition();
            int dx = best.getX() - pPos.getX(), dy = best.getY() - pPos.getY(), dz = best.getZ() - pPos.getZ();
            String dirStr = (dz < -2 ? "北" : (dz > 2 ? "南" : "")) + (dx > 2 ? "东" : (dx < -2 ? "西" : ""));
            if (dirStr.isEmpty()) dirStr = dy >= 0 ? "正上方" : "正下方";
            state.showToast("★ 缺失块「" + meta.zhName() + "」×" + entry.count() + " 位于 " + dirStr + " 约 " + dist
                    + " 格 (" + best.getX() + "," + best.getY() + "," + best.getZ() + ")，已开启 30 秒穿墙洋红高亮！", false);
            onClose();
        } else {
            state.showToast("已开启「" + meta.zhName() + "」穿墙洋红高亮（30 秒）", false);
            onClose();
        }
    }

    private int visibleRows() { return Math.max(1, leftH / ROW_H); }
    private int visibleGridRows() { return Math.max(1, (rightH - 60) / TILE_H); }

    @Override
    public void render(GuiGraphics gg, int mouseX, int mouseY, float partialTick) {
        ClientState state = ClientState.get();
        if (selectedIdx >= state.missingBlocks.size()) selectedIdx = Math.max(0, state.missingBlocks.size() - 1);
        refreshCandidates();

        gg.fill(0, 0, width, height, 0x88000000);
        gg.fill(px, py, px + pw, py + ph, 0xF2141923);
        gg.fill(px, py, px + pw, py + 30, 0xFF1B2333);
        gg.renderOutline(px, py, pw, ph, 0xFF5AE2FF);

        int totalBlocks = 0;
        for (var me : state.missingBlocks) totalBlocks += me.count();
        gg.drawString(font, "§e跨版本 / 缺失模组方块管理 §7(" + state.missingBlocks.size() + " 种 · 共 " + totalBlocks + " 格)",
                px + 10, py + 6, 0xFFFFFFFF, false);
        gg.drawString(font, "§7左选缺失项 → 右侧按同品类任选平替方块，独立替换互不干扰（自动记住偏好）",
                px + 10, py + 18, 0xFF9FB4CC, false);

        // Left pane: missing block rows
        gg.fill(leftX, leftY, leftX + leftW, leftY + leftH, 0xCC0A0E16);
        gg.renderOutline(leftX, leftY, leftW, leftH, 0xFF2B3548);

        int visRows = visibleRows();
        int maxListScr = Math.max(0, state.missingBlocks.size() - visRows);
        if (listScroll > maxListScr) listScroll = maxListScr;

        ClientState.MissingBlockEntry hoveredRow = null;
        for (int i = 0; i < visRows; i++) {
            int idx = listScroll + i;
            if (idx >= state.missingBlocks.size()) break;
            ClientState.MissingBlockEntry me = state.missingBlocks.get(idx);
            int ry = leftY + i * ROW_H;
            boolean sel = (idx == selectedIdx);
            boolean hov = mouseX >= leftX && mouseX < leftX + leftW && mouseY >= ry && mouseY < ry + ROW_H;
            if (hov) hoveredRow = me;

            if (sel) gg.fill(leftX + 1, ry + 1, leftX + leftW - 1, ry + ROW_H - 1, 0x445AE2FF);
            else if (hov) gg.fill(leftX + 1, ry + 1, leftX + leftW - 1, ry + ROW_H - 1, 0x26FFFFFF);
            else if (i % 2 == 1) gg.fill(leftX + 1, ry, leftX + leftW - 1, ry + ROW_H, 0x14FFFFFF);
            if (sel) gg.renderOutline(leftX + 1, ry + 1, leftW - 2, ROW_H - 2, 0xFF5AE2FF);

            CrossVersionCatalog.BlockMeta meta = CrossVersionCatalog.describe(me.blockId());
            boolean hasRep = me.replacement() != null && !me.replacement().isEmpty() && !"minecraft:air".equals(me.replacement());
            if (hasRep) {
                ItemStack repIcon = new ItemStack(ClientState.getBlockById(me.replacement()).asItem());
                if (!repIcon.isEmpty()) gg.renderFakeItem(repIcon, leftX + 4, ry + 5);
            } else {
                gg.drawCenteredString(font, "§e?", leftX + 12, ry + 9, 0xFFFFD84D);
            }

            String title = font.plainSubstrByWidth(meta.zhName() + " §7×" + me.count(), leftW - 86);
            gg.drawString(font, title, leftX + 23, ry + 3, 0xFFFFFFFF, false);
            String sub = hasRep
                    ? ("§a→ " + ClientState.getBlockDisplayName(me.replacement()))
                    : ("§8" + me.blockId().replace("minecraft:", "") + " · 跳过");
            gg.drawString(font, font.plainSubstrByWidth(sub, leftW - 86), leftX + 23, ry + 14, 0xFF8EA4C0, false);

            // Inline [定位] and [跳过] buttons
            int locX = leftX + leftW - 60;
            int skipX = leftX + leftW - 30;
            int btnY = ry + 5;
            boolean locHov = mouseX >= locX && mouseX < locX + 28 && mouseY >= btnY && mouseY < btnY + 16;
            boolean skipHov = mouseX >= skipX && mouseX < skipX + 28 && mouseY >= btnY && mouseY < btnY + 16;
            gg.fill(locX, btnY, locX + 28, btnY + 16, locHov ? 0xCC5A245E : 0xAA34163A);
            gg.renderOutline(locX, btnY, 28, 16, 0xFFE866FF);
            gg.drawCenteredString(font, "§d定位", locX + 14, btnY + 4, 0xFFFFFFFF);

            gg.fill(skipX, btnY, skipX + 28, btnY + 16, skipHov ? 0xCC3A4455 : 0xAA202836);
            gg.renderOutline(skipX, btnY, 28, 16, 0xFF6B7F99);
            gg.drawCenteredString(font, "§7跳过", skipX + 14, btnY + 4, 0xFFFFFFFF);
        }

        if (state.missingBlocks.isEmpty()) {
            gg.drawCenteredString(font, "§a当前蓝图没有缺失方块！", leftX + leftW / 2, leftY + 24, 0xFF88E8A8);
        }

        // Right pane: selected missing block details + same-category 3D icon grid
        gg.fill(rightX - 2, rightY, rightX + rightW + 2, rightY + rightH, 0xCC0C121D);
        gg.renderOutline(rightX - 2, rightY, rightW + 4, rightH, 0xFF2B3548);

        String hoveredCandId = null;
        if (!state.missingBlocks.isEmpty()) {
            ClientState.MissingBlockEntry selEntry = state.missingBlocks.get(selectedIdx);
            CrossVersionCatalog.BlockMeta meta = CrossVersionCatalog.describe(selEntry.blockId());
            gg.drawString(font, "§b" + meta.zhName() + " §7[" + meta.category().label + "]", rightX + 3, rightY + 4, 0xFFFFFFFF, false);
            gg.drawString(font, font.plainSubstrByWidth("§7" + meta.desc(), rightW - 6), rightX + 3, rightY + 15, 0xFFB0C4DC, false);
            String catHint = searchQuery.isEmpty()
                    ? ("§a同品类「" + meta.category().label + "」共 " + currentCandidates.size() + " 种候选（推荐排前，点击即替换）:")
                    : ("§e全方块搜索结果 (" + currentCandidates.size() + " 种，点击即替换):");
            gg.drawString(font, font.plainSubstrByWidth(catHint, rightW - 4), rightX + 3, rightY + 53, 0xFF9FB4CC, false);

            int gx = rightX + 3;
            int gy = rightY + 65;
            int gRows = visibleGridRows();
            int totalRows = (currentCandidates.size() + GRID_COLS - 1) / GRID_COLS;
            int maxGScr = Math.max(0, totalRows - gRows);
            if (gridScrollRow > maxGScr) gridScrollRow = maxGScr;

            for (int r = 0; r < gRows; r++) {
                for (int c = 0; c < GRID_COLS; c++) {
                    int idx = (gridScrollRow + r) * GRID_COLS + c;
                    if (idx >= currentCandidates.size()) break;
                    String candId = currentCandidates.get(idx);
                    int tx = gx + c * TILE_W;
                    int ty = gy + r * TILE_H;
                    boolean hov = mouseX >= tx && mouseX < tx + TILE_W - 2 && mouseY >= ty && mouseY < ty + TILE_H - 2;
                    boolean chosen = candId.equals(selEntry.replacement());
                    boolean isTopRec = searchQuery.isEmpty() && idx < Math.max(1, meta.topPicks().size());

                    int bg = hov ? 0xDD2E4A6B : (chosen ? 0xDD1A4832 : (isTopRec ? 0xCC1E2D44 : 0xBB141C2A));
                    int bd = hov ? 0xFF5AE2FF : (chosen ? 0xFF55FF88 : (isTopRec ? 0xAAFFD84D : 0x55364C66));
                    gg.fill(tx, ty, tx + TILE_W - 2, ty + TILE_H - 2, bg);
                    gg.renderOutline(tx, ty, TILE_W - 2, TILE_H - 2, bd);

                    Block blk = ClientState.getBlockById(candId);
                    ItemStack icon = new ItemStack(blk.asItem());
                    if (!icon.isEmpty()) gg.renderItem(icon, tx + 6, ty + 6);
                    if (chosen) gg.fill(tx + TILE_W - 7, ty + 1, tx + TILE_W - 3, ty + 5, 0xFF55FF88);
                    else if (isTopRec) gg.fill(tx + TILE_W - 7, ty + 1, tx + TILE_W - 3, ty + 5, 0xFFFFD84D);

                    if (hov) hoveredCandId = candId;
                }
            }

            if (maxGScr > 0) {
                int barX = rightX + rightW - 2;
                int barH = gRows * TILE_H;
                int thumbH = Math.max(14, barH * gRows / totalRows);
                int thumbY = gy + (barH - thumbH) * gridScrollRow / maxGScr;
                gg.fill(barX, gy, barX + 2, gy + barH, 0x33203040);
                gg.fill(barX, thumbY, barX + 2, thumbY + thumbH, 0xCC5AE2FF);
            }
        }

        super.render(gg, mouseX, mouseY, partialTick);

        if (hoveredCandId != null) {
            gg.renderTooltip(font, List.of(
                    Component.literal("§f" + ClientState.getBlockDisplayName(hoveredCandId)),
                    Component.literal("§7" + hoveredCandId),
                    Component.literal("§a点击将当前缺失方块替换为此方块（自动记住）")
            ), Optional.empty(), mouseX, mouseY);
        } else if (hoveredRow != null) {
            CrossVersionCatalog.BlockMeta meta = CrossVersionCatalog.describe(hoveredRow.blockId());
            gg.renderTooltip(font, List.of(
                    Component.literal("§e" + meta.zhName() + " §7×" + hoveredRow.count()),
                    Component.literal("§8原 ID: " + hoveredRow.blockId()),
                    Component.literal("§7" + meta.desc()),
                    Component.literal("§b点击选中以在右侧挑平替 | §d点「定位」穿墙看位置")
            ), Optional.empty(), mouseX, mouseY);
        }
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        ClientState state = ClientState.get();
        int mx = (int) mouseX, my = (int) mouseY;

        // Left list clicks
        if (button == 0 && mx >= leftX && mx < leftX + leftW && my >= leftY && my < leftY + leftH) {
            int rowIdx = listScroll + (my - leftY) / ROW_H;
            if (rowIdx >= 0 && rowIdx < state.missingBlocks.size()) {
                ClientState.MissingBlockEntry me = state.missingBlocks.get(rowIdx);
                int ry = leftY + (rowIdx - listScroll) * ROW_H;
                int locX = leftX + leftW - 60;
                int skipX = leftX + leftW - 30;
                int btnY = ry + 5;
                if (mx >= locX && mx < locX + 28 && my >= btnY && my < btnY + 16) {
                    locateMissing(me);
                    return true;
                }
                if (mx >= skipX && mx < skipX + 28 && my >= btnY && my < btnY + 16) {
                    selectedIdx = rowIdx;
                    sendRemap(me.blockId(), "minecraft:air");
                    return true;
                }
                selectedIdx = rowIdx;
                gridScrollRow = 0;
                lastCandidateKey = "";
                refreshCandidates();
                return true;
            }
        }

        // Right candidate icon grid clicks
        if (button == 0 && !state.missingBlocks.isEmpty()) {
            int gx = rightX + 3;
            int gy = rightY + 65;
            int gRows = visibleGridRows();
            if (mx >= gx && mx < gx + GRID_COLS * TILE_W && my >= gy && my < gy + gRows * TILE_H) {
                int col = (mx - gx) / TILE_W;
                int row = (my - gy) / TILE_H;
                int idx = (gridScrollRow + row) * GRID_COLS + col;
                if (idx >= 0 && idx < currentCandidates.size()) {
                    String missId = state.missingBlocks.get(selectedIdx).blockId();
                    String targetId = currentCandidates.get(idx);
                    sendRemap(missId, targetId);
                    return true;
                }
            }
        }

        return super.mouseClicked(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double delta) {
        int dir = delta > 0 ? -1 : 1;
        ClientState state = ClientState.get();
        if (mouseX < rightX) {
            int maxScr = Math.max(0, state.missingBlocks.size() - visibleRows());
            listScroll = Math.max(0, Math.min(maxScr, listScroll + dir));
            return true;
        }
        int totalRows = (currentCandidates.size() + GRID_COLS - 1) / GRID_COLS;
        int maxGScr = Math.max(0, totalRows - visibleGridRows());
        gridScrollRow = Math.max(0, Math.min(maxGScr, gridScrollRow + dir));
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
