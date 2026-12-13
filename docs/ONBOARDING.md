---
title: Cold-start development and playthrough testing
status: living
updated: 2026-12-13
---

# Cold-start development and playthrough testing

Read [NEXT](NEXT.md) first. It identifies the current implementation, what actually passed and what needs doing next. The [architecture](ARCHITECTURE.md) explains the boundaries; [AGENTS](../AGENTS.md) gives working agreements.

## Development prerequisites

Use a 64-bit JDK 21 and the project's included Gradle wrapper. Get the source from the [public repository](https://github.com/dominic-pasquarelli/observatory) using Git or **Code → Download ZIP**. Match Minecraft 1.21.1 and NeoForge 21.1.265; do not upgrade the pack to make a development environment easier. The [official target-version guide](https://docs.neoforged.net/docs/1.21.1/gettingstarted/) describes NeoForge's development toolchain.

```sh
./gradlew --no-daemon check build --console=plain
./gradlew --no-daemon runGameTestServer --console=plain
./gradlew runClient
./gradlew runServer
```

On Windows, use `.\gradlew.bat` instead. These are the configured development tasks; [NEXT](NEXT.md) records which have actually passed. `runServer` requires accepting Minecraft's EULA in its generated run directory before startup. Never turn a normal internet-facing server into an offline-mode test server to work around development authentication; use an isolated development instance.

Find the current `observatory-1.21.1-neoforge-*.jar` under `build/libs`. Install the same build on the inspecting client and server. Alpha.9 through alpha.36 use protocol 8, alpha.37 uses protocol 9, alpha.38 through alpha.42 use protocol 10, and alpha.43 and alpha.44 use protocol 11. [Bundle packaging and installation](TESTING_AND_UPDATES.md#builds-and-installable-bundles)

## Playthrough testing

1. Clone the CurseForge profile, retaining its game and loader versions.
2. Back up the world independently and use a copied world in the testing instance.
3. Record the actual pack manifest, manually installed mods and configuration overrides.
4. Close Minecraft. Extract the Windows install bundle, run **Install-Observatory.cmd**, and confirm the cloned profile path. [Install from a downloaded bundle](TESTING_AND_UPDATES.md#install-from-a-downloaded-bundle)
5. Run the short integrated and dedicated-server checks before attempting the full pack pass.

The [update workflow](TESTING_AND_UPDATES.md) owns installation details and rollback requirements. The entire pack need not become public, and users should not need a Java development environment merely to install a compiled build.

## Inspector controls and server settings

Use **Open Observatory** or enter `/observatory` to open the inspector in any game mode. Press **Open Observatory** again or Esc to close it. While a text box such as the Nearby search has focus, the key types instead. The panel stays open while singleplayer continues running. The tabs sit in a column on the left in three groups: **Mobs** (Nearby, Inspector, Routes), **Checks** (World, Enclosure, Bees, Village) and **Display** (Overlays, Palette). **Navigation** and **Export JSON** are at the bottom of the column. In a small window the column shows icons only. Keys 1–9 open the tabs from top to bottom when no text box has focus, and Ctrl+Tab or Ctrl+Shift+Tab cycle through them; hover a tab to see its name and key. A disabled button's tooltip says why it is unavailable.

**Nearby** opens with the search box focused. Rows stay in place as mobs move: newly reported mobs join at the end and mobs no longer reported drop out. Use **Row order** to switch to **Nearest first**, which re-sorts on every update, or **By name**. Each row shows the mob's distance from you. Double-click a mob to inspect it, or use **Pick in world** to close the panel and enable inspect mode. Loaded monster spawners within the overlay radius are listed with the mobs when the server supplies data. Choose **Spawners** in the category filter to list only them; **All** lists mobs and spawners. Inspecting a spawner row opens **World** and checks that spawner. [Placed monster spawners](FARM_DIAGNOSTICS.md#placed-monster-spawners) Click a mob row's **Pin** chip, or press P on the highlighted row, to pin or unpin that mob without inspecting it. Pins last for the session and are kept separately for each dimension. **Inspector → Deselect** clears the selection.

In the world, use **Toggle mob inspection**, then left-click a mob to select it, a fence, wall, or closed gate to open **Enclosure**, a beehive or bee nest to open [Bees](BEES.md), or a bell to open [Village](VILLAGE_CHECK.md). Press the same shortcut again to restore the usual left-click action. [Enclosure controls](MOB_TERRAIN.md#inspect-a-pen)

**Overlays** groups its switches by what they draw, with each line's color beside its switch. The selected mob's markers are drawn with thicker lines and show faintly through blocks; other mobs' markers stay hidden behind blocks. **Labels** names markers in the world, such as the selected mob, its move target, a villager's home, or a bed a planned route doesn't reach. **HUD legend** lists the colors of whatever is drawn, in the top-left corner under the aimed-tile readout. Both are on by default and are saved with the other display choices.

With a mob selected, **Inspector → Wander odds** shows where its random strolls are likely to go. **Overlays → Wander heat** switches the heat tiles between next pick, area pull and path cost. [Wander odds](WANDER_ODDS.md)

| Client mods | Open Observatory | Toggle mob inspection |
| --- | --- | --- |
| Default | **O** | **I** |
| Iris | **Alt+O** | **I** |
| Create: Fuel & Water Information, with or without Iris | **Alt+O** | **Alt+I** |

Existing profiles keep saved shortcuts. Reset or change them under **Options → Controls → Key Binds → Observatory**.

**Pick block color into Palette** is unbound by default. Bind it to take the aimed block's color into the [Palette tab](PALETTE.md) without opening the panel first.

See [Mob terrain and enclosures](MOB_TERRAIN.md) for movement and attack targets, Warden anger, and gate comparisons. See [Villager tools](VILLAGER_TOOLS.md) for village behavior and [Farm diagnostics](FARM_DIAGNOSTICS.md) for horse breeding and allay duplication.

The server's `[inspection]` configuration currently declares:

| Setting | Default | Meaning |
| --- | --- | --- |
| `allowNonOperators` | `false` | Grants inspection to connected players when enabled. With the default, inspection requires operator level 2 or the integrated-server owner. |
| `allowSlimeChunksForNonOperators` | `false` | Shares seed-derived slime chunk classifications with players who already have inspection access through `allowNonOperators`. Operators and the integrated-server owner can use the layer by default. |
| `maxRadius` | `48` | Server cap on the requested observation radius; configurable 8–64 |
| `maxVillagers` | `32` | Maximum observed mobs per snapshot, configurable 1–48. The key keeps its alpha.1 name so existing settings carry forward. |
| `refreshTicks` | `20` | Minimum snapshot interval; configurable 10–200 ticks |
| `inspectionBudgetMicros` | `2000` | Target server-thread time per tick for scans and snapshots, shared fairly between viewers and Java scan jobs; configurable 500–10,000 microseconds |

The client may request a larger radius than the server allows. **Radius** then shows both values, such as **64 → 48**, and its tooltip names the server limit. The same permission check applies in Survival, Creative, Adventure and Spectator. A missing or mismatched channel or denied server permission switches the panel to **Client view**. [Session capabilities](COMPATIBILITY.md#session-capabilities)

Observations become stale after 15 seconds without a usable update. Turning off the overlays clears the live display. See [NEXT](NEXT.md) for the visual smoke test status.

Overlay toggles, route display mode, opacity and observation radius save automatically on panel close to the client profile's `config/observatory-client.properties`. A new profile starts with the defaults. Selections, scans, route recordings and inspect mode are session state.

For a selected villager, **Inspector → Trades** jumps to its level, experience and existing offers. The list shows base costs, output, enchantments when present and remaining stock. See [trade details](VILLAGER_TOOLS.md#trades) for how the prices relate to the merchant screen.

## Route recording controls

Select a mob, open **Routes** and press **Record**. **Stop** keeps the current recording available for review. **Replace** starts a new recording of the current selection and **Clear** discards the existing recording. Both ask for a second press within four seconds before discarding a capture, and their tooltips name the mob and capture involved. Cycle the display through **Trail**, **Heatmap**, and **Off**. The trail draws the recorded line and sample marker. The heatmap counts observed positions in each block up to the current timeline position, with separate cells at each height. Stronger colors show more samples. Gaps contribute no cells, and sample counts can differ from elapsed time.

Drag the timeline, or press Left and Right anywhere on the tab, to step through observed positions and activities. Home and End jump to the first and latest sample. The right end follows the latest sample. Lines break when the mob goes out of observation, the sample interval exceeds the continuity limit or the mob jumps a long distance. A recording covers one mob for up to 6,000 ticks, about five minutes at the normal tick rate, and stays in memory for the client session. The **Inspector** schedule slider previews a villager's planned activities independently of the **Routes** timeline.

## World overlay controls

Open **World**, click the current layer name to open the layer picker, then select a layer and use **Scan area**. Most layers sample a horizontal square of up to 24 blocks in each direction around your starting position, subject to the inspection radius settings. Set the **Y** offset with the slider or the **−** and **+** buttons. **Y 0** samples your feet level. Use **Y −1** to inspect one block lower or **Y +1** for the block above, up to 64 blocks in either direction within the dimension's build height. **Refresh** resamples after moving, changing lighting or editing terrain. **Clear** removes the world layer.

| Layer | How to read it |
| --- | --- |
| **Hostile spawn** | Identifies candidates for a standard ground hostile mob at the sampled feet position, alongside terrain, light, disabled or unsupported rules, and unknown states. The check uses the vanilla zombie placement as a baseline. Natural spawns also depend on factors such as species, biome, player distance, caps and any modded spawn rules. |
| **Block light** | Shows the block-emitted light level from 0 to 15. Use it to locate gaps in torch or lantern coverage. The hostile spawn layer accounts for other applicable conditions. |
| **Skylight** | Shows stored sky light from 0 to 15 before time and weather darkening. Compare light under a roof with light in an exposed area. Loaded cells in dimensions without skylight report zero. |
| **Chunk status** | Shows the server's available chunks and their loaded, block-ticking or entity-ticking status. The selected Y determines where the overlay is drawn. Chunk activity applies to the whole chunk column. |
| **Slime chunks** | Classifies loaded Overworld chunks by the vanilla seed rule. The underground slime chunk route applies to spawn positions below Y 40. Actual spawning also depends on clearance, spawn checks, gamerules and mods. Swamp surface spawning follows a separate rule. The server shares classifications under the permission setting above. |
| **Iron golem spawn** | Select a villager to outline the vanilla attempt area. Set the feet-height slice up to six blocks above or below the villager's position at scan start. See [terrain and eligibility](VILLAGER_TOOLS.md#bells-villages-and-iron-golems). |
| **Guardian spawn** | Checks guardian spawn conditions within a monument, including water, clearance, and the reduced sky-exposed chance. See [natural spawn layers](FARM_DIAGNOSTICS.md#natural-spawn-layers). |
| **Pillager outpost** | Checks natural outpost spawn conditions for pillagers. See [natural spawn layers](FARM_DIAGNOSTICS.md#natural-spawn-layers). |
| **Cow spawn** | Checks pasture, light, and spawn-list conditions for cows. See [natural spawn layers](FARM_DIAGNOSTICS.md#natural-spawn-layers). |
| **Mob spawner** | Check a vanilla monster spawner at all three feet heights: the one you chose from a **Nearby** row or clicked in Inspect mode, otherwise the nearest loaded one. **Feet**, **Space**, **Count box** and **Player range** choose what is drawn. See the [spawner check](SPAWNERS.md). |
| **Structure borders** | Outlines nearby generated structures and their available pieces in 3D across **All heights**. See [structure borders](#structure-borders). |

The panel reports the sample's age, center, coverage, and height when applicable. Age starts when the server begins the scan. Scans read available terrain without loading or generating chunks.

With the panel closed, aim at any sampled cell, as far as the scan reaches, to read it at the top left of the screen, for example **Block light: Level 9 · -3, 70, 5** or **Chunk status: Block ticking · chunk -1, 2**. The readout follows the coloured overlay at the sampled height and falls back to the block you aim at when terrain hides the overlay. It uses the client's own view of loaded terrain and sends nothing to the server.


### Structure borders

Choose **Structure borders**, then **Scan area**. This layer uses the observation radius, up to 64 blocks in each horizontal direction if permitted by the server. The panel lists namespaced IDs and counts for any structures it finds. Whole structures and their component pieces use different wireframe colors. The boxes come from saved structure metadata and can include terrain padding or empty space inside the outline.

The search checks loaded chunks and follows references to loaded start chunks. Missing chunks, unavailable starts, and scan limits can leave the result partial. The scan returns up to 96 boxes, with whole structures taking priority over individual pieces. Known allay generation pieces have their own color. See [allay duplication](FARM_DIAGNOSTICS.md#allay-duplication) for the distinction between a stored piece and the current occupants.

## Returning after a break

Check the latest source and audit entry, choose the active next step, and run the smallest checks that verify that step. Do not re-derive settled decisions: read the [ADR index](decisions/README.md). If an accepted decision no longer fits, record a superseding decision rather than silently rewriting history.
