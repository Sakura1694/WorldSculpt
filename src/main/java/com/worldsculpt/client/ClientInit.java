package com.worldsculpt.client;

import com.worldsculpt.client.gui.BlockAttributeScreen;
import com.worldsculpt.client.gui.BlueprintConfirmScreen;
import com.worldsculpt.client.gui.WorldSculptScreen;
import com.worldsculpt.common.GeometryParams;
import com.worldsculpt.network.C2SActionPacket;
import com.worldsculpt.network.SculptNetwork;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.client.event.InputEvent;
import net.minecraftforge.client.event.RenderBlockScreenEffectEvent;
import net.minecraftforge.client.event.RenderGuiOverlayEvent;
import net.minecraftforge.client.event.RenderLevelStageEvent;
import net.minecraftforge.client.gui.overlay.VanillaGuiOverlay;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.living.LivingEvent;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.util.ObfuscationReflectionHelper;
import net.minecraftforge.registries.ForgeRegistries;
import org.lwjgl.glfw.GLFW;

import java.lang.reflect.Field;

public final class ClientInit {
    private ClientInit() {}

    public static void init(IEventBus modEventBus) {
        PaletteStorage.load();
        modEventBus.addListener(SculptKeybinds::register);
        MinecraftForge.EVENT_BUS.register(new ClientEvents());
    }

    public static class ClientEvents {
        private static final Field RIGHT_CLICK_DELAY_FIELD = resolveRightClickDelayField();
        private long lastBrushTickMs = 0L;
        private long bulldozerHoldStartMs = 0L;
        private long lastBulldozerBreakMs = 0L;
        private String bulldozerLockedBlockId = "";
        private long lastFluidBreakMs = 0L;
        private long lastLoanHoldMs = 0L;

        private static Field resolveRightClickDelayField() {
            try {
                return ObfuscationReflectionHelper.findField(Minecraft.class, "f_91011_");
            } catch (Throwable ignored) {
                try {
                    Field f = Minecraft.class.getDeclaredField("rightClickDelay");
                    f.setAccessible(true);
                    return f;
                } catch (Throwable ignored2) {
                    return null;
                }
            }
        }

        @SubscribeEvent
        public void onLogin(ClientPlayerNetworkEvent.LoggingIn event) {
            ClientState.get().clearDisplays();
            ClientState.get().resetOnDisconnect();
            SculptNetwork.sendToServer(C2SActionPacket.simple(C2SActionPacket.ActionType.REQUEST_SYNC));
        }

        @SubscribeEvent
        public void onLogout(ClientPlayerNetworkEvent.LoggingOut event) {
            ClientState.get().clearDisplays();
            ClientState.get().resetOnDisconnect();
        }

        /**
         * Client-side NoClip fix: runs inside LivingEntity.tick() AFTER Player.tick() clears noPhysics
         * and BEFORE LocalPlayer.aiStep() / moveTowardsClosestSpace() / Entity.move()!
         */
        @SubscribeEvent
        public void onLivingTick(LivingEvent.LivingTickEvent event) {
            Minecraft mc = Minecraft.getInstance();
            if (mc.player == null || event.getEntity() != mc.player) return;
            ClientState state = ClientState.get();
            if (state.caps.noClip && (mc.player.isCreative() || mc.player.isSpectator()) && mc.player.getAbilities().flying) {
                mc.player.noPhysics = true;
                mc.player.setOnGround(false);
            }
        }

        /** Prevents dark block suffocation overlay from blinding the player when NoClip flying inside walls! */
        @SubscribeEvent
        public void onBlockOverlay(RenderBlockScreenEffectEvent event) {
            if (event.getOverlayType() != RenderBlockScreenEffectEvent.OverlayType.BLOCK) return;
            Minecraft mc = Minecraft.getInstance();
            if (mc.player == null) return;
            ClientState state = ClientState.get();
            if (state.caps.noClip && mc.player.getAbilities().flying) {
                event.setCanceled(true);
            }
        }

        // ==================== CTRL + LETTER SHORTCUTS (C/X/V/Z/Y/D) — OPTION A PRIORITY ====================

        @SubscribeEvent
        public void onKeyInput(InputEvent.Key event) {
            if (event.getAction() != GLFW.GLFW_PRESS) return;
            Minecraft mc = Minecraft.getInstance();
            if (mc.player == null || mc.level == null || mc.screen != null) return;
            if (!Screen.hasControlDown()) return;

            ClientState state = ClientState.get();
            switch (event.getKey()) {
                case GLFW.GLFW_KEY_C -> {
                    if (state.hasSelectedDisplays()) {
                        sendDisplayGroupOp(state, "copy");
                    } else if (state.hasSelection) {
                        SculptNetwork.sendToServer(C2SActionPacket.simple(C2SActionPacket.ActionType.COPY));
                    } else {
                        state.showToast("请先框选区域或选中展示实体再按 Ctrl+C 复制", true);
                    }
                }
                case GLFW.GLFW_KEY_X -> {
                    if (state.hasSelectedDisplays()) {
                        sendDisplayGroupOp(state, "cut");
                    } else if (state.hasSelection) {
                        SculptNetwork.sendToServer(C2SActionPacket.simple(C2SActionPacket.ActionType.PREPARE_MOVE));
                    } else {
                        state.showToast("请先框选区域或选中展示实体再按 Ctrl+X 剪切移动", true);
                    }
                }
                case GLFW.GLFW_KEY_V -> {
                    if (state.displayPreviewActive) {
                        performDisplayPaste(state, Screen.hasShiftDown());
                    } else if (!state.displayPreviewBoxes.isEmpty() && !state.displayPreviewIsCut
                            && (state.isDisplayWorkshopActive() || state.clipboardPreview == null || !state.clipboardPreview.hasData)) {
                        state.displayPreviewActive = true;
                        state.displayPreviewLocked = false;
                        state.showToast("已唤出实体粘贴预览（右键落位自动关闭，Shift+右键连贴）", false);
                    } else if (state.toolMode == ClientState.ToolMode.BLUEPRINT && state.clipboardPreview != null && state.clipboardPreview.hasData) {
                        performBlueprintPaste(state);
                    } else if (state.clipboardPreview != null && state.clipboardPreview.hasData) {
                        state.toolMode = ClientState.ToolMode.BLUEPRINT;
                        state.showToast("已进入蓝图预览（右键或再按 Ctrl+V 粘贴）", false);
                    } else {
                        state.showToast("剪贴板为空，请先 Ctrl+C 复制或加载蓝图", true);
                    }
                }
                case GLFW.GLFW_KEY_Z -> {
                    if (Screen.hasShiftDown()) {
                        SculptNetwork.sendToServer(C2SActionPacket.simple(C2SActionPacket.ActionType.REDO));
                    } else {
                        triggerSmartUndo(state);
                    }
                }
                case GLFW.GLFW_KEY_Y -> {
                    SculptNetwork.sendToServer(C2SActionPacket.simple(C2SActionPacket.ActionType.REDO));
                }
                case GLFW.GLFW_KEY_D -> {
                    performSmartDeselect(state);
                }
                default -> {}
            }
        }

        private void performSmartDeselect(ClientState state) {
            if (state.displayPreviewActive) {
                state.dismissDisplayPreview(false);
                state.showToast("已关闭展示实体粘贴预览（再按 Ctrl+V 可重新粘贴）", false);
            } else if (state.hasSelectedDisplays()) {
                state.clearSelectedDisplays();
                state.showToast("已取消选中全部展示实体", false);
            } else if (state.hasSelection || state.pos1 != null) {
                SculptNetwork.sendToServer(C2SActionPacket.simple(C2SActionPacket.ActionType.DESELECT));
            }
        }

        private void sendDisplayGroupOp(ClientState state, String op) {
            CompoundTag t = new CompoundTag();
            t.putString("op", op);
            t.putIntArray("entityIds", state.getSelectedDisplayIdArray());
            SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.DISPLAY_ENTITY_OP, t));
        }

        private void performDisplayPaste(ClientState state, boolean keepOpen) {
            if (!state.displayPreviewActive) return;
            Vec3 target = state.getCurrentDisplayPreviewTarget();
            CompoundTag t = new CompoundTag();
            t.putString("op", "paste");
            t.putDouble("x", target.x);
            t.putDouble("y", target.y);
            t.putDouble("z", target.z);
            t.putFloat("rotYDeg", state.displayPreviewRotYDeg);
            t.putFloat("pasteScale", state.displayPreviewScale);
            t.putBoolean("flipX", state.displayPreviewFlipX);
            t.putBoolean("flipZ", state.displayPreviewFlipZ);
            t.putBoolean("isCut", state.displayPreviewIsCut);
            SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.DISPLAY_ENTITY_OP, t));
            if (state.displayPreviewIsCut) {
                state.clearDisplayPreview();
            } else if (!keepOpen) {
                // Auto-dismiss paste preview box after pasting 1 entity so it never blocks subsequent play!
                state.dismissDisplayPreview(false);
                state.showToast("已粘贴实体并关闭预览框（按 Ctrl+V 再贴，Shift+右键连贴）", false);
            }
        }

        private void nudgeSelectedDisplays(ClientState state, double dx, double dy, double dz, String dirLabel) {
            if (!state.hasSelectedDisplays()) return;
            CompoundTag t = new CompoundTag();
            t.putString("op", "modify");
            t.putIntArray("entityIds", state.getSelectedDisplayIdArray());
            t.putString("sub", "move");
            t.putDouble("dx", dx);
            t.putDouble("dy", dy);
            t.putDouble("dz", dz);
            SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.DISPLAY_ENTITY_OP, t));
            state.showToast("微移实体 (" + state.selectedDisplayIds.size() + "个) " + dirLabel + " " + Math.round(Math.sqrt(dx*dx+dy*dy+dz*dz)*100)/100.0 + "格", false);
        }

        private void triggerSmartUndo(ClientState state) {
            if (state.toolMode == ClientState.ToolMode.SELECTION
                    && state.canUndoSelPoint
                    && (state.selectionShape == 1 || state.selectionShape == 2 || state.selectionShape == 5)) {
                SculptNetwork.sendToServer(C2SActionPacket.simple(C2SActionPacket.ActionType.SELECT_UNDO_POINT));
            } else {
                SculptNetwork.sendToServer(C2SActionPacket.simple(C2SActionPacket.ActionType.UNDO));
            }
        }

        @SubscribeEvent
        public void onClientTick(TickEvent.ClientTickEvent event) {
            if (event.phase != TickEvent.Phase.END) return;
            Minecraft mc = Minecraft.getInstance();
            if (mc.player == null || mc.level == null) return;
            ClientState state = ClientState.get();
            ClientProjection.get().clientTick();

            // Live crosshair hover highlight detection for Display Entities — ONLY when in Display Workshop or editing entities!
            if (mc.screen == null && state.isDisplayWorkshopActive()) {
                Display hovered = ClientState.raytraceDisplayEntity(ClientState.getToolReach());
                state.hoveredDisplayEntityId = hovered != null ? hovered.getId() : -1;
            } else {
                state.hoveredDisplayEntityId = -1;
            }
            if (state.hasSelectedDisplays()) {
                state.selectedDisplayIds.removeIf(id -> {
                    Entity ent = mc.level.getEntity(id);
                    return !(ent instanceof Display) || ent.isRemoved();
                });
            }

            // Keep NoClip state clean when exiting flight or toggling off
            boolean shouldNoClip = state.caps.noClip && (mc.player.isCreative() || mc.player.isSpectator()) && mc.player.getAbilities().flying;
            if (shouldNoClip) {
                mc.player.noPhysics = true;
                mc.player.setOnGround(false);
            } else if (!mc.player.isSpectator() && mc.player.noPhysics) {
                mc.player.noPhysics = false;
            }

            // Fast Place
            if (state.caps.fastPlace && RIGHT_CLICK_DELAY_FIELD != null) {
                try {
                    if (RIGHT_CLICK_DELAY_FIELD.getInt(mc) > 0) RIGHT_CLICK_DELAY_FIELD.setInt(mc, 0);
                } catch (Throwable ignored) {}
            }

            // Continuous Left-Click Hold Paint in BRUSH / SHATTER mode (disabled for Flood Fill & Water Tool to avoid misclicks!)
            if (state.toolMode == ClientState.ToolMode.BRUSH && !state.waterToolActive
                    && mc.screen == null && mc.options.keyAttack.isDown()) {
                long now = System.currentTimeMillis();
                if (state.brushType != 10 && now - lastBrushTickMs >= 135L) {
                    applyActiveBrushAtAim(state, false);
                }
            }

            // Bulldozer continuous fast-break after 350ms hold warmup (supports optional same-block-only filter!)
            if (state.caps.bulldozer && mc.screen == null && state.toolMode == ClientState.ToolMode.NORMAL
                    && !state.displayPreviewActive && mc.options.keyAttack.isDown()) {
                long now = System.currentTimeMillis();
                if (bulldozerHoldStartMs == 0L) {
                    bulldozerHoldStartMs = now;
                    bulldozerLockedBlockId = "";
                    if (state.caps.bulldozerSameBlockOnly) {
                        double reach0 = state.caps.infiniteReach ? state.caps.reachDistance : 6.0;
                        BlockHitResult hit0 = ClientState.raytraceBlock(reach0);
                        if (hit0 != null) {
                            net.minecraft.resources.ResourceLocation rl = net.minecraft.core.registries.BuiltInRegistries.BLOCK
                                    .getKey(mc.level.getBlockState(hit0.getBlockPos()).getBlock());
                            if (rl != null) bulldozerLockedBlockId = rl.toString();
                        }
                    }
                }
                if (now - bulldozerHoldStartMs > 350L && now - lastBulldozerBreakMs > 55L) {
                    double reach = state.caps.infiniteReach ? state.caps.reachDistance : 6.0;
                    BlockHitResult hit = ClientState.raytraceBlock(reach);
                    if (hit != null) {
                        lastBulldozerBreakMs = now;
                        CompoundTag t = new CompoundTag();
                        t.putString("op", "bulldozer");
                        t.putLong("pos", hit.getBlockPos().asLong());
                        if (state.caps.bulldozerSameBlockOnly && !bulldozerLockedBlockId.isEmpty()) {
                            t.putString("filterBlock", bulldozerLockedBlockId);
                        }
                        SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.BUILDER_CLICK_OP, t));
                    }
                }
            } else {
                bulldozerHoldStartMs = 0L;
                bulldozerLockedBlockId = "";
            }

            // Fluid Interact continuous left-click hold break
            if (state.caps.fluidInteract && mc.screen == null && state.toolMode == ClientState.ToolMode.NORMAL
                    && !state.displayPreviewActive && mc.options.keyAttack.isDown()) {
                long now = System.currentTimeMillis();
                if (now - lastFluidBreakMs > 130L) {
                    double reach = state.caps.infiniteReach ? state.caps.reachDistance : 6.0;
                    BlockHitResult fHit = ClientState.raytraceBlockWithFluids(reach);
                    if (fHit != null && !mc.level.getBlockState(fHit.getBlockPos()).getFluidState().isEmpty()) {
                        lastFluidBreakMs = now;
                        CompoundTag t = new CompoundTag();
                        t.putString("op", "break_fluid");
                        t.putLong("pos", fHit.getBlockPos().asLong());
                        SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.BUILDER_CLICK_OP, t));
                    }
                }
            }

            // Open/Close GUI keybind
            while (SculptKeybinds.OPEN_GUI.consumeClick()) {
                if (mc.screen instanceof WorldSculptScreen) {
                    mc.setScreen(null);
                } else if (mc.screen == null) {
                    SculptNetwork.sendToServer(C2SActionPacket.simple(C2SActionPacket.ActionType.REQUEST_SYNC));
                    if (state.hasSelection) {
                        SculptNetwork.sendToServer(C2SActionPacket.simple(C2SActionPacket.ActionType.SCAN_SELECTION));
                    }
                    mc.setScreen(new WorldSculptScreen());
                }
            }

            if (mc.screen != null) return;

            while (SculptKeybinds.DISPLAY_DELETE.consumeClick()) {
                if (state.hasSelectedDisplays() && !state.displayPreviewActive) displayCommand(state,"delete",0,0,0);
            }
            while (SculptKeybinds.DISPLAY_COLLISION.consumeClick()) {
                if (state.hasSelectedDisplays() && !state.displayPreviewActive) displayCommand(state,"toggle_collision",0,0,0);
            }
            while (SculptKeybinds.UNDO.consumeClick()) {
                triggerSmartUndo(state);
            }
            while (SculptKeybinds.REDO.consumeClick()) {
                SculptNetwork.sendToServer(C2SActionPacket.simple(C2SActionPacket.ActionType.REDO));
            }
            while (SculptKeybinds.SELECT_DISPLAY_ENTITY.consumeClick()) {
                Display hit = ClientState.raytraceDisplayEntity(ClientState.getToolReach());
                if (hit != null) {
                    int id = hit.getId();
                    if (Screen.hasShiftDown()) {
                        if (state.selectedDisplayIds.contains(id)) {
                            state.selectGroup(id,false);
                            state.showToast("已取消勾选 " + ClientState.getDisplayShortName(hit)
                                    + "（当前共 " + state.selectedDisplayIds.size() + " 个）", false);
                        } else {
                            state.selectGroup(id,true);
                            state.showToast("多选加入 " + ClientState.getDisplayShortName(hit)
                                    + "（当前共 " + state.selectedDisplayIds.size() + " 个）", false);
                        }
                    } else {
                        state.selectedDisplayIds.clear();
                        state.selectGroup(id,true);
                        state.showToast("已选中 " + ClientState.getDisplayShortName(hit)
                                + "（Ctrl+C/X 复移 | Alt+方向微移 | Ctrl+D取消）", false);
                    }
                } else {
                    if (state.displayPreviewActive) {
                        state.clearDisplayPreview();
                        state.showToast("已退出实体复制/移动预览", false);
                    } else if (state.hasSelectedDisplays()) {
                        state.clearSelectedDisplays();
                        state.showToast("对准空气：已取消选中全部展示实体", false);
                    } else {
                        state.showToast("准星未对准展示实体（对准实体会亮绿框提示）", true);
                    }
                }
            }
            while (SculptKeybinds.MODE_SELECT.consumeClick()) {
                if (SculptKeybinds.isBoundToMiddleMouse(SculptKeybinds.MODE_SELECT)
                        && (Screen.hasShiftDown() || Screen.hasControlDown())) {
                    continue;
                }
                if (state.toolMode == ClientState.ToolMode.SELECTION) {
                    state.toolMode = ClientState.ToolMode.NORMAL;
                    state.showToast("已退出选区模式（恢复常规建造）", false);
                } else {
                    state.toolMode = ClientState.ToolMode.SELECTION;
                    if (state.selectionShape == 5) {
                        state.showToast("进入【魔棒选区】左键增选 / 右键减选 / Shift+左或右单格微调", false);
                    } else {
                        state.showToast("进入【选区模式】左键点1 / 右键点2（Ctrl+C/X/V 快捷操作）", false);
                    }
                }
            }
            while (SculptKeybinds.MODE_BLUEPRINT.consumeClick()) {
                if (state.toolMode == ClientState.ToolMode.BLUEPRINT) {
                    state.toolMode = ClientState.ToolMode.NORMAL;
                    state.showToast("已退出蓝图预览模式", false);
                } else if ((state.clipboardPreview != null && state.clipboardPreview.hasData) || state.randomStampActive) {
                    state.toolMode = ClientState.ToolMode.BLUEPRINT;
                    String rotHint = buildRotKeyPair();
                    state.showToast("进入【蓝图预览】右键粘贴 / 左键锁定" + (rotHint.isEmpty() ? "" : " / " + rotHint + "旋转"), false);
                } else {
                    state.showToast("剪贴板为空，请按 Ctrl+C 复制选区或按 " + SculptKeybinds.shortNameOr(SculptKeybinds.OPEN_GUI, "面板键") + " 加载蓝图", true);
                }
            }
            while (SculptKeybinds.MODE_BRUSH.consumeClick()) {
                if (state.toolMode == ClientState.ToolMode.BRUSH) {
                    state.toolMode = ClientState.ToolMode.NORMAL;
                    state.showToast("已退出笔刷模式", false);
                } else {
                    state.toolMode = ClientState.ToolMode.BRUSH;
                    state.showToast("进入【笔刷模式】左键涂刷 / 右键撤销 / Shift+滚轮调半径", false);
                }
            }
            while (SculptKeybinds.MODE_GEOMETRY.consumeClick()) {
                if (state.toolMode == ClientState.ToolMode.LIVE_PREVIEW) {
                    state.toolMode = ClientState.ToolMode.NORMAL;
                    state.showToast("已退出立体预览模式", false);
                } else {
                    state.toolMode = ClientState.ToolMode.LIVE_PREVIEW;
                    if (state.liveSubMode == ClientState.LiveSubMode.GEOMETRY
                            && state.geoParams.shapeType == GeometryParams.SHAPE_LINE_CURVE) {
                        state.geoLocked = false;
                        state.markLiveDirty();
                        state.showToast("进入【曲线/桥】左键定起点 → 移动准星预览 → 右键生成", false);
                    } else {
                        state.markLiveDirty();
                        state.showToast("进入【" + state.liveSubMode.label + "】右键生成 / 左键锁定", false);
                    }
                }
            }
            while (SculptKeybinds.TOGGLE_REPLACE.consumeClick()) {
                state.caps.replaceMode = !state.caps.replaceMode;
                state.pushCapabilitiesToServer(state.caps.replaceMode ? "已开启【替换模式】右键方块直接替换" : "已关闭替换模式");
            }
            while (SculptKeybinds.TOGGLE_NOCLIP.consumeClick()) {
                state.caps.noClip = !state.caps.noClip;
                state.pushCapabilitiesToServer(state.caps.noClip ? "已开启【穿块飞行】(飞行时可穿墙)" : "已关闭穿块飞行");
            }
            while (SculptKeybinds.PREVIEW_ROT_CCW.consumeClick()) horizontalKey(state,-1);
            while (SculptKeybinds.PREVIEW_ROT_CW.consumeClick()) horizontalKey(state,1);
            while (SculptKeybinds.PREVIEW_FLIP_X.consumeClick()) flip(state,true);
            while (SculptKeybinds.PREVIEW_FLIP_Z.consumeClick()) flip(state,false);
            while (SculptKeybinds.PREVIEW_LOCK.consumeClick()) {
                togglePreviewLock(state);
            }
            while (SculptKeybinds.VALUE_PLUS.consumeClick()) verticalKey(state,1);
            while (SculptKeybinds.VALUE_MINUS.consumeClick()) verticalKey(state,-1);
            while (SculptKeybinds.QUICK_FILL.consumeClick()) {
                if (state.hasSelection) {
                    SculptNetwork.sendToServer(C2SActionPacket.withPattern(
                            C2SActionPacket.ActionType.FILL, state.buildPatternString()));
                } else {
                    state.showToast("请先框选区域再快捷填充", true);
                }
            }
            while (SculptKeybinds.QUICK_CLEAR.consumeClick()) {
                if (state.hasSelection) {
                    SculptNetwork.sendToServer(C2SActionPacket.simple(C2SActionPacket.ActionType.CLEAR));
                } else {
                    state.showToast("请先框选区域再快捷清空", true);
                }
            }
            while (SculptKeybinds.EXIT_MODE.consumeClick()) state.exitToolMode();
            while (SculptKeybinds.DESELECT.consumeClick()) {
                performSmartDeselect(state);
            }
            while (SculptKeybinds.EDIT_ATTRIBUTES.consumeClick()) {
                if (state.hasSelectedDisplays()) {
                    WorldSculptScreen.openSelectedProperties();
                    continue;
                }
                BlockHitResult hit = ClientState.raytraceBlock(ClientState.getToolReach());
                if (hit != null || state.hasSelection) {
                    if (state.hasSelection) {
                        SculptNetwork.sendToServer(C2SActionPacket.simple(C2SActionPacket.ActionType.SCAN_SELECTION_ATTRS));
                    }
                    mc.setScreen(new BlockAttributeScreen(hit != null ? hit.getBlockPos() : null, hit == null && state.hasSelection));
                } else {
                    state.showToast("请对准方块或先框选区域再编辑属性", true);
                }
            }
            while (SculptKeybinds.TOGGLE_SYMMETRY.consumeClick()) {
                state.caps.symmetryEnabled = !state.caps.symmetryEnabled;
                if (state.caps.symmetryEnabled && state.caps.symmetryOrigin.equals(BlockPos.ZERO)) {
                    BlockHitResult hit = ClientState.raytraceBlock(ClientState.getToolReach());
                    state.caps.symmetryOrigin = hit != null ? hit.getBlockPos() : mc.player.blockPosition();
                }
                state.pushCapabilitiesToServer(state.caps.symmetryEnabled ? "已开启【对称建造】" : "已关闭对称建造");
            }
            while (SculptKeybinds.SET_SYMMETRY_AXIS.consumeClick()) {
                BlockHitResult hit = ClientState.raytraceBlock(ClientState.getToolReach());
                BlockPos target = hit != null ? hit.getBlockPos() : mc.player.blockPosition();
                state.caps.symmetryOrigin = target;
                state.caps.symmetryEnabled = true;
                state.pushCapabilitiesToServer("对称轴已设到 (" + target.getX() + ", " + target.getY() + ", " + target.getZ() + ") 并开启对称");
            }
            while (SculptKeybinds.PROJECTION_LAYER_UP.consumeClick()) {
                ClientProjection proj = ClientProjection.get();
                if (proj.active) {
                    proj.stepLayer(1);
                    state.showToast("蓝图投影切换至: " + proj.getLayerModeLabel(), false);
                } else {
                    state.showToast("当前没有激活的蓝图投影", true);
                }
            }
            while (SculptKeybinds.PROJECTION_LAYER_DOWN.consumeClick()) {
                ClientProjection proj = ClientProjection.get();
                if (proj.active) {
                    proj.stepLayer(-1);
                    state.showToast("蓝图投影切换至: " + proj.getLayerModeLabel(), false);
                } else {
                    state.showToast("当前没有激活的蓝图投影", true);
                }
            }
            while (SculptKeybinds.PROJECTION_TOGGLE.consumeClick()) {
                ClientProjection proj = ClientProjection.get();
                if (proj.active) {
                    proj.visible = !proj.visible;
                    proj.markDirty();
                    state.showToast(proj.visible ? "已显示蓝图投影" : "已隐藏蓝图投影", false);
                } else {
                    state.showToast("当前没有激活的蓝图投影", true);
                }
            }
            while (SculptKeybinds.TOGGLE_LIGHT_OVERLAY.consumeClick()) {
                state.lightOverlayEnabled = !state.lightOverlayEnabled;
                state.showToast(state.lightOverlayEnabled ? "已开启【刷怪光照检测】红X=全天刷怪 黄X=夜晚刷怪" : "已关闭刷怪光照检测", false);
            }
            boolean loanTriggered = false;
            while (SculptKeybinds.PROJECTION_LOAN_PLACE.consumeClick()) {
                loanTriggered = true;
                sendProjectionLoanPlace(mc, state, true);
                lastLoanHoldMs = System.currentTimeMillis();
            }
            if (!loanTriggered && !SculptKeybinds.PROJECTION_LOAN_PLACE.isUnbound() && SculptKeybinds.PROJECTION_LOAN_PLACE.isDown()) {
                long nowMs = System.currentTimeMillis();
                if (nowMs - lastLoanHoldMs >= 190L) {
                    lastLoanHoldMs = nowMs;
                    sendProjectionLoanPlace(mc, state, false);
                }
            }
        }

        private void sendProjectionLoanPlace(Minecraft mc, ClientState state, boolean showMissToast) {
            ClientProjection proj = ClientProjection.get();
            if (!proj.active || !proj.visible) {
                if (showMissToast) state.showToast("当前没有激活的蓝图投影", true);
                return;
            }
            if (proj.hoveredBlock == null) {
                if (showMissToast) state.showToast("请将准星对准蓝图投影中缺失或朝向错误的方块", true);
                return;
            }
            CompoundTag t = new CompoundTag();
            t.putString("reqId", java.util.UUID.randomUUID().toString());
            if (proj.chainFillEnabled && mc.level != null) {
                java.util.List<ClientProjection.RenderEntry> chain = proj.collectChainFillTargets(mc.level, proj.hoveredBlock);
                if (chain.size() > 1) {
                    ListTag list = new ListTag();
                    for (ClientProjection.RenderEntry h : chain) {
                        CompoundTag entry = new CompoundTag();
                        entry.putLong("pos", h.worldPos().asLong());
                        entry.putString("state", net.minecraft.commands.arguments.blocks.BlockStateParser.serialize(h.expectedState()));
                        list.add(entry);
                        proj.onBlockChanged(h.worldPos());
                    }
                    t.put("chain", list);
                    SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.PROJECTION_LOAN_PLACE, t));
                    return;
                }
            }
            t.putLong("pos", proj.hoveredBlock.worldPos().asLong());
            t.putString("state", net.minecraft.commands.arguments.blocks.BlockStateParser.serialize(proj.hoveredBlock.expectedState()));
            SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.PROJECTION_LOAN_PLACE, t));
            proj.onBlockChanged(proj.hoveredBlock.worldPos());
        }

        private void displayCommand(ClientState state, String operation, float x, float y, float z) {
            var tag = new CompoundTag();
            tag.putString("op","modify");
            tag.putString("sub",operation);
            tag.putIntArray("entityIds",state.getSelectedDisplayIdArray());
            if (operation.equals("toggle_collision")) tag.put("contours",ItemContours.selected(state));
            if (operation.equals("rotate")) {
                tag.putFloat("rx",x);
                tag.putFloat("ry",y);
                tag.putFloat("rz",z);
            }
            state.putPivot(tag);
            SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.DISPLAY_ENTITY_OP,tag));
        }

        private void flip(ClientState state,boolean x) {
            if (state.displayPreviewActive) {
                if (x) state.displayPreviewFlipX = !state.displayPreviewFlipX;
                else state.displayPreviewFlipZ = !state.displayPreviewFlipZ;
                state.showToast("实体预览镜像 " + (x ? "X" : "Z"),false);
            } else if (state.hasSelectedDisplays()) displayCommand(state,x?"mirror_x":"mirror_z",0,0,0);
            else toggleBlueprintFlip(state,x);
        }

        private void horizontalKey(ClientState state,int dir) {
            if (Screen.hasShiftDown() && (state.displayPreviewActive || state.hasSelectedDisplays()
                    || state.toolMode==ClientState.ToolMode.BLUEPRINT)) flip(state,dir<0);
            else if (!state.displayPreviewActive && state.hasSelectedDisplays())
                displayCommand(state,"rotate",0,state.displayRotStep*dir,0);
            else rotateActivePreview(state,dir);
        }

        private void verticalKey(ClientState state,int dir) {
            if (Screen.hasAltDown() && state.hasSelectedDisplays() && !state.displayPreviewActive) {
                float angle = state.displayRotStep*dir;
                if (Screen.hasShiftDown()) displayCommand(state,"rotate",0,0,angle);
                else displayCommand(state,"rotate",angle,0,0);
            } else adjustNumericShortcut(state,dir);
        }

        private void toggleBlueprintFlip(ClientState state, boolean isX) {
            ClientProjection proj = ClientProjection.get();
            if (proj.active && proj.positioningMode) {
                if (isX) {
                    proj.toggleFlipX();
                    state.showToast("投影 X 轴镜像: " + (proj.flipX ? "开启" : "关闭"), false);
                } else {
                    proj.toggleFlipZ();
                    state.showToast("投影 Z 轴镜像: " + (proj.flipZ ? "开启" : "关闭"), false);
                }
                return;
            }
            if (state.toolMode != ClientState.ToolMode.BLUEPRINT) return;
            if (isX) {
                state.pasteFlipX = !state.pasteFlipX;
                state.markBlueprintDirty();
                state.showToast("蓝图 X 轴镜像: " + (state.pasteFlipX ? "开启" : "关闭"), false);
            } else {
                state.pasteFlipZ = !state.pasteFlipZ;
                state.markBlueprintDirty();
                state.showToast("蓝图 Z 轴镜像: " + (state.pasteFlipZ ? "开启" : "关闭"), false);
            }
        }

        private void rotateActivePreview(ClientState state, int deltaStep) {
            ClientProjection proj = ClientProjection.get();
            if (!state.displayPreviewActive && proj.active && proj.positioningMode) {
                if (deltaStep > 0) proj.rotateCW(); else proj.rotateCCW();
                state.showToast("投影旋转: " + (proj.rotY * 90) + "°", false);
                return;
            }
            if (state.displayPreviewActive) {
                state.displayPreviewRotYDeg = (state.displayPreviewRotYDeg + deltaStep * state.displayRotStep) % 360f;
                state.showToast("实体预览旋转: " + (int) state.displayPreviewRotYDeg + "°", false);
                return;
            }
            if (state.toolMode == ClientState.ToolMode.BLUEPRINT) {
                state.pasteRotY = Math.floorMod(state.pasteRotY + deltaStep, 4);
                state.markBlueprintDirty();
                state.showToast("蓝图旋转: " + (state.pasteRotY * 90) + "°", false);
            } else if (state.toolMode == ClientState.ToolMode.LIVE_PREVIEW) {
                if (state.liveSubMode == ClientState.LiveSubMode.GEOMETRY) {
                    state.geoParams.rotationDeg = Math.floorMod(state.geoParams.rotationDeg + deltaStep * 15, 360);
                    state.markLiveDirty();
                    state.showToast("几何旋转角: " + state.geoParams.rotationDeg + "°", false);
                } else if (state.liveSubMode == ClientState.LiveSubMode.DEFORM) {
                    state.deformParams.degrees = Math.max(-360, Math.min(360, state.deformParams.degrees + deltaStep * 15));
                    state.markLiveDirty();
                    state.showToast("变形角度: " + (int) state.deformParams.degrees + "°", false);
                } else if (state.liveSubMode == ClientState.LiveSubMode.ROTATE_COPIES) {
                    state.deformParams.copyCount = Math.max(2, Math.min(36, state.deformParams.copyCount + deltaStep));
                    state.markLiveDirty();
                    state.showToast("旋转阵列份数: " + state.deformParams.copyCount, false);
                }
            }
        }

        private void togglePreviewLock(ClientState state) {
            if (state.displayPreviewActive) {
                if (state.displayPreviewLocked) {
                    state.displayPreviewLocked = false;
                    state.showToast("已解锁实体落位预览", false);
                } else {
                    state.lockedDisplayPreviewTarget = state.getCurrentDisplayPreviewTarget().subtract(state.displayPreviewOffset);
                    state.displayPreviewLocked = true;
                    state.showToast("已锁定实体落位位置，可走近检查再右键确认", false);
                }
                return;
            }
            if (state.toolMode == ClientState.ToolMode.BLUEPRINT) {
                if (state.pasteLocked) {
                    state.pasteLocked = false;
                    state.lockedPasteTarget = null;
                    state.showToast("已解锁蓝图位置（跟随准星）", false);
                } else {
                    state.lockedPasteTarget = state.getCurrentPasteTarget().subtract(state.pasteOffset);
                    state.pasteLocked = true;
                    state.showToast("已锁定蓝图位置，可走近检查", false);
                }
            } else if (state.toolMode == ClientState.ToolMode.LIVE_PREVIEW) {
                if (state.liveSubMode == ClientState.LiveSubMode.GEOMETRY) {
                    if (state.geoLocked) {
                        state.geoLocked = false;
                        state.showToast("已解锁几何锚点", false);
                    } else {
                        state.geoLockedOrigin = state.getCurrentGeoOrigin();
                        state.geoLocked = true;
                        state.showToast("已锁定几何锚点，可自由调参数预览", false);
                    }
                } else if (state.liveSubMode == ClientState.LiveSubMode.ROTATE_COPIES) {
                    state.rotatePivotLocked = !state.rotatePivotLocked;
                    if (state.rotatePivotLocked) {
                        state.deformParams.pivotPos = state.getEffectiveRotatePivot();
                        state.showToast("已锁定旋转中心点", false);
                    } else {
                        state.showToast("已解锁旋转中心点（跟随准星）", false);
                    }
                }
            }
        }

        private void adjustNumericShortcut(ClientState state, int dir) {
            if (state.toolMode == ClientState.ToolMode.BRUSH) {
                state.brushRadius = Math.max(1, Math.min(24, state.brushRadius + dir));
                state.showToast("笔刷半径: " + state.brushRadius + " 格", false);
            } else {
                state.caps.flightSpeedMult = Math.max(0.5f, Math.min(4.0f, Math.round((state.caps.flightSpeedMult + dir * 0.25f) * 100f) / 100f));
                state.pushCapabilitiesToServer("飞行速度: " + Math.round(state.caps.flightSpeedMult * 100) + "%");
            }
        }

        // ==================== CONTEXTUAL SHIFT / ALT + SCROLL WHEEL ====================

        @SubscribeEvent
        public void onMouseScroll(InputEvent.MouseScrollingEvent event) {
            Minecraft mc = Minecraft.getInstance();
            if (mc.player == null || mc.level == null || mc.screen != null) return;
            ClientState state = ClientState.get();
            int dir = event.getScrollDelta() > 0 ? 1 : -1;

            if (Screen.hasAltDown() && state.displayPreviewActive) {
                event.setCanceled(true);
                state.displayPreviewScale = Math.max(1, Math.min(160, Math.round(state.displayPreviewScale * 10) + dir)) / 10f;
                state.showToast("预览缩放 ×" + state.displayPreviewScale,false);
                return;
            }
            if (Screen.hasAltDown() && state.hasSelectedDisplays()) {
                event.setCanceled(true);
                float d = dir * state.displayScaleStep;
                CompoundTag t = new CompoundTag();
                t.putString("op", "modify");
                t.putIntArray("entityIds", state.getSelectedDisplayIdArray());
                t.putString("sub", "scale");
                state.putPivot(t);
                t.putFloat("dsx", d); t.putFloat("dsy", d); t.putFloat("dsz", d);
                SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.DISPLAY_ENTITY_OP, t));
                String stepTxt = String.format(java.util.Locale.ROOT, "%.2f", state.displayScaleStep).replaceAll("0+$", "").replaceAll("\\.$", "");
                state.showToast("批量缩放 " + state.selectedDisplayIds.size() + " 个实体 " + (dir > 0 ? "+" : "-") + stepTxt, false);
                return;
            }
            if (Screen.hasAltDown() && state.toolMode == ClientState.ToolMode.SELECTION && state.hasSelection) {
                event.setCanceled(true);
                Direction lookDir = ClientState.getLookCardinalDirection(mc.player);
                CompoundTag t = new CompoundTag();
                t.putInt("dir", lookDir.get3DDataValue());
                t.putInt("amt", 1);
                C2SActionPacket.ActionType act = dir > 0 ? C2SActionPacket.ActionType.EXPAND : C2SActionPacket.ActionType.CONTRACT;
                SculptNetwork.sendToServer(new C2SActionPacket(act, t));
                state.showToast("选区沿 " + ClientState.formatDirectionCN(lookDir) + (dir > 0 ? " 扩张 1 格" : " 收缩 1 格"), false);
                return;
            }

            if (Screen.hasShiftDown() && (state.displayPreviewActive || state.hasSelectedDisplays())) {
                event.setCanceled(true);
                Direction axis = ClientState.getLookCardinalDirection(mc.player);
                Vec3 step = Vec3.atLowerCornerOf(axis.getNormal()).scale(dir*state.displayMoveStep);
                if (state.displayPreviewActive) {
                    state.displayPreviewOffset = state.displayPreviewOffset.add(step);
                    var offset = state.displayPreviewOffset;
                    state.displayPreviewOffset = new Vec3(Math.rint(offset.x*100)/100,Math.rint(offset.y*100)/100,Math.rint(offset.z*100)/100);
                    state.showToast("预览偏移 " + state.displayPreviewOffset,false);
                } else {
                    nudgeSelectedDisplays(state,step.x,step.y,step.z,ClientState.formatDirectionCN(dir>0 ? axis : axis.getOpposite()));
                }
                return;
            }

            if (!mc.player.isShiftKeyDown()) return;

            ClientProjection projScroll = ClientProjection.get();
            if (projScroll.active && projScroll.positioningMode) {
                event.setCanceled(true);
                Direction lookDir = ClientState.getLookCardinalDirection(mc.player);
                int dx = lookDir.getStepX() * dir;
                int dy = lookDir.getStepY() * dir;
                int dz = lookDir.getStepZ() * dir;
                state.pasteOffset = state.pasteOffset.offset(dx, dy, dz);
                projScroll.markDirty();
                Direction moved = dir > 0 ? lookDir : lookDir.getOpposite();
                state.showToast("投影定位沿 " + ClientState.formatDirectionCN(moved) + " 微调 → ("
                        + state.pasteOffset.getX() + "," + state.pasteOffset.getY()
                        + "," + state.pasteOffset.getZ() + ")", false);
                return;
            }
            if (projScroll.active && projScroll.visible && !projScroll.positioningMode && !projScroll.positionLocked
                    && state.toolMode == ClientState.ToolMode.NORMAL && !state.displayPreviewActive) {
                event.setCanceled(true);
                Direction lookDir = ClientState.getLookCardinalDirection(mc.player);
                int dx = lookDir.getStepX() * dir;
                int dy = lookDir.getStepY() * dir;
                int dz = lookDir.getStepZ() * dir;
                projScroll.moveOrigin(dx, dy, dz);
                Direction moved = dir > 0 ? lookDir : lookDir.getOpposite();
                state.showToast("投影沿 " + ClientState.formatDirectionCN(moved) + " 移动 1 格 → (" + projScroll.originX + ","
                        + projScroll.originY + "," + projScroll.originZ + ")", false);
                return;
            }

            if (state.toolMode == ClientState.ToolMode.BRUSH) {
                event.setCanceled(true);
                if (state.waterToolActive) {
                    state.floodRadius = Math.max(4, Math.min(64, state.floodRadius + dir * 2));
                    state.showToast((state.floodMode == 0 ? "注水" : "连通抽水") + "半径: " + state.floodRadius + " 格（深度上限 " + state.floodDepth + " 格）", false);
                    return;
                }
                int maxR = state.brushType == ClientState.BRUSH_BIOME ? 32 : 24;
                int minR = state.brushType == ClientState.BRUSH_BIOME ? 2 : 1;
                state.brushRadius = Math.max(minR, Math.min(maxR, state.brushRadius + dir));
                state.showToast("笔刷半径: " + state.brushRadius + " 格", false);
                return;
            }

            if (state.toolMode == ClientState.ToolMode.SELECTION && state.hasSelection) {
                event.setCanceled(true);
                Direction lookDir = ClientState.getLookCardinalDirection(mc.player);
                Direction moveDir = dir > 0 ? lookDir : lookDir.getOpposite();
                CompoundTag t = new CompoundTag();
                t.putInt("dir", moveDir.get3DDataValue());
                t.putInt("amt", 1);
                SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.SHIFT, t));
                return;
            }

            if (state.toolMode == ClientState.ToolMode.BLUEPRINT && !state.randomStampActive) {
                event.setCanceled(true);
                Direction lookDir = ClientState.getLookCardinalDirection(mc.player);
                int dx = lookDir.getStepX() * dir;
                int dy = lookDir.getStepY() * dir;
                int dz = lookDir.getStepZ() * dir;
                Direction moved = dir > 0 ? lookDir : lookDir.getOpposite();
                String axisStr = ClientState.formatDirectionCN(moved);
                if (state.pasteLocked && state.lockedPasteTarget != null) {
                    state.lockedPasteTarget = state.lockedPasteTarget.offset(dx, dy, dz);
                    state.showToast("蓝图粘贴点沿 " + axisStr + " 移动 1 格 → (" + state.lockedPasteTarget.getX()
                            + "," + state.lockedPasteTarget.getY() + "," + state.lockedPasteTarget.getZ() + ")", false);
                } else {
                    state.pasteOffset = state.pasteOffset.offset(dx, dy, dz);
                    state.showToast("蓝图偏移沿 " + axisStr + " 微调 → (" + state.pasteOffset.getX()
                            + "," + state.pasteOffset.getY() + "," + state.pasteOffset.getZ() + ")", false);
                }
                return;
            }

            if (state.toolMode == ClientState.ToolMode.LIVE_PREVIEW) {
                event.setCanceled(true);
                switch (state.liveSubMode) {
                    case STACK -> {
                        state.stackCount = Math.max(1, Math.min(32, state.stackCount + dir));
                        state.markLiveDirty();
                        state.showToast("堆叠次数: " + state.stackCount, false);
                    }
                    case ROTATE_COPIES -> {
                        state.deformParams.copyCount = Math.max(2, Math.min(36, state.deformParams.copyCount + dir));
                        state.markLiveDirty();
                        state.showToast("旋转副本份数: " + state.deformParams.copyCount, false);
                    }
                    case DEFORM -> {
                        if (state.deformParams.mode == 2 || state.deformParams.mode == 4) {
                            state.deformParams.factor = Math.max(-2.0, Math.min(2.5, Math.round((state.deformParams.factor + dir * 0.1) * 10.0) / 10.0));
                            state.showToast("变形系数: " + state.deformParams.factor, false);
                        } else {
                            state.deformParams.degrees = Math.max(-360, Math.min(360, state.deformParams.degrees + dir * 15));
                            state.showToast("变形角度: " + (int) state.deformParams.degrees + "°", false);
                        }
                        state.markLiveDirty();
                    }
                    case GEOMETRY -> {
                        if (state.geoParams.shapeType == GeometryParams.SHAPE_LINE_CURVE) {
                            state.geoParams.curveArchHeight = Math.max(-48, Math.min(48, state.geoParams.curveArchHeight + dir));
                            state.showToast("曲线拱高/垂度: " + state.geoParams.curveArchHeight, false);
                        } else if (state.geoParams.shapeType == GeometryParams.SHAPE_TORUS) {
                            if (state.geoScrollTarget == 1) {
                                state.geoParams.torusMinorRadius = Math.max(1, Math.min(20, state.geoParams.torusMinorRadius + dir));
                                state.showToast("圆环管径: " + state.geoParams.torusMinorRadius, false);
                            } else {
                                state.geoParams.torusMajorRadius = Math.max(2, Math.min(64, state.geoParams.torusMajorRadius + dir));
                                state.showToast("圆环主半径: " + state.geoParams.torusMajorRadius, false);
                            }
                        } else if (state.geoScrollTarget == 1) {
                            state.geoParams.height = Math.max(1, Math.min(96, state.geoParams.height + dir));
                            state.showToast("几何高度: " + state.geoParams.height, false);
                        } else if (state.geoScrollTarget == 2) {
                            state.geoParams.curveArchHeight = Math.max(-48, Math.min(48, state.geoParams.curveArchHeight + dir));
                            state.showToast("曲线拱高/垂度: " + state.geoParams.curveArchHeight, false);
                        } else {
                            state.geoParams.bottomRadiusX = Math.max(1, Math.min(64, state.geoParams.bottomRadiusX + dir));
                            state.geoParams.bottomRadiusZ = Math.max(1, Math.min(64, state.geoParams.bottomRadiusZ + dir));
                            state.showToast("几何底面半径: " + state.geoParams.bottomRadiusX, false);
                        }
                        state.markLiveDirty();
                    }
                    case EXTRUDE -> {
                        state.extrudeDepth = Math.max(-24, Math.min(24, state.extrudeDepth + dir));
                        if (state.extrudeDepth == 0) state.extrudeDepth = dir;
                        state.markLiveDirty();
                        state.showToast("面推拉深度: " + (state.extrudeDepth > 0 ? "+" : "") + state.extrudeDepth, false);
                    }
                    case SPLINE -> {
                        state.splineWidth = Math.max(1, Math.min(21, state.splineWidth + dir));
                        state.markLiveDirty();
                        state.showToast("样条宽度: " + state.splineWidth + " 格", false);
                    }
                    case NATURE -> {
                        state.natureSize = Math.max(4, Math.min(28, state.natureSize + dir));
                        state.markLiveDirty();
                        state.showToast("自然树石尺寸: " + state.natureSize + " 格", false);
                    }
                }
                return;
            }

            if (mc.player.isCreative() && mc.player.getAbilities().flying) {
                event.setCanceled(true);
                state.caps.flightSpeedMult = Math.max(0.5f, Math.min(4.0f,
                        Math.round((state.caps.flightSpeedMult + dir * 0.25f) * 100f) / 100f));
                state.pushCapabilitiesToServer("飞行速度: " + Math.round(state.caps.flightSpeedMult * 100) + "%");
            }
        }

        // ==================== MOUSE INTERACTIONS ====================

        @SubscribeEvent
        public void onMouseButton(InputEvent.MouseButton.Pre event) {
            if (event.getAction() != GLFW.GLFW_PRESS) return;
            Minecraft mc = Minecraft.getInstance();
            if (mc.player == null || mc.level == null || mc.screen != null) return;
            ClientState state = ClientState.get();

            // Persistent Blueprint Projection Positioning Mode: Right-click = Anchor to world, Left-click = Stop moving!
            ClientProjection projBtn = ClientProjection.get();
            if (projBtn.active && projBtn.positioningMode) {
                if (event.getButton() == GLFW.GLFW_MOUSE_BUTTON_RIGHT) {
                    event.setCanceled(true);
                    projBtn.positioningMode = false;
                    projBtn.saveAnchorToConfig();
                    projBtn.markDirty();
                    state.showToast("蓝图投影已锚定在 (" + projBtn.originX + ", " + projBtn.originY + ", " + projBtn.originZ
                            + ")（已自动记住位置，重登可一键恢复）", false);
                    return;
                }
                if (event.getButton() == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
                    event.setCanceled(true);
                    projBtn.positioningMode = false;
                    projBtn.saveAnchorToConfig();
                    projBtn.markDirty();
                    state.showToast("已锁定当前投影位置", false);
                    return;
                }
            }

            // Display Entity Copy / Cut-Move 3D Preview:
            // Right-click = Paste & auto-close (hold Shift+Right-click to keep stamping!)
            // Left-click = Lock/Unlock | Shift+Left-click = Immediately close preview box!
            if (state.displayPreviewActive) {
                if (event.getButton() == GLFW.GLFW_MOUSE_BUTTON_RIGHT) {
                    event.setCanceled(true);
                    performDisplayPaste(state, Screen.hasShiftDown());
                    return;
                }
                if (event.getButton() == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
                    event.setCanceled(true);
                    if (Screen.hasShiftDown()) {
                        state.dismissDisplayPreview(false);
                        state.showToast("已关闭展示实体粘贴预览（按 Ctrl+V 可重新粘贴）", false);
                    } else {
                        togglePreviewLock(state);
                    }
                    return;
                }
            }

            if (state.toolMode == ClientState.ToolMode.LIVE_PREVIEW) {
                if (state.liveSubMode == ClientState.LiveSubMode.GEOMETRY
                        && state.geoParams.shapeType == GeometryParams.SHAPE_LINE_CURVE) {
                    if (event.getButton() == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
                        event.setCanceled(true);
                        state.geoLocked = false;
                        state.geoCurveStart = state.getCurrentGeoOrigin();
                        state.geoCurveHasStart = true;
                        state.markLiveDirty();
                        BlockPos p = state.geoCurveStart;
                        state.showToast("已定曲线起点 (" + p.getX() + "," + p.getY() + "," + p.getZ() + ")，移准星预览→右键生成", false);
                    } else if (event.getButton() == GLFW.GLFW_MOUSE_BUTTON_RIGHT) {
                        event.setCanceled(true);
                        state.geoLocked = false;
                        executeLivePreviewAction(state);
                    }
                    return;
                }
                if (state.liveSubMode == ClientState.LiveSubMode.SPLINE) {
                    if (event.getButton() == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
                        event.setCanceled(true);
                        if (Screen.hasShiftDown()) {
                            if (!state.splinePoints.isEmpty()) {
                                state.splinePoints.remove(state.splinePoints.size() - 1);
                                state.markLiveDirty();
                                state.showToast("已撤销上一个样条控制点（剩余 " + state.splinePoints.size() + " 点）", false);
                            }
                        } else if (state.splinePoints.size() < 16) {
                            BlockPos pt = state.getCurrentGeoOrigin();
                            state.splinePoints.add(pt);
                            state.markLiveDirty();
                            state.showToast("已添加控制点 #" + state.splinePoints.size() + " (" + pt.getX() + "," + pt.getY() + "," + pt.getZ() + ") | 右键生成", false);
                        } else {
                            state.showToast("最多支持 16 个样条控制点，请右键生成或撤销", true);
                        }
                    } else if (event.getButton() == GLFW.GLFW_MOUSE_BUTTON_RIGHT) {
                        event.setCanceled(true);
                        executeLivePreviewAction(state);
                    }
                    return;
                }
                if (state.liveSubMode == ClientState.LiveSubMode.NATURE) {
                    if (event.getButton() == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
                        event.setCanceled(true);
                        state.natureSeed = System.nanoTime();
                        state.markLiveDirty();
                        state.showToast("已随机切换自然树石造型种子（右键生成，Shift+滚轮调大小）", false);
                    } else if (event.getButton() == GLFW.GLFW_MOUSE_BUTTON_RIGHT) {
                        event.setCanceled(true);
                        executeLivePreviewAction(state);
                    }
                }
            }
        }

        @SubscribeEvent
        public void onInteraction(InputEvent.InteractionKeyMappingTriggered event) {
            Minecraft mc = Minecraft.getInstance();
            if (mc.player == null || mc.level == null || mc.screen != null) return;
            ClientState state = ClientState.get();

            if (event.isUseItem() && event.getHand()==net.minecraft.world.InteractionHand.MAIN_HAND && !mc.player.isShiftKeyDown()) {
                int id=state.aimedSwitch();
                if (id>=0) {
                    CompoundTag t=new CompoundTag();
                    t.putString("op","use"); t.putInt("entityId",id);
                    SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.DISPLAY_ENTITY_OP,t));
                    event.setCanceled(true); return;
                }
            }

            // Smart Middle-Click Eyedropper (Biome Brush Pick + Blueprint Projection Hologram Pick + Block Pick!)
            if (event.isPickBlock()) {
                boolean selectIsMid = SculptKeybinds.isBoundToMiddleMouse(SculptKeybinds.MODE_SELECT);
                boolean shift = Screen.hasShiftDown();
                boolean ctrl = Screen.hasControlDown();

                // 0. Biome Brush Eyedropper (Shift+Middle-Click picks biome at aimed block or player feet!)
                if (state.toolMode == ClientState.ToolMode.BRUSH && state.brushType == ClientState.BRUSH_BIOME
                        && (shift || !selectIsMid)) {
                    BlockHitResult bHit = ClientState.raytraceBlock(ClientState.getToolReach());
                    BlockPos samplePos = bHit != null ? bHit.getBlockPos() : mc.player.blockPosition();
                    String pickedId = com.worldsculpt.client.gui.BiomePickerScreen.getBiomeIdAt(samplePos);
                    if (pickedId != null) {
                        event.setCanceled(true);
                        event.setSwingHand(false);
                        state.selectedBiome = pickedId;
                        PaletteStorage.addRecentBiome(pickedId);
                        state.showToast("已吸取生物群系: "
                                + com.worldsculpt.client.gui.BiomePickerScreen.getBiomeDisplayName(pickedId)
                                + " (" + pickedId + ")", false);
                        return;
                    }
                }

                // 1. Pick directly from hovered Blueprint Projection block (works in Survival hotbar + Creative!)
                ClientProjection projPick = ClientProjection.get();
                if (projPick.active && projPick.visible && projPick.hoveredBlock != null && (shift || !selectIsMid)) {
                    Block reqBlock = projPick.hoveredBlock.expectedState().getBlock();
                    ResourceLocation id = ForgeRegistries.BLOCKS.getKey(reqBlock);
                    if (id != null) {
                        event.setCanceled(true);
                        event.setSwingHand(false);
                        state.setSingleBlock(id.toString());
                        net.minecraft.world.item.Item resolvedItem = com.worldsculpt.common.BlockItemResolver.resolveItem(reqBlock);
                        ItemStack targetStack = resolvedItem != net.minecraft.world.item.Items.AIR
                                ? new ItemStack(resolvedItem) : ItemStack.EMPTY;
                        if (!targetStack.isEmpty()) {
                            int foundSlot = -1;
                            for (int i = 0; i < 9; i++) {
                                if (mc.player.getInventory().getItem(i).is(targetStack.getItem())) {
                                    foundSlot = i;
                                    break;
                                }
                            }
                            if (foundSlot >= 0) {
                                mc.player.getInventory().selected = foundSlot;
                            } else if (mc.player.isCreative() && mc.gameMode != null) {
                                int slot = mc.player.getInventory().selected;
                                ItemStack give = new ItemStack(targetStack.getItem(), 1);
                                mc.player.getInventory().setItem(slot, give);
                                mc.gameMode.handleCreativeModeItemAdd(give, 36 + slot);
                            }
                        }
                        String pickedName = !targetStack.isEmpty()
                                ? targetStack.getHoverName().getString()
                                : reqBlock.getName().getString();
                        state.showToast("已吸取投影方块: " + pickedName, false);
                        return;
                    }
                }

                if (shift || ctrl || (!selectIsMid && state.toolMode != ClientState.ToolMode.NORMAL)) {
                    BlockHitResult hit = ClientState.raytraceBlock(ClientState.getToolReach());
                    if (hit != null) {
                        Block block = mc.level.getBlockState(hit.getBlockPos()).getBlock();
                        ResourceLocation id = ForgeRegistries.BLOCKS.getKey(block);
                        if (id != null) {
                            event.setCanceled(true);
                            event.setSwingHand(false);
                            boolean addToMix = selectIsMid ? ctrl : shift;
                            if (addToMix) {
                                state.addOrIncrementBlock(id.toString());
                                state.showToast("加入混色: " + block.getName().getString() + " (" + state.activePattern.size() + "种)", false);
                            } else {
                                state.setSingleBlock(id.toString());
                                state.showToast("吸取画材: " + block.getName().getString(), false);
                            }
                            return;
                        }
                    }
                }
                if (selectIsMid) {
                    event.setCanceled(true);
                    event.setSwingHand(false);
                    return;
                }
            }

            // === MODE 1: SELECTION MODE ===
            if (state.toolMode == ClientState.ToolMode.SELECTION) {
                double reach = ClientState.getToolReach();
                if (event.isAttack() || event.isUseItem()) {
                    event.setCanceled(true);
                    event.setSwingHand(true);
                    BlockHitResult hit = ClientState.raytraceBlock(reach);
                    BlockPos pos = hit != null ? hit.getBlockPos()
                            : BlockPos.containing(mc.player.getEyePosition(1.0f).add(mc.player.getViewVector(1.0f).scale(8.0)));

                    CompoundTag t = new CompoundTag();
                    t.putBoolean("primary", event.isAttack());
                    t.putLong("pos", pos.asLong());
                    if (state.selectionShape == 5) {
                        // Magic Select v1.2.0: Left=Add(1), Right=Subtract(2), Shift=Single-block tweak!
                        int magicOp = event.isUseItem() ? 2 : 1;
                        t.putInt("magicOp", magicOp);
                        t.putBoolean("magicSingleBlock", Screen.hasShiftDown());
                        t.putInt("magicMode", state.magicMode);
                        t.putInt("magicSelectType", state.magicSelectType);
                        t.putInt("magicGap", state.magicGap);
                        t.putInt("magicRangeXZ", state.magicRangeXZ);
                        t.putInt("magicRangeY", state.magicRangeY);
                        ListTag wl = new ListTag();
                        for (PaletteStorage.WeightedBlock wb : state.activePattern) {
                            wl.add(StringTag.valueOf(wb.blockId));
                        }
                        t.put("whitelist", wl);
                    }
                    SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.SELECT_POINT, t));
                    return;
                }
            }

            // === MODE 2: BLUEPRINT / CUT-MOVE / RANDOM STAMP ===
            if (state.toolMode == ClientState.ToolMode.BLUEPRINT) {
                if (event.isUseItem()) {
                    event.setCanceled(true);
                    event.setSwingHand(true);
                    if (state.randomStampActive) {
                        BlockHitResult hit = ClientState.raytraceBlock(ClientState.getToolReach());
                        if (hit != null) {
                            CompoundTag t = new CompoundTag();
                            ListTag names = new ListTag();
                            for (String n : state.randomStampSelection) names.add(StringTag.valueOf(n));
                            t.put("names", names);
                            t.putBoolean("randomRot", state.randomStampRotate);
                            t.putLong("pos", hit.getBlockPos().relative(hit.getDirection()).asLong());
                            SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.SCHEM_RANDOM_STAMP, t));
                        }
                        return;
                    }
                    performBlueprintPaste(state);
                    return;
                }
                if (event.isAttack()) {
                    event.setCanceled(true);
                    event.setSwingHand(false);
                    togglePreviewLock(state);
                    return;
                }
            }

            // === MODE 3: TERRAIN BRUSHES & SHATTER TOOL (LEFT-CLICK PAINT, RIGHT-CLICK UNDO!) ===
            if (state.toolMode == ClientState.ToolMode.BRUSH) {
                if (event.isAttack()) {
                    event.setCanceled(true);
                    event.setSwingHand(true);
                    applyActiveBrushAtAim(state, true);
                    return;
                }
                if (event.isUseItem()) {
                    event.setCanceled(true);
                    event.setSwingHand(true);
                    SculptNetwork.sendToServer(C2SActionPacket.simple(C2SActionPacket.ActionType.UNDO));
                    return;
                }
            }

            // === MODE 4: LIVE PREVIEW (GEOMETRY / CURVES / SPLINE / NATURE / STACK / ROTATE COPIES / DEFORM / EXTRUDE) ===
            if (state.toolMode == ClientState.ToolMode.LIVE_PREVIEW) {
                boolean handledByMousePre = (state.liveSubMode == ClientState.LiveSubMode.GEOMETRY
                        && state.geoParams.shapeType == GeometryParams.SHAPE_LINE_CURVE)
                        || state.liveSubMode == ClientState.LiveSubMode.SPLINE
                        || state.liveSubMode == ClientState.LiveSubMode.NATURE;
                if (handledByMousePre) {
                    if (event.isAttack() || event.isUseItem()) {
                        event.setCanceled(true);
                        event.setSwingHand(false);
                        return;
                    }
                }
                if (event.isUseItem()) {
                    event.setCanceled(true);
                    event.setSwingHand(true);
                    executeLivePreviewAction(state);
                    return;
                }
                if (event.isAttack()) {
                    event.setCanceled(true);
                    event.setSwingHand(false);
                    togglePreviewLock(state);
                    return;
                }
            }

            // Local chunk invalidation when placing/breaking blocks near an active Blueprint Projection
            ClientProjection projLocal = ClientProjection.get();
            if (projLocal.active && projLocal.visible && (event.isAttack() || event.isUseItem())) {
                BlockHitResult bhr = ClientState.raytraceBlock(6.5);
                if (bhr != null) {
                    projLocal.onBlockChanged(bhr.getBlockPos());
                    projLocal.onBlockChanged(bhr.getBlockPos().relative(bhr.getDirection()));
                }
            }

            // === v3.3.0 QUICK-BUILD (LINE / PLANE / EXTEND WAND) & 3D RULER CLICKS ===
            if (state.toolMode == ClientState.ToolMode.NORMAL && state.quickBuildMode != ClientState.QUICK_NONE) {
                double qReach = (state.quickBuildMode != ClientState.QUICK_RULER && !mc.player.isCreative())
                        ? Math.min(64.0, ClientState.getToolReach()) : ClientState.getToolReach();
                BlockHitResult qHit = ClientState.raytraceBlock(qReach);
                if (state.quickBuildMode == ClientState.QUICK_RULER) {
                    if (event.isUseItem() && qHit != null) {
                        event.setCanceled(true);
                        event.setSwingHand(true);
                        BlockPos bp = qHit.getBlockPos();
                        if (state.rulerStart == null) {
                            state.rulerStart = bp;
                            state.showToast("3D 测距起点已定于 (" + bp.getX() + "," + bp.getY() + "," + bp.getZ() + ") — 移动准星实时量距，左键清除", false);
                        } else {
                            int dx = Math.abs(bp.getX() - state.rulerStart.getX());
                            int dy = Math.abs(bp.getY() - state.rulerStart.getY());
                            int dz = Math.abs(bp.getZ() - state.rulerStart.getZ());
                            double dist = Math.sqrt(dx * dx + dy * dy + dz * dz);
                            state.showToast(String.format(java.util.Locale.ROOT,
                                    "测距结果: 直线 %.2f 格 | ΔX:%d ΔY:%d ΔZ:%d | %s（已重置新起点）",
                                    dist, dx, dy, dz, ClientState.formatSelectionParity(state.rulerStart, bp)), false);
                            state.rulerStart = bp;
                        }
                        return;
                    }
                    if (event.isAttack() && state.rulerStart != null) {
                        event.setCanceled(true);
                        event.setSwingHand(false);
                        state.rulerStart = null;
                        state.showToast("已清除 3D 测距线", false);
                        return;
                    }
                } else if (state.quickBuildMode == ClientState.QUICK_LINE || state.quickBuildMode == ClientState.QUICK_PLANE) {
                    if (event.isAttack() && state.quickBuildStart != null) {
                        event.setCanceled(true);
                        event.setSwingHand(false);
                        state.quickBuildStart = null;
                        state.showToast("已取消当前拉线/铺面起点", false);
                        return;
                    }
                    if (event.isUseItem() && qHit != null) {
                        event.setCanceled(true);
                        event.setSwingHand(true);
                        BlockPos target = qHit.getBlockPos().relative(qHit.getDirection());
                        if (state.quickBuildStart == null) {
                            state.quickBuildStart = target;
                            state.showToast((state.quickBuildMode == ClientState.QUICK_LINE ? "拉线" : "铺面")
                                    + "起点已定于 (" + target.getX() + "," + target.getY() + "," + target.getZ() + ") — 移动准星看预览，再右键确认 / 左键取消", false);
                        } else {
                            CompoundTag t = new CompoundTag();
                            t.putString("op", "quick_build");
                            t.putString("mode", state.quickBuildMode == ClientState.QUICK_LINE ? "line" : "plane");
                            t.putLong("posA", state.quickBuildStart.asLong());
                            t.putLong("posB", target.asLong());
                            t.putBoolean("usePalette", state.quickBuildUsePalette);
                            t.putString("pattern", state.buildPatternString());
                            t.putString("fallbackBlock", state.activePattern.isEmpty() ? "minecraft:stone" : state.activePattern.get(0).blockId);
                            BlockState exact = ClientState.resolvePlacementState(mc, mc.player.getMainHandItem(), qHit);
                            if (exact != null) t.putString("exactState", net.minecraft.commands.arguments.blocks.BlockStateParser.serialize(exact));
                            SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.BUILDER_CLICK_OP, t));
                            state.quickBuildStart = null;
                        }
                        return;
                    }
                } else if (state.quickBuildMode == ClientState.QUICK_EXTEND_WAND) {
                    if (event.isUseItem() && qHit != null) {
                        event.setCanceled(true);
                        event.setSwingHand(true);
                        CompoundTag t = new CompoundTag();
                        t.putString("op", "quick_build");
                        t.putString("mode", "extend_wand");
                        t.putLong("posA", qHit.getBlockPos().asLong());
                        t.putLong("posB", qHit.getBlockPos().asLong());
                        t.putInt("face", qHit.getDirection().ordinal());
                        t.putBoolean("usePalette", state.quickBuildUsePalette);
                        t.putString("pattern", state.buildPatternString());
                        t.putString("fallbackBlock", state.activePattern.isEmpty() ? "minecraft:stone" : state.activePattern.get(0).blockId);
                        BlockState exact = ClientState.resolvePlacementState(mc, mc.player.getMainHandItem(), qHit);
                        if (exact != null) t.putString("exactState", net.minecraft.commands.arguments.blocks.BlockStateParser.serialize(exact));
                        SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.BUILDER_CLICK_OP, t));
                        return;
                    }
                }
            }

            // === NORMAL MODE: AXIOM-STYLE BUILDER CAPABILITIES ===
            if (state.toolMode == ClientState.ToolMode.NORMAL && event.isAttack() && state.caps.fullHitbox) {
                double reach = state.caps.infiniteReach ? state.caps.reachDistance : 6.0;
                BlockHitResult fullHit = ClientState.raytraceBlockFullHitbox(reach);
                BlockHitResult vanillaHit = ClientState.raytraceBlock(reach);
                if (fullHit != null && ClientState.isFullHitboxDecorativeBlock(mc.level.getBlockState(fullHit.getBlockPos()), mc.level, fullHit.getBlockPos())
                        && (vanillaHit == null || !vanillaHit.getBlockPos().equals(fullHit.getBlockPos()))) {
                    event.setCanceled(true);
                    event.setSwingHand(true);
                    CompoundTag t = new CompoundTag();
                    t.putString("op", "replace");
                    t.putLong("pos", fullHit.getBlockPos().asLong());
                    t.putString("fallbackBlock", "minecraft:air");
                    SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.BUILDER_CLICK_OP, t));
                    return;
                }
            }
            if (state.toolMode == ClientState.ToolMode.NORMAL && event.isAttack() && state.caps.fluidInteract) {
                double reach = state.caps.infiniteReach ? state.caps.reachDistance : 6.0;
                BlockHitResult fHit = ClientState.raytraceBlockWithFluids(reach);
                if (fHit != null && !mc.level.getBlockState(fHit.getBlockPos()).getFluidState().isEmpty()) {
                    event.setCanceled(true);
                    event.setSwingHand(true);
                    lastFluidBreakMs = System.currentTimeMillis();
                    CompoundTag t = new CompoundTag();
                    t.putString("op", "break_fluid");
                    t.putLong("pos", fHit.getBlockPos().asLong());
                    SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.BUILDER_CLICK_OP, t));
                    return;
                }
            }
            if (state.toolMode == ClientState.ToolMode.NORMAL && event.isUseItem()) {
                double reach = state.caps.infiniteReach ? state.caps.reachDistance : 6.0;
                BlockHitResult vanillaHit = ClientState.raytraceBlock(reach);
                BlockHitResult hit = state.caps.fullHitbox ? ClientState.raytraceBlockFullHitbox(reach) : vanillaHit;
                String fallback = state.activePattern.isEmpty() ? "" : state.activePattern.get(0).blockId;

                if (state.caps.fluidInteract && hit == null) {
                    BlockHitResult fHit = ClientState.raytraceBlockWithFluids(reach);
                    if (fHit != null && !mc.level.getBlockState(fHit.getBlockPos()).getFluidState().isEmpty()) {
                        ItemStack held = mc.player.getMainHandItem();
                        if (!held.isEmpty() && held.getItem() instanceof BlockItem) {
                            event.setCanceled(true);
                            event.setSwingHand(true);
                            CompoundTag t = new CompoundTag();
                            t.putString("op", "place_fluid");
                            t.putLong("pos", fHit.getBlockPos().asLong());
                            t.putString("fallbackBlock", fallback);
                            BlockState exact = ClientState.resolvePlacementState(mc, held, fHit);
                            if (exact != null) {
                                t.putString("exactState", net.minecraft.commands.arguments.blocks.BlockStateParser.serialize(exact));
                            }
                            SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.BUILDER_CLICK_OP, t));
                            return;
                        }
                    }
                }

                if (state.caps.tinker && hit != null) {
                    event.setCanceled(true);
                    event.setSwingHand(true);
                    if (mc.player.isShiftKeyDown()) {
                        state.tinkerPropIndex++;
                        state.showToast("切换微调属性槽 #" + (state.tinkerPropIndex + 1), false);
                        return;
                    }
                    CompoundTag t = new CompoundTag();
                    t.putString("op", "tinker");
                    t.putLong("pos", hit.getBlockPos().asLong());
                    t.putInt("propIdx", state.tinkerPropIndex);
                    SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.BUILDER_CLICK_OP, t));
                    return;
                }

                if (state.caps.replaceMode && hit != null) {
                    event.setCanceled(true);
                    event.setSwingHand(true);
                    CompoundTag t = new CompoundTag();
                    t.putString("op", "replace");
                    t.putLong("pos", hit.getBlockPos().asLong());
                    t.putString("fallbackBlock", fallback);
                    SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.BUILDER_CLICK_OP, t));
                    return;
                }

                if (state.caps.forcePlace && hit != null) {
                    event.setCanceled(true);
                    event.setSwingHand(true);
                    CompoundTag t = new CompoundTag();
                    t.putString("op", "force_place");
                    t.putLong("pos", hit.getBlockPos().relative(hit.getDirection()).asLong());
                    t.putString("fallbackBlock", fallback);
                    BlockState exact = ClientState.resolvePlacementState(mc, mc.player.getMainHandItem(), hit);
                    if (exact != null) {
                        t.putString("exactState", net.minecraft.commands.arguments.blocks.BlockStateParser.serialize(exact));
                    }
                    SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.BUILDER_CLICK_OP, t));
                    return;
                }

                // Full Hitbox ("满盒") placement onto decorative non-full block's expanded 1x1x1 face!
                if (state.caps.fullHitbox && hit != null
                        && ClientState.isFullHitboxDecorativeBlock(mc.level.getBlockState(hit.getBlockPos()), mc.level, hit.getBlockPos())) {
                    ItemStack held = mc.player.getMainHandItem();
                    if (!held.isEmpty() && held.getItem() instanceof BlockItem) {
                        event.setCanceled(true);
                        event.setSwingHand(true);
                        BlockPos targetPlacePos = hit.getBlockPos().relative(hit.getDirection());
                        CompoundTag t = new CompoundTag();
                        t.putString("op", "force_place");
                        t.putLong("pos", targetPlacePos.asLong());
                        t.putString("fallbackBlock", fallback);
                        BlockState exact = ClientState.resolvePlacementState(mc, held, hit);
                        if (exact != null) {
                            t.putString("exactState", net.minecraft.commands.arguments.blocks.BlockStateParser.serialize(exact));
                        }
                        SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.BUILDER_CLICK_OP, t));
                        return;
                    }
                }

                if (state.caps.angelPlacement && hit == null) {
                    event.setCanceled(true);
                    event.setSwingHand(true);
                    Vec3 air = mc.player.getEyePosition(1.0f).add(mc.player.getViewVector(1.0f).scale(4.0));
                    BlockPos airPos = BlockPos.containing(air);
                    CompoundTag t = new CompoundTag();
                    t.putString("op", "angel_place");
                    t.putLong("pos", airPos.asLong());
                    t.putString("fallbackBlock", fallback);
                    Direction face = Direction.orderedByNearest(mc.player)[0].getOpposite();
                    BlockHitResult synthHit = new BlockHitResult(Vec3.atCenterOf(airPos), face, airPos.relative(face.getOpposite()), false);
                    BlockState exact = ClientState.resolvePlacementState(mc, mc.player.getMainHandItem(), synthHit);
                    if (exact != null) {
                        t.putString("exactState", net.minecraft.commands.arguments.blocks.BlockStateParser.serialize(exact));
                    }
                    SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.BUILDER_CLICK_OP, t));
                }
            }
        }

        @SubscribeEvent
        public void clearDisplays(net.minecraftforge.event.level.LevelEvent.Unload event) {
            if (event.getLevel().isClientSide()) {
                ClientState.get().clearDisplays();
                WorldPreviewRenderer.invalidateBiomes();
            }
        }

        @SubscribeEvent
        public void clearDisplay(net.minecraftforge.event.entity.EntityLeaveLevelEvent event) {
            if (event.getLevel().isClientSide() && event.getEntity() instanceof net.minecraft.world.entity.Display d) {
                var s = ClientState.get();
                s.groups.remove(d.getId());
                s.interactive.remove(d.getId());
                s.removeOutline(d.getId());
            }
        }

        private void applyActiveBrushAtAim(ClientState state, boolean showMissToast) {
            long now = System.currentTimeMillis();
            lastBrushTickMs = now;
            if (state.waterToolActive) {
                Minecraft mc = Minecraft.getInstance();
                if (mc.player == null || mc.level == null) return;
                Vec3 eye = mc.player.getEyePosition(1.0f);
                Vec3 end = eye.add(mc.player.getViewVector(1.0f).scale(72.0));
                net.minecraft.world.level.ClipContext.Fluid fm = state.floodMode == 1
                        ? net.minecraft.world.level.ClipContext.Fluid.ANY
                        : net.minecraft.world.level.ClipContext.Fluid.NONE;
                BlockHitResult wh = mc.level.clip(new net.minecraft.world.level.ClipContext(
                        eye, end, net.minecraft.world.level.ClipContext.Block.OUTLINE, fm, mc.player));
                if (wh.getType() != net.minecraft.world.phys.HitResult.Type.BLOCK) {
                    if (showMissToast) state.showToast("请将准星对准水域或池底（72格内）再左键执行", true);
                    return;
                }
                BlockPos target = state.floodMode == 0 ? wh.getBlockPos().relative(wh.getDirection()) : wh.getBlockPos();
                CompoundTag wt = new CompoundTag();
                wt.putLong("pos", target.asLong());
                wt.putInt("mode", state.floodMode);
                wt.putInt("radius", state.floodRadius);
                wt.putInt("depth", state.floodDepth);
                wt.putBoolean("clearPlants", state.drainClearPlants);
                wt.putBoolean("clearWaterlogged", state.drainClearWaterlogged);
                SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.FLOOD_FILL_APPLY, wt));
                return;
            }
            BlockHitResult hit = ClientState.raytraceBlock(ClientState.getToolReach());
            if (hit == null) {
                if (showMissToast) state.showToast("请将准星对准 72 格内的方块再涂刷", true);
                return;
            }
            if (state.brushType == ClientState.BRUSH_BIOME) {
                CompoundTag t = new CompoundTag();
                t.putLong("pos", hit.getBlockPos().asLong());
                t.putInt("type", ClientState.BRUSH_BIOME);
                t.putInt("radius", Math.max(2, Math.min(32, state.brushRadius)));
                t.putString("biome", state.selectedBiome);
                t.putBoolean("biome3D", state.biomeBrush3D);
                t.putInt("shape",PaletteStorage.get().shape);
                SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.BRUSH_APPLY, t));
                return;
            }
            if (state.brushType == ClientState.BRUSH_SHATTER) {
                CompoundTag t = new CompoundTag();
                t.putLong("pos", hit.getBlockPos().asLong());
                t.putInt("radius", state.brushRadius);
                t.putInt("mask", state.brushMaskMode);
                t.putBoolean("toSelection", false);
                t.put("shatter", state.shatterParams.toTag());
                t.putString("pattern", state.buildPatternString());
                SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.SHATTER_APPLY, t));
            } else {
                CompoundTag t = new CompoundTag();
                t.putLong("pos", hit.getBlockPos().asLong());
                t.putInt("type", state.brushType);
                t.putInt("radius", state.brushRadius);
                t.putInt("mask", state.brushMaskMode);
                t.putInt("strength", state.brushStrength);
                var prefs = PaletteStorage.get();
                t.putInt("shape",prefs.shape);
                t.putInt("spacing",prefs.spacing);
                t.putInt("overlay",prefs.overlay);
                t.putInt("depth",prefs.floodDepth);
                t.putBoolean("liquids",prefs.floodLiquids);
                t.putInt("face",hit.getDirection().get3DDataValue());
                t.putString("pattern", state.buildPatternString());
                t.putBoolean("maskSteep", state.brushMaskSteep);
                t.putBoolean("maskSurface", state.brushMaskSurface);
                t.putBoolean("maskTargetOnly", state.brushMaskTargetOnly);
                t.putBoolean("maskTerrainOnly", state.brushMaskTerrainOnly);
                t.putInt("illegalMode", state.brushIllegalMode);
                t.putBoolean("gradientMode", state.brushGradientMode);
                t.putString("topPattern", state.brushTopBlockId);
                SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.BRUSH_APPLY, t));
            }
        }

        private void performBlueprintPaste(ClientState state) {
            if (state.clipboardPreview == null || !state.clipboardPreview.hasData) return;
            boolean wasMove = state.isMovePreview;
            BlockPos target = state.getCurrentPasteTarget();
            BlockPos anchor = state.getCurrentAnchorLocal();
            CompoundTag t = new CompoundTag();
            t.putLong("pos", target.asLong());
            t.putInt("rotY", state.pasteRotY);
            t.putBoolean("flipX", state.pasteFlipX);
            t.putBoolean("flipZ", state.pasteFlipZ);
            t.putBoolean("ignoreAir", state.pasteIgnoreAir);
            t.putBoolean("cutMove", wasMove);
            t.putString("anchor", anchor.getX() + "," + anchor.getY() + "," + anchor.getZ());
            SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.PASTE, t));
            if (wasMove) {
                state.clearClipboardPreview();
            } else if (!state.blueprintAutoContinue) {
                Minecraft.getInstance().setScreen(new BlueprintConfirmScreen());
            }
        }

        private void executeLivePreviewAction(ClientState state) {
            switch (state.liveSubMode) {
                case GEOMETRY -> {
                    if (state.geoParams.shapeType == GeometryParams.SHAPE_LINE_CURVE && !state.geoCurveHasStart) {
                        state.geoCurveStart = state.getCurrentGeoOrigin();
                        state.geoCurveHasStart = true;
                        state.markLiveDirty();
                        state.showToast("已设定曲线起点，请将准星移到终点再右键生成！", false);
                        return;
                    }
                    if (state.geoParams.shapeType == GeometryParams.SHAPE_LINE_CURVE) {
                        state.geoParams.origin = state.geoCurveStart;
                        state.geoParams.endPos = state.getCurrentGeoOrigin();
                    } else {
                        state.geoParams.origin = state.getCurrentGeoOrigin();
                    }
                    CompoundTag t = new CompoundTag();
                    t.put("geo", state.geoParams.toTag());
                    t.putString("pattern", state.buildPatternString());
                    SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.GEOMETRY_APPLY, t));
                }
                case STACK -> {
                    CompoundTag t = new CompoundTag();
                    t.putInt("dir", state.stackDirOrdinal);
                    t.putInt("count", state.stackCount);
                    SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.STACK, t));
                }
                case ROTATE_COPIES -> {
                    state.deformParams.pivotPos = state.getEffectiveRotatePivot();
                    CompoundTag t = new CompoundTag();
                    t.put("deform", state.deformParams.toTag());
                    SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.ROTATE_COPIES_APPLY, t));
                }
                case DEFORM -> {
                    CompoundTag t = new CompoundTag();
                    t.put("deform", state.deformParams.toTag());
                    t.putBoolean("clearOriginal", state.deformClearOriginal);
                    SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.DEFORM_APPLY, t));
                }
                case EXTRUDE -> {
                    BlockHitResult hit = ClientState.raytraceBlock(ClientState.getToolReach());
                    if (hit != null) {
                        CompoundTag t = new CompoundTag();
                        t.putLong("pos", hit.getBlockPos().asLong());
                        t.putInt("face", hit.getDirection().get3DDataValue());
                        t.putInt("depth", state.extrudeDepth);
                        SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.EXTRUDE_APPLY, t));
                    }
                }
                case SPLINE -> {
                    if (state.splinePoints.size() < 2) {
                        state.showToast("请先【左键】点选至少 2 个样条控制点，再右键生成！", true);
                        return;
                    }
                    long[] arr = new long[state.splinePoints.size()];
                    for (int i = 0; i < state.splinePoints.size(); i++) arr[i] = state.splinePoints.get(i).asLong();
                    CompoundTag t = new CompoundTag();
                    t.putLongArray("pointsLong", arr);
                    t.putInt("mode", state.splineMode);
                    t.putInt("width", state.splineWidth);
                    t.putInt("height", state.splineHeight);
                    t.putBoolean("hollow", state.splineHollow);
                    t.putBoolean("scatter", state.splineScatter);
                    t.putString("pattern", state.buildPatternString());
                    SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.SPLINE_APPLY, t));
                }
                case NATURE -> {
                    BlockPos origin = state.getCurrentGeoOrigin();
                    CompoundTag t = new CompoundTag();
                    t.putLong("pos", origin.asLong());
                    t.putInt("type", state.natureType);
                    t.putInt("size", state.natureSize);
                    t.putLong("seed", state.natureSeed);
                    t.putString("trunkPattern", state.buildPatternString());
                    t.putString("leafBlock", state.natureLeafBlock);
                    SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.NATURE_GEN_APPLY, t));
                }
            }
        }

        // ==================== 3D LEVEL RENDER & DYNAMIC KEY-SYNCED HUD ====================

        @SubscribeEvent
        public void onRenderLevel(RenderLevelStageEvent event) {
            WorldPreviewRenderer.render(event);
        }

        private String biomeName(BlockPos p) {
            String id=com.worldsculpt.client.gui.BiomePickerScreen.getBiomeIdAt(p);
            return id==null?"—":com.worldsculpt.client.gui.BiomePickerScreen.getBiomeDisplayName(id);
        }

        @SubscribeEvent
        public void onRenderHud(RenderGuiOverlayEvent.Post event) {
            if (event.getOverlay() != VanillaGuiOverlay.HOTBAR.type()) return;
            Minecraft mc = Minecraft.getInstance();
            if (mc.player == null || mc.screen != null || mc.options.hideGui) return;

            ClientState state = ClientState.get();
            ClientProjection proj = ClientProjection.get();
            boolean anyCapOn = state.caps.noClip || state.caps.angelPlacement || state.caps.fastPlace
                    || state.caps.infiniteReach || state.caps.tinker || state.caps.noUpdates
                    || state.caps.forcePlace || state.caps.replaceMode || state.caps.bulldozer || state.caps.symmetryEnabled;
            PaletteStorage.StorageData cfg = PaletteStorage.get();
            if (state.aimedSwitch()>=0)
                event.getGuiGraphics().drawCenteredString(mc.font,"右键开关",mc.getWindow().getGuiScaledWidth()/2,
                        mc.getWindow().getGuiScaledHeight()-64,0xc0dcffff);
            boolean showCard = state.toolMode != ClientState.ToolMode.NORMAL || state.hasSelection || anyCapOn
                    || state.hasSelectedDisplays() || state.displayPreviewActive || state.displaySpiralPreviewActive
                    || (proj.active && proj.visible) || state.lightOverlayEnabled
                    || state.biomeOverlayEnabled || state.placePreviewInvalid
                    || state.quickBuildMode != ClientState.QUICK_NONE || state.rulerStart != null;
            long now = System.currentTimeMillis();
            boolean showToast = now < state.toastExpireMs && !state.toastMessage.isEmpty();
            boolean showHoverPill = state.isDisplayWorkshopActive() && state.hoveredDisplayEntityId >= 0;
            boolean showProjPill = !showHoverPill && proj.active && proj.visible && !proj.positioningMode && proj.hoveredBlock != null;
            boolean showCompass = cfg.compassVisible;
            ClientState.ShiftNudgeTarget shiftNudge = null;
            if (Screen.hasShiftDown()) {
                shiftNudge = ClientState.getActiveShiftNudgeTarget(mc);
            } else if (Screen.hasAltDown()) {
                shiftNudge = ClientState.getActiveAltExpandTarget(mc);
            }
            boolean showShiftPlaceHint = !showHoverPill && !showProjPill && state.placePreviewNeedsShift;
            boolean showQuickPill = state.quickBuildMode != ClientState.QUICK_NONE || state.rulerStart != null;
            if (!showCard && !showToast && !showHoverPill && !showProjPill && !showCompass
                    && shiftNudge == null && !showShiftPlaceHint && !showQuickPill) return;

            GuiGraphics gg = event.getGuiGraphics();
            Font font = mc.font;
            int screenW = mc.getWindow().getGuiScaledWidth();
            int screenH = mc.getWindow().getGuiScaledHeight();

            // 0. Sleek Top-Center Compass Bar (toggleable in HUD Editor, default ON!)
            if (showCompass) {
                renderTopCompassBar(gg, font, mc, screenW);
            }

            int nextPillY = screenH / 2 + 12;

            // A. Crosshair-Adjacent Display Entity Hover Pill (ONLY in Display Workshop!)
            if (showHoverPill) {
                Entity he = mc.level.getEntity(state.hoveredDisplayEntityId);
                if (he instanceof Display disp && !disp.isRemoved()) {
                    boolean isSel = state.selectedDisplayIds.contains(disp.getId());
                    String selK = SculptKeybinds.shortNameOr(SculptKeybinds.SELECT_DISPLAY_ENTITY, "实体选中键");
                    String pill = isSel
                            ? ("§e★ 已选中: " + ClientState.getDisplayShortName(disp) + " §7| §bShift+" + selK + "取消 §7| §aCtrl+C/X 复移")
                            : ("§a● 可交互: " + ClientState.getDisplayShortName(disp) + " §7| §b按 " + selK + " 选中 §7/ §eShift多选");
                    int pw = font.width(pill) + 12;
                    int px = (screenW - pw) / 2;
                    gg.fill(px, nextPillY, px + pw, nextPillY + 14, 0xCC101722);
                    gg.renderOutline(px, nextPillY, pw, 14, isSel ? 0xFFFFD84D : 0xFF55FF88);
                    gg.drawCenteredString(font, pill, screenW / 2, nextPillY + 3, 0xFFFFFFFF);
                    nextPillY += 16;
                }
            } else if (showProjPill) {
                // B. Crosshair-Adjacent Blueprint Projection Block Comparison Pill
                ClientProjection.HoverInfo hov = proj.hoveredBlock;
                String reqName = hov.expectedState().getBlock().getName().getString();
                String props = formatCompactBlockProps(hov.expectedState());
                String loanK = SculptKeybinds.shortName(SculptKeybinds.PROJECTION_LOAN_PLACE);
                String chainTag = proj.chainFillEnabled ? ("连锁≤" + proj.chainFillMaxCount) : "单格";
                String actionTip = loanK.isEmpty() ? "中键吸取" : ("[" + loanK + "]" + chainTag + " | 中键吸");
                String pill;
                int borderColor;
                if (hov.status() == ClientProjection.STATUS_WRONG_BLOCK) {
                    String curName = hov.actualState().getBlock().getName().getString();
                    pill = "§c✕ 放错方块: §f需 " + reqName + props + " §7| 实景:" + curName;
                    borderColor = 0xFFFF4444;
                } else if (hov.status() == ClientProjection.STATUS_WRONG_STATE) {
                    String curProps = formatCompactBlockProps(hov.actualState());
                    pill = "§6▲ 朝向/状态错: §f" + reqName + " §e需" + (props.isEmpty() ? "(默认)" : props)
                            + " §7| 实景" + (curProps.isEmpty() ? "(默认)" : curProps)
                            + (loanK.isEmpty() ? "" : " §7| §a[" + loanK + "]修正");
                    borderColor = 0xFFFFA522;
                } else {
                    pill = "§b投影需要: §f" + reqName + "§7" + props + " | §e" + actionTip;
                    borderColor = 0xFF5AE2FF;
                }
                int pw = font.width(pill) + 12;
                int px = (screenW - pw) / 2;
                gg.fill(px, nextPillY, px + pw, nextPillY + 14, 0xD0101722);
                gg.renderOutline(px, nextPillY, pw, 14, borderColor);
                gg.drawCenteredString(font, pill, screenW / 2, nextPillY + 3, 0xFFFFFFFF);
                nextPillY += 16;
            } else if (showShiftPlaceHint) {
                String pill = "§e对准可交互方块 §7| §f按住 §bShift §f贴放方块";
                int pw = font.width(pill) + 12;
                int px = (screenW - pw) / 2;
                gg.fill(px, nextPillY, px + pw, nextPillY + 14, 0xCC161A22);
                gg.renderOutline(px, nextPillY, pw, 14, 0xFFFFCC4D);
                gg.drawCenteredString(font, pill, screenW / 2, nextPillY + 3, 0xFFFFFFFF);
                nextPillY += 16;
            }

            // C. Real-time Shift+Scroll / Alt+Scroll Direction Hint Pill below crosshair (matches 3D X-Ray arrow!)
            if (shiftNudge != null) {
                String pushStr = ClientState.formatDirectionCN(shiftNudge.pushAxis());
                String pullStr = ClientState.formatDirectionCN(shiftNudge.pushAxis().getOpposite());
                String shiftPill = shiftNudge.isAltExpand()
                        ? ("§eAlt+滚轮 §7[" + shiftNudge.targetLabel() + "] §a上滚扩张:" + pushStr + " ↑ §7| §6下滚收缩 ↓ §7(" + shiftNudge.stepDesc() + ")")
                        : ("§bShift+滚轮 §7[" + shiftNudge.targetLabel() + "] §3上推:" + pushStr + " ↑ §7| §6下拉:" + pullStr + " ↓ §7(" + shiftNudge.stepDesc() + ")");
                int pw = font.width(shiftPill) + 12;
                int px = (screenW - pw) / 2;
                gg.fill(px, nextPillY, px + pw, nextPillY + 14, 0xD40F1824);
                gg.renderOutline(px, nextPillY, pw, 14, shiftNudge.isAltExpand() ? 0xFFFFD84D : 0xFF3CE6FF);
                gg.drawCenteredString(font, shiftPill, screenW / 2, nextPillY + 3, 0xFFFFFFFF);
                nextPillY += 16;
            }

            // D. Live 3D Ruler & Quick-Build Crosshair Readout Pill
            if (showQuickPill) {
                String qPill = buildQuickToolCrosshairPill(mc, state);
                if (!qPill.isEmpty()) {
                    int pw = font.width(qPill) + 12;
                    int px = (screenW - pw) / 2;
                    gg.fill(px, nextPillY, px + pw, nextPillY + 14, 0xD40D1B22);
                    gg.renderOutline(px, nextPillY, pw, 14, 0xFF42E68A);
                    gg.drawCenteredString(font, qPill, screenW / 2, nextPillY + 3, 0xFFFFFFFF);
                }
            }

            if (showCard && cfg.hudVisible) {
                int w = 262;
                java.util.List<net.minecraft.util.FormattedCharSequence> invalidLines = java.util.List.of();
                if (state.placePreviewInvalid) {
                    String reasonTag = (state.placePreviewInvalidReason != null && !state.placePreviewInvalidReason.isEmpty())
                            ? ("（" + state.placePreviewInvalidReason + "）") : "";
                    String warnText = "§c位置不合法" + reasonTag + "，若有需求请打开操作优化的强制放置功能";
                    invalidLines = font.split(net.minecraft.network.chat.Component.literal(warnText), w - 16);
                }
                int biomeH = state.biomeOverlayEnabled ? 15 : 0;
                int warnH = invalidLines.isEmpty() ? 0 : (invalidLines.size() * 10 + 7);
                int h = 66 + biomeH + warnH;
                float scale = Math.max(0.6f, Math.min(1.6f, cfg.hudScale));
                int scaledW = Math.round(w * scale);
                int scaledH = Math.round(h * scale);
                int x, y;
                if (cfg.hudUseCustomPos) {
                    x = Math.round(cfg.hudRelX * screenW);
                    y = Math.round(cfg.hudRelY * screenH);
                } else {
                    switch (cfg.hudPosition) {
                        case 1 -> {
                            x = screenW - scaledW - 10;
                            boolean hasB = false, hasH = false;
                            for (MobEffectInstance eff : mc.player.getActiveEffects()) {
                                if (!eff.showIcon()) continue;
                                if (eff.getEffect().isBeneficial()) hasB = true; else hasH = true;
                            }
                            y = hasH ? 56 : (hasB ? 32 : 10);
                        }
                        case 2 -> { x = screenW - scaledW - 10; y = screenH - scaledH - 10; }
                        case 3 -> { x = 10; y = screenH - scaledH - 10; }
                        default -> { x = Math.min(112, Math.max(8, screenW - scaledW - 8)); y = 8; }
                    }
                }
                x = Math.max(2, Math.min(Math.max(2, screenW - scaledW - 2), x));
                y = Math.max(2, Math.min(Math.max(2, screenH - scaledH - 2), y));

                gg.pose().pushPose();
                gg.pose().translate(x, y, 0);
                gg.pose().scale(scale, scale, 1.0f);

                int alphaByte = Math.round(Math.max(0f, Math.min(1f, cfg.hudAlpha)) * 255f) & 0xFF;
                int bgColor = (alphaByte << 24) | 0x121722;
                gg.fill(0, 0, w, h, bgColor);
                int accent = state.placePreviewInvalid ? 0xFFFF4D4D
                        : state.displaySpiralPreviewActive ? 0xFF5AE2FF
                        : state.quickBuildMode != ClientState.QUICK_NONE ? 0xFF42E68A
                        : (proj.active && proj.positioningMode) ? 0xFFFFD84D
                        : state.displayPreviewActive ? 0xFFFFB84D
                        : state.hasSelectedDisplays() ? 0xFFFFD84D
                        : (proj.active && proj.visible && state.toolMode == ClientState.ToolMode.NORMAL) ? 0xFF5AE2FF
                        : state.biomeOverlayEnabled && state.toolMode == ClientState.ToolMode.NORMAL ? 0xFF55FFCC
                        : state.toolMode.accentColor;
                gg.fill(0, 0, 3, h, accent);
                if (alphaByte > 20) {
                    gg.renderOutline(0, 0, w, h, state.placePreviewInvalid ? 0xAAFF5555 : 0x66FFFFFF);
                }

                String dirBadge = ClientState.formatDirectionCN(mc.player.getDirection());
                gg.drawString(font, "塑界工坊 §7" + dirBadge, 9, 6, 0xFFE8F1FF, false);
                String modeLabel;
                if (state.displaySpiralPreviewActive) {
                    modeLabel = "[实体螺旋预览]";
                } else if (state.quickBuildMode == ClientState.QUICK_LINE) {
                    modeLabel = "[快捷拉线]";
                } else if (state.quickBuildMode == ClientState.QUICK_PLANE) {
                    modeLabel = "[快捷铺面]";
                } else if (state.quickBuildMode == ClientState.QUICK_EXTEND_WAND) {
                    modeLabel = "[同面延展]";
                } else if (state.quickBuildMode == ClientState.QUICK_RULER) {
                    modeLabel = "[3D测距尺]";
                } else if (proj.active && proj.positioningMode) {
                    modeLabel = "[投影定位中]";
                } else if (state.displayPreviewActive) {
                    modeLabel = state.displayPreviewIsCut ? "[实体移动预览]" : "[实体粘贴预览]";
                } else if (state.hasSelectedDisplays()) {
                    modeLabel = "[已选 " + state.selectedDisplayIds.size() + " 实体]";
                } else if (state.toolMode == ClientState.ToolMode.LIVE_PREVIEW) {
                    modeLabel = "[" + state.liveSubMode.label + "]";
                } else if (state.isMovePreview && state.toolMode == ClientState.ToolMode.BLUEPRINT) {
                    modeLabel = "[移动预览]";
                } else if (proj.active && proj.visible && state.toolMode == ClientState.ToolMode.NORMAL) {
                    modeLabel = "[蓝图投影]";
                } else if (state.lightOverlayEnabled) {
                    modeLabel = "[刷怪光照检测]";
                } else if (state.biomeOverlayEnabled && state.toolMode == ClientState.ToolMode.NORMAL) {
                    modeLabel = "[群系边界]";
                } else {
                    modeLabel = "[" + state.toolMode.label + "]";
                }
                gg.drawString(font, modeLabel, w - font.width(modeLabel) - 8, 6, accent, false);

                String infoLine = buildHudInfoLine(state);
                gg.drawString(font, font.plainSubstrByWidth(infoLine, w - 16), 9, 20, 0xFFC5D2E3, false);

                int iconX = 8;
                int maxIcons = Math.min(2, state.activePattern.size());
                for (int i = 0; i < maxIcons; i++) {
                    Block b = ClientState.getBlockById(state.activePattern.get(i).blockId);
                    ItemStack stack = new ItemStack(b.asItem());
                    if (!stack.isEmpty()) {
                        gg.renderItem(stack, iconX, 32);
                        iconX += 16;
                    }
                }
                String capBadges = buildActiveCapBadges(state);
                String row3 = state.getActivePatternLabel() + (capBadges.isEmpty() ? "" : " | §a" + capBadges);
                gg.drawString(font, font.plainSubstrByWidth(row3, w - iconX - 10), iconX + 3, 36, 0xFFFFFFFF, false);

                String hint = buildHudHintLine(state);
                gg.drawString(font, font.plainSubstrByWidth(hint, w - 14), 9, 52, 0xFF8EA4C0, false);

                int curExtraY = 64;
                // Dedicated Biome HUD row cleanly integrated inside the HUD card (never blocked by potion icons!)
                if (state.biomeOverlayEnabled) {
                    gg.fill(6, curExtraY, w - 6, curExtraY + 1, 0x445AE2FF);
                    BlockHitResult bHit = ClientState.raytraceBlock(ClientState.getToolReach());
                    String feetB = biomeName(mc.player.blockPosition());
                    String aimedB = bHit == null ? "—" : biomeName(bHit.getBlockPos());
                    String biomeRow = "§b群系: §f脚下 " + feetB + " §7| §a准星 " + aimedB;
                    gg.drawString(font, font.plainSubstrByWidth(biomeRow, w - 14), 9, curExtraY + 4, 0xFFE8FFF8, false);
                    curExtraY += biomeH;
                }
                // Dedicated Red Invalid Placement Warning strip inside HUD card (wrapped, never clipped!)
                if (!invalidLines.isEmpty()) {
                    gg.fill(4, curExtraY, w - 4, curExtraY + warnH - 2, 0xCC4A1414);
                    gg.fill(4, curExtraY, w - 4, curExtraY + 1, 0xCCFF5555);
                    for (int li = 0; li < invalidLines.size(); li++) {
                        gg.drawString(font, invalidLines.get(li), 9, curExtraY + 4 + li * 10, 0xFFFFD6D6, false);
                    }
                }
                gg.pose().popPose();
            }

            if (showToast) {
                int maxBoxW = Math.max(140, Math.min(screenW - 24, 380));
                int maxTextW = maxBoxW - 18;
                java.util.List<net.minecraft.util.FormattedCharSequence> lines =
                        font.split(net.minecraft.network.chat.Component.literal(state.toastMessage), maxTextW);
                int maxLineW = 0;
                for (var line : lines) {
                    maxLineW = Math.max(maxLineW, font.width(line));
                }
                int tw = Math.min(maxBoxW, maxLineW + 18);
                int th = Math.max(18, lines.size() * 10 + 8);
                int tx = (screenW - tw) / 2;
                int ty = Math.max(8, screenH - 54 - th);
                int bg = state.toastIsError ? 0xE04A1414 : 0xDC122A22;
                int border = state.toastIsError ? 0xFFFF5E5E : 0xFF42E68A;
                gg.fill(tx, ty, tx + tw, ty + th, bg);
                gg.renderOutline(tx, ty, tw, th, border);
                for (int i = 0; i < lines.size(); i++) {
                    int lw = font.width(lines.get(i));
                    gg.drawString(font, lines.get(i), tx + (tw - lw) / 2, ty + 4 + i * 10, 0xFFFFFFFF, true);
                }
            }
        }

        private static final float[] COMPASS_DEGS = {-180f, -135f, -90f, -45f, 0f, 45f, 90f, 135f};
        private static final String[] COMPASS_LABELS = {"北(-Z)", "东北", "东(+X)", "东南", "南(+Z)", "西南", "西(-X)", "西北"};
        private static final int[] COMPASS_COLORS = {
                0xFF5AE2FF, 0xFF9AB2C8, 0xFFFFD866, 0xFF9AB2C8,
                0xFFFF8C69, 0xFF9AB2C8, 0xFF7BE89A, 0xFF9AB2C8
        };

        private static void renderTopCompassBar(GuiGraphics gg, Font font, Minecraft mc, int screenW) {
            if (mc.player == null) return;
            int barW = 196;
            int barH = 15;
            int bx = (screenW - barW) / 2;
            int by = 4;
            int cx = screenW / 2;

            gg.fill(bx, by, bx + barW, by + barH, 0xB80E1420);
            gg.renderOutline(bx, by, barW, barH, 0x883A5270);

            float yaw = net.minecraft.util.Mth.wrapDegrees(mc.player.getYRot());
            float pitch = mc.player.getXRot();
            float pxPerDeg = 1.05f;

            gg.enableScissor(bx + 2, by + 1, bx + barW - 2, by + barH - 1);
            // Subtle 15-degree tick marks
            for (int deg = -180; deg < 180; deg += 15) {
                float diff = net.minecraft.util.Mth.wrapDegrees(deg - yaw);
                if (Math.abs(diff) > 100f) continue;
                int tx = Math.round(cx + diff * pxPerDeg);
                boolean major = (deg % 45 == 0);
                gg.fill(tx, by + 1, tx + 1, by + (major ? 4 : 3), major ? 0x9980A0C0 : 0x55586C82);
            }
            // Cardinal & intercardinal labels
            for (int i = 0; i < COMPASS_DEGS.length; i++) {
                float diff = net.minecraft.util.Mth.wrapDegrees(COMPASS_DEGS[i] - yaw);
                if (Math.abs(diff) > 96f) continue;
                int lx = Math.round(cx + diff * pxPerDeg);
                String lbl = COMPASS_LABELS[i];
                int lw = font.width(lbl);
                gg.drawString(font, lbl, lx - lw / 2, by + 4, COMPASS_COLORS[i], false);
            }
            gg.disableScissor();

            // Crisp cyan center pointer
            gg.fill(cx, by - 1, cx + 1, by + 3, 0xFF5AE2FF);
            gg.fill(cx, by + barH - 2, cx + 1, by + barH + 1, 0xFF5AE2FF);

            // Pitch indicator badge when player crosses the 52-degree vertical Shift+Scroll threshold
            if (pitch < -52.0f || pitch > 52.0f) {
                String vBadge = pitch < -52.0f ? "§b↑上(+Y)" : "§6↓下(-Y)";
                int vw = font.width(vBadge) + 8;
                int vx = bx + barW + 4;
                gg.fill(vx, by, vx + vw, by + barH, 0xC8101826);
                gg.renderOutline(vx, by, vw, barH, pitch < -52.0f ? 0xFF5AE2FF : 0xFFFFA84D);
                gg.drawString(font, vBadge, vx + 4, by + 4, 0xFFFFFFFF, false);
            }
        }

        private static String buildQuickToolCrosshairPill(Minecraft mc, ClientState state) {
            if (mc.level == null) return "";
            BlockHitResult hit = ClientState.raytraceBlock(ClientState.getToolReach());
            if (state.quickBuildMode == ClientState.QUICK_RULER || state.rulerStart != null) {
                if (state.rulerStart == null) {
                    return "§b3D测距尺 §7| 右键定起点（自动显示距离与奇偶中心）";
                }
                if (hit == null) return "§b3D测距起点已定 §7| 对准目标方块测距 · 左键清除";
                BlockPos b = hit.getBlockPos();
                int dx = Math.abs(b.getX() - state.rulerStart.getX());
                int dy = Math.abs(b.getY() - state.rulerStart.getY());
                int dz = Math.abs(b.getZ() - state.rulerStart.getZ());
                double dist = Math.sqrt(dx * dx + dy * dy + dz * dz);
                return String.format(java.util.Locale.ROOT,
                        "§b3D测距 §f%.1f格 §7| ΔX:%d ΔY:%d ΔZ:%d | §e%s",
                        dist, dx, dy, dz, ClientState.formatSelectionParity(state.rulerStart, b));
            }
            if (hit == null) return "";
            if (state.quickBuildMode == ClientState.QUICK_LINE || state.quickBuildMode == ClientState.QUICK_PLANE) {
                String lbl = state.quickBuildMode == ClientState.QUICK_LINE ? "快捷拉线" : "快捷铺面";
                if (state.quickBuildStart == null) {
                    return "§a" + lbl + " §7| 右键定起点（" + (state.quickBuildUsePalette ? "右侧混色池" : "主手方块") + "）";
                }
                BlockPos end = hit.getBlockPos().relative(hit.getDirection());
                int cnt = state.quickBuildMode == ClientState.QUICK_LINE
                        ? com.worldsculpt.common.QuickBuildUtil.computeLine(state.quickBuildStart, end, com.worldsculpt.common.QuickBuildUtil.MAX_LINE_BLOCKS).size()
                        : com.worldsculpt.common.QuickBuildUtil.computePlane(state.quickBuildStart, end, com.worldsculpt.common.QuickBuildUtil.MAX_PLANE_BLOCKS).size();
                return "§a" + lbl + " §f" + cnt + " 格 §7(" + ClientState.formatSelectionParity(state.quickBuildStart, end) + ") | 右键确认 · 左键取消";
            }
            if (state.quickBuildMode == ClientState.QUICK_EXTEND_WAND) {
                int cnt = com.worldsculpt.common.QuickBuildUtil.computeExtendWand(
                        mc.level, hit.getBlockPos(), hit.getDirection(), com.worldsculpt.common.QuickBuildUtil.MAX_EXTEND_WAND_BLOCKS).size();
                return cnt > 0
                        ? ("§a同面延展魔棒 §f即将延展 " + cnt + " 格 §7| 右键确认")
                        : "§7同面延展魔棒 | 对准建筑表面右键向外延展一层";
            }
            return "";
        }

        private static String formatCompactBlockProps(net.minecraft.world.level.block.state.BlockState st) {
            String ser = net.minecraft.commands.arguments.blocks.BlockStateParser.serialize(st);
            int br = ser.indexOf('[');
            if (br < 0) return "";
            String inside = ser.substring(br + 1, ser.length() - 1);
            StringBuilder out = new StringBuilder();
            for (String part : inside.split(",")) {
                if (part.startsWith("facing=") || part.startsWith("half=") || part.startsWith("type=")
                        || part.startsWith("axis=") || part.startsWith("open=") || part.startsWith("hinge=")) {
                    if (!out.isEmpty()) out.append(",");
                    out.append(part);
                }
            }
            return out.isEmpty() ? "" : (" [" + out + "]");
        }

        private String buildRotKeyPair() {
            String ccw = SculptKeybinds.shortName(SculptKeybinds.PREVIEW_ROT_CCW);
            String cw = SculptKeybinds.shortName(SculptKeybinds.PREVIEW_ROT_CW);
            if (!ccw.isEmpty() && !cw.isEmpty()) return ccw + "/" + cw;
            if (!ccw.isEmpty()) return ccw;
            return cw;
        }

        private String buildHudInfoLine(ClientState s) {
            ClientProjection proj = ClientProjection.get();
            if (!s.displayPreviewActive && !s.hasSelectedDisplays() && proj.active && proj.positioningMode) {
                return "投影定位: " + proj.name + " | 转" + (proj.rotY * 90) + "°"
                        + (proj.flipX ? " X镜" : "") + (proj.flipZ ? " Z镜" : "");
            }
            if (s.displayPreviewActive) {
                return (s.displayPreviewIsCut ? "剪切移动 " : "复制粘贴 ") + s.displayPreviewBoxes.size()
                        + " 个实体 | 转" + (int) s.displayPreviewRotYDeg + "° ×" + s.displayPreviewScale
                        + (s.displayPreviewFlipX ? " X镜" : "") + (s.displayPreviewFlipZ ? " Z镜" : "")
                        + (s.displayPreviewLocked ? " [锁]" : "");
            }
            if (s.hasSelectedDisplays()) {
                return "已选中 " + s.selectedDisplayIds.size() + " 个展示实体 | 步长:" + s.displayMoveStep
                        + " | " + (s.displayOrbitRotate ? "公转" : "自转") + (int) s.displayRotStep + "°";
            }
            if (s.toolMode == ClientState.ToolMode.BLUEPRINT) {
                if (s.randomStampActive) return "随机盖章: 已选 " + s.randomStampSelection.size() + " 个蓝图";
                if (s.clipboardPreview != null) {
                    String mirror = (s.pasteFlipX ? " X镜" : "") + (s.pasteFlipZ ? " Z镜" : "");
                    return (s.isMovePreview ? "移动 " : "蓝图 ") + s.clipboardPreview.sizeX + "×"
                            + s.clipboardPreview.sizeY + "×" + s.clipboardPreview.sizeZ
                            + " | " + (s.pasteRotY * 90) + "°" + mirror + " " + ClientState.getAnchorLabel(s.pasteAnchorMode)
                            + (s.pasteLocked ? " [锁]" : "");
                }
            }
            if (s.toolMode == ClientState.ToolMode.BRUSH) {
                if (s.waterToolActive) {
                    if (s.floodMode == 0) {
                        return "§b注水工具(3D预览) | 半径:" + s.floodRadius + " 深:" + s.floodDepth;
                    }
                    return "§e连通抽水(3D预览) | 半径:" + s.floodRadius
                            + (s.drainClearPlants ? " 清海草" : "")
                            + (s.drainClearWaterlogged ? " 解含水" : " 护含水");
                }
                String[] bn = {"球体", "圆柱", "平滑", "抬升", "下凹", "侵蚀", "压平", "表面涂", "坡度涂", "岩石", "灌填", "撒点", "破碎", "群系"};
                String name = (s.brushType >= 0 && s.brushType < bn.length) ? bn[s.brushType] : "笔刷";
                if (s.brushType == ClientState.BRUSH_SHATTER) {
                    return "破碎工具 | 半径:" + s.brushRadius + " 缩放:" + s.shatterParams.scale + " 宽:" + s.shatterParams.width;
                }
                if (s.brushType == ClientState.BRUSH_BIOME) {
                    BlockHitResult bHit = ClientState.raytraceBlock(ClientState.getToolReach());
                    Minecraft mc = Minecraft.getInstance();
                    BlockPos sp = bHit != null ? bHit.getBlockPos() : (mc.player != null ? mc.player.blockPosition() : null);
                    String curId = sp != null ? com.worldsculpt.client.gui.BiomePickerScreen.getBiomeIdAt(sp) : null;
                    String curNm = curId != null ? com.worldsculpt.client.gui.BiomePickerScreen.getBiomeDisplayName(curId) : "?";
                    String tgtNm = com.worldsculpt.client.gui.BiomePickerScreen.getBiomeDisplayName(s.selectedBiome);
                    return "群系笔刷(" + (s.biomeBrush3D ? "3D球" : "整柱") + ") R" + s.brushRadius
                            + " | " + curNm + " → " + tgtNm;
                }
                String extra = (s.brushMaskSteep ? " 陡坡" : "") + (s.brushMaskSurface ? " 表层" : "")
                        + (s.brushMaskTargetOnly ? " 同材" : "") + (s.brushGradientMode ? " 渐变" : "");
                return name + "笔刷 | 半径:" + s.brushRadius + " 强度:" + s.brushStrength + extra;
            }
            if (s.toolMode == ClientState.ToolMode.LIVE_PREVIEW) {
                return switch (s.liveSubMode) {
                    case GEOMETRY -> switch (s.geoParams.shapeType) {
                        case GeometryParams.SHAPE_LINE_CURVE -> "曲线/桥 "
                                + (s.geoCurveHasStart ? "已定起点→移准星右键生成 (拱高" + s.geoParams.curveArchHeight + ")" : "请先【左键】点选起点!");
                        case GeometryParams.SHAPE_TORUS -> "圆环 主R" + s.geoParams.torusMajorRadius
                                + " 管R" + s.geoParams.torusMinorRadius + (s.geoParams.hollow ? " 空心" : " 实心");
                        case GeometryParams.SHAPE_SPHERE_DOME -> "球/穹顶 R" + s.geoParams.bottomRadiusX + " 高" + s.geoParams.height;
                        default -> (s.geoParams.sides >= 3 ? s.geoParams.sides + "边形" : "圆形")
                                + " 底R" + s.geoParams.bottomRadiusX + " 顶R" + s.geoParams.topRadiusX + " 高" + s.geoParams.height;
                    };
                    case STACK -> "堆叠预览 ×" + s.stackCount + " | 方向: " + s.getEffectiveStackDirection().getName();
                    case ROTATE_COPIES -> "环形旋转阵列 ×" + s.deformParams.copyCount
                            + (s.deformParams.equidistant ? " 等距" : " " + (int) s.deformParams.stepDegrees + "°")
                            + (s.rotatePivotLocked ? " [锁心]" : "");
                    case DEFORM -> "3D变形 角度:" + (int) s.deformParams.degrees + "° 系数:" + s.deformParams.factor;
                    case EXTRUDE -> "面推拉深度: " + (s.extrudeDepth > 0 ? "+" : "") + s.extrudeDepth;
                    case SPLINE -> {
                        String[] sm = {"贴地道路", "3D桥墙", "截面放样"};
                        String m = (s.splineMode >= 0 && s.splineMode < sm.length) ? sm[s.splineMode] : "样条";
                        yield m + " | 已定 " + s.splinePoints.size() + " 点 | 宽" + s.splineWidth + " 高" + s.splineHeight;
                    }
                    case NATURE -> {
                        String[] nt = {"自然雪松", "阔叶/樱花", "古榕/奇木", "自然巨石"};
                        String n = (s.natureType >= 0 && s.natureType < nt.length) ? nt[s.natureType] : "树石";
                        yield n + " | 尺寸:" + s.natureSize + " 格";
                    }
                };
            }
            if (proj.active && proj.visible) {
                String debtStr = proj.loanTotalDebt > 0 ? (" | §6欠" + proj.loanTotalDebt) : "";
                String phaseTag = proj.phaseMode > 0 ? ("·" + proj.getPhaseModeLabel()) : "";
                return proj.getLayerModeLabel() + phaseTag + " | 缺" + proj.sliceMissingCount
                        + " 错" + proj.sliceWrongBlockCount + debtStr;
            }
            if (s.hasSelection && s.selMin != null && s.selMax != null) {
                String[] shapes = {"长方体", "多边形", "凸多面体", "椭球", "圆柱", "魔棒"};
                String sh = shapes[Math.max(0, Math.min(5, s.selectionShape))];
                int sx = s.selMax.getX() - s.selMin.getX() + 1;
                int sy = s.selMax.getY() - s.selMin.getY() + 1;
                int sz = s.selMax.getZ() - s.selMin.getZ() + 1;
                return sh + "选区 " + sx + "×" + sy + "×" + sz + " (" + s.selVolume + "格)";
            }
            String guiK = SculptKeybinds.shortNameOr(SculptKeybinds.OPEN_GUI, "面板");
            String selK = SculptKeybinds.shortNameOr(SculptKeybinds.MODE_SELECT, "选区");
            return guiK + " 面板 | " + selK + " 选区 | 飞速 " + Math.round(s.caps.flightSpeedMult * 100) + "%";
        }

        private String buildActiveCapBadges(ClientState s) {
            StringBuilder sb = new StringBuilder();
            if (s.caps.noClip) sb.append("穿块 ");
            if (s.caps.angelPlacement) sb.append("凌空 ");
            if (s.caps.fastPlace) sb.append("速放 ");
            if (s.caps.infiniteReach) sb.append("长手 ");
            if (s.caps.tinker) sb.append("微调 ");
            if (s.caps.noUpdates) sb.append("禁更 ");
            if (s.caps.forcePlace) sb.append("强放 ");
            if (s.caps.replaceMode) sb.append("替换 ");
            if (s.caps.bulldozer) sb.append(s.caps.bulldozerSameBlockOnly ? "推土(同材) " : "推土 ");
            if (s.caps.fluidInteract) sb.append("流体 ");
            if (s.placePreviewEnabled) sb.append("放置预览 ");
            if (s.caps.symmetryEnabled) sb.append(s.caps.symmetryHalfOffset ? "对称(缝) " : "对称 ");
            if (s.lightOverlayEnabled) sb.append("光照 ");
            if (s.biomeOverlayEnabled) sb.append("群系界 ");
            return sb.toString().trim();
        }

        private String buildHudHintLine(ClientState s) {
            ClientProjection proj = ClientProjection.get();
            String guiK = SculptKeybinds.shortNameOr(SculptKeybinds.OPEN_GUI, "面板");
            String rotK = buildRotKeyPair();
            String undoK = SculptKeybinds.shortNameOr(SculptKeybinds.UNDO, "Ctrl+Z");
            String flipX = SculptKeybinds.shortName(SculptKeybinds.PREVIEW_FLIP_X);
            String flipZ = SculptKeybinds.shortName(SculptKeybinds.PREVIEW_FLIP_Z);
            String mirrorStr = (!flipX.isEmpty() || !flipZ.isEmpty())
                    ? (flipX + "/" + flipZ + "镜像")
                    : (!rotK.isEmpty() ? "Shift+" + rotK + "镜" : "");

            if (!s.displayPreviewActive && !s.hasSelectedDisplays() && proj.active && proj.positioningMode) {
                return "右键锚定到世界 | " + (rotK.isEmpty() ? "" : rotK + "转 | ") + "Shift+滚轮移动";
            }
            if (s.displayPreviewActive) {
                return "右键落位 | Shift+右连贴 | Shift+左关闭 | Shift+轮移 | Alt+轮缩放";
            }
            if (s.hasSelectedDisplays()) {
                return "Shift+轮移动 | Alt+轮缩放 | Alt+方向旋转 | Shift+左右镜像";
            }

            return switch (s.toolMode) {
                case SELECTION -> {
                    if (s.selectionShape == 5) {
                        yield "左增选/右减选/Shift单格 | " + undoK + "撤点 | Ctrl+D取消";
                    }
                    String fillK = SculptKeybinds.shortName(SculptKeybinds.QUICK_FILL);
                    String clrK = SculptKeybinds.shortName(SculptKeybinds.QUICK_CLEAR);
                    String fc = (!fillK.isEmpty() || !clrK.isEmpty()) ? (" | " + fillK + "填/" + clrK + "清") : "";
                    yield "左/右框选 | Ctrl+C/X/V" + fc + " | " + undoK + "撤";
                }
                case BLUEPRINT -> "右确认/左锁" + (rotK.isEmpty() ? "" : " | " + rotK + "转")
                        + (mirrorStr.isEmpty() ? "" : " | " + mirrorStr) + " | Shift+轮移动";
                case BRUSH -> s.waterToolActive
                        ? "左键确认注水/抽水（预览最多1200格，实际最多25000格） | 右键撤销 | Shift+滚轮调半径"
                        : "左键涂刷(可长按) | 右键撤销 | Shift+滚轮调半径";
                case LIVE_PREVIEW -> {
                    if (s.liveSubMode == ClientState.LiveSubMode.GEOMETRY
                            && s.geoParams.shapeType == GeometryParams.SHAPE_LINE_CURVE) {
                        yield "左键定起点 → 移动预览 → 右键生成 | Shift+滚轮调拱高";
                    }
                    if (s.liveSubMode == ClientState.LiveSubMode.SPLINE) {
                        yield "左键加点 | Shift+左撤点 | 右键生成 | Shift+轮调宽";
                    }
                    if (s.liveSubMode == ClientState.LiveSubMode.NATURE) {
                        yield "左键换造型 | 右键生成树石 | Shift+滚轮调尺寸";
                    }
                    yield "右键生成 | 左键锁定" + (rotK.isEmpty() ? "" : " | " + rotK + "调") + " | Shift+滚轮";
                }
                default -> {
                    if (proj.active && proj.visible) {
                        String lk = SculptKeybinds.shortNameOr(SculptKeybinds.PROJECTION_LOAN_PLACE, "贷款键");
                        yield guiK + "面板(材料/还款) | " + lk + (proj.chainFillEnabled ? "连锁补缺" : "放/贷") + " | 红错 橙向";
                    }
                    yield guiK + "面板 | " + SculptKeybinds.shortNameOr(SculptKeybinds.MODE_SELECT, "选区") + "选区 | Shift+中键吸管";
                }
            };
        }
    }
}
