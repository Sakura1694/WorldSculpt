package com.worldsculpt.client.gui;

import com.worldsculpt.client.ClientProjection;
import com.worldsculpt.client.ClientState;
import com.worldsculpt.client.PaletteStorage;
import com.worldsculpt.client.SculptKeybinds;
import com.worldsculpt.common.DeformUtil;
import com.worldsculpt.common.GeometryParams;
import com.worldsculpt.common.ShatterUtil;
import com.worldsculpt.network.C2SActionPacket;
import com.worldsculpt.network.S2CSelectionScanPacket;
import com.worldsculpt.network.SculptNetwork;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.Display;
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
 * Unified dark-slate glass (#141923 + #5AE2FF) workbench for WorldSculpt v1.3.0.
 * - Full sub-tab state persistence across screen reopens
 * - Clear visual divider between category tabs and functional workspace
 * - Native .schem + .litematic blueprint library browser
 * - Multi-select Display Entity Studio (replace block/item, linked barrier collision, batch transform, cut/copy/paste)
 */
public class WorldSculptScreen extends Screen {
    private static final int RAIL_W = 36;
    private static final int CENTER_W = 244;
    private static final int RIGHT_W = 216;
    private static final int PANEL_W = RAIL_W + CENTER_W + RIGHT_W + 18; // 514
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

    private final List<RailButtonInfo> railButtons = new ArrayList<>();
    private record RailButtonInfo(int x, int y, int w, int h, String tooltip) {}

    private final List<SubMenuBar> subMenuBars = new ArrayList<>();
    private record SubMenuBar(int level, int stripY, int stripH, int activeX, int activeW) {}

    private void addSubMenuBar(int level, int stripY, int stripH, int activeX, int activeW) {
        subMenuBars.add(new SubMenuBar(level, stripY, stripH, activeX, activeW));
    }

    /** Clips EditBox hint text strictly inside box width so vanilla MC 1.20.1 never draws overflow onto adjacent buttons. */
    private void setClippedHint(EditBox box, String rawHint) {
        int maxW = Math.max(24, box.getWidth() - 10);
        String clipped = font.plainSubstrByWidth(rawHint, maxW);
        box.setHint(Component.literal(clipped));
    }

    public WorldSculptScreen() {
        super(Component.literal("塑界工坊 WorldSculpt"));
        this.activeTab = Math.max(0, Math.min(6, ClientState.get().lastTab));
    }

    @Override
    protected void init() {
        super.init();
        this.left = Math.max(4, (this.width - PANEL_W) / 2);
        this.top = Math.max(4, (this.height - PANEL_H) / 2);
        this.centerX = this.left + RAIL_W + 6;
        this.rightX = this.centerX + CENTER_W + 8;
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
        if (tab == 1 && ClientState.get().hasSelection) {
            SculptNetwork.sendToServer(C2SActionPacket.simple(C2SActionPacket.ActionType.SCAN_SELECTION));
        }
        if (tab == 2) {
            SculptNetwork.sendToServer(C2SActionPacket.simple(C2SActionPacket.ActionType.SCHEM_LIST));
        }
        if (tab == 4 && ClientState.get().hasSelection) {
            SculptNetwork.sendToServer(C2SActionPacket.simple(C2SActionPacket.ActionType.REQUEST_SEL_SNAPSHOT));
        }
        rebuildWidgetsForTab();
    }

    private void rebuildWidgetsForTab() {
        clearWidgets();
        railButtons.clear();
        subMenuBars.clear();
        allEditBoxes.clear();
        searchBox = null;
        swatchRowX = -1;
        swatchRowY = -1;
        ClientState state = ClientState.get();

        // === TOP HEADER BAR ===
        int hdrY = top + 5;
        GameType curGm = Minecraft.getInstance().gameMode != null ? Minecraft.getInstance().gameMode.getPlayerMode() : null;
        addRenderableWidget(Button.builder(Component.literal(curGm == GameType.SURVIVAL ? "§a生存" : "生存"), b -> sendGamemode(0))
                .bounds(left + 58, hdrY, 26, 16).build());
        addRenderableWidget(Button.builder(Component.literal(curGm == GameType.CREATIVE ? "§a创造" : "创造"), b -> sendGamemode(1))
                .bounds(left + 86, hdrY, 26, 16).build());
        addRenderableWidget(Button.builder(Component.literal(curGm == GameType.SPECTATOR ? "§a旁观" : "旁观"), b -> sendGamemode(3))
                .bounds(left + 114, hdrY, 26, 16).build());

        String[] prevLabels = {"预:纹+框", "预:真纹理", "预:仅外框", "预:关闭"};
        int pq = Math.floorMod(PaletteStorage.get().previewQuality, 4);
        addRenderableWidget(Button.builder(Component.literal("§b" + prevLabels[pq]), b -> {
            PaletteStorage.get().previewQuality = (PaletteStorage.get().previewQuality + 1) % 4;
            PaletteStorage.save();
            state.markBlueprintDirty();
            state.markLiveDirty();
            rebuildWidgetsForTab();
        }).bounds(left + PANEL_W - 328, hdrY, 54, 16).build());

        addRenderableWidget(Button.builder(Component.literal("白天"), b -> sendWorldCtrl("day"))
                .bounds(left + PANEL_W - 272, hdrY, 26, 16).build());
        addRenderableWidget(Button.builder(Component.literal("晴天"), b -> sendWorldCtrl("clear"))
                .bounds(left + PANEL_W - 244, hdrY, 26, 16).build());

        addRenderableWidget(Button.builder(Component.literal("§eHUD编辑"), b ->
                Minecraft.getInstance().setScreen(new HudEditorScreen(this)))
                .bounds(left + PANEL_W - 216, hdrY, 48, 16).build());

        addRenderableWidget(Button.builder(Component.literal("撤销"), b ->
                SculptNetwork.sendToServer(C2SActionPacket.simple(C2SActionPacket.ActionType.UNDO)))
                .bounds(left + PANEL_W - 166, hdrY, 28, 16).build());
        addRenderableWidget(Button.builder(Component.literal("重做"), b ->
                SculptNetwork.sendToServer(C2SActionPacket.simple(C2SActionPacket.ActionType.REDO)))
                .bounds(left + PANEL_W - 136, hdrY, 28, 16).build());
        addRenderableWidget(Button.builder(Component.literal("清选区"), b ->
                SculptNetwork.sendToServer(C2SActionPacket.simple(C2SActionPacket.ActionType.DESELECT)))
                .bounds(left + PANEL_W - 106, hdrY, 38, 16).build());
        addRenderableWidget(Button.builder(Component.literal("退出模式"), b -> {
            state.toolMode = ClientState.ToolMode.NORMAL;
            state.showToast("已回到常规建造模式", false);
            onClose();
        }).bounds(left + PANEL_W - 66, hdrY, 46, 16).build());
        addRenderableWidget(Button.builder(Component.literal("×"), b -> onClose())
                .bounds(left + PANEL_W - 18, hdrY, 14, 16).build());

        // === FAR-LEFT AXIOM-STYLE 9 CAPABILITY RAIL ===
        buildLeftCapabilityRail(state);

        // === 7 CENTER CATEGORY TABS (CLEARLY SEPARATED FROM WORKSPACE BELOW) ===
        String[] tabNames = {"选区", "替换", "蓝图", "几何", "阵列", "笔刷", "建造"};
        int tabW = 33;
        for (int i = 0; i < tabNames.length; i++) {
            final int idx = i;
            String lbl = (i == activeTab ? "§b§l" + tabNames[i] : "§7" + tabNames[i]);
            addRenderableWidget(Button.builder(Component.literal(lbl), b -> switchTab(idx))
                    .bounds(centerX + i * (tabW + 2), top + 26, tabW, 17).build());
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
        buildRightBlockPicker(state);
    }

    // ==================== FAR-LEFT 9 CAPABILITY RAIL ====================

    private void buildLeftCapabilityRail(ClientState s) {
        int rx = left + 4;
        int ry = top + 28;
        String noclipK = SculptKeybinds.shortName(SculptKeybinds.TOGGLE_NOCLIP);
        String repK = SculptKeybinds.shortName(SculptKeybinds.TOGGLE_REPLACE);
        String attrK = SculptKeybinds.shortName(SculptKeybinds.EDIT_ATTRIBUTES);

        addRailToggle(rx, ry + 0 * 25, "穿块", s.caps.noClip,
                "穿块飞行 (No Clip): 创造飞行时直接穿过方块" + (noclipK.isEmpty() ? "" : " [" + noclipK + "]"), () -> {
            s.caps.noClip = !s.caps.noClip; s.pushCapabilitiesToServer(s.caps.noClip ? "开启穿块飞行" : "关闭穿块飞行");
        });
        addRailToggle(rx, ry + 1 * 25, "凌空", s.caps.angelPlacement,
                "凌空放置 (Angel): 准星对空气也能在半空放置方块", () -> {
            s.caps.angelPlacement = !s.caps.angelPlacement; s.pushCapabilitiesToServer(s.caps.angelPlacement ? "开启凌空放置" : "关闭凌空放置");
        });
        addRailToggle(rx, ry + 2 * 25, "速放", s.caps.fastPlace,
                "快速放置 (Fast Place): 取消右键连放冷却", () -> {
            s.caps.fastPlace = !s.caps.fastPlace; s.pushCapabilitiesToServer(s.caps.fastPlace ? "开启快速放置" : "关闭快速放置");
        });
        addRailToggle(rx, ry + 3 * 25, "长手", s.caps.infiniteReach,
                "无限手长 (Infinite Reach): 远距离放置与破坏 (" + s.caps.reachDistance + "格)", () -> {
            s.caps.infiniteReach = !s.caps.infiniteReach; s.pushCapabilitiesToServer(s.caps.infiniteReach ? "开启无限手长" : "关闭无限手长");
        });
        addRailToggle(rx, ry + 4 * 25, "微调", s.caps.tinker,
                "方块微调 (Tinker): 右键直接循环方块朝向/半砖/连接属性", () -> {
            s.caps.tinker = !s.caps.tinker; s.pushCapabilitiesToServer(s.caps.tinker ? "开启方块微调" : "关闭方块微调");
        });
        addRailToggle(rx, ry + 5 * 25, "禁更", s.caps.noUpdates,
                "禁止更新 (No Updates): 放置/破坏不触发水、沙子、红石与栅栏联动", () -> {
            s.caps.noUpdates = !s.caps.noUpdates; s.pushCapabilitiesToServer(s.caps.noUpdates ? "开启禁止方块更新" : "关闭禁止方块更新");
        });
        addRailToggle(rx, ry + 6 * 25, "强放", s.caps.forcePlace,
                "强制放置 (Force Place): 无视依附限制强行放置方块", () -> {
            s.caps.forcePlace = !s.caps.forcePlace; s.pushCapabilitiesToServer(s.caps.forcePlace ? "开启强制放置" : "关闭强制放置");
        });
        addRailToggle(rx, ry + 7 * 25, "替换", s.caps.replaceMode,
                "替换模式 (Replace Mode): 右键方块直接替换材质并继承朝向" + (repK.isEmpty() ? "" : " [" + repK + "]"), () -> {
            s.caps.replaceMode = !s.caps.replaceMode; s.pushCapabilitiesToServer(s.caps.replaceMode ? "开启替换模式" : "关闭替换模式");
        });
        addRailToggle(rx, ry + 8 * 25, "推土", s.caps.bulldozer,
                "推土机 (Bulldozer): 按住左键蓄力后高速连拆前方方块", () -> {
            s.caps.bulldozer = !s.caps.bulldozer; s.pushCapabilitiesToServer(s.caps.bulldozer ? "开启推土机" : "关闭推土机");
        });
        addRailToggle(rx, ry + 9 * 25 + 3, "属性", false,
                "编辑方块属性（支持单格或选区批量修改）" + (attrK.isEmpty() ? "" : " [" + attrK + "]"), () -> {
            BlockHitResult hit = ClientState.raytraceBlock(32.0);
            if (hit != null || s.hasSelection) {
                if (s.hasSelection) SculptNetwork.sendToServer(C2SActionPacket.simple(C2SActionPacket.ActionType.SCAN_SELECTION_ATTRS));
                Minecraft.getInstance().setScreen(new BlockAttributeScreen(hit != null ? hit.getBlockPos() : null, hit == null && s.hasSelection));
            } else {
                ClientState.get().showToast("请先对准方块或框选区域", true);
            }
        });
    }

    private void addRailToggle(int x, int y, String label, boolean on, String tooltip, Runnable onClick) {
        String txt = (on ? "§a" : "§7") + label;
        addRenderableWidget(Button.builder(Component.literal(txt), b -> {
            onClick.run();
            rebuildWidgetsForTab();
        }).bounds(x, y, 30, 22).build());
        railButtons.add(new RailButtonInfo(x, y, 30, 22, tooltip));
    }

    // ==================== TAB 0: MULTI-SHAPE SELECTION & REGION OPS ====================

    private void buildRegionTab(int lx, int ly, ClientState state) {
        int cw = CENTER_W - 4; // 240
        // Row 1 (Level-2 Sub-menu): 6 Selection Shapes
        String[] shapes = {"长方", "多边", "凸体", "椭球", "圆柱", "魔棒"};
        int activeShape = Math.max(0, Math.min(5, state.selectionShape));
        addSubMenuBar(2, ly, 16, lx + activeShape * 40, 38);
        for (int i = 0; i < 6; i++) {
            final int sh = i;
            String lbl = (state.selectionShape == i ? "§b" : "") + shapes[i];
            addRenderableWidget(Button.builder(Component.literal(lbl), b -> {
                CompoundTag t = new CompoundTag();
                t.putInt("shape", sh);
                SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.SET_SELECTION_SHAPE, t));
                state.selectionShape = sh;
                state.toolMode = ClientState.ToolMode.SELECTION;
                rebuildWidgetsForTab();
            }).bounds(lx + i * 40, ly, 38, 16).build());
        }

        // Row 2: Enter Selection Mode + Undo Last Point + History
        int r2y = ly + 23;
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

        addRenderableWidget(Button.builder(Component.literal(showHistoryPopup ? "§e返回操作" : "历史(" + state.historyEntries.size() + ")"), b -> {
            showHistoryPopup = !showHistoryPopup;
            rebuildWidgetsForTab();
        }).bounds(lx + 168, r2y, 72, 16).build());

        if (showHistoryPopup) return;

        int rowY = ly + 42;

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

            rowY += 20;
        }

        // Fill | Clear | Walls | Hollow Faces
        addRenderableWidget(Button.builder(Component.literal("§a填充"), b -> {
            SculptNetwork.sendToServer(C2SActionPacket.withPattern(C2SActionPacket.ActionType.FILL, state.buildPatternString()));
            onClose();
        }).bounds(lx, rowY, 58, 18).build());
        addRenderableWidget(Button.builder(Component.literal("§c清空"), b -> {
            SculptNetwork.sendToServer(C2SActionPacket.simple(C2SActionPacket.ActionType.CLEAR));
            onClose();
        }).bounds(lx + 61, rowY, 58, 18).build());
        addRenderableWidget(Button.builder(Component.literal("四面墙"), b -> {
            SculptNetwork.sendToServer(C2SActionPacket.withPattern(C2SActionPacket.ActionType.WALLS, state.buildPatternString()));
            onClose();
        }).bounds(lx + 122, rowY, 58, 18).build());
        addRenderableWidget(Button.builder(Component.literal("空心壳"), b -> {
            SculptNetwork.sendToServer(C2SActionPacket.withPattern(C2SActionPacket.ActionType.FACES, state.buildPatternString()));
            onClose();
        }).bounds(lx + 183, rowY, 57, 18).build());

        // Frame | Regen | Smooth with customizable iteration count input!
        rowY += 21;
        addRenderableWidget(Button.builder(Component.literal("§b棱边框架"), b -> {
            SculptNetwork.sendToServer(C2SActionPacket.withPattern(C2SActionPacket.ActionType.FRAME, state.buildPatternString()));
            onClose();
        }).bounds(lx, rowY, 64, 18).build());
        addRenderableWidget(Button.builder(Component.literal("§e重生成(Regen)"), b -> {
            SculptNetwork.sendToServer(C2SActionPacket.simple(C2SActionPacket.ActionType.REGEN));
            onClose();
        }).bounds(lx + 67, rowY, 86, 18).build());
        addCompactNumberBox(lx + 156, rowY + 1, 28, 16, state.smoothIterations, 1, 20, v -> state.smoothIterations = v);
        addRenderableWidget(Button.builder(Component.literal("次平滑"), b -> {
            CompoundTag t = new CompoundTag(); t.putInt("iter", state.smoothIterations);
            SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.SMOOTH, t));
            onClose();
        }).bounds(lx + 186, rowY, 54, 18).build());

        // Stack: Direct numeric EditBox + 3D Preview Stack (removed -/+ and removed 立即堆叠 per user request!)
        rowY += 21;
        addRenderableWidget(Button.builder(Component.literal("§7堆叠次数:"), b -> {}).bounds(lx, rowY, 56, 17).build()).active = false;
        addCompactNumberBox(lx + 58, rowY + 1, 38, 16, state.stackCount, 1, 64, v -> {
            state.stackCount = v;
            state.markLiveDirty();
        });
        addRenderableWidget(Button.builder(Component.literal("§d★ 3D 预览堆叠"), b -> {
            state.liveSubMode = ClientState.LiveSubMode.STACK;
            state.toolMode = ClientState.ToolMode.LIVE_PREVIEW;
            SculptNetwork.sendToServer(C2SActionPacket.simple(C2SActionPacket.ActionType.REQUEST_SEL_SNAPSHOT));
            state.showToast("进入堆叠 3D 预览（右键确认 / Shift+滚轮改次数）", false);
            onClose();
        }).bounds(lx + 100, rowY, 140, 18).build());

        // Searchable Biome Picker + Apply Biome + Batch Edit Block Attributes
        rowY += 21;
        String biomeLabel = getBiomeDisplayName(state.selectedBiome);
        String shortBiome = font.plainSubstrByWidth(biomeLabel, 78);
        addRenderableWidget(Button.builder(Component.literal("群系:" + shortBiome), b ->
                Minecraft.getInstance().setScreen(new BiomePickerScreen(this)))
                .bounds(lx, rowY, 114, 18).build());
        addRenderableWidget(Button.builder(Component.literal("设群系"), b -> {
            CompoundTag t = new CompoundTag(); t.putString("biome", state.selectedBiome);
            SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.SET_BIOME, t));
            onClose();
        }).bounds(lx + 117, rowY, 50, 18).build());
        addRenderableWidget(Button.builder(Component.literal("§b批量改属性"), b -> {
            if (!state.hasSelection) {
                state.showToast("请先框选区域再批量改属性", true);
                return;
            }
            SculptNetwork.sendToServer(C2SActionPacket.simple(C2SActionPacket.ActionType.SCAN_SELECTION_ATTRS));
            Minecraft.getInstance().setScreen(new BlockAttributeScreen(null, true));
        }).bounds(lx + 170, rowY, 70, 18).build());

        // 6-direction Expand / Contract / Shift (persisted adjustMode + direct step input!)
        rowY += 22;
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
            }).bounds(lx + (i % 3) * 81, dy + (i / 3) * 19, 78, 17).build());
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

    private void buildReplaceTab(int lx, int ly, ClientState state) {
        addSubMenuBar(2, ly, 18, 0, 0);
        addRenderableWidget(Button.builder(Component.literal("重扫选区"), b ->
                SculptNetwork.sendToServer(C2SActionPacket.simple(C2SActionPacket.ActionType.SCAN_SELECTION)))
                .bounds(lx, ly, 68, 18).build());
        addRenderableWidget(Button.builder(Component.literal("清空勾选"), b -> {
            state.selectedReplaceSources.clear();
            rebuildWidgetsForTab();
        }).bounds(lx + 71, ly, 64, 18).build());
        addRenderableWidget(Button.builder(Component.literal(state.replacePreserveStates ? "§a保留朝向/状态✓" : "§7保留朝向/状态:关"), b -> {
            state.replacePreserveStates = !state.replacePreserveStates;
            rebuildWidgetsForTab();
        }).bounds(lx + 138, ly, 102, 18).build());

        int visibleRows = 8;
        int maxScr = Math.max(0, state.scannedBlocks.size() - visibleRows);
        listScrollRow = Math.max(0, Math.min(maxScr, listScrollRow));

        for (int i = 0; i < visibleRows; i++) {
            int idx = listScrollRow + i;
            if (idx >= state.scannedBlocks.size()) break;
            S2CSelectionScanPacket.BlockCount bc = state.scannedBlocks.get(idx);
            boolean sel = state.selectedReplaceSources.contains(bc.blockId());
            String name = ClientState.getBlockDisplayName(bc.blockId());
            String txt = (sel ? "§a[✓] " : "§7[ ] ") + name + " (" + bc.count() + ")";
            addRenderableWidget(Button.builder(Component.literal(txt), b -> {
                if (state.selectedReplaceSources.contains(bc.blockId())) state.selectedReplaceSources.remove(bc.blockId());
                else state.selectedReplaceSources.add(bc.blockId());
                rebuildWidgetsForTab();
            }).bounds(lx, ly + 25 + i * 20, 240, 18).build());
        }

        String repLbl = state.selectedReplaceSources.isEmpty()
                ? "§e替换全部非空气 → 右侧材质"
                : "§a替换已选(" + state.selectedReplaceSources.size() + "种) → 右侧材质";
        addRenderableWidget(Button.builder(Component.literal(repLbl), b -> {
            String fromMask = String.join(",", state.selectedReplaceSources);
            CompoundTag t = new CompoundTag();
            t.putString("from", fromMask);
            t.putString("to", state.buildPatternString());
            t.putBoolean("preserveStates", state.replacePreserveStates);
            SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.REPLACE, t));
            onClose();
        }).bounds(lx, ly + 204, 240, 20).build());
    }

    // ==================== TAB 2: COPY, CUT-MOVE & .SCHEM/.LITEMATIC BLUEPRINT LIBRARY ====================

    private void buildBlueprintTab(int lx, int ly, ClientState state) {
        ClientProjection proj = ClientProjection.get();
        int sub = Math.floorMod(state.lastBlueprintSubTab, 2);
        addSubMenuBar(2, ly, 17, sub == 0 ? lx : lx + 122, 118);

        addRenderableWidget(Button.builder(Component.literal(sub == 0 ? "§b[粘贴与蓝图库]" : "粘贴与蓝图库"), b -> {
            state.lastBlueprintSubTab = 0;
            listScrollRow = 0;
            rebuildWidgetsForTab();
        }).bounds(lx, ly, 118, 17).build());
        String projTabLbl = proj.active ? (sub == 1 ? "§b[蓝图投影 ●]" : "§a蓝图投影 ●") : (sub == 1 ? "§b[蓝图投影]" : "蓝图投影");
        addRenderableWidget(Button.builder(Component.literal(projTabLbl), b -> {
            state.lastBlueprintSubTab = 1;
            rebuildWidgetsForTab();
        }).bounds(lx + 122, ly, 118, 17).build());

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

            addRenderableWidget(Button.builder(Component.literal(state.randomStampRotate ? "随机转:开" : "随机转:关"), b -> {
                state.randomStampRotate = !state.randomStampRotate; rebuildWidgetsForTab();
            }).bounds(lx, ly + 204, 76, 19).build());
            addRenderableWidget(Button.builder(Component.literal("§a启动随机盖章(" + state.randomStampSelection.size() + "个)"), b -> {
                if (state.randomStampSelection.isEmpty()) {
                    state.showToast("请先勾选左侧 ○ 选择至少 1 个蓝图", true);
                    return;
                }
                state.randomStampActive = true;
                state.toolMode = ClientState.ToolMode.BLUEPRINT;
                state.showToast("进入随机盖章模式：右键地面随机放置已勾选蓝图！", false);
                onClose();
            }).bounds(lx + 80, ly + 204, 160, 19).build());

        } else {
            // Sub-tab 1: Persistent Blueprint Projection (Hologram + Layer Mode + Validation + Material List)
            int py = ly + 23;
            addRenderableWidget(Button.builder(Component.literal("§a投影当前蓝图"), b -> {
                SculptNetwork.sendToServer(C2SActionPacket.simple(C2SActionPacket.ActionType.REQUEST_PROJECTION));
                onClose();
            }).bounds(lx, py, 82, 17).build());

            addRenderableWidget(Button.builder(Component.literal(proj.positioningMode ? "§e定位中..." : "§e重定位置"), b -> {
                if (!proj.active) {
                    state.showToast("当前没有激活的投影，请先点「投影当前蓝图」或在蓝图库点「投」", true);
                    return;
                }
                proj.positioningMode = !proj.positioningMode;
                proj.visible = true;
                proj.markDirty();
                if (proj.positioningMode) {
                    state.showToast("移动准星选择投影位置，右键锁定到世界（←/→旋转，Shift+滚轮调高度）", false);
                    onClose();
                } else {
                    rebuildWidgetsForTab();
                }
            }).bounds(lx + 85, py, 76, 17).build());

            addRenderableWidget(Button.builder(Component.literal(proj.visible ? "§b投影:显示" : "§7投影:隐藏"), b -> {
                proj.visible = !proj.visible;
                proj.markDirty();
                rebuildWidgetsForTab();
            }).bounds(lx + 164, py, 76, 17).build());

            // Level-3 Gold Bar: Layer Mode (All / Single / Below)
            int l3y = py + 21;
            int activeLM = Math.floorMod(proj.layerMode, 3);
            addSubMenuBar(3, l3y, 16, lx + activeLM * 81, 78);
            String[] lmNames = {"全层显示", "仅单层", "显示至本层"};
            for (int i = 0; i < 3; i++) {
                final int lm = i;
                addRenderableWidget(Button.builder(Component.literal(activeLM == i ? "§e" + lmNames[i] : lmNames[i]), b -> {
                    proj.layerMode = lm;
                    proj.markDirty();
                    rebuildWidgetsForTab();
                }).bounds(lx + i * 81, l3y, 78, 16).build());
            }

            // Row 3: Layer Y Stepper + Render Radius + Material List button
            int r3y = py + 44;
            int maxLayer = Math.max(1, proj.sizeY);
            addRenderableWidget(Button.builder(Component.literal("-"), b -> {
                proj.stepLayer(-1);
                rebuildWidgetsForTab();
            }).bounds(lx, r3y, 18, 16).build());
            addCompactNumberBox(lx + 19, r3y, 32, 16, proj.layerY + 1, 1, maxLayer, v -> {
                proj.layerY = Math.max(0, Math.min(Math.max(0, proj.sizeY - 1), v - 1));
                if (proj.layerMode == ClientProjection.LAYER_ALL) proj.layerMode = ClientProjection.LAYER_SINGLE;
                proj.markDirty();
            });
            addRenderableWidget(Button.builder(Component.literal("+"), b -> {
                proj.stepLayer(1);
                rebuildWidgetsForTab();
            }).bounds(lx + 52, r3y, 18, 16).build());

            addRenderableWidget(Button.builder(Component.literal("§7视距"), b -> {}).bounds(lx + 72, r3y, 26, 16).build()).active = false;
            addCompactNumberBox(lx + 99, r3y, 28, 16, proj.renderRadius, 16, 128, v -> {
                proj.renderRadius = v;
                proj.markDirty();
            });
            addRenderableWidget(Button.builder(Component.literal("§e材料清单"), b -> {
                if (!proj.active) {
                    state.showToast("请先开启一个蓝图投影再查看材料清单", true);
                    return;
                }
                Minecraft.getInstance().setScreen(new MaterialListScreen(this));
            }).bounds(lx + 130, r3y, 52, 16).build());
            String loanLbl = proj.loanTotalDebt > 0 ? ("§6贷(" + proj.loanTotalDebt + ")") : "§6贷款账本";
            addRenderableWidget(Button.builder(Component.literal(loanLbl), b ->
                    Minecraft.getInstance().setScreen(new LoanLedgerScreen(this)))
                    .bounds(lx + 184, r3y, 56, 16).build());

            // Row 4: 1-block World Position fine-tuning
            int r4y = py + 64;
            addRenderableWidget(Button.builder(Component.literal("X-"), b -> { proj.moveOrigin(-1, 0, 0); rebuildWidgetsForTab(); }).bounds(lx, r4y, 38, 16).build());
            addRenderableWidget(Button.builder(Component.literal("X+"), b -> { proj.moveOrigin(1, 0, 0); rebuildWidgetsForTab(); }).bounds(lx + 40, r4y, 38, 16).build());
            addRenderableWidget(Button.builder(Component.literal("Y-"), b -> { proj.moveOrigin(0, -1, 0); rebuildWidgetsForTab(); }).bounds(lx + 81, r4y, 38, 16).build());
            addRenderableWidget(Button.builder(Component.literal("Y+"), b -> { proj.moveOrigin(0, 1, 0); rebuildWidgetsForTab(); }).bounds(lx + 121, r4y, 38, 16).build());
            addRenderableWidget(Button.builder(Component.literal("Z-"), b -> { proj.moveOrigin(0, 0, -1); rebuildWidgetsForTab(); }).bounds(lx + 162, r4y, 38, 16).build());
            addRenderableWidget(Button.builder(Component.literal("Z+"), b -> { proj.moveOrigin(0, 0, 1); rebuildWidgetsForTab(); }).bounds(lx + 202, r4y, 38, 16).build());

            // Row 5: Rotate / Mirror / Validation / Extra Block detection
            int r5y = py + 84;
            addRenderableWidget(Button.builder(Component.literal("转" + (proj.rotY * 90) + "°"), b -> {
                proj.rotateCW(); rebuildWidgetsForTab();
            }).bounds(lx, r5y, 46, 16).build());
            addRenderableWidget(Button.builder(Component.literal(proj.flipX ? "§bX镜✓" : "X镜"), b -> {
                proj.toggleFlipX(); rebuildWidgetsForTab();
            }).bounds(lx + 48, r5y, 38, 16).build());
            addRenderableWidget(Button.builder(Component.literal(proj.flipZ ? "§bZ镜✓" : "Z镜"), b -> {
                proj.toggleFlipZ(); rebuildWidgetsForTab();
            }).bounds(lx + 88, r5y, 38, 16).build());
            addRenderableWidget(Button.builder(Component.literal(proj.validationEnabled ? "§c纠错✓" : "纠错:关"), b -> {
                proj.validationEnabled = !proj.validationEnabled; proj.markDirty(); rebuildWidgetsForTab();
            }).bounds(lx + 128, r5y, 54, 16).build());
            addRenderableWidget(Button.builder(Component.literal(proj.showExtraBlocks ? "§d多余✓" : "多余:关"), b -> {
                proj.showExtraBlocks = !proj.showExtraBlocks; proj.markDirty(); rebuildWidgetsForTab();
            }).bounds(lx + 184, r5y, 56, 16).build());

            // Row 6: Creative/OP Auto-Fill current layer or full build + Clear Projection
            int r6y = py + 104;
            addRenderableWidget(Button.builder(Component.literal("§a补全当前层"), b -> {
                if (!proj.active) { state.showToast("当前没有激活的投影", true); return; }
                sendProjectionFill(proj, proj.layerMode == ClientProjection.LAYER_BELOW ? 2 : 1);
                onClose();
            }).bounds(lx, r6y, 78, 18).build());
            addRenderableWidget(Button.builder(Component.literal("§d一键贴整座"), b -> {
                if (!proj.active) { state.showToast("当前没有激活的投影", true); return; }
                sendProjectionFill(proj, 0);
                onClose();
            }).bounds(lx + 81, r6y, 80, 18).build());
            addRenderableWidget(Button.builder(Component.literal("§c清除投影"), b -> {
                proj.resetAll();
                state.showToast("已清除世界中的蓝图投影", false);
                rebuildWidgetsForTab();
            }).bounds(lx + 164, r6y, 76, 18).build());
        }
    }

    private static void sendProjectionFill(ClientProjection proj, int mode) {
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
        SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.PROJECTION_FILL_LAYER, t));
    }

    // ==================== TAB 3: PARAMETRIC 3D GEOMETRY, TORUS, CURVES & EXTRUDE ====================

    private void buildGeometryTab(int lx, int ly, ClientState state) {
        GeometryParams gp = state.geoParams;
        boolean isExtrude = (state.liveSubMode == ClientState.LiveSubMode.EXTRUDE && state.toolMode == ClientState.ToolMode.LIVE_PREVIEW);

        int l2X = isExtrude ? (lx + 192) : (gp.shapeType == 0 ? lx : gp.shapeType == 1 ? lx + 48 : gp.shapeType == 3 ? lx + 96 : lx + 144);
        int l2W = isExtrude ? 48 : 46;
        addSubMenuBar(2, ly, 17, l2X, l2W);

        addRenderableWidget(Button.builder(Component.literal(!isExtrude && gp.shapeType == 0 ? "§b[锥台]" : "锥台"), b -> {
            gp.shapeType = GeometryParams.SHAPE_NGON_FRUSTUM;
            state.liveSubMode = ClientState.LiveSubMode.GEOMETRY;
            state.markLiveDirty(); rebuildWidgetsForTab();
        }).bounds(lx, ly, 46, 17).build());
        addRenderableWidget(Button.builder(Component.literal(!isExtrude && gp.shapeType == 1 ? "§b[球穹]" : "球穹"), b -> {
            gp.shapeType = GeometryParams.SHAPE_SPHERE_DOME;
            state.liveSubMode = ClientState.LiveSubMode.GEOMETRY;
            state.markLiveDirty(); rebuildWidgetsForTab();
        }).bounds(lx + 48, ly, 46, 17).build());
        addRenderableWidget(Button.builder(Component.literal(!isExtrude && gp.shapeType == 3 ? "§b[圆环]" : "圆环"), b -> {
            gp.shapeType = GeometryParams.SHAPE_TORUS;
            state.liveSubMode = ClientState.LiveSubMode.GEOMETRY;
            state.markLiveDirty(); rebuildWidgetsForTab();
        }).bounds(lx + 96, ly, 46, 17).build());
        addRenderableWidget(Button.builder(Component.literal(!isExtrude && gp.shapeType == 2 ? "§b[曲线]" : "曲线"), b -> {
            gp.shapeType = GeometryParams.SHAPE_LINE_CURVE;
            state.geoLocked = false;
            state.liveSubMode = ClientState.LiveSubMode.GEOMETRY;
            state.markLiveDirty(); rebuildWidgetsForTab();
        }).bounds(lx + 144, ly, 46, 17).build());
        addRenderableWidget(Button.builder(Component.literal(isExtrude ? "§b[推拉]" : "推拉"), b -> {
            state.liveSubMode = ClientState.LiveSubMode.EXTRUDE;
            state.toolMode = ClientState.ToolMode.LIVE_PREVIEW;
            state.markLiveDirty();
            state.showToast("进入面推拉模式：右键方块表面推拉 / Shift+滚轮改深度", false);
            onClose();
        }).bounds(lx + 192, ly, 48, 17).build());

        int l3Y = ly + 23;
        if (gp.shapeType == GeometryParams.SHAPE_NGON_FRUSTUM) {
            int[] sideOpts = {0, 3, 4, 5, 6, 8, 12};
            String[] sideLbls = {"圆", "3", "4", "5", "6", "8", "12"};
            int activeSideIdx = 0;
            for (int i = 0; i < sideOpts.length; i++) if (gp.sides == sideOpts[i]) activeSideIdx = i;
            addSubMenuBar(3, l3Y, 16, lx + activeSideIdx * 34, 32);
            for (int i = 0; i < sideOpts.length; i++) {
                final int sv = sideOpts[i];
                addRenderableWidget(Button.builder(Component.literal(gp.sides == sv ? "§e" + sideLbls[i] : sideLbls[i]), b -> {
                    gp.sides = sv; state.markLiveDirty(); rebuildWidgetsForTab();
                }).bounds(lx + i * 34, l3Y, 32, 16).build());
            }

            addNumericStepper(lx, ly + 45, "底半径", gp.bottomRadiusX, 1, 64, v -> { gp.bottomRadiusX = v; gp.bottomRadiusZ = v; state.markLiveDirty(); }, 1);
            addNumericStepper(lx, ly + 65, "顶半径(0尖顶)", gp.topRadiusX, 0, 64, v -> { gp.topRadiusX = v; gp.topRadiusZ = v; state.markLiveDirty(); }, 1);
            addNumericStepper(lx, ly + 85, "立体高度", gp.height, 1, 96, v -> { gp.height = v; state.markLiveDirty(); }, 1);

            addRenderableWidget(Button.builder(Component.literal("金字塔"), b -> {
                gp.sides = 4; gp.topRadiusX = 0; gp.topRadiusZ = 0; gp.slopeMode = 0; gp.rotationDeg = 0; state.markLiveDirty(); rebuildWidgetsForTab();
            }).bounds(lx, ly + 107, 58, 16).build());
            addRenderableWidget(Button.builder(Component.literal("圆锥/台"), b -> {
                gp.sides = 0; gp.topRadiusX = Math.max(0, gp.bottomRadiusX / 3); gp.topRadiusZ = gp.topRadiusX; gp.slopeMode = 0; state.markLiveDirty(); rebuildWidgetsForTab();
            }).bounds(lx + 61, ly + 107, 58, 16).build());
            addRenderableWidget(Button.builder(Component.literal("攒尖亭顶"), b -> {
                gp.sides = 6; gp.topRadiusX = 0; gp.topRadiusZ = 0; gp.slopeMode = GeometryParams.SLOPE_CONCAVE; state.markLiveDirty(); rebuildWidgetsForTab();
            }).bounds(lx + 122, ly + 107, 58, 16).build());
            addRenderableWidget(Button.builder(Component.literal("直柱体"), b -> {
                gp.topRadiusX = gp.bottomRadiusX; gp.topRadiusZ = gp.bottomRadiusZ; gp.slopeMode = 0; state.markLiveDirty(); rebuildWidgetsForTab();
            }).bounds(lx + 183, ly + 107, 57, 16).build());

            String[] slopeLbls = {"斜坡:直线", "斜坡:凹弧檐", "斜坡:凸弧顶"};
            addRenderableWidget(Button.builder(Component.literal(slopeLbls[gp.slopeMode]), b -> {
                gp.slopeMode = (gp.slopeMode + 1) % 3; state.markLiveDirty(); rebuildWidgetsForTab();
            }).bounds(lx, ly + 128, 80, 17).build());
            addRenderableWidget(Button.builder(Component.literal("转角:" + gp.rotationDeg + "°"), b -> {
                gp.rotationDeg = (gp.rotationDeg + 15) % 360; state.markLiveDirty(); rebuildWidgetsForTab();
            }).bounds(lx + 83, ly + 128, 76, 17).build());
            String[] axNames = {"轴:Y竖直", "轴:X水平", "轴:Z水平"};
            addRenderableWidget(Button.builder(Component.literal(axNames[gp.axis]), b -> {
                gp.axis = (gp.axis + 1) % 3; state.markLiveDirty(); rebuildWidgetsForTab();
            }).bounds(lx + 162, ly + 128, 78, 17).build());

            addRenderableWidget(Button.builder(Component.literal(gp.hollow ? "§b空心(厚" + gp.wallThickness + ")" : "§a实心"), b -> {
                gp.hollow = !gp.hollow; state.markLiveDirty(); rebuildWidgetsForTab();
            }).bounds(lx, ly + 150, 80, 17).build());
            addRenderableWidget(Button.builder(Component.literal("壁厚+1"), b -> {
                gp.wallThickness = (gp.wallThickness % 5) + 1; state.markLiveDirty(); rebuildWidgetsForTab();
            }).bounds(lx + 83, ly + 150, 50, 17).build());
            addRenderableWidget(Button.builder(Component.literal(gp.capBottom ? "封底✓" : "封底"), b -> {
                gp.capBottom = !gp.capBottom; state.markLiveDirty(); rebuildWidgetsForTab();
            }).bounds(lx + 136, ly + 150, 50, 17).build());
            addRenderableWidget(Button.builder(Component.literal(gp.capTop ? "封顶✓" : "封顶"), b -> {
                gp.capTop = !gp.capTop; state.markLiveDirty(); rebuildWidgetsForTab();
            }).bounds(lx + 189, ly + 150, 51, 17).build());

        } else if (gp.shapeType == GeometryParams.SHAPE_SPHERE_DOME) {
            String[] dModes = {"完整球体", "上半穹顶", "下半碗状"};
            addSubMenuBar(3, l3Y, 16, lx + Math.floorMod(gp.domeMode, 3) * 81, 78);
            for (int i = 0; i < 3; i++) {
                final int dm = i;
                addRenderableWidget(Button.builder(Component.literal(gp.domeMode == dm ? "§e" + dModes[i] : dModes[i]), b -> {
                    gp.domeMode = dm; state.markLiveDirty(); rebuildWidgetsForTab();
                }).bounds(lx + i * 81, l3Y, 78, 16).build());
            }
            addNumericStepper(lx, ly + 47, "X 半径", gp.bottomRadiusX, 1, 64, v -> { gp.bottomRadiusX = v; state.markLiveDirty(); }, 1);
            addNumericStepper(lx, ly + 69, "Y 高度半径", gp.height, 1, 64, v -> { gp.height = v; state.markLiveDirty(); }, 1);
            addNumericStepper(lx, ly + 91, "Z 半径", gp.bottomRadiusZ, 1, 64, v -> { gp.bottomRadiusZ = v; state.markLiveDirty(); }, 1);
            addRenderableWidget(Button.builder(Component.literal(gp.hollow ? "§b空心壳(厚" + gp.wallThickness + ")" : "§a实心"), b -> {
                gp.hollow = !gp.hollow; state.markLiveDirty(); rebuildWidgetsForTab();
            }).bounds(lx, ly + 116, 118, 18).build());
            addRenderableWidget(Button.builder(Component.literal("三轴等距(正球)"), b -> {
                gp.bottomRadiusZ = gp.bottomRadiusX; gp.height = gp.bottomRadiusX; state.markLiveDirty(); rebuildWidgetsForTab();
            }).bounds(lx + 122, ly + 116, 118, 18).build());

        } else if (gp.shapeType == GeometryParams.SHAPE_TORUS) {
            // Torus / Ring generator
            String[] axNames = {"平躺(Y轴)", "竖直(X轴)", "竖直(Z轴)"};
            addSubMenuBar(3, l3Y, 16, lx + Math.floorMod(gp.axis, 3) * 81, 78);
            for (int i = 0; i < 3; i++) {
                final int ax = i;
                addRenderableWidget(Button.builder(Component.literal(gp.axis == ax ? "§e" + axNames[i] : axNames[i]), b -> {
                    gp.axis = ax; state.markLiveDirty(); rebuildWidgetsForTab();
                }).bounds(lx + i * 81, l3Y, 78, 16).build());
            }
            addNumericStepper(lx, ly + 47, "圆环主半径 R", gp.torusMajorRadius, 2, 64, v -> { gp.torusMajorRadius = v; state.markLiveDirty(); }, 1);
            addNumericStepper(lx, ly + 69, "环管截面半径 r", gp.torusMinorRadius, 1, 20, v -> { gp.torusMinorRadius = v; state.markLiveDirty(); }, 1);
            addNumericStepper(lx, ly + 91, "空心壁厚", gp.wallThickness, 1, 8, v -> { gp.wallThickness = v; state.markLiveDirty(); }, 1);

            addRenderableWidget(Button.builder(Component.literal(gp.hollow ? "§b空心圆管✓" : "§a实心圆环"), b -> {
                gp.hollow = !gp.hollow; state.markLiveDirty(); rebuildWidgetsForTab();
            }).bounds(lx, ly + 116, 118, 18).build());
            addRenderableWidget(Button.builder(Component.literal("预设:纤细光环"), b -> {
                gp.torusMajorRadius = 12; gp.torusMinorRadius = 1; gp.hollow = false; state.markLiveDirty(); rebuildWidgetsForTab();
            }).bounds(lx + 122, ly + 116, 118, 18).build());

            addRenderableWidget(Button.builder(Component.literal("预设:经典甜甜圈"), b -> {
                gp.torusMajorRadius = 10; gp.torusMinorRadius = 4; gp.hollow = true; gp.wallThickness = 1; state.markLiveDirty(); rebuildWidgetsForTab();
            }).bounds(lx, ly + 138, 118, 18).build());
            addRenderableWidget(Button.builder(Component.literal("预设:竖直巨门环"), b -> {
                gp.axis = 2; gp.torusMajorRadius = 14; gp.torusMinorRadius = 3; gp.hollow = true; state.markLiveDirty(); rebuildWidgetsForTab();
            }).bounds(lx + 122, ly + 138, 118, 18).build());

        } else {
            // Curve / Bridge
            String[] cModes = {"直线", "贝塞尔拱桥", "悬链绳索"};
            addSubMenuBar(3, l3Y, 16, lx + Math.floorMod(gp.curveType, 3) * 81, 78);
            for (int i = 0; i < 3; i++) {
                final int cm = i;
                addRenderableWidget(Button.builder(Component.literal(gp.curveType == cm ? "§e" + cModes[i] : cModes[i]), b -> {
                    gp.curveType = cm; state.markLiveDirty(); rebuildWidgetsForTab();
                }).bounds(lx + i * 81, l3Y, 78, 16).build());
            }
            addNumericStepper(lx, ly + 47, "拱高/下垂度", gp.curveArchHeight, -48, 48, v -> { gp.curveArchHeight = v; state.markLiveDirty(); }, 1);
            addNumericStepper(lx, ly + 69, "线条粗细", gp.curveThickness, 1, 6, v -> { gp.curveThickness = v; state.markLiveDirty(); }, 1);
            addRenderableWidget(Button.builder(Component.literal(gp.terrainHug ? "§a贴地道路模式✓" : "贴地道路模式:关"), b -> {
                gp.terrainHug = !gp.terrainHug; state.markLiveDirty(); rebuildWidgetsForTab();
            }).bounds(lx, ly + 94, 124, 18).build());
            addRenderableWidget(Button.builder(Component.literal("重设起点"), b -> {
                state.geoCurveHasStart = false;
                state.geoLocked = false;
                state.markLiveDirty();
                state.showToast("已清空起点：关闭面板后左键点击任意处定起点", false);
            }).bounds(lx + 128, ly + 94, 112, 18).build());
        }

        String[] scLbls = {"滚轮调:主半径", "滚轮调:高/管径", "滚轮调:拱高"};
        addRenderableWidget(Button.builder(Component.literal(scLbls[state.geoScrollTarget]), b -> {
            state.geoScrollTarget = (state.geoScrollTarget + 1) % 3; rebuildWidgetsForTab();
        }).bounds(lx, ly + 178, 102, 17).build());

        String startBtn = (gp.shapeType == GeometryParams.SHAPE_LINE_CURVE)
                ? "§d★ 启动曲线/桥（左键定起点 → 右键生成）"
                : "§d★ 启动 3D 实时预览（含外框）";
        addRenderableWidget(Button.builder(Component.literal(startBtn), b -> {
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
        }).bounds(lx, ly + 201, 240, 20).build());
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
            nextY += 22;

            // Compact inline X / Y / Z self-spin numeric inputs!
            addRenderableWidget(Button.builder(Component.literal("§7自旋°"), b -> {}).bounds(lx, nextY, 38, 16).build()).active = false;
            addRenderableWidget(Button.builder(Component.literal("§cX"), b -> {}).bounds(lx + 40, nextY, 14, 16).build()).active = false;
            addCompactNumberBox(lx + 55, nextY, 36, 16, (int) dp.selfRotX, -180, 180, v -> { dp.selfRotX = v; state.markLiveDirty(); });
            addRenderableWidget(Button.builder(Component.literal("§aY"), b -> {}).bounds(lx + 94, nextY, 14, 16).build()).active = false;
            addCompactNumberBox(lx + 109, nextY, 36, 16, (int) dp.selfRotY, -180, 180, v -> { dp.selfRotY = v; state.markLiveDirty(); });
            addRenderableWidget(Button.builder(Component.literal("§bZ"), b -> {}).bounds(lx + 148, nextY, 14, 16).build()).active = false;
            addCompactNumberBox(lx + 163, nextY, 36, 16, (int) dp.selfRotZ, -180, 180, v -> { dp.selfRotZ = v; state.markLiveDirty(); });
            addRenderableWidget(Button.builder(Component.literal("归零"), b -> {
                dp.selfRotX = 0; dp.selfRotY = 0; dp.selfRotZ = 0; state.markLiveDirty(); rebuildWidgetsForTab();
            }).bounds(lx + 202, nextY, 38, 16).build());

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

    // ==================== TAB 5: 12 TERRAIN BRUSHES + 13TH AXIOM SHATTER TOOL ====================

    private void buildBrushTab(int lx, int ly, ClientState state) {
        addSubMenuBar(2, ly, 78, 0, 0);
        String[] bNames = {"球体", "圆柱", "平滑", "抬升", "下凹", "侵蚀", "压平", "表面涂", "坡度涂", "岩石", "灌填", "撒点"};
        for (int i = 0; i < bNames.length; i++) {
            final int bi = i;
            int col = i % 4, row = i / 4;
            addRenderableWidget(Button.builder(Component.literal(state.brushType == bi ? "§a[" + bNames[i] + "]" : bNames[i]), b -> {
                state.brushType = bi; rebuildWidgetsForTab();
            }).bounds(lx + col * 61, ly + row * 19, 58, 17).build());
        }

        boolean isShatter = (state.brushType == ClientState.BRUSH_SHATTER);
        addRenderableWidget(Button.builder(Component.literal(isShatter ? "§c★ [破碎工具 Shatter]" : "§c破碎工具 (裂纹/碎裂)"), b -> {
            state.brushType = ClientState.BRUSH_SHATTER; rebuildWidgetsForTab();
        }).bounds(lx, ly + 60, 240, 18).build());

        if (isShatter) {
            ShatterUtil.Params sp = state.shatterParams;
            addRenderableWidget(Button.builder(Component.literal(sp.shape == 0 ? "形状:球体" : "形状:立方体"), b -> {
                sp.shape = 1 - sp.shape; rebuildWidgetsForTab();
            }).bounds(lx, ly + 85, 76, 17).build());
            String[] axNames = {"轴:3D", "轴:XY面", "轴:XZ面", "轴:YZ面"};
            addRenderableWidget(Button.builder(Component.literal(axNames[sp.noiseAxis]), b -> {
                sp.noiseAxis = (sp.noiseAxis + 1) % 4; rebuildWidgetsForTab();
            }).bounds(lx + 79, ly + 85, 64, 17).build());
            addRenderableWidget(Button.builder(Component.literal(sp.useSelectedBlock ? "§a填选定块✓" : "挖空气裂缝"), b -> {
                sp.useSelectedBlock = !sp.useSelectedBlock; rebuildWidgetsForTab();
            }).bounds(lx + 146, ly + 85, 94, 17).build());

            addNumericStepper(lx, ly + 106, "刷子半径", state.brushRadius, 1, 24, v -> state.brushRadius = v, 1);
            addNumericStepper(lx, ly + 126, "缩放大小(Scale)", sp.scale, 4, 64, v -> sp.scale = v, 2);
            addNumericStepper(lx, ly + 146, "裂缝宽度(Width)", sp.width, 1, 6, v -> sp.width = v, 1);

            addRenderableWidget(Button.builder(Component.literal("随机种子:" + Math.abs(sp.seed % 100000)), b -> {
                sp.seed = new Random().nextLong();
                rebuildWidgetsForTab();
            }).bounds(lx, ly + 168, 122, 18).build());
            addRenderableWidget(Button.builder(Component.literal("§e对选区应用破碎"), b -> {
                CompoundTag t = new CompoundTag();
                t.putBoolean("toSelection", true);
                t.put("shatter", sp.toTag());
                t.putString("pattern", state.buildPatternString());
                SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.SHATTER_APPLY, t));
                onClose();
            }).bounds(lx + 126, ly + 168, 114, 18).build());

            addRenderableWidget(Button.builder(Component.literal("§c★ 启动破碎笔刷 (左键破碎 / 右键撤销)"), b -> {
                state.toolMode = ClientState.ToolMode.BRUSH;
                state.showToast("已进入破碎笔刷：左键涂刷裂纹 / 右键撤销 / Shift+滚轮调半径", false);
                onClose();
            }).bounds(lx, ly + 201, 240, 20).build());
        } else {
            addNumericStepper(lx, ly + 86, "笔刷半径", state.brushRadius, 1, 24, v -> state.brushRadius = v, 1);
            addNumericStepper(lx, ly + 107, "强度/深度", state.brushStrength, 1, 8, v -> state.brushStrength = v, 1);

            String[] masks = {"全部方块", "仅空气", "仅非空气", "仅表层", "忽略液体"};
            for (int i = 0; i < masks.length; i++) {
                final int mi = i;
                int col = i % 3, row = i / 3;
                addRenderableWidget(Button.builder(Component.literal(state.brushMaskMode == mi ? "§e" + masks[i] : masks[i]), b -> {
                    state.brushMaskMode = mi; rebuildWidgetsForTab();
                }).bounds(lx + col * 81, ly + 134 + row * 21, 78, 18).build());
            }

            String bk = SculptKeybinds.shortName(SculptKeybinds.MODE_BRUSH);
            String bBtn = state.toolMode == ClientState.ToolMode.BRUSH
                    ? "§a● 笔刷模式中（左键涂刷 / 右键撤销）"
                    : ("§a启动地形笔刷 (左刷 / 右撤)" + (bk.isEmpty() ? "" : " [" + bk + "]"));
            addRenderableWidget(Button.builder(Component.literal(bBtn), b -> {
                state.toolMode = ClientState.ToolMode.BRUSH;
                state.showToast("已进入笔刷模式：左键涂刷 / 右键撤销 / Shift+滚轮调半径", false);
                onClose();
            }).bounds(lx, ly + 201, 240, 20).build());
        }
    }

    // ==================== TAB 6: 3D SYMMETRY, DISPLAY ENTITIES & PALETTES ====================

    private void buildBuilderStudioTab(int lx, int ly, ClientState state) {
        String[] subTabs = {"对称与速度", "展示实体工坊", "色板库"};
        int activeSub = Math.floorMod(state.lastBuildSubTab, 3);
        addSubMenuBar(2, ly, 17, lx + activeSub * 81, 78);
        for (int i = 0; i < 3; i++) {
            final int si = i;
            addRenderableWidget(Button.builder(Component.literal(state.lastBuildSubTab == si ? "§b[" + subTabs[i] + "]" : subTabs[i]), b -> {
                state.lastBuildSubTab = si;
                listScrollRow = 0;
                rebuildWidgetsForTab();
            }).bounds(lx + i * 81, ly, 78, 17).build());
        }

        if (state.lastBuildSubTab == 0) {
            int sy = ly + 23;
            addRenderableWidget(Button.builder(Component.literal(state.caps.symmetryEnabled ? "§a对称建造: 开启" : "对称建造: 关闭"), b -> {
                state.caps.symmetryEnabled = !state.caps.symmetryEnabled;
                state.pushCapabilitiesToServer(state.caps.symmetryEnabled ? "开启对称建造" : "关闭对称建造");
                rebuildWidgetsForTab();
            }).bounds(lx, sy, 114, 17).build());

            String axisK = SculptKeybinds.shortName(SculptKeybinds.SET_SYMMETRY_AXIS);
            String axisLbl = "设对称轴" + (axisK.isEmpty() ? "(脚/准星)" : "[" + axisK + "]");
            addRenderableWidget(Button.builder(Component.literal("§e" + axisLbl), b -> {
                BlockHitResult hit = ClientState.raytraceBlock(48.0);
                Minecraft mc = Minecraft.getInstance();
                state.caps.symmetryOrigin = hit != null ? hit.getBlockPos() : (mc.player != null ? mc.player.blockPosition() : BlockPos.ZERO);
                state.caps.symmetryEnabled = true;
                state.pushCapabilitiesToServer("对称轴已设为: " + state.caps.symmetryOrigin.toShortString());
                rebuildWidgetsForTab();
            }).bounds(lx + 118, sy, 122, 17).build());

            addSubMenuBar(3, sy + 20, 36, 0, 0);
            String[] symModes = {"X镜像", "Z镜像", "XZ四象限", "Y上下镜", "3D旋转轴", "线性阵列"};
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
                addNumericStepper(lx, cfgY + 6, "无限手长距离", state.caps.reachDistance, 8, 96,
                        v -> { state.caps.reachDistance = v; state.pushCapabilitiesToServer(""); }, 4);
            }

            int fy = ly + 132;
            addNumericStepper(lx, fy, "飞行速度%", Math.round(state.caps.flightSpeedMult * 100), 50, 400,
                    v -> { state.caps.flightSpeedMult = v / 100.0f; state.pushCapabilitiesToServer("飞行速度: " + v + "%"); }, 25);

            String[] gms = {"生存", "创造", "冒险", "旁观"};
            for (int i = 0; i < 4; i++) {
                final int gm = i;
                addRenderableWidget(Button.builder(Component.literal(gms[i]), b -> sendGamemode(gm))
                        .bounds(lx + i * 61, fy + 24, 58, 17).build());
            }

            String ak = SculptKeybinds.shortName(SculptKeybinds.EDIT_ATTRIBUTES);
            addRenderableWidget(Button.builder(Component.literal("§b编辑方块属性（单格/批量）" + (ak.isEmpty() ? "" : " [" + ak + "]")), b -> {
                BlockHitResult hit = ClientState.raytraceBlock(32.0);
                if (hit != null || state.hasSelection) {
                    if (state.hasSelection) SculptNetwork.sendToServer(C2SActionPacket.simple(C2SActionPacket.ActionType.SCAN_SELECTION_ATTRS));
                    Minecraft.getInstance().setScreen(new BlockAttributeScreen(hit != null ? hit.getBlockPos() : null, hit == null && state.hasSelection));
                } else {
                    state.showToast("请先对准方块或框选区域", true);
                }
            }).bounds(lx, fy + 46, 240, 18).build());

        } else if (state.lastBuildSubTab == 1) {
            // Display Entity Studio v1.4.0: Multi-select + In-place Replace + Linked Barrier Collision + Cut/Copy/Paste!
            int dy = ly + 23;
            // Row 1: Spawn new Display entities
            addRenderableWidget(Button.builder(Component.literal("§a+方块展示"), b -> {
                CompoundTag t = new CompoundTag();
                t.putString("op", "spawn_block");
                t.putString("block", state.activePattern.isEmpty() ? "minecraft:stone_bricks" : state.activePattern.get(0).blockId);
                SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.DISPLAY_ENTITY_OP, t));
            }).bounds(lx, dy, 78, 16).build());
            addRenderableWidget(Button.builder(Component.literal("§a+手持物品"), b -> {
                CompoundTag t = new CompoundTag(); t.putString("op", "spawn_item");
                SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.DISPLAY_ENTITY_OP, t));
            }).bounds(lx + 81, dy, 78, 16).build());
            addRenderableWidget(Button.builder(Component.literal("§a+悬浮文字"), b -> {
                CompoundTag t = buildTextStyleTag(state);
                t.putString("op", "spawn_text");
                t.putBoolean("billboard", state.displayBillboard);
                SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.DISPLAY_ENTITY_OP, t));
            }).bounds(lx + 162, dy, 78, 16).build());

            // Row 2: Floating Text input + Select all in region + Clear selection
            EditBox textBox = new EditBox(font, lx, dy + 19, 126, 16, Component.literal("展示文字"));
            textBox.setValue(state.displayTextInput);
            setClippedHint(textBox, "文字(&色码/选色)");
            textBox.setResponder(s -> state.displayTextInput = s);
            registerEditBox(textBox);
            addRenderableWidget(Button.builder(Component.literal("§e选区全选"), b -> {
                CompoundTag t = new CompoundTag();
                t.putString("op", "select_in_region");
                SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.DISPLAY_ENTITY_OP, t));
            }).bounds(lx + 129, dy + 19, 56, 16).build());
            addRenderableWidget(Button.builder(Component.literal("取消选"), b -> {
                state.clearSelectedDisplays();
                state.clearDisplayPreview();
                state.showToast("已取消选中展示实体", false);
                rebuildWidgetsForTab();
            }).bounds(lx + 188, dy + 19, 52, 16).build());

            // Row 3: 10 Color Swatches (rendered in render())
            swatchRowX = lx;
            swatchRowY = dy + 38;

            // Row 4: Text Style + Batch Recolor + Billboard
            int styleY = dy + 54;
            addRenderableWidget(Button.builder(Component.literal(state.displayTextBold ? "§e§l粗体✓" : "粗体"), b -> {
                state.displayTextBold = !state.displayTextBold; rebuildWidgetsForTab();
            }).bounds(lx, styleY, 36, 15).build());
            addRenderableWidget(Button.builder(Component.literal(state.displayTextItalic ? "§e§o斜体✓" : "斜体"), b -> {
                state.displayTextItalic = !state.displayTextItalic; rebuildWidgetsForTab();
            }).bounds(lx + 38, styleY, 36, 15).build());
            String[] bgNames = {"底:默认", "底:透明", "底:灰蓝", "底:纯黑"};
            addRenderableWidget(Button.builder(Component.literal(bgNames[Math.floorMod(state.displayTextBgMode, 4)]), b -> {
                state.displayTextBgMode = (state.displayTextBgMode + 1) % 4; rebuildWidgetsForTab();
            }).bounds(lx + 76, styleY, 50, 15).build());
            addRenderableWidget(Button.builder(Component.literal("§b批量改字色"), b -> {
                if (!state.hasSelectedDisplays()) {
                    state.showToast("请先用实体选中键或「选区全选」选中展示实体", true);
                    return;
                }
                CompoundTag t = buildTextStyleTag(state);
                t.putString("op", "modify");
                t.putIntArray("entityIds", state.getSelectedDisplayIdArray());
                t.putString("sub", "update_text");
                SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.DISPLAY_ENTITY_OP, t));
            }).bounds(lx + 128, styleY, 66, 15).build());
            addRenderableWidget(Button.builder(Component.literal("朝向"), b -> sendDispSimple("billboard"))
                    .bounds(lx + 196, styleY, 44, 15).build());

            // Row 5: In-Place Replace (Block / Item preserving transform) + Barrier Collision + Orbit/Spin toggle
            int repY = dy + 72;
            addRenderableWidget(Button.builder(Component.literal("§b换方块"), b -> {
                if (!state.hasSelectedDisplays()) {
                    state.showToast("请先选中展示实体，再原位替换为右侧所选方块", true);
                    return;
                }
                CompoundTag t = new CompoundTag();
                t.putString("op", "modify");
                t.putIntArray("entityIds", state.getSelectedDisplayIdArray());
                t.putString("sub", "set_block");
                t.putString("block", state.activePattern.isEmpty() ? "minecraft:stone_bricks" : state.activePattern.get(0).blockId);
                SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.DISPLAY_ENTITY_OP, t));
            }).bounds(lx, repY, 46, 16).build());
            addRenderableWidget(Button.builder(Component.literal("§b换物品"), b -> {
                if (!state.hasSelectedDisplays()) {
                    state.showToast("请先选中展示实体，再原位替换为主手持物品", true);
                    return;
                }
                CompoundTag t = new CompoundTag();
                t.putString("op", "modify");
                t.putIntArray("entityIds", state.getSelectedDisplayIdArray());
                t.putString("sub", "set_item");
                SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.DISPLAY_ENTITY_OP, t));
            }).bounds(lx + 48, repY, 46, 16).build());
            addRenderableWidget(Button.builder(Component.literal("§a开碰撞"), b -> {
                if (!state.hasSelectedDisplays()) {
                    state.showToast("请先选中展示实体以生成联动屏障碰撞箱", true);
                    return;
                }
                CompoundTag t = new CompoundTag();
                t.putString("op", "modify");
                t.putIntArray("entityIds", state.getSelectedDisplayIdArray());
                t.putString("sub", "set_collision");
                t.putBoolean("enable", true);
                SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.DISPLAY_ENTITY_OP, t));
            }).bounds(lx + 96, repY, 46, 16).build());
            addRenderableWidget(Button.builder(Component.literal("清碰撞"), b -> {
                if (!state.hasSelectedDisplays()) {
                    state.showToast("请先选中展示实体以清除其屏障碰撞箱", true);
                    return;
                }
                CompoundTag t = new CompoundTag();
                t.putString("op", "modify");
                t.putIntArray("entityIds", state.getSelectedDisplayIdArray());
                t.putString("sub", "set_collision");
                t.putBoolean("enable", false);
                SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.DISPLAY_ENTITY_OP, t));
            }).bounds(lx + 144, repY, 46, 16).build());
            addRenderableWidget(Button.builder(Component.literal(state.displayOrbitRotate ? "§e转:公转" : "转:自转"), b -> {
                state.displayOrbitRotate = !state.displayOrbitRotate;
                rebuildWidgetsForTab();
            }).bounds(lx + 192, repY, 48, 16).build());

            // Row 6: Decimal Step EditBox + Batch XYZ Move
            int my = dy + 91;
            EditBox stepBox = new EditBox(font, lx, my, 42, 16, Component.literal("步长"));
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
            registerEditBox(stepBox);
            addRenderableWidget(Button.builder(Component.literal("X-"), b -> sendDispMove(-state.displayMoveStep, 0, 0)).bounds(lx + 45, my, 31, 16).build());
            addRenderableWidget(Button.builder(Component.literal("X+"), b -> sendDispMove(state.displayMoveStep, 0, 0)).bounds(lx + 77, my, 31, 16).build());
            addRenderableWidget(Button.builder(Component.literal("Y-"), b -> sendDispMove(0, -state.displayMoveStep, 0)).bounds(lx + 110, my, 31, 16).build());
            addRenderableWidget(Button.builder(Component.literal("Y+"), b -> sendDispMove(0, state.displayMoveStep, 0)).bounds(lx + 142, my, 31, 16).build());
            addRenderableWidget(Button.builder(Component.literal("Z-"), b -> sendDispMove(0, 0, -state.displayMoveStep)).bounds(lx + 175, my, 31, 16).build());
            addRenderableWidget(Button.builder(Component.literal("Z+"), b -> sendDispMove(0, 0, state.displayMoveStep)).bounds(lx + 207, my, 33, 16).build());

            // Row 7: Batch Scale
            int scy = dy + 110;
            addRenderableWidget(Button.builder(Component.literal("缩-0.2"), b -> sendDispScale(-0.2f, -0.2f, -0.2f)).bounds(lx, scy, 58, 16).build());
            addRenderableWidget(Button.builder(Component.literal("放+0.2"), b -> sendDispScale(0.2f, 0.2f, 0.2f)).bounds(lx + 60, scy, 58, 16).build());
            addRenderableWidget(Button.builder(Component.literal("拉高Y+"), b -> sendDispScale(0f, 0.25f, 0f)).bounds(lx + 120, scy, 58, 16).build());
            addRenderableWidget(Button.builder(Component.literal("压扁Y-"), b -> sendDispScale(0f, -0.25f, 0f)).bounds(lx + 180, scy, 60, 16).build());

            // Row 8: Batch Rotation + Duplicate
            int rty = dy + 129;
            addRenderableWidget(Button.builder(Component.literal("角:" + (int) state.displayRotStep + "°"), b -> {
                state.displayRotStep = (state.displayRotStep == 15f) ? 45f : (state.displayRotStep == 45f ? 90f : 15f);
                rebuildWidgetsForTab();
            }).bounds(lx, rty, 50, 16).build());
            addRenderableWidget(Button.builder(Component.literal("转X+"), b -> sendDispRot(state.displayRotStep, 0, 0)).bounds(lx + 53, rty, 45, 16).build());
            addRenderableWidget(Button.builder(Component.literal("转Y+"), b -> sendDispRot(0, state.displayRotStep, 0)).bounds(lx + 100, rty, 45, 16).build());
            addRenderableWidget(Button.builder(Component.literal("转Z+"), b -> sendDispRot(0, 0, state.displayRotStep)).bounds(lx + 147, rty, 45, 16).build());
            addRenderableWidget(Button.builder(Component.literal("复制"), b -> sendDispSimple("duplicate")).bounds(lx + 194, rty, 46, 16).build());

            // Row 9: Snap / Reset / Cut-Move / Batch Delete
            int uy = dy + 148;
            addRenderableWidget(Button.builder(Component.literal("对齐格网"), b -> sendDispSimple("snap")).bounds(lx, uy, 58, 17).build());
            addRenderableWidget(Button.builder(Component.literal("重置变换"), b -> sendDispSimple("reset_transform")).bounds(lx + 60, uy, 58, 17).build());
            addRenderableWidget(Button.builder(Component.literal("§e剪切移动"), b -> {
                if (!state.hasSelectedDisplays()) {
                    state.showToast("请先选中展示实体再剪切移动", true);
                    return;
                }
                CompoundTag t = new CompoundTag();
                t.putString("op", "cut");
                t.putIntArray("entityIds", state.getSelectedDisplayIdArray());
                SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.DISPLAY_ENTITY_OP, t));
                onClose();
            }).bounds(lx + 120, uy, 58, 17).build());
            addRenderableWidget(Button.builder(Component.literal("§c批量删除"), b -> {
                if (!state.hasSelectedDisplays()) {
                    state.showToast("请先选中展示实体", true);
                    return;
                }
                sendDispSimple("delete");
                state.clearSelectedDisplays();
                rebuildWidgetsForTab();
            }).bounds(lx + 180, uy, 60, 17).build());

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

    private static CompoundTag buildTextStyleTag(ClientState state) {
        CompoundTag t = new CompoundTag();
        t.putString("text", state.displayTextInput);
        int idx = Math.floorMod(state.displayTextColorIndex, TEXT_SWATCH_RGB.length);
        t.putInt("textColor", TEXT_SWATCH_RGB[idx]);
        t.putBoolean("bold", state.displayTextBold);
        t.putBoolean("italic", state.displayTextItalic);
        t.putInt("bgMode", state.displayTextBgMode);
        t.putBoolean("shadow", true);
        return t;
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
        if (nsLabel.length() > 7) nsLabel = nsLabel.substring(0, 7);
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

        int mixBtnY = top + PANEL_H - 22;
        addRenderableWidget(Button.builder(Component.literal("权-"), b -> adjustSelectedMixWeight(-15))
                .bounds(rx, mixBtnY, 26, 16).build());
        addRenderableWidget(Button.builder(Component.literal("权+"), b -> adjustSelectedMixWeight(15))
                .bounds(rx + 28, mixBtnY, 26, 16).build());
        addRenderableWidget(Button.builder(Component.literal("删"), b -> removeSelectedMixSlot())
                .bounds(rx + 56, mixBtnY, 22, 16).build());
        addRenderableWidget(Button.builder(Component.literal("清空"), b -> {
            if (!state.activePattern.isEmpty()) state.setSingleBlock(state.activePattern.get(0).blockId);
            selectedMixSlot = 0;
            rebuildWidgetsForTab();
        }).bounds(rx + 80, mixBtnY, 32, 16).build());
        addRenderableWidget(Button.builder(Component.literal(state.mixAppendMode ? "§e追加混色✓" : "点选:单块"), b -> {
            state.mixAppendMode = !state.mixAppendMode;
            state.showToast(state.mixAppendMode ? "已切换【追加混色】：左键连点多个方块加入混色！" : "已切换单选模式（右键方块仍可加入混色）", false);
            rebuildWidgetsForTab();
        }).bounds(rx + 114, mixBtnY, 54, 16).build());
        addRenderableWidget(Button.builder(Component.literal("§a存色板"), b -> {
            PaletteStorage.addPalette("快捷色板" + (PaletteStorage.get().savedPalettes.size() + 1), state.activePattern);
            state.showToast("已保存到色板库！", false);
        }).bounds(rx + 170, mixBtnY, 44, 16).build());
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
        addRenderableWidget(Button.builder(Component.literal("-"), b -> {
            onSet.accept(Math.max(min, val - step));
            rebuildWidgetsForTab();
        }).bounds(x + 132, y, 22, 17).build());
        addCompactNumberBox(x + 156, y, 60, 17, val, min, max, onSet);
        addRenderableWidget(Button.builder(Component.literal("+"), b -> {
            onSet.accept(Math.min(max, val + step));
            rebuildWidgetsForTab();
        }).bounds(x + 218, y, 22, 17).build());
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
        t.putBoolean("orbit", s.displayOrbitRotate);
        SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.DISPLAY_ENTITY_OP, t));
    }

    private void sendDispSimple(String sub) {
        ClientState s = ClientState.get();
        if (!s.hasSelectedDisplays()) { s.showToast("请先用实体选中键或「选区全选」选中展示实体", true); return; }
        CompoundTag t = new CompoundTag();
        t.putString("op", "modify");
        t.putIntArray("entityIds", s.getSelectedDisplayIdArray());
        t.putString("sub", sub);
        SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.DISPLAY_ENTITY_OP, t));
    }

    private void adjustSelectedMixWeight(int delta) {
        ClientState s = ClientState.get();
        if (s.activePattern.size() <= 1) {
            s.showToast("当前仅 1 种方块（占比恒为 100%），请先点「追加混色」或右键其他方块加入混色！", true);
            return;
        }
        if (selectedMixSlot >= 0 && selectedMixSlot < s.activePattern.size()) {
            PaletteStorage.WeightedBlock wb = s.activePattern.get(selectedMixSlot);
            wb.weight = Math.max(5, Math.min(200, wb.weight + delta));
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

    // ==================== RENDERING ====================

    @Override
    public void render(GuiGraphics gg, int mouseX, int mouseY, float partialTick) {
        gg.fill(0, 0, this.width, this.height, 0x55000000);

        // Main glass panel & top header
        gg.fill(left, top, left + PANEL_W, top + PANEL_H, 0xEA141923);
        gg.fill(left, top, left + PANEL_W, top + 24, 0xFF1B2333);
        gg.fill(left, top + 24, left + RAIL_W + 2, top + PANEL_H, 0xFF10151F);
        gg.renderOutline(left, top, PANEL_W, PANEL_H, 0xFF5AE2FF);

        // Vertical column dividers
        gg.fill(left + RAIL_W + 2, top + 24, left + RAIL_W + 3, top + PANEL_H - 4, 0x555AE2FF);
        gg.fill(rightX - 5, top + 24, rightX - 4, top + PANEL_H - 4, 0x555AE2FF);

        // Level-1 category tab strip + glowing cyan divider
        gg.fill(centerX - 2, top + 24, centerX + CENTER_W + 2, top + 46, 0xFF171F2E);
        gg.fill(centerX - 2, top + 46, centerX + CENTER_W + 2, top + 47, 0xAA5AE2FF);
        int activeTabX = centerX + activeTab * 35;
        gg.fill(activeTabX, top + 44, activeTabX + 33, top + 47, 0xFF5AE2FF);

        // Outer center container
        gg.fill(centerX - 1, top + 49, centerX + CENTER_W + 2, top + PANEL_H - 5, 0xCC0D121B);
        gg.renderOutline(centerX - 1, top + 49, CENTER_W + 3, PANEL_H - 54, 0xFF23344A);

        // Level-2 (cyan) & Level-3 (gold) sub-menu strips + active underlines + recessed functional workspace card!
        int workspaceTop = top + 50;
        for (SubMenuBar bar : subMenuBars) {
            int sy0 = Math.max(top + 50, bar.stripY - 2);
            int sy1 = bar.stripY + bar.stripH + 2;
            int stripBg = (bar.level == 2) ? 0xFF141C2B : 0xFF111825;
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
            gg.fill(centerX + 1, workspaceTop, centerX + CENTER_W, top + PANEL_H - 7, 0xCC090D15);
            gg.renderOutline(centerX + 1, workspaceTop, CENTER_W - 1, wsH, 0xFF1E3046);
        }

        gg.drawString(font, "§b塑界工坊", left + 7, top + 8, 0xFFFFFFFF, false);

        ClientState state = ClientState.get();
        if (activeTab == 0 && showHistoryPopup) {
            List<String> hist = state.historyEntries;
            gg.drawString(font, "§e最近操作记录（点顶部撤销可回退）:", centerX + 2, top + 92, 0xFFFFFFFF, false);
            for (int i = 0; i < Math.min(12, hist.size()); i++) {
                gg.drawString(font, "§7" + (i + 1) + ". §f" + font.plainSubstrByWidth(hist.get(i), CENTER_W - 16),
                        centerX + 4, top + 106 + i * 13, 0xFFD0DCEB, false);
            }
            if (hist.isEmpty()) {
                gg.drawString(font, "§7暂无操作历史", centerX + 6, top + 112, 0xFF8899AA, false);
            }
        } else if (activeTab == 2 && state.lastBlueprintSubTab == 1) {
            ClientProjection proj = ClientProjection.get();
            int sy = top + 206;
            if (proj.active) {
                String s1 = "§b投影: §f" + proj.name + " §7(" + proj.sizeX + "×" + proj.sizeY + "×" + proj.sizeZ + ")";
                String s2 = "§7原点(" + proj.originX + "," + proj.originY + "," + proj.originZ + ") | " + proj.getLayerModeLabel();
                String s3 = "§7视距内: §a✓" + proj.sliceCorrectCount + " §f缺" + proj.sliceMissingCount
                        + " §c错" + proj.sliceWrongBlockCount + " §6向" + proj.sliceWrongStateCount;
                String s4 = proj.positioningMode
                        ? "§e定位中: 关闭面板后右键锚定 | ←/→转 | Shift+滚轮调高"
                        : "§7准星对投影块可看材质+中键吸取 | 红=错块 橙=朝向 紫=多余";
                gg.drawString(font, font.plainSubstrByWidth(s1, CENTER_W - 6), centerX + 4, sy, 0xFFFFFFFF, false);
                gg.drawString(font, font.plainSubstrByWidth(s2, CENTER_W - 6), centerX + 4, sy + 14, 0xFFB8CCE0, false);
                gg.drawString(font, font.plainSubstrByWidth(s3, CENTER_W - 6), centerX + 4, sy + 28, 0xFFD0DCEB, false);
                gg.drawString(font, font.plainSubstrByWidth(s4, CENTER_W - 6), centerX + 4, sy + 44, 0xFF88A0B8, false);
            } else {
                gg.drawString(font, "§7当前未开启蓝图投影", centerX + 4, sy + 4, 0xFF9FB4CC, false);
                gg.drawString(font, "§7① 在「粘贴与蓝图库」点蓝图右侧「§b投§7」直接投影", centerX + 4, sy + 20, 0xFF88A0B8, false);
                gg.drawString(font, "§7② 或先复制选区/加载蓝图，再点上方「§a投影当前蓝图§7」", centerX + 4, sy + 34, 0xFF88A0B8, false);
                gg.drawString(font, "§7支持生存模式分层对照建造、纠错高亮与材料清单统计", centerX + 4, sy + 48, 0xFF7D93AC, false);
            }
        } else if (activeTab == 3 && state.geoParams.shapeType == GeometryParams.SHAPE_LINE_CURVE) {
            gg.drawString(font, "§b用法: 1.点下方启动 → 2.左键定起点 → 3.右键生成", centerX + 4, top + 170, 0xFF8CE2FF, false);
            gg.drawString(font, "§7(空中或空手均可点击，Shift+滚轮实时调拱高)", centerX + 4, top + 184, 0xFF90A6BE, false);
        } else if (activeTab == 6 && state.lastBuildSubTab == 1) {
            // Render clickable 10-color swatches for TextDisplay!
            if (swatchRowX >= 0 && swatchRowY >= 0) {
                gg.drawString(font, "§7字色:", swatchRowX, swatchRowY + 3, 0xFF9FB4CC, false);
                for (int i = 0; i < TEXT_SWATCH_RGB.length; i++) {
                    int sx = swatchRowX + 32 + i * 21;
                    int sy = swatchRowY;
                    boolean sel = (state.displayTextColorIndex == i);
                    gg.fill(sx, sy, sx + 18, sy + 13, 0xFF000000 | TEXT_SWATCH_RGB[i]);
                    gg.renderOutline(sx, sy, 18, 13, sel ? 0xFFFFFFFF : 0x80202835);
                    if (sel) gg.renderOutline(sx - 1, sy - 1, 20, 15, 0xFF5AE2FF);
                }
            }
            int selCnt = state.selectedDisplayIds.size();
            String pickK = SculptKeybinds.shortNameOr(SculptKeybinds.SELECT_DISPLAY_ENTITY, "未绑定(控制→实体选中键)");
            String line1 = selCnt > 0
                    ? "§a已选 " + selCnt + " 个实体 §7| Ctrl+C/X/V复制移动 | Alt+方向/滚轮微调"
                    : "§7对准实体按 [" + pickK + "] 选中 (Shift多选 / 对空气取消)";
            String line2 = "§7换方块/换物品保持位置大小不变 | 开碰撞自动联动移动删除";
            gg.drawString(font, font.plainSubstrByWidth(line1, CENTER_W - 4), centerX + 2, top + PANEL_H - 28, 0xFF9FB4CC, false);
            gg.drawString(font, font.plainSubstrByWidth(line2, CENTER_W - 4), centerX + 2, top + PANEL_H - 16, 0xFF7D93AC, false);
        }

        BlockCatalog.BlockEntry hoveredEntry = renderRightBlockSlots(gg, mouseX, mouseY);
        int hoveredMixIdx = findHoveredMixSlot(mouseX, mouseY);

        super.render(gg, mouseX, mouseY, partialTick);

        if (hoveredEntry != null) {
            String pickTip = state.mixAppendMode
                    ? "§e左/右键: 直接加入混色"
                    : "§a左键单选 §7| §e右键加入混色";
            gg.renderTooltip(font, List.of(
                    Component.literal("§f" + hoveredEntry.displayName()),
                    Component.literal("§7" + hoveredEntry.id()),
                    Component.literal(pickTip)
            ), java.util.Optional.empty(), mouseX, mouseY);
        } else if (hoveredMixIdx >= 0 && hoveredMixIdx < state.activePattern.size()) {
            PaletteStorage.WeightedBlock wb = state.activePattern.get(hoveredMixIdx);
            gg.renderTooltip(font, List.of(
                    Component.literal("§f" + ClientState.getBlockDisplayName(wb.blockId)),
                    Component.literal("§b当前权重值: " + wb.weight),
                    Component.literal("§a悬停滚轮直接调权重 §7| §e点选后用下方权-/权+")
            ), java.util.Optional.empty(), mouseX, mouseY);
        } else if (swatchRowX >= 0 && mouseY >= swatchRowY && mouseY <= swatchRowY + 13) {
            for (int i = 0; i < TEXT_SWATCH_RGB.length; i++) {
                int sx = swatchRowX + 32 + i * 21;
                if (mouseX >= sx && mouseX < sx + 18) {
                    gg.renderTooltip(font, Component.literal("文字颜色: " + TEXT_SWATCH_NAMES[i]
                            + String.format(" (#%06X)", TEXT_SWATCH_RGB[i])), mouseX, mouseY);
                    break;
                }
            }
        } else {
            for (RailButtonInfo rb : railButtons) {
                if (mouseX >= rb.x && mouseX < rb.x + rb.w && mouseY >= rb.y && mouseY < rb.y + rb.h) {
                    gg.renderTooltip(font, Component.literal(rb.tooltip), mouseX, mouseY);
                    break;
                }
            }
        }
    }

    private int findHoveredMixSlot(int mx, int my) {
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
            int sx = px + i * SLOT_SIZE;
            int sy = top + 44;
            if (drawBlockSlot(gg, e, sx, sy, mouseX, mouseY)) hovered = e;
        }

        gg.drawString(font, state.lastShowRelatedStrip ? "同系" : "最近", rx, top + 67, 0xFF8EA4C0, false);
        for (int i = 0; i < Math.min(8, quickStripBlocks.size()); i++) {
            BlockCatalog.BlockEntry e = quickStripBlocks.get(i);
            int sx = rx + i * SLOT_SIZE;
            int sy = top + 79;
            if (drawBlockSlot(gg, e, sx, sy, mouseX, mouseY)) hovered = e;
        }

        int gridY = top + 105;
        for (int r = 0; r < GRID_ROWS; r++) {
            for (int c = 0; c < GRID_COLS; c++) {
                int idx = (gridScrollRow + r) * GRID_COLS + c;
                if (idx >= filteredBlocks.size()) break;
                BlockCatalog.BlockEntry e = filteredBlocks.get(idx);
                int sx = rx + c * SLOT_SIZE;
                int sy = gridY + r * SLOT_SIZE;
                if (drawBlockSlot(gg, e, sx, sy, mouseX, mouseY)) hovered = e;
            }
        }

        int mixY = top + PANEL_H - 54;
        gg.drawString(font, state.activePattern.size() > 1
                ? "§b混色池(悬停滚轮调权):"
                : "§7当前画材(右键或点「追加」混色):", rx, mixY - 11, 0xFF9FB4CC, false);

        int totalW = 0;
        for (PaletteStorage.WeightedBlock wb : state.activePattern) totalW += Math.max(1, wb.weight);
        for (int i = 0; i < state.activePattern.size() && i < 8; i++) {
            PaletteStorage.WeightedBlock wb = state.activePattern.get(i);
            int sx = rx + i * 26;
            boolean sel = (i == selectedMixSlot);
            gg.fill(sx, mixY, sx + 24, mixY + 27, sel ? 0xFF284664 : 0xFF1A2230);
            gg.renderOutline(sx, mixY, 24, 27, sel ? 0xFF5AE2FF : 0x50FFFFFF);
            Block b = ClientState.getBlockById(wb.blockId);
            ItemStack st = new ItemStack(b.asItem());
            if (!st.isEmpty()) gg.renderItem(st, sx + 4, mixY + 2);
            int pct = (int) Math.round(wb.weight * 100.0 / Math.max(1, totalW));
            gg.drawCenteredString(font, pct + "%", sx + 12, mixY + 18, 0xFFBFD4EC);
        }

        return hovered;
    }

    private boolean drawBlockSlot(GuiGraphics gg, BlockCatalog.BlockEntry e, int sx, int sy, int mx, int my) {
        boolean hov = mx >= sx && mx < sx + 20 && my >= sy && my < sy + 20;
        gg.fill(sx, sy, sx + 20, sy + 20, hov ? 0xFF2B3E5A : 0xFF1B2332);
        if (hov) gg.renderOutline(sx, sy, 20, 20, 0xFF5AE2FF);
        if (!e.icon().isEmpty()) {
            gg.renderItem(e.icon(), sx + 2, sy + 2);
        } else if (e.block() == Blocks.AIR) {
            gg.drawCenteredString(font, "空", sx + 10, sy + 6, 0xFF8EA4C0);
        }
        return hov;
    }

    // ==================== MOUSE CLICK, SCROLL & KEYBOARD HANDLING ====================

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (button != 0 && button != 1 && SculptKeybinds.OPEN_GUI.matchesMouse(button)) {
            onClose();
            return true;
        }

        int mx = (int) mouseX, my = (int) mouseY;
        ClientState state = ClientState.get();

        // Click on TextDisplay color swatches
        if (button == 0 && swatchRowX >= 0 && my >= swatchRowY && my <= swatchRowY + 13) {
            for (int i = 0; i < TEXT_SWATCH_RGB.length; i++) {
                int sx = swatchRowX + 32 + i * 21;
                if (mx >= sx && mx < sx + 18) {
                    state.displayTextColorIndex = i;
                    state.showToast("文字颜色已选: " + TEXT_SWATCH_NAMES[i], false);
                    return true;
                }
            }
        }

        int rx = rightX;
        int px = rx + 26;
        for (int i = 0; i < Math.min(8, pinnedBlocks.size()); i++) {
            if (hitSlot(mx, my, px + i * SLOT_SIZE, top + 44)) {
                onPickBlock(pinnedBlocks.get(i), button);
                return true;
            }
        }
        for (int i = 0; i < Math.min(8, quickStripBlocks.size()); i++) {
            if (hitSlot(mx, my, rx + i * SLOT_SIZE, top + 79)) {
                onPickBlock(quickStripBlocks.get(i), button);
                return true;
            }
        }
        int gridY = top + 105;
        for (int r = 0; r < GRID_ROWS; r++) {
            for (int c = 0; c < GRID_COLS; c++) {
                int idx = (gridScrollRow + r) * GRID_COLS + c;
                if (idx >= filteredBlocks.size()) break;
                if (hitSlot(mx, my, rx + c * SLOT_SIZE, gridY + r * SLOT_SIZE)) {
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

    private boolean hitSlot(int mx, int my, int sx, int sy) {
        return mx >= sx && mx < sx + 20 && my >= sy && my < sy + 20;
    }

    private void onPickBlock(BlockCatalog.BlockEntry entry, int button) {
        ClientState state = ClientState.get();
        if (button == 1 || state.mixAppendMode) {
            state.addOrIncrementBlock(entry.id());
            selectedMixSlot = Math.max(0, state.activePattern.size() - 1);
            state.showToast("已加入混色: " + entry.displayName() + " (" + state.activePattern.size() + "种)", false);
        } else {
            state.setSingleBlock(entry.id());
            selectedMixSlot = 0;
        }
        refreshCatalog();
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double delta) {
        int hovMix = findHoveredMixSlot((int) mouseX, (int) mouseY);
        if (hovMix >= 0) {
            selectedMixSlot = hovMix;
            adjustSelectedMixWeight(delta > 0 ? 10 : -10);
            return true;
        }

        int dir = delta > 0 ? -1 : 1;
        if (mouseX >= rightX) {
            int maxScroll = Math.max(0, (int) Math.ceil(filteredBlocks.size() / (double) GRID_COLS) - GRID_ROWS);
            gridScrollRow = Math.max(0, Math.min(maxScroll, gridScrollRow + dir));
            return true;
        }
        ClientState st = ClientState.get();
        if (activeTab == 1 || activeTab == 2 || (activeTab == 6 && st.lastBuildSubTab == 2)) {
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
