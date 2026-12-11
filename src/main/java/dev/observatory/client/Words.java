package dev.observatory.client;

import java.util.Locale;

/** Small wording helpers shared by the panel text classes. Pure, so tests need no game. */
final class Words {
    private Words() {}

    /** A count and an English noun, plural unless the count is one: "1 day", "3 days", "2 honey deliveries". */
    static String count(int value, String noun) {
        if (value == 1) return "1 " + noun;
        boolean consonantY = noun.length() > 1 && noun.endsWith("y") && "aeiou".indexOf(noun.charAt(noun.length() - 2)) < 0;
        String plural = consonantY ? noun.substring(0, noun.length() - 1) + "ies" : noun + "s";
        return value + " " + plural;
    }

    /** A count with thousands separators, as 244,630. */
    static String number(long value) { return String.format(Locale.ROOT, "%,d", value); }
}
