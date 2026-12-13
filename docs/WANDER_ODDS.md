---
title: Wander odds
status: living
updated: 2026-12-13
---

# Wander odds

**Wander odds** show where a mob's random wandering is likely to take it. For the selected mob, heat tiles on the ground show each spot's chance of being picked as its next random stroll target. Further layers show the same chance averaged over the whole area it can walk to, and the extra route cost of each block. Use it to see why animals bunch up in one corner of a pen, or why villagers drift toward one part of a village. [Decision](decisions/0026-wander-odds.md)

This is a **rules check**: it works out the exact odds the vanilla 1.21.1 rules give on the blocks as they stand. It doesn't record where the mob went, and it doesn't replay the mob over time. Mobs whose wandering a mod changes show as not modelled.

## Check a mob

1. Select a mob: left-click it in Inspect mode, or pick it in **Nearby**. Then choose **Wander odds** at the bottom of the **Inspector**. In the **Village** tab, **Wander** checks the selected villager. In the **Enclosure** tab, **Wander** checks the highlighted animal. Both open the **Inspector**. [Shortcuts](ONBOARDING.md#inspector-controls-and-server-settings)
2. Wait while the server maps where the mob can walk and samples its random draws. The title shows progress; a check usually takes a second or two.
3. Read the result at the top of the **Inspector** details. Close the panel to see the heat tiles in the world. They stay until you press **Clear wander** or check another mob.
4. In **Overlays**, **Wander heat** switches between **Next pick**, **Area pull**, **Path cost** and **Off**. **Reach marks** shows or hides the outlines.
5. A new check can start at most every three seconds per player. A result expires after five minutes, or once the mob leaves your inspection radius.

| Layer | Drawn in the world |
| --- | --- |
| **Next pick** | Each spot's chance of being the mob's next random stroll target, from the block it stood in when checked. |
| **Area pull** | Each spot's chance of being picked, averaged over every standing spot the mob can walk to in the checked box, as if it could be anywhere there. It shows which spots draw wanders from all over the area. |
| **Path cost** | The extra cost the mob's route search adds for standing on each spot, from pale yellow to red. Water and danger next to fire cost 8 for most mobs. |
| **Reach marks** | A red outline on a spot it can be sent to but can't walk to: it heads there and stops short. An amber outline where that is unknown. |

Both odds layers compare each spot with an **even share**: the chance it would have if every spot the mob can pick were equally likely. A spot about even is drawn faint white. A likelier spot is magenta, strongest at 8 times an even share or more. A less likely spot is blue, strongest at an eighth or less. On flat, open ground most tiles are faint, because the odds there are close to even.

A white box marks the block the mob stood in when checked. The next-pick odds start from that box, not from where the mob is now.

## Why deep ground draws more wanders

When a vanilla mob strolls at random, it doesn't choose among standing spots evenly. It makes up to ten random draws in a box around itself; for a villager or a cow that box is 21 blocks across and 15 high. It then keeps the best draw by its own score:

1. A draw counts only if the block under the drawn point is a full, opaque block such as stone or dirt. Glass, leaves, slabs and stairs don't count.
2. If the drawn point is inside the ground, it moves up until it is out of solid blocks. Every draw that lands inside a column of ground therefore ends up on the spot on top of it.
3. The result is dropped if it is in water, or on a block with an extra route cost.
4. Of the draws left, the mob keeps the one its score prefers. A cow keeps a draw on grass over others, then the brightest. A zombie keeps the darkest. A villager scores every spot the same, so its first usable draw wins.

Take a floating pillar of 7 blocks and a floating one-block ledge, both within the draw box. A draw at the spot on top of the pillar counts, and so does a draw inside any of the top 6 pillar blocks, since each has a solid block under it and moves up to the top: 7 draws in all. Only the bottom block, with air under it, misses out. On the ledge only the draw at the spot itself counts, because a draw inside the ledge block has air under it. So the pillar top is 7 times as likely to be picked. A GameTest builds exactly this with a 5-block pillar and finds 5 times. Ground that goes deeper collects more still, down to the bottom of the draw box. The same effect pulls mobs toward hills and raised floors with solid ground under them, and away from thin platforms, slabs over air and bridges.

The plain random stroll, used by some mobs, doesn't move draws up, so only draws that land on a standing spot count, and the depth of ground doesn't matter.

## What the result means

- **Next pick**: the chance of each spot being the target of the mob's next random stroll, if its next action is one. **Stays put** is the chance that all ten draws fail, so it doesn't stroll this time. The odds of every spot plus the chance it stays put add up to one.
- **Area pull**: each spot's next-pick chance averaged over every standing spot the mob can walk to in the checked box. A spot with a high pull draws wanders from all over the area. It is not where the mob spends its time: how long it stays, and its other behaviours, aren't part of it.
- **Path cost**: the route search's extra cost per standing spot, as the mob's own walking rules give it. A wander pick never lands on a spot with a cost; the cost only steers routes around it.
- **Unreachable**: the share of next picks that land on spots the mob can't walk to. It walks toward them and stops short.

The odds are exact for the rules, not estimated by sampling: the server checks every draw in the box once and works out the best-of-ten chance for each spot.

### Which wandering is modelled

| Mob | Wandering modelled |
| --- | --- |
| Villagers inside a village | Free stroll: 21 × 15 × 21 box. At work near its workstation, or at a meeting near the bell, the stroll near that place: 17 × 13 × 17 box. The area pull always uses the free stroll. |
| Cows, sheep, pigs, chickens, horses and other animals with the stroll that avoids water | 21 × 15 × 21 box, including its small chance (1 in 1,000 for most) of using the plain stroll instead. In water the box is 31 blocks across until it gets out, and if none of those draws work it draws again with the plain stroll. |
| Zombies, skeletons, creepers, endermen and other monsters with the same stroll | As above, preferring dark spots. |
| Polar bears, pillagers and vindicators, which use the plain random stroll | Only draws on a standing spot count. |
| Iron golems | Only their strolls anywhere, about 30% of their picks. Their picks toward villagers and workstations aren't drawn, and the panel says so. |
| Spiders and other wall climbers | Picked as ground mobs. Reach isn't marked, as they can climb where walking stops. |

Shown as not modelled, with the reason:

- mobs that fly or swim;
- mobs with a different stroll, or with no stroll goal at all, such as most mobs driven by a brain other than villagers;
- mobs held near a point, as a leash does;
- mobs whose class or score a mod replaces.

For a villager outside a village, or one walking to its workstation or bell, the next pick isn't drawn and the panel says why. The area pull is still shown.

## How the check works

- **Walk area:** a flood from the mob over the blocks with its own walking rules, within the checked box. That box reaches up to 24 blocks out on each side (less if the server's `maxRadius` is smaller), 12 down and 12 up, and covers up to 32,768 standing spots. The box is where the check stops, not how far the mob wanders.
- **Draws:** for each block in reach, the server works out what a draw there becomes: kept, moved up to a surface, or dropped. It uses a copy of the engine's checks, with the mob's score for each result. GameTests compare the copy with the engine's own random-position code, draw by draw, for a villager, a cow and a creeper.
- **Odds:** on a worker thread, the chance of each spot being the best of ten draws, then the same averaged over the walk area. The worker reads only an immutable copy of the samples.

  For a spot t, let p be the chance that one draw lands on t. Let A be the chance that one draw lands on a spot that scores lower than t or finds nothing, and B the same for scoring no higher than t. Ties go to the earlier draw. The chance t is picked is p × (B⁹ + A·B⁸ + … + A⁹).
- **Not modelled:** how often a mob strolls, its other goals and behaviours (following, breeding, panicking, being tempted, a villager walking to someone it looks at), other mobs and players pushing it, block changes, and time.

## Limits and side effects

- The check reads only loaded data and loads or generates no chunks. A draw that lands in an unloaded chunk counts as finding nothing, and the panel says what share of draws did.
- It changes no block, mob, path, AI goal, memory or game time, and it doesn't write the server's shared path type cache. A GameTest compares saved data, the mob's navigation, the time and the loaded chunks before and after a check.
- It needs the server half of Observatory and the same permission as other server inspections. The mob must be within your inspection radius. [Server settings](ONBOARDING.md#inspector-controls-and-server-settings)
- Mapping and sampling run on the server thread in small slices, within the tick budget shared with other inspections.
- The result draws up to 6,144 spots, those with the highest odds, and up to 8 notes. A note says when spots were left out.
- The check arrived with protocol 14 in alpha.48. Client and server must run builds with the same protocol. [Compatibility](COMPATIBILITY.md)

There is no Java SDK call or browser map layer for wander odds yet. They are listed in [NEXT](NEXT.md#deferred-work-and-recall).
