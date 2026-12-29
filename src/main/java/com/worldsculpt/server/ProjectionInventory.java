package com.worldsculpt.server;

import com.worldsculpt.common.ProjectionList;
import com.worldsculpt.common.ProjectionList.Row;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.*;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.state.BlockState;

import java.util.*;

/**
 * Read-only planning summary. Never instantiate a block entity, open a loot table or send raw tags.
 *
 * Upgraded independent-section aggregation:
 * - Scans up to 16,384 containers and 16,384 entities completely for exact Item Totals & Mob Counts
 *   so large container arrays NEVER starve the Item Summary, Placeable Entities, or Mobs tabs.
 * - Prioritizes non-empty / needs-check containers over empty containers in Section 0.
 * - Preserves ProjectionList wire format v1 (MAX_ROWS=4096, MAX_LINES=8192) for full two-way compatibility.
 * - Emits explicit human-readable truncation / unscanned counts when limits are exceeded.
 */
public final class ProjectionInventory {
    public static final int MAX_SCAN_CONTAINERS = 16_384;
    public static final int MAX_SCAN_ENTITIES = 16_384;
    private static final int RESERVED_ENTITY_ROWS = 512;
    private static final int RESERVED_ENTITY_LINES = 1536;
    private static final int MAX_DETAIL_LINES_PER_CONTAINER = 54;

    private final List<Row> nonEmptyContainers = new ArrayList<>();
    private final List<Row> emptyContainers = new ArrayList<>();
    private final List<Row> entityRows = new ArrayList<>();
    private final Map<CompoundTag, Integer> variants = new HashMap<>();
    private final Map<String, Long> totals = new LinkedHashMap<>();
    private final Map<String, Integer> mobs = new TreeMap<>();
    private final Map<String, Integer> ownedMobs = new TreeMap<>();

    private int scannedContainers = 0;
    private int unscannedContainers = 0;
    private int scannedEntities = 0;
    private int unscannedEntities = 0;
    private boolean limited = false;

    private static int capacity(String id) {
        if (!id.startsWith("minecraft:")) return -1;
        String path = id.substring(10);
        if (path.endsWith("shulker_box")) return 27;
        return switch (path) {
            case "chest", "trapped_chest", "barrel", "chest_boat", "chest_minecart" -> 27;
            case "hopper", "hopper_minecart", "brewing_stand" -> 5;
            case "dropper", "dispenser" -> 9;
            case "furnace", "smoker", "blast_furnace" -> 3;
            case "chiseled_bookshelf" -> 6;
            default -> -1;
        };
    }

    private void item(List<String> detail, String slot, CompoundTag t, boolean carried) {
        String id = t.getString("id");
        int count = t.getInt("Count");
        if (count <= 0 || !t.contains("Count", Tag.TAG_ANY_NUMERIC) || id.length() > 180
                || ResourceLocation.tryParse(id) == null || id.equals("minecraft:air")) {
            detail.add(slot + "  未知物品或数量");
            return;
        }
        CompoundTag key = t.copy();
        key.remove("Slot");
        key.remove("Count");
        boolean tagged = key.size() > 1;
        int variant = variants.computeIfAbsent(key, k -> variants.size() + 1);
        String name = id + (tagged ? " #" + variant : "") + (id.endsWith("shulker_box") ? " 整盒" : "");
        detail.add(slot + "  " + name + " ×" + count);
        totals.merge((carried ? "携带 " : "装填 ") + name, (long) count, Long::sum);
    }

    private boolean inventory(List<String> detail, CompoundTag data, int capacity, boolean carried) {
        if (data == null || data.contains("LootTable") || data.contains("ForgeCaps") || capacity < 0
                || !data.contains("Items", Tag.TAG_LIST) || !(data.get("Items") instanceof ListTag items)
                || (!items.isEmpty() && items.getElementType() != Tag.TAG_COMPOUND) || items.size() > capacity) {
            detail.add("库存未知，请手动核对");
            return false; // non-empty / needs attention
        }
        boolean[] occupied = new boolean[capacity];
        for (int i = 0; i < items.size(); i++) {
            CompoundTag t = items.getCompound(i);
            int slot = t.getInt("Slot");
            if (!t.contains("Slot", Tag.TAG_ANY_NUMERIC) || slot < 0 || slot >= capacity || occupied[slot]) {
                detail.add("槽位冲突或越界，库存未知");
                return false;
            }
            occupied[slot] = true;
        }
        if (items.isEmpty()) {
            detail.add("空库存");
            return true;
        }
        for (int i = 0; i < items.size(); i++) {
            var it = items.getCompound(i);
            item(detail, "槽 " + it.getInt("Slot"), it, carried);
        }
        return false;
    }

    private void block(SculptClipboard cb, BlockState state, BlockPos p) {
        String id = BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
        CompoundTag t = cb.getBlockEntities().get(p);
        int cap = capacity(id);
        if (cap < 0 && id.startsWith("minecraft:")
                && (t == null || !(t.contains("Items") || t.contains("LootTable") || t.contains("ForgeCaps")))) {
            return;
        }
        if (scannedContainers >= MAX_SCAN_CONTAINERS) {
            unscannedContainers++;
            limited = true;
            return;
        }
        scannedContainers++;
        if (id.length() > 180) {
            limited = true;
            return;
        }
        List<String> detail = new ArrayList<>();
        boolean isEmpty = inventory(detail, t != null && BlueprintPlacement.validType(state, t) ? t : null, cap, false);
        Row row = new Row(0, id + "  @ " + p.toShortString(), List.copyOf(detail));
        if (isEmpty) emptyContainers.add(row);
        else nonEmptyContainers.add(row);
    }

    private void entity(SculptClipboard.SavedEntity entity) {
        CompoundTag t = entity.nbt();
        if (t == null) return;
        String id = t.getString("id");
        if (id.length() > 180) {
            limited = true;
            return;
        }
        if (!BlueprintEntities.placeable(id)) {
            mobs.merge(id, 1, Integer::sum);
            if (BlueprintEntities.hasOwnerField(t)) {
                ownedMobs.merge(id, 1, Integer::sum);
            }
            return;
        }
        if (scannedEntities >= MAX_SCAN_ENTITIES) {
            unscannedEntities++;
            limited = true;
            return;
        }
        scannedEntities++;
        List<String> detail = new ArrayList<>();
        if (capacity(id) > 0) inventory(detail, t, capacity(id), true);
        for (String field : List.of("Item", "item")) {
            if (t.contains(field, Tag.TAG_COMPOUND)) item(detail, "展示", t.getCompound(field), true);
        }
        String[] names = {"脚", "腿", "胸", "头", "主手", "副手"};
        for (String field : List.of("ArmorItems", "HandItems")) {
            ListTag equipment = t.getList(field, Tag.TAG_COMPOUND);
            int base = field.equals("ArmorItems") ? 0 : 4;
            if (equipment.size() > (base == 0 ? 4 : 2)) {
                detail.add("装备未知");
                continue;
            }
            for (int i = 0; i < equipment.size(); i++) {
                if (!equipment.getCompound(i).isEmpty()) item(detail, names[base + i], equipment.getCompound(i), true);
            }
        }
        String coord = Double.toString(entity.relX()) + ", " + Double.toString(entity.relY()) + ", " + Double.toString(entity.relZ());
        entityRows.add(new Row(2, id + "  @ " + coord, List.copyOf(detail)));
    }

    public static ProjectionList summarize(SculptClipboard cb) {
        if (cb.sharedBlocksOnly) return ProjectionList.NONE;
        ProjectionInventory a = new ProjectionInventory();
        var palette = cb.getPaletteList();
        boolean[] hasData = new boolean[palette.size()];
        for (int i = 0; i < hasData.length; i++) hasData[i] = palette.get(i).hasBlockEntity();

        long vol = cb.getVolume();
        int sx = cb.sizeX, sz = cb.sizeZ;
        int area = sx * sz;
        for (int i = 0; i < vol; i++) {
            int pid = cb.getRawPaletteIndex(i);
            if (hasData[pid]) {
                int x = i % sx;
                int z = (i / sx) % sz;
                int y = i / area;
                a.block(cb, palette.get(pid), new BlockPos(x, y, z));
            }
        }

        // A missing mod may leave inventory NBT without a registered block in the palette.
        for (var entry : cb.getBlockEntities().entrySet()) {
            var p = entry.getKey();
            if (cb.getBlock(p.getX(), p.getY(), p.getZ()).hasBlockEntity()) continue;
            if (a.scannedContainers >= MAX_SCAN_CONTAINERS) {
                a.unscannedContainers++;
                a.limited = true;
                continue;
            }
            a.scannedContainers++;
            String id = entry.getValue().getString("id");
            if (id.length() > 180 || ResourceLocation.tryParse(id) == null) id = "未知类型";
            a.nonEmptyContainers.add(new Row(0, id + "  @ " + p.toShortString(), List.of("缺少匹配的方块，库存未知")));
        }

        for (var e : cb.getEntities()) {
            a.entity(e);
        }
        int truncatedEntities = cb.getTruncatedEntityCount();
        if (truncatedEntities > 0) {
            a.limited = true;
        }

        // Assemble final rows with guaranteed independent budgets so containers NEVER starve Items/Entities/Mobs!
        List<Row> finalRows = new ArrayList<>();
        int usedLines = 0;

        // 1. Item Summary (section 1) — always emitted first (0 detail lines each)
        List<Row> itemRows = new ArrayList<>(a.totals.size());
        a.totals.forEach((k, n) -> itemRows.add(new Row(1, k + " ×" + n, List.of())));
        int maxItemRows = Math.min(itemRows.size(), 1024);
        for (int i = 0; i < maxItemRows; i++) {
            finalRows.add(itemRows.get(i));
        }
        if (itemRows.size() > maxItemRows) a.limited = true;

        // 2. Mobs (section 3) — always emitted completely (0 detail lines each)
        List<Row> mobRows = new ArrayList<>(a.mobs.size());
        a.mobs.forEach((k, n) -> {
            int owned = a.ownedMobs.getOrDefault(k, 0);
            String suffix = owned > 0 ? ("（含 " + owned + " 只有主生物，创造粘贴自动认主）") : "";
            mobRows.add(new Row(3, k + " ×" + n + suffix, List.of()));
        });
        int maxMobRows = Math.min(mobRows.size(), 512);
        for (int i = 0; i < maxMobRows; i++) {
            finalRows.add(mobRows.get(i));
        }
        if (mobRows.size() > maxMobRows) a.limited = true;

        // 3. Placeable Entities (section 2) — dedicated reserved budget
        int entityRowsAdded = 0;
        int entityLinesAdded = 0;
        int omittedEntities = 0;
        for (Row r : a.entityRows) {
            if (entityRowsAdded < RESERVED_ENTITY_ROWS
                    && finalRows.size() + 1 < ProjectionList.MAX_ROWS
                    && entityLinesAdded + r.lines().size() <= RESERVED_ENTITY_LINES
                    && usedLines + r.lines().size() <= ProjectionList.MAX_LINES) {
                finalRows.add(r);
                entityRowsAdded++;
                entityLinesAdded += r.lines().size();
                usedLines += r.lines().size();
            } else {
                omittedEntities++;
                a.limited = true;
            }
        }

        // 4. Containers (section 0) — reserve 1 row for optional summary notice; non-empty containers ALWAYS first!
        int containerRowCap = ProjectionList.MAX_ROWS - finalRows.size() - 1;
        int containerLineCap = ProjectionList.MAX_LINES - usedLines;
        int omittedNonEmpty = 0;
        int omittedEmpty = 0;
        int addedContainers = 0;
        int addedContainerLines = 0;

        for (Row r : a.nonEmptyContainers) {
            int l = Math.min(r.lines().size(), MAX_DETAIL_LINES_PER_CONTAINER);
            if (addedContainers < containerRowCap && addedContainerLines + l <= containerLineCap) {
                List<String> lines = r.lines().size() > MAX_DETAIL_LINES_PER_CONTAINER
                        ? r.lines().subList(0, MAX_DETAIL_LINES_PER_CONTAINER) : r.lines();
                finalRows.add(new Row(0, r.title(), List.copyOf(lines)));
                addedContainers++;
                addedContainerLines += lines.size();
            } else {
                omittedNonEmpty++;
                a.limited = true;
            }
        }
        for (Row r : a.emptyContainers) {
            int l = r.lines().size();
            if (addedContainers < containerRowCap && addedContainerLines + l <= containerLineCap) {
                finalRows.add(r);
                addedContainers++;
                addedContainerLines += l;
            } else {
                omittedEmpty++;
                a.limited = true;
            }
        }

        // Emit explicit, player-friendly diagnostic summary row if anything was omitted/unscanned
        if (a.unscannedContainers > 0 || omittedNonEmpty > 0 || omittedEmpty > 0
                || a.unscannedEntities > 0 || omittedEntities > 0 || truncatedEntities > 0) {
            List<String> notes = new ArrayList<>();
            if (a.unscannedContainers > 0) notes.add("超出扫描上限，另有 " + a.unscannedContainers + " 个容器未扫描");
            if (omittedNonEmpty > 0) notes.add("另有 " + omittedNonEmpty + " 个有物品容器未展开（物品汇总已完整统计）");
            if (omittedEmpty > 0) notes.add("已折叠 " + omittedEmpty + " 个空容器");
            if (truncatedEntities > 0) {
                notes.add("超出蓝图实体上限(" + SculptClipboard.MAX_SAVED_ENTITIES + ")，另有 " + truncatedEntities + " 个实体未载入/未保存");
            }
            if (a.unscannedEntities > 0 || omittedEntities > 0) {
                notes.add("另有 " + (a.unscannedEntities + omittedEntities) + " 个放置实体未展开");
            }
            if (finalRows.size() < ProjectionList.MAX_ROWS) {
                finalRows.add(new Row(0, "[清单说明] " + String.join("；", notes), List.of()));
            }
        }

        return new ProjectionList(List.copyOf(finalRows), a.limited || cb.hasMissingBlocks());
    }
}
