package dev.observatory.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.observatory.client.EnclosureText.Tone;
import dev.observatory.model.InspectionData.BarrierKind;
import dev.observatory.model.InspectionData.EnclosureAnimal;
import dev.observatory.model.InspectionData.EnclosureCheck;
import dev.observatory.model.InspectionData.EnclosureEdge;
import dev.observatory.model.InspectionData.EnclosureStatus;
import dev.observatory.model.InspectionData.EnclosureView;
import dev.observatory.model.InspectionData.HorseView;
import dev.observatory.model.InspectionData.Point;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class EnclosureTextTest {
    private static final Point ORIGIN = new Point(0.5, 64, 0.5);

    private static EnclosureCheck check(String type, EnclosureStatus status) {
        return new EnclosureCheck(type, false, 1, status, status.name(), List.of(), List.of());
    }

    private static EnclosureView view(EnclosureStatus status, List<EnclosureEdge> edges, EnclosureCheck... checks) {
        return new EnclosureView(status, ORIGIN, List.of(), List.of(), 3, "Note.", 1, 0, edges, List.of(checks));
    }

    private static EnclosureEdge edge(BarrierKind kind) { return new EnclosureEdge(0, 64, 0, 0, kind); }

    @Test void physicallyClosedPenNamesTheRulesItWasTracedWith() {
        var summary = EnclosureText.summary(view(EnclosureStatus.CLOSED, List.of(edge(BarrierKind.WALL)),
                check("minecraft:cow", EnclosureStatus.CLOSED)), PanelText::titleCase);
        assertEquals("Cow rules · every edge blocks", summary.text());
        assertEquals(Tone.PLAIN, summary.tone());
    }

    @Test void aiOnlyPenListsWhatItReliesOnInAFixedOrder() {
        var edges = List.of(edge(BarrierKind.WALL), edge(BarrierKind.RAIL), edge(BarrierKind.DROP), edge(BarrierKind.RAIL));
        var summary = EnclosureText.summary(view(EnclosureStatus.CLOSED_TO_WANDERING, edges,
                check("minecraft:sheep", EnclosureStatus.CLOSED_TO_WANDERING)), PanelText::titleCase);
        assertEquals("Sheep rules · relies on drops and rails", summary.text());
        assertEquals(Tone.AI_ONLY, summary.tone());
    }

    @Test void anotherSpeciesWalkingOutOutranksTheAiOnlyWarning() {
        var summary = EnclosureText.summary(view(EnclosureStatus.CLOSED_TO_WANDERING, List.of(edge(BarrierKind.HAZARD)),
                check("minecraft:cow", EnclosureStatus.CLOSED_TO_WANDERING),
                check("minecraft:chicken", EnclosureStatus.OPEN),
                check("minecraft:frog", EnclosureStatus.UNKNOWN)), PanelText::titleCase);
        assertEquals("Cow rules · relies on hazards · Chicken walks out · 1 not checked", summary.text());
        assertEquals(Tone.ESCAPE, summary.tone());
    }

    @Test void fenceLineFallbackAndOpenPensSaySoPlainly() {
        assertEquals("Fence outline only · no walking rules",
                EnclosureText.summary(view(EnclosureStatus.CLOSED, List.of()), PanelText::titleCase).text());
        assertEquals("", EnclosureText.summary(view(EnclosureStatus.OPEN, List.of()), PanelText::titleCase).text());
        assertEquals("Open enclosure", EnclosureText.title(view(EnclosureStatus.OPEN, List.of())));
        // Three counted but none listed: the roster was capped, so the count is a lower bound.
        assertEquals("3+ animals · Closed to wandering",
                EnclosureText.title(view(EnclosureStatus.CLOSED_TO_WANDERING, List.of())));
    }

    @Test void detailsListEverySpeciesOnlyWhenThereIsMoreThanOne() {
        var single = view(EnclosureStatus.CLOSED, List.of(), check("minecraft:cow", EnclosureStatus.CLOSED));
        assertEquals("Note.", EnclosureText.details(single, PanelText::titleCase));
        var mixed = view(EnclosureStatus.CLOSED, List.of(), check("minecraft:cow", EnclosureStatus.CLOSED),
                new EnclosureCheck("minecraft:pig", true, 0, EnclosureStatus.OPEN, "Can walk out.", List.of(), List.of()));
        assertEquals("Note.\n\nCow (1 inside): CLOSED\nPig (baby): Can walk out.",
                EnclosureText.details(mixed, PanelText::titleCase));
    }

    @Test void rosterRowsShowAgeLoveActivityAndAnOutsideTarget() {
        var calf = new EnclosureAnimal(new UUID(0, 1), 1, "Cow", "minecraft:cow", ORIGIN, -23999, null, 0, "Following parent", false);
        assertEquals("Cow · Baby, grows in ~20m · Following parent", EnclosureText.animalStatus(calf, "Cow"));
        var bull = new EnclosureAnimal(new UUID(0, 2), 2, "Cow", "minecraft:cow", ORIGIN, 0, null, 300, "Seeking a mate", true);
        assertEquals("Target outside · Cow · In love · Seeking a mate", EnclosureText.animalStatus(bull, "Cow"));
        var resting = new EnclosureAnimal(new UUID(0, 3), 3, "Pig", "minecraft:pig", ORIGIN, 40, null, 0, "", false);
        assertEquals("Pig · Cooldown under 1m", EnclosureText.animalStatus(resting, "Pig"));
        var horse = new EnclosureAnimal(new UUID(0, 4), 4, "Horse", "minecraft:horse", ORIGIN, 0,
                new HorseView(22, 0.25, 0.7, false, true, 0, false), 0, "Wandering", false);
        assertEquals("Horse · Untamed · Wandering", EnclosureText.animalStatus(horse, "Horse"));
    }

    @Test void minutesNeverReadAsZero() {
        assertEquals("under 1m", EnclosureText.minutes(1));
        assertEquals("under 1m", EnclosureText.minutes(1199));
        assertEquals("~1m", EnclosureText.minutes(1200));
        assertEquals("~2m", EnclosureText.minutes(1201));
        assertTrue(EnclosureText.minutes(-5).startsWith("under"));
    }
}
