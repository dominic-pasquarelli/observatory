package dev.observatory.map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.observatory.api.AirshipTelemetry;
import dev.observatory.api.AirshipTelemetry.Sample;
import dev.observatory.api.AirshipTelemetry.Trajectory;
import dev.observatory.api.AirshipTelemetry.Vector;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class TrajectoryDeltaTest {
    private static final UUID SHIP = UUID.fromString("fa348f2c-0522-41a8-8877-3e4227c79840");
    private static final Trajectory TRAIL = trail(10, 14);

    @Test
    void returnsOnlySamplesTheClientHasNotSeen() {
        var delta = AirshipHttpApi.TrajectoryDelta.of(TRAIL, 12);
        assertTrue(delta.delta());
        assertEquals(List.of(13L, 14L), sequences(delta.samples()));
        assertEquals(12, delta.since());
        assertEquals("minecraft:overworld", delta.dimension());

        var current = AirshipHttpApi.TrajectoryDelta.of(TRAIL, 14);
        assertTrue(current.delta());
        assertTrue(current.samples().isEmpty());

        // A client that holds the sample before the oldest retained one can still continue the line.
        var adjacent = AirshipHttpApi.TrajectoryDelta.of(TRAIL, 9);
        assertTrue(adjacent.delta());
        assertEquals(List.of(10L, 11L, 12L, 13L, 14L), sequences(adjacent.samples()));
    }

    @Test
    void replacesTheTrailWhenTheClientCannotContinueIt() {
        // The client fell behind the retained window, so samples between were dropped.
        var aged = AirshipHttpApi.TrajectoryDelta.of(TRAIL, 3);
        assertFalse(aged.delta());
        assertEquals(TRAIL.samples(), aged.samples());

        // A sequence newer than any capture comes from an earlier server session.
        var restarted = AirshipHttpApi.TrajectoryDelta.of(TRAIL, 400);
        assertFalse(restarted.delta());
        assertEquals(TRAIL.samples(), restarted.samples());
    }

    private static Trajectory trail(long first, long last) {
        var samples = new ArrayList<Sample>();
        for (long sequence = first; sequence <= last; sequence++) {
            samples.add(new Sample(1000 + sequence, sequence, new Vector(sequence, 64, 0), null, sequence == first));
        }
        return new Trajectory(AirshipTelemetry.SCHEMA_VERSION, SHIP, "minecraft:overworld",
                AirshipTelemetry.INTERVAL_TICKS, samples);
    }

    private static List<Long> sequences(List<Sample> samples) {
        return samples.stream().map(Sample::sequence).toList();
    }
}
