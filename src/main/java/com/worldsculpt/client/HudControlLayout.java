package com.worldsculpt.client;

import java.util.ArrayList;
import java.util.List;

/** Logical GUI pixels. Keep related actions together at vanilla's minimum GUI width (320). */
public record HudControlLayout(int left, int top, int width, int height, List<Slot> slots) {
    public record Slot(int x, int y, int width) {}
    private static final int[] WIDTHS = {56,66,38,38,38,38,52,48, 46,36,36,36,66,74,78};

    public static HudControlLayout fit(int screenWidth, int screenHeight) {
        int width = Math.min(404, screenWidth - 4);
        int left = (screenWidth - width) / 2;
        int available = width - 16;
        List<Slot> slots = new ArrayList<>();
        int row = 0;
        for (int start = 0; start < WIDTHS.length; row++) {
            int end = start, used = 0;
            while (end < WIDTHS.length) {
                boolean newGroup = available >= 388 ? end == 8 : end == 6 || end == 12;
                int next = used + (end == start ? 0 : 2) + WIDTHS[end];
                if (end > start && (newGroup || next > available)) break;
                used = next;
                end++;
            }
            int x = (screenWidth - used) / 2;
            for (int i = start; i < end; i++) {
                slots.add(new Slot(x, row * 22, WIDTHS[i]));
                x += WIDTHS[i] + 2;
            }
            start = end;
        }
        int height = 22 * row + 22;
        int top = Math.max(2, screenHeight - height - 12);
        return new HudControlLayout(left, top, width, height, List.copyOf(slots));
    }
}
