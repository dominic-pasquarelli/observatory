package dev.observatory.api;

import dev.observatory.model.InspectionData.BlockPoint;
import dev.observatory.model.InspectionData.WorldLayer;
import java.util.Objects;
import java.util.UUID;

/** An explicit read-only scan request in a connected viewer's current dimension. */
public sealed interface ScanRequest permits ScanRequest.Terrain, ScanRequest.World, ScanRequest.Enclosure {
    /** Requested viewer radius in blocks. The server applies its inspection limits. */
    int radius();

    /** Ground traversal around a nearby mob. Open gates are considered hypothetically. */
    record Terrain(UUID mob, int radius, boolean openGates) implements ScanRequest {
        public Terrain { Objects.requireNonNull(mob, "mob"); }
    }

    /** A World layer. The selected mob is required for iron golem spawn checks. */
    record World(WorldLayer layer, int radius, int yOffset, UUID selectedMob) implements ScanRequest {
        public World { Objects.requireNonNull(layer, "layer"); }
    }

    /** A nearby fence, gate, or wall. AUTO leaves the side unspecified. */
    record Enclosure(BlockPoint anchor, int radius, Face face) implements ScanRequest {
        public Enclosure {
            Objects.requireNonNull(anchor, "anchor");
            Objects.requireNonNull(face, "face");
        }
    }

    enum Face { AUTO, NORTH, SOUTH, EAST, WEST, UP, DOWN }
}
