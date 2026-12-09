import dev.observatory.api.AirshipTelemetry;
import dev.observatory.api.ApproachNavigation;
import dev.observatory.api.MapMarkers;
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
import dev.observatory.palette.BlockSwatch;
import dev.observatory.palette.ColorChoice;
import dev.observatory.palette.ColorMath;
import dev.observatory.palette.Gradients;
import dev.observatory.palette.SwatchFilter;
import dev.observatory.palette.SwatchIndex;
import dev.observatory.palette.Variation;
import dev.observatory.palette.WallPattern;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/** A dashboard's summaries and fixtures that run on Java 21 alone. */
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
        checkNavigation(snapshot.dimension());
        checkPalette();
    }

    /** Matches colors against a saved catalog of block colors without a running game. */
    private static void checkPalette() {
        var traits = Set.of(BlockSwatch.Trait.ITEM, BlockSwatch.Trait.FULL_BLOCK);
        var catalog = new SwatchIndex(List.of(swatch("minecraft:white_concrete", 0xCFD5D6, traits),
                swatch("minecraft:oak_planks", 0xA2834F, traits), swatch("minecraft:black_concrete", 0x080A0F, traits)));
        int target = ColorMath.parseHex("#a58651").orElseThrow();
        String nearest = catalog.nearest(target, SwatchFilter.DEFAULT, 1, Set.of()).getFirst().swatch().block();
        var ramp = Gradients.match(catalog, List.of(0x000000, 0xFFFFFF), 3, SwatchFilter.DEFAULT, true);
        String steps = String.join(" ", ramp.steps().stream().map(match -> match.swatch().block()).toList());
        // A texture mix around white concrete, laid out as a 4 by 3 wall with exact shares.
        var mix = Variation.suggest(catalog, ColorChoice.hex(0xCFD5D6), 2,
                new Variation.Rules(Variation.Spread.BOLD, Variation.Material.ANY, Variation.Look.ANY), SwatchFilter.DEFAULT, Set.of());
        int[] wall = WallPattern.layout(List.of(2, 1), 4, 3, WallPattern.Style.PATCHES, 1);
        long base = java.util.Arrays.stream(wall).filter(cell -> cell == 0).count();
        String summary = "Palette · " + nearest + " · " + steps + " · mix " + mix.members().size() + " · wall " + base + "/" + wall.length;
        if (!summary.equals("Palette · minecraft:oak_planks · minecraft:black_concrete minecraft:oak_planks "
                + "minecraft:white_concrete · mix 1 · wall 8/12")) {
            throw new AssertionError("Unexpected SDK palette consumer result " + summary);
        }
        System.out.println(summary);
    }

    private static BlockSwatch swatch(String block, int rgb, Set<BlockSwatch.Trait> traits) {
        var face = new BlockSwatch.FaceColor(rgb, 0);
        return new BlockSwatch(block, face, face, face, traits);
    }

    private static void checkNavigation(String dimension) {
        var dock = new MapMarkers.Marker("east-dock", MapMarkers.MANUAL_SOURCE, "East Dock", "dock", dimension,
                12, 67, -4, null, null, null, null, null);
        var markers = new MapMarkers.Snapshot(MapMarkers.SCHEMA_VERSION, dimension, List.of(dock));
        var entry = new ApproachNavigation.Gate("Entry", 0, 75, -4, 90, 4, 4, 30, 10.0);
        var finalGate = new ApproachNavigation.Gate("Dock", dock.x(), dock.y(), dock.z(), 90, 1, 1, 10, 2.0);
        var route = new ApproachNavigation.Route("east-dock", "East Dock", dimension, 1, List.of(entry, finalGate));
        UUID airship = new UUID(0, 2);
        var state = new AirshipTelemetry.State(airship, dimension, "Surveyor", finalGate.position(), null, -90.0,
                new AirshipTelemetry.Vector(1, 0, 0), null);
        var telemetry = new AirshipTelemetry.Snapshot(AirshipTelemetry.SCHEMA_VERSION, 1_000, 20,
                AirshipTelemetry.INTERVAL_TICKS, "available", false, List.of(state));
        var guidance = ApproachNavigation.guide(route, 1, airship, telemetry, 0, 1_000);
        if (markers.markers().size() != 1 || !guidance.withinGate() || guidance.noseHeadingDegrees() != 90) {
            throw new AssertionError("Unexpected SDK navigation consumer result " + guidance);
        }
        System.out.println("East Dock · 1 waypoint · Dock gate within tolerances");
    }
}
