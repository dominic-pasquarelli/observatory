---
title: Architecture and extension model
status: living
updated: 2026-12-11
---

# Architecture and extension model

This is the architecture contract. [NEXT](NEXT.md) owns implementation coverage and verification; a component described here is not automatically implemented.

## Components

| Component | Responsibility |
| --- | --- |
| Common models | Typed entity, POI and enclosure snapshots, overlay descriptions, quality labels, and recording formats |
| Server diagnostics | Observe authoritative state, authorize subscriptions, run budgeted analysis, and emit snapshots |
| Integration API | Expose client controls, immutable observations, server scan jobs, and optional diagnostic providers to NeoForge mods |
| Client observation | Read bounded, synchronized state from entities Minecraft already tracks when server data is unavailable |
| Client interface | Panel tabs, direct layer picker, nearby and enclosure lists, selection, timeline, legends, and display preferences |
| Client renderer | Batched paths, terrain tiles, outlines, icons, labels, translucent volumes, and elevated perimeter curtains |
| Block color palette | Read block face colors from the client's loaded models and textures, match them in OKLab, draw blocks as flat texture tiles and preview walls, and keep saved palettes in the client profile. Client-only, with a pure color, mix and wall-layout engine shared with the SDK. [ADR 0018](decisions/0018-client-block-color-palette.md) · [ADR 0019](decisions/0019-palette-textures-walls-and-variation.md) |
| Bee check | Copy loaded terrain around a hive on the server thread (`server.pathing.AirspaceCapture`), type it with the bees' flight rules without the shared path cache (`FlyRules`), and on one background thread flood the reachable airspace and replay a vanilla bee model. The search, flood, random targets and model are pure modules (`dev.observatory.flight`, `dev.observatory.bees`). Observed findings and model estimates travel separately. [Bee check](BEES.md) · [ADR 0024](decisions/0024-bee-check.md) |
| Village check | On the server thread in budgeted slices (`server.VillageScan`), read loaded villagers' brain memories, schedules and POIs already in memory, flood the walk area with the villagers' own walking rules (`WalkFlood` mapping mode), and plan routes with a copy of the engine's ground path search (`server.pathing.WalkSearch`) that never touches the shared path cache. Day order, outcomes and wording are pure (`dev.observatory.village`). Routes are plans on the blocks as they stand, kept apart from live paths and recordings. [Village check](VILLAGE_CHECK.md) · [ADR 0025](decisions/0025-village-check.md) |
| Wander odds | On the server thread in budgeted slices (`server.WanderScan`), read the mob's own stroll goal or villager activity (`server.WanderRule`), flood where it can walk, and sample what every random draw in reach becomes with a copy of the engine's random-position checks over loaded terrain (`server.pathing.WanderSampler`), without the shared path cache. On the model worker, work out exact best-of-ten odds and the area pull with pure code (`dev.observatory.wander`). Next pick, area pull and path cost travel and draw separately, as chances, not predictions. [Wander odds](WANDER_ODDS.md) · [ADR 0026](decisions/0026-wander-odds.md) |
| Spawner check | On the server thread in budgeted slices (`server.SpawnerAreaScan`), read a placed spawner's settings and check every column in reach at its three feet heights: `SpawnerFit` cuts each block where the new mob's box would meet a block or entity edge, `SpawnerRules` copies the vanilla spawn rules without creating a mob or drawing from the level's random source, and `SpawnerCount` counts the limit box like the engine. Attempt spread, light rolls, rates and player-range coverage are pure (`dev.observatory.spawner`). The client draws and words it in `SpawnerOverlay` and `SpawnerText`. [Spawner check](SPAWNERS.md) · [ADR 0027](decisions/0027-spawner-check.md) |
| Browser map | Publish immutable terrain, marker and optional craft model frames over loopback HTTP. Render pixels overhead or sampled terrain and model geometry in a tilted browser view. |
| Platform adapter | NeoForge lifecycle, commands, keybinds, render hooks, networking, and accessors; other loader adapters later |
| Optional integrations | Mod-specific mechanics, alternate navigation, and moving coordinate frames |

Singleplayer uses the same logical server inspection and client rendering boundary as multiplayer. Dedicated-server loading must not resolve GUI or renderer classes. NeoForge documents both the [side distinction](https://docs.neoforged.net/docs/1.21.1/concepts/sides/) and [custom payload transport](https://docs.neoforged.net/docs/1.21.1/networking/payload/).

## Extension model

Register diagnostic providers with stable namespaced identifiers such as `observatory_debug:villager.paths`, `observatory_debug:village.poi`, and eventually `observatory_debug:spawning` or `observatory_debug:chunks`. Each provider declares:

- Supported entity/world contexts and required server capability.
- Permission and computational cost class.
- Snapshot schema and version.
- Refresh policy, cache invalidation triggers, and supported overlays.
- Whether data is observed, inferred, recorded, or unavailable.

These internal provider boundaries keep individual mechanics separate. The public optional block-inspector registry checks its mod requirements and supplies providers with immutable facts from an authorized, already-loaded block. The initial Create inspector uses ordinary block state and runs automatically when Create is present. [Integration API](API.md)

## Subscription and data quality

Clients request an overlay and selection, rather than arbitrary unbounded world queries. The server validates permissions, dimension, target UUIDs, visibility policy, query area, refresh rate, and resource budgets before replying. It may reduce the scope or reject a request with a readable reason.

Every result includes the observation tick, dimension, coverage bounds, coordinate frame, completeness, and interpretation. Examples include:

| Label | Meaning |
| --- | --- |
| Live | Observed server state at the displayed sample time |
| Estimated | Analysis under documented current-world assumptions |
| Recorded | Actual past observation, limited to its recording coverage |
| Unknown | Missing, unloaded, unsupported, expired, or unexamined data |
| Truncated | A resource or coverage limit stopped this result |

Missing data is never equivalent to an empty inventory, no bed, a blocked route, or zero nearby villagers. Entity UUIDs identify selections; transient entity IDs may assist rendering but are not persisted as identity. Disconnect, dimension changes, despawn, unload, permission revocation, and server restart invalidate subscriptions and caches appropriately.

A failure inside another mod's block or mob degrades only that cell, mob or overlay to unknown, with a reason in the snapshot; it doesn't end the viewer's subscription. The first failure per source is logged in full and repeats at debug level. When the server clears an overlay, the next snapshot says why.

Protocol 9 sends each overlay once. While it is unchanged, later snapshots reference the viewer's copy by fingerprint instead of re-encoding it. A viewer that can't confirm its copy hides that overlay and asks for a full resend. Geometry uses compact, lossless encodings with plain-coordinate fallbacks. The scheduler shares a configurable per-tick budget fairly between viewers and Java scan jobs, and reserves time for building each due snapshot.

Authoritative snapshots use the typed Observatory channel. When server access is unavailable, **Client view** builds a snapshot from resident and already-tracked mob data. A source or dimension transition invalidates data from the prior source and stops an incompatible route recording. The client disables actions that need authoritative data. See [session capabilities](COMPATIBILITY.md#session-capabilities) and [ADR 0006](decisions/0006-client-view-fallback.md).

Seed-derived slime chunk classifications require separate authorization for non-operators. The server computes the classification and transmits only the result for inspected loaded chunks. It drops buffered results when access is withdrawn. See [server settings](ONBOARDING.md#inspector-controls-and-server-settings).

The structure scan reads bounds and references from resident chunks. It follows a reference only when its start chunk is resident, deduplicates references to the same start, and prioritizes whole structure bounds over pieces under the response cap. Missing chunks or start data limit coverage. Structure boxes mark saved generation spans in world coordinates.

The farm layers estimate natural spawn conditions from resident chunks, stored structure spawn overrides, and biome spawn lists. The [spawner check](SPAWNERS.md) works out exact attempt odds for a picked or the nearest loaded spawner. Both leave the world's random state untouched and avoid invoking spawn hooks. Horse estimates run in the shared model against two reported base-attribute sets. Allay readiness comes from the selected entity's observed state. See [farm diagnostics](FARM_DIAGNOSTICS.md) for the bounds and meaning of each result.

## Observation and navigation analysis

Reading current navigation and memory snapshots is the cheap path. Reachability and route probes are explicit, bounded work. Engine calls must first be checked for mutation of navigation caches, POI reservations, or other AI state. Do not attach a probe route to the live villager.

Collect engine-owned state on the server thread in short budgeted steps. Background work may process immutable captured data, not live world objects. Maintain separate limits for villagers observed, nodes explored, payload size, snapshots per second, and client geometry. Coalesce unchanged state and cancel work when selection changes.

Java integrations submit viewer-owned jobs for terrain, World, and enclosure analysis. The job scheduler shares the server's inspection budget with panel subscriptions and preserves each job's own request and result state. Request admission and continued access apply the viewer's current permissions. Completed results keep the data and quality indicators of the underlying scanners. [Scan jobs](API.md#start-and-manage-scan-jobs) · [ADR 0008](decisions/0008-viewer-owned-scan-jobs.md)

An initial heatmap may use a documented navigability approximation with engine route checks at important destinations. It must remain labeled estimated until its algorithm and edge cases justify stronger claims. A failed bounded path search means no route was found under those limits; it does not prove no route exists anywhere.

An enclosure request names a boundary block and its clicked face. The server checks the user's range and permissions, then explores neighboring regions on one horizontal plane within the shared scan budget. It samples animals only after identifying a closed component. A separate presentation model ranks eligible horse pairs from the reported attributes. The client highlights by matching entity ID and UUID. Rescan replaces the sampled footprint and occupants. [Enclosure controls](MOB_TERRAIN.md#inspect-a-pen)

## Interface

The `/observatory` command and keybind open the same compact screen in any game mode. Tabs, direct layer selection and contextual actions keep controls beside the results they affect. Dedicated inspect mode intercepts the usual click action for mob selection or a fence inspection. Server authorization applies regardless of game mode.

The screen and SDK share client session, presentation, and display state. An SDK caller can prepare controls with the panel closed, then open a tab to show the same state. The owning client thread applies these actions and the logical server remains the authority for diagnostic queries. [Client controls](CLIENT_API.md)

The target controls include selected/all-nearby scope, selection pinning, radius, opacity, floor/height slice, labels, through-wall display where authorized, and tall boundary curtains. The initial UI implements a subset; [onboarding](ONBOARDING.md) describes its actual controls. Each layer should have a legend and a plain-language explanation of its meaning. Examples of useful explanations are “bed assigned, route not found within scan” and “schedule preview uses current assignments.”

The Inspector's time slider previews the villager schedule. The Routes timeline scrubs a bounded client buffer from either authorized server observations or Client view. It stops on source, dimension or game-time discontinuities and records gaps in coverage. The visit heatmap groups observed positions through the selected time by block, while the trail draws continuous portions of the recording. These controls leave server time and entity state unchanged. World simulation would require a dedicated tool and a copied world.

## Create Aeronautics and future integrations

[Create Aeronautics](https://modrinth.com/mod/create-aeronautics) uses Sable for physics contraptions. Loading alongside the pack and correctly interpreting villagers or POIs on moving structures are separate compatibility milestones.

The logical server captures the poses and available physics velocities of loaded sub-levels. The browser map uses those same frames for the parent-world pivot and heading. The Java SDK and scoped HTTP routes expose full orientation and recent observed trajectories. Frame-aware paths, POIs, selections and scans on a moving structure need their own geometry and validation. [Airship telemetry](AIRSHIP_TELEMETRY.md) · [ADR 0011](decisions/0011-published-airship-telemetry.md)

An in-memory relay passes commands from the management link to an external controller that declares a craft's controls and acts on them. Observatory validates, queues and records acknowledgements, and never actuates the craft itself. [Ship control relay](SHIP_CONTROL.md) · [ADR 0015](decisions/0015-ship-control-relay.md)

The browser pairs optional exterior geometry with live telemetry by sub-level UUID. The geometry scanner reads resident plot chunks and publishes combined exterior faces independently of the faster physics stream. The browser rotates the faces around the physics pivot into the parent world. An authenticated material feed resolves the published block state keys against installed assets, without reading world state on the HTTP workers. [Browser map contract](WORLD_MAP.md#read-map-data-programmatically)

Possible later modules include more species-specific spawn rules, trial spawners, hostile detection, POI assignment conflicts, redstone state, farm throughput and measured tick cost. External integrations can use the same read-only telemetry contract as the browser map.

## Evidence and implementation references

- [Brain debug record, Minecraft 1.21.1](https://maven.fabricmc.net/docs/yarn-1.21.1%2Bbuild.3/net/minecraft/network/packet/s2c/custom/DebugBrainCustomPayload.Brain.html)
- [Bounded path search API, Minecraft 1.21.1](https://maven.fabricmc.net/docs/yarn-1.21.1%2Bbuild.3/net/minecraft/entity/ai/pathing/PathNodeNavigator.html)
- [POI storage API, Minecraft 1.21.1](https://maven.fabricmc.net/docs/yarn-1.21.1%2Bbuild.3/net/minecraft/world/poi/PointOfInterestStorage.html)

Fabric/Yarn names above refer to the same game version for research; the initial NeoForge implementation should use its own development mappings and inspect exact patched source. API signatures establish available concepts, not full behavior or modpack compatibility.
