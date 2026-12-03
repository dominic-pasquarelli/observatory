package dev.observatory.api;

/**
 * Display text that integrations supply: one line, without control, bidirectional override or unpaired surrogate
 * characters, trimmed, and counted in Unicode code points.
 */
final class Labels {
    private Labels() {}

    /** Returns the trimmed text, or fails when it is empty, longer than {@code limit}, or not a clean single line. */
    static String require(String text, int limit, String field) {
        if (text == null || text.codePoints().anyMatch(Labels::invalid)) {
            throw new IllegalArgumentException(field + " must be a single line without control characters");
        }
        String trimmed = text.strip();
        if (trimmed.isEmpty() || trimmed.codePointCount(0, trimmed.length()) > limit) {
            throw new IllegalArgumentException(field + " must contain 1 to " + limit + " characters");
        }
        return trimmed;
    }

    /** As {@link #require}, with null meaning absent. */
    static String optional(String text, int limit, String field) {
        return text == null ? null : require(text, limit, field);
    }

    private static boolean invalid(int codePoint) {
        return Character.isISOControl(codePoint) || codePoint == 0x2028 || codePoint == 0x2029
                || (codePoint >= 0x202a && codePoint <= 0x202e) || (codePoint >= 0x2066 && codePoint <= 0x2069)
                || (codePoint >= Character.MIN_SURROGATE && codePoint <= Character.MAX_SURROGATE);
    }
}
