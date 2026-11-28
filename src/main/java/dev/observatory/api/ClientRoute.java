package dev.observatory.api;

import dev.observatory.model.InspectionData.Point;
import java.util.List;
import java.util.UUID;

/** The immutable client capture and its visit heatmap up through the playback index. */
public record ClientRoute(UUID target, String name, String dimension, Status status, int elapsedTicks, int gaps,
        int playbackIndex, List<Sample> samples, Heatmap heatmap) {
    public ClientRoute {
        samples = List.copyOf(samples);
    }

    public enum Status { EMPTY, RECORDING, STOPPED, LIMIT_REACHED }

    /** Relative game tick. A disconnected sample starts a new observed segment. */
    public record Sample(int tick, Point position, String activity, boolean connectedToPrevious) {}

    public record Cell(int x, int y, int z, int samples, double highestY) {}

    public record Heatmap(List<Cell> cells, int sampleCount, int peakSamples) {
        public Heatmap {
            cells = List.copyOf(cells);
        }
    }
}
