package com.worldsculpt.common;

import net.minecraft.core.SectionPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import java.util.*;
import java.util.function.LongConsumer;

/** Level-scoped, main-thread index. Store occupied chunks, not just the display origin. */
public final class DisplayIndex {
    private static final Map<Level, DisplayIndex> LEVELS = new WeakHashMap<>();
    public static synchronized DisplayIndex of(Level level) {
        return LEVELS.computeIfAbsent(level, k -> new DisplayIndex());
    }
    public static synchronized void unload(Level level) { LEVELS.remove(level); }

    // Membership is scoped to loaded entities, never a persistent reference to a Level.
    private final Map<UUID,Set<Integer>> members=new HashMap<>();
    private final Map<Integer,Set<UUID>> memberships=new HashMap<>();
    public void link(int id,UUID group,UUID pair) {
        var old=memberships.remove(id);
        if (old!=null) for (UUID key:old) {
            var ids=members.get(key);
            if (ids.remove(id) && ids.isEmpty()) members.remove(key);
        }
        if (group==null && pair==null) return;
        var keys=new LinkedHashSet<UUID>();
        if (group!=null) keys.add(group);
        if (pair!=null) keys.add(pair);
        for (UUID key:keys) members.computeIfAbsent(key,k->new LinkedHashSet<>()).add(id);
        memberships.put(id,keys);
    }
    public Set<Integer> members(UUID key) {
        return Set.copyOf(members.getOrDefault(key,Set.of()));
    }

    private record Part(AABB box, VoxelShape shape) {}
    private final Map<Integer, List<Part>> parts = new HashMap<>();
    private final Map<Long, Set<Integer>> cells = new HashMap<>();
    private final Set<Integer> huge = new HashSet<>();

    private static boolean visit(AABB b, LongConsumer action) {
        int x0 = SectionPos.blockToSectionCoord(b.minX), x1 = SectionPos.blockToSectionCoord(b.maxX);
        int z0 = SectionPos.blockToSectionCoord(b.minZ), z1 = SectionPos.blockToSectionCoord(b.maxZ);
        if ((x1-x0+1L)*(z1-z0+1L) > 256) return false;
        for (int x=x0; x<=x1; x++) for (int z=z0; z<=z1; z++) action.accept(ChunkPos.asLong(x,z));
        return true;
    }

    public void replace(int id, List<AABB> boxes) {
        var old = parts.remove(id);
        huge.remove(id);
        if (old != null) for (Part p : old) visit(p.box, k -> {
            var bucket = cells.get(k);
            if (bucket != null && bucket.remove(id) && bucket.isEmpty()) cells.remove(k);
        });
        if (boxes.isEmpty()) return;
        parts.put(id, boxes.stream().map(b -> new Part(b, Shapes.create(b))).filter(p->!p.shape.isEmpty()).toList());
        for (AABB b : boxes)
            if (!visit(b, k -> cells.computeIfAbsent(k, unused -> new HashSet<>()).add(id))) huge.add(id);
    }

    public List<VoxelShape> append(List<VoxelShape> original, AABB range) {
        if (parts.isEmpty()) return original;
        Set<Integer> ids = new HashSet<>(huge);
        if (!visit(range, k -> ids.addAll(cells.getOrDefault(k, Set.of())))) ids.addAll(parts.keySet());
        List<VoxelShape> out = original;
        for (int id : ids) for (Part p : parts.get(id)) if (p.box.intersects(range)) {
            if (containsIdentity(out, p.shape)) continue;
            if (out == original) out = new ArrayList<>(original);
            out.add(p.shape);
        }
        return out;
    }

    private static boolean containsIdentity(List<VoxelShape> list, VoxelShape target) {
        for (int i = 0, n = list.size(); i < n; i++) {
            if (list.get(i) == target) return true;
        }
        return false;
    }
}
