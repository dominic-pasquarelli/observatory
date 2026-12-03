package dev.observatory.network;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import dev.observatory.api.ApproachNavigation.Box;
import dev.observatory.api.ApproachNavigation.Cylinder;
import dev.observatory.api.ApproachNavigation.Leg;
import dev.observatory.network.NavigationSnapshotPayload.Gate;
import dev.observatory.network.NavigationSnapshotPayload.Obstruction;
import dev.observatory.network.NavigationSnapshotPayload.Pin;
import dev.observatory.network.NavigationSnapshotPayload.Point;
import dev.observatory.network.NavigationSnapshotPayload.Route;
import dev.observatory.network.NavigationSnapshotPayload.RouteChoice;
import dev.observatory.network.NavigationSnapshotPayload.Status;
import dev.observatory.network.NavigationSnapshotPayload.Zone;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.DecoderException;
import java.util.List;
import java.util.function.Consumer;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.neoforged.neoforge.network.connection.ConnectionType;
import org.junit.jupiter.api.Test;

class NavigationPayloadTest {
    private static final String DIMENSION = "minecraft:overworld";

    @Test void preservesNamesCoordinatesGateOrderAndCurvedLegsOverTheWire() {
        var dock = new Point(23.5, 90, -112.25);
        var entry = new Point(140.5, 132, -112.25);
        var turn = new Point(23.5, 100, -12.25);
        var chart = new NavigationSnapshotPayload(5, DIMENSION, Status.READY, true,
                List.of(new Pin("manual", "shipyard", "Éast Dock", "dock", dock)),
                List.of(new RouteChoice("east-arrival", "East arrival")),
                new Route("east-arrival", 42, List.of(new Gate("Entry", entry, 270, null), new Gate("Dock", dock, 271.75, null),
                        new Gate("Pad", turn, 180, Leg.arc(Leg.LEFT, 23.5, -62.25))), "pad"),
                true, List.of(new Zone("pad", "Roof pad", "landing_pad", turn, 6, 180.0),
                        new Zone("field", "Field", "dock", entry, 1024, null)),
                false, List.of(new Obstruction("mast", "Mast", 4, new Cylinder(10, -20, 3, 60, 140)),
                        new Obstruction("hangar", "Hangar", 0, new Box(-5, 30, -5, 5, 40, 5))));
        assertEquals(chart, roundTrip(buffer -> NavigationSnapshotPayload.CODEC.encode(buffer, chart)));
        var empty = NavigationSnapshotPayload.empty(6, DIMENSION, Status.DENIED);
        assertEquals(empty, roundTrip(buffer -> NavigationSnapshotPayload.CODEC.encode(buffer, empty)));
    }

    @Test void rejectsOversizedListsBeforeReadingEntries() {
        assertThrows(DecoderException.class, () -> roundTrip(buffer -> {
            header(buffer);
            buffer.writeVarInt(NavigationSnapshotPayload.MAX_PINS + 1);
        }));
        assertThrows(DecoderException.class, () -> roundTrip(buffer -> {
            emptyThroughRoute(buffer);
            buffer.writeBoolean(false);
            buffer.writeVarInt(NavigationSnapshotPayload.MAX_ZONES + 1);
        }));
        assertThrows(DecoderException.class, () -> roundTrip(buffer -> {
            emptyThroughRoute(buffer);
            buffer.writeBoolean(false);
            buffer.writeVarInt(0);
            buffer.writeBoolean(false);
            buffer.writeVarInt(NavigationSnapshotPayload.MAX_OBSTRUCTIONS + 1);
        }));
    }

    @Test void rejectsGeometryTheChartCannotHold() {
        var point = new Point(0, 64, 0);
        var arcFirst = new NavigationSnapshotPayload(1, DIMENSION, Status.READY, false, List.of(), List.of(),
                new Route("arc", 1, List.of(new Gate("Entry", point, 0, Leg.arc(Leg.RIGHT, 5, 5)),
                        new Gate("Dock", new Point(10, 64, 0), 0, null)), null),
                false, List.of(), false, List.of());
        assertThrows(DecoderException.class, () -> roundTrip(buffer -> NavigationSnapshotPayload.CODEC.encode(buffer, arcFirst)));

        // A hand-built shape that skips validation is refused on arrival.
        assertThrows(DecoderException.class, () -> roundTrip(buffer -> {
            emptyThroughRoute(buffer);
            buffer.writeBoolean(false);
            buffer.writeVarInt(0);
            buffer.writeBoolean(false);
            buffer.writeVarInt(1);
            buffer.writeUtf("mast");
            buffer.writeUtf("Mast");
            buffer.writeDouble(4);
            buffer.writeByte(0);
            for (double value : new double[]{0, 0, 0.1, 0, 10}) buffer.writeDouble(value);
        }));
        var tiny = new NavigationSnapshotPayload(1, DIMENSION, Status.READY, false, List.of(), List.of(), null,
                false, List.of(new Zone("pad", "Pad", "dock", point, 0.25, null)), false, List.of());
        assertThrows(DecoderException.class, () -> roundTrip(buffer -> NavigationSnapshotPayload.CODEC.encode(buffer, tiny)));
    }

    @Test void rejectsUnrecognizedRouteIdsBeforeServerLookup() {
        var buffer = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY, ConnectionType.NEOFORGE);
        try {
            buffer.writeVarInt(1);
            buffer.writeUtf("../outside");
            assertThrows(DecoderException.class, () -> NavigationQueryPayload.CODEC.decode(buffer));
        } finally {
            buffer.release();
        }
    }

    private static NavigationSnapshotPayload roundTrip(Consumer<RegistryFriendlyByteBuf> writer) {
        var buffer = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY, ConnectionType.NEOFORGE);
        try {
            writer.accept(buffer);
            var decoded = NavigationSnapshotPayload.CODEC.decode(buffer);
            assertEquals(0, buffer.readableBytes());
            return decoded;
        } finally {
            buffer.release();
        }
    }

    private static void header(RegistryFriendlyByteBuf buffer) {
        buffer.writeVarInt(0);
        buffer.writeUtf(DIMENSION);
        buffer.writeByte(0);
        buffer.writeBoolean(false);
    }

    private static void emptyThroughRoute(RegistryFriendlyByteBuf buffer) {
        header(buffer);
        buffer.writeVarInt(0);
        buffer.writeVarInt(0);
        buffer.writeBoolean(false);
    }
}
