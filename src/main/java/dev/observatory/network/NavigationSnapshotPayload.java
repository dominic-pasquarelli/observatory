package dev.observatory.network;

import dev.observatory.Observatory;
import dev.observatory.api.ApproachNavigation;
import dev.observatory.api.ApproachNavigation.Box;
import dev.observatory.api.ApproachNavigation.Cylinder;
import dev.observatory.api.ApproachNavigation.Leg;
import dev.observatory.api.ApproachNavigation.Shape;
import io.netty.handler.codec.DecoderException;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/**
 * Bounded projection of the save's navigation data for an authorized player: the closest pins, landing zones and
 * obstructions in the player's dimension, the approach index, and the selected approach with its curved legs.
 */
public record NavigationSnapshotPayload(int requestId, String dimension, Status status, boolean pinsTruncated,
        List<Pin> pins, List<RouteChoice> approaches, Route route, boolean zonesTruncated, List<Zone> zones,
        boolean obstructionsTruncated, List<Obstruction> obstructions) implements CustomPacketPayload {
    public static final int MAX_PINS = 128;
    public static final int MAX_APPROACHES = 128;
    public static final int MAX_GATES = 32;
    public static final int MAX_ZONES = 64;
    public static final int MAX_OBSTRUCTIONS = 128;
    public static final Type<NavigationSnapshotPayload> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(
            Observatory.MOD_ID, "navigation_snapshot_v2"));
    public static final StreamCodec<RegistryFriendlyByteBuf, NavigationSnapshotPayload> CODEC = StreamCodec.of(
            (buffer, payload) -> payload.write(buffer), NavigationSnapshotPayload::read);

    public NavigationSnapshotPayload {
        pins = List.copyOf(pins);
        approaches = List.copyOf(approaches);
        zones = List.copyOf(zones);
        obstructions = List.copyOf(obstructions);
    }

    public enum Status { READY, DENIED, UNAVAILABLE }
    public record Point(double x, double y, double z) {}
    public record Pin(String source, String id, String name, String category, Point point) {}
    public record RouteChoice(String id, String name) {}
    /** A null leg is straight. */
    public record Gate(String name, Point point, double headingDegrees, Leg leg) {}
    public record Route(String id, long revision, List<Gate> gates, String landingZoneId) {
        public Route { gates = List.copyOf(gates); }
    }
    public record Zone(String id, String name, String category, Point center, double radius, Double headingDegrees) {}
    public record Obstruction(String id, String name, double buffer, Shape shape) {}

    public static NavigationSnapshotPayload empty(int requestId, String dimension, Status status) {
        return new NavigationSnapshotPayload(requestId, dimension, status, false, List.of(), List.of(), null,
                false, List.of(), false, List.of());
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
                boolean arc = gate.leg() != null && gate.leg().isArc();
                buffer.writeBoolean(arc);
                if (arc) {
                    buffer.writeBoolean(gate.leg().turnsRight());
                    buffer.writeDouble(gate.leg().centerX());
                    buffer.writeDouble(gate.leg().centerZ());
                }
            }
            buffer.writeBoolean(route.landingZoneId() != null);
            if (route.landingZoneId() != null) buffer.writeUtf(route.landingZoneId(), 64);
        }
        buffer.writeBoolean(zonesTruncated);
        buffer.writeVarInt(zones.size());
        for (Zone zone : zones) {
            buffer.writeUtf(zone.id(), 64);
            buffer.writeUtf(zone.name(), 96);
            buffer.writeUtf(zone.category(), 32);
            writePoint(buffer, zone.center());
            buffer.writeDouble(zone.radius());
            buffer.writeBoolean(zone.headingDegrees() != null);
            if (zone.headingDegrees() != null) buffer.writeDouble(zone.headingDegrees());
        }
        buffer.writeBoolean(obstructionsTruncated);
        buffer.writeVarInt(obstructions.size());
        for (Obstruction obstruction : obstructions) {
            buffer.writeUtf(obstruction.id(), 64);
            buffer.writeUtf(obstruction.name(), 96);
            buffer.writeDouble(obstruction.buffer());
            switch (obstruction.shape()) {
                case Cylinder cylinder -> {
                    buffer.writeByte(0);
                    buffer.writeDouble(cylinder.x());
                    buffer.writeDouble(cylinder.z());
                    buffer.writeDouble(cylinder.radius());
                    buffer.writeDouble(cylinder.minY());
                    buffer.writeDouble(cylinder.maxY());
                }
                case Box box -> {
                    buffer.writeByte(1);
                    buffer.writeDouble(box.minX());
                    buffer.writeDouble(box.minY());
                    buffer.writeDouble(box.minZ());
                    buffer.writeDouble(box.maxX());
                    buffer.writeDouble(box.maxY());
                    buffer.writeDouble(box.maxZ());
                }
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
        Route route = buffer.readBoolean() ? readRoute(buffer) : null;
        boolean zonesTruncated = buffer.readBoolean();
        count = readCount(buffer, MAX_ZONES);
        List<Zone> zones = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            String id = buffer.readUtf(64), name = buffer.readUtf(96), category = buffer.readUtf(32);
            Point center = readPoint(buffer);
            double radius = buffer.readDouble();
            Double heading = buffer.readBoolean() ? readHeading(buffer) : null;
            if (!(radius >= ApproachNavigation.MIN_ZONE_RADIUS && radius <= ApproachNavigation.MAX_ZONE_RADIUS)) {
                throw new DecoderException("Invalid landing zone radius");
            }
            zones.add(new Zone(id, name, category, center, radius, heading));
        }
        boolean obstructionsTruncated = buffer.readBoolean();
        count = readCount(buffer, MAX_OBSTRUCTIONS);
        List<Obstruction> obstructions = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            String id = buffer.readUtf(64), name = buffer.readUtf(96);
            double margin = buffer.readDouble();
            if (!(margin >= 0 && margin <= ApproachNavigation.MAX_BUFFER)) throw new DecoderException("Invalid buffer");
            obstructions.add(new Obstruction(id, name, margin, readShape(buffer)));
        }
        return new NavigationSnapshotPayload(requestId, dimension, status, pinsTruncated, pins, choices, route,
                zonesTruncated, zones, obstructionsTruncated, obstructions);
    }

    private static Route readRoute(RegistryFriendlyByteBuf buffer) {
        String id = buffer.readUtf(64);
        long revision = buffer.readVarLong();
        int count = readCount(buffer, MAX_GATES);
        if (count < 2 || revision < 1) throw new DecoderException("Invalid approach route");
        List<Gate> gates = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            String name = buffer.readUtf(96);
            Point point = readPoint(buffer);
            double heading = readHeading(buffer);
            Leg leg = null;
            if (buffer.readBoolean()) {
                if (i == 0) throw new DecoderException("The first gate has no incoming leg");
                boolean right = buffer.readBoolean();
                double centerX = buffer.readDouble(), centerZ = buffer.readDouble();
                leg = valid(() -> Leg.arc(right ? Leg.RIGHT : Leg.LEFT, centerX, centerZ));
            }
            gates.add(new Gate(name, point, heading, leg));
        }
        String zone = buffer.readBoolean() ? buffer.readUtf(64) : null;
        return new Route(id, revision, gates, zone);
    }

    private static Shape readShape(RegistryFriendlyByteBuf buffer) {
        return switch (buffer.readUnsignedByte()) {
            case 0 -> {
                double x = buffer.readDouble(), z = buffer.readDouble(), radius = buffer.readDouble();
                double minY = buffer.readDouble(), maxY = buffer.readDouble();
                yield valid(() -> new Cylinder(x, z, radius, minY, maxY));
            }
            case 1 -> {
                double minX = buffer.readDouble(), minY = buffer.readDouble(), minZ = buffer.readDouble();
                double maxX = buffer.readDouble(), maxY = buffer.readDouble(), maxZ = buffer.readDouble();
                yield valid(() -> new Box(minX, minY, minZ, maxX, maxY, maxZ));
            }
            default -> throw new DecoderException("Invalid obstruction shape");
        };
    }

    private static <T> T valid(java.util.function.Supplier<T> decoded) {
        try {
            return decoded.get();
        } catch (IllegalArgumentException invalid) {
            throw new DecoderException("Invalid navigation geometry", invalid);
        }
    }

    private static double readHeading(RegistryFriendlyByteBuf buffer) {
        double heading = buffer.readDouble();
        if (!Double.isFinite(heading) || heading < 0 || heading >= 360) throw new DecoderException("Invalid heading");
        return heading;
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
