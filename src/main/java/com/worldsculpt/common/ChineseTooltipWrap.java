package com.worldsculpt.common;

import java.util.ArrayList;
import java.util.List;
import java.util.function.ToIntFunction;

/**
 * CJK-aware tooltip line wrapper:
 * - Never leaves closing/pause punctuation (，。、；：！？》）】」』% etc.) at the start of a wrapped line.
 * - Never leaves opening brackets (《（【「『() at the end of a line.
 * - Keeps ASCII words/numbers/units (e.g. "0%", "100%", "OP", "HUD", "3D") together as indivisible tokens.
 * - Pure Java (no client imports) so both client GUIs and unit tests share identical behavior.
 */
public final class ChineseTooltipWrap {
    private static final String NO_LINE_START = "，。、；：！？》）】」』”’·…—%.,;:!?)]}";
    private static final String NO_LINE_END = "《（【「『“‘([{";

    private ChineseTooltipWrap() {}

    public static boolean isForbiddenLineStart(char c) {
        return NO_LINE_START.indexOf(c) >= 0;
    }

    public static boolean isForbiddenLineEnd(char c) {
        return NO_LINE_END.indexOf(c) >= 0;
    }

    private static boolean isAsciiWordChar(char c) {
        return (c >= 'a' && c <= 'z')
                || (c >= 'A' && c <= 'Z')
                || (c >= '0' && c <= '9')
                || c == '_' || c == '-' || c == '.' || c == ':' || c == '/' || c == '%' || c == '+';
    }

    /** Tokenizes a single paragraph into atomic segments (respecting § formatting codes). */
    static List<String> tokenize(String paragraph) {
        List<String> tokens = new ArrayList<>();
        int n = paragraph.length();
        int i = 0;
        String pendingStyle = "";

        while (i < n) {
            char c = paragraph.charAt(i);
            // Preserve Minecraft formatting prefix §x attached to the next visible token
            if (c == '§' && i + 1 < n) {
                pendingStyle += paragraph.substring(i, i + 2);
                i += 2;
                continue;
            }
            if (c == ' ') {
                int j = i + 1;
                while (j < n && paragraph.charAt(j) == ' ') j++;
                tokens.add(pendingStyle + " ");
                pendingStyle = "";
                i = j;
                continue;
            }
            if (isAsciiWordChar(c)) {
                int j = i + 1;
                while (j < n && isAsciiWordChar(paragraph.charAt(j))) j++;
                tokens.add(pendingStyle + paragraph.substring(i, j));
                pendingStyle = "";
                i = j;
                continue;
            }
            tokens.add(pendingStyle + c);
            pendingStyle = "";
            i++;
        }
        if (!pendingStyle.isEmpty() && !tokens.isEmpty()) {
            int last = tokens.size() - 1;
            tokens.set(last, tokens.get(last) + pendingStyle);
        }
        return tokens;
    }

    /** Hard-splits any single token (such as a long minecraft:* item ID under high GUI scale) that exceeds limit. */
    private static List<String> splitOverlongTokens(List<String> rawTokens, int limit, ToIntFunction<String> widthFn) {
        List<String> out = new ArrayList<>(rawTokens.size());
        for (String tok : rawTokens) {
            if (widthFn.applyAsInt(tok) <= limit) {
                out.add(tok);
                continue;
            }
            StringBuilder piece = new StringBuilder();
            int visibleInPiece = 0;
            String activeStyle = "";
            int n = tok.length();
            int i = 0;
            while (i < n) {
                StringBuilder unit = new StringBuilder();
                while (i + 1 < n && tok.charAt(i) == '§') {
                    unit.append(tok, i, i + 2);
                    i += 2;
                }
                if (i < n) {
                    unit.append(tok.charAt(i));
                    i++;
                }
                String u = unit.toString();
                if (visibleInPiece > 0 && widthFn.applyAsInt(piece + u) > limit) {
                    String done = piece.toString();
                    out.add(done);
                    activeStyle = carryStyle(done);
                    piece.setLength(0);
                    piece.append(activeStyle).append(u);
                    visibleInPiece = 1;
                } else {
                    piece.append(u);
                    visibleInPiece++;
                }
            }
            if (piece.length() > 0) {
                out.add(piece.toString());
            }
        }
        return out;
    }

    private static char firstVisibleChar(String token) {
        for (int i = 0; i < token.length(); i++) {
            if (token.charAt(i) == '§' && i + 1 < token.length()) {
                i++;
                continue;
            }
            return token.charAt(i);
        }
        return '\0';
    }

    private static char lastVisibleChar(String s) {
        for (int i = s.length() - 1; i >= 0; i--) {
            if (i > 0 && s.charAt(i - 1) == '§') {
                i--;
                continue;
            }
            if (s.charAt(i) == '§') continue;
            return s.charAt(i);
        }
        return '\0';
    }

    private static String carryStyle(String line) {
        String activeColor = "";
        StringBuilder formats = new StringBuilder();
        for (int i = 0; i + 1 < line.length(); i++) {
            if (line.charAt(i) == '§') {
                char code = Character.toLowerCase(line.charAt(i + 1));
                if ((code >= '0' && code <= '9') || (code >= 'a' && code <= 'f')) {
                    activeColor = "§" + code;
                    formats.setLength(0);
                } else if (code == 'r') {
                    activeColor = "";
                    formats.setLength(0);
                } else if (code == 'k' || code == 'l' || code == 'm' || code == 'n' || code == 'o') {
                    formats.append('§').append(code);
                }
                i++;
            }
        }
        return activeColor + formats;
    }

    /**
     * Wraps {@code text} into visual lines using {@code widthFn} (e.g. {@code font::width}).
     */
    public static List<String> wrap(String text, int maxWidth, ToIntFunction<String> widthFn) {
        List<String> result = new ArrayList<>();
        if (text == null || text.isEmpty()) return result;
        int limit = Math.max(60, maxWidth);
        int punctTolerance = 10;

        String[] paragraphs = text.split("\n", -1);
        for (String rawPara : paragraphs) {
            if (rawPara.isEmpty()) {
                result.add("");
                continue;
            }
            List<String> tokens = splitOverlongTokens(tokenize(rawPara.stripTrailing()), limit, widthFn);
            List<String> curTokens = new ArrayList<>();
            StringBuilder cur = new StringBuilder();

            for (String tok : tokens) {
                char first = firstVisibleChar(tok);
                if (cur.length() == 0 && first == ' ') {
                    continue; // never start a wrapped line with whitespace
                }
                String candidate = cur + tok;
                int candWidth = widthFn.applyAsInt(candidate);

                if (cur.length() == 0) {
                    cur.append(tok);
                    curTokens.add(tok);
                    continue;
                }

                // Allow slight overflow for closing/pause punctuation so it never dangles on the next line
                boolean forbiddenStart = first != '\0' && isForbiddenLineStart(first);
                if (candWidth <= limit || (forbiddenStart && candWidth <= limit + punctTolerance)) {
                    cur.append(tok);
                    curTokens.add(tok);
                    continue;
                }

                // Need to break line before tok, obeying Kinsoku rules (including consecutive punctuation like …… or ）。)
                List<String> carriedTokens = new ArrayList<>();
                if (forbiddenStart && curTokens.size() > 1) {
                    int idx = curTokens.size() - 1;
                    while (idx >= 0 && firstVisibleChar(curTokens.get(idx)) == ' ') idx--;
                    // Walk past any consecutive trailing forbidden-start punctuation to find the preceding base token
                    while (idx >= 0) {
                        char ch = firstVisibleChar(curTokens.get(idx));
                        if (ch == '\0' || !isForbiddenLineStart(ch)) break;
                        idx--;
                    }
                    if (idx > 0) {
                        // Also pull any opening bracket/quote directly before the pulled base token
                        while (idx > 1) {
                            char prevEnd = lastVisibleChar(curTokens.get(idx - 1));
                            if (prevEnd != '\0' && isForbiddenLineEnd(prevEnd)) idx--;
                            else break;
                        }
                        for (int k = idx; k < curTokens.size(); k++) {
                            carriedTokens.add(curTokens.get(k));
                        }
                        curTokens.subList(idx, curTokens.size()).clear();
                        while (!curTokens.isEmpty() && firstVisibleChar(curTokens.get(curTokens.size() - 1)) == ' ') {
                            curTokens.remove(curTokens.size() - 1);
                        }
                    } else if (candWidth <= limit + 24) {
                        // Entire line is a single base token + punctuation; keep punctuation attached rather than stranding it
                        cur.append(tok);
                        curTokens.add(tok);
                        continue;
                    }
                } else if (!curTokens.isEmpty()) {
                    while (curTokens.size() > 1) {
                        char endCh = lastVisibleChar(curTokens.get(curTokens.size() - 1));
                        if (endCh != '\0' && isForbiddenLineEnd(endCh)) {
                            carriedTokens.add(0, curTokens.remove(curTokens.size() - 1));
                        } else {
                            break;
                        }
                    }
                }

                String emitted = joinTrimRight(curTokens);
                String stylePrefix = carryStyle(emitted);
                if (!emitted.isEmpty()) {
                    result.add(emitted);
                }

                curTokens.clear();
                cur.setLength(0);
                for (int k = 0; k < carriedTokens.size(); k++) {
                    String ct = (k == 0) ? (stylePrefix + carriedTokens.get(k)) : carriedTokens.get(k);
                    curTokens.add(ct);
                    cur.append(ct);
                }
                if (first != ' ') {
                    String nextTok = cur.length() == 0 ? (stylePrefix + tok) : tok;
                    curTokens.add(nextTok);
                    cur.append(nextTok);
                }
            }

            String tail = joinTrimRight(curTokens);
            if (!tail.isEmpty()) {
                result.add(tail);
            }
        }
        return result;
    }

    private static String joinTrimRight(List<String> tokens) {
        int end = tokens.size();
        while (end > 0 && firstVisibleChar(tokens.get(end - 1)) == ' ') {
            end--;
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < end; i++) {
            sb.append(tokens.get(i));
        }
        return sb.toString();
    }
}
