---
title: Spawner check
status: living
updated: 2026-12-13
---

# Spawner check

The **spawner check** shows how a placed monster spawner (the dungeon kind, not a trial spawner) behaves where it stands:

- **Space:** every block its random attempts can land in, at all three feet heights, colored by whether a mob can spawn there and, if not, what stops it.
- **Count box:** where mobs of its kind count against its nearby limit, with the mobs counted, so you can see what to clear for it to spawn again.
- **Player range:** where you keep it running, drawn where the range meets your feet height. With several spawners nearby, the columns where one standing spot runs the most of them.
- **Attempt odds:** the share of attempts that would spawn a mob, and what that means for mobs per minute, labelled as an estimate.

[Decision](decisions/0032-spawner-check.md)

This is a **rules check**: it applies the vanilla 1.21.1 rules to the blocks, light, mobs and players as they are when you check. It doesn't watch the spawner over time. Mobs whose spawn rules aren't modelled show where their body fits, and say so.

## Check a spawner

1. Double-click its row in **Nearby** (choose **Spawners** to list only spawners), or left-click the spawner in Inspect mode. The **World** tab opens on **Mob spawner** and checks that spawner. Or choose **World → Mob spawner** and press **Scan area** to check the nearest loaded spawner within your inspection radius.
2. The check usually finishes within a second. **Refresh** checks the same spawner again; choosing another spawner checks that one, and choosing another layer or **Clear** forgets it. If the chosen block can't be checked, the tab says why instead of checking another spawner. Nearby rows and their states are described under [placed monster spawners](FARM_DIAGNOSTICS.md#placed-monster-spawners).
3. Read the details in the tab, then close the panel to see the check in the world. Aim at a column to read all three feet heights in it. While **Player range** is on, a line under the crosshair readout gives your distance to the spawner and how many of the nearby spawners your spot runs.
4. **Feet** shows all three heights, or one: 1 below the spawner, level with it, or 1 above. **Space**, **Count box** and **Player range** show or hide each part.

Clicking a trial spawner says it isn't covered; trial spawners follow different rules.

## What is drawn

| Part | Drawn in the world |
| --- | --- |
| **Space** | A tile on each block attempts can land in, at the feet height it stands for. The amber box is the attempt volume. |
| **Count box** | A pink box where mobs of the spawner's kind count against its limit, and a pink box around each mob counted. |
| **Player range** | The violet sphere where a player keeps the spawner running, and the circle where it meets your feet height (it follows you). Other spawners found nearby get a violet outline and their own circle. Cyan tiles at your feet height mark the columns that run the most of them, and a cyan pin marks the nearest such spot to where you stood when the check arrived. |

Tile colors:

| Color | Meaning |
| --- | --- |
| Green | **Spawns**: every attempt here passes. |
| Yellow-green | **Spawns sometimes**: some attempt positions fit, or the light rolls pass only sometimes. Fainter means less often. |
| Red | **Blocked by blocks**: the new mob's spawn box would hit blocks. Faint, as it is often inside the floor. |
| Purple | **Blocked by a boat, minecart or shulker**. |
| Pink | **Blocked by a mob or player** standing where the new mob's body would be. |
| Teal | **Blocked by liquid** inside the new mob's body. |
| Blue | **Too bright**, or another spawn rule fails: Peaceful, a spawner's stored light rule, or a player within 5 blocks of a silverfish spawner. |
| Grey | **Body fits; rules not modelled**. |
| Amber | **Unknown**: unloaded, outside your inspection radius, or light not yet settled. |

## How a spawner spawns

When its timer reaches 0, a spawner with a player in range makes up to **Spawn count** attempts (4 by default) in one tick:

1. **Where:** each attempt picks a position up to **Spawn range** blocks (4 by default) out on X and Z, as the difference of two random numbers, so attempts cluster near the spawner's column and thin out toward the edge. The feet height is 1 below, level with, or 1 above the spawner, each a third of the time.
2. **Fit:** the mob's spawn box must not hit blocks, boats, minecarts or shulkers. A magma cube's spawn box is four times its size.
3. **Rules:** the mob's own spawn rules, or a stored light rule that replaces them.
4. **Count:** mobs of the same kind touching the **count box**, the spawner block grown by the spawn range in every direction (a 9 × 9 × 9 box by default). If there are already **Max nearby** (6 by default), the cycle ends at once and the timer starts again.
5. **Room:** no liquid in the new mob's body, and no mob or player standing where it would be.

If at least one mob spawned, the timer restarts at a random delay from **Min delay** to just under **Max delay** (200 to 799 ticks by default). If none did, the spawner tries again on the next tick. So low odds mostly mean fewer mobs per cycle, not fewer cycles.

The spawner runs only while a living player who isn't a spectator stands with their feet strictly closer than the **player range** (16 by default) to the middle of the spawner block, in any direction. A spawner with a negative range runs whenever any such player is in the dimension. The `doMobSpawning` rule doesn't stop spawners.

### Spawn rules modelled

| Mob | Rules |
| --- | --- |
| Zombie, skeleton, spider, cave spider | Not Peaceful. Block light no higher than the dimension's limit (0 in the overworld), a sky light roll, and a light roll (0 to 7 in the overworld). Then raw light of 11 or less, since the mob must be willing to walk there. |
| Blaze | Not Peaceful, any light to place, then raw light of 11 or less. A lit nether fortress room can stop a blaze spawner. |
| Silverfish | Not Peaceful, and no player (other than in creative or spectator mode) within 5 blocks of the position. Raw light of 11 or less, unless the block below is stone it can infest. |
| Magma cube | Not Peaceful. Any light. |
| Stored light rule | When the spawner stores its own block and sky light ranges, those replace the mob's rules. |

Any other mob, or a spawner storing extra data for its mob, shows where its body fits and reads **rules not modelled**. Spawners storing fixed spawn positions aren't drawn.

## What the result means

- **Attempts that spawn:** the share of all attempts that would spawn a mob, from the blocks, light, mobs and players at the time of the check. It counts the light rolls as their real odds. It ignores the count limit, which the details give separately.
- **Body fits:** the share whose body fits, whatever the rules. **Unknown** is the share landing on unknown blocks or beyond the 24 blocks drawn.
- **Mobs per cycle and per minute:** what those odds give with the spawner's attempts and delays, while it runs and stays under the limit. An estimate, not a measurement.
- **Counted in the box:** mobs of the spawner's kind touching the count box now. At the limit, the tab says so: clear mobs of that kind out of the pink box. Vanilla mobs are counted by type, which matches the game's count; a modded mob is counted by type and by class, and may differ.
- **Running or idle:** whether any player kept the spawner running when it was checked. The line under the crosshair uses your exact position as you move.
- **Best spot:** among the spawners found nearby (up to 16 listed, nearest the checked one first), the most one standing spot runs at once, the feet heights where that works, and the nearest such spot to where you stood. Spots are block centres with your feet on a whole block, as when standing on a full block.

The odds are exact for the rules on the blocks as they stand, not sampled. Each block is cut wherever the new mob's body would meet a block edge or an entity's box, and each piece weighted by how often attempts land in it. A GameTest replays 20,000 attempts through the game's own checks and agrees within their sampling noise. Blocks with partial shapes, such as slabs and fences, are cut into quarters and may be off by a little.

## Limits and side effects

- The check reads only loaded chunks within your inspection radius and loads or generates nothing. Parts outside show as unknown.
- It changes nothing: no mob is created, the spawner's timer and next mob stay as they were, and no random number is drawn from the world. A GameTest compares them, the game time and the entities around before and after.
- Light, mobs and players change. **Refresh** to check again.
- Spawn rules from mods, mods that change spawners, and modded spawner blocks are not modelled; modded spawner blocks aren't found at all. Mob types with the same class as another type are counted by type.
- It needs the server half of Observatory and the same permission as other server inspections. It uses protocol 16, so clients and servers must both run alpha.53 or later. [Server settings](ONBOARDING.md#inspector-controls-and-server-settings)
- JSON exports keep the World layer's tile codes and add the check under the spawner. Java callers pick a spawner with `ObservatoryPanel.checkSpawner(block)` ([client API](CLIENT_API.md)). There is no browser map layer yet. They are listed in [NEXT](NEXT.md#deferred-work-and-recall).
