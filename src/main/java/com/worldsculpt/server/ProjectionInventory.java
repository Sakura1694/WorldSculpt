package com.worldsculpt.server;

import com.worldsculpt.common.ProjectionList;
import com.worldsculpt.common.ProjectionList.Row;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.*;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.state.BlockState;
import java.util.*;

/** Read-only planning summary. Never instantiate a block entity, open a loot table or send raw tags. */
public final class ProjectionInventory {
    private final List<Row> rows = new ArrayList<>();
    private final Map<CompoundTag,Integer> variants = new HashMap<>();
    private final Map<String,Long> totals = new LinkedHashMap<>();
    private final Map<String,Integer> mobs = new TreeMap<>();
    private int lines;
    private boolean limited;

    private static int capacity(String id) {
        if (!id.startsWith("minecraft:")) return -1;
        String path = id.substring(10);
        if (path.endsWith("shulker_box")) return 27;
        return switch(path) {
            case "chest","trapped_chest","barrel","chest_boat","chest_minecart" -> 27;
            case "hopper","hopper_minecart","brewing_stand" -> 5;
            case "dropper","dispenser" -> 9;
            case "furnace","smoker","blast_furnace" -> 3;
            case "chiseled_bookshelf" -> 6;
            default -> -1;
        };
    }

    private void add(int section, String label, List<String> detail) {
        if (rows.size() >= ProjectionList.MAX_ROWS || lines + detail.size() > ProjectionList.MAX_LINES) {
            limited = true;
            return;
        }
        rows.add(new Row(section,label,List.copyOf(detail)));
        lines += detail.size();
    }

    private void item(List<String> detail, String slot, CompoundTag t, boolean carried) {
        String id = t.getString("id");
        int count = t.getInt("Count");
        if (count <= 0 || !t.contains("Count",Tag.TAG_ANY_NUMERIC) || id.length()>180
                || ResourceLocation.tryParse(id)==null || id.equals("minecraft:air")) {
            detail.add(slot+"  未知物品或数量");
            return;
        }
        CompoundTag key = t.copy();
        key.remove("Slot");
        key.remove("Count");
        boolean tagged = key.size()>1;
        int variant = variants.computeIfAbsent(key, k -> variants.size()+1);
        String name = id + (tagged ? " #"+variant : "") + (id.endsWith("shulker_box") ? " 整盒" : "");
        detail.add(slot+"  "+name+" ×"+count);
        totals.merge((carried ? "携带 " : "装填 ")+name,(long)count,Long::sum);
    }

    private void inventory(List<String> detail, CompoundTag data, int capacity, boolean carried) {
        if (data == null || data.contains("LootTable") || data.contains("ForgeCaps") || capacity<0
                || !data.contains("Items",Tag.TAG_LIST) || !(data.get("Items") instanceof ListTag items)
                || (!items.isEmpty() && items.getElementType()!=Tag.TAG_COMPOUND) || items.size()>capacity) {
            detail.add("库存未知，请手动核对");
            return;
        }
        boolean[] occupied = new boolean[capacity];
        for (int i=0;i<items.size();i++) {
            CompoundTag t = items.getCompound(i);
            int slot = t.getInt("Slot");
            if (!t.contains("Slot",Tag.TAG_ANY_NUMERIC) || slot<0 || slot>=capacity || occupied[slot]) {
                detail.add("槽位冲突或越界，库存未知");
                return;
            }
            occupied[slot] = true;
        }
        if (items.isEmpty()) detail.add("空库存");
        for (int i=0;i<items.size();i++) {
            var it=items.getCompound(i);
            item(detail,"槽 "+it.getInt("Slot"),it,carried);
        }
    }

    private void block(SculptClipboard cb, BlockState state, BlockPos p) {
        String id = BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
        CompoundTag t = cb.getBlockEntities().get(p);
        int cap = capacity(id);
        if (cap<0 && id.startsWith("minecraft:") && (t==null || !(t.contains("Items") || t.contains("LootTable") || t.contains("ForgeCaps")))) return;
        if (id.length()>180) { limited=true; return; }
        List<String> detail = new ArrayList<>();
        inventory(detail,t!=null && BlueprintPlacement.validType(state,t) ? t : null,cap,false);
        add(0,id+"  @ "+p.toShortString(),detail);
    }

    private void entity(SculptClipboard.SavedEntity entity) {
        CompoundTag t = entity.nbt();
        String id=t.getString("id");
        if (id.length()>180) { limited=true; return; }
        if (!BlueprintEntities.placeable(id)) { mobs.merge(id,1,Integer::sum); return; }
        List<String> detail = new ArrayList<>();
        if (capacity(id)>0) inventory(detail,t,capacity(id),true);
        for (String field : List.of("Item","item"))
            if (t.contains(field,Tag.TAG_COMPOUND)) item(detail,"展示",t.getCompound(field),true);
        String[] names={"脚","腿","胸","头","主手","副手"};
        for (String field : List.of("ArmorItems","HandItems")) {
            ListTag equipment=t.getList(field,Tag.TAG_COMPOUND);
            int base=field.equals("ArmorItems") ? 0 : 4;
            if (equipment.size()>(base==0?4:2)) { detail.add("装备未知"); continue; }
            for (int i=0;i<equipment.size();i++)
                if (!equipment.getCompound(i).isEmpty()) item(detail,names[base+i],equipment.getCompound(i),true);
        }
        BlockPos pos=BlockPos.containing(entity.relX(),entity.relY(),entity.relZ());
        add(2,id+"  @ "+pos.toShortString(),detail);
    }

    public static ProjectionList summarize(SculptClipboard cb) {
        if (cb.sharedBlocksOnly) return ProjectionList.NONE;
        ProjectionInventory a=new ProjectionInventory();
        var palette=cb.getPaletteList();
        boolean[] hasData=new boolean[palette.size()];
        for(int i=0;i<hasData.length;i++) hasData[i]=palette.get(i).hasBlockEntity();
        for(int i=0;i<cb.getVolume() && !a.limited;i++) {
            int id=cb.getRawPaletteIndex(i);
            if (hasData[id]) a.block(cb,palette.get(id),new BlockPos(i%cb.sizeX,i/cb.sizeX/cb.sizeZ,i/cb.sizeX%cb.sizeZ));
        }
        // A missing mod may leave inventory NBT without a registered block in the palette.
        for (var entry : cb.getBlockEntities().entrySet()) {
            if (a.limited) break;
            var p = entry.getKey();
            if (cb.getBlock(p.getX(),p.getY(),p.getZ()).hasBlockEntity()) continue;
            String id=entry.getValue().getString("id");
            if (id.length()>180 || ResourceLocation.tryParse(id)==null) id="未知类型";
            a.add(0,id+"  @ "+p.toShortString(),List.of("缺少匹配的方块，库存未知"));
        }
        for(var e:cb.getEntities()) {
            if(a.limited) break;
            a.entity(e);
        }
        a.totals.forEach((k,n)->a.add(1,k+" ×"+n,List.of()));
        a.mobs.forEach((k,n)->a.add(3,k+" ×"+n,List.of()));
        return new ProjectionList(List.copyOf(a.rows),a.limited || cb.hasMissingBlocks());
    }
}
