package dev.observatory.network;

import dev.observatory.Observatory;
import dev.observatory.model.InspectionLimits;
import io.netty.handler.codec.DecoderException;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import java.util.UUID;

public record QueryPayload(boolean enabled, int radius, UUID selected, boolean scan) implements CustomPacketPayload {
    public static final Type<QueryPayload> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(Observatory.MOD_ID, "query_v1"));
    public static final StreamCodec<RegistryFriendlyByteBuf, QueryPayload> CODEC = StreamCodec.of(QueryPayload::write, QueryPayload::read);
    private static void write(RegistryFriendlyByteBuf buf, QueryPayload query) {
        buf.writeBoolean(query.enabled);
        buf.writeVarInt(query.radius);
        buf.writeBoolean(query.selected != null);
        if (query.selected != null) buf.writeUUID(query.selected);
        buf.writeBoolean(query.scan);
    }
    private static QueryPayload read(RegistryFriendlyByteBuf buf) {
        boolean enabled = buf.readBoolean();
        int radius = buf.readVarInt();
        if (radius < 8 || radius > InspectionLimits.MAX_RADIUS) throw new DecoderException("Invalid inspection radius");
        UUID selected = buf.readBoolean() ? buf.readUUID() : null;
        return new QueryPayload(enabled, radius, selected, buf.readBoolean());
    }
    @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
}
