package com.worldsculpt.client.gui;

import com.worldsculpt.client.ClientProjection;
import com.worldsculpt.client.ClientState;
import com.worldsculpt.common.ChineseTooltipWrap;
import com.worldsculpt.common.ProjectionList;
import com.worldsculpt.common.TransformUtil;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.SpawnEggItem;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * Player-friendly icon-based Blueprint Projection Details screen:
 * - 4 independent tabs with live counts: 容器 / 物品汇总 / 放置实体 / 生物
 * - Real Minecraft item/block/spawn-egg icons + Chinese localized names + actual world coordinates
 * - Default-ON "仅看有物品" filter on Container tab + live search box
 * - Visual Minecraft-style slot grid view when inspecting any container
 * - 1-click 3D X-ray Locator ("定位") highlighting the exact target container/entity in the world
 */
final class ProjectionListScreen extends Screen {
    private static final String[] SECTIONS = {"容器", "物品汇总", "放置实体", "生物"};
    private static final int ROW_H = 24;

    private record ParsedSlot(int slotIndex, String label, String itemId, ItemStack icon,
                              String displayName, int count, String extraNote, String rawLine) {}

    private record ParsedRow(
            ProjectionList.Row raw,
            int section,
            String entityOrBlockId,
            ItemStack icon,
            String displayName,
            @Nullable BlockPos relPos,
            @Nullable BlockPos worldPos,
            String badge,
            long totalCount,
            boolean emptyContainer,
            boolean needsCheck,
            List<ParsedSlot> slots,
            String searchKey
    ) {}

    private final Screen parent;
    private final ProjectionList data;
    private int tab = 0;
    private int offset = 0;
    private int savedOffset = 0;
    private int detailOffset = 0;
    private int detailPageSize = 8;
    private int x, y, w, h, pageSize;
    private boolean hideEmptyContainers = true;
    private String searchQuery = "";
    private EditBox searchBox;

    private final List<ParsedRow>[] parsedByTab = new List[4];
    private final List<String> infoNotices = new ArrayList<>();
    private List<ParsedRow> visibleRows = List.of();
    @Nullable private ParsedRow selected = null;
    @Nullable private String hoveredTooltipText = null;

    // Grid layout cache when viewing a container detail
    private final Map<Integer, ParsedSlot> selectedSlotMap = new HashMap<>();
    private int gridCapacity = 27;

    ProjectionListScreen(Screen parent) {
        super(Component.literal("投影明细"));
        this.parent = parent;
        this.data = ClientProjection.get().contents;
        parseAllRows();
    }

    private void parseAllRows() {
        for (int i = 0; i < 4; i++) parsedByTab[i] = new ArrayList<>();
        infoNotices.clear();
        ClientProjection proj = ClientProjection.get();

        for (ProjectionList.Row row : data.rows()) {
            String title = row.title();
            if (title.startsWith("[清单说明]")) {
                infoNotices.add(title.substring("[清单说明]".length()).trim());
                continue;
            }
            int sec = Math.max(0, Math.min(3, row.section()));
            if (sec == 0) {
                parsedByTab[0].add(parseContainerRow(row, proj));
            } else if (sec == 1) {
                parsedByTab[1].add(parseItemTotalRow(row));
            } else if (sec == 2) {
                parsedByTab[2].add(parseEntityRow(row, proj));
            } else {
                parsedByTab[3].add(parseMobRow(row));
            }
        }
    }

    @Nullable
    private static BlockPos parseAtPos(String title) {
        int at = title.indexOf("@ ");
        if (at < 0) return null;
        String[] parts = title.substring(at + 2).trim().split(",");
        if (parts.length != 3) return null;
        try {
            return new BlockPos(
                    Integer.parseInt(parts[0].trim()),
                    Integer.parseInt(parts[1].trim()),
                    Integer.parseInt(parts[2].trim()));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    @Nullable
    private static double[] parseAtEntityPos(String title) {
        int at = title.indexOf("@ ");
        if (at < 0) return null;
        String raw = title.substring(at + 2).trim();
        String[] parts = raw.split(",");
        if (parts.length != 3) return null;
        try {
            boolean hasDecimal = raw.indexOf('.') >= 0 || raw.indexOf('E') >= 0 || raw.indexOf('e') >= 0;
            double rx = Double.parseDouble(parts[0].trim());
            double ry = Double.parseDouble(parts[1].trim());
            double rz = Double.parseDouble(parts[2].trim());
            if (!hasDecimal) {
                rx += 0.5;
                rz += 0.5;
            }
            return new double[]{rx, ry, rz};
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static BlockPos toWorldPos(BlockPos rel, ClientProjection proj) {
        if (!proj.active) return rel;
        BlockPos t = TransformUtil.apply(rel.getX(), rel.getY(), rel.getZ(), proj.rotY, proj.flipX, proj.flipZ);
        return new BlockPos(proj.originX + t.getX(), proj.originY + t.getY(), proj.originZ + t.getZ());
    }

    private static BlockPos toWorldEntityPos(double[] rel, ClientProjection proj) {
        if (!proj.active) return BlockPos.containing(rel[0], rel[1], rel[2]);
        double[] wp = TransformUtil.transformEntityPos(
                rel[0], rel[1], rel[2], proj.originX, proj.originY, proj.originZ, proj.rotY, proj.flipX, proj.flipZ);
        return BlockPos.containing(wp[0], wp[1], wp[2]);
    }

    private static ItemStack resolveBlockIcon(String id) {
        ResourceLocation rl = ResourceLocation.tryParse(id);
        if (rl != null && BuiltInRegistries.BLOCK.containsKey(rl)) {
            Block b = BuiltInRegistries.BLOCK.get(rl);
            Item item = b.asItem();
            if (item != Items.AIR) return new ItemStack(item);
        }
        if (rl != null && BuiltInRegistries.ITEM.containsKey(rl)) {
            Item item = BuiltInRegistries.ITEM.get(rl);
            if (item != Items.AIR) return new ItemStack(item);
        }
        return new ItemStack(Items.CHEST);
    }

    private static String resolveBlockName(String id) {
        ResourceLocation rl = ResourceLocation.tryParse(id);
        if (rl != null && BuiltInRegistries.BLOCK.containsKey(rl)) {
            Block b = BuiltInRegistries.BLOCK.get(rl);
            if (b != Blocks.AIR) return b.getName().getString();
        }
        return ClientState.getBlockDisplayName(id);
    }

    private static ItemStack resolveItemIcon(String id) {
        ResourceLocation rl = ResourceLocation.tryParse(id);
        if (rl != null && BuiltInRegistries.ITEM.containsKey(rl)) {
            Item item = BuiltInRegistries.ITEM.get(rl);
            if (item != Items.AIR) return new ItemStack(item);
        }
        return new ItemStack(Items.PAPER);
    }

    private static String resolveItemName(String id) {
        ResourceLocation rl = ResourceLocation.tryParse(id);
        if (rl != null && BuiltInRegistries.ITEM.containsKey(rl)) {
            Item item = BuiltInRegistries.ITEM.get(rl);
            if (item != Items.AIR) return item.getDescription().getString();
        }
        return id;
    }

    private static ItemStack resolveEntityIcon(String id) {
        if (id.startsWith("minecraft:")) {
            String p = id.substring(10);
            Item mapped = switch (p) {
                case "armor_stand" -> Items.ARMOR_STAND;
                case "painting" -> Items.PAINTING;
                case "item_frame" -> Items.ITEM_FRAME;
                case "glow_item_frame" -> Items.GLOW_ITEM_FRAME;
                case "minecart" -> Items.MINECART;
                case "chest_minecart" -> Items.CHEST_MINECART;
                case "hopper_minecart" -> Items.HOPPER_MINECART;
                case "furnace_minecart" -> Items.FURNACE_MINECART;
                case "boat" -> Items.OAK_BOAT;
                case "chest_boat" -> Items.OAK_CHEST_BOAT;
                case "block_display", "item_display", "text_display" -> Items.NAME_TAG;
                default -> null;
            };
            if (mapped != null) return new ItemStack(mapped);
        }
        ResourceLocation rl = ResourceLocation.tryParse(id);
        if (rl != null && BuiltInRegistries.ENTITY_TYPE.containsKey(rl)) {
            EntityType<?> type = BuiltInRegistries.ENTITY_TYPE.get(rl);
            SpawnEggItem egg = SpawnEggItem.byId(type);
            if (egg != null) return new ItemStack(egg);
        }
        return new ItemStack(Items.NAME_TAG);
    }

    private static String resolveEntityName(String id) {
        ResourceLocation rl = ResourceLocation.tryParse(id);
        if (rl != null && BuiltInRegistries.ENTITY_TYPE.containsKey(rl)) {
            return BuiltInRegistries.ENTITY_TYPE.get(rl).getDescription().getString();
        }
        return id;
    }

    private static ParsedSlot parseSlotLine(String rawLine, int fallbackIdx) {
        String trimmed = rawLine.trim();
        int slotIdx = fallbackIdx;
        String label = trimmed;
        String rest = "";

        int sep = trimmed.indexOf("  ");
        if (sep > 0) {
            label = trimmed.substring(0, sep).trim();
            rest = trimmed.substring(sep + 2).trim();
        }
        if (label.startsWith("槽 ")) {
            try {
                slotIdx = Integer.parseInt(label.substring(2).trim());
            } catch (NumberFormatException ignored) {}
        }

        int times = rest.lastIndexOf('×');
        if (times <= 0) {
            return new ParsedSlot(slotIdx, label, "", ItemStack.EMPTY, trimmed, 0, "", rawLine);
        }
        String itemPart = rest.substring(0, times).trim();
        int count = 1;
        try {
            count = Integer.parseInt(rest.substring(times + 1).trim());
        } catch (NumberFormatException ignored) {}

        String itemId = itemPart;
        String extra = "";
        int sp = itemPart.indexOf(' ');
        if (sp > 0) {
            itemId = itemPart.substring(0, sp).trim();
            extra = itemPart.substring(sp + 1).trim();
        }
        ItemStack icon = resolveItemIcon(itemId);
        if (!icon.isEmpty()) icon.setCount(Math.max(1, Math.min(64, count)));
        String disp = resolveItemName(itemId);
        return new ParsedSlot(slotIdx, label, itemId, icon, disp, count, extra, rawLine);
    }

    private static ParsedRow parseContainerRow(ProjectionList.Row row, ClientProjection proj) {
        String title = row.title();
        int at = title.indexOf("@ ");
        String blockId = at > 0 ? title.substring(0, at).trim() : title.trim();
        BlockPos rel = parseAtPos(title);
        BlockPos world = rel != null ? toWorldPos(rel, proj) : null;
        ItemStack icon = resolveBlockIcon(blockId);
        String disp = resolveBlockName(blockId);

        List<ParsedSlot> slots = new ArrayList<>();
        boolean isEmpty = false;
        boolean needsCheck = false;
        long totalItems = 0;

        for (int i = 0; i < row.lines().size(); i++) {
            String ln = row.lines().get(i);
            if ("空库存".equals(ln.trim())) {
                isEmpty = true;
            } else if (ln.contains("未知") || ln.contains("冲突") || ln.contains("缺少")) {
                needsCheck = true;
                slots.add(parseSlotLine(ln, i));
            } else {
                ParsedSlot ps = parseSlotLine(ln, i);
                slots.add(ps);
                totalItems += ps.count();
            }
        }

        String badge = needsCheck ? "§e需手动核对" : (isEmpty ? "§7空容器" : ("§a" + slots.size() + " 格 / " + totalItems + " 件"));
        StringBuilder sk = new StringBuilder(disp).append(' ').append(blockId);
        if (world != null) sk.append(' ').append(world.getX()).append(',').append(world.getY()).append(',').append(world.getZ());
        for (ParsedSlot s : slots) sk.append(' ').append(s.displayName()).append(' ').append(s.itemId());
        return new ParsedRow(row, 0, blockId, icon, disp, rel, world, badge, totalItems,
                isEmpty, needsCheck, List.copyOf(slots), sk.toString().toLowerCase(Locale.ROOT));
    }

    private static ParsedRow parseItemTotalRow(ProjectionList.Row row) {
        String title = row.title().trim();
        String badge = "";
        String body = title;
        if (body.startsWith("装填 ")) {
            badge = "§a[容器装填]";
            body = body.substring(3).trim();
        } else if (body.startsWith("携带 ")) {
            badge = "§b[实体携带]";
            body = body.substring(3).trim();
        }
        int times = body.lastIndexOf('×');
        long count = 0;
        String itemPart = body;
        if (times > 0) {
            itemPart = body.substring(0, times).trim();
            try {
                count = Long.parseLong(body.substring(times + 1).trim());
            } catch (NumberFormatException ignored) {}
        }
        String itemId = itemPart;
        String extra = "";
        int sp = itemPart.indexOf(' ');
        if (sp > 0) {
            itemId = itemPart.substring(0, sp).trim();
            extra = itemPart.substring(sp + 1).trim();
        }
        ItemStack icon = resolveItemIcon(itemId);
        String disp = resolveItemName(itemId) + (extra.isEmpty() ? "" : (" §7" + extra));
        String sk = (resolveItemName(itemId) + " " + itemId + " " + extra).toLowerCase(Locale.ROOT);
        return new ParsedRow(row, 1, itemId, icon, disp, null, null, badge, count,
                false, false, List.of(), sk);
    }

    private static ParsedRow parseEntityRow(ProjectionList.Row row, ClientProjection proj) {
        String title = row.title();
        int at = title.indexOf("@ ");
        String entityId = at > 0 ? title.substring(0, at).trim() : title.trim();
        double[] relExact = parseAtEntityPos(title);
        BlockPos rel = relExact != null ? BlockPos.containing(relExact[0], relExact[1], relExact[2]) : null;
        BlockPos world = relExact != null ? toWorldEntityPos(relExact, proj) : null;
        ItemStack icon = resolveEntityIcon(entityId);
        String disp = resolveEntityName(entityId);
        List<ParsedSlot> slots = new ArrayList<>();
        boolean isEmpty = false;
        boolean needsCheck = false;
        long total = 0;
        for (int i = 0; i < row.lines().size(); i++) {
            String ln = row.lines().get(i);
            if ("空库存".equals(ln.trim())) {
                isEmpty = true;
            } else if (ln.contains("未知") || ln.contains("冲突") || ln.contains("缺少")) {
                needsCheck = true;
                slots.add(parseSlotLine(ln, i));
            } else {
                ParsedSlot ps = parseSlotLine(ln, i);
                slots.add(ps);
                total += ps.count();
            }
        }
        String badge = needsCheck ? "§e需手动核对" : (slots.isEmpty() ? (isEmpty ? "§7空载具" : "§7无携带物") : ("§b携带 " + slots.size() + " 项"));
        StringBuilder sk = new StringBuilder(disp).append(' ').append(entityId);
        if (world != null) sk.append(' ').append(world.getX()).append(',').append(world.getY()).append(',').append(world.getZ());
        for (ParsedSlot s : slots) sk.append(' ').append(s.displayName()).append(' ').append(s.itemId());
        return new ParsedRow(row, 2, entityId, icon, disp, rel, world, badge, total,
                slots.isEmpty() && !needsCheck, needsCheck, List.copyOf(slots), sk.toString().toLowerCase(Locale.ROOT));
    }

    private static ParsedRow parseMobRow(ProjectionList.Row row) {
        String title = row.title().trim();
        String note = "";
        String body = title;
        int paren = title.indexOf('（');
        if (paren > 0) {
            note = title.substring(paren).trim();
            body = title.substring(0, paren).trim();
        }
        int times = body.lastIndexOf('×');
        long count = 1;
        String mobId = body;
        if (times > 0) {
            mobId = body.substring(0, times).trim();
            try {
                count = Long.parseLong(body.substring(times + 1).trim());
            } catch (NumberFormatException ignored) {}
        }
        ItemStack icon = resolveEntityIcon(mobId);
        String disp = resolveEntityName(mobId);
        String badge = note.isEmpty() ? "§7生存不刷怪；创造粘贴可生成非 Boss 生物" : ("§a" + note);
        String sk = (disp + " " + mobId).toLowerCase(Locale.ROOT);
        return new ParsedRow(row, 3, mobId, icon, disp, null, null, badge, count,
                false, false, List.of(), sk);
    }

    private static boolean isContainerVehicle(String entityId) {
        return "minecraft:chest_minecart".equals(entityId)
                || "minecraft:chest_boat".equals(entityId)
                || "minecraft:hopper_minecart".equals(entityId);
    }

    private static int guessGridCapacity(String blockId) {
        if (!blockId.startsWith("minecraft:")) return 27;
        String path = blockId.substring(10);
        if (path.endsWith("shulker_box")) return 27;
        return switch (path) {
            case "furnace", "smoker", "blast_furnace" -> 3;
            case "hopper", "hopper_minecart", "brewing_stand" -> 5;
            case "chiseled_bookshelf" -> 6;
            case "dropper", "dispenser" -> 9;
            default -> 27;
        };
    }

    private void locateWorldPos(BlockPos worldPos, String label) {
        Minecraft mc = Minecraft.getInstance();
        ClientState state = ClientState.get();
        state.nearestProjectionTarget = worldPos.immutable();
        state.nearestProjectionTargetUntilMs = System.currentTimeMillis() + 30_000L;
        if (mc.player != null) {
            BlockPos pPos = mc.player.blockPosition();
            int dx = worldPos.getX() - pPos.getX();
            int dy = worldPos.getY() - pPos.getY();
            int dz = worldPos.getZ() - pPos.getZ();
            int dist = (int) Math.round(Math.sqrt((double) dx * dx + (double) dy * dy + (double) dz * dz));
            String dir = (dz < -2 ? "北" : (dz > 2 ? "南" : "")) + (dx > 2 ? "东" : (dx < -2 ? "西" : ""));
            if (dir.isEmpty()) dir = dy >= 0 ? "正上方" : "正下方";
            state.showToast("§b已透视定位「" + label + "」(" + worldPos.toShortString()
                    + ") · " + dir + " 约 " + dist + " 格（持续 30 秒）", false);
        }
        minecraft.setScreen(null);
    }

    private void refreshVisibleRows() {
        List<ParsedRow> src = parsedByTab[tab];
        String q = searchQuery.trim().toLowerCase(Locale.ROOT);
        List<ParsedRow> out = new ArrayList<>(src.size());
        for (ParsedRow r : src) {
            if (tab == 0 && hideEmptyContainers && r.emptyContainer()) continue;
            if (!q.isEmpty() && !r.searchKey().contains(q)) continue;
            out.add(r);
        }
        visibleRows = out;
    }

    private Button addBtn(String text, int left, int top, int width, int height, Runnable action) {
        return addRenderableWidget(Button.builder(Component.literal(text), b -> action.run())
                .bounds(left, top, width, height).build());
    }

    @Override
    protected void init() {
        clearWidgets();
        w = Math.min(460, width - 16);
        h = Math.min(340, height - 12);
        x = (width - w) / 2;
        y = (height - h) / 2;

        // 4 section tabs with live counts
        int tabStep = (w - 16) / 4;
        for (int i = 0; i < 4; i++) {
            final int idx = i;
            int cnt = i == 0 && hideEmptyContainers
                    ? (int) parsedByTab[0].stream().filter(r -> !r.emptyContainer()).count()
                    : parsedByTab[i].size();
            String label = (tab == i ? "§b" : "§7") + SECTIONS[i] + " (" + cnt + ")";
            addBtn(label, x + 8 + tabStep * i, y + 22, tabStep - 3, 18, () -> {
                selected = null;
                tab = idx;
                offset = 0;
                init();
            });
        }

        if (selected != null) {
            initDetailWidgets();
            return;
        }

        // Toolbar: search box + hide-empty toggle (for Container tab)
        int filterW = (tab == 0) ? 104 : 0;
        int searchW = w - 16 - (filterW > 0 ? filterW + 4 : 0);
        searchBox = new EditBox(font, x + 8, y + 44, searchW, 16, Component.literal("搜索名称/物品/坐标"));
        searchBox.setValue(searchQuery);
        searchBox.setHint(Component.literal("§7搜索中文名、物品或坐标..."));
        searchBox.setResponder(s -> {
            if (!s.equals(searchQuery)) {
                searchQuery = s;
                offset = 0;
                refreshVisibleRows();
                rebuildRowButtons();
            }
        });
        addRenderableWidget(searchBox);

        if (tab == 0) {
            addBtn(hideEmptyContainers ? "§a仅看有物品✓" : "§7含空容器",
                    x + 8 + searchW + 4, y + 43, filterW, 18, () -> {
                        hideEmptyContainers = !hideEmptyContainers;
                        offset = 0;
                        init();
                    });
        }

        refreshVisibleRows();
        int listTop = y + 76;
        int listH = h - 108;
        pageSize = Math.max(1, listH / ROW_H);
        offset = Math.max(0, Math.min(offset, Math.max(0, ((visibleRows.size() - 1) / pageSize) * pageSize)));

        rebuildRowActionButtons(listTop);

        // Footer pagination & back button
        addBtn("上一页", x + 8, y + h - 24, 52, 18, () -> {
            offset = Math.max(0, offset - pageSize);
            init();
        }).active = offset > 0;
        addBtn("下一页", x + 64, y + h - 24, 52, 18, () -> {
            offset += pageSize;
            init();
        }).active = offset + pageSize < visibleRows.size();
        addBtn("返回材料", x + w - 76, y + h - 24, 68, 18, () -> minecraft.setScreen(parent));
    }

    private void rebuildRowButtons() {
        // Keep searchBox focus intact by rebuilding full layout on search change only cleanly
        int listTop = y + 76;
        pageSize = Math.max(1, (h - 108) / ROW_H);
        offset = Math.max(0, Math.min(offset, Math.max(0, ((visibleRows.size() - 1) / pageSize) * pageSize)));
        String cur = searchQuery;
        init();
        if (searchBox != null) {
            searchBox.setValue(cur);
            setInitialFocus(searchBox);
        }
    }

    private void rebuildRowActionButtons(int listTop) {
        int end = Math.min(visibleRows.size(), offset + pageSize);
        for (int i = offset; i < end; i++) {
            ParsedRow r = visibleRows.get(i);
            int ry = listTop + (i - offset) * ROW_H + 3;
            int rightEdge = x + w - 10;

            if (r.worldPos() != null) {
                addBtn("§b定位", rightEdge - 36, ry, 36, 18, () -> locateWorldPos(r.worldPos(), r.displayName()));
                rightEdge -= 40;
            }
            if ((r.section() == 0 || r.section() == 2) && !r.slots().isEmpty()) {
                String lbl = (r.section() == 0 || isContainerVehicle(r.entityOrBlockId())) ? "槽位" : "详情";
                addBtn(lbl, rightEdge - 38, ry, 38, 18, () -> {
                    selected = r;
                    savedOffset = offset;
                    detailOffset = 0;
                    prepareDetailGrid(r);
                    init();
                });
            }
        }
    }

    private boolean useSlotGridDetail(ParsedRow r) {
        if (r == null || r.needsCheck()) return false;
        if (r.section() == 0) return true;
        if (r.section() == 2 && isContainerVehicle(r.entityOrBlockId())) {
            for (ParsedSlot ps : r.slots()) {
                if (!ps.label().startsWith("槽 ") || ps.slotIndex() < 0 || ps.slotIndex() >= gridCapacity) {
                    return false;
                }
            }
            return true;
        }
        return false;
    }

    private void prepareDetailGrid(ParsedRow r) {
        selectedSlotMap.clear();
        gridCapacity = (r.section() == 0 || isContainerVehicle(r.entityOrBlockId()))
                ? guessGridCapacity(r.entityOrBlockId())
                : Math.max(6, r.slots().size());
        for (ParsedSlot ps : r.slots()) {
            if (ps.slotIndex() >= 0) {
                selectedSlotMap.put(ps.slotIndex(), ps);
            }
        }
    }

    private void initDetailWidgets() {
        detailPageSize = Math.max(1, (h - 106) / 22);
        if (selected != null && selected.worldPos() != null) {
            addBtn("§b3D 透视定位此目标", x + w - 122, y + 44, 114, 18,
                    () -> locateWorldPos(selected.worldPos(), selected.displayName()));
        }
        if (selected != null && !useSlotGridDetail(selected)) {
            int total = selected.slots().size();
            int maxOff = Math.max(0, total - detailPageSize);
            detailOffset = Math.max(0, Math.min(detailOffset, maxOff));
            if (total > detailPageSize) {
                addBtn("上一页", x + 8, y + h - 24, 52, 18, () -> {
                    detailOffset = Math.max(0, detailOffset - detailPageSize);
                    init();
                }).active = detailOffset > 0;
                addBtn("下一页", x + 64, y + h - 24, 52, 18, () -> {
                    detailOffset = Math.min(maxOff, detailOffset + detailPageSize);
                    init();
                }).active = detailOffset + detailPageSize < total;
            }
        }
        addBtn("返回列表", x + w - 76, y + h - 24, 68, 18, () -> {
            selected = null;
            offset = savedOffset;
            init();
        });
    }

    @Override
    public boolean mouseScrolled(double mx, double my, double delta) {
        if (selected != null && !useSlotGridDetail(selected) && selected.slots().size() > detailPageSize) {
            int total = selected.slots().size();
            int maxOff = Math.max(0, total - detailPageSize);
            int step = Math.max(1, Math.min(3, detailPageSize));
            int next = Math.max(0, Math.min(maxOff, detailOffset + (delta < 0 ? step : -step)));
            if (next != detailOffset) {
                detailOffset = next;
                init();
                return true;
            }
            return true;
        }
        if (selected == null && !visibleRows.isEmpty()) {
            int maxOff = Math.max(0, ((visibleRows.size() - 1) / pageSize) * pageSize);
            int next = offset + (delta < 0 ? pageSize : -pageSize);
            next = Math.max(0, Math.min(maxOff, next));
            if (next != offset) {
                offset = next;
                init();
                return true;
            }
        }
        return super.mouseScrolled(mx, my, delta);
    }

    private String buildStatusBanner() {
        if (!data.limited() && infoNotices.isEmpty()) {
            return switch (tab) {
                case 0 -> "§7已按世界坐标换算 · 点击「槽位」查看格子图标 · 点击「定位」3D 透视指引";
                case 1 -> "§7已合并全部扫描容器与实体携带物 · 按完整 NBT/附魔分组统计";
                case 2 -> "§7展示框、盔甲架、画、矿车、船等装饰/载具实体，支持 3D 定位";
                default -> "§7统计蓝图中的生物种类与数量（生存不刷怪；创造粘贴生成非 Boss 生物，有主宠物自动认主）";
            };
        }
        List<String> reasons = new ArrayList<>();
        if (!ClientState.get().missingBlocks.isEmpty()) {
            reasons.add("含 " + ClientState.get().missingBlocks.size() + " 种未安装模组方块");
        }
        reasons.addAll(infoNotices);
        if (reasons.isEmpty()) {
            reasons.add("部分超长或未知数据已跳过，请以原蓝图为准");
        }
        return "§e提示: " + String.join(" · ", reasons);
    }

    @Override
    public void render(GuiGraphics g, int mx, int my, float delta) {
        hoveredTooltipText = null;
        g.fill(x, y, x + w, y + h, 0xEC141E2B);
        g.renderOutline(x, y, w, h, 0xFF47698A);
        g.drawCenteredString(font, "§f投影明细 · 图标视图与 3D 定位", width / 2, y + 7, 0xFFFFFF);

        if (selected != null) {
            renderDetailView(g, mx, my);
            super.render(g, mx, my, delta);
            renderWrappedHover(g, mx, my);
            return;
        }

        // Info banner
        String banner = buildStatusBanner();
        int bannerY = y + 63;
        g.drawString(font, font.plainSubstrByWidth(banner, w - 18), x + 9, bannerY, 0xBAD4ED, false);
        if (mx >= x + 8 && mx < x + w - 8 && my >= bannerY - 1 && my <= bannerY + 10 && font.width(banner) > w - 18) {
            hoveredTooltipText = banner;
        }

        // Custom icon rows
        int listTop = y + 76;
        int end = Math.min(visibleRows.size(), offset + pageSize);
        if (visibleRows.isEmpty()) {
            String emptyHint;
            String q = searchQuery.trim();
            if (!q.isEmpty()) {
                emptyHint = "未找到匹配「" + q + "」的记录";
            } else if (tab == 0 && hideEmptyContainers && !parsedByTab[0].isEmpty()) {
                emptyHint = "当前蓝图全部 " + parsedByTab[0].size() + " 个容器均为空库存（点右上角「含空容器」可查看）";
            } else {
                emptyHint = "该分类下无匹配记录";
            }
            g.drawCenteredString(font, emptyHint, width / 2, listTop + 28, 0xE1D9AA);
        }

        for (int i = offset; i < end; i++) {
            ParsedRow r = visibleRows.get(i);
            int ry = listTop + (i - offset) * ROW_H;
            boolean hov = mx >= x + 8 && mx < x + w - 8 && my >= ry && my < ry + ROW_H - 2;
            g.fill(x + 8, ry, x + w - 8, ry + ROW_H - 2, hov ? 0xCC24384E : 0xAA1A2838);
            g.renderOutline(x + 8, ry, w - 16, ROW_H - 2, hov ? 0xFF66D4EE : 0x553A5672);

            // Real item/block/egg icon
            g.renderItem(r.icon(), x + 12, ry + 3);

            int textX = x + 32;
            if (r.section() == 0 || r.section() == 2) {
                String coord = r.worldPos() != null ? (" §7(" + r.worldPos().toShortString() + ")") : "";
                String titleStr = "§f" + r.displayName() + coord;
                g.drawString(font, font.plainSubstrByWidth(titleStr, 178), textX, ry + 3, 0xFFFFFF, false);
                g.drawString(font, r.badge(), textX, ry + 13, 0xB8D0E4, false);

                // Preview up to 5 item icons inside this container/entity!
                int previewX = x + 216;
                int shownIcons = 0;
                for (ParsedSlot ps : r.slots()) {
                    if (ps.icon().isEmpty()) continue;
                    if (shownIcons >= 5) break;
                    int ix = previewX + shownIcons * 18;
                    if (ix + 18 > x + w - 92) break;
                    g.renderItem(ps.icon(), ix, ry + 3);
                    g.renderItemDecorations(font, ps.icon(), ix, ry + 3);
                    if (mx >= ix && mx < ix + 16 && my >= ry + 3 && my < ry + 19) {
                        hoveredTooltipText = "§f" + ps.displayName() + " §a×" + ps.count()
                                + (ps.extraNote().isEmpty() ? "" : ("\n§7标记: " + ps.extraNote()))
                                + "\n§8" + ps.label() + " · " + ps.itemId();
                    }
                    shownIcons++;
                }
            } else if (r.section() == 1) {
                String countStr = "§e×" + r.totalCount()
                        + (r.totalCount() >= 64 ? (" §7(" + ClientProjection.formatStackCount((int) Math.min(Integer.MAX_VALUE, r.totalCount())) + ")") : "");
                g.drawString(font, r.badge() + " §f" + font.plainSubstrByWidth(r.displayName(), w - 185), textX, ry + 7, 0xFFFFFF, false);
                int cw = font.width(countStr);
                g.drawString(font, countStr, x + w - 14 - cw, ry + 7, 0xFFE68A, false);
                if (hov) {
                    hoveredTooltipText = r.badge() + " §f" + r.displayName() + "\n§e总需求: " + r.totalCount() + " 件\n§8" + r.entityOrBlockId();
                }
            } else {
                String countStr = "§e×" + r.totalCount();
                g.drawString(font, "§f" + r.displayName() + "  " + countStr, textX, ry + 3, 0xFFFFFF, false);
                g.drawString(font, font.plainSubstrByWidth(r.badge(), w - 52), textX, ry + 13, 0xA8C0D6, false);
                if (hov) {
                    hoveredTooltipText = "§f" + r.displayName() + " §e×" + r.totalCount() + "\n" + r.badge() + "\n§8" + r.entityOrBlockId();
                }
            }
        }

        // Page counter
        int curPage = (offset / pageSize) + 1;
        int totalPages = Math.max(1, (visibleRows.size() + pageSize - 1) / pageSize);
        g.drawString(font, "第 " + curPage + " / " + totalPages + " 页（共 " + visibleRows.size() + " 条）",
                x + 124, y + h - 19, 0xD8E8F8, false);

        super.render(g, mx, my, delta);
        renderWrappedHover(g, mx, my);
    }

    private void renderDetailView(GuiGraphics g, int mx, int my) {
        ParsedRow r = selected;
        g.renderItem(r.icon(), x + 12, y + 45);
        String coord = r.worldPos() != null ? ("  §b世界坐标: " + r.worldPos().toShortString()) : "";
        g.drawString(font, "§f" + r.displayName() + coord, x + 34, y + 46, 0xFFFFFF, false);
        g.drawString(font, r.badge() + "  §8(" + r.entityOrBlockId() + ")", x + 34, y + 57, 0xA8C4DC, false);

        // Visual Minecraft-style slot grid for containers and container vehicles (chest minecart/boat, hopper minecart)
        if (useSlotGridDetail(r)) {
            int cols = gridCapacity <= 3 ? 3 : (gridCapacity <= 5 ? 5 : (gridCapacity == 6 ? 3 : (gridCapacity == 9 ? 3 : 9)));
            int cell = 22;
            int gridW = cols * cell;
            int startX = x + (w - gridW) / 2;
            int startY = y + 82;

            g.drawCenteredString(font, "§7槽位布局（悬停格子查看详情）", width / 2, startY - 12, 0xB8D0E4);
            for (int idx = 0; idx < gridCapacity; idx++) {
                int col = idx % cols;
                int row = idx / cols;
                int sx = startX + col * cell;
                int sy = startY + row * cell;
                ParsedSlot ps = selectedSlotMap.get(idx);
                boolean hov = mx >= sx && mx < sx + 20 && my >= sy && my < sy + 20;
                g.fill(sx, sy, sx + 20, sy + 20, hov ? 0xDD32506E : (ps != null ? 0xCC1E3246 : 0x88131E2A));
                g.renderOutline(sx, sy, 20, 20, hov ? 0xFF66E2FF : (ps != null ? 0xFF567E9E : 0x663A5066));
                if (ps != null && !ps.icon().isEmpty()) {
                    g.renderItem(ps.icon(), sx + 2, sy + 2);
                    g.renderItemDecorations(font, ps.icon(), sx + 2, sy + 2);
                    if (hov) {
                        hoveredTooltipText = "§f" + ps.displayName() + " §a×" + ps.count()
                                + (ps.extraNote().isEmpty() ? "" : ("\n§e附加特征: " + ps.extraNote()))
                                + "\n§7槽位 #" + idx + " · " + ps.itemId();
                    }
                } else if (hov) {
                    hoveredTooltipText = "§7槽位 #" + idx + "（空）";
                }
            }
            return;
        }

        // Paginated & scrollable list view for entity equipment, large cargos, or needs-check containers
        int ly = y + 76;
        int total = r.slots().size();
        int end = Math.min(total, detailOffset + detailPageSize);
        for (int i = detailOffset; i < end && ly + 20 < y + h - 28; i++) {
            ParsedSlot ps = r.slots().get(i);
            boolean hov = mx >= x + 12 && mx < x + w - 12 && my >= ly && my < ly + 20;
            g.fill(x + 12, ly, x + w - 12, ly + 20, hov ? 0xCC24384E : 0xAA1A2838);
            if (!ps.icon().isEmpty()) {
                g.renderItem(ps.icon(), x + 15, ly + 2);
                String line = "§7[" + ps.label() + "] §f" + ps.displayName() + " §e×" + ps.count()
                        + (ps.extraNote().isEmpty() ? "" : (" §7" + ps.extraNote()));
                g.drawString(font, font.plainSubstrByWidth(line, w - 54), x + 36, ly + 6, 0xFFFFFF, false);
                if (hov) {
                    hoveredTooltipText = "§f" + ps.displayName() + " §a×" + ps.count()
                            + (ps.extraNote().isEmpty() ? "" : ("\n§e附加特征: " + ps.extraNote()))
                            + "\n§7" + ps.label() + " · " + ps.itemId();
                }
            } else {
                g.drawString(font, font.plainSubstrByWidth("§e" + ps.rawLine(), w - 36), x + 18, ly + 6, 0xFFE080, false);
                if (hov) hoveredTooltipText = ps.rawLine();
            }
            ly += 22;
        }
        if (total > detailPageSize) {
            int firstShown = detailOffset + 1;
            int lastShown = Math.min(total, detailOffset + detailPageSize);
            g.drawString(font, "第 " + firstShown + "-" + lastShown + " / 共 " + total + " 项（滚轮/翻页）",
                    x + 124, y + h - 19, 0xD8E8F8, false);
        }
    }

    private void renderWrappedHover(GuiGraphics g, int mx, int my) {
        if (hoveredTooltipText == null || hoveredTooltipText.isEmpty()) return;
        int room = Math.max(mx - 17, width - mx - 17);
        int max = Math.max(120, Math.min(240, room));
        List<String> wrapped = ChineseTooltipWrap.wrap(hoveredTooltipText, max, font::width);
        List<FormattedCharSequence> seqs = new ArrayList<>(wrapped.size());
        for (String s : wrapped) seqs.add(Component.literal(s).getVisualOrderText());
        if (!seqs.isEmpty()) g.renderTooltip(font, seqs, mx, my);
    }

    @Override
    public void tick() {
        if (ClientProjection.get().contents != data) minecraft.setScreen(null);
    }

    @Override
    public void onClose() {
        if (selected != null) {
            selected = null;
            offset = savedOffset;
            init();
        } else {
            minecraft.setScreen(parent);
        }
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
