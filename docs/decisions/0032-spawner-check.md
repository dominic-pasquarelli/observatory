# 0032. Check placed spawners with exact attempt odds, the count box and player range

Date: 2026-12-13

Status: Accepted

## Context

The owner asked for a spawner view that shows the player range around a spawner, where it can spawn, and where mobs must be cleared for it to spawn more. Alpha.6 already had a **Mob spawner** World layer. It drew one tile per column from a 4×4 grid of points. [ADR 0028](0028-spawner-rows-in-nearby.md) added Nearby rows and picking a spawner by row or click; this decision keeps that picking and replaces the sampled tiles with the full check.

The check was first built on a branch before ADR 0028 and alpha.50 to alpha.52 landed (PR #14). It was ported onto that work rather than merged, so it takes the next free numbers.

The rules come from `BaseSpawner` in Minecraft 1.21.1:

- **Running:** a spawner runs only while a living player, not a spectator, has feet strictly closer than the player range to the block's centre. A negative range means any player in the dimension. `doMobSpawning` doesn't stop spawners.
- **Where:** each attempt lands at the spawner plus a difference of two random numbers times the spawn range on X and Z, so the spread is triangular. The feet height is 1 below, level or 1 above, a third each.
- **Checks, in order:**
  1. The spawn box must be free of blocks and colliding entities.
  2. The mob's spawn rules apply, or the spawner's stored light rule.
  3. The count of the exact type in the block grown by the spawn range must be below the limit. At the limit the timer resets at once.
  4. The new mob's body must hold no liquid and no blocking entity.
- **Timer:** it resets only after something spawned. Otherwise the spawner tries again on the next tick.

The owner chose a click on a spawner plus the existing nearest-spawner scan, attempt odds, and a spot that runs several spawners at once.

Some engine checks are not safe to call as an observer. Asking a mob's own `checkSpawnRules` needs a created entity, whose constructor can touch the world. The light rolls would draw from the level's random source.

## Decision

- **Exact odds, not samples.** `server.SpawnerAreaScan` checks each column of each feet height in reach.
  - **Cutting:** `SpawnerFit.cuts` splits each block wherever the new mob's spawn box or body would meet a block edge or a nearby entity's box. Partial shapes are cut into quarters.
  - **Weighting:** pure `dev.observatory.spawner.AttemptSpread` weights each piece by the triangular spread.
  - **Light rolls:** `LightOdds` counts the light rolls at their real odds.
- **Rules copied per mob.**
  - `SpawnerRules` copies the vanilla rules for zombie, skeleton, spider, cave spider, blaze, silverfish and magma cube. It also copies the stored light rule.
  - Any other mob, or a spawner with extra entity data, shows where its body fits and reads **rules not modelled**. Spawners with fixed spawn positions aren't drawn.
- **Count box.** `SpawnerCount` counts by exact type in the engine's box, and reports whether the class also matched, so a modded mob can say it may differ.
- **Player range and several spawners.** Pure `ActivationCoverage` works out, for the spawners found near the viewer, which feet spots run the most at once. It uses the strict range and a whole-block feet height.
- **Parity.** A GameTest replays 20,000 attempts through the game's own `noCollision`, spawn rules and obstruction checks in a sealed room with blocks, water, a boat, a mob and light. The checked shares must agree within 0.012. The same test compares the timer, the next mob, game time and nearby entities before and after the check. Further GameTests cover picking, nearby sites, an uninitialized spawner (no spawn entry created), unloaded terrain (no chunk loaded), and that vanilla mob types keep their own class.
- **Protocol 16, schema 1.**
  - **Query:** unchanged from protocol 15: it may carry the `WorldTarget` chosen by ADR 0028, only for the spawner layer.
  - **Snapshot:** the spawner view carries an optional check. The legacy World tiles are rebuilt from the check on both ends rather than sent twice, and the encoder refuses tiles that don't match.
  - **JSON:** schema 1 only gains fields.
  - **Identifiers:** payloads stay `query_v8` and `snapshot_v8`.
- **Client.**
  - **Picking:** ADR 0028's Nearby rows and Inspect-mode click choose the spawner. Clicking a trial spawner says it isn't covered.
  - **Controls:** **Feet** picks the height. **Space**, **Count box** and **Player range** toggle each part.
  - **Readouts:** the crosshair readout gives a column's three heights. A live line gives your distance and how many spawners your spot runs.
  - **Text:** wording lives in `SpawnerText`, drawing in `SpawnerOverlay` and state in `SpawnerClient`.

## Consequences

- The odds are exact for the vanilla rules on the blocks, light, mobs and players at the time of the check. They are an estimate of a running spawner, not a measurement. The panel labels rates as estimates.
- `SpawnerAreaScan`, `SpawnerFit`, `SpawnerRules` and `SpawnerCount` copy engine code. Each Minecraft or NeoForge update needs the spawner parity GameTest and a review of `BaseSpawner`, `SpawnPlacements`, `Monster`, `Silverfish`, `Blaze`, `MagmaCube` and `PathfinderMob.getWalkTargetValue`.
- Trial spawners, modded spawner blocks and modded spawn rules are not modelled. Adding one means a reviewed rule and a parity test.
- A browser map layer and checks against real spawns over time wait for gate 62.
