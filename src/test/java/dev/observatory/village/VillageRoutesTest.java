package dev.observatory.village;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.observatory.model.VillageData.Activity;
import dev.observatory.model.VillageData.Outcome;
import dev.observatory.model.VillageData.Purpose;
import dev.observatory.model.VillageData.Span;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** Which places villagers walk between through a day, and how a chain of searches ends. */
class VillageRoutesTest {
    /** Schedule.VILLAGER_DEFAULT as read tick by tick, with the midnight wrap folded in. */
    static final List<Span> ADULT = List.of(new Span(10, Activity.IDLE), new Span(2000, Activity.WORK),
            new Span(9000, Activity.MEET), new Span(11000, Activity.IDLE), new Span(12000, Activity.REST));
    /** Schedule.VILLAGER_BABY. */
    static final List<Span> BABY = List.of(new Span(10, Activity.IDLE), new Span(3000, Activity.PLAY),
            new Span(6000, Activity.IDLE), new Span(10000, Activity.PLAY), new Span(12000, Activity.REST));

    @Test
    void anAdultGoesFromBedToWorkToTheBellAndBack() {
        assertEquals(List.of(Purpose.HOME, Purpose.WORK, Purpose.MEET), VillageRoutes.dayOrder(ADULT, EnumSet.allOf(Purpose.class)));
        assertEquals(List.of(Purpose.HOME, Purpose.MEET), VillageRoutes.dayOrder(ADULT, Set.of(Purpose.HOME, Purpose.MEET)),
                "Without a workstation the villager skips work");
        assertEquals(List.of(), VillageRoutes.dayOrder(ADULT, Set.of(Purpose.HOME)), "One place has nothing to walk between");
    }

    @Test
    void aBabyOnlyGoesHomeAndAScheduleWithoutRestStartsAtMidnight() {
        assertEquals(List.of(), VillageRoutes.dayOrder(BABY, EnumSet.allOf(Purpose.class)),
                "A baby's schedule has neither work nor meeting");
        var noRest = List.of(new Span(0, Activity.MEET), new Span(6000, Activity.WORK));
        assertEquals(List.of(Purpose.MEET, Purpose.WORK), VillageRoutes.dayOrder(noRest, EnumSet.allOf(Purpose.class)));
    }

    @Test
    void theScheduleWrapsAroundMidnight() {
        assertEquals(Activity.REST, VillageRoutes.activityAt(ADULT, 5), "Before the first span, the last one still runs");
        assertEquals(Activity.IDLE, VillageRoutes.activityAt(ADULT, 10));
        assertEquals(Activity.WORK, VillageRoutes.activityAt(ADULT, 8999));
        assertEquals(Activity.MEET, VillageRoutes.activityAt(ADULT, 24000 + 9000));
        assertEquals(Activity.REST, VillageRoutes.activityAt(ADULT, -1));
        assertEquals(Activity.OTHER, VillageRoutes.activityAt(List.of(), 100));
    }

    @Test
    void routesEndByTheVillagersOwnDistances() {
        assertEquals(Outcome.REACHED, VillageRoutes.outcome(Purpose.HOME, true, true, 1, false));
        assertEquals(Outcome.CLOSE, VillageRoutes.outcome(Purpose.HOME, true, false, 1, false),
                "Beside the bed counts as there, though no search reached the spot above it");
        assertEquals(Outcome.SHORT, VillageRoutes.outcome(Purpose.HOME, true, false, 2, false));
        assertEquals(Outcome.CLOSE, VillageRoutes.outcome(Purpose.MEET, true, false, 6, false), "Meeting is anywhere near the bell");
        assertEquals(Outcome.SHORT, VillageRoutes.outcome(Purpose.MEET, true, false, 7, false));
        assertEquals(Outcome.NO_ROUTE, VillageRoutes.outcome(Purpose.WORK, false, false, 30, false));
        assertEquals(Outcome.UNKNOWN, VillageRoutes.outcome(Purpose.WORK, true, true, 0, true),
                "Unloaded chunks make any answer unknown");
    }

    @Test
    void farPlacesAreHoppedToAndShortRoutesSearchAgainOnlyWhileGettingCloser() {
        assertFalse(VillageRoutes.tooFar(Purpose.HOME, 150));
        assertTrue(VillageRoutes.tooFar(Purpose.HOME, 151));
        assertTrue(VillageRoutes.tooFar(Purpose.WORK, 101));
        assertTrue(VillageRoutes.searchAgain(Purpose.WORK, 1, 90, 45));
        assertFalse(VillageRoutes.searchAgain(Purpose.WORK, 1, 45, 45), "No progress, no new search");
        assertFalse(VillageRoutes.searchAgain(Purpose.WORK, 1, 45, 1), "Close enough to stop");
        assertFalse(VillageRoutes.searchAgain(Purpose.WORK, VillageRoutes.MAX_SEARCHES, 90, 45));
    }
}
