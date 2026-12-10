# 0021. Judge pens with the residents' own walking rules

Date: 2026-12-10

Status: Accepted

## Context

The pen check flood-filled one horizontal plane and treated fences, walls, closed gates and full blocks as barriers. That missed what decides whether an animal leaves: a one-block wall is jumped, a pen on a slope spans several levels, a chicken fits between diagonal fence posts that hold a cow, and rails, campfires, berry bushes and drops deeper than three blocks stop an animal's path choice without stopping a push. Builders want to use those AI-only barriers for open-looking pens, so the check has to tell them apart from physical walls.

Minecraft 1.21.1 plans ground routes with `WalkNodeEvaluator`. Calling it directly from an observer has side effects:

- `PathfindingContext` for a mob on a `ServerLevel` uses the level's shared `PathTypeCache`, and the cache stores whatever its block reader returns. A probe reading hypothetical or partial terrain would poison real navigation until the block changes.
- `NodeEvaluator.prepare` and `done` call `Mob.onPathfindingStart` and `onPathfindingDone`, which some mobs use to change their own penalties (the sniffer changes its water penalty).
- `LevelChunk.getBlockEntity` can create a pending block entity.

## Decision

- A `server.pathing` module holds reusable, observation-only walking rules:
  - `LoadedTerrain` is a `CollisionGetter` over chunks that are already loaded. Missing chunks read as void air and are recorded, block entities come only from the chunk's resident map, and entity collisions are ignored.
  - `WalkRules` extends `WalkNodeEvaluator` and copies the mob's door, gate, float and fence settings from its real evaluator. It sets the evaluator's fields itself instead of calling `prepare`, and overrides `getPathType` with a copy of `getPathTypeStatic` and the neighbor checks, NeoForge block hooks included, that never touches the shared cache. A GameTest compares the copy with the engine across a block palette.
  - Mobs whose navigation is not plain ground walking (flying, swimming, amphibious, wall climbing or a custom evaluator) are reported as not checked, with the reason. Frogs are not guessed.
  - `WalkFlood` is a breadth-first closure of the engine's own `getNeighbors`. It covers every route the planner could produce, so a closed result means no planned route out. It records which straight steps were open, a parent map for the shortest way out, and stops as unknown at unloaded terrain.
  - `Barriers` explains a refused straight step (wall, gate, drop, rail, hazard, avoided block or unknown) and labels notable steps on a route (gap, gate, door, jump, drop, swim, fence-corner squeeze).
- `EnclosureScan` traces with the most common walking species near the anchor, retraces once if another species is the majority inside, and falls back to the selected mob, then to the old fence-line flood (`FenceLineScan`), which is labelled as an outline only. Up to five more species inside are flooded from a member's position.
- A pen whose edges are all walls or gates is **Closed**. One that holds only because some edges stop path choice is the separate **Closed to wandering** status (protocol 11), and its world outline draws those edges in orange with a raised second line.
- For an open pen, the route of the escape flood is kept with its notable steps ranked: openings first, then drops and jumps that climb over something, then other jumps. The route sent is the stretch around the best step, so the client draws the crossing rather than the walk to it.
- The roster lists animals and villagers standing in the pen with age, breeding cooldown, love mode, current movement behavior and whether their walk target lies outside the pen.

## Consequences

- Results follow what the AI could plan, not where it will go. A walking route is a superset of any single route; preferences such as wandering bias remain for the queued wander-preference work.
- **Closed to wandering** is honest only for wandering. Knockback, players, leads, minecarts, water flow, targets that raise the fall limit, and goat long jumps (5 blocks out and up, outside walking rules) can cross AI-only edges. The note says so, and mentions long jumps for species with that behavior.
- `WalkRules` copies engine code. Each Minecraft or NeoForge update needs the parity GameTest and a review of `WalkNodeEvaluator` changes. The same module is the planned base for the terrain scan and villager tools, which today use their own geometric flood.
- A scan's cost grows with the walkable area. Floods stop at four times the area's column count, and the edge list stops at 4,096 faces; both outcomes are marked.
