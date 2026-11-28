package dev.observatory.api.integration;

import dev.observatory.integration.OptionalIntegrations;
import dev.observatory.model.InspectionData.BlockPoint;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;
import net.minecraft.server.level.ServerPlayer;

/** Optional, read-only observations for mods running in the same game. */
public final class ObservatoryIntegrations {
    private static final Pattern ID = Pattern.compile("[a-z0-9_.-]+:[a-z0-9_./-]+");
    private static final Pattern MOD_ID = Pattern.compile("[a-z][a-z0-9_]{1,63}");

    private ObservatoryIntegrations() {}

    /** Local loader discovery. On a client this describes the client's installation. */
    public static boolean isModLoaded(String modId) {
        return OptionalIntegrations.isModLoaded(Objects.requireNonNull(modId, "modId"));
    }

    /** Registered block inspectors, including the reason an inspector is inactive. */
    public static List<CapabilityState> capabilities() {
        return OptionalIntegrations.capabilities();
    }

    /**
     * Registers a process-wide extension, normally during mod setup. Prefer a callback that
     * resolves optional classes only when invoked, since absent mods suppress invocation.
     * Providers run on the server thread and should return bounded metadata without blocking.
     */
    public static Registration registerBlockInspector(Capability capability, BlockInspector inspector) {
        return OptionalIntegrations.register(Objects.requireNonNull(capability, "capability"),
                Objects.requireNonNull(inspector, "inspector"));
    }

    /** Reads a loaded, in-range stationary block on the authorized viewer's owning server thread. */
    public static BlockInspection inspectBlock(ServerPlayer viewer, BlockPoint position) {
        return OptionalIntegrations.inspectBlock(viewer, Objects.requireNonNull(position, "position"));
    }

    public record Capability(String id, String label, List<String> requiredMods) {
        public Capability {
            if (id == null || id.length() > 128 || !ID.matcher(id).matches()) {
                throw new IllegalArgumentException("Use a namespaced capability ID");
            }
            if (label == null || label.isBlank() || label.length() > 100) {
                throw new IllegalArgumentException("Use a capability label of at most 100 characters");
            }
            requiredMods = List.copyOf(requiredMods);
            if (requiredMods.isEmpty() || requiredMods.size() > 8
                    || requiredMods.stream().anyMatch(mod -> !MOD_ID.matcher(mod).matches())
                    || requiredMods.stream().distinct().count() != requiredMods.size()) {
                throw new IllegalArgumentException("Declare one to eight distinct loader mod IDs");
            }
        }
    }

    public enum CapabilityStatus { AVAILABLE, MISSING_MODS, FAILED }

    public record CapabilityState(Capability capability, CapabilityStatus status, List<String> missingMods) {
        public CapabilityState { missingMods = List.copyOf(missingMods); }
    }

    public enum Registration { REGISTERED, DUPLICATE, LIMIT_REACHED }

    @FunctionalInterface
    public interface BlockInspector {
        /** Return an empty list for blocks this provider does not recognize. */
        List<BlockDetail> inspect(BlockContext block);
    }

    /** Immutable stationary block-state facts. */
    public record BlockContext(String dimension, BlockPoint position, String blockId, Map<String, String> properties) {
        public BlockContext { properties = Map.copyOf(properties); }
    }

    public record BlockDetail(String key, String value) {
        public BlockDetail {
            if (key == null || key.isBlank() || key.length() > 80 || value == null || value.length() > 256) {
                throw new IllegalArgumentException("Use a short detail key and value");
            }
        }
    }

    public record BlockReport(String capabilityId, List<BlockDetail> details) {
        public BlockReport { details = List.copyOf(details); }
    }

    public enum BlockInspectionStatus {
        OK, DENIED, UNAVAILABLE, RATE_LIMITED,
        /** The coordinate belongs to a moving frame or its frame cannot be determined. */
        UNSUPPORTED_COORDINATE_FRAME
    }

    public record BlockInspection(BlockInspectionStatus status, Optional<BlockContext> block, List<BlockReport> reports) {
        public BlockInspection { reports = List.copyOf(reports); }
    }
}
