---
title: Village check
status: living
updated: 2026-12-11
---

# Village check

The **Village** tab predicts where villagers will walk. From a clicked bell it checks every loaded villager around it, or from one selected villager it checks just that one. It shows:

- the ground the villagers' own walking rules connect;
- the route each villager's path search would plan to its bed, workstation and meeting bell, from where it stands now and between those places through its day;
- where a route stops short, and why that matters.

Use it to place paths, doors and beds so villagers get where they need to go. [Decision](decisions/0025-village-check.md)

This is a **rules check**: it works out what the vanilla 1.21.1 rules allow on the blocks as they stand. It is not a recording of where villagers walked, and not a replay over time. Villagers from other mods are listed but not planned, and the panel says so.

## Check a village or a villager

1. Turn on Inspect (**Toggle mob inspection**) and left-click a bell. The panel opens on **Village** and checks every loaded villager around the bell. You can also open **Village** and use **Pick bell**. [Shortcuts](ONBOARDING.md#inspector-controls-and-server-settings)
2. To check one villager, select it (left-click it in Inspect mode, or pick it in **Nearby**), open **Village** and choose **Selected villager**. **Whole village** goes back to the picked bell.
3. Wait while the server maps the ground and plans routes. The title shows progress; a check usually takes a second or two.
4. Read the title, the route summary under it and the details. Close the panel to look at the overlay in the world. It stays drawn until you press **Clear**.
5. Change the build and press **Rescan**. A new check can start at most every five seconds per player. A result expires after five minutes, or once the bell or villager leaves your inspection radius.

The five layer buttons show or hide each part of the overlay:

| Layer | Drawn in the world |
| --- | --- |
| **Area** | Pale tiles on every standing spot the villagers' walking rules connect to the bell and the villagers, within the checked box. |
| **Places** | Boxes on beds (blue), workstations (orange) and bells (yellow). Places a villager in the check claims are brighter. A red outline means no standing spot is close enough to use the place. Amber means its data isn't loaded. |
| **Now** | Each villager's planned route from where it stands to each of its places, at foot height, colored by the place. |
| **Day** | Routes between a villager's places in its schedule's order, fainter and a little higher. |
| **Marks** | Red pins where a planned route stops short, and short violet pins where walkable ground leaves the checked box. |

While a villager is selected in Observatory, other villagers' routes are drawn fainter. The panel's details end with a color legend.

## What the result means

The details list, for each villager, its schedule as clock times, what it is doing now, and how each route ends:

- **arrives**: the search reaches the place, or ends close enough to use it.
- **stops N blocks short**: the route ends N blocks away, counted along each axis. The villager walks there, then can't go on.
- **too far to plan**: the place is past the distance a villager walks straight to it. It walks toward it in random hops instead, which the check doesn't plan.
- **no route**: the search found no way at all.
- **unknown**: the route needs blocks in chunks that aren't loaded.

Findings at the top come first as warnings, then an all-clear when every planned route arrives, then notes. They name a villager, where its route stops, and what the game does about it.

### Why villagers don't arrive

In Minecraft 1.21.1 a villager:

- walks to its bed until it is within 1 block, counted along each axis, and sleeps from beside it. It walks to its workstation until it is within 1 block, and to the bell until it is within 6;
- walks straight to its bed from up to 150 blocks away, and to its workstation or the bell from up to 100. Past that it heads there in random hops of up to 15 blocks;
- gives its bed or workstation up when its routes there keep falling short for 60 seconds, and forgets the bell after 10. The bed or workstation is then free for another villager;
- plans each route with a search that visits a limited number of blocks, 768 for a villager. A search that runs out returns the route to the closest spot it found, which is why a long detour around a wall often stops short even though a way exists. After a short route the villager searches again from where it stopped, so the check chains up to four searches while each gets closer;
- follows its schedule: idle from 06:00, work from 08:00, meet at the bell from 15:00, idle from 17:00, and rest from 18:00. Babies play instead of working. A villager with no workstation idles at work time.

Routes run over the blocks as they stand, with doors as the villager's own rules treat them: villagers open wooden doors, not iron ones.

### How the check works

- **Survey:** the server reads a box around the bell or villager, up to 48 blocks out on each side, so 97 blocks across (less if the server's `maxRadius` is smaller), and 24 blocks down and 24 up. The box is where the check stops, not how far villagers wander; where walkable ground continues past it is marked.
- **Villagers and places:** the check reads the loaded villagers in the box with their remembered bed, workstation and bell, profession, schedule and current activity, and the beds, workstations and bells registered in the box. It reads remembered places, not the nearest bed. It never claims or releases a place or changes a memory.
- **Walk area:** a flood from the bell and each villager over the blocks, with an adult villager's walking rules: steps, jumps, drops, doors, fences, water and hazards. It covers up to 65,536 standing spots and draws the 32,768 nearest the bell.
- **Routes:** each route is planned with a copy of the engine's own path search, with the villager's search range and budget. GameTests compare the copy with the engine route by route.
- **Not planned:** random wandering and strolls ([Wander odds](WANDER_ODDS.md) shows where a selected villager's strolls are likely to go), gossip and trading, panicking, other mobs and players pushing villagers, block changes while they walk, and how long walking takes. A route the check calls arriving can still be blocked by a door that another villager or a player closes.

The [model replay](NEXT.md#deferred-work-and-recall), which estimates where villagers spend time over several days, is a separate later step.

## Limits and side effects

- The check reads only loaded data and loads or generates no chunks. It changes no block, villager, memory, path, POI ticket or game time. A GameTest compares the villagers, their memories and navigation, the POI tickets, the time and the loaded chunks before and after a check.
- It needs the server half of Observatory and the same permission as other server inspections. The bell or villager must be within your inspection radius. [Server settings](ONBOARDING.md#inspector-controls-and-server-settings)
- A check runs on the server thread in small slices within the tick budget shared with other inspections.
- The result shows up to 48 villagers (the nearest the bell or villager), 512 places, 288 routes of up to 256 steps, 512 markers and 12 findings. The note says when villagers, places or routes were left out.
- Villagers from other mods, and villagers that use different walking rules or body sizes, are listed and marked unsupported rather than planned.
- The check uses protocol 13, so clients and servers must both run alpha.47 or later.

There is no Java SDK call or browser map layer for the village check yet. They are listed in [NEXT](NEXT.md#deferred-work-and-recall).
