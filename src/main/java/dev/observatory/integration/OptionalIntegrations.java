package dev.observatory.integration;

import dev.observatory.ObservatoryConfig;
import dev.observatory.api.integration.ObservatoryIntegrations.BlockContext;
import dev.observatory.api.integration.ObservatoryIntegrations.BlockInspection;
import dev.observatory.api.integration.ObservatoryIntegrations.BlockInspectionStatus;
import dev.observatory.api.integration.ObservatoryIntegrations.BlockInspector;
import dev.observatory.api.integration.ObservatoryIntegrations.Capability;
import dev.observatory.api.integration.ObservatoryIntegrations.CapabilityState;
import dev.observatory.api.integration.ObservatoryIntegrations.Registration;
import dev.observatory.model.InspectionData.BlockPoint;
import dev.observatory.server.SubscriptionService;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.WeakHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.phys.Vec3;
import net.neoforged.fml.ModList;

/** Loader and server boundary for optional inspectors. */
public final class OptionalIntegrations {
    private static final OptionalIntegrationRegistry REGISTRY = registry();
    private static final Map<ServerPlayer, Integer> VIEWER_READS = new WeakHashMap<>();
    private static final Map<MinecraftServer, Integer> SERVER_READS = new WeakHashMap<>();
    private static final int VIEWER_INTERVAL = 10;

    private OptionalIntegrations() {}

    private static OptionalIntegrationRegistry registry() {
        var registry = new OptionalIntegrationRegistry(OptionalIntegrations::isModLoaded);
        registry.register(new Capability("observatory_debug:create_blocks", "Create stationary blocks", List.of("create")),
                CreateBlockInspector::inspect);
        return registry;
    }

    public static boolean isModLoaded(String modId) {
        ModList modList = ModList.get();
        return modList != null && modList.isLoaded(modId);
    }

    public static Registration register(Capability capability, BlockInspector inspector) {
        return REGISTRY.register(capability, inspector);
    }

    public static List<CapabilityState> capabilities() {
        return REGISTRY.capabilities();
    }

    public static BlockInspection inspectBlock(ServerPlayer viewer, BlockPoint point) {
        if (!SubscriptionService.canInspect(viewer)) return rejected(BlockInspectionStatus.DENIED);
        var level = viewer.serverLevel();
        var pos = new BlockPos(point.x(), point.y(), point.z());
        if (isModLoaded("sable") && !SableStationaryGuard.supports(level, pos)) {
            return rejected(BlockInspectionStatus.UNSUPPORTED_COORDINATE_FRAME);
        }
        int radius = ObservatoryConfig.maxRadius.get();
        if (viewer.distanceToSqr(Vec3.atCenterOf(pos)) > (double) radius * radius
                || level.isOutsideBuildHeight(pos) || !level.getWorldBorder().isWithinBounds(pos)) {
            return rejected(BlockInspectionStatus.UNAVAILABLE);
        }
        var chunk = level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4);
        if (chunk == null) return rejected(BlockInspectionStatus.UNAVAILABLE);
        if (!reserveRead(viewer)) return rejected(BlockInspectionStatus.RATE_LIMITED);

        var state = chunk.getBlockState(pos);
        var properties = new HashMap<String, String>();
        state.getValues().forEach((property, value) -> properties.put(property.getName(), propertyName(property, value)));
        var block = new BlockContext(level.dimension().location().toString(), point,
                BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString(), properties);
        return new BlockInspection(BlockInspectionStatus.OK, Optional.of(block), REGISTRY.inspect(block));
    }

    private static <T extends Comparable<T>> String propertyName(Property<T> property, Comparable<?> value) {
        return property.getName(property.getValueClass().cast(value));
    }

    private static BlockInspection rejected(BlockInspectionStatus status) {
        return new BlockInspection(status, Optional.empty(), List.of());
    }

    private static synchronized boolean reserveRead(ServerPlayer viewer) {
        MinecraftServer server = viewer.serverLevel().getServer();
        int tick = server.getTickCount();
        Integer serverRead = SERVER_READS.get(server);
        Integer viewerRead = VIEWER_READS.get(viewer);
        if (serverRead != null && serverRead == tick
                || viewerRead != null && Integer.compareUnsigned(tick - viewerRead, VIEWER_INTERVAL) < 0) {
            return false;
        }
        SERVER_READS.put(server, tick);
        VIEWER_READS.put(viewer, tick);
        return true;
    }
}
