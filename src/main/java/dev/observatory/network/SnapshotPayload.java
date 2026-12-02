package dev.observatory.network;

import dev.observatory.Observatory;
import dev.observatory.model.InspectionData.Snapshot;
import dev.observatory.model.InspectionLimits;
import io.netty.handler.codec.DecoderException;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/**
 * One observation for a viewer. {@code effectiveRadius} is the radius the server applied
 * after its own limit, or 0 when the message carries no observation.
 */
public record SnapshotPayload(Snapshot snapshot, OverlayReuse reuse, int effectiveRadius) implements CustomPacketPayload {
    public static final Type<SnapshotPayload> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(Observatory.MOD_ID, "snapshot_v8"));
    public static final StreamCodec<RegistryFriendlyByteBuf, SnapshotPayload> CODEC = StreamCodec.of(
            (buf, payload) -> {
                buf.writeVarInt(payload.effectiveRadius);
                SnapshotCodec.write(buf, payload.snapshot, payload.reuse);
            },
            buf -> {
                int radius = buf.readVarInt();
                if (radius < 0 || radius > InspectionLimits.MAX_RADIUS) throw new DecoderException("Invalid effective radius");
                var decoded = SnapshotCodec.readWire(buf);
                return new SnapshotPayload(decoded.snapshot(), decoded.reuse(), radius);
            });

    /** A complete snapshot that references nothing the receiver holds. */
    public SnapshotPayload(Snapshot snapshot) { this(snapshot, OverlayReuse.NONE, 0); }

    @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
}
