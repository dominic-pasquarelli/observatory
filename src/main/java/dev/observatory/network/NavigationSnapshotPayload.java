package dev.observatory.network;

import dev.observatory.Observatory;
import io.netty.handler.codec.DecoderException;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/** Bounded projection of the save's navigation data for an authorized player. */
public record NavigationSnapshotPayload(int requestId, String dimension, Status status, boolean pinsTruncated,
        List<Pin> pins, List<RouteChoice> approaches, Route route) implements CustomPacketPayload {
    public static final int MAX_PINS = 128;
    public static final int MAX_APPROACHES = 128;
    public static final int MAX_GATES = 32;
    public static final Type<NavigationSnapshotPayload> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(
            Observatory.MOD_ID, "navigation_snapshot_v1"));
    public static final StreamCodec<RegistryFriendlyByteBuf, NavigationSnapshotPayload> CODEC = StreamCodec.of(
            (buffer, payload) -> payload.write(buffer), NavigationSnapshotPayload::read);

    public NavigationSnapshotPayload {
        pins = List.copyOf(pins);
        approaches = List.copyOf(approaches);
    }

    public enum Status { READY, DENIED, UNAVAILABLE }
    public record Point(double x, double y, double z) {}
    public record Pin(String source, String id, String name, String category, Point point) {}
    public record RouteChoice(String id, String name) {}
    public record Gate(String name, Point point, double headingDegrees) {}
    public record Route(String id, long revision, List<Gate> gates) {
        public Route { gates = List.copyOf(gates); }
    }

    public static NavigationSnapshotPayload empty(int requestId, String dimension, Status status) {
        return new NavigationSnapshotPayload(requestId, dimension, status, false, List.of(), List.of(), null);
    }

    private void write(RegistryFriendlyByteBuf buffer) {
        buffer.writeVarInt(requestId);
        buffer.writeUtf(dimension, 256);
        buffer.writeByte(status.ordinal());
        buffer.writeBoolean(pinsTruncated);
        buffer.writeVarInt(pins.size());
        for (Pin pin : pins) {
            buffer.writeUtf(pin.source(), 128);
            buffer.writeUtf(pin.id(), 128);
            buffer.writeUtf(pin.name(), 256);
            buffer.writeUtf(pin.category(), 128);
            writePoint(buffer, pin.point());
        }
        buffer.writeVarInt(approaches.size());
        for (RouteChoice choice : approaches) {
            buffer.writeUtf(choice.id(), 64);
            buffer.writeUtf(choice.name(), 128);
        }
        buffer.writeBoolean(route != null);
        if (route != null) {
            buffer.writeUtf(route.id(), 64);
            buffer.writeVarLong(route.revision());
            buffer.writeVarInt(route.gates().size());
            for (Gate gate : route.gates()) {
                buffer.writeUtf(gate.name(), 96);
                writePoint(buffer, gate.point());
                buffer.writeDouble(gate.headingDegrees());
            }
        }
    }

    private static NavigationSnapshotPayload read(RegistryFriendlyByteBuf buffer) {
        int requestId = buffer.readVarInt();
        String dimension = buffer.readUtf(256);
        Status status = switch (buffer.readUnsignedByte()) {
            case 0 -> Status.READY;
            case 1 -> Status.DENIED;
            case 2 -> Status.UNAVAILABLE;
            default -> throw new DecoderException("Invalid chart status");
        };
        boolean pinsTruncated = buffer.readBoolean();
        int count = readCount(buffer, MAX_PINS);
        List<Pin> pins = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            pins.add(new Pin(buffer.readUtf(128), buffer.readUtf(128), buffer.readUtf(256), buffer.readUtf(128),
                    readPoint(buffer)));
        }
        count = readCount(buffer, MAX_APPROACHES);
        List<RouteChoice> choices = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            choices.add(new RouteChoice(buffer.readUtf(64), buffer.readUtf(128)));
        }
        Route route = null;
        if (buffer.readBoolean()) {
            String id = buffer.readUtf(64);
            long revision = buffer.readVarLong();
            count = readCount(buffer, MAX_GATES);
            if (count < 2 || revision < 1) throw new DecoderException("Invalid approach route");
            List<Gate> gates = new ArrayList<>(count);
            for (int i = 0; i < count; i++) {
                String name = buffer.readUtf(96);
                Point point = readPoint(buffer);
                double heading = buffer.readDouble();
                if (!Double.isFinite(heading) || heading < 0 || heading >= 360) {
                    throw new DecoderException("Invalid gate heading");
                }
                gates.add(new Gate(name, point, heading));
            }
            route = new Route(id, revision, gates);
        }
        return new NavigationSnapshotPayload(requestId, dimension, status, pinsTruncated, pins, choices, route);
    }

    private static void writePoint(RegistryFriendlyByteBuf buffer, Point point) {
        buffer.writeDouble(point.x());
        buffer.writeDouble(point.y());
        buffer.writeDouble(point.z());
    }

    private static Point readPoint(RegistryFriendlyByteBuf buffer) {
        double x = buffer.readDouble(), y = buffer.readDouble(), z = buffer.readDouble();
        if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)
                || Math.abs(x) > 30_000_000 || Math.abs(y) > 30_000_000 || Math.abs(z) > 30_000_000) {
            throw new DecoderException("Invalid chart location");
        }
        return new Point(x, y, z);
    }

    private static int readCount(RegistryFriendlyByteBuf buffer, int maximum) {
        int count = buffer.readVarInt();
        if (count < 0 || count > maximum) throw new DecoderException("Chart exceeded network limits");
        return count;
    }

    @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
}
