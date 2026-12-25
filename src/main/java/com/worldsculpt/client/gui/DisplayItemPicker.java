package com.worldsculpt.client.gui;

import com.worldsculpt.client.ItemContours;
import com.worldsculpt.client.PinyinHelper;
import com.worldsculpt.network.C2SActionPacket;
import com.worldsculpt.network.SculptNetwork;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

final class DisplayItemPicker extends Screen {
    private record Entry(ItemStack stack, String id, String name, String[][] syllables) {}
    private record Match(Entry entry, int score) {}
    private final Screen parent;
    private final List<Entry> all = new ArrayList<>();
    private List<Entry> matches = List.of();
    private int left, top, rows, offset;
    private String query = "";

    DisplayItemPicker(Screen parent) {
        super(Component.literal("选择物品 · 点击创建展示实体"));
        this.parent = parent;
    }

    static void spawn(ItemStack stack, boolean fromList) {
        CompoundTag tag = new CompoundTag();
        tag.putString("op", "spawn_item");
        if (fromList) tag.putString("itemId",BuiltInRegistries.ITEM.getKey(stack.getItem()).toString());
        tag.putBoolean("asItem",Screen.hasShiftDown());
        ItemContours.attach(tag,stack);
        SculptNetwork.sendToServer(new C2SActionPacket(C2SActionPacket.ActionType.DISPLAY_ENTITY_OP,tag));
    }

    @Override protected void init() {
        rows = Math.max(1,Math.min(9,(height-90)/22));
        left = (width-220)/2;
        top = (height-rows*22)/2;
        if (all.isEmpty()) {
            PinyinHelper.ensureLoaded();
            for (var item : BuiltInRegistries.ITEM) {
                var stack = item.getDefaultInstance();
                if (stack.isEmpty() || !stack.isItemEnabled(minecraft.level.enabledFeatures())) continue;
                var name = PinyinHelper.lower(stack.getHoverName().getString());
                all.add(new Entry(stack,BuiltInRegistries.ITEM.getKey(item).toString(),name,PinyinHelper.toSyllableOptions(name)));
            }
        }
        var input = new EditBox(font,left,top-23,220,18,Component.literal("搜索物品"));
        input.setHint(Component.literal("名称 / 拼音 / ID / @mod"));
        input.setValue(query);
        input.setResponder(this::search);
        search(query);
        addRenderableWidget(input);
        setInitialFocus(input);
        addRenderableWidget(Button.builder(Component.literal("返回"),b->onClose())
                .bounds(left+160,top+rows*22+5,60,18).build());
    }

    private void search(String value) {
        query = value;
        String key = PinyinHelper.lower(value.trim());
        matches = all.stream().map(e->new Match(e,PinyinHelper.matchScore(key,e.name,e.syllables,e.id)))
                .filter(m->m.score>0).sorted(Comparator.comparingInt(Match::score).reversed()).map(Match::entry).toList();
        offset = 0;
    }

    private int index(double x,double y) {
        if (x<left || x>=left+220 || y<top || y>=top+22*rows) return -1;
        int i = (offset+(int)(y-top)/22)*10 + (int)(x-left)/22;
        return i<matches.size() ? i : -1;
    }

    @Override public void render(GuiGraphics g,int mx,int my,float partial) {
        renderBackground(g);
        g.fill(left-7,top-43,left+227,top+22*rows+30,0xFA141E2D);
        g.drawString(font,title,left,top-37,0xFF86E6FF);
        int hover = index(mx,my);
        for (int slot=0; slot<rows*10 && offset*10+slot<matches.size(); slot++) {
            int i = offset*10+slot, x = left+slot%10*22, y = top+slot/10*22;
            g.fill(x,y,x+21,y+21,i==hover ? 0xFF355878 : 0xFF202F43);
            g.renderItem(matches.get(i).stack,x+2,y+2);
        }
        g.drawString(font,matches.size()+" 项 · 滚轮浏览",left,top+rows*22+10,0xFFAAC2DC);
        super.render(g,mx,my,partial);
        if (hover>=0) g.renderTooltip(font,matches.get(hover).stack,mx,my);
    }

    @Override public boolean mouseClicked(double x,double y,int button) {
        int i = index(x,y);
        if (button!=0 || i<0) return super.mouseClicked(x,y,button);
        spawn(matches.get(i).stack,true);
        onClose();
        return true;
    }

    @Override public boolean mouseScrolled(double x,double y,double delta) {
        offset = Math.max(0,Math.min((matches.size()+9)/10-rows,offset+(delta>0?-1:1)));
        return true;
    }

    @Override public void onClose() { minecraft.setScreen(parent); }
    @Override public boolean isPauseScreen() { return false; }
}
