---
title: Testing and update workflow
status: living
updated: 2026-12-13
---

# Testing and update workflow

This is the validation and installation contract. [NEXT](NEXT.md) records the implemented subset, runnable commands, actual results and outstanding in-game checks. Plans below do not imply those checks have passed.

## A reproducible test setup

Use CurseForge's **Clone as…** action to create an Observatory test profile from the current customized pack. Keep Minecraft **1.21.1** and NeoForge **21.1.265** unchanged. Preserve a separate copy of the playthrough world; confirm the test instance points to that copy before experiments. A profile clone is not a substitute for an independent world backup.

Export a private profile ZIP containing the relevant mods/configuration and retain its manifest with a dated test record. Record manually installed mods, their versions, and configuration overrides that a generated manifest may not fully describe. Private pack testing and sharing remain independent of Observatory's public source repository.

Develop with a **64-bit JDK 21**. CI should build distributable JARs and record the commit, mod version, Minecraft version, NeoForge version, and SHA-256 checksum. A normal player installation should consume those artifacts without compiling Java locally.

## Validation gates

1. Start a minimal NeoForge client and inspect a controlled village and a livestock pen in singleplayer. Verify selection, paths, targets, villager schedules, overlay controls, GUI scaling and reconnect behavior. Follow the [enclosure playtest](MOB_TERRAIN.md) to check gate comparisons and excavation.
2. Start a dedicated server and connect an inspecting client. Verify client/server class separation, authorization, request bounds, subscription cleanup, and absent/mismatched protocol behavior.
3. Test the cloned full pack on ordinary terrain. Compare diagnostics against observed behavior, including blocked routes, changed beds/workstations, chunk unloads, and multiple nearby villagers. Record performance with overlays off and on.
4. In Survival, Creative, Adventure and Spectator, open the panel, choose a mob and trigger a World scan with the same authorized player. Try inspect-click in every game mode and check that it leaves the selected mob alone. Repeat on the dedicated server with a non-operator and verify the server setting controls the result. Confirm the schedule preview leaves server time alone.
5. Under an opaque roof, scan a full-block floor at its standing height on a non-Peaceful difficulty with natural mob spawning enabled. Compare a dark tile, a tile beside a torch and a tile with obstructed headroom. Compare the block-light layer before and after removing the torch. Scan a separate floor with the Y offset and confirm the earlier scan stays anchored when you walk away. Use **Clear** and verify the world layer disappears while mob overlays remain enabled.
6. Compare skylight under a roof and in the open. Sample chunk activity across a boundary and verify that a slime chunk's classification stays the same at Y 39 and Y 40 while the height warning changes. Check sample age and unknown tiles. On a dedicated server, test a non-operator with general inspection enabled before and after enabling the separate slime setting.
7. In **Routes**, record a mob as it pauses, takes a turn and goes beyond observation range. Stop and scrub the capture. Check that **Trail** breaks across missing samples and **Heatmap** counts only observations through the selected time. Verify that visits at different heights form separate cells. Test a standard and a large GUI scale, then relaunch to check that display settings persist.
8. Select a villager with a remembered bed, a nearby reserved or free bed, and a remembered meeting bell. Compare the Inspector's bed, food and bell facts with the observed world before and after a change. Enable **Bell range** and check that the sphere is centered on the remembered bell. Select another mob to confirm the previous bell outline disappears.
9. Select a librarian with an existing trade and compare **Trades** with its merchant screen. Check both inputs, the offer's output enchantment and the remaining stock after making a trade in the test world. Inspect a villager with ungenerated offers and confirm Observatory reports that state.
10. Run **Structure borders** beside a generated structure near a chunk edge. Check the structure's ID, whole outline and available pieces. Repeat from farther away and after the start chunk unloads to check the partial-data counts. Keep Create Aeronautics moving-structure tests separate from this stationary scan.
11. With a selected villager, scan **Iron golem spawn** at two heights in a column with stacked floors. Compare an open candidate to a blocked floor and a floor with a higher priority surface in the same column. Confirm the attempt box stays anchored at the scan start and a new selection invalidates the previous result.
12. Use **Guardian spawn** to compare covered and open water inside a monument, then scan beyond its spawn bounds. Use **Pillager outpost** to compare dark and lit floors. Use **Cow spawn** to compare suitable pasture to a different biome or floor. Close the panel and aim at a sampled column to check the HUD readout. Record unknown cells when loaded structure references or sample data are missing.
13. Stand near two vanilla spawners. In **Nearby**, choose **Spawners** and compare each row's mob, distance and state with a player inside and outside its activation range. Inspect the farther spawner's row and confirm **World** names its coordinates and checks it, not the nearer one. **Refresh** and confirm it stays on that spawner. Repeat by left-clicking a spawner in Inspect mode. Break the chosen spawner, **Refresh**, and confirm a note appears instead of the other spawner. **Clear**, then **Scan area** and confirm the nearest is checked. In a client view without server data, confirm no spawner rows appear. Then scan a vanilla **Mob spawner**. Compare its activation state with a player inside and outside the activation sphere. Check the reported delay, nearby count when available, and attempt bounds. Refresh after obstructing one cell with a block or adding nearby mobs. Compare the normal three Y offsets with a slice outside the attempt range.
14. Select a horse, compare it with another adult through **Choose mate**, and verify readiness and per-trait ranges and percentages. Inspect an idle allay and a dancing allay on cooldown, then run **Structure borders** near a known allay cage or mansion room to verify the source piece marker.
15. In **World**, open the direct layer picker and select a layer by name. Verify the tab bar, selection flow, and labels at normal and large GUI scales. In Survival, use **Toggle mob inspection** and click a loaded fence from each side of a closed pen. Check the roster and horse goal controls, then use **Highlight pair** and verify the outlined identities as they move. Follow with an open gate and **Rescan**, and try an outer face on a shared fence. [Shortcut defaults](ONBOARDING.md#inspector-controls-and-server-settings)
16. Confirm the **Local world**, **Server data**, and **Client view** labels in their respective setups. In Client view, choose a tracked mob and record a route, then verify the server-only actions stay disabled. Test recovery when a matching server grants permission again. Record whether the no-channel check was simulated inside the graphical fixture or tested against a separate server.
17. Enable **Move targets** and **Attack targets**, then switch between **All nearby** and **Selected + pinned**. Check a mob with a path request and an attack target at the same time. Compare the magenta block and orange entity marker with the Inspector coordinates. For a Warden, check its anger score and stage, and distinguish a tracked suspect, an active attack target, and a remembered disturbance. Confirm Client view still shows synchronized anger with server-only targets disabled.
18. Build the standalone Java SDK and run its consumer checks through `./gradlew check`. Verify authorized and denied server API queries, then start, poll, and cancel scan jobs with the separate example mod on a dedicated server. Check that panel scans still complete in the same session. Export each client observation source as versioned JSON. Follow the [API guide](API.md) for the example mod and Python reader.
19. Open the [browser map](WORLD_MAP.md) in 3D. Compare vanilla and modded surfaces with the active resource pack. Orbit an overhang with a solid roof and a different wall material, including across a chunk seam. Check the open space, the underside, and the wall's own texture. Follow a loaded Aeronautics craft through a turn and check that its hull and openings remain visible. On a dedicated server, compare installed mod textures with and without a supplied vanilla asset source.
20. In the 3D map, compare a lily pad on water, both sizes of Create water wheel, and a pipe junction with the loaded blocks. Follow an Aeronautics craft with wooden, andesite, or smart propellers and check that the blade models stay attached through a turn.
21. With Create: Industrialized Architecture installed, orbit a catwalk spanning a chunk boundary. Check its underside and open grating, a two-sided railing, stair orientation, and adjoining wall blocks. Compare standard and rusted variants and repeat on a moving craft.
22. Compare a Create ladder hanging below a supported rung, a wall torch, a connected fence with an open and closed gate, and kelp beneath the water surface. Check Create mechanical pumps on horizontal and vertical axes, and repeat with a ladder and pump on a moving craft.
23. Select the **Low** 3D camera and compare the same structure in **Classic**. Explore a second area with the map running. Stop and reopen the world, then fit the coverage and check that both areas remain visible. Pan beyond observed terrain and confirm the map leaves those chunks unloaded.
24. Open **Layers** on the fullscreen browser map and enable **Mob paths** and **Structures**. Select and follow a mob that navigates around an obstacle. Compare the next waypoint and destination with the game. Select a generated structure in 2D and 3D, then pan beyond loaded chunks and check the coverage message. Repeat with a narrow viewport and verify an unauthorized browser or telemetry token cannot read diagnostics.
25. Orbit vines attached to a wall, a corner, and a ceiling. Check that the wall remains visible through the vine texture. Compare short grass, both halves of tall grass and large ferns, and a dense plant patch with the blocks in game. Compare a dedicated server with and without vanilla assets supplied.
26. Start the map, change the camera and layers, and leave the tab open while exiting the world or stopping the server. Reopen the same save and verify the tab reconnects at the same address. Run `observatory_map stop`, restart the world, and verify the map stays off. Start it again and verify the previous key is rejected. Open a copy of the world in another folder and check that it has independent map access.
27. Set singleplayer render distance to 32, or use a dedicated server and player that both allow 32 chunks. Start the map and allow loaded terrain to fill in. Check for overview tiles near the cardinal view limit and detailed blocks nearby. Move beyond the original view, use **Fit**, and verify old terrain still appears after reopening the world. Repeat with a smaller `overviewDistance` in a fresh save and check for unloaded gaps.
28. Capture a detailed build, travel beyond its loaded area, and restart the world. Pan back to the build in the browser and zoom in. Check its saved textures, geometry, and elevation before visiting it in game. Edit a block on the next visit and verify the live sample takes precedence. Check that a separate save has independent detail and a browser pan leaves unloaded chunks alone.
29. Follow a craft while a previously captured base stays near the edge of the tilted map. Move far enough to fill the live detail buffer with new areas. Check that the base retains its geometry and textures as it switches to saved detail, including while another terrain request is pending. Stop following and pan back to the same base.
30. Open the private management link, rename a loaded airship, and confirm that an open read-only map and the telemetry route show the name. Reopen the same save, confirm the name persists, and reset it in the selected ship panel. While following the moving ship, zoom toward the pointer, pan, orbit, and switch between 2D and 3D. Confirm that the chosen offset stays with the ship until follow stops. [Browser map](WORLD_MAP.md#rename-an-airship)
31. Set render distance to 32 and keep the default `detailDistance = 0`. Verify saved relief on a loaded chunk near the view limit while staying outside its live sample radius. Change the render distance and use a fixed detail survey radius in a separate fresh save. Verify that browser pan alone leaves unloaded chunks unobserved. Restart and inspect the same distant blocks from the cache. [Saved terrain detail](WORLD_MAP.md#saved-terrain-detail)
32. Start with an existing overview archive. Explore enough new terrain to exceed the recent overview limit, then restart. Use **Fit** to frame both old and new areas, and pan and zoom over the old region to check the paged overview. Compare the region response with the atlas index and confirm existing map credentials and overview clients still work. [Atlas API](WORLD_MAP.md#read-map-data-programmatically)
33. Follow an airship over a wide archived area and switch among the browser presets. Compare terrain detail and backing canvas resolution while panning and zooming, then choose a custom combination and reload the tab. Verify the settings persist, the old terrain remains available, and the next visible update resumes after switching away from the tab. [Browser settings](WORLD_MAP.md#browser-settings)
34. Lower the capture time and survey limits on a test server. Check that loaded terrain fills progressively and a moving airship's pose continues updating. Repeat with background detail paused and verify live tiles still refresh. Reopen with a smaller saved-detail cache limit and verify **Fit** still shows explored overview beyond retained detail. [Server capture settings](WORLD_MAP.md#server-capture-settings)
35. Compare the aggregate map response with the marker, terrain, and model parts. Check that marker movement can update without changing the terrain validator and an unrelated capture leaves a saved page's validator unchanged. Read the same large authorized response with gzip and identity encoding, compare decoded payloads, and verify a matching `If-None-Match` returns `304` after authorization. [Map API](WORLD_MAP.md#read-map-data-programmatically)
36. Pan across a populated map in both views, then jump to an archived area. Check that coarse terrain stays visible while finer pages arrive. In 2D, compare coastlines, elevation shading, and close block textures with the game. Find a moving airship, select it by clicking its hull away from the marker, and follow it through a turn. Switch to close 3D and verify that the saved surface is replaced with full relief. [Browser map](WORLD_MAP.md)
37. In **Explore**, use **Fit**, move the pointer over an archived area away from the screen center, and scroll to close 3D and back. Check the anchor, tilt, first requested page, and visible coverage through both transitions. Repeat with a delayed page response and a quick move elsewhere. Verify that **2D** and **3D** hold their chosen projection, the selection survives reload, and a followed moving airship keeps its framing as the camera tilts. [Browser map](WORLD_MAP.md#explore)
38. In **Navigation**, place a waypoint and create or draft an approach. Check both projections, correct a gate's altitude, and compare live course, nose and ground track during a turn. Confirm a viewer cannot edit. Reopen the same world and check that the route revision and permanent pin survive, and that expired contacts are gone. Open `/observatory navigation` and check the selected gate in the Radar or optional JourneyMap display. [Navigation](NAVIGATION.md)
39. Warm the map around a detailed build, then repeat a pan, orbit, and zoom across the surface and relief transition. Check that already loaded terrain and textures stay visible and that new pages load as their coverage enters view. Repeat with a delayed neighboring texture response. [Saved terrain detail](WORLD_MAP.md#saved-terrain-detail)
40. Stage a compatible map update while the game runs. Confirm it requires management access, preserves the map URL and run, restores framing and follow after the browser refresh, and can be rolled back. In close 3D, compare center and edge relief. Toggle Orbit, Chase and Adaptive zoom while the tracked airship climbs and turns. [Browser-only updates](#update-only-the-browser-map) · [Follow cameras](WORLD_MAP.md#follow-an-airship)
41. On a server with `maxRadius = 48`, set the panel radius to 64 and confirm **Radius** reads **64 → 48**. In **Nearby**, watch the rows while mobs move and confirm they keep their places; switch the row order. Use the number keys and Ctrl+Tab to change tabs, pin a mob from its row, then make a Nether round trip and check the pins return. Use **Deselect**. In **Routes**, confirm **Clear** and **Replace** ask for a second click. In **Inspector**, move the schedule preview, close and reopen the panel later in the day, and use **Now**. Close the panel and aim at a scanned cell beyond normal reach on several World layers. Compare the bell-range gold with the selected mob's path gold. [Inspector controls](ONBOARDING.md#inspector-controls-and-server-settings)
42. In the full pack, scan terrain, World layers and an enclosure among Create and Aeronautics blocks and modded mobs. Search the server log for `showing it as unknown` and confirm inspection continued, the named block or mob is the one you expect, and each source is logged in full once. Let a finished terrain estimate's animal walk away and check the origin note. Record tick time with the panel closed, with overlays on, and during a scan at the default `inspectionBudgetMicros`. [Mob terrain](MOB_TERRAIN.md)
43. Open the browser map with a trackpad and a touchscreen, and in Firefox or Safari if available. Pinch to zoom, pan with two fingers and twist to rotate in 3D. Switch away from a singleplayer game so it pauses, and confirm markers dim and show their age. Reload and check the view and layers return. Follow a banking airship in 2D. Repeat over an SSH tunnel and compare responsiveness with alpha.33. [Browser map](WORLD_MAP.md)
44. With the management link, create a landing zone, a cylinder obstruction and an approach whose last leg arcs around the zone and ends at it. Reload and check that the arc, zone and landing-zone link persist. Fly a real Aeronautics craft along the arc and compare cross-track, desired track and remaining distance with what you see, turning both left and right. Try to delete the zone while the approach uses it. [Waypoints and approaches](NAVIGATION.md)
45. Steer a craft toward the obstruction and check that the conflict warning appears before entry, with a plausible time, and clears after you turn away. Compare the Radar and JourneyMap drawings of zones, obstructions and curved legs with the browser. [Waypoints and approaches](NAVIGATION.md)
46. Follow a moving craft with **Trail**, in 3D and in 2D. Climb, descend and turn: the view should stay calm, keep the craft low in the frame and widen with speed. Check the flight-path vector, predicted track, approach tunnel and instrument readout against the craft's real motion. Zoom quickly in and out over saved terrain and compare how fast detail settles with alpha.37. [Browser map](WORLD_MAP.md)
47. Connect a ship controller, such as the CC: Tweaked `obs-control.lua` example, with its own token from `OBSERVATORY_CONTROLLERS`. Open the management link, select the craft, and use the ship control panel: switch the generator, run the winch, and step altitude. Check that each command is acknowledged and the reported value changes only after the controller reports. Confirm that the regular map link is view-only and that **All stop** reaches the controller. [Ship control relay](SHIP_CONTROL.md)
48. On a real GPU, open the browser map over a large explored world. From close 3D, zoom out quickly to the whole world and check that the view fills with overview terrain without a coarse ring at its edges, and that the edge of finer terrain blends rather than steps. Zoom in and watch new detail fade in. Release a pan while still moving and check it glides briefly, then stops; with the system's reduced-motion setting there is no glide or fade. Close and reopen the tab: terrain seen before appears at once, and **Settings → Terrain in this browser** shows what is kept. Open a map link for another save and confirm the kept terrain is replaced. [Saved terrain detail](WORLD_MAP.md#saved-terrain-detail) · [Terrain kept in the browser](WORLD_MAP.md#terrain-kept-in-the-browser)
49. With the management link, make an airfield from two landing zones. Build a SID from one zone with an arc and altitude and speed limits, an approach to the other zone, and a STAR whose last fix is the approach's first gate. Check the **SIDs and STARs** layer in 2D and 3D. Open each chart, print one to paper or PDF, and save one as SVG. Move a fix that two routes share and check that both routes and their charts follow; try to delete it while it's in use. Fly a real craft along the SID and the STAR and compare their reference paths and altitudes with what you see. Nothing checks the limits in flight yet. [Airfields, SIDs and STARs](NAVIGATION.md#airfields-sids-and-stars) · [Print or save a chart](NAVIGATION.md#print-or-save-a-chart)
50. In game, run `/observatory_map` and open the chat link: it can edit, and **view-only link** copies a link that can't. On a dedicated server, check that `observatory_map start` in the console prints a view-only link. On a real mouse, trackpad and touch screen, select a waypoint, a gate, a landing zone and an obstruction on the map and drag their handles in 2D and 3D. Check that positions land on whole blocks, Alt moves freely, Shift+drag and the 3D grip set the height, and the drawer's height above ground matches the terrain. Nudge with the arrow keys and Page Up/Down, then undo and redo. Drag a fix that a SID arc ends on and check the route stays buildable and its chart follows. With the map on a remote computer through a forwarded port, press arrow keys straight after a drag and check that every press counts. [Edit on the map](NAVIGATION.md#edit-on-the-map) · [Open the map](WORLD_MAP.md#open-the-map)
51. Open **Palette** in the cloned pack and wait for it to read block colors. Note how long it takes and whether the game stutters. Type a hex color, then a block name, and compare the closest blocks with how they look placed side by side, including modded blocks and blocks under an active resource pack. Use **Pick block** on grass, leaves and water in two different biomes and check the colors differ; check the aimed block is unchanged in Survival and Adventure. Blend a three-stop gradient with **Each block once**, try a harmony on a grey and a saturated color, and add, reorder, rename and copy a palette. Check tiles show each block's texture from the side the **Faces** filter names, switch to the list and back, and open **Preview** in Gradient, Harmony and Palettes with each pattern. Build a **Variation** mix for stone, a plank and a colored concrete at each spread with **Same material** and **Any material**, and with **Similar look** and **Any look**; check no modded ore or machine joins a stone mix, that **Similar look** keeps striped, gridded and brick variants out of a plain stone mix, swap a block, change shares, and compare the wall with the same blocks placed in the world. Flag a block **avoid** and another **hide**, check where they rank and that **Flags off** brings them back, then restart and check `observatory/block-flags.json` kept both flags. Flag the pack's own costly modded blocks and note which ought to join the starter list. Join a second world or server and check mixes still follow its tags. Restart the game and check the palette returns. Change resource packs and check the colors and tiles are read again. [Block color palette](PALETTE.md)
52. Build four pens in a cloned world with cows, sheep, a chicken and a horse, then pick each with **Enclosure**: an ordinary fenced pen with a closed gate, one with a side of rails, one on a raised platform more than three blocks above the ground, and one with a one-block dirt or leaf wall. Check the statuses read **Closed enclosure**, **Closed to wandering** (orange rail and drop edges), and **Open enclosure** with a red route over the low wall. Remove a corner post and check that the chicken's line says it walks out between the posts while the cows stay closed. Watch each pen for a few in-game days: animals should not wander out of the closed and closed-to-wandering pens, and should leave the open one. Push an animal across the rails to confirm the status is honest that only wandering is held. Check roster rows for a calf, an animal in love and one on cooldown, and a villager's row. Open a gate, rescan, and check the route goes through it. Repeat one pen on a dedicated server and with the owner's pack, noting any modded fence, wall or animal the walking rules get wrong. [Inspect a pen](MOB_TERRAIN.md#inspect-a-pen)
53. On a real GPU, open the browser map over a large explored world with saved detail, with the default **Balanced** preset and then **Performance**. In **Explore**, zoom slowly in and out across the hand-over: the overhead map and 3D should trade places in one short fade, and no zoom at rest should show both at once. Zoom from the overview to block surfaces and on to full relief, and pan across the edge of saved detail: each change of level should appear across the view at once, without seams, pale lines or patches of coarse squares, and within a few seconds on a normal connection. Compare the 3D overview's colors with nearby detail, including grass and leaves in two biomes, water and sand, and check that deep water matches across levels while shallows show their floor. In 2D, zoom through the texture levels and check all pages sharpen together. Note any view that waits noticeably before changing. [Saved terrain detail](WORLD_MAP.md#saved-terrain-detail) · [ADR 0022](decisions/0022-per-view-terrain-swaps.md)
54. Run `python3 scripts/seed_smoke.py` for the automated part. It starts a disposable development server under `build/seed-smoke/` with normal worldgen and a fixed seed, and accepts the Minecraft EULA for that server only. It checks:
    - access, and that the seed number matches `/seed`;
    - `/locate structure` from spawn for every structure type, and at sampled predicted starts;
    - slime chunks against an independent implementation of the vanilla rule;
    - that predicting a far area writes nothing to the save and keeps ticks on time;
    - the comparison on force-loaded chunks: no differences in an unchanged world, stored biomes read from disk, and a `/fillbiome` change reported;
    - a datapack that moves villages on the existing world.

    Then, by hand in the owner's pack:
    - With the management link, open **Seed** and check a modded structure and a few vanilla ones against `/locate structure` and by flying there.
    - Compare surface and fixed-height biomes with the F3 screen.
    - Turn on **Compare loaded chunks** where players have explored. An unchanged world shows no orange.
    - In a copy of the world, update a worldgen mod. New chunks should match the new prediction and old chunks should show as differing.
    - Watch tick time while zooming out.

    `/locate` saves structure-start chunk stubs, so use it only in a copy of a real world. [Explore the seed](WORLD_MAP.md#explore-the-seed) · [ADR 0023](decisions/0023-seed-explorer.md)

55. `scripts/bee-smoke.sh` repeats the automated part in a clean flat world: it clicks a hive with three bees in Inspect mode, checks the Bees tab and overlay, switches to **Full hives**, hides **Heat** and clears the check. Then, by hand in a cloned world, and once on a dedicated server and in the owner's pack:
    - Build an outdoor apiary with two hives, flowers within 15 blocks, a wither rose, a pond and a cactus. Click a hive in Inspect mode. Check that **Now** names the wither rose, the overlay marks it and the pond's air is reachable, and the 22 and 32-block rings sit where expected.
    - Block one hive's front with a block and rescan: the hive outline turns red, the finding says no bee can come out, and no bee from it is modelled outside.
    - Put a flower field just beyond 32 blocks and rescan: **Model** findings should report bees forgetting their hive while visiting flowers. Move it within 22 blocks and compare.
    - Add a long wall between the hives and the flowers and compare **no route home** markers before and after opening a gap.
    - Let the real bees live with each layout for a few in-game days in the copy, and compare how many return, die or go missing with the model's tendencies. Note any case where the model is confidently wrong.
    - Check that a check changes nothing: honey levels, bees in hives, bee health and the time of day stay as they were, and no chunk generates beyond the loaded area.
    - In the owner's pack, check that modded hives and bees read as unsupported rather than modelled. [Bee check](BEES.md) · [ADR 0024](decisions/0024-bee-check.md)

56. `scripts/village-smoke.sh` repeats the automated part in a clean flat world: it clicks a bell in Inspect mode with a farmer and a villager whose bed is walled in, checks the Village tab, the findings and the overlay, opens the tab with key 7, checks the selected farmer alone, hides **Day** and clears the check. Then, by hand in a cloned world, and once on a dedicated server and in the owner's pack:
    - Click the bell of a real village. Check that each villager's bed, workstation and bell match F3 debug or the Inspector's links, and that its schedule reads as the clock times the villagers keep.
    - Pick a villager whose route the check calls short. Watch it at the time its schedule sends it there: it should stop near the red pin, and after about a minute give up a bed or workstation. Open a path or a door and rescan: the route should arrive, and the villager should get there.
    - Build a long detour around a wall to a bed and compare the check's route and searches with where the villager actually walks.
    - Replace a wooden door on a route with an iron one and rescan: the route should fall short.
    - Check that a check changes nothing: villager memories, POI tickets (`/data get` or the Inspector), the time of day and the loaded area stay as they were, and no chunk generates.
    - In the owner's pack, check that modded villagers and villager AI mods read as unsupported rather than planned. [Village check](VILLAGE_CHECK.md) · [ADR 0025](decisions/0025-village-check.md)

57. `scripts/village-smoke.sh` also covers the automated part of wander odds in its clean flat world: after the village steps it clicks **Wander** for the selected farmer, waits for the odds in the Inspector, checks that the next-pick odds and staying put add up to one, switches **Wander heat** to **Area pull** in Overlays and checks the heat tiles in the world. Then, by hand in a cloned world, and once on a dedicated server and in the owner's pack:
    - Build a floating pillar and a one-block ledge near a penned animal, as in the [doc's example](WANDER_ODDS.md#why-deep-ground-draws-more-wanders). Check that the pillar top reads several times an even share and the ledge less. Then watch the animal for an in-game day or two and count where it stops.
    - In a real pen, compare where the area pull is strongest with where the animals actually gather over a few days. Note any spot the odds call likely that animals never use.
    - Check a villager at work, at a meeting and in free time, and one outside its village. The next pick should follow the stroll near its workstation or bell, the free stroll, or read as not drawn.
    - Check a cow standing in water. Its next pick should use the wider box, and a pick should land on dry ground.
    - Check that a check changes nothing: the mob's navigation, goals and position, the time of day and the loaded area stay as they were, and no chunk generates.
    - In the owner's pack, check that mobs with modded strolls or scores, and modded villagers, read as not modelled rather than vanilla. [Wander odds](WANDER_ODDS.md) · [ADR 0026](decisions/0026-wander-odds.md)

58. The four graphical smoke scripts (`client`, `village`, `bee`, `palette`) drive the grouped sidebar by its new number keys and by button label, so a pass covers tab switching, the regrouped Overlays switches and a frame of every overlay with labels and the HUD legend on. They don't judge how it looks. By hand, on a real GPU and once in the owner's pack:
    - Open the panel at GUI scales 2, 3 and 4 and in a small window. The column should fall back to icons before the content is squeezed, and no tab or footer button should overlap.
    - Select a villager with a home and workplace and walk behind a wall. Its box, target and assignment lines should show faintly through the wall, other mobs' markers should not, and the labels should name each marker without covering each other.
    - Turn on a World layer, a terrain scan, a village check and wander heat in turn. The HUD legend should list only the colors visible in the world, and should sit clear of a minimap mod and of the F3 screen.
    - Turn **Labels** and **HUD legend** off, restart the game and check that both stay off.
    - With a shader pack in the owner's pack, check that the thicker and see-through lines still draw. Record it if they don't. [ADR 0027](decisions/0027-panel-navigation-and-readable-overlays.md)
59. `scripts/palette-smoke.sh` repeats the automated part in a clean flat world: it swaps, chooses and releases a gradient step, sets a 1% share, locks a mix block and shuffles around it, grows the mix to seven blocks with **Fading patches**, and plans a room around a bookshelf and a carpet. Then, by hand, and once in the owner's pack:
    - In **Gradient**, select a step in the tiles and in the wall, **Swap** it, **Choose** a block for another, and change a stop: both should keep their padlocks and no block should repeat with **Each block once**. **Auto** should give a step back. Try **Upward**.
    - In **Variation**, drag each line of the share bar to its ends and check no share goes below 1% and the total stays 100. Use **−**/**+** with and without Shift. Grow the mix to 12 and shrink it to 2.
    - Lock two blocks, **Shuffle** several times, then change **Spread**, **Look** and a filter: the locked blocks and the shares should stay. **Choose** a block and check it arrives locked.
    - Compare **Fading patches** at **Crisp**, **Soft** and **Wide** with the same blocks placed in the world, and say whether the fade reads as intended or should be a wider gradient per patch.
    - In **Room**, add three required blocks by search and by **Pick block**, set counts and a size, and try each scheme and 1 to 4 blocks per surface. Check the block counts against the room's real surface areas, use **Next** and **Refine** on each surface, and build one suggestion to judge it. Note what a room needs that this version lacks.
    - At GUI scales 2, 3 and 4, check that the six mode buttons, the rule row and the footers fit without overlap. [ADR 0029](decisions/0029-palette-refinement-and-room-designer.md)
60. `scripts/build-smoke.sh` repeats the automated part in a clean Survival world: it drags in the color picker and applies it, arms **Build** from **Variation**, places a known mix where the pattern wants each block, checks the low-stock warning and a stand-in block, refills broken wall blocks with **Replace** while leaving an ore's gap, places a gradient laid by thickness, and places for free in Creative. Then, by hand, and once in the owner's pack:
    - Open the picker from the swatch in each mode that has one. Drag the square and the bars, scroll a bar, type a hex color and click a block in the list. **Cancel** and Esc should put the old color back.
    - Build a 10×4 wall and a 10×10 floor from a three-block mix, and a gradient wall from both **Start and end** and **Start, direction and thickness**. Compare each with the tab's preview, and say whether the blocks land where you expect.
    - Run down one block and check the HUD warns about the base block well before an accent block used much less. Run out and check the stand-in is the closest color you carry.
    - With **Replace** on, mine across a wall of one block with a few others mixed in. The first kind and the plan's blocks should refill, other kinds should leave gaps, and your pickaxe should stay in its slot.
    - Repeat on a dedicated server, and on one with an anti-cheat plugin if the owner plays on one. Note any kick, rubber-banding or rejected place.
    - At GUI scales 2, 3 and 4, check the picker window and the build rows in Variation and Gradient fit without overlap, and that the thickness slider shows its value. [ADR 0030](decisions/0030-palette-build-mode-and-color-picker.md)
61. The Chromium test `src/test/browser/ship-controls.test.cjs` repeats the browser part against a mocked relay: it picks a Go to point and sends it at the cruise height, draws an area, starts a survey and pauses, resumes and cancels it, and shows a view-only survey. Host tests step surveys over simulated flights. Then, by hand, in a cloned world with a craft whose controller supports Go to a point, and once in the owner's pack:
    - **Pick on map** a point a few hundred blocks away and choose **Go**. The craft should fly there at the cruise height.
    - Draw an area of about 512 × 384 blocks over unexplored terrain, mostly outside saved detail, and start a survey while aboard. Watch the legs fly, and check the map fills in and the survey completes, or names the chunks it missed.
    - Step off the craft, or fly away from it: the survey should pause and the craft hold. Board again: it should go on by itself.
    - Send another flight command while it runs: it should pause as taken over and wait for **Resume**.
    - Close the browser for a few legs, reopen it, and check the survey kept going. Repeat once on a dedicated server. [ADR 0031](decisions/0031-map-go-to-and-area-surveys.md)

62. `scripts/client-smoke.sh` covers the automated part of the [spawner check](SPAWNERS.md) in its clean flat world: it scans **World → Mob spawner** for the nearest spawner, then in Inspect mode aims at the spawner, waits for the aimed readout, left-clicks it, checks that the picked spawner's check is complete with odds and a count box, and that the overlay and the live range line draw. Then, by hand in a cloned world, and once on a dedicated server and in the owner's pack:
    - In a dark dungeon or a built spawner room, compare where mobs actually appear over a few cycles with the green and yellow-green tiles, and the mobs per minute with the estimate. Note any block the check calls blocked where mobs appear, or the reverse.
    - Fill the pink count box with mobs of the spawner's kind until the tab reports the limit, and check that the spawner stops until they leave the box.
    - Place a torch in the room, refresh, and check that the tiles turn blue and the spawner stops. Repeat with a blaze spawner, which should still spawn in some light.
    - Stand just inside and just outside the violet sphere and check that the live line and the spawner's spinning agree. With two or three spawners close together, stand on the cyan spot and check that all of them run.
    - Check that a check changes nothing: the spawner's timer and next mob, the mobs around, the time of day and the loaded area stay as they were, and no chunk generates.
    - Choose a spawner from a **Nearby** row, a farther one than the nearest, and check that the full check is for that spawner. Repeat from a client joined to a dedicated server.
    - Click a trial spawner and check that it says it isn't covered. In the owner's pack, check that modded spawn rules read as not modelled. [Spawner check](SPAWNERS.md) · [ADR 0032](decisions/0032-spawner-check.md)

63. `scripts/site-smoke.sh` repeats the automated part in a clean Survival world: it marks a 5×5 oak deck with **New site** and two clicks, keeps its polished andesite block by clicking it, takes Base from the Palette tab, checks the layout (one kept block, an eight-block accent ring, 24 blocks to place), paints a row on the layer editor by dragging, arms **Build this site**, checks ghosts draw, places the planned block by hand swap, refills a trim block with **Instant replace**, leaves a broken block outside the site empty, and checks the progress count and the saved site file. Then, by hand, and once in the owner's pack:
    - On an airship deck with Create andesite shafts through it, mark the deck, keep the shaft casing by kind, and give Base, Trim and Accent materials. Check the accent ring hugs each shaft and the trim follows the deck's edge.
    - Try each preset, **Turn**, a 50% blend and a ramp, and judge whether the result reads as one style. Save a pack and apply it to a second site.
    - Paint in the world with each brush, with **3×3** and with Shift, and on the layer editor across several layers. Check painted blocks follow the brush and **Erase** returns them to the rules.
    - Build part of the site in Survival with hand swap and **Instant replace**, and check ghosts disappear as blocks go in and line up with blocks at every side of the site.
    - Mark a site on an assembled Sable ship, fly the ship, and check the ghosts stay on the deck. Unload and reload the ship and check the Build page says when it can't be found.
    - Quit and rejoin, and check sites and packs come back. Repeat once on a dedicated server. [Site plans](SITES.md) · [ADR 0033](decisions/0033-site-plans.md)

64. `scripts/multiplayer-smoke.sh` covers the automated part of the [enderman teleport check](ENDERMEN.md) on a dedicated server: it summons a still enderman, selects it, asks for **Teleport odds** and waits for a finished check with a random layer, and takes a screenshot. `TeleportScanGameTests` compares draws with the engine teleport. Then, by hand in a cloned world, and once in singleplayer and in the owner's pack:
    - Trap an enderman in a 1 × 3 room with one open landing spot nearby and hit it with arrows. The share of arrows that leave it standing should be near the **fails all 64 tries** figure. Open more spots and check that the figure drops.
    - In daylight on open ground, watch a few endermen. Compare where they land over a few minutes with **Random landings**, and note any landing on a tile the check calls failed.
    - Check an enderman under a low cave ceiling and beside water: tiles should leave out spots with less than three blocks of room or water at the body, and **Failed landings** should show them.
    - Let one chase you from more than 16 blocks without looking at it. Its landings should fall inside the violet square of **Chase landings**. Put on a carved pumpkin and check that the Inspector says your stare can't anger it.
    - With mobGriefing on, check that blocks an empty-handed enderman takes are among those listed, and that one carrying a block sets it down on a listed spot. With mobGriefing off, the Inspector should say it can't.
    - Check that a check changes nothing: the enderman's position, target and carried block, the time of day and the loaded area stay as they were, and no chunk generates.
    - In the owner's pack, note any mod that changes enderman teleports or AI, since the check still reads such endermen as vanilla. [Enderman teleport check](ENDERMEN.md) · [ADR 0034](decisions/0034-enderman-teleport-check.md)

Only report checks actually run. Where diagnostics estimate reachability or future behavior, validate their labels and limits as well as their rendering.

## Change-based validation and evidence

Start from the changed behavior and its consumers. Pure browser-map modules have Node tests: run `node --test "src/test/js/*.test.mjs"` with Node 22 or later. The Chromium browser tests run with `node --test --test-concurrency=1 src/test/browser/*.test.cjs` and a local Playwright; `OBSERVATORY_CHROMIUM` and `OBSERVATORY_MAP_RESOURCES` optionally select a browser binary and an asset directory. Two terrain-motion tests depend on frame timing and can fail on a slow software renderer; rerun them before treating a failure as a regression. Gradle and CI don't run either suite yet. Pure model, policy, schedule and codec changes need focused host tests for the affected contracts; client/server adapter changes additionally need a target-version build and relevant runtime smoke checks. Installer changes need staging, validation, rollback and unrelated-file preservation checks. Documentation-only edits need a link/status review, not an unrelated game build. Broaden testing when a shared dependency, failure or unresolved concern justifies it.

For each handoff, record scope, exact command, actual result, environment and deferred checks in the [audit log](audit-log.md). Distinguish these proof levels:

| Evidence | What it establishes |
| --- | --- |
| Code present | Implementation exists; no claim it compiles or runs |
| Host checks pass | The tested pure logic or tooling passed in the recorded environment |
| Target build passes | Sources compile and package against the pinned dependencies |
| Runtime smoke passes | The recorded integrated-client or dedicated-server workflow worked |
| Pack-qualified | The workflow worked with the recorded pack/configuration snapshot |

A stronger label requires its own evidence. A dependency download failure is a blocked build, not a passing or failing game test. If a layer cannot be exercised here, leave the precise command and a short observable checklist for the next session.

## Builds and installable bundles

The implementation provides a Gradle wrapper, a Python packaging validator and Windows PowerShell installation scripts. The repository is public; an open-source license has not been selected. The metadata's All Rights Reserved value is not an open-source permission grant.

From the repository root, with Java 21:

```sh
./gradlew --no-daemon check build --console=plain
./gradlew --no-daemon runGameTestServer --console=plain
python3 scripts/package_build.py --output-dir build/distribution
```

On Windows use `.\gradlew.bat` and `python` instead. Packaging needs Python 3.11 or later. The distribution contains the JAR, `build-metadata.json`, `SHA256SUMS`, the Windows install ZIP and the separate GitHub updater ZIP. See [NEXT](NEXT.md) for verified build and runtime results.

## Update a test profile on Windows

Use `Observatory-Updater.zip` from the successful [Build Observatory](https://github.com/dominic-pasquarelli/observatory/actions/workflows/build.yml) artifact. Extract it to a writable folder outside the Minecraft instance. Install GitHub CLI (`gh`) and run `gh auth login` once.

1. Open the cloned test profile in CurseForge and choose **Open Folder** from its menu. Copy the absolute profile path.
2. Close Minecraft. Double-click `Update-Observatory.cmd` and enter the path when prompted.
3. For later builds, double-click the same launcher after closing Minecraft. It checks the configured profile and skips replacement when the verified JAR is already installed.

The launcher saves one profile path per extracted folder in `observatory-profile.json`. Delete the configuration file to select another profile, or keep a separate extraction for each profile. The launcher installs only when you open it. Follow the [CurseForge app setup](#curseforge-app-managed-updates) for automatic installation.

## Install from a downloaded bundle

Use `Observatory-Windows-Install.zip` from the [build artifact](https://github.com/dominic-pasquarelli/observatory/actions/workflows/build.yml) or the versioned Windows installer provided with the build. Install from the downloaded JAR without installing GitHub CLI, a JDK or Python.

1. Extract the whole ZIP outside the Minecraft instance.
2. In CurseForge, choose **Open Folder** from the cloned test profile's menu and copy the folder path. Close Minecraft.
3. Double-click **Install-Observatory.cmd**, paste the full profile path, and confirm the version and destination shown.

To preview a bundle in PowerShell without installing, run `.\Install-Observatory-Bundle.ps1 -WhatIf` and enter the same path. A profile missing CurseForge metadata or using a different game or loader version is rejected.

To use the raw JAR and its metadata instead, keep `Install-Observatory.ps1` and `ObservatoryDistribution.psm1` together in the repository's `scripts` folder. In Windows PowerShell 5.1 or later, from the repository root:

```powershell
.\scripts\Install-Observatory.ps1 `
  -JarPath 'C:\Downloads\observatory-bundle\observatory-1.21.1-neoforge-0.1.0-alpha.12.jar' `
  -ProfilePath 'C:\Games\CurseForge\minecraft\Instances\Observatory Test' `
  -WhatIf
```

Replace both example paths with the actual bundle and cloned profile. Minecraft must be closed even for this preview. Remove `-WhatIf` to install after reviewing the selected destination. Keep the profile's original game and loader versions.

The installer validates bundle metadata, platform dependency declarations and checksums, stages and rechecks the JAR, and identifies installed Observatory files by mod metadata. It backs up those files to the profile's `observatory-backups` directory and restores them if the transaction fails. It preserves other mods, worlds and game configuration and refuses unrecognized destination-file collisions. Restart Minecraft after installation.

To roll back, close Minecraft and reinstall an earlier verified bundle using the same command. Previous Observatory JARs are also retained in the printed backup directory; do not remove other mods during recovery.

## Update only the browser map

Install alpha.36 or newer once to enable browser-only updates. After that, a compatible `Observatory-<version>-Map-Update.zip` can update the map while Minecraft is running. This package works with integrated singleplayer and dedicated servers.

1. Extract the map-update ZIP outside the profile on the machine that runs Minecraft. Use a bundle from the Observatory project, since its files are served as executable browser code from the map's origin.
2. Run **Stage-Observatory-Map.cmd** and select the Minecraft profile or dedicated game directory. On Linux or macOS use `python3 observatory_map_bundle.py --profile /srv/minecraft` from the extracted folder. The stage updates `config/observatory-map/browser.zip`.
3. Open `/observatory_map manage` and choose **Settings → Apply update**. In Minecraft, `/observatory_map reload` does the same activation. For a dedicated console, use `observatory_map reload`. Refresh an existing tab after command-based activation.

The browser refresh from the management panel restores framing and follow on the same listener. The active update survives listener and game restarts. Use **Roll back** or `/observatory_map rollback` to switch to the previous map. The regular installer still handles updates to Java code or Minecraft-side capabilities.

With a map bearer, `GET /api/v1/web-update` returns the active version, bundle ID, source, staged status and rollback availability. A management bearer can send an empty-body `POST` to activate the staged file, or `POST /api/v1/web-update?action=rollback` to switch to the previous generation. The loopback listener accepts a fixed bundle format and exact browser API version. It verifies all file hashes before activation.

## Script an update from GitHub

The same GitHub updater can run directly from the repository's `scripts` folder. Use a locally authenticated GitHub CLI.

```powershell
.\scripts\Update-Observatory.ps1 `
  -ProfilePath 'C:\Games\CurseForge\minecraft\Instances\Observatory Test' `
  -WhatIf
```

Remove `-WhatIf` to download and install. Optionally add `-RunId 123456789` to select a particular eligible run. The script verifies the workflow identity, successful completion, `main` branch, push event and artifact commit before invoking the installer. A PR build or manual build run is not an eligible updater source. It refuses installation when no eligible artifact exists or the artifact has expired.

The [build workflow](../.github/workflows/build.yml) is configured for `main` pushes, pull requests and manual dispatch, including a real headless GameTest run and a Windows installer-test job. Installable artifacts are retained for 30 days. Downloading Actions artifacts requires GitHub sign-in even though the source repository is public; the updater uses local `gh` authentication. The [release workflow](../.github/workflows/release-draft.yml) is manual: an existing matching version tag is required, and the workflow creates an **unpublished prerelease draft**. It does not publish a release automatically. Workflow files existing is not evidence of a successful hosted run.

The [graphical smoke workflow](../.github/workflows/client-smoke.yml) opens Observatory in a disposable integrated Survival world and saves screenshots. Its palette job runs `scripts/palette-smoke.sh`, which clicks and types through the Palette tab, picks a placed block, compares in-game block colors with the same vanilla textures averaged outside the game, checks measured texture patterns, clicks **Flag** through avoid, hide and none, switches **Flags** and **Look**, and checks how flags rank and hide blocks. To repeat it with mods, run `python3 scripts/fetch_test_mods.py --set palette --output build/test-mods/palette`, which downloads pinned Create, Create Aeronautics, Sable, Chipped and Rechiseled builds and their libraries from Modrinth and checks their SHA-512 hashes, then run the smoke with `OBSERVATORY_TEST_MODS=$PWD/build/test-mods/palette`. The script copies those JARs into its disposable profile only; never commit them. `scripts/build-smoke.sh` drives the color picker, build mode and instant replace for [gate 60](#validation-gates); it is not in the workflow yet. Its bees job runs `scripts/bee-smoke.sh` for [gate 55](#validation-gates). Its villages job runs `scripts/village-smoke.sh` for [gates 56 and 57](#validation-gates). The [multiplayer smoke](../.github/workflows/multiplayer-smoke.yml) uses real loopback TCP connections to separate NeoForge and vanilla servers. It checks denied and authorized inspector access and a connection without an Observatory channel. See [NEXT](NEXT.md) for run results and remaining playtests.

## CurseForge app-managed updates

The app's default channel picks up approved, published **Release** files. CurseForge also documents opt-in Beta and Alpha channels. For a new project, plan for a published Release for default discovery. A published Beta may appear to users who opt in, and an Alpha-only listing can't bootstrap app discovery. Check the chosen channel in the app after approval. Observatory is the listing to publish. Your All of Create profile and world can stay private. See [CurseForge file channels](https://support.curseforge.com/support/solutions/articles/9000197242) and [project submission](https://support.curseforge.com/support/solutions/articles/9000197241-creating-and-submitting-a-project).

### Preview a file now

In GitHub Actions, run **Preview or submit a CurseForge file** on `main`. Enter the successful `main` push build as `run_id`, its exact mod `version`, and the intended `release_type`. Keep **Submit to CurseForge for moderation and manual release** off. The [workflow](../.github/workflows/curseforge-draft.yml) downloads and verifies the bundle and shows the JAR, commit, SHA-256, game and loader tags, and release channel in its log. It works before a CurseForge project or author token exists.

The same preview works on a locally downloaded, extracted bundle with Python 3.11 or later. Replace `<commit>` with the `commit` from `build-metadata.json`, and use the bundle's `modVersion` as the next argument.

```sh
python3 scripts/curseforge_upload.py preview /path/to/bundle '<commit>' 0.1.0-alpha.12 alpha
```

### Enable publishing after the playtest

The one-time author setup is to create a **Minecraft Mods** project. The plain `observatory` slug is already used by another mod. A title such as **Observatory: Debug Tools** keeps the listing distinguishable if available. The in-game title is **Observatory**.

1. From the CurseForge author dashboard, get the project's numeric ID and generate an upload token. Save the ID in the GitHub repository's Actions variable `CURSEFORGE_PROJECT_ID` and the token in the Actions secret `CURSEFORGE_UPLOAD_TOKEN`. See [CurseForge Upload API](https://support.curseforge.com/support/solutions/articles/9000197321).
2. Run the same workflow with **Submit to CurseForge for moderation and manual release** on. Set the tested version and choose the desired CurseForge channel. The workflow submits the verified JAR with manual release enabled.
3. Review the file after moderation and publish it from the author dashboard. Once the listing syncs, install it through CurseForge into the chosen profile. If the profile already has a test copy, close Minecraft and remove the old Observatory JAR before adding the app-managed copy.
4. In the app, set the update check frequency under **Settings → Addons → Updates** and switch on **Auto Install Updates** under CurseForge's Minecraft settings. For a dedicated server, coordinate the Observatory update with the server operator so inspecting clients keep the same protocol version. See [CurseForge automatic updates](https://support.curseforge.com/support/solutions/articles/9000193488#set-up-automatic-mod-updates).

### Author listing draft

Use the [project icon](assets/observatory-icon.png) with the proposed **Observatory: Debug Tools** listing.

**Summary**

Read-only mob paths, village diagnostics, and world heatmaps for Minecraft Java.

**Description**

Observatory adds an in-game inspector for designing villages, livestock enclosures and spawn-proof areas. Watch live mob paths and destinations, record a mob's observed movements, inspect villagers' schedules and bed reservations, and compare connected terrain with nearby fence gates closed or open. Scan hostile ground-spawn candidates, sky and block light, chunk activity and slime chunks at a chosen height.

This early build targets Minecraft Java 1.21.1 and NeoForge 21.1.265. Enter /observatory to open the panel. Use Toggle mob inspection and click a fence to see a pen roster and suggested horse pair. Install matching versions on the server and inspecting client for authorized world diagnostics. Client view supports locally tracked mobs and movement recording when server data is unavailable. Spawn and terrain scans are bounded estimates of loaded world data.

## Distribution test command

```sh
python3 -m unittest discover -s src/test/python -v
```

PowerShell installer tests require `pwsh` on PATH or its absolute path in `OBSERVATORY_PWSH`; report skipped tests when it is absent. Script logic has been exercised under Linux with PowerShell and mocked process discovery. Actual Windows/CurseForge installation and in-game integration remain separate validation gates.

## Primary references

- [CurseForge cloning](https://support.curseforge.com/support/solutions/articles/9000273156-cloning-a-modpack-and-setting-a-different-minecraft-version)
- [CurseForge private profile export/import](https://support.curseforge.com/support/solutions/articles/9000198501-exporting-modpacks)
- [NeoForge build and dedicated-server testing](https://docs.neoforged.net/docs/1.21.1/gettingstarted/)
- [Downloading GitHub Actions artifacts](https://docs.github.com/en/actions/how-tos/manage-workflow-runs/download-workflow-artifacts)
- [GitHub CLI artifact downloads](https://cli.github.com/manual/gh_run_download)
