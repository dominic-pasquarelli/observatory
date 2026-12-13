---
title: Farm diagnostics
status: living
updated: 2026-12-13
---

# Farm diagnostics

Use the **World** tab to check individual spawn cells in loaded terrain. Use **Inspector** to examine a selected horse or allay. These checks use Minecraft Java 1.21.1 rules and the server's current observations. See [NEXT](NEXT.md) for verification and [World controls](ONBOARDING.md#world-overlay-controls) for scan controls.

## Natural spawn layers

Open **World**, choose a layer, set the **Y** offset, and click **Scan area**. The sampled plane uses the mob's feet height. An unloaded chunk or unavailable referenced structure start leaves affected results unknown. After editing the farm, click **Refresh** next to the affected space to sample it again.

| Layer | Checks |
| --- | --- |
| **Guardian spawn** | Monument spawn list and bounds, water at the feet and below, overhead clearance, and sky exposure. The rare candidate color means the cell passed the checked conditions and has exposed sky. The vanilla sky check passes one in 20 times for those cells. |
| **Pillager outpost** | Outpost spawn list and bounds, floor and clearance, and block light up to 8. Patrols and raids use separate spawn rules. |
| **Cow spawn** | Loaded biome or structure spawn list, tagged pasture floor, support and clearance, and raw light above 8 before time-of-day sky darkening. Other passive species have their own conditions. |

Check the legend for placement, light or spawn-list blockers, source boundaries, and unknown data. With the panel closed and the overlay visible, aim at a block in the sampled column to see the slice height and result in the HUD. Player distance, spawn attempts, random rolls, mob caps, nearby entities, and modded hooks can change actual spawn outcomes.

## Placed monster spawners

There are three ways to check a vanilla spawner block:

- **Nearby:** loaded spawners within the overlay radius are listed with the mobs. Choose **Spawners** in the category filter to list only them. Select a row and use **Inspect**, press Enter, or double-click it.
- **Pick in world:** in Inspect mode, left-click the spawner block.
- **World → Mob spawner → Scan area:** checks the nearest loaded spawner within inspection range.

The first two check the exact spawner you chose, even when another is nearer, and open **World** on the **Mob spawner** layer. The tab names the chosen spawner's coordinates. **Refresh** checks the same spawner again. **Clear** forgets the choice, so the next **Scan area** takes the nearest one. Scanning another World layer also forgets it.

Each Nearby row shows the mob the spawner makes next, your distance, the spawner's coordinates and one of these states:

| Row state | Meaning |
| --- | --- |
| **Active · next attempt in N ticks** | A player is within the activation range. The timer only counts down while one is. An attempt can still fail, so this isn't a promised spawn. |
| **Active · timer resetting** | A player is in range and the spawner is about to pick a new delay. |
| **Waiting for a player within R blocks** | No player is within the spawner's activation range of R blocks. |

A row reads **Spawner · mob type unavailable** when the next entry stores no mob type, as in a spawner that has never been configured. Rows update with each snapshot, about once a second. A snapshot carries the nearest 32 spawners; past that, or when a chunk holds more than 256 block entities, the count line adds **more spawners nearby than listed**. Rows need server data: the [client view](COMPATIBILITY.md#session-capabilities) has none. Spawners can't be pinned.

If the chosen block can't be checked, the tab shows why instead of checking a different spawner. The reasons are: the block is in another dimension, it is outside the inspection radius, its chunk isn't loaded, or it is no longer an ordinary monster spawner.

In the spawner check, **Y 0** is the spawner's block height. Normal randomized attempts span **Y −1**, **Y 0**, and **Y +1**. The scan samples up to 24 blocks horizontally from the spawner, subject to the inspection radius and its configured range. If fixed spawn positions are stored, the scan leaves the geometry unknown.

The panel shows the stored next mob type, player activation range, delay and reset range, attempts per cycle, and nearby limit. The nearby count is available for ordinary zombies, skeletons, spiders, cave spiders, and blazes when the count volume is loaded and within inspection range. Use these readings to distinguish an inactive spawner or a saturated local population from a blocked cell.

The tile legend and aimed HUD readout report block, fluid, entity, and supported light or spawn-rule checks. Candidates refer to representative positions within each cell. Vanilla attempts can use fractional positions, and custom mobs or rules can add requirements. The standard blaze check can pass at light levels that block an ordinary zombie. Placed spawners use their player activation check independently of `doMobSpawning`. Refresh to capture changed terrain, players, or mobs. Trial spawners, minecart spawners and modded spawner types are outside this layer and are not listed in Nearby.

## Horse breeding

Select a vanilla horse in **Nearby** and open **Inspector**. The panel shows base maximum health in HP and the raw movement speed and jump strength attributes. It also shows readiness conditions such as age, recovery cooldown, taming, health, mounting, and whether breeding food is still required.

Use **Choose mate** to cycle other reported adult vanilla horses. Shift-click cycles in reverse. For each trait, the panel estimates the possible foal range and the chance that trait exceeds the higher parent value. The probabilities are per trait. They describe the vanilla inheritance formula for the observed pair even when one horse is still waiting to breed. Donkeys, mules, and custom horse behavior are outside the estimate. Comparing horses leaves both animals and the game's random state unchanged.

To find a suggested pair across a pen, use the goal controls in [Enclosure](MOB_TERRAIN.md#inspect-a-pen). The roster comparison ranks pairs by expected attributes, while **Choose mate** gives detailed trait probabilities for a pair you pick.

## Allay duplication

Select an allay to see its live dance and duplication state in **Inspector**. The countdown uses the allay's active ticks. A fresh cooldown is 6,000 ticks, about five minutes at 20 ticks per second while it keeps ticking. A ready, dancing allay can duplicate when offered an amethyst shard.

**World → Structure borders** highlights recorded allay generation pieces in pillager outposts and woodland mansions. The outline identifies a stored cage or room associated with vanilla world generation. Check the actual room for current occupants. Custom templates, unavailable pieces, and the structure scan cap can limit what the overlay shows.
