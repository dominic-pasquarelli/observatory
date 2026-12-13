# 0024. Check apiaries with the bees' own flight rules and a replayed model

Date: 2026-12-11

Status: Accepted

## Context

Outdoor bees wander off, never return, vanish or die near water and flowers, and players can't see why. In Minecraft 1.21.1 the causes are mechanical: a bee forgets its hive 32 blocks or more away from it, a full hive or a failed route search makes it forget the hive it reached, its flying route search gives up after a fixed number of visited nodes, it returns to a remembered flower wherever that is, and it is hurt by wither roses, water, fire and cactus. To design a space, a player needs to see the airspace a bee can reach and how bees tend to behave in it over days.

Asking the engine directly has side effects or is not possible from an observer:

- `PathNavigation.createPath` sets the navigation's target position. Bee goals change a bee's hive, saved flower and memory.
- A real simulation would advance time, tick entities and load chunks.
- `FlyNodeEvaluator` reads the level's shared path type cache, as walking does ([ADR 0021](0021-walking-rule-pen-check.md)).

## Decision

- Pure modules hold the reusable logic, with no Minecraft types:
  - `dev.observatory.flight`: an `Airspace` of captured cells with path flags, the engine's 26 flying moves (`FlightMoves`), its A\* search with its weighted heuristic and visited-node limit (`FlightSearch`), a flood of the planner's possible moves (`FlightFlood`), and its random hover and wander targets (`RandomTargets`).
  - `dev.observatory.bees`: the vanilla bee rules and distances (`BeeRules`), flower search (`FlowerSearch`), the starting hives and bees (`ApiarySeed`) and the replayed model (`BeeSimulation`).
- `server.pathing.AirspaceCapture` copies the blocks around a hive from loaded chunks in budgeted slices on the server thread, reusing `LoadedTerrain`. Missing or non-ticking chunks are unknown. `server.pathing.FlyRules` then works out the bee's path type and malus for each cell from that copy, with its own copy of the engine's typing that never touches the shared cache, taking the costs from a real bee's `getPathfindingMalus` when one is loaded.
- GameTests compare the copies with the engine: path types and costs across a block palette, whole routes node by node from `bee.getNavigation().createPath` on a fresh bee in a closed test area, and 300 seeded random targets. They found that a long detour around a wall defeats the engine's search, and the model reproduces each such failure.
- `server.ApiaryScan` reads hives through their saved form and loaded bees through their public state, then hands only immutable data to one low-priority daemon thread (`ApiaryWorker`), whose small queue refuses work when full. The model replays the bee goals in the engine's order and cadence for 3 days, 2 to 8 runs within a fixed budget of bee-ticks and a 30-second limit, in clear weather.
- The survey is a box around the clicked hive, at most 48 blocks across (bounded also by the server's `maxRadius`), 16 down and 24 up, independent of the player's distance; the hive itself must be within the viewer's inspection radius. The box is labelled as the check's own limit, and bees that leave it are reported as leaving, not as lost.
- `ApiaryReport` keeps **Now** findings (observed) separate from **Model** findings, and the protocol carries them separately. Heat, losses and trails are model output; reach, flowers, hazards and hives are observed.
- Bees and hives from other mods, and non-bee occupants, are shown and marked unsupported rather than modelled. Lit campfires count as fire. Two engine details that depend on where the bee stands take their usual value: a cell above a fence counts as a fence even under the bee, and a rail is never passable. Bodies larger than one block are not supported.
- Protocol 12 adds the bee request to the query and the bee view to the snapshot. Payload identifiers stay `query_v8` and `snapshot_v8`, as in earlier protocol bumps; the protocol number gates compatibility.
- Each viewer may start a check at most every 100 ticks; clearing is immediate. A result expires after 6,000 ticks, or when the hive leaves the viewer's inspection radius, with a notice.
- The client adds a **Bees** tab, appended last so the number keys of existing tabs keep their meaning ([ADR 0027](0027-panel-navigation-and-readable-overlays.md) later regrouped the tabs and their keys), and opens it when Inspect mode clicks a hive. A rescan drops the old result, as the enclosure does. The overlay stays drawn after the panel closes until **Clear**.

## Consequences

- The result shows what the bees' rules allow and how a model of them tends to behave. It is not a recording and does not predict a single bee. Players, mobs, anger, breeding, weather changes, healing, freezing, crop growth and block changes during the run are not modelled, and the panel says that the model is an estimate.
- `FlyRules` and `BeeSimulation` copy engine code and behavior. Each Minecraft or NeoForge update needs the flight parity GameTests and a review of `Bee`, `BeehiveBlockEntity`, `FlyNodeEvaluator` and `FlyingPathNavigation`.
- The model's cost grows with the number of bees and the airspace. The bee-tick budget lowers the run count first; the time limit stops it early and the summary says so.
- The aimed-tile readout, a Java SDK call, JSON export and a browser map layer for bees are not part of this decision. They wait until gate 55 shows which matter.
