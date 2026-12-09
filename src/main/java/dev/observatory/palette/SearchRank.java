package dev.observatory.palette;

import java.util.Locale;

/**
 * Orders block-name search results: exact names first, then names that start with the search,
 * then names where every searched word starts a word, then any other match. Lower is better.
 */
public final class SearchRank {
    public static final int EXACT = 0;
    public static final int PREFIX = 1;
    public static final int WORD_STARTS = 2;
    public static final int CONTAINS = 3;

    private SearchRank() {}

    /**
     * @param name the block's display name
     * @param id the block's registry ID, such as {@code minecraft:oak_planks}
     * @param query the search text; it should already match the name or ID
     */
    public static int of(String name, String id, String query) {
        String needle = query.strip().toLowerCase(Locale.ROOT);
        String lowerName = name.toLowerCase(Locale.ROOT);
        String lowerId = id.toLowerCase(Locale.ROOT);
        String path = lowerId.substring(lowerId.indexOf(':') + 1);
        if (lowerName.equals(needle) || lowerId.equals(needle) || path.equals(needle)) return EXACT;
        if (lowerName.startsWith(needle) || lowerId.startsWith(needle) || path.startsWith(needle)) return PREFIX;
        for (String word : needle.split("\\s+")) {
            if (!startsAWord(lowerName, word) && !startsAWord(lowerId, word)) return CONTAINS;
        }
        return WORD_STARTS;
    }

    private static boolean startsAWord(String text, String word) {
        if (word.isEmpty()) return true;
        for (int at = text.indexOf(word); at >= 0; at = text.indexOf(word, at + 1)) {
            if (at == 0 || !Character.isLetterOrDigit(text.charAt(at - 1))) return true;
        }
        return false;
    }
}
