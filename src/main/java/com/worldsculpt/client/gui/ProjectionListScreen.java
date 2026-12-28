package com.worldsculpt.client.gui;

import com.worldsculpt.client.ClientProjection;
import com.worldsculpt.common.ProjectionList;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import java.util.List;

final class ProjectionListScreen extends Screen {
    private static final String[] SECTIONS={"容器","物品汇总","放置实体","生物"};
    private final Screen parent;
    private final ProjectionList data;
    private int tab, offset, savedOffset, x, y, w, h, page;
    private ProjectionList.Row selected;
    private List<ProjectionList.Row> rows;

    ProjectionListScreen(Screen parent) {
        super(Component.literal("投影明细 · 仅供手动装填"));
        this.parent=parent;
        data=ClientProjection.get().contents;
    }

    private Button button(String text,int left,int top,int width,Runnable action) {
        return addRenderableWidget(Button.builder(Component.literal(text),b->action.run())
                .bounds(left,top,width,18).build());
    }

    @Override protected void init() {
        clearWidgets();
        w=Math.min(420,width-16); h=Math.min(330,height-12);
        x=(width-w)/2; y=(height-h)/2;
        int step=(w-16)/4;
        for (int i=0;i<4;i++) {
            final int index=i;
            button((tab==i?"§b":"")+SECTIONS[i],x+8+step*i,y+23,step-2,()->{
                selected=null; tab=index; offset=0; init();
            });
        }
        rows=data.rows().stream().filter(r->r.section()==tab).toList();
        page=Math.max(1,(h-91)/19);
        int count=selected==null?rows.size():selected.lines().size();
        offset=Math.max(0,Math.min(offset,Math.max(0,(count-1)/page*page)));
        for (int i=offset;i<Math.min(count,offset+page);i++) {
            final int index=i;
            String line=selected==null?rows.get(i).title():selected.lines().get(i);
            boolean more=selected==null && !rows.get(i).lines().isEmpty();
            var b=button(font.plainSubstrByWidth(line,w-44)+(more?"  >":""),x+8,y+61+(i-offset)*19,w-16,()->{
                if (more) {selected=rows.get(index);savedOffset=offset;offset=0;init();}
            });
            b.setTooltip(Tooltip.create(Component.literal(line)));
        }
        button("上一页",x+8,y+h-24,52,()->{offset-=page;init();}).active=offset>0;
        button("下一页",x+64,y+h-24,52,()->{offset+=page;init();}).active=offset+page<count;
        button(selected==null?"返回材料":"返回列表",x+w-76,y+h-24,68,this::onClose);
    }

    @Override public void render(GuiGraphics g,int mx,int my,float delta) {
        g.fill(x,y,x+w,y+h,0xf01a2636);
        g.drawCenteredString(font,title,width/2,y+8,0xffffff);
        String sub=selected!=null?selected.title():switch(tab) {
            case 0 -> "相对坐标 · 双箱分半 · 点击查看槽位";
            case 1 -> "按完整附加数据分组 · 装填与实体携带分计";
            case 2 -> "点击查看已记录的装备或载货";
            default -> "仅统计已记录种类和数量，不生成生物";
        };
        if (data.limited()) sub="§e清单不完整，请核对原文件  §r"+sub;
        g.drawString(font,font.plainSubstrByWidth(sub,w-18),x+9,y+47,0xbad4ed,false);
        int total=selected==null?rows.size():selected.lines().size();
        if (total==0) g.drawCenteredString(font,"无可用记录",width/2,y+74,0xe1d9aa);
        g.drawString(font,(offset/page+1)+" / "+Math.max(1,(total+page-1)/page),x+123,y+h-19,0xffffff,false);
        super.render(g,mx,my,delta);
    }
    @Override public void tick() {
        if (ClientProjection.get().contents!=data) minecraft.setScreen(null);
    }
    @Override public void onClose() {
        if(selected!=null){selected=null;offset=savedOffset;init();}
        else minecraft.setScreen(parent);
    }
    @Override public boolean isPauseScreen(){return false;}
}
