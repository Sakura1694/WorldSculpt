package com.worldsculpt.client;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.phys.AABB;
import java.util.*;

/** Client-thread only. Sweep loaded 8x8 tiles on ticks, draw cached marks between ticks. */
public final class LightSurvey {
    private static final int SIDE = 8, BUDGET = 32768;
    private static final class Tile {
        final int x, z;
        final List<Mark> marks = new ArrayList<>();
        Tile(int x, int z) { this.x=x; this.z=z; }
        double distance(int cx, int cz) { return Math.hypot(x+4-cx,z+4-cz); }
    }
    private record Mark(int x,int y,int z,boolean sky) {}
    interface Painter { void mark(int x,int y,int z,boolean sky); }

    private ClientLevel world;
    private int cx, cz, radius, height, cursor, near;
    private List<Tile> tiles = List.of();

    public static int radius(int value) { return Math.max(8,Math.min(96,value)); }
    public static int height(int value) { return Math.max(2,Math.min(32,value)); }
    public static int tilesPerTick(int height) { return BUDGET / (SIDE*SIDE*(2*height(height)+1)); }

    public void reset() {
        world=null;
        tiles=List.of();
        cursor=near=0;
    }

    private void plan(BlockPos center) {
        cx=center.getX(); cz=center.getZ();
        Map<Long,Tile> prev = new HashMap<>();
        for (Tile t:tiles) prev.put(BlockPos.asLong(t.x,0,t.z),t);
        List<Tile> next = new ArrayList<>();
        int margin=radius+SIDE;
        for(int z=(cz-margin)&-SIDE; z<=cz+margin; z+=SIDE) {
            for(int x=(cx-margin)&-SIDE; x<=cx+margin; x+=SIDE) {
                if(Math.hypot(x+4-cx,z+4-cz)>margin+6) continue;
                Tile old=prev.get(BlockPos.asLong(x,0,z));
                next.add(old==null ? new Tile(x,z) : old);
            }
        }
        next.sort(Comparator.comparingDouble(t->t.distance(cx,cz)));
        tiles=next;
        // Keep the sweep moving while walking. The near ring refreshes independently.
        cursor%=tiles.size();
    }

    public void tick(ClientLevel level,BlockPos center,PaletteStorage.StorageData cfg) {
        int r=radius(cfg.lightRadius), h=height(cfg.lightHeight);
        if(level!=world || radius!=r || height!=h) {
            reset();
            world=level; radius=r; height=h;
        }
        if(tiles.isEmpty() || Math.abs(center.getX()-cx)>=6 || Math.abs(center.getZ()-cz)>=6) plan(center);
        int budget=Math.min(tilesPerTick(height),tiles.size());
        int close=Math.min(9,tiles.size());
        int reserved=tiles.size()>budget ? Math.min(3,budget/3) : 0;
        for(int i=0;i<reserved;i++) {
            scan(tiles.get(near%close),center.getY());
            near=(near+1)%close;
        }
        for(int i=reserved;i<budget;i++) {
            scan(tiles.get(cursor),center.getY());
            cursor=(cursor+1)%tiles.size();
        }
    }

    private void scan(Tile t,int cy) {
        t.marks.clear();
        if (!world.hasChunk(t.x>>4,t.z>>4)) return;
        int bottom=Math.max(world.getMinBuildHeight(),cy-height);
        int top=Math.min(world.getMaxBuildHeight()-2,cy+height);
        var floor=new BlockPos.MutableBlockPos();
        var air=new BlockPos.MutableBlockPos();
        for(int z=t.z;z<t.z+SIDE;z++) for(int x=t.x;x<t.x+SIDE;x++) {
            for(int y=bottom;y<=top;y++) {
                floor.set(x,y,z);
                var base=world.getBlockState(floor);
                if(base.isAir()) continue;
                air.set(x,y+1,z);
                var above=world.getBlockState(air);
                if(above.canOcclude() || !above.getFluidState().isEmpty()
                        || !base.isFaceSturdy(world,floor,Direction.UP)) continue;
                if(world.getBrightness(LightLayer.BLOCK,air)==0)
                    t.marks.add(new Mark(x,y,z,world.getBrightness(LightLayer.SKY,air)>0));
            }
        }
    }

    void paint(ClientLevel level, BlockPos center, Frustum frustum, Painter painter) {
        if(world!=level) return;
        for(Tile t:tiles) {
            if(t.marks.isEmpty() || !level.hasChunk(t.x>>4,t.z>>4)) continue;
            if(frustum!=null && !frustum.isVisible(new AABB(t.x,center.getY()-height,t.z,
                    t.x+SIDE,center.getY()+height+2,t.z+SIDE))) continue;
            for(Mark m:t.marks) {
                int dx=m.x-center.getX(),dz=m.z-center.getZ();
                if(Math.abs(m.y-center.getY())<=height && dx*dx+dz*dz<=radius*radius)
                    painter.mark(m.x,m.y,m.z,m.sky);
            }
        }
    }
}
