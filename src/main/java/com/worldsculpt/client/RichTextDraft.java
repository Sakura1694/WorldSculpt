package com.worldsculpt.client;

import com.worldsculpt.common.DisplayFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.function.UnaryOperator;

/** The edit box and the style array both use UTF-16 offsets. No range means the entire draft. */
public final class RichTextDraft {
    private static final String[] FONTS = {"default", "uniform", "alt", "illageralt"};
    private final List<Style> styles = new ArrayList<>();
    private String text = "";
    private Style base = Style.EMPTY;
    public String hex = "5AE2FF";
    public boolean shadow = true, fullBright = true;

    public RichTextDraft() { edit("塑界工坊"); }
    public String text() { return text; }

    public void edit(String value) {
        if (text.equals(value)) return;
        int a = 0, b = text.length(), end = value.length();
        while (a<b && a<end && text.charAt(a)==value.charAt(a)) a++;
        while (b>a && end>a && text.charAt(b-1)==value.charAt(end-1)) { b--; end--; }
        Style insert = styles.isEmpty() ? base : styles.get(Math.max(0, a<b ? a : a-1));
        styles.subList(a,b).clear();
        styles.addAll(a,Collections.nCopies(end-a,insert));
        text = value;
    }

    public void load(Component component) {
        StringBuilder plain = new StringBuilder();
        styles.clear();
        component.visit((style,part)->{
            String escaped = part.replace("\n","\\n");
            plain.append(escaped);
            styles.addAll(Collections.nCopies(escaped.length(),style));
            return Optional.empty();
        }, Style.EMPTY);
        text = plain.toString();
    }

    public void apply(int a, int b, UnaryOperator<Style> change) {
        if (a==b) {
            base = change.apply(base);
            styles.replaceAll(change);
        } else styles.subList(Math.min(a,b),Math.max(a,b)).replaceAll(change);
    }

    public void toggle(int a, int b, int action) {
        Style first = styles.isEmpty() ? base : styles.get(a==b ? 0 : Math.min(a,b));
        int index = java.util.Arrays.asList(FONTS).indexOf(first.getFont().getPath());
        apply(a,b,s -> switch (action) {
            case 0 -> s.withBold(!first.isBold());
            case 1 -> s.withItalic(!first.isItalic());
            case 2 -> s.withUnderlined(!first.isUnderlined());
            case 3 -> s.withStrikethrough(!first.isStrikethrough());
            case 4 -> s.withObfuscated(!first.isObfuscated());
            case 5 -> s.withFont(new ResourceLocation("minecraft",FONTS[(index+1)%FONTS.length]));
            default -> Style.EMPTY;
        });
    }

    public void gradient(int a, int b, boolean rainbow, int endColor) {
        int from = a==b ? 0 : Math.min(a,b), to = a==b ? text.length() : Math.max(a,b);
        if (from==to) return;
        var color = styles.get(from).getColor();
        int start = color==null ? 0xffffff : color.getValue();
        int n = text.codePointCount(from,to);
        for (int i=from,k=0;i<to;k++) {
            float t = k / (float)Math.max(n-1,1);
            int rgb = rainbow ? Mth.hsvToRgb(k/(float)n,.85f,1f) :
                    net.minecraft.util.FastColor.ARGB32.lerp(t,start,endColor);
            int next = Math.min(to,i+Character.charCount(text.codePointAt(i)));
            for (; i<next; i++) styles.set(i,styles.get(i).withColor(rgb & 0xffffff));
        }
    }

    public Component preview() {
        var root = Component.empty();
        for (int i=0,end;i<text.length();i=end) {
            Style style = styles.get(i);
            end = i+1;
            while (end<text.length() && styles.get(end).equals(style)) end++;
            root.append(DisplayFormatting.parse(text.substring(i,end),style));
        }
        return root;
    }
}
