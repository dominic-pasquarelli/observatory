---
title: Observatory integration API
status: living
updated: 2026-11-28
---

# Observatory integration API

Observatory alpha.10 provides a read-only Java SDK for NeoForge mods and a versioned JSON snapshot for desktop and web tools. Both surfaces use the same observation data as the inspector.

## Use the Java SDK

Download the **observatory-java-sdk** artifact from a successful [Build Observatory](https://github.com/dominic-pasquarelli/observatory/actions/workflows/build.yml) run or build it with `./gradlew apiJar apiSourcesJar`. The binary and sources are in `build/sdk/`.

Use `observatory-api-0.1.0-alpha.10.jar` as a compile-only dependency in your NeoForge project. At runtime install the Observatory mod JAR. Declare the mod ID `observatory_debug` in your mod metadata when the dependency is required. For an optional integration, check that the mod is loaded before loading classes that call the adapters. The [Java examples](../examples/java/README.md) include a runnable platform-neutral DTO consumer and a separate NeoForge mod. [NeoForge dependency setup](https://docs.neoforged.net/toolchain/docs/dependencies/)

```groovy
dependencies {
    compileOnly files('libs/observatory-api-0.1.0-alpha.10.jar')
}
```

| Entry point | What it reads |
| --- | --- |
| `ObservatoryClient.latest()` | Fresh observation in the active client session, including client-tracked data if the server channel is unavailable. Call from the client thread. |
| `ObservatoryServer.latest(viewer)` | The authorized viewer's recent subscription snapshot, including any available terrain, World and enclosure scans. Call from the viewer's server thread. |
| `ObservatoryServer.inspectNearby(viewer, radius, selectedMob)` | Fresh nearby mobs and points of interest for a connected player. Call from the server thread. The optional UUID requests selected-mob detail. |

Use `latest` to read an inspection already running through Observatory. It returns an empty `Optional` when the data is no longer usable, such as after a disconnect, permission revocation or dimension change. To consume a terrain, World or enclosure scan, start it through the existing UI and then read the resulting snapshot. Use each scan's status or completion field before acting on the sampled data.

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

Once acquired, `Observation` and the records it holds may be passed to a worker thread. Only the public records in `dev.observatory.api` and `InspectionData` are part of the integration contract. The API adapter methods require the matching NeoForge environment. The observation records can be used in plain Java 21.

## Read an export in another program

Start inspection, wait for live data, then choose **Export JSON** or run `/observatory export`. The file is written to `observatory/exports` inside the Minecraft profile. The chat message links to the folder. Each export contains the current observation, so run desired scans and let them finish before exporting.

The document is UTF-8 JSON. It can include player or animal names, entity IDs and in-world coordinates. Review it before sharing.

| Field | Meaning |
| --- | --- |
| `schemaVersion` | Integer observation schema version, currently `1`. |
| `source` | `AUTHORITATIVE` for server observations or `CLIENT_TRACKED` for synchronized client data. |
| `selectedMob` | Requested selection as a UUID string, or `null`. The selected mob can be outside the reported roster. |
| `ageMillis` | Age of the observation at capture. Individual scans can be older. |
| `snapshot` | The observed dimension, game tick, day time, mobs, points of interest, and available scan results. |

The JSON uses the camel-case names of the [data records](../src/main/java/dev/observatory/model/InspectionData.java). It preserves `null` for unavailable optional records and uses string enum names. Terrain and World results include their completion and sample information where available. Use namespaced identifiers and structured values for integrations. Short status messages and notes are player-facing text. Check the source because client-tracked observations have fewer fields. [JSON Schema](../examples/json/observation-v1.schema.json)

```sh
python3 examples/json/read_observation.py path/to/observation-20261128-180000.json
```

External tools can parse the file in any language. Within schema 1, tolerate added fields and new enum values. The schema version is independent of the internal Minecraft network protocol. See the [compatibility notes](COMPATIBILITY.md) for runtime targets and [testing](TESTING_AND_UPDATES.md) for bundle verification.
