---
title: Client inspection and panel API
status: living
updated: 2026-12-02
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
| Arm world picking and leave the panel | `ObservatoryPanel.pickInWorld()` |
| Enable inspection or inspect-click | `ObservatoryClient.setInspectionEnabled(enabled)` and `setInspectClick(enabled)` |
| Select a known mob directly or clear the selection | `ObservatoryClient.selectMob(mob)`, passing `null` to clear |
| Add or remove a pin | `ObservatoryClient.setPinned(mob, pinned)` |
| Move the villager schedule preview slider and read the forecast | `ObservatoryPanel.setSchedulePreviewTick(tick)` and `schedulePreview()` |
| Show a villager's stored trades in the Inspector | `ObservatoryPanel.showTrades()`. Read structured offers through the selected mob's observation. |
| Choose a horse's mate and read the comparison | `ObservatoryPanel.horseMateCandidates()`, `setHorseMate(mob)`, and `horseComparison()` |
| Export the current observation | `ObservatoryPanel.exportJson()` |

`highlightNearby` changes the row highlight. `inspectHighlightedMob` commits the actual inspected entity. Pass `null` to clear a row override and return to the selection or located animal. For known UUIDs, use direct selection to skip row navigation. `nearbyMobs()` returns mobs in the order the observation reports them; the panel keeps its own row order for display. Schedule preview ticks are clamped to 0–23,999. Until a tick is set, `state().schedulePreviewTick()` follows the observed time of day; a set tick stays for the session or until the panel's **Now** button returns the preview to the current time. The forecast samples the observed schedule and relevant assignment without advancing game time.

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
| Scan or refresh a known World layer directly, then clear it | `ObservatoryClient.scanWorld(layer, offset)` and `clearWorldScan()` |
| Scan a known fence, wall or gate directly | `ObservatoryClient.scanEnclosure(anchor, face)` with a `BlockPoint` and `ScanRequest.Face`, or `Face.AUTO` for automatic side selection |
| Rescan or clear the enclosure | `ObservatoryClient.rescanEnclosure()` and `clearEnclosure()` |
| Switch the active overlay between World and Enclosure | `ObservatoryClient.setEnclosureFocus(focused)`. Switching the respective panel tabs also changes focus. |
| Highlight an enclosure animal and inspect or locate it | `ObservatoryPanel.highlightEnclosureAnimal(mob)`, then `inspectHighlightedAnimal()` or `locateHighlightedAnimal()` |
| Locate a known enclosure animal or clear its marker | `ObservatoryClient.locateEnclosureAnimal(mob)` and `clearLocatedEnclosureAnimal()` |
| Rank possible breeding pairs and outline the recommended horses | `ObservatoryPanel.setPairingGoal(goal)`, `recommendedPairs()`, and `setRecommendedPairHighlighted(highlighted)` |
| Highlight a known pair directly or clear its outlines | `ObservatoryClient.highlightPair(first, second)` and `clearHighlightedPair()` |

Terrain scans require a fresh nearby ground mob. Golem sampling requires a fresh nearby villager selection. The chosen layer controls the Y offset range, and structure borders use all heights. Enclosure animal and pair controls use a fresh closed enclosure observation. `locateHighlightedAnimal()` closes the panel and exits inspect-click mode when it sets a marker. Repeating the action for that animal clears its marker. [World layer details](ONBOARDING.md#world-overlay-controls) · [Enclosure details](MOB_TERRAIN.md)

These calls drive scans associated with the client view. For independent background jobs with UUID handles and cancellation, use [server scan jobs](API.md#start-and-manage-scan-jobs).

## Control route capture and playback

Use `ObservatoryClient.recordRoute()` to record the current selection or replace a stopped recording. Use `stopRoute()` to keep the recording and `clearRoute()` to discard it. Unlike the panel's **Replace** and **Clear** buttons, these calls do not ask for confirmation.
 `route()` exposes the recording and visit data. `setRoutePlayback(index)` selects a sample. Pass `-1` to follow the latest observation, matching the right end of the timeline. Set the trail or heatmap display with `setRouteDisplay(display)`.

The capture belongs to its observed dimension and mob. Samples contain activity, position, and whether each sample connects to the previous one. `heatmap()` describes visit counts through the selected playback index. Recording and playback use observed movement. [Route behavior](ONBOARDING.md#route-recording-controls)
