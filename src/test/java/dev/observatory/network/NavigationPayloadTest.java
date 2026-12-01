package dev.observatory.network;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import dev.observatory.network.NavigationSnapshotPayload.Gate;
import dev.observatory.network.NavigationSnapshotPayload.Pin;
import dev.observatory.network.NavigationSnapshotPayload.Point;
import dev.observatory.network.NavigationSnapshotPayload.Route;
import dev.observatory.network.NavigationSnapshotPayload.RouteChoice;
import dev.observatory.network.NavigationSnapshotPayload.Status;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.DecoderException;
import java.util.List;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.neoforged.neoforge.network.connection.ConnectionType;
import org.junit.jupiter.api.Test;

class NavigationPayloadTest {
    private static final String DIMENSION = "minecraft:overworld";

    @Test void preservesNamesCoordinatesAndGateOrderOverTheWire() {
        var dock = new Point(23.5, 90, -112.25);
        var entry = new Point(140.5, 132, -112.25);
        var chart = new NavigationSnapshotPayload(5, DIMENSION, Status.READY, true,
                List.of(new Pin("manual", "shipyard", "Éast Dock", "dock", dock)),
                List.of(new RouteChoice("east-arrival", "East arrival")),
                new Route("east-arrival", 42, List.of(new Gate("Entry", entry, 270), new Gate("Dock", dock, 271.75))));
        var buffer = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY, ConnectionType.NEOFORGE);
        try {
            NavigationSnapshotPayload.CODEC.encode(buffer, chart);
            assertEquals(chart, NavigationSnapshotPayload.CODEC.decode(buffer));
            assertEquals(0, buffer.readableBytes());
        } finally {
            buffer.release();
        }
    }

    @Test void rejectsOversizedPinListsBeforeReadingEntries() {
        var buffer = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY, ConnectionType.NEOFORGE);
        try {
            buffer.writeVarInt(0);
            buffer.writeUtf(DIMENSION);
            buffer.writeByte(0);
            buffer.writeBoolean(false);
            buffer.writeVarInt(NavigationSnapshotPayload.MAX_PINS + 1);
            assertThrows(DecoderException.class, () -> NavigationSnapshotPayload.CODEC.decode(buffer));
        } finally {
            buffer.release();
        }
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
}
