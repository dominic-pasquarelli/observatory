package dev.observatory.api;

import dev.observatory.model.InspectionData.AreaScan;
import dev.observatory.model.InspectionData.EnclosureView;
import dev.observatory.model.InspectionData.WorldOverlay;
import java.util.Objects;

/** A completed scanner's immutable sample, including its normal data-quality flags. */
public sealed interface ScanResult permits ScanResult.Terrain, ScanResult.World, ScanResult.Enclosure {
    record Terrain(AreaScan sample) implements ScanResult {
        public Terrain { Objects.requireNonNull(sample, "sample"); }
    }

    record World(WorldOverlay sample) implements ScanResult {
        public World { Objects.requireNonNull(sample, "sample"); }
    }

    record Enclosure(EnclosureView sample) implements ScanResult {
        public Enclosure { Objects.requireNonNull(sample, "sample"); }
    }
}
