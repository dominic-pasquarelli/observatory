---
title: Mob inspection and enclosure playtest
status: living
updated: 2026-11-27
---

# Mob inspection and enclosure playtest

Use an animal inside a closed pen to check both what it is trying to do now and where it could walk if the gates opened. See [NEXT](NEXT.md) for the latest validation and [onboarding](ONBOARDING.md) for installation.

1. Press **O** or enter `/observatory`. Choose **Livestock** in **Nearby**, select the animal and press **Inspect** or Enter. You can also press **I** in the world and left-click a mob to select it.
2. Look at the live path, movement goal and target in **Inspector**. Enable **Move targets** in **Overlays** to see the selected mob's target in the world. Let the animal move for a while to observe several choices.
3. Keep the gates closed and run **Scan terrain**. Check whether the estimated connected area already extends beyond the pen. Look for gaps beside the gate, short drops and paths around the end of a barrier.
4. Run **Compare open gates** on the same animal. The scan compares current collision geometry with a hypothetical version of the loaded area in which fence gates are open. Cyan tiles mark additional connected surfaces found in that comparison. Check whether they lead onto the route you want the animal to use or into a wider area you meant to keep closed.
5. If you leave a raised path and excavate beside it, scan again from inside the pen and from other parts of the path. Check where the colored area extends down into a shallow cut or around either end. Keep live paths visible while you watch the animal use the changed terrain.

## Reading the result

| Display | Meaning |
| --- | --- |
| Live path | The active navigation route reported by Minecraft. The route may end short of the requested target. |
| Magenta target | A remembered walk target, the active navigation request's destination or a current attack target. An idle mob may have no target. |
| Green | Surfaces that connect under the current collision estimate. |
| Cyan | Additional surfaces that connect in the hypothetical open-gate pass. |
| Red or amber | Blocked frontiers or areas the scan could not resolve. |
| Blue outline | The scan bounds. |

The **Livestock** filter includes ground animals, including some pets. Swimming and flying mobs can also appear in **Nearby**. The terrain estimate uses the selected grounded mob's width and height. It checks horizontal steps and rises or drops of up to one block. It handles full supporting blocks and flat lowered surfaces such as dirt paths and farmland. Slabs, stairs, deeper drops, hazards and moving contraptions require an in-game check.

The scan reads loaded terrain within a radius of up to 24 blocks and records up to 4,096 tiles. Both passes share sampled block states and use the same bounds. The comparison treats all encountered closed vanilla fence gates as open in its collision calculation. The gate count describes gate centers the scan found newly connected. Check the scan status before judging an enclosure. An incomplete pass can leave some routes unresolved or prevent a gate comparison.

The scan shows where an animal may have room to walk. Its AI still chooses where to go. Watching several live routes after a terrain edit is the way to see whether an animal actually tends to use a path. A trench may limit walking access and still allow a mob to fall, jump, swim, get pushed, or follow a route handled by another mod. Test the actual mob and gate before applying the layout to the playthrough.

The villager schedule and remembered bed, job and meeting-point tools are covered in [Villager tools](VILLAGER_TOOLS.md).
