---
title: Observatory
status: living
updated: 2026-11-27
---

# Observatory

A visual Minecraft debugging toolkit, starting with villager navigation and village design.

Observatory is intended to make the world's behavior legible: select an entity, choose an overlay, and see its current state, destinations, and relevant mechanics directly in the world. The interface takes inspiration from management-game heatmaps and the breadth of Carpet's technical tools.

**Status: first alpha built and tested in a real headless Minecraft server.** All 21 Java unit tests, 13 distribution tests and three server GameTests pass. The code includes a villager inspector, overlays, permission checks, a bounded terrain estimate and update tooling. Visual-client testing, a real client/server connection, Windows installation and the full modpack remain unverified; see [current evidence](docs/NEXT.md).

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

Observatory requires Minecraft and NeoForge only. Carpet, Architectury and the owner's other projects are not runtime dependencies. Mods that alter villager AI, collision or coordinates can still affect diagnostic accuracy; see [compatibility](docs/COMPATIBILITY.md).

## First inspector workflow

For the first visual playtest:

1. Install the matching build on the inspecting client and server; singleplayer uses its integrated server. Close Minecraft during installation.
2. Press **O** or enter **`/observatory`** to open the non-pausing panel. Keybinds can be remapped in Controls.
3. Choose a villager from **Nearby**, or enable **Inspect click**, close the panel and left-click a villager. **I** toggles inspect mode.
4. Toggle live paths, remembered bed/work/meeting-point links, and markers for observed assigned POIs. Pin selections to keep in-range observations visible when **All nearby** is off.
5. Use **Scan selected** for a limited collision-surface estimate and scan curtains. It is not the villager's actual pathfinding area.
6. Use the inspector's time slider for an hourly sampled schedule preview. It does not advance time or simulate movement.

Normal observation should leave AI behavior, POI reservations, and the world clock unchanged. Spectator mode provides a useful viewpoint; it does not grant permission to inspect server-only information.

For builds, installation commands, server configuration and a first smoke test, use [onboarding](docs/ONBOARDING.md). Full breeding/housing diagnostics, bell effect regions, golem spawn volumes and recorded-day playback remain future work.

## Documents

| Need | Start here |
| --- | --- |
| Resume current work; see what has actually passed | [NEXT](docs/NEXT.md) |
| Set up a development or playthrough testing environment | [Onboarding](docs/ONBOARDING.md) |
| Understand tool meaning and intended behavior | [Villager tools](docs/VILLAGER_TOOLS.md) |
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
