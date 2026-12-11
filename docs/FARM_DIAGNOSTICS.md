---
title: Farm diagnostics
status: living
updated: 2026-11-28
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

Placed spawners have their own check: where attempts can land and what stops them, the box where mobs count against the limit, the player range, and the spot that runs the most nearby spawners. [Spawner check](SPAWNERS.md)

## Horse breeding

Select a vanilla horse in **Nearby** and open **Inspector**. The panel shows base maximum health in HP and the raw movement speed and jump strength attributes. It also shows readiness conditions such as age, recovery cooldown, taming, health, mounting, and whether breeding food is still required.

Use **Choose mate** to cycle other reported adult vanilla horses. Shift-click cycles in reverse. For each trait, the panel estimates the possible foal range and the chance that trait exceeds the higher parent value. The probabilities are per trait. They describe the vanilla inheritance formula for the observed pair even when one horse is still waiting to breed. Donkeys, mules, and custom horse behavior are outside the estimate. Comparing horses leaves both animals and the game's random state unchanged.

To find a suggested pair across a pen, use the goal controls in [Enclosure](MOB_TERRAIN.md#inspect-a-pen). The roster comparison ranks pairs by expected attributes, while **Choose mate** gives detailed trait probabilities for a pair you pick.

## Allay duplication

Select an allay to see its live dance and duplication state in **Inspector**. The countdown uses the allay's active ticks. A fresh cooldown is 6,000 ticks, about five minutes at 20 ticks per second while it keeps ticking. A ready, dancing allay can duplicate when offered an amethyst shard.

**World → Structure borders** highlights recorded allay generation pieces in pillager outposts and woodland mansions. The outline identifies a stored cage or room associated with vanilla world generation. Check the actual room for current occupants. Custom templates, unavailable pieces, and the structure scan cap can limit what the overlay shows.
