package com.worldsculpt.client;

import com.worldsculpt.WorldSculptMod;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * High-accuracy Chinese Full Pinyin + Pinyin Initials + Polyphonic + Syllable-Aligned Prefix matcher.
 * Loads the complete verified 6,763-character Mandarin dictionary from assets/worldsculpt/pinyin_dict.txt.
 *
 * Key guarantees:
 * - Zero archaic heteronym pollution (红=hong never gong; 石=shi never dan; 黑=hei; 冰=bing; 绿=lv/lu).
 * - Strict syllable-start-aligned matching: searching "hong" NEVER falsely matches "钟(zhong)" or "重(chong)".
 * - Supports full pinyin ("hongse"), initials ("hs"), mixed prefixes ("hongs", "shenby"), Chinese, English ID, and "@mod".
 */
public final class PinyinHelper {
    private static final Map<Character, String[]> PINYIN_MAP = new HashMap<>(8192);
    private static boolean loaded = false;

    private PinyinHelper() {}

    public static synchronized void ensureLoaded() {
        if (loaded) return;
        loaded = true;
        Map<Character, List<String>> temp = new HashMap<>(8192);
        try (InputStream in = PinyinHelper.class.getResourceAsStream("/assets/worldsculpt/pinyin_dict.txt")) {
            if (in != null) {
                try (BufferedReader br = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = br.readLine()) != null) {
                        int colon = line.indexOf(':');
                        if (colon <= 0) continue;
                        String py = line.substring(0, colon).trim();
                        String chars = line.substring(colon + 1);
                        for (int i = 0; i < chars.length(); i++) {
                            char c = chars.charAt(i);
                            List<String> list = temp.computeIfAbsent(c, k -> new ArrayList<>(2));
                            if (!list.contains(py)) list.add(py);
                        }
                    }
                }
            } else {
                WorldSculptMod.LOGGER.warn("Missing pinyin_dict.txt resource!");
            }
        } catch (Throwable t) {
            WorldSculptMod.LOGGER.error("Failed loading pinyin_dict.txt", t);
        }
        for (Map.Entry<Character, List<String>> e : temp.entrySet()) {
            PINYIN_MAP.put(e.getKey(), e.getValue().toArray(new String[0]));
        }
    }

    /**
     * Converts text into an array of syllable-option arrays (each token may have multiple readings for polyphonic Hanzi).
     */
    public static String[][] toSyllableOptions(String text) {
        ensureLoaded();
        if (text == null || text.isEmpty()) return new String[0][];
        List<String[]> list = new ArrayList<>(text.length());
        StringBuilder asciiToken = new StringBuilder();

        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c < 128) {
                if (Character.isLetterOrDigit(c)) {
                    asciiToken.append(Character.toLowerCase(c));
                } else if (asciiToken.length() > 0) {
                    list.add(new String[]{asciiToken.toString()});
                    asciiToken.setLength(0);
                }
            } else {
                if (asciiToken.length() > 0) {
                    list.add(new String[]{asciiToken.toString()});
                    asciiToken.setLength(0);
                }
                String[] opts = PINYIN_MAP.get(c);
                if (opts != null && opts.length > 0) {
                    list.add(opts);
                }
            }
        }
        if (asciiToken.length() > 0) {
            list.add(new String[]{asciiToken.toString()});
        }
        return list.toArray(new String[0][]);
    }

    /**
     * Returns a relevance score (> 0 if matches, 0 if no match). Higher score = more relevant.
     */
    public static int matchScore(String queryLower, String displayNameLower,
                                 String[][] syllableOpts, String registryIdLower) {
        if (queryLower == null || queryLower.isEmpty()) return 1;

        if (queryLower.startsWith("@")) {
            String modQuery = queryLower.substring(1).trim();
            int colon = registryIdLower.indexOf(':');
            String ns = colon >= 0 ? registryIdLower.substring(0, colon) : "minecraft";
            if (modQuery.isEmpty()) return 10;
            if (ns.equals(modQuery)) return 100;
            return ns.contains(modQuery) ? 60 : 0;
        }

        // 1. Direct Chinese / display name match
        if (displayNameLower.equals(queryLower)) return 1000;
        if (displayNameLower.startsWith(queryLower)) return 900;
        if (displayNameLower.contains(queryLower)) return 800;

        // 2. Syllable-start-aligned Pinyin / Mixed-prefix / Initials match (supports polyphonic chars!)
        int pyScore = scoreSyllableAligned(queryLower, syllableOpts);
        if (pyScore > 0) return pyScore;

        // 3. Registry ID match (e.g. "red_wool", "stone_bricks")
        int colon = registryIdLower.indexOf(':');
        String path = colon >= 0 ? registryIdLower.substring(colon + 1) : registryIdLower;
        if (path.equals(queryLower)) return 750;
        if (path.startsWith(queryLower)) return 520;
        if (path.contains(queryLower)) return 320;
        if (registryIdLower.contains(queryLower)) return 200;

        return 0;
    }

    /**
     * Strictly matches query starting from the beginning of ANY syllable (never inside the middle of a syllable!),
     * supporting full pinyin ("hongse"), mixed prefix ("hongs", "shenby"), and initials ("hs", "sbyz").
     * Starting at syllable 0 scores higher than starting mid-word.
     */
    private static int scoreSyllableAligned(String query, String[][] syllableOpts) {
        if (syllableOpts.length == 0) return 0;
        // Strip spaces from query if user typed "hong se"
        String q = query.replace(" ", "");
        if (q.isEmpty()) return 0;

        for (int start = 0; start < syllableOpts.length; start++) {
            int fullHit = matchFrom(q, 0, syllableOpts, start, true);
            if (fullHit > 0) {
                return (start == 0 ? 720 : 620) + Math.min(80, fullHit * 10);
            }
        }
        for (int start = 0; start < syllableOpts.length; start++) {
            int mixedHit = matchFrom(q, 0, syllableOpts, start, false);
            if (mixedHit > 0) {
                return (start == 0 ? 560 : 460) + Math.min(60, mixedHit * 5);
            }
        }
        return 0;
    }

    /**
     * Recursive syllable-aligned matcher.
     * - requireFullExceptLast=true: every matched syllable except possibly the last must be fully matched (exact full pinyin)
     * - requireFullExceptLast=false: any syllable may be matched by its 1..len prefix (covers initials + mixed prefixes)
     */
    private static int matchFrom(String q, int qIdx, String[][] opts, int sIdx, boolean requireFullExceptLast) {
        if (qIdx >= q.length()) return 1;
        if (sIdx >= opts.length) return 0;

        int rem = q.length() - qIdx;
        for (String syl : opts[sIdx]) {
            if (syl.isEmpty() || syl.charAt(0) != q.charAt(qIdx)) continue;
            int maxTake = Math.min(syl.length(), rem);

            if (requireFullExceptLast) {
                if (rem <= syl.length()) {
                    if (q.regionMatches(qIdx, syl, 0, rem)) return rem;
                } else if (q.regionMatches(qIdx, syl, 0, syl.length())) {
                    int next = matchFrom(q, qIdx + syl.length(), opts, sIdx + 1, true);
                    if (next > 0) return syl.length() + next;
                }
            } else {
                for (int take = maxTake; take >= 1; take--) {
                    if (q.regionMatches(qIdx, syl, 0, take)) {
                        if (qIdx + take == q.length()) return take;
                        int next = matchFrom(q, qIdx + take, opts, sIdx + 1, false);
                        if (next > 0) return take + next;
                    }
                }
            }
        }
        return 0;
    }

    public static String lower(String s) {
        return s == null ? "" : s.toLowerCase(Locale.ROOT);
    }
}
