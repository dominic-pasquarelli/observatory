---
title: Mob inspection and enclosure playtest
status: living
updated: 2026-12-13
---

# Mob inspection and enclosure playtest

Use **Enclosure** to find animals in a pen and compare horse pairs. Use an individual animal's **Inspector** for what that animal is trying to do and where it could walk if the gates opened. See [NEXT](NEXT.md) for the latest validation and [onboarding](ONBOARDING.md) for installation.

## Inspect a pen

1. Use **Toggle mob inspection** and left-click a fence, wall, or closed fence gate. You can also open **Enclosure** and use **Pick fence**. Either side works when the boundary adjoins one closed pen. [Shortcuts](ONBOARDING.md#inspector-controls-and-server-settings)
2. Check the pen's status, the line under it and the outlined edges in the world. Hover the status for the full explanation and a line for each species inside. For a shared fence between two closed pens, click the face adjoining the intended pen. Click an edge from inside that pen if both sides are possible and the top face is ambiguous.
3. Select an animal and press **Locate** to return to the world with a gold marker that follows the animal while it is visible to the client. Reopen **Enclosure** and press **Hide marker** to remove it. Double-click a roster row or use **Inspect** to see that animal's details.
4. With eligible horses in the pen, choose **Balanced**, **Health**, **Speed**, or **Jump**, then use **Highlight pair** to outline the suggested horses in pink. The recommendation shows whether to feed one or both horses. **Hide pair** removes the pink markers and leaves the individually located animal marked.
5. Use **Rescan** after changing a gate, moving animals, or feeding horses. **Clear** hides the enclosure and all its markers.

**Enclosure** puts the pen and its markers in view. Reopen **World** to see the previous world layer while its sample is still current.

### How the pen is judged

**Enclosure** traces the pen with the walking rules of an animal that lives there: Minecraft 1.21.1's own ground pathfinding for that mob. The rules include its body width, how high it jumps, how far it will walk down (three blocks for an animal with no target), squeezing between diagonal fence posts for mobs narrower than half a block, open gates and doors, and the blocks its AI avoids. The result covers every route the AI could plan. It doesn't say which way the animal will choose to go.

The scan uses the most common walking species near the clicked boundary. If another species is the majority inside, it checks again with that one. Without a nearby animal it uses the mob you have selected. With neither, it falls back to a fence outline that treats fences, walls, closed gates and full blocks as barriers, and the line under the status says **Fence outline only**.

| Status | Meaning |
| --- | --- |
| **Closed enclosure** | No walking route out, and every edge also stops a pushed or led animal: fences, walls, closed gates, or climbs higher than it can jump. |
| **Closed to wandering** | The AI won't plan a route out, but some edges only stop its path choice. The line under the status names them: rails, hazards such as campfires, berry bushes, cactus and powder snow, drops deeper than it will walk down, or other blocks it avoids. Knockback, a lead, a player, flowing water or a chase can still take an animal across. |
| **Open enclosure** | A walking route leaves the scan area. The note names the most likely way through, such as an open gate or a jump onto a low wall. |
| **Boundary unavailable** | Terrain is unloaded or couldn't be read, or the walkable area is too large to check. |
| **Multiple enclosed sides** | The clicked boundary closes pens on more than one side. Click the face of the pen you mean. |

In the world, mint edges stop movement outright. Orange edges, drawn twice with a raised second line, hold only while the animals wander. For a pen that leaks, a red line shows the shortest way out found and red boxes mark its notable steps. The tallest box marks the step most likely to cross the boundary.

Up to five more species inside are each checked from where one of them stands. If one can walk out, the line under the status says so in red and its route is drawn too. A chicken can leave through a fence corner that holds a cow, for example. Mobs that fly, swim, climb or use amphibious or custom movement, such as frogs, show as not checked, with the reason. Goats also make long jumps of up to five blocks out and up, which walking rules don't cover; their note says so.

A one-block wall or hedge, leaves included, is jumped like any block. Use two blocks or a fence.

The roster lists up to 96 animals and villagers standing in the pen. Each row shows the species, a baby's time until it grows up, breeding cooldown, love mode, and what the animal is doing now. **Target outside** in orange means the place it is walking to lies outside the pen.

The scan reads only loaded terrain, within the inspection radius (up to 24 blocks) of the clicked block across and up and down. It loads no chunks and changes no mob, gate, path or game time. It also leaves alone the path information Minecraft keeps for real navigation. It draws up to 4,096 edge faces. The note says when the outline was cut short.

The suggested pair comes from reported vanilla adult horses that are tamed, healthy, unmounted and off cooldown. The goal ranks expected foal attributes. **Balanced** gives equal weight to health, speed and jump strength on their respective vanilla scales. The marks help locate the animals while you handle breeding in the world. [Horse breeding estimates](FARM_DIAGNOSTICS.md#horse-breeding)

## Track movement and attack targets

Open **Overlays** and choose **All nearby** to show targets for mobs within the configured inspection radius. Lower **Radius** or choose **Selected + pinned** to focus on a few mobs. **Move targets** draws magenta markers. **Attack targets** draws orange links to entities a mob has chosen to attack. Each overlay can be switched independently. Hover a toggle to see the colours it draws. Lines start at the mob as the game draws it, so they follow a walking mob between observations; their far ends update with each observation. While a mob is selected, other mobs' live paths draw fainter.


**Inspector → Movement** shows the exact block of the mob's remembered walk goal or current navigation request when available. The live path can stop short of that block. The combat target can be present at the same time and appears in a separate row.

Wardens report their anger score and stage in **Nearby** and **Inspector**. With server data, the Inspector also shows the active attack target, leading tracked suspect, and remembered disturbance coordinates when available. A Warden can have a suspect before it chooses an attack target. **Client view** can show the anger already synchronized by Minecraft for tracked Wardens.

Endermen show their teleport triggers, your stare, their chase and the blocks they could take in the **Inspector**. **Teleport odds** shows where their teleports land. See [Enderman teleport check](ENDERMEN.md).

## Compare gate access and path design

1. Open Observatory or enter `/observatory`. Choose **Livestock** in **Nearby**, select the animal and press **Inspect** or Enter. You can also use **Toggle mob inspection** in the world and left-click a mob to select it.
2. Look at the live path and movement goal in **Inspector**. Enable **Move targets** in **Overlays** to see the goal block in the world. Let the animal move for a while to observe several choices.
3. Keep the gates closed and run **Scan terrain**. Check whether the estimated connected area already extends beyond the pen. Look for gaps beside the gate, short drops and paths around the end of a barrier.
4. Run **Compare open gates** on the same animal. The scan compares current collision geometry with a hypothetical version of the loaded area in which fence gates are open. Cyan tiles mark additional connected surfaces found in that comparison. Check whether they lead onto the route you want the animal to use or into a wider area you meant to keep closed.
5. If you leave a raised path and excavate beside it, scan again from inside the pen and from other parts of the path. Check where the colored area extends down into a shallow cut or around either end. Keep live paths visible while you watch the animal use the changed terrain.

### Reading the result

| Display | Meaning |
| --- | --- |
| Live path | The active navigation route reported by Minecraft. The route may end short of the requested target. |
| Magenta block | A remembered walk goal or the active navigation request's destination. An idle mob may have no goal. |
| Orange link | An active attack target reported by the mob. |
| Green | Surfaces that connect under the current collision estimate. |
| Cyan | Additional surfaces that connect in the hypothetical open-gate pass. |
| Red or amber | Blocked frontiers or areas the scan could not resolve. |
| Blue outline | The scan bounds. |

The **Livestock** filter includes ground animals, including some pets. Swimming and flying mobs can also appear in **Nearby**. The terrain estimate uses the selected grounded mob's width and height. It checks horizontal steps and rises or drops of up to one block. It handles full supporting blocks and flat lowered surfaces such as dirt paths and farmland. Slabs, stairs, deeper drops, hazards and moving contraptions require an in-game check.

The scan reads loaded terrain within a radius of up to 24 blocks and records up to 4,096 tiles. Both passes share sampled block states and use the same bounds. The comparison treats all encountered closed vanilla fence gates as open in its collision calculation. The gate count describes gate centers the scan found newly connected. Check the scan status before judging an enclosure. An incomplete pass can leave some routes unresolved or prevent a gate comparison.

A finished estimate stays visible for about a minute (1,200 server ticks), including after the animal walks away. Once it has moved more than four blocks, the note starts with the position the estimate was taken from. An unfinished scan stops if the animal moves that far, and is abandoned after 30 seconds. When the server clears an estimate, the panel's status message gives the reason. If another mod's block can't report its collision safely, its space stays unknown and the note names the block.

The scan shows where an animal may have room to walk. Its AI still chooses where to go. Watching several live routes after a terrain edit is the way to see whether an animal actually tends to use a path. A trench may limit walking access and still allow a mob to fall, jump, swim, get pushed, or follow a route handled by another mod. Test the actual mob and gate before applying the layout to the playthrough.

The villager schedule and remembered bed, job and meeting-point tools are covered in [Villager tools](VILLAGER_TOOLS.md).
