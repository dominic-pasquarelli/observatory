package dev.observatory.network;

import dev.observatory.Observatory;
import dev.observatory.model.InspectionData.Snapshot;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

public record SnapshotPayload(Snapshot snapshot) implements CustomPacketPayload {
    public static final Type<SnapshotPayload> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(Observatory.MOD_ID, "snapshot_v1"));
    public static final StreamCodec<RegistryFriendlyByteBuf, SnapshotPayload> CODEC = StreamCodec.of(
            (buf, payload) -> SnapshotCodec.write(buf, payload.snapshot),
            buf -> new SnapshotPayload(SnapshotCodec.read(buf)));
    @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
}
