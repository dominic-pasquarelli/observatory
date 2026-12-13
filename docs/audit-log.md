---
title: Validation and audit evidence
status: living
updated: 2026-12-13
---

# Validation and audit evidence

Newest entries first. Record work actually performed: scope, environment, exact checks, actual results, limitations and next action. Do not turn pending tests into passing evidence. [NEXT](NEXT.md) owns the current summary; [testing](TESTING_AND_UPDATES.md) defines evidence levels.

## 2026-12-13 — Alpha.54 site plans and the enderman teleport check

Scope: the owner's fourth sweep. It adds [site plans](SITES.md) ([ADR 0033](decisions/0033-site-plans.md)): a client-only Site tab with a pure layout model, and build mode reading a `BlockPattern`. It adds the [enderman teleport check](ENDERMEN.md) ([ADR 0034](decisions/0034-enderman-teleport-check.md)): exact landing odds, triggers, stare, chase and blocks. Protocol 16 → 17.

It covers host tests, server GameTests, a graphical client smoke for sites and the TCP multiplayer smoke for endermen. It does not cover a real build, a Sable ship, a real GPU, watching real endermen, or the owner's pack.

Environment: Linux cloud container, Java 21, NeoForge 21.1.265 development client, GameTest server and dedicated server, Xvfb with software rendering, xdotool.

Checks:

- **`./gradlew check build`**: passed, 657 Java tests with none failing (606 before). Site tests cover layout roles, blends, ramps, presets, the JSON codec and box limits. Teleport tests cover the draw, descent, body cuts, the tally and the codec.
- **`./gradlew runGameTestServer`**: all 63 required GameTests passed in three runs in a row.
  - **Teleport tests:** 1,500 seeded draws match the engine teleport called by reflection one by one, and landing odds agree with 20,000 engine draws within 5σ + 0.01. A check leaves the enderman, its random, the level's random, time, chunks and entities unchanged.
  - **Fix:** the first merged run failed the spawner test's "idle with no player" check, because the teleport test's registered mock player lingered in the shared level. The viewer is now a detached `ServerPlayer`.
- **`scripts/site-smoke.sh`** (new; Xvfb, software rendering): passed, exit 0, with real clicks in a clean Survival world.
  - **Marking and keeping:** marked a 5×5 oak deck with **New site** and two clicks, and kept its polished andesite by clicking it.
  - **Styling:** took Base from the Palette tab. The layout gave 1 kept, 8 accent, 11 trim, 5 base and 24 to place.
  - **Painting:** dragging on the layer editor painted 4 cells.
  - **Ghosts:** 24 ghosts drew over 35 frames.
  - **Building:** hand swap placed spruce planks in a broken base spot, and instant replace refilled a trim spot with dark oak planks. A broken block outside the site stayed empty. Progress read 2 of 24, and the site file was saved.
  - **Fixes found by earlier runs:**
    - page switching did nothing, because the panel only rebuilds on a tab change;
    - the first paint rebuilt the tab and ended the drag;
    - a dirty flag was never cleared.
- **`scripts/multiplayer-smoke.sh`**: passed, exit 0, with a NeoForge dedicated server and a client over loopback TCP. A summoned still enderman was selected, and a teleport check finished with a random layer: 0.498 of tries land and the chase layer 0.5 in the flat world. The earlier permission, scan, addon-fallback and vanilla-connection steps still passed. The dedicated server started with the new client classes present.

Limitations:

- The teleport screenshot shows the World tab, so the enderman Inspector text and the tiles were not looked at.
- Sable ship sites run only through the reflection adapter's fallback; no ship was present.
- Ghost rendering was seen only with software rendering.
- `PaletteSection` was not split.

Next action: the manual gates 63 and 64.

## 2026-12-13 — Alpha.53 spawner check ported onto main

Scope: the full [spawner check](SPAWNERS.md) from the unmerged branch of PR #14, ported onto alpha.52 instead of merged, at the owner's choice ([ADR 0032](decisions/0032-spawner-check.md)). It keeps alpha.50's Nearby rows and picking ([ADR 0028](decisions/0028-spawner-rows-in-nearby.md)) and replaces the sampled spawner tiles with the check: attempt space at three feet heights, count box, player range, the spot that runs several spawners, and exact attempt odds. Protocol 15 → 16.

It covers host tests, the server GameTests and the graphical client smoke in a clean flat world. It does not cover a real spawner room over time, a client joined to a dedicated server, or the owner's pack.

Environment: Linux cloud container, Java 21, NeoForge 21.1.265 development client and GameTest server, Xvfb with software rendering.

Checks:

- **`./gradlew check build`**: passed, 606 Java tests with none failing (580 before, plus the branch's spawner math, codec and text tests). The branch's own query-target codec test was dropped, since main's `SnapshotCodecTest` covers the `WorldTarget`.
- **`./gradlew runGameTestServer`**: all 60 required GameTests passed. The spawner parity test replayed 20,000 attempts through the game's own checks: body fits 0.5675 checked against 0.5665 replayed, spawns 0.5597 against 0.5590. The same tests check picking through `WorldTarget` (another dimension, outside the radius, unloaded, not a spawner), nearby sites, an uninitialized spawner and that a check leaves the timer, next mob, time, entities and chunks unchanged.
- **`scripts/client-smoke.sh`** (Xvfb, software rendering): passed, exit 0. It scanned **World → Mob spawner** for the nearest spawner, aimed at it and got the aimed readout, left-clicked it in Inspect mode and got a complete check (243 cells, fit 0.62, spawns 0 in the lit flat world), and drew the overlay and the live range line. The rest of the smoke, including overlays, SDK controls and both JSON export sources, still passed.
- **Documentation:** relative links and anchors across `README.md` and `docs/` resolved; the JSON schema parses.

Limitations: the parity room is sealed and built by the test, not a real dungeon. Modded spawn rules, trial spawners and modded spawner blocks stay unmodelled.

Next action: the manual [gate 62](TESTING_AND_UPDATES.md#validation-gates).

## 2026-12-13 — Alpha.52 Go to points picked on the map and area surveys

Scope: the owner's third sweep, of the browser map ([ADR 0031](decisions/0031-map-go-to-and-area-surveys.md)). In-game protocol unchanged at 15.
- **Pick on map** for the ship panel's Go to point.
- Server-side area surveys that fly a craft's controller over a rectangle until the map has saved terrain detail, with a Java API (`ObservatorySurveys`) and HTTP routes under `/api/v1/airships/{id}/survey`.
- The **Explore area** panel.

It covers host tests, browser tests against a mocked relay, and the routes on a real dedicated server without an airship mod. It does not cover any real flight, a real controller, a craft in telemetry, or the owner's pack.

Environment: Linux cloud container, Java 21, NeoForge 21.1.265 development server, Node 22, the preinstalled Chromium through Playwright.

Checks:

- **`./gradlew check build`**: passed, 580 Java tests with none failing or skipped. New tests cover:
  - lane planning, fill legs and coverage (`SurveyPlannerTest`);
  - the survey state machine over simulated flights: completing on lanes alone; fill passes when terrain loads less widely than the lanes assumed; each pause and resume; takeovers, refusals, unanswered legs and stalls (`SurveyRunTest`);
  - the manager against a real `ShipControlRelay` with a fake clock and telemetry: the order of refusals, the commands it sends and holds (`SurveyManagerTest`);
  - the HTTP routes' keys and statuses (`ControlHttpTest`).
- **`node --test "src/test/js/*.test.mjs"`**: passed, 169 tests, including the new `area-survey.test.mjs`.
- **`node --test --test-concurrency=1 src/test/browser/*.test.cjs`**: passed, 54 tests. New ship panel tests in Chromium:
  - a picked Go to point is sent at the cruise height;
  - an area drawn with two clicks starts a survey that is paused, resumed and cancelled;
  - a view-only link shows a paused survey but can't change it.
  A screenshot showed the area, the legs and the panel as intended.
- **Survey routes on the dedicated development server** (a one-off script using `scripts/seed_smoke.py`'s server harness, not committed): passed.
  - `GET` with the map key answered with the default suggestion.
  - A wrong key and a `PUT` with the map key answered `401`.
  - A `PUT` for a craft telemetry doesn't report answered `409`, a missing altitude `400`, and a pause without a survey `404`.
  - Capabilities listed the routes, and the log had no survey errors.
  The first run read capabilities with the management key and got `401`: the route takes the map or telemetry key, so the script was wrong, not the server.

Limits: "aboard" is a distance from the craft, because telemetry has no passenger list. Nothing has flown a survey. Next: [gate 61](TESTING_AND_UPDATES.md#validation-gates) once a controller supports Go to a point.

## 2026-12-13 — Alpha.51 palette build mode, instant replace and color picker

Scope: the owner's second palette sweep ([ADR 0030](decisions/0030-palette-build-mode-and-color-picker.md)), client only, protocol unchanged at 15.
- A color picker behind the swatch.
- Build mode, which moves the block a mix or gradient wants at each spot into the hand from the player's inventory.
- Instant replace, which refills broken blocks from the pattern.

It covers compile, unit tests and two graphical runs in a clean integrated world. It does not cover real builds, a dedicated server, anti-cheat plugins, other GUI scales, a real GPU, or the owner's pack. The bee, village, client and multiplayer smokes were not rerun on this tree; their code did not change.

Environment: Linux cloud container, Java 21, NeoForge 21.1.265 development client, Xvfb at 1280×800 with Mesa software rendering, a flat world with vanilla resources.

Checks:

- **`./gradlew check build`** on the final main tree: passed, 559 Java tests with none failing or skipped, and the SDK consumer check. New tests cover:
  - each block's share over sixteen 64×64 wall and floor slices for scatter, patches and fades, and that patterns depend only on position (`BuildPlanTest`);
  - gradient spans between two blocks, diagonally, and by thickness; blends that only reach neighboring steps; duplicate blocks merged into one share (`BuildPlanTest`);
  - the closest carried stand-in, and the low-stock rule weighted by share, so an accent block at 5% with 4 left is not low while a base block at 50% with 20 left is (`BuildPlanTest`);
  - which broken blocks instant replace refills (`ReplaceRuleTest`) and HSV conversions that keep hue through grey (`HsvTest`).
- **`scripts/build-smoke.sh`** (new) in a Survival world: passed. With real mouse clicks it dragged the picker's square, checked the live source and closest blocks, and clicked **Done**: the panel came back with the picked color. **Build** in Variation armed the mix and closed the panel. With a known three-block mix it placed six ground blocks by right-click, each the block the pattern wanted with the pickaxe left in its slot. The HUD warned about andesite and not the others; with granite gone, andesite stood in. With **Replace** on it broke four wall blocks: three stone blocks were refilled from the pattern with the pickaxe back in hand, and the coal ore left a gap. It placed three steps of a gradient laid east by thickness, and one block in Creative that the player did not carry. Screenshots of the picker, Variation and Gradient build rows, the HUD and the refilled wall were reviewed by eye.
- **`scripts/palette-smoke.sh`**: passed on the same tree, after the tab's swatch, labels, sliders and footers were refactored.

Fixed during the runs: the Variation and Gradient footers squeezed ten buttons, so labels were cut off. **Build** and **Replace** moved to a build row of their own. The smoke fixture's own timing and aim were also corrected.

Limits: each spot's block is computed on the client, so a server that rejects a fast slot swap or a placement would show as a failed place; this was not seen in the integrated world. Next: [gate 60](TESTING_AND_UPDATES.md#validation-gates).

## 2026-12-13 — Alpha.50 spawner rows and palette refinement

Scope: the owner's first sweep of the panel.
- Spawner rows in **Nearby** and checking a chosen spawner, protocol 15 ([ADR 0028](decisions/0028-spawner-rows-in-nearby.md)).
- Palette refinement, percent shares, fading patches and the **Room** mode ([ADR 0029](decisions/0029-palette-refinement-and-room-designer.md)).

It covers compile, unit tests, server GameTests and the graphical palette run in a clean integrated world. It does not cover the spawner rows on screen or over a real connection, the other three graphical smokes on this tree, a dedicated-server smoke, other GUI scales, a real GPU, or the owner's pack.

Environment: Linux cloud container, Java 21, NeoForge 21.1.265 development client and GameTest server, Xvfb at 1280×800 with Mesa software rendering, a flat Survival world with vanilla resources.

Checks:

- **`./gradlew check build`** on the final tree: passed, 540 Java tests with none failing or skipped, and the SDK consumer check. New tests cover:
  - shares that always add up to 100 with a 1% floor when set, moved, added and removed (`SharesTest`);
  - gradient pins that hold while other steps are matched around them, and alternatives for one step (`GradientsTest`);
  - locked blocks kept by a suggestion, mixes of 12, the fade order and the fading layout's exact shares (`VariationAndWallTest`);
  - room targets (floor darker, ceiling lighter, walls away from the required blocks), no block reused, counts that cover each surface (`RoomPlanTest`);
  - shuffle, lock, choose, resize, gradient swaps and the room's required list in the tab's state (`RefineStateTest`);
  - spawner rows, the 32-row cap, the targeted World request and its codec bounds (added with the spawner work).
- **`./gradlew runGameTestServer`** on the merged tree before the last palette-only fixes: all 58 required tests passed, 4 of them new for spawner rows and the targeted check. Server code did not change afterwards.
- **`scripts/palette-smoke.sh`** on the final tree: passed. Beyond its earlier steps it swapped, chose and released a gradient step, set a 1% share, locked a block and shuffled around it, grew the mix to seven with **Fading patches**, and planned a 9×11×5 room around a bookshelf and a red carpet. Screenshots of Gradient, Variation, Fading patches and Room were read by eye.

Found and fixed during the runs:

- A swapped gradient step was not readable through the SDK until the next frame. Pins now rematch at once.
- Footer buttons were sized for the shorter of their two labels, clipping **Choose**.
- In vanilla the room's walls came back as one glazed-terracotta block. Surfaces now pass over ores, machines and blocks with a front, and relax look, spread and then material when too few blocks fit.
- Four rows of room tiles left the preview about two blocks tall. Surfaces now share one row.

Limits seen and left: with vanilla blocks and **Any texture**, the room's ceiling for that test was target blocks and iron blocks, which matches the color but not anyone's taste; **Even texture** or a flag is the current remedy. The gradient's **Direction** button keeps its old label when the direction is set through code instead of by clicking it.

Next: the manual gates [13](TESTING_AND_UPDATES.md#validation-gates) and [59](TESTING_AND_UPDATES.md#validation-gates).

## 2026-12-13 — Alpha.49 panel and overlay polish

Scope: the client-only look-and-layout pass in [ADR 0027](decisions/0027-panel-navigation-and-readable-overlays.md):
- the grouped tab column and its number keys (`PanelTabs`, `NavButton`, `PanelLayout`, `ObservatoryScreen`);
- the regrouped **Overlays** switches;
- thicker and see-through lines for the selected mob (`OverlayRenderTypes`), in-world labels (`WorldLabels`), and the HUD plates and legend (`HudCards`, `HudLegend`);
- the **Labels** and **HUD legend** preferences.

It covers compile, unit tests and graphical runs in clean integrated worlds. Protocol and server code are unchanged, so GameTests and the dedicated-server smoke were not rerun. It does not cover other GUI scales or window sizes, a real GPU, shader packs, a minimap mod beside the legend, or the owner's pack.

Environment: Linux cloud container, Java 21, NeoForge 21.1.265 development client, Xvfb at 1280×900 with Mesa software rendering, flat Survival worlds.

Checks on the final tree:

- **`./gradlew check build`:** passed, 495 Java tests with none failing or skipped. The 16 new tests cover:
  - every tab shown once, number keys matching the visible order and opening nothing out of range, stepping that wraps, and a translation for every group title and tab purpose, which the key scan can't see (`PanelTabsTest`);
  - labels dropped out of range or behind the camera, the nearest kept at the cap, labels stacked a line apart on one spot, a far label raised clear of a nearer one in front of it, raising that follows the screen when looking down, repeats merged, and a steady on-screen size (`WorldLabelsTest`);
  - a legend that lists only the values in the scan, light and structure layers, wander heat against reach marks, and gate surfaces only for a gate comparison (`HudLegendTest`).
- **`scripts/client-smoke.sh`, `village-smoke.sh`, `bee-smoke.sh`, `palette-smoke.sh`:** all four passed before the change and again after it, using the new keys (3 Routes, 7 Village, 8 Overlays, 9 Palette). The village and bee runs were repeated on the final tree; the client and palette runs predate only the last fix below, to the switch labels. The scripts find buttons by label, so a pass shows that every tab, the regrouped Overlays switches and the moved **Export JSON** still work, and that each overlay draws a frame with labels and the legend on. Screenshots from these runs were read by eye for layout.

Found and fixed:

- **Render-thread hang.** The first label stacking raised a label by a fixed step until nothing overlapped. Rounding left a raised label a hair inside the step, so the loop never ended once two labels shared a spot, and the village smoke timed out. Placement now works on screen, each move clears one plate, and the loop is bounded by the number of placed labels.
- **Hidden label text.** The plate the font draws sits slightly in front of its own text, so depth-tested labels showed only fragments. The plate and the text are now separate passes with the text lifted clear.
- **Oversized and overlapping labels.** Labels kept the name-tag size up close and were stacked by world distance, so a close bell label was huge and labels in line with the camera covered each other. They now keep one on-screen size out to mid range and are stacked by where they land on screen.
- **Switch labels under their box.** On the Bees tab's seven narrow switches the label ran under the on/off box. The label is now centred beside the box and scrolls when it can't fit, as **Hazards** still does at this window size.
- The color swatch on Overlays switches overlapped **Attack targets**; it is now a bar inside the button's left edge.

Limitations: this is one window size on software rendering. Looks were judged from screenshots, not by playing. The Navigation screen, the Palette tab's internals and the bee overlay's markers were not restyled or labelled. [Gate 58](TESTING_AND_UPDATES.md#validation-gates) holds the manual checks.

## 2026-12-11 — Alpha.48 wander odds

Scope: the new [wander odds](WANDER_ODDS.md):
- pure best-of-ten odds (`dev.observatory.wander`);
- the engine's random-position checks copied over loaded terrain (`WanderSampler`);
- each mob's rule read from its goals or brain (`WanderRule`);
- the server scan and model worker;
- protocol 14;
- the Inspector, Village, Enclosure and Overlays controls and the heat overlay.

It covers compile, unit tests, GameTests on a clean server and graphical runs in a clean integrated world. It does not cover real mobs watched over days, a dedicated server with a connected client, or the owner's pack.

Environment: Linux cloud container, Java 21, NeoForge 21.1.265 development client and GameTest server, Xvfb with Mesa software rendering, flat Survival worlds.

Checks on the final tree:

- **`./gradlew check build`:** passed, 479 Java tests with none failing or skipped. The 18 new tests cover:
  - the exact odds against a replay of the engine's ten-draw loop, ties going to the first draw, the area pull equal to the average of single starts, and a deep column against a ledge (`WanderGridTest`);
  - the codec's limits and rejections, including a bad box or share in either rule, and a worst-case view under 80 KiB (`WanderCodecTest`). The worst-case snapshot with every overlay stays under the 1 MiB limit (`SnapshotCodecTest`);
  - the panel text, which keeps next pick, area pull and path cost apart, never rounds a real chance to zero, and never calls the box a wander distance (`WanderTextTest`);
  - the even-share scale (`WanderHeatTest`).
- **`./gradlew runGameTestServer`:** all 54 required tests passed, 4 of them new.
  - **Draws:** for a villager, a cow and a creeper, every offset in a 21×15×21 box matched `LandRandomPos` and the `GoalUtils` checks, scores included. The log line reads "7378 kept, 4886 moved to the surface, 32312 dropped, 0 differences".
  - **Deep ground:** the engine sent 5 draws to the top of a floating 5-block pillar and 1 to a one-block ledge, and the odds came out exactly 5 times as high.
  - **Rules:** a cow, creeper, iron golem, villager outside a village, spider, tethered sheep, and a cow in a one-block pool each got the rule its goals give. The cow in water drew from the wider box with the plain-stroll fallback.
  - **Side effects:** a whole check on a cow by grass and stone left saved data, navigation, the time and the loaded chunks unchanged. Next-pick odds and staying put added up to one, and grass drew more than twice the pull of stone.
- **`scripts/village-smoke.sh`:** passed in a clean integrated world. After the village steps, it clicked **Wander** for the selected farmer, and the Inspector showed its odds:
  - The next pick followed the stroll near its workstation: 2.3% stays put and 5.6% unreachable. The odds and staying put added up to one.
  - The area pull covered 2,242 standing spots. Its likeliest spot was the top of the two-high stone wall around the walled-in bed, at 3.2 times an even share, outlined as out of reach.
  - **Wander heat** switched to **Area pull** in Overlays, and the heat tiles drew in the world.
- **`scripts/client-smoke.sh`:** passed with the new footers: the Inspector's three scan buttons, and the Enclosure tab's five buttons, whose **Hide marker** label still fits and was clicked.

Found and fixed:

- The view carried only the area rule, so a villager at work showed its free-stroll box for both answers, and "not drawn" looked like "no odds". The view now carries the next-pick and area rules separately.
- In water, the water-avoiding stroll draws again with the plain stroll when every draw fails. The model left that out, overstating "stays put". It is now modelled, and the rules GameTest covers a cow in water.
- The first overlay colored odds against the likeliest spot. On near-even ground every tile came out a teal close to grass, and the deep-ground spot barely stood out. Tiles are now colored against an even share: faint white near even, magenta likelier and blue less likely, so the red and amber reach marks keep their meaning. The panel gives the likeliest spot as a multiple of an even share. Before that change it read "under 0.1%" for the area pull.
- The parity test's engine calls wrote the shared path type cache inside neighbouring tests' areas, failing a pen test. They now invalidate that area afterwards.

Limitations: the odds are checked against the engine's draw rules, not against where real mobs went over many strolls. Gate 57's manual part, a dedicated server with a client, and the owner's pack remain. [Gate 57](TESTING_AND_UPDATES.md#validation-gates)

## 2026-12-11 — Alpha.47 village check

Scope: the new [village check](VILLAGE_CHECK.md): an engine-equivalent ground route search, a mapping flood, the server scan and report, protocol 13, and the **Village** tab and overlay. It covers compile, unit tests, GameTests on a clean server and graphical runs in a clean integrated world. It does not cover real villagers watched through a day, a dedicated server with a connected client, or the owner's pack.

Environment: Linux cloud container, Java 21, NeoForge 21.1.265 development client and GameTest server, Xvfb with Mesa software rendering, flat Survival worlds.

Checks on the final tree:

- **`./gradlew check build`:** passed, 461 Java tests with none failing or skipped. New tests:
  - the pure day order, outcomes and search-again rule (`VillageRoutesTest`);
  - the codec's limits and rejections, including routes as byte steps and a worst-case village view (`VillageCodecTest`). The worst-case snapshot with every overlay stays under the 1 MiB limit (`SnapshotCodecTest`);
  - findings, their levels and order, and that the box never reads as a wander limit (`VillageReportTest`);
  - the panel text, clock times and walk-area strips (`VillageTextTest`), and the village request rate apart from the bee one (`InspectionRequestBufferTest`).
- **`./gradlew runGameTestServer`:** all 50 required tests passed, 2 of them new.
  - **Routes:** `WalkSearch` matched `villager.getNavigation().createPath` node by node from 4 starts to 11 targets at two accuracies, with wooden doors, iron doors and a shortened follow range. The log line reads "137 routes reached, 127 fell short, all as the engine".
  - **Village check and side effects:** around a bell with an open bed, a composter and a walled-in bed, the farmer's three routes arrived, the walled bed's route fell short with a pin where it stopped, no day route left the unreached bed, and a finding named the villager. Before and after the check, the villagers' saved data, navigation, six brain memories, the POI tickets and types, the day and game time and the loaded chunk count were unchanged. A single-villager check held only that villager.
  - Adding a GameTest moved the test grid so two bee tests' captures started on chunk edges that weren't ticking. Those tests now force-load their margin and wait for it to tick.
- **`scripts/village-smoke.sh`:** passed in a clean integrated world. The fixture had a bell, an open bed, a composter, a farmer, and an unemployed villager whose bed sits inside a two-high stone ring.
  - Clicking the bell opened the **Village** tab. The check found 2 villagers, 9 planned routes (7 arrive, 2 fall short), 9,397 standing spots and 386 marks: 2 short pins and 384 spots where ground leaves the 97×97 box.
  - The findings named the walled villager's bed route and its day route as falling short. They also listed the missing workstation, then noted where ground leaves the box.
  - Key `9` switched tabs. **Selected villager** checked the farmer alone: 6 of 6 routes arrive. The **Day** toggle hid that layer, and **Clear** emptied the tab.
  - `scripts/bee-smoke.sh` still passed with the ninth tab: 8 runs of 3 days modelled 54 honey deliveries. `scripts/client-smoke.sh` also passed.

Found and fixed:

- The overlay's walk-area tint was too faint to see on grass; it is now a paler, stronger tint.
- Every finding was colored as a warning, including the all-clear. Findings now carry a level: warnings first, then the all-clear, then notes such as where ground leaves the box.
- The smoke's first fixtures lost the farmer's workstation. A block placed inside a server task registers its POI in a later task, so the fixture's POI claims failed silently, and the other villager took the free composter. The fixture now claims places in a second task and fails if a claim doesn't take, and the GameTest checks its claims too. The check itself reported each state correctly as the brain held it.

Limitations: routes are checked against the engine's search, not against villagers watched over a day. Gate 56's manual part, a dedicated server with a client, and the owner's pack remain. [Gate 56](TESTING_AND_UPDATES.md#validation-gates)

## 2026-12-11 — Alpha.46 bee check

Scope: the new [bee check](BEES.md): pure flight and bee modules, the server scan and worker, protocol 12, and the **Bees** tab and overlay. It covers compile, unit tests, GameTests on a clean server and graphical runs in a clean integrated world. It does not cover real bees watched over days, a dedicated server with a connected client, or the owner's pack.

Environment: Linux cloud container, Java 21, NeoForge 21.1.265 development client and GameTest server, Xvfb with Mesa software rendering, flat Survival worlds.

Checks on the final tree:

- **`./gradlew check build`:** passed, 435 Java tests with none failing or skipped. New tests:
  - the pure flight search and bee model (`FlightCoreTest`, `BeeSimulationTest`);
  - the codec's limits and a worst-case bee view under 192 KiB (`ApiaryCodecTest`). A worst-case snapshot with that view measured 590,718 bytes, under the 1 MiB limit;
  - report ordering, the marker cap, and that a flower sealed from the bees isn't marked (`ApiaryReportTest`);
  - the panel text (`ApiaryTextTest`) and the bee request rate (`InspectionRequestBufferTest`).
- **`./gradlew runGameTestServer`:** all 48 required tests passed, 5 of them new.
  - **Path types and costs:** the copied flight rules matched `getPathTypeOfMob`, the bee's malus and `GoalUtils.hasMalus` for 28 sample blocks.
  - **Routes:** `FlightSearch` matched `bee.getNavigation().createPath` node by node for 36 routes around a wall. The log line reads "28 routes reached, 8 fell short, all as the engine": long detours defeat the engine's own search, and the model reproduces that.
  - **Random targets:** 300 seeded hover targets matched.
  - **Side effects:** before and after a check, in the same tick, the hive's saved data, block state, the bee's saved data, its navigation path, the day time and the loaded chunk count were unchanged. The check then finished with the wither rose marked.
  - **Blocked front:** a blocked hive front reported no reachable air and kept every bee home.
- **`scripts/bee-smoke.sh`:** passed three times. The last run was on the final tree:
  - Clicking a hive with three bees in Inspect mode opened **Bees**. The check finished in about 3 s: a 48-block survey with 244,630 reachable air cells.
  - **Now** named the reachable wither rose. **Model** reported, over 8 runs, 21 of 24 bees home, 3 deaths at the rose and one bee that forgot its hive.
  - The overlay stayed drawn after closing the panel. **Full hives** started a new check, and **Heat** and **Clear** worked.
  - The spread between checks of the same hive is large. Across the three passing runs, the first check gave 1 to 3 deaths of 24 and 30, 46 and 92 honey deliveries, and one **Full hives** check lost 4 of 24. [Bee check](BEES.md) documents this, and showing the spread across runs is a follow-up in NEXT.
- **`scripts/client-smoke.sh`:** passed with the eighth tab.

Found and fixed:

- The hover-target GameTest's capture reached chunks that weren't ticking, so the test box was narrowed.
- The smoke's first fixture put the hive at the edge of Survival reach, so nothing was targeted. The player now stands closer.
- The summary read **23 of 24 bees home** for a hive of three, because the counts add up every run. It now reads **8 runs × 3 bees: 23 of 24 home**.
- The 22-block ring had the same yellow as the hottest heat tiles. It is now white.
- Every flower in the survey was marked, but the panel counted them as reachable. Flowers are now marked only where bees can reach them, as hazards already were, and a unit test covers a sealed flower.

Limitations: the model is an estimate checked against the engine's rules, not against real bees. Gate 55's manual part, a dedicated server with a client, and the owner's pack remain. [Gate 55](TESTING_AND_UPDATES.md#validation-gates)

## 2026-12-10 — Alpha.45 seed explorer on a dedicated server

Scope: the automated part of [gate 54](TESTING_AND_UPDATES.md#validation-gates), on a disposable dedicated development server, with the owner's go-ahead to accept the Minecraft EULA for that server only. It also covers the fixes this run found and the new `scripts/seed_smoke.py`.

Environment: Linux cloud container, Java 21, the NeoForge 21.1.265 development server with normal worldgen (`NoiseBasedChunkGenerator`, `MultiNoiseBiomeSource`), seed 8675309, offline mode on loopback, no players. Python stdlib clients for the API and console. Playwright Chromium with SwiftShader for screenshots.

Found and fixed:

- **False differences at exact biome ties.** In an unchanged world, **Compare loaded chunks** marked 3 of 6,160 surface samples in 385 loaded chunks, each a single sample between similar biomes (forest and plains, birch forest and forest). Saved chunks read from disk also differed from the predicted tiles at 2 of 6,400 quarts at the top of the world and 3 of 6,400 at Y −40.
  - Cause: Minecraft's climate lookup (`Climate.RTree`) keeps the thread's previous answer and keeps it on an exact tie, so the stored biome at a tie depends on generation order. The prediction showed the same order dependence: two of its own requests for one quart answered forest and birch forest.
  - Fix: `FillOrder`. Before reporting a difference, the comparison repeats the four quarts that generation filled just before it. A new GameTest records a chunk's real fill order and checks `FillOrder` against it.
  - After the fix: 400 loaded chunks and 6,400 samples, none differing. A chunk changed with `/fillbiome` at ground level was reported with 16 of 16 samples (desert stored, forest predicted).
  - Biome tiles don't replay generation order, so ties stay visible there, at about 1 cell in 2,000. Documented.
- **Biome opacity faded the other layers.** `drawBiomes` left the canvas alpha at the biome opacity, so slime chunks, drift marks, structure icons and spawn were drawn faded too. At 45 % opacity, the orange of a differing chunk over water read as grey (78, 110, 135).
  - The alpha is now restored, and drift marks use a stronger orange with a dark rim.
  - The Chromium drift test now draws over biomes at 20 % opacity. It failed on the old code (red 71 beside 58) and passes now.
- **`/locate` saves chunk stubs.** It saves structure-start chunk stubs where it can't decide from saved data, so after the first `/locate` pass, region files appeared up to 512 chunks from spawn. Gate 54 now says to use `/locate` only in a copy of a real world.

Manual checks (seed 8675309):

- **Summary and access.** 64 biomes, 34 structures and 17 sets. Map responses carry `X-Observatory-Seed: manage`, and the map key gets `401` on seed routes.
- **Structure prediction.**
  - Structure tiles predicted 233 starts in 256² chunks around spawn in 12.4 s (level 2), and 1,974 starts in 768² chunks in 99.6 s (level 3).
  - Mineshafts and buried treasure were omitted at those levels and reported as omitted.
  - No tile had errors or was truncated.
- **`/locate` from spawn.** All 26 overworld types it found matched a predicted start, including the stronghold and a mansion 3,390 blocks away. 6 types (Nether, End and badlands) were absent from both.
- **Reverse `/locate`.** 40 of 40 sampled predicted starts were confirmed at their own chunk; at level 0, mineshafts and buried treasure matched too.
- **Side effects.** 231 seed requests over a far, untouched area left the save's region files unchanged, and the loaded chunk count stayed at 35. Two spawn-area entity files changed, and changed the same way in a 20 s control with no requests.
- **Screenshots against the real server.** The wide view drew biomes, every predicted type and strongholds. The close view drew slime chunks and the `/fillbiome` chunk in orange. There were no console errors.

`python3 scripts/seed_smoke.py` (stdlib only, about 5 minutes), final run passed:

- Seed matches `/seed`.
- 233 starts around spawn in 15 s.
- `/locate` from spawn matched 23 types; 6 were absent in both, and 5 lay beyond the 256² checked area (igloo, mansion, swamp portal, swamp hut, snowy village). `/locate` confirmed 31 sampled predictions at their chunk.
- 16,384 slime chunks matched an independent implementation of the vanilla rule.
- 40 biome tiles and 3 structure tiles over a far area created no save file. Average tick: 0.3 ms before, 0.7 ms while predicting.
- 425 force-loaded chunks and 6,800 surface samples: none differing. 2 starts matched, including a village at chunk (−17, 22).
- Saved chunks on disk against predicted tiles: 9 of 14,368 quarts differ, all at exact ties.
- After `/fillbiome`, only chunk (2, 2) differs.
- A datapack moving villages (spacing 12, separation 4, new salt) was loaded on restart:
  - The summary shows spacing 12.
  - `/locate village_plains` answers a new prediction, (−23, −20).
  - The village generated before reads unexpected.
  - 1 newly predicted start is missing from chunks generated before.

Earlier runs of the script, before its baseline tick reading waited for `/locate` to settle, passed with the same results.

Checks on the final tree:

- `./gradlew --no-daemon check build`: passed, 405 Java tests.
- `./gradlew --no-daemon runGameTestServer`: all 43 required GameTests passed, including the new `fillOrderFollowsChunkGeneration`.
- Node: 164 passed.
- `node --test --test-concurrency=1 src/test/browser/*.test.cjs`: 51 passed.
- `python3 -m pytest -q src/test/python`: 17 passed, 14 skipped (no PowerShell).

Not run: modded biome sources and structure sets (only a datapack changing a vanilla set), the owner's pack, a graphical client, flying to structures, F3 comparisons, a real GPU.

Next: the manual part of gate 54 in a copy of the owner's pack.

## 2026-12-10 — Alpha.45 seed explorer

Scope ([ADR 0023](decisions/0023-seed-explorer.md)):

- New `seedmap` package. It predicts surface or fixed-Y biomes, structure starts (random-spread cells, concentric rings, otherwise a capped chunk scan), slime chunks and the world spawn from the running server's own chunk generator, biome source, random state and structure state.
- **Compare loaded chunks** copies stored surface biomes and structure starts from chunks already loaded (`getChunkNow`, within 800 µs per tick) and compares them on a worker. Nothing is loaded, generated or saved.
- New HTTP scope and routes under `/api/v1/seed`. `[browserMap] seedExplorer` is `OFF`, `MANAGE` (default) or `VIEWERS`; `seedExplorerThreads` is 1–4. Authorized map responses carry `X-Observatory-Seed` so the browser asks only when its key qualifies.
- Browser **Seed** drawer and 2D layers (`seed-client.js`, `seed-explorer.js`, `seed-panel.js`, `seed-tiles.js`, `seed-palette.js`), added to the map-update bundle lists. The map protocol stays 11. Version 0.1.0-alpha.45.

Environment: Linux cloud container, Java 21, NeoForge 21.1.265 userdev, Node 22 test runner, Playwright Chromium with SwiftShader software rendering, and a mock seed API inside the Chromium test. No dedicated server, graphical client or real world ran.

Checks on the final tree:

- `./gradlew --no-daemon check build`: passed, with 405 Java tests (none failed or skipped). New: `SeedHttpTest` (access policy, viewer sharing, `202` with `Retry-After`, no routes when off, refused writes, the capability header), `SeedQueryTest`, `SeedWorkerTest`.
- `./gradlew --no-daemon runGameTestServer`: all 42 required GameTests passed (2 new). One checks that predictions leave the level's loaded chunk count unchanged. The other generates chunks, compares them, changes their biomes and expects the comparison to report the change. The GameTest server uses Minecraft's flat test world, so normal noise worldgen and real structures are untested.
- `node --test "src/test/js/*.test.mjs"`: 164 passed (9 new tile-math tests).
- `node --test --test-concurrency=1 src/test/browser/*.test.cjs`: 51 passed (6 new). The new tests cover a view-only link and a server without the seed explorer (no seed requests), a shared explorer without the seed number, a preparing server, biome colors, structure filters and details, and drift marks. An earlier run failed `relief-worker.test.cjs`, because the browser requested the seed summary from a mock without seed routes and logged a `404`. The capability header fixed it.
- `python3 -m pytest -q src/test/python`: 17 passed, 14 skipped because PowerShell is not installed here.
- Found and fixed during the work: a worker race that could drop a job's running mark while it queued its own continuation, and an index of `-1` in the comparison when no sample differed (caught by the GameTest).

Not run: [gate 54](TESTING_AND_UPDATES.md#validation-gates). It needs a dedicated server with normal worldgen, compared against `/locate`. A disposable development server needs the Minecraft EULA accepted, which waits for the owner's go-ahead. Also not run: the graphical and multiplayer smokes, modded worldgen, a real GPU and the owner's pack.

Next: gate 54 on a dedicated server, then with a modded biome source or structure set.

## 2026-12-10 — Alpha.44 per-view terrain swaps

Scope ([ADR 0022](decisions/0022-per-view-terrain-swaps.md)):

- Explore trades the overhead map for 3D at one zoom, with hysteresis, and a 240 ms fade once the 3D terrain is ready (or after 450 ms). This revises the Explore hand-over in [ADR 0010](decisions/0010-loopback-browser-map.md).
- `DetailHold` keeps the drawn level of saved pages until every visible scope is answered and its materials are resolved, for at most 2.5 s. Full relief swaps per view: the surface proxy draws until in-view relief meshes are ready, then they fade in together.
- The 3D overview changes sample spacing per generation. Pages are ranked missing-first and built within the frame budget, and the previous generation draws until the view is complete. Overview budgets rise to 16384, 65536 and 98304 cells.
- The 2D map keeps the shown texture resolution until every visible page has its new raster.
- The 3D overview learns colors from block textures (`TextureColors`, `TexturePalette`); the 2D map keeps its cartographic colors. Relief water opacity follows depth, matching the other levels.
- Browser-only; protocol 11 and the server are unchanged. Version 0.1.0-alpha.44.

Environment: Linux cloud container, Node 22 test runner, Playwright Chromium with SwiftShader software rendering, the scratch mock world server from earlier map work. No Minecraft client or server ran for the visual checks.

Checks on the final tree:

- `node --test "src/test/js/*.test.mjs"`: 155 passed. New: `DetailHold`, `TextureColors` learning and rate limit, `TexturePalette` gain cap, `explorePose` hysteresis, `ExploreSwap`, `waterOpacity`, `archiveGrid` budgets and `archiveSamples` with a palette. The golden terrain digest changed for the depth-shaded water.
- `node --test --test-concurrency=1 src/test/browser/*.test.cjs`: all 45 passed on the committed tree. In an earlier full run of the same code, "a released pan glides on briefly" in `terrain-motion.test.cjs` failed once, then passed on two reruns and in four further full runs of that file. It is timing-sensitive under software rendering.
- An idle-redraw regression found during the work (a hold timer firing after the hold released, 73 redraws while settled) was fixed; `relief-worker.test.cjs` then passed three times.
- `./gradlew --no-daemon check build`: passed, with 392 Java tests (none failed or skipped) and the API consumer check.
- `python3 -m unittest discover -s src/test/python`: 31 ran, 17 passed, 14 skipped because PowerShell is not installed here.
- Screenshot sequences against the mock world: Explore zoom in and out, deep zoom, 2D zoom and pans. Each frame showed one level across the view. Overview colors matched surface colors, and probed water matched the texture-learned blue. Pale relief chunk edges remained in pans once slow mock pages reached the 2.5 s limit; these walls predate this change.

Not run: GameTests, dedicated-server and graphical smokes, the PowerShell staging tests, a real GPU, a real world or the owner's pack. Hold timing on real hardware is unknown.

Next: [gate 53](TESTING_AND_UPDATES.md#validation-gates).

## 2026-12-10 — Alpha.43 walking-rule pen check

Scope ([ADR 0021](decisions/0021-walking-rule-pen-check.md)):

- New `server.pathing` module: `LoadedTerrain`, `WalkRules`, `WalkFlood` and `Barriers`. Pens are traced with a resident species' 1.21.1 ground walking rules instead of a one-level fence flood. The old flood remains as a labelled fence-outline fallback (`FenceLineScan`).
- New status **Closed to wandering**. Edges are labelled wall, gate, drop, rail, hazard, avoided or unknown. Open pens carry a ranked escape route, and up to five more species inside get their own checks.
- Roster rows for every species: baby growth, cooldown, love mode, activity and **Target outside**. Villagers are listed too.
- Protocol 10 → 11: new enclosure status, edges, checks and roster fields. Version 0.1.0-alpha.43.

Environment: Linux cloud container, Java 21, Gradle 9.2.1, Minecraft 1.21.1 with NeoForge 21.1.265 userdev; Xvfb with software rendering for the graphical smoke. Engine behavior was read from the NeoForge-patched decompiled sources in the Gradle cache, which are not committed.

Checks on the final tree:

- `./gradlew --no-daemon check build`: passed, with 392 Java tests (none failed or skipped) and the SDK consumer check. New: `EnclosureTextTest` (7) and two codec tests covering every barrier kind and side, species checks, roster state, and a worst-case payload with full edge, route and spot lists.
- `./gradlew --no-daemon runGameTestServer`: all 40 required GameTests passed. New in `PenRulesGameTests`: a rail side reads **Closed to wandering** with only fence and rail edges, and fencing it reads **Closed**. A one-block dirt wall reads **Open**, and its first spot is the jump onto the wall. A four-block platform reads **Closed to wandering** with drop edges. A pen whose east half is one block higher stays **Closed** with cells on both levels. Cows stay closed where a chicken walks out between diagonal posts. After a scan, none of the 2,646 probed positions sits in the server's `PathTypeCache`, while the engine's own lookup does fill one. The cow's position, path and water malus, the gate and game time are unchanged. In `WalkRulesGameTests`, the copied block path typing matched `WalkNodeEvaluator.getPathTypeStatic` at every position of a 16 × 5 × 16 area holding 28 placed block states. The three existing enclosure tests passed unchanged.
- `python3 -m unittest discover -s src/test/python`: 31 distribution tests ran, 14 Windows-only skips, none failed.
- `scripts/client-smoke.sh` under Xvfb (after installing `xdotool`, which the container lacked): passed, with Survival overlays, SDK controls and both JSON export sources. The pen step read **3 animals · Closed enclosure** with **Horse rules · every edge blocks** under it. Horses were the most common species. Roster rows showed each animal's activity (**AI disabled** in the fixture), and the world view drew the mint outline along the inside of the fence.

Problems found and fixed:

- The low-wall GameTest showed the open-pen choice picking a flood that started outside the pen. The pen's far wall lay on the scan edge, so the "longest detour" guess favoured the outside. The choice now prefers a way out that crosses something (an opening, a drop, or a jump that comes back down), then the detour.
- Escape spots were first in route order, so a slope inside a pen could be named as the way out. They are now ranked, and the route sent is the stretch around the best spot.
- In 1.21.1, `GameTestHelper.relativePos` turns positions by 180 degrees. The new tests subtract the origin instead.
- One `check build` run failed `InFlightTest.concurrentRequestsForOneKeyShareASingleBuild`, a map test this change doesn't touch. Its second request can arrive after the first build finishes, which builds twice. It passed in the two other runs. Left as found.

Not covered: real animals and villagers watched over time, goat long jumps, pushed or led animals, a dedicated-server session with the new panel, the owner's pack and modded fences, walls or animals. Gate 52 lists these.

## 2026-12-09 — Alpha.42 palette combined with alpha.41 map editing

Scope: alpha.41 map editing was merged to `main` first, then `main` was merged into the palette branch. The palette became alpha.42, its decisions became [ADR 0018](decisions/0018-client-block-color-palette.md)–[0020](decisions/0020-palette-pattern-similarity-and-effort-flags.md), and its playtest became gate 51. The code merged without conflicts, and the browser map files are identical to `main`. The protocol stays at 10. The three palette entries below were run on the palette branch before this merge, when it was numbered alpha.41 and had no map editing.

Environment: as the entries below.

Combined tree:

- `python3 -m unittest discover -s src/test/python`: 31 distribution tests ran, 14 Windows-only skips, none failed.
- `./gradlew --no-daemon check build`: passed, with 383 Java tests (none failed or skipped) and the SDK consumer check.
- `./gradlew --no-daemon runGameTestServer`: all 33 required GameTests passed.
- `scripts/package_build.py`: packaged `0.1.0-alpha.42`. Locally it needed `--jar`, because `build/libs` still held an alpha.41 JAR from an earlier build.
- `scripts/client-smoke.sh`: passed, with Survival overlays, SDK controls and both JSON export sources.
- `scripts/palette-smoke.sh`, vanilla: passed. 960 blocks read in 1.10 s; **Flag**, **Flags on** and **Similar look** were clicked, and **Swap** replaced mossy cobblestone with andesite.

Not run on the combined tree: the Node and Chromium map tests (the map files equal `main`, where the alpha.41 entry records them passing), the multiplayer smoke and the modded palette smoke.

## 2026-12-09 — Alpha.42 palette pattern similarity and effort flags

Scope ([ADR 0020](decisions/0020-palette-pattern-similarity-and-effort-flags.md)):

- Each face gets a measured texture pattern. **Variation** gains a **Look** rule: **Similar look**, the default, admits only blocks whose pattern is alike the base's; **Any look** keeps the earlier behavior.
- Effort flags: **Flag** cycles the selected block through avoid, hide and none. Avoided blocks rank as if ΔE 10 further away and join mixes only when nothing else fits; hidden blocks are never suggested. **Flags off** suggests every block for the session. Flags save to `observatory/block-flags.json`; a new profile starts from a starter list of vanilla blocks.
- `SafeTextFile` now holds the atomic-write and keep-unreadable logic that `palettes.json` and `block-flags.json` share.
- **Swap** says when no other block fits instead of doing nothing.
- **Flag** keeps acting on the block it just flagged after that block drops out of the results.
- No protocol or server change; the protocol stays at 10.

Environment: as the entry below, with the same mod profile.

Final tree, before commit:

- `./gradlew --no-daemon check build` on the final tree: passed, with 379 Java tests (none failed or skipped) and the SDK consumer check.
- `./gradlew --no-daemon runGameTestServer`, before the **Flag** fix below (it changed only the client's Palette tab): all 33 required GameTests passed.
- `scripts/client-smoke.sh`, at the same point: passed, with Survival overlays, SDK controls and both JSON export sources.
- `scripts/palette-smoke.sh`, vanilla: 960 blocks in 1.07 s over 22 ticks, slowest tick 3.41 ms (0.69 s over 14 ticks before patterns were measured; runs this round took 1.02–1.39 s). The smoke clicked **Flag** on beehive three times, through avoid, hide and none, then **Flags on** and **Similar look**, and each click took effect. Measured stone patterns: andesite 0.04, polished tuff 0.06, stone bricks 0.10, cobblestone 0.11, oak planks 0.13 from stone; the threshold is 0.055. A new profile had no `block-flags.json` and 46 starter flags. Gold block, avoided, ranked 13th for its own color, after 12 unflagged blocks within ΔE 10 and before every unflagged block further away, and reported ΔE 0. Hiding it removed it from 400 results and wrote `"minecraft:gold_block":"hide"`; **Flags off** put it first again; the flag survived a resource reload. The Similar-look stone mix was stone, andesite (ΔE 3.73), dead bubble coral block (1.18) and dead fire coral block (1.23), and **Swap** found nothing else. With Any look the mix was stone, mossy cobblestone, polished tuff and light grey concrete, and **Swap** replaced mossy cobblestone with andesite. A Similar-look oak planks mix found no other block.
- The same smoke with the mod profile: 12,348 blocks (104 skipped) in 8.23 s over 165 ticks, slowest tick 5.94 ms (4.42 s over 88 ticks and 5.38 ms before; 8.87 s in the previous run). The **Flag** clicks cycled Chipped's vertical oak planks the same way. Gold block ranked 305th, after 304 unflagged blocks within ΔE 10. The Similar-look stone mix was stone, Chipped sanded andesite (ΔE 7.66), trodden mossy stone bricks (2.87) and cobbled stone (5.14); the Any-look mix kept Rechiseled mossy cobblestone stripes, Chipped grid light grey concrete and eroded mossy cobblestone. A Similar-look oak planks mix was oak planks with Chipped basket woven, smooth and railed oak planks.

Problems the in-game runs found and fixed:

- At a first threshold of 0.06, stone mixes took polished tuff and Chipped's blank mossy stone bricks carving, both 0.060 from stone and tiled or outlined. Most textures between 0.055 and 0.06 of stone, white concrete, bricks, sandstone and spruce planks were tiles, scales, carvings or bricks, so the threshold is 0.055.
- The smoke's check that a mix reaches half its spread failed for the vanilla Similar-look stone mix (widest ΔE 3.73 of 4.5): vanilla has only three blocks that look like stone and fit. The check guards the earlier bug where the search stopped at the 256 nearest blocks, so it now runs on the Any-look mix, which has enough candidates. Likewise **Swap** is now exercised with Any look, and the Similar-look attempt is logged.
- After **Flag** avoided beehive, it fell out of the oak planks results, the selection cleared, and **Flag** went back to a disabled **Flag: none**: the block could be neither hidden nor cleared without finding it again. **Flag** now keeps acting on the block it just flagged while its notice shows, and selects it again if it returns. The smoke now clicks through all three steps.
- The smoke ran its flag check again after the resource reload and failed on the file it had itself written. It now runs once and checks the flags survive the reload.
- Pattern measurement used boxed lists and maps: 36 µs per 16-pixel texture against 8.5 µs for its color. Plain arrays brought it to about 28 µs; the rest is three cube roots per cell for OKLab. The first read therefore takes about twice as long. Each tick still stops reading after 4 ms. The slowest tick includes the block being read when the time ran out, and varied from 2.3 to 5.9 ms across this round's runs, against 2.8 and 5.4 ms in the two runs before.

Not covered: the owner's pack, resource packs, connected textures, shaders, real GPUs, a dedicated-server session with the Palette tab, and a person using the new controls. The smoke clicks **Flag**, **Flags on** and **Similar look** with xdotool; it sets the other flag cases through the API. [Gate 51](TESTING_AND_UPDATES.md#validation-gates)

## 2026-12-09 — Alpha.42 palette tiles, preview walls, texture mixes and mods

Scope ([ADR 0019](decisions/0019-palette-textures-walls-and-variation.md)):

- Results as flat texture tiles by default, with the list view kept; a gradient texture strip; **Preview** walls in Gradient, Harmony and Palettes with Bands, Noisy blend, Scatter and Patches patterns.
- A **Variation** mode that builds a texture mix for one surface: 2–6 blocks, a spread, a material rule, weights and **Swap**, previewed as a wall.
- Exact color ties list Minecraft's block before mod copies, and infested blocks after the block they copy. Operator-only blocks no longer count as having an item.
- `scripts/fetch_test_mods.py` downloads pinned test mods from Modrinth with SHA-512 checks, and `OBSERVATORY_TEST_MODS` adds them to the palette smoke's disposable profile. No mod JAR is committed.
- No protocol or server change; the protocol stays at 10.

Environment: Linux container, OpenJDK 21, Gradle wrapper, Minecraft 1.21.1 and NeoForge 21.1.265, Xvfb with Mesa software rendering. Mod profile: Create 6.0.10, Create Aeronautics 1.3.2 (bundled Offroad and Simulated), Sable 2.0.6, Chipped 4.0.2, Rechiseled 1.2.6, Athena 4.0.6, Resourceful Lib 3.0.12, SuperMartijn642's Config Lib 1.1.8 and Core Lib 1.1.27, and Fusion 1.3.17.

Final tree, before commit:

- `./gradlew --no-daemon check build` passed 361 Java tests, including 14 for texture mixes and wall layouts, and `checkApiConsumer` matched the consumer's new `mix 1 · wall 8/12` line.
- `./gradlew --no-daemon runGameTestServer` passed 33 required GameTests on a headless dedicated server.
- `scripts/palette-smoke.sh` in a vanilla integrated Survival flat world: 960 blocks in 0.69 s over 14 ticks, slowest tick 2.81 ms. Tiles drew each block's texture; the list view, a gradient strip and Noisy blend wall (26×5), Harmony and Palettes walls and a Variation wall all rendered. The Medium stone mix was stone, mossy cobblestone (ΔE 4.00), polished tuff (7.94) and light grey concrete (1.62); **Swap** replaced mossy cobblestone with andesite. Looks were checked for stone, furnace (side and top sprites), tinted grass, oak log, carpet, chest, water, poppy and air.
- The same smoke with the mod profile: 12,348 blocks (104 skipped) in 4.42 s over 88 ticks, slowest tick 5.38 ms, and no block failed. By mod: Aeronautics 43, Chipped 6,981, Create 640, Minecraft 960, Offroad 3, Rechiseled 3,627, Simulated 94. Oak planks tied exactly with Chipped's vertical oak planks and Rechiseled's mosaic, and Minecraft's block came first. The stone mix was stone, Rechiseled mossy cobblestone stripes (ΔE 3.31), Chipped grid light grey concrete (8.22) and Chipped eroded mossy cobblestone (7.85); **Swap** gave Chipped tiled mossy stone bricks.
- `scripts/client-smoke.sh` passed in integrated Survival: overlays, SDK controls and both JSON export sources.

Problems the in-game runs found and fixed:

- Chipped's vertical oak planks tied with oak planks at ΔE 0.00 and sorted first by ID, so oak planks didn't match itself first. Ties now list vanilla blocks first.
- Successive stone mixes picked dirt, a stripped jungle log and a command block; then diamond and iron ore; then a crafter; then a piston, with infested mossy stone bricks offered by **Swap**; then, after a swap, grey wool. Mixes now weight hue and saturation three times, leave out ores, block-entity blocks, blocks with a `facing` property and infested blocks unless the base is one, keep to the base's tool tag by default (**Same material**), and leave operator-only blocks out of every mode.
- With the mods, the mix only considered the 256 nearest blocks, all within ΔE 2 of stone, so every spread gave the same bunched mix. It now considers every block within the spread.
- **Swap** offered Rechiseled's connecting twin of the block it replaced. It now skips blocks with exactly the color of a block already swapped out.

Not covered: the owner's pack, resource packs, connected-texture rendering, shaders, a dedicated server session with the Palette tab, and real GPUs. Patterned decorative variants can still join a mix, because mixes judge color and material, not pattern. [Gate 51](TESTING_AND_UPDATES.md#validation-gates)

## 2026-12-09 — Alpha.42 block color palette

Scope ([ADR 0018](decisions/0018-client-block-color-palette.md)):

- A client-only **Palette** tab with Match, Gradient, Harmony and Palettes modes, **Pick block**, an unbound **Pick block color into Palette** key, and saved palettes in `observatory/palettes.json`.
- The pure `dev.observatory.palette` engine in the SDK jar, the `ObservatoryPalette` client API, and `scripts/palette-smoke.sh` with its job in the graphical smoke workflow.
- No protocol or server change; the protocol stays at 10.

Environment: Linux container, OpenJDK 21, Gradle wrapper, Minecraft 1.21.1 and NeoForge 21.1.265, Xvfb with Mesa software rendering. All checks ran on the final tree before commit:

- `./gradlew --no-daemon check build` passed 345 Java tests, including 43 palette tests for color math, sprite sampling, matching, gradient assignment against brute force, harmonies, palette limits, search ranking and `palettes.json` recovery. `checkApiConsumer` compiled the desktop consumer against the SDK jar alone and matched its palette line.
- `./gradlew --no-daemon runGameTestServer` passed all 33 required GameTests on a headless dedicated server.
- `scripts/palette-smoke.sh` passed under Xvfb in an integrated Survival flat world, driving the panel with xdotool clicks and typing:
  - The catalog read 960 of 1,060 registered blocks (100 skipped, such as air) in 0.74–0.95 s over 15–20 ticks across runs. The slowest whole client tick during reading was 2.3–4.9 ms.
  - White concrete, red wool, stone, oak planks, bricks, and the oak log's sides and top matched the same vanilla textures averaged outside the game (ΔE 0.00). Grass was tinted green; glass, sand, glowstone, chest and water carried the expected notes; air had no color.
  - Typed `#2E6B5A` became the source. `oak pl` listed Oak Planks, Dark Oak Planks and Oak Pressure Plate first, and a click on Oak Planks chose it. A row click and **Add to palette** saved the first match.
  - **Pick block** and a left click on a placed grass block left the block intact in Survival. Its top was #546E33 against the catalog's #486E3E, which is the plains tint #91BD59 over the default #7CBD6B, channel for channel.
  - A 3-stop, 9-step gradient with **Each block once** used 9 different blocks. Harmony, Palettes, renaming, the duplicate refusal and **Copy hex** (5 lines read back from the clipboard) worked.
  - After `reloadResourcePacks`, the catalog rebuilt the same 960 blocks with the same colors. The bound pick key took the aimed block, and **7** opened the tab from the Inspector.
  - The run wrote the screenshots `palette-open`, `match-hex`, `name-search`, `match-block`, `pick-hint`, `picked`, `gradient`, `harmony` and `palettes`.
- The smoke found and fixed two interface problems: name search ranked letters inside a word (Oak Sapling) above whole words (Dark Oak Planks), and the search field's tooltip covered the first results while typing.
- `scripts/client-smoke.sh` passed with seven tabs. At the 432-pixel maximum panel width the tab bar now shows labels without icons.

Not covered: modded blocks, resource packs, the owner's pack, a dedicated server session with the Palette tab, Client view, and real GPUs. The hosted palette job runs only on the next `main` push. [Gate 51](TESTING_AND_UPDATES.md#validation-gates)

## 2026-12-04 — Alpha.41 direct map editing and the in-game editing link

Scope ([ADR 0017](decisions/0017-direct-map-editing.md)):

- **In-game link:** `/observatory_map`, `start` and `link` give a player the editing link, with a clickable view-only link to copy. The console and RCON still print the view-only link unless they run `manage`.
- **Map editing:** select a waypoint, approach gate, landing zone or obstruction on the browser map and drag its handles in 2D or 3D.
  - Height: Shift+drag or the 3D grip, with the height above ground shown.
  - Precision: whole-block snapping with Alt free, arrow and Page Up/Down nudges, and a readout.
  - Saving: on release, with undo and redo that refuse to overwrite someone else's save.
  - Routes: arc ends slide on their circles, and fix gates move their waypoint. New modules `map-edit.js` and `map-editor.js`.
- The build identifies as alpha.41. The inspection protocol stays at 10.

Environment as for alpha.39, with Node 22.23. Suites ran on the merged tree at `cf48683`. After the fix below, the Java, Node, Chromium and packaging checks ran again at `e8615cb`:

- `./gradlew --no-daemon check build` passed 306 Java tests, including the chat link's lines. `./gradlew --no-daemon runGameTestServer` passed all 33 required GameTests.
- `node --test "src/test/js/*.test.mjs"` passed 145 tests. `node --test --test-concurrency=1 "src/test/browser/*.test.cjs"` passed 45 Chromium tests, 16 of them for map editing against a mocked API.
- `python3 -m unittest discover -s src/test/python` ran 31 tests and skipped 14 that need PowerShell.
- `scripts/package_build.py` packaged alpha.41 and its checksums verified. The JAR and the 36-asset map-update bundle hold the final `map-editor.js`.
- `scripts/client-smoke.sh` and `scripts/multiplayer-smoke.sh` passed under Xvfb on protocol 10. The fix below changed only browser code, which the smokes don't load.
- **In game:** a singleplayer client from the client-smoke setup ran `/observatory_map`. Chat showed the editing link and **view-only link**, both underlined. The client log recorded both chat lines, as it did for `manage` before.
- **Dedicated development server:** a fresh `run/` on seed `observatory-trail`.
  - Over RCON, `start` and `link` printed only the view-only link, and `manage` printed the editing link. The server log held no management key.
  - Seeded through the API: three waypoints, a landing zone, an obstruction, an airfield, a SID with an arc ending at a fix, and an approach. Driven in Chromium with the management link, the server stored:
    - a drag of 5.3 and 2.4 blocks as 5 and 2;
    - an Alt drag of 2.75 blocks as 2.8;
    - a Shift+drag of 32 px at 4 px per block as 8 blocks up;
    - three arrow presses and a Page Up as one save;
    - undo and redo as the previous and next states.
  - A fix dragged off its arc's circle was saved 19.9997 blocks from the centre, and the SID's geometry still answered `200`.
  - A landing zone dragged 12 blocks took the ground height the browser had sampled under its new centre. Its radius snapped from 8.4 to 8.
  - Saving the zone through the API mid-drag made the drag's save fail with `409`. The browser showed `Landing zone changed. Reload its current revision.` and put the zone back.
  - A gate drag saved approach revision 2. After another save made it revision 3, undo was refused and sent nothing.
  - In 3D, the grip raised a waypoint 6 blocks, and the drawer showed its height above ground. With the view-only link, the same waypoint showed no handles, and a drag, arrow keys, Page Up and Ctrl+Z sent no writes.
  - The browser console showed no errors.
- **Found and fixed:** on the real server, arrow keys pressed straight after a drag were dropped while the drag's save was in flight, so three presses moved a waypoint two blocks.
  - Presses now continue from the unsaved position and save after it. The map keeps showing them when the earlier save is answered.
  - A refused save drops the edits made on top of it, including any already queued.
  - A Chromium test holds the mock server's answers to cover each of these orders. Removing any part of the fix fails it.
  - Not covered: a drag started on an item whose save is queued but not yet sent.

Not checked: a real GPU, real touch and pen input, a remote browser over a forwarded port, real craft, the owner's pack, and the Windows install scripts. Next: [gate 50](TESTING_AND_UPDATES.md#validation-gates).

## 2026-12-03 — Alpha.40 publication preparation

The standard build now identifies as alpha.40. The Windows installer accepts the Minecraft version in `minecraftVersion`, `gameVersion`, or the loader metadata and rejects disagreement between supplied versions. All 31 distribution and installer tests passed using Windows PowerShell 5.1, including the alias, conflict and preview fixtures.

## 2026-12-03 — Local ComputerCraft winch observer

The staged alpha.40-local.1 artifact adds a read-only ComputerCraft API for
the adjacent Simulated winch and its already loaded endpoints. It retains the
Create Avionics peripheral. Its source matches the installed API descriptors
in CC:Tweaked 1.120.2, Create Aeronautics 1.3.2 and Sable 2.0.6.

The Java 21 adapter and entrypoint compiled against Minecraft 1.21.1
Mojang mappings and NeoForge 21.1.265. A host check using CC:Tweaked's real
dynamic method supplier verified the Lua method is visible, dispatches through
a server-thread task and rejects an invalid side. The same check verified
fractional drum length and payload geometry. NeoForm failed while patching
its own Minecraft sources on this Windows setup. The development package
therefore uses the verified alpha.39 artifact plus the source-compiled adapter
and entrypoint, with a distinct local version and separate provenance record.

The copied World 5 login, live unloaded/attached observations, preservation of
the active Create Avionics peripheral, comparison to a measured winch jog and
pose verification are pending. The [ComputerCraft documentation](COMPATIBILITY.md#computercraft-rope-observations)
owns the Lua result contract.

## 2026-12-03 — Alpha.39 airfields, SIDs, STARs and charts

Scope ([ADR 0016](decisions/0016-airfields-sids-stars-and-charts.md)):

- Airfields, SIDs and STARs built from fixes (shared saved waypoints), with altitude windows and speed limits. Approach gates can use fixes, and a STAR feeds an approach whose first gate uses its last fix.
- HTTP routes, the `ProcedureNavigation` SDK class, and the save files `airfields-v1.json`, `procedures-v1.json` and `approaches-v3.json`.
- Browser editing and drawing: the **Airfields** tab, the SID and STAR editor, fixes placed from the map, and the **SIDs and STARs** layer.
- The chart viewer for SIDs, STARs and approaches: plan view, vertical profile, print and SVG.
- The inspection protocol stays at 10.

Environment as for alpha.38, with Node 22.23. These checks ran on the merged tree at `7aa6afa` and, for the browser, again with the chart fix at `02b0ca9`:

- `./gradlew --no-daemon check build` passed 299 Java tests. `./gradlew --no-daemon runGameTestServer` passed all 33 required GameTests.
- `node --test "src/test/js/*.test.mjs"` passed 129 tests. `node --test --test-concurrency=1 "src/test/browser/*.test.cjs"` passed 29 Chromium tests.
- `python3 -m unittest discover -s src/test/python` ran 29 tests and skipped 12 that need PowerShell. `scripts/package_build.py` packaged alpha.39 and its checksums verified. The map-update bundle holds all 34 browser assets, including the 7 new modules.
- `scripts/client-smoke.sh` and `scripts/multiplayer-smoke.sh` passed under Xvfb on protocol 10.
- **Dedicated development server:** a fresh `run/` on seed `observatory-trail`, driven in Chromium with the management link.
  - The editor placed two landing zones on terrain, made airfield `SKY1` with both, and saved:
    - a SID with an arc and every kind of limit;
    - a STAR with a fix created from the map;
    - an approach whose first gate uses the STAR's last fix.
  - The server stored each record as sent. The STAR's `feeds` named the approach, and `/api/v1/fixes` listed each fix's users.
  - Deleting a fix in use showed the server's reason and the routes using it. A fix move that would break the SID's arc was refused with `409`.
  - A move that kept the routes buildable moved the STAR without changing its revision. The SID's geometry ETag didn't change.
  - Pixels in the SID and STAR colours: 109 and 91 in 2D, 202 and 102 in 3D, and none with the layer off. An idle map requested no animation frames in 6 s.
  - **Chart** opened the SID, STAR and approach charts, and **Save SVG** downloaded each. Printing the SID chart gave one A4 landscape page. The console showed no errors.
- **Geometry parity:** at spacing 3.5, the browser's `procedureGeometry` matched the server's `/geometry` to 1e-9 for a SID with an arc (147 path points) and a STAR (124 path points). That output is now the `procedure-geometry.json` test fixture.
- **Found and fixed:** an approach chart named neither its entry gate's fix nor the STARs feeding it, because the approach record holds only the fix's ID. The viewer now also reads the fixes and the airfield's STARs. This was rechecked on the restarted server.
- Revisions are numbered across each save file, as before. A new record takes the file's next number, so the second procedure saved starts at revision 2.

Not checked: real craft, a real GPU, the owner's pack, and the Windows install scripts. SIDs and STARs are not drawn in game and have no flight guidance yet; nothing checks their limits in flight. Next: [gate 49](TESTING_AND_UPDATES.md#validation-gates).

## 2026-12-03 — Alpha.38 map zoom and traversal

Scope, added to alpha.38 after the entry below:

- 3D terrain meshing in module workers (`relief-worker.js`, `relief-jobs.js`).
- Terrain detail chosen by on-screen size, with an overview budget that covers the window and relief from 2 device pixels per block (`terrain-detail.js`).
- Blended seams between detail levels and a 150 ms fade-in.
- A short glide after a released pan.
- Saved terrain kept in the browser between visits (`terrain-store.js`).
- A fix for saved pages fetched twice.

Environment as below. These checks ran on the merged tree at `6f5239d`:

- `./gradlew --no-daemon build` passed 279 Java tests.
- `node --test "src/test/js/*.test.mjs"` passed 102 tests. `node --test --test-concurrency=1 src/test/browser/*.test.cjs` passed 20 Chromium tests, including the glide, reduced motion, a followed view holding its framing after a released pan, and an idle map drawing nothing afterwards.
- `python3 -m unittest discover -s src/test/python` ran 29 tests and skipped 12 that need PowerShell. `scripts/package_build.py` packaged alpha.38; its map-update bundle holds all 26 browser assets.
- **Worker parity:** worker meshes were float-for-float identical to page meshing for 257 chunks from a development server plus the mock and synthetic sets. Chromium drew identical relief with workers, without `Worker`, and after a worker failed to load.
- **Browser cache on a real server:** a dedicated development server ran from a fresh `run/` with a persistent Chromium profile.
  - First visit: the browser kept the overview index, an overview region and the detail index under the world's ID. The map key appeared in no kept entry or body, and Settings showed the store.
  - Reopening the same view downloaded 0 KB: all 7 terrain requests answered `304`, and the view was ready within 2 s.
  - Opening the map with a rejected key showed **Access expired** and emptied the store.
  - At that zoom the view was live terrain, so no saved-detail page was requested. The mock world covered detail pages.
- **Browser cache in Chromium's IndexedDB:** `terrain-store.js` was checked with a 40 KB budget.
  - A 150,000-character body kept in parts read back exactly.
  - Ten 6 KB pages left the six most recently used, including an early page that had been read again, at 37,908 bytes.
  - Opening the store for another world left it empty.

Measurements in a mocked world with GPU work stubbed, medians of three runs. "Before" is this branch with worker meshing but without the detail and cache work. "Coarse" is the share of the view whose samples are wider than twice max(1 px, 1 block), independent of the map's own choice of level.

- **Fast zoom out (4 → 0.3 px per block):** adequate coverage 0.60 → 1.00, coarse 0.41 → 0.01.
- **Zoom out over a cold cache:** coarse 0.43 → 0.02. Reaching full coverage now takes 0.57 s, because more overview pages load. Before, the view settled in 0.07 s, still coarse.
- **Zoom in then out (1 → 4 → 1 px per block):** busy until 0.22 s instead of 5.08 s. The lowest adequate coverage after the zoom was 0.98 instead of 0.27.
- **Fast zoom in:** adequate after 0.95 s instead of 1.28 s.
- **Frame time:** 95th-percentile frame time stayed within 10–18 ms. On the zoom in then out it rose from 10.3 to 14.3 ms, because more overview regions are drawn in 3D.
- **Worker meshing:** relief builders went from 44–46% of busy main-thread time to 0%. One to three long tasks of 52–138 ms and more garbage collection appeared in close pans and reversals.
- **Glide:** a 600 px/s release glides 241 px over 1.14 s; 0–1 frames are drawn after the glide ends.
- **Revisit with the browser cache:** time to 95% adequate at 0.3 px per block fell from 1.86 to 1.15 s, and every page answered `304`. At 3 px per block it fell from 2.02 to 1.62 s, and downloads fell from 1.68 to 0.40 MB.

Limitations:

- **GPU:** frame times come from stubbed GPU work and a software renderer, not a real GPU.
- **Store size:** the full 128 MB bound was not filled. Eviction ran in Chromium's IndexedDB with a 40 KB budget, and in unit tests.
- **Visual checks:** blending, fade and glide were judged from Chromium screenshots and timings, not by a player.

Next: [validation gate 48](TESTING_AND_UPDATES.md#validation-gates) on a real GPU over a large explored world.

## 2026-12-03 — Alpha.38 approaches, obstructions, Trail and ship control

Scope:

- Landing zones, curved approach legs, drawn obstructions with predicted conflicts, and reference geometry and hazards endpoints ([ADR 0014](decisions/0014-landing-zones-curved-legs-and-obstructions.md)).
- The browser editor and drawing for these.
- The **Trail** follow camera with a flight-path vector, a predicted track, an approach tunnel and an instrument readout.
- Faster terrain loading during zoom and follow.
- A ship control relay and panel ([ADR 0015](decisions/0015-ship-control-relay.md)).

The protocol moves from 9 to 10. Environment: a Linux container with Java 21.0.13, Minecraft 1.21.1 and NeoForge 21.1.265, a software-rendered Xvfb client and headless Chromium. Create, Aeronautics, Sable and CC: Tweaked were not installed.

These checks ran on the merged tree at `843c6dd`:

- `./gradlew --no-daemon check build` passed 279 Java tests and the SDK consumer check. `runGameTestServer` passed all 33 required GameTests.
- `node --test "src/test/js/*.test.mjs"` passed 72 tests. They include geometry parity with a live `/geometry` response: 98 points on a route with a 270° right arc, a left arc and a vertical-only leg matched exactly.
- `node --test --test-concurrency=1 src/test/browser/*.test.cjs` passed 18 Chromium tests. They cover arc and landing-zone round trips through the editor, the Trail camera with a synthetic airship, layout at 390, 760 and 840 px, and the ship control panel against mocked relay responses.
- `python3 -m unittest discover -s src/test/python` ran 29 tests and skipped 12 that need PowerShell. `scripts/package_build.py` packaged alpha.38 and its map-update bundle; the JAR contains all 21 browser assets.
- The graphical client smoke and the multiplayer smoke passed, including protocol 10 over loopback TCP, the server API stages and a finished World layer retained across snapshots.
- A dedicated development server built from this tree:
  - Its capabilities listed every new zone, obstruction, geometry, hazard, control and command route.
  - A zone write succeeded with the management key, and the map key received `401`.
  - Chromium loaded all 21 assets without console errors and drew nothing while idle in 3D.
  - It showed the Waypoints, Approaches, Zones and Obstructions tabs with the new zone listed, and offered **Trail**.

Earlier checks on the same branch, recorded by each workstream on its own dedicated server:

- **Navigation endpoints:** exercised with curl, including revisions, `409` reference integrity and v1-to-v2 migration with the v1 file's checksum unchanged. A differential run of 200,000 random straight routes left every existing guidance field bit-identical.
- **Browser editor:** a zone, a cylinder obstruction and a three-gate approach (an arc concentric with the zone, then straight to it) were created and rendered in 2D and 3D, and persisted across reload and restart.
- **Ship control relay:** a 45-check curl lifecycle covered auth scopes, ownership, supersession, expiry, TTL release, ETags and refusal of reused credentials.
- **Ship control panel:** driven against the real relay, with curl acting as the controller. It covered acknowledgement statuses, view-only access, rejection and expiry messages, and a disconnected controller.

Measurements, in a mocked world with GPU work stubbed (medians of three runs):

- A fast zoom-in reached full detail in 1,513 ms instead of 5,632 ms.
- A close pan settled in 2,662 ms instead of 9,651 ms.
- Following a craft at 60 blocks per second kept a mean adequate coverage of 0.998 instead of 0.63.
- On the development server, warm kept-alive responses fell from about 48 ms to about 2–3 ms, after Nagle's algorithm was disabled.

Limitations:

- No real airship: guidance with arcs, conflict prediction, the Trail camera and its aids, and controls on a moving craft were checked only with synthetic telemetry.
- The Radar and JourneyMap drawings and the protocol 10 navigation payload were covered by tests only, not by a connected client.
- The CC: Tweaked examples have not been run.
- Real GPUs and the full All of Create pack are untested.

Next: run [validation gates 44–47](TESTING_AND_UPDATES.md#validation-gates) with a real craft and controller.

## 2026-12-02 — Alpha.37 UX and performance backlog

Scope: a source review of alpha.33 recorded in the [improvement backlog](IMPROVEMENT_BACKLOG.md), then four workstreams: server scans and protocol 9, the in-game panel, the map server, and the browser map. At the owner's request, the navigation work from alpha.34 to alpha.36 was then merged in (`70a0979`), and its browser code was ported into the split modules. Environment: a Linux container with Java 21.0.13, Minecraft 1.21.1 and NeoForge 21.1.265, a software-rendered Xvfb client and headless Chromium. Create, Aeronautics and Sable were not installed.

These checks ran on the combined tree at `d082512`:

- `./gradlew --no-daemon check build` passed 227 Java tests and the SDK consumer check.
- `./gradlew --no-daemon runGameTestServer` passed all 33 required GameTests. One new test gives a single block a failing collision hook and confirms that the scan finishes, only that space is unknown, the note names the block and the block is unchanged. Another confirms that an unreadable mob's placeholder survives the snapshot codec.
- `node --test "src/test/js/*.test.mjs"` passed 22 browser-module tests.
- `node --test --test-concurrency=1 src/test/browser/*.test.cjs` passed all 9 Chromium browser tests. The browser port reported that two terrain-motion tests are timing-sensitive on this host, including on the navigation branch's own assets.
- `python3 -m unittest discover -s src/test/python` ran 29 tests and skipped 12 that need PowerShell.
- `scripts/package_build.py` packaged alpha.37 and its separate map-update bundle. The JAR contains all 13 browser assets.
- The graphical client smoke passed: Survival overlays, SDK controls and both JSON export sources. New stages read an aimed World cell 11 blocks away, switched tabs with the number keys and pinned a mob from its Nearby row.
- The multiplayer smoke passed over loopback TCP with a dedicated NeoForge server and a vanilla server, including every server API stage. A new stage confirmed that the client still held a finished World layer two refresh intervals after it rendered, while protocol 9 referenced it instead of resending it.
  - The first combined run failed at running cancellation. Time slicing had finished the fixture's small scan in one visit.
  - Earlier passes depended on host load. The fixture now caps steps per visit while it waits (`d082512`), and the rerun passed.
- Chromium against dedicated development servers:
  - Before the navigation merge (`0260d12`):
    - All 11 assets loaded, and idle 3D drew no WebGL calls.
    - Ctrl+wheel zoomed the map, and arrow keys still moved it after a toolbar click.
    - **Mob paths** listed 22 mobs, and a reload restored the view and layers.
    - After a lost WebGL context, 3D returned on restore, and the Nether showed its no-surface message.
    - Static assets revalidated with `304`, and keyed map responses carried `private, no-cache` with ETags.
  - On the combined tree, as reported by the browser port:
    - All 13 assets loaded from the bundle generation path without console errors, and idle 3D drew no WebGL calls.
    - The fragment view survived a reload.
    - A waypoint and a two-gate approach were created with the management link and persisted across a reload.
    - A staged bundle applied and rolled back with the same framing.

Measurements:

- One busy-village snapshot had 48 mobs with 256-node paths, a 4,096-tile terrain scan, a 49×49 World layer and a 49×49 pen with 96 horses. Encoded with each codec, it took 398,597 bytes in protocol 8 and 74,149 bytes in protocol 9, and 48,279 bytes while its overlays were unchanged.
- In mocked Chromium sessions, WebGL draw calls per second fell from 38 to 0 when idle in 3D, from 431 to 0 with a parked craft, and from 96 to 0 with Mob paths on. A banking craft's hull sprite bakes fell from 56 to 24 per 6 seconds. These results held after the port.

Limitations:

- Several panel behaviours compiled and passed unit tests only: line following (C2), the schedule **Now** control, the Routes double-click confirmation, pins across a dimension change, and Ctrl+Tab.
- Orbit, Chase and adaptive zoom were checked only in mocked browser tests.
- Browser touch and trackpad gestures, Safari and Firefox, a paused singleplayer world, and real airships are untested.
- The map server's hull back-off and trajectory deltas were tested only in unit tests.
- Tick and frame time were not profiled.
- The full All of Create pack and a Windows installation were not exercised.

Next: run [validation gates 38–43](TESTING_AND_UPDATES.md#validation-gates) in a cloned profile.
## 2026-12-01 — Alpha.36 live browser updates and follow cameras

The exact target build passed 137 Java tests, 31 required NeoForge GameTests, and the standalone SDK check on Temurin Java 21.0.9. Nine Chromium tests and 29 Python and PowerShell distribution tests passed.

Chromium exercised the map on a dedicated Minecraft 1.21.1 and NeoForge 21.1.265 fixture with Create 6.0.10, Create Aeronautics 1.3.2 and Sable 2.0.6. It drew and circled a real Sable craft, chased it through a turn and climb, and widened the framing in Adaptive zoom. While the dedicated process kept running, the management browser applied a staged update and returned to the same URL, zoom, center, and projection with the same listener run. Previous asset URLs and the saved dock kept working. The active update survived a server restart. Rollback switched the frontend while the server was running and persisted through another restart.

Browser regressions covered following through the frontend refresh, a wider set of close-view relief pages, and unchanged terrain during a delayed adjacent page. The overhead texture fixture showed all 16 sampled pages on alpha.36, up from 12 on alpha.35. The running-game staging tests preserved all installed JAR and world bytes. The original All of Create save still needs a playtest. [Browser map](WORLD_MAP.md) · [Browser-only updates](TESTING_AND_UPDATES.md#update-only-the-browser-map)

## 2026-12-01 — Alpha.35 camera terrain reuse

Five Chromium tests passed. Repeating the same warmed pan, orbit, and zoom on alpha.34 fetched four redundant full material responses. Alpha.35 fetched zero in the same sequence. A delayed neighboring page kept the original 2D texture pixels unchanged during transfer, after the new texture arrived with the same response-local index, and after panning back. A SwiftShader fixture reduced GPU vertex-buffer uploads from two to zero when revisiting a full-detail chunk. With texture replacement deferred, it drew the same surface in its map colors until the new texture was ready.

On Temurin Java 21.0.9, Minecraft 1.21.1 and NeoForge 21.1.265, `./gradlew --offline --max-workers=4 check build runGameTestServer -x downloadAssets` passed with the verified asset index. The run included 134 Java tests, 31 required GameTests and the SDK consumer. All 23 distribution tests passed under Linux with PowerShell and simulated Windows process discovery. The standalone dedicated world returned matching surfaces for 30 saved chunks through both detail profiles, with distinct conditional response validators. Chromium showed real terrain in 2D and in four 3D movement frames. It recorded ten scoped requests during warmup and one repeat request during movement, with zero page errors. The original All of Create save still needs a camera playtest. [Browser map](WORLD_MAP.md#saved-terrain-detail)

## 2026-11-30 — Alpha.34 waypoints and approaches

On Temurin Java 21.0.9, Minecraft 1.21.1 and NeoForge 21.1.265, `./gradlew --offline --max-workers=4 check build runGameTestServer -x downloadAssets` passed using the verified asset index. The run included 134 Java tests, 31 required GameTests and the standalone SDK consumer. All 23 distribution tests also passed under Linux with PowerShell and simulated Windows process discovery.

On the dedicated server with Create 6.0.10, Create Aeronautics 1.3.2 and Sable 2.0.6, the packaged JAR verified marker and credential isolation, revision conflicts, signed lateral and vertical guidance, a craft-local reference point, gate acceptance, flight draft capture and attachment expiry. A server process restart preserved the save ID, permanent waypoint and edited revision. Chromium displayed the saved waypoint, selected route, altitude profile and guidance from a real Sable craft in 2D and 3D with zero page errors. Three separate Chromium tests covered read-only access, mobile editing, reconnecting to the same save and isolation when switching saves.

The CC: Tweaked script passed five Lua 5.2 fixtures. An in-game CraftOS session, the original All of Create save and flight control under live gameplay remain unverified. [Navigation](NAVIGATION.md)

The integrated Survival client displayed the API-seeded pin and approach. The command opened the chart, **Done** returned directly to the game, and the Radar showed the selected gate's altitude and nose heading. JourneyMap 6.0.10 loaded the optional plugin and displayed the navigation overlays in its minimap. The packaged JAR contains no JourneyMap classes.

## 2026-11-30 — Alpha.33 Explore zoom and terrain priority

On Java 21, Minecraft 1.21.1 and NeoForge 21.1.265, 114 Java tests, 31 required GameTests and the SDK consumer check passed. The 23 Python and PowerShell distribution tests passed on Linux with mocked Windows process discovery. The installer contains the exact browser-tested JAR and all six browser assets.

Chromium used the pinned dedicated server with Create 6.0.10, Create Aeronautics 1.3.2 and Sable 2.0.6 over 3,461 stored chunks. Native wheel input moved the Explore camera from 90° overhead to 27° and back. The recorded cursor target stayed in place with no frames missing its archived coverage. Chunk 32,0 was the first saved terrain request, up from fifth in the paired alpha.32 run. Its surface arrived ahead of full relief. Fixed views and reload persistence passed, as did a centered and off-center camera following a moving and climbing airship. Chromium reported no page or WebGL errors.

Delayed-page and mesh tests verified cached surfaces across resolution changes, cancellation of an offscreen request, cursor-first refinement and exact settled geometry. Separate browser tests verified WebGL fallback and reduced motion. Frame timing varied on the software renderer, and the full All of Create profile still needs a playtest. [Browser map](WORLD_MAP.md#explore)

## 2026-11-30 — Alpha.32 responsive map and overhead airships

On Java 21, Minecraft 1.21.1 and NeoForge 21.1.265, 114 Java tests, 31 required GameTests and the SDK consumer check passed. The 23 Python and PowerShell distribution tests passed on Linux with mocked Windows process discovery. The installer contains the tested JAR and all six browser assets.

Paired software-rendered Chromium runs over 2,009 detailed chunks reduced median synchronized 2D pan rendering from 110.2 ms to 43.9 ms and p95 from 191.7 ms to 72.4 ms. Reversing the same tiles' input order reused the retained rasters. A separate cold wide 3D test over 1,024 detailed chunks drew its first terrain frame in 36.6 ms with finer meshes following, compared with 408.9 ms for alpha.31's blocking render. Settled WebGL draws fell from 1,152 to 192 per frame in that test. Separate pixel comparisons verified full relief, repeating textures and cutouts. A browser fixture also verified whole-world Fit, deferred archive pages and access revocation.

The dedicated server with Create 6.0.10, Create Aeronautics 1.3.2 and Sable 2.0.6 served equal color, elevation and surface material data in both forms of an eight-tile saved page while its chunks stayed unloaded. The gzipped page went from 916 bytes with relief to 492 bytes for the surface form. Each form used its own validator.

In a paired wide 2D drag connected to the modded server, median synchronous draw work fell from 12.6 ms to 6.0 ms while p95 was 27.6 ms before and 28.2 ms afterward. The browser held more visible saved tiles. Observed frame-gap p95 fell from 233 ms to 100.7 ms. Median frame gaps were 39.5 ms and 61.7 ms respectively on the software-rendered host.

With 1,536 saved and 90 live tiles in both 3D runs, median observed pan frame gaps fell from 73.5 ms to 47.2 ms and p95 from 132.7 ms to 78.9 ms. In the same fixture, an archived jump showed 2D terrain after 197 ms, down from 1,589 ms. The same terrain displayed full relief after switching to close 3D, while the Minecraft chunk stayed unloaded. Chromium rendered the textured silhouette of a real moving Sable hull beyond the marker and kept it centered while following. The fixture reported no page or WebGL errors.

The full All of Create profile still needs a playtest. [Browser map](WORLD_MAP.md#explore)

## 2026-11-30 — Alpha.31 map performance and settings

On Java 21, Minecraft 1.21.1 and NeoForge 21.1.265, 114 Java tests, 31 required GameTests and the SDK consumer check passed. The 23 Python and PowerShell distribution tests passed on Linux with mocked Windows process discovery. The installer contains the tested JAR and its four browser assets.

The dedicated server with Create 6.0.10, Create Aeronautics 1.3.2 and Sable 2.0.6 kept the existing alpha.30 cache readable, including relief and overview for unloaded terrain. It served unchanged map partitions with `304` and compressed a 640,414-byte aggregate frame to 9,537 bytes for a client accepting gzip. A real 32-chunk client reached all four view edges under the default capture settings. A separate server run used a one-chunk live radius and disabled background detail. It stayed at nine saved detail tiles while the coarse archive continued growing.

A paired Chromium/SwiftShader pan stress test reused regional archive meshes with the same detailed terrain, reducing median synchronized render time from 106.3 ms to 14.1 ms and vertex upload bytes by 96%. The stationary render median remained 7.3 ms. Separate visual checks covered material repetition, translucent water and instanced foliage.

In paired 10-second captures on the modded server, browser API transfer fell from 2,829,521 to 184,193 bytes at idle and from 4,839,023 to 304,622 bytes in flight. The browser held follow during approximately 126 blocks of movement, rendered saved detail, and reported zero JavaScript and WebGL errors. The Performance preset reduced a 1,280-pixel render canvas to 960 pixels wide during follow and persisted after reload. The full All of Create profile still needs a playtest. [Browser settings](WORLD_MAP.md#browser-settings)

## 2026-11-30 — Alpha.30 render-distance detail and explored-world view

On Java 21, Minecraft 1.21.1 and NeoForge 21.1.265, the build passed 111 Java tests, 31 required GameTests and the SDK consumer check. The 23 Python and PowerShell distribution tests passed on Linux with mocked Windows process discovery. The installer checksum and nested JAR matched the exact tested build.

A dedicated test client requested render distance 32 in a preloaded flat world. Observatory saved 3,399 detailed chunks in 35 seconds and captured slab roofs and colored supports at all four cardinal edges. After restarting, Chromium drew 960 saved surface tiles in the wide view and textured slab relief in unloaded chunk 32,0 at closer zoom. The four edge chunks and their overview tiles stayed available without Minecraft reloading them. A separate dedicated run repeated the capture and restart checks with Create 6.0.10, Create Aeronautics 1.3.2 and Sable 2.0.6.

An atlas stress test reopened 8,300 archived regions and read the first region after restart. Chromium fitted a synthetic 17,042-chunk overview with widely separated areas in 2D and 3D, showed both distant areas at world scale, and kept the overview visible while zooming in loaded regional terrain. Chromium reported zero page or WebGL errors. The full All of Create profile and integrated client still need a playtest. [Browser map](WORLD_MAP.md#explored-terrain)

## 2026-11-30 — Alpha.29 airship names and follow controls

Java 21.0.9, Minecraft 1.21.1 and NeoForge 21.1.265 passed 107 Java tests, 31 required GameTests and the SDK consumer check. The 23 Python and PowerShell distribution tests passed on the Linux host with mocked Windows process discovery.

The packaged JAR ran on the pinned dedicated server with Create 6.0.10, Create Aeronautics 1.3.2 and Sable 2.0.6. In Chromium, a private management tab renamed a loaded craft. A read-only tab and the telemetry endpoint picked up the Unicode name. Both links and the name survived a full dedicated process restart. Reset restored the captured native label. The command to stop and start the listener rotated both keys. In 3D, wheel zoom, drag pan and right-drag orbit preserved active follow. In 2D, keyboard zoom and pan did the same. Each view preserved the adjusted offset within one block as the actual craft moved. Chromium reported zero page or WebGL errors. A separate browser fixture exercised the editor's validation, focus and reload behavior, camera mode changes, angle presets, recentering and exiting follow.

The full All of Create profile and integrated client still need a playtest. [Browser map](WORLD_MAP.md#rename-an-airship)

## 2026-11-30 — Alpha.28 terrain detail during flight

For source commit `fb26e8a`, Java 21 passed 102 tests and the SDK consumer through `check build`. The headless `runGameTestServer -x downloadAssets` task passed 31 required GameTests on Minecraft 1.21.1 and NeoForge 21.1.265. The targeted tests covered negative aligned pages, the per-dimension saved coordinate index, bounded material page queries, authorization, and continued availability of the legacy centered query. All 23 distribution tests, the offline installer checksums, and the credential-free CurseForge preview passed.

A Chromium regression using the alpha.27 assets left a stored base 23 chunks away on both axes at overview detail while it remained visible in the Low camera. The final alpha.28 assets requested multiple visible pages and a combined texture bank. Six ship position updates during a 1.5-second detail response left the request intact. Previously live geometry stayed visible during the handoff, a current live sample took precedence over its saved copy, and the browser reported zero WebGL errors. Revoking the map key cleared the terrain.

The final JAR ran on a dedicated server with Create 6.0.10, Create Aeronautics 1.3.2, and Sable 2.0.6. Five controlled craft moves sampled 81 live chunks each and filled the 384-tile detail buffer, evicting an unloaded base. Its saved geometry and material bank remained available beyond the original centered query. Chromium followed the assembled craft through four controlled positions 25–33 chunks away on each axis while the base stayed detailed in the Low view. Both the base and an unrelated distant chunk remained unloaded during browser requests. Restarting the server recovered the same detailed tile before Minecraft loaded that chunk. The owner's full All of Create profile remains untested for this release.

## 2026-11-29 — Alpha.27 saved terrain detail

For source commit `8269dee`, Java 21 passed 102 tests and the SDK consumer through `check build`. The headless `runGameTestServer -x downloadAssets` task passed 31 required GameTests on Minecraft 1.21.1 and NeoForge 21.1.265. The new tests covered cache persistence and eviction, save and dimension isolation, corruption recovery, and authorized scoped HTTP requests. All 23 distribution tests, installer checksums, and the credential-free CurseForge preview passed.

Three pinned production dedicated sessions tested the final JAR. A remote chunk kept its original relief and ten block states, including a gap under a yellow wool roof, stained glass and both tall grass halves. After process restart, the same tile was returned at its original coordinates and its scoped material bank included the original textures and plant model. An ETag revalidation returned `304`. Chromium panned and zoomed to the saved scene and drew textured 3D terrain with zero WebGL errors. The Minecraft chunk stayed unloaded throughout the requests. A new live observation replaced the yellow roof with purple in the saved detail, and a different save had no access to those tiles. The owner's full All of Create profile remains untested for this release.

## 2026-11-29 — Alpha.26 wide browser map coverage

For source commit `c578280`, Java 21 passed 96 tests and the SDK consumer through `check build`. The headless `runGameTestServer -x downloadAssets` task passed 31 required GameTests on Minecraft 1.21.1 and NeoForge 21.1.265. The new terrain case checked overview elevations and colors, transparent blocks, and unloaded chunk preservation. The atlas tests verified that a nearby detailed sample takes precedence and that persisted overview tiles reopen. All 23 distribution tests, offline installer checksums, and the credential-free CurseForge preview passed.

In a pinned production dedicated fixture, changing a stationary client's requested view from 8 to 32 expanded the archive from 257 to 3,461 chunks. The overview reached ±32 in all cardinal directions and respected the rounded view. The detailed map stayed nearby. In a separate session with server view distance 10, moving 768 blocks expanded coverage from 385 to 770 chunks. Chromium rendered the expanded coverage in both modes. The original and new areas retained identical overview tiles after restarting the server, before a player joined. An out-of-view witness chunk stayed unloaded.

Under the same server view-distance setting of 10, the alpha.25 control stopped at 81 chunks within four chunks of the player. Setting `overviewDistance = 6` on alpha.26 produced 157 overview tiles and stopped new sampling at six chunks, even with terrain streamed out to eight chunks.

Chromium exercised synthetic archive growth from 4,096 to 8,192 chunks, including first fit after an empty startup response, 2D and tilted 3D terrain at distant coordinates, nearby detailed geometry, and follow while the wider archive grew. The alpha.25 reconnect replay also passed. The released build has yet to be checked in the owner's customized singleplayer profile.

## 2026-11-29 — Alpha.25 browser session continuity

For source commit `323cdcd`, Java 21 passed 95 tests and the SDK consumer through `check build`. The headless `runGameTestServer -x downloadAssets` task passed 30 required GameTests on Minecraft 1.21.1 and NeoForge 21.1.265 using the verified 1.21.1 asset index. All 23 distribution tests, the offline installer and embedded JAR checksums, and the credential-free CurseForge preview passed.

The access tests verified that a copied or replacement save starts without permission to use another save's key. Chromium exercised the packaged assets against a loopback fixture that disconnected and reopened on the same port. It checked that the map retained the camera and layers during a network failure and startup `503`, refreshed optional feeds when the listener run changed, and cleared access after `401`.

The final JAR passed four production dedicated sessions on the pinned target. One Chromium tab stayed open through process shutdown and saved-world restart. The new listener used the same port and bearer, the offline terrain stayed visible, and the tab resumed the Low camera, selected layers, and structure diagnostics. Explicit stop survived another restart. Manual start reused the port with a new key and the old tab reported **Access expired**. A copied save stayed off and rejected both original credentials. The bearer remained in installation-local access storage, outside the world save and mod configuration.

## 2026-11-29 — Alpha.24 vines and grass

For source commit `dd844c9`, Java 21 passed 90 tests and the SDK consumer through `check build`. The headless `runGameTestServer` task passed all 30 required GameTests on Minecraft 1.21.1 and NeoForge 21.1.265, using the official asset index and omitting client asset downloads. All 23 distribution tests, offline installer checksums, and the credential-free CurseForge preview passed.

The model resolver checked 46 states against the official Minecraft client resources, including all 32 vine attachment combinations. Two production dedicated fixtures with the packaged JAR checked 20 plant states across 36 targeted placements, including wall, ceiling and corner vines, grass and fern halves, and berry and stem variants. A separate dense tile contained 256 double-height grass plants. The fixtures covered both supplied vanilla assets and the geometry-only fallback.

Chromium replayed both production captures using the packaged assets and drew all 512 grass halves with zero WebGL errors. In an isolated stock tall-grass quad, the two camera directions each matched all 256 texture samples and preserved the same 90 opaque texels as vanilla. The owner's full modpack and resource combination remain outside this run.

## 2026-11-29 — Alpha.23 fullscreen browser diagnostics

For source commit `366cc76`, Java 21 passed 87 tests and the SDK consumer through `check build`, plus 29 required GameTests through `runGameTestServer` on Minecraft 1.21.1 and NeoForge 21.1.265. The GameTests checked path cursor and destination parity, unchanged mob navigation, loaded outer structure bounds, and unloaded-start handling. All 23 distribution tests, offline installer checksums, and the credential-free CurseForge preview passed. The installer contained the verified JAR and the four matching browser assets.

A pinned dedicated fixture with Create 6.0.10, Aeronautics 1.3.2 and Sable 2.0.6 returned an active ten-node zombie path and the whole generated plains village bounds. The diagnostics endpoint rejected a missing map key and the telemetry token, validated the query, reported unloaded chunks and left the world's 559 generated chunk slots unchanged. An integrated Survival fixture opened the map as its owner with cheats disabled, read an idle cow and loaded swamp hut bounds, rejected an unauthenticated request, and closed the listener before saving.

Chromium connected to the packaged map on the pinned dedicated server. At 1440 × 900 and 390 × 844 it verified the edge-to-edge 2D and 3D map, the layer drawer, route and bound selection, mob follow, independent layer toggles, right-drag, textured terrain, and the live airship marker with zero WebGL errors.

The browser shows active navigation for loaded mobs and whole generated structure bounds around the view center. The owner's full All of Create playthrough remains a separate check.

## 2026-11-29 — Alpha.22 camera presets and explored terrain cache

For source commit `1bdc03e`, Java 21 passed 86 tests and 29 required GameTests on Minecraft 1.21.1 and NeoForge 21.1.265. All 23 distribution tests, offline bundle checksums, and the credential-free CurseForge preview passed.

A pinned dedicated fixture sampled a remote chunk, updated its observed height and color, and recovered it through both map and process restarts. The live frame excluded the remote chunk after restart while the atlas still included it. A second save had an independent cache. Opening the map and reading the atlas left all generated region slots unchanged. The atlas required a map key, and a conditional request for unchanged coverage returned `304`.

Chromium verified the 18°, 35°, 54°, and 72° presets, custom tilt, pointer-anchored zoom, follow, and narrow controls. The packaged browser assets rendered the recovered remote tile in both 2D and the Low 3D view, including conditional refresh. A synthetic stress test rendered 8,192 archived chunks at 12° with one archived-terrain draw and zero WebGL errors. Recent detail took precedence and unsampled cells stayed empty. The cache records terrain observed while the service runs. Existing world areas acquire coverage as they are sampled during play.

## 2026-11-29 — Alpha.21 ladders, torches, plants and pumps

For source commit `e076548`, Java 21 passed 80 tests and 29 required GameTests on Minecraft 1.21.1 and NeoForge 21.1.265. All 23 distribution tests, offline bundle checksums, and the credential-free CurseForge preview passed.

The pinned dedicated fixture used Create 6.0.10, Aeronautics 1.3.2, Sable 2.0.6, Quark 4.1-488, Zeta 1.1-40, and Copycats+ 3.0.11. It verified 57 stationary placements, including 13 unsupported ladder positions, and published 37 distinct block models. All six pump directions, torches, kelp at the surface and underwater, fences, and open and closed gates were observed. Twelve model placements stayed fixed in the local axes of a craft through a 90-degree turn. The fixture also verified the 37 models without a supplied vanilla asset pack. A separate asset probe checked 590 vanilla state keys.

Chromium consumed the packaged browser assets and captured final fixture data. It verified continuous blended water, underwater kelp pixels, legacy snapshots and the 2D view with zero WebGL errors. The previous Industrialized Architecture fixture also passed. Pump cogs use a fixed spin angle. Copycats+ ladders use the installed base texture for both parts. The owner's full pack remains outside these checks.

## 2026-11-29 — Alpha.20 Industrialized Architecture

For source commit `ef5bc96`, Java 21 passed 76 tests and 29 required GameTests on Minecraft 1.21.1 and NeoForge 21.1.265. All 23 distribution tests, offline bundle checksums, and the credential-free CurseForge preview passed.

The installed asset resolver checked 164 Industrialized Architecture 0.1.1b block IDs across 6,028 model-state rules, with and without vanilla client assets. Texture rotations were compared with Minecraft UV locking over 768 cases. The fallback geometry matched the occupied volume and exposed faces of nine vanilla parent templates.

A dedicated fixture with Create 6.0.10, Aeronautics 1.3.2, and Sable 2.0.6 placed all 164 add-on blocks at 544 positions. Its materials endpoint provided 220 detailed shapes, 39 textured cubes and four intentionally empty railings across 263 distinct states without a supplied vanilla asset pack. Chromium verified all 256 catwalk instances on a single tile, every visible railing-side combination, a cross-chunk run, seven architecture details through a craft turn, and the 2D view. WebGL reported zero errors. Previous overhang and mechanical block replays also passed.

Connected textures use their base patterns. Foggy glass uses the cutout shader and door geometry uses the block state pose. The owner's full pack remains outside these checks.

## 2026-11-29 — Alpha.19 detailed mechanical blocks and lily pads

For source commit `838bf57`, Java 21 passed 72 tests and 29 required GameTests on Minecraft 1.21.1 and NeoForge 21.1.265. All 23 distribution tests, offline bundle checksums and the credential-free CurseForge preview passed.

A dedicated fixture with Create 6.0.10, Aeronautics 1.3.2 and Sable 2.0.6 verified the installed models for a lily pad, both water-wheel sizes, horizontal and vertical pipes, a pipe junction, a glass pipe, and all three block propeller types. The lily pad plane sat 1/64 block above its base. The connected pipe models reached the expected neighboring block boundaries. Wooden, andesite and smart propellers and a connected pipe stayed on the same craft through a 90-degree turn.

Chromium used the packaged browser assets and captured live payloads to verify textured vertices for all 14 placed targets across 13 state keys, the translated and turned craft, the 2D view and legacy fallback. WebGL reported no errors. Wheels and blades use a fixed preview pose. The owner's full pack and custom bearing assemblies remain outside these checks.

## 2026-11-29 — Alpha.18 sampled overhangs and walls

For source commit `675c9b2`, Java 21 passed all 69 Java tests and 29 required GameTests through `check build runGameTestServer` on Minecraft 1.21.1 and NeoForge 21.1.265. The new GameTest verified the gap beneath a ledge, the actual material of its support, the sampling depth and unchanged world blocks. All 23 distribution tests, the offline bundle checksums and the credential-free CurseForge preview passed.

The exact dedicated fixture sampled a yellow wool roof across a chunk boundary, ten air blocks beneath it, stone and wood supports, and Create brass casing. Replaying equivalent terrain through Chromium reproduced a yellow curtain in alpha.17. Alpha.18 drew the textured roof and underside, correct support materials, and open space beneath the roof. The new mesh had no shared face inside the roof at the chunk boundary. Chromium verified the overhead map and older frame compatibility with zero WebGL errors.

With the packaged JAR, the dedicated Sable 2.0.6, Create 6.0.10 and Aeronautics 1.3.2 fixture preserved all 3,462 exposed faces on a 1,722-block moving craft before and after a turn. The owner's playthrough and the exact structures in the screenshot remain unverified.

## 2026-11-29 — Alpha.17 textured browser map and continuous hulls

For source commit `836021e`, `check build` passed 69 Java tests and the standalone SDK consumer on Java 21, Minecraft 1.21.1 and NeoForge 21.1.265. `runGameTestServer` passed all 28 required GameTests, including terrain material index order and unloaded chunk preservation. All 23 distribution tests passed with PowerShell 7.5.4. The installer ZIP, packaged JAR checksums and credential-free CurseForge preview passed.

The hosted [build and Windows installer](https://github.com/dominic-pasquarelli/observatory/actions/runs/46286268204), [Survival client](https://github.com/dominic-pasquarelli/observatory/actions/runs/46286268202), and [dedicated and vanilla multiplayer](https://github.com/dominic-pasquarelli/observatory/actions/runs/46286268156) workflows passed.

A disposable integrated Survival world opened the map with cheats disabled. The materials response matched both expected tinted RGBA colors from the active test resource pack's custom grass texture. The full graphical Survival smoke also passed its inspector, SDK controls, and export checks. On the production dedicated fixture, Create 6.0.10, Aeronautics 1.3.2 and Sable 2.0.6 assembled a 1,722-block craft across plot chunks. Its 36 combined rectangles reproduced all 3,462 exposed unit faces, including the six-block opening. The fixture resolved textures for vanilla wool, a rotated log, and Create andesite casing. Translation and a quarter turn preserved the local mesh and UUID. Removal cleared the model. The map and materials routes rejected the separate telemetry credential.

Chromium with WebGL2 and SwiftShader verified terrain texture and hull pixels, repetition across merged faces, rotation, legacy snapshots, palette fallback, and the 2D fallback on WebGL context loss. The captured dedicated payloads rendered all 36 textured hull faces before and after the movement and quarter turn, with zero WebGL errors. The owner's full modpack and playthrough hull remain the next visual comparison.

## 2026-11-28 — Alpha.16 tilted map and craft geometry

For source commit `16844b9`, Java 21 passed 67 unit tests and 28 required GameTests on Minecraft 1.21.1 and NeoForge 21.1.265. The terrain test verified that the height and RGB grid align to the same visible face and leave distant chunks unloaded. All 23 distribution tests passed locally and in the [hosted build](https://github.com/dominic-pasquarelli/observatory/actions/runs/46219899882). Offline bundle checksums and the credential-free CurseForge preview passed. The [Survival](https://github.com/dominic-pasquarelli/observatory/actions/runs/46219899855) and [dedicated and vanilla](https://github.com/dominic-pasquarelli/observatory/actions/runs/46219899874) workflows passed.

The production dedicated fixture used the release versions of Create 6.0.10, Aeronautics 1.3.2 and Sable 2.0.6. It assembled two differently colored concrete blocks in an isolated world. The world-map API reported their local cube coordinates and colors, retained the hull geometry after the craft moved and turned 90 degrees, and cleared the geometry when the craft was removed. The airship API reported the new parent-world position and quaternion. The final JAR's Java classes match the fixture's JAR byte for byte, and its browser assets match the final browser test files.

Chromium with WebGL2 and SwiftShader rendered height relief, the selected path, and moving craft geometry. A replay of the pinned dedicated fixture's payloads rendered both real sampled blocks and updated the craft model at the new position and heading. The browser tests also exercised 2D and 3D switching, orbit, mobile width, legacy RGB-only tiles, context-loss fallback, and credentials. The owner's full modpack was outside the alpha.16 runtime fixture.

## 2026-11-28 — Alpha.15 airship telemetry

For source commit `b34a806`, the Java 21 build passed 67 unit tests and 28 required GameTests on Minecraft 1.21.1 and NeoForge 21.1.265. New tests cover scoped HTTP credentials, exact route matching, bounded trajectory history, discontinuities, and immutable snapshots. The [hosted build and installer](https://github.com/dominic-pasquarelli/observatory/actions/runs/46197743261) passed all 23 distribution tests. The locally packaged offline Windows and Java SDK bundles passed checksum or ZIP validation, and the credential-free CurseForge preview passed. The [Survival](https://github.com/dominic-pasquarelli/observatory/actions/runs/46197743178) and [dedicated and vanilla](https://github.com/dominic-pasquarelli/observatory/actions/runs/46197743167) workflows passed. A standard-library consumer issued the authenticated list, detail and trajectory requests against a loopback test endpoint.

The packaged JAR passed on a stock dedicated server and an exact-core dedicated fixture with Create 6.0.10, Aeronautics 1.3.2 and Sable 2.0.6. The stock fixture returned an empty `missing` frame, and the telemetry credential could only read telemetry and capabilities. The exact-core fixture assembled a named two-block craft, matched its parent-world position and 90-degree quaternion after a teleport, and preserved its UUID. An observed 64-block jump marked a new trajectory segment. A tilted drop supplied native downward linear velocity and nonzero angular velocity on contact. Removing the craft cleared its live state and trail. Restarting the listener preserved the optional telemetry credential and rotated the map key.

The full required profile retest used a disposable copy of the world. The host terminated two client launches before the telemetry probe completed, including one retry that reached integrated-server startup. The dedicated exact-core run supplied the live Sable telemetry evidence for this version.

## 2026-11-28 — Alpha.14 browser map

For commit `371ae0d`, Java 21 ran all 60 unit tests and 28 required server GameTests on Minecraft 1.21.1 and NeoForge 21.1.265. Tests covered loopback HTTP policy and listener shutdown, tile RGB order, transparent surfaces and unloaded-chunk preservation. The [hosted build](https://github.com/dominic-pasquarelli/observatory/actions/runs/46196164679) passed all 23 distribution checks and the Windows installer job. The offline bundle checksum and credential-free CurseForge preview passed. The [Survival](https://github.com/dominic-pasquarelli/observatory/actions/runs/46196164740) and [dedicated and vanilla](https://github.com/dominic-pasquarelli/observatory/actions/runs/46196164738) workflows passed.

The integrated Survival fixture ran with cheats disabled. The owner opened `/observatory_map`, received 41 terrain tiles and a player marker, and stopped the listener. Chromium opened the actual game-backed page and exercised an authenticated session, marker following and dimension switching. Separate desktop and mobile browser checks exercised pan, zoom, coverage fitting, layer filtering, session-key replacement and literal rendering of untrusted labels.

A dedicated no-optional-mod fixture published known RGB tiles with zero players. The exact Aeronautics 1.3.2 and Sable 2.0.6 dedicated fixture passed against the packaged JAR after an initial dedicated-only reflection failure was fixed with exact server method handles. It assembled a real sub-level, moved it in its parent world and verified a stable marker ID and changed coordinates. Removing the sub-level removed its marker. The dedicated fixture also verified incorrect or absent credentials, rejected host and origin, listener shutdown, and key rotation.

The required All of Create profile opened the map from a copied disposable world with the final packaged JAR. The authorized endpoint returned 41 terrain tiles, the local player and the `available` Aeronautics capability. A two-block Sable craft kept the same marker ID as its parent-world position changed. Missing and invalid keys returned `401`. The map listener closed on command and the world saved cleanly. The test used Linux software rendering with the export's shader-off setting, the patched Create JAR and the supplied configuration.

## 2026-11-28 — Alpha.13 modpack compatibility

For commit `d2aa16d`, [hosted build and installer checks](https://github.com/dominic-pasquarelli/observatory/actions/runs/46192635369) passed on the pinned Minecraft 1.21.1 and NeoForge 21.1.265 target. All 57 Java unit tests, 27 required server GameTests, and 23 distribution tests passed. The [Survival](https://github.com/dominic-pasquarelli/observatory/actions/runs/46192635364) and [dedicated and vanilla multiplayer](https://github.com/dominic-pasquarelli/observatory/actions/runs/46192635357) smoke checks passed. The validated offline Windows bundle matches the source commit and packaged JAR checksum.

A dedicated loopback fixture used the supplied profile's patched Create 6.0.10 and CC: Tweaked 1.120.2, and the pinned Aeronautics 1.3.2 and Sable 2.0.6. It verified permission denial and successful stationary shaft inspection. A second fixture assembled, moved and verified a shaft in Sable's plot coordinates. The SDK returned `UNSUPPORTED_COORDINATE_FRAME` and continued to inspect the stationary shaft. That fixture ran with alpha.12 plus the new integration classes. The guard's compiled instructions and API status matched packaged alpha.13.

A separate graphical run with the profile's Sodium 0.8.13 and Iris 1.8.14 beta 1 passed the Survival and SDK smoke workflow with the supplied shader-off settings. Screenshots verified World heatmap tiles and the structure wireframe. Mod JAR inspection found competing default shortcuts. Alpha.13 chooses Alt+O and Alt+I when Fuel & Water Information is loaded. [Shortcut defaults](ONBOARDING.md#inspector-controls-and-server-settings)

The customized profile's 296 required files and supplied overrides were staged privately for a separate production NeoForge client run with Linux software rendering. The required profile reached its title screen both independently and with the packaged alpha.13 JAR. With alpha.13 the client generated and joined a fresh integrated Survival world. The run preserved the supplied shader-off setting, default resource packs, patched Create JAR and Paxi configuration. The seven optional manifest choices were staged separately. The original playthrough, enabled shaders and a dedicated full-profile multiplayer session remain unverified.

In that world, Alt+O and `/observatory` both opened the panel, and Alt+I activated inspect mode. Plain O opened the pack's fuel and water overlay editor. Nearby displayed naturally spawned chickens, an active movement target and a separately introduced horse. `/observatory export` wrote schema v1 JSON with authoritative data from the integrated server. A Hostile spawn scan completed all 2,401 samples, and the panel's export included the completed scan. In Spectator, Structure borders found `integrated_villages:quark/minka_village` and 20 pieces near the generated village.

## 2026-11-28 — Alpha.12 client controls and optional Create inspection

For commit `2a69078`, Java 21 `./gradlew check build runGameTestServer` passed locally for Minecraft 1.21.1 and NeoForge 21.1.265, with 57 unit tests and 27 required server GameTests. The SDK-only consumer and the separate example mod compiled. The [hosted build](https://github.com/dominic-pasquarelli/observatory/actions/runs/46190593746) passed packaging and 23 distribution tests, including the Windows installer. The credential-free CurseForge preview verified the same source commit and runtime JAR checksum.

The local and [hosted integrated Survival checks](https://github.com/dominic-pasquarelli/observatory/actions/runs/46190593738) exercised inspection, pinning, route controls, schedule preview, export and a Block Light scan with the panel closed. The SDK opened the World tab on the completed scan, changed the visible draft to Skylight and a different Y offset, and closed the panel. The separate example mod opened the tab through a client command. Client view preserved local export and denied server-only scans.

The [dedicated multiplayer workflow](https://github.com/dominic-pasquarelli/observatory/actions/runs/46190593729) passed the scan job lifecycle, rejected an unauthorized block inspection, and returned the example inspector's data for a placed oak log after granting permission. The Create capability reported `MISSING_MODS`. The client also connected to a separate vanilla server and displayed Client view.

A separate loopback run on the pinned NeoForge version used the packaged Observatory and example JARs with Create 6.0.10. A real modded client received a denial before authorization and then used the example command to inspect a placed `create:shaft[axis=x]`. The built-in provider returned `mechanism=transmission` and `axis=x` with status `AVAILABLE`. A separate registered provider whose mod was absent reported `MISSING_MODS`. This run covered stationary block-state details. Moving Aeronautics/Sable structures, live kinetic data, and the owner's full pack remain untested.

## 2026-11-28 — Alpha.11 SDK scan jobs

Java 21 `./gradlew check build runGameTestServer` passed locally for Minecraft 1.21.1 and NeoForge 21.1.265, with 54 unit tests and 27 required server GameTests. The added tests verify that a finishing scan uses its work slot and leaves the queue, and that the API scan cooldown survives a paused panel. The Java-only consumer compiled against the SDK and read a completed job.

For commit `5b6fda1`, the [hosted build](https://github.com/dominic-pasquarelli/observatory/actions/runs/46188682697) passed packaging, the exact runtime build, GameTests, SDK examples, CurseForge preview and 23 distribution tests including the Windows installer. The [integrated Survival workflow](https://github.com/dominic-pasquarelli/observatory/actions/runs/46188682657) passed the panel and both JSON export sources against the shared scanner code.

The [dedicated multiplayer workflow](https://github.com/dominic-pasquarelli/observatory/actions/runs/46188682655) connected to a disposable NeoForge server and completed World, terrain and enclosure jobs before opening the panel. It checked invalid requests, denied access, cancellation while queued and running, and stable work after cancellation. The separate example mod polled a World scan through completion while the panel kept its original scan. The test also verified permission revocation and a separate vanilla loopback connection. The full Create/Aeronautics pack remains pending.

## 2026-11-28 — Alpha.10 Java SDK and JSON export

Java 21 `./gradlew check build runGameTestServer` passed locally for Minecraft 1.21.1 and NeoForge 21.1.265. All 52 Java unit tests and 27 required server GameTests passed. The Java consumer compiled and ran with only the SDK on its classpath. The example NeoForge JAR compiled against the SDK and the game dependencies. The local distribution bundle and SDK checksums were verified.

For commit `8b55411`, the [hosted build](https://github.com/dominic-pasquarelli/observatory/actions/runs/46186010506) published separate runtime and SDK artifacts and passed all 23 distribution tests, including the Windows installer. The CurseForge metadata preview passed.

The [integrated Survival smoke](https://github.com/dominic-pasquarelli/observatory/actions/runs/46186010466) verified the client adapter before and after a simulated companion loss. It ran the export command in both modes and the independent Python reader parsed both files. The authoritative export retained the selected Warden's attack target and goal block. In Client view the corresponding server fields were absent. The screenshot shows Export JSON in the panel header.

The [multiplayer smoke](https://github.com/dominic-pasquarelli/observatory/actions/runs/46186010609) verified denial, a rate-limited on-demand server query, a cached authorized World scan and permission revocation. It loaded the example as a separate mod and verified `/observatory_sdk_count` produced a mob count. The same workflow exercised a vanilla loopback connection. The user's full Create/Aeronautics pack remains pending.

## 2026-11-28 — Alpha.9 mob targets and Warden anger

Java 21 `./gradlew check build runGameTestServer` passed locally for Minecraft 1.21.1 and NeoForge 21.1.265. All 49 Java unit tests and 27 required server GameTests passed. Coverage includes preserving an existing path, reading the requested block of a partial route, suppressing a removed attack target, and distinguishing Warden anger, leading suspect, remembered disturbance, and active attack without changing AI. Protocol 8 preserves separate movement, attack and Warden fields within the tested payload budget.

For commit `7e13973`, the [hosted build](https://github.com/dominic-pasquarelli/observatory/actions/runs/46127622468) passed the Linux build, GameTests, bundle checks, CurseForge preview and 23 distribution tests including the Windows installer. The [integrated Survival run](https://github.com/dominic-pasquarelli/observatory/actions/runs/46127622497) rendered both marker colors before selecting the Warden, inspected its readouts, and exercised the simulated channel fallback. The [multiplayer run](https://github.com/dominic-pasquarelli/observatory/actions/runs/46127622470) passed dedicated NeoForge authorization and vanilla fallback over loopback TCP.

The full CurseForge pack playtest remains pending.

## 2026-11-28 — Alpha.8 livestock markers and installation

The Java 21 run of `./gradlew check build runGameTestServer` passed for Minecraft 1.21.1 and NeoForge 21.1.265. All 48 Java unit tests and 25 required server GameTests passed.

All 23 Python and PowerShell distribution tests passed. The offline install tests exercised a pasted profile path, rejection of a profile without CurseForge metadata, read-only preview, and installation preserving the other mod JAR. The uploader preview verified the JAR without credentials or a network call. The Linux host used PowerShell with mocked Windows process discovery.

For commit `f42d8f2`, the [hosted build](https://github.com/dominic-pasquarelli/observatory/actions/runs/46118947862) passed the exact target build, server GameTests, Windows installer tests, bundle validation and credential-free CurseForge preview. No upload or publication was performed.

The [integrated Survival workflow](https://github.com/dominic-pasquarelli/observatory/actions/runs/46118947836) selected a cow from a real pen roster, verified Locate kept the camera steady, and hid the individual marker while retaining the horse pair. A local screenshot of the same flow showed the gold cow marker and both pink horse markers.

The [multiplayer workflow](https://github.com/dominic-pasquarelli/observatory/actions/runs/46118947959) connected over loopback TCP to dedicated NeoForge 21.1.265 and Mojang's vanilla 1.21.1 server in disposable Survival worlds. The dedicated server denied a non-operator, displayed the permission reason, and later accepted a World scan from the same connected player after granting access. The vanilla connection displayed tracked mobs and the missing-compatible-server reason. Both servers used offline test accounts. A normal online-authenticated server, the installed CurseForge app, and the owner's full pack still need validation.

## 2026-11-28 — Alpha.7 enclosure inspection and session-aware navigation

The Java 21 run of `./gradlew check build runGameTestServer` passed for Minecraft 1.21.1 and NeoForge 21.1.265. All 48 JUnit tests and 25 required server GameTests passed. Added coverage for enclosure intent across keepalives and scan cooldown, payload bounds, closed and open pens, shared fences, unloaded terrain, and goal-based horse ranking.

All 20 Python and PowerShell distribution tests passed. The shell smoke syntax and relative documentation links passed local checks.

For commit `99a022c`, the [hosted build](https://github.com/dominic-pasquarelli/observatory/actions/runs/46117603663) passed the Linux and Windows jobs. The [graphical smoke](https://github.com/dominic-pasquarelli/observatory/actions/runs/46117603634) used the direct World picker, inspected a pen by clicking its fence, and highlighted both recommended horses in a disposable Survival world. The screenshots show the full tab labels, the pen and pair markers, and the Client view roster with World scanning disabled. The workflow simulated the missing compatible channel. A real remote server connection and the owner's full pack still need a playtest.

## 2026-11-28 — Alpha.6 farm diagnostics

The Java 21 run of `./gradlew check build runGameTestServer` passed for Minecraft 1.21.1 and NeoForge 21.1.265. All 42 JUnit tests and all 22 required server GameTests passed. The new fixtures cover guardian source bounds and sky, outpost pillager light, cow pasture and biome, ordinary spawner placement and activation state, raw allay duplication state and recorded generation pieces, and horse trait inheritance and comparison inputs. The spawner, Allay and horse fixtures check that inspection preserves the tested gameplay state.

All 20 Python and PowerShell distribution tests passed. The standalone JAR excludes development test classes and nested JARs. Documentation links and the graphical smoke shell syntax passed local checks.

For commit `7f0155c`, the [hosted build](https://github.com/dominic-pasquarelli/observatory/actions/runs/46115773860) passed the Linux and Windows jobs. The [graphical smoke](https://github.com/dominic-pasquarelli/observatory/actions/runs/46115773859) finished the hostile-spawn, structure and ordinary zombie spawner scans in a disposable Survival world. The screenshots show the spawner's activation and attempt ranges, sampled delay, nearby count and light-blocked cells.

The full modpack and visual playtests of the natural farm, horse and allay views still need validation.

## 2026-11-28 — Alpha.5 structure and village overlays

The Java 21 run of `./gradlew check build runGameTestServer` passed on Minecraft 1.21.1 and NeoForge 21.1.265. All 37 JUnit tests and all 15 required server GameTests passed. New checks cover structure bounds from loaded neighboring start chunks, duplicate and unavailable references, golem floor ordering and clearance, nominal bell coverage without ringing a bell, route visit counts across different Y levels, and bounding-box packet validation.

All 20 Python and PowerShell distribution tests passed. The standalone JAR excludes development test classes and nested JARs. Relative documentation links and the graphical smoke shell syntax passed local validation.

For commit `e267d33`, the [hosted build](https://github.com/dominic-pasquarelli/observatory/actions/runs/46114648724) passed the Linux and Windows jobs. The [graphical smoke](https://github.com/dominic-pasquarelli/observatory/actions/runs/46114648717) opened the panel in a disposable Survival world, finished the hostile-spawn scan, selected Structure borders through the GUI, and finished a scan of a known swamp hut start. The screenshots show the matched structure ID and its rendered wireframe.

The full modpack, a separate dedicated client connection, and in-game playtests of the remaining alpha.5 controls still need validation.

## 2026-11-28 — Alpha.4 routes, villager diagnostics and World layers

The Java 21 run of `./gradlew check build runGameTestServer` passed on Minecraft 1.21.1 and NeoForge 21.1.265. All 34 JUnit tests passed. Coverage includes recording gaps, time and dimension boundaries, client preference parsing and replacement, new world layer and trade payload bounds, and slime chunk permissions. All 12 required Minecraft GameTests passed. New fixtures compare skylight with a covered and uncovered floor, observe seed-derived slime classifications without loading distant terrain, and read selected villager housing, breeding, bell and trade state without taking tickets or changing offers.

All 20 distribution tests passed with Python and PowerShell. The standalone JAR contains its access transformer declarations and excludes the development fixture classes and bundled JARs. Local checks validated links and workflow syntax.

For commit `79d4fb7`, the [hosted build](https://github.com/dominic-pasquarelli/observatory/actions/runs/46113615502) passed the Linux and Windows jobs. The [graphical smoke](https://github.com/dominic-pasquarelli/observatory/actions/runs/46113615434) launched a disposable Survival world under Xvfb, opened Observatory using its keybind, received live integrated-server data and finished a hostile-spawn scan. The captured screenshots show the World controls, sample counts and visible heatmap in the world.

The separate dedicated-client connection, visual review of the trade and route controls, actual Windows profile, CurseForge publishing and Create/Aeronautics pack still need their respective checks.

## 2026-11-28 — Alpha.3 world overlays and distribution

The Java 21 build passed `./gradlew check build runGameTestServer` on Minecraft 1.21.1 and NeoForge 21.1.265. All 24 JUnit tests passed, including world snapshot bounds, same-request round trips, and world scan request coalescing. All nine required server GameTests passed. New fixtures cover dark and lit floor cells, blocked headroom, missing support, gamerule suppression, scan budgets, chunk alignment, and preserving unloaded chunks.

All 20 distribution tests passed with Python and PowerShell on Linux. They cover installer rollback, profile selection, current-build detection, validated downloads, artifact provenance, and the mocked CurseForge upload and manual-release contract. The public GitHub source and an installable test artifact are independent of a CurseForge listing.

The [hosted workflow](https://github.com/dominic-pasquarelli/observatory/actions/runs/46111331322) passed both the Linux build and Windows installer jobs for commit `c8a5c98`. GitHub lists the `observatory-neoforge-1.21.1` installable artifact for that run.

The virtual display could not connect on this host. Rendering and game mode controls still need the in-game playtest. The actual Windows profile, CurseForge author submission, app updates, and Create/Aeronautics pack still need their respective checks.

## 2026-11-27 — Alpha.2 livestock and terrain comparisons

The local Java 21 build for Minecraft 1.21.1 and NeoForge 21.1.265 produced the alpha.2 JAR. The test reports show 21 passing Java unit tests, and the Minecraft server log shows all seven required GameTests passed. The new fixtures cover mixed mob selection, a live wandering goal and destination, a simulated open gate in a closed pen, and a lowered path crossing excavated terrain. The existing villager observation and scan boundary checks also passed.

These server fixtures exercise collection and geometry. The new GUI's appearance, spectator selection through a running client, a client connection, and the full CurseForge pack still need the [enclosure playtest](MOB_TERRAIN.md).

The final run also checked that an airborne starting point reports the gate comparison as unavailable. All 13 packaging and installer tests passed locally. The hosted Linux build, server GameTests, JAR packaging and Windows installer tests passed for commit `7e2a762`. The installable build is available in the [workflow artifacts](https://github.com/dominic-pasquarelli/observatory/actions/runs/46108880143).

## 2026-11-27 — Hosted alpha build and Windows verification

**Scope:** independently build and package code commit `c9ef30fcc8f3314f1b9e61f11e513c51d9495271` in GitHub-hosted environments. [Workflow run 46107565789](https://github.com/dominic-pasquarelli/observatory/actions/runs/46107565789) completed successfully for both jobs.

**Linux:** Java 21 exact-target `check build`, all three real headless-server GameTests, standalone JAR validation and artifact uploads succeeded. The GameTest log reports all three required tests passed in 812.4 ms. The `observatory-neoforge-1.21.1` installable artifact records the tested code commit and includes the JAR, build metadata and checksums.

**Windows:** Windows-2022 with Python 3.12 and PowerShell ran all 13 distribution tests successfully, with zero skips. This validates the tested file transactions on Windows; process-discovery cases still use mocks and no actual CurseForge profile was modified.

**Limitations/next:** the visual client, an actual client/server handshake, real Minecraft process discovery and the owner's Create/Aeronautics playthrough still need their first in-game checks. No public binary release was published; the compiled alpha is available as a build artifact. Documentation-only evidence updates do not rebuild the unchanged mod.

## 2026-11-27 — First alpha target build and real server integration

**Scope:** compile and package the mod against Minecraft Java 1.21.1 / NeoForge 21.1.265, exercise host logic and run controlled integration checks in the actual game server.

**Checks and results:** the final `./gradlew check build runGameTestServer` run succeeded in 30 seconds after request stop/start hardening. JUnit reports contain **21 passing tests**: snapshot codec 6, request buffer 5, subscription policy 4, work queue 3 and request rate state 3, with zero failures/errors. The actual target game/loader and Observatory booted, and **all 3 required GameTests passed** in 887.1 ms. The root workstream also reran **all 13 Python/PowerShell distribution tests**, with zero failures and zero skipped. The release JAR was checked to contain Observatory code without development test classes, Minecraft/NeoForge libraries or third-party mod JARs.

**What the GameTests prove:** in controlled loaded-world fixtures, the collector copies an assigned home, current path/progress, carried food, sampled schedule and observed POI reservation data without changing the checked navigation, memories, active activity, inventory, reservations or world time. Geometry fixtures exercise open terrain, a fence, scan origin/limits and non-mutation. Selection/area fixtures exercise unavailable UUIDs, observation radius and the scan cap. Test players are server-side fixtures, not connected clients.

**Environment:** Linux with a full official Java 21 JDK. Initial incomplete-runtime and local certificate trust issues were resolved in the execution environment; no project workaround or platform weakening was committed.

**Documentation check:** the final inline frontmatter/relative-link/heading-anchor check passed for 17 Markdown files and 75 local links/anchors, with zero errors.

**Remaining gates:** visual client and GUI behavior, the integrated-player workflow, a real client/server network handshake, native Windows process detection/installation, CurseForge and the owner's full Create/Aeronautics pack. A virtual-display launch attempt was blocked by the host's Unix-domain socket restriction before a graphical client session could run. No visual result or hosted CI success is claimed.

**Next:** create the checked distribution bundle from the final build, inspect hosted CI after source publication and run the first visual playtest in a cloned profile.

## 2026-11-27 — Distribution logic and implementation documentation

**Scope:** bundle validation, transactional installation and documentation reconciliation with the actual source. Public repository visibility was selected by the owner; open-source licensing remains undecided.

**Distribution validation:** `python3 -m unittest discover -s src/test/python -v` with `OBSERVATORY_PWSH` set to an official PowerShell 7.7.0 Linux x64 executable. Environment: Linux, Python 3.12.14. Result reported by the distribution workstream: **13 tests passed, zero skipped**. Seven installer tests mock Win32 process discovery; one injects a file-move failure to verify rollback. PowerShell's language parser also accepted the three PowerShell source files, and YAML parsing accepted both workflow files.

**Documentation review:** checked build configuration, dependency declarations, command/key bindings, server settings, collector/scan limitations, packaging and installer/updater sources. Updated usage to match those files rather than describe the entire roadmap as available. An inline Python check passed for 17 Markdown files and 73 local links/anchors with zero errors.

**Limitations:** no Windows OS or real process-discovery execution, CurseForge installation, hosted workflow, integrated client, dedicated-server inspection or full-pack qualification is established by these checks. Target build/Java-test outcomes remain pending separate evidence.

**Next:** finish target compilation and runtime smoke tests; retain the collision-only scan and hourly schedule limitations in the resulting UI and release notes.

## 2026-11-27 — Documentation foundation

**Scope:** establish canonical ownership, a resume point, numbered architectural decisions and honest validation levels while runtime implementation proceeds separately.

**Review performed:** read the existing product/architecture/compatibility documents and inspected the owner's existing projects' README, agent guidance, document index/specification, ADR and testing practices as read-only inspiration. Adapted their reusable documentation practices without importing private business logic or domain-specific deployment requirements.

**Checks:** `python -` with an inline relative-link, Markdown-heading-anchor and frontmatter check scanned 17 Markdown files and 65 local links/anchors. Its first pass found the root README missing required frontmatter; that was corrected. The final rerun exited 0 with zero errors. No application or game tests run as part of this documentation-only review.

**Limitations:** no claim of a compiled mod, runtime smoke test, full-pack qualification or moving-structure support follows from this entry. Runtime checks will have their own exact commands and outcomes.

**Next:** update NEXT from the implementation's actual build/test results.
