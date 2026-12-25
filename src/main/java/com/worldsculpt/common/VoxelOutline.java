package com.worldsculpt.common;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Keep convex and concave folds, then join contiguous unit segments along their axis. */
public final class VoxelOutline {
    private VoxelOutline() {}
    public record Edge(BlockPos start,BlockPos end) {}

    public static List<Edge> build(Set<BlockPos> cells) {
        var result=new ArrayList<Edge>();
        var axes=List.of(Direction.EAST,Direction.UP,Direction.SOUTH);
        for (int i=0;i<3;i++) {
            var axis=axes.get(i);
            var first=axes.get((i+1)%3);
            var second=axes.get((i+2)%3);
            var lines=new HashSet<BlockPos>();
            for (var cell:cells) for (int a=-1;a<=1;a+=2) {
                var neighbor=cell.relative(first,a);
                boolean solid=cells.contains(neighbor);
                for (int b=-1;b<=1;b+=2) {
                    if (solid!=cells.contains(cell.relative(second,b))) continue;
                    if (solid && cells.contains(neighbor.relative(second,b))) continue;
                    var corner=a>0?neighbor:cell;
                    lines.add(b>0?corner.relative(second):corner);
                }
            }
            for (var start:lines) {
                if (lines.contains(start.relative(axis,-1))) continue;
                var end=start.relative(axis);
                while (lines.contains(end)) end=end.relative(axis);
                result.add(new Edge(start,end));
            }
        }
        return result;
    }
}
