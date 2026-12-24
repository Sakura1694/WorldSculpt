package com.worldsculpt.common;

import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.*;
import net.minecraft.resources.ResourceLocation;

public final class DisplayFormatting {
    private DisplayFormatting() {}

    public static Component parse(String raw, Style baseStyle) {
        if (raw == null || raw.isEmpty()) {
            return Component.literal("").withStyle(baseStyle);
        }
        raw = raw.replace("\\n", "\n");
        MutableComponent root = Component.empty();
        Style cur = baseStyle;
        StringBuilder buf = new StringBuilder();
        int len = raw.length();
        for (int i = 0; i < len; i++) {
            char c = raw.charAt(i);
            if ((c == '&' || c == '§') && i + 1 < len) {
                char next = raw.charAt(i + 1);
                // Font tag: &{uniform} / &{alt} / &{illageralt} / &{default}
                if (next == '{') {
                    int endBrace = raw.indexOf('}', i + 2);
                    if (endBrace > i + 2) {
                        String fontId = raw.substring(i + 2, endBrace).trim();
                        if (!fontId.contains(":")) fontId = "minecraft:" + fontId;
                        ResourceLocation rl = ResourceLocation.tryParse(fontId);
                        if (rl != null) {
                            if (!buf.isEmpty()) {
                                root.append(Component.literal(buf.toString()).withStyle(cur));
                                buf.setLength(0);
                            }
                            cur = cur.withFont(rl);
                            i = endBrace;
                            continue;
                        }
                    }
                }
                if (next == '#' && i + 7 < len) {
                    String hex = raw.substring(i + 2, i + 8);
                    try {
                        int rgb = Integer.parseInt(hex, 16);
                        if (!buf.isEmpty()) {
                            root.append(Component.literal(buf.toString()).withStyle(cur));
                            buf.setLength(0);
                        }
                        cur = cur.withColor(TextColor.fromRgb(rgb & 0xFFFFFF));
                        i += 7;
                        continue;
                    } catch (NumberFormatException ignored) {}
                }
                ChatFormatting cf = ChatFormatting.getByCode(Character.toLowerCase(next));
                if (cf != null) {
                    if (!buf.isEmpty()) {
                        root.append(Component.literal(buf.toString()).withStyle(cur));
                        buf.setLength(0);
                    }
                    if (cf == ChatFormatting.RESET) {
                        cur = baseStyle;
                    } else if (cf == ChatFormatting.BOLD) {
                        cur = cur.withBold(true);
                    } else if (cf == ChatFormatting.ITALIC) {
                        cur = cur.withItalic(true);
                    } else if (cf == ChatFormatting.UNDERLINE) {
                        cur = cur.withUnderlined(true);
                    } else if (cf == ChatFormatting.STRIKETHROUGH) {
                        cur = cur.withStrikethrough(true);
                    } else if (cf == ChatFormatting.OBFUSCATED) {
                        cur = cur.withObfuscated(true);
                    } else if (cf.isColor()) {
                        cur = cur.withColor(cf);
                    }
                    i++;
                    continue;
                }
            }
            buf.append(c);
        }
        if (!buf.isEmpty()) {
            root.append(Component.literal(buf.toString()).withStyle(cur));
        }
        return root;
    }
}
