package dev.observatory.integration;

import dev.observatory.api.integration.ObservatoryIntegrations.BlockContext;
import dev.observatory.api.integration.ObservatoryIntegrations.BlockDetail;
import dev.observatory.api.integration.ObservatoryIntegrations.BlockInspector;
import dev.observatory.api.integration.ObservatoryIntegrations.BlockReport;
import dev.observatory.api.integration.ObservatoryIntegrations.Capability;
import dev.observatory.api.integration.ObservatoryIntegrations.CapabilityState;
import dev.observatory.api.integration.ObservatoryIntegrations.CapabilityStatus;
import dev.observatory.api.integration.ObservatoryIntegrations.Registration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Registration is thread-safe. Callbacks execute outside the registration lock. */
final class OptionalIntegrationRegistry {
    private static final Logger LOGGER = LoggerFactory.getLogger(OptionalIntegrationRegistry.class);
    private static final int MAX_PROVIDERS = 32;
    private static final int MAX_DETAILS = 16;
    private final Map<String, Entry> entries = new LinkedHashMap<>();
    private final Predicate<String> modLoaded;

    OptionalIntegrationRegistry(Predicate<String> modLoaded) {
        this.modLoaded = modLoaded;
    }

    synchronized Registration register(Capability capability, BlockInspector inspector) {
        if (entries.containsKey(capability.id())) return Registration.DUPLICATE;
        if (entries.size() >= MAX_PROVIDERS) return Registration.LIMIT_REACHED;
        entries.put(capability.id(), new Entry(capability, inspector));
        return Registration.REGISTERED;
    }

    List<CapabilityState> capabilities() {
        return entries().stream().map(this::state).toList();
    }

    private synchronized List<Entry> entries() {
        return List.copyOf(entries.values());
    }

    private CapabilityState state(Entry entry) {
        List<String> missing = entry.capability.requiredMods().stream().filter(modLoaded.negate()).toList();
        CapabilityStatus status = !missing.isEmpty() ? CapabilityStatus.MISSING_MODS
                : entry.failed ? CapabilityStatus.FAILED : CapabilityStatus.AVAILABLE;
        return new CapabilityState(entry.capability, status, missing);
    }

    List<BlockReport> inspect(BlockContext block) {
        var reports = new ArrayList<BlockReport>();
        for (Entry entry : entries()) {
            if (state(entry).status() != CapabilityStatus.AVAILABLE) continue;
            try {
                List<BlockDetail> details = entry.inspector.inspect(block);
                int count = Math.min(MAX_DETAILS, details.size());
                if (count > 0) reports.add(new BlockReport(entry.capability.id(), details.subList(0, count)));
            } catch (RuntimeException | LinkageError error) {
                entry.failed = true;
                LOGGER.warn("Disabling Observatory block inspector {}", entry.capability.id(), error);
            }
        }
        return List.copyOf(reports);
    }

    private static final class Entry {
        private final Capability capability;
        private final BlockInspector inspector;
        private volatile boolean failed;

        private Entry(Capability capability, BlockInspector inspector) {
            this.capability = capability;
            this.inspector = inspector;
        }
    }
}
