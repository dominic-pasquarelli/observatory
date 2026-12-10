package dev.observatory.client;

import dev.observatory.model.InspectionData.BarrierKind;
import dev.observatory.model.InspectionData.EnclosureAnimal;
import dev.observatory.model.InspectionData.EnclosureCheck;
import dev.observatory.model.InspectionData.EnclosureEdge;
import dev.observatory.model.InspectionData.EnclosureStatus;
import dev.observatory.model.InspectionData.EnclosureView;
import dev.observatory.model.InspectionData.HorseView;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.function.Function;

/**
 * Panel wording for a pen check. Pure functions of the view; entity type names come from the
 * caller so tests need no language files.
 */
final class EnclosureText {
    /** How the summary line should be colored. */
    enum Tone { PLAIN, AI_ONLY, ESCAPE }

    record Summary(String text, Tone tone) {}

    private EnclosureText() {}

    /** The status as a title, with the animal count for a pen that holds. */
    static String title(EnclosureView view) {
        String status = switch (view.status()) {
            case SCANNING -> "Scanning enclosure…";
            case CLOSED -> "Closed enclosure";
            case CLOSED_TO_WANDERING -> "Closed to wandering";
            case OPEN -> "Open enclosure";
            case UNKNOWN -> "Boundary unavailable";
            case AMBIGUOUS -> "Multiple enclosed sides";
        };
        if (!view.status().enclosed()) return status;
        int count = view.totalAnimals();
        String label = count > view.animals().size() ? count + "+" : Integer.toString(count);
        return label + (count == 1 ? " animal · " : " animals · ") + status;
    }

    /**
     * One line under the title of a pen that holds: whose walking rules traced it, what it relies
     * on, and any other species inside that can walk out or wasn't checked.
     */
    static Summary summary(EnclosureView view, Function<String, String> names) {
        if (!view.status().enclosed()) return new Summary("", Tone.PLAIN);
        if (view.checks().isEmpty()) return new Summary("Fence outline only · no walking rules", Tone.PLAIN);
        EnclosureCheck primary = view.checks().getFirst();
        var parts = new ArrayList<String>();
        parts.add(species(primary, names) + " rules");
        Tone tone = Tone.PLAIN;
        if (view.status() == EnclosureStatus.CLOSED_TO_WANDERING) {
            parts.add("relies on " + reliance(view.edges()));
            tone = Tone.AI_ONLY;
        } else parts.add("every edge blocks");
        int unchecked = 0;
        for (EnclosureCheck check : view.checks().subList(1, view.checks().size())) {
            if (check.status() == EnclosureStatus.OPEN) {
                parts.add(species(check, names) + " walks out");
                tone = Tone.ESCAPE;
            } else if (check.status() == EnclosureStatus.CLOSED_TO_WANDERING && tone == Tone.PLAIN) {
                parts.add(species(check, names) + " relies on AI");
                tone = Tone.AI_ONLY;
            } else if (check.status() == EnclosureStatus.UNKNOWN) unchecked++;
        }
        if (unchecked > 0) parts.add(unchecked + " not checked");
        return new Summary(String.join(" · ", parts), tone);
    }

    /** The view's note, then one line per species check. */
    static String details(EnclosureView view, Function<String, String> names) {
        var text = new StringBuilder(view.note());
        if (view.checks().size() > 1) {
            text.append("\n");
            for (EnclosureCheck check : view.checks()) {
                text.append("\n").append(species(check, names));
                if (check.inside() > 0) text.append(" (").append(check.inside()).append(" inside)");
                text.append(": ").append(check.note());
            }
        }
        return text.toString();
    }

    /** The AI-only barrier kinds among the edges, such as {@code rails and drops}. */
    static String reliance(List<EnclosureEdge> edges) {
        Set<BarrierKind> kinds = EnumSet.noneOf(BarrierKind.class);
        for (EnclosureEdge edge : edges) if (!edge.kind().physical()) kinds.add(edge.kind());
        var words = new ArrayList<String>();
        for (BarrierKind kind : kinds) {
            words.add(switch (kind) {
                case DROP -> "drops";
                case RAIL -> "rails";
                case HAZARD -> "hazards";
                case AVOIDED -> "avoided blocks";
                case UNKNOWN -> "unread blocks";
                case WALL, GATE -> "";
            });
        }
        if (words.isEmpty()) return "AI avoidance";
        if (words.size() == 1) return words.getFirst();
        return String.join(", ", words.subList(0, words.size() - 1)) + " and " + words.getLast();
    }

    /** The second line of a roster row: species, then age or breeding state, then what it's doing. */
    static String animalStatus(EnclosureAnimal animal, String typeName) {
        var parts = new ArrayList<String>();
        if (animal.wantsOut()) parts.add("Target outside");
        parts.add(typeName);
        HorseView horse = animal.horse();
        String state = horse != null ? horseState(animal, horse) : ageState(animal);
        if (!state.isEmpty()) parts.add(state);
        if (!animal.activity().isBlank()) parts.add(animal.activity());
        return String.join(" · ", parts);
    }

    private static String horseState(EnclosureAnimal animal, HorseView horse) {
        if (animal.age() < 0) return "Foal, grows in " + minutes(-animal.age());
        if (animal.age() > 0) return "Cooldown " + minutes(animal.age());
        if (!horse.tamed()) return "Untamed";
        if (!horse.fullHealth()) return "Injured";
        if (horse.mounted()) return "Mounted";
        return horse.loveTicks() > 0 ? "In love" : "Eligible for breeding";
    }

    private static String ageState(EnclosureAnimal animal) {
        if (animal.age() < 0) return "Baby, grows in " + minutes(-animal.age());
        if (animal.age() > 0) return "Cooldown " + minutes(animal.age());
        return animal.loveTicks() > 0 ? "In love" : "";
    }

    /** Whole minutes rounded up, so a few ticks left never reads as zero. */
    static String minutes(int ticks) {
        if (ticks < 1200) return "under 1m";
        return "~" + (ticks + 1199) / 1200 + "m";
    }

    private static String species(EnclosureCheck check, Function<String, String> names) {
        return names.apply(check.type()) + (check.baby() ? " (baby)" : "");
    }
}
