---
title: Observatory integration API
status: living
updated: 2026-12-13
---

# Observatory integration API

Observatory provides a Java SDK for NeoForge mods and versioned JSON snapshots for desktop and web tools. Client inspection and panel controls are available to mods, alongside viewer-scoped observations, scan jobs and an extension point for optional diagnostics. Use the [airship telemetry API](AIRSHIP_TELEMETRY.md) for world-space pose, motion and recent observed trajectories.

## Use the Java SDK

Download the **observatory-java-sdk** artifact from a successful [Build Observatory](https://github.com/dominic-pasquarelli/observatory/actions/workflows/build.yml) run or build it with `./gradlew apiJar apiSourcesJar`. The binary and sources are in `build/sdk/`.

Use `observatory-api-0.1.0-alpha.12.jar` as a compile-only dependency in your NeoForge project. At runtime install the Observatory mod JAR. Declare the mod ID `observatory_debug` in your mod metadata when the dependency is required. For an optional integration, check that the mod is loaded before loading classes that call the adapters. The [Java examples](../examples/java/README.md) include a runnable platform-neutral DTO consumer and a separate NeoForge mod. [NeoForge dependency setup](https://docs.neoforged.net/toolchain/docs/dependencies/)

```groovy
dependencies {
    compileOnly files('libs/observatory-api-0.1.0-alpha.12.jar')
}
```

| Entry point | Purpose |
| --- | --- |
| `ObservatoryClient.latest()` | Fresh observation in the active client session, including client-tracked data if the server channel is unavailable. Call from the client thread. |
| `ObservatoryClient` and `ObservatoryPanel` | Control the local inspector, overlays, routes, World and enclosure views, and exports. See [client controls](CLIENT_API.md). |
| `ObservatoryServer.latest(viewer)` | The authorized viewer's recent subscription snapshot, including any available terrain, World and enclosure scans. Call from the viewer's server thread. |
| `ObservatoryServer.inspectNearby(viewer, radius, selectedMob)` | Fresh nearby mobs and points of interest for a connected player. Call from the server thread. The optional UUID requests selected-mob detail. |
| `ObservatoryIntegrations` | Discover capabilities and register optional read-only block diagnostics. See [optional integrations](COMPATIBILITY.md#optional-integrations). |
| `ObservatoryNavigation.forServer(server)` | Saved waypoints, approaches, landing zones, obstructions, airfields, SIDs and STARs, with guidance, obstruction hazards and reference geometry. See [navigation](#read-navigation-charts). |
| `ObservatoryShipControl.forServer(server)` | The ship control relay: publish a controller manifest, fetch and acknowledge commands, or send them. See [ship control](#relay-ship-control-commands). |
| `ObservatorySurveys.forServer(server)` | Area surveys: fly a craft over a rectangle, through its controller, until the map has its terrain. See [area surveys](SHIP_CONTROL.md#area-surveys). |

Use `latest` to read a panel-driven inspection. It returns an empty `Optional` when fresh authorized data is unavailable, such as after a disconnect, permission revocation, or dimension change. The scan job API below has its own result handles and works with the panel closed.

`inspectNearby` can run while the player's Observatory panel is closed, including for an authorized viewer on a server with the mod. Server inspection permissions, radius and mob limits apply. Its `InspectResult` status is `OK` with an observation, `DENIED`, `UNAVAILABLE` or `RATE_LIMITED`. Request on demand or at a bounded rate. A subsequent call can retry after the normal inspection refresh interval.

```java
import dev.observatory.api.ObservatoryServer;

var result = ObservatoryServer.inspectNearby(player, 24, null);
result.observation().ifPresent(observation ->
        observation.snapshot().mobs().forEach(mob -> {
            if (mob.attackTarget() != null) {
                System.out.println(mob.name() + " targets " + mob.attackTarget().name());
            }
        }));
```

Once acquired, `Observation` and the records it holds may be passed to a worker thread. The SDK exposes `dev.observatory.api` and its integration package, the `InspectionData` records, the `HorseBreeding` and `HorsePairing` result types, and the `dev.observatory.palette` color tools. The game-facing methods require the matching NeoForge environment. The observation records and the palette color tools can be used in plain Java 21. [Block colors](CLIENT_API.md#find-blocks-by-color)

## Read navigation charts

`ObservatoryNavigation` reads and edits the active save's [navigation data](NAVIGATION.md). Its writes take an expected revision, as the HTTP API does. Zero creates a record. A stale revision, a missing or protected reference, or a full save throws `IllegalStateException`. `ApproachNavigation` and `ProcedureNavigation` hold the records and the calculations, so a tool can evaluate a route without a server.

- `putApproach` accepts an optional `landingZoneId` and `airfieldId`. A `Gate` takes an optional `Leg`, such as `Leg.arc(Leg.RIGHT, centerX, centerZ)`, and an optional `fixId`.
- `putAirfield` and `putProcedure` take an `AirfieldDefinition` or a `ProcedureDefinition`. `procedureGeometry(id, spacing)` returns a SID or STAR route, and `fixes(dimension)` lists saved waypoints with the routes that use them. See [airfields, SIDs and STARs](NAVIGATION.md#sids-and-stars).
- `putZone` and `putObstruction` take a `LandingZoneDefinition` or an `ObstructionDefinition` with a `Cylinder` or `Box` shape.
- `guide` accepts a lookahead in seconds and reports the landing zone and obstruction conflicts.
- `hazards(airshipId, lookaheadSeconds, localOffset)` predicts conflicts without an approach.
- `geometry(id, spacing)` returns the leg parameters and densified path. `ApproachNavigation.geometry(route, spacing)` does the same for an unsaved route.

```java
import dev.observatory.api.ObservatoryNavigation;

ObservatoryNavigation.forServer(server).ifPresent(navigation -> {
    var hazards = navigation.hazards(shipId, 20, null);
    if (hazards.status().equals("ready")) {
        hazards.conflicts().forEach(conflict ->
                System.out.println(conflict.name() + " in " + conflict.secondsToEntry() + " s"));
    }
});
```

Without a `ready` status, `conflicts()` is null rather than empty. The methods read published telemetry and saved data, so any thread can call them. Writes perform disk I/O.

## Relay ship control commands

`ObservatoryShipControl` gives server-side mods the [ship control relay](SHIP_CONTROL.md). A mod can act as a controller for a craft, with `publish`, `fetch`, `acknowledge` and `release`, or queue a command with `send`. `ShipControls` holds the manifest, control, command and acknowledgement records and their limits. Java callers are trusted, so they name their own controller ID and need no management key. The relay keeps its state in memory, and any thread can call it. Observatory still changes no blocks, entities or flight: the controller carries out each command. [Java example](SHIP_CONTROL.md#use-the-java-sdk)

## Start and manage scan jobs

Call these methods on the connected viewer's server thread. Keep the returned job UUID and use the same viewer to poll or cancel it. The server applies that viewer's inspection permissions, dimension, radius limits, and World layer restrictions. Jobs share the inspection work budget and have their own state alongside scans started in the panel.

| Entry point | Result |
| --- | --- |
| `ObservatoryServer.startScan(viewer, request)` | A `StartResult` with a `StartStatus` and an ID when queued. |
| `ObservatoryServer.scanStatus(viewer, id)` | An `Optional<ScanJob>` for a visible active or recently finished job. |
| `ObservatoryServer.cancelScan(viewer, id)` | `true` when an authorized cancellation stops a queued or running job. |

| Request | What it samples | Result |
| --- | --- | --- |
| `ScanRequest.Terrain(mob, radius, openGates)` | Estimated ground reachability from a loaded nearby mob. Set `openGates` to compare access with fence gates open. | `ScanResult.Terrain` with an `AreaScan` |
| `ScanRequest.World(layer, radius, yOffset, selectedMob)` | A [World layer](ONBOARDING.md#world-overlay-controls) anchored when the server begins the scan. Supply a Y offset from −64 to +64 blocks. Iron golem sampling uses a nearby villager UUID. Supply `null` for layers that use the viewer's location. | `ScanResult.World` with a `WorldOverlay` |
| `ScanRequest.Enclosure(anchor, radius, face)` | The enclosure adjoining a nearby fence, wall, or closed fence gate. Use a `BlockPoint` for the anchor. `ScanRequest.Face.AUTO` lets the scanner choose a side. A horizontal face can select the intended side of a shared boundary. | `ScanResult.Enclosure` with an `EnclosureView` |

`StartStatus.QUEUED` supplies a job ID. `DENIED` means the viewer lacks inspection or layer permission. `UNAVAILABLE` means the viewer is disconnected or otherwise unavailable. `INVALID_REQUEST` covers invalid World parameters, including `WorldLayer.NONE`, an out-of-range Y offset, or a missing villager selection for the golem layer. `RATE_LIMITED` means the viewer recently started a job. `BUSY` means the viewer or server has reached its active job limit. The server checks live targets as the job runs. A target that becomes unusable can end the job as `FAILED`. Poll the accepted job for progress.

An `EnclosureView` from protocol 11 adds two lists. `edges` labels each boundary face with a `BarrierKind`: `WALL` and `GATE` stop movement outright (`physical()`), while `DROP`, `RAIL`, `HAZARD` and `AVOIDED` only stop path choice. `checks` holds one `EnclosureCheck` per species, the tracing species first; for a species that can walk out it carries the shortest `route` found and its notable `spots`, the step most likely to cross the boundary first. `EnclosureStatus.enclosed()` is true for `CLOSED` and `CLOSED_TO_WANDERING`; the latter means no walking route out, but some edges are not physical. Roster entries add `loveTicks`, a human-readable `activity` and `wantsOut`. [How the pen is judged](MOB_TERRAIN.md#how-the-pen-is-judged)

Each `ScanJob` reports the request, dimension, submission and last update ticks, status, and number of work slices. Job times use the server scheduler's clock. A slice counts one advance of the scanner. Use the status for lifecycle handling and the slice count to show activity. Status progresses from `QUEUED` to `RUNNING` to `COMPLETED`, or ends at `CANCELLED` or `FAILED`. A fast scan can complete between polls. Use `status().terminal()` to decide when to stop polling. `result()` is populated once the job completes. Use the job UUID for correlation. The `requestId` in World and enclosure samples belongs to the panel protocol. Check the sample's coverage, completion, or enclosure status before acting on it. For example, a completed enclosure scan can report an open or ambiguous boundary. Use enums and structured fields for integration logic. The `message` is human-readable.

The server runs at most one active job per viewer and 24 active jobs overall. Successful submissions start a 10-server-tick cooldown. Active jobs time out after 600 server ticks. Terminal jobs are retained for up to 1,200 server ticks within a 64-job total cap. An empty `scanStatus` covers unknown or expired IDs and jobs that are no longer visible after an identity, permission, dimension, or inspection limit change. Use the original viewer session to read the handle and copy results you need to keep. The immutable job and result records may be handed to a worker thread after acquisition.

```java
import dev.observatory.api.ObservatoryServer;
import dev.observatory.api.ScanRequest;
import dev.observatory.api.ScanResult;
import dev.observatory.model.InspectionData.WorldLayer;

var start = ObservatoryServer.startScan(viewer,
        new ScanRequest.World(WorldLayer.BLOCK_LIGHT, 16, 0, null));
var jobId = start.id().orElseThrow(() -> new IllegalStateException(start.status().name()));
```

On a later server tick or in a status command, use the saved ID to read the result.

```java
ObservatoryServer.scanStatus(viewer, jobId).ifPresent(job -> {
    if (job.result().orElse(null) instanceof ScanResult.World result) {
        var sample = result.sample();
        System.out.println(sample.layer() + " sampled " + sample.tiles().size() + " cells");
    }
});
```

Use `ObservatoryServer.cancelScan(viewer, jobId)` when the caller no longer needs the result. [Run the example mod](../examples/java/README.md) to exercise the workflow on a disposable server.

## Read an export in another program

Start inspection, wait for live data, then choose **Export JSON**, run `/observatory export`, or call `ObservatoryPanel.exportJson()`. The file is written to `observatory/exports` inside the Minecraft profile. The chat message links to the folder, and the Java call reports the outcome asynchronously. Exports contain the client session's current observation, so finish any panel-driven scans you want in that file. Use `scanStatus` to read Java job results.

The document is UTF-8 JSON. It can include player or animal names, entity IDs and in-world coordinates. Review it before sharing.

| Field | Meaning |
| --- | --- |
| `schemaVersion` | Integer observation schema version, currently `1`. |
| `source` | `AUTHORITATIVE` for server observations or `CLIENT_TRACKED` for synchronized client data. |
| `selectedMob` | Requested selection as a UUID string, or `null`. The selected mob can be outside the reported roster. |
| `ageMillis` | Age of the observation at capture. Individual scans can be older. |
| `snapshot` | The observed dimension, game tick, day time, mobs, points of interest, monster spawner rows, and available scan results. |

The JSON uses the camel-case names of the [data records](../src/main/java/dev/observatory/model/InspectionData.java). It preserves `null` for unavailable optional records and uses string enum names. Terrain and World results include their completion and sample information where available. Use namespaced identifiers and structured values for integrations. Short status messages and notes are player-facing text. Check the source because client-tracked observations have fewer fields. [JSON Schema](../examples/json/observation-v1.schema.json)

From protocol 15, `snapshot.spawners` lists the loaded ordinary monster spawners within the viewer's radius. It is an addition within schema 1. `rows` holds up to 32 `SpawnerRow` records, nearest first: the `block`, the `entityId` made next (blank when none is stored), the `delay` in ticks (`-1` while the timer resets), the `activationRange` in blocks, and whether a player was in that range (`active`). `truncated` is `true` when more spawners were in range than the rows hold, or a chunk had too many block entities to read them all. Client-tracked observations and files from older builds have no rows. `ObservatoryServer.inspectNearby` returns the same rows. `ScanRequest.World` has no target block, so a Java `SPAWNER` scan job always checks the nearest loaded spawner; [client controls](CLIENT_API.md) can check a chosen one.

A **Mob spawner** World result keeps its `tiles` in the layer's original codes, one per attempt block at each of the three feet heights, and adds `spawner.check` from [SpawnerData](../src/main/java/dev/observatory/model/SpawnerData.java): each block's `kind` and shares, the count box and mobs counted, the attempt odds (`-1` when unknown) and the spawners found nearby. [Spawner check](SPAWNERS.md)

```sh
python3 examples/json/read_observation.py path/to/observation-20261128-180000.json
```

External tools can parse the file in any language. Within schema 1, tolerate added fields and new enum values. The schema version is independent of the internal Minecraft network protocol. See the [compatibility notes](COMPATIBILITY.md) for runtime targets and [testing](TESTING_AND_UPDATES.md) for bundle verification.
