package dev.observatory.network;

import dev.observatory.model.InspectionData.Snapshot;
import dev.observatory.model.InspectionLimits;
import dev.observatory.server.SubscriptionService;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;

/** The common network boundary contains no client-only class references. */
public final class ObservatoryNetwork {
    private static Consumer<Snapshot> receiver = ignored -> {};
    private static Consumer<NavigationSnapshotPayload> navigationReceiver = ignored -> {};
    private static BooleanSupplier available = () -> false;
    private static Consumer<QueryPayload> transport = ignored -> {};
    private static final SnapshotAssembler ASSEMBLER = new SnapshotAssembler();
    private static volatile int effectiveRadius;
    private ObservatoryNetwork() {}
    public static void register(RegisterPayloadHandlersEvent event) {
        var registrar = event.registrar(Integer.toString(InspectionLimits.PROTOCOL)).optional();
        registrar.playToServer(QueryPayload.TYPE, QueryPayload.CODEC, (payload, context) -> {
            if (context.player() instanceof ServerPlayer player) {
                SubscriptionService.handle(player, payload.enabled(), payload.radius(), payload.selected(), payload.scan(),
                        payload.world(), payload.enclosure(), payload.apiary(), payload.village(), payload.wander(), payload.teleport(),
                        payload.resync());
            }
        });
        registrar.playToClient(SnapshotPayload.TYPE, SnapshotPayload.CODEC, (payload, context) -> {
            if (payload.effectiveRadius() > 0) effectiveRadius = payload.effectiveRadius();
            receiver.accept(ASSEMBLER.assemble(payload));
        });
        registrar.playToServer(NavigationQueryPayload.TYPE, NavigationQueryPayload.CODEC, NavigationRequests::handle);
        registrar.playToClient(NavigationSnapshotPayload.TYPE, NavigationSnapshotPayload.CODEC,
                (payload, context) -> navigationReceiver.accept(payload));
    }
    public static void setSnapshotReceiver(Consumer<Snapshot> callback) { receiver = callback; }
    public static void setNavigationReceiver(Consumer<NavigationSnapshotPayload> callback) { navigationReceiver = callback; }
    public static void configureClientTransport(BooleanSupplier canSend, Consumer<QueryPayload> send) {
        available = canSend;
        transport = send;
    }
    public static boolean canQuery() { return available.getAsBoolean(); }
    public static void sendQuery(QueryPayload payload) {
        if (!canQuery()) return;
        transport.accept(ASSEMBLER.takeResync() ? payload.withResync() : payload);
    }
    /** The inspection radius the server last applied after its own limit, or 0 before the first observation. */
    public static int effectiveRadius() { return effectiveRadius; }
}
