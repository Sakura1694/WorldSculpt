package com.worldsculpt.client.gui;

import com.worldsculpt.client.ClientState;
import com.worldsculpt.network.C2SActionPacket;
import com.worldsculpt.network.S2CSelectionAttrsPacket;
import com.worldsculpt.network.SculptNetwork;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Edit Block Attributes popup supporting BOTH:
 * - Single aimed block editing
 * - Whole-selection batch property editing (with per-block-type filtering & unified Undo/Redo)
 */
public class BlockAttributeScreen extends Screen {
    private static final int W = 296;
    private static final int H = 248;

    private int displayId=-1;
    public BlockAttributeScreen(net.minecraft.world.entity.Display.BlockDisplay d) {
        this(d.blockPosition(),false);
        var tag=new CompoundTag();
        d.saveWithoutId(tag);
        singleState=net.minecraft.nbt.NbtUtils.readBlockState(net.minecraft.core.registries.BuiltInRegistries.BLOCK.asLookup(),
                tag.getCompound("block_state"));
        displayId=d.getId();
        batchMode=false;
    }
    @Nullable private final BlockPos targetPos;
    @Nullable private BlockState singleState;
    private boolean batchMode;
    private int batchFilterIndex = 0; // 0 = all blocks in selection, 1..N = specific scanned block entry
    private long lastSeenAttrVersion = -1L;
    private final Map<String, String> batchLastValues = new LinkedHashMap<>();

    private int left, top;
    private int scrollOffset = 0;

    public BlockAttributeScreen(@Nullable BlockPos targetPos) {
        this(targetPos, targetPos == null);
    }

    public BlockAttributeScreen(@Nullable BlockPos targetPos, boolean startInBatchMode) {
        super(Component.literal("编辑方块属性"));
        this.targetPos = targetPos;
        this.batchMode = startInBatchMode && ClientState.get().hasSelection;
        Minecraft mc = Minecraft.getInstance();
        this.singleState = (targetPos != null && mc.level != null) ? mc.level.getBlockState(targetPos) : null;
        if (this.singleState == null && ClientState.get().hasSelection) {
            this.batchMode = true;
        }
    }

    @Override
    protected void init() {
        super.init();
        this.left = (this.width - W) / 2;
        this.top = (this.height - H) / 2;
        if (ClientState.get().hasSelection) {
            SculptNetwork.sendToServer(C2SActionPacket.simple(C2SActionPacket.ActionType.SCAN_SELECTION_ATTRS));
        }
        rebuild();
    }

    @Override
    public void tick() {
        super.tick();
        if (batchMode && lastSeenAttrVersion != ClientState.get().selectionAttrVersion) {
            lastSeenAttrVersion = ClientState.get().selectionAttrVersion;
            rebuild();
        }
    }

    private void rebuild() {
        clearWidgets();
        ClientState state = ClientState.get();

        // Top mode toggle (Single Block vs Selection Batch)
        if (displayId==-1 && state.hasSelection) {
            addRenderableWidget(Button.builder(Component.literal(batchMode ? "§b[选区批量]" : "切选区批量"), b -> {
                batchMode = !batchMode;
                scrollOffset = 0;
                if (batchMode) {
                    SculptNetwork.sendToServer(C2SActionPacket.simple(C2SActionPacket.ActionType.SCAN_SELECTION_ATTRS));
                }
                rebuild();
            }).bounds(left + W - 122, top + 6, 74, 16).build());
        }
        addRenderableWidget(Button.builder(Component.literal("关闭"), b -> onClose())
                .bounds(left + W - 44, top + 6, 38, 16).build());

        if (batchMode) {
            buildBatchWidgets(state);
        } else {
            buildSingleWidgets();
        }
    }

    private void buildSingleWidgets() {
        if (singleState == null) return;
        List<Property<?>> props = new ArrayList<>(singleState.getProperties());
        if (props.isEmpty()) return;

        int maxVis = 7;
        int maxScroll = Math.max(0, props.size() - maxVis);
        scrollOffset = Math.max(0, Math.min(maxScroll, scrollOffset));

        int ry = top + 50;
        for (int i = 0; i < maxVis && (i + scrollOffset) < props.size(); i++) {
            Property<?> prop = props.get(i + scrollOffset);
            String valStr = String.valueOf(singleState.getValue(prop));
            addRenderableWidget(Button.builder(Component.literal("§b" + prop.getName() + " §f= §e" + valStr), b -> {
                singleState = cycleProp(singleState, prop);
                sendSingleUpdatedState();
                rebuild();
            }).bounds(left + 12, ry + i * 22, W - 24, 19).build());
        }
        addScrollArrows(props.size(), maxVis, maxScroll);
    }

    private void buildBatchWidgets(ClientState state) {
        List<S2CSelectionAttrsPacket.AttrBlockEntry> entries = state.selectionAttrEntries;
        if (batchFilterIndex > entries.size()) batchFilterIndex = 0;

        String filterLbl;
        if (entries.isEmpty()) {
            filterLbl = "选区内暂无可调属性方块";
        } else if (batchFilterIndex == 0) {
            filterLbl = "目标: §a选区全部含该属性方块 (" + entries.size() + "类)";
        } else {
            S2CSelectionAttrsPacket.AttrBlockEntry sel = entries.get(batchFilterIndex - 1);
            filterLbl = "目标: §e" + ClientState.getBlockDisplayName(sel.blockId()) + " §7(" + sel.count() + "格)";
        }
        addRenderableWidget(Button.builder(Component.literal(filterLbl), b -> {
            if (!entries.isEmpty()) {
                batchFilterIndex = (batchFilterIndex + 1) % (entries.size() + 1);
                scrollOffset = 0;
                rebuild();
            }
        }).bounds(left + 12, top + 30, W - 24, 18).build());

        if (entries.isEmpty()) return;

        // Gather unique editable properties across filtered entry/entries
        Map<String, Property<?>> propMap = new LinkedHashMap<>();
        Map<String, String> defaultValMap = new LinkedHashMap<>();
        String targetBlockId = "";

        if (batchFilterIndex == 0) {
            for (S2CSelectionAttrsPacket.AttrBlockEntry e : entries) {
                BlockState st = ClientState.parseBlockState(e.sampleStateStr());
                for (Property<?> p : st.getProperties()) {
                    propMap.putIfAbsent(p.getName(), p);
                    defaultValMap.putIfAbsent(p.getName(), propertyValueName(p, st.getValue(p)));
                }
            }
        } else {
            S2CSelectionAttrsPacket.AttrBlockEntry e = entries.get(batchFilterIndex - 1);
            targetBlockId = e.blockId();
            BlockState st = ClientState.parseBlockState(e.sampleStateStr());
            for (Property<?> p : st.getProperties()) {
                propMap.put(p.getName(), p);
                defaultValMap.put(p.getName(), propertyValueName(p, st.getValue(p)));
            }
        }

        List<Property<?>> props = new ArrayList<>(propMap.values());
        int maxVis = 7;
        int maxScroll = Math.max(0, props.size() - maxVis);
        scrollOffset = Math.max(0, Math.min(maxScroll, scrollOffset));

        final String finalTargetBlockId = targetBlockId;
        int ry = top + 54;
        for (int i = 0; i < maxVis && (i + scrollOffset) < props.size(); i++) {
            Property<?> prop = props.get(i + scrollOffset);
            String curVal = batchLastValues.getOrDefault(prop.getName(), defaultValMap.getOrDefault(prop.getName(), ""));
            addRenderableWidget(Button.builder(Component.literal("§b" + prop.getName() + " §7→ §e" + curVal + " §a(点此批量切换)"), b -> {
                String nextVal = nextPropertyValueName(prop, curVal);
                batchLastValues.put(prop.getName(), nextVal);
                CompoundTag t = new CompoundTag();
                t.putString("blockId", finalTargetBlockId);
                t.putString("propName", prop.getName());
                t.putString("propValue", nextVal);
                SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.BATCH_EDIT_BLOCK_STATE, t));
                rebuild();
            }).bounds(left + 12, ry + i * 22, W - 24, 19).build());
        }
        addScrollArrows(props.size(), maxVis, maxScroll);
    }

    private void addScrollArrows(int total, int maxVis, int maxScroll) {
        if (total > maxVis) {
            addRenderableWidget(Button.builder(Component.literal("▲"), b -> {
                scrollOffset = Math.max(0, scrollOffset - 1);
                rebuild();
            }).bounds(left + W - 56, top + H - 22, 22, 16).build());
            addRenderableWidget(Button.builder(Component.literal("▼"), b -> {
                scrollOffset = Math.min(maxScroll, scrollOffset + 1);
                rebuild();
            }).bounds(left + W - 32, top + H - 22, 22, 16).build());
        }
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static String propertyValueName(Property prop, Comparable val) {
        return prop.getName(val);
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static String nextPropertyValueName(Property prop, String currentName) {
        List<Comparable> vals = new ArrayList<>(prop.getPossibleValues());
        if (vals.isEmpty()) return currentName;
        int idx = 0;
        for (int i = 0; i < vals.size(); i++) {
            if (prop.getName(vals.get(i)).equals(currentName)) {
                idx = i;
                break;
            }
        }
        Comparable next = vals.get((idx + 1) % vals.size());
        return prop.getName(next);
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static <T extends Comparable<T>> BlockState cycleProp(BlockState st, Property<T> prop) {
        List<T> vals = new ArrayList<>(prop.getPossibleValues());
        if (vals.size() <= 1) return st;
        int idx = vals.indexOf(st.getValue(prop));
        return st.setValue(prop, vals.get((idx + 1) % vals.size()));
    }

    private void sendSingleUpdatedState() {
        if (singleState == null || targetPos == null) return;
        CompoundTag t = new CompoundTag();
        if (displayId!=-1) {
            t.putString("op","modify");
            t.putString("sub","attribute");
            t.putInt("entityId",displayId);
            t.putString("block",BlockStateParser.serialize(singleState));
            SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.DISPLAY_ENTITY_OP,t));
            return;
        }
        t.putLong("pos", targetPos.asLong());
        t.putString("state", BlockStateParser.serialize(singleState));
        SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.EDIT_BLOCK_STATE, t));
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double delta) {
        scrollOffset = Math.max(0, scrollOffset + (delta > 0 ? -1 : 1));
        rebuild();
        return true;
    }

    @Override
    public void render(GuiGraphics gg, int mouseX, int mouseY, float partialTick) {
        gg.fill(0, 0, this.width, this.height, 0x60000000);
        gg.fill(left, top, left + W, top + H, 0xEC141923);
        gg.fill(left, top, left + W, top + 26, 0xFF1A2232);
        gg.renderOutline(left, top, W, H, 0xFF5AE2FF);

        gg.drawString(font, batchMode ? "选区批量编辑属性" : "编辑方块属性 (点击切换)", left + 10, top + 9, 0xFF5AE2FF, false);

        if (!batchMode) {
            if (singleState != null && targetPos != null) {
                ItemStack icon = new ItemStack(singleState.getBlock().asItem());
                if (!icon.isEmpty()) gg.renderItem(icon, left + 12, top + 30);
                gg.drawString(font, singleState.getBlock().getName().getString()
                        + "  (" + targetPos.getX() + "," + targetPos.getY() + "," + targetPos.getZ() + ")",
                        left + 32, top + 34, 0xFFE8F1FF, false);
                if (singleState.getProperties().isEmpty()) {
                    gg.drawCenteredString(font, "§7该方块没有可修改的状态属性", left + W / 2, top + 108, 0xFF9BB0C9);
                }
            } else {
                gg.drawCenteredString(font, "§7准星未对准方块（可切到右上角「选区批量」）", left + W / 2, top + 108, 0xFF9BB0C9);
            }
        }
        gg.drawString(font, "§7提示: 所有属性修改均支持撤销/重做", left + 10, top + H - 15, 0xFF8EA4C0, false);
        super.render(gg, mouseX, mouseY, partialTick);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
