package com.worldsculpt.common;

import net.minecraft.nbt.FloatTag;
import net.minecraft.nbt.ListTag;
import org.joml.Matrix4f;
import org.joml.Vector3f;

/** Bounded horizontal spans in fixed display coordinates. */
public final class ItemOutline {
    public static final int LIMIT = 32;
    private ItemOutline() {}

    @FunctionalInterface
    public interface Mask {
        boolean opaque(int x, int y);
    }

    public static ListTag sample(int width, int height, Mask mask, Matrix4f pose) {
        var result = new ListTag();
        int rows = Math.min(height,16);
        var bands = new java.util.BitSet[rows];
        int spans = 0;
        for (int row = 0; row < rows; row++) {
            var band = bands[row] = new java.util.BitSet(width);
            for (int y = row * height / rows; y < (row + 1) * height / rows; y++)
                for (int x = 0; x < width; x++)
                    if (!band.get(x) && mask.opaque(x,y)) band.set(x);
            for (int x = band.nextSetBit(0); x >= 0; x = band.nextSetBit(band.nextClearBit(x))) spans++;
        }
        // Preserve holes in normal sprites. Highly fragmented textures use one envelope per band.
        for (int row = 0; row < rows; row++) {
            var band = bands[row];
            for (int left = band.nextSetBit(0); left >= 0;) {
                int right = spans > LIMIT ? band.length() : band.nextClearBit(left);
                var min = new Vector3f(Float.POSITIVE_INFINITY);
                var max = new Vector3f(Float.NEGATIVE_INFINITY);
                for (int i : new int[]{left,right}) for (int j : new int[]{row,row+1})
                    for (float z : new float[]{-1/32f,1/32f}) {
                        var p = new Vector3f(i/(float)width - .5f, .5f - j/(float)rows, z).mulPosition(pose);
                        min.min(p);
                        max.max(p);
                    }
                result.add(box(min.x,min.y,min.z,max.x,max.y,max.z));
                left = band.nextSetBit(right);
            }
        }
        return result;
    }

    public static ListTag box(float... values) {
        var list = new ListTag();
        for (float v : values) list.add(FloatTag.valueOf(v));
        return list;
    }

    // Old worlds and dedicated servers without a sampled texture. Approximate blade, guard and grip.
    public static ListTag swordFallback() {
        return sample(16, 16, (x,y) -> {
            int along = x - y;
            int across = Math.abs(x + y - 15);
            return across <= (along < -6 ? 1 : 2) || Math.abs(along + 6) <= 1 && across <= 6;
        }, new Matrix4f());
    }
}
