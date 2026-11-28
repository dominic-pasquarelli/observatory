package dev.observatory.network;

import dev.observatory.Observatory;
import dev.observatory.model.InspectionData.ScanMode;
import dev.observatory.model.InspectionLimits;
import io.netty.handler.codec.DecoderException;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import java.util.UUID;

public record QueryPayload(boolean enabled, int radius, UUID selected, ScanMode scan) implements CustomPacketPayload {
    public static final Type<QueryPayload> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(Observatory.MOD_ID, "query_v2"));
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
        return new QueryPayload(enabled, radius, selected, scan);
    }
    @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
}
