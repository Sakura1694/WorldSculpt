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
import com.worldsculpt.common.DoorLayout;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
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
    private static final int W = 306;
    private static final int H = 230;
    private float yaw=-30,pitch=19;
    private boolean existingDouble,doubleDoor;
    private BlockState original,batchSample;

    private int displayId=-1;
    public BlockAttributeScreen(net.minecraft.world.entity.Display.BlockDisplay d) {
        this(d.blockPosition(),false);
        var tag=new CompoundTag();
        d.saveWithoutId(tag);
        singleState=net.minecraft.nbt.NbtUtils.readBlockState(net.minecraft.core.registries.BuiltInRegistries.BLOCK.asLookup(),
                tag.getCompound("block_state"));
        displayId=d.getId();
        existingDouble=doubleDoor=ClientState.get().doubleDoors.contains(displayId);
        batchMode=false;
    }
    @Nullable private final BlockPos targetPos;
    @Nullable private BlockState singleState;
    private boolean batchMode;
    private int batchFilterIndex = 0; // 0 = all blocks in selection, 1..N = specific scanned block entry
    private long lastSeenAttrVersion = -1L;
    private final Map<String,BlockState> batchSamples=new LinkedHashMap<>();
    private String sampleId="";

    private static <T extends Comparable<T>> BlockState updateSample(BlockState state,Property<T> property,String value) {
        if (property==null) return state;
        return property.getValue(value).map(v->state.setValue(property,v)).orElse(state);
    }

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
        if (original==null) original=singleState;
        if (displayId<0 && ClientState.get().hasSelection) {
            SculptNetwork.sendToServer(C2SActionPacket.simple(C2SActionPacket.ActionType.SCAN_SELECTION_ATTRS));
        }
        rebuild();
    }

    @Override
    public void tick() {
        super.tick();
        if (batchMode && lastSeenAttrVersion != ClientState.get().selectionAttrVersion) {
            lastSeenAttrVersion = ClientState.get().selectionAttrVersion;
            batchSamples.clear();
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
        boolean door = singleState.getBlock() instanceof DoorBlock;
        var props = new ArrayList<>(singleState.getProperties());
        if (door) props.remove(DoorBlock.HALF);
        int maxVis = 7;
        int maxScroll = Math.max(0,props.size()-maxVis);
        scrollOffset = Math.max(0, Math.min(maxScroll,scrollOffset));
        for (int i=0;i<maxVis && i+scrollOffset<props.size();i++) {
            var prop = props.get(i+scrollOffset);
            String value = propertyValueName(prop,singleState.getValue(prop));
            String title = local(prop.getName())+"  §e"+local(value);
            var button = Button.builder(Component.literal(title),b->{
                singleState=cycleProp(singleState,prop);
                rebuild();
            }).bounds(left+145,top+49+i*19,151,17).build();
            button.setTooltip(net.minecraft.client.gui.components.Tooltip.create(Component.literal(prop.getName()+" = "+value)));
            addRenderableWidget(button);
        }
        addScrollArrows(props.size(),maxVis,maxScroll);
        addRenderableWidget(Button.builder(Component.literal("↶"),b->yaw-=45).bounds(left+10,top+162,26,18).build());
        addRenderableWidget(Button.builder(Component.literal("正视"),b->{
            yaw=door ? -singleState.getValue(DoorBlock.FACING).toYRot()+180 : 0;
            pitch=0;
        }).bounds(left+38,top+162,70,18).build());
        addRenderableWidget(Button.builder(Component.literal("↷"),b->yaw+=45).bounds(left+110,top+162,26,18).build());
        if (door) {
            var pair=Button.builder(Component.literal(doubleDoor?"§b双开门 ✓":"补成双开门"),b->{
                doubleDoor=!doubleDoor;
                rebuild();
            }).bounds(left+10,top+186,126,18).build();
            pair.active=!existingDouble;
            pair.setTooltip(net.minecraft.client.gui.components.Tooltip.create(Component.literal("在门把手一侧补齐另一扇门，两扇门的铰链朝外。应用后可整体撤销。")));
            addRenderableWidget(pair);
        }
        addRenderableWidget(Button.builder(Component.literal("重置"),b->{
            singleState=original;
            doubleDoor=existingDouble;
            rebuild();
        }).bounds(left+145,top+186,54,18).build());
        addRenderableWidget(Button.builder(Component.literal("§a应用修改"),b->{
            sendSingleUpdatedState();
            onClose();
        }).bounds(left+201,top+186,95,18).build());
    }

    private static String local(String value) {
        return switch (value) {
            case "hinge" -> "铰链"; case "facing" -> "朝向"; case "open" -> "打开";
            case "powered" -> "通电"; case "left" -> "左"; case "right" -> "右";
            case "north" -> "北"; case "south" -> "南"; case "east" -> "东"; case "west" -> "西";
            case "true" -> "是"; case "false" -> "否"; case "waterlogged" -> "含水";
            case "half" -> "半部"; case "top" -> "顶部"; case "bottom" -> "底部";
            case "axis" -> "轴向"; case "shape" -> "形状"; case "lit" -> "点亮";
            default -> value;
        };
    }

    @Override public boolean mouseDragged(double x,double y,int button,double dx,double dy) {
        if (button==0 && x>=left+10 && x<left+136 && y>=top+49 && y<top+161) {
            yaw+=(float)dx*1.8f;
            pitch=Math.max(-75,Math.min(75,pitch+(float)dy));
            return true;
        }
        return super.mouseDragged(x,y,button,dx,dy);
    }

    private void preview(GuiGraphics g,BlockState state) {
        int x=left+10,y=top+49;
        g.fillGradient(x,y,x+126,y+111,0xFF101823,0xFF213447);
        g.renderOutline(x,y,126,111,0xFF385774);
        boolean door=state.getBlock() instanceof DoorBlock;
        boolean pair=door && doubleDoor && !batchMode;
        var dir=pair ? DoorLayout.beside(state) : null;
        float size=pair?32:door?38:52;
        var pose=g.pose();
        g.flush();
        pose.pushPose();
        try {
            pose.translate(x+63,y+51,140);
            pose.scale(size,-size,size);
            pose.mulPose(com.mojang.math.Axis.XP.rotationDegrees(pitch));
            pose.mulPose(com.mojang.math.Axis.YP.rotationDegrees(yaw));
            pose.translate(-.5-(pair?dir.getStepX()*.5:0),door?-1:-.5,-.5-(pair?dir.getStepZ()*.5:0));
            for (int leaf=0;leaf<(pair?2:1);leaf++) {
                if (leaf==1) {
                    pose.translate(dir.getStepX(),0,dir.getStepZ());
                    state=DoorLayout.opposite(state);
                }
                for (int half=0;half<(door?2:1);half++) {
                    if (door) state=state.setValue(DoorBlock.HALF,half==0?DoubleBlockHalf.LOWER:DoubleBlockHalf.UPPER);
                    pose.translate(0,half,0);
                    minecraft.getBlockRenderer().renderSingleBlock(state,pose,g.bufferSource(),0xf000f0,
                            net.minecraft.client.renderer.texture.OverlayTexture.NO_OVERLAY);
                    pose.translate(0,-half,0);
                }
            }
            g.flush();
        } finally {
            pose.popPose();
        }
        g.drawCenteredString(font,batchMode?"样本预览 · 拖动旋转":"拖动旋转",x+63,y+98,0xFF9FC4D7);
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
                sampleId="";
                scrollOffset = 0;
                rebuild();
            }
        }).bounds(left + 12, top + 30, W - 24, 18).build());

        for (var entry:entries) batchSamples.computeIfAbsent(entry.blockId(),k->ClientState.parseBlockState(entry.sampleStateStr()));
        if (!entries.isEmpty() && !batchSamples.containsKey(sampleId)) sampleId=entries.get(Math.max(0,batchFilterIndex-1)).blockId();
        batchSample=batchSamples.get(sampleId);
        if (entries.isEmpty()) return;

        // Gather unique editable properties across filtered entry/entries
        Map<String, Property<?>> propMap = new LinkedHashMap<>();
        Map<String, String> defaultValMap = new LinkedHashMap<>();
        String targetBlockId = "";

        if (batchFilterIndex == 0) {
            for (S2CSelectionAttrsPacket.AttrBlockEntry e : entries) {
                BlockState st = batchSamples.get(e.blockId());
                for (Property<?> p : st.getProperties()) {
                    propMap.putIfAbsent(p.getName(), p);
                    defaultValMap.putIfAbsent(p.getName(), propertyValueName(p, st.getValue(p)));
                }
            }
        } else {
            S2CSelectionAttrsPacket.AttrBlockEntry e = entries.get(batchFilterIndex - 1);
            targetBlockId = e.blockId();
            BlockState st = batchSamples.get(e.blockId());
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
            String curVal = defaultValMap.getOrDefault(prop.getName(), "");
            addRenderableWidget(Button.builder(Component.literal(local(prop.getName())+" §7→ §e"+local(curVal)), b -> {
                String nextVal = nextPropertyValueName(prop, curVal);
                sampleId="";
                for (var entry:batchSamples.entrySet()) {
                    if (!finalTargetBlockId.isEmpty() && !entry.getKey().equals(finalTargetBlockId)) continue;
                    var st=entry.getValue();
                    var property=st.getBlock().getStateDefinition().getProperty(prop.getName());
                    if (property!=null && sampleId.isEmpty()) sampleId=entry.getKey();
                    entry.setValue(updateSample(st,property,nextVal));
                }
                CompoundTag t = new CompoundTag();
                t.putString("blockId", finalTargetBlockId);
                t.putString("propName", prop.getName());
                t.putString("propValue", nextVal);
                SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.BATCH_EDIT_BLOCK_STATE, t));
                rebuild();
            }).bounds(left+145,ry+i*21,151,18).build());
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
            t.putBoolean("doubleDoor",doubleDoor);
            t.putString("block",BlockStateParser.serialize(singleState));
            SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.DISPLAY_ENTITY_OP,t));
            return;
        }
        t.putBoolean("doubleDoor",doubleDoor);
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

        gg.drawString(font, batchMode ? "选区批量编辑属性" : displayId>=0 ? "实体属性" : "方块属性", left + 10, top + 9, 0xFF5AE2FF, false);

        if (batchMode && batchSample!=null) preview(gg,batchSample);
        if (!batchMode) {
            if (singleState != null && targetPos != null) {
                preview(gg,singleState);
                ItemStack icon = new ItemStack(singleState.getBlock().asItem());
                if (!icon.isEmpty()) gg.renderItem(icon, left + 12, top + 30);
                gg.drawString(font, singleState.getBlock().getName().getString()
                        + "  (" + targetPos.getX() + "," + targetPos.getY() + "," + targetPos.getZ() + ")",
                        left + 32, top + 34, 0xFFE8F1FF, false);
                if (singleState.getProperties().isEmpty()) {
                    gg.drawCenteredString(font, "§7无可调状态", left + 220, top + 108, 0xFF9BB0C9);
                }
            } else {
                gg.drawCenteredString(font, "§7准星未对准方块（可切到右上角「选区批量」）", left + W / 2, top + 108, 0xFF9BB0C9);
            }
        }
        gg.drawString(font, batchMode?"§7批量操作点击即生效，可撤销":"§7应用后生效，关闭放弃修改", left + 10, top + H - 15, 0xFF8EA4C0, false);
        super.render(gg, mouseX, mouseY, partialTick);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
