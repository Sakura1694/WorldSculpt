package com.worldsculpt.client.gui;

import com.worldsculpt.client.ClientState;
import com.worldsculpt.network.C2SActionPacket;
import com.worldsculpt.network.SculptNetwork;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.TextColor;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.Entity;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Per-Character Rich Text Editor for Floating TextDisplay Entities (WorldSculpt v2.0.0).
 * Allows editing individual characters or ranges with custom RGB colors, gradients,
 * bold/italic/underline/strikethrough/obfuscated flags, and Minecraft fonts (default/uniform/alt/illageralt).
 */
public class RichTextEditorScreen extends Screen {
    private static final int PW = 406;
    private static final int PH = 278;

    private static final int[] PALETTE_RGB = {
            0xFFFFFF, 0xAAAAAA, 0x555555, 0x000000,
            0xFF5555, 0xFF9933, 0xFFD84D, 0xFFFF55,
            0x55FF55, 0x44FFD5, 0x5AE2FF, 0x5577FF,
            0xAA55FF, 0xFF66CC, 0xFF99BB, 0xD4AF37
    };
    private static final String[] FONT_IDS = {
            "minecraft:default", "minecraft:uniform", "minecraft:alt", "minecraft:illageralt"
    };
    private static final String[] FONT_LABELS = {
            "默认字体", "纤细统一", "附魔符文", "灾厄符文"
    };

    private static final class CharCell {
        char ch;
        int rgb = 0xFFFFFF;
        boolean bold = false;
        boolean italic = false;
        boolean underline = false;
        boolean strikethrough = false;
        boolean obfuscated = false;
        int fontIdx = 0;

        CharCell(char ch) {
            this.ch = ch;
        }

        CharCell copyStyleFrom(CharCell o) {
            if (o != null) {
                this.rgb = o.rgb;
                this.bold = o.bold;
                this.italic = o.italic;
                this.underline = o.underline;
                this.strikethrough = o.strikethrough;
                this.obfuscated = o.obfuscated;
                this.fontIdx = o.fontIdx;
            }
            return this;
        }

        Style toStyle() {
            Style s = Style.EMPTY
                    .withColor(TextColor.fromRgb(rgb & 0xFFFFFF))
                    .withBold(bold)
                    .withItalic(italic)
                    .withUnderlined(underline)
                    .withStrikethrough(strikethrough)
                    .withObfuscated(obfuscated);
            if (fontIdx > 0 && fontIdx < FONT_IDS.length) {
                ResourceLocation rl = ResourceLocation.tryParse(FONT_IDS[fontIdx]);
                if (rl != null) s = s.withFont(rl);
            }
            return s;
        }
    }

    private final Screen parent;
    private final List<CharCell> cells = new ArrayList<>();
    private int selStart = 0;
    private int selEnd = 0;
    private int cellScrollOffset = 0;
    private boolean shadow = true;
    private boolean fullBright = true;
    private int bgMode;
    private String hexInput = "5AE2FF";

    private int px, py;
    private int stripX, stripY, stripW;
    private int swatchX, swatchY;
    private static final int CELL_W = 18;
    private static final int CELLS_PER_ROW = 21;

    private EditBox textInputBox;
    private boolean suppressTextResponder = false;

    public RichTextEditorScreen(Screen parent) {
        super(Component.literal("展示实体 — 逐字富文本编辑器"));
        this.parent = parent;
        ClientState st = ClientState.get();
        this.bgMode = st.displayTextBgMode;
        if (!tryLoadFromSelectedDisplay(st)) {
            String initText = (st.displayTextInput == null || st.displayTextInput.isEmpty())
                    ? "王国城堡" : st.displayTextInput.replace("\\n", "\n");
            for (int i = 0; i < initText.length(); i++) {
                CharCell cell = new CharCell(initText.charAt(i));
                cell.bold = st.displayTextBold;
                cell.italic = st.displayTextItalic;
                cells.add(cell);
            }
        }
        if (!cells.isEmpty()) {
            selStart = 0;
            selEnd = 0;
        }
    }

    private boolean tryLoadFromSelectedDisplay(ClientState st) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || st.selectedDisplayIds.isEmpty()) return false;
        for (int id : st.selectedDisplayIds) {
            Entity e = mc.level.getEntity(id);
            if (e instanceof Display.TextDisplay td) {
                CompoundTag nbt = new CompoundTag();
                td.saveWithoutId(nbt);
                if (nbt.contains("text", 8)) {
                    try {
                        Component comp = Component.Serializer.fromJson(nbt.getString("text"));
                        if (comp != null) {
                            cells.clear();
                            comp.visit((style, str) -> {
                                int rgb = style.getColor() != null ? (style.getColor().getValue() & 0xFFFFFF) : 0xFFFFFF;
                                int fi = 0;
                                ResourceLocation f = style.getFont();
                                if (f != null) {
                                    String fs = f.toString();
                                    for (int k = 0; k < FONT_IDS.length; k++) {
                                        if (FONT_IDS[k].equals(fs)) { fi = k; break; }
                                    }
                                }
                                for (int i = 0; i < str.length(); i++) {
                                    CharCell c = new CharCell(str.charAt(i));
                                    c.rgb = rgb;
                                    c.bold = style.isBold();
                                    c.italic = style.isItalic();
                                    c.underline = style.isUnderlined();
                                    c.strikethrough = style.isStrikethrough();
                                    c.obfuscated = style.isObfuscated();
                                    c.fontIdx = fi;
                                    cells.add(c);
                                }
                                return Optional.empty();
                            }, Style.EMPTY);
                            if (!cells.isEmpty()) return true;
                        }
                    } catch (Exception ignored) {}
                }
            }
        }
        return false;
    }

    private String getPlainText() {
        StringBuilder sb = new StringBuilder(cells.size());
        for (CharCell c : cells) {
            if (c.ch == '\n') sb.append("\\n");
            else sb.append(c.ch);
        }
        return sb.toString();
    }

    private void syncCellsFromPlainInput(String input) {
        String decoded = input.replace("\\n", "\n");
        CharCell template = getPrimarySelectedCell();
        List<CharCell> next = new ArrayList<>(decoded.length());
        for (int i = 0; i < decoded.length(); i++) {
            char ch = decoded.charAt(i);
            if (i < cells.size()) {
                CharCell c = new CharCell(ch).copyStyleFrom(cells.get(i));
                next.add(c);
            } else {
                CharCell c = new CharCell(ch).copyStyleFrom(template);
                next.add(c);
            }
        }
        cells.clear();
        cells.addAll(next);
        clampSelection();
    }

    private void clampSelection() {
        if (cells.isEmpty()) {
            selStart = 0;
            selEnd = 0;
            cellScrollOffset = 0;
            return;
        }
        selStart = Math.max(0, Math.min(cells.size() - 1, selStart));
        selEnd = Math.max(0, Math.min(cells.size() - 1, selEnd));
        int maxOff = Math.max(0, cells.size() - CELLS_PER_ROW);
        cellScrollOffset = Math.max(0, Math.min(maxOff, cellScrollOffset));
    }

    private int selMin() { return Math.min(selStart, selEnd); }
    private int selMax() { return Math.max(selStart, selEnd); }

    private CharCell getPrimarySelectedCell() {
        if (cells.isEmpty()) return null;
        return cells.get(Math.max(0, Math.min(cells.size() - 1, selMin())));
    }

    private void forEachSelected(java.util.function.Consumer<CharCell> fn) {
        if (cells.isEmpty()) return;
        int a = selMin(), b = selMax();
        for (int i = a; i <= b && i < cells.size(); i++) {
            fn.accept(cells.get(i));
        }
    }

    private Component buildRichComponent() {
        MutableComponent root = Component.empty();
        if (cells.isEmpty()) return root;
        Style curStyle = null;
        StringBuilder run = new StringBuilder();
        for (CharCell c : cells) {
            Style st = c.toStyle();
            if (curStyle == null) {
                curStyle = st;
                run.append(c.ch);
            } else if (curStyle.equals(st)) {
                run.append(c.ch);
            } else {
                root.append(Component.literal(run.toString()).withStyle(curStyle));
                run.setLength(0);
                curStyle = st;
                run.append(c.ch);
            }
        }
        if (!run.isEmpty() && curStyle != null) {
            root.append(Component.literal(run.toString()).withStyle(curStyle));
        }
        return root;
    }

    private Button addTip(int x, int y, int w, int h, String label, String tip, Button.OnPress onPress) {
        Button.Builder b = Button.builder(Component.literal(label), onPress).bounds(x, y, w, h);
        if (tip != null && !tip.isEmpty()) b.tooltip(Tooltip.create(Component.literal(tip)));
        return addRenderableWidget(b.build());
    }

    @Override
    protected void init() {
        clearWidgets();
        px = (width - PW) / 2;
        py = (height - PH) / 2;
        stripX = px + 14;
        stripY = py + 96;
        stripW = CELLS_PER_ROW * CELL_W;
        swatchX = px + 14;
        swatchY = py + 132;

        // Row 1: Editable text string (use \n for line break)
        textInputBox = new EditBox(font, px + 14, py + 24, PW - 134, 17, Component.literal("文字内容"));
        textInputBox.setMaxLength(160);
        suppressTextResponder = true;
        textInputBox.setValue(getPlainText());
        suppressTextResponder = false;
        textInputBox.setResponder(s -> {
            if (!suppressTextResponder) syncCellsFromPlainInput(s);
        });
        addRenderableWidget(textInputBox);

        addTip(px + PW - 116, py + 24, 50, 17, "插换行",
                "在文字末尾插入 \\n 换行符，制作多行悬浮告示牌", b -> {
            CharCell nl = new CharCell('\n').copyStyleFrom(getPrimarySelectedCell());
            cells.add(nl);
            suppressTextResponder = true;
            textInputBox.setValue(getPlainText());
            suppressTextResponder = false;
            clampSelection();
        });
        addTip(px + PW - 62, py + 24, 48, 17, "§e全选字",
                "选中全部字符，方便一次性做彩虹渐变或统一改字体", b -> {
            if (!cells.isEmpty()) {
                selStart = 0;
                selEnd = cells.size() - 1;
            }
            init();
        });

        // Row 3 (below per-char tiles): 16 Color Swatches (drawn in render) + Hex RGB + Rainbow Gradient
        int hexY = py + 152;
        EditBox hexBox = new EditBox(font, px + 14, hexY, 64, 16, Component.literal("Hex颜色"));
        hexBox.setMaxLength(7);
        hexBox.setValue(hexInput);
        hexBox.setHint(Component.literal("RRGGBB"));
        hexBox.setResponder(s -> hexInput = s.replace("#", "").trim());
        addRenderableWidget(hexBox);

        addTip(px + 81, hexY, 54, 16, "应用RGB",
                "将左侧 6 位十六进制颜色 (#RRGGBB) 应用到当前选中的字符", b -> {
            try {
                int rgb = Integer.parseInt(hexInput, 16) & 0xFFFFFF;
                forEachSelected(c -> c.rgb = rgb);
            } catch (NumberFormatException ignored) {
                ClientState.get().showToast("请输入 6 位十六进制颜色，例如 FF8800", true);
            }
        });
        addTip(px + 138, hexY, 72, 16, "§d彩虹渐变",
                "对当前选中的多个字符自动涂上平滑彩虹渐变色！\n（先点第一个字再按住 Shift 点最后一个字，或点「全选字」）", b -> {
            int a = selMin(), bIdx = selMax();
            int span = Math.max(1, bIdx - a);
            for (int i = a; i <= bIdx && i < cells.size(); i++) {
                float hue = (float) (i - a) / (span + 0.5f);
                cells.get(i).rgb = java.awt.Color.HSBtoRGB(hue, 0.85f, 1.0f) & 0xFFFFFF;
            }
        });
        addTip(px + 213, hexY, 84, 16, "§b起止双色渐变",
                "以选中首字颜色为起点、以右侧 RGB 输入框为终点，对选中字符平滑渐变", b -> {
            if (cells.isEmpty()) return;
            int a = selMin(), bIdx = selMax();
            int c0 = cells.get(a).rgb;
            int c1;
            try {
                c1 = Integer.parseInt(hexInput, 16) & 0xFFFFFF;
            } catch (NumberFormatException e) {
                c1 = 0x5AE2FF;
            }
            int span = Math.max(1, bIdx - a);
            int r0 = (c0 >> 16) & 0xFF, g0 = (c0 >> 8) & 0xFF, b0 = c0 & 0xFF;
            int r1 = (c1 >> 16) & 0xFF, g1 = (c1 >> 8) & 0xFF, b1 = c1 & 0xFF;
            for (int i = a; i <= bIdx && i < cells.size(); i++) {
                float t = (float) (i - a) / span;
                int r = Math.round(r0 + (r1 - r0) * t);
                int g = Math.round(g0 + (g1 - g0) * t);
                int bl = Math.round(b0 + (b1 - b0) * t);
                cells.get(i).rgb = (r << 16) | (g << 8) | bl;
            }
        });
        addTip(px + 300, hexY, 92, 16, "清除选中样式",
                "将选中字符恢复为白色默认字体与无修饰样式", b -> {
            forEachSelected(c -> {
                c.rgb = 0xFFFFFF;
                c.bold = false;
                c.italic = false;
                c.underline = false;
                c.strikethrough = false;
                c.obfuscated = false;
                c.fontIdx = 0;
            });
            init();
        });

        // Row 4: Per-Character Styles (Bold / Italic / Underline / Strikethrough / Obfuscated)
        int styY = py + 174;
        CharCell pCell = getPrimarySelectedCell();
        boolean curB = pCell != null && pCell.bold;
        boolean curI = pCell != null && pCell.italic;
        boolean curU = pCell != null && pCell.underline;
        boolean curS = pCell != null && pCell.strikethrough;
        boolean curO = pCell != null && pCell.obfuscated;

        addTip(px + 14, styY, 62, 17, curB ? "§e§l粗体✓" : "粗体 B", "仅切换选中字符的粗体状态", b -> {
            boolean next = !curB; forEachSelected(c -> c.bold = next); init();
        });
        addTip(px + 79, styY, 62, 17, curI ? "§e§o斜体✓" : "斜体 I", "仅切换选中字符的斜体状态", b -> {
            boolean next = !curI; forEachSelected(c -> c.italic = next); init();
        });
        addTip(px + 144, styY, 72, 17, curU ? "§e§n下划线✓" : "下划线 U", "仅切换选中字符的下划线状态", b -> {
            boolean next = !curU; forEachSelected(c -> c.underline = next); init();
        });
        addTip(px + 219, styY, 72, 17, curS ? "§e§m删除线✓" : "删除线 S", "仅切换选中字符的删除线状态", b -> {
            boolean next = !curS; forEachSelected(c -> c.strikethrough = next); init();
        });
        addTip(px + 294, styY, 98, 17, curO ? "§e乱码✓" : "跳动乱码 O", "仅切换选中字符的附魔跳动乱码特效", b -> {
            boolean next = !curO; forEachSelected(c -> c.obfuscated = next); init();
        });

        // Row 5: Per-Character Minecraft Font selector!
        int fontY = py + 196;
        int curFont = pCell != null ? pCell.fontIdx : 0;
        for (int i = 0; i < FONT_LABELS.length; i++) {
            final int fi = i;
            addTip(px + 14 + i * 95, fontY, 92, 17,
                    curFont == fi ? ("§b[" + FONT_LABELS[i] + "]") : FONT_LABELS[i],
                    "仅将选中字符设为 Minecraft 字体: " + FONT_IDS[i] + "\n可混合搭配不同字体（例如标题用粗体默认字+两边附魔符文）！", b -> {
                forEachSelected(c -> c.fontIdx = fi);
                init();
            });
        }

        // Row 6: Background & Shadow + Spawn / Apply to Selected / Back
        int actY = py + 220;
        String[] bgNames = {"底:默认", "底:透明", "底:灰蓝", "底:纯黑"};
        addTip(px + 14, actY, 62, 17, bgNames[Math.floorMod(bgMode, 4)], "切换悬浮文字背景板样式", b -> {
            bgMode = (bgMode + 1) % 4;
            ClientState.get().displayTextBgMode = bgMode;
            init();
        });
        addTip(px + 79, actY, 54, 17, shadow ? "§a阴影✓" : "阴影:关", "切换文字立体投影阴影", b -> {
            shadow = !shadow; init();
        });
        addTip(px + 136, actY, 82, 17, fullBright ? "§e★自发光✓" : "自发光:关",
                "满亮度自发光 (brightness: 15/15)：开启后夜晚、山洞或光影下文字依然明亮清晰可见！", b -> {
            fullBright = !fullBright; init();
        });

        addTip(px + 14, py + PH - 26, 122, 19, "§a+ 生成新悬浮文字",
                "在前方生成一个新的悬浮文字实体，完整保留每个字的颜色、粗斜体与字体！", b -> {
            sendRichText("spawn_text");
            onClose();
        });
        addTip(px + 142, py + PH - 26, 134, 19, "§b应用到已选实体",
                "将当前逐字排版样式直接更新到已选中的悬浮文字实体（保持位置缩放不变）", b -> {
            if (!ClientState.get().hasSelectedDisplays()) {
                ClientState.get().showToast("请先选中一个悬浮文字实体，或点左侧「生成新悬浮文字」", true);
                return;
            }
            sendRichText("update_text");
            onClose();
        });
        addTip(px + PW - 90, py + PH - 26, 76, 19, "返回面板", "返回塑界工坊主界面", b -> onClose());
    }

    private void sendRichText(String mode) {
        ClientState st = ClientState.get();
        st.displayTextInput = getPlainText();
        st.displayTextBgMode = bgMode;
        String json = Component.Serializer.toJson(buildRichComponent());
        CompoundTag t = new CompoundTag();
        t.putString("richJson", json);
        t.putString("text", st.displayTextInput);
        t.putInt("bgMode", bgMode);
        t.putBoolean("shadow", shadow);
        t.putBoolean("fullBright", fullBright);
        if ("spawn_text".equals(mode)) {
            t.putString("op", "spawn_text");
            t.putBoolean("billboard", st.displayBillboard);
        } else {
            t.putString("op", "modify");
            t.putIntArray("entityIds", st.getSelectedDisplayIdArray());
            t.putString("sub", "update_text");
        }
        SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.DISPLAY_ENTITY_OP, t));
    }

    @Override
    public void render(GuiGraphics gg, int mouseX, int mouseY, float partialTick) {
        gg.fill(0, 0, width, height, 0x77000000);
        gg.fill(px, py, px + PW, py + PH, 0xF2141923);
        gg.fill(px, py, px + PW, py + 20, 0xFF1B2333);
        gg.renderOutline(px, py, PW, PH, 0xFF5AE2FF);

        gg.drawString(font, "§b逐字富文本编辑器 §7— 点单字选中 · Shift+点击选连续范围", px + 12, py + 6, 0xFFFFFFFF, false);

        // Live WYSIWYG Preview Box
        int prevX = px + 14, prevY = py + 45, prevW = PW - 28, prevH = 38;
        int prevBg = switch (bgMode) {
            case 1 -> 0x44101620;
            case 2 -> 0xCC141923;
            case 3 -> 0xE0000000;
            default -> 0x8810141B;
        };
        gg.fill(prevX, prevY, prevX + prevW, prevY + prevH, prevBg);
        gg.renderOutline(prevX, prevY, prevW, prevH, 0xFF2B425E);
        gg.drawString(font, "§7实时预览:", prevX + 4, prevY + 3, 0xFF7B93AC, false);

        // Render preview lines centered
        List<Component> lines = splitPreviewLines();
        int startLineY = prevY + Math.max(12, (prevH - lines.size() * 10) / 2 + 2);
        for (int i = 0; i < Math.min(3, lines.size()); i++) {
            gg.drawCenteredString(font, lines.get(i), prevX + prevW / 2, startLineY + i * 10, 0xFFFFFFFF);
        }

        // Per-Character Tile Strip
        gg.drawString(font, "§e逐字选择条 §7(已选第 " + (cells.isEmpty() ? 0 : (selMin() + 1))
                + (selMax() > selMin() ? ("~" + (selMax() + 1)) : "") + " / " + cells.size() + " 字，滚轮左右翻页):",
                stripX, stripY - 11, 0xFF9FB4CC, false);
        gg.fill(stripX - 1, stripY - 1, stripX + stripW + 1, stripY + 21, 0xCC0A0F18);
        gg.renderOutline(stripX - 1, stripY - 1, stripW + 2, 22, 0xFF29415D);

        int a = selMin(), bIdx = selMax();
        for (int slot = 0; slot < CELLS_PER_ROW; slot++) {
            int idx = cellScrollOffset + slot;
            if (idx >= cells.size()) break;
            CharCell c = cells.get(idx);
            int cx = stripX + slot * CELL_W;
            boolean selected = (idx >= a && idx <= bIdx);
            boolean hov = mouseX >= cx && mouseX < cx + CELL_W && mouseY >= stripY && mouseY < stripY + 20;
            gg.fill(cx, stripY, cx + CELL_W - 1, stripY + 20, selected ? 0xCC254E70 : (hov ? 0x8820324A : 0x66161F2E));
            if (selected) gg.renderOutline(cx, stripY, CELL_W - 1, 20, 0xFF5AE2FF);
            Component disp = (c.ch == '\n')
                    ? Component.literal("↵").withStyle(Style.EMPTY.withColor(0xFFAAAAAA))
                    : Component.literal(String.valueOf(c.ch)).withStyle(c.toStyle());
            gg.drawCenteredString(font, disp, cx + CELL_W / 2, stripY + 6, 0xFFFFFFFF);
        }

        // 16 Color Swatches Row
        gg.drawString(font, "§7点击色块为选中字上色:", swatchX, swatchY - 10, 0xFF9FB4CC, false);
        CharCell pCell = getPrimarySelectedCell();
        int curRgb = pCell != null ? pCell.rgb : -1;
        for (int i = 0; i < PALETTE_RGB.length; i++) {
            int sx = swatchX + i * 24;
            gg.fill(sx, swatchY, sx + 20, swatchY + 14, 0xFF000000 | PALETTE_RGB[i]);
            boolean active = (curRgb == PALETTE_RGB[i]);
            gg.renderOutline(sx, swatchY, 20, 14, active ? 0xFFFFFFFF : 0x88283445);
            if (active) gg.renderOutline(sx - 1, swatchY - 1, 22, 16, 0xFF5AE2FF);
        }

        super.render(gg, mouseX, mouseY, partialTick);
    }

    private List<Component> splitPreviewLines() {
        List<Component> out = new ArrayList<>();
        MutableComponent curLine = Component.empty();
        for (CharCell c : cells) {
            if (c.ch == '\n') {
                out.add(curLine);
                curLine = Component.empty();
            } else {
                curLine.append(Component.literal(String.valueOf(c.ch)).withStyle(c.toStyle()));
            }
        }
        out.add(curLine);
        return out;
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (button == 0) {
            // Click on per-character tile strip
            if (mouseX >= stripX && mouseX < stripX + stripW && mouseY >= stripY && mouseY < stripY + 20) {
                int slot = (int) ((mouseX - stripX) / CELL_W);
                int idx = cellScrollOffset + slot;
                if (idx >= 0 && idx < cells.size()) {
                    if (Screen.hasShiftDown()) {
                        selEnd = idx;
                    } else {
                        selStart = idx;
                        selEnd = idx;
                    }
                    init();
                    return true;
                }
            }
            // Click on 16 color swatches
            if (mouseY >= swatchY && mouseY < swatchY + 14) {
                for (int i = 0; i < PALETTE_RGB.length; i++) {
                    int sx = swatchX + i * 24;
                    if (mouseX >= sx && mouseX < sx + 20) {
                        int rgb = PALETTE_RGB[i];
                        forEachSelected(c -> c.rgb = rgb);
                        hexInput = String.format("%06X", rgb);
                        init();
                        return true;
                    }
                }
            }
        }
        return super.mouseClicked(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double delta) {
        int maxOff = Math.max(0, cells.size() - CELLS_PER_ROW);
        if (maxOff > 0) {
            cellScrollOffset = Math.max(0, Math.min(maxOff, cellScrollOffset + (delta > 0 ? -2 : 2)));
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, delta);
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
