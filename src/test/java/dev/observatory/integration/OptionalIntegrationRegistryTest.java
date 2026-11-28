package dev.observatory.integration;

import dev.observatory.api.integration.ObservatoryIntegrations.BlockContext;
import dev.observatory.api.integration.ObservatoryIntegrations.BlockDetail;
import dev.observatory.api.integration.ObservatoryIntegrations.BlockReport;
import dev.observatory.api.integration.ObservatoryIntegrations.Capability;
import dev.observatory.api.integration.ObservatoryIntegrations.CapabilityStatus;
import dev.observatory.api.integration.ObservatoryIntegrations.Registration;
import dev.observatory.model.InspectionData.BlockPoint;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OptionalIntegrationRegistryTest {
    @Test
    void requiresEveryModAndOnlyDescribesRecognizedCreateBlocks() {
        Set<String> loaded = new HashSet<>();
        var registry = new OptionalIntegrationRegistry(loaded::contains);
        var calls = new AtomicInteger();
        registry.register(new Capability("observatory_debug:create_blocks", "Create", List.of("create")), block -> {
            calls.incrementAndGet();
            return CreateBlockInspector.inspect(block);
        });

        var shaft = block("create:shaft", Map.of("axis", "x", "waterlogged", "false"));
        assertEquals(List.of("create"), registry.capabilities().getFirst().missingMods());
        assertTrue(registry.inspect(shaft).isEmpty());
        assertEquals(0, calls.get());

        loaded.add("create");
        assertEquals(CapabilityStatus.AVAILABLE, registry.capabilities().getFirst().status());
        assertEquals(List.of(new BlockReport("observatory_debug:create_blocks",
                List.of(new BlockDetail("mechanism", "transmission"), new BlockDetail("axis", "x")))),
                registry.inspect(shaft));
        assertTrue(registry.inspect(block("minecraft:stone", Map.of())).isEmpty());
    }

    @Test
    void aMissingDependencyOrBrokenProviderCannotTakeDownOtherReports() {
        var registry = new OptionalIntegrationRegistry(Set.of("create", "example")::contains);
        registry.register(new Capability("example:missing", "Missing adapter", List.of("create", "sable")), ignored -> {
            throw new AssertionError("An inactive provider must never be called");
        });
        var failedCalls = new AtomicInteger();
        registry.register(new Capability("example:broken", "Broken adapter", List.of("create")), ignored -> {
            failedCalls.incrementAndGet();
            throw new NoClassDefFoundError("optional adapter API");
        });
        registry.register(new Capability("example:healthy", "Healthy adapter", List.of("example")),
                block -> List.of(new BlockDetail("block", block.blockId())));

        var stone = block("minecraft:stone", Map.of());
        for (int i = 0; i < 2; i++) {
            assertEquals(List.of(new BlockReport("example:healthy", List.of(new BlockDetail("block", "minecraft:stone")))),
                    registry.inspect(stone));
        }
        assertEquals(List.of("sable"), registry.capabilities().getFirst().missingMods());
        assertEquals(CapabilityStatus.FAILED, registry.capabilities().get(1).status());
        assertEquals(1, failedCalls.get());
    }

    @Test
    void providerOutputIsBoundedImmutableAndKeepsTheFirstRegistration() {
        var registry = new OptionalIntegrationRegistry(Set.of("example")::contains);
        var capability = new Capability("example:details", "Example", List.of("example"));
        var mutable = new ArrayList<BlockDetail>();
        for (int i = 0; i < 25; i++) mutable.add(new BlockDetail("field_" + i, "value"));
        assertEquals(Registration.REGISTERED, registry.register(capability, ignored -> mutable));
        assertEquals(Registration.DUPLICATE, registry.register(capability, ignored -> List.of()));

        var result = registry.inspect(block("minecraft:stone", Map.of()));
        mutable.clear();
        assertEquals(16, result.getFirst().details().size());
        assertThrows(UnsupportedOperationException.class, () -> result.getFirst().details().clear());
    }

    private static BlockContext block(String id, Map<String, String> properties) {
        return new BlockContext("minecraft:overworld", new BlockPoint(2, 63, 4), id, properties);
    }
}
