---
title: Implementation milestones
status: living
updated: 2026-12-11
---

# Observatory roadmap

This document owns milestone goals and acceptance criteria. [NEXT](NEXT.md) owns current progress and actual evidence. No milestone is complete merely because its code or documentation exists.

The first deliverable is a useful village inspector for Minecraft Java 1.21.1 / NeoForge 21.1.265. Keep the shared inspection protocol and module interfaces suitable for later loaders and broader Carpet-style debugging tools. Cross-loader and future-version compatibility require separate builds and validation.

## 1. Loadable foundation

Create the NeoForge client/server foundation, command, keybind and minimal panel. Add protocol version negotiation, permission checks, bounded subscriptions and dedicated-server-safe separation of rendering code.

Acceptance requires a distributable JAR and a clean client connection to a target-version dedicated server. Authorized players can open the panel and use the overlays in every game mode. The server rejects unauthorized data requests. Client view continues local mob selection and Routes when authoritative server data is unavailable.

## 2. First useful village inspector

Implement nearby listing, inspect-mode selection, pinning, live paths and assigned home/job/meeting-point links. Include activity and evidence timestamps. This milestone is the first practical playthrough build.

Acceptance: selecting a villager does not attack, trade or possess it; its route follows observed navigation changes; assigned destinations agree with server memories; unassigned/unloaded/out-of-range states are distinct; inspection does not modify navigation, POI reservations or entity AI. Validate both integrated and dedicated servers.

## 3. Reachability and village layers

Add a selected-villager bounded scan, surface heatmap, elevation controls, perimeter curtains and POI/occupied-section layers. Start with explicitly qualified estimates and refine using validated engine behavior.

Acceptance: demonstrate doors, fences, elevation changes and disconnected spaces. Keep unloaded cells unknown and scan limits visible. Verify the pen roster from either side of a fence, open-gate rescans, and the on-screen horse pair against the sampled occupants. Compare walking-rule pen statuses with animals watched over several in-game days, and base the reachability scan on the same walking rules. Measure scan overhead on loaded terrain in the actual Create/Aeronautics pack.

## 4. Daily life and failure explanations

Build on the schedule preview, selected-villager notes, nominal bell range and golem terrain scan. Extend the bounded bed sample with reachability checks and investigate actual bell responses and golem group readiness. Validate dimensions and thresholds against exact target code.

Acceptance: previewing a time does not change world time; current assignments are distinguished from predicted destinations; unavailable bed tickets differ from missing bed blocks; golem search volume differs from checked candidates and observed events; unsupported mod overrides are qualified.

## 5. Recorded-day analysis

Extend the short single-mob recorder and visit heatmap to full-day capture and several villagers. Preserve capture gaps, dimension transitions and explicit retention limits.

Acceptance: playback reproduces recorded observations without moving live entities; unobserved periods are visible; recording has a measured storage and runtime budget. Isolated world simulation remains a separate later investigation.

## 6. Expand and port

Expand on the [farm diagnostics](FARM_DIAGNOSTICS.md) and [spawner check](SPAWNERS.md) with more species, trial spawner state and measured throughput where playtests demonstrate a need. Continue building independent modules for entity AI, world ticks and other useful diagnostics. Port the shared capabilities to Fabric and evaluate Forge and server-platform adapters separately. A fully unmodified vanilla client/server lacks the custom GUI and private server state used by Observatory.

Acceptance: a new module uses the shared selection, evidence and permission interfaces; disabling it removes its runtime collection; each supported loader/version passes its own client and dedicated-server checks. Test stock and modded worlds separately. Treat Create/Aeronautics moving structures as an explicit compatibility case.

For tool semantics and primary API references, see [Villager tools](VILLAGER_TOOLS.md).

## 7. Browser world map

Render observed terrain, players and optional Aeronautics craft in a browser. Acceptance requires the same map on integrated and dedicated servers, access-key enforcement, and a real moved Sable sub-level appearing at its parent-world destination. The tilted view uses terrain heights and local craft geometry, with an overhead option. A bounded explored terrain cache provides wider coverage across sessions. The fullscreen map supports optional live navigation and generated structure overlays, with selectable mobs and bounds. Browser actions leave terrain loading and simulation untouched. Additional inspection types can reuse the separate diagnostic frame contract. [Browser world map](WORLD_MAP.md)

The seed explorer predicts biomes, structure starts, slime chunks and the spawn from the server's own worldgen on the 2D map, and compares loaded chunks with the prediction. Acceptance: predicted structure starts match `/locate` and generated chunks for vanilla and modded structure sets on a dedicated server; a world generated with the same worldgen shows no differing loaded chunks, and after a datapack or mod changes worldgen, chunks generated earlier show as differing while new chunks match; predictions and comparisons load and generate no chunks and keep the server's tick within budget; the seed number reaches only the management link. Exposing seed predictions in the in-game panel and the Java SDK is later work. [Explore the seed](WORLD_MAP.md#explore-the-seed)

## 8. Block color palette

Find blocks by color in the panel: nearest blocks to a hex color or another block, multi-stop gradients, texture mixes kept to one look, harmonies, high-effort blocks avoided or hidden, picking a placed block with its biome tint, and saved palettes copied as hex or block IDs. Results show as texture tiles, and preview walls show blocks side by side. Colors and tiles come from the client's loaded models and textures, so resource packs and mods count. [Block color palette](PALETTE.md)

Acceptance: face colors read in game match the same textures averaged outside it; picking leaves the aimed block, the player's inventory and the server untouched; catalog building keeps each tick within its budget and restarts after a resource reload; an unreadable palette file is kept rather than overwritten; tiles show the side the face filter names; walls give each block its share; a mix stays within its spread and, by default, its base's look; hidden blocks are never suggested and avoided blocks rank lower, with flags kept across restarts. Modded blocks and resource packs in the owner's pack are checked separately from vanilla.

## 9. Bee check

Check an outdoor apiary from a clicked beehive or bee nest: the airspace bees can reach under their own flight rules, the flowers and hazards within it, observed problems such as a blocked hive front, and a model of vanilla bees replayed on a copy of the terrain over several days, with time spent, losses and deaths drawn in the world. Hives and bees from other mods are listed as unsupported. [Bee check](BEES.md)

Acceptance: the copied flight rules, routes and random targets match the engine; a check changes no hive, bee, path, time or chunk; observed findings and model estimates stay separate in data and UI, and the survey box never reads as a flight limit; the model's tendencies agree with real bees watched for several days in the owner's apiary layouts; modded hives and bees are not modelled.

## 10. Village check

Predict where villagers walk, from a clicked bell or one selected villager: the ground their walking rules connect, the routes their own path search would plan to each remembered bed, workstation and bell, from where they stand and between those places through their schedule, and where a route stops short or a place is too far to plan. Villagers from other mods are listed as unsupported. A later step replays villagers over several days as a labelled estimate of where they spend time. [Village check](VILLAGE_CHECK.md)

Acceptance: the copied route search matches the engine node by node; a check changes no villager, memory, path, POI ticket, time or chunk; planned routes stay separate from live paths and recordings in data and UI, and the checked box never reads as a wander limit; routes the check calls short match villagers that fail to arrive in the owner's village layouts, and routes it calls arriving match villagers that do; modded villagers are not planned.

## 11. Wander odds

Show where a selected mob's random strolls are likely to go, as exact odds from the vanilla random-position rules on the blocks as they stand: each spot's chance of being its next pick, the pull of each spot over the area it can walk, and the route cost per block. Spots with deep ground under them draw more wanders, as the engine moves draws inside the ground up to the surface. Mobs whose wandering a mod changes, and brain-driven mobs other than villagers, show as not modelled. [Wander odds](WANDER_ODDS.md)

Acceptance: the copied draw rules match the engine draw by draw; a check changes no mob, path, AI, time, chunk or shared path cache; next pick, area pull and path cost stay separate in data and UI, are labelled as chances, and the checked box never reads as a wander distance; where real mobs end up over many strolls in the owner's pens and villages agrees with the odds; modded strolls are not modelled.

## 12. Spawner check

Check a placed spawner from a click or the nearest one: every block its attempts can land in at each feet height and what stops a mob there, the box where mobs of its kind count against its limit, the player range, the standing spot that runs the most nearby spawners, and the share of attempts that spawn, as exact odds from the vanilla rules on the blocks as they stand. Mobs whose spawn rules aren't modelled show where their body fits. [Spawner check](SPAWNERS.md)

Acceptance: the copied attempt checks match the engine's own over replayed attempts; a check changes no spawner timer or entry, mob, time or chunk and draws nothing from the level's random source; the count matches the engine's; spawn odds and rates are labelled as estimates; real spawner rooms in the owner's worlds spawn where the check says they can and stop when it says they will; trial spawners and modded rules are not modelled.

## 13. Site plans

Plan the look of a real part of a build from the Palette tab's materials: mark its corners, keep the blocks that must stay by kind or one at a time, give style roles (base, pattern, trim, accent, detail) their materials with pattern presets, a blend and a ramp, keep style guides as packs, paint by hand in the world or on a layer editor, then build it with ghosts and Palette build mode. Sites belong to the world or to an assembled Sable ship. [Site plans](SITES.md)

Acceptance: marking, keeping, styling and painting change no block, item or server state; the plan follows its reading of the site, and unloaded blocks are never planned; build mode changes the held block only inside the site where something is planned, and instant replace refills only planned blocks; ghosts line up with the blocks in the world and on a moving ship; site and pack files survive restarts, and a newer or broken file is refused rather than overwritten. Ship sites are checked in the owner's pack separately from world sites.

## 14. Enderman teleport check

Show where a selected enderman's random and chase teleports can land, with exact odds from the engine's draw and landing rules over loaded terrain, what would make it teleport now, the stare that angers it, and the blocks it could take or set down. [Enderman teleport check](ENDERMEN.md)

Acceptance: the copied draws and landing tests match the engine's teleport draw by draw; a check changes no enderman, random source, time, entity or chunk; unloaded columns read as unknown, never as guessed; landings the check calls failed match endermen watched over time in the owner's builds; mods that change teleports are noted rather than modelled.
