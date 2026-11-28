import dev.observatory.api.Observation;
import dev.observatory.api.ClientDisplay;
import dev.observatory.api.ClientSession;
import dev.observatory.api.ScanJob;
import dev.observatory.api.ScanRequest;
import dev.observatory.api.ScanResult;
import dev.observatory.model.InspectionData.Point;
import dev.observatory.model.InspectionData.PoiView;
import dev.observatory.model.InspectionData.Snapshot;
import dev.observatory.model.InspectionData.WorldLayer;
import dev.observatory.model.InspectionData.WorldOverlay;
import dev.observatory.model.InspectionData.WorldTile;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/** A dashboard's summary function and a fixture that runs on Java 21 alone. */
public final class ObservationConsumer {
    private ObservationConsumer() {}

    public static String summarize(Observation observation) {
        Snapshot snapshot = observation.snapshot();
        WorldOverlay world = snapshot.world();
        int worldCells = world == null ? 0 : world.tiles().size();
        return "%s · %s · Mobs %d · POIs %d · World cells %d".formatted(observation.source(),
                snapshot.dimension(), snapshot.mobs().size(), snapshot.pois().size(), worldCells);
    }

    public static String summarize(ScanJob job) {
        String detail = switch (job.result().orElse(null)) {
            case ScanResult.World result -> "World cells " + result.sample().tiles().size();
            case ScanResult.Terrain result -> "Terrain tiles " + result.sample().tiles().size();
            case ScanResult.Enclosure result -> "Enclosure cells " + result.sample().cells().size();
            case null -> "Work slices " + job.workSlices();
        };
        return "%s · %s · %s".formatted(job.status(), job.dimension(), detail);
    }

    public static void main(String[] args) {
        var display = new ClientDisplay(Set.of(ClientDisplay.Overlay.PATHS), ClientDisplay.Scope.SELECTED_AND_PINNED,
                32, 0.6F, ClientDisplay.RouteDisplay.TRAIL);
        var session = new ClientSession(ClientSession.Mode.CLIENT_VIEW, true, false, false, null, Set.of(),
                WorldLayer.NONE, 0, false, false, false, null, false, Set.of(), null);
        if (!display.overlays().contains(ClientDisplay.Overlay.PATHS) || session.serverToolsAvailable()) {
            throw new AssertionError("Unexpected client control data");
        }
        var world = new WorldOverlay(WorldLayer.BLOCK_LIGHT, new Point(12, 67, -4), 8,
                List.of(new WorldTile(12, 67, -4, 6)), true, "");
        var snapshot = new Snapshot(431, 7000, "minecraft:overworld", "ok", "",
                List.of(), List.of(new PoiView("minecraft:home", 13, 67, -4, 1)), null, world);
        var observation = new Observation(Observation.Source.AUTHORITATIVE, null, 8, snapshot);
        String summary = summarize(observation);
        if (!summary.equals("AUTHORITATIVE · minecraft:overworld · Mobs 0 · POIs 1 · World cells 1")) {
            throw new AssertionError("Unexpected SDK consumer result " + summary);
        }
        System.out.println(summary);

        var request = new ScanRequest.World(WorldLayer.BLOCK_LIGHT, 8, 0, null);
        var job = new ScanJob(new UUID(0, 1), request, snapshot.dimension(), ScanJob.Status.COMPLETED,
                431, 433, 2, Optional.of(new ScanResult.World(world)), "");
        String scanSummary = summarize(job);
        if (!scanSummary.equals("COMPLETED · minecraft:overworld · World cells 1")) {
            throw new AssertionError("Unexpected SDK scan consumer result " + scanSummary);
        }
        System.out.println(scanSummary);
    }
}
