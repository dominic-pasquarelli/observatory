---
title: Client inspection and panel API
status: living
updated: 2026-12-13
---

# Client inspection and panel API

Use `dev.observatory.api.ObservatoryClient` to control the active inspection and `ObservatoryPanel` in the same package to control the panel and its selection tools. Both operate on the physical client thread and throw `IllegalStateException` if called from another thread. Actions use the same inspection, overlay, and recording state as the GUI. The [SDK setup](API.md#use-the-java-sdk) covers installation and dependencies.

`ObservatoryClient.session()` describes the active world, inspection and inspect-click modes, server tool availability, selection, pins, scans, and enclosure markers. Read `mode()` for `NONE`, `LOCAL_WORLD`, `SERVER_DATA`, or `CLIENT_VIEW`, and `serverPermissionDenied()` for the last reported inspection denial. `latest()` returns a fresh observation when one is available. The observation includes fields shown in the Inspector, including activity, carried food, assignments, movement and attack targets, Warden status, Allay status, and stored trades. Use the returned source to distinguish server results and client-tracked data.

Methods that return an action boolean report whether the action was accepted. For a scan, wait for its result in a later observation and inspect the sample's completion and coverage fields. Inspect controls follow the connected server's permissions. **Client view** supports synchronized mob observations and local routes. Drafts and settings can be updated with the panel closed. [Session capabilities](COMPATIBILITY.md#session-capabilities)

## Map the panel to Java calls

| GUI action | Java entry point |
| --- | --- |
| Open the panel or open a specific tab | `ObservatoryPanel.open()` or `open(Tab)` |
| Switch tabs, open or close the World layer picker, close the panel | `ObservatoryPanel.setTab(tab)`, `setWorldChooserOpen(open)`, and `close()` |
| Read panel choices, row highlights and current tab | `ObservatoryPanel.state()` |
| Filter Nearby by category and search | `ObservatoryPanel.setNearbyFilter(category, search)` and `nearbyMobs()` |
| Highlight a Nearby row, then inspect it | `ObservatoryPanel.highlightNearby(mob)` and `inspectHighlightedMob()` |
| List the monster spawners in Nearby and check one | `ObservatoryPanel.nearbySpawners()` and `checkSpawner(block)` |
| Arm world picking and leave the panel | `ObservatoryPanel.pickInWorld()` |
| Enable inspection or inspect-click | `ObservatoryClient.setInspectionEnabled(enabled)` and `setInspectClick(enabled)` |
| Select a known mob directly or clear the selection | `ObservatoryClient.selectMob(mob)`, passing `null` to clear |
| Add or remove a pin | `ObservatoryClient.setPinned(mob, pinned)` |
| Move the villager schedule preview slider and read the forecast | `ObservatoryPanel.setSchedulePreviewTick(tick)` and `schedulePreview()` |
| Show a villager's stored trades in the Inspector | `ObservatoryPanel.showTrades()`. Read structured offers through the selected mob's observation. |
| Choose a horse's mate and read the comparison | `ObservatoryPanel.horseMateCandidates()`, `setHorseMate(mob)`, and `horseComparison()` |
| Export the current observation | `ObservatoryPanel.exportJson()` |

`highlightNearby` changes the row highlight. `inspectHighlightedMob` commits the actual inspected entity. Pass `null` to clear a row override and return to the selection or located animal. For known UUIDs, use direct selection to skip row navigation. `nearbyMobs()` returns mobs in the order the observation reports them; the panel keeps its own row order for display. `NearbyCategory.SPAWNERS` is appended after `OTHER`, so earlier ordinals keep their meaning. It lists only [monster spawners](FARM_DIAGNOSTICS.md#placed-monster-spawners), and `ALL` lists mobs and spawners. `nearbySpawners()` returns the `SpawnerRow` records the filter leaves, nearest first, and is empty in a client view. `nearbyMobs()` still returns mobs only. `checkSpawner(block)` takes a `BlockPoint`, starts the **Mob spawner** check for that exact block at Y offset 0 and selects the World tab. It returns `false` without server data. The server decides whether the block is a spawner it can read; if not, the World result carries a note and no spawner. `state()` reports mob highlights only, so a highlighted spawner row reads as `null` there. Schedule preview ticks are clamped to 0–23,999. Until a tick is set, `state().schedulePreviewTick()` follows the observed time of day; a set tick stays for the session or until the panel's **Now** button returns the preview to the current time. The forecast samples the observed schedule and relevant assignment without advancing game time.

To open the Inspector for a known entity, call the following on the client thread. `open` starts inspection if needed. Read `latest()` on a later tick for fresh detail.

```java
import dev.observatory.api.ObservatoryClient;
import dev.observatory.api.ObservatoryPanel;

if (ObservatoryClient.selectMob(mobId)) {
    ObservatoryPanel.open(ObservatoryPanel.Tab.INSPECTOR);
}
```

`exportJson()` completes with an `ExportResult` that reports `SAVED`, `BUSY`, `NO_OBSERVATION`, or `FAILED`. A saved export includes the path inside the profile's `observatory/exports` directory. [JSON format](API.md#read-an-export-in-another-program)

## Set overlays and display preferences

Use `ObservatoryClient.display()` to read a `ClientDisplay` and `setDisplay(display)` to apply it as a single profile. For individual changes, use `setOverlay(overlay, enabled)`, `setOverlayScope(scope)`, `setOpacity(opacity)`, `setRadius(radius)`, and `setRouteDisplay(display)`. The settings persist to the client profile.

| Group | Settings |
| --- | --- |
| Overlay scope and radius | All Nearby or selected plus pinned. The radius settings are 16, 32, 48, and 64 blocks. The server can apply a smaller radius. |
| Mob annotations | Movement targets, attack targets, live paths, assignments, points of interest, and bell range. |
| Terrain display | Terrain coloring and scan extent. |
| Route display | Trail, visit heatmap, or off. |
| Opacity | Finite values from 0.1 to 1.0. |

Pins are session-local, kept separately for each dimension, and capped at 16 per dimension. `session().pinnedMobs()` lists the current dimension's pins, and returning to a dimension restores its pins. Older pins make room for new ones when the limit is reached. Invalid radius and opacity values throw `IllegalArgumentException`.

## Request scans and control the enclosure view

| GUI action | Java entry point |
| --- | --- |
| Estimate terrain reachability or compare open gates | `ObservatoryClient.scanTerrain(openGates)` |
| Choose a World layer and Y offset before scanning | `ObservatoryPanel.setWorldDraft(layer, offset)`, then `scanWorldDraft()` |
| Scan or refresh a known World layer directly, then clear it | `ObservatoryClient.scanWorld(layer, offset)` and `clearWorldScan()`. A spawner chosen with `checkSpawner` stays chosen while `SPAWNER` is refreshed; clearing, or scanning another layer, returns to the nearest spawner. |
| Scan a known fence, wall or gate directly | `ObservatoryClient.scanEnclosure(anchor, face)` with a `BlockPoint` and `ScanRequest.Face`, or `Face.AUTO` for automatic side selection |
| Rescan or clear the enclosure | `ObservatoryClient.rescanEnclosure()` and `clearEnclosure()` |
| Switch the active overlay between World and Enclosure | `ObservatoryClient.setEnclosureFocus(focused)`. Switching the respective panel tabs also changes focus. |
| Highlight an enclosure animal and inspect or locate it | `ObservatoryPanel.highlightEnclosureAnimal(mob)`, then `inspectHighlightedAnimal()` or `locateHighlightedAnimal()` |
| Locate a known enclosure animal or clear its marker | `ObservatoryClient.locateEnclosureAnimal(mob)` and `clearLocatedEnclosureAnimal()` |
| Rank possible breeding pairs and outline the recommended horses | `ObservatoryPanel.setPairingGoal(goal)`, `recommendedPairs()`, and `setRecommendedPairHighlighted(highlighted)` |
| Highlight a known pair directly or clear its outlines | `ObservatoryClient.highlightPair(first, second)` and `clearHighlightedPair()` |

Terrain scans require a fresh nearby ground mob. Golem sampling requires a fresh nearby villager selection. The chosen layer controls the Y offset range, and structure borders and the spawner check use all heights. Enclosure animal and pair controls use a fresh closed enclosure observation. `locateHighlightedAnimal()` closes the panel and exits inspect-click mode when it sets a marker. Repeating the action for that animal clears its marker. [World layer details](ONBOARDING.md#world-overlay-controls) · [Enclosure details](MOB_TERRAIN.md)

The [Bees tab](BEES.md) has no Java calls of its own yet. `ObservatoryPanel.open(Tab.BEES)` opens it, and `pickInWorld()` followed by a click on a hive in Inspect mode starts a check.

The [Village tab](VILLAGE_CHECK.md) has no Java calls of its own yet either. `ObservatoryPanel.open(Tab.VILLAGE)` opens it, and `pickInWorld()` followed by a click on a bell in Inspect mode starts a check. `Tab.VILLAGE` is appended after `Tab.BEES`, so earlier tab ordinals keep their meaning.

[Wander odds](WANDER_ODDS.md) have no Java calls of their own yet. They are started from the panel: **Wander odds** in the Inspector, or **Wander** in the Village and Enclosure tabs. `ObservatoryClient.selectMob(id)` followed by `ObservatoryPanel.open(Tab.INSPECTOR)` leaves the player one click away.

The [spawner check](SPAWNERS.md) arrives in the World result of the chosen spawner. `ObservatoryPanel.checkSpawner(block)` chooses one, `ObservatoryClient.scanWorld(WorldLayer.SPAWNER, 0)` checks the nearest loaded spawner or refreshes the chosen one, and `clearWorldScan()` forgets it. The offset is ignored for this layer, because all three feet heights are checked.

These calls drive scans associated with the client view. For independent background jobs with UUID handles and cancellation, use [server scan jobs](API.md#start-and-manage-scan-jobs).

## Control route capture and playback

Use `ObservatoryClient.recordRoute()` to record the current selection or replace a stopped recording. Use `stopRoute()` to keep the recording and `clearRoute()` to discard it. Unlike the panel's **Replace** and **Clear** buttons, these calls do not ask for confirmation.
 `route()` exposes the recording and visit data. `setRoutePlayback(index)` selects a sample. Pass `-1` to follow the latest observation, matching the right end of the timeline. Set the trail or heatmap display with `setRouteDisplay(display)`.

The capture belongs to its observed dimension and mob. Samples contain activity, position, and whether each sample connects to the previous one. `heatmap()` describes visit counts through the selected playback index. Recording and playback use observed movement. [Route behavior](ONBOARDING.md#route-recording-controls)

## Find blocks by color

`ObservatoryPalette` drives the panel's [Palette tab](PALETTE.md) and reads its block color catalog. It runs on the client thread, needs no server and changes nothing in the world. Colors are packed `0xRRGGBB` integers. The color math, matching and palette types in `dev.observatory.palette` have no Minecraft dependency and are in the SDK jar, so a desktop tool can use them on colors it already has.

The catalog is built only when asked for. Call `buildCatalog()`, then wait until `catalog().phase()` is `READY` on a later tick. Until then, the lookups below return nothing. A resource reload discards the catalog, and it rebuilds when next wanted.

| GUI action | Java entry point |
| --- | --- |
| Read a block's face colors, variation, pattern and notes | `ObservatoryPalette.colorOf(blockId)` returns a `BlockSwatch`; `face(face).pattern()` is its `TexturePattern` |
| Search block names and IDs | `search(text, limit)` |
| List the blocks closest to a color | `similar(rgb, filter, limit)`. Each `SwatchIndex.Match` has the block, the color compared and its ΔE. |
| Match a gradient | `gradient(stops, steps, filter, eachOnce)`. `Result.eachOnce()` is false when it had to repeat blocks. |
| Read the colors of a harmony | `Harmony.TRIADIC.colors(rgb)`, with the base color first |
| Suggest a texture mix | `variation(source, blocks, rules, filter)`, where `Variation.Rules` holds the spread, material and look (`Rules.DEFAULT` is Medium, Same material, Similar look). `Result.members()` lists the base first; `complete()` is false when fewer blocks fit. `Variation.fits(base, candidate, rules, face)` tells whether a block may join regardless of color. |
| Lay out a preview wall | `WallPattern.layout(weights, width, height, style, seed)` returns each cell's entry, row by row. A sixth `fade` argument from 0 to 1 sets how far shades mix in `Style.FADE`; order the entries with `Variation.fadeOrder(colors)` first. |
| Read the aimed block's color, biome tint included | `aimedBlock()` |
| Set the mode, filters, search text, source, stops, steps and harmony | `setMode`, `setFilter`, `setQuery`, `chooseSource(blockId)` or `setSourceColor(rgb)`, `setStops`, `setSteps`, `setEachOnce` and `setHarmony` |
| Show tiles or a list, and preview a wall | `setView(View.TILES)` or `setView(View.LIST)`, `setPreview(true)`, `setWallStyle(mode, style)` and `shuffleWall()` |
| Change the Variation mix | `setMixBlocks(count)` (2 to `Variation.MAX_BLOCKS`), `setSpread(spread)`, `setMixMaterial(material)`, `setMixLook(look)`. `setMixShare(position, percent)` and `changeMixWeight(position, points)` set or shift a share in whole percent. `lockMixBlock(position, locked)`, `rerollMix()`, `swapMixBlock(position)`, `chooseMixBlock(position, blockId)` and `removeMixBlock(position)` refine it. Read it with `mix()` and `state().mixRules()`: `Mix.weights()` are percents that add up to 100, and `Mix.locked()` names the locked blocks. |
| Refine the gradient shown | `gradientShown()` reads it with the player's choices applied; `swapGradientStep(step)`, `chooseGradientStep(step, blockId)` and `releaseGradientStep(step)` change one step. `Gradients.match` with a map of pinned steps and `Gradients.alternatives` are the pure versions. |
| Plan a room | `roomPlan(required, size, scheme, blocksPerSurface, filter)` returns a `RoomPlan.Result` with a `SurfacePlan` for walls, floor and ceiling: target color, blocks, percent shares and block counts for the room's size. `room()` reads the tab's plan; `requireInRoom(blockId)`, `setRoomSize(size)` and `setRoomScheme(scheme)` change it. |
| Flag high-effort blocks | `flags()` returns the saved `EffortFlags`; `setEffort(blockId, Effort.AVOID)`, `Effort.HIDE` or `null` changes one and saves; `setFlagsOn(false)` suggests every block for the session |
| Read the tab's current choices | `state()` |
| Pick a block in the world, or take the aimed block now | `pickInWorld()` and `useAimedBlock()` |
| Read and change saved palettes | `palettes()`, `addToPalette(blockId)`, `removeFromPalette(index)`, `movePaletteEntry(index, offset)`, `newPalette()`, `renamePalette(name)`, `deletePalette()` and `selectPalette(index)` |
| Copy the active palette | `copyPalette(CopyFormat.HEX)` or `copyPalette(CopyFormat.IDS)` |

`Mode.VARIATION` sits between `GRADIENT` and `HARMONY`, and `Mode.ROOM` is last. Alpha.50 changed `Mix.weights()` from 1–9 parts to percents, so `changeMixWeight` now moves percentage points, and added `Mix.locked()`; code that built a `Mix` or compared weights needs updating. `wallStyles(mode)` lists the patterns each mode's wall accepts. View, preview, wall and mix settings last for the session.

`SwatchFilter.DEFAULT` compares all faces of opaque full blocks from every mod, with no effort flags. Change it with `withFace`, `withPool`, `withTexture`, `withNamespace`, `withFlags` and `withFlagsOn`. To honor the player's flags, start from `state().filter()`, which carries them; `setFilter` keeps the saved flags whatever filter it is given. Flag changes save to `observatory/block-flags.json`. Palette changes save to `observatory/palettes.json` immediately and return false when nothing changed, such as adding a block that is already there. Changes made through the API appear in the open panel.

```java
import dev.observatory.api.ObservatoryPalette;
import dev.observatory.palette.SwatchFilter;

if (ObservatoryPalette.catalog().phase() == ObservatoryPalette.Phase.READY) {
    var even = SwatchFilter.DEFAULT.withTexture(SwatchFilter.Texture.EVEN);
    for (var match : ObservatoryPalette.similar(0xA2834F, even, 5)) {
        System.out.println(match.swatch().block() + " ΔE " + match.deltaE());
    }
}
```
