package com.worldsculpt.client.gui;

import com.mojang.blaze3d.platform.InputConstants;
import com.worldsculpt.client.ClientProjection;
import com.worldsculpt.client.ClientState;
import com.worldsculpt.client.PaletteStorage;
import com.worldsculpt.client.PinyinHelper;
import com.worldsculpt.client.SculptKeybinds;
import com.worldsculpt.client.WorldPreviewRenderer;
import com.worldsculpt.common.DeformUtil;
import javax.annotation.Nullable;
import com.worldsculpt.common.GeometryParams;
import com.worldsculpt.common.NatureGenUtil;
import com.worldsculpt.common.ShatterUtil;
import com.worldsculpt.common.SplineUtil;
import com.worldsculpt.network.C2SActionPacket;
import com.worldsculpt.network.S2CSelectionScanPacket;
import com.worldsculpt.network.SculptNetwork;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.BlockHitResult;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.function.IntConsumer;

/**
 * Unified dark-slate glass (#141923 + #5AE2FF) workbench for WorldSculpt v2.0.0.
 * - Adjustable GUI opacity + Peek-Hide UI shortcut (hold or toggle) with top reminder banner
 * - Rich hover tooltips explaining every tool and its best use case
 * - Blueprint Projection 2.0 (Chunked GPU VBO, 4 phases, 3 zones, Same-Material Chain Fill, PocketPages stock, Share)
 * - Spline & Clipboard Section Sweep, Procedural Trees/Boulders, Brush Masks 2.0, Gradient Fill, Water Flood/Drain, Light Overlay
 * - Display Entity Studio with Linear Array, .wsent group templates, and clickable Visual Undo History
 */
public class WorldSculptScreen extends Screen {
    private int RAIL_W;
    private float scaleUI=1;
    private boolean hidePicker;
    private static final int CENTER_W = 244;
    private static final int RIGHT_W = 216;
    private int PANEL_W;
    private static final int PANEL_H = 290;

    private static final int GRID_COLS = 8;
    private static final int GRID_ROWS = 5;
    private static final int SLOT_SIZE = 22;

    // 10 quick colors for floating TextDisplay entities
    private static final int[] TEXT_SWATCH_RGB = {
            0xFFFFFF, 0x5AE2FF, 0xFFD84D, 0x55FF66, 0xFF5555,
            0xC86BFF, 0xFF80C8, 0xFF9933, 0x44FFD5, 0xAAAAAA
    };
    private static final String[] TEXT_SWATCH_NAMES = {
            "纯白", "天青", "金黄", "翠绿", "绯红",
            "亮紫", "樱粉", "暖橙", "碧青", "浅灰"
    };

    private int left, top, centerX, rightX;
    private int activeTab; // 0=选区, 1=替换, 2=蓝图, 3=几何, 4=阵列, 5=笔刷, 6=建造
    private boolean showHistoryPopup = false;
    private int historyOffset;
    private final java.util.Map<EditBox,String> limits=new java.util.IdentityHashMap<>();
    private final java.util.Map<Button,Boolean> toggles=new java.util.IdentityHashMap<>();
    private final List<Heading> headings=new ArrayList<>();
    private record Heading(int x,int y,String name) {}
    private boolean peekHidden = false;
    private int headerHeight;
    private int dispArrCopies = 5;
    private double dispArrDx = 1.0, dispArrDy = 0.0, dispArrDz = 0.0;
    private String entTemplateNameInput = "";

    private EditBox searchBox;
    private final List<EditBox> allEditBoxes = new ArrayList<>();
    private String searchQuery = "";
    private String auxInputText = "";
    private int modFilterIndex = 0;
    private int gridScrollRow = 0;
    private int listScrollRow = 0;
    private int selectedMixSlot = 0;

    // Cached swatch row bounds for Display Entity text color picker
    private int swatchRowX = -1, swatchRowY = -1;

    private List<BlockCatalog.BlockEntry> filteredBlocks = List.of();
    private List<BlockCatalog.BlockEntry> pinnedBlocks = List.of();
    private List<BlockCatalog.BlockEntry> quickStripBlocks = List.of();

    private final List<SubMenuBar> subMenuBars = new ArrayList<>();
    private record SubMenuBar(int level, int stripY, int stripH, int activeX, int activeW) {}

    private void addSubMenuBar(int level, int stripY, int stripH, int activeX, int activeW) {
        subMenuBars.add(new SubMenuBar(level, stripY, stripH, activeX, activeW));
    }

    // Allocate spare width proportionally, without leaving a void when either rail folds.
    private static final class ToolRow {
        private final int x, available, total;
        private int used, count, width;

        ToolRow(int x, int available, int... minimum) {
            this.x = x;
            this.available = available - (minimum.length - 1) * 2;
            this.total = java.util.Arrays.stream(minimum).sum();
        }

        int next(int weight) {
            int start = used * available / total;
            used += weight;
            width = used * available / total - start;
            return x + start + 2 * count++;
        }
    }

    private final java.util.Map<Button,String> help = new java.util.IdentityHashMap<>();

    private Button addTipBtn(int x, int y, int w, int h, String label, String tip, Button.OnPress onPress) {
        Button.Builder b = Button.builder(Component.literal(label), onPress).bounds(x, y, w, h);
        Button button = addRenderableWidget(b.build());
        if (tip != null && !tip.isBlank()) help.put(button,tip);
        return button;
    }

    private static boolean stateNotice() {
        ClientState state=ClientState.get();
        return !state.toastMessage.isEmpty() && state.toastExpireMs>System.currentTimeMillis();
    }

    private void renderHelp(GuiGraphics g,String text,int x,int y) {
        int room = Math.max(x-17,width-x-17);
        var lines = new ArrayList<net.minecraft.util.FormattedCharSequence>();
        for (String paragraph:text.split("\n")) {
            int max = Math.min(220,room);
            // CJK line breaks should not jump back to the last ASCII space next to a number.
            String part = paragraph.replaceAll("(?<=[一-龥]) +(?=[0-9])|(?<=[0-9]) +(?=[一-龥])","");
            if (font.width(part)>max && part.matches(".*[一-龥].*")) {
                int rows = (font.width(part)+max-1)/max;
                int target = Math.min(max,(font.width(part)+rows-1)/rows+10);
                while (font.width(part)>max) {
                    String line = font.plainSubstrByWidth(part,target);
                    if (line.isEmpty()) break;
                    lines.add(Component.literal(line).getVisualOrderText());
                    part = part.substring(line.length()).stripLeading();
                }
            }
            lines.addAll(font.split(Component.literal(part),max));
        }
        if (!lines.isEmpty()) g.renderTooltip(font,lines,x,y);
    }

    private static int applyUiAlpha(int baseRgb, float weight) {
        float ua = PaletteStorage.get().uiAlpha;
        int a = Math.max(0, Math.min(255, Math.round(ua * weight * 255f)));
        return (a << 24) | (baseRgb & 0xFFFFFF);
    }

    private final class UiAlphaSlider extends net.minecraft.client.gui.components.AbstractSliderButton {
        UiAlphaSlider(int x, int y, int w, int h, float initialAlpha) {
            super(x, y, w, h, Component.empty(), Math.max(0.0, Math.min(1.0, initialAlpha)));
            updateMessage();
            setTooltip(Tooltip.create(Component.literal(
                    "拖动调节整个界面（面板 + 所有按钮 + 右侧物品底色）的透明度 (0% ~ 100%)\n拉到 0% 时底色与按钮全透明，仅保留文字与细框，彻底不挡视野")));
        }

        @Override
        protected void updateMessage() {
            int pct = (int) Math.round(this.value * 100.0);
            setMessage(Component.literal("底色 " + pct + "%"));
        }

        @Override
        protected void applyValue() {
            PaletteStorage.get().uiAlpha = (float) Math.max(0.0, Math.min(1.0, this.value));
            PaletteStorage.save();
        }
    }

    private final class ProjAlphaSlider extends net.minecraft.client.gui.components.AbstractSliderButton {
        ProjAlphaSlider(int x, int y, int w, int h, float initialAlpha) {
            super(x, y, w, h, Component.empty(), Math.max(0.0, Math.min(1.0, initialAlpha)));
            updateMessage();
            setTooltip(Tooltip.create(Component.literal(
                    "连续调节蓝图投影虚影透明度 (0% ~ 100%)\n• 0%：完全隐藏虚影，仅保留错放/漏放校验框（收尾查漏神器）\n• 100%：不透明实景预览")));
        }

        @Override
        protected void updateMessage() {
            int pct = (int) Math.round(this.value * 100.0);
            setMessage(Component.literal("投影 " + pct + "%"));
        }

        @Override
        protected void applyValue() {
            ClientProjection.get().setProjectionAlpha((float) Math.max(0.0, Math.min(1.0, this.value)));
        }
    }

    /** Clips EditBox hint text strictly inside box width so vanilla MC 1.20.1 never draws overflow onto adjacent buttons. */
    private void setClippedHint(EditBox box, String rawHint) {
        int maxW = Math.max(24, box.getWidth() - 10);
        String clipped = font.plainSubstrByWidth(rawHint, maxW);
        box.setHint(Component.literal(clipped));
    }

    private String confirmLargeOpKey = "";
    private long confirmLargeOpUntilMs = 0L;

    /**
     * Guards huge selection edits (> 500,000 blocks) with a lightweight 3-second double-click confirmation.
     * Small operations (< 500k blocks) execute immediately with zero interruption.
     */
    private boolean checkLargeOpConfirm(String opKey, String label, ClientState state) {
        if (!state.hasSelection || state.selVolume <= 500_000L) return true;
        long now = System.currentTimeMillis();
        if (opKey.equals(confirmLargeOpKey) && now <= confirmLargeOpUntilMs) {
            confirmLargeOpKey = "";
            confirmLargeOpUntilMs = 0L;
            return true;
        }
        confirmLargeOpKey = opKey;
        confirmLargeOpUntilMs = now + 3000L;
        state.showToast("⚠ 选区较大（" + state.selVolume + " 格），请在 3 秒内再次点击「" + label + "」确认执行", true);
        return false;
    }

    private void locateNearestProjectionIssue(ClientState state, ClientProjection proj) {
        Minecraft mc = Minecraft.getInstance();
        if (!proj.active || mc.player == null || mc.level == null) {
            state.showToast("请先开启一个蓝图投影", true);
            return;
        }
        ClientProjection.IssueSummary summary = proj.collectIssuesSorted(mc, 128);
        List<ClientProjection.IssueEntry> combined = new ArrayList<>();
        combined.addAll(summary.wrongBlocks());
        combined.addAll(summary.wrongStates());
        if (combined.isEmpty()) {
            combined.addAll(summary.missing());
        }
        if (combined.isEmpty()) {
            state.nearestProjectionTarget = null;
            state.showToast("当前范围已全部完工，没有错块或漏块！", false);
            return;
        }
        long now = System.currentTimeMillis();
        if (now - state.projectionLocateLastClickMs <= 8_000L && state.nearestProjectionTarget != null) {
            state.projectionLocateCycleIdx = (state.projectionLocateCycleIdx + 1) % combined.size();
        } else {
            state.projectionLocateCycleIdx = 0;
        }
        state.projectionLocateLastClickMs = now;
        ClientProjection.IssueEntry chosen = combined.get(state.projectionLocateCycleIdx);
        BlockPos bestPos = chosen.pos();
        String bestKind = switch (chosen.status()) {
            case ClientProjection.STATUS_WRONG_BLOCK -> "错放方块";
            case ClientProjection.STATUS_WRONG_STATE -> "朝向错误";
            default -> "缺放方块";
        };
        state.nearestProjectionTarget = bestPos;
        state.nearestProjectionTargetUntilMs = now + 15_000L;
        BlockPos pPos = mc.player.blockPosition();
        int dist = (int) Math.round(Math.sqrt(chosen.distSq()));
        int dx = bestPos.getX() - pPos.getX();
        int dy = bestPos.getY() - pPos.getY();
        int dz = bestPos.getZ() - pPos.getZ();
        String dirStr = (dz < -2 ? "北" : (dz > 2 ? "南" : "")) + (dx > 2 ? "东" : (dx < -2 ? "西" : ""));
        if (dirStr.isEmpty()) dirStr = dy >= 0 ? "正上方" : "正下方";
        String seq = combined.size() > 1 ? (" [" + (state.projectionLocateCycleIdx + 1) + "/" + combined.size() + "，再点切下一个]") : "";
        state.showToast("★ " + bestKind + seq + " 位于 " + dirStr + " 约 " + dist + " 格 ("
                + bestPos.getX() + "," + bestPos.getY() + "," + bestPos.getZ() + ")，已开启穿墙透视金框", false);
    }

    public WorldSculptScreen() {
        super(Component.literal("塑界工坊 WorldSculpt"));
        this.activeTab = Math.max(0, Math.min(6, PaletteStorage.get().tab));
    }

    @Override
    protected void init() {
        super.init();
        refreshCatalog();
        rebuildWidgetsForTab();
    }

    private String langCode() {
        return Minecraft.getInstance().getLanguageManager().getSelected();
    }

    private void refreshCatalog() {
        String lang = langCode();
        List<String> namespaces = BlockCatalog.getNamespaces(lang);
        if (modFilterIndex >= namespaces.size()) modFilterIndex = 0;
        String modFilter = namespaces.get(modFilterIndex);
        this.filteredBlocks = BlockCatalog.search(lang, searchQuery, modFilter);
        this.pinnedBlocks = BlockCatalog.getPinned(lang);

        List<BlockCatalog.BlockEntry> strip = new ArrayList<>();
        ClientState st = ClientState.get();
        if (st.lastShowRelatedStrip) {
            if (!st.activePattern.isEmpty()) {
                strip.addAll(BlockCatalog.getRelatedBlocks(lang, st.activePattern.get(0).blockId, 8));
            }
        } else {
            for (String id : PaletteStorage.get().recentBlocks) {
                if (strip.size() >= 8) break;
                BlockCatalog.BlockEntry e = BlockCatalog.findById(lang, id);
                if (e != null) strip.add(e);
            }
        }
        this.quickStripBlocks = strip;

        int maxScroll = Math.max(0, (int) Math.ceil(filteredBlocks.size() / (double) GRID_COLS) - GRID_ROWS);
        if (gridScrollRow > maxScroll) gridScrollRow = maxScroll;
    }

    private void switchTab(int tab) {
        this.activeTab = tab;
        this.listScrollRow = 0;
        this.showHistoryPopup = false;
        ClientState.get().lastTab = tab;
        PaletteStorage.get().tab=tab; PaletteStorage.save();
        if (tab != 6) {
            ClientState.get().displayEditMode = false;
        }
        if (tab == 1 && ClientState.get().hasSelection) {
            SculptNetwork.sendToServer(C2SActionPacket.simple(C2SActionPacket.ActionType.SCAN_SELECTION));
        }
        if (tab == 2) {
            if (ClientState.get().lastBlueprintSubTab==2) paint(java.util.Map.of(),false,true);
            SculptNetwork.sendToServer(C2SActionPacket.simple(C2SActionPacket.ActionType.SCHEM_LIST));
        }
        if (tab == 4 && ClientState.get().hasSelection) {
            SculptNetwork.sendToServer(C2SActionPacket.simple(C2SActionPacket.ActionType.REQUEST_SEL_SNAPSHOT));
        }
        if (tab == 6 && ClientState.get().lastBuildSubTab == 1) {
            CompoundTag lt = new CompoundTag(); lt.putString("op", "list");
            SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.ENTITY_TEMPLATE_OP, lt));
        }
        rebuildWidgetsForTab();
    }

    private void rebuildWidgetsForTab() {
        clearWidgets();
        help.clear();
        limits.clear(); toggles.clear(); headings.clear();
        subMenuBars.clear();
        allEditBoxes.clear();
        searchBox = null;
        swatchRowX = -1;
        swatchRowY = -1;
        replaceGridX = -1;
        replaceGridY = -1;
        repaintGridX = -1;
        repaintGridY = -1;
        ClientState state = ClientState.get();
        PaletteStorage.StorageData cfg = PaletteStorage.get();

        RAIL_W = cfg.leftRailCollapsed ? 0 : 66;
        hidePicker = cfg.rightCollapsed;
        PANEL_W = RAIL_W + CENTER_W + (hidePicker ? 12 : RIGHT_W+18);
        headerHeight = hidePicker ? 37 : 18;
        scaleUI = Math.min(1f,Math.min(width/(PANEL_W+8f),height/(PANEL_H+headerHeight+8f)));
        left = ((int)(width/scaleUI)-PANEL_W)/2;
        top = ((int)(height/scaleUI)-PANEL_H+headerHeight)/2;
        centerX=left+RAIL_W+6;
        rightX=centerX+CENTER_W+8;
        int hx=left+4, right=left+PANEL_W, title=top-headerHeight+3;
        int hdrY=hidePicker ? top-14 : top+5, second=top+5;
        addTipBtn(hx,title,60,16,cfg.leftRailCollapsed?"展开工具":"收起工具","展开或收起左侧操作优化",b->{
            cfg.leftRailCollapsed=!cfg.leftRailCollapsed; PaletteStorage.save(); rebuildWidgetsForTab();
        });
        addTipBtn(right-79,title,57,16,hidePicker?"展开选块器":"收起选块器","显示或隐藏右侧画材",b->{
            cfg.rightCollapsed=!cfg.rightCollapsed; PaletteStorage.save(); rebuildWidgetsForTab();
        });
        int available = PANEL_W - 8;
        ToolRow view = new ToolRow(hx,hidePicker ? available : available/2-3,26,26,26,53,53);
        ToolRow actions = new ToolRow(hidePicker ? hx : hx+available/2+3,
                hidePicker ? available : available-available/2-3,19,19,28,27,27,44,27);
        GameType curGm = Minecraft.getInstance().gameMode != null ? Minecraft.getInstance().gameMode.getPlayerMode() : null;
        addTipBtn(view.next(26), hdrY, view.width, 16, curGm == GameType.SURVIVAL ? "§a生存" : "生存",
                "切换为生存模式（需 OP 权限）\n适合实测生存投影建造与贷款功能", b -> sendGamemode(0));
        addTipBtn(view.next(26), hdrY, view.width, 16, curGm == GameType.CREATIVE ? "§a创造" : "创造",
                "切换为创造模式（需 OP 权限）\n适合大面积雕刻、蓝图粘贴与几何建模", b -> sendGamemode(1));
        addTipBtn(view.next(26), hdrY, view.width, 16, curGm == GameType.SPECTATOR ? "§a旁观" : "旁观",
                "切换为旁观模式（需 OP 权限）\n适合穿墙检查建筑内部结构与隐蔽空间", b -> sendGamemode(3));

        String[] prevLabels = {"预:纹+框", "预:真纹", "预:仅框", "预:关"};
        int pq = Math.floorMod(cfg.previewQuality, 4);
        addTipBtn(view.next(53), hdrY, view.width, 16, "§b" + prevLabels[pq],
                "切换 3D 预览渲染模式：\n• 纹+框：GPU 真实纹理 + 线框外框\n• 真纹：仅真实纹理\n• 仅框：最轻量的线框模式\n• 关：隐藏对应工具的模型预览，选区等辅助标记独立显示", b -> {
            cfg.previewQuality = (cfg.previewQuality + 1) % 4;
            PaletteStorage.save();
            state.markBlueprintDirty();
            state.markLiveDirty();
            ClientProjection.get().markDirty();
            rebuildWidgetsForTab();
        });

        addRenderableWidget(new UiAlphaSlider(view.next(53), hdrY, view.width, 16, cfg.uiAlpha));

        addTipBtn(actions.next(19), second, actions.width, 16, "昼", "一键设为白天（需 OP 权限）", b -> sendWorldCtrl("day"));
        addTipBtn(actions.next(19), second, actions.width, 16, "晴", "一键设为晴朗天气（需 OP 权限）", b -> sendWorldCtrl("clear"));

        addTipBtn(actions.next(28), second, actions.width, 16, "§eHUD",
                "自定义 HUD 浮窗位置、缩放与透明度，并可随时开关「顶部方向指南针」", b ->
                Minecraft.getInstance().setScreen(new HudEditorScreen(this)));

        addTipBtn(actions.next(27), second, actions.width, 16, "撤销",
                "撤销最近一次可回退的操作。历史最多 100 步，大型操作受内存预算限制。\n快捷键: " + SculptKeybinds.shortNameOr(SculptKeybinds.UNDO, "Ctrl+Z"), b ->
                SculptNetwork.sendToServer(C2SActionPacket.simple(C2SActionPacket.ActionType.UNDO)));
        addTipBtn(actions.next(27), second, actions.width, 16, "重做",
                "重做刚才撤销的建筑操作\n快捷键: " + SculptKeybinds.shortNameOr(SculptKeybinds.REDO, "Ctrl+Y"), b ->
                SculptNetwork.sendToServer(C2SActionPacket.simple(C2SActionPacket.ActionType.REDO)));
        addTipBtn(actions.next(44), second, actions.width, 16, "取消选区",
                "清空当前选区 / 退出实体选中或粘贴框\n快捷键: Ctrl+D", b -> {
            state.clearSelectedDisplays();
            state.dismissDisplayPreview(false);
            SculptNetwork.sendToServer(C2SActionPacket.simple(C2SActionPacket.ActionType.DESELECT));
        });
        addTipBtn(actions.next(27), second, actions.width, 16, "退出",
                "退出当前工具，恢复常规建造，保留选区。\n快捷键 " +
                        SculptKeybinds.shortNameOr(SculptKeybinds.EXIT_MODE,"未指定"), b -> exitToolMode());
        addTipBtn(right-159, title, 78, 16, cfg.peekToggleMode ? "§b隐藏 · 切换" : "§b隐藏 · 按住",
                "切换「临时隐藏界面」快捷键的触发方式：\n• 按住：按住快捷键隐藏，松开自动恢复\n• 切换：按一次隐藏，再按一次恢复\n当前快捷键 " + SculptKeybinds.shortNameOr(SculptKeybinds.PEEK_HIDE_UI, "未绑定"), b -> {
            cfg.peekToggleMode = !cfg.peekToggleMode;
            PaletteStorage.save();
            rebuildWidgetsForTab();
        });
        addTipBtn(right-20, title, 16, 16, "×", "关闭塑界工坊面板", b -> onClose());

        // === FAR-LEFT AXIOM-STYLE 9 CAPABILITY RAIL ===
        if (RAIL_W>0) buildLeftCapabilityRail(state);

        // === 7 CENTER CATEGORY TABS (CLEARLY SEPARATED FROM WORKSPACE BELOW) ===
        String[] tabNames = {"选区", "替换", "蓝图", "几何", "阵列", "笔刷", "建造"};
        String[] tabTips = {
                "选区 · 框选、测量、填充和批量属性。\n长方体用左右键定两角。修改世界需要创造模式或 OP。",
                "替换 · 勾选来源后使用当前画材。\n未勾选时替换全部非空气方块。只保留兼容的属性。",
                "蓝图 · 复制、移动、存取和换材。\n生存可用投影核对材料、按层施工和还款。",
                "几何 · 设置形状、面推拉、样条或树石参数。\n进入预览，确认位置后右键生成。",
                "阵列 · 对选区做环形复制或变形。\n展示实体的阵列在建造页的实体工坊。",
                "笔刷 · 涂刷地形、群系、破碎与水域。\n左键执行，右键撤销。需要创造模式或 OP。",
                "建造 · 对称、速建、测距、展示实体和色板。\n生存速建消耗材料。测距不限模式，转选区需创造或 OP。"
        };
        int tabW = 33;
        for (int i = 0; i < tabNames.length; i++) {
            final int idx = i;
            String lbl = (i == activeTab ? "§b§l" + tabNames[i] : "§7" + tabNames[i]);
            addTipBtn(centerX + i * (tabW + 2), top + 26, tabW, 17, lbl, tabTips[i], b -> switchTab(idx));
        }

        // === CENTER TAB CONTENT (BELOW CLEAR CYAN DIVIDER AT top + 46) ===
        int cx = centerX + 2;
        int cy = top + 52;
        switch (activeTab) {
            case 0 -> buildRegionTab(cx, cy, state);
            case 1 -> buildReplaceTab(cx, cy, state);
            case 2 -> buildBlueprintTab(cx, cy, state);
            case 3 -> buildGeometryTab(cx, cy, state);
            case 4 -> buildArrayDeformTab(cx, cy, state);
            case 5 -> buildBrushTab(cx, cy, state);
            case 6 -> buildBuilderStudioTab(cx, cy, state);
        }

        // === RIGHT PANE: PERSISTENT FULL-PINYIN BLOCK PICKER ===
        if (!hidePicker) buildRightBlockPicker(state);
        for (var widget:renderables) if (widget instanceof Button button && !help.containsKey(button)) {
            String tip=WorkbenchHelp.forLabel(button.getMessage().getString());
            if (tip!=null) help.put(button,tip);
        }
    }

    // ==================== FAR-LEFT 9 CAPABILITY RAIL ====================

    private void buildLeftCapabilityRail(ClientState s) {
        int rx = left + 4;
        int listTop = top + 25;
        int step = 16;
        String noclipK = SculptKeybinds.shortName(SculptKeybinds.TOGGLE_NOCLIP);
        String repK = SculptKeybinds.shortName(SculptKeybinds.TOGGLE_REPLACE);
        String attrK = SculptKeybinds.shortName(SculptKeybinds.EDIT_ATTRIBUTES);
        String lightK = SculptKeybinds.shortName(SculptKeybinds.TOGGLE_LIGHT_OVERLAY);

        // Group 1: 移动与建造 (0..3)
        addRailToggle(rx, listTop, "穿块飞行", s.caps.noClip,
                "创造飞行时穿过方块" + (noclipK.isEmpty() ? "" : " [" + noclipK + "]"), () -> {
            s.caps.noClip = !s.caps.noClip; s.pushCapabilitiesToServer(s.caps.noClip ? "开启穿块飞行" : "关闭穿块飞行");
        });
        addRailToggle(rx, listTop + step, "凌空放置", s.caps.angelPlacement,
                "凌空放置 (Angel): 准星对空气也能在半空放置方块", () -> {
            s.caps.angelPlacement = !s.caps.angelPlacement; s.pushCapabilitiesToServer(s.caps.angelPlacement ? "开启凌空放置" : "关闭凌空放置");
        });
        addRailToggle(rx, listTop + 2 * step, "快速放置", s.caps.fastPlace,
                "快速放置 (Fast Place): 取消右键连放冷却", () -> {
            s.caps.fastPlace = !s.caps.fastPlace; s.pushCapabilitiesToServer(s.caps.fastPlace ? "开启快速放置" : "关闭快速放置");
        });
        addRailToggle(rx, listTop + 3 * step, "远距触及", s.caps.infiniteReach,
                "远距触及 (Reach): 远距离放置与破坏 (" + s.caps.reachDistance + "格，上限 256 格)", () -> {
            s.caps.infiniteReach = !s.caps.infiniteReach; s.pushCapabilitiesToServer(s.caps.infiniteReach ? "开启远距触及" : "关闭远距触及");
        });

        // Group 2: 放置控制 (4..10) — +3px subtle divider gap
        int g2Top = listTop + 4 * step + 3;
        addRailToggle(rx, g2Top, "方块微调", s.caps.tinker,
                "右键改值，Shift + 右键换属性，按住 Ctrl 反向。\n栅栏默认轮换 16 种连接，可切换到单独方向。邻居更新可能重算连接。\n微调优先于替换与强放。需要创造模式或 OP。", () -> {
            s.caps.tinker = !s.caps.tinker; s.pushCapabilitiesToServer(s.caps.tinker ? "微调开启 · 右键改值，Shift + 右键换属性" : "关闭方块微调");
        });
        addRailToggle(rx, g2Top + step, "禁止更新", s.caps.noUpdates,
                "在支持的建造操作中减少邻居更新。后续放置、流体和红石仍可能触发更新。", () -> {
            s.caps.noUpdates = !s.caps.noUpdates; s.pushCapabilitiesToServer(s.caps.noUpdates ? "开启禁止方块更新" : "关闭禁止方块更新");
        });
        addRailToggle(rx, g2Top + 2 * step, "强制放置", s.caps.forcePlace,
                "右键尝试跳过普通附着检查。后续更新可能让方块脱落。开启微调或替换时优先执行对应操作。", () -> {
            s.caps.forcePlace = !s.caps.forcePlace; s.pushCapabilitiesToServer(s.caps.forcePlace ? "开启强制放置" : "关闭强制放置");
        });
        addRailToggle(rx, g2Top + 3 * step, "替换模式", s.caps.replaceMode,
                "右键替换准星方块，保留兼容的属性。微调开启时优先改属性。" + (repK.isEmpty() ? "" : " [" + repK + "]"), () -> {
            s.caps.replaceMode = !s.caps.replaceMode; s.pushCapabilitiesToServer(s.caps.replaceMode ? "开启替换模式" : "关闭替换模式");
        });
        addRailToggle(rx, g2Top + 4 * step, "推土模式", s.caps.bulldozer,
                "推土机 (Bulldozer): 按住左键蓄力后高速连拆前方方块（可在建造页开启仅拆同材）", () -> {
            s.caps.bulldozer = !s.caps.bulldozer; s.pushCapabilitiesToServer(s.caps.bulldozer ? "开启推土机" : "关闭推土机");
        });
        addRailToggle(rx, g2Top + 5 * step, "流体交互", s.caps.fluidInteract,
                "流体交互（默认关闭）: 开启后左键直接敲碎单格水/岩浆（支持对称与撤销），右键可直接贴水面放块", () -> {
            s.caps.fluidInteract = !s.caps.fluidInteract;
            s.pushCapabilitiesToServer(s.caps.fluidInteract ? "开启流体交互（左键破坏单格水/岩浆）" : "关闭流体交互");
        });
        addRailToggle(rx, g2Top + 6 * step, "完整选框", s.caps.fullHitbox,
                "完整碰撞箱 (Full Hitbox): 临时把玻璃板/栅栏/铁栏杆/火把/半砖/楼梯等非完整装饰方块的选框扩成完整 1×1×1 方块，减少误触（自动排除箱子/工作台/门/拉杆等交互方块）", () -> {
            s.caps.fullHitbox = !s.caps.fullHitbox;
            s.pushCapabilitiesToServer(s.caps.fullHitbox ? "开启满盒（非完整装饰方块按 1×1×1 选框）" : "关闭满盒");
        });

        // Group 3: 辅助显示 (11..15) — +3px subtle divider gap
        int g3Top = g2Top + 7 * step + 3;
        addRailToggle(rx, g3Top, "放置预览", s.placePreviewEnabled,
                "预览主手方块的位置和朝向。红框表示有阻挡。微调时只框出目标方块。", () -> {
            s.placePreviewEnabled = !s.placePreviewEnabled;
            PaletteStorage.get().placePreviewEnabled = s.placePreviewEnabled;
            PaletteStorage.save();
            s.showToast(s.placePreviewEnabled ? "已开启主位放置方块预览（暖金线框）" : "已关闭主位放置方块预览", false);
        });
        addRailToggle(rx, g3Top + step, "原版撤销", s.caps.vanillaUndo,
                "创造原版撤销（默认开启）：自动记录创造模式下的原版拆方块（含箱子/告示牌 NBT）、放方块（含门/床双格）及水/岩浆桶倒收，直接用鼠标侧键或 Ctrl+Z 与模组操作按时间顺序共同撤销！", () -> {
            s.caps.vanillaUndo = !s.caps.vanillaUndo;
            s.pushCapabilitiesToServer(s.caps.vanillaUndo ? "已开启创造原版撤销（侧键/Ctrl+Z 通用）" : "已关闭创造原版撤销");
        });
        int lightY = g3Top + 2 * step;
        var cfgLight = PaletteStorage.get();
        String range = "半径 " + com.worldsculpt.client.LightSurvey.radius(cfgLight.lightRadius)
                + " 格，上下各 " + com.worldsculpt.client.LightSurvey.height(cfgLight.lightHeight) + " 格";
        Button light=addTipBtn(rx, lightY, 43, 15, "光照检测",
                "光照检测 " + lightK + " · " + range + "\n方块光为零的潜在刷怪面。红 X 无天光，黄 X 有天光。", b -> {
            s.lightOverlayEnabled = !s.lightOverlayEnabled;
            s.showToast(s.lightOverlayEnabled ? "已开启光照检测 · " + range : "已关闭光照检测", false);
            rebuildWidgetsForTab();
        });
        toggles.put(light,s.lightOverlayEnabled);
        addTipBtn(rx + 44, lightY, 16, 15, "§b…", "调整光照检测范围 · " + range,
                b -> minecraft.setScreen(new LightRangeScreen(this)));
        addRailToggle(rx, g3Top + 3 * step, "群系边界", s.biomeOverlayEnabled,
                "3D 群系边界显示：以青绿竖直面与金色水平分层标出周围群系分界，并在 HUD 显示脚下与准星群系（范围可在群系笔刷页调节）", () -> {
            s.biomeOverlayEnabled = !s.biomeOverlayEnabled;
            s.showToast(s.biomeOverlayEnabled ? "已开启 3D 群系边界显示" : "已关闭群系边界显示", false);
        });
        addRailToggle(rx, g3Top + 4 * step, "方块属性", false,
                "优先编辑选中实体，未选实体时编辑方块或选区" + (attrK.isEmpty() ? "" : " [" + attrK + "]"), () -> {
            if (s.hasSelectedDisplays()) { openSelectedProperties(); return; }
            BlockHitResult hit = ClientState.raytraceBlock(ClientState.getToolReach());
            if (hit != null || s.hasSelection) {
                Minecraft.getInstance().setScreen(new BlockAttributeScreen(hit != null ? hit.getBlockPos() : null, hit == null && s.hasSelection));
            } else {
                ClientState.get().showToast("请先对准方块或框选区域", true);
            }
        });
    }

    private void addRailToggle(int x, int y, String label, boolean on, String tooltip, Runnable onClick) {
        Button control = addRenderableWidget(Button.builder(Component.literal(label), b -> {
            onClick.run();
            rebuildWidgetsForTab();
        }).bounds(x, y, 60, 15).build());
        if (!label.equals("方块属性")) toggles.put(control,on);
        help.put(control,tooltip);
    }

    // ==================== TAB 0: MULTI-SHAPE SELECTION & REGION OPS ====================

    private void section(int x,int y,String title) {
        headings.add(new Heading(x,y,title));
    }

    private void buildRegionTab(int lx, int ly, ClientState state) {
        if (state.measuring() && state.ruler.locked()) {
            addTipBtn(lx, ly, 240, 11, "§a将已锁定的测距线转为长方体选区", "替换原选区，不改动方块", b -> {
                state.ruler.convert(state);
                onClose();
            }).active = state.hasPermission;
        } else section(lx,ly,"01   选区形状");
        ly+=12;
        int cw = CENTER_W - 4; // 240
        // Row 1 (Level-2 Sub-menu): 6 Selection Shapes
        String[] shapes = {"长方", "多边", "凸体", "椭球", "圆柱", "魔棒"};
        String[] shapeTips = {
                "【长方体选区】左键定角点 1，右键定角点 2，实时显示尺寸、底面、体积、直线及水平距离。金色为整体中心，青色为 12 条棱的中点。心=格心，缝=格缝。Shift+滚轮平移",
                "【2D 多边形选区】左键定起点，右键依次加顶点形成任意多边形柱体，适合不规则院落/城墙",
                "【3D 凸包选区】左键定起点，右键添加任意 3D 顶点，自动包裹成最小 3D 凸多面体",
                "【椭球选区】左键定球心，右键拉出 X/Y/Z 半径，适合挖圆厅或修整球形建筑",
                "【圆柱选区】左键定圆心，右键拉出半径与高度，适合塔楼/水池/圆形广场",
                "【魔棒选区】按连通或范围自动吸附同材质/表面方块，左键加选、右键减选，适合不规则建筑与屋顶"
        };
        int activeShape = Math.max(0, Math.min(5, state.selectionShape));
        addSubMenuBar(2, ly, 16, lx + activeShape * 40, 38);
        for (int i = 0; i < 6; i++) {
            final int sh = i;
            String lbl = (state.selectionShape == i ? "§b" : "") + shapes[i];
            addTipBtn(lx + i * 40, ly, 38, 16, lbl, shapeTips[i], b -> {
                CompoundTag t = new CompoundTag();
                t.putInt("shape", sh);
                SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.SET_SELECTION_SHAPE, t));
                state.selectionShape = sh;
                state.toolMode = ClientState.ToolMode.SELECTION;
                rebuildWidgetsForTab();
            });
        }

        // Row 2: Enter Selection Mode + Undo Last Point + History
        int r2y = ly + 18;
        String selKey = SculptKeybinds.shortName(SculptKeybinds.MODE_SELECT);
        String enterLbl = state.toolMode == ClientState.ToolMode.SELECTION
                ? "§a● 选区模式中"
                : ("选区模式" + (selKey.isEmpty() ? "" : "[" + selKey + "]"));
        addRenderableWidget(Button.builder(Component.literal(enterLbl), b -> {
            state.toolMode = (state.toolMode == ClientState.ToolMode.SELECTION) ? ClientState.ToolMode.NORMAL : ClientState.ToolMode.SELECTION;
            onClose();
        }).bounds(lx, r2y, 98, 16).build());

        addRenderableWidget(Button.builder(Component.literal("撤回上点"), b ->
                SculptNetwork.sendToServer(C2SActionPacket.simple(C2SActionPacket.ActionType.SELECT_UNDO_POINT)))
                .bounds(lx + 101, r2y, 64, 16).build());

        addTipBtn(lx + 168, r2y, 72, 16, showHistoryPopup ? "§e返回操作" : "历史(" + state.historyEntries.size() + ")",
                "显示最近 24 条记录，滚轮浏览。点击会一并撤销选中项和更新的操作。大型任务需等分帧回退完成。", b -> {
            historyOffset=0;
            showHistoryPopup = !showHistoryPopup;
            rebuildWidgetsForTab();
        });

        if (showHistoryPopup) {
            List<String> hist = state.historyEntries;
            historyOffset=Math.min(historyOffset,Math.max(0,hist.size()-8));
            int maxShow = Math.min(8, hist.size()-historyOffset);
            if (hist.size()>8) section(lx,ly+206,"滚轮浏览   "+(historyOffset+1)+"–"+(historyOffset+maxShow)+" / "+hist.size());
            for (int i = 0; i < maxShow; i++) {
                final int steps = historyOffset+i+1;
                String item = font.plainSubstrByWidth(hist.get(steps-1), 174);
                addTipBtn(lx, ly + 44 + i * 20, 240, 18,
                        "§e↩ 退" + steps + "步 §7| §f" + item,
                        "点击一次性连续撤销 " + steps + " 步操作（包含此条及之前的较新修改）", b -> {
                    CompoundTag t = new CompoundTag();
                    t.putInt("steps", steps);
                    SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.UNDO_TO_INDEX, t));
                    showHistoryPopup = false;
                    rebuildWidgetsForTab();
                });
            }
            return;
        }

        int rowY = ly + 36;

        // Optional Magic Wand dedicated config strip (Connected[Face/Diag/Gap1/Gap2] vs Range[XZ,Y] + Material rule)
        if (state.selectionShape == 5) {
            addRenderableWidget(Button.builder(Component.literal(state.magicSelectType == 0 ? "§d模式:连通" : "§e模式:范围"), b -> {
                state.magicSelectType = 1 - state.magicSelectType;
                pushMagicSettings(state);
                rebuildWidgetsForTab();
            }).bounds(lx, rowY, 56, 16).build());

            if (state.magicSelectType == 0) {
                String[] gapNames = {"仅面邻", "含斜连✓", "隔1格连", "隔2格连"};
                addRenderableWidget(Button.builder(Component.literal("§b" + gapNames[Math.floorMod(state.magicGap, 4)]), b -> {
                    state.magicGap = (state.magicGap + 1) % 4;
                    pushMagicSettings(state);
                    rebuildWidgetsForTab();
                }).bounds(lx + 58, rowY, 64, 16).build());
            } else {
                addRenderableWidget(Button.builder(Component.literal("§7横"), b -> {}).bounds(lx + 58, rowY, 16, 16).build()).active = false;
                addCompactNumberBox(lx + 74, rowY, 24, 16, state.magicRangeXZ, 1, 48, v -> {
                    state.magicRangeXZ = v;
                    pushMagicSettings(state);
                });
                addRenderableWidget(Button.builder(Component.literal("§7纵"), b -> {}).bounds(lx + 100, rowY, 16, 16).build()).active = false;
                addCompactNumberBox(lx + 116, rowY, 24, 16, state.magicRangeY, 0, 32, v -> {
                    state.magicRangeY = v;
                    pushMagicSettings(state);
                });
            }

            String[] mLbls = {"单材质", "全非空", "白名单"};
            int matX = state.magicSelectType == 0 ? (lx + 124) : (lx + 143);
            int matW = cw - (matX - lx);
            addRenderableWidget(Button.builder(Component.literal("§d" + mLbls[Math.floorMod(state.magicMode, 3)]), b -> {
                state.magicMode = (state.magicMode + 1) % 3;
                pushMagicSettings(state);
                rebuildWidgetsForTab();
            }).bounds(matX, rowY, matW, 16).build());

            rowY += 18;
        }

        section(lx,rowY,"02   填充与结构"); rowY+=12;
        // Fill | Clear | Walls | Hollow Faces
        addTipBtn(lx, rowY, 58, 17, "§a填充", "用右侧选块器/混色池的材质实心填满整个选区（支持完整撤销）", b -> {
            if (!checkLargeOpConfirm("FILL", "填充", state)) return;
            SculptNetwork.sendToServer(C2SActionPacket.withPattern(C2SActionPacket.ActionType.FILL, state.buildPatternString()));
            onClose();
        });
        addTipBtn(lx + 61, rowY, 58, 17, "§c清空", "将选区内所有方块清空为空气（超过 50 万格需二次点击确认）", b -> {
            if (!checkLargeOpConfirm("CLEAR", "清空", state)) return;
            SculptNetwork.sendToServer(C2SActionPacket.simple(C2SActionPacket.ActionType.CLEAR));
            onClose();
        });
        addTipBtn(lx + 122, rowY, 58, 17, "四面墙", "沿选区四周筑墙，不封顶也不铺底。", b -> {
            SculptNetwork.sendToServer(C2SActionPacket.withPattern(C2SActionPacket.ActionType.WALLS, state.buildPatternString()));
            onClose();
        });
        addTipBtn(lx + 183, rowY, 57, 17, "空心壳", "生成四壁、顶面和底面，内部留空。", b -> {
            SculptNetwork.sendToServer(C2SActionPacket.withPattern(C2SActionPacket.ActionType.FACES, state.buildPatternString()));
            onClose();
        });

        // Frame | Regen | Smooth with customizable iteration count input!
        rowY += 18;
        addTipBtn(lx, rowY, 64, 17, "§b棱边框架", "只铺设十二条棱边，适合搭建梁柱。", b -> {
            SculptNetwork.sendToServer(C2SActionPacket.withPattern(C2SActionPacket.ActionType.FRAME, state.buildPatternString()));
            onClose();
        });
        addTipBtn(lx + 67, rowY, 86, 17, "§e地形重生成", "按世界种子重新生成选区内的原始自然地形（适合复原被挖坏的地貌，支持撤销）", b -> {
            SculptNetwork.sendToServer(C2SActionPacket.simple(C2SActionPacket.ActionType.REGEN));
            onClose();
        });
        addCompactNumberBox(lx + 156, rowY, 28, 16, state.smoothIterations, 1, 20, v -> state.smoothIterations = v);
        addTipBtn(lx + 186, rowY, 54, 17, "次平滑", "对选区内地形执行 N 次自然高度平滑，消除生硬台阶感", b -> {
            CompoundTag t = new CompoundTag(); t.putInt("iter", state.smoothIterations);
            SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.SMOOTH, t));
            onClose();
        });

        // Stack + In-Place Region Rotate 90° / Mirror X / Z (clean single row, zero height bloat!)
        rowY += 18;
        addRenderableWidget(Button.builder(Component.literal("§7堆:"), b -> {}).bounds(lx, rowY, 22, 16).build()).active = false;
        addCompactNumberBox(lx + 23, rowY, 28, 16, state.stackCount, 1, 64, v -> {
            state.stackCount = v;
            state.markLiveDirty();
        });
        addTipBtn(lx + 53, rowY, 64, 16, "§d3D堆叠",
                "按面朝方向将当前选区连续复制堆叠 N 次，先在世界里 3D 实时预览，右键确认生成", b -> {
            state.liveSubMode = ClientState.LiveSubMode.STACK;
            state.toolMode = ClientState.ToolMode.LIVE_PREVIEW;
            SculptNetwork.sendToServer(C2SActionPacket.simple(C2SActionPacket.ActionType.REQUEST_SEL_SNAPSHOT));
            state.showToast("进入堆叠 3D 预览（右键确认 / Shift+滚轮改次数）", false);
            onClose();
        });
        addTipBtn(lx + 121, rowY, 39, 16, "§b旋90°",
                "将选区内建筑原地顺时针旋转 90°（自动旋转楼梯/门/木桶等朝向与 NBT，支持一键撤销）", b -> {
            if (!state.hasSelection) { state.showToast("请先框选区域再原地旋转", true); return; }
            CompoundTag t = new CompoundTag(); t.putString("op", "region_transform"); t.putString("mode", "rot90");
            SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.BUILDER_CLICK_OP, t));
            onClose();
        });
        addTipBtn(lx + 162, rowY, 38, 16, "§b镜X",
                "将选区内建筑原地沿 X 轴左右镜像翻转（自动翻转方块朝向，支持一键撤销）", b -> {
            if (!state.hasSelection) { state.showToast("请先框选区域再原地镜像", true); return; }
            CompoundTag t = new CompoundTag(); t.putString("op", "region_transform"); t.putString("mode", "flip_x");
            SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.BUILDER_CLICK_OP, t));
            onClose();
        });
        addTipBtn(lx + 202, rowY, 38, 16, "§b镜Z",
                "将选区内建筑原地沿 Z 轴前后镜像翻转（自动翻转方块朝向，支持一键撤销）", b -> {
            if (!state.hasSelection) { state.showToast("请先框选区域再原地镜像", true); return; }
            CompoundTag t = new CompoundTag(); t.putString("op", "region_transform"); t.putString("mode", "flip_z");
            SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.BUILDER_CLICK_OP, t));
            onClose();
        });

        rowY += 18;
        section(lx,rowY,"03   群系与属性清理"); rowY+=12;
        String biomeLabel = getBiomeDisplayName(state.selectedBiome);
        String shortBiome = font.plainSubstrByWidth(biomeLabel, 78);
        addRenderableWidget(Button.builder(Component.literal("群系:" + shortBiome), b ->
                Minecraft.getInstance().setScreen(new BiomePickerScreen(this)))
                .bounds(lx, rowY, 114, 17).build());
        addRenderableWidget(Button.builder(Component.literal("设群系"), b -> {
            CompoundTag t = new CompoundTag(); t.putString("biome", state.selectedBiome);
            SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.SET_BIOME, t));
            onClose();
        }).bounds(lx + 117, rowY, 50, 17).build());
        addRenderableWidget(Button.builder(Component.literal("§b批量改属性"), b -> {
            if (!state.hasSelection) {
                state.showToast("请先框选区域再批量改属性", true);
                return;
            }
            Minecraft.getInstance().setScreen(new BlockAttributeScreen(null, true));
        }).bounds(lx + 170, rowY, 70, 17).build());

        // v2.1.0 Selection Illegal / Floating Block Cleaner (Direct Clear vs Physics Settle & Reconnect)
        rowY += 18;
        addTipBtn(lx, rowY, 82, 16, "§e清理非法方块",
                "对选区执行悬空积雪/草花/静止液体清理或物理沉降（支持一键撤销）", b -> {
            if (!state.hasSelection) {
                state.showToast("请先框选区域再清理非法方块", true);
                return;
            }
            CompoundTag t = new CompoundTag();
            t.putInt("mode", state.cleanIllegalMode);
            t.putBoolean("allAttached", state.cleanIllegalAllAttached);
            SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.CLEAN_ILLEGAL_BLOCKS, t));
            onClose();
        });
        addTipBtn(lx + 84, rowY, 82, 16, state.cleanIllegalMode == 0 ? "§f方式:清空" : "§b方式:物理沉降",
                "切换清理方式：\n• 清空：悬空块与悬空液体直接变空气\n• 物理沉降：悬空积雪落底叠层、液体唤醒流动、沙砾落底并重连围栏/楼梯/玻璃板", b -> {
            state.cleanIllegalMode = (state.cleanIllegalMode + 1) % 2;
            rebuildWidgetsForTab();
        });
        addTipBtn(lx + 168, rowY, 72, 16, state.cleanIllegalAllAttached ? "§6范围:全部" : "§a范围:自然",
                "切换作用范围：\n• 自然（默认）：仅处理积雪、草花、藤蔓与液体，保护人工装饰\n• 全部：包含火把、地毯、铁轨、告示牌等所有非法附着块", b -> {
            state.cleanIllegalAllAttached = !state.cleanIllegalAllAttached;
            rebuildWidgetsForTab();
        });

        // 6-direction Expand / Contract / Shift (persisted adjustMode + direct step input!)
        rowY += 18;
        section(lx,rowY,"04   方向调整"); rowY+=12;
        String[] modeLabels = {"扩张", "收缩", "平移"};
        for (int i = 0; i < 3; i++) {
            final int m = i;
            addRenderableWidget(Button.builder(Component.literal(state.lastAdjustMode == i ? "§e[" + modeLabels[i] + "]" : modeLabels[i]), b -> {
                state.lastAdjustMode = m;
                rebuildWidgetsForTab();
            }).bounds(lx + i * 48, rowY, 46, 16).build());
        }
        addRenderableWidget(Button.builder(Component.literal("§7步长:"), b -> {}).bounds(lx + 148, rowY, 34, 16).build()).active = false;
        addCompactNumberBox(lx + 184, rowY, 56, 16, state.adjustAmount, 1, 256, v -> state.adjustAmount = v);

        int dy = rowY + 19;
        Direction[] dirs = {Direction.UP, Direction.DOWN, Direction.NORTH, Direction.SOUTH, Direction.WEST, Direction.EAST};
        String[] dirNames = {"上(+Y)", "下(-Y)", "北(-Z)", "南(+Z)", "西(-X)", "东(+X)"};
        for (int i = 0; i < 6; i++) {
            final Direction d = dirs[i];
            addRenderableWidget(Button.builder(Component.literal(dirNames[i]), b -> {
                C2SActionPacket.ActionType act = state.lastAdjustMode == 0 ? C2SActionPacket.ActionType.EXPAND
                        : (state.lastAdjustMode == 1 ? C2SActionPacket.ActionType.CONTRACT : C2SActionPacket.ActionType.SHIFT);
                CompoundTag t = new CompoundTag();
                t.putInt("dir", d.ordinal()); t.putInt("amt", state.adjustAmount);
                SculptNetwork.sendToServer(new C2SActionPacket(act, t));
            }).bounds(lx + i * 40, dy, 38, 16).build());
        }
    }

    private void pushMagicSettings(ClientState state) {
        CompoundTag t = new CompoundTag();
        t.putInt("magicMode", state.magicMode);
        t.putInt("magicSelectType", state.magicSelectType);
        t.putInt("magicGap", state.magicGap);
        t.putInt("magicRangeXZ", state.magicRangeXZ);
        t.putInt("magicRangeY", state.magicRangeY);
        SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.SET_MAGIC_MODE, t));
    }

    private static String getBiomeDisplayName(String biomeId) {
        if (biomeId == null || biomeId.isEmpty()) return "平原";
        ResourceLocation rl = ResourceLocation.tryParse(biomeId);
        if (rl != null) {
            String key = "biome." + rl.getNamespace() + "." + rl.getPath();
            if (I18n.exists(key)) return I18n.get(key);
            return rl.getPath();
        }
        return biomeId;
    }

    // ==================== TAB 1: SMART REPLACE ====================

    private static final int MAT_GRID_COLS = 7;
    private static final int MAT_TILE_W = 34;
    private static final int MAT_TILE_H = 32;
    private String repaintQuery = "";
    private int replaceGridX = -1, replaceGridY = -1, replaceGridRows = 5;
    private int repaintGridX = -1, repaintGridY = -1, repaintGridRows = 4;

    private List<S2CSelectionScanPacket.BlockCount> filteredRepaintMaterials(ClientState s) {
        String q = repaintQuery.trim().toLowerCase(Locale.ROOT);
        if (q.isEmpty()) return s.materials;
        List<S2CSelectionScanPacket.BlockCount> out = new ArrayList<>();
        for (var e : s.materials) {
            String disp = ClientState.getBlockDisplayName(e.blockId());
            String dispLow = disp.toLowerCase(Locale.ROOT);
            String idLow = e.blockId().toLowerCase(Locale.ROOT);
            if (dispLow.contains(q) || idLow.contains(q)
                    || PinyinHelper.matchScore(q, dispLow, PinyinHelper.toSyllableOptions(disp), idLow) > 0) {
                out.add(e);
            }
        }
        return out;
    }

    static String compactCount(long n) {
        if (n >= 100_000L) return (n / 1000L) + "k";
        if (n >= 10_000L) return String.format(Locale.ROOT, "%.1fk", n / 1000.0);
        return String.valueOf(n);
    }

    public void refreshReplacement() {
        if (activeTab==1) rebuildWidgetsForTab();
    }

    private void buildReplaceTab(int lx, int ly, ClientState state) {
        addSubMenuBar(2, ly, 18, 0, 0);
        addRenderableWidget(Button.builder(Component.literal("重扫选区"), b ->
                SculptNetwork.sendToServer(C2SActionPacket.simple(C2SActionPacket.ActionType.SCAN_SELECTION)))
                .bounds(lx, ly, 68, 18).build());
        addRenderableWidget(Button.builder(Component.literal("清空勾选"), b -> {
            state.selectedReplaceSources.clear();
            state.replaceTargetsChanged=false;
            rebuildWidgetsForTab();
        }).bounds(lx + 71, ly, 64, 18).build());
        addRenderableWidget(Button.builder(Component.literal(state.replacePreserveStates ? "§a保留朝向/状态✓" : "§7保留朝向/状态:关"), b -> {
            state.replacePreserveStates = !state.replacePreserveStates;
            rebuildWidgetsForTab();
        }).bounds(lx + 138, ly, 102, 18).build());

        replaceGridX = lx + 1;
        replaceGridY = ly + 26;
        replaceGridRows = 5;
        int totalRows = (state.scannedBlocks.size() + MAT_GRID_COLS - 1) / MAT_GRID_COLS;
        int maxScr = Math.max(0, totalRows - replaceGridRows);
        listScrollRow = Math.max(0, Math.min(maxScr, listScrollRow));

        String repLbl = state.replaceTargetsChanged ? "§e扫描结果变化 · 请重选或清空勾选"
                : state.selectedReplaceSources.isEmpty()
                ? "§e替换全部非空气 → 当前画材"
                : "§a替换已选(" + state.selectedReplaceSources.size() + "种) → 当前画材";
        addRenderableWidget(Button.builder(Component.literal(repLbl), b -> {
            if (state.replaceTargetsChanged || !state.hasSelection) {
                state.showToast(state.replaceTargetsChanged ? "请重新勾选要替换的方块，或明确清空勾选" : "请先框选区域",true);
                return;
            }
            String fromMask = String.join(",", state.selectedReplaceSources);
            CompoundTag t = new CompoundTag();
            t.putString("from", fromMask);
            t.putString("to", state.buildPatternString());
            t.putBoolean("preserveStates", state.replacePreserveStates);
            if (!checkLargeOpConfirm("REPLACE", "执行替换", state)) return;
            SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.REPLACE, t));
            onClose();
        }).bounds(lx, ly + 204, 240, 20).build());
    }

    // ==================== TAB 2: COPY, CUT-MOVE & .SCHEM/.LITEMATIC BLUEPRINT LIBRARY ====================

    static String paintTarget() {
        var pattern = ClientState.get().activePattern;
        return pattern.isEmpty() ? "minecraft:stone" : pattern.get(0).blockId;
    }

    static void paint(java.util.Map<String, String> replacements, boolean undo, boolean scan) {
        var data = new CompoundTag();
        var pairs = new CompoundTag();
        replacements.forEach(pairs::putString);
        data.put("pairs", pairs);
        data.putBoolean("undo", undo);
        data.putBoolean("scan", scan);
        data.putBoolean("project", ClientProjection.get().active);
        data.putString("projectionName", ClientProjection.get().name);
        SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.REPAINT_BLUEPRINT, data));
    }

    public void refreshMaterials() {
        if (activeTab == 2 && ClientState.get().lastBlueprintSubTab == 2) rebuildWidgetsForTab();
    }

    private void buildRepaint(int x, int y, ClientState s) {
        var preset = PaletteStorage.get().paintPreset;
        EditBox filterBox = new EditBox(font, x, y, 148, 16, Component.literal("筛材质"));
        filterBox.setValue(repaintQuery);
        setClippedHint(filterBox, "搜材质(中文/拼音)");
        filterBox.setResponder(v -> {
            repaintQuery = v;
            listScrollRow = 0;
        });
        registerEditBox(filterBox);
        addTipBtn(x + 152, y, 88, 16, "撤销上次换材", "只回退蓝图，不影响世界撤销记录",
                b -> paint(java.util.Map.of(), true, false));

        repaintGridX = x + 1;
        repaintGridY = y + 22;
        repaintGridRows = 4;
        List<S2CSelectionScanPacket.BlockCount> list = filteredRepaintMaterials(s);
        int totalRows = (list.size() + MAT_GRID_COLS - 1) / MAT_GRID_COLS;
        int maxScr = Math.max(0, totalRows - repaintGridRows);
        listScrollRow = Math.max(0, Math.min(maxScr, listScrollRow));

        addTipBtn(x, y + 164, 117, 19, "应用预设 · " + preset.size(), "同时替换所有已加入预设的材质，避免连锁替换",
                b -> paint(preset, false, false));
        addTipBtn(x + 120, y + 164, 120, 19, "清空换材预设", "清空待应用的换材预设（保留当前蓝图）",
                b -> { preset.clear(); PaletteStorage.save(); rebuildWidgetsForTab(); });
    }

    private void buildBlueprintTab(int lx, int ly, ClientState state) {
        ClientProjection proj = ClientProjection.get();
        int sub = Math.floorMod(state.lastBlueprintSubTab, 3);
        addSubMenuBar(2, ly, 17, lx + sub * 81, 78);

        addRenderableWidget(Button.builder(Component.literal(sub == 0 ? "§b[粘贴与蓝图库]" : "粘贴与蓝图库"), b -> {
            state.lastBlueprintSubTab = 0;
            listScrollRow = 0;
            rebuildWidgetsForTab();
        }).bounds(lx, ly, 78, 17).build());
        String projTabLbl = proj.active ? (sub == 1 ? "§b[蓝图投影 ●]" : "§a蓝图投影 ●") : (sub == 1 ? "§b[蓝图投影]" : "蓝图投影");
        addRenderableWidget(Button.builder(Component.literal(projTabLbl), b -> {
            state.lastBlueprintSubTab = 1;
            rebuildWidgetsForTab();
        }).bounds(lx + 81, ly, 78, 17).build());

        addTipBtn(lx + 162, ly, 78, 17, sub == 2 ? "§b全局换材" : "全局换材",
                "图标网格浏览全部用材：左键直接换成右侧画材，右键加入批量预设，滚轮翻页", b -> {
            state.lastBlueprintSubTab = 2;
            listScrollRow = 0;
            paint(java.util.Map.of(), false, true);
            rebuildWidgetsForTab();
        });
        if (sub == 2) { buildRepaint(lx, ly + 23, state); return; }
        if (sub == 0) {
            int by = ly + 23;
            addRenderableWidget(Button.builder(Component.literal("§a复制选区"), b -> {
                SculptNetwork.sendToServer(C2SActionPacket.simple(C2SActionPacket.ActionType.COPY));
                onClose();
            }).bounds(lx, by, 78, 16).build());
            addRenderableWidget(Button.builder(Component.literal("§e剪切移动"), b -> {
                SculptNetwork.sendToServer(C2SActionPacket.simple(C2SActionPacket.ActionType.PREPARE_MOVE));
                onClose();
            }).bounds(lx + 81, by, 78, 16).build());
            addRenderableWidget(Button.builder(Component.literal(state.blueprintAutoContinue ? "§e贴后:连贴" : "§b贴后:询问"), b -> {
                state.blueprintAutoContinue = !state.blueprintAutoContinue;
                rebuildWidgetsForTab();
            }).bounds(lx + 162, by, 78, 16).build());

            addRenderableWidget(Button.builder(Component.literal("转(" + (state.pasteRotY * 90) + "°)"), b -> {
                state.pasteRotY = (state.pasteRotY + 1) % 4;
                state.markBlueprintDirty();
                rebuildWidgetsForTab();
            }).bounds(lx, by + 18, 54, 16).build());
            addRenderableWidget(Button.builder(Component.literal(state.pasteFlipX ? "§bX镜✓" : "X镜"), b -> {
                state.pasteFlipX = !state.pasteFlipX; state.markBlueprintDirty(); rebuildWidgetsForTab();
            }).bounds(lx + 56, by + 18, 38, 16).build());
            addRenderableWidget(Button.builder(Component.literal(state.pasteFlipZ ? "§bZ镜✓" : "Z镜"), b -> {
                state.pasteFlipZ = !state.pasteFlipZ; state.markBlueprintDirty(); rebuildWidgetsForTab();
            }).bounds(lx + 96, by + 18, 38, 16).build());
            addRenderableWidget(Button.builder(Component.literal("§e" + ClientState.getAnchorLabel(state.pasteAnchorMode)), b -> {
                state.pasteAnchorMode = (state.pasteAnchorMode + 1) % 6;
                state.markBlueprintDirty();
                rebuildWidgetsForTab();
            }).bounds(lx + 136, by + 18, 60, 16).build());
            addRenderableWidget(Button.builder(Component.literal(state.pasteIgnoreAir ? "§a滤空" : "含空"), b -> {
                state.pasteIgnoreAir = !state.pasteIgnoreAir; rebuildWidgetsForTab();
            }).bounds(lx + 198, by + 18, 42, 16).build());

            EditBox schemBox = new EditBox(font, lx, by + 37, 150, 16, Component.literal("蓝图名"));
            schemBox.setValue(auxInputText);
            setClippedHint(schemBox, "输入名称存为 .schem (支持读litematic)");
            schemBox.setResponder(s -> auxInputText = s);
            registerEditBox(schemBox);
            addRenderableWidget(Button.builder(Component.literal("§b保存蓝图"), b -> {
                CompoundTag t = new CompoundTag(); t.putString("name", auxInputText);
                SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.SCHEM_SAVE, t));
                auxInputText = "";
            }).bounds(lx + 154, by + 36, 86, 17).build());

            int maxVis = 6;
            int maxScr = Math.max(0, state.schematics.size() - maxVis);
            listScrollRow = Math.max(0, Math.min(maxScr, listScrollRow));
            int listY = by + 57;
            for (int i = 0; i < maxVis; i++) {
                int idx = listScrollRow + i;
                if (idx >= state.schematics.size()) break;
                String fname = state.schematics.get(idx);
                boolean checked = state.randomStampSelection.contains(fname);
                int ry = listY + i * 20;

                addRenderableWidget(Button.builder(Component.literal(checked ? "§a✓" : "○"), b -> {
                    if (state.randomStampSelection.contains(fname)) state.randomStampSelection.remove(fname);
                    else state.randomStampSelection.add(fname);
                    rebuildWidgetsForTab();
                }).bounds(lx, ry, 18, 17).build());

                String lower = fname.toLowerCase(Locale.ROOT);
                String displayLabel;
                if (lower.endsWith(".litematic")) {
                    String base = fname.substring(0, fname.length() - ".litematic".length());
                    displayLabel = "§e[LITE] §f" + font.plainSubstrByWidth(base, 108);
                } else if (lower.endsWith(".schem")) {
                    String base = fname.substring(0, fname.length() - ".schem".length());
                    displayLabel = font.plainSubstrByWidth(base, 140);
                } else {
                    displayLabel = font.plainSubstrByWidth(fname, 140);
                }
                addRenderableWidget(Button.builder(Component.literal(displayLabel), b -> {
                    CompoundTag t = new CompoundTag(); t.putString("name", fname);
                    SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.SCHEM_LOAD, t));
                    onClose();
                }).bounds(lx + 20, ry, 154, 17).build());

                addRenderableWidget(Button.builder(Component.literal("§b投"), b -> {
                    CompoundTag t = new CompoundTag(); t.putString("name", fname);
                    SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.REQUEST_PROJECTION, t));
                    state.lastBlueprintSubTab = 1;
                    onClose();
                }).bounds(lx + 176, ry, 30, 17).build());

                addRenderableWidget(Button.builder(Component.literal("§c删"), b -> {
                    CompoundTag t = new CompoundTag(); t.putString("name", fname);
                    SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.SCHEM_DELETE, t));
                }).bounds(lx + 208, ry, 32, 17).build());
            }

            if (!state.missingBlocks.isEmpty()) {
                int missTypes = state.missingBlocks.size();
                int missTotal = 0;
                for (ClientState.MissingBlockEntry me : state.missingBlocks) missTotal += me.count();
                ClientState.MissingBlockEntry firstMiss = state.missingBlocks.get(0);
                var firstMeta = com.worldsculpt.client.CrossVersionCatalog.describe(firstMiss.blockId());
                String firstShort = font.plainSubstrByWidth(firstMeta.zhName(), 60);
                addTipBtn(lx, ly + 204, 134, 19, "§e⚠缺" + missTypes + "种: " + firstShort,
                        "当前蓝图含 " + missTypes + " 种（共 " + missTotal + " 格）1.20.1 不支持的方块！\n"
                                + "点击打开「跨版本缺失方块管理」：查看中文明细、穿墙定位位置，按同品类分别替换不同方块！", b -> {
                    Minecraft.getInstance().setScreen(new MissingBlocksScreen(this));
                });
                addTipBtn(lx + 136, ly + 204, 58, 19, "§a推荐平替",
                        "按已保存偏好与同品类推荐，一键分别替换全部 " + missTypes + " 种缺失方块（不切粘贴预览）", b -> {
                    CompoundTag batch = new CompoundTag();
                    for (ClientState.MissingBlockEntry me : state.missingBlocks) {
                        batch.putString(me.blockId(), com.worldsculpt.client.CrossVersionCatalog.getBestRecommended(me.blockId()));
                    }
                    CompoundTag t = new CompoundTag();
                    t.put("batch", batch);
                    t.putBoolean("refreshProjection", proj.active);
                    SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.REMAP_MISSING_BLOCKS, t));
                });
                addTipBtn(lx + 196, ly + 204, 44, 19, "§7跳过",
                        "将全部缺失方块设为空气跳过（仅刷新当前投影，不再弹出粘贴预览）", b -> {
                    CompoundTag t = new CompoundTag();
                    t.putString("missingId", "*");
                    t.putString("replacement", "minecraft:air");
                    t.putBoolean("refreshProjection", proj.active);
                    SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.REMAP_MISSING_BLOCKS, t));
                });
            } else {
                addTipBtn(lx, ly + 204, 76, 19, state.randomStampRotate ? "随机转:开" : "随机转:关",
                        "随机盖章时是否自动随机旋转 0°/90°/180°/270°（适合种树、摆岩石与自然装饰）", b -> {
                    state.randomStampRotate = !state.randomStampRotate; rebuildWidgetsForTab();
                });
                addTipBtn(lx + 80, ly + 204, 160, 19, "§a启动随机盖章(" + state.randomStampSelection.size() + "个)",
                        "勾选左侧 ○ 选中多个蓝图后，右键地面随机抽取一个放置", b -> {
                    if (state.randomStampSelection.isEmpty()) {
                        state.showToast("请先勾选左侧 ○ 选择至少 1 个蓝图", true);
                        return;
                    }
                    state.randomStampActive = true;
                    state.toolMode = ClientState.ToolMode.BLUEPRINT;
                    state.showToast("进入随机盖章模式：右键地面随机放置已勾选蓝图！", false);
                    onClose();
                });
            }

        } else {
            // Sub-tab 1: Blueprint Projection 2.0 (Chunked GPU VBO, 4 Phases, 3 Zones, Same-Material Chain Fill, Stock & Share)
            boolean showCoords = (state.lastProjectionSubTab == 1);
            addTipBtn(lx,ly+21,118,16,showCoords?"施工控制":"§b施工控制","材料、连锁补缺和纠错",b->{state.lastProjectionSubTab=0; rebuildWidgetsForTab();});
            addTipBtn(lx+122,ly+21,118,16,showCoords?"§b定位与分区":"定位与分区","精确坐标、层和分区",b->{state.lastProjectionSubTab=1; rebuildWidgetsForTab();});
            int py = ly + 41;
            if (!showCoords) {
            // Row 1: Core actions + Position Lock toggle
            addTipBtn(lx, py, 58, 16, "§a开启投影",
                    "从剪贴板创建投影。已有书签时恢复上次的锚点。大型建筑可限制显示半径。", b -> {
                SculptNetwork.sendToServer(C2SActionPacket.simple(C2SActionPacket.ActionType.REQUEST_PROJECTION));
                onClose();
            });
            addTipBtn(lx + 61, py, 56, 16, proj.positioningMode ? "§e定位中" : "§e重定",
                    "重新移动投影在世界中的锚定位置（关闭面板后右键锁定并自动保存书签）", b -> {
                if (!proj.active) { state.showToast("请先点「投影」或在蓝图库点「投」", true); return; }
                proj.positioningMode = !proj.positioningMode;
                proj.visible = true;
                proj.markDirty();
                if (proj.positioningMode) {
                    state.showToast("移动准星选择投影位置，右键锚定（←/→旋转，Shift+滚轮沿视角推拉）", false);
                    onClose();
                } else {
                    proj.saveAnchorToConfig();
                    rebuildWidgetsForTab();
                }
            });
            addTipBtn(lx + 120, py, 58, 16, proj.visible ? "§b显隐 · 开" : "显隐 · 关",
                    "临时显示或隐藏蓝图投影（不清除位置与进度）", b -> {
                proj.visible = !proj.visible; proj.markDirty(); rebuildWidgetsForTab();
            });
            addTipBtn(lx + 181, py, 59, 16, "§e材料清单",
                    "打开材料清单：查看缺料统计、PocketPages 全分页可用/锁定库存，并可一键聚焦单一材质！", b -> {
                if (!proj.active) { state.showToast("请先开启一个蓝图投影", true); return; }
                Minecraft.getInstance().setScreen(new MaterialListScreen(this));
            });
            String loanLbl = proj.loanTotalDebt > 0 ? ("§6贷" + proj.loanTotalDebt) : "§6贷款";
            addTipBtn(lx, py+21, 58, 16, loanLbl,
                    "查看蓝图投影贷款欠款明细、一键还款（兼容 PocketPages 全分页背包）及 OP 额度设置", b ->
                    Minecraft.getInstance().setScreen(new LoanLedgerScreen(this)));
            addTipBtn(lx+61, py+21, 56, 16, proj.positionLocked ? "§c已锁位置" : "§a锁定位置",
                    "投影位置锁：\n• 🔓可微调：定完位后可用 Shift+滚轮 沿当前面朝 6 方向推拉 1 格\n• 🔒已锁定：施工时锁死位置，蹲着滚轮切快捷栏绝不误挪！", b -> {
                proj.positionLocked = !proj.positionLocked;
                state.showToast(proj.positionLocked ? "已锁定投影位置（防误碰）" : "已解锁投影微调（Shift+滚轮沿视角推拉 1 格）", false);
                rebuildWidgetsForTab();
            });
            addTipBtn(lx+120, py+21, 58, 16, "§c清除投影",
                    "彻底关闭并清除当前世界中的蓝图投影", b -> {
                proj.resetAll();
                state.showToast("已清除蓝图投影", false);
                rebuildWidgetsForTab();
            });

            addTipBtn(lx+181,py+21,59,16,"定位错漏","标记最近的错放或缺块",b->{locateNearestProjectionIssue(state,proj);onClose();});
            // Row 2 (Level-3 Gold Bar): Layer Mode + Layer Y + Render Radius (0=Full mega-build!)
            } else {
            int r2y = py;
            int activeLM = Math.floorMod(proj.layerMode, 3);
            addSubMenuBar(3, r2y, 15, lx + activeLM * 38, 36);
            String[] lmNames = {"全层", "单层", "至本层"};
            for (int i = 0; i < 3; i++) {
                final int lm = i;
                addTipBtn(lx + i * 33, r2y, 32, 15, activeLM == i ? "§e" + lmNames[i] : lmNames[i],
                        "切层模式：全层显示 / 仅看当前层 / 显示 1~当前层（配合「阶段」可先建外壳再装内饰）", b -> {
                    proj.layerMode = lm; proj.markDirty(); rebuildWidgetsForTab();
                });
            }
            int maxLayer = Math.max(1, proj.sizeY);
            addTipBtn(lx + 100, r2y, 13, 15, "-", "下降一层", b -> { proj.stepLayer(-1); rebuildWidgetsForTab(); });
            addCompactNumberBox(lx + 114, r2y, 24, 15, proj.layerY + 1, 1, maxLayer, v -> {
                proj.layerY = Math.max(0, Math.min(Math.max(0, proj.sizeY - 1), v - 1));
                if (proj.layerMode == ClientProjection.LAYER_ALL) proj.layerMode = ClientProjection.LAYER_SINGLE;
                proj.markDirty();
            });
            addTipBtn(lx + 139, r2y, 13, 15, "+", "上升一层", b -> { proj.stepLayer(1); rebuildWidgetsForTab(); });
            addTipBtn(lx + 154, r2y, 34, 15, proj.autoFollowLayer ? "§a跟层✓" : "§7跟层",
                    "自动跟层：在「单层 / 以下」模式下，投影层自动跟随你脚下的 Y 高度升降，建多层楼不用手动切层！", b -> {
                proj.autoFollowLayer = !proj.autoFollowLayer;
                if (proj.autoFollowLayer && proj.layerMode == ClientProjection.LAYER_ALL) {
                    proj.layerMode = ClientProjection.LAYER_BELOW;
                    proj.markDirty();
                }
                rebuildWidgetsForTab();
            });
            addTipBtn(lx + 190, r2y, 24, 15, proj.renderRadius <= 0 ? "§a全" : "§7距",
                    "投影可视半径（0 = 整座超大建筑完整显示；也可填 32~256 限制范围）", b -> {
                proj.renderRadius = proj.renderRadius <= 0 ? 128 : 0;
                proj.markDirty();
                rebuildWidgetsForTab();
            });
            addCompactNumberBox(lx + 215, r2y, 25, 15, proj.renderRadius, 0, 256, v -> {
                proj.renderRadius = v;
                proj.markDirty();
            });

            // Row 3: Construction Phase + Zone Mode + Grid / Focus / Far-LOD + 0-100% ProjAlphaSlider
            int r3y = py + 22;
            addTipBtn(lx, r3y, 64, 16, "§b阶:" + proj.getPhaseModeLabel(),
                    "施工阶段过滤（符合先轮廓后内饰的建筑习惯）：\n• 全部：显示所有方块\n• 外壳轮廓：仅显示建筑最外层轮廓（自动隐藏内部隔墙家具）\n• 主体结构：仅显示墙体/柱/屋顶/楼梯半砖等大件\n• 装饰细节：仅显示灯具/花盆/门窗/栅栏/红石等细节", b -> {
                proj.phaseMode = (proj.phaseMode + 1) % 4;
                proj.markDirty();
                proj.saveAnchorToConfig();
                rebuildWidgetsForTab();
            });
            addTipBtn(lx + 66, r3y, 60, 16, "§e区:" + proj.getZoneModeLabel(),
                    "分区施工模式：\n• 全图：显示整座建筑\n• 选区裁剪：只显示 Pos1~Pos2 选区框内的那一块区域\n• 网格分块：按 32×32 网格逐块推进施工（适合超大城堡）", b -> {
                proj.zoneMode = (proj.zoneMode + 1) % 3;
                proj.markDirty();
                rebuildWidgetsForTab();
            });
            if (proj.zoneMode == ClientProjection.ZONE_GRID) {
                addTipBtn(lx + 128, r3y, 26, 16, "X+", "切换到下一个 X 方向施工网格块", b -> {
                    int maxGx = Math.max(0, (proj.sizeX - 1) / proj.gridCellSize);
                    proj.gridCellX = (proj.gridCellX + 1) % (maxGx + 1);
                    proj.markDirty(); rebuildWidgetsForTab();
                });
                addTipBtn(lx + 156, r3y, 26, 16, "Z+", "切换到下一个 Z 方向施工网格块", b -> {
                    int maxGz = Math.max(0, (proj.sizeZ - 1) / proj.gridCellSize);
                    proj.gridCellZ = (proj.gridCellZ + 1) % (maxGz + 1);
                    proj.markDirty(); rebuildWidgetsForTab();
                });
                addTipBtn(lx + 184, r3y, 56, 16, "块:" + proj.gridCellSize, "切换网格尺寸 (16 / 32 / 48)", b -> {
                    proj.gridCellSize = (proj.gridCellSize == 16) ? 32 : (proj.gridCellSize == 32 ? 48 : 16);
                    proj.gridCellX = 0; proj.gridCellZ = 0;
                    proj.markDirty(); rebuildWidgetsForTab();
                });
            } else if (!proj.focusBlockId.isEmpty()) {
                addTipBtn(lx + 128, r3y, 54, 16, "§a取消聚焦",
                        "当前已聚焦单一材质：" + ClientState.getBlockDisplayName(proj.focusBlockId) + "\n点击恢复显示全部材料", b -> {
                    proj.focusBlockId = "";
                    proj.markDirty();
                    rebuildWidgetsForTab();
                });
                addRenderableWidget(new ProjAlphaSlider(lx + 184, r3y, 56, 16, proj.projectionAlpha));
            } else {
                addTipBtn(lx + 128, r3y, 26, 16, PaletteStorage.get().projectionFarLod ? "§b壳" : "§7壳",
                        "远处改用简化色块显示，减少大型投影的绘制开销。", b -> {
                    PaletteStorage.get().projectionFarLod = !PaletteStorage.get().projectionFarLod;
                    proj.farShellLod = PaletteStorage.get().projectionFarLod;
                    PaletteStorage.save();
                    proj.markDirty();
                    rebuildWidgetsForTab();
                });
                addRenderableWidget(new ProjAlphaSlider(lx + 156, r3y, 54, 16, proj.projectionAlpha));
                addTipBtn(lx + 212, r3y, 28, 16, "§e定位",
                        "按距离依次定位错放、朝向错误或缺失的方块。金色标记持续 15 秒。", b -> {
                    locateNearestProjectionIssue(state, proj);
                    onClose();
                });
            }

            // Row 4: Same-Material Chain Fill (魔棒式同材连锁补缺) + Validation + Extra
            }
            if (!showCoords) {
            int r4y = py + 45;
            String loanK = SculptKeybinds.shortNameOr(SculptKeybinds.PROJECTION_LOAN_PLACE, "贷款键");
            addTipBtn(lx, r4y, 54, 16, proj.chainFillEnabled ? "§a连锁✓" : "单格补",
                    "【同材连锁补缺】开启后，对准投影按 [" + loanK + "] 会像魔棒一样\n自动沿连通区域连锁补齐同种方块（优先扣背包，不足自动计入贷款）！", b -> {
                proj.chainFillEnabled = !proj.chainFillEnabled;
                rebuildWidgetsForTab();
            });
            addTipBtn(lx + 58, r4y, 30, 16, "§7数量", "单次连锁最多补齐的方块数量 (1~256)", b -> {}).active = false;
            addCompactNumberBox(lx + 89, r4y, 34, 16, proj.chainFillMaxCount, 1, 256, v -> proj.chainFillMaxCount = v);
            addTipBtn(lx + 126, r4y, 30, 16, "§7半径", "单次连锁最大搜索半径格数 (1~32)", b -> {}).active = false;
            addCompactNumberBox(lx + 157, r4y, 32, 16, proj.chainFillRadius, 1, 32, v -> proj.chainFillRadius = v);
            addTipBtn(lx + 193, r4y, 47, 16, proj.chainFill3D ? "§b3D" : "§e同层",
                    "切换连锁搜索维度：同层（只补同一水平面）/ 3D（上下连通墙柱一起补）", b -> {
                proj.chainFill3D = !proj.chainFill3D;
                rebuildWidgetsForTab();
            });
            addTipBtn(lx, r4y + 22, 58, 16, proj.validationEnabled ? "§c纠错:开" : "纠错:关",
                    "实时高亮对比实景：红框=放错方块，橙框=朝向/状态错误", b -> {
                proj.validationEnabled = !proj.validationEnabled;
                proj.markDirty();
                WorldPreviewRenderer.invalidateXrayIssues();
                rebuildWidgetsForTab();
            });
            addTipBtn(lx + 60, r4y + 22, 60, 16, state.projectionShowAllErrors ? "§e透视全显✓" : "透视全显",
                    "【穿墙透视模式】开启后隔墙也能看清所有错放(红)、朝向错(橙)与缺块(蓝)边框，关闭则仅单点定位透视！", b -> {
                state.projectionShowAllErrors = !state.projectionShowAllErrors;
                WorldPreviewRenderer.invalidateXrayIssues();
                state.showToast(state.projectionShowAllErrors
                        ? "已开启错漏穿墙透视全显（红=错放 橙=朝向 蓝=缺块）"
                        : "已关闭错漏透视全显（可继续用「定位错漏」逐个穿墙定位）", false);
                rebuildWidgetsForTab();
            });
            addTipBtn(lx + 122, r4y + 22, 58, 16, proj.lenientStateCheck ? "§a宽松:开" : "§7严格校验",
                    "宽松状态校验（默认开启）：自动忽略门/活板门/栅栏门开关状态、树叶距离、床占用、农作物生长及栏杆/墙/玻璃板自动连接，不再误报朝向错误！", b -> {
                proj.lenientStateCheck = !proj.lenientStateCheck;
                proj.markDirty();
                WorldPreviewRenderer.invalidateXrayIssues();
                rebuildWidgetsForTab();
            });
            addTipBtn(lx + 182, r4y + 22, 58, 16, proj.showExtraBlocks ? "§d多余:开" : "多余:关",
                    "紫框高亮标出蓝图原本是空气、但世界里多放了的方块", b -> {
                proj.showExtraBlocks = !proj.showExtraBlocks;
                proj.markDirty();
                rebuildWidgetsForTab();
            });

            // Row 5: Position (Click=1, Shift+Click=10) & Rotation / Mirror
            } else {
            int r5y = py + 44;
            addTipBtn(lx, r5y, 22, 16, "X-", "投影向西 (-X) 移动 1 格（按住 Shift 点击移动 10 格）", b -> { proj.moveOrigin(Screen.hasShiftDown() ? -10 : -1, 0, 0); rebuildWidgetsForTab(); });
            addTipBtn(lx + 23, r5y, 22, 16, "X+", "投影向东 (+X) 移动 1 格（按住 Shift 点击移动 10 格）", b -> { proj.moveOrigin(Screen.hasShiftDown() ? 10 : 1, 0, 0); rebuildWidgetsForTab(); });
            addTipBtn(lx + 47, r5y, 22, 16, "Y-", "投影向下 (-Y) 移动 1 格（按住 Shift 点击移动 10 格）", b -> { proj.moveOrigin(0, Screen.hasShiftDown() ? -10 : -1, 0); rebuildWidgetsForTab(); });
            addTipBtn(lx + 70, r5y, 22, 16, "Y+", "投影向上 (+Y) 移动 1 格（按住 Shift 点击移动 10 格）", b -> { proj.moveOrigin(0, Screen.hasShiftDown() ? 10 : 1, 0); rebuildWidgetsForTab(); });
            addTipBtn(lx + 94, r5y, 22, 16, "Z-", "投影向北 (-Z) 移动 1 格（按住 Shift 点击移动 10 格）", b -> { proj.moveOrigin(0, 0, Screen.hasShiftDown() ? -10 : -1); rebuildWidgetsForTab(); });
            addTipBtn(lx + 117, r5y, 22, 16, "Z+", "投影向南 (+Z) 移动 1 格（按住 Shift 点击移动 10 格）", b -> { proj.moveOrigin(0, 0, Screen.hasShiftDown() ? 10 : 1); rebuildWidgetsForTab(); });
            addTipBtn(lx + 142, r5y, 36, 16, "转" + (proj.rotY * 90) + "°", "顺时针旋转投影 90°", b -> { proj.rotateCW(); rebuildWidgetsForTab(); });
            addTipBtn(lx + 180, r5y, 29, 16, proj.flipX ? "§bX镜" : "X镜", "沿 X 轴镜像翻转投影", b -> { proj.toggleFlipX(); rebuildWidgetsForTab(); });
            addTipBtn(lx + 211, r5y, 29, 16, proj.flipZ ? "§bZ镜" : "Z镜", "沿 Z 轴镜像翻转投影", b -> { proj.toggleFlipZ(); rebuildWidgetsForTab(); });

            // Row 6: Creative Fill + Restore Anchor + Teammate Share / Receive
            }
            int r6y = py + 94;
            if (!Minecraft.getInstance().player.isCreative()) {
                addTipBtn(lx,r6y,98,16,"§a生存一键填充","逐层、累计或整座补齐空位。优先扣背包，可选贷款并查看缺料。",b->{
                    if (!proj.active || proj.positioningMode) { state.showToast("请先锚定蓝图投影",true); return; }
                    Minecraft.getInstance().setScreen(new SurvivalFillScreen(this));
                });
            } else {
            addTipBtn(lx, r6y, 50, 16, "§a补本层",
                    "创造模式下补当前层。累计显示时补至当前层，可撤销。", b -> {
                if (!proj.active) { state.showToast("当前没有激活的投影", true); return; }
                sendProjectionFill(proj, proj.layerMode == ClientProjection.LAYER_BELOW ? 2 : 1);
                onClose();
            });
            addTipBtn(lx + 52, r6y, 46, 16, "§d贴整座",
                    "创造模式下分帧粘贴整座建筑。请等待任务完成后再撤销。", b -> {
                if (!proj.active) { state.showToast("当前没有激活的投影", true); return; }
                sendProjectionFill(proj, 0);
                onClose();
            });
            }
            addTipBtn(lx + 100, r6y, 46, 16, "§b恢复上次",
                    "重新进服后一键恢复你上次在本地保存的蓝图投影坐标、旋转与切层进度", b -> {
                PaletteStorage.SavedProjectionAnchor saved = PaletteStorage.get().lastProjection;
                if (saved == null || saved.fileName == null || saved.fileName.isEmpty()) {
                    state.showToast("暂无已保存的上次投影记录", true);
                    return;
                }
                proj.pendingRestore = saved;
                CompoundTag t = new CompoundTag();
                t.putString("name", saved.fileName);
                SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.REQUEST_PROJECTION, t));
                onClose();
            });
            addTipBtn(lx + 148, r6y, 46, 16, "§e共享队友",
                    "将当前投影的名称、精确坐标、旋转与镜像推送给同队伍队友（未组队时仅限周围 64 格）！", b -> {
                if (!proj.active) { state.showToast("请先开启并锚定一个蓝图投影", true); return; }
                CompoundTag t = new CompoundTag();
                t.putString("file", proj.name);
                t.putInt("ox", proj.originX);
                t.putInt("oy", proj.originY);
                t.putInt("oz", proj.originZ);
                t.putInt("rotY", proj.rotY);
                t.putBoolean("flipX", proj.flipX);
                t.putBoolean("flipZ", proj.flipZ);
                t.putInt("layerMode", proj.layerMode);
                t.putInt("layerY", proj.layerY);
                t.putInt("phaseMode", proj.phaseMode);
                SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.PROJECTION_SHARE, t));
            });
            if (proj.sharedIncoming != null) {
                addTipBtn(lx + 196, r6y, 44, 16, "§a收队友!",
                        "接收来自队友 " + proj.sharedIncoming.senderName + " 的共享投影「" + proj.sharedIncoming.fileName + "」并自动对齐到完全相同的坐标！", b -> {
                    proj.acceptSharedProjection();
                    onClose();
                });
            } else {
                addTipBtn(lx + 196, r6y, 44, 16, "§7待接收",
                        "当有队友点击「共享队友」时，这里会亮起绿色一键接收按钮", b -> {}).active = false;
            }

            // Row 7 (v2.1.0): Exact Origin (X, Y, Z) inputs + Drop-to-Feet + 6-Mode Anchor + Snap-to-Real-Surface
            if (!showCoords) return;
            int r7y = py + 67;
            addCompactNumberBox(lx, r7y, 42, 16, proj.originX, -30000000, 30000000, v -> {
                if (proj.active) proj.setOriginExact(v, proj.originY, proj.originZ);
            });
            addCompactNumberBox(lx + 43, r7y, 34, 16, proj.originY, -2048, 2048, v -> {
                if (proj.active) proj.setOriginExact(proj.originX, v, proj.originZ);
            });
            addCompactNumberBox(lx + 78, r7y, 42, 16, proj.originZ, -30000000, 30000000, v -> {
                if (proj.active) proj.setOriginExact(proj.originX, proj.originY, v);
            });
            addTipBtn(lx + 121, r7y, 38, 16, "§b落脚下",
                    "一键将当前投影锚点直接移到你当前站立的脚下坐标并自动保存书签", b -> {
                Minecraft mc = Minecraft.getInstance();
                if (!proj.active || mc.player == null) { state.showToast("请先开启一个蓝图投影", true); return; }
                proj.setOriginToPlayerFeet(mc.player.blockPosition());
                state.showToast("已将投影锚点对齐到脚下 (" + proj.originX + "," + proj.originY + "," + proj.originZ + ")", false);
                rebuildWidgetsForTab();
            });
            addTipBtn(lx + 160, r7y, 44, 16, "§e" + ClientState.getAnchorLabel(proj.anchorMode),
                    "切换蓝图投影定位锚点（与普通蓝图相同的 6 种：底心 / 中心 / 顶心 / 点1 / 底角 / 站位）", b -> {
                proj.anchorMode = (proj.anchorMode + 1) % 6;
                proj.saveAnchorToConfig();
                state.showToast("投影锚点已切换为: " + ClientState.getAnchorLabel(proj.anchorMode), false);
                rebuildWidgetsForTab();
            });
            addTipBtn(lx + 205, r7y, 35, 16, proj.snapToRealSurface ? "§a贴实" : "§7虚影",
                    "多层投影选点策略：\n• 贴实（默认）：自动穿透前方悬空虚影，优先选中紧贴准星所指真实方块面的投影格！\n• 虚影：由近到远命中第一个悬空虚影格", b -> {
                proj.snapToRealSurface = !proj.snapToRealSurface;
                state.showToast(proj.snapToRealSurface ? "已切换：贴实景优先（自动穿透前方虚影）" : "已切换：虚影优先（由近到远）", false);
                rebuildWidgetsForTab();
            });
        }
    }

    static void sendProjectionFill(ClientProjection proj,int mode) {
        sendProjectionFill(proj,mode,false,false);
    }

    static void sendProjectionFill(ClientProjection proj,int mode,boolean survival,boolean loan) {
        CompoundTag t = new CompoundTag();
        t.putInt("originX", proj.originX);
        t.putInt("originY", proj.originY);
        t.putInt("originZ", proj.originZ);
        t.putInt("rotY", proj.rotY);
        t.putBoolean("flipX", proj.flipX);
        t.putBoolean("flipZ", proj.flipZ);
        t.putBoolean("ignoreAir", ClientState.get().pasteIgnoreAir);
        t.putInt("mode", mode);
        t.putInt("layerY", proj.layerY);
        if (survival) {
            t.putBoolean("survival",true);
            t.putBoolean("loan",loan);
            t.putString("reqId",java.util.UUID.randomUUID().toString());
            t.putInt("projection",proj.projectionId);
        }
        SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.PROJECTION_FILL_LAYER, t));
    }

    // ==================== TAB 3: PARAMETRIC 3D GEOMETRY, SPLINE/SWEEP & NATURE GEN ====================

    private void buildGeometryTab(int lx, int ly, ClientState state) {
        int sub = Math.floorMod(state.lastGeometrySubTab, 3);
        addSubMenuBar(2, ly, 16, lx + sub * 81, 78);
        String[] geoTabs = {"参数几何", "样条与放样", "生态树石"};
        String[] geoTips = {
                "经典 3D 参数化几何体（锥台/多边形/穹顶/圆环/曲线桥/面推拉）",
                "多点 Catmull-Rom 平滑样条：贴地自然道路、3D 弧形城墙高架、以及将剪贴板横截面沿曲线自动放样！",
                "程序化自然生态景观：雪松、阔叶/樱花树、古榕奇木与自然巨石，实时 3D 预览一键换造型！"
        };
        for (int i = 0; i < 3; i++) {
            final int si = i;
            addTipBtn(lx + i * 81, ly, 78, 16, sub == si ? ("§b[" + geoTabs[i] + "]") : geoTabs[i], geoTips[i], b -> {
                state.lastGeometrySubTab = si;
                rebuildWidgetsForTab();
            });
        }

        if (sub == 1) {
            // Sub-tab 1: Multi-Point Catmull-Rom Spline & Clipboard Section Sweep
            int sy = ly + 22;
            addSubMenuBar(3, sy, 16, lx + Math.floorMod(state.splineMode, 3) * 81, 78);
            String[] sm = {"贴地道路", "3D桥墙", "截面放样"};
            String[] smTips = {
                    "沿多个控制点自动贴合地表起伏生成自然道路，可勾选边缘自然碎石/草皮撒点",
                    "沿 3D 空间曲线生成平滑高架桥、弧形城墙或空心海底隧道",
                    "将你当前剪贴板（Ctrl+C 复制的拱门/桥段/城墙横截面）沿多点样条曲线自动旋转放样铺设！"
            };
            for (int i = 0; i < 3; i++) {
                final int mi = i;
                addTipBtn(lx + i * 81, sy, 78, 16, state.splineMode == mi ? "§e" + sm[i] : sm[i], smTips[i], b -> {
                    state.splineMode = mi;
                    state.markLiveDirty();
                    rebuildWidgetsForTab();
                });
            }

            if (state.splineMode != SplineUtil.MODE_SWEEP) {
                addNumericStepper(lx, sy + 24, "路宽 / 桥宽", state.splineWidth, 1, 21, v -> { state.splineWidth = v; state.markLiveDirty(); }, 1);
                if (state.splineMode == SplineUtil.MODE_BRIDGE_WALL) {
                    addNumericStepper(lx, sy + 46, "桥墙 / 隧道高度", state.splineHeight, 1, 24, v -> { state.splineHeight = v; state.markLiveDirty(); }, 1);
                    addTipBtn(lx, sy + 70, 118, 17, state.splineHollow ? "§b空心隧道✓" : "§a实心桥墙",
                            "切换空心（适合隧道/走廊）或实心（适合城墙/桥墩）", b -> {
                        state.splineHollow = !state.splineHollow; state.markLiveDirty(); rebuildWidgetsForTab();
                    });
                } else {
                    addTipBtn(lx, sy + 48, 150, 17, state.splineScatter ? "§a边缘自然过渡撒点✓" : "边缘齐整(无撒点)",
                            "开启后在道路两侧随机散落少量过渡方块，告别生硬直线边缘", b -> {
                        state.splineScatter = !state.splineScatter; state.markLiveDirty(); rebuildWidgetsForTab();
                    });
                }
            }

            int ptY = sy + 96;
            addTipBtn(lx, ptY, 116, 17, "§e撤回上一点 (" + state.splinePoints.size() + "点)",
                    "撤销最近添加的样条控制点（快捷键: 预览中 Shift+左键）", b -> {
                if (!state.splinePoints.isEmpty()) {
                    state.splinePoints.remove(state.splinePoints.size() - 1);
                    state.markLiveDirty();
                }
                rebuildWidgetsForTab();
            });
            addTipBtn(lx + 122, ptY, 118, 17, "§c清空控制点",
                    "清空全部已标记的样条控制点，重新规划路线", b -> {
                state.splinePoints.clear();
                state.markLiveDirty();
                rebuildWidgetsForTab();
            });

            addTipBtn(lx, ly + 201, 240, 20, "§d★ 启动样条实时预览 (左加点 / 右生成)",
                    "关闭面板后：\n• 左键依次点击 2~16 个路径控制点\n• Shift+左键撤回上一点\n• Shift+滚轮实时调宽度\n• 右键一键生成（支持完整撤销）！", b -> {
                state.liveSubMode = ClientState.LiveSubMode.SPLINE;
                state.toolMode = ClientState.ToolMode.LIVE_PREVIEW;
                state.markLiveDirty();
                state.showToast("样条模式就绪：左键加控制点(2~16个) → 右键生成！", false);
                onClose();
            });
            return;
        }

        if (sub == 2) {
            // Sub-tab 2: Procedural Nature Trees & Boulders
            int ny = ly + 22;
            String[] ntNames = {"自然雪松", "阔叶/樱花", "古榕/奇木", "自然巨石"};
            addSubMenuBar(3, ny, 16, lx + Math.floorMod(state.natureType, 4) * 60, 58);
            for (int i = 0; i < 4; i++) {
                final int ti = i;
                addTipBtn(lx + i * 60, ny, 58, 16, state.natureType == ti ? "§e" + ntNames[i] : ntNames[i],
                        "使用右侧选块器材质作为树干/石体，自动生成自然不重复的生态造景！", b -> {
                    state.natureType = ti;
                    state.markLiveDirty();
                    rebuildWidgetsForTab();
                });
            }

            addNumericStepper(lx, ny + 25, "树高 / 巨石尺寸", state.natureSize, 4, 28, v -> { state.natureSize = v; state.markLiveDirty(); }, 1);

            if (state.natureType != NatureGenUtil.TYPE_BOULDER) {
                String[] leafIds = {
                        "minecraft:spruce_leaves", "minecraft:oak_leaves",
                        "minecraft:cherry_leaves", "minecraft:flowering_azalea_leaves", "minecraft:jungle_leaves"
                };
                String[] leafLbls = {"云杉叶", "橡木叶", "樱花叶", "杜鹃叶", "丛林叶"};
                for (int i = 0; i < leafIds.length; i++) {
                    final String lid = leafIds[i];
                    boolean active = lid.equals(state.natureLeafBlock);
                    addTipBtn(lx + i * 48, ny + 50, 46, 17, active ? "§a" + leafLbls[i] : leafLbls[i],
                            "设置树冠树叶材质（自动标记为永久树叶，不会自然凋落！）", b -> {
                        state.natureLeafBlock = lid;
                        state.markLiveDirty();
                        rebuildWidgetsForTab();
                    });
                }
            }

            addTipBtn(lx, ny + 76, 240, 18, "§b随机切换造型种子 (" + Math.abs(state.natureSeed % 100000) + ")",
                    "每次点击生成全新的自然分枝与岩石起伏（预览中按左键也可随时换造型）", b -> {
                state.natureSeed = new Random().nextLong();
                state.markLiveDirty();
                rebuildWidgetsForTab();
            });

            addTipBtn(lx, ly + 201, 240, 20, "§a★ 启动树石 3D 实时预览 (左换形 / 右生成)",
                    "关闭面板后移动准星放置：\n• 左键随机换一棵树/一块石造型\n• Shift+滚轮调大小\n• 右键立即生成（支持完整撤销）！", b -> {
                state.liveSubMode = ClientState.LiveSubMode.NATURE;
                state.toolMode = ClientState.ToolMode.LIVE_PREVIEW;
                state.markLiveDirty();
                state.showToast("生态树石预览就绪：左键换造型 / Shift+滚轮调大小 / 右键生成！", false);
                onClose();
            });
            return;
        }

        // Sub-tab 0: Parametric 3D Geometry, Torus, Curve & Extrude
        GeometryParams gp = state.geoParams;
        boolean isExtrude = (state.liveSubMode == ClientState.LiveSubMode.EXTRUDE && state.toolMode == ClientState.ToolMode.LIVE_PREVIEW);
        int gTop = ly + 20;

        int l3X = isExtrude ? (lx + 192) : (gp.shapeType == 0 ? lx : gp.shapeType == 1 ? lx + 48 : gp.shapeType == 3 ? lx + 96 : lx + 144);
        int l3W = isExtrude ? 48 : 46;
        addSubMenuBar(3, gTop, 16, l3X, l3W);

        addTipBtn(lx, gTop, 46, 16, !isExtrude && gp.shapeType == 0 ? "§e[锥台]" : "锥台",
                "多边形/圆形柱体、金字塔、圆锥、圆台与凹弧中式攒尖屋顶", b -> {
            gp.shapeType = GeometryParams.SHAPE_NGON_FRUSTUM;
            state.liveSubMode = ClientState.LiveSubMode.GEOMETRY;
            state.markLiveDirty(); rebuildWidgetsForTab();
        });
        addTipBtn(lx + 48, gTop, 46, 16, !isExtrude && gp.shapeType == 1 ? "§e[球穹]" : "球穹",
                "正球体、椭球体、教堂穹顶与碗状池底", b -> {
            gp.shapeType = GeometryParams.SHAPE_SPHERE_DOME;
            state.liveSubMode = ClientState.LiveSubMode.GEOMETRY;
            state.markLiveDirty(); rebuildWidgetsForTab();
        });
        addTipBtn(lx + 96, gTop, 46, 16, !isExtrude && gp.shapeType == 3 ? "§e[圆环]" : "圆环",
                "平躺/竖直圆环、光环、巨型拱门环与空心甜甜圈", b -> {
            gp.shapeType = GeometryParams.SHAPE_TORUS;
            state.liveSubMode = ClientState.LiveSubMode.GEOMETRY;
            state.markLiveDirty(); rebuildWidgetsForTab();
        });
        addTipBtn(lx + 144, gTop, 46, 16, !isExtrude && gp.shapeType == 2 ? "§e[曲线]" : "曲线",
                "两点直线、贝塞尔拱桥与悬链绳索（左定起点→右生成）", b -> {
            gp.shapeType = GeometryParams.SHAPE_LINE_CURVE;
            state.geoLocked = false;
            state.liveSubMode = ClientState.LiveSubMode.GEOMETRY;
            state.markLiveDirty(); rebuildWidgetsForTab();
        });
        addTipBtn(lx + 192, gTop, 48, 16, isExtrude ? "§e[推拉]" : "推拉",
                "沿共面表面一键向外挤出或向内削减墙面/地板（Shift+滚轮调深度）", b -> {
            state.liveSubMode = ClientState.LiveSubMode.EXTRUDE;
            state.toolMode = ClientState.ToolMode.LIVE_PREVIEW;
            state.markLiveDirty();
            state.showToast("进入面推拉模式：右键方块表面推拉 / Shift+滚轮改深度", false);
            onClose();
        });

        int bodyY = gTop + 21;
        if (gp.shapeType == GeometryParams.SHAPE_NGON_FRUSTUM) {
            int[] sideOpts = {0, 3, 4, 5, 6, 8, 12};
            String[] sideLbls = {"圆", "3", "4", "5", "6", "8", "12"};
            for (int i = 0; i < sideOpts.length; i++) {
                final int sv = sideOpts[i];
                addRenderableWidget(Button.builder(Component.literal(gp.sides == sv ? "§b" + sideLbls[i] : sideLbls[i]), b -> {
                    gp.sides = sv; state.markLiveDirty(); rebuildWidgetsForTab();
                }).bounds(lx + i * 34, bodyY, 32, 15).build());
            }

            addNumericStepper(lx, bodyY + 18, "底半径", gp.bottomRadiusX, 1, 64, v -> { gp.bottomRadiusX = v; gp.bottomRadiusZ = v; state.markLiveDirty(); }, 1);
            addNumericStepper(lx, bodyY + 37, "顶半径(0尖顶)", gp.topRadiusX, 0, 64, v -> { gp.topRadiusX = v; gp.topRadiusZ = v; state.markLiveDirty(); }, 1);
            addNumericStepper(lx, bodyY + 56, "立体高度", gp.height, 1, 96, v -> { gp.height = v; state.markLiveDirty(); }, 1);

            addRenderableWidget(Button.builder(Component.literal("金字塔"), b -> {
                gp.sides = 4; gp.topRadiusX = 0; gp.topRadiusZ = 0; gp.slopeMode = 0; gp.rotationDeg = 0; state.markLiveDirty(); rebuildWidgetsForTab();
            }).bounds(lx, bodyY + 76, 58, 15).build());
            addRenderableWidget(Button.builder(Component.literal("圆锥/台"), b -> {
                gp.sides = 0; gp.topRadiusX = Math.max(0, gp.bottomRadiusX / 3); gp.topRadiusZ = gp.topRadiusX; gp.slopeMode = 0; state.markLiveDirty(); rebuildWidgetsForTab();
            }).bounds(lx + 61, bodyY + 76, 58, 15).build());
            addRenderableWidget(Button.builder(Component.literal("攒尖亭顶"), b -> {
                gp.sides = 6; gp.topRadiusX = 0; gp.topRadiusZ = 0; gp.slopeMode = GeometryParams.SLOPE_CONCAVE; state.markLiveDirty(); rebuildWidgetsForTab();
            }).bounds(lx + 122, bodyY + 76, 58, 15).build());
            addRenderableWidget(Button.builder(Component.literal("直柱体"), b -> {
                gp.topRadiusX = gp.bottomRadiusX; gp.topRadiusZ = gp.bottomRadiusZ; gp.slopeMode = 0; state.markLiveDirty(); rebuildWidgetsForTab();
            }).bounds(lx + 183, bodyY + 76, 57, 15).build());

            String[] slopeLbls = {"斜坡:直线", "斜坡:凹弧檐", "斜坡:凸弧顶"};
            addRenderableWidget(Button.builder(Component.literal(slopeLbls[gp.slopeMode]), b -> {
                gp.slopeMode = (gp.slopeMode + 1) % 3; state.markLiveDirty(); rebuildWidgetsForTab();
            }).bounds(lx, bodyY + 94, 80, 16).build());
            addRenderableWidget(Button.builder(Component.literal("转角:" + gp.rotationDeg + "°"), b -> {
                gp.rotationDeg = (gp.rotationDeg + 15) % 360; state.markLiveDirty(); rebuildWidgetsForTab();
            }).bounds(lx + 83, bodyY + 94, 76, 16).build());
            String[] axNames = {"轴:Y竖直", "轴:X水平", "轴:Z水平"};
            addRenderableWidget(Button.builder(Component.literal(axNames[gp.axis]), b -> {
                gp.axis = (gp.axis + 1) % 3; state.markLiveDirty(); rebuildWidgetsForTab();
            }).bounds(lx + 162, bodyY + 94, 78, 16).build());

            addRenderableWidget(Button.builder(Component.literal(gp.hollow ? "§b空心(厚" + gp.wallThickness + ")" : "§a实心"), b -> {
                gp.hollow = !gp.hollow; state.markLiveDirty(); rebuildWidgetsForTab();
            }).bounds(lx, bodyY + 113, 80, 16).build());
            addRenderableWidget(Button.builder(Component.literal("壁厚+1"), b -> {
                gp.wallThickness = (gp.wallThickness % 5) + 1; state.markLiveDirty(); rebuildWidgetsForTab();
            }).bounds(lx + 83, bodyY + 113, 50, 16).build());
            addRenderableWidget(Button.builder(Component.literal(gp.capBottom ? "封底✓" : "封底"), b -> {
                gp.capBottom = !gp.capBottom; state.markLiveDirty(); rebuildWidgetsForTab();
            }).bounds(lx + 136, bodyY + 113, 50, 16).build());
            addRenderableWidget(Button.builder(Component.literal(gp.capTop ? "封顶✓" : "封顶"), b -> {
                gp.capTop = !gp.capTop; state.markLiveDirty(); rebuildWidgetsForTab();
            }).bounds(lx + 189, bodyY + 113, 51, 16).build());

        } else if (gp.shapeType == GeometryParams.SHAPE_SPHERE_DOME) {
            String[] dModes = {"完整球体", "上半穹顶", "下半碗状"};
            for (int i = 0; i < 3; i++) {
                final int dm = i;
                addRenderableWidget(Button.builder(Component.literal(gp.domeMode == dm ? "§b" + dModes[i] : dModes[i]), b -> {
                    gp.domeMode = dm; state.markLiveDirty(); rebuildWidgetsForTab();
                }).bounds(lx + i * 81, bodyY, 78, 16).build());
            }
            addNumericStepper(lx, bodyY + 21, "X 半径", gp.bottomRadiusX, 1, 64, v -> { gp.bottomRadiusX = v; state.markLiveDirty(); }, 1);
            addNumericStepper(lx, bodyY + 42, "Y 高度半径", gp.height, 1, 64, v -> { gp.height = v; state.markLiveDirty(); }, 1);
            addNumericStepper(lx, bodyY + 63, "Z 半径", gp.bottomRadiusZ, 1, 64, v -> { gp.bottomRadiusZ = v; state.markLiveDirty(); }, 1);
            addRenderableWidget(Button.builder(Component.literal(gp.hollow ? "§b空心壳(厚" + gp.wallThickness + ")" : "§a实心"), b -> {
                gp.hollow = !gp.hollow; state.markLiveDirty(); rebuildWidgetsForTab();
            }).bounds(lx, bodyY + 88, 118, 17).build());
            addRenderableWidget(Button.builder(Component.literal("三轴等距(正球)"), b -> {
                gp.bottomRadiusZ = gp.bottomRadiusX; gp.height = gp.bottomRadiusX; state.markLiveDirty(); rebuildWidgetsForTab();
            }).bounds(lx + 122, bodyY + 88, 118, 17).build());

        } else if (gp.shapeType == GeometryParams.SHAPE_TORUS) {
            String[] axNames = {"平躺(Y轴)", "竖直(X轴)", "竖直(Z轴)"};
            for (int i = 0; i < 3; i++) {
                final int ax = i;
                addRenderableWidget(Button.builder(Component.literal(gp.axis == ax ? "§b" + axNames[i] : axNames[i]), b -> {
                    gp.axis = ax; state.markLiveDirty(); rebuildWidgetsForTab();
                }).bounds(lx + i * 81, bodyY, 78, 16).build());
            }
            addNumericStepper(lx, bodyY + 21, "圆环主半径 R", gp.torusMajorRadius, 2, 64, v -> { gp.torusMajorRadius = v; state.markLiveDirty(); }, 1);
            addNumericStepper(lx, bodyY + 42, "环管截面半径 r", gp.torusMinorRadius, 1, 20, v -> { gp.torusMinorRadius = v; state.markLiveDirty(); }, 1);
            addNumericStepper(lx, bodyY + 63, "空心壁厚", gp.wallThickness, 1, 8, v -> { gp.wallThickness = v; state.markLiveDirty(); }, 1);

            addRenderableWidget(Button.builder(Component.literal(gp.hollow ? "§b空心圆管✓" : "§a实心圆环"), b -> {
                gp.hollow = !gp.hollow; state.markLiveDirty(); rebuildWidgetsForTab();
            }).bounds(lx, bodyY + 86, 118, 16).build());
            addRenderableWidget(Button.builder(Component.literal("预设:纤细光环"), b -> {
                gp.torusMajorRadius = 12; gp.torusMinorRadius = 1; gp.hollow = false; state.markLiveDirty(); rebuildWidgetsForTab();
            }).bounds(lx + 122, bodyY + 86, 118, 16).build());
            addRenderableWidget(Button.builder(Component.literal("预设:经典甜甜圈"), b -> {
                gp.torusMajorRadius = 10; gp.torusMinorRadius = 4; gp.hollow = true; gp.wallThickness = 1; state.markLiveDirty(); rebuildWidgetsForTab();
            }).bounds(lx, bodyY + 105, 118, 16).build());
            addRenderableWidget(Button.builder(Component.literal("预设:竖直巨门环"), b -> {
                gp.axis = 2; gp.torusMajorRadius = 14; gp.torusMinorRadius = 3; gp.hollow = true; state.markLiveDirty(); rebuildWidgetsForTab();
            }).bounds(lx + 122, bodyY + 105, 118, 16).build());

        } else {
            String[] cModes = {"直线", "贝塞尔拱桥", "悬链绳索"};
            for (int i = 0; i < 3; i++) {
                final int cm = i;
                addRenderableWidget(Button.builder(Component.literal(gp.curveType == cm ? "§b" + cModes[i] : cModes[i]), b -> {
                    gp.curveType = cm; state.markLiveDirty(); rebuildWidgetsForTab();
                }).bounds(lx + i * 81, bodyY, 78, 16).build());
            }
            addNumericStepper(lx, bodyY + 21, "拱高/下垂度", gp.curveArchHeight, -48, 48, v -> { gp.curveArchHeight = v; state.markLiveDirty(); }, 1);
            addNumericStepper(lx, bodyY + 42, "线条粗细", gp.curveThickness, 1, 6, v -> { gp.curveThickness = v; state.markLiveDirty(); }, 1);
            addRenderableWidget(Button.builder(Component.literal(gp.terrainHug ? "§a贴地道路模式✓" : "贴地道路模式:关"), b -> {
                gp.terrainHug = !gp.terrainHug; state.markLiveDirty(); rebuildWidgetsForTab();
            }).bounds(lx, bodyY + 66, 124, 17).build());
            addRenderableWidget(Button.builder(Component.literal("重设起点"), b -> {
                state.geoCurveHasStart = false;
                state.geoLocked = false;
                state.markLiveDirty();
                state.showToast("已清空起点：关闭面板后左键点击任意处定起点", false);
            }).bounds(lx + 128, bodyY + 66, 112, 17).build());
        }

        String[] scLbls = {"滚轮调:主半径", "滚轮调:高/管径", "滚轮调:拱高"};
        addTipBtn(lx, ly + 178, 102, 17, scLbls[state.geoScrollTarget],
                "选择在 3D 预览中按住 Shift+滚轮 时实时调节哪个参数", b -> {
            state.geoScrollTarget = (state.geoScrollTarget + 1) % 3; rebuildWidgetsForTab();
        });

        String startBtn = (gp.shapeType == GeometryParams.SHAPE_LINE_CURVE)
                ? "§d★ 启动曲线/桥（左定起点→右生成）"
                : "§d★ 启动 3D 实时预览（含外框）";
        addTipBtn(lx, ly + 201, 240, 20, startBtn,
                "开启 GPU 真实纹理 + 线框实时预览，左键锁定位置走近细看，右键一键生成！", b -> {
            state.liveSubMode = ClientState.LiveSubMode.GEOMETRY;
            state.toolMode = ClientState.ToolMode.LIVE_PREVIEW;
            if (gp.shapeType == GeometryParams.SHAPE_LINE_CURVE) {
                state.geoLocked = false;
                state.markLiveDirty();
                state.showToast("曲线/桥就绪：左键点起点 → 移动准星看预览 → 右键生成！", false);
            } else {
                state.markLiveDirty();
                state.showToast("已开启 3D 几何预览（左键锁定 / 右键生成 / Shift+滚轮调尺寸）", false);
            }
            onClose();
        });
    }

    // ==================== TAB 4: AXIOM-STYLE ROTATE COPIES & 3D DEFORM ====================

    private void buildArrayDeformTab(int lx, int ly, ClientState state) {
        DeformUtil.Params dp = state.deformParams;

        addSubMenuBar(2, ly, 17, state.lastArraySubTab == 0 ? lx : lx + 122, 118);
        addRenderableWidget(Button.builder(Component.literal(state.lastArraySubTab == 0 ? "§b[环形旋转阵列]" : "环形旋转阵列"), b -> {
            state.lastArraySubTab = 0; rebuildWidgetsForTab();
        }).bounds(lx, ly, 118, 17).build());
        addRenderableWidget(Button.builder(Component.literal(state.lastArraySubTab == 1 ? "§d[3D 变形器]" : "3D 变形器"), b -> {
            state.lastArraySubTab = 1; rebuildWidgetsForTab();
        }).bounds(lx + 122, ly, 118, 17).build());

        if (state.lastArraySubTab == 0) {
            addNumericStepper(lx, ly + 24, "副本总数 N", dp.copyCount, 2, 36, v -> { dp.copyCount = v; state.markLiveDirty(); }, 1);

            addRenderableWidget(Button.builder(Component.literal(dp.equidistant ? "§a角度:等距(360/N)" : "§e角度:自定义间隔"), b -> {
                dp.equidistant = !dp.equidistant; state.markLiveDirty(); rebuildWidgetsForTab();
            }).bounds(lx, ly + 45, 118, 17).build());
            String[] flipLbls = {"上下翻转:关", "§e上下翻转:全翻", "§b上下翻转:交替"};
            addRenderableWidget(Button.builder(Component.literal(flipLbls[Math.floorMod(dp.flipYMode, 3)]), b -> {
                dp.flipYMode = (dp.flipYMode + 1) % 3; state.markLiveDirty(); rebuildWidgetsForTab();
            }).bounds(lx + 122, ly + 45, 118, 17).build());

            int nextY = ly + 66;
            if (!dp.equidistant) {
                addNumericStepper(lx, nextY, "公转间隔角(°)", (int) dp.stepDegrees, -180, 180, v -> { dp.stepDegrees = v; state.markLiveDirty(); }, 5);
                nextY += 21;
            }
            addNumericStepper(lx, nextY, "螺旋每份高 ΔY", dp.helicalStepY, -16, 16, v -> { dp.helicalStepY = v; state.markLiveDirty(); }, 1);
            nextY += 20;
            addNumericStepper(lx, nextY, "螺旋扭转(°)", (int) dp.helicalTwistDeg, -360, 360, v -> { dp.helicalTwistDeg = v; state.markLiveDirty(); }, 15);
            nextY += 21;

            // Compact inline X / Y / Z self-spin numeric inputs!
            addRenderableWidget(Button.builder(Component.literal("§7自旋°"), b -> {}).bounds(lx, nextY, 38, 16).build()).active = false;
            addRenderableWidget(Button.builder(Component.literal("§cX"), b -> {}).bounds(lx + 40, nextY, 14, 16).build()).active = false;
            addCompactNumberBox(lx + 55, nextY, 36, 16, (int) dp.selfRotX, -180, 180, v -> { dp.selfRotX = v; state.markLiveDirty(); });
            addRenderableWidget(Button.builder(Component.literal("§aY"), b -> {}).bounds(lx + 94, nextY, 14, 16).build()).active = false;
            addCompactNumberBox(lx + 109, nextY, 36, 16, (int) dp.selfRotY, -180, 180, v -> { dp.selfRotY = v; state.markLiveDirty(); });
            addRenderableWidget(Button.builder(Component.literal("§bZ"), b -> {}).bounds(lx + 148, nextY, 14, 16).build()).active = false;
            addCompactNumberBox(lx + 163, nextY, 36, 16, (int) dp.selfRotZ, -180, 180, v -> { dp.selfRotZ = v; state.markLiveDirty(); });
            addTipBtn(lx + 202, nextY, 38, 16, "归零", "将 X/Y/Z 自旋与螺旋扭转全部重置为 0°", b -> {
                dp.selfRotX = 0; dp.selfRotY = 0; dp.selfRotZ = 0; dp.helicalTwistDeg = 0; state.markLiveDirty(); rebuildWidgetsForTab();
            });

            addRenderableWidget(Button.builder(Component.literal("§e设圆心到脚下"), b -> {
                Minecraft mc = Minecraft.getInstance();
                if (mc.player != null) {
                    dp.pivotPos = mc.player.blockPosition();
                    state.rotatePivotLocked = true;
                    state.markLiveDirty();
                    state.showToast("已锁定旋转圆心到脚下 " + dp.pivotPos.toShortString(), false);
                }
            }).bounds(lx, ly + 174, 118, 17).build());
            addRenderableWidget(Button.builder(Component.literal(state.rotatePivotLocked ? "§a圆心:已锁定" : "圆心:跟准星"), b -> {
                state.rotatePivotLocked = !state.rotatePivotLocked;
                state.markLiveDirty();
                rebuildWidgetsForTab();
            }).bounds(lx + 122, ly + 174, 118, 17).build());

            addRenderableWidget(Button.builder(Component.literal("§d★ 3D 环形预览"), b -> {
                state.liveSubMode = ClientState.LiveSubMode.ROTATE_COPIES;
                state.toolMode = ClientState.ToolMode.LIVE_PREVIEW;
                SculptNetwork.sendToServer(C2SActionPacket.simple(C2SActionPacket.ActionType.REQUEST_SEL_SNAPSHOT));
                state.showToast("环形阵列预览：移动准星选圆心 / 左锁圆心 / 右键生成", false);
                onClose();
            }).bounds(lx, ly + 201, 156, 20).build());
            addRenderableWidget(Button.builder(Component.literal("§a直接生成"), b -> {
                dp.pivotPos = state.getEffectiveRotatePivot();
                CompoundTag t = new CompoundTag(); t.put("deform", dp.toTag());
                SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.ROTATE_COPIES_APPLY, t));
                onClose();
            }).bounds(lx + 160, ly + 201, 80, 20).build());

        } else {
            // 3D Deformer (Level-3 Sub-menu)
            String[] dNames = {"扭转", "锥化", "弯曲", "错切", "任意转"};
            int dy = ly + 23;
            int activeDef = Math.max(0, Math.min(4, dp.mode - 1));
            addSubMenuBar(3, dy, 17, lx + activeDef * 48, 46);
            for (int i = 0; i < 5; i++) {
                final int m = i + 1;
                addRenderableWidget(Button.builder(Component.literal(dp.mode == m ? "§e" + dNames[i] : dNames[i]), b -> {
                    dp.mode = m; state.markLiveDirty(); rebuildWidgetsForTab();
                }).bounds(lx + i * 48, dy, 46, 17).build());
            }

            if (dp.mode == DeformUtil.MODE_TAPER || dp.mode == DeformUtil.MODE_SHEAR) {
                int pct = (int) Math.round(dp.factor * 100);
                addNumericStepper(lx, dy + 27, dp.mode == DeformUtil.MODE_TAPER ? "顶端缩放%" : "错切斜率%", pct, -150, 220,
                        v -> { dp.factor = v / 100.0; state.markLiveDirty(); }, 10);
            } else {
                addNumericStepper(lx, dy + 27, "变形角度(°)", (int) dp.degrees, -360, 360,
                        v -> { dp.degrees = v; state.markLiveDirty(); }, 15);
            }

            String[] ax = {"轴:X", "轴:Y(竖)", "轴:Z"};
            addRenderableWidget(Button.builder(Component.literal(ax[dp.axis]), b -> {
                dp.axis = (dp.axis + 1) % 3; state.markLiveDirty(); rebuildWidgetsForTab();
            }).bounds(lx, dy + 54, 76, 18).build());
            addRenderableWidget(Button.builder(Component.literal(state.deformClearOriginal ? "§a替换原建筑✓" : "保留原建筑"), b -> {
                state.deformClearOriginal = !state.deformClearOriginal; rebuildWidgetsForTab();
            }).bounds(lx + 80, dy + 54, 160, 18).build());

            addRenderableWidget(Button.builder(Component.literal("§d★ 3D 变形实时预览（含外框）"), b -> {
                if (dp.mode == 0) dp.mode = DeformUtil.MODE_TWIST;
                state.liveSubMode = ClientState.LiveSubMode.DEFORM;
                state.toolMode = ClientState.ToolMode.LIVE_PREVIEW;
                SculptNetwork.sendToServer(C2SActionPacket.simple(C2SActionPacket.ActionType.REQUEST_SEL_SNAPSHOT));
                state.showToast("已开启 3D 变形预览（Shift+滚轮调参数，右键确认！）", false);
                onClose();
            }).bounds(lx, ly + 201, 158, 20).build());
            addRenderableWidget(Button.builder(Component.literal("§a应用变形"), b -> {
                if (dp.mode == 0) dp.mode = DeformUtil.MODE_TWIST;
                CompoundTag t = new CompoundTag();
                t.put("deform", dp.toTag());
                t.putBoolean("clearOriginal", state.deformClearOriginal);
                SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.DEFORM_APPLY, t));
                onClose();
            }).bounds(lx + 162, ly + 201, 78, 20).build());
        }
    }

    // ==================== TAB 5: 12 TERRAIN BRUSHES + SHATTER + MASKS/GRADIENT/WATER/LIGHT ====================

    private void buildBrushTab(int lx, int ly, ClientState state) {
        int bSub = Math.floorMod(state.lastBrushSubTab, 2);
        addSubMenuBar(2, ly, 16, bSub == 0 ? lx : lx + 122, 118);
        addTipBtn(lx, ly, 118, 16, bSub == 0 ? "§b[地形与破碎笔刷]" : "地形与破碎笔刷",
                "12 种自然地形雕刻/涂色笔刷 + Axiom 风格破碎裂纹工具", b -> {
            state.lastBrushSubTab = 0; rebuildWidgetsForTab();
        });
        addTipBtn(lx + 122, ly, 118, 16, bSub == 1 ? "§b[遮罩·渐变·注水]" : "遮罩·渐变·注水",
                "笔刷 2.0 智能遮罩（仅陡坡/仅表层/同材替换）、高度渐变涂刷/填充、一键注水抽水与刷怪光照检测", b -> {
            state.lastBrushSubTab = 1; rebuildWidgetsForTab();
        });

        if (bSub == 1) {
            int my = ly + 21;
            // Smart Brush Masks 2.0 + Terrain-Only Mask + Illegal-Block 3-Mode Selector (v2.1.0)
            addTipBtn(lx, my, 78, 16, state.brushMaskSteep ? "§a陡坡>45°✓" : "陡坡遮罩",
                    "开启后笔刷只涂抹落差≥2格的陡峭崖壁，轻松画出草顶石壁自然山体！", b -> {
                state.brushMaskSteep = !state.brushMaskSteep; rebuildWidgetsForTab();
            });
            addTipBtn(lx + 81, my, 78, 16, state.brushMaskSurface ? "§a仅表层✓" : "仅表层遮罩",
                    "开启后笔刷只替换紧贴空气的表面 1 格方块，不破坏内部结构", b -> {
                state.brushMaskSurface = !state.brushMaskSurface; rebuildWidgetsForTab();
            });
            addTipBtn(lx + 162, my, 78, 16, state.brushMaskTargetOnly ? "§a同材遮罩✓" : "仅替换同材",
                    "开启后笔刷只替换与准星中心同一种类的方块（精准换砖不误伤周边！）", b -> {
                state.brushMaskTargetOnly = !state.brushMaskTargetOnly; rebuildWidgetsForTab();
            });

            int my2 = my + 19;
            addTipBtn(lx, my2, 78, 16, state.brushMaskTerrainOnly ? "§a仅地形✓" : "仅地形方块",
                    "防误伤建筑遮罩：开启后笔刷（含平滑）只作用在土/草/石/雪/冰/沙等自然地形上，贴着房子刷山绝不伤屋顶墙角！", b -> {
                state.brushMaskTerrainOnly = !state.brushMaskTerrainOnly; rebuildWidgetsForTab();
            });
            String[] illegalNames = {"§a不生成(默认)", "§b物理沉降叠雪", "§e允许非法"};
            String illLbl = illegalNames[Math.floorMod(state.brushIllegalMode, 3)];
            addTipBtn(lx + 81, my2, 159, 16, "非法处理: " + illLbl,
                    "笔刷施工时的非法/悬空方块处理方式：\n• 不生成（默认）：自动清理上方失去支撑的悬空积雪、草花与悬空液体\n• 物理沉降叠雪：悬空积雪落底并与下方积雪自动叠加层数，唤醒液体流动，沙砾落底（均支持撤销）\n• 允许非法：不做任何拦截或清理，适合故意做悬空造景", b -> {
                state.brushIllegalMode = (state.brushIllegalMode + 1) % 3;
                rebuildWidgetsForTab();
            });

            // Height Gradient Brush & Selection Gradient Fill
            int gy = my2 + 21;
            addTipBtn(lx, gy, 116, 16, state.brushGradientMode ? "§d笔刷渐变:开启✓" : "笔刷渐变:关闭",
                    "开启后涂刷球体/圆柱/表面/岩石笔刷时，会从底部(右侧选块器材质)到顶部(下方顶部块)自然噪点渐变！", b -> {
                state.brushGradientMode = !state.brushGradientMode; rebuildWidgetsForTab();
            });
            String topName = font.plainSubstrByWidth(ClientState.getBlockDisplayName(state.brushTopBlockId), 68);
            addTipBtn(lx + 120, gy, 120, 16, "§e顶块:" + topName,
                    "点击将「渐变顶部材质」设为右侧选块器当前选中的主方块", b -> {
                if (!state.activePattern.isEmpty()) {
                    state.brushTopBlockId = state.activePattern.get(0).blockId;
                    state.showToast("已设渐变顶部块为: " + ClientState.getBlockDisplayName(state.brushTopBlockId), false);
                }
                rebuildWidgetsForTab();
            });

            addTipBtn(lx, gy + 19, 240, 17, "§d★ 选区一键高度渐变填充 (右侧底 → 顶块)",
                    "对当前 Pos1~Pos2 选区执行自然 3D 噪点高度渐变填充：\n底部使用右侧混色板材质，随高度平滑过渡为「顶块」（例如深板岩→石头→积雪）！", b -> {
                if (!state.hasSelection) {
                    state.showToast("请先框选区域再执行高度渐变填充", true);
                    return;
                }
                CompoundTag t = new CompoundTag();
                t.putString("bottomPattern", state.buildPatternString());
                t.putString("topPattern", state.brushTopBlockId);
                SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.GRADIENT_FILL_APPLY, t));
                onClose();
            });

            // Safe 3D-Preview Water Flood & Connected-Domain BFS Drain (v3.1.1)
            int wy = gy + 41;
            addNumericStepper(lx, wy, "注水/抽水半径", state.floodRadius, 4, 64, v -> state.floodRadius = v, 4);
            addNumericStepper(lx, wy + 19, "注水最大深度", state.floodDepth, 1, 32, v -> state.floodDepth = v, 2);
            addTipBtn(lx, wy + 39, 118, 16, state.drainClearPlants ? "§a清海带/水草✓" : "保留水生植物",
                    "抽水时是否一并清除连通水域内的海带、海草与发光地衣", b -> {
                state.drainClearPlants = !state.drainClearPlants;
                rebuildWidgetsForTab();
            });
            addTipBtn(lx + 122, wy + 39, 118, 16, state.drainClearWaterlogged ? "§e解含水方块✓" : "§a保护含水方块",
                    "默认关闭（保护含水楼梯/半砖/栅栏/宝箱等装饰），开启后抽水时一并排干含水方块", b -> {
                state.drainClearWaterlogged = !state.drainClearWaterlogged;
                rebuildWidgetsForTab();
            });
            addTipBtn(lx, wy + 59, 118, 19, "§b★ 注水工具(预览)",
                    "进入 3D 实时注水预览模式：提前看清水域范围与红色漏水边界警示！\n左键确认注水（可右键撤销），Shift+滚轮调半径，不再误伤！", b -> {
                state.floodMode = 0;
                state.waterToolActive = true;
                state.toolMode = ClientState.ToolMode.BRUSH;
                state.showToast("已进入注水预览：蓝框=注水范围 红边=漏水警示 | 左键确认 / 右键撤销", false);
                onClose();
            });
            addTipBtn(lx + 122, wy + 59, 118, 19, "§e★ 连通抽水(预览)",
                    "抽取与目标相连的水域。预览最多 1,200 格，实际最多 25,000 格。\n左键确认抽水（可右键撤销），Shift+滚轮调半径", b -> {
                state.floodMode = 1;
                state.waterToolActive = true;
                state.toolMode = ClientState.ToolMode.BRUSH;
                state.showToast("已进入连通抽水预览：仅抽连通水域，保护隔壁水体 | 左键确认 / 右键撤销", false);
                onClose();
            });
            return;
        }

        // Sub-tab 0: 12 Terrain Brushes + Shatter Tool + Biome Brush (v2.2.0)
        int bt = ly + 20;
        String[] bNames = {"球体", "圆柱", "平滑", "抬升", "下凹", "侵蚀", "压平", "表面涂", "坡度涂", "岩石", "灌填", "撒点"};
        String[] bTips = {
                "【球体笔刷】在准星位置刷出实心/混色球体，最通用的地形与雕塑加料工具",
                "【圆柱笔刷】在准星位置刷出竖直圆柱体，适合快速拉出平台、塔基与桥墩",
                "【平滑笔刷】柔化周围方块高度差，消除生硬台阶（建议配合「遮罩→仅地形」防伤建筑）",
                "【抬升笔刷】将地面自然向上隆起形成山丘与缓坡",
                "【下凹笔刷】将地面自然向下压低挖出谷地、河床与坑洼",
                "【侵蚀笔刷】模拟雨水冲刷削去尖锐凸起、填平细小凹坑，做出自然风化地貌",
                "【压平笔刷】把准星周围地形快速推平到与中心齐平的高度，适合平整地基",
                "【表面涂色】只替换暴露在空气中的表层方块，适合给山体快速铺草皮、积雪或石壁",
                "【坡度涂色】只给陡峭崖壁上色（平缓草地不受影响），轻松做出草顶石壁自然山体",
                "【岩石笔刷】生成带 3D 噪点棱角的不规则自然巨石，适合做山崖与礁石",
                "【灌填笔刷】向下填充低洼空洞而不高于准星平面，适合填海、垫高路基",
                "【撒点笔刷】在表面按密度随机点缀花草、苔藓、碎石或枯木，增加自然细节"
        };
        for (int i = 0; i < bNames.length; i++) {
            final int bi = i;
            int col = i % 4, row = i / 4;
            addTipBtn(lx + col * 61, bt + row * 17, 58, 15,
                    state.brushType == bi ? "§a[" + bNames[i] + "]" : bNames[i], bTips[i], b -> {
                state.brushType = bi; rebuildWidgetsForTab();
            });
        }

        boolean isShatter = (state.brushType == ClientState.BRUSH_SHATTER);
        boolean isBiome = (state.brushType == ClientState.BRUSH_BIOME);
        boolean isWeather = (state.brushType == ClientState.BRUSH_WEATHER);
        addTipBtn(lx, bt + 53, 78, 16, isShatter ? "§c★[破碎工具]" : "§c破碎工具",
                "Axiom 风格 Voronoi 3D 裂纹碎裂工具：可在建筑/岩壁上雕刻自然裂痕或填充发光缝隙！", b -> {
            state.brushType = ClientState.BRUSH_SHATTER; rebuildWidgetsForTab();
        });
        addTipBtn(lx + 81, bt + 53, 78, 16, isBiome ? "§a★[群系笔刷]" : "§b群系笔刷",
                "直接用笔刷涂刷生物群系（支持整柱/3D球体、实时刷新草色水色、Shift+中键吸群系、完整撤销）！", b -> {
            state.brushType = ClientState.BRUSH_BIOME;
            if (state.brushRadius < 2) state.brushRadius = 8;
            rebuildWidgetsForTab();
        });
        addTipBtn(lx + 162, bt + 53, 78, 16, isWeather ? "§e★[风化做旧]" : "§e风化做旧",
                "自然做旧笔刷：内置石砖/裂砖/苔砖、深板岩、红砖、铜块逐级氧化与剥皮木退化链，保留楼梯半砖朝向！", b -> {
            state.brushType = ClientState.BRUSH_WEATHER;
            rebuildWidgetsForTab();
        });

        if (isBiome) {
            String curBiomeName = font.plainSubstrByWidth(BiomePickerScreen.getBiomeDisplayName(state.selectedBiome), 110);
            addTipBtn(lx, bt + 74, 174, 18, "§b群系: §f" + curBiomeName,
                    "打开「色卡群系选择器」：\n带草/叶/水真实色卡、天气图标、分类筛选与中文拼音搜索！", b ->
                    Minecraft.getInstance().setScreen(new BiomePickerScreen(this)));
            addTipBtn(lx + 178, bt + 74, 62, 18, "§e吸脚下",
                    "直接读取你当前站立位置的生物群系并设为目标群系", b -> {
                Minecraft mc = Minecraft.getInstance();
                if (mc.player != null) {
                    String bid = BiomePickerScreen.getBiomeIdAt(mc.player.blockPosition());
                    if (bid != null) {
                        state.selectedBiome = bid;
                        PaletteStorage.addRecentBiome(bid);
                        state.showToast("已吸取脚下群系: " + BiomePickerScreen.getBiomeDisplayName(bid), false);
                        rebuildWidgetsForTab();
                        return;
                    }
                }
                state.showToast("无法读取当前位置群系", true);
            });

            addNumericStepper(lx, bt + 97, "群系笔刷半径", Math.max(2, Math.min(32, state.brushRadius)), 2, 32,
                    v -> state.brushRadius = v, 2);

            addTipBtn(lx, bt + 120, 118, 18, state.biomeBrush3D ? "§d模式: 3D球体" : "§a模式: 整柱(默认)",
                    "切换群系修改高度范围：\n• 整柱（默认）：地底到天空一起改，室外造景草色与下雪/下雨完全统一无断层\n• 3D球体：只改球体半径高度，适合涂地下繁茂洞穴/深暗之域而不影响地表", b -> {
                state.biomeBrush3D = !state.biomeBrush3D;
                rebuildWidgetsForTab();
            });
            addTipBtn(lx + 122, bt + 120, 118, 18, state.biomeOverlayEnabled ? "§a●群系边界:开" : "§b群系边界:关",
                    "在所选半径内以 3D 发光青绿光幕与边界线实时标出不同群系的 4×4 分界，涂刷范围一目了然！", b -> {
                state.biomeOverlayEnabled = !state.biomeOverlayEnabled;
                rebuildWidgetsForTab();
            });

            var shapes=com.worldsculpt.common.BrushShape.NAMES;
            addTipBtn(lx+122,bt+143,118,18,"形状 · "+shapes[Math.floorMod(PaletteStorage.get().shape,shapes.length)],
                    "按群系网格采样笔刷形状，小半径时可能简化",b->{
                var cfg=PaletteStorage.get(); cfg.shape=(cfg.shape+1)%shapes.length;
                PaletteStorage.save(); rebuildWidgetsForTab();
            });
            addTipBtn(lx,bt+143,118,18,"边界半径 · "+PaletteStorage.get().biomeRadius+" 格",
                    "青色为侧面，金色为水平分层，显示上下各 16 格",b->{
                var cfg=PaletteStorage.get();
                cfg.biomeRadius=switch(cfg.biomeRadius) { case 32->48; case 48->64; case 64->96; default->32; };
                PaletteStorage.save(); rebuildWidgetsForTab();
            });
            addTipBtn(lx, ly + 201, 240, 20, "§a★ 启动群系笔刷 (左涂 / 右撤 / Shift+中键吸)",
                    "关闭面板后左键涂刷生物群系（支持长按连涂，实时刷草/水色），右键立刻撤销，Shift+中键吸取准星群系！", b -> {
                state.waterToolActive = false;
                state.toolMode = ClientState.ToolMode.BRUSH;
                state.showToast("已进入群系笔刷：左键涂刷 / 右键撤销 / Shift+中键吸取群系 / Shift+滚轮调半径", false);
                onClose();
            });
        } else if (isShatter) {
            ShatterUtil.Params sp = state.shatterParams;
            addTipBtn(lx, bt + 73, 76, 16, sp.shape == 0 ? "形状:球体" : "形状:立方体",
                    "切换破碎工具的作用范围外形（球体或正方体）", b -> {
                sp.shape = 1 - sp.shape; rebuildWidgetsForTab();
            });
            String[] axNames = {"轴:3D", "轴:XY面", "轴:XZ面", "轴:YZ面"};
            addTipBtn(lx + 79, bt + 73, 64, 16, axNames[sp.noiseAxis],
                    "切换裂纹噪点投影平面：3D 立体龟裂 / XY 竖直墙裂 / XZ 地面龟裂 / YZ 侧面裂纹", b -> {
                sp.noiseAxis = (sp.noiseAxis + 1) % 4; rebuildWidgetsForTab();
            });
            addTipBtn(lx + 146, bt + 73, 94, 16, sp.useSelectedBlock ? "§a填选定块✓" : "挖空气裂缝",
                    "切换裂缝内部填充：挖成空气裂口，或填入右侧选块器选中的材质（如熔岩/海晶灯/黑曜石）", b -> {
                sp.useSelectedBlock = !sp.useSelectedBlock; rebuildWidgetsForTab();
            });

            addNumericStepper(lx, bt + 92, "刷子半径", state.brushRadius, 1, 24, v -> state.brushRadius = v, 1);
            addNumericStepper(lx, bt + 111, "缩放大小(Scale)", sp.scale, 4, 64, v -> sp.scale = v, 2);
            addNumericStepper(lx, bt + 130, "裂缝宽度(Width)", sp.width, 1, 6, v -> sp.width = v, 1);

            addRenderableWidget(Button.builder(Component.literal("随机种子:" + Math.abs(sp.seed % 100000)), b -> {
                sp.seed = new Random().nextLong();
                rebuildWidgetsForTab();
            }).bounds(lx, bt + 150, 122, 16).build());
            addRenderableWidget(Button.builder(Component.literal("§e对选区应用破碎"), b -> {
                CompoundTag t = new CompoundTag();
                t.putBoolean("toSelection", true);
                t.put("shatter", sp.toTag());
                t.putString("pattern", state.buildPatternString());
                SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.SHATTER_APPLY, t));
                onClose();
            }).bounds(lx + 126, bt + 150, 114, 16).build());

            addTipBtn(lx, ly + 201, 240, 20, "§c★ 启动破碎笔刷 (左键破碎 / 右键撤销)",
                    "关闭面板后左键对准建筑/地形涂刷裂纹（支持长按），右键立刻撤销上一步！", b -> {
                state.waterToolActive = false;
                state.toolMode = ClientState.ToolMode.BRUSH;
                state.showToast("已进入破碎笔刷：左键涂刷裂纹 / 右键撤销 / Shift+滚轮调半径", false);
                onClose();
            });
        } else {
            addNumericStepper(lx, bt + 74, "笔刷半径", state.brushRadius, 1, 24, v -> state.brushRadius = v, 1);
            addNumericStepper(lx, bt + 94, "强度/深度", state.brushStrength, 1, state.brushType==11 ? 10 : 8, v -> state.brushStrength = v, 1);

            String[] masks = {"全部方块", "仅空气", "仅非空气", "仅表层", "忽略液体"};
            var prefs = PaletteStorage.get();
            String[] names = com.worldsculpt.common.BrushShape.NAMES;
            addTipBtn(lx,bt+116,117,17,"遮罩 · "+masks[state.brushMaskMode],"点击轮换遮罩条件", b -> {
                state.brushMaskMode = (state.brushMaskMode+1)%masks.length; rebuildWidgetsForTab();
            });
            if (state.brushType==10) {
                addTipBtn(lx+121,bt+116,119,17,"向下 "+prefs.floodDepth+" 格","从点击面开始，水平和向下填充，深度含起点", b -> {
                    prefs.floodDepth = prefs.floodDepth>=64 ? 4 : prefs.floodDepth*2;
                    PaletteStorage.save(); rebuildWidgetsForTab();
                });
                addTipBtn(lx,bt+136,240,17,prefs.floodLiquids?"允许替换水":"保留液体","允许填水时仍保护含水方块和熔岩", b -> {
                    prefs.floodLiquids=!prefs.floodLiquids; PaletteStorage.save(); rebuildWidgetsForTab();
                });
            } else {
                addTipBtn(lx+121,bt+116,119,17,"形状 · "+names[Math.floorMod(prefs.shape,names.length)],
                        "切换自然轮廓与几何笔头。噪声跟随世界位置，连续涂刷时纹理保持连贯。", b -> {
                    prefs.shape=(prefs.shape+1)%names.length; PaletteStorage.save(); rebuildWidgetsForTab();
                });
                if (state.brushType==7) addTipBtn(lx,bt+136,240,17,
                        new String[]{"替换表层","铺在表面 · 仅空气","铺在表面 · 可替换植被"}[Math.floorMod(prefs.overlay,3)],
                        "铺设模式保留下方承托方块，遮罩检测基底", b -> {
                    prefs.overlay=(prefs.overlay+1)%3; PaletteStorage.save(); rebuildWidgetsForTab();
                });
                if (state.brushType==11) addTipBtn(lx,bt+136,240,17,"密度 "+
                        String.format(java.util.Locale.ROOT,"%.1f%%",100*com.worldsculpt.common.BrushShape.density(state.brushStrength))+
                        "   最小间距 "+(prefs.spacing==0?"无":prefs.spacing+" 格"),"同时避开附近已有的同类画材", b -> {
                    prefs.spacing=(prefs.spacing+2)%8; PaletteStorage.save(); rebuildWidgetsForTab();
                });
            }

            String bk = SculptKeybinds.shortName(SculptKeybinds.MODE_BRUSH);
            String bBtn = (state.toolMode == ClientState.ToolMode.BRUSH && !state.waterToolActive)
                    ? "§a● 笔刷模式中（左键涂刷 / 右键撤销）"
                    : ("§a启动地形笔刷 (左刷 / 右撤)" + (bk.isEmpty() ? "" : " [" + bk + "]"));
            addTipBtn(lx, ly + 201, 240, 20, bBtn,
                    "关闭面板后左键涂刷（带实时 3D 笔刷预览，支持按住连续涂抹），右键快速撤销，Shift+滚轮实时调半径！", b -> {
                state.waterToolActive = false;
                state.toolMode = ClientState.ToolMode.BRUSH;
                state.showToast("已进入笔刷模式：左键涂刷 / 右键撤销 / Shift+滚轮调半径", false);
                onClose();
            });
        }
    }

    private void sendFloodFill(ClientState state, int mode) {
        Minecraft mc = Minecraft.getInstance();
        BlockHitResult hit = ClientState.raytraceBlock(ClientState.getToolReach());
        BlockPos pos;
        if (hit != null) {
            pos = mode == 0 ? hit.getBlockPos().relative(hit.getDirection()) : hit.getBlockPos();
        } else if (mc.player != null) {
            pos = mc.player.blockPosition();
        } else {
            return;
        }
        CompoundTag t = new CompoundTag();
        t.putLong("pos", pos.asLong());
        t.putInt("mode", mode);
        t.putInt("radius", state.floodRadius);
        SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.FLOOD_FILL_APPLY, t));
    }

    // ==================== TAB 6: 3D SYMMETRY, DISPLAY ENTITIES & PALETTES ====================

    private void buildBuilderStudioTab(int lx, int ly, ClientState state) {
        String[] subTabs = {"对称与速度", "实体工坊", "色板库"};
        int activeSub = Math.floorMod(state.lastBuildSubTab, 3);
        addSubMenuBar(2, ly, 17, lx + activeSub * 81, 78);
        for (int i = 0; i < 3; i++) {
            final int si = i;
            addRenderableWidget(Button.builder(Component.literal(state.lastBuildSubTab == si ? "§b[" + subTabs[i] + "]" : subTabs[i]), b -> {
                state.lastBuildSubTab = si;
                state.displayEditMode = (si == 1);
                listScrollRow = 0;
                rebuildWidgetsForTab();
            }).bounds(lx + i * 81, ly, 78, 17).build());
        }

        if (state.lastBuildSubTab == 0) {
            int sy = ly + 22;
            addTipBtn(lx, sy, 82, 17, state.caps.symmetryEnabled ? "§a对称:开启" : "对称:关闭",
                    "开启或关闭 3D 镜像/旋转对称建造", b -> {
                state.caps.symmetryEnabled = !state.caps.symmetryEnabled;
                state.pushCapabilitiesToServer(state.caps.symmetryEnabled ? "开启对称建造" : "关闭对称建造");
                rebuildWidgetsForTab();
            });

            String axisK = SculptKeybinds.shortName(SculptKeybinds.SET_SYMMETRY_AXIS);
            String axisLbl = "设轴" + (axisK.isEmpty() ? "(准星)" : "[" + axisK + "]");
            addTipBtn(lx + 84, sy, 76, 17, "§e" + axisLbl,
                    "将对称轴心设为当前准星指着的方块（没指到方块则设为脚下）", b -> {
                BlockHitResult hit = ClientState.raytraceBlock(ClientState.getToolReach());
                Minecraft mc = Minecraft.getInstance();
                state.caps.symmetryOrigin = hit != null ? hit.getBlockPos() : (mc.player != null ? mc.player.blockPosition() : BlockPos.ZERO);
                state.caps.symmetryEnabled = true;
                state.pushCapabilitiesToServer("对称轴已设为: " + state.caps.symmetryOrigin.toShortString());
                rebuildWidgetsForTab();
            });
            addTipBtn(lx + 162, sy, 78, 17, state.caps.symmetryHalfOffset ? "§e轴:方块接缝" : "§b轴:方块中心",
                    "切换奇数/偶数宽建筑对称轴心：\n• 方块中心（0.5）：适合 3/5/7 格奇数宽建筑\n• 方块接缝（0.0）：适合 2/4/6 格偶数宽大门、双柱与偶数旋转塔！", b -> {
                state.caps.symmetryHalfOffset = !state.caps.symmetryHalfOffset;
                state.pushCapabilitiesToServer(state.caps.symmetryHalfOffset ? "对称轴心：方块接缝（偶数宽建筑）" : "对称轴心：方块中心（奇数宽建筑）");
                rebuildWidgetsForTab();
            });

            addSubMenuBar(3, sy + 20, 36, 0, 0);
            String[] symModes = {"X镜像", "Z镜像", "XZ四象限", "Y镜像", "3D旋转轴", "线性阵列"};
            for (int i = 0; i < 6; i++) {
                final int sm = i;
                addRenderableWidget(Button.builder(Component.literal(state.caps.symmetryMode == sm ? "§e" + symModes[i] : symModes[i]), b -> {
                    state.caps.symmetryMode = sm;
                    state.pushCapabilitiesToServer("对称模式: " + symModes[sm]);
                    rebuildWidgetsForTab();
                }).bounds(lx + (i % 3) * 81, sy + 20 + (i / 3) * 19, 78, 17).build());
            }

            int cfgY = sy + 62;
            if (state.caps.symmetryMode == 4) {
                // 3D Arbitrary-Axis N-Fold Rotational Symmetry!
                String[] axPresets = {"Y竖", "X横", "Z横", "45°斜", "自定"};
                for (int i = 0; i < 5; i++) {
                    final int ap = i;
                    addRenderableWidget(Button.builder(Component.literal(state.caps.rotSymAxisPreset == ap ? "§b" + axPresets[i] : axPresets[i]), b -> {
                        state.caps.rotSymAxisPreset = ap;
                        state.pushCapabilitiesToServer("旋转轴: " + axPresets[ap]);
                        rebuildWidgetsForTab();
                    }).bounds(lx + i * 48, cfgY, 46, 16).build());
                }
                int row2 = cfgY + 20;
                addRenderableWidget(Button.builder(Component.literal("§7份数"), b -> {}).bounds(lx, row2, 28, 16).build()).active = false;
                addCompactNumberBox(lx + 30, row2, 28, 16, state.caps.rotSymCount, 2, 16, v -> {
                    state.caps.rotSymCount = v;
                    state.pushCapabilitiesToServer("");
                });
                if (state.caps.rotSymAxisPreset == 4) {
                    addRenderableWidget(Button.builder(Component.literal("§7仰°"), b -> {}).bounds(lx + 62, row2, 24, 16).build()).active = false;
                    addCompactNumberBox(lx + 87, row2, 34, 16, Math.round(state.caps.rotSymPitch), -90, 90, v -> {
                        state.caps.rotSymPitch = v;
                        state.pushCapabilitiesToServer("");
                    });
                    addRenderableWidget(Button.builder(Component.literal("§7偏°"), b -> {}).bounds(lx + 125, row2, 24, 16).build()).active = false;
                    addCompactNumberBox(lx + 150, row2, 38, 16, Math.round(state.caps.rotSymYaw), -180, 180, v -> {
                        state.caps.rotSymYaw = v;
                        state.pushCapabilitiesToServer("");
                    });
                } else {
                    addRenderableWidget(Button.builder(Component.literal("§7点「自定」可输入任意倾角"), b -> {
                        state.caps.rotSymAxisPreset = 4;
                        state.pushCapabilitiesToServer("");
                        rebuildWidgetsForTab();
                    }).bounds(lx + 64, row2, 176, 16).build());
                }
            } else if (state.caps.symmetryMode == 5) {
                // Linear Array with direct numeric inputs for Count & X/Y/Z step!
                addNumericStepper(lx, cfgY, "阵列份数", state.caps.arrayCount, 2, 24,
                        v -> { state.caps.arrayCount = v; state.pushCapabilitiesToServer(""); }, 1);
                int row2 = cfgY + 20;
                addRenderableWidget(Button.builder(Component.literal("§7间隔"), b -> {}).bounds(lx, row2, 30, 16).build()).active = false;
                addRenderableWidget(Button.builder(Component.literal("§cX"), b -> {}).bounds(lx + 34, row2, 16, 16).build()).active = false;
                addCompactNumberBox(lx + 51, row2, 36, 16, state.caps.arrayStepX, -32, 32, v -> { state.caps.arrayStepX = v; state.pushCapabilitiesToServer(""); });
                addRenderableWidget(Button.builder(Component.literal("§aY"), b -> {}).bounds(lx + 92, row2, 16, 16).build()).active = false;
                addCompactNumberBox(lx + 109, row2, 36, 16, state.caps.arrayStepY, -32, 32, v -> { state.caps.arrayStepY = v; state.pushCapabilitiesToServer(""); });
                addRenderableWidget(Button.builder(Component.literal("§bZ"), b -> {}).bounds(lx + 150, row2, 16, 16).build()).active = false;
                addCompactNumberBox(lx + 167, row2, 36, 16, state.caps.arrayStepZ, -32, 32, v -> { state.caps.arrayStepZ = v; state.pushCapabilitiesToServer(""); });
            } else {
                addNumericStepper(lx, cfgY + 6, "远距触及(格)", state.caps.reachDistance, 8, 256,
                        v -> { state.caps.reachDistance = v; state.pushCapabilitiesToServer(""); }, 8);
            }

            int fy = ly + 128;
            addNumericStepper(lx, fy, "飞行速度%", Math.round(state.caps.flightSpeedMult * 100), 50, 400,
                    v -> { state.caps.flightSpeedMult = v / 100.0f; state.pushCapabilitiesToServer("飞行速度: " + v + "%"); }, 25);

            String ak = SculptKeybinds.shortName(SculptKeybinds.EDIT_ATTRIBUTES);
            addTipBtn(lx, fy + 24, 118, 17, state.caps.bulldozerSameBlockOnly ? "§a推土:仅拆同材✓" : "推土:拆全部",
                    "开启后按住推土机连拆时，只破坏与第一下敲到同种类的方块，同材质的建筑也会受影响", b -> {
                state.caps.bulldozerSameBlockOnly = !state.caps.bulldozerSameBlockOnly;
                state.pushCapabilitiesToServer(state.caps.bulldozerSameBlockOnly ? "推土机过滤：仅拆同材质" : "推土机过滤：拆除全部");
                rebuildWidgetsForTab();
            });
            addRenderableWidget(Button.builder(Component.literal("§b编辑方块属性" + (ak.isEmpty() ? "" : "[" + ak + "]")), b -> {
                BlockHitResult hit = ClientState.raytraceBlock(ClientState.getToolReach());
                if (hit != null || state.hasSelection) {
                    Minecraft.getInstance().setScreen(new BlockAttributeScreen(hit != null ? hit.getBlockPos() : null, hit == null && state.hasSelection));
                } else {
                    state.showToast("请先对准方块或框选区域", true);
                }
            }).bounds(lx + 122, fy + 24, 118, 17).build());

            // Clean 1-row Quick-Build & 3D Ruler bar (v3.3.0: Line / Plane / Builder's Wand / 3D Ruler)
            int qy = fy + 48;
            section(lx, qy, "快捷建造与 3D 测距（创造/生存通用）");
            int qby = qy + 14;
            addTipBtn(lx, qby, 46, 17, state.quickBuildMode == ClientState.QUICK_LINE ? "§a[拉线]" : "拉线",
                    "右键定起点，再右键沿直线铺设。左键取消。\n生存使用主手方块并扣料，范围 64 格。仅创造可撤销。", b -> {
                state.quickBuildMode = state.quickBuildMode == ClientState.QUICK_LINE ? ClientState.QUICK_NONE : ClientState.QUICK_LINE;
                state.ruler.clear();
                state.quickBuildStart = null;
                if (state.quickBuildMode != ClientState.QUICK_NONE) { state.toolMode = ClientState.ToolMode.NORMAL; onClose(); }
                else rebuildWidgetsForTab();
            });
            addTipBtn(lx + 48, qby, 46, 17, state.quickBuildMode == ClientState.QUICK_PLANE ? "§a[铺面]" : "铺面",
                    "快捷铺面：右键定对角起点→看 3D 预览→再右键一键铺墙/铺地板，最短轴固定在起点（生存扣料，创造可撤销）", b -> {
                state.quickBuildMode = state.quickBuildMode == ClientState.QUICK_PLANE ? ClientState.QUICK_NONE : ClientState.QUICK_PLANE;
                state.ruler.clear();
                state.quickBuildStart = null;
                if (state.quickBuildMode != ClientState.QUICK_NONE) { state.toolMode = ClientState.ToolMode.NORMAL; onClose(); }
                else rebuildWidgetsForTab();
            });
            addTipBtn(lx + 96, qby, 46, 17, state.quickBuildMode == ClientState.QUICK_EXTEND_WAND ? "§a[延展]" : "延展",
                    "右键沿准星所在面向外扩一层，最多 256 格。仅处理连通的同材质面。生存扣料，创造可撤销。", b -> {
                state.quickBuildMode = state.quickBuildMode == ClientState.QUICK_EXTEND_WAND ? ClientState.QUICK_NONE : ClientState.QUICK_EXTEND_WAND;
                state.ruler.clear();
                state.quickBuildStart = null;
                if (state.quickBuildMode != ClientState.QUICK_NONE) { state.toolMode = ClientState.ToolMode.NORMAL; onClose(); }
                else rebuildWidgetsForTab();
            });
            addTipBtn(lx + 144, qby, 46, 17, state.measuring() ? "§b[测距]" : "测距",
                    "右键依次固定起点和终点，左键退一步。固定后 Shift+右键转为长方体选区（创造或 OP）。", b -> {
                if (state.measuring()) {
                    state.stopQuickTool();
                    rebuildWidgetsForTab();
                } else {
                    state.stopQuickTool();
                    state.quickBuildMode = ClientState.QUICK_RULER;
                    state.toolMode = ClientState.ToolMode.NORMAL;
                    onClose();
                }
            });
            addTipBtn(lx + 192, qby, 48, 17, state.quickBuildUsePalette ? "§d混色池" : "§f主手材",
                    "切换创造快捷拉线/铺面/延展使用的材质来源：主手方块（保留朝向）或右侧混色池随机混排（生存固定用主手）", b -> {
                state.quickBuildUsePalette = !state.quickBuildUsePalette;
                rebuildWidgetsForTab();
            });

        } else if (state.lastBuildSubTab == 1) {
            // Display Entity Studio v3.3.0: Clean 4-tab bar (创建 | 变换 | 螺旋 | 模板) + Explicit Edit Mode Toggle
            int l3y = ly + 20;
            int tabHighlightX = switch (state.displaySubMode) {
                case 2 -> lx + 40;
                case 3 -> lx + 80;
                case 1 -> lx + 120;
                default -> lx;
            };
            addSubMenuBar(4, l3y, 15, tabHighlightX, 38);
            addTipBtn(lx, l3y, 38, 15, state.displaySubMode == 0 ? "§e创建" : "创建",
                    "创建方块/物品/彩色发光文字实体", b -> {
                state.displaySubMode = 0; rebuildWidgetsForTab();
            });
            addTipBtn(lx + 40, l3y, 38, 15, state.displaySubMode == 2 ? "§e变换" : "变换",
                    "移动、可调缩放步长、旋转、对齐/等距、常亮/去影、碰撞箱与存/套变换", b -> {
                state.displaySubMode = 2; rebuildWidgetsForTab();
            });
            addTipBtn(lx + 80, l3y, 38, 15, state.displaySubMode == 3 ? "§b螺旋" : "螺旋",
                    "展示实体螺旋上升几何阵列：支持任意多圈角度、步升、扭转自选、3D 预览与生成后自动编组！", b -> {
                state.displaySubMode = 3; rebuildWidgetsForTab();
            });
            addTipBtn(lx + 120, l3y, 38, 15, state.displaySubMode == 1 ? "§e模板" : "模板",
                    "等距直线阵列与 .wsent 复合装饰实体模板库", b -> {
                state.displaySubMode = 1;
                CompoundTag lt = new CompoundTag(); lt.putString("op", "list");
                SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.ENTITY_TEMPLATE_OP, lt));
                rebuildWidgetsForTab();
            });
            addTipBtn(lx + 162, l3y, 78, 15, state.displayEditMode ? "§a编辑：开" : "§7编辑：关",
                    "显式控制「实体编辑模式」：\n开启后准星瞄准展示实体才显示绿框与快捷提示；关闭后恢复日常纯净视野！", b -> {
                state.displayEditMode = !state.displayEditMode;
                if (!state.displayEditMode) {
                    state.clearSelectedDisplays();
                    state.clearDisplayPreview();
                    state.displaySpiralPreviewActive = false;
                    state.showToast("已退出实体编辑模式（日常视角不再显示展示实体绿框）", false);
                } else {
                    state.showToast("已开启实体编辑模式（准星瞄准展示实体将显示绿框与快捷操作）", false);
                }
                rebuildWidgetsForTab();
            });

            if (state.displaySubMode == 1) {
                int ay = ly + 42;
                // Section A: Linear Array along look direction
                addNumericStepper(lx, ay, "等距排列份数", dispArrCopies, 1, 32, v -> dispArrCopies = v, 1);
                addTipBtn(lx, ay + 20, 48, 16, "§7间距(格)", "相邻副本之间的距离（0.25 ~ 16 格）", b -> {}).active = false;
                EditBox arrStepBox = new EditBox(font, lx + 50, ay + 20, 48, 16, Component.literal("间距"));
                arrStepBox.setValue(String.format(Locale.ROOT, "%.2f", dispArrDx).replaceAll("0+$", "").replaceAll("\\.$", ""));
                arrStepBox.setMaxLength(5);
                arrStepBox.setFilter(s -> s.isEmpty() || s.matches("\\d*\\.?\\d*"));
                arrStepBox.setResponder(s -> {
                    if (s.isEmpty() || s.equals(".")) return;
                    try {
                        double v = Double.parseDouble(s);
                        if (v >= 0.25 && v <= 16.0) dispArrDx = v;
                    } catch (NumberFormatException ignored) {}
                });
                registerEditBox(arrStepBox);
                addTipBtn(lx + 102, ay + 20, 138, 16, "§a沿视角等距排列选中实体",
                        "把当前选中的展示实体（及联动碰撞箱）沿你面向的方向等距复制排开，做路灯/栏杆/雕像阵超快！", b -> {
                    if (!state.hasSelectedDisplays()) {
                        state.showToast("请先选中至少 1 个展示实体再等距排列", true);
                        return;
                    }
                    CompoundTag t = new CompoundTag();
                    t.putString("op", "modify");
                    t.putIntArray("entityIds", state.getSelectedDisplayIdArray());
                    t.putString("sub", "linear_array");
                    t.putInt("copies", dispArrCopies);
                    t.putDouble("step", dispArrDx);
                    SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.DISPLAY_ENTITY_OP, t));
                });

                // Section B: .wsent Display Entity Group Template Library
                int ty = ay + 45;
                EditBox tplBox = new EditBox(font, lx, ty, 132, 16, Component.literal("模板名"));
                tplBox.setValue(entTemplateNameInput);
                setClippedHint(tplBox, "输入 .wsent 实体模板名");
                tplBox.setResponder(s -> entTemplateNameInput = s);
                registerEditBox(tplBox);
                addTipBtn(lx + 135, ty, 66, 16, "§a保存选中",
                        "将当前选中的 1 个或多个组合展示实体永久保存为 .wsent 模板文件！", b -> {
                    if (!state.hasSelectedDisplays()) {
                        state.showToast("请先选中展示实体再保存为模板", true);
                        return;
                    }
                    if (entTemplateNameInput.trim().isEmpty()) {
                        state.showToast("请先输入模板名称", true);
                        return;
                    }
                    CompoundTag t = new CompoundTag();
                    t.putString("op", "save");
                    t.putString("name", entTemplateNameInput.trim());
                    t.putIntArray("ids", state.getSelectedDisplayIdArray());
                    SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.ENTITY_TEMPLATE_OP, t));
                    entTemplateNameInput = "";
                    rebuildWidgetsForTab();
                });
                addTipBtn(lx + 203, ty, 37, 16, "刷新", "重新读取服务端 .wsent 模板列表", b -> {
                    CompoundTag lt = new CompoundTag(); lt.putString("op", "list");
                    SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.ENTITY_TEMPLATE_OP, lt));
                });

                int maxVis = 5;
                int maxScr = Math.max(0, state.entityTemplates.size() - maxVis);
                listScrollRow = Math.max(0, Math.min(maxScr, listScrollRow));
                for (int i = 0; i < maxVis; i++) {
                    int idx = listScrollRow + i;
                    if (idx >= state.entityTemplates.size()) break;
                    String tName = state.entityTemplates.get(idx);
                    int ry = ty + 21 + i * 19;
                    addTipBtn(lx, ry, 162, 17, "§b" + font.plainSubstrByWidth(tName, 148),
                            "点击直接在准星前方粘贴模板「" + tName + "」（自动选中且支持撤销）", b -> {
                        Minecraft mc = Minecraft.getInstance();
                        BlockHitResult hit = ClientState.raytraceBlock(ClientState.getToolReach());
                        net.minecraft.world.phys.Vec3 pos = hit != null
                                ? net.minecraft.world.phys.Vec3.atBottomCenterOf(hit.getBlockPos().relative(hit.getDirection()))
                                : (mc.player != null ? mc.player.getEyePosition(1.0f).add(mc.player.getViewVector(1.0f).scale(4.0)) : net.minecraft.world.phys.Vec3.ZERO);
                        CompoundTag t = new CompoundTag();
                        t.putString("op", "spawn");
                        t.putString("name", tName);
                        t.putDouble("x", pos.x);
                        t.putDouble("y", pos.y);
                        t.putDouble("z", pos.z);
                        t.putFloat("yaw", mc.player != null ? mc.player.getYRot() : 0f);
                        t.putFloat("scale", 1.0f);
                        SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.ENTITY_TEMPLATE_OP, t));
                        onClose();
                    });
                    addTipBtn(lx + 165, ry, 40, 17, "§a生成", "在准星位置生成该实体模板", b -> {
                        Minecraft mc = Minecraft.getInstance();
                        BlockHitResult hit = ClientState.raytraceBlock(ClientState.getToolReach());
                        net.minecraft.world.phys.Vec3 pos = hit != null
                                ? net.minecraft.world.phys.Vec3.atBottomCenterOf(hit.getBlockPos().relative(hit.getDirection()))
                                : (mc.player != null ? mc.player.getEyePosition(1.0f).add(mc.player.getViewVector(1.0f).scale(4.0)) : net.minecraft.world.phys.Vec3.ZERO);
                        CompoundTag t = new CompoundTag();
                        t.putString("op", "spawn");
                        t.putString("name", tName);
                        t.putDouble("x", pos.x); t.putDouble("y", pos.y); t.putDouble("z", pos.z);
                        t.putFloat("yaw", mc.player != null ? mc.player.getYRot() : 0f);
                        t.putFloat("scale", 1.0f);
                        SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.ENTITY_TEMPLATE_OP, t));
                        onClose();
                    });
                    addTipBtn(lx + 208, ry, 32, 17, "§c删", "删除服务端该 .wsent 模板文件", b -> {
                        CompoundTag t = new CompoundTag();
                        t.putString("op", "delete");
                        t.putString("name", tName);
                        SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.ENTITY_TEMPLATE_OP, t));
                    });
                }
                return;
            }

            // Display sub-modes: 0=Creation & Text, 2=Transform & Collision, 3=Spiral Array
            int dy = ly + 39;
            if (state.displaySubMode == 0) {
                buildCreation(lx, dy, state);
                return;
            }
            if (state.displaySubMode == 3) {
                buildDisplaySpiralTab(lx, dy, state);
                return;
            }

            // v4.0.0 Minimalist Uniform Grid (Plan A): Default-collapsed Manual Collision Box foldout
            if (state.displayManualBoxExpanded) {
                addTipBtn(lx, dy, 240, 16, "§b▾ 返回变换与碰撞面板",
                        "折叠手动碰撞箱编辑器，返回展示实体变换面板", b -> {
                    state.displayManualBoxExpanded = false;
                    rebuildWidgetsForTab();
                });
                section(lx, dy + 22, "手动局部碰撞箱（单位 1/16 格，-16 ~ 16）");
                buildBoxEditor(lx, dy + 38, state);
                return;
            }

            // Strictly uniform 240px grid: 4-col = {59, 58, 58, 59} (gap 2px); 6-col = {39, 38, 38, 38, 38, 39} (gap 2px)
            int c4_0 = lx, c4_1 = lx + 61, c4_2 = lx + 121, c4_3 = lx + 181;
            int c6_0 = lx, c6_1 = lx + 41, c6_2 = lx + 81, c6_3 = lx + 121, c6_4 = lx + 161, c6_5 = lx + 201;

            // Row 1 (dy + 0, 4-col): Swap Block / Swap Item / Enable Collision / Clear Collision
            int r1 = dy;
            addTipBtn(c4_0, r1, 59, 15, "§b换方块", "原位把选中实体换成右侧方块（位置/缩放/旋转完全不变）", b -> {
                if (!state.hasSelectedDisplays()) { state.showToast("请先选中展示实体", true); return; }
                CompoundTag t = new CompoundTag();
                t.putString("op", "modify");
                t.putIntArray("entityIds", state.getSelectedDisplayIdArray());
                t.putString("sub", "set_block");
                t.putString("block", state.activePattern.isEmpty() ? "minecraft:stone_bricks" : state.activePattern.get(0).blockId);
                SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.DISPLAY_ENTITY_OP, t));
            });
            addTipBtn(c4_1, r1, 58, 15, "§b换物品", "原位把选中实体换成主手持物品（位置/缩放/旋转完全不变）", b -> {
                if (!state.hasSelectedDisplays()) { state.showToast("请先选中展示实体", true); return; }
                CompoundTag t = new CompoundTag();
                t.putString("op", "modify");
                t.putIntArray("entityIds", state.getSelectedDisplayIdArray());
                t.putString("sub", "set_item");
                com.worldsculpt.client.ItemContours.attach(t, Minecraft.getInstance().player.getMainHandItem());
                SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.DISPLAY_ENTITY_OP, t));
            });
            addTipBtn(c4_2, r1, 58, 15, "§a开碰撞", "启用移动、潜行与踏步碰撞，淡青线框显示实际范围", b -> enableCollision(state));
            addTipBtn(c4_3, r1, 59, 15, "清碰撞", "关闭选中实体的碰撞并同步所有玩家", b -> {
                if (!state.hasSelectedDisplays()) { state.showToast("请先选中展示实体", true); return; }
                CompoundTag t = new CompoundTag();
                t.putString("op", "modify");
                t.putIntArray("entityIds", state.getSelectedDisplayIdArray());
                t.putString("sub", "set_collision");
                t.putBoolean("enable", false);
                SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.DISPLAY_ENTITY_OP, t));
            });

            // Row 2 (dy + 17, 4-col): Move Step Input / Orbit Mode / Pivot Mode / Scale Step
            int r2 = dy + 17;
            EditBox stepBox = new EditBox(font, c4_0, r2, 59, 15, Component.literal("步长"));
            stepBox.setValue(String.format(Locale.ROOT, "%.2f", state.displayMoveStep).replaceAll("0+$", "").replaceAll("\\.$", ""));
            stepBox.setMaxLength(5);
            stepBox.setFilter(s -> s.isEmpty() || s.matches("\\d*\\.?\\d*"));
            stepBox.setResponder(s -> {
                if (s.isEmpty() || s.equals(".")) return;
                try {
                    double v = Double.parseDouble(s);
                    if (v >= 0.01 && v <= 16.0) state.displayMoveStep = v;
                } catch (NumberFormatException ignored) {}
            });
            stepBox.setTooltip(net.minecraft.client.gui.components.Tooltip.create(Component.literal("移动步长 (0.01 ~ 16 格)，影响下方方向按钮和 Shift + 滚轮")));
            registerEditBox(stepBox);
            addTipBtn(c4_1, r2, 58, 15, state.displayOrbitRotate ? "§e转:公转" : "转:自转",
                    "公转围绕选定中心点旋转整个组合；自转仅原地旋转各自朝向", b -> {
                state.displayOrbitRotate = !state.displayOrbitRotate;
                rebuildWidgetsForTab();
            });
            addTipBtn(c4_2, r2, 58, 15, new String[]{"组中心", "主实体", "准星心"}[state.pivot],
                    "点击轮换公转/螺旋中心（组中心 / 主实体 / 准星方块中心）", b -> {
                state.pivot = (state.pivot + 1) % 3;
                if (state.pivot == 2) {
                    var hit = ClientState.raytraceBlock(ClientState.getToolReach());
                    if (hit == null) state.pivot = 0; else state.customPivot = hit.getBlockPos();
                }
                state.displayOrbitRotate = true;
                rebuildWidgetsForTab();
            });
            float scStep = state.displayScaleStep;
            String scStr = formatStep(scStep);
            addTipBtn(c4_3, r2, 59, 15, "§b缩:" + scStr,
                    "点击轮换缩放步长（0.05 / 0.1 / 0.2 / 0.5 / 1.0），与游戏内 Alt + 滚轮实时同步！", b -> {
                if (state.displayScaleStep < 0.08f) state.displayScaleStep = 0.1f;
                else if (state.displayScaleStep < 0.15f) state.displayScaleStep = 0.2f;
                else if (state.displayScaleStep < 0.35f) state.displayScaleStep = 0.5f;
                else if (state.displayScaleStep < 0.75f) state.displayScaleStep = 1.0f;
                else state.displayScaleStep = 0.05f;
                rebuildWidgetsForTab();
            });

            // Row 3 (dy + 34, 6-col): Batch XYZ Move
            int r3 = dy + 34;
            addTipBtn(c6_0, r3, 39, 15, "X-", "沿 X- 方向移动一个步长（游戏内 Shift+滚轮按视线移动）", b -> sendDispMove(-state.displayMoveStep, 0, 0));
            addTipBtn(c6_1, r3, 38, 15, "X+", "沿 X+ 方向移动一个步长", b -> sendDispMove(state.displayMoveStep, 0, 0));
            addTipBtn(c6_2, r3, 38, 15, "Y-", "沿 Y- 方向移动一个步长", b -> sendDispMove(0, -state.displayMoveStep, 0));
            addTipBtn(c6_3, r3, 38, 15, "Y+", "沿 Y+ 方向移动一个步长", b -> sendDispMove(0, state.displayMoveStep, 0));
            addTipBtn(c6_4, r3, 38, 15, "Z-", "沿 Z- 方向移动一个步长", b -> sendDispMove(0, 0, -state.displayMoveStep));
            addTipBtn(c6_5, r3, 39, 15, "Z+", "沿 Z+ 方向移动一个步长", b -> sendDispMove(0, 0, state.displayMoveStep));

            // Row 4 (dy + 51, 4-col): Batch Scale
            int r4 = dy + 51;
            addTipBtn(c4_0, r4, 59, 15, "缩-" + scStr, "三轴等比缩小 " + scStr + "（游戏内可直接 Alt + 滚轮缩放）", b -> sendDispScale(-scStep, -scStep, -scStep));
            addTipBtn(c4_1, r4, 58, 15, "放+" + scStr, "三轴等比放大 " + scStr + "（游戏内可直接 Alt + 滚轮缩放）", b -> sendDispScale(scStep, scStep, scStep));
            addTipBtn(c4_2, r4, 58, 15, "拉高Y+", "仅增加竖向 Y 缩放 +" + scStr, b -> sendDispScale(0f, scStep, 0f));
            addTipBtn(c4_3, r4, 59, 15, "压扁Y-", "仅减少竖向 Y 缩放 -" + scStr, b -> sendDispScale(0f, -scStep, 0f));

            // Row 5 (dy + 68, 6-col): Batch Rotation & Mirror
            int r5 = dy + 68;
            addTipBtn(c6_0, r5, 39, 15, "角:" + (int) state.displayRotStep + "°",
                    "点击轮换旋转角度步长（15° / 45° / 90°）", b -> {
                state.displayRotStep = (state.displayRotStep == 15f) ? 45f : (state.displayRotStep == 45f ? 90f : 15f);
                rebuildWidgetsForTab();
            });
            int[] rotXs = {c6_1, c6_2, c6_3};
            for (int i = 0; i < 3; i++) {
                int axis = i;
                addTipBtn(rotXs[i], r5, 38, 15, "转" + "XYZ".charAt(i),
                        "点击按设定角度旋转，按住 Shift 反向旋转", b -> {
                    float a = Screen.hasShiftDown() ? -state.displayRotStep : state.displayRotStep;
                    sendDispRot(axis == 0 ? a : 0, axis == 1 ? a : 0, axis == 2 ? a : 0);
                });
            }
            addTipBtn(c6_4, r5, 38, 15, "镜X", "沿 X 轴镜像选中实体（快捷键 Shift+左）", b -> sendDispSimple("mirror_x"));
            addTipBtn(c6_5, r5, 39, 15, "镜Z", "沿 Z 轴镜像选中实体（快捷键 Shift+右）", b -> sendDispSimple("mirror_z"));

            // Row 6 (dy + 85, 4-col): Snap / Reset / Cut-Move / Batch Delete
            int r6 = dy + 85;
            addTipBtn(c4_0, r6, 59, 15, "对齐格网", "将每个实体的坐标吸附到最近的 1/4 格，保留旋转与缩放，可撤销", b -> sendDispSimple("snap"));
            addTipBtn(c4_1, r6, 58, 15, "重置变换", "恢复默认大小与旋转，保留实体位置", b -> sendDispSimple("reset_transform"));
            addTipBtn(c4_2, r6, 58, 15, "§e剪切移动", "进入移动预览：右键落位后自动关闭框（复制模式 Shift+右键连贴）", b -> {
                if (!state.hasSelectedDisplays()) { state.showToast("请先选中展示实体再剪切移动", true); return; }
                CompoundTag t = new CompoundTag();
                t.putString("op", "cut");
                t.putIntArray("entityIds", state.getSelectedDisplayIdArray());
                SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.DISPLAY_ENTITY_OP, t));
                onClose();
            });
            addTipBtn(c4_3, r6, 59, 15, "§c批量删除", "删除全部已选中的展示实体与碰撞箱（支持一键撤销）", b -> {
                if (!state.hasSelectedDisplays()) { state.showToast("请先选中展示实体", true); return; }
                sendDispSimple("delete");
                state.clearSelectedDisplays();
                rebuildWidgetsForTab();
            });

            // Row 7 (dy + 102, 6-col): Group / Ungroup / Duplicate / Interactive / Bright / No-Shadow
            int r7 = dy + 102;
            addTipBtn(c6_0, r7, 39, 15, "编组", "以后点击任意成员即可一键选中整组", b -> sendDispSimple("group"));
            addTipBtn(c6_1, r7, 38, 15, "解组", "解除所选组的联动关系", b -> sendDispSimple("ungroup"));
            addTipBtn(c6_2, r7, 38, 15, "复制", "在 +1X 方向复制一份并自动选中", b -> sendDispSimple("duplicate"));
            addTipBtn(c6_3, r7, 38, 15, "交互", "门/活板门/栅栏门/拉杆/红石灯/营火：退出编辑后可右键互动开关", b -> sendDispSimple("use_toggle"));
            addTipBtn(c6_4, r7, 38, 15, "§e常亮", "一键切换满亮度（15/15），彻底消除嵌入墙体时的发黑问题", b -> sendDispSimple("toggle_bright"));
            addTipBtn(c6_5, r7, 39, 15, "去影", "一键切换是否关闭展示实体脚底的地面圆形黑影", b -> sendDispSimple("toggle_shadow"));

            // Row 8 (dy + 119, 6-col): Align X/Y/Z / Distribute / Save Transform / Apply Transform
            int r8 = dy + 119;
            addTipBtn(c6_0, r8, 39, 15, "齐X", "将所有选中展示实体的 X 坐标对齐到首个主实体（可撤销）", b -> sendDispAlign(0));
            addTipBtn(c6_1, r8, 38, 15, "齐Y", "将所有选中展示实体的 Y 坐标对齐到首个主实体（可撤销）", b -> sendDispAlign(1));
            addTipBtn(c6_2, r8, 38, 15, "齐Z", "将所有选中展示实体的 Z 坐标对齐到首个主实体（可撤销）", b -> sendDispAlign(2));
            addTipBtn(c6_3, r8, 38, 15, "§b等距", "选中 3 个及以上展示实体时，在首尾之间沿主轴均匀等距排开！", b -> sendDispSimple("distribute"));
            addTipBtn(c6_4, r8, 38, 15, "§b存变换", "记录首个选中展示实体的缩放比例与三维旋转角度", b -> {
                copyPrimaryDisplayTransform(state);
                rebuildWidgetsForTab();
            });
            addTipBtn(c6_5, r8, 39, 15, state.hasCopiedDisplayTransform ? "§a套变换" : "§7套变换",
                    "将已保存的缩放与旋转一键套用到所有当前选中的展示实体（保留坐标）", b -> {
                applyCopiedDisplayTransform(state);
            });

            // Row 9 (dy + 138, full-width 240px): Collapsible Manual Collision Box trigger
            addTipBtn(lx, dy + 138, 240, 15, "§7▸ 手动碰撞箱设置（点击展开）",
                    "展开自定义局部 1/16 格碰撞箱微调面板", b -> {
                state.displayManualBoxExpanded = true;
                rebuildWidgetsForTab();
            });
        } else {
            // Palette Library
            EditBox palBox = new EditBox(font, lx, ly + 25, 154, 16, Component.literal("色板名"));
            palBox.setValue(auxInputText);
            setClippedHint(palBox, "输入名称保存混色板");
            palBox.setResponder(s -> auxInputText = s);
            registerEditBox(palBox);
            addRenderableWidget(Button.builder(Component.literal("§a保存色板"), b -> {
                PaletteStorage.addPalette(auxInputText, state.activePattern);
                auxInputText = "";
                rebuildWidgetsForTab();
            }).bounds(lx + 158, ly + 24, 82, 18).build());

            List<PaletteStorage.SavedPalette> pals = PaletteStorage.get().savedPalettes;
            int maxVis = 6;
            int maxScr = Math.max(0, pals.size() - maxVis);
            listScrollRow = Math.max(0, Math.min(maxScr, listScrollRow));
            for (int i = 0; i < maxVis; i++) {
                int idx = listScrollRow + i;
                if (idx >= pals.size()) break;
                PaletteStorage.SavedPalette sp = pals.get(idx);
                int ry = ly + 49 + i * 24;
                addRenderableWidget(Button.builder(Component.literal("§b" + sp.name + " §7(" + sp.entries.size() + "种)"), b -> {
                    state.applySavedPalette(sp);
                    state.showToast("已载入色板: " + sp.name, false);
                    rebuildWidgetsForTab();
                }).bounds(lx, ry, 196, 20).build());
                addRenderableWidget(Button.builder(Component.literal("§c删"), b -> {
                    PaletteStorage.removePalette(idx);
                    rebuildWidgetsForTab();
                }).bounds(lx + 200, ry, 40, 20).build());
            }
        }
    }

    private DraftInput draftInput;

    private final class DraftInput extends EditBox {
        int anchor;
        DraftInput(int x, int y, com.worldsculpt.client.RichTextDraft draft) {
            super(WorldSculptScreen.this.font,x,y,182,15,Component.literal("展示文字"));
            setMaxLength(160);
            setValue(draft.text());
            setResponder(draft::edit);
        }
        @Override public void setHighlightPos(int pos) {
            super.setHighlightPos(pos);
            anchor = Math.max(0,Math.min(getValue().length(),pos));
        }
        @Override protected void onDrag(double x,double y,double dx,double dy) {
            int fixed = anchor;
            onClick(x,y);
            setHighlightPos(fixed);
        }
    }

    public static void openSelectedProperties() {
        var mc = Minecraft.getInstance();
        var state = ClientState.get();
        for (int id : state.selectedDisplayIds) {
            if (!(mc.level.getEntity(id) instanceof net.minecraft.world.entity.Display d)) continue;
            if (d instanceof net.minecraft.world.entity.Display.BlockDisplay block) {
                mc.setScreen(new BlockAttributeScreen(block));
            } else {
                boolean text = d instanceof net.minecraft.world.entity.Display.TextDisplay;
                if (text) loadText(state);
                state.lastBuildSubTab = 1;
                state.displaySubMode = text ? 0 : 2;
                state.lastTab = 6;
                PaletteStorage.get().tab = 6;
                PaletteStorage.save();
                mc.setScreen(new WorldSculptScreen());
            }
            return;
        }
        state.showToast("请先选中展示实体",true);
    }

    private static void loadText(ClientState state) {
        var draft = state.textDraft;
        var mc = Minecraft.getInstance();
        for (int id:state.selectedDisplayIds) {
                if (!(mc.level.getEntity(id) instanceof net.minecraft.world.entity.Display.TextDisplay d)) continue;
                var nbt = d.saveWithoutId(new CompoundTag());
                Component text = Component.Serializer.fromJson(nbt.getString("text"));
                if (text==null) continue;
                if (text.getString().replace("\n","\\n").length()>160) {
                    state.showToast("文字超出 160 字符，未覆盖草稿",true); return;
                }
                draft.load(text);
                draft.shadow = nbt.getBoolean("shadow");
                draft.fullBright = nbt.contains("brightness");
                state.displayTextBgMode = nbt.getBoolean("default_background") ? 0 :
                        switch (nbt.getInt("background")) { case 0 -> 1; case 0xCC141923 -> 2; default -> 3; };

                return;
            }
            state.showToast("请先选中悬浮文字",true);
    }

    private void buildCreation(int x,int y,ClientState state) {
        var draft = state.textDraft;
        var mc = Minecraft.getInstance();
        addTipBtn(x,y,58,15,"§a+方块展示","使用选块器中的方块创建展示实体",b->{
            var t = new CompoundTag();
            t.putString("op","spawn_block");
            t.putString("block",state.activePattern.isEmpty() ? "minecraft:stone_bricks" : state.activePattern.get(0).blockId);
            displayAction(t);
        });
        addTipBtn(x+60,y,58,15,"§a+手持物品","手持方块时创建完整方块展示；其他物品保留主手数据。按住 Shift 强制使用物品模型",b->
                DisplayItemPicker.spawn(mc.player.getMainHandItem(),false));
        addTipBtn(x+120,y,58,15,"§a+选择物品","查找钻石剑等物品，点击图标直接创建",b->mc.setScreen(new DisplayItemPicker(this)));
        addTipBtn(x+180,y,60,15,"§c批量删除","删除全部已选中的展示实体与碰撞箱（支持一键撤销）",b->{
            if (!state.hasSelectedDisplays()) { state.showToast("请先选中展示实体",true); return; }
            sendDispSimple("delete");
            state.clearSelectedDisplays();
            rebuildWidgetsForTab();
        });
        addTipBtn(x,y+17,58,15,"吸取方块","复制准星方块的完整属性，在相邻位置创建展示",b->{
            var t = new CompoundTag();
            t.putString("op","absorb");
            displayAction(t);
        });
        addTipBtn(x+60,y+17,58,15,"编辑属性","编辑首个选中实体的属性",b->openSelectedProperties());
        addTipBtn(x+120,y+17,58,15,"选区全选","选中选区内的全部展示实体",b->{
            var t = new CompoundTag();
            t.putString("op","select_in_region");
            displayAction(t);
        });
        addTipBtn(x+180,y+17,60,15,"取消选择","取消实体选择并关闭粘贴预览",b->{
            state.clearSelectedDisplays();
            state.clearDisplayPreview();
        });
        draftInput = new DraftInput(x,y+38,draft);
        setClippedHint(draftInput,"输入文字，拖选后逐字设置样式");
        draftInput.setTooltip(Tooltip.create(Component.literal("拖选或 Shift+方向键选择文字，未选时编辑整句。支持 & 色码和 \\n 换行。")));
        registerEditBox(draftInput);
        addTipBtn(x+184,y+38,56,15,"读取文字","用选中的悬浮文字和样式替换当前草稿",b->{
            loadText(state);
            rebuildWidgetsForTab();
        });
        swatchRowX = x;
        swatchRowY = y+56;
        String[] names = {"粗体","斜体","下划线","删除线","乱码","字体","重置"};
        for (int i=0;i<names.length;i++) {
            int action = i;
            addTipBtn(x+i*34,y+71,32,15,names[i],i==5 ? "依次切换默认、统一、附魔和灾厄字体" :
                    "拖选文字后修改选中部分，未选时修改整句",b->
                    draft.toggle(draftInput.getCursorPosition(),draftInput.anchor,action));
        }
        var hex = new EditBox(font,x,y+88,56,15,Component.literal("RGB"));
        hex.setMaxLength(7);
        hex.setValue(draft.hex);
        hex.setResponder(v->draft.hex=v);
        registerEditBox(hex);
        String[] colors = {"应用 RGB","彩虹","双色渐变"};
        for (int i=0;i<3;i++) {
            int mode = i;
            addTipBtn(x+58+i*61,y+88,59,15,colors[i],i==2 ? "从首字颜色渐变到输入的 RGB 颜色" :
                    "作用于所选文字，没有选区时作用于整句",b->{
                int a = draftInput.getCursorPosition(), z = draftInput.anchor;
                if (mode==1) { draft.gradient(a,z,true,0); return; }
                if (!draft.hex.matches("#?[0-9a-fA-F]{6}")) {
                    state.showToast("请输入六位十六进制颜色，如 5AE2FF",true); return;
                }
                int color = Integer.parseInt(draft.hex.replace("#",""),16);
                if (mode==0) draft.apply(a,z,s->s.withColor(color));
                else draft.gradient(a,z,false,color);
            });
        }
        String[] bg = {"底：默认","底：透明","底：灰蓝","底：纯黑"};
        addTipBtn(x,y+120,58,15,bg[state.displayTextBgMode],"切换文字背景",b->{
            state.displayTextBgMode = (state.displayTextBgMode+1)%4;
            b.setMessage(Component.literal(bg[state.displayTextBgMode]));
        });
        addTipBtn(x+60,y+120,58,15,draft.shadow?"阴影：开":"阴影：关","切换草稿文字阴影",b->{
            draft.shadow = !draft.shadow;
            b.setMessage(Component.literal(draft.shadow?"阴影：开":"阴影：关"));
        });
        addTipBtn(x+120,y+120,58,15,draft.fullBright?"满亮：开":"满亮：关","切换草稿文字的满亮度",b->{
            draft.fullBright = !draft.fullBright;
            b.setMessage(Component.literal(draft.fullBright?"满亮：开":"满亮：关"));
        });
        addTipBtn(x+180,y+120,60,15,"切换朝向","切换已选文字的固定或朝向玩家模式",b->sendDispSimple("billboard"));
        addTipBtn(x,y+138,79,16,"§a+悬浮文字","按草稿创建文字",b->sendDraft(state,false));
        addTipBtn(x+81,y+138,79,16,"§b应用到已选","将草稿应用到已选文字展示",b->sendDraft(state,true));
        addTipBtn(x+162,y+138,78,16,"实体自发光","直接切换已选实体亮度",b->sendDispSimple("toggle_bright"));
    }

    private void displayAction(CompoundTag tag) {
        SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.DISPLAY_ENTITY_OP,tag));
    }

    private void enableCollision(ClientState state) {
        if (!state.hasSelectedDisplays()) { state.showToast("请先选中展示实体",true); return; }
        var t = new CompoundTag();
        t.putString("op","modify");
        t.putIntArray("entityIds",state.getSelectedDisplayIdArray());
        t.putString("sub","set_collision");
        t.put("contours",com.worldsculpt.client.ItemContours.selected(state));
        t.putBoolean("enable",true);
        displayAction(t);
    }

    private void sendDraft(ClientState state, boolean update) {
        var draft = state.textDraft;
        if (draft.text().isEmpty()) { state.showToast("请先输入文字",true); return; }
        if (update && !state.hasSelectedDisplays()) { state.showToast("请先选中悬浮文字",true); return; }
        var t = new CompoundTag();
        t.putString("text",draft.text());
        t.putString("richJson",Component.Serializer.toJson(draft.preview()));
        t.putInt("bgMode",state.displayTextBgMode);
        t.putBoolean("shadow",draft.shadow);
        t.putBoolean("fullBright",draft.fullBright);
        t.putString("op",update?"modify":"spawn_text");
        if (update) {
            t.putString("sub","update_text");
            t.putIntArray("entityIds",state.getSelectedDisplayIdArray());
        } else t.putBoolean("billboard",state.displayBillboard);
        displayAction(t);
    }

    // ==================== RIGHT PANE: PERSISTENT FULL-PINYIN BLOCK PICKER ====================

    private void buildRightBlockPicker(ClientState state) {
        int rx = rightX;
        int ry = top + 26;

        searchBox = new EditBox(font, rx, ry, 144, 16, Component.literal("搜索方块"));
        searchBox.setValue(searchQuery);
        setClippedHint(searchBox, "中文/全拼/首字母/@mod");
        searchBox.setResponder(s -> {
            searchQuery = s;
            gridScrollRow = 0;
            refreshCatalog();
        });
        registerEditBox(searchBox);

        List<String> nss = BlockCatalog.getNamespaces(langCode());
        String nsLabel = (modFilterIndex == 0 || modFilterIndex >= nss.size()) ? "全部" : nss.get(modFilterIndex);

        addRenderableWidget(Button.builder(Component.literal("源:" + nsLabel), b -> {
            modFilterIndex = (modFilterIndex + 1) % Math.max(1, nss.size());
            gridScrollRow = 0;
            refreshCatalog();
            rebuildWidgetsForTab();
        }).bounds(rx + 147, ry, 66, 16).build());

        addRenderableWidget(Button.builder(Component.literal(state.lastShowRelatedStrip ? "§e同系联想" : "最近使用"), b -> {
            state.lastShowRelatedStrip = !state.lastShowRelatedStrip;
            refreshCatalog();
            rebuildWidgetsForTab();
        }).bounds(rx + 146, top + 64, 67, 13).build());

        var saved=PaletteStorage.get().savedPalettes;
        if (!saved.isEmpty()) addTipBtn(rx,top+216,212,17,"色板 · "+(PaletteStorage.get().preset<0?"切换预设":
                saved.get(Math.floorMod(PaletteStorage.get().preset,saved.size())).name),"点击轮换已保存的混色方案",b->{
            var cfg=PaletteStorage.get();
            cfg.preset=Math.floorMod(cfg.preset+1,saved.size());
            state.applySavedPalette(saved.get(cfg.preset));
            selectedMixSlot=0; PaletteStorage.save(); rebuildWidgetsForTab();
        });
        int mixBtnY = top + PANEL_H - 22;
        addTipBtn(rx, mixBtnY, 44, 16, "§b步:" + formatStep(state.mixWeightStep),
                "切换混色池滚轮调节步长。将鼠标移至目标材质上滚动，最小权重为 0.1。", b -> {
            state.mixWeightStep = nextWeightStep(state.mixWeightStep);
            rebuildWidgetsForTab();
        });
        addTipBtn(rx + 46, mixBtnY, 48, 16, "删除选中",
                "从混色池中移除当前选中的方块槽位", b -> removeSelectedMixSlot());
        addTipBtn(rx + 96, mixBtnY, 28, 16, "清空",
                "清空混色池，仅保留第一个主方块", b -> {
            if (!state.activePattern.isEmpty()) state.setSingleBlock(state.activePattern.get(0).blockId);
            selectedMixSlot = 0;
            rebuildWidgetsForTab();
        });
        addTipBtn(rx + 126, mixBtnY, 38, 16, state.mixAppendMode ? "§e混合" : "单选",
                "切换选块器左键点击行为：\n• 单选：左键直接切换为单一画材（右键仍可追加混色）\n• 混合：左键连续点击多个方块直接加入混色池", b -> {
            state.mixAppendMode = !state.mixAppendMode;
            state.showToast(state.mixAppendMode ? "已切换【混合模式】：左键连点多个方块加入混色！" : "已切换【单选模式】（右键方块仍可加入混色）", false);
            rebuildWidgetsForTab();
        });
        addTipBtn(rx + 166, mixBtnY, 48, 16, "§a存色板",
                "将当前混色方案与配比保存到色板库，方便随时一键切换", b -> {
            PaletteStorage.addPalette("快捷色板" + (PaletteStorage.get().savedPalettes.size() + 1), state.activePattern);
            state.showToast("已保存到色板库！", false);
            rebuildWidgetsForTab();
        });
    }

    private static final double[] WEIGHT_STEPS = {0.1, 0.5, 1.0, 5.0, 10.0};

    private static double nextWeightStep(double cur) {
        for (int i = 0; i < WEIGHT_STEPS.length; i++) {
            if (Math.abs(cur - WEIGHT_STEPS[i]) < 0.01) {
                return WEIGHT_STEPS[(i + 1) % WEIGHT_STEPS.length];
            }
        }
        return 1.0;
    }

    private static String formatStep(double v) {
        if (Math.abs(v - Math.rint(v)) < 0.01) return String.valueOf((int) Math.rint(v));
        return String.format(Locale.ROOT, "%.1f", v);
    }

    // ==================== REUSABLE NUMERIC INPUT & STEPPER HELPERS ====================

    private void registerEditBox(EditBox box) {
        allEditBoxes.add(box);
        addRenderableWidget(box);
    }

    private EditBox addCompactNumberBox(int x, int y, int w, int h, int currentVal, int min, int max, IntConsumer onChange) {
        EditBox box = new EditBox(font, x, y, w, h, Component.literal(String.valueOf(currentVal)));
        box.setValue(String.valueOf(currentVal));
        box.setMaxLength(6);
        limits.put(box,"输入整数，范围 "+min+" 至 "+max+"。超出范围时取最近的有效值。");
        box.setFilter(s -> s.isEmpty() || s.equals("-") || s.matches("-?\\d+"));
        box.setResponder(s -> {
            if (s.isEmpty() || s.equals("-")) return;
            try {
                int v = Integer.parseInt(s);
                int clamped = Math.max(min, Math.min(max, v));
                onChange.accept(clamped);
            } catch (NumberFormatException ignored) {}
        });
        registerEditBox(box);
        return box;
    }

    private void addNumericStepper(int x, int y, String label, int val, int min, int max, IntConsumer onSet, int step) {
        addRenderableWidget(Button.builder(Component.literal("§7" + label), b -> {})
                .bounds(x, y, 128, 17).build()).active = false;
        var field=addCompactNumberBox(x+156,y,60,17,val,min,max,onSet);
        for (int sign:new int[]{-1,1}) {
            addTipBtn(x+(sign<0?132:218),y,22,17,sign<0?"−":"+",
                    (sign<0?"减少":"增加")+step+" · 范围 "+min+" 至 "+max,b->{
                int value=val;
                try { value=Integer.parseInt(field.getValue()); } catch (NumberFormatException ignored) {}
                int bounded=Math.max(min,Math.min(max,value));
                onSet.accept(Math.max(min,Math.min(max,bounded+sign*step)));
                rebuildWidgetsForTab();
            });
        }
    }

    private void sendGamemode(int gm) {
        CompoundTag t = new CompoundTag();
        t.putInt("mode", gm);
        SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.SET_GAMEMODE, t));
    }

    private void sendWorldCtrl(String op) {
        CompoundTag t = new CompoundTag(); t.putString("op", op);
        SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.WORLD_CONTROL, t));
    }

    private void sendDispMove(double dx, double dy, double dz) {
        ClientState s = ClientState.get();
        if (!s.hasSelectedDisplays()) { s.showToast("请先用实体选中键或「选区全选」选中展示实体", true); return; }
        CompoundTag t = new CompoundTag();
        t.putString("op", "modify");
        t.putIntArray("entityIds", s.getSelectedDisplayIdArray());
        t.putString("sub", "move");
        t.putDouble("dx", dx); t.putDouble("dy", dy); t.putDouble("dz", dz);
        SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.DISPLAY_ENTITY_OP, t));
    }

    private void sendDispScale(float sx, float sy, float sz) {
        ClientState s = ClientState.get();
        if (!s.hasSelectedDisplays()) { s.showToast("请先用实体选中键或「选区全选」选中展示实体", true); return; }
        CompoundTag t = new CompoundTag();
        t.putString("op", "modify");
        t.putIntArray("entityIds", s.getSelectedDisplayIdArray());
        t.putString("sub", "scale");
        s.putPivot(t);
        t.putFloat("dsx", sx); t.putFloat("dsy", sy); t.putFloat("dsz", sz);
        SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.DISPLAY_ENTITY_OP, t));
    }

    private void sendDispRot(float rx, float ry, float rz) {
        ClientState s = ClientState.get();
        if (!s.hasSelectedDisplays()) { s.showToast("请先用实体选中键或「选区全选」选中展示实体", true); return; }
        CompoundTag t = new CompoundTag();
        t.putString("op", "modify");
        t.putIntArray("entityIds", s.getSelectedDisplayIdArray());
        t.putString("sub", "rotate");
        t.putFloat("rx", rx); t.putFloat("ry", ry); t.putFloat("rz", rz);
        s.putPivot(t);
        SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.DISPLAY_ENTITY_OP, t));
    }

    private final int[] boxValues = {0, 0, 0, 16, 16, 16};
    private void buildBoxEditor(int x, int y, ClientState state) {
        for (int i = 0; i < 6; i++) {
            final int k = i;
            int row = y + (i / 3) * 17;
            if (i % 3 == 0) addTipBtn(x, row, 78, 15, i == 0 ? "最小 XYZ" : "最大 XYZ",
                    "局部坐标，单位 1/16 格，范围 -16 至 16。允许调整偏移和尺寸", b -> {});
            addCompactNumberBox(x + 81 + (i % 3) * 53, row, 50, 15, boxValues[i], -16, 16, v -> boxValues[k] = v);
        }
        for (int i = 0; i < 2; i++) {
            boolean reset = i == 1;
            addTipBtn(x + 122 * i, y + 34, 118, 15, reset ? "恢复自动碰撞" : "应用手动碰撞箱", "仅改变形状，需同时开启碰撞", b -> {
                if (!state.hasSelectedDisplays()) { state.showToast("请先选择实体", true); return; }
                var tag = new CompoundTag();
                tag.putString("op", "modify"); tag.putString("sub", "boxes");
                tag.putIntArray("entityIds", state.getSelectedDisplayIdArray());
                var list = new net.minecraft.nbt.ListTag();
                if (!reset) {
                    float[] values = new float[6];
                    for (int j = 0; j < 6; j++) {
                        values[j] = boxValues[j] / 16f;
                        if (j >= 3 && values[j] <= values[j - 3]) { state.showToast("最大坐标必须大于最小坐标", true); return; }
                    }
                    list.add(com.worldsculpt.common.ItemOutline.box(values));
                }
                tag.put("boxes", list);
                SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.DISPLAY_ENTITY_OP, tag));
            });
        }
    }

    private void buildDisplaySpiralTab(int lx, int dy, ClientState state) {
        // Row 1 (dy + 0): Axis + Count + Total Angle
        String[] axisNames = {"轴: Y竖直", "轴: X水平", "轴: Z水平"};
        addTipBtn(lx, dy, 76, 16, "§b" + axisNames[Math.floorMod(state.displaySpiralAxis, 3)],
                "旋转螺旋的中心轴方向（Y竖直螺旋塔/楼梯，X/Z水平螺旋拱门/隧道）", b -> {
            state.displaySpiralAxis = (state.displaySpiralAxis + 1) % 3;
            rebuildWidgetsForTab();
        });
        addTipBtn(lx + 78, dy, 36, 16, "份数", "螺旋总份数（含源实体，2~64 份，支持多选整组一起螺旋）", b -> {});
        addCompactNumberBox(lx + 116, dy, 40, 16, state.displaySpiralCount, 2, 64, v -> state.displaySpiralCount = v);
        addTipBtn(lx + 158, dy, 36, 16, "总角°", "总旋转跨度角度（15°~1440°，360°为一圈，720°为两圈）", b -> {});
        addCompactNumberBox(lx + 196, dy, 44, 16, Math.round(state.displaySpiralTotalAngle), 15, 1440,
                v -> state.displaySpiralTotalAngle = v);

        // Row 2 (dy + 20): Rise per step + Radial offset
        int r2 = dy + 20;
        addTipBtn(lx, r2, 18, 16, "-", "减小每步轴向升降（按住 Shift 精调 0.05）", b -> {
            float d = Screen.hasShiftDown() ? 0.05f : 0.25f;
            state.displaySpiralRise = Math.max(-4.0f, Math.round((state.displaySpiralRise - d) * 100f) / 100f);
            rebuildWidgetsForTab();
        });
        addTipBtn(lx + 20, r2, 78, 16, String.format(Locale.ROOT, "步升:%+.2f", state.displaySpiralRise),
                "每步沿螺旋轴上升/下降的小数格数（点击归零）", b -> {
            state.displaySpiralRise = 0f;
            rebuildWidgetsForTab();
        });
        addTipBtn(lx + 100, r2, 18, 16, "+", "增大每步轴向升降（按住 Shift 精调 0.05）", b -> {
            float d = Screen.hasShiftDown() ? 0.05f : 0.25f;
            state.displaySpiralRise = Math.min(4.0f, Math.round((state.displaySpiralRise + d) * 100f) / 100f);
            rebuildWidgetsForTab();
        });

        addTipBtn(lx + 122, r2, 18, 16, "-", "减小额外半径外推（按住 Shift 精调 0.1）", b -> {
            float d = Screen.hasShiftDown() ? 0.1f : 0.5f;
            state.displaySpiralRadiusOffset = Math.max(-16.0f, Math.round((state.displaySpiralRadiusOffset - d) * 100f) / 100f);
            rebuildWidgetsForTab();
        });
        addTipBtn(lx + 142, r2, 78, 16, String.format(Locale.ROOT, "径偏:%+.1f", state.displaySpiralRadiusOffset),
                "相对旋转中心的额外向外半径偏移（适合实体就在中心点时外推展开，点击归零）", b -> {
            state.displaySpiralRadiusOffset = 0f;
            rebuildWidgetsForTab();
        });
        addTipBtn(lx + 222, r2, 18, 16, "+", "增大额外半径外推（按住 Shift 精调 0.1）", b -> {
            float d = Screen.hasShiftDown() ? 0.1f : 0.5f;
            state.displaySpiralRadiusOffset = Math.min(16.0f, Math.round((state.displaySpiralRadiusOffset + d) * 100f) / 100f);
            rebuildWidgetsForTab();
        });

        // Row 3 (dy + 40): Follow Tangent + Pivot Selector
        int r3 = dy + 40;
        addTipBtn(lx, r3, 118, 16, state.displaySpiralFollowTangent ? "§a随公转转向:开" : "§7随公转转向:关",
                "开启后实体会沿螺旋切线方向自动公转朝向（螺旋楼梯/丝带推荐开启）", b -> {
            state.displaySpiralFollowTangent = !state.displaySpiralFollowTangent;
            rebuildWidgetsForTab();
        });
        addTipBtn(lx + 122, r3, 118, 16, "中心:" + new String[]{"组中心", "主实体", "准星心"}[state.pivot],
                "点击切换螺旋旋转中心（准星中心会立即锁定你指向的方块作为柱心！）", b -> {
            state.pivot = (state.pivot + 1) % 3;
            if (state.pivot == 2) {
                var hit = ClientState.raytraceBlock(ClientState.getToolReach());
                if (hit == null) state.pivot = 0; else state.customPivot = hit.getBlockPos();
            }
            rebuildWidgetsForTab();
        });

        // Row 4 (dy + 60): Optional Twist Toggle + Twist Angle + Twist Axis
        int r4 = dy + 60;
        addTipBtn(lx, r4, 68, 16, state.displaySpiralTwistEnabled ? "§d扭转:开启" : "§7扭转:关闭",
                "开启后在螺旋上升的基础上叠加每步局部翻转扭转，轻松制作飘带/莫比乌斯环/麻花柱！", b -> {
            state.displaySpiralTwistEnabled = !state.displaySpiralTwistEnabled;
            rebuildWidgetsForTab();
        });
        addTipBtn(lx + 70, r4, 18, 16, "-", "减小每步扭转角度（Shift 精调 5°）", b -> {
            float d = Screen.hasShiftDown() ? 5f : 15f;
            state.displaySpiralTwistDeg = Math.max(-90f, state.displaySpiralTwistDeg - d);
            rebuildWidgetsForTab();
        });
        addTipBtn(lx + 90, r4, 54, 16, String.format(Locale.ROOT, "扭:%+.0f°", state.displaySpiralTwistDeg),
                "每步额外叠加的局部扭转角度（-90° ~ +90°，点击重置 15°）", b -> {
            state.displaySpiralTwistDeg = 15f;
            rebuildWidgetsForTab();
        });
        addTipBtn(lx + 146, r4, 18, 16, "+", "增大每步扭转角度（Shift 精调 5°）", b -> {
            float d = Screen.hasShiftDown() ? 5f : 15f;
            state.displaySpiralTwistDeg = Math.min(90f, state.displaySpiralTwistDeg + d);
            rebuildWidgetsForTab();
        });
        String[] twAxes = {"扭轴:切线", "扭轴:径向", "扭轴:主轴"};
        addTipBtn(lx + 166, r4, 74, 16, twAxes[Math.floorMod(state.displaySpiralTwistAxis, 3)],
                "局部扭转围绕的轴：切线（丝带翻滚）/ 径向（叶片倾斜）/ 主轴（自旋加速）", b -> {
            state.displaySpiralTwistAxis = (state.displaySpiralTwistAxis + 1) % 3;
            rebuildWidgetsForTab();
        });

        // Row 5 (dy + 82): 3D Preview Toggle + Generate & Auto-Group
        int r5 = dy + 82;
        addTipBtn(lx, r5, 118, 18, state.displaySpiralPreviewActive ? "§b★ 3D预览:开启" : "§e开启 3D 预览",
                "在世界中实时绘制金色中心轴、青色螺旋轨迹与每个副本的旋转 OBB 线框！", b -> {
            if (!state.hasSelectedDisplays()) {
                state.showToast("请先选中至少 1 个展示实体作为螺旋母体", true);
                return;
            }
            state.displaySpiralPreviewActive = !state.displaySpiralPreviewActive;
            if (state.displaySpiralPreviewActive) {
                state.showToast("已开启实体螺旋 3D 预览（关闭面板可环视确认，满意后再点生成）", false);
            }
            rebuildWidgetsForTab();
        });
        addTipBtn(lx + 122, r5, 118, 18, "§a✓ 生成螺旋并编组",
                "按当前参数批量生成实体螺旋阵列，自动同步碰撞箱、自动将母体与副本绑定为同一组、自动全选并支持一键撤销！", b -> {
            if (!state.hasSelectedDisplays()) {
                state.showToast("请先选中至少 1 个展示实体作为螺旋母体", true);
                return;
            }
            CompoundTag t = new CompoundTag();
            t.putString("op", "modify");
            t.putString("sub", "spiral_array");
            t.putIntArray("entityIds", state.getSelectedDisplayIdArray());
            t.putInt("count", state.displaySpiralCount);
            t.putInt("axis", state.displaySpiralAxis);
            t.putFloat("totalAngle", state.displaySpiralTotalAngle);
            t.putFloat("rise", state.displaySpiralRise);
            t.putFloat("radOff", state.displaySpiralRadiusOffset);
            t.putBoolean("followTan", state.displaySpiralFollowTangent);
            t.putBoolean("twistOn", state.displaySpiralTwistEnabled);
            t.putFloat("twistDeg", state.displaySpiralTwistDeg);
            t.putInt("twistAxis", state.displaySpiralTwistAxis);
            state.putPivot(t);
            SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.DISPLAY_ENTITY_OP, t));
            state.displaySpiralPreviewActive = false;
            onClose();
        });

        // Row 6 (dy + 106): One-Click Presets
        int r6 = dy + 106;
        addTipBtn(lx, r6, 78, 16, "预设:旋转阶梯", "16份 / 360° / 步升+0.25 / 径偏+1.5 / 随公转转向", b -> {
            state.displaySpiralAxis = 0; state.displaySpiralCount = 16; state.displaySpiralTotalAngle = 360f;
            state.displaySpiralRise = 0.25f; state.displaySpiralRadiusOffset = 1.5f;
            state.displaySpiralFollowTangent = true; state.displaySpiralTwistEnabled = false;
            state.displaySpiralPreviewActive = true;
            rebuildWidgetsForTab();
        });
        addTipBtn(lx + 80, r6, 78, 16, "预设:麻花柱", "20份 / 720° / 步升+0.20 / 径偏+0.5 / 切线扭转15°", b -> {
            state.displaySpiralAxis = 0; state.displaySpiralCount = 20; state.displaySpiralTotalAngle = 720f;
            state.displaySpiralRise = 0.20f; state.displaySpiralRadiusOffset = 0.5f;
            state.displaySpiralFollowTangent = true; state.displaySpiralTwistEnabled = true;
            state.displaySpiralTwistDeg = 15f; state.displaySpiralTwistAxis = 0;
            state.displaySpiralPreviewActive = true;
            rebuildWidgetsForTab();
        });
        addTipBtn(lx + 160, r6, 80, 16, "预设:莫比乌斯环", "24份 / 360° / 步升0 / 径偏+2.5 / 切线扭转7.5°(15°)", b -> {
            state.displaySpiralAxis = 0; state.displaySpiralCount = 24; state.displaySpiralTotalAngle = 360f;
            state.displaySpiralRise = 0f; state.displaySpiralRadiusOffset = 2.5f;
            state.displaySpiralFollowTangent = true; state.displaySpiralTwistEnabled = true;
            state.displaySpiralTwistDeg = 15f; state.displaySpiralTwistAxis = 0;
            state.displaySpiralPreviewActive = true;
            rebuildWidgetsForTab();
        });
    }

    private void sendDispAlign(int axis) {
        ClientState s = ClientState.get();
        if (!s.hasSelectedDisplays()) { s.showToast("请先选中至少 2 个展示实体再对齐", true); return; }
        CompoundTag t = new CompoundTag();
        t.putString("op", "modify");
        t.putIntArray("entityIds", s.getSelectedDisplayIdArray());
        t.putString("sub", "align");
        t.putInt("axis", axis);
        SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.DISPLAY_ENTITY_OP, t));
    }

    private void sendDispSimple(String sub) {
        ClientState s = ClientState.get();
        if (!s.hasSelectedDisplays()) { s.showToast("请先用实体选中键或「选区全选」选中展示实体", true); return; }
        CompoundTag t = new CompoundTag();
        t.putString("op", "modify");
        t.putIntArray("entityIds", s.getSelectedDisplayIdArray());
        t.putString("sub", sub);
        s.putPivot(t);
        SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.DISPLAY_ENTITY_OP, t));
    }

    @javax.annotation.Nullable
    private static net.minecraft.world.entity.Display findPrimarySelectedDisplay(ClientState state) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || !state.hasSelectedDisplays()) return null;
        for (int id : state.selectedDisplayIds) {
            net.minecraft.world.entity.Entity e = mc.level.getEntity(id);
            if (e instanceof net.minecraft.world.entity.Display d && !d.isRemoved()) return d;
        }
        return null;
    }

    private static void copyPrimaryDisplayTransform(ClientState state) {
        net.minecraft.world.entity.Display primary = findPrimarySelectedDisplay(state);
        if (primary == null) {
            state.showToast("请先选中至少一个展示实体再保存变换", true);
            return;
        }
        CompoundTag nbt = new CompoundTag();
        primary.saveWithoutId(nbt);
        CompoundTag tr = nbt.getCompound("transformation");
        float[] sc = readFloatList(tr, "scale", new float[]{1f, 1f, 1f});
        float[] lr = readFloatList(tr, "left_rotation", new float[]{0f, 0f, 0f, 1f});
        float[] rr = readFloatList(tr, "right_rotation", new float[]{0f, 0f, 0f, 1f});
        state.copiedDisplayScale = sc;
        state.copiedDisplayLeftRot = lr;
        state.copiedDisplayRightRot = rr;
        state.hasCopiedDisplayTransform = true;
        state.showToast(String.format(Locale.ROOT, "已保存变换: 缩放 %.2f×%.2f×%.2f（可选中其他实体后点「套用已存变换」）",
                sc[0], sc[1], sc[2]), false);
    }

    private static void applyCopiedDisplayTransform(ClientState state) {
        if (!state.hasCopiedDisplayTransform) {
            state.showToast("请先点击「存主实体变换」记录一套缩放与旋转", true);
            return;
        }
        if (!state.hasSelectedDisplays()) {
            state.showToast("请先选中要套用变换的展示实体", true);
            return;
        }
        CompoundTag t = new CompoundTag();
        t.putString("op", "modify");
        t.putIntArray("entityIds", state.getSelectedDisplayIdArray());
        t.putString("sub", "apply_transform");
        t.putFloat("sx", state.copiedDisplayScale[0]);
        t.putFloat("sy", state.copiedDisplayScale[1]);
        t.putFloat("sz", state.copiedDisplayScale[2]);
        t.putFloat("lrx", state.copiedDisplayLeftRot[0]);
        t.putFloat("lry", state.copiedDisplayLeftRot[1]);
        t.putFloat("lrz", state.copiedDisplayLeftRot[2]);
        t.putFloat("lrw", state.copiedDisplayLeftRot[3]);
        t.putFloat("rrx", state.copiedDisplayRightRot[0]);
        t.putFloat("rry", state.copiedDisplayRightRot[1]);
        t.putFloat("rrz", state.copiedDisplayRightRot[2]);
        t.putFloat("rrw", state.copiedDisplayRightRot[3]);
        SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.DISPLAY_ENTITY_OP, t));
    }

    private static float[] readFloatList(CompoundTag parent, String key, float[] fallback) {
        float[] out = fallback.clone();
        if (parent != null && parent.contains(key, 9)) {
            net.minecraft.nbt.ListTag list = parent.getList(key, 5);
            for (int i = 0; i < Math.min(out.length, list.size()); i++) {
                out[i] = list.getFloat(i);
            }
        }
        return out;
    }

    private static String formatPrimaryTransformSummary(ClientState state) {
        net.minecraft.world.entity.Display d = findPrimarySelectedDisplay(state);
        if (d == null) return "§7未选中实体 — 对准按实体选中键可选中查看缩放与角度";
        CompoundTag nbt = new CompoundTag();
        d.saveWithoutId(nbt);
        CompoundTag tr = nbt.getCompound("transformation");
        float[] sc = readFloatList(tr, "scale", new float[]{1f, 1f, 1f});
        float[] lr = readFloatList(tr, "left_rotation", new float[]{0f, 0f, 0f, 1f});
        org.joml.Quaternionf q = new org.joml.Quaternionf(lr[0], lr[1], lr[2], lr[3]);
        org.joml.Vector3f euler = new org.joml.Vector3f();
        q.getEulerAnglesXYZ(euler);
        int rx = Math.round((float) Math.toDegrees(euler.x));
        int ry = Math.round((float) Math.toDegrees(euler.y));
        int rz = Math.round((float) Math.toDegrees(euler.z));
        return String.format(Locale.ROOT, "§b主实体: §f缩放 %.2f×%.2f×%.2f §7| §e角 %d°/%d°/%d°",
                sc[0], sc[1], sc[2], rx, ry, rz);
    }

    private void adjustSelectedMixWeight(double delta) {
        ClientState s = ClientState.get();
        if (s.activePattern.size() <= 1) {
            s.showToast("当前仅 1 种方块（占比恒为 100%），请先切为「混合」或右键其他方块加入混色！", true);
            return;
        }
        if (selectedMixSlot >= 0 && selectedMixSlot < s.activePattern.size()) {
            PaletteStorage.WeightedBlock wb = s.activePattern.get(selectedMixSlot);
            double next = Math.round((wb.weight + delta) * 10.0) / 10.0;
            wb.weight = Math.max(0.1, Math.min(200.0, next));
            s.markLiveDirty();
        }
    }

    private void removeSelectedMixSlot() {
        ClientState s = ClientState.get();
        if (s.activePattern.size() > 1 && selectedMixSlot >= 0 && selectedMixSlot < s.activePattern.size()) {
            s.activePattern.remove(selectedMixSlot);
            if (selectedMixSlot >= s.activePattern.size()) selectedMixSlot = s.activePattern.size() - 1;
            s.markLiveDirty();
        }
    }

    // ==================== RENDERING (WITH OPACITY & PEEK-HIDE) ====================

    private boolean isPeekKeyCurrentlyDown() {
        if (SculptKeybinds.PEEK_HIDE_UI.isUnbound()) return false;
        long win = Minecraft.getInstance().getWindow().getWindow();
        InputConstants.Key k = SculptKeybinds.PEEK_HIDE_UI.getKey();
        if (k.getType() == InputConstants.Type.MOUSE) {
            return org.lwjgl.glfw.GLFW.glfwGetMouseButton(win, k.getValue()) == org.lwjgl.glfw.GLFW.GLFW_PRESS;
        }
        return InputConstants.isKeyDown(win, k.getValue());
    }

    @Override
    public void render(GuiGraphics gg, int mouseX, int mouseY, float partialTick) {
        gg.pose().pushPose();
        gg.pose().scale(scaleUI,scaleUI,1);
        try { renderPanel(gg,(int)(mouseX/scaleUI),(int)(mouseY/scaleUI),partialTick); }
        finally { gg.pose().popPose(); }
    }

    @Override public boolean mouseDragged(double x,double y,int button,double dx,double dy) {
        return super.mouseDragged(x/scaleUI,y/scaleUI,button,dx/scaleUI,dy/scaleUI);
    }
    @Override public boolean mouseReleased(double x,double y,int button) {
        return super.mouseReleased(x/scaleUI,y/scaleUI,button);
    }

    private void renderPanel(GuiGraphics gg, int mouseX, int mouseY, float partialTick) {
        PaletteStorage.StorageData cfg = PaletteStorage.get();
        String peekKeyName = SculptKeybinds.shortNameOr(SculptKeybinds.PEEK_HIDE_UI, "未绑定(控制→隐藏界面)");
        if (!cfg.peekToggleMode && !isAnyEditBoxFocused()) {
            peekHidden = isPeekKeyCurrentlyDown();
        }

        // Top Peek-Hide Reminder Banner (always positioned cleanly above the main panel!)
        int bannerY = Math.max(2, top - 34);
        if (peekHidden) {
            String tip = cfg.peekToggleMode
                    ? ("§b已隐藏面板 §7— 再按 §e[" + peekKeyName + "] §7恢复显示")
                    : ("§b已隐藏面板 §7— 松开 §e[" + peekKeyName + "] §7恢复显示");
            int bw = font.width(tip) + 18;
            int bx = ((int)(width/scaleUI) - bw) / 2;
            gg.fill(bx, bannerY, bx + bw, bannerY + 14, 0xCC101722);
            gg.renderOutline(bx, bannerY, bw, 14, 0xFF5AE2FF);
            gg.drawCenteredString(font, tip, (int)(width/scaleUI) / 2, bannerY + 3, 0xFFFFFFFF);
            return;
        }

        int dimAlpha = Math.round(cfg.uiAlpha * 0x4C) & 0xFF;
        gg.fill(0, 0, (int)(width/scaleUI), (int)(height/scaleUI), dimAlpha << 24);

        int y0 = top-headerHeight;
        gg.fill(left, y0, left + PANEL_W, top + PANEL_H, applyUiAlpha(0x141923, .96f));
        gg.fill(left, y0, left + PANEL_W, y0+21, applyUiAlpha(0x101B29, 1));
        gg.fill(left, y0+21, left + PANEL_W, top+24, applyUiAlpha(0x1B2839, 1));
        gg.fill(left, top + 24, left + RAIL_W + 2, top + PANEL_H, applyUiAlpha(0x10151F, .98f));
        gg.renderOutline(left, y0, PANEL_W, PANEL_H+headerHeight, 0xFF50809C);
        String key = "[" + peekKeyName + "]";
        int room = PANEL_W-231;
        String headerLabel = "塑界工坊    ·    " + key + (cfg.peekToggleMode ? " 切换界面" : " 临时隐藏");
        if (font.width(headerLabel) > room) headerLabel = key;
        if (font.width(headerLabel) <= room && !(stateNotice() && room>34))
            gg.drawCenteredString(font,headerLabel,left+68+room/2,y0+7,0xFFB6D5E8);

        if (stateNotice()) {
            var uiState=ClientState.get();
            int length=Math.max(0,room-6);
            if (length>28) {
                gg.fill(left+66,y0+2,left+68+room,y0+19,0xFF122337);
                String text=font.plainSubstrByWidth(uiState.toastMessage,length);
                gg.drawCenteredString(font,text,left+68+room/2,y0+7,uiState.toastIsError ? 0xFFFFBD91 : 0xFF9DEBCB);
            }
        }

        // Vertical column dividers + subtle horizontal left-rail group dividers
        gg.fill(left + RAIL_W + 2, top + 24, left + RAIL_W + 3, top + PANEL_H - 4, 0x555AE2FF);
        if (!cfg.leftRailCollapsed) {
            gg.fill(left + 6, top + 90, left + RAIL_W - 2, top + 91, 0x445AE2FF);
            gg.fill(left + 6, top + 205, left + RAIL_W - 2, top + 206, 0x445AE2FF);
        }
        if (!hidePicker) gg.fill(rightX - 5, top + 24, rightX - 4, top + PANEL_H - 4, 0x555AE2FF);

        // Level-1 category tab strip + glowing cyan divider
        gg.fill(centerX - 2, top + 24, centerX + CENTER_W + 2, top + 46, applyUiAlpha(0x171F2E, 0.98f));
        gg.fill(centerX - 2, top + 46, centerX + CENTER_W + 2, top + 47, 0x50476780);
        int activeTabX = centerX + activeTab * 35;
        gg.fill(activeTabX, top + 45, activeTabX + 33, top + 47, 0xFF64D3E8);

        // Outer center container
        gg.fill(centerX - 1, top + 49, centerX + CENTER_W + 2, top + PANEL_H - 5, applyUiAlpha(0x0D121B, 0.88f));
        for (var heading:headings) {
            int x=heading.x(), y=heading.y();
            gg.drawString(font,heading.name(),x+1,y+1,0xFF94C3D6,false);
            gg.fill(x+font.width(heading.name())+8,y+5,x+240,y+6,0x60406274);
        }

        // Level-2 (cyan) & Level-3 (gold) sub-menu strips + active underlines + recessed functional workspace card!
        int workspaceTop = top + 50;
        for (SubMenuBar bar : subMenuBars) {
            int sy0 = Math.max(top + 50, bar.stripY - 2);
            int sy1 = bar.stripY + bar.stripH + 2;
            int stripBg = (bar.level == 2) ? applyUiAlpha(0x141C2B, 0.96f) : applyUiAlpha(0x111825, 0.96f);
            int divColor = (bar.level == 2) ? 0x995AE2FF : 0x88FFD84D;
            int hiColor = (bar.level == 2) ? 0xFF5AE2FF : 0xFFFFD84D;
            gg.fill(centerX, sy0, centerX + CENTER_W + 1, sy1, stripBg);
            gg.fill(centerX, sy1, centerX + CENTER_W + 1, sy1 + 1, divColor);
            if (bar.activeW > 0) {
                gg.fill(bar.activeX, sy1 - 2, bar.activeX + bar.activeW, sy1 + 1, hiColor);
            }
            if (sy1 + 3 > workspaceTop) workspaceTop = sy1 + 3;
        }
        if (!subMenuBars.isEmpty() && workspaceTop < top + PANEL_H - 16) {
            int wsH = (top + PANEL_H - 7) - workspaceTop;
            gg.fill(centerX + 1, workspaceTop, centerX + CENTER_W, top + PANEL_H - 7, applyUiAlpha(0x090D15, 0.86f));

        }



        ClientState state = ClientState.get();
        if (activeTab == 0 && showHistoryPopup) {
            if (state.historyEntries.isEmpty()) {
                gg.drawString(font, "§7暂无操作历史（建筑操作后可在此一键跳转回退）", centerX + 6, top + 106, 0xFF8899AA, false);
            }
        } else if (activeTab == 2 && state.lastBlueprintSubTab == 1) {
            ClientProjection proj = ClientProjection.get();
            int sy = top + 214;
            int maxW = CENTER_W - 10;
            if (proj.active) {
                String dimTag = " (" + proj.sizeX + "×" + proj.sizeY + "×" + proj.sizeZ + ")";
                String nameShort = font.plainSubstrByWidth(proj.name, Math.max(40, maxW - font.width("投影: " + dimTag)));
                String s1 = "§b投影: §f" + nameShort + "§7" + dimTag;
                String s2 = "§7原点(" + proj.originX + "," + proj.originY + "," + proj.originZ + ") | "
                        + proj.getLayerModeLabel() + " · " + proj.getPhaseModeLabel();
                String s3 = "§7进度: §a✓" + proj.sliceCorrectCount + " §f缺" + proj.sliceMissingCount
                        + " §c错" + proj.sliceWrongBlockCount + " §6向" + proj.sliceWrongStateCount;
                String s4;
                if (!proj.focusBlockId.isEmpty()) {
                    s4 = "§a★ 聚焦材质: " + ClientState.getBlockDisplayName(proj.focusBlockId);
                } else if (proj.zoneMode == ClientProjection.ZONE_GRID) {
                    s4 = "§e网格区: (" + (proj.gridCellX + 1) + "," + (proj.gridCellZ + 1) + ") 块大小" + proj.gridCellSize;
                } else if (proj.sharedIncoming != null) {
                    s4 = "§e收到队友 " + proj.sharedIncoming.senderName + " 共享投影，点上方「收队友!」";
                } else {
                    s4 = proj.positionLocked
                            ? "§7已锁位 | 选点:" + (proj.snapToRealSurface ? "贴实景优先" : "虚影优先") + " | 中键吸材"
                            : "§7Shift+滚轮沿视角推拉1格 | 选点:" + (proj.snapToRealSurface ? "贴实景" : "虚影");
                }
                gg.drawString(font, font.plainSubstrByWidth(s1, maxW), centerX + 4, sy, 0xFFFFFFFF, false);
                gg.drawString(font, font.plainSubstrByWidth(s2, maxW), centerX + 4, sy + 11, 0xFFB8CCE0, false);
                gg.drawString(font, font.plainSubstrByWidth(s3, maxW), centerX + 4, sy + 22, 0xFFD0DCEB, false);
                gg.drawString(font, font.plainSubstrByWidth(s4, maxW), centerX + 4, sy + 33, 0xFF8EA8C4, false);
                String s5 = proj.positioningMode
                        ? "§e定位中: 关闭面板后右键锚定 | ←/→转 | Shift+滚轮沿视角推拉"
                        : "§7连锁键 [" + SculptKeybinds.shortNameOr(SculptKeybinds.PROJECTION_LOAN_PLACE, "未绑") + "] 可长按连续/连锁补齐";
                gg.drawString(font, font.plainSubstrByWidth(s5, maxW), centerX + 4, sy + 44, 0xFF7D97B4, false);
            } else {
                gg.drawString(font, "§7当前未开启蓝图投影", centerX + 4, sy + 2, 0xFF9FB4CC, false);
                gg.drawString(font, "§7① 在「粘贴与蓝图库」点蓝图右侧「§b投§7」自动回到上次书签", centerX + 4, sy + 15, 0xFF88A0B8, false);
                gg.drawString(font, "§7② 或点上方「§b恢复上次§7」恢复重登前的投影位置", centerX + 4, sy + 28, 0xFF88A0B8, false);
                if (proj.sharedIncoming != null) {
                    gg.drawString(font, "§a★ 队友 " + proj.sharedIncoming.senderName + " 分享了「"
                            + font.plainSubstrByWidth(proj.sharedIncoming.fileName, 70) + "」点上方接收!",
                            centerX + 4, sy + 46, 0xFF55FF88, false);
                } else {
                    gg.drawString(font, "§7支持超大建筑完整显示、分阶段施工与同材连锁补缺", centerX + 4, sy + 46, 0xFF7D93AC, false);
                }
            }
        } else if (activeTab == 3 && state.lastGeometrySubTab == 0 && state.geoParams.shapeType == GeometryParams.SHAPE_LINE_CURVE) {
            gg.drawString(font, "§b用法: 1.点下方启动 → 2.左键定起点 → 3.右键生成", centerX + 4, top + 178, 0xFF8CE2FF, false);
            gg.drawString(font, "§7(空中或空手均可点击，Shift+滚轮实时调拱高)", centerX + 4, top + 190, 0xFF90A6BE, false);
        } else if (activeTab == 3 && state.lastGeometrySubTab == 1) {
            String tip1 = state.splineMode == SplineUtil.MODE_SWEEP
                    ? "§e放样: 先复制横截面(Ctrl+C)，再点下方启动左键画线！"
                    : "§b样条: 启动后左键依次点2~16个控制点，右键自动生成";
            gg.drawString(font, font.plainSubstrByWidth(tip1, CENTER_W - 8), centerX + 4, top + 206, 0xFF8CE2FF, false);
            gg.drawString(font, "§7Shift+左键撤回上一点 | Shift+滚轮实时调宽度", centerX + 4, top + 220, 0xFF90A6BE, false);
        } else if (activeTab == 3 && state.lastGeometrySubTab == 2) {
            gg.drawString(font, "§a生态树石: 右侧选块器为树干/岩石材质，树叶永不凋落", centerX + 4, top + 206, 0xFF7BE8A4, false);
            gg.drawString(font, "§7预览中左键随机换造型 | Shift+滚轮调尺寸 | 右键生成", centerX + 4, top + 220, 0xFF90A6BE, false);
        } else if (activeTab == 6 && state.lastBuildSubTab == 1 && state.displaySubMode == 0) {
            int start = draftInput.getCursorPosition(), end = draftInput.anchor;
            String scope = start==end ? "整句" : "选中 " + draftInput.getValue().codePointCount(Math.min(start,end),Math.max(start,end)) + " 字";
            gg.drawString(font,scope,swatchRowX,swatchRowY+54,0xFF83DDF4,false);
            var lines = font.split(state.textDraft.preview(),182);
            if (!lines.isEmpty()) gg.drawString(font,lines.get(0),swatchRowX+54,swatchRowY+54,0xFFFFFFFF,state.textDraft.shadow);
            // Render clickable 10-color swatches for TextDisplay!
            if (swatchRowX >= 0 && swatchRowY >= 0) {
                gg.drawString(font, "§7字色:", swatchRowX, swatchRowY + 2, 0xFF9FB4CC, false);
                for (int i = 0; i < TEXT_SWATCH_RGB.length; i++) {
                    int sx = swatchRowX + 32 + i * 21;
                    int sy = swatchRowY;
                    boolean sel = (state.displayTextColorIndex == i);
                    gg.fill(sx, sy, sx + 18, sy + 12, 0xFF000000 | TEXT_SWATCH_RGB[i]);
                    gg.renderOutline(sx, sy, 18, 12, sel ? 0xFFFFFFFF : 0x80202835);
                    if (sel) gg.renderOutline(sx - 1, sy - 1, 20, 14, 0xFF5AE2FF);
                }
            }
            int selCnt = state.selectedDisplayIds.size();
            String pickK = SculptKeybinds.shortNameOr(SculptKeybinds.SELECT_DISPLAY_ENTITY, "未绑");
            String line1 = selCnt > 0
                    ? "§a已选 " + selCnt + " 个实体 §7| Ctrl+C/X/V复移 | Alt+方向旋转"
                    : "§7对准实体按 [" + pickK + "] 选中 (仅在实体工坊显示绿框提示)";
            String line2 = "§7Shift+滚轮按步长移动   ·   Alt+滚轮缩放";
            gg.drawString(font, font.plainSubstrByWidth(line1, CENTER_W - 6), centerX + 3, top + PANEL_H - 27, 0xFF9FB4CC, false);
            gg.drawString(font, font.plainSubstrByWidth(line2, CENTER_W - 6), centerX + 3, top + PANEL_H - 16, 0xFF7D93AC, false);
        } else if (activeTab == 6 && state.lastBuildSubTab == 1 && state.displaySubMode == 1) {
            if (state.entityTemplates.isEmpty()) {
                gg.drawString(font, "§7暂无 .wsent 模板（选中实体后输入名称点「保存选中」）", centerX + 4, top + 168, 0xFF8899AA, false);
            }
        } else if (activeTab == 6 && state.lastBuildSubTab == 1 && state.displaySubMode == 2) {
            gg.fill(centerX + 3, top + PANEL_H - 30, centerX + CENTER_W - 3, top + PANEL_H - 29, applyUiAlpha(0x3B5572, Math.max(0.35f, cfg.uiAlpha)));
            String summary = formatPrimaryTransformSummary(state);
            net.minecraft.world.entity.Display prim = findPrimarySelectedDisplay(state);
            String line2 = prim != null
                    ? String.format(Locale.ROOT, "§7坐标 %.2f, %.2f, %.2f %s",
                            prim.getX(), prim.getY(), prim.getZ(),
                            state.hasCopiedDisplayTransform ? "§a| 已存变换" : "§7| Shift+滚轮微调")
                    : (state.hasCopiedDisplayTransform ? "§a已存变换 — 选中实体后点「套变换」" : "§7Shift+滚轮按视线微调 · Alt+滚轮缩放");
            gg.drawString(font, font.plainSubstrByWidth(summary, CENTER_W - 6), centerX + 3, top + PANEL_H - 27, 0xFFE0EEFF, false);
            gg.drawString(font, font.plainSubstrByWidth(line2, CENTER_W - 6), centerX + 3, top + PANEL_H - 17, 0xFF8EA4C0, false);
        } else if (activeTab == 6 && state.lastBuildSubTab == 1 && state.displaySubMode == 3) {
            gg.fill(centerX + 3, top + PANEL_H - 30, centerX + CENTER_W - 3, top + PANEL_H - 29, applyUiAlpha(0x3B5572, Math.max(0.35f, cfg.uiAlpha)));
            int selCnt = state.selectedDisplayIds.size();
            String s1 = selCnt > 0
                    ? "§a母体: 已选 " + selCnt + " 个实体 §7→ 生成 " + (selCnt * com.worldsculpt.common.QuickBuildUtil.spiralCopies(selCnt, state.displaySpiralCount)) + " 个并自动编组"
                    : "§e请先用选中键选好 1 个或多个展示实体作为螺旋母体";
            String s2 = (selCnt == 1 && state.pivot != 2 && Math.abs(state.displaySpiralRadiusOffset) < 0.05f)
                    ? "§e提示: 单实体想展开半径请调大「径偏」或切换「中心:准星心」"
                    : "§7开启 3D 预览可关闭面板环视效果 · 整组生成后支持同步微调与撤销";
            gg.drawString(font, font.plainSubstrByWidth(s1, CENTER_W - 6), centerX + 3, top + PANEL_H - 27, 0xFFE0EEFF, false);
            gg.drawString(font, font.plainSubstrByWidth(s2, CENTER_W - 6), centerX + 3, top + PANEL_H - 17, 0xFF8EA4C0, false);
        }

        MatTileHover hoveredMatTile = null;
        if (replaceGridX >= 0) {
            hoveredMatTile = renderMaterialIconGrid(gg, replaceGridX, replaceGridY, replaceGridRows,
                    state.scannedBlocks, false, mouseX, mouseY);
        } else if (repaintGridX >= 0) {
            hoveredMatTile = renderMaterialIconGrid(gg, repaintGridX, repaintGridY, repaintGridRows,
                    filteredRepaintMaterials(state), true, mouseX, mouseY);
        }

        BlockCatalog.BlockEntry hoveredEntry = hidePicker ? null : renderRightBlockSlots(gg, mouseX, mouseY);
        int hoveredMixIdx = findHoveredMixSlot(mouseX, mouseY);

        // Render all widgets with true 0-100% UI alpha (sleek dark-glass buttons + translucent slider + crisp text!)
        Tooltip hoveredWidgetTooltip = null;
        String hoveredHelp = null;
        float uiA = cfg.uiAlpha;
        for (net.minecraft.client.gui.components.Renderable r : this.renderables) {
            if (r instanceof UiAlphaSlider slider) {
                boolean hov = mouseX >= slider.getX() && mouseX < slider.getX() + slider.getWidth()
                        && mouseY >= slider.getY() && mouseY < slider.getY() + slider.getHeight();
                int sx = slider.getX(), sy = slider.getY(), sw = slider.getWidth(), sh = slider.getHeight();
                gg.fill(sx, sy, sx + sw, sy + sh, applyUiAlpha(hov ? 0x26384E : 0x162030, hov ? Math.min(1f, uiA + 0.30f) : uiA));
                int fillW = Math.max(0, Math.min(sw - 2, (int) Math.round((sw - 2) * uiA)));
                if (fillW > 0) {
                    gg.fill(sx + 1, sy + 1, sx + 1 + fillW, sy + sh - 1, 0x883A9EC8);
                }
                gg.renderOutline(sx, sy, sw, sh, hov ? 0xFF5AE2FF : applyUiAlpha(0x5A7C9E, Math.max(0.35f, uiA)));
                gg.drawCenteredString(font, slider.getMessage(), sx + sw / 2, sy + (sh - 8) / 2, 0xFFFFFFFF);
                if (hov && slider.getTooltip() != null) hoveredWidgetTooltip = slider.getTooltip();
            } else if (r instanceof ProjAlphaSlider pSlider) {
                boolean hov = mouseX >= pSlider.getX() && mouseX < pSlider.getX() + pSlider.getWidth()
                        && mouseY >= pSlider.getY() && mouseY < pSlider.getY() + pSlider.getHeight();
                int sx = pSlider.getX(), sy = pSlider.getY(), sw = pSlider.getWidth(), sh = pSlider.getHeight();
                float pA = Math.max(0f, Math.min(1f, ClientProjection.get().projectionAlpha));
                gg.fill(sx, sy, sx + sw, sy + sh, applyUiAlpha(hov ? 0x26384E : 0x162030, hov ? Math.min(1f, uiA + 0.30f) : uiA));
                int fillW = Math.max(0, Math.min(sw - 2, (int) Math.round((sw - 2) * pA)));
                if (fillW > 0) {
                    gg.fill(sx + 1, sy + 1, sx + 1 + fillW, sy + sh - 1, 0x883AA0D8);
                }
                gg.renderOutline(sx, sy, sw, sh, hov ? 0xFF5AE2FF : applyUiAlpha(0x5A7C9E, Math.max(0.35f, uiA)));
                gg.drawCenteredString(font, pSlider.getMessage(), sx + sw / 2, sy + (sh - 8) / 2, 0xFFFFFFFF);
                if (hov && pSlider.getTooltip() != null) hoveredWidgetTooltip = pSlider.getTooltip();
            } else if (r instanceof Button btn) {
                if (!btn.visible) continue;
                int bx = btn.getX(), by = btn.getY(), bw = btn.getWidth(), bh = btn.getHeight();
                boolean over=mouseX>=bx && mouseX<bx+bw && mouseY>=by && mouseY<by+bh;
                boolean hov=btn.active && over;
                boolean rail=toggles.containsKey(btn);
                boolean enabled=Boolean.TRUE.equals(toggles.get(btn));
                boolean tab=by==top+26 && bx>=centerX && bx<centerX+CENTER_W;
                boolean selected=tab && bx==activeTabX;
                boolean header=by<top+24;
                String raw=btn.getMessage().getString();
                boolean action=btn.active && !header && !rail && !tab && bh>=19 && bw>=110;
                int bg=hov ? 0x28495C : enabled || selected ? 0x164456 : action ? 0x204254 : 0x1C2C3E;
                if (btn.active && (hov || (!header && (!rail || enabled) && (!tab || selected))))
                    gg.fill(bx,by,bx+bw,by+bh,applyUiAlpha(bg,hov?1f:.94f));
                if (hov) gg.renderOutline(bx,by,bw,bh,0xFF72D9EC);
                if (rail) gg.fill(bx+2,by+4,bx+4,by+bh-4,enabled?0xFF66E4B0:0xFF4B6074);
                String plain=net.minecraft.ChatFormatting.stripFormatting(raw);
                if (plain==null) plain=raw;
                if (plain.startsWith("★ ")) plain=plain.substring(2);
                if (plain.startsWith("[") && plain.endsWith("]")) plain=plain.substring(1,plain.length()-1);
                int textCol=!btn.active ? 0xFF95AABC : enabled ? 0xFF99F1D2
                        : selected || raw.startsWith("§b") ? 0xFF9CE6F4 : raw.startsWith("§c") ? 0xFFFFA194
                        : raw.startsWith("§a") ? 0xFFA5E5BF : raw.startsWith("§e") || raw.startsWith("§6") ? 0xFFEFD397
                        : tab || rail ? 0xFFB6C8D9 : 0xFFE3EDF7;
                int max=bw-(rail?8:4);
                float fit=Math.min(1f,max/(float)Math.max(1,font.width(plain)));
                if (fit<.80f) {
                    if (over) hoveredHelp=plain;
                    fit=.80f;
                    plain=font.plainSubstrByWidth(plain,Math.max(0,(int)(max/fit)-font.width("…")))+"…";
                }
                gg.pose().pushPose();
                gg.pose().translate(bx+bw*.5f+(rail?2:0),by+bh*.5f,0);
                gg.pose().scale(fit,fit,1);
                gg.drawString(font,plain,-font.width(plain)/2,-4,textCol,uiA<.65f);
                gg.pose().popPose();
                if (over && help.containsKey(btn)) hoveredHelp=(hoveredHelp==null?"":hoveredHelp+"\n")+help.get(btn);
                if (over && btn.getTooltip() != null) hoveredWidgetTooltip = btn.getTooltip();
            } else if (r instanceof EditBox box) {
                box.render(gg,mouseX,mouseY,partialTick);
                if (box.isMouseOver(mouseX,mouseY) && limits.containsKey(box)) hoveredHelp=limits.get(box);
            } else {
                r.render(gg, mouseX, mouseY, partialTick);
            }
        }

        // Tooltip positioning uses the physical GUI dimensions. Undo compact-panel scaling here.
        gg.pose().scale(1/scaleUI,1/scaleUI,1);
        int tipX=Math.round(mouseX*scaleUI),tipY=Math.round(mouseY*scaleUI);
        if (stateNotice() && state.toastIsError && System.currentTimeMillis()<confirmLargeOpUntilMs) {
            renderHelp(gg,state.toastMessage,tipX,tipY);
        } else if (hoveredMatTile != null) {
            List<Component> lines = new ArrayList<>();
            lines.add(Component.literal("§f" + ClientState.getBlockDisplayName(hoveredMatTile.blockId())
                    + " §7×" + hoveredMatTile.count()));
            lines.add(Component.literal("§8" + hoveredMatTile.blockId()));
            if (hoveredMatTile.isRepaint()) {
                if (hoveredMatTile.presetTarget() != null && !hoveredMatTile.presetTarget().isEmpty()) {
                    lines.add(Component.literal("§b预设目标: §f" + ClientState.getBlockDisplayName(hoveredMatTile.presetTarget())));
                }
                lines.add(Component.literal("§a左键: 立刻换成「" + ClientState.getBlockDisplayName(paintTarget()) + "」"));
                lines.add(Component.literal("§e右键: 加入/移除批量换材预设 §7| 滚轮翻页"));
            } else {
                boolean picked = state.selectedReplaceSources.contains(hoveredMatTile.blockId());
                lines.add(Component.literal(picked ? "§a✓ 已勾选为待替换源方块（点击取消）" : "§e点击勾选为待替换源方块（可多选，滚轮翻页）"));
            }
            gg.renderTooltip(font, lines, java.util.Optional.empty(), tipX, tipY);
        } else if (hoveredEntry != null) {
            String pickTip = state.mixAppendMode
                    ? "§e左/右键: 直接加入混色"
                    : "§a左键单选 §7| §e右键加入混色";
            gg.renderTooltip(font, List.of(
                    Component.literal("§f" + hoveredEntry.displayName()),
                    Component.literal("§7" + hoveredEntry.id()),
                    Component.literal(pickTip)
            ), java.util.Optional.empty(), tipX, tipY);
        } else if (hoveredMixIdx >= 0 && hoveredMixIdx < state.activePattern.size()) {
            PaletteStorage.WeightedBlock wb = state.activePattern.get(hoveredMixIdx);
            gg.renderTooltip(font, List.of(
                    Component.literal("§f" + ClientState.getBlockDisplayName(wb.blockId)),
                    Component.literal("§b当前权重: " + formatStep(wb.weight) + " §7(滚轮步长: " + formatStep(state.mixWeightStep) + ")"),
                    Component.literal("§a悬停滚轮直接调权重 §7| 点下方「步:" + formatStep(state.mixWeightStep) + "」改步长")
            ), java.util.Optional.empty(), tipX, tipY);
        } else if (swatchRowX >= 0 && mouseX>=swatchRowX && mouseX<swatchRowX+240 && mouseY >= swatchRowY && mouseY <= swatchRowY + 12) {
            for (int i = 0; i < TEXT_SWATCH_RGB.length; i++) {
                int sx = swatchRowX + 32 + i * 21;
                if (mouseX >= sx && mouseX < sx + 18) {
                    gg.renderTooltip(font, Component.literal("选区或整句 · " + TEXT_SWATCH_NAMES[i]
                            + String.format(" (#%06X)", TEXT_SWATCH_RGB[i])), tipX, tipY);
                    break;
                }
            }
        } else if (swatchRowX>=0 && mouseX>=swatchRowX && mouseX<swatchRowX+240
                && mouseY>=swatchRowY+52 && mouseY<swatchRowY+63 && !state.textDraft.text().isEmpty()) {
            gg.renderTooltip(font,font.split(state.textDraft.preview(),Math.min(240,width-24)),tipX,tipY);
        } else if (hoveredHelp != null) {
            renderHelp(gg,hoveredHelp,tipX,tipY);
        } else if (hoveredWidgetTooltip != null) {
            gg.renderTooltip(font, hoveredWidgetTooltip.toCharSequence(Minecraft.getInstance()), tipX, tipY);
        }
    }

    private record MatTileHover(String blockId, long count, boolean isRepaint, @Nullable String presetTarget) {}

    @Nullable
    private MatTileHover renderMaterialIconGrid(GuiGraphics gg, int gx, int gy, int visibleRows,
                                                List<S2CSelectionScanPacket.BlockCount> list,
                                                boolean isRepaint, int mouseX, int mouseY) {
        ClientState state = ClientState.get();
        int gridW = MAT_GRID_COLS * MAT_TILE_W;
        int gridH = visibleRows * MAT_TILE_H;
        float ua = PaletteStorage.get().uiAlpha;
        gg.fill(gx - 1, gy - 1, gx + gridW + 1, gy + gridH + 1, applyUiAlpha(0x0B1018, 0.84f));
        gg.renderOutline(gx - 1, gy - 1, gridW + 2, gridH + 2, 0xFF233850);

        if (list.isEmpty()) {
            String emptyMsg = isRepaint
                    ? (repaintQuery.isEmpty() ? "§7当前剪贴板或投影为空，请先复制选区或载入蓝图" : "§7没有匹配「" + repaintQuery + "」的材质")
                    : "§7暂无扫描结果，请先框选区域后点「重扫选区」";
            gg.drawCenteredString(font, font.plainSubstrByWidth(emptyMsg, gridW - 8),
                    gx + gridW / 2, gy + gridH / 2 - 4, 0xFF8EA4C0);
            return null;
        }

        int totalRows = (list.size() + MAT_GRID_COLS - 1) / MAT_GRID_COLS;
        int maxScr = Math.max(0, totalRows - visibleRows);
        if (listScrollRow > maxScr) listScrollRow = maxScr;
        if (listScrollRow < 0) listScrollRow = 0;

        var preset = PaletteStorage.get().paintPreset;
        MatTileHover hovered = null;

        for (int r = 0; r < visibleRows; r++) {
            for (int c = 0; c < MAT_GRID_COLS; c++) {
                int idx = (listScrollRow + r) * MAT_GRID_COLS + c;
                if (idx >= list.size()) break;
                var bc = list.get(idx);
                int tx = gx + c * MAT_TILE_W + 1;
                int ty = gy + r * MAT_TILE_H + 1;
                int tw = MAT_TILE_W - 2;
                int th = MAT_TILE_H - 2;

                boolean hov = mouseX >= tx && mouseX < tx + tw && mouseY >= ty && mouseY < ty + th;
                boolean selected = isRepaint ? preset.containsKey(bc.blockId())
                        : state.selectedReplaceSources.contains(bc.blockId());
                String presetTarget = isRepaint ? preset.get(bc.blockId()) : null;

                int bgRgb = hov ? 0x2B425E : (selected ? (isRepaint ? 0x1A3648 : 0x193828) : 0x151D2B);
                float bgAlpha = hov ? Math.min(1f, ua + 0.32f) : (selected ? Math.min(1f, ua + 0.22f) : Math.max(0.42f, ua * 0.90f));
                gg.fill(tx, ty, tx + tw, ty + th, applyUiAlpha(bgRgb, bgAlpha));
                int borderCol = hov ? 0xFF5AE2FF : (selected ? (isRepaint ? 0xFF3BD4FF : 0xFF55FF88) : 0x55364C66);
                gg.renderOutline(tx, ty, tw, th, borderCol);

                Block blk = ClientState.getBlockById(bc.blockId());
                ItemStack icon = new ItemStack(blk.asItem());
                if (!icon.isEmpty()) {
                    gg.renderItem(icon, tx + (tw - 16) / 2, ty + 2);
                } else {
                    String shortNm = font.plainSubstrByWidth(ClientState.getBlockDisplayName(bc.blockId()), tw - 4);
                    gg.drawCenteredString(font, shortNm, tx + tw / 2, ty + 6, 0xFFB8CCE0);
                }

                // Target mini-dot indicator when queued in Global Repaint preset
                if (isRepaint && presetTarget != null) {
                    gg.fill(tx + tw - 7, ty + 1, tx + tw - 1, ty + 7, 0xFF3BD4FF);
                } else if (!isRepaint && selected) {
                    gg.fill(tx + tw - 7, ty + 1, tx + tw - 1, ty + 7, 0xFF55FF88);
                }

                // Compact count label centered at tile bottom
                String cnt = compactCount(bc.count());
                float fit = Math.min(0.85f, (tw - 3f) / Math.max(1, font.width(cnt)));
                gg.pose().pushPose();
                gg.pose().translate(tx + tw * 0.5f, ty + th - 6.5f, 200);
                gg.pose().scale(fit, fit, 1f);
                gg.drawString(font, cnt, -font.width(cnt) / 2, -4, selected ? 0xFFFFFFFF : 0xFFBFD4EC, true);
                gg.pose().popPose();

                if (hov) {
                    hovered = new MatTileHover(bc.blockId(), bc.count(), isRepaint, presetTarget);
                }
            }
        }

        // Thin vertical scrollbar indicator on right edge when scrollable
        if (maxScr > 0) {
            int barX = gx + gridW - 2;
            int thumbH = Math.max(12, gridH * visibleRows / totalRows);
            int thumbY = gy + (gridH - thumbH) * listScrollRow / maxScr;
            gg.fill(barX, gy, barX + 2, gy + gridH, 0x33203040);
            gg.fill(barX, thumbY, barX + 2, thumbY + thumbH, 0xCC5AE2FF);
        }

        // Bottom caption strip inside panel (count + scroll hint)
        String foot = "§7"+(!isRepaint && ClientState.get().scanSampled ? "估算 · " : "")
                + (!isRepaint && list.size()==64 ? "前 " : "共 ") + list.size() + " 种"
                + (maxScr > 0 ? (" · 滚轮翻页(" + (listScrollRow + 1) + "/" + (maxScr + 1) + ")") : "")
                + (isRepaint ? " · 左键直换/右键预设" : " · 点击多选");
        gg.drawString(font, font.plainSubstrByWidth(foot, gridW), gx, gy + gridH + 3, 0xFF8EA4C0, false);
        return hovered;
    }

    private int findHoveredMixSlot(int mx, int my) {
        if (hidePicker) return -1;
        int rx = rightX;
        int mixY = top + PANEL_H - 54;
        ClientState state = ClientState.get();
        for (int i = 0; i < state.activePattern.size() && i < 8; i++) {
            int sx = rx + i * 26;
            if (mx >= sx && mx < sx + 24 && my >= mixY && my < mixY + 27) return i;
        }
        return -1;
    }

    private BlockCatalog.BlockEntry renderRightBlockSlots(GuiGraphics gg, int mouseX, int mouseY) {
        BlockCatalog.BlockEntry hovered = null;
        int rx = rightX;
        ClientState state = ClientState.get();

        gg.drawString(font, "常用", rx, top + 48, 0xFF8EA4C0, false);
        int px = rx + 26;
        for (int i = 0; i < Math.min(8, pinnedBlocks.size()); i++) {
            BlockCatalog.BlockEntry e = pinnedBlocks.get(i);
            int sx = px + i * 23;
            int sy = top + 44;
            if (drawBlockSlot(gg, e, sx, sy, mouseX, mouseY)) hovered = e;
        }

        String strip=state.lastShowRelatedStrip ? "同系" : "最近";
        gg.drawString(font,strip+"   ·   匹配 "+filteredBlocks.size()+" 种",rx,top+67,0xFF9CB6C7,false);
        gg.fill(rx,top+101,rx+212,top+102,0x6045667D);
        for (int i = 0; i < Math.min(8, quickStripBlocks.size()); i++) {
            BlockCatalog.BlockEntry e = quickStripBlocks.get(i);
            int sx = rx + 3 + i * 26;
            int sy = top + 79;
            if (drawBlockSlot(gg, e, sx, sy, mouseX, mouseY)) hovered = e;
        }

        int gridY = top + 105;
        for (int r = 0; r < GRID_ROWS; r++) {
            for (int c = 0; c < GRID_COLS; c++) {
                int idx = (gridScrollRow + r) * GRID_COLS + c;
                if (idx >= filteredBlocks.size()) break;
                BlockCatalog.BlockEntry e = filteredBlocks.get(idx);
                int sx = rx + 3 + c * 26;
                int sy = gridY + r * SLOT_SIZE;
                if (drawBlockSlot(gg, e, sx, sy, mouseX, mouseY)) hovered = e;
            }
        }

        int maxRow=Math.max(0,(filteredBlocks.size()+GRID_COLS-1)/GRID_COLS-GRID_ROWS);
        if (maxRow>0) {
            int thumb=Math.max(8,108*GRID_ROWS/(GRID_ROWS+maxRow));
            int y=gridY+(108-thumb)*gridScrollRow/maxRow;
            gg.fill(rx+210,gridY,rx+212,gridY+108,0x55345668);
            gg.fill(rx+210,y,rx+212,y+thumb,0xFF6CBFD3);
        }
        int mixY = top + PANEL_H - 54;
        if (PaletteStorage.get().savedPalettes.isEmpty()) gg.drawString(font, state.activePattern.size() > 1
                ? "§b混色池(悬停滚轮调权 · 步" + formatStep(state.mixWeightStep) + "):"
                : "§7当前画材(右键或切「混合」混色):", rx, mixY - 11, 0xFF9FB4CC, false);

        double totalW = 0.0;
        for (PaletteStorage.WeightedBlock wb : state.activePattern) totalW += Math.max(0.1, wb.weight);
        for (int i = 0; i < state.activePattern.size() && i < 8; i++) {
            PaletteStorage.WeightedBlock wb = state.activePattern.get(i);
            int sx = rx + i * 26;
            boolean sel = (i == selectedMixSlot);
            gg.fill(sx, mixY, sx + 24, mixY + 27, applyUiAlpha(sel ? 0x284664 : 0x1A2230, sel ? Math.min(1f, PaletteStorage.get().uiAlpha + 0.25f) : 0.92f));
            gg.renderOutline(sx, mixY, 24, 27, sel ? 0xFF5AE2FF : applyUiAlpha(0x88AACC, Math.max(0.25f, PaletteStorage.get().uiAlpha * 0.7f)));
            Block b = ClientState.getBlockById(wb.blockId);
            ItemStack st = new ItemStack(b.asItem());
            if (!st.isEmpty()) gg.renderItem(st, sx + 4, mixY + 2);
            double pct = Math.max(0.1, wb.weight) * 100.0 / Math.max(0.1, totalW);
            String pctText = (pct < 10.0 && Math.abs(pct - Math.rint(pct)) >= 0.05)
                    ? String.format(Locale.ROOT, "%.1f%%", pct)
                    : (Math.round(pct) + "%");
            float fit = Math.min(1f, 22f / Math.max(1, font.width(pctText)));
            gg.pose().pushPose();
            gg.pose().translate(sx + 12f, mixY + 21.5f, 200);
            gg.pose().scale(fit, fit, 1f);
            gg.drawString(font, pctText, -font.width(pctText) / 2, -4, 0xFFBFD4EC, false);
            gg.pose().popPose();
        }

        return hovered;
    }

    private boolean drawBlockSlot(GuiGraphics gg, BlockCatalog.BlockEntry e, int sx, int sy, int mx, int my) {
        boolean hov = mx >= sx && mx < sx + 20 && my >= sy && my < sy + 20;
        float ua = PaletteStorage.get().uiAlpha;
        gg.fill(sx, sy, sx + 20, sy + 20, applyUiAlpha(hov ? 0x2B3E5A : 0x1B2332, hov ? Math.min(1f, ua + 0.30f) : 0.90f));
        if (hov) gg.renderOutline(sx, sy, 20, 20, 0xFF5AE2FF);
        if (!e.icon().isEmpty()) {
            gg.renderItem(e.icon(), sx + 2, sy + 2);
        } else if (e.block() == Blocks.AIR) {
            gg.drawCenteredString(font, "空", sx + 10, sy + 6, 0xFF8EA4C0);
        }
        return hov;
    }

    // ==================== MOUSE CLICK, SCROLL & KEYBOARD HANDLING ====================

    private void exitToolMode() {
        ClientState.get().exitToolMode();
        onClose();
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (button>1 && !isAnyEditBoxFocused() && SculptKeybinds.EXIT_MODE.matchesMouse(button)) {
            exitToolMode();
            return true;
        }
        mouseX/=scaleUI; mouseY/=scaleUI;
        if (PaletteStorage.get().peekToggleMode && SculptKeybinds.PEEK_HIDE_UI.matchesMouse(button)) {
            peekHidden = !peekHidden;
            return true;
        }
        if (peekHidden) return true;

        if (button != 0 && button != 1 && SculptKeybinds.OPEN_GUI.matchesMouse(button)) {
            onClose();
            return true;
        }

        int mx = (int) mouseX, my = (int) mouseY;
        ClientState state = ClientState.get();

        // Click on Replace 3D icon grid
        if ((button == 0 || button == 1) && replaceGridX >= 0) {
            int idx = hitMaterialGridIndex(mx, my, replaceGridX, replaceGridY, replaceGridRows, state.scannedBlocks.size());
            if (idx >= 0) {
                String id = state.scannedBlocks.get(idx).blockId();
                state.replaceTargetsChanged=false;
                if (!state.selectedReplaceSources.add(id)) state.selectedReplaceSources.remove(id);
                rebuildWidgetsForTab();
                return true;
            }
        }
        // Click on Global Repaint 3D icon grid (Left = instant swap to right picker block, Right = toggle batch preset)
        if ((button == 0 || button == 1) && repaintGridX >= 0) {
            List<S2CSelectionScanPacket.BlockCount> list = filteredRepaintMaterials(state);
            int idx = hitMaterialGridIndex(mx, my, repaintGridX, repaintGridY, repaintGridRows, list.size());
            if (idx >= 0) {
                String id = list.get(idx).blockId();
                if (button == 0) {
                    paint(java.util.Map.of(id, paintTarget()), false, false);
                } else {
                    var preset = PaletteStorage.get().paintPreset;
                    if (preset.containsKey(id)) preset.remove(id);
                    else preset.put(id, paintTarget());
                    PaletteStorage.save();
                    rebuildWidgetsForTab();
                }
                return true;
            }
        }

        // Click on TextDisplay color swatches
        if (button == 0 && swatchRowX >= 0 && my >= swatchRowY && my <= swatchRowY + 12) {
            for (int i = 0; i < TEXT_SWATCH_RGB.length; i++) {
                int sx = swatchRowX + 32 + i * 21;
                if (mx >= sx && mx < sx + 18) {
                    state.displayTextColorIndex = i;
                    int rgb = TEXT_SWATCH_RGB[i];
                    state.textDraft.apply(draftInput.getCursorPosition(),draftInput.anchor,s->s.withColor(rgb));
                    state.showToast("文字颜色已选: " + TEXT_SWATCH_NAMES[i], false);
                    return true;
                }
            }
        }

        if (hidePicker) return super.mouseClicked(mouseX,mouseY,button);
        int rx = rightX;
        int px = rx + 26;
        for (int i = 0; i < Math.min(8, pinnedBlocks.size()); i++) {
            if (hitSlot(mx, my, px + i * 23, top + 44)) {
                onPickBlock(pinnedBlocks.get(i), button);
                return true;
            }
        }
        for (int i = 0; i < Math.min(8, quickStripBlocks.size()); i++) {
            if (hitSlot(mx, my, rx + 3 + i * 26, top + 79)) {
                onPickBlock(quickStripBlocks.get(i), button);
                return true;
            }
        }
        int gridY = top + 105;
        for (int r = 0; r < GRID_ROWS; r++) {
            for (int c = 0; c < GRID_COLS; c++) {
                int idx = (gridScrollRow + r) * GRID_COLS + c;
                if (idx >= filteredBlocks.size()) break;
                if (hitSlot(mx, my, rx + 3 + c * 26, gridY + r * SLOT_SIZE)) {
                    onPickBlock(filteredBlocks.get(idx), button);
                    return true;
                }
            }
        }
        int hovMix = findHoveredMixSlot(mx, my);
        if (hovMix >= 0) {
            selectedMixSlot = hovMix;
            return true;
        }
        return super.mouseClicked(mouseX, mouseY, button);
    }

    private int hitMaterialGridIndex(int mx, int my, int gx, int gy, int rows, int size) {
        int gridW = MAT_GRID_COLS * MAT_TILE_W;
        int gridH = rows * MAT_TILE_H;
        if (mx < gx || mx >= gx + gridW || my < gy || my >= gy + gridH) return -1;
        int col = (mx - gx) / MAT_TILE_W;
        int row = (my - gy) / MAT_TILE_H;
        int idx = (listScrollRow + row) * MAT_GRID_COLS + col;
        return (idx >= 0 && idx < size) ? idx : -1;
    }

    private boolean hitSlot(int mx, int my, int sx, int sy) {
        return mx >= sx && mx < sx + 20 && my >= sy && my < sy + 20;
    }

    private void onPickBlock(BlockCatalog.BlockEntry entry, int button) {
        ClientState state = ClientState.get();
        if (button == 1 || state.mixAppendMode) {
            if (state.activePattern.size()>=8 && state.activePattern.stream().noneMatch(w -> w.blockId.equals(entry.id()))) {
                state.showToast("混色池最多 8 种，请先移除一种",true);
                return;
            }
            state.addOrIncrementBlock(entry.id());
            for (int i=0;i<state.activePattern.size();i++)
                if (state.activePattern.get(i).blockId.equals(entry.id())) selectedMixSlot=i;
            state.showToast("已加入混色: " + entry.displayName() + " (" + state.activePattern.size() + "种)", false);
        } else {
            state.setSingleBlock(entry.id());
            selectedMixSlot = 0;
        }
        refreshCatalog();
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double delta) {
        mouseX/=scaleUI; mouseY/=scaleUI;
        if (peekHidden) return true;
        ClientState st = ClientState.get();
        int hovMix = findHoveredMixSlot((int) mouseX, (int) mouseY);
        if (hovMix >= 0) {
            selectedMixSlot = hovMix;
            adjustSelectedMixWeight(delta > 0 ? st.mixWeightStep : -st.mixWeightStep);
            return true;
        }

        int dir = delta > 0 ? -1 : 1;
        if (!hidePicker && mouseX >= rightX && mouseX < rightX+RIGHT_W && mouseY>=top+100 && mouseY<top+215) {
            int maxScroll = Math.max(0, (int) Math.ceil(filteredBlocks.size() / (double) GRID_COLS) - GRID_ROWS);
            gridScrollRow = Math.max(0, Math.min(maxScroll, gridScrollRow + dir));
            return true;
        }
        if (mouseX<centerX || mouseX>=centerX+CENTER_W || mouseY<top+49 || mouseY>=top+PANEL_H) return false;
        if (activeTab==0 && showHistoryPopup) {
            historyOffset=Math.max(0,Math.min(st.historyEntries.size()-8,historyOffset+dir));
            rebuildWidgetsForTab();
            return true;
        }
        if (replaceGridX >= 0) {
            int totalRows = (st.scannedBlocks.size() + MAT_GRID_COLS - 1) / MAT_GRID_COLS;
            int maxScr = Math.max(0, totalRows - replaceGridRows);
            listScrollRow = Math.max(0, Math.min(maxScr, listScrollRow + dir));
            return true;
        }
        if (repaintGridX >= 0) {
            int totalRows = (filteredRepaintMaterials(st).size() + MAT_GRID_COLS - 1) / MAT_GRID_COLS;
            int maxScr = Math.max(0, totalRows - repaintGridRows);
            listScrollRow = Math.max(0, Math.min(maxScr, listScrollRow + dir));
            return true;
        }
        if (activeTab == 2 || (activeTab == 6 && (st.lastBuildSubTab == 2 || (st.lastBuildSubTab == 1 && st.displaySubMode == 1)))) {
            listScrollRow = Math.max(0, listScrollRow + dir);
            rebuildWidgetsForTab();
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, delta);
    }

    private boolean isAnyEditBoxFocused() {
        for (EditBox box : allEditBoxes) {
            if (box != null && box.isFocused()) return true;
        }
        return false;
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (!isAnyEditBoxFocused()) {
            if (!SculptKeybinds.EXIT_MODE.isUnbound() && SculptKeybinds.EXIT_MODE.matches(keyCode,scanCode)) {
                exitToolMode();
                return true;
            }
            if (PaletteStorage.get().peekToggleMode && SculptKeybinds.PEEK_HIDE_UI.matches(keyCode, scanCode)) {
                peekHidden = !peekHidden;
                return true;
            }
            if (SculptKeybinds.OPEN_GUI.matches(keyCode, scanCode)) {
                onClose();
                return true;
            }
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
