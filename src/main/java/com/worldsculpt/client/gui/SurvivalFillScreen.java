package com.worldsculpt.client.gui;

import com.worldsculpt.client.ClientProjection;
import com.worldsculpt.client.ClientState;
import com.worldsculpt.network.S2CFillReport;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import java.util.ArrayList;
import java.util.List;

public final class SurvivalFillScreen extends Screen {
    private static final List<S2CFillReport.Row> rows=new ArrayList<>();
    private static S2CFillReport result;
    private final ClientProjection projection=ClientProjection.get();
    private final Screen parent;
    private boolean loan;
    private int x,y,offset,visible;

    SurvivalFillScreen(Screen parent) {
        super(Component.literal("生存填充"));
        this.parent=parent;
    }

    public static void clear() {
        result=null;
        rows.clear();
    }

    public static void receive(S2CFillReport r) {
        if (r.projection()!=ClientProjection.get().projectionId) return;
        if (r.first()) clear();
        rows.addAll(r.rows());
        if (!r.last()) return;
        result=r;
        var proj=ClientProjection.get();
        proj.markDirty();
        proj.materialStockSynced=false;
        if (Minecraft.getInstance().screen instanceof SurvivalFillScreen s) s.offset=0;
        ClientState.get().showToast("填充 "+r.placed()+" 格 · 缺 "+rows.stream().mapToInt(S2CFillReport.Row::missing).sum()
                +" 件 · 借 "+r.borrowed()+" 件 · "+r.status(),false);
    }

    private void button(int dx,int dy,int w,String label,Runnable action) {
        addRenderableWidget(Button.builder(Component.literal(label),b->action.run()).bounds(x+dx,y+dy,w,18).build());
    }

    @Override protected void init() {
        x=(width-300)/2;
        visible=Math.max(2,Math.min(10,(height-167)/13));
        y=(height-155-13*visible)/2;
        button(8,26,56,"上一层",()->projection.stepLayer(-1));
        button(66,26,56,"下一层",()->projection.stepLayer(1));
        button(124,26,168,loan?"§e库存优先 · 缺料贷款":"§b仅用库存 · 点击允许贷款",()->{
            loan=!loan;
            clearWidgets();
            init();
        });
        button(8,48,92,"§a填当前层",()->fill(1));
        button(104,48,92,"§a底层至本层",()->fill(2));
        button(200,48,92,"§a填整座",()->fill(0));
        button(234,6,58,"返回",this::onClose);
    }

    private void fill(int mode) {
        if (!projection.active || projection.positioningMode || minecraft.player.isCreative()) {
            ClientState.get().showToast("请在生存模式下先锚定蓝图",true);
            return;
        }
        projection.layerMode=mode;
        projection.markDirty();
        projection.saveAnchorToConfig();
        WorldSculptScreen.sendProjectionFill(projection,mode,true,loan);
    }

    @Override public void render(GuiGraphics g,int mx,int my,float partial) {
        renderBackground(g);
        int h=155+visible*13;
        g.fill(x,y,x+300,y+h,0xFA101928);
        g.renderOutline(x,y,300,h,0xFF4587A2);
        g.drawString(font,"§b生存填充  §f第 "+(projection.layerY+1)+" / "+projection.sizeY+" 层",x+9,y+10,0xFFFFFF);
        g.drawString(font,"按蓝图整层补空位，忽略显示筛选。仅施工已加载区块。",x+9,y+72,0xAFC4D6);
        g.drawString(font,"不覆盖错块，不复制容器内容。生存填充不可撤销。",x+9,y+85,0xAFC4D6);
        g.fill(x+8,y+99,x+292,y+100,0xFF315572);
        if (result!=null) {
            g.drawString(font,"上次填 "+result.placed()+" 格 · 扣 "+result.paid()+" · 借 "+result.borrowed()+" · 跳过 "+result.skipped(),x+9,y+106,0xC6E4FC);
            g.drawString(font,"材料",x+9,y+121,0x79DEEF);
            g.drawString(font,"仍缺",x+183,y+121,0xFFC674);
            g.drawString(font,"已借",x+242,y+121,0xFFDA76);
            for (int i=0;i<visible && i+offset<rows.size();i++) {
                var row=rows.get(i+offset);
                int ry=y+134+i*13;
                g.drawString(font,font.plainSubstrByWidth(ClientState.getBlockDisplayName(row.id()),168),x+9,ry,0xE0E9FA);
                g.drawString(font,""+row.missing(),x+183,ry,row.missing()>0?0xFF966C:0x8EABB4);
                g.drawString(font,""+row.borrowed(),x+242,ry,0xFFDE80);
            }
            if (rows.isEmpty()) g.drawString(font,"本次没有缺料或新增贷款记录",x+9,y+134,0xAFC4D6);
            g.drawString(font,font.plainSubstrByWidth(result.status()+(rows.size()>visible?" · 滚轮翻阅":""),282),x+9,y+h-14,0xAFC4D6);
        } else {
            g.drawString(font,"选择上方范围开始填充，结算后在这里查看缺料。",x+9,y+110,0x93DBEA);
        }
        super.render(g,mx,my,partial);
    }

    @Override public boolean mouseScrolled(double mx,double my,double dy) {
        offset=Math.max(0,Math.min(rows.size()-visible,offset+(dy>0?-1:1)));
        return true;
    }

    @Override public void onClose() { minecraft.setScreen(parent); }
    @Override public boolean isPauseScreen() { return false; }
}
