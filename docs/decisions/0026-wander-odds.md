# 0026. Work out exact wander odds from the engine's own random-position rules

Date: 2026-12-11

Status: Accepted

## Context

Players want to know where a mob's random wandering takes it. The owner remembered that the engine "looks down", so a spot with deep ground under it draws more wanders than a spot on a thin ledge. In Minecraft 1.21.1 this is mechanical:

- A random stroll (`RandomPos.generateRandomPos`) makes up to ten draws in a box around the mob and keeps the one with the highest `getWalkTargetValue`. A draw replaces the best only when it scores strictly higher, so among equals the earliest wins.
- `LandRandomPos` keeps a draw only when the block under it is solid-render. A draw inside solid blocks moves up out of them (`moveUpOutOfSolid`), so every draw inside a column ends on its top. It then drops water and blocks with a pathfinding malus. `DefaultRandomPos` doesn't move draws up.
- Which rule and box a mob uses depends on its goals or, for villagers, its brain activity: `WaterAvoidingRandomStrollGoal` (10, 7, sometimes the plain stroll, wider in water), `RandomStrollGoal`, `VillageBoundRandomStroll`, `StrollAroundPoi` and `GolemRandomStrollInVillageGoal`.

Asking the engine directly is not an observer's query. `GoalUtils.hasMalus` and `WalkNodeEvaluator.getPathTypeStatic` write the level's shared path type cache ([ADR 0021](0021-walking-rule-pen-check.md)). Sampling by calling the goal would use the mob's random source, and running it would change its AI.

The owner chose three layers (next-pick odds, area pull and path cost per block), vanilla ground mobs, and a layer for the selected mob that the Village and Enclosure tabs can also start.

## Decision

- **Exact odds, not sampling.** `server.pathing.WanderSampler` copies the draw rules per column over `LoadedTerrain` with `WalkRules`' path types, which never touch the shared cache. For every block in reach it records what a draw there becomes and the mob's score for it. `dev.observatory.wander.WanderGrid` and `PickOdds` are pure. For a start they count each target's draws in the box and work out the best-of-ten chance exactly: for target t, p·Σ A^(k−1)·B^(10−k), where A is the chance a draw is null or scores lower than t, and B the same for scoring no higher. The area pull averages that over every walkable start, using 3D prefix sums so the cost doesn't grow with the box.
- **Parity.** GameTests compare the copied rules with `LandRandomPos` and the `GoalUtils` checks, draw by draw, for a villager, a cow and a creeper (kept, moved and dropped all match). They also check that a floating 5-block pillar collects exactly 5 times a ledge's draws, and they restore the path type cache for the area afterwards.
- **Rules read from the mob.** `server.WanderRule` reads the mob's goals and the class that declares its score:
  - **Modelled:** villagers by brain activity and village membership; water-avoiding and plain strolls of exact vanilla classes; iron golems' strolls anywhere, with a share of 0.3.
  - **Water-avoiding stroll details:** in water it uses the wider box and falls back to the plain stroll when every draw fails. Out of water its small plain-stroll chance (the goal's `probability`, exposed by an access transformer) is mixed in.
  - **Unsupported, with a reason:** a mod's goal, score or villager class; a restricted (leashed) mob; a mob `WalkRules` can't walk.
  - **Two rules kept apart:** the next pick follows the current rule. The area pull follows the mob's free stroll.
- **Reach and cost.** A mapping `WalkFlood` from the mob marks each target walkable, unreachable or unknown, and gives each standing spot's malus as its path cost. The box is 24 blocks out at most (bounded by `maxRadius`), 12 down and 12 up. It is a scan limit, never called a wander distance.
- **Threads.** Flooding and sampling run on the server thread in budgeted slices. The odds run on the model worker (renamed from `ApiaryWorker`) over an immutable record.
- **Protocol 14.** The query carries the wander request and the snapshot carries the view, with the next-pick and area rules as separate optional parts. Payload identifiers stay `query_v8` and `snapshot_v8`. Cells travel as 10-byte offsets from the start with 16-bit odds against the largest, at most 6,144 (highest odds first), keeping the worst-case snapshot under 1 MiB.
- **Rate and lifetime.** A viewer may start a check at most every 60 ticks. A result expires after 6,000 ticks or when the mob leaves the viewer's inspection radius.
- **Client.** **Wander odds** in the Inspector, and **Wander** in the Village and Enclosure tabs, select the mob and check it. **Wander heat** in Overlays picks one layer at a time, since overlapping heat would mix colors. Odds are colored against an even share: faint white near even, magenta likelier, blue less likely. Magenta contrasts with grass, and red and amber stay the reach marks' colors.

## Consequences

- The odds are exact for the vanilla rules on the blocks as they stand. They don't say how often a mob strolls, how long it stays, or what its other goals do. The panel keeps next pick, area pull and path cost apart, and names the pick as a chance, not a prediction.
- `WanderSampler` copies engine code. Each Minecraft or NeoForge update needs the wander parity GameTest and a review of `RandomPos`, `LandRandomPos`, `DefaultRandomPos`, `GoalUtils`, the stroll goals and the villager stroll behaviours named in [Wander odds](../WANDER_ODDS.md).
- Mobs driven by other brains, flying and swimming mobs and modded strolls show as not modelled. Adding one means a reviewed rule and a parity test, not a guess.
- A Java SDK call, JSON export and a browser map layer wait for gate 57.
