package com.worldsculpt.client;

import net.minecraft.client.Minecraft;

/** Shared by the editor, hit testing and live HUD. Coordinates are scaled GUI pixels. */
public record HudFrame(int x,int y,int width,int height,float scale) {
    public static final int WIDTH=262;

    public static int baseHeight(PaletteStorage.StorageData cfg) {
        return cfg.hudMinimal ? 52 : 66;
    }

    public static int effectsBottom(Minecraft mc) {
        int bottom=10;
        if (mc.player!=null) for (var effect:mc.player.getActiveEffects()) {
            if (effect.showIcon()) bottom=Math.max(bottom,effect.getEffect().isBeneficial()?32:56);
        }
        return bottom;
    }

    public static HudFrame fit(PaletteStorage.StorageData cfg,int sw,int sh,int h,int effectsBottom) {
        float scale=Math.min(Math.max(.6f,Math.min(1.6f,cfg.hudScale)),
                Math.min((sw-4f)/WIDTH,(sh-4f)/h));
        int wPx=Math.round(WIDTH*scale), hPx=Math.round(h*scale);
        int x=112,y=8;
        if (cfg.hudUseCustomPos) {
            x=Math.round(cfg.hudRelX*sw);
            y=Math.round(cfg.hudRelY*sh);
        } else {
            switch (cfg.hudPosition) {
                case 1 -> { x=sw-wPx-10; y=effectsBottom; }
                case 2 -> { x=sw-wPx-10; y=sh-hPx-10; }
                case 3 -> { x=10; y=sh-hPx-10; }
                default -> x=Math.min(x,sw-wPx-8);
            }
            x=Math.max(2,x);
            if (cfg.compassVisible) {
                int[] bar=CompassHudRenderer.computeBounds(sw,sh,cfg);
                if (x<bar[0]+bar[2] && x+wPx>bar[0] && y<bar[1]+bar[3] && y+hPx>bar[1])
                    y=bar[1]+bar[3]+4+hPx<=sh-2 ? bar[1]+bar[3]+4 : bar[1]-hPx-4;
            }
        }
        return new HudFrame(Math.max(2,Math.min(sw-wPx-2,x)),Math.max(2,Math.min(sh-hPx-2,y)),wPx,hPx,scale);
    }
}
