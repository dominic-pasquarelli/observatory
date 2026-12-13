package dev.observatory.network;

import dev.observatory.Observatory;
import dev.observatory.model.ApiaryData;
import dev.observatory.model.InspectionData.EnclosureRequest;
import dev.observatory.model.InspectionData.ScanMode;
import dev.observatory.model.InspectionData.WorldLayer;
import dev.observatory.model.InspectionData.WorldRequest;
import dev.observatory.model.InspectionData.WorldTarget;
import dev.observatory.model.InspectionLimits;
import dev.observatory.model.VillageData;
import dev.observatory.model.TeleportData;
import dev.observatory.model.WanderData;
import io.netty.handler.codec.DecoderException;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import java.util.UUID;

/**
 * A viewer's current request. {@code resync} asks the server to resend every overlay in full.
 * {@code world} may name one spawner block for the spawner layer; the server checks that block.
 * {@code apiary} picks a hive for the bee check, clears it, or is null to leave it as it is;
 * {@code village} does the same for the village check, {@code wander} for the wander check and
 * {@code teleport} for the enderman teleport check.
 */
public record QueryPayload(boolean enabled, int radius, UUID selected, ScanMode scan, WorldRequest world,
        EnclosureRequest enclosure, ApiaryData.Request apiary, VillageData.Request village, WanderData.Request wander,
        TeleportData.Request teleport, boolean resync) implements CustomPacketPayload {
    public static final Type<QueryPayload> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(Observatory.MOD_ID, "query_v8"));

    public QueryPayload(boolean enabled, int radius, UUID selected, ScanMode scan, WorldRequest world,
            EnclosureRequest enclosure) {
        this(enabled, radius, selected, scan, world, enclosure, null, null, null, null, false);
    }

    public QueryPayload(boolean enabled, int radius, UUID selected, ScanMode scan, WorldRequest world,
            EnclosureRequest enclosure, ApiaryData.Request apiary) {
        this(enabled, radius, selected, scan, world, enclosure, apiary, null, null, null, false);
    }

    public QueryPayload(boolean enabled, int radius, UUID selected, ScanMode scan, WorldRequest world,
            EnclosureRequest enclosure, ApiaryData.Request apiary, VillageData.Request village) {
        this(enabled, radius, selected, scan, world, enclosure, apiary, village, null, null, false);
    }

    public QueryPayload(boolean enabled, int radius, UUID selected, ScanMode scan, WorldRequest world,
            EnclosureRequest enclosure, ApiaryData.Request apiary, VillageData.Request village, WanderData.Request wander) {
        this(enabled, radius, selected, scan, world, enclosure, apiary, village, wander, null, false);
    }

    public QueryPayload(boolean enabled, int radius, UUID selected, ScanMode scan, WorldRequest world,
            EnclosureRequest enclosure, ApiaryData.Request apiary, VillageData.Request village, WanderData.Request wander,
            TeleportData.Request teleport) {
        this(enabled, radius, selected, scan, world, enclosure, apiary, village, wander, teleport, false);
    }

    public QueryPayload(boolean enabled, int radius, UUID selected, ScanMode scan, WorldRequest world,
            EnclosureRequest enclosure, ApiaryData.Request apiary, VillageData.Request village, WanderData.Request wander,
            boolean resync) {
        this(enabled, radius, selected, scan, world, enclosure, apiary, village, wander, null, resync);
    }

    QueryPayload withResync() {
        return new QueryPayload(enabled, radius, selected, scan, world, enclosure, apiary, village, wander, teleport, true);
    }

    public static final StreamCodec<RegistryFriendlyByteBuf, QueryPayload> CODEC = StreamCodec.of(QueryPayload::write, QueryPayload::read);
    private static void write(RegistryFriendlyByteBuf buf, QueryPayload query) {
        buf.writeBoolean(query.enabled);
        buf.writeVarInt(query.radius);
        buf.writeBoolean(query.selected != null);
        if (query.selected != null) buf.writeUUID(query.selected);
        buf.writeByte(switch (query.scan) {
            case NONE -> 0;
            case CURRENT -> 1;
            case OPEN_GATES -> 2;
        });
        buf.writeBoolean(query.world != null);
        if (query.world != null) {
            SnapshotCodec.writeLayer(buf, query.world.layer());
            buf.writeVarInt(query.world.yOffset());
            buf.writeVarInt(query.world.requestId());
            var target = query.world.target();
            buf.writeBoolean(target != null);
            if (target != null) {
                SnapshotCodec.text(buf, target.dimension());
                buf.writeInt(target.x());
                buf.writeInt(target.y());
                buf.writeInt(target.z());
            }
        }
        buf.writeBoolean(query.enclosure != null);
        if (query.enclosure != null) {
            buf.writeVarInt(query.enclosure.requestId());
            buf.writeBoolean(query.enclosure.clear());
            if (!query.enclosure.clear()) {
                buf.writeInt(query.enclosure.x());
                buf.writeInt(query.enclosure.y());
                buf.writeInt(query.enclosure.z());
                buf.writeByte(query.enclosure.face());
            }
        }
        buf.writeBoolean(query.apiary != null);
        if (query.apiary != null) ApiaryCodec.writeRequest(buf, query.apiary);
        buf.writeBoolean(query.village != null);
        if (query.village != null) VillageCodec.writeRequest(buf, query.village);
        buf.writeBoolean(query.wander != null);
        if (query.wander != null) WanderCodec.writeRequest(buf, query.wander);
        buf.writeBoolean(query.teleport != null);
        if (query.teleport != null) TeleportCodec.writeRequest(buf, query.teleport);
        buf.writeBoolean(query.resync);
    }
    private static QueryPayload read(RegistryFriendlyByteBuf buf) {
        boolean enabled = buf.readBoolean();
        int radius = buf.readVarInt();
        if (radius < 8 || radius > InspectionLimits.MAX_RADIUS) throw new DecoderException("Invalid inspection radius");
        UUID selected = buf.readBoolean() ? buf.readUUID() : null;
        ScanMode scan = switch (buf.readUnsignedByte()) {
            case 0 -> ScanMode.NONE;
            case 1 -> ScanMode.CURRENT;
            case 2 -> ScanMode.OPEN_GATES;
            default -> throw new DecoderException("Invalid terrain scan mode");
        };
        WorldRequest world = null;
        if (buf.readBoolean()) {
            var layer = SnapshotCodec.readLayer(buf);
            int offset = buf.readVarInt();
            if (offset < -InspectionLimits.MAX_WORLD_OFFSET || offset > InspectionLimits.MAX_WORLD_OFFSET) {
                throw new DecoderException("Invalid world scan height offset");
            }
            int requestId = SnapshotCodec.readRequestId(buf);
            WorldTarget target = null;
            if (buf.readBoolean()) {
                // Only the spawner check takes a block; the server decides whether it may be read.
                if (layer != WorldLayer.SPAWNER) throw new DecoderException("Unexpected world scan target");
                target = new WorldTarget(SnapshotCodec.text(buf), buf.readInt(), buf.readInt(), buf.readInt());
            }
            world = new WorldRequest(layer, offset, requestId, target);
        }
        EnclosureRequest enclosure = null;
        if (buf.readBoolean()) {
            int requestId = SnapshotCodec.readRequestId(buf);
            if (buf.readBoolean()) {
                enclosure = new EnclosureRequest(0, 0, 0, -1, requestId, true);
            } else {
                int x = buf.readInt(), y = buf.readInt(), z = buf.readInt(), face = buf.readByte();
                if (face < -1 || face > 5) throw new DecoderException("Invalid enclosure face");
                enclosure = new EnclosureRequest(x, y, z, face, requestId, false);
            }
        }
        ApiaryData.Request apiary = buf.readBoolean() ? ApiaryCodec.readRequest(buf) : null;
        VillageData.Request village = buf.readBoolean() ? VillageCodec.readRequest(buf) : null;
        WanderData.Request wander = buf.readBoolean() ? WanderCodec.readRequest(buf) : null;
        TeleportData.Request teleport = buf.readBoolean() ? TeleportCodec.readRequest(buf) : null;
        return new QueryPayload(enabled, radius, selected, scan, world, enclosure, apiary, village, wander, teleport,
                buf.readBoolean());
    }
    @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
}
