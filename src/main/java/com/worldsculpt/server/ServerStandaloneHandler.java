package com.worldsculpt.server;

import com.worldsculpt.WorldSculptMod;
import com.worldsculpt.common.BuilderCapabilities;
import com.worldsculpt.common.BlockTinker;
import com.worldsculpt.common.TransformUtil;
import com.worldsculpt.network.S2CDisplayStatePacket;
import com.worldsculpt.network.SculptNetwork;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.DoubleTag;
import net.minecraft.nbt.FloatTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.Tag;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import com.worldsculpt.common.DoorLayout;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.registries.ForgeRegistries;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Handles builder assistance features:
 * - 9 Axiom-style Builder Capabilities & 3D Symmetry
 * - Gamemode & Time/Weather quick controls
 * - Edit Block Attributes (any BlockState property)
 * - Builder click ops (Tinker, Replace Mode, Force Place, Angel Placement, Bulldozer)
 * - Upgraded Display Entity Studio v1.3.0:
 *   Multi-select batch editing, Group Copy/Cut-Move/Paste, Region Select,
 *   Linked Barrier Collision Boxes, Colored TextDisplay, and Full Unified Undo/Redo!
 */
public final class ServerStandaloneHandler {
    private record CopiedDisplay(UUID sourceUuid, double relX, double relY, double relZ,
                                 float sizeX, float sizeY, float sizeZ, int kind, CompoundTag fullNbt) {}

    private static final class DisplayClipboard {
        boolean isCut;
        final List<CopiedDisplay> entries = new ArrayList<>();
    }

    private static final Map<UUID, DisplayClipboard> DISPLAY_CLIPBOARDS = new ConcurrentHashMap<>();

    private ServerStandaloneHandler() {}

    public static void cleanupPlayer(UUID id) {
        DISPLAY_CLIPBOARDS.remove(id);
    }

    public static void handleSyncCapabilities(ServerPlayer player, CompoundTag tag) {
        if (!ServerEvents.hasBuilderPermission(player)) {
            if (player.gameMode.getGameModeForPlayer() == GameType.SURVIVAL) {
                BuilderCapabilities caps = ServerEvents.getCaps(player);
                boolean wantTinker = tag.getBoolean("tinker");
                // Reset every creative-only capability; only cosmetic single-block tinker is allowed in survival
                caps.readFromTag(new CompoundTag());
                caps.tinker = wantTinker;
                ServerEvents.syncPlayerState(player,
                        wantTinker ? "已开启生存安全微调（仅允许朝向/半砖上下/楼梯/栅栏连接/雪顶）" : "已关闭生存安全微调", false);
                return;
            }
            ServerEvents.syncPlayerState(player, "需要创造模式或 OP 权限才能开启建造能力", true);
            return;
        }
        BuilderCapabilities caps = ServerEvents.getCaps(player);
        caps.readFromTag(tag);
        String msg = tag.getString("toast");
        ServerEvents.syncPlayerState(player, msg, false);
    }

    public static void handleSetGamemode(ServerPlayer player, CompoundTag tag) {
        if (!player.hasPermissions(2)) {
            ServerEvents.syncPlayerState(player, "切换游戏模式需要 OP 权限", true);
            return;
        }
        int gm = tag.getInt("mode"); // 0=Survival, 1=Creative, 2=Adventure, 3=Spectator
        GameType type = switch (gm) {
            case 0 -> GameType.SURVIVAL;
            case 2 -> GameType.ADVENTURE;
            case 3 -> GameType.SPECTATOR;
            default -> GameType.CREATIVE;
        };
        player.setGameMode(type);
        String name = switch (type) {
            case SURVIVAL -> "生存模式";
            case ADVENTURE -> "冒险模式";
            case SPECTATOR -> "旁观模式";
            default -> "创造模式";
        };
        ServerEvents.syncPlayerState(player, "已切换为 " + name, false);
    }

    public static void handleWorldControl(ServerPlayer player, CompoundTag tag) {
        if (!player.hasPermissions(2)) {
            ServerEvents.syncPlayerState(player, "修改时间/天气需要 OP 权限", true);
            return;
        }
        ServerLevel level = player.serverLevel();
        String op = tag.getString("op");
        switch (op) {
            case "day" -> {
                level.setDayTime(1000L);
                ServerEvents.syncPlayerState(player, "已设为白天 (清晨)", false);
            }
            case "noon" -> {
                level.setDayTime(6000L);
                ServerEvents.syncPlayerState(player, "已设为正午", false);
            }
            case "night" -> {
                level.setDayTime(13000L);
                ServerEvents.syncPlayerState(player, "已设为夜晚", false);
            }
            case "clear" -> {
                level.setWeatherParameters(120000, 0, false, false);
                ServerEvents.syncPlayerState(player, "已切换为晴天", false);
            }
            case "rain" -> {
                level.setWeatherParameters(0, 24000, true, false);
                ServerEvents.syncPlayerState(player, "已切换为雨天", false);
            }
            default -> {}
        }
    }

    private static boolean canEdit(ServerPlayer player, BlockPos pos) {
        ServerLevel level = player.serverLevel();
        return level.isInWorldBounds(pos) && level.isLoaded(pos)
                && level.getWorldBorder().isWithinBounds(pos) && level.mayInteract(player,pos)
                && !LargeEditScheduler.isLockedByOther(level.dimension(), pos, player.getUUID());
    }

    private static boolean stillMatches(BlockState current, CompoundTag tag) {
        return !tag.contains("expectedBlock") || BlockStateParser.serialize(current).equals(tag.getString("expectedBlock"));
    }

    private static boolean structureChanged(BlockState old, BlockState next) {
        if (!old.is(next.getBlock())) return false;
        for (var property : old.getProperties()) {
            if (!BlockTinker.editable(property) && !old.getValue(property).equals(next.getValue(property))) return true;
        }
        return false;
    }

    // Attribute edits change state in place. Raw replacement clears block entities and can empty
    // a mirrored chest. Replay state only so later inventory changes survive undo and redo.
    private static void editState(ServerPlayer player, BlockPos pos, BlockState current, BlockState next,
                                  boolean pair, String label, String message) {
        if (current.getBlock() instanceof DoorBlock && !current.hasBlockEntity()) {
            editDoor(player,pos,current,next,pair);
            return;
        }
        ServerLevel level=player.serverLevel();
        var caps=ServerEvents.getCaps(player);
        List<SculptHistory.BlockChange> edits=new ArrayList<>();
        edits.add(new SculptHistory.BlockChange(pos,current,null,next,null));
        for (var target : caps.computeSymmetryTargets(pos)) {
            if (!canEdit(player,target.pos())) {
                ServerEvents.syncPlayerState(player,"对称位置不可编辑，未作修改",true);
                return;
            }
            var old=level.getBlockState(target.pos());
            if (!old.is(current.getBlock()) && (!old.isAir() || next.hasBlockEntity())) {
                ServerEvents.syncPlayerState(player,"对称位置已有其他方块，未作修改",true);
                return;
            }
            var mirror=TransformUtil.transformBlockState(next,target.rotYSteps(),target.flipX(),target.flipZ(),target.flipY());
            if (structureChanged(old,mirror)) {
                ServerEvents.syncPlayerState(player,"对称位置的多格结构不匹配，未作修改",true);
                return;
            }
            edits.add(new SculptHistory.BlockChange(target.pos(),old,null,mirror,null));
        }
        int flags=caps.noUpdates ? Block.UPDATE_CLIENTS|Block.UPDATE_KNOWN_SHAPE : Block.UPDATE_ALL;
        List<SculptHistory.BlockChange> changes=new ArrayList<>();
        for (var e:edits) {
            if (e.oldState==e.newState) continue;
            if (!level.setBlock(e.pos,e.newState,flags)) continue;
            var after=level.getBlockState(e.pos);
            if (after!=e.oldState) changes.add(new SculptHistory.BlockChange(e.pos,e.oldState,null,after,null));
        }
        if (!changes.isEmpty()) SculptHistory.pushManualChanges(player,level,label,changes);
        if (level.getBlockState(pos)!=next) ServerEvents.syncPlayerState(player,"属性被方块更新重置，请检查邻接状态",true);
        else ServerEvents.syncPlayerState(player,message,false);
    }

    public static void handleEditBlockState(ServerPlayer player, CompoundTag tag) {
        boolean fullPerm = ServerEvents.hasBuilderPermission(player);
        boolean survivalSafe = !fullPerm && player.gameMode.getGameModeForPlayer() == GameType.SURVIVAL;
        if (!fullPerm && !survivalSafe) {
            ServerEvents.syncPlayerState(player, "需要创造模式、OP 权限或生存模式外观白名单权限", true);
            return;
        }
        if (!tag.contains("pos", Tag.TAG_LONG)) return;
        BlockPos pos = BlockPos.of(tag.getLong("pos"));
        String stateStr = tag.getString("state");
        ServerLevel level = player.serverLevel();
        if (!canEdit(player, pos)) return;

        if (survivalSafe) {
            if (player.getEyePosition().distanceToSqr(pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5)
                    > com.worldsculpt.common.SurvivalBlockTinkerPolicy.MAX_SURVIVAL_REACH_SQ) {
                ServerEvents.syncPlayerState(player, "生存模式微调超出交互距离（上限 6 格）", true);
                return;
            }
            if (ProjectionLoanStorage.get(level.getServer()).outstanding(level.dimension(), pos)) {
                ServerEvents.syncPlayerState(player, "未还清贷款的方块不可微调", true);
                return;
            }
            if (tag.getBoolean("doubleDoor")) {
                ServerEvents.syncPlayerState(player, "生存模式不支持凭空补齐双开门", true);
                return;
            }
        }

        try {
            BlockState parsed = BlockStateParser.parseForBlock(BuiltInRegistries.BLOCK.asLookup(), stateStr, false).blockState();
            BlockState old = level.getBlockState(pos);
            if (!parsed.is(old.getBlock()) || !stillMatches(old, tag)) {
                ServerEvents.syncPlayerState(player, "原方块已变化，请重新打开属性编辑", true);
                return;
            }
            if (structureChanged(old, parsed)) {
                ServerEvents.syncPlayerState(player, "不能单独改动多格结构或占用状态", true);
                return;
            }
            if (survivalSafe) {
                if (!com.worldsculpt.common.SurvivalBlockTinkerPolicy.isTransitionAllowedInSurvival(old, parsed)) {
                    ServerEvents.syncPlayerState(player, "生存模式仅允许修改朝向/单半砖上下/楼梯形态/栅栏连接/雪顶等外观属性", true);
                    return;
                }
                applySurvivalCosmeticState(player, level, pos, old, parsed, "已更新方块外观属性");
                return;
            }
            editState(player, pos, old, parsed, tag.getBoolean("doubleDoor"), "编辑方块属性", "已更新方块属性");
        } catch (Throwable t) {
            ServerEvents.syncPlayerState(player, "方块属性无效: " + t.getMessage(), true);
        }
    }

    private static void applySurvivalCosmeticState(ServerPlayer player, ServerLevel level, BlockPos pos,
                                                   BlockState old, BlockState next, String message) {
        if (old.getBlock() instanceof DoorBlock && !old.hasBlockEntity()) {
            editDoor(player, pos, old, next, false);
            return;
        }
        if (old == next) return;
        // UPDATE_CLIENTS | UPDATE_KNOWN_SHAPE preserves intentional snowy/fence tweaks without triggering dupe drops
        if (!level.setBlock(pos, next, Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE)) {
            ServerEvents.syncPlayerState(player, "方块更新被服务端拒绝", true);
            return;
        }
        ServerEvents.syncPlayerState(player, message, false);
    }

    private static void editDoor(ServerPlayer player,BlockPos pos,BlockState old,BlockState next,boolean pair) {
        var level=player.serverLevel();
        var foot=old.getValue(DoorBlock.HALF)==DoubleBlockHalf.UPPER?pos.below():pos;
        var changes=new ArrayList<SculptHistory.BlockChange>();
        for (int leaf=0;leaf<(pair?2:1);leaf++) {
            var base=leaf==0?foot:foot.relative(DoorLayout.beside(next));
            var lower=(leaf==0?next:DoorLayout.opposite(next)).setValue(DoorBlock.HALF,DoubleBlockHalf.LOWER);
            if (!level.isLoaded(base) || !lower.canSurvive(level,base)) {
                ServerEvents.syncPlayerState(player,"门底需要可支撑的方块",true);
                return;
            }
            boolean empty=level.getBlockState(base).isAir();
            for (int i=0;i<2;i++) {
                var p=base.above(i);
                var current=level.getBlockState(p);
                var half=i==0?DoubleBlockHalf.LOWER:DoubleBlockHalf.UPPER;
                boolean valid=leaf==1 && empty ? current.isAir() :
                        current.is(old.getBlock()) && current.getValue(DoorBlock.HALF)==half;
                if (!valid || !level.isInWorldBounds(p) || !level.mayInteract(player,p)
                        || !level.getWorldBorder().isWithinBounds(p)) {
                    ServerEvents.syncPlayerState(player,"门扇不完整、另一侧有阻挡或无权修改，已保留原状",true);
                    return;
                }
                var state=lower.setValue(DoorBlock.HALF,half);
                if (!current.equals(state)) changes.add(new SculptHistory.BlockChange(p,current,null,state,null));
            }
        }
        if (changes.isEmpty()) return;
        // Write both halves before neighbor shape propagation can copy a stale hinge back.
        for (var change:changes) level.setBlock(change.pos,change.newState,Block.UPDATE_CLIENTS|Block.UPDATE_KNOWN_SHAPE);
        SculptHistory.pushManualChanges(player,level,"编辑门扇",changes);
        ServerEvents.syncPlayerState(player,pair?"已应用双开门":"已同步上下门扇",false);
    }

    public static void handleBuilderClickOp(ServerPlayer player, CompoundTag tag) {
        String op = tag.getString("op");
        if ("quick_build".equals(op)) {
            handleQuickBuild(player, tag);
            return;
        }
        if ("region_transform".equals(op)) {
            ServerSculptEngine.handleRegionInPlaceTransform(player, tag.getString("mode"));
            return;
        }
        boolean fullPerm = ServerEvents.hasBuilderPermission(player);
        boolean survivalTinker = !fullPerm && "tinker".equals(op)
                && player.gameMode.getGameModeForPlayer() == GameType.SURVIVAL;
        if (!fullPerm && !survivalTinker) return;

        ServerLevel level = player.serverLevel();
        BuilderCapabilities caps = ServerEvents.getCaps(player);
        if (!tag.contains("pos", Tag.TAG_LONG)) return;
        BlockPos pos = BlockPos.of(tag.getLong("pos"));
        if (!canEdit(player, pos)) return;

        if (survivalTinker) {
            if (!caps.tinker) {
                ServerEvents.syncPlayerState(player, "未开启生存微调或此处不可编辑", true);
                return;
            }
            if (player.getEyePosition().distanceToSqr(pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5)
                    > com.worldsculpt.common.SurvivalBlockTinkerPolicy.MAX_SURVIVAL_REACH_SQ) {
                ServerEvents.syncPlayerState(player, "生存模式微调超出交互距离（上限 6 格）", true);
                return;
            }
            if (ProjectionLoanStorage.get(level.getServer()).outstanding(level.dimension(), pos)) {
                ServerEvents.syncPlayerState(player, "未还清贷款的方块不可微调", true);
                return;
            }
            BlockState current = level.getBlockState(pos);
            if (!stillMatches(current, tag)) {
                ServerEvents.syncPlayerState(player, "目标状态已变化，请重新操作", true);
                return;
            }
            String key = tag.getString("property");
            BlockState next = com.worldsculpt.common.SurvivalBlockTinkerPolicy.cycleSurvival(
                    current, key, tag.getBoolean("reverse"));
            if (next == current) {
                ServerEvents.syncPlayerState(player, "该属性在生存模式下不可微调", true);
                return;
            }
            applySurvivalCosmeticState(player, level, pos, current, next, "微调 · " + BlockTinker.describe(next, key));
            return;
        }

        for (var t : caps.computeSymmetryTargets(pos)) {
            if (!canEdit(player, t.pos())) {
                ServerEvents.syncPlayerState(player, "对称位置不可编辑，未作修改", true);
                return;
            }
        }
        if (op.equals("tinker") && !caps.tinker) {
            ServerEvents.syncPlayerState(player,"未开启微调或此处不可编辑",true);
            return;
        }
        int flags = caps.noUpdates ? (Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE) : Block.UPDATE_ALL;

        List<SculptHistory.BlockChange> changes = new ArrayList<>();
        BlockState current = level.getBlockState(pos);
        if (!stillMatches(current, tag)) {
            ServerEvents.syncPlayerState(player, "目标状态已变化，请重新操作", true);
            return;
        }

        switch (op) {
            case "tinker" -> {
                String key=tag.getString("property");
                if (!tag.contains("property") && !current.getProperties().isEmpty()) {
                    var props=List.copyOf(current.getProperties());
                    key=props.get(Math.floorMod(tag.getInt("propIdx"),props.size())).getName();
                }
                BlockState next=BlockTinker.cycle(current,key,tag.getBoolean("reverse"));
                if (next==current) {
                    ServerEvents.syncPlayerState(player,"该属性不可单独微调",true);
                    return;
                }
                editState(player,pos,current,next,false,"方块微调","微调 · "+BlockTinker.describe(next,key));
            }
            case "replace" -> {
                BlockState newState = resolveHeldOrPatternState(player, tag.getString("fallbackBlock"));
                if (newState == null) return;
                newState = copyMatchingProperties(current, newState);
                SculptHistory.setManualBlock(level, pos, newState, flags, changes);
                applySymmetrySet(level, caps, pos, newState, flags, changes);
                SculptHistory.pushManualChanges(player, level, "替换模式", changes);
            }
            case "angel_place", "force_place" -> {
                BlockState newState = resolveHeldOrPatternState(player, tag.getString("fallbackBlock"));
                if (newState == null) return;
                String exactState = tag.getString("exactState");
                if (exactState != null && !exactState.isEmpty()) {
                    BlockState parsed = parseBlockStateOrNull(exactState);
                    if (parsed != null && parsed.getBlock() == newState.getBlock()) newState = parsed;
                }
                SculptHistory.setManualBlock(level, pos, newState, flags, changes);
                applySymmetrySet(level, caps, pos, newState, flags, changes);
                SculptHistory.pushManualChanges(player, level, "angel_place".equals(op) ? "凌空放置" : "强制放置", changes);
            }
            case "bulldozer" -> {
                if (current.isAir()) return;
                String filterId = tag.getString("filterBlock");
                if (caps.bulldozerSameBlockOnly && filterId != null && !filterId.isEmpty()) {
                    ResourceLocation curKey = BuiltInRegistries.BLOCK.getKey(current.getBlock());
                    if (curKey == null || !curKey.toString().equals(filterId)) return;
                }
                BlockState air = Blocks.AIR.defaultBlockState();
                SculptHistory.setManualBlock(level, pos, air, flags, changes);
                applySymmetrySet(level, caps, pos, air, flags, changes);
                SculptHistory.pushManualChanges(player, level, "推土机拆除", changes);
            }
            case "break_fluid" -> {
                if (current.getFluidState().isEmpty()) return;
                SculptHistory.setManualBlock(level, pos, drained(current), flags, changes);
                for (var t : caps.computeSymmetryTargets(pos)) {
                    BlockState mirror = level.getBlockState(t.pos());
                    // Drain each corresponding block in place. Never clone the source over a neighbour.
                    if (mirror.is(current.getBlock()) && !mirror.getFluidState().isEmpty()) {
                        SculptHistory.setManualBlock(level, t.pos(), drained(mirror), flags, changes);
                    }
                }
                SculptHistory.pushManualChanges(player, level, "破坏流体", changes);
            }
            case "place_fluid" -> {
                if (current.getFluidState().isEmpty()) return;
                BlockState newState = resolveHeldOrPatternState(player, tag.getString("fallbackBlock"));
                if (newState == null) return;
                String exactState = tag.getString("exactState");
                if (exactState != null && !exactState.isEmpty()) {
                    BlockState parsed = parseBlockStateOrNull(exactState);
                    if (parsed != null) newState = parsed;
                }
                SculptHistory.setManualBlock(level, pos, newState, flags, changes);
                applySymmetrySet(level, caps, pos, newState, flags, changes);
                SculptHistory.pushManualChanges(player, level, "流体位放置", changes);
            }
            default -> {}
        }
    }

    /**
     * Quick-Build Line / Plane / Builder's Wand handler (v3.3.0):
     * - Creative/OP: supports held block OR right-side SculptPattern, full 100-step undo history!
     * - Survival: strictly places main-hand obtainable block into air/replaceable cells, deducting exact
     *   items via PlayerInventoryHelper (vanilla + PocketPages 3.1.2) and refunding any failed setBlock!
     */
    private static void handleQuickBuild(ServerPlayer player, CompoundTag tag) {
        if (!ServerEvents.placementMode(player.gameMode.getGameModeForPlayer())) {
            ServerEvents.syncPlayerState(player, "仅生存或创造模式可快捷建造", true);
            return;
        }
        if (!tag.contains("posA", Tag.TAG_LONG) || !tag.contains("posB", Tag.TAG_LONG)) return;
        ServerLevel level = player.serverLevel();
        String mode = tag.getString("mode"); // "line", "plane", "extend_wand"
        BlockPos posA = BlockPos.of(tag.getLong("posA"));
        BlockPos posB = BlockPos.of(tag.getLong("posB"));
        if (!level.isInWorldBounds(posA) || !level.isInWorldBounds(posB)) return;
        int faceOrd = tag.getInt("face");
        if ("extend_wand".equals(mode) && (!canEdit(player, posA) || !tag.contains("face", Tag.TAG_INT)
                || faceOrd < 0 || faceOrd >= net.minecraft.core.Direction.values().length)) return;
        net.minecraft.core.Direction face = (faceOrd >= 0 && faceOrd < net.minecraft.core.Direction.values().length)
                ? net.minecraft.core.Direction.values()[faceOrd] : net.minecraft.core.Direction.UP;

        List<BlockPos> rawTargets = switch (mode) {
            case "line" -> com.worldsculpt.common.QuickBuildUtil.computeLine(posA, posB, com.worldsculpt.common.QuickBuildUtil.MAX_LINE_BLOCKS);
            case "plane" -> com.worldsculpt.common.QuickBuildUtil.computePlane(posA, posB, com.worldsculpt.common.QuickBuildUtil.MAX_PLANE_BLOCKS);
            case "extend_wand" -> com.worldsculpt.common.QuickBuildUtil.computeExtendWand(level, posA, face, com.worldsculpt.common.QuickBuildUtil.MAX_EXTEND_WAND_BLOCKS);
            default -> List.of();
        };
        if (rawTargets.isEmpty()) {
            ServerEvents.syncPlayerState(player, "快捷建造：没有可放置的目标方块", true);
            return;
        }

        boolean creativeBuilder = player.isCreative() && ServerEvents.hasBuilderPermission(player);
        BuilderCapabilities caps = ServerEvents.getCaps(player);
        int flags = (creativeBuilder && caps.noUpdates) ? (Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE) : Block.UPDATE_ALL;

        if (creativeBuilder) {
            boolean usePalette = tag.getBoolean("usePalette");
            String patternStr = tag.getString("pattern");
            SculptPattern pattern = null;
            BlockState singleState = null;
            if (usePalette && patternStr != null && !patternStr.isEmpty()) {
                pattern = SculptPattern.parse(patternStr);
            } else {
                String exactStr = tag.getString("exactState");
                if (exactStr != null && !exactStr.isEmpty()) {
                    singleState = parseBlockStateOrNull(exactStr);
                }
                if (singleState == null) {
                    singleState = resolveHeldOrPatternState(player, tag.getString("fallbackBlock"));
                }
                if (singleState == null && "extend_wand".equals(mode)) {
                    singleState = level.getBlockState(posA);
                }
            }
            if (pattern == null && (singleState == null || singleState.isAir())) {
                ServerEvents.syncPlayerState(player, "请主手持有一个方块，或在快捷模式中勾选「用混色池」", true);
                return;
            }
            java.util.Random rnd = new java.util.Random();
            List<SculptHistory.BlockChange> changes = new ArrayList<>(rawTargets.size());
            for (BlockPos p : rawTargets) {
                if (!canEdit(player, p)) continue;
                BlockState prev = level.getBlockState(p);
                BlockState next = pattern != null ? pattern.sample(rnd) : singleState;
                if (next == null || next.equals(prev)) continue;
                SculptHistory.setManualBlock(level, p, next, flags, changes);
            }
            String modeName = "line".equals(mode) ? "快捷拉线" : ("plane".equals(mode) ? "快捷铺面" : "同面延展");
            if (!changes.isEmpty()) {
                SculptHistory.pushManualChanges(player, level, modeName + " (" + changes.size() + " 格)", changes);
                ServerEvents.syncPlayerState(player, modeName + "已完成（" + changes.size() + " 格，支持撤销）", false);
            } else {
                ServerEvents.syncPlayerState(player, modeName + "无方块变动", false);
            }
            return;
        }

        // Survival path: strictly place main-hand obtainable block into air/replaceable cells, consuming exact real items!
        ItemStack held = player.getMainHandItem();
        if (held.isEmpty() || !(held.getItem() instanceof BlockItem bi)) {
            ServerEvents.syncPlayerState(player, "生存快捷建造需主手持有要放置的方块", true);
            return;
        }
        Block block = bi.getBlock();
        net.minecraft.world.item.Item survItem = com.worldsculpt.common.BlockItemResolver.resolveSurvivalItem(block, level.enabledFeatures());
        if (survItem == net.minecraft.world.item.Items.AIR) {
            ServerEvents.syncPlayerState(player, "该方块不可在生存模式快捷批量放置", true);
            return;
        }
        BlockState placeState = com.worldsculpt.common.BlockItemResolver.stripWaterlogged(block.defaultBlockState());
        String exactStr = tag.getString("exactState");
        if (exactStr != null && !exactStr.isEmpty()) {
            BlockState parsed = parseBlockStateOrNull(exactStr);
            if (parsed != null && parsed.is(block)) {
                placeState = com.worldsculpt.common.BlockItemResolver.stripWaterlogged(parsed);
            }
        }
        if (!com.worldsculpt.common.QuickBuildUtil.supportedSurvivalState(placeState)) {
            ServerEvents.syncPlayerState(player, "门、床、双层半砖等特殊方块请手动放置或使用蓝图填充", true);
            return;
        }

        List<BlockPos> valid = new ArrayList<>();
        double maxDistSq = 64.0 * 64.0;
        for (BlockPos p : rawTargets) {
            if (!level.isInWorldBounds(p) || !level.isLoaded(p)
                    || !level.getWorldBorder().isWithinBounds(p) || !level.mayInteract(player, p)) continue;
            if (player.getEyePosition().distanceToSqr(p.getX() + 0.5, p.getY() + 0.5, p.getZ() + 0.5) > maxDistSq) continue;
            BlockState prev = level.getBlockState(p);
            if (!prev.isAir() && !prev.canBeReplaced()) continue;
            if (!placeState.canSurvive(level, p)) continue;
            if (!placeState.getCollisionShape(level, p).isEmpty()
                    && !level.isUnobstructed(placeState, p, net.minecraft.world.phys.shapes.CollisionContext.of(player))) {
                continue;
            }
            valid.add(p);
        }
        if (valid.isEmpty()) {
            ServerEvents.syncPlayerState(player, "生存快捷建造：目标范围内没有合法空位", true);
            return;
        }

        var ledger = ProjectionLoanStorage.get(level.getServer());
        var id = player.getUUID();
        var tx = ledger.beginTransaction(id, null, "QUICK_BUILD",
                com.worldsculpt.common.BlockItemResolver.canonicalKey(block), valid.size());
        if (tx == null) {
            ServerEvents.syncPlayerState(player, "有待对账的库存操作，已暂停速建", true);
            return;
        }
        int placed = 0;
        try {
            PlayerInventoryHelper.ConsumeResult res = PlayerInventoryHelper.consumeForLoan(player, survItem, valid.size(), false);
            if (res.status() != PlayerInventoryHelper.Status.OK) {
                if (res.status() == PlayerInventoryHelper.Status.UNCERTAIN)
                    ledger.markTransactionUncertain(id, tx.txId(), res.message());
                else ledger.abortIncompleteTransaction(id, tx.txId());
                ServerEvents.syncPlayerState(player, "库存扣料暂停: " + res.message(), true);
                return;
            }
            int budget = res.consumed();
            if (budget < 0 || budget > valid.size()) throw new IllegalStateException("速建扣料数量异常");
            if (budget == 0) {
                ledger.abortIncompleteTransaction(id, tx.txId());
                ServerEvents.syncPlayerState(player, "背包与分页背包中「" + survItem.getDescription().getString() + "」可用数量不足", true);
                return;
            }

            int failed = 0;
            for (int i = 0; i < budget && i < valid.size(); i++) {
                BlockPos p = valid.get(i);
                if (SurvivalProjectionFill.placeSingle(player, level, p, placeState, null)) {
                    placed++;
                } else {
                    failed++;
                }
            }
            if (failed > 0) {
                int rem = failed;
                while (rem > 0) {
                    int give = Math.min(rem, survItem.getMaxStackSize());
                    player.getInventory().placeItemBackInInventory(new ItemStack(survItem, give));
                    rem -= give;
                }
            }
            ledger.completeTransaction(id, tx.txId(), null);
        } catch (RuntimeException failure) {
            ledger.markTransactionUncertain(id, tx.txId(), failure.toString());
            com.worldsculpt.WorldSculptMod.LOGGER.error("Quick build settlement {}", tx.txId(), failure);
            ServerEvents.syncPlayerState(player, "速建结算异常，已暂停扣料，等待对账", true);
            return;
        }
        String modeName = "line".equals(mode) ? "生存拉线" : ("plane".equals(mode) ? "生存铺面" : "生存延展");
        ServerEvents.syncPlayerState(player, modeName + "已放置 " + placed + " 格"
                + (placed < valid.size() ? ("（材料不足或放置受阻，剩余 " + (valid.size() - placed) + " 格未铺）") : ""), false);
    }

    static BlockState drained(BlockState state) {
        if (state.hasProperty(BlockStateProperties.WATERLOGGED)) {
            return state.setValue(BlockStateProperties.WATERLOGGED, false);
        }
        if (state.getBlock() instanceof net.minecraft.world.level.block.LiquidBlock) return Blocks.AIR.defaultBlockState();
        return state.hasBlockEntity() || state.getFluidState().isEmpty() ? state : Blocks.AIR.defaultBlockState();
    }

    private static void applySymmetrySet(ServerLevel level, BuilderCapabilities caps, BlockPos originPos,
                                         BlockState state, int flags, List<SculptHistory.BlockChange> changes) {
        if (!caps.symmetryEnabled) return;
        for (BuilderCapabilities.SymmetryTarget t : caps.computeSymmetryTargets(originPos)) {
            if (!level.isInWorldBounds(t.pos())) continue;
            BlockState sym = state.isAir() ? state : TransformUtil.transformBlockState(state, t.rotYSteps(), t.flipX(), t.flipZ(), t.flipY());
            SculptHistory.setManualBlock(level, t.pos(), sym, flags, changes);
        }
    }

    private static BlockState resolveHeldOrPatternState(ServerPlayer player, String fallbackId) {
        ItemStack held = player.getMainHandItem();
        if (!held.isEmpty() && held.getItem() instanceof BlockItem bi) {
            return bi.getBlock().defaultBlockState();
        }
        return parseBlockStateOrNull(fallbackId);
    }

    private static BlockState parseBlockStateOrNull(String blockId) {
        if (blockId == null || blockId.isEmpty()) return null;
        try {
            return BlockStateParser.parseForBlock(BuiltInRegistries.BLOCK.asLookup(), blockId, false).blockState();
        } catch (Throwable ignored) {
            ResourceLocation rl = ResourceLocation.tryParse(blockId);
            if (rl != null) {
                Block b = ForgeRegistries.BLOCKS.getValue(rl);
                if (b != null) return b.defaultBlockState();
            }
        }
        return null;
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static BlockState copyMatchingProperties(BlockState source, BlockState target) {
        BlockState out = target;
        for (Property prop : source.getProperties()) {
            if (out.hasProperty(prop)) {
                Comparable val = source.getValue(prop);
                if (prop.getPossibleValues().contains(val)) {
                    out = out.setValue(prop, val);
                }
            }
        }
        return out;
    }

    // ==================== DISPLAY ENTITY STUDIO v1.3.0 ====================

    private static List<Display> resolveTargetDisplays(ServerLevel level, CompoundTag tag) {
        Set<Integer> ids = new LinkedHashSet<>();
        if (tag.contains("entityIds")) {
            for (int id : tag.getIntArray("entityIds")) ids.add(id);
        } else if (tag.contains("entityId")) {
            ids.add(tag.getInt("entityId"));
        }
        List<Display> out = new ArrayList<>(ids.size());
        for (int id : ids) {
            Entity e = level.getEntity(id);
            if (e instanceof Display d && !d.isRemoved()) {
                out.add(d);
            }
        }
        if (!"attribute".equals(tag.getString("sub"))) {
            Set<UUID> groups=new LinkedHashSet<>();
            for (var d:out) if (d.getPersistentData().hasUUID("ws_group"))
                groups.add(d.getPersistentData().getUUID("ws_group"));
            for (UUID group:groups) for (int id:com.worldsculpt.common.DisplayIndex.of(level).members(group)) {
                if (ids.add(id) && level.getEntity(id) instanceof Display d && !d.isRemoved()) out.add(d);
            }
        }
        return out;
    }

    public static void handleDisplayEntityOp(ServerPlayer player, CompoundTag tag) {
        if ("use".equals(tag.getString("op"))) { DisplayStudio.use(player,tag.getInt("entityId")); return; }
        if (!ServerEvents.hasBuilderPermission(player)) {
            ServerEvents.syncPlayerState(player, "操作展示实体需要创造模式或 OP 权限", true);
            return;
        }
        ServerLevel level = player.serverLevel();
        String op = tag.getString("op");

        try {
            switch (op) {
                case "spawn_block" -> {
                    String blockId = tag.getString("block");
                    BlockState bs = parseBlockStateOrNull(blockId);
                    if (bs == null) bs = resolveHeldOrPatternState(player, blockId);
                    if (bs == null) bs = Blocks.STONE_BRICKS.defaultBlockState();
                    DisplayStudio.spawn(player,DisplayStudio.connected(bs),computeSpawnPos(player,tag));
                }
                case "absorb" -> {
                    var hit=player.pick(72,1,false);
                    if (hit instanceof net.minecraft.world.phys.BlockHitResult block
                            && hit.getType()==net.minecraft.world.phys.HitResult.Type.BLOCK) {
                        var pos=block.getBlockPos();
                        DisplayStudio.spawn(player,level.getBlockState(pos),Vec3.atLowerCornerOf(pos.relative(block.getDirection())));
                    }
                }
                case "spawn_item" -> {
                    ItemStack held = player.getMainHandItem();
                    if (tag.contains("itemId")) {
                        var key = net.minecraft.resources.ResourceLocation.tryParse(tag.getString("itemId"));
                        held = key == null ? ItemStack.EMPTY : net.minecraft.core.registries.BuiltInRegistries.ITEM.get(key).getDefaultInstance();
                    }
                    if (held.isEmpty() || !held.isItemEnabled(level.enabledFeatures())) {
                        ServerEvents.syncPlayerState(player,"请先手持物品，或从物品列表选择",true);
                        return;
                    }
                    if (held.getItem() instanceof BlockItem blockItem && !tag.getBoolean("asItem")) {
                        DisplayStudio.spawn(player,DisplayStudio.fromItem(blockItem,held),computeSpawnPos(player,tag));
                        return;
                    }
                    ItemStack toShow = held.copyWithCount(1);
                    Display.ItemDisplay entity = new Display.ItemDisplay(EntityType.ITEM_DISPLAY, level);
                    Vec3 pos = computeSpawnPos(player, tag);
                    entity.setPos(pos.x, pos.y, pos.z);
                    CompoundTag nbt = new CompoundTag();
                    entity.saveWithoutId(nbt);
                    nbt.put("item", toShow.save(new CompoundTag()));
                    nbt.putString("item_display", "fixed");
                    nbt.put("transformation", buildTransformTag(0, 0, 0, 1f, 1f, 1f, 0, 0, 0));
                    nbt.putInt("interpolation_duration", 2);
                    entity.load(nbt);
                    DisplayStudio.sampleItem(entity.getPersistentData(),toShow,tag);
                    level.addFreshEntity(entity);

                    List<SculptHistory.EntityChange> ec = List.of(
                            new SculptHistory.EntityChange(entity.getUUID(), null, DisplayCollisionUtil.captureFullNbt(entity)));
                    SculptHistory.pushEntityChanges(player, level, "创建物品展示实体", List.of(), ec);
                    SculptNetwork.sendToPlayer(player, S2CDisplayStatePacket.selectIds(new int[]{entity.getId()}));
                    int n = entity.getPersistentData().getList("ws_item_boxes",9).size();
                    String shape = n>1 ? "轮廓 "+n+" 段" : n==1 ? "模型包围盒" :
                            toShow.getItem() instanceof net.minecraft.world.item.SwordItem ? "近似剑形" :
                            toShow.getItem() instanceof net.minecraft.world.item.BlockItem ? "方块形状" : "通用碰撞框";
                    ServerEvents.syncPlayerState(player, "已选中 "+toShow.getHoverName().getString()+" · "+shape+" · 点开碰撞启用", false);
                }
                case "spawn_text" -> {
                    String text = tag.getString("text");
                    if (text.isEmpty()) text = "塑界工坊";
                    Display.TextDisplay entity = new Display.TextDisplay(EntityType.TEXT_DISPLAY, level);
                    Vec3 pos = computeSpawnPos(player, tag);
                    entity.setPos(pos.x, pos.y, pos.z);
                    CompoundTag nbt = new CompoundTag();
                    entity.saveWithoutId(nbt);
                    applyTextStylingToNbt(nbt, text, tag);
                    nbt.putString("billboard", tag.getBoolean("billboard") ? "center" : "fixed");
                    nbt.put("transformation", buildTransformTag(0, 0, 0, 1f, 1f, 1f, 0, 0, 0));
                    nbt.putInt("interpolation_duration", 2);
                    entity.load(nbt);
                    level.addFreshEntity(entity);

                    List<SculptHistory.EntityChange> ec = List.of(
                            new SculptHistory.EntityChange(entity.getUUID(), null, DisplayCollisionUtil.captureFullNbt(entity)));
                    SculptHistory.pushEntityChanges(player, level, "创建文字展示实体", List.of(), ec);
                    SculptNetwork.sendToPlayer(player, S2CDisplayStatePacket.selectIds(new int[]{entity.getId()}));
                    ServerEvents.syncPlayerState(player, "已创建并自动选中彩色文字展示实体", false);
                }
                case "select_in_region" -> {
                    SculptRegion reg = ServerSculptEngine.getSession(player).region;
                    if (!reg.isDefined() || reg.getMin() == null || reg.getMax() == null) {
                        ServerEvents.syncPlayerState(player, "请先框选一块方块选区，再一键全选其中的展示实体", true);
                        return;
                    }
                    BlockPos min = reg.getMin(), max = reg.getMax();
                    AABB box = new AABB(min.getX() - 0.5, min.getY() - 0.5, min.getZ() - 0.5,
                            max.getX() + 1.5, max.getY() + 1.5, max.getZ() + 1.5);
                    List<Integer> found = new ArrayList<>();
                    for (Entity e : level.getEntities((Entity) null, box, ent -> ent instanceof Display && !ent.isRemoved())) {
                        if (reg.contains(BlockPos.containing(e.position())) || reg.getShape() == SculptRegion.SHAPE_CUBOID) {
                            found.add(e.getId());
                            if (found.size() >= 256) break;
                        }
                    }
                    int[] arr = found.stream().mapToInt(Integer::intValue).toArray();
                    SculptNetwork.sendToPlayer(player, S2CDisplayStatePacket.selectIds(arr));
                    ServerEvents.syncPlayerState(player,
                            arr.length > 0 ? ("已全选选区内 " + arr.length + " 个展示实体") : "当前选区内没有展示实体",
                            arr.length == 0);
                }
                case "copy", "cut" -> {
                    boolean isCut = "cut".equals(op);
                    List<Display> list = resolveTargetDisplays(level, tag);
                    if (list.isEmpty()) {
                        ServerEvents.syncPlayerState(player, "请先选中至少 1 个展示实体", true);
                        return;
                    }
                    double sumX = 0, sumY = 0, sumZ = 0;
                    for (Display d : list) {
                        sumX += d.getX(); sumY += d.getY(); sumZ += d.getZ();
                    }
                    double cx = sumX / list.size();
                    double cy = sumY / list.size();
                    double cz = sumZ / list.size();

                    DisplayClipboard cb = new DisplayClipboard();
                    cb.isCut = isCut;
                    List<S2CDisplayStatePacket.PreviewBox> previewBoxes = new ArrayList<>(list.size());

                    for (Display d : list) {
                        float[] sc = readScale(d);
                        int kind = (d instanceof Display.BlockDisplay) ? 0 : (d instanceof Display.ItemDisplay ? 1 : 2);
                        double rx = d.getX() - cx, ry = d.getY() - cy, rz = d.getZ() - cz;
                        cb.entries.add(new CopiedDisplay(d.getUUID(), rx, ry, rz, sc[0], sc[1], sc[2], kind,
                                DisplayCollisionUtil.captureFullNbt(d)));
                        previewBoxes.add(new S2CDisplayStatePacket.PreviewBox(
                                (float) rx, (float) ry, (float) rz, sc[0], sc[1], sc[2], kind));
                    }
                    DISPLAY_CLIPBOARDS.put(player.getUUID(), cb);
                    SculptNetwork.sendToPlayer(player, S2CDisplayStatePacket.clipboardPreview(isCut, previewBoxes));
                    ServerEvents.syncPlayerState(player,
                            (isCut ? "已进入实体剪切移动预览（" : "已复制 ") + list.size() + " 个展示实体（右键/Ctrl+V 落位）", false);
                }
                case "paste" -> {
                    DisplayClipboard cb = DISPLAY_CLIPBOARDS.get(player.getUUID());
                    if (cb == null || cb.entries.isEmpty()) {
                        ServerEvents.syncPlayerState(player, "展示实体剪贴板为空，请先选中实体并 Ctrl+C / Ctrl+X", true);
                        return;
                    }
                    double tx = tag.getDouble("x");
                    double ty = tag.getDouble("y");
                    double tz = tag.getDouble("z");
                    float rotYDeg = tag.getFloat("rotYDeg");
                    float factor = tag.contains("pasteScale") ? tag.getFloat("pasteScale") : 1;
                    if (!Float.isFinite(factor) || factor < .1f || factor > 16) return;
                    boolean flipX = tag.getBoolean("flipX");
                    boolean flipZ = tag.getBoolean("flipZ");
                    boolean doCut = tag.getBoolean("isCut") && cb.isCut;

                    double rad = Math.toRadians(rotYDeg);
                    double cos = Math.cos(rad), sin = Math.sin(rad);

                    List<SculptHistory.BlockChange> blockChanges = new ArrayList<>();
                    List<SculptHistory.EntityChange> entityChanges = new ArrayList<>();
                    List<Integer> resultingIds = new ArrayList<>();

                    Map<UUID,UUID> copiedGroups=new java.util.HashMap<>();
                    for (CopiedDisplay cd : cb.entries) {
                        double rx = cd.relX()*factor;
                        double rz = cd.relZ()*factor;
                        if (flipX) rx = -rx;
                        if (flipZ) rz = -rz;
                        double nx = rx * cos - rz * sin;
                        double nz = rx * sin + rz * cos;
                        double wx = tx + nx;
                        double wy = ty + cd.relY()*factor;
                        double wz = tz + nz;

                        if (doCut) {
                            Entity existing = level.getEntity(cd.sourceUuid());
                            if (existing instanceof Display disp && !disp.isRemoved()) {
                                CompoundTag oldNbt = DisplayCollisionUtil.captureFullNbt(disp);
                                DisplayCollisionUtil.clearBarriers(level, disp, blockChanges);
                                disp.teleportTo(wx, wy, wz);
                                if (flipX) DisplayMirror.apply(disp,DisplayMirror.center(disp),true);
                                if (flipZ) DisplayMirror.apply(disp,DisplayMirror.center(disp),false);
                                if (Math.abs(rotYDeg) > 0.01f || factor != 1) {
                                    float[] size = readScale(disp);
                                    modifyDisplayTransform(disp, size[0]*(factor-1), size[1]*(factor-1), size[2]*(factor-1), 0, -rotYDeg, 0);
                                }
                                DisplayCollisionUtil.syncBarriers(level, disp, blockChanges);
                                entityChanges.add(new SculptHistory.EntityChange(disp.getUUID(), oldNbt, DisplayCollisionUtil.captureFullNbt(disp)));
                                resultingIds.add(disp.getId());
                            }
                        } else {
                            CompoundTag cloneNbt = cd.fullNbt().copy();
                            cloneNbt.remove("UUID");
                            DisplayStudio.remapIds(cloneNbt,copiedGroups);
                            if (cloneNbt.contains("ForgeData", 10)) {
                                cloneNbt.getCompound("ForgeData").remove(DisplayCollisionUtil.TAG_BARRIER_POSITIONS);
                            }
                            ListTag posList = new ListTag();
                            posList.add(DoubleTag.valueOf(wx));
                            posList.add(DoubleTag.valueOf(wy));
                            posList.add(DoubleTag.valueOf(wz));
                            cloneNbt.put("Pos", posList);

                            Entity created = EntityType.loadEntityRecursive(cloneNbt, level, e -> e);
                            if (created instanceof Display disp) {
                                disp.setPos(wx, wy, wz);
                                if (flipX) DisplayMirror.apply(disp,DisplayMirror.center(disp),true);
                                if (flipZ) DisplayMirror.apply(disp,DisplayMirror.center(disp),false);
                                if (Math.abs(rotYDeg) > 0.01f || factor != 1) {
                                    float[] size = readScale(disp);
                                    modifyDisplayTransform(disp, size[0]*(factor-1), size[1]*(factor-1), size[2]*(factor-1), 0, -rotYDeg, 0);
                                }
                                level.addFreshEntity(disp);
                                DisplayCollisionUtil.syncBarriers(level, disp, blockChanges);
                                entityChanges.add(new SculptHistory.EntityChange(disp.getUUID(), null, DisplayCollisionUtil.captureFullNbt(disp)));
                                resultingIds.add(disp.getId());
                            }
                        }
                    }

                    if (doCut) cb.isCut = false;
                    String label = (doCut ? "移动 " : "粘贴 ") + resultingIds.size() + " 个展示实体";
                    SculptHistory.pushEntityChanges(player, level, label, blockChanges, entityChanges);
                    if (!resultingIds.isEmpty()) {
                        SculptNetwork.sendToPlayer(player, S2CDisplayStatePacket.selectIds(
                                resultingIds.stream().mapToInt(Integer::intValue).toArray()));
                    }
                    ServerEvents.syncPlayerState(player, "已" + label + "（支持撤销）", false);
                }
                case "modify" -> handleBatchModify(player, level, tag);
                default -> {}
            }
        } catch (Throwable t) {
            WorldSculptMod.LOGGER.error("Display entity op error", t);
            ServerEvents.syncPlayerState(player, "展示实体操作失败: " + t.getMessage(), true);
        }
    }

    private static void handleBatchModify(ServerPlayer player, ServerLevel level, CompoundTag tag) {
        List<Display> displays = resolveTargetDisplays(level, tag);
        if (displays.isEmpty()) {
            ServerEvents.syncPlayerState(player, "未找到选中的展示实体（请用实体选中快捷键点击）", true);
            return;
        }
        String sub = tag.getString("sub");
        List<SculptHistory.BlockChange> blockChanges = new ArrayList<>();
        List<SculptHistory.EntityChange> entityChanges = new ArrayList<>();
        int count = displays.size();

        switch (sub) {
            case "group","ungroup","use_toggle","boxes" -> DisplayStudio.edit(player,displays,tag,sub);
            case "attribute" -> {
                var d=displays.get(0);
                var next=parseBlockStateOrNull(tag.getString("block"));
                if (!(d instanceof Display.BlockDisplay) || next==null || !DisplayStudio.read(d).is(next.getBlock())) return;
                // Older protocol-7 clients omit the optional edit precondition.
                if (tag.hasUUID("expectedDisplay") && (!d.getUUID().equals(tag.getUUID("expectedDisplay"))
                        || !BlockStateParser.serialize(DisplayStudio.read(d)).equals(tag.getString("expectedBlock")))) {
                    ServerEvents.syncPlayerState(player, "展示实体已变化，请重新打开属性编辑器", true);
                    return;
                }
                DisplayStudio.attribute(player,d,next,tag.getBoolean("doubleDoor"));
            }
            case "move" -> {
                double dx = tag.getDouble("dx");
                double dy = tag.getDouble("dy");
                double dz = tag.getDouble("dz");
                for (Display disp : displays) {
                    CompoundTag oldNbt = DisplayCollisionUtil.captureFullNbt(disp);
                    disp.teleportTo(disp.getX() + dx, disp.getY() + dy, disp.getZ() + dz);
                    DisplayCollisionUtil.syncBarriers(level, disp, blockChanges);
                    entityChanges.add(new SculptHistory.EntityChange(disp.getUUID(), oldNbt, DisplayCollisionUtil.captureFullNbt(disp)));
                }
                SculptHistory.pushEntityChanges(player, level, "移动 " + count + " 个展示实体", blockChanges, entityChanges);
                String toast = tag.getString("toast");
                if (!toast.isEmpty()) ServerEvents.syncPlayerState(player, toast, false);
            }
            case "snap" -> {
                for (Display disp : displays) {
                    CompoundTag oldNbt = DisplayCollisionUtil.captureFullNbt(disp);
                    double sx = Math.round(disp.getX() * 4.0) / 4.0;
                    double sy = Math.round(disp.getY() * 4.0) / 4.0;
                    double sz = Math.round(disp.getZ() * 4.0) / 4.0;
                    disp.teleportTo(sx, sy, sz);
                    DisplayCollisionUtil.syncBarriers(level, disp, blockChanges);
                    entityChanges.add(new SculptHistory.EntityChange(disp.getUUID(), oldNbt, DisplayCollisionUtil.captureFullNbt(disp)));
                }
                SculptHistory.pushEntityChanges(player, level, "对齐格网 (" + count + " 实体)", blockChanges, entityChanges);
                ServerEvents.syncPlayerState(player, "已将 " + count + " 个展示实体对齐到 0.25 格网", false);
            }
            case "delete" -> {
                for (Display disp : displays) {
                    CompoundTag oldNbt = DisplayCollisionUtil.captureFullNbt(disp);
                    DisplayCollisionUtil.clearBarriers(level, disp, blockChanges);
                    entityChanges.add(new SculptHistory.EntityChange(disp.getUUID(), oldNbt, null));
                    DisplayCollisionUtil.forget(disp);
                    disp.discard();
                }
                SculptHistory.pushEntityChanges(player, level, "删除 " + count + " 个展示实体", blockChanges, entityChanges);
                SculptNetwork.sendToPlayer(player, S2CDisplayStatePacket.selectIds(new int[0]));
                ServerEvents.syncPlayerState(player, "已删除 " + count + " 个展示实体（支持撤销）", false);
            }
            case "duplicate" -> {
                Map<UUID,UUID> copiedGroups=new java.util.HashMap<>();
                List<Integer> newIds = new ArrayList<>();
                for (Display disp : displays) {
                    CompoundTag copyNbt = DisplayCollisionUtil.captureFullNbt(disp);
                    copyNbt.remove("UUID");
                    DisplayStudio.remapIds(copyNbt,copiedGroups);
                    if (copyNbt.contains("ForgeData", 10)) {
                        copyNbt.getCompound("ForgeData").remove(DisplayCollisionUtil.TAG_BARRIER_POSITIONS);
                    }
                    Entity clone = EntityType.loadEntityRecursive(copyNbt, level, e -> e);
                    if (clone instanceof Display clonedDisp) {
                        clonedDisp.setPos(disp.getX() + 1.0, disp.getY(), disp.getZ());
                        level.addFreshEntity(clonedDisp);
                        DisplayCollisionUtil.syncBarriers(level, clonedDisp, blockChanges);
                        entityChanges.add(new SculptHistory.EntityChange(clonedDisp.getUUID(), null, DisplayCollisionUtil.captureFullNbt(clonedDisp)));
                        newIds.add(clonedDisp.getId());
                    }
                }
                SculptHistory.pushEntityChanges(player, level, "复制 " + newIds.size() + " 个展示实体", blockChanges, entityChanges);
                if (!newIds.isEmpty()) {
                    SculptNetwork.sendToPlayer(player, S2CDisplayStatePacket.selectIds(
                            newIds.stream().mapToInt(Integer::intValue).toArray()));
                }
                ServerEvents.syncPlayerState(player, "已原地复制 " + newIds.size() + " 个展示实体（+1X 并自动选中）", false);
            }
            case "scale" -> {
                float dsx = tag.getFloat("dsx");
                float dsy = tag.getFloat("dsy");
                float dsz = tag.getFloat("dsz");
                var pivot=DisplayStudio.pivot(displays,tag);
                var primary=readScale(displays.get(0));
                double fx=scaleRatio(primary[0],dsx),fy=scaleRatio(primary[1],dsy),fz=scaleRatio(primary[2],dsz);
                for (Display disp : displays) {
                    CompoundTag oldNbt = DisplayCollisionUtil.captureFullNbt(disp);
                    if (count>1 && tag.getBoolean("orbit")) {
                        var loc=disp.position().subtract(pivot).multiply(fx,fy,fz).add(pivot);
                        disp.teleportTo(loc.x,loc.y,loc.z);
                        float[] base=readScale(disp);
                        modifyDisplayTransform(disp,(float)((fx-1)*base[0]),(float)((fy-1)*base[1]),(float)((fz-1)*base[2]),0,0,0);
                    } else modifyDisplayTransform(disp, dsx, dsy, dsz, 0, 0, 0);
                    DisplayCollisionUtil.syncBarriers(level, disp, blockChanges);
                    entityChanges.add(new SculptHistory.EntityChange(disp.getUUID(), oldNbt, DisplayCollisionUtil.captureFullNbt(disp)));
                }
                SculptHistory.pushEntityChanges(player, level, "缩放 " + count + " 个展示实体", blockChanges, entityChanges);
            }
            case "rotate" -> {
                float rx = tag.getFloat("rx");
                float ry = tag.getFloat("ry");
                float rz = tag.getFloat("rz");
                boolean orbit = tag.getBoolean("orbit") && displays.size() > 1;
                var pivot=DisplayStudio.pivot(displays,tag);
                double cx=pivot.x,cy=pivot.y,cz=pivot.z;
                Quaternionf orbitQ = orbit ? new Quaternionf().rotateXYZ(
                        (float) Math.toRadians(rx), (float) Math.toRadians(ry), (float) Math.toRadians(rz)) : null;

                for (Display disp : displays) {
                    CompoundTag oldNbt = DisplayCollisionUtil.captureFullNbt(disp);
                    if (orbitQ != null) {
                        Vector3f rel = new Vector3f((float) (disp.getX() - cx), (float) (disp.getY() - cy), (float) (disp.getZ() - cz));
                        orbitQ.transform(rel);
                        disp.teleportTo(cx + rel.x, cy + rel.y, cz + rel.z);
                    }
                    modifyDisplayTransform(disp, 0, 0, 0, rx, ry, rz);
                    DisplayCollisionUtil.syncBarriers(level, disp, blockChanges);
                    entityChanges.add(new SculptHistory.EntityChange(disp.getUUID(), oldNbt, DisplayCollisionUtil.captureFullNbt(disp)));
                }
                SculptHistory.pushEntityChanges(player, level, "旋转 " + count + " 个展示实体", blockChanges, entityChanges);
            }
            case "mirror_x", "mirror_z" -> {
                Vec3 pivot=DisplayStudio.pivot(displays,tag);
                if (tag.getInt("pivot")==0) {
                    Vec3 sum=Vec3.ZERO;
                    for (var d:displays) sum=sum.add(DisplayMirror.center(d));
                    pivot=sum.scale(1.0/count);
                } else if (tag.getInt("pivot")==1) pivot=DisplayMirror.center(displays.get(0));
                for (var d:displays) {
                    var old=DisplayCollisionUtil.captureFullNbt(d);
                    DisplayMirror.apply(d,pivot,sub.equals("mirror_x"));
                    DisplayCollisionUtil.syncBarriers(level,d,blockChanges);
                    entityChanges.add(new SculptHistory.EntityChange(d.getUUID(),old,DisplayCollisionUtil.captureFullNbt(d)));
                }
                SculptHistory.pushEntityChanges(player,level,"镜像展示实体",blockChanges,entityChanges);
            }
            case "reset_transform" -> {
                for (Display disp : displays) {
                    CompoundTag oldNbt = DisplayCollisionUtil.captureFullNbt(disp);
                    CompoundTag nbt = new CompoundTag();
                    disp.saveWithoutId(nbt);
                    nbt.put("transformation", buildTransformTag(0, 0, 0, 1f, 1f, 1f, 0, 0, 0));
                    disp.load(nbt);
                    DisplayCollisionUtil.syncBarriers(level, disp, blockChanges);
                    entityChanges.add(new SculptHistory.EntityChange(disp.getUUID(), oldNbt, DisplayCollisionUtil.captureFullNbt(disp)));
                }
                SculptHistory.pushEntityChanges(player, level, "重置变换 (" + count + " 实体)", blockChanges, entityChanges);
                ServerEvents.syncPlayerState(player, "已重置 " + count + " 个展示实体的缩放与旋转", false);
            }
            case "apply_transform" -> {
                float sx = Math.max(0.05f, Math.min(32f, tag.contains("sx") ? tag.getFloat("sx") : 1f));
                float sy = Math.max(0.05f, Math.min(32f, tag.contains("sy") ? tag.getFloat("sy") : 1f));
                float sz = Math.max(0.05f, Math.min(32f, tag.contains("sz") ? tag.getFloat("sz") : 1f));
                float lrx = tag.getFloat("lrx"), lry = tag.getFloat("lry"), lrz = tag.getFloat("lrz"),
                        lrw = tag.contains("lrw") ? tag.getFloat("lrw") : 1f;
                float rrx = tag.getFloat("rrx"), rry = tag.getFloat("rry"), rrz = tag.getFloat("rrz"),
                        rrw = tag.contains("rrw") ? tag.getFloat("rrw") : 1f;
                for (Display disp : displays) {
                    CompoundTag oldNbt = DisplayCollisionUtil.captureFullNbt(disp);
                    CompoundTag nbt = new CompoundTag();
                    disp.saveWithoutId(nbt);
                    CompoundTag tr = nbt.getCompound("transformation").copy();
                    if (!tr.contains("translation", 9)) {
                        net.minecraft.nbt.ListTag tl = new net.minecraft.nbt.ListTag();
                        tl.add(net.minecraft.nbt.FloatTag.valueOf(0f));
                        tl.add(net.minecraft.nbt.FloatTag.valueOf(0f));
                        tl.add(net.minecraft.nbt.FloatTag.valueOf(0f));
                        tr.put("translation", tl);
                    }
                    net.minecraft.nbt.ListTag sl = new net.minecraft.nbt.ListTag();
                    sl.add(net.minecraft.nbt.FloatTag.valueOf(sx));
                    sl.add(net.minecraft.nbt.FloatTag.valueOf(sy));
                    sl.add(net.minecraft.nbt.FloatTag.valueOf(sz));
                    tr.put("scale", sl);

                    net.minecraft.nbt.ListTag lrl = new net.minecraft.nbt.ListTag();
                    lrl.add(net.minecraft.nbt.FloatTag.valueOf(lrx));
                    lrl.add(net.minecraft.nbt.FloatTag.valueOf(lry));
                    lrl.add(net.minecraft.nbt.FloatTag.valueOf(lrz));
                    lrl.add(net.minecraft.nbt.FloatTag.valueOf(lrw));
                    tr.put("left_rotation", lrl);

                    net.minecraft.nbt.ListTag rrl = new net.minecraft.nbt.ListTag();
                    rrl.add(net.minecraft.nbt.FloatTag.valueOf(rrx));
                    rrl.add(net.minecraft.nbt.FloatTag.valueOf(rry));
                    rrl.add(net.minecraft.nbt.FloatTag.valueOf(rrz));
                    rrl.add(net.minecraft.nbt.FloatTag.valueOf(rrw));
                    tr.put("right_rotation", rrl);

                    nbt.put("transformation", tr);
                    disp.load(nbt);
                    DisplayCollisionUtil.syncBarriers(level, disp, blockChanges);
                    entityChanges.add(new SculptHistory.EntityChange(disp.getUUID(), oldNbt, DisplayCollisionUtil.captureFullNbt(disp)));
                }
                SculptHistory.pushEntityChanges(player, level, "套用变换 (" + count + " 实体)", blockChanges, entityChanges);
                ServerEvents.syncPlayerState(player, "已将复制的缩放与旋转套用到 " + count + " 个展示实体", false);
            }
            case "toggle_bright" -> {
                CompoundTag firstNbt = new CompoundTag();
                displays.get(0).saveWithoutId(firstNbt);
                boolean enableBright = !firstNbt.contains("brightness", 10);
                for (Display disp : displays) {
                    CompoundTag oldNbt = DisplayCollisionUtil.captureFullNbt(disp);
                    CompoundTag nbt = new CompoundTag();
                    disp.saveWithoutId(nbt);
                    if (enableBright) {
                        CompoundTag br = new CompoundTag();
                        br.putInt("block", 15);
                        br.putInt("sky", 15);
                        nbt.put("brightness", br);
                    } else {
                        nbt.remove("brightness");
                    }
                    disp.load(nbt);
                    entityChanges.add(new SculptHistory.EntityChange(disp.getUUID(), oldNbt, DisplayCollisionUtil.captureFullNbt(disp)));
                }
                SculptHistory.pushEntityChanges(player, level, (enableBright ? "开启常亮 (" : "恢复环境光 (") + count + " 实体)", blockChanges, entityChanges);
                ServerEvents.syncPlayerState(player, enableBright ? "已开启展示实体常亮防发黑（亮度 15）" : "已恢复展示实体环境光照", false);
            }
            case "toggle_shadow" -> {
                CompoundTag firstNbt = new CompoundTag();
                displays.get(0).saveWithoutId(firstNbt);
                float curRad = firstNbt.contains("shadow_radius") ? firstNbt.getFloat("shadow_radius") : 0f;
                boolean hideShadow = curRad > 0.01f;
                float nextRad = hideShadow ? 0.0f : 0.6f;
                for (Display disp : displays) {
                    CompoundTag oldNbt = DisplayCollisionUtil.captureFullNbt(disp);
                    CompoundTag nbt = new CompoundTag();
                    disp.saveWithoutId(nbt);
                    nbt.putFloat("shadow_radius", nextRad);
                    nbt.putFloat("shadow_strength", hideShadow ? 0.0f : 1.0f);
                    disp.load(nbt);
                    entityChanges.add(new SculptHistory.EntityChange(disp.getUUID(), oldNbt, DisplayCollisionUtil.captureFullNbt(disp)));
                }
                SculptHistory.pushEntityChanges(player, level, (hideShadow ? "关闭阴影 (" : "开启阴影 (") + count + " 实体)", blockChanges, entityChanges);
                ServerEvents.syncPlayerState(player, hideShadow ? "已关闭展示实体地面黑影" : "已恢复展示实体地面阴影", false);
            }
            case "align" -> {
                if (count < 2) {
                    ServerEvents.syncPlayerState(player, "请先选中至少 2 个展示实体再执行对齐", true);
                    return;
                }
                int axis = tag.getInt("axis"); // 0=X, 1=Y, 2=Z
                Display anchor = displays.get(0);
                double tx = anchor.getX(), ty = anchor.getY(), tz = anchor.getZ();
                for (int i = 1; i < displays.size(); i++) {
                    Display disp = displays.get(i);
                    CompoundTag oldNbt = DisplayCollisionUtil.captureFullNbt(disp);
                    double nx = axis == 0 ? tx : disp.getX();
                    double ny = axis == 1 ? ty : disp.getY();
                    double nz = axis == 2 ? tz : disp.getZ();
                    disp.teleportTo(nx, ny, nz);
                    DisplayCollisionUtil.syncBarriers(level, disp, blockChanges);
                    entityChanges.add(new SculptHistory.EntityChange(disp.getUUID(), oldNbt, DisplayCollisionUtil.captureFullNbt(disp)));
                }
                String axName = axis == 0 ? "X" : (axis == 1 ? "Y" : "Z");
                SculptHistory.pushEntityChanges(player, level, "对齐" + axName + "轴 (" + count + " 实体)", blockChanges, entityChanges);
                ServerEvents.syncPlayerState(player, "已将 " + count + " 个展示实体按主实体 " + axName + " 轴对齐", false);
            }
            case "distribute" -> {
                if (count < 3) {
                    ServerEvents.syncPlayerState(player, "等距分布需要至少选中 3 个展示实体", true);
                    return;
                }
                double minX = Double.MAX_VALUE, maxX = -Double.MAX_VALUE;
                double minY = Double.MAX_VALUE, maxY = -Double.MAX_VALUE;
                double minZ = Double.MAX_VALUE, maxZ = -Double.MAX_VALUE;
                for (Display d : displays) {
                    minX = Math.min(minX, d.getX()); maxX = Math.max(maxX, d.getX());
                    minY = Math.min(minY, d.getY()); maxY = Math.max(maxY, d.getY());
                    minZ = Math.min(minZ, d.getZ()); maxZ = Math.max(maxZ, d.getZ());
                }
                double sx = maxX - minX, sy = maxY - minY, sz = maxZ - minZ;
                int mainAxis = (sx >= sy && sx >= sz) ? 0 : (sy >= sz ? 1 : 2);
                List<Display> sorted = new ArrayList<>(displays);
                sorted.sort(java.util.Comparator.comparingDouble(d -> mainAxis == 0 ? d.getX() : (mainAxis == 1 ? d.getY() : d.getZ())));
                Vec3 pFirst = sorted.get(0).position();
                Vec3 pLast = sorted.get(sorted.size() - 1).position();
                int n = sorted.size();
                for (int i = 1; i < n - 1; i++) {
                    Display disp = sorted.get(i);
                    double t = (double) i / (n - 1);
                    Vec3 targetPos = pFirst.lerp(pLast, t);
                    CompoundTag oldNbt = DisplayCollisionUtil.captureFullNbt(disp);
                    disp.teleportTo(targetPos.x, targetPos.y, targetPos.z);
                    DisplayCollisionUtil.syncBarriers(level, disp, blockChanges);
                    entityChanges.add(new SculptHistory.EntityChange(disp.getUUID(), oldNbt, DisplayCollisionUtil.captureFullNbt(disp)));
                }
                SculptHistory.pushEntityChanges(player, level, "等距分布 (" + count + " 实体)", blockChanges, entityChanges);
                ServerEvents.syncPlayerState(player, "已将 " + count + " 个展示实体沿主轴均匀等距排开", false);
            }
            case "spiral_array" -> {
                int spiralCount = Math.max(2, Math.min(64, tag.getInt("count")));
                int axis = Math.max(0, Math.min(2, tag.getInt("axis")));
                float totalAngle = Math.max(15f, Math.min(1440f, tag.getFloat("totalAngle")));
                float rise = Math.max(-4f, Math.min(4f, tag.getFloat("rise")));
                float radOff = Math.max(-16f, Math.min(16f, tag.getFloat("radOff")));
                boolean followTan = !tag.contains("followTan") || tag.getBoolean("followTan");
                boolean twistOn = tag.getBoolean("twistOn");
                float twistDeg = Math.max(-90f, Math.min(90f, tag.getFloat("twistDeg")));
                int twistAxis = Math.max(0, Math.min(2, tag.getInt("twistAxis")));

                spiralCount = com.worldsculpt.common.QuickBuildUtil.spiralCopies(displays.size(), spiralCount);
                if (spiralCount == 0) {
                    ServerEvents.syncPlayerState(player, "螺旋母体最多 128 个（含编组成员），请减少选择", true);
                    return;
                }
                List<Vec3> origCenters = new ArrayList<>(displays.size());
                Vec3 centerSum = Vec3.ZERO;
                for (Display src : displays) {
                    Vec3 c = com.worldsculpt.common.QuickBuildUtil.computeDisplayVisualCenter(src);
                    origCenters.add(c);
                    centerSum = centerSum.add(c);
                }
                Vec3 pivot;
                int pivMode = tag.getInt("pivot");
                if (pivMode == 1) {
                    pivot = origCenters.get(0);
                } else if (pivMode == 2 && tag.contains("anchor")) {
                    pivot = Vec3.atCenterOf(BlockPos.of(tag.getLong("anchor")));
                } else {
                    pivot = centerSum.scale(1.0 / displays.size());
                }

                UUID newGroup = UUID.randomUUID();
                List<Integer> allIds = new ArrayList<>(displays.size() * spiralCount);
                List<Vec3> step0Centers = new ArrayList<>(displays.size());

                // Bind original sources into the new spiral group (and apply step-0 radial offset if set)
                for (int i = 0; i < displays.size(); i++) {
                    Display src = displays.get(i);
                    Vec3 srcCenter = origCenters.get(i);
                    CompoundTag oldNbt = DisplayCollisionUtil.captureFullNbt(src);
                    src.getPersistentData().putUUID("ws_group", newGroup);
                    Vec3 c0 = srcCenter;
                    if (Math.abs(radOff) > 1e-4f) {
                        var s0 = com.worldsculpt.common.QuickBuildUtil.computeDisplaySpiralStep(
                                srcCenter, pivot, 0, spiralCount, axis, totalAngle, rise, radOff,
                                followTan, twistOn, twistDeg, twistAxis);
                        c0 = s0.position();
                        Vec3 newOrigin = c0.subtract(com.worldsculpt.common.QuickBuildUtil.computeDisplayCenterOffset(src, null));
                        src.teleportTo(newOrigin.x, newOrigin.y, newOrigin.z);
                    }
                    step0Centers.add(c0);
                    DisplayCollisionUtil.syncBarriers(level, src, blockChanges);
                    SculptNetwork.sendToPlayer(player, DisplayCollisionUtil.snapshot(src));
                    entityChanges.add(new SculptHistory.EntityChange(src.getUUID(), oldNbt, DisplayCollisionUtil.captureFullNbt(src)));
                    allIds.add(src.getId());
                }

                // Spawn steps 1 .. spiralCount - 1, bound to the exact same ws_group!
                for (int step = 1; step < spiralCount; step++) {
                    for (int i = 0; i < displays.size(); i++) {
                        Display src = displays.get(i);
                        Vec3 baseCenter = step0Centers.get(i);
                        var res = com.worldsculpt.common.QuickBuildUtil.computeDisplaySpiralStep(
                                baseCenter, pivot, step, spiralCount, axis, totalAngle, rise, 0f,
                                followTan, twistOn, twistDeg, twistAxis);

                        CompoundTag copyNbt = DisplayCollisionUtil.captureFullNbt(src);
                        copyNbt.remove("UUID");
                        if (copyNbt.contains("ForgeData", 10)) {
                            CompoundTag fd = copyNbt.getCompound("ForgeData");
                            fd.remove(DisplayCollisionUtil.TAG_BARRIER_POSITIONS);
                            fd.remove("ws_pair");
                            fd.putUUID("ws_group", newGroup);
                        }
                        // Compose deltaRotation onto existing transformation.left_rotation
                        CompoundTag tr = copyNbt.getCompound("transformation").copy();
                        Quaternionf origQ = readQuaternion(tr, "left_rotation");
                        Quaternionf composed = new Quaternionf(res.deltaRotation()).mul(origQ).normalize();
                        net.minecraft.nbt.ListTag lrl = new net.minecraft.nbt.ListTag();
                        lrl.add(net.minecraft.nbt.FloatTag.valueOf(composed.x));
                        lrl.add(net.minecraft.nbt.FloatTag.valueOf(composed.y));
                        lrl.add(net.minecraft.nbt.FloatTag.valueOf(composed.z));
                        lrl.add(net.minecraft.nbt.FloatTag.valueOf(composed.w));
                        tr.put("left_rotation", lrl);
                        copyNbt.put("transformation", tr);

                        // Compensate BlockDisplay corner anchor so true visual center lands exactly at res.position()!
                        Vec3 newCenterOff = com.worldsculpt.common.QuickBuildUtil.computeDisplayCenterOffset(src, res.deltaRotation());
                        Vec3 newOrigin = res.position().subtract(newCenterOff);

                        Entity clone = EntityType.loadEntityRecursive(copyNbt, level, e -> e);
                        if (clone instanceof Display clonedDisp) {
                            clonedDisp.getPersistentData().putUUID("ws_group", newGroup);
                            clonedDisp.setPos(newOrigin.x, newOrigin.y, newOrigin.z);
                            level.addFreshEntity(clonedDisp);
                            DisplayCollisionUtil.syncBarriers(level, clonedDisp, blockChanges);
                            SculptNetwork.sendToPlayer(player, DisplayCollisionUtil.snapshot(clonedDisp));
                            entityChanges.add(new SculptHistory.EntityChange(clonedDisp.getUUID(), null, DisplayCollisionUtil.captureFullNbt(clonedDisp)));
                            allIds.add(clonedDisp.getId());
                        }
                    }
                }
                SculptHistory.pushEntityChanges(player, level, "实体螺旋阵列 (" + allIds.size() + " 实体)", blockChanges, entityChanges);
                SculptNetwork.sendToPlayer(player, S2CDisplayStatePacket.selectIds(allIds.stream().mapToInt(Integer::intValue).toArray()));
                ServerEvents.syncPlayerState(player, "已生成螺旋阵列共 " + allIds.size() + " 个实体并自动绑定为同一组（点任意成员可整组联动）", false);
            }
            case "billboard" -> {
                boolean constrained = displays.stream().anyMatch(DisplayCollisionUtil::requiresFixed);
                boolean repair = constrained && !DisplayCollisionUtil.canEnableCollision(displays);
                String nextMode = DisplayCollisionUtil.nextFacing(
                        DisplayCollisionUtil.facing(displays.get(0)), constrained, repair);
                if (nextMode == null) {
                    ServerEvents.syncPlayerState(player, "选中组含碰撞实体或配对方块，仅支持固定朝向", true);
                    return;
                }
                for (Display disp : displays) {
                    CompoundTag oldNbt = DisplayCollisionUtil.captureFullNbt(disp);
                    CompoundTag nbt = new CompoundTag();
                    disp.saveWithoutId(nbt);
                    nbt.putString("billboard", nextMode);
                    disp.load(nbt);
                    entityChanges.add(new SculptHistory.EntityChange(disp.getUUID(), oldNbt, DisplayCollisionUtil.captureFullNbt(disp)));
                }
                String modeCn = switch (nextMode) {
                    case "center" -> "全向面向玩家 (center)";
                    case "vertical" -> "水平跟随玩家 (vertical)";
                    default -> "固定朝向 (fixed)";
                };
                SculptHistory.pushEntityChanges(player, level, "改朝向模式 (" + count + " 实体)", blockChanges, entityChanges);
                ServerEvents.syncPlayerState(player, "已批量切换朝向模式: " + modeCn, false);
            }
            case "update_text" -> {
                int updated = 0;
                for (Display disp : displays) {
                    if (!(disp instanceof Display.TextDisplay)) continue;
                    CompoundTag oldNbt = DisplayCollisionUtil.captureFullNbt(disp);
                    CompoundTag nbt = new CompoundTag();
                    disp.saveWithoutId(nbt);
                    String rawText = tag.getString("text");
                    if (rawText.isEmpty() && nbt.contains("text")) {
                        try {
                            Component parsed = Component.Serializer.fromJson(nbt.getString("text"));
                            if (parsed != null) rawText = parsed.getString();
                        } catch (Throwable ignored) {}
                    }
                    if (rawText.isEmpty()) rawText = "塑界工坊";
                    applyTextStylingToNbt(nbt, rawText, tag);
                    disp.load(nbt);
                    entityChanges.add(new SculptHistory.EntityChange(disp.getUUID(), oldNbt, DisplayCollisionUtil.captureFullNbt(disp)));
                    updated++;
                }
                if (updated == 0) {
                    ServerEvents.syncPlayerState(player, "选中的实体中没有文字展示实体", true);
                    return;
                }
                SculptHistory.pushEntityChanges(player, level, "批量改文字样式 (" + updated + " 实体)", blockChanges, entityChanges);
                ServerEvents.syncPlayerState(player, "已批量更新 " + updated + " 个悬浮文字的内容与样式", false);
            }
            case "set_block" -> {
                BlockState bs = parseBlockStateOrNull(tag.getString("block"));
                if (bs == null) {
                    ServerEvents.syncPlayerState(player, "无效的目标方块材质", true);
                    return;
                }
                List<Integer> resultingIds = new ArrayList<>();
                for (Display disp : displays) {
                    CompoundTag oldNbt = DisplayCollisionUtil.captureFullNbt(disp);
                    if (disp instanceof Display.BlockDisplay) {
                        CompoundTag nbt = new CompoundTag();
                        disp.saveWithoutId(nbt);
                        nbt.put("block_state", NbtUtils.writeBlockState(bs));
                        disp.load(nbt);
                        disp.getPersistentData().remove("ws_boxes");
                        DisplayCollisionUtil.refresh(disp);
                        entityChanges.add(new SculptHistory.EntityChange(disp.getUUID(), oldNbt, DisplayCollisionUtil.captureFullNbt(disp)));
                        resultingIds.add(disp.getId());
                    } else {
                        // Cross-type replace: convert Item/Text display -> BlockDisplay preserving exact pos/scale/rot/collision!
                        DisplayCollisionUtil.clearBarriers(level, disp, blockChanges);
                        entityChanges.add(new SculptHistory.EntityChange(disp.getUUID(), oldNbt, null));
                        Display.BlockDisplay replacement = new Display.BlockDisplay(EntityType.BLOCK_DISPLAY, level);
                        copyCommonDisplayTransform(disp, replacement);
                        if (disp.getPersistentData().hasUUID("ws_group"))
                            replacement.getPersistentData().putUUID("ws_group",disp.getPersistentData().getUUID("ws_group"));
                        CompoundTag newNbt = new CompoundTag();
                        replacement.saveWithoutId(newNbt);
                        newNbt.put("block_state", NbtUtils.writeBlockState(bs));
                        replacement.load(newNbt);
                        if (DisplayCollisionUtil.hasCollision(disp)) {
                            DisplayCollisionUtil.setCollisionEnabled(replacement, true);
                        }
                        DisplayCollisionUtil.forget(disp);
                        disp.discard();
                        level.addFreshEntity(replacement);
                        DisplayCollisionUtil.syncBarriers(level, replacement, blockChanges);
                        entityChanges.add(new SculptHistory.EntityChange(replacement.getUUID(), null, DisplayCollisionUtil.captureFullNbt(replacement)));
                        resultingIds.add(replacement.getId());
                    }
                }
                SculptHistory.pushEntityChanges(player, level, "替换展示实体方块 (" + resultingIds.size() + " 实体)", blockChanges, entityChanges);
                SculptNetwork.sendToPlayer(player, S2CDisplayStatePacket.selectIds(resultingIds.stream().mapToInt(Integer::intValue).toArray()));
                ServerEvents.syncPlayerState(player, "已原位替换 " + resultingIds.size() + " 个展示实体为 " + bs.getBlock().getName().getString() + "（位置/大小/旋转不变）", false);
            }
            case "set_item" -> {
                ItemStack held = player.getMainHandItem();
                if (held.isEmpty()) {
                    ServerEvents.syncPlayerState(player, "请先在主手持要替换成的物品！", true);
                    return;
                }
                ItemStack toShow = held.copyWithCount(1);
                List<Integer> resultingIds = new ArrayList<>();
                for (Display disp : displays) {
                    CompoundTag oldNbt = DisplayCollisionUtil.captureFullNbt(disp);
                    if (disp instanceof Display.ItemDisplay) {
                        CompoundTag nbt = new CompoundTag();
                        disp.saveWithoutId(nbt);
                        nbt.put("item", toShow.save(new CompoundTag()));
                        nbt.putString("item_display","fixed");
                        disp.load(nbt);
                        DisplayStudio.sampleItem(disp.getPersistentData(),toShow,tag);
                        disp.getPersistentData().remove("ws_boxes");
                        DisplayCollisionUtil.refresh(disp);
                        entityChanges.add(new SculptHistory.EntityChange(disp.getUUID(), oldNbt, DisplayCollisionUtil.captureFullNbt(disp)));
                        resultingIds.add(disp.getId());
                    } else {
                        DisplayCollisionUtil.clearBarriers(level, disp, blockChanges);
                        entityChanges.add(new SculptHistory.EntityChange(disp.getUUID(), oldNbt, null));
                        Display.ItemDisplay replacement = new Display.ItemDisplay(EntityType.ITEM_DISPLAY, level);
                        copyCommonDisplayTransform(disp, replacement);
                        if (disp.getPersistentData().hasUUID("ws_group"))
                            replacement.getPersistentData().putUUID("ws_group",disp.getPersistentData().getUUID("ws_group"));
                        CompoundTag newNbt = new CompoundTag();
                        replacement.saveWithoutId(newNbt);
                        newNbt.put("item", toShow.save(new CompoundTag()));
                        newNbt.putString("item_display", "fixed");
                        replacement.load(newNbt);
                        DisplayStudio.sampleItem(replacement.getPersistentData(),toShow,tag);
                        if (DisplayCollisionUtil.hasCollision(disp)) {
                            DisplayCollisionUtil.setCollisionEnabled(replacement, true);
                        }
                        DisplayCollisionUtil.forget(disp);
                        disp.discard();
                        level.addFreshEntity(replacement);
                        DisplayCollisionUtil.syncBarriers(level, replacement, blockChanges);
                        entityChanges.add(new SculptHistory.EntityChange(replacement.getUUID(), null, DisplayCollisionUtil.captureFullNbt(replacement)));
                        resultingIds.add(replacement.getId());
                    }
                }
                SculptHistory.pushEntityChanges(player, level, "替换展示实体物品 (" + resultingIds.size() + " 实体)", blockChanges, entityChanges);
                SculptNetwork.sendToPlayer(player, S2CDisplayStatePacket.selectIds(resultingIds.stream().mapToInt(Integer::intValue).toArray()));
                ServerEvents.syncPlayerState(player, "已原位替换 " + resultingIds.size() + " 个展示实体为手持物品 " + toShow.getHoverName().getString() + "（位置/大小/旋转不变）", false);
            }
            case "set_collision", "toggle_collision" -> {
                boolean enable = sub.equals("toggle_collision") ?
                        !displays.stream().allMatch(DisplayCollisionUtil::hasCollision) : tag.getBoolean("enable");
                // Validate all selected/grouped displays before changing a single collider or undo entry.
                if (enable && !DisplayCollisionUtil.canEnableCollision(displays)) {
                    ServerEvents.syncPlayerState(player, "选中组含跟随视角的实体，请先将朝向切换为固定，再开启碰撞", true);
                    return;
                }
                int totalBarriers = 0;
                for (Display disp : displays) {
                    CompoundTag oldNbt = DisplayCollisionUtil.captureFullNbt(disp);
                    if (enable && disp instanceof Display.ItemDisplay && tag.contains("contours")) {
                        var boxes=DisplayStudio.validateItem(tag.getCompound("contours").getList(String.valueOf(disp.getId()),9));
                        if (!boxes.isEmpty()) disp.getPersistentData().put("ws_item_boxes",boxes);
                    }
                    if (enable && disp instanceof Display.BlockDisplay && !disp.getPersistentData().contains("ws_use")) {
                        var block=DisplayStudio.read(disp).getBlock();
                        if (block instanceof net.minecraft.world.level.block.DoorBlock || block instanceof net.minecraft.world.level.block.TrapDoorBlock)
                            disp.getPersistentData().putBoolean("ws_use",true);
                    }
                    DisplayCollisionUtil.setCollisionEnabled(disp, enable);
                    totalBarriers += DisplayCollisionUtil.syncBarriers(level, disp, blockChanges);
                    entityChanges.add(new SculptHistory.EntityChange(disp.getUUID(), oldNbt, DisplayCollisionUtil.captureFullNbt(disp)));
                }
                String label = (enable ? "开启实体碰撞箱" : "清除实体碰撞箱") + " (" + count + " 实体)";
                SculptHistory.pushEntityChanges(player, level, label, blockChanges, entityChanges);
                ServerEvents.syncPlayerState(player, enable
                        ? "已启用 "+count+" 个实体的 "+totalBarriers+" 个碰撞箱"
                        : "已关闭 "+count+" 个实体的碰撞",false);
            }
            case "linear_array" -> {
                int copies = Math.max(1, Math.min(32, tag.getInt("copies")));
                double step = Math.max(0.25, Math.min(16.0, tag.getDouble("step")));
                net.minecraft.world.phys.Vec3 look = player.getLookAngle();
                double hLen = Math.hypot(look.x, look.z);
                double dirX = hLen > 1e-4 ? (look.x / hLen) : 1.0;
                double dirZ = hLen > 1e-4 ? (look.z / hLen) : 0.0;
                List<Integer> createdIds = new ArrayList<>();
                for (int c = 1; c <= copies; c++) {
                    Map<UUID,UUID> copiedGroups=new java.util.HashMap<>();
                    double ox = dirX * step * c;
                    double oz = dirZ * step * c;
                    for (Display disp : displays) {
                        CompoundTag copyNbt = DisplayCollisionUtil.captureFullNbt(disp);
                        copyNbt.remove("UUID");
                        DisplayStudio.remapIds(copyNbt,copiedGroups);
                        if (copyNbt.contains("ForgeData", 10)) {
                            copyNbt.getCompound("ForgeData").remove(DisplayCollisionUtil.TAG_BARRIER_POSITIONS);
                        }
                        Entity clone = EntityType.loadEntityRecursive(copyNbt, level, e -> e);
                        if (clone instanceof Display clonedDisp) {
                            clonedDisp.setPos(disp.getX() + ox, disp.getY(), disp.getZ() + oz);
                            level.addFreshEntity(clonedDisp);
                            DisplayCollisionUtil.syncBarriers(level, clonedDisp, blockChanges);
                            entityChanges.add(new SculptHistory.EntityChange(clonedDisp.getUUID(), null, DisplayCollisionUtil.captureFullNbt(clonedDisp)));
                            createdIds.add(clonedDisp.getId());
                        }
                    }
                }
                SculptHistory.pushEntityChanges(player, level, "实体等距排列 (" + createdIds.size() + " 个)", blockChanges, entityChanges);
                ServerEvents.syncPlayerState(player, "已沿视角方向等距排列生成 " + createdIds.size() + " 个展示实体（间距 " + step + "m，支持撤销）", false);
            }
            default -> {}
        }
    }

    public static void handleEntityTemplateOp(ServerPlayer player, CompoundTag tag) {
        if (!ServerEvents.hasBuilderPermission(player)) {
            ServerEvents.syncPlayerState(player, "展示实体模板需要创造模式或 OP 权限", true);
            return;
        }
        ServerLevel level = player.serverLevel();
        String op = tag.getString("op");
        try {
            switch (op) {
                case "list" -> {
                    SculptNetwork.sendToPlayer(player, S2CDisplayStatePacket.templateList(EntityTemplateCodec.listTemplates()));
                }
                case "save" -> {
                    int[] ids = tag.getIntArray("ids");
                    List<Display> displays = new ArrayList<>();
                    for (int id : ids) {
                        Entity e = level.getEntity(id);
                        if (e instanceof Display d && !d.isRemoved()) displays.add(d);
                    }
                    if (displays.isEmpty()) {
                        ServerEvents.syncPlayerState(player, "请先选中至少 1 个展示实体再保存为模板", true);
                        return;
                    }
                    String name = tag.getString("name");
                    int saved = EntityTemplateCodec.saveGroup(name, displays);
                    SculptNetwork.sendToPlayer(player, S2CDisplayStatePacket.templateList(EntityTemplateCodec.listTemplates()));
                    ServerEvents.syncPlayerState(player, "已保存展示实体模板「" + EntityTemplateCodec.sanitizeName(name) + "」（含 " + saved + " 个实体）", false);
                }
                case "spawn" -> {
                    String name = tag.getString("name");
                    float yaw = tag.getFloat("yaw");
                    float scale = tag.contains("scale") ? tag.getFloat("scale") : 1.0f;
                    net.minecraft.world.phys.Vec3 pos = new net.minecraft.world.phys.Vec3(
                            tag.getDouble("x"), tag.getDouble("y"), tag.getDouble("z"));
                    List<Display> spawned = EntityTemplateCodec.spawnGroup(level, name, pos, yaw, scale);
                    if (spawned.isEmpty()) {
                        ServerEvents.syncPlayerState(player, "模板「" + name + "」不存在或为空", true);
                        return;
                    }
                    List<SculptHistory.BlockChange> blockChanges = new ArrayList<>();
                    List<SculptHistory.EntityChange> entityChanges = new ArrayList<>();
                    int[] newIds = new int[spawned.size()];
                    for (int i = 0; i < spawned.size(); i++) {
                        Display d = spawned.get(i);
                        newIds[i] = d.getId();
                        DisplayCollisionUtil.syncBarriers(level, d, blockChanges);
                        entityChanges.add(new SculptHistory.EntityChange(d.getUUID(), null, DisplayCollisionUtil.captureFullNbt(d)));
                    }
                    SculptHistory.pushEntityChanges(player, level, "粘贴实体模板: " + name, blockChanges, entityChanges);
                    SculptNetwork.sendToPlayer(player, S2CDisplayStatePacket.selectIds(newIds));
                    ServerEvents.syncPlayerState(player, "已粘贴实体模板「" + name + "」（" + spawned.size() + " 个实体，已自动选中，支持撤销）", false);
                }
                case "delete" -> {
                    String name = tag.getString("name");
                    boolean ok = EntityTemplateCodec.deleteTemplate(name);
                    SculptNetwork.sendToPlayer(player, S2CDisplayStatePacket.templateList(EntityTemplateCodec.listTemplates()));
                    ServerEvents.syncPlayerState(player, ok ? ("已删除实体模板: " + name) : ("删除实体模板失败: " + name), !ok);
                }
                default -> {}
            }
        } catch (Exception e) {
            ServerEvents.syncPlayerState(player, "实体模板操作失败: " + e.getMessage(), true);
        }
    }

    private static double scaleRatio(float initial,float delta) {
        return initial<.1f?1:Math.min(16,Math.max(.1,initial+delta))/initial;
    }

    private static float[] readScale(Display disp) {
        CompoundTag nbt = new CompoundTag();
        disp.saveWithoutId(nbt);
        if (nbt.contains("transformation", 10)) {
            ListTag sc = nbt.getCompound("transformation").getList("scale", 5);
            if (sc.size() == 3) {
                return new float[]{Math.max(0.2f, Math.abs(sc.getFloat(0))),
                        Math.max(0.2f, Math.abs(sc.getFloat(1))),
                        Math.max(0.2f, Math.abs(sc.getFloat(2)))};
            }
        }
        return new float[]{1f, 1f, 1f};
    }

    private static Quaternionf readQuaternion(CompoundTag tr, String key) {
        if (tr != null && tr.contains(key, 9)) {
            ListTag q = tr.getList(key, 5);
            if (q.size() == 4) {
                return new Quaternionf(q.getFloat(0), q.getFloat(1), q.getFloat(2), q.getFloat(3));
            }
        }
        return new Quaternionf();
    }

    /**
     * Copies exact world position, rotation, transformation NBT (translation/scale/left_rotation/right_rotation),
     * billboard, interpolation, brightness, and view_range from src Display to dst Display!
     */
    private static void copyCommonDisplayTransform(Display src, Display dst) {
        dst.setPos(src.getX(), src.getY(), src.getZ());
        dst.setYRot(src.getYRot());
        dst.setXRot(src.getXRot());
        CompoundTag srcNbt = new CompoundTag();
        src.saveWithoutId(srcNbt);
        CompoundTag dstNbt = new CompoundTag();
        dst.saveWithoutId(dstNbt);
        String[] keepKeys = {
                "transformation", "billboard", "interpolation_duration",
                "shadow_radius", "shadow_strength", "view_range",
                "width", "height", "brightness", "glow_color_override"
        };
        for (String k : keepKeys) {
            if (srcNbt.contains(k)) {
                dstNbt.put(k, srcNbt.get(k).copy());
            }
        }
        dst.load(dstNbt);
    }

    private static Vec3 computeSpawnPos(ServerPlayer player, CompoundTag tag) {
        if (tag.contains("pos")) {
            BlockPos bp = BlockPos.of(tag.getLong("pos"));
            return new Vec3(bp.getX(), bp.getY(), bp.getZ());
        }
        Vec3 p = player.getEyePosition().add(player.getLookAngle().scale(3.0));
        return new Vec3(Math.floor(p.x), Math.floor(p.y), Math.floor(p.z));
    }

    private static void modifyDisplayTransform(Display disp, float addSx, float addSy, float addSz,
                                               float addRxDeg, float addRyDeg, float addRzDeg) {
        CompoundTag nbt = new CompoundTag();
        disp.saveWithoutId(nbt);

        float tx = 0, ty = 0, tz = 0;
        float sx = 1, sy = 1, sz = 1;
        Quaternionf q = new Quaternionf();

        if (nbt.contains("transformation", 10)) {
            CompoundTag tr = nbt.getCompound("transformation");
            ListTag trList = tr.getList("translation", 5);
            if (trList.size() == 3) {
                tx = trList.getFloat(0); ty = trList.getFloat(1); tz = trList.getFloat(2);
            }
            ListTag scList = tr.getList("scale", 5);
            if (scList.size() == 3) {
                sx = scList.getFloat(0); sy = scList.getFloat(1); sz = scList.getFloat(2);
            }
            ListTag lrList = tr.getList("left_rotation", 5);
            if (lrList.size() == 4) {
                q.set(lrList.getFloat(0), lrList.getFloat(1), lrList.getFloat(2), lrList.getFloat(3));
            }
        }

        sx = Math.copySign(Math.max(0.1f, Math.min(16.0f, Math.abs(sx) + addSx)),sx);
        sy = Math.copySign(Math.max(0.1f, Math.min(16.0f, Math.abs(sy) + addSy)),sy);
        sz = Math.copySign(Math.max(0.1f, Math.min(16.0f, Math.abs(sz) + addSz)),sz);

        if (addRxDeg != 0 || addRyDeg != 0 || addRzDeg != 0) {
            Quaternionf delta = new Quaternionf().rotateXYZ(
                    (float) Math.toRadians(addRxDeg),
                    (float) Math.toRadians(addRyDeg),
                    (float) Math.toRadians(addRzDeg)
            );
            q.premul(delta).normalize();
        }

        CompoundTag newTr = new CompoundTag();
        newTr.put("translation", floatList(tx, ty, tz));
        newTr.put("scale", floatList(sx, sy, sz));
        newTr.put("left_rotation", floatList(q.x, q.y, q.z, q.w));
        var oldRight=nbt.getCompound("transformation").getList("right_rotation",5);
        newTr.put("right_rotation",oldRight.size()==4?oldRight.copy():floatList(0f,0f,0f,1f));
        nbt.put("transformation", newTr);
        nbt.putInt("interpolation_duration", 2);
        nbt.putInt("start_interpolation", 0);
        disp.load(nbt);
    }

    private static CompoundTag buildTransformTag(float tx, float ty, float tz,
                                                 float sx, float sy, float sz,
                                                 float rxDeg, float ryDeg, float rzDeg) {
        Quaternionf q = new Quaternionf().rotateXYZ(
                (float) Math.toRadians(rxDeg),
                (float) Math.toRadians(ryDeg),
                (float) Math.toRadians(rzDeg)
        );
        CompoundTag tr = new CompoundTag();
        tr.put("translation", floatList(tx, ty, tz));
        tr.put("scale", floatList(sx, sy, sz));
        tr.put("left_rotation", floatList(q.x, q.y, q.z, q.w));
        tr.put("right_rotation", floatList(0f, 0f, 0f, 1f));
        return tr;
    }

    private static ListTag floatList(float... vals) {
        ListTag list = new ListTag();
        for (float v : vals) list.add(FloatTag.valueOf(v));
        return list;
    }

    private static void applyTextStylingToNbt(CompoundTag nbt, String rawText, CompoundTag tag) {
        int defaultColor = tag.contains("textColor") ? (tag.getInt("textColor") & 0xFFFFFF) : 0xFFFFFF;
        boolean bold = tag.getBoolean("bold");
        boolean italic = tag.getBoolean("italic");
        boolean shadow = !tag.contains("shadow") || tag.getBoolean("shadow");
        boolean fullBright = !tag.contains("fullBright") || tag.getBoolean("fullBright");
        int bgMode = tag.getInt("bgMode");

        Component comp = null;
        if (tag.contains("richJson", 8)) {
            String richJson = tag.getString("richJson");
            if (!richJson.isEmpty()) {
                try {
                    comp = Component.Serializer.fromJson(richJson);
                } catch (Exception ignored) {}
            }
        }
        if (comp == null) {
            comp = com.worldsculpt.common.DisplayFormatting.parse(rawText,
                    Style.EMPTY.withColor(defaultColor).withBold(bold).withItalic(italic));
        }
        nbt.putString("text", Component.Serializer.toJson(comp));
        nbt.putBoolean("shadow", shadow);
        if (fullBright) {
            CompoundTag br = new CompoundTag();
            br.putInt("block", 15);
            br.putInt("sky", 15);
            nbt.put("brightness", br);
        } else {
            nbt.remove("brightness");
        }
        if (bgMode == 0) {
            nbt.putBoolean("default_background", true);
            nbt.remove("background");
        } else {
            nbt.putBoolean("default_background", false);
            int bgArgb = switch (bgMode) {
                case 1 -> 0x00000000;
                case 2 -> 0xCC141923;
                case 3 -> 0xD0000000;
                default -> 0x40000000;
            };
            nbt.putInt("background", bgArgb);
        }
    }
}
