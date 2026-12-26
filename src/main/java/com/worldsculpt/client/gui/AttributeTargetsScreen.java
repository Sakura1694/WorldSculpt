package com.worldsculpt.client.gui;

import com.worldsculpt.client.ClientState;
import com.worldsculpt.client.PinyinHelper;
import com.worldsculpt.network.S2CSelectionAttrsPacket.AttrBlockEntry;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/** Choosing targets is read-only. Only the editor's property controls submit edits. */
final class AttributeTargetsScreen extends Screen {
    private static final int COLS=7, CELL=36, ROW=32, WIDTH=276;
    private final BlockAttributeScreen parent;
    private final List<AttrBlockEntry> entries;
    private final Set<String> marked;
    private List<AttrBlockEntry> visible;
    private int x,y,rows,offset;
    private EditBox search;
    private Button apply;
    private boolean multiple;

    AttributeTargetsScreen(BlockAttributeScreen parent,List<AttrBlockEntry> entries, Set<String> selected) {
        super(Component.literal("选区内的方块"));
        this.parent=parent;
        this.entries=List.copyOf(entries);
        visible=this.entries;
        marked=new LinkedHashSet<>();
        for (var entry : entries) if (selected.contains(entry.blockId())) marked.add(entry.blockId());
        multiple=marked.size()>1;
    }

    private Button button(int x,int y,int width,String text,Runnable run) {
        return addRenderableWidget(Button.builder(Component.literal(text),b->run.run()).bounds(x,y,width,17).build());
    }
    @Override protected void init() {
        rows=Math.max(1,Math.min(7,(height-92)/ROW));
        x=(width-WIDTH)/2;
        y=(height-(ROW*rows+84))/2;
        String previous=search==null?"":search.getValue();
        search=addRenderableWidget(new EditBox(font,x+11,y+23,184,16,Component.literal("查找方块")));
        search.setHint(Component.literal("中文 / 拼音 / 首字母 / @模组"));
        search.setValue(previous);
        search.setResponder(this::filter);
        setInitialFocus(search);
        button(x+200,y+22,65,modeLabel(),()->{
            multiple=!multiple;
            rebuildWidgets();
        });
        int bottom=y+rows*ROW+61;
        button(x+10,bottom,54,"全部类型",()->choose(Set.of()));
        button(x+68,bottom,46,"清空",()->{marked.clear();apply.active=false;});
        button(x+118,bottom,50,"取消",this::onClose);
        apply=button(x+172,bottom,94,"使用勾选项",()->choose(marked));
        apply.active=!marked.isEmpty();
        offset=Math.min(offset,maxOffset());
    }
    private String modeLabel() { return multiple?"§a多选 ✓":"单选"; }
    private int maxOffset() { return Math.max(0,(visible.size()+COLS-1)/COLS-rows); }
    private void filter(String text) {
        String q=text.trim().toLowerCase(Locale.ROOT);
        offset=0;
        visible=q.isBlank()?entries:entries.stream().filter(e->{
            String id=e.blockId();
            if(q.startsWith("@")) return id.split(":",2)[0].contains(q.substring(1));
            String name=ClientState.getBlockDisplayName(id);
            String lower=name.toLowerCase(Locale.ROOT);
            return lower.contains(q) || id.contains(q)
                    || PinyinHelper.matchScore(q,lower,PinyinHelper.toSyllableOptions(name),id)>0;
        }).toList();
    }

    private void choose(Set<String> ids) {
        parent.setBatchTargets(ids);
        minecraft.setScreen(parent);
    }

    @Override public boolean mouseScrolled(double mx,double my,double delta) {
        offset=Math.max(0,Math.min(maxOffset(),offset-(int)Math.signum(delta)));
        return true;
    }
    private int cell(double mx,double my) {
        double dx=mx-x-10,dy=my-y-43;
        if(dx<0 || dx>=COLS*CELL || dy<0 || dy>=rows*ROW) return -1;
        int index=(offset+(int)dy/ROW)*COLS+(int)dx/CELL;
        return index<visible.size()?index:-1;
    }
    @Override public boolean mouseClicked(double mx,double my,int button) {
        int idx=cell(mx,my);
        if(idx<0 || button>1) return super.mouseClicked(mx,my,button);
        String id=visible.get(idx).blockId();
        if(!multiple && button==0 && !hasShiftDown()) choose(Set.of(id));
        else {
            if(!marked.add(id)) marked.remove(id);
            if(!multiple) { multiple=true; rebuildWidgets(); }
            apply.active=!marked.isEmpty();
        }
        return true;
    }

    @Override public boolean isPauseScreen() { return false; }
    @Override public void onClose() { minecraft.setScreen(parent); }
    @Override public void tick() { search.tick(); }
    @Override public void render(GuiGraphics g,int mx,int my,float pt) {
        int h=rows*ROW+84;
        g.fill(x,y,x+WIDTH,y+h,0xFA101925);
        g.renderOutline(x,y,WIDTH,h,0xFF466682);
        g.drawString(font,title,x+10,y+8,0xFF5AE2FF,false);
        String count="匹配 "+visible.size()+" / "+entries.size()+"   §a已选 "+marked.size();
        g.drawString(font,count,x+WIDTH-10-font.width(count),y+8,0xFFE0EBF7,false);
        int hovered=cell(mx,my);
        for(int k=0;k<rows*COLS && k+offset*COLS<visible.size();k++) {
            int index=k+offset*COLS,tx=x+10+k%COLS*CELL,ty=y+43+k/COLS*ROW;
            var e=visible.get(index);
            boolean on=marked.contains(e.blockId());
            g.fill(tx,ty,tx+CELL-2,ty+ROW-2,on?0xFF193D35:0xFF182435);
            g.renderOutline(tx,ty,CELL-2,ROW-2,hovered==index?0xFF65EBFF:on?0xFF58EF90:0xFF304259);
            ItemStack stack=ClientState.getBlockById(e.blockId()).asItem().getDefaultInstance();
            if(stack.isEmpty()) g.drawCenteredString(font,font.plainSubstrByWidth(
                    ClientState.getBlockDisplayName(e.blockId()),30),tx+17,ty+5,-1);
            else g.renderItem(stack,tx+9,ty+2);
            if(on) g.fill(tx+27,ty+2,tx+32,ty+7,0xFF59F89D);
            g.drawCenteredString(font,WorldSculptScreen.compactCount(e.count()),tx+17,ty+20,0xFFD1E6F7);
        }
        if(visible.isEmpty()) g.drawCenteredString(font,"没有匹配的方块",width/2,y+rows*ROW/2+40,0xFFAEBACC);
        if(maxOffset()>0) {
            int size=Math.max(9,rows*ROW*rows/(rows+maxOffset()));
            int yy=y+43+(rows*ROW-size)*offset/maxOffset();
            g.fill(x+264,yy,x+267,yy+size,0xFF5AE2FF);
        }
        g.drawString(font,"滚轮浏览 · 左键"+(multiple?"勾选":"选用")+" · 右键多选",x+11,y+45+rows*ROW,0xFFABC6DC,false);
        super.render(g,mx,my,pt);
        if(hovered>=0) {
            var e=visible.get(hovered);
            g.renderTooltip(font,List.of(Component.literal(ClientState.getBlockDisplayName(e.blockId())+"  §b"+e.count()+" 格"),
                    Component.literal("§7"+e.blockId())), Optional.empty(),mx,my);
        }
    }
}
