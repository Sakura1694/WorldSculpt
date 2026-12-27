package com.worldsculpt.client.gui;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.worldsculpt.common.BlockAttributeLocalization;
import com.worldsculpt.client.ClientState;
import com.worldsculpt.client.PaletteStorage;
import com.worldsculpt.common.DoorLayout;
import com.worldsculpt.network.C2SActionPacket;
import com.worldsculpt.network.S2CSelectionAttrsPacket;
import com.worldsculpt.network.SculptNetwork;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractButton;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.network.chat.Component;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Display;
import com.worldsculpt.client.DisplayAttributePreview;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.LayeredCauldronBlock;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraftforge.client.model.data.ModelData;
import org.joml.Matrix4f;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;

/**
 * v4.0.0 Overhauled Block & Display Entity Attribute Editor:
 * - No dark fullscreen scrim: bright unobstructed 3D world behind
 * - Draggable title bar with persistent position + Center reset button
 * - 0%-100% transparency slider with sleek dark-glass styling
 * - Live WYSIWYG world preview (real world block ghost + waterlogged overlay / live client DisplayEntity update)
 * - Left-click next, right-click previous, hover scroll-wheel cycling
 * - Fixed 3D turntable previews for waterlogged blocks, animated BlockEntities (chests/shulkers/beds/signs),
 *   biome-tinted leaves/grass, redstone power wire, and water cauldrons
 * - Full Chinese property name & value dictionary (BlockAttributeLocalization)
 */
public class BlockAttributeScreen extends Screen {
    private static final int W = 310;
    private static final int H = 232;

    private float yaw = -30f;
    private float pitch = 19f;
    private boolean existingDouble;
    private boolean doubleDoor;
    private BlockState original;
    private BlockState batchSample;

    private int displayId = -1;
    @Nullable private DisplayAttributePreview displayPreview;

    @Nullable private final BlockPos targetPos;
    @Nullable private BlockState singleState;
    private boolean batchMode;
    private Set<String> targets = Set.of(); // Empty only when "all types" is explicitly chosen.
    private boolean targetChosen;
    private boolean openPicker = true;
    private boolean waitingForScan;
    private long lastSeenAttrVersion = -1L;
    private final Map<String, BlockState> batchSamples = new LinkedHashMap<>();
    private String sampleId = "";

    private int left, top;
    private int scrollOffset = 0;
    private boolean draggingPanel = false;
    private double dragOffsetX = 0;
    private double dragOffsetY = 0;
    private final List<PropButton> propButtons = new ArrayList<>();

    public BlockAttributeScreen(Display.BlockDisplay d) {
        this(d.blockPosition(), false);
        CompoundTag tag = new CompoundTag();
        d.saveWithoutId(tag);
        this.singleState = NbtUtils.readBlockState(BuiltInRegistries.BLOCK.asLookup(), tag.getCompound("block_state"));
        this.displayId = d.getId();
        this.displayPreview = new DisplayAttributePreview(d, singleState);
        this.existingDouble = this.doubleDoor = ClientState.get().doubleDoors.contains(displayId);
        this.batchMode = false;
    }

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

    private static <T extends Comparable<T>> BlockState updateSample(BlockState state, Property<T> property, String value) {
        if (property == null) return state;
        return property.getValue(value).map(v -> state.setValue(property, v)).orElse(state);
    }

    private void computePanelOrigin() {
        PaletteStorage.StorageData cfg = PaletteStorage.get();
        int x, y;
        if (cfg.attrUseCustomPos) {
            x = Math.round(cfg.attrRelX * this.width) - W / 2;
            y = Math.round(cfg.attrRelY * this.height) - H / 2;
        } else {
            x = (this.width - W) / 2;
            y = (this.height - H) / 2;
        }
        this.left = Math.max(4, Math.min(Math.max(4, this.width - W - 4), x));
        this.top = Math.max(4, Math.min(Math.max(4, this.height - H - 4), y));
    }

    @Override
    protected void init() {
        super.init();
        computePanelOrigin();
        if (original == null) original = singleState;
        if (batchMode && lastSeenAttrVersion < 0) requestScan();
        rebuild();
    }

    private void requestScan() {
        lastSeenAttrVersion = ClientState.get().selectionAttrVersion;
        if (!ClientState.get().hasPermission) {
            waitingForScan = false;
            return;
        }
        waitingForScan = true;
        openPicker = true;
        SculptNetwork.sendToServer(C2SActionPacket.simple(C2SActionPacket.ActionType.SCAN_SELECTION_ATTRS));
    }

    void setBatchTargets(Set<String> ids) {
        targetChosen = true;
        targets = Set.copyOf(ids);
        sampleId = "";
        scrollOffset = 0;
    }

    private void showPicker() {
        minecraft.setScreen(new AttributeTargetsScreen(this,ClientState.get().selectionAttrEntries,targets));
    }

    @Override
    public void tick() {
        super.tick();
        if (batchMode && lastSeenAttrVersion != ClientState.get().selectionAttrVersion) {
            lastSeenAttrVersion = ClientState.get().selectionAttrVersion;
            waitingForScan = false;
            batchSamples.clear();
            rebuild();
            if (openPicker && !ClientState.get().selectionAttrEntries.isEmpty()) {
                openPicker = false;
                showPicker();
            }
        }
    }

    // The current Screen owns the draft. Replacing it removes both previews, even without onClose().
    public record BlockDraft(BlockPos pos, BlockState state, boolean doubleDoor) {}

    @Nullable public BlockDraft blockDraft() {
        if (displayPreview != null || batchMode || targetPos == null || singleState == null
                || (singleState.equals(original) && doubleDoor == existingDouble)) return null;
        return new BlockDraft(targetPos, singleState, doubleDoor);
    }

    public boolean renderDisplayDraft(Display.BlockDisplay display, BlockState live, PoseStack pose,
            net.minecraft.client.renderer.MultiBufferSource buffers, int light) {
        return displayPreview != null && singleState != null && !batchMode
                && (!singleState.equals(original) || doubleDoor != existingDouble)
                && displayPreview.render(display, live, singleState, doubleDoor, existingDouble, pose, buffers, light);
    }

    private void rebuild() {
        clearWidgets();
        propButtons.clear();
        ClientState state = ClientState.get();

        // Top title bar action buttons (right-aligned)
        int rx = left + W - 6;
        rx -= 34;
        addRenderableWidget(new GlassButton(rx, top + 5, 34, 15, "关闭", false, this::onClose));
        rx -= 36;
        addRenderableWidget(new GlassButton(rx, top + 5, 34, 15, "居中", false, () -> {
            PaletteStorage.StorageData cfg = PaletteStorage.get();
            cfg.attrUseCustomPos = false;
            cfg.attrRelX = 0.5f;
            cfg.attrRelY = 0.5f;
            PaletteStorage.save();
            computePanelOrigin();
            rebuild();
        }));
        if (displayId == -1 && singleState != null && state.hasSelection) {
            rx -= 64;
            addRenderableWidget(new GlassButton(rx, top + 5, 62, 15,
                    batchMode ? "§b选区批量" : "切批量", batchMode, () -> {
                batchMode = !batchMode;
                scrollOffset = 0;
                if (batchMode) requestScan();
                rebuild();
            }));
        }

        if (batchMode) {
            buildBatchWidgets(state);
        } else {
            buildSingleWidgets();
        }

        // Bottom-left transparency slider (0%..100%, persisted)
        addRenderableWidget(new AttrAlphaSlider(left + 10, top + H - 22, 126, 15));
    }

    private void buildSingleWidgets() {
        if (singleState == null) return;
        boolean door = singleState.getBlock() instanceof DoorBlock;
        List<Property<?>> props = new ArrayList<>(singleState.getProperties());
        if (displayId < 0) props.removeIf(p -> !com.worldsculpt.common.BlockTinker.editable(p));
        else if (door) props.remove(DoorBlock.HALF);

        int maxVis = 7;
        int maxScroll = Math.max(0, props.size() - maxVis);
        scrollOffset = Math.max(0, Math.min(maxScroll, scrollOffset));

        for (int i = 0; i < maxVis && i + scrollOffset < props.size(); i++) {
            Property<?> prop = props.get(i + scrollOffset);
            String rawVal = propertyValueName(prop, singleState.getValue(prop));
            boolean isUnsupportedDisplayWater = displayId >= 0 && prop == BlockStateProperties.WATERLOGGED;
            String label = isUnsupportedDisplayWater
                    ? ("§7" + BlockAttributeLocalization.translatePropName(prop.getName()) + "  否 (不支持)")
                    : (BlockAttributeLocalization.translatePropName(prop.getName()) + "  §e"
                        + BlockAttributeLocalization.translatePropValue(prop.getName(), rawVal));

            PropButton pb = new PropButton(left + 146, top + 49 + i * 19, 154, 17, label, !isUnsupportedDisplayWater,
                    step -> {
                        if (isUnsupportedDisplayWater || singleState == null) return;
                        singleState = cycleProp(singleState, prop, step);
                        rebuild();
                    });
            if (isUnsupportedDisplayWater) {
                pb.setTooltip(Tooltip.create(Component.literal("MC 原版展示实体不支持渲染含水效果")));
            } else {
                pb.setTooltip(Tooltip.create(Component.literal(prop.getName() + " = " + rawVal + "\n左键下一项 · 右键上一项 · 悬停滚轮切换")));
            }
            propButtons.add(pb);
            addRenderableWidget(pb);
        }
        addScrollArrows(props.size(), maxVis, maxScroll);

        // Turntable controls
        addRenderableWidget(new GlassButton(left + 10, top + 163, 26, 17, "↶", false, () -> yaw -= 45f));
        addRenderableWidget(new GlassButton(left + 38, top + 163, 70, 17, "正视", false, () -> {
            yaw = door ? -singleState.getValue(DoorBlock.FACING).toYRot() + 180f : 0f;
            pitch = 0f;
        }));
        addRenderableWidget(new GlassButton(left + 110, top + 163, 26, 17, "↷", false, () -> yaw += 45f));

        // Action row
        if (door) {
            GlassButton pair = new GlassButton(left + 10, top + 186, 126, 17,
                    doubleDoor ? "§b双开门 ✓" : "补成双开门", doubleDoor, () -> {
                if (!existingDouble) {
                    doubleDoor = !doubleDoor;
                    rebuild();
                }
            });
            pair.active = !existingDouble;
            pair.setTooltip(Tooltip.create(Component.literal("在门把手一侧补齐另一扇门，两扇门的铰链朝外。应用后可整体撤销。")));
            addRenderableWidget(pair);
        }
        addRenderableWidget(new GlassButton(left + 146, top + 186, 54, 17, "重置", false, () -> {
            singleState = original;
            doubleDoor = existingDouble;
            rebuild();
        }));
        addRenderableWidget(new GlassButton(left + 202, top + 186, 98, 17, "§a应用修改", true, () -> {
            sendSingleUpdatedState();
            onClose();
        }));
    }

    private void buildBatchWidgets(ClientState state) {
        List<S2CSelectionAttrsPacket.AttrBlockEntry> entries = state.selectionAttrEntries;
        batchSample = null;
        if (!state.hasPermission) {
            addRenderableWidget(new GlassButton(left+10,top+29,W-20,17,
                    "选区批量修改需要创造模式或 OP",false,()->{})).active=false;
            return;
        }
        if (waitingForScan || entries.isEmpty()) {
            addRenderableWidget(new GlassButton(left+10,top+29,W-20,17,
                    waitingForScan ? "正在扫描选区…" : "暂无可调属性方块 · 重新扫描",false,()->{
                requestScan();
                rebuild();
            })).active = !waitingForScan;
            return;
        }
        if (!targetChosen) {
            addRenderableWidget(new GlassButton(left+10,top+29,W-20,17,
                    "选择要修改的方块类型 ▾", true, this::showPicker));
            return;
        }
        String targetLabel = targets.isEmpty() ? "全部可调方块 (" + entries.size() + " 类)"
                : targets.size()==1 ? ClientState.getBlockDisplayName(targets.iterator().next())
                : "已勾选 " + targets.size() + " 类";
        addRenderableWidget(new GlassButton(left+10,top+29,W-68,17,
                "方块列表  §b" + font.plainSubstrByWidth(targetLabel,W-143) + "  ▾",true,this::showPicker));
        addRenderableWidget(new GlassButton(left+W-56,top+29,46,17,"重扫",false,()->{
            requestScan();
            rebuild();
        }));
        Map<String, Property<?>> propMap = new LinkedHashMap<>();
        Map<String, String> defaultValMap = new LinkedHashMap<>();
        var selected = entries.stream().filter(e -> targets.isEmpty() || targets.contains(e.blockId())).toList();
        if (selected.isEmpty()) return;
        // Leave room for the channel, action and property tags within the serverbound packet.
        if (targets.size()>1 && selected.stream().mapToLong(e->e.blockId().length()+2L).sum()>30000) {
            addRenderableWidget(new GlassButton(left+10,top+49,W-20,17,
                    "勾选内容过长，请分批操作",false,()->{})).active=false;
            return;
        }
        for (var e : selected) {
            BlockState st = batchSamples.computeIfAbsent(e.blockId(), k -> ClientState.parseBlockState(e.sampleStateStr()));
            for (Property<?> p : st.getProperties()) {
                if (!com.worldsculpt.common.BlockTinker.editable(p)) continue;
                propMap.putIfAbsent(p.getName(), p);
                defaultValMap.putIfAbsent(p.getName(), propertyValueName(p, st.getValue(p)));
            }
        }
        if (selected.stream().noneMatch(e -> e.blockId().equals(sampleId))) sampleId = selected.get(0).blockId();
        batchSample = batchSamples.get(sampleId);

        List<Property<?>> props = new ArrayList<>(propMap.values());
        int maxVis = 7;
        int maxScroll = Math.max(0, props.size() - maxVis);
        scrollOffset = Math.max(0, Math.min(maxScroll, scrollOffset));

        int ry = top + 49;
        for (int i = 0; i < maxVis && (i + scrollOffset) < props.size(); i++) {
            Property<?> prop = props.get(i + scrollOffset);
            String curVal = defaultValMap.getOrDefault(prop.getName(), "");
            String label = BlockAttributeLocalization.translatePropName(prop.getName())
                    + " §7→ §e" + BlockAttributeLocalization.translatePropValue(prop.getName(), curVal);
            PropButton pb = new PropButton(left + 146, ry + i * 20, 154, 18, label, true, step -> {
                String nextVal = stepPropertyValueName(prop, curVal, step);
                sampleId = "";
                for (var entry : batchSamples.entrySet()) {
                    if (!targets.isEmpty() && !targets.contains(entry.getKey())) continue;
                    BlockState st = entry.getValue();
                    Property<?> property = st.getBlock().getStateDefinition().getProperty(prop.getName());
                    if (property==null || !com.worldsculpt.common.BlockTinker.editable(property)) continue;
                    if (sampleId.isEmpty()) sampleId = entry.getKey();
                    entry.setValue(updateSample(st, property, nextVal));
                }
                CompoundTag t = new CompoundTag();
                // A protocol-7 server without multi-filter support must never treat it as "all".
                t.putString("blockId", targets.isEmpty() ? "" : selected.get(0).blockId());
                if (targets.size() > 1) {
                    ListTag ids = new ListTag();
                    for (var e : selected) ids.add(StringTag.valueOf(e.blockId()));
                    t.put("blockIds", ids);
                }
                t.putString("propName", prop.getName());
                t.putString("propValue", nextVal);
                SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.BATCH_EDIT_BLOCK_STATE, t));
                rebuild();
            });
            pb.setTooltip(Tooltip.create(Component.literal(prop.getName() + " = " + curVal + "\n左键下一项 · 右键上一项 · 悬停滚轮切换（即时生效，可撤销）")));
            propButtons.add(pb);
            addRenderableWidget(pb);
        }
        addScrollArrows(props.size(), maxVis, maxScroll);
    }

    private void addScrollArrows(int total, int maxVis, int maxScroll) {
        if (total > maxVis) {
            addRenderableWidget(new GlassButton(left + W - 52, top + H - 22, 20, 15, "▲", false, () -> {
                scrollOffset = Math.max(0, scrollOffset - 1);
                rebuild();
            }));
            addRenderableWidget(new GlassButton(left + W - 30, top + H - 22, 20, 15, "▼", false, () -> {
                scrollOffset = Math.min(maxScroll, scrollOffset + 1);
                rebuild();
            }));
        }
    }

    @Override
    public boolean mouseClicked(double mx, double my, int button) {
        // Right-click on a property button cycles backwards
        if (button == 1) {
            for (PropButton pb : propButtons) {
                if (pb.active && pb.isMouseOver(mx, my)) {
                    pb.cycle(-1);
                    return true;
                }
            }
        }
        if (super.mouseClicked(mx, my, button)) return true;
        // Drag panel via top 24px title bar
        if (button == 0 && mx >= left && mx <= left + W && my >= top && my <= top + 24) {
            draggingPanel = true;
            dragOffsetX = mx - left;
            dragOffsetY = my - top;
            return true;
        }
        return false;
    }

    @Override
    public boolean mouseDragged(double x, double y, int button, double dx, double dy) {
        if (draggingPanel && button == 0) {
            int newLeft = (int) Math.round(Math.max(4.0, Math.min(Math.max(4.0, this.width - W - 4), x - dragOffsetX)));
            int newTop = (int) Math.round(Math.max(4.0, Math.min(Math.max(4.0, this.height - H - 4), y - dragOffsetY)));
            if (newLeft != this.left || newTop != this.top) {
                this.left = newLeft;
                this.top = newTop;
                PaletteStorage.StorageData cfg = PaletteStorage.get();
                cfg.attrUseCustomPos = true;
                cfg.attrRelX = (this.left + W / 2.0f) / Math.max(1, this.width);
                cfg.attrRelY = (this.top + H / 2.0f) / Math.max(1, this.height);
                rebuild();
            }
            return true;
        }
        if (button == 0 && x >= left + 10 && x < left + 136 && y >= top + 49 && y < top + 160) {
            yaw += (float) dx * 1.8f;
            pitch = Math.max(-75f, Math.min(75f, pitch + (float) dy));
            return true;
        }
        return super.mouseDragged(x, y, button, dx, dy);
    }

    @Override
    public boolean mouseReleased(double mx, double my, int button) {
        if (draggingPanel && button == 0) {
            draggingPanel = false;
            PaletteStorage.save();
            return true;
        }
        return super.mouseReleased(mx, my, button);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double delta) {
        // Hovering a property button cycles THAT property cleanly
        for (PropButton pb : propButtons) {
            if (pb.active && pb.isMouseOver(mouseX, mouseY)) {
                pb.cycle(delta > 0 ? -1 : 1);
                return true;
            }
        }
        scrollOffset = Math.max(0, scrollOffset + (delta > 0 ? -1 : 1));
        rebuild();
        return true;
    }

    private void renderTintedModelInTurntable(GuiGraphics g, BlockState st, PoseStack pose) {
        Minecraft mc = this.minecraft;
        if (mc == null) return;
        BakedModel model = mc.getBlockRenderer().getBlockModel(st);
        RandomSource rand = RandomSource.create(42L);
        BlockPos tintPos = targetPos != null ? targetPos : (mc.player != null ? mc.player.blockPosition() : BlockPos.ZERO);
        VertexConsumer vc = g.bufferSource().getBuffer(RenderType.translucent());

        boolean drewAny = false;
        for (Direction dir : Direction.values()) {
            rand.setSeed(42L);
            List<BakedQuad> quads = model.getQuads(st, dir, rand, ModelData.EMPTY, null);
            if (!quads.isEmpty()) {
                drewAny = true;
                emitTintedQuads(mc, st, tintPos, quads, pose, vc);
            }
        }
        rand.setSeed(42L);
        List<BakedQuad> general = model.getQuads(st, null, rand, ModelData.EMPTY, null);
        if (!general.isEmpty()) {
            drewAny = true;
            emitTintedQuads(mc, st, tintPos, general, pose, vc);
        }
        if (!drewAny) {
            mc.getBlockRenderer().renderSingleBlock(st, pose, g.bufferSource(), 0xF000F0, OverlayTexture.NO_OVERLAY);
        }
    }

    private static void emitTintedQuads(Minecraft mc, BlockState st, BlockPos tintPos,
                                        List<BakedQuad> quads, PoseStack pose, VertexConsumer vc) {
        PoseStack.Pose last = pose.last();
        for (BakedQuad q : quads) {
            float r = 1.0f, g = 1.0f, b = 1.0f;
            if (q.isTinted()) {
                int tint = mc.getBlockColors().getColor(st, mc.level, tintPos, q.getTintIndex());
                if (tint != -1) {
                    r = ((tint >> 16) & 0xFF) / 255.0f;
                    g = ((tint >> 8) & 0xFF) / 255.0f;
                    b = (tint & 0xFF) / 255.0f;
                }
            }
            vc.putBulkData(last, q, r, g, b, 0xF000F0, OverlayTexture.NO_OVERLAY);
        }
    }

    private static void renderWaterBoxInPose(PoseStack pose, GuiGraphics g,
                                             float x0, float y0, float z0, float x1, float y1, float z1) {
        VertexConsumer vc = g.bufferSource().getBuffer(RenderType.debugQuads());
        Matrix4f m = pose.last().pose();
        float r = 0.16f, gr = 0.56f, b = 0.96f, a = 0.46f;
        // Top
        vc.vertex(m, x0, y1, z0).color(r, gr, b, a).endVertex();
        vc.vertex(m, x0, y1, z1).color(r, gr, b, a).endVertex();
        vc.vertex(m, x1, y1, z1).color(r, gr, b, a).endVertex();
        vc.vertex(m, x1, y1, z0).color(r, gr, b, a).endVertex();
        // Bottom
        vc.vertex(m, x0, y0, z0).color(r * 0.7f, gr * 0.7f, b * 0.8f, a).endVertex();
        vc.vertex(m, x1, y0, z0).color(r * 0.7f, gr * 0.7f, b * 0.8f, a).endVertex();
        vc.vertex(m, x1, y0, z1).color(r * 0.7f, gr * 0.7f, b * 0.8f, a).endVertex();
        vc.vertex(m, x0, y0, z1).color(r * 0.7f, gr * 0.7f, b * 0.8f, a).endVertex();
        // North (-Z)
        vc.vertex(m, x0, y0, z0).color(r * 0.85f, gr * 0.85f, b * 0.9f, a).endVertex();
        vc.vertex(m, x0, y1, z0).color(r * 0.85f, gr * 0.85f, b * 0.9f, a).endVertex();
        vc.vertex(m, x1, y1, z0).color(r * 0.85f, gr * 0.85f, b * 0.9f, a).endVertex();
        vc.vertex(m, x1, y0, z0).color(r * 0.85f, gr * 0.85f, b * 0.9f, a).endVertex();
        // South (+Z)
        vc.vertex(m, x0, y0, z1).color(r * 0.85f, gr * 0.85f, b * 0.9f, a).endVertex();
        vc.vertex(m, x1, y0, z1).color(r * 0.85f, gr * 0.85f, b * 0.9f, a).endVertex();
        vc.vertex(m, x1, y1, z1).color(r * 0.85f, gr * 0.85f, b * 0.9f, a).endVertex();
        vc.vertex(m, x0, y1, z1).color(r * 0.85f, gr * 0.85f, b * 0.9f, a).endVertex();
        // West (-X)
        vc.vertex(m, x0, y0, z0).color(r * 0.8f, gr * 0.8f, b * 0.88f, a).endVertex();
        vc.vertex(m, x0, y0, z1).color(r * 0.8f, gr * 0.8f, b * 0.88f, a).endVertex();
        vc.vertex(m, x0, y1, z1).color(r * 0.8f, gr * 0.8f, b * 0.88f, a).endVertex();
        vc.vertex(m, x0, y1, z0).color(r * 0.8f, gr * 0.8f, b * 0.88f, a).endVertex();
        // East (+X)
        vc.vertex(m, x1, y0, z0).color(r * 0.8f, gr * 0.8f, b * 0.88f, a).endVertex();
        vc.vertex(m, x1, y1, z0).color(r * 0.8f, gr * 0.8f, b * 0.88f, a).endVertex();
        vc.vertex(m, x1, y1, z1).color(r * 0.8f, gr * 0.8f, b * 0.88f, a).endVertex();
        vc.vertex(m, x1, y0, z1).color(r * 0.8f, gr * 0.8f, b * 0.88f, a).endVertex();
    }

    private void preview(GuiGraphics g, BlockState state) {
        int x = left + 10, y = top + 49;
        float alpha = Math.max(0.35f, PaletteStorage.get().attrAlpha);
        int bgA = Math.round(alpha * 235f) & 0xFF;
        g.fillGradient(x, y, x + 126, y + 111, (bgA << 24) | 0x0E1622, (bgA << 24) | 0x1D2F44);
        g.renderOutline(x, y, 126, 111, 0xCC385774);

        boolean isWaterlogged = displayId < 0
                && state.hasProperty(BlockStateProperties.WATERLOGGED)
                && state.getValue(BlockStateProperties.WATERLOGGED);
        boolean isAnimatedBe = state.getRenderShape() == RenderShape.ENTITYBLOCK_ANIMATED;

        if (isAnimatedBe) {
            // Animated BlockEntities (chests, shulkers, beds, signs, banners, skulls, bells, decorated pots)
            ItemStack icon = new ItemStack(state.getBlock().asItem());
            if (!icon.isEmpty()) {
                PoseStack pose = g.pose();
                pose.pushPose();
                pose.translate(x + 63, y + 48, 120);
                pose.scale(3.4f, 3.4f, 1.0f);
                g.renderItem(icon, -8, -8);
                pose.popPose();
            }
            if (isWaterlogged) {
                g.fill(x + 24, y + 20, x + 102, y + 78, 0x442890F5);
            }
        } else {
            boolean door = state.getBlock() instanceof DoorBlock;
            boolean pair = door && doubleDoor && !batchMode;
            Direction dir = pair ? DoorLayout.beside(state) : null;
            float size = pair ? 32f : door ? 38f : 52f;
            PoseStack pose = g.pose();
            g.flush();
            pose.pushPose();
            try {
                pose.translate(x + 63, y + 51, 140);
                pose.scale(size, -size, size);
                pose.mulPose(com.mojang.math.Axis.XP.rotationDegrees(pitch));
                pose.mulPose(com.mojang.math.Axis.YP.rotationDegrees(yaw));
                pose.translate(-.5 - (pair ? dir.getStepX() * .5 : 0), door ? -1 : -.5, -.5 - (pair ? dir.getStepZ() * .5 : 0));
                BlockState renderSt = state;
                for (int leaf = 0; leaf < (pair ? 2 : 1); leaf++) {
                    if (leaf == 1) {
                        pose.translate(dir.getStepX(), 0, dir.getStepZ());
                        renderSt = DoorLayout.opposite(renderSt);
                    }
                    for (int half = 0; half < (door ? 2 : 1); half++) {
                        if (door) {
                            renderSt = renderSt.setValue(DoorBlock.HALF, half == 0 ? DoubleBlockHalf.LOWER : DoubleBlockHalf.UPPER);
                        }
                        pose.translate(0, half, 0);
                        renderTintedModelInTurntable(g, renderSt, pose);
                        if (isWaterlogged && (!door || half == 0)) {
                            renderWaterBoxInPose(pose, g, 0.015f, 0.015f, 0.015f, 0.985f, 0.88f, 0.985f);
                        }
                        if (renderSt.getBlock() instanceof LayeredCauldronBlock
                                && renderSt.hasProperty(LayeredCauldronBlock.LEVEL)) {
                            int lvl = renderSt.getValue(LayeredCauldronBlock.LEVEL);
                            float topY = 0.30f + lvl * 0.21f;
                            renderWaterBoxInPose(pose, g, 0.13f, 0.25f, 0.13f, 0.87f, topY, 0.87f);
                        }
                        pose.translate(0, -half, 0);
                    }
                }
                g.flush();
            } finally {
                pose.popPose();
            }
        }

        // Visual state badges inside turntable box
        int badgeY = y + 4;
        if (isWaterlogged) {
            String wb = "§b含水";
            int bw = font.width(wb) + 6;
            g.fill(x + 122 - bw, badgeY, x + 122, badgeY + 11, 0xBB103048);
            g.renderOutline(x + 122 - bw, badgeY, bw, 11, 0xCC44B8FF);
            g.drawString(font, wb, x + 125 - bw, badgeY + 2, 0xFF7AEAFF, false);
            badgeY += 13;
        }
        if (state.hasProperty(BlockStateProperties.POWER)) {
            int pwr = state.getValue(BlockStateProperties.POWER);
            String rb = "§c⚡" + pwr;
            int bw = font.width(rb) + 6;
            g.fill(x + 122 - bw, badgeY, x + 122, badgeY + 11, 0xBB3A1214);
            g.renderOutline(x + 122 - bw, badgeY, bw, 11, pwr > 0 ? 0xFFFF4444 : 0x88704040);
            g.drawString(font, rb, x + 125 - bw, badgeY + 2, 0xFFFF8888, false);
        }
        g.drawCenteredString(font, isAnimatedBe ? "模型图标预览" : (batchMode ? "样本预览 · 拖动旋转" : "拖动旋转 · 世界实时预览"),
                x + 63, y + 98, 0xFF9FC4D7);
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static String propertyValueName(Property prop, Comparable val) {
        return prop.getName(val);
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static String stepPropertyValueName(Property prop, String currentName, int delta) {
        List<Comparable> vals = new ArrayList<>(prop.getPossibleValues());
        if (vals.isEmpty()) return currentName;
        int idx = 0;
        for (int i = 0; i < vals.size(); i++) {
            if (prop.getName(vals.get(i)).equals(currentName)) {
                idx = i;
                break;
            }
        }
        int nextIdx = Math.floorMod(idx + delta, vals.size());
        return prop.getName(vals.get(nextIdx));
    }

    private static <T extends Comparable<T>> BlockState cycleProp(BlockState st, Property<T> prop, int delta) {
        List<T> vals = new ArrayList<>(prop.getPossibleValues());
        if (vals.size() <= 1) return st;
        int idx = vals.indexOf(st.getValue(prop));
        int nextIdx = Math.floorMod(idx + delta, vals.size());
        return st.setValue(prop, vals.get(nextIdx));
    }

    private void sendSingleUpdatedState() {
        if (singleState == null || targetPos == null) return;
        CompoundTag t = new CompoundTag();
        if (displayId != -1) {
            t.putString("op", "modify");
            t.putString("sub", "attribute");
            if (displayPreview == null || !displayPreview.isCurrent()) return;
            t.putInt("entityId", displayId);
            t.putUUID("expectedDisplay", displayPreview.anchorId());
            t.putString("expectedBlock", BlockStateParser.serialize(original));
            t.putBoolean("doubleDoor", doubleDoor);
            t.putString("block", BlockStateParser.serialize(singleState));
            SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.DISPLAY_ENTITY_OP, t));
            return;
        }
        t.putBoolean("doubleDoor", doubleDoor);
        t.putLong("pos", targetPos.asLong());
        t.putString("expectedBlock", BlockStateParser.serialize(original));
        t.putString("state", BlockStateParser.serialize(singleState));
        SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.EDIT_BLOCK_STATE, t));
    }

    @Override
    public void render(GuiGraphics gg, int mouseX, int mouseY, float partialTick) {
        // No dark fullscreen scrim! Keep the live 3D world completely bright and visible!
        PaletteStorage.StorageData cfg = PaletteStorage.get();
        int bodyA = Math.round(cfg.attrAlpha * 238f) & 0xFF;
        int headA = Math.round(Math.min(1f, cfg.attrAlpha + 0.08f) * 242f) & 0xFF;

        gg.fill(left, top, left + W, top + H, (bodyA << 24) | 0x101622);
        gg.fill(left, top, left + W, top + 24, (headA << 24) | 0x172132);
        gg.fill(left, top, left + W, top + 1, draggingPanel ? 0xFFFFD84D : 0xCC5AE2FF);
        gg.renderOutline(left, top, W, H, draggingPanel ? 0xEEFFD84D : 0xBB3A5C7C);

        String title = batchMode ? "选区批量属性" : (displayId >= 0 ? "实体属性 · 拖标题移动" : "方块属性 · 拖标题移动");
        gg.drawString(font, title, left + 9, top + 8, 0xFF5AE2FF, false);

        if (batchMode && batchSample != null) {
            preview(gg, batchSample);
        }
        if (!batchMode) {
            if (singleState != null && targetPos != null) {
                preview(gg, singleState);
                ItemStack icon = new ItemStack(singleState.getBlock().asItem());
                if (!icon.isEmpty()) gg.renderItem(icon, left + 10, top + 28);
                String nameStr = singleState.getBlock().getName().getString()
                        + " (" + targetPos.getX() + "," + targetPos.getY() + "," + targetPos.getZ() + ")";
                gg.drawString(font, font.plainSubstrByWidth(nameStr, W - 40), left + 30, top + 33, 0xFFE8F1FF, false);
                if (singleState.getProperties().isEmpty()) {
                    gg.drawCenteredString(font, "§7无可调状态", left + 223, top + 104, 0xFF9BB0C9);
                }
                if (!(singleState.getBlock() instanceof DoorBlock)) {
                    boolean dirty = !singleState.equals(original);
                    gg.drawString(font, dirty ? "§a● 世界实时预览中" : "§7世界实时预览就绪", left + 12, top + 190, 0xFFA8C6DC, false);
                }
            } else {
                gg.drawCenteredString(font, "§7准星未对准方块（可切到右上角「批量」）", left + W / 2, top + 108, 0xFF9BB0C9);
            }
        }

        String footer = batchMode ? "§7点击即生效 · 可撤销" : "§7左键+ 右键- 滚轮切";
        gg.drawString(font, footer, left + 146, top + H - 18, 0xFF8EA4C0, false);

        super.render(gg, mouseX, mouseY, partialTick);
    }

    @Override
    public void onClose() {
        PaletteStorage.save();
        super.onClose();
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    private final class GlassButton extends AbstractButton {
        private final boolean accent;
        private final Runnable onPress;

        GlassButton(int x, int y, int w, int h, String label, boolean accent, Runnable onPress) {
            super(x, y, w, h, Component.literal(label));
            this.accent = accent;
            this.onPress = onPress;
        }

        @Override
        public void onPress() {
            onPress.run();
        }

        @Override
        protected void renderWidget(GuiGraphics gg, int mx, int my, float pt) {
            int bg = !active ? 0x88141A24
                    : accent ? (isHovered ? 0xDD1F526E : 0xCC184058)
                    : (isHovered ? 0xD4253348 : 0xC2162030);
            int border = !active ? 0x66303C4C
                    : accent ? (isHovered ? 0xFF7AEAFF : 0xCC42BBE8)
                    : (isHovered ? 0xAA6A8EB4 : 0x88324864);
            gg.fill(getX(), getY(), getX() + width, getY() + height, bg);
            gg.renderOutline(getX(), getY(), width, height, border);
            String txt = getMessage().getString();
            int tw = font.width(txt);
            int tx = getX() + (width - tw) / 2;
            int ty = getY() + (height - 8) / 2;
            gg.drawString(font, font.plainSubstrByWidth(txt, width - 6), Math.max(getX() + 3, tx), ty,
                    !active ? 0xFF6A788A : (accent ? 0xFFFFFFFF : 0xFFD8E4F2), false);
        }

        @Override
        protected void updateWidgetNarration(NarrationElementOutput out) {
            defaultButtonNarrationText(out);
        }
    }

    private final class PropButton extends AbstractButton {
        private final java.util.function.IntConsumer onCycle;

        PropButton(int x, int y, int w, int h, String label, boolean enabled, java.util.function.IntConsumer onCycle) {
            super(x, y, w, h, Component.literal(label));
            this.active = enabled;
            this.onCycle = onCycle;
        }

        void cycle(int delta) {
            if (active) onCycle.accept(delta);
        }

        @Override
        public void onPress() {
            cycle(1);
        }

        @Override
        protected void renderWidget(GuiGraphics gg, int mx, int my, float pt) {
            int bg = !active ? 0x77121822 : (isHovered ? 0xD824364E : 0xC0152030);
            int border = !active ? 0x55303C4C : (isHovered ? 0xCC5AE2FF : 0x88324A68);
            gg.fill(getX(), getY(), getX() + width, getY() + height, bg);
            gg.renderOutline(getX(), getY(), width, height, border);
            if (active && isHovered) {
                gg.fill(getX(), getY(), getX() + 2, getY() + height, 0xFF5AE2FF);
            }
            String txt = getMessage().getString();
            int ty = getY() + (height - 8) / 2;
            gg.drawString(font, font.plainSubstrByWidth(txt, width - 10), getX() + 6, ty,
                    active ? 0xFFE8F1FF : 0xFF708090, false);
        }

        @Override
        protected void updateWidgetNarration(NarrationElementOutput out) {
            defaultButtonNarrationText(out);
        }
    }

    private final class AttrAlphaSlider extends AbstractSliderButton {
        AttrAlphaSlider(int x, int y, int w, int h) {
            super(x, y, w, h, Component.empty(), PaletteStorage.get().attrAlpha);
            updateMessage();
        }

        @Override
        protected void updateMessage() {
            setMessage(Component.literal("透明 " + Math.round(value * 100.0) + "%"));
        }

        @Override
        protected void applyValue() {
            PaletteStorage.StorageData cfg = PaletteStorage.get();
            cfg.attrAlpha = (float) Math.max(0.0, Math.min(1.0, value));
        }

        @Override
        public void onRelease(double mx, double my) {
            super.onRelease(mx, my);
            PaletteStorage.save();
        }

        @Override
        public void renderWidget(GuiGraphics gg, int mx, int my, float pt) {
            gg.fill(getX(), getY(), getX() + width, getY() + height, 0xC0131C2A);
            int fillW = (int) Math.round((width - 2) * value);
            if (fillW > 0) {
                gg.fill(getX() + 1, getY() + 1, getX() + 1 + fillW, getY() + height - 1, 0xAA2A688E);
            }
            int knobX = getX() + 1 + Math.max(0, Math.min(width - 5, fillW - 1));
            gg.fill(knobX, getY() + 1, knobX + 3, getY() + height - 1, isHovered ? 0xFFFFFFFF : 0xFF5AE2FF);
            gg.renderOutline(getX(), getY(), width, height, isHovered ? 0xCC5AE2FF : 0x88324A68);
            String txt = getMessage().getString();
            gg.drawCenteredString(font, txt, getX() + width / 2, getY() + (height - 8) / 2, 0xFFEAF4FF);
        }
    }
}
