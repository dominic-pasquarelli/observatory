package dev.observatory.village;

import dev.observatory.model.InspectionData.Point;
import dev.observatory.model.VillageData;
import dev.observatory.model.VillageData.Activity;
import dev.observatory.model.VillageData.Purpose;
import dev.observatory.model.VillageData.Resident;
import java.util.Locale;

/**
 * Words for villagers, places and times of day, shared by the server's findings and the
 * client's panel so both name things the same way. Pure, so tests need no game.
 */
public final class VillageWords {
    private static final String NONE = "minecraft:none";

    private VillageWords() {}

    /** A place in a sentence: bed, workstation or meeting bell. */
    public static String noun(Purpose purpose) {
        return switch (purpose) {
            case HOME -> "bed";
            case WORK -> "workstation";
            case MEET -> "meeting bell";
        };
    }

    /** A villager in a sentence: its custom name, or its profession, and where it stands. */
    public static String label(Resident resident) {
        Point at = resident.position();
        return who(resident) + " at " + (int) Math.floor(at.x()) + " " + (int) Math.floor(at.y()) + " "
                + (int) Math.floor(at.z());
    }

    /** A villager's custom name, or "the farmer", "an unemployed villager" or "a baby villager". */
    public static String who(Resident resident) {
        if (!resident.name().isBlank() && !resident.name().equals("Villager")) return resident.name();
        if (resident.has(VillageData.RESIDENT_BABY)) return "a baby villager";
        String job = profession(resident.profession());
        return NONE.equals(resident.profession()) || job.isBlank() ? "an unemployed villager" : "the " + job;
    }

    /** A profession registry id as words: "minecraft:leatherworker" becomes "leatherworker". */
    public static String profession(String id) {
        int colon = id.indexOf(':');
        return (colon >= 0 ? id.substring(colon + 1) : id).replace('_', ' ');
    }

    /**
     * A tick of the day as a 24-hour clock time. Day time 0 is sunrise, which Minecraft's own
     * clock face shows as 6 in the morning, so tick 6000 is noon and tick 18000 midnight.
     */
    public static String clock(int tick) {
        int time = Math.floorMod(tick, VillageRoutes.DAY_TICKS);
        int hours = (time / 1000 + 6) % 24;
        int minutes = time % 1000 * 60 / 1000;
        return String.format(Locale.ROOT, "%02d:%02d", hours, minutes);
    }

    /** A schedule activity in a sentence. */
    public static String activity(Activity activity) {
        return switch (activity) {
            case IDLE -> "idle";
            case WORK -> "work";
            case MEET -> "meet";
            case REST -> "rest";
            case PLAY -> "play";
            case OTHER -> "other";
        };
    }
}
