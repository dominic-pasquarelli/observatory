---
title: Observatory
status: living
updated: 2026-12-11
---

# Observatory

A visual Minecraft debugging toolkit for inspecting mob navigation, testing enclosures, designing villages, mapping spawn conditions and generated structures, and choosing blocks by color.

Observatory is intended to make the world's behavior legible: select an entity, choose an overlay, and see its current state, destinations, and relevant mechanics directly in the world. The interface takes inspiration from management-game heatmaps and the breadth of Carpet's technical tools.

See [current evidence](docs/NEXT.md) for the alpha build, server tests and remaining in-game checks.

To resume development, read [NEXT](docs/NEXT.md), then [onboarding](docs/ONBOARDING.md). Use the [documentation index](docs/README.md) to find a contract without reading the entire project.

## First target

| Item | Target |
| --- | --- |
| Edition | Minecraft Java |
| Game version | 1.21.1 |
| Loader | NeoForge 21.1.265 |
| Toolchain | 64-bit Java/JDK 21 |
| Initial test pack | Owner's customized All of Create pack, including Create Aeronautics |
| Environments | Singleplayer, matching dedicated multiplayer server, and client-only observation |
| Repository | [Public on GitHub](https://github.com/dominic-pasquarelli/observatory) |
| License | No open-source license selected; mod metadata currently says All Rights Reserved |
| Display name | Observatory |
| Technical ID | `observatory_debug` |

Observatory requires Minecraft and NeoForge only. Mods that alter mob AI, collision or coordinates can affect the results. See [compatibility](docs/COMPATIBILITY.md).

## First inspector workflow

Use the **Open Observatory** shortcut or enter `/observatory` to open the non-pausing panel in any game mode. The shortcuts default to **O** and **I**, with Alt alternatives in profiles that include Iris or Create: Fuel & Water Information. The session label shows **Local world**, **Server data**, or **Client view**. Client view uses mobs already tracked by the client and supports local routes. Matching Observatory versions on the client and server unlock authorized server diagnostics. [Shortcuts](docs/ONBOARDING.md#inspector-controls-and-server-settings) · [Session capabilities](docs/COMPATIBILITY.md#session-capabilities)

| To | Use |
| --- | --- |
| Inspect a mob | Double-click it in **Nearby**, or use **Toggle mob inspection** and left-click it in the world |
| Check a pen and choose horses | In inspect mode, left-click a fence, wall, or closed gate. Choose a goal and use **Highlight pair**. [Enclosure controls](docs/MOB_TERRAIN.md#inspect-a-pen) |
| Check an outdoor apiary | In inspect mode, left-click a beehive or bee nest. **Bees** shows where bees can fly, the flowers and hazards they reach, and a model of where they get lost or die. [Bee check](docs/BEES.md) |
| Predict where villagers walk | In inspect mode, left-click a bell, or select a villager and open **Village**. It shows the ground villagers can walk, the routes they would take to their beds, workstations and bell, now and through the day, and where a route stops short. [Village check](docs/VILLAGE_CHECK.md) |
| See where a mob is likely to wander | Select a mob and choose **Wander odds** in the **Inspector**, or **Wander** in **Village** or **Enclosure**. Heat tiles show each spot's chance of being its next random stroll target, the pull of each spot over the area it can walk, or the route cost per block. [Wander odds](docs/WANDER_ODDS.md) |
| Check a mob spawner | In inspect mode, left-click a spawner. **World → Mob spawner** shows where its attempts can spawn and what stops them, the box where mobs count against its limit, the player range, the spot that runs the most nearby spawners, and the odds. [Spawner check](docs/SPAWNERS.md) |
| Map a farm, structure, or terrain layer | Open **World**, click the layer name to pick a layer, and use **Scan area**. [World layers](docs/ONBOARDING.md#world-overlay-controls) |
| Review movement | Select a mob and use **Routes** to record its trail or visit heatmap. [Route controls](docs/ONBOARDING.md#route-recording-controls) |
| Find blocks by color | Open **Palette** and type a hex color or a block name, use **Pick block**, blend a gradient or mix similar-looking blocks for texture. Flag costly blocks to rank them lower or hide them. Results show as block textures; **Preview** shows them as a wall. Save the blocks you choose in a palette. [Block color palette](docs/PALETTE.md) |
| Use an observation in another tool | Choose **Export JSON** or run `/observatory export`. [Export and Java SDK](docs/API.md) |

Servers control authorization in every game mode. Normal observation leaves AI behavior, POI reservations and the world clock unchanged.

Use `/observatory_map` to open the fullscreen browser map from a singleplayer world or dedicated server. Turn on **Mob paths** and **Structures** from **Layers** to inspect live navigation and generated bounds over the terrain. The map also shows live player locations and moving Aeronautics craft when the optional integrations are present. With the management link, the **Seed** drawer predicts biomes, structures, strongholds and slime chunks from the server's own worldgen, modded worldgen included, and checks loaded chunks against the prediction. [Open and configure the browser map](docs/WORLD_MAP.md) · [Explore the seed](docs/WORLD_MAP.md#explore-the-seed)

For a first smoke test and server settings, use [onboarding](docs/ONBOARDING.md). See the [Windows updater and CurseForge setup](docs/TESTING_AND_UPDATES.md#update-a-test-profile-on-windows) for installation.

## Documents

| Need | Start here |
| --- | --- |
| Resume current work; see what has actually passed | [NEXT](docs/NEXT.md) |
| Set up a development or playthrough testing environment | [Onboarding](docs/ONBOARDING.md) |
| Understand tool meaning and intended behavior | [Villager tools](docs/VILLAGER_TOOLS.md) |
| See how livestock can leave a pen or reach a path | [Mob terrain and enclosures](docs/MOB_TERRAIN.md) |
| Diagnose spawn spaces and inspect horses or allays | [Farm diagnostics](docs/FARM_DIAGNOSTICS.md) |
| See why a mob spawner stops, what to clear and where to stand | [Spawner check](docs/SPAWNERS.md) |
| Keep outdoor bees from wandering off or dying | [Bee check](docs/BEES.md) |
| Plan paths, doors and beds so villagers reach their places | [Village check](docs/VILLAGE_CHECK.md) |
| Find out why animals or villagers drift toward one spot | [Wander odds](docs/WANDER_ODDS.md) |
| Find blocks by color, blend gradients, mix textures and keep palettes | [Block color palette](docs/PALETTE.md) |
| Understand client/server and provider boundaries | [Architecture](docs/ARCHITECTURE.md) |
| Drive the inspector and its panel from a NeoForge mod | [Client controls](docs/CLIENT_API.md) |
| Explore terrain and airships, follow mobs, and inspect structures in a browser | [Browser world map](docs/WORLD_MAP.md) |
| Read airship pose, velocity and trajectory from another tool | [Airship telemetry](docs/AIRSHIP_TELEMETRY.md) |
| Mark a dock, build an approach chart, or show flight guidance | [Waypoints and approaches](docs/NAVIGATION.md) |
| Start scans from a NeoForge mod or read observations in a desktop tool | [Integration API](docs/API.md) |
| Register optional mod diagnostics | [Optional integrations](docs/COMPATIBILITY.md#optional-integrations) |
| Check loader, version and moving-structure limits | [Compatibility](docs/COMPATIBILITY.md) |
| Test or install an update | [Testing and updates](docs/TESTING_AND_UPDATES.md) |
| Understand a decision or future milestone | [Decisions](docs/decisions/README.md) · [Roadmap](docs/ROADMAP.md) |
| Find any project document | [Documentation index](docs/README.md) |

## Design principles

- Show live observations, estimates, recordings, and unavailable information distinctly.
- Prefer the game's current state over copied assumptions about vanilla mechanics.
- Keep expensive analyses bounded and cancellable, and mark unexplored terrain as unknown.
- Make server authorization and dedicated-server support part of the initial implementation.
- Keep the core extensible to other entities, spawning, chunks, redstone, farms, and performance tools.
- Make a compiled development build easy to install into a CurseForge testing profile.
- Leave the project resumable after a break: one current status page, documented decisions, and reproducible validation steps.

## Evidence

Minecraft 1.21.1's existing debug brain payload includes paths, activities, memories, and POIs; this establishes useful data structures, not a guarantee that unmodified servers stream those fields. See [Fabric's versioned API reference](https://maven.fabricmc.net/docs/yarn-1.21.1%2Bbuild.3/net/minecraft/network/packet/s2c/custom/DebugBrainCustomPayload.Brain.html).

Carpet's [AI Tracker](https://github.com/gnembon/fabric-carpet/wiki/Built-in-Scarpet-apps) already demonstrates related overlays for pathfinding, villager breeding, hostile detection, and golem spawning. Observatory would provide its own interface and implementation, with village design as the first integrated workflow.

The exact [NeoForge version](https://maven.neoforged.net/releases/net/neoforged/neoforge/21.1.265/) is available. Its [1.21.1 development guide](https://docs.neoforged.net/docs/1.21.1/gettingstarted/) documents Java 21, mod builds, and dedicated-server testing.
