package dev.observatory.control.survey;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.observatory.api.AreaSurveys;
import dev.observatory.api.AreaSurveys.Area;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class SurveyPlannerTest {
    @Test
    void areasAreNormalizedAndBounded() {
        assertEquals(new Area(-10, -20, 30, 40), Area.of(30, 40, -10, -20));
        assertThrows(IllegalArgumentException.class, () -> Area.of(0, 0, 10, 100), "a side under 16 blocks");
        assertThrows(IllegalArgumentException.class, () -> Area.of(0, 0, 2048, 20), "a side over 2,048 blocks");
        // 2,048 by 1,024 blocks is 8,192 chunks: too many for one survey.
        assertThrows(IllegalArgumentException.class, () -> Area.of(0, 0, 2047, 1023));
        assertEquals(4096, Area.of(0, 0, 1023, 1023).chunks());
        // A partly covered chunk at each edge counts.
        assertEquals(4, Area.of(8, 8, 23, 23).chunks());
        assertThrows(IllegalArgumentException.class,
                () -> new AreaSurveys.Request(Area.of(0, 0, 99, 99), 100, 8), "lane spacing below the minimum");
    }

    @Test
    void lanesRunAlongTheLongerSideFromTheNearestCorner() {
        var area = Area.of(0, 0, 639, 199);
        var legs = SurveyPlanner.lanes(area, 100, 700, 250);
        // 200 blocks across at 100 apart: two lanes, two legs each, running along X.
        assertEquals(4, legs.size());
        legs.forEach(planned -> {
            var leg = planned.leg();
            assertTrue(leg.x() >= area.minX() && leg.x() <= area.maxX() + 1, "inside the area: " + leg);
            assertTrue(leg.z() >= area.minZ() && leg.z() <= area.maxZ() + 1, "inside the area: " + leg);
        });
        // The craft is past the far X and Z corner, so the first lane is the high-Z one, flown from high X.
        assertEquals(639.5, legs.get(0).leg().x());
        assertEquals(150.0, legs.get(0).leg().z());
        assertEquals(0.5, legs.get(1).leg().x());
        // The next lane comes back the other way.
        assertEquals(0.5, legs.get(2).leg().x());
        assertEquals(50.0, legs.get(2).leg().z());
        assertEquals(639.5, legs.get(3).leg().x());
    }

    @Test
    void lanesSwathsCoverEveryChunk() {
        var area = Area.of(-333, 17, 401, 700);
        Set<Long> covered = new HashSet<>();
        for (var leg : SurveyPlanner.lanes(area, 96, 0, 0)) {
            for (int x = leg.chunkMinX(); x <= leg.chunkMaxX(); x++) {
                for (int z = leg.chunkMinZ(); z <= leg.chunkMaxZ(); z++) covered.add(key(x, z));
            }
        }
        for (int x = area.chunkMinX(); x <= area.chunkMaxX(); x++) {
            for (int z = area.chunkMinZ(); z <= area.chunkMaxZ(); z++) assertTrue(covered.contains(key(x, z)), x + ", " + z);
        }
    }

    @Test
    void spacingFollowsTheCaptureDistance() {
        assertEquals(352, SurveyPlanner.laneSpacing(12));
        assertEquals(AreaSurveys.MIN_LANE_SPACING, SurveyPlanner.laneSpacing(1));
        assertEquals(AreaSurveys.MAX_LANE_SPACING, SurveyPlanner.laneSpacing(32));
        assertEquals(8, SurveyPlanner.arrivalRadius(32));
        assertEquals(32, SurveyPlanner.arrivalRadius(512));
        assertEquals(176, SurveyPlanner.fillReach(352, 1));
        assertEquals(44, SurveyPlanner.fillReach(352, 3));
        assertEquals(16, SurveyPlanner.fillReach(64, 4));
    }

    @Test
    void fillVisitsMissingChunksNearestFirstAndCountsThoseOnTheWay() {
        var area = Area.of(0, 0, 255, 255);
        Set<Long> missing = Set.of(key(0, 0), key(1, 0), key(15, 15));
        var legs = SurveyPlanner.fill(area, (x, z) -> !missing.contains(key(x, z)), SurveyPlanner.fillReach(64, 1), 250, 250);
        // The far corner chunk is nearest the craft; chunks 0,0 and 1,0 are within half a lane of each other.
        assertEquals(2, legs.size());
        assertEquals(248.0, legs.get(0).leg().x());
        assertEquals(AreaSurveys.FILL, legs.get(0).leg().kind());
        assertEquals(List.of(1.0 * 16 + 8, 8.0), List.of(legs.get(1).leg().x(), legs.get(1).leg().z()));
    }

    static long key(int x, int z) { return ((long) x << 32) ^ (z & 0xffffffffL); }
}
