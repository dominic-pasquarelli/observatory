package dev.observatory.integration;

import java.util.Map;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class WinchObservationTest {
    private static final BlockPos WINCH = new BlockPos(4, 60, 3);
    private static final BlockPos LOAD = new BlockPos(400, 60, 30);
    private static final UUID SHIP = UUID.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa");
    private static final UUID PAYLOAD = UUID.fromString("bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb");
    private static final Map<String, Object> POSE = Map.of("test", true);

    @Test void restLengthUsesTheCommandedSegmentRatherThanTheStretchedPath() {
        assertEquals(7.3125, WinchObservation.restLength(9, 0.3125));
        assertEquals(7.0, WinchObservation.restLength(8, 1.0));
        assertEquals(7.0, WinchObservation.restLength(9, 0.0));
        assertTrue(Double.isNaN(WinchObservation.restLength(1, 0.5)));
        assertTrue(Double.isNaN(WinchObservation.restLength(4097, 0.5)));
        assertTrue(Double.isNaN(WinchObservation.restLength(9, Double.POSITIVE_INFINITY)));
        assertTrue(Double.isNaN(WinchObservation.restLength(9, 1.01)));
    }

    @Test void reportsTheOtherCraftInEitherEndpointOrder() {
        var winch = endpoint(WINCH, SHIP, new Vec3(4, 65, 3));
        var load = endpoint(LOAD, PAYLOAD, new Vec3(4, 61, 6));
        var report = WinchObservation.payload(WINCH, winch, load);
        assertEquals(report, WinchObservation.payload(WINCH, load, winch));
        assertEquals(PAYLOAD.toString(), report.get("id"));
        assertEquals(61.0, report.get("anchorY"));
        assertEquals(0.25, report.get("anchorLocalY"));
        assertEquals(4.0, report.get("drop"));
        assertEquals(5.0, report.get("span"));
        assertSame(POSE, report.get("pose"));
    }

    @Test void rejectsAMovedOrUnresolvedEndpointAndInsufficientDrop() {
        var winch = endpoint(WINCH, SHIP, new Vec3(4, 65, 3));
        assertNull(WinchObservation.payload(WINCH, winch, endpoint(LOAD, SHIP, new Vec3(4, 60, 3))));
        assertNull(WinchObservation.payload(WINCH, winch, endpoint(LOAD, PAYLOAD, new Vec3(4, 66, 3))));
        assertNull(WinchObservation.payload(WINCH, winch, endpoint(LOAD, null, new Vec3(4, 60, 3))));
        assertNull(WinchObservation.payload(WINCH, winch, endpoint(WINCH, PAYLOAD, new Vec3(4, 60, 3))));
        assertNull(WinchObservation.payload(WINCH, winch, null));
    }

    private static WinchObservation.Endpoint endpoint(BlockPos pos, UUID craft, Vec3 world) {
        return new WinchObservation.Endpoint(pos, craft, new Vec3(1.0, 0.25, -1.0), world, POSE);
    }
}
