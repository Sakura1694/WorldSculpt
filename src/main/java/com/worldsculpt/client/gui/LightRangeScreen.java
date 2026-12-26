package com.worldsculpt.client.gui;

import com.worldsculpt.client.LightSurvey;
import com.worldsculpt.client.PaletteStorage;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

final class LightRangeScreen extends Screen {
    private final Screen parent;
    private int radius, heightRange;

    LightRangeScreen(Screen parent) {
        super(Component.literal("光照检测范围"));
        this.parent=parent;
        radius=LightSurvey.radius(PaletteStorage.get().lightRadius);
        heightRange=LightSurvey.height(PaletteStorage.get().lightHeight);
    }
    @Override protected void init() {
        int x=width/2-111,y=height/2-74;
        slider(y+28,true);
        slider(y+52,false);
        addRenderableWidget(Button.builder(Component.literal("默认"),b->{
            radius=16; heightRange=8; rebuildWidgets();
        }).bounds(x,y+118,62,18).build());
        addRenderableWidget(Button.builder(Component.literal("取消"),b->onClose()).bounds(x+66,y+118,62,18).build());
        addRenderableWidget(Button.builder(Component.literal("保存范围"),b->{
            var cfg=PaletteStorage.get();
            cfg.lightRadius=radius; cfg.lightHeight=heightRange;
            PaletteStorage.save();
            onClose();
        }).bounds(x+132,y+118,90,18).build());
    }

    private void slider(int y,boolean horizontal) {
        int min=horizontal?8:2, max=horizontal?96:32;
        String label=horizontal?"水平半径  ":"上下各  ";
        int initial=horizontal?radius:heightRange;
        addRenderableWidget(new AbstractSliderButton(width/2-111,y,222,19,
                Component.literal(label+initial+" 格"),(initial-min)/(double)(max-min)) {
            int blocks() { return min+(int)Math.round(value*(max-min)); }
            protected void updateMessage() { setMessage(Component.literal(label+blocks()+" 格")); }
            protected void applyValue() { if(horizontal) radius=blocks(); else heightRange=blocks(); }
        });
    }
    @Override public void onClose() { minecraft.setScreen(parent); }
    @Override public boolean isPauseScreen() { return false; }
    @Override public void render(GuiGraphics g,int mx,int my,float pt) {
        int x=width/2-120,y=height/2-74;
        g.fill(x,y,x+240,y+148,0xF0101926);
        g.renderOutline(x,y,240,148,0xFF385776);
        g.drawString(font,title,x+10,y+10,0xFF65E6FF,false);
        g.drawString(font,"§c× 无天光    §e× 有天光    §7方块光均为 0",x+10,y+80,-1,false);
        g.drawString(font,"仅检查已加载区域，远处标记分批更新",x+10,y+95,0xFFBECFE0,false);
        super.render(g,mx,my,pt);
    }
}
