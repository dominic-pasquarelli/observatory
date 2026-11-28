---
title: Observatory
status: living
updated: 2026-11-28
---

# Observatory

A visual Minecraft debugging toolkit for inspecting mob navigation, testing enclosures, designing villages, and mapping spawn conditions and generated structures.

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
| Environments | Singleplayer integrated server and dedicated multiplayer server |
| Repository | [Public on GitHub](https://github.com/dominic-pasquarelli/observatory) |
| License | No open-source license selected; mod metadata currently says All Rights Reserved |
| Display name | Observatory |
| Technical ID | `observatory_debug` |

Observatory requires Minecraft and NeoForge only. Mods that alter mob AI, collision or coordinates can affect the results. See [compatibility](docs/COMPATIBILITY.md).

## First inspector workflow

For the first visual playtest, use these controls.

1. Close Minecraft and install the matching alpha build on the inspecting client and server. Singleplayer uses its integrated server.
2. Press **O** or enter **`/observatory`** to open the non-pausing panel in Survival, Creative, Adventure or Spectator. Keybinds can be remapped in Controls.
3. Choose an animal, villager or other mob from **Nearby**. Use the category filter or search to find it. **I** toggles inspect mode in the world so you can left-click a mob to select it.
4. Use **Inspector** to see its current route, activity and target. Select a villager to also see its breeding checks and existing trades. Use **Overlays** to control what appears in the world and pin selections to keep their in-range overlays visible.
5. For a ground mob, run a terrain scan or compare the hypothetical open-gate layout. See the [enclosure playtest](docs/MOB_TERRAIN.md) to interpret the results and test paths beside excavated ground.
6. For villagers, inspect home and meeting-point details, breeding blockers and nearby bed tickets. The **Inspector** time slider previews hourly schedule samples using current assignments. See [Villager tools](docs/VILLAGER_TOOLS.md).
7. Open **Routes** to record and scrub one mob's trail or visit heatmap. See [route recording](docs/ONBOARDING.md#route-recording-controls).
8. Open **World → Structure borders** to outline nearby generated structures and highlight allay generation pieces. Use the [World layers](docs/ONBOARDING.md#world-overlay-controls) for golem terrain, natural spawning, light, chunk activity, and slime chunks.
9. Use **Guardian spawn**, **Pillager outpost**, **Cow spawn**, and **Mob spawner** to check farm sites and sample blockers. Select a horse to compare possible offspring stats or an allay to see its duplication state. See [farm diagnostics](docs/FARM_DIAGNOSTICS.md).

Inspection availability is governed by server permissions in every game mode. Normal observation leaves AI behavior, POI reservations and the world clock unchanged.

For a first smoke test and server settings, use [onboarding](docs/ONBOARDING.md). See the [Windows updater and CurseForge setup](docs/TESTING_AND_UPDATES.md#update-a-test-profile-on-windows) for installation.

## Documents

| Need | Start here |
| --- | --- |
| Resume current work; see what has actually passed | [NEXT](docs/NEXT.md) |
| Set up a development or playthrough testing environment | [Onboarding](docs/ONBOARDING.md) |
| Understand tool meaning and intended behavior | [Villager tools](docs/VILLAGER_TOOLS.md) |
| See how livestock can leave a pen or reach a path | [Mob terrain and enclosures](docs/MOB_TERRAIN.md) |
| Diagnose spawn spaces and inspect horses or allays | [Farm diagnostics](docs/FARM_DIAGNOSTICS.md) |
| Understand client/server and provider boundaries | [Architecture](docs/ARCHITECTURE.md) |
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
