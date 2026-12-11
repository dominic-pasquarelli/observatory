---
title: Bee check
status: living
updated: 2026-12-11
---

# Bee check

The **Bees** tab checks the space around a beehive or bee nest. It shows where the bees can fly from the hive, the flowers and hazards they can reach, and a model of the bees over a few in-game days: where they spend time, where they get lost, and where they die. Use it to design an outdoor apiary that keeps its bees. [Decision](decisions/0024-bee-check.md)

The check covers vanilla bees, beehives and bee nests in Minecraft 1.21.1. Hives and bees from other mods are listed but not modelled, and the panel says so.

## Check a hive

1. Turn on Inspect (**Toggle mob inspection**) and left-click a beehive or bee nest. The panel opens on **Bees**. You can also open **Bees** and use **Pick hive**. [Shortcuts](ONBOARDING.md#inspector-controls-and-server-settings)
2. Wait while the server reads the terrain and then models the bees. The title shows progress. A check usually takes a few seconds.
3. Read the title, the summary under it and the details. Close the panel to look at the overlay in the world. It stays drawn until you press **Clear**.
4. Choose **Bees seen now** to model the bees that live here now, or **Full hives** to model every hive full of new bees. **Full hives** is the one to use for a new build, or for a hive whose bees have already gone.
5. Change the build and press **Rescan**. A new check can start at most every five seconds per player. A result expires after five minutes, or once you move so far that the hive leaves your inspection radius.

The seven layer buttons show or hide each part of the overlay:

| Layer | Drawn in the world |
| --- | --- |
| **Reach** | Ground tiles under the airspace a bee can fly to from a hive front, in green. Orange tiles are unloaded or not ticking: the check can't see there. |
| **Heat** | Where modelled bees spent their time outside, from violet (rarely) to yellow (often). Each step of color is half as much time as the next. |
| **Flowers** | Flowers bees can reach. Flowers no modelled bee pollinated are dimmer. |
| **Hazards** | Wither roses, cactus, fire and lit campfires, lava and powder snow next to airspace bees can reach. |
| **Rings** | A white circle at 22 blocks, past which a wandering bee turns back toward its hive, and an orange-red circle at 32 blocks, where it forgets its hive. |
| **Losses** | Pins where modelled bees forgot their hive, found no way home or flew out of the checked area, and crosses where they died. |
| **Trails** | The paths of a few bees from the first model run. |

The clicked hive is outlined in mint and other hives in light grey. A hive outline is red when its front is blocked and orange when fire touches it. The panel's details end with a color legend.

## What the result means

The details separate two kinds of finding:

- **Now:** what the server sees in the world at the moment, such as a blocked hive front, fire under a hive, more bees than hive spaces, a reachable wither rose, or no reachable flowers.
- **Model:** what happened in the model runs, such as bees forgetting their hive while visiting flowers, a full hive turning bees away, or bees that couldn't find a route home. The model's numbers are estimates from a few runs, not a recording and not a promise.

The model summary reads like **Model · 8 runs × 3 bees: 23 of 24 home after 3 days · 1 died**. Its counts add up every run, so 24 is 8 runs of 3 bees. **Lost** counts bees that are homeless at the end or that left the checked area. The details list how often bees forgot their hive, failed to find a route home or were turned away by a full hive, the share of their time outside spent more than 32 blocks from home or at night, and how many pollinations and honey deliveries there were.

### Why bees go missing

In Minecraft 1.21.1 a bee:

- forgets its hive when it is 32 blocks or more away from it, then looks for any hive with space within 20 blocks;
- wanders back toward its hive once it is more than 22 blocks away, and heads home at night, in rain, or once it has nectar or has been out long enough;
- forgets a hive it reaches when the hive is full, or when its route search fails or the trip takes too long. A route home that needs a long detour around a wall often fails even though a way exists, because the search gives up after a fixed number of steps;
- pollinates flowers within a few blocks and then returns to the one it remembers, even if that flower is far from home;
- is hurt by wither roses on every visit (except on Peaceful), by water after a second underwater, and by fire, lava and cactus. Its route search avoids powder snow.

The **Model** findings name the cause that mattered most and what to change: keep flowers within about 22 blocks of the hive, avoid flowers just past 32 blocks, open up the space around the hive, add a hive for every three bees, and keep wither roses out of reach.

### How the check works

- **Survey:** the server reads a box around the clicked hive, up to 48 blocks across in each direction (less if the server's `maxRadius` is smaller), 16 blocks down and 24 blocks up. The box is a limit of the check, not a limit on how far a bee can fly. Bees that leave it are counted as **left the area**, and what happens to them there is not modelled.
- **Hives and bees:** the check reads every hive in the box with its bees, honey level and facing, and the bees flying near it with their hive, nectar and health. It never opens a hive, releases a bee or changes a bee's memory.
- **Flight rules:** reachable airspace follows Minecraft's own flying path rules for bees, worked out for each block of the copy, with the costs a loaded bee's own path settings give to water, fences, fire and other blocks. GameTests compare the copied rules, routes and random wander targets with the engine.
- **The model:** a background thread replays the vanilla bee goals over a copy of the terrain for 3 days, 2 to 8 times with different random seeds. Bees fly along the engine's routes at a steady speed. The model assumes clear weather and that time passes normally.
- **Randomness:** every check uses new seeds, so two rescans of the same build differ a little. The spread can be large: three checks of the same hive of three bees in a test world lost 1 to 3 of 24 modelled bees to a wither rose and counted 30, 46 and 92 honey deliveries. Compare layouts by clear differences, and rescan a few times before trusting one.
- **Not modelled:** players, other mobs, breeding, anger, weather changes, healing, freezing in powder snow, crops bees grow, block changes during the run, and exact flight physics. The model is a tool for comparing layouts, not a prediction of a particular bee.

Unloaded or non-ticking chunks count as unknown, and bees that fly into them count as leaving. If it is raining, the note says bees stay home in rain.

## Limits and side effects

- The check reads only loaded terrain and loads or generates no chunks. It changes no block, hive, bee, path or game time. A GameTest compares the hive, the bee and the world before and after a check.
- It needs the server half of Observatory and the same permission as other server inspections. The hive must be within your inspection radius. [Server settings](ONBOARDING.md#inspector-controls-and-server-settings)
- Each server runs at most one bee model at a time, with up to four waiting. When the queue is full the panel asks you to try again shortly. A check stops at 30 seconds: the summary then says the model stopped early, or the panel says the check took too long.
- The result shows up to 16 hives, 48 bees, 1,024 markers and 4 trails. The note says when flowers, hazards or bees were left out.
- The check uses protocol 12, so clients and servers must both run alpha.46 or later.

There is no Java SDK call or browser map layer for bees yet. They are listed in [NEXT](NEXT.md#deferred-work-and-recall).
