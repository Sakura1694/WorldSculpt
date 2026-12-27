package com.worldsculpt.common;

import java.util.*;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.*;
import static com.worldsculpt.common.BlockAttributeLocalization.*;

/** Shared client/server order. Never use a property collection's iteration order as a wire ID. */
public final class BlockTinker {
    private BlockTinker() {}
    public static final String LINKS = "@links";
    private static final List<String> SIDES = List.of("north","east","south","west");
    private static final List<String> FIRST = List.of("facing","axis","rotation","half","shape","type",
            "north","east","south","west","up","down","open","hinge");

    public static boolean editable(Property<?> p) {
        // These fields describe a structural partner or runtime ownership, not an independent value.
        return p != BlockStateProperties.DOUBLE_BLOCK_HALF && p != BlockStateProperties.BED_PART
                && p != BlockStateProperties.OCCUPIED && p != BlockStateProperties.CHEST_TYPE
                && p.getPossibleValues().size()>1;
    }

    public static List<String> keys(BlockState state) {
        List<String> names = new ArrayList<>();
        for (Property<?> p : state.getProperties()) if (editable(p)) names.add(p.getName());
        names.sort(Comparator.<String>comparingInt(k -> {
            int index = FIRST.indexOf(k);
            return index>=0 ? index : k.equals("waterlogged") ? 100 : 50;
        }).thenComparing(Comparator.naturalOrder()));
        if (names.containsAll(SIDES) && SIDES.stream().allMatch(k -> {
            var type = property(state,k).getValueClass();
            return type == Boolean.class || type == WallSide.class || type == RedstoneSide.class;
        })) names.add(0, LINKS);
        return List.copyOf(names);
    }

    private static Property<?> property(BlockState state,String key) {
        return state.getBlock().getStateDefinition().getProperty(key);
    }

    private static <T extends Comparable<T>> List<T> values(Property<T> p) {
        // BooleanProperty can have either iteration order. Use false before true consistently.
        return p.getPossibleValues().stream().sorted().toList();
    }

    private static <T extends Comparable<T>> BlockState step(BlockState s,Property<T> p,int delta) {
        var options=values(p);
        int idx=options.indexOf(s.getValue(p));
        return s.setValue(p,options.get(Math.floorMod(idx+delta,options.size())));
    }

    public static BlockState cycle(BlockState state,String key,boolean reverse) {
        if (!keys(state).contains(key)) return state;
        int delta=reverse ? -1 : 1;
        if (!LINKS.equals(key)) return step(state,property(state,key),delta);
        // Four independent digits, each with the actual property's radix (2 fence, 3 wall).
        for (String name:SIDES) {
            var p=property(state,name);
            state=step(state,p,delta);
            int value=values(p).indexOf(state.getValue(p));
            if (value!=(reverse ? p.getPossibleValues().size()-1 : 0)) break;
        }
        return state;
    }

    private static <T extends Comparable<T>> String value(BlockState state,Property<T> property) {
        return property.getName(state.getValue(property));
    }

    public static String describe(BlockState state,String key) {
        if (!LINKS.equals(key)) {
            var p=property(state,key);
            return p==null ? "无可调属性" : translatePropName(key)+" · "+translatePropValue(key,value(state,p));
        }
        StringJoiner out=new StringJoiner(" ");
        int rank=0, total=1;
        for (String side:SIDES) {
            var p=property(state,side);
            String v=value(state,p);
            rank+=values(p).indexOf(state.getValue(p))*total;
            total*=p.getPossibleValues().size();
            if (!v.equals("false") && !v.equals("none"))
                out.add(translatePropName(side).substring(0,1)+(v.equals("true")?"":translatePropValue(side,v)));
        }
        return "连接 "+(rank+1)+"/"+total+" · "+(out.length()==0?"无":out);
    }
}
