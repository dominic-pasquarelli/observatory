package dev.observatory.network;

import dev.observatory.Observatory;
import dev.observatory.api.ApproachNavigation;
import io.netty.handler.codec.DecoderException;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/** An empty approach requests just the chart index and current dimension's pins. */
public record NavigationQueryPayload(int requestId, String approachId) implements CustomPacketPayload {
    public static final Type<NavigationQueryPayload> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(
            Observatory.MOD_ID, "navigation_query_v2"));
    public static final StreamCodec<RegistryFriendlyByteBuf, NavigationQueryPayload> CODEC = StreamCodec.of(
            (buffer, query) -> {
                buffer.writeVarInt(query.requestId());
                buffer.writeUtf(query.approachId(), 64);
            }, buffer -> {
                int requestId = buffer.readVarInt();
                String id = buffer.readUtf(64);
                if (requestId < 0) throw new DecoderException("Invalid chart request ID");
                if (!id.isEmpty()) {
                    try {
                        ApproachNavigation.requireId(id);
                    } catch (IllegalArgumentException failure) {
                        throw new DecoderException("Invalid approach ID", failure);
                    }
                }
                return new NavigationQueryPayload(requestId, id);
            });

    @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
}
