---
title: UX and performance improvement backlog
status: living
updated: 2026-12-03
---

# UX and performance improvement backlog

This document owns the findings of the 2026-12-02 UX and performance review of `0.1.0-alpha.33` (commit `4fa0004`), and their resolution status. [NEXT](NEXT.md) owns current work and evidence; the [audit log](audit-log.md) records the checks that actually ran.

The review read the source; it did not profile or play the game. Millisecond and byte figures are estimates reasoned from the code unless marked as measured. Line numbers refer to `4fa0004` and drift as fixes land.

| Label | Meaning |
| --- | --- |
| Effort S / M / L | About an hour / a day or so / several days |
| Checked | The code path was re-read independently after the first review pass |
| Code path read | One reviewer traced the path; not independently re-checked |
| Likely | Supported by the code; impact depends on runtime conditions |
| **Status: open** | Not yet addressed. Items record their fix commit and the release that ships it once resolved |

All items are open unless marked otherwise.

## 1. Browser map frontend (`src/main/resources/observatory-map/`)

### B1. The 3D scene re-renders while nothing visible changes

**Status:** Resolved in alpha.37 (`9b83dba`). In a mocked Chromium session, WebGL draw calls per second fell from 38 to 0 when idle in 3D, 431 to 0 with a parked craft, and 96 to 0 with Mob paths on. A followed craft now draws more per frame under the navigation work's 44-page terrain budget.

**Confidence:** Checked.

**Where:**

- `app.js:1977`: every telemetry sample (4 per second) calls `invalidateMap()`.
- `app.js:2074`: any moving craft in the dimension invalidates the map, even off screen.
- `app.js:1113`: the diagnostics poll invalidates on every cycle (every 1.5 s), even when nothing changed.
- `app.js:2899-2950`: one `sceneDirty` flag forces a full `relief.render`. That means culling, sorting and every draw call.

**Impact:**

- With any airship present, even a parked one, 3D and Explore redraw all terrain 4 times a second.
- One craft flying anywhere keeps the tab at about 60 fps.
- With Mob paths on, there is an extra full render every 1.5 s.

**Fix:**

- Skip invalidation when the pose is unchanged.
- Animate only crafts that are followed or on screen.
- Split "terrain or camera dirty" from "overlay dirty", so markers and diagnostics repaint only the 2D canvas.

**Effort:** S for the first two, M for the split.

### B2. Trackpad pinch zooms the page, not the map, and touch has no gestures

**Status:** Resolved in alpha.37 (`d5061ae`). Covers ctrl+wheel pinch, Safari gestures, two-finger pinch and pan, and a twist to rotate. A tilt gesture and double-tap were not added; physical touchscreens and trackpads are untested.

**Confidence:** Checked.

**Where:**

- `app.js:3212`: the wheel handler returns on `ctrlKey` without `preventDefault`. Chrome and Firefox report trackpad pinch as ctrl+wheel.
- `app.js:3143-3150`: only one pointer is tracked, so there is no pinch, two-finger orbit or double-tap.

**Fix:**

- Treat ctrl+wheel as map zoom.
- Handle Safari `gesturechange`.
- Track active pointers in a Map.

**Effort:** S for pinch, M for touch.

### B3. Keyboard shortcuts only work while the canvas has focus

**Status:** Resolved in alpha.37 (`c92da99`).

**Confidence:** Checked.

**Where:** `app.js:3219`.

After clicking any toolbar button, F, Q, E and the arrow keys do nothing. Esc closes Settings but not Layers.

**Fix:** use a document-level handler that ignores input, select and textarea elements.

**Effort:** S.

### B4. A lost WebGL context disables 3D until the page is reloaded

**Status:** Resolved in alpha.37 (`59314f8`).

**Confidence:** Checked.

**Where:** `app.js:3201`, `2096`.

There is no `preventDefault` and no `webglcontextrestored` handler, and `reliefUnavailable` is never reset. GPU resets, driver updates and tab discards all trigger it.

**Fix:** call `preventDefault`, then on restore reset the flag and recreate the renderer.

**Effort:** S.

### B5. Stale positions look live

**Status:** Resolved in alpha.37 (`1065f53`). A first sample's age uses the server's `Date` header.

**Confidence:** Code path read.

**Where:** `drawMarker` at `app.js:2814`, and the entity list.

Markers draw the same when the world is paused or the sample is late. In singleplayer, switching to the browser pauses the game, so this is the normal case. Only the status pill changes, while diagnostics already fade.

Staleness compares the browser clock with server time (`app.js:721`, `991`). Clock skew over an SSH tunnel can make the map show permanently "delayed", or never.

**Fix:**

- Dim markers and rows using the existing `faded` rule.
- Show "last seen Ns ago" on the selection.
- Measure age as local time since `sampledAt` last advanced.

**Effort:** S.

### B6. Mid-width windows (about 561-765 px) hide Fit behind the status pill

**Status:** Resolved in alpha.37 (`c27da27`). With the Navigation toggle added, Navigation and Settings show as icons only from 781 to 900 px. Checked from 360 to 1,440 px with fine and touch pointers.

**Confidence:** Measured by the reviewer in headless Chrome.

**Where:** `app.css:443-459`.

At 683 px (half of a 1366 px laptop screen) with "Reconnecting" showing, Fit and half of the 3D button are covered.

**Fix:** raise the stacked-layout breakpoint to about 780 px, or collapse the pill to its dot in that range.

**Effort:** S.

### B7. The Nether permanently shows "Waiting for terrain" over the player

**Status:** Resolved by heuristic in alpha.37 (`5709e32`). The server doesn't report which dimensions have a ceiling, so the Nether is named by ID and other dimensions use a 20-second terrain timeout.

**Confidence:** Code path read.

**Where:** `MapTerrain.java:167`, `app.js:2478-2481`.

Ceiling dimensions never get terrain, so the message never clears. Fit also centres on the markers, so the message box covers the player.

**Fix:** show "No surface map for this dimension" in the footer instead.

**Effort:** S.

### B8. Nothing shows that detail is still loading

**Status:** Resolved in alpha.37 (`ad91818`).

**Confidence:** Code path read.

`detailFeed.loading`, `atlasPages.loading` and the relief "deferred" state exist, but none of them reach the UI.

**Fix:** a small "Loading detail…" count in the footer, with `aria-busy`.

**Effort:** S.

### B9. Reloading loses the view

**Status:** Resolved in alpha.37 (`5965274`, `d3873c4`). The view is kept in the address fragment, because the server answers `/` with a query string with 404.

**Confidence:** Code path read.

**Where:** `app.js:112-122`, `2488-2502`.

Only presets and the view mode persist. Dimension, camera and layer toggles reset, and Fit jumps to the whole explored world.

**Fix:**

- Persist layer toggles.
- Mirror dimension, x, z, zoom and mode into `location.search`.
- Keep a camera per dimension.

**Effort:** S-M.

### B10. Material table churn throws away every mesh and leaves holes while they rebuild

**Status:** Resolved in alpha.37 by the navigation work's camera terrain reuse (`61e39bd`): a cumulative material table keeps a stable layer per image, and unchanged pages keep their identity.

**Confidence:** Code path read; the flicker was not observed live.

**Cause:**

- The materials query is built from the nearest 8 page origins (`app.js:1735`), so it changes on every page-width pan.
- The server assigns texture indices per query (`MapMaterials.java:119-133`), so each response reshuffles the layer IDs.
- `relief.js:1018`, `1301`, `1345` and `1453`, and `overhead.js:254` and `326`, are keyed on table identity, so every mesh and raster is rebuilt.
- A stale in-flight materials request is applied anyway, and a second fetch follows (`app.js:1327`, `1852`).

**Fix:**

- Use client-side layer slots keyed by texture content, in one cumulative table.
- Discard responses whose query no longer matches.
- Draw the previous mesh while a rebuild is deferred.

**Effort:** M.

### B11. Request contention: up to about 11 requests in flight against 2 server workers

**Status:** Resolved in alpha.37 (`fb515f2`). The server's separate request lanes are M1.

**Confidence:** Likely.

**Fix:** use `fetch(..., {priority})`: high for markers and telemetry, low for detail, atlas and materials.

**Effort:** S. Pair this with S1.

### B12. Geometry building runs on the main thread

**Status:** Mostly resolved in alpha.38 (`8ae8d32`). One or two module workers build relief, surface and overview meshes, so relief builders fell from 44–46% of busy main-thread time to 0% in measured zooms. JSON parsing and profile decoding stay on the page. They cause one to three long tasks of 52–138 ms in close pans and reversals.

**Confidence:** Code path read; not profiled.

**Where:** `relief.js:160-194`, `847`, `1366-1449`.

Vertices are built with `Array.push` and per-face allocations, then copied in full. Quads use 6 vertices with no index buffer, and up to 8 MB of JSON and base64 is decoded on the main thread.

**Fix:**

- Use a growable Float32Array writer and a shared quad index buffer.
- Later, move decoding and meshing to a Worker.

**Effort:** M-L.

### B13. Overhead hull sprites bake synchronously

**Status:** Resolved in alpha.37 (`796f321`). Each hull keeps 8 sprites; a mocked banking craft baked 24 instead of 56 times in 6 seconds.

**Confidence:** Likely.

**Where:** `airship-top.js:146-207`, `238-242`.

There are only 3 cached sprites, and each bake samples up to 800k points. A banking craft re-bakes repeatedly, so 2D Follow hitches.

**Fix:** cache 6-8 sprites, and draw the nearest cached one while the next bakes.

**Effort:** S.

---

## 2. In-game panel and overlays (`src/main/java/dev/observatory/client/`)

### C1. The Nearby list reorders itself about once a second

**Status:** Resolved in alpha.37 (`0882e15`). Rows keep their place; a session-only sort toggle and per-row distance were added.

**Confidence:** Checked.

**Where:** `MobInspector.java:105`, `ClientObservation.java:54`, `ObservatoryScreen.java:1635-1650`.

The server sorts mobs by "selected first, then distance", and the panel shows them in that order. In a crowded village you click a row that has just moved and select the wrong mob. Rows never show distance, so the reordering looks random.

**Fix:**

- Keep the existing row order on the client: append new mobs and drop missing ones.
- Add an optional Distance/Name sort toggle.
- Show the distance on each row.

**Effort:** S-M.

### C2. Overlay lines trail up to a second behind the mob, then snap to it

**Status:** Resolved in alpha.37 (`48baf23`).

**Confidence:** Checked.

**Where:** `OverlayRenderer.java:145`, `148`, `156`, `317`.

Target, attack, assignment and path lines start at the snapshot position, which updates about once a second. The selection box at `:169-171` isn't interpolated either. The enclosure highlight at `:273` already interpolates correctly.

**Fix:** anchor at `entity.getPosition(partialTick)` when the entity is resolvable.

**Effort:** S.

### C3. The panel has no keyboard navigation

**Status:** Resolved in alpha.37 (`4ef1f40`). On Nearby the search box has focus, so digits and the open key type into it there.

**Confidence:** Code path read.

There is no `keyPressed` or `setInitialFocus` override.

- The search box isn't focused when Nearby opens.
- Pressing the Open Observatory key again doesn't close the panel.
- There are no tab shortcuts.
- Rebuilding a tab drops keyboard focus.

**Fix:**

- Focus the search box on Nearby and the slider on Routes.
- Let the open key toggle the panel.
- Add 1-6 or Ctrl+Tab for tabs.

**Effort:** S.

### C4. The aimed-block HUD readout reaches only about 4.5 blocks and covers only farm layers

**Status:** Resolved in alpha.37 (`1107397`). The readout updates once per tick and reaches up to 160 blocks.

**Confidence:** Code path read.

**Where:** `ClientGameEvents.java:125-143`.

After a 24-block scan you have to walk up to a cell to read why it's red. The light, chunk and golem layers never show exact values.

**Fix:**

- Do a client-side `camera.pick` up to the scan radius.
- Index tiles by packed (x,z).
- Label every layer.

**Effort:** S-M.

### C5. The schedule preview gets stuck at the time the panel was first opened

**Status:** Resolved in alpha.37 (`4353da4`). The SDK's `schedulePreviewTick()` now follows the clock until a tick is set.

**Confidence:** Checked.

**Where:** `ClientPanel.java:81`.

**Fix:** reset the preview to "now" on open unless the user moved it, and add a Now marker.

**Effort:** S.

### C6. Route Clear and Replace discard up to 5 minutes of recording in one click

**Status:** Resolved in alpha.37 (`eb824ae`). SDK route calls still act at once.

**Confidence:** Code path read.

**Where:** `ObservatoryScreen.java:513-531`, `547-557`.

If the selected mob is out of range, the panel says "Select a mob…" even though one is selected.

**Fix:**

- Require a second click to confirm.
- Name the mob in the Replace tooltip.
- Give the out-of-range case its own message.

**Effort:** S.

### C7. There's no way to clear the selection, and pins are lost on dimension change

**Status:** Resolved in alpha.37 (`dc2683a`). A 17th pin still evicts the oldest, as the API documents; the tooltip now warns first.

**Confidence:** Code path read.

**Where:** `ClientState:332-338`, `545-551`.

A Nether round trip wipes all 16 pins, and the 17th pin silently evicts the oldest.

**Fix:**

- Add a Clear selection button.
- Let rows pin and unpin directly.
- Keep pins per dimension.

**Effort:** S.

### C8. Colour and legend issues

**Status:** Resolved in alpha.37 (`89540c9`). The bell gold is close to the selected path's gold and needs an in-game look.

**Confidence:** Code path read.

**Where:** `OverlayRenderer:66`, `77`, `79`.

- Meeting POI, reserved POI and bell range are three near-identical purples.
- "Live paths", "Assignments" and "POI markers" have no legend.
- Unselected paths draw at full alpha.

**Fix:** change one of the purples, add legend tooltips, and dim unselected paths.

**Effort:** S.

### C9. Disabled buttons often don't say why

**Status:** Resolved in alpha.37 (`f4f340f`).

**Confidence:** Code path read.

This affects Export, Inspect, Scan terrain, Compare open gates and Record.

**Fix:** one helper that sets `active=false` together with a reason tooltip.

**Effort:** S.

### C10. The panel shows the requested radius, not the one the server applies

**Status:** Resolved in alpha.37 (`8a81e00`, `5f322ba`). Protocol 9 reports the applied radius and the button reads, for example, 64 → 48.

**Confidence:** Code path read.

**Fix:** report the effective radius in the snapshot, for example "64 (server 48)".

**Effort:** M, because it changes the protocol.

### C11. Translations: one key is missing and most strings are hardcoded

**Status:** Partly resolved in alpha.37 (`2272d43`). The missing key was added and a test guards used keys. Older hardcoded strings remain untranslated.

**Confidence:** Code path read.

`observatory_debug.inspect_enclosure_hint` is used at `ClientGameEvents:117` but is missing from `en_us.json`.

**Effort:** S to add the missing key, L for full coverage.

### C12. All overlay geometry is rebuilt every frame in immediate mode

**Status:** Open.

**Confidence:** Checked that the immediate path runs every frame; the cost is an estimate.

**Where:** `OverlayRenderer.java:95-198`.

Worst case, that is tens of thousands of vertices per frame: 4,096 terrain tiles × 4 lines, 2,401 world quads, and 48 paths × 256 nodes. The estimate is about 1-3 ms per frame in a busy village.

**Fix:**

- Bake the static layers (world tiles, terrain, enclosure, POIs, structures) into a `VertexBuffer` relative to the scan origin.
- Rebuild only when the snapshot or a toggle changes.
- Apply opacity with `setShaderColor`.
- Keep live paths immediate.

**Effort:** M-L.

### C13. Small per-frame allocations in the screen

**Status:** Resolved for the panel in alpha.37 (`a4160ff`). OverlayRenderer allocations remain with C12.

**Confidence:** Code path read; low impact.

- `MobRow.render` calls `ClientState.pinned()`, which does a `Set.copyOf`, for every row on every frame.
- The inspector header creates a new `ItemStack` every frame.
- New `Tooltip` objects are created every tick.

**Effort:** S.

---

## 3. Server scans and networking (`server/`, `network/`)

### S-A. One misbehaving modded block makes inspection fail every 4 seconds

**Status:** Resolved in alpha.37 (`ad5271c`).

**Confidence:** Checked.

**Where:** `GeometryScan.java:177-192`, `218-242`.

`getCollisionShape` has no try/catch, although every other scanner catches errors per cell. `MobInspector.snapshot` has no per-mob isolation either. Any exception reaches `SubscriptionService.java:301`, which removes the whole subscription.

The client renews its request every 80 ticks (`ClientState.java:534`), so the subscription is rebuilt, fails again, and logs a WARN stack trace each time. This is the failure most likely to show up in a large modpack.

**Fix:**

- Catch errors per placement and record UNKNOWN with a note.
- Catch errors per mob and send an "unsupported" placeholder.
- On failure, drop only the failing scanner, with a reason.
- Log once per class.

**Effort:** S.

### S-B. Finished overlays are re-sent in full on every snapshot

**Status:** Resolved in alpha.37 (`8a81e00`). Finished overlays are referenced by fingerprint instead of resent; scans in progress still resend in full.

**Confidence:** Checked.

**Where:** `SubscriptionService.java:289-298`, `SnapshotCodec.java:24-42`.

Up to 4,096 terrain tiles, 2,401 World tiles and 2,401 enclosure cells are re-encoded about once a second for the overlay's whole lifetime. A finished enclosure is sent about 120 times, roughly 120 KB/s per viewer of unchanged data.

**Fix:**

- Version each overlay and send it as absent, unchanged or full.
- While a scan is running, send only the tiles added since the last send.
- Have the client merge updates instead of replacing the whole snapshot.

**Effort:** M, with a protocol version bump. Client and server must already match, so a bump is consistent with the current policy.

### S-C. The wire format is 10-100× larger than needed

**Status:** Resolved in alpha.37 (`8a81e00`). A measured busy-village snapshot fell from 398,597 to 74,149 bytes. Paths of unselected mobs are still sent whatever the display shows.

**Confidence:** Checked.

**Where:** `SnapshotCodec.java:430-436`.

Each tile costs three int32 coordinates plus a status byte, and each path node costs three doubles (24 B). Every nearby mob's path is sent whether or not it is displayed. The worst case is about 430 KB per snapshot.

**Fix:**

- Send raster layers as origin, width and one byte per cell (2.4 KB instead of 31 KB).
- Send terrain as byte offsets.
- Send the enclosure as a bitset (301 B instead of 29 KB).
- Send paths as varint deltas.
- Add a payload size limit, which ARCHITECTURE already lists.

**Effort:** M.

### S-D. Overlays disappear without giving a reason

**Status:** Resolved in alpha.37 (`ad5271c`). Finished terrain estimates stay for 1,200 ticks with their origin labelled.

**Confidence:** Checked.

**Where:** `SubscriptionService.java:238-251`, `276-287`.

A terrain scan is discarded when its mob moves more than 4 blocks or after 600 ticks, even after it has finished. MOB_TERRAIN step 5 expects it to stay visible while you watch the animal. A terrain request for an unloaded or out-of-range mob gets no reply at all. Readable reasons already exist in `ScanFactory.JobScan.invalidReason`, but only the API job path uses them.

**Fix:**

- Use one shared validity check for both paths.
- Send a small "removed: reason" notice.
- Keep finished terrain results, labelled with their origin.

**Effort:** S-M.

### S-E. Slow feedback, and the budget is shared unevenly

**Status:** Partly resolved in alpha.37 (`9458eb1`). Time slices and proportional sharing replace the count caps. Early snapshots were declined because `refreshTicks` is the documented minimum interval, and the documented 600-tick job timeout is unchanged.

**Confidence:** Code path read; timings estimated.

- After a selection or radius change, or a finished scan, the update waits for the next due snapshot, which takes up to 20 ticks.
- Count caps (4 items per tick, 64 or 96 steps per visit) stop cheap scans long before the 2 ms deadline. A 49×49 World layer needs at least 1.3 s even on an idle server.
- The queue fairness check alternates by tick parity, so one API job gets about 50% of the budget.
- API jobs time out 600 ticks after submission, including time spent waiting in the queue.

**Fix:**

- Make a snapshot due early, with a floor of about 5 ticks.
- Use pure time slices instead of count caps.
- Share the budget fairly by queue size.

**Effort:** S-M.

### S-F. Snapshot building runs outside the 2 ms budget

**Status:** Resolved in alpha.37 (`9458eb1`). The budget is now `inspectionBudgetMicros`; it is separate from the map's budget.

**Confidence:** Code path read.

The 2 ms budget is hard-coded, while the map's budget (3 ms) is configurable, so Observatory can exceed 5 ms per tick.

**Fix:**

- Defer a due snapshot when little budget remains.
- Make the budget a config value, or share one budget with the map.

**Effort:** S.

### S-G. GeometryScan holds its working memory, and its cap produces false UNKNOWNs

**Status:** Resolved in alpha.37 (`0ffed55`).

**Confidence:** Code path read.

**Where:** `GeometryScan.java:35`, `50-53`, `283`, `302-303`, `330-339`.

After a scan finishes it keeps about 2-4 MB per viewer for 30 s. After 32,768 positions, loaded blocks are reported as missing.

**Fix:**

- Freeze an immutable result on completion and release the working maps.
- Use fastutil long-keyed maps.
- Use a mutable BlockPos.

**Effort:** S-M.

### S-H. Hot-loop overheads

**Status:** Resolved in alpha.37 (`8005c98`).

**Confidence:** Code path read; impact modest.

- The `HashMap<Long, LevelChunk>` lookup used by 4 scanners boxes a Long on every block read (`WorldAreaScan.java:287`, `297-301`). Add a last-chunk fast path.
- FarmSpawnScan rebuilds `sourceCache` on every advance.
- EnclosureScan floods an outside region to exhaustion even after it has touched the scan edge.

**Effort:** S.

---

## 4. Server map and HTTP pipeline (`map/`, `integration/Sable*`, `telemetry/`)

### M1. Heavy requests block the live marker and airship polls

**Status:** Resolved in alpha.37 (`1f09787`). Live routes use the listener's threads and builds use a separate bounded pool. Different uncached material banks still build one at a time.

**Confidence:** Checked the pool size and locks.

**Where:** `MapHttp.java:54`, `MapDetail.java:57`, `MapMaterials.java:83`.

There are 2 worker threads, and `MapDetail.view()` and `MapMaterials.json()` are `synchronized`. Disk reads, gunzip, PNG decoding and zip opening all happen inside those locks.

When a cold materials bank and the detail pages are building, the 250 ms telemetry poll queues behind them. After 2.25 s the browser drops ship poses, so ships jump.

**Fix:**

- Give the cheap cached routes (markers, parts, telemetry) their own executor.
- Build views outside the lock, with per-query in-flight futures.

**Effort:** M.

### M2. `Connection: close` and `Cache-Control: no-store` are set on every response

**Status:** Resolved in alpha.37 (`4764db4`, `d898db6`, `81a3e73`). Keyed responses are now `private, no-cache` and errors `no-store`; see ADR 0010.

**Confidence:** Checked.

**Where:** `MapHttp.java:226-227`.

Every request needs a new TCP connection, which is costly over the documented SSH tunnel; telemetry alone is 4-5 requests per second. About 270 KB of JS and CSS is served uncompressed and uncached. The telemetry routes skip gzip and ETag, and the trajectory route resends all 300 samples every second.

**Fix:**

- Allow keep-alive. This is likely safe because the JDK server parks idle connections outside the worker pool, but verify it.
- Pre-gzip static assets and give them hash ETags.
- Cache encoded telemetry per sequence number.
- Add `since=` to the trajectory route.

**Effort:** S.

### M3. Sable hull meshing is an unbudgeted tick spike

**Status:** Partly resolved in alpha.37 (`335a895`). Oversized hulls back off and hulls are captured only while a client reads them. Dense arrays and meshing on a worker remain open.

**Confidence:** Checked that it runs on every refresh, without regard to viewers.

**Where:** `MapSnapshots.java:260-273`, `SableMapGeometry.java:119-166`.

- Up to 131,072 cells are scanned, with up to 7 boxed block lookups each.
- Hulls over the limit return null only after all that work, and are rescanned every `airshipModelRefreshTicks`, forever.
- Meshing runs even when no browser has asked for models.

**Fix:**

- Back off on over-limit hulls.
- Skip capture unless models were requested in the last ~30 s.
- Later, copy the section containers on the tick and mesh on a worker.

**Effort:** S for the first two, M for the rest.

### M4. The live terrain part is resent whole when any tile changes

**Status:** Partly resolved in alpha.37 (`94deaf4`, `127b593`). Tile JSON is cached per tile and parts accept `dimension=`. Terrain deltas (`since=`) remain open.

**Confidence:** Code path read; sizes estimated.

**Where:** `MapSnapshots.java:400-418`, `508`, `MapHttp.java:391`.

A crop growing or a furnace lighting creates a new frame with a random ETag. The next poll then re-encodes and downloads about 2-4 MB, covering every dimension, not just the one being viewed.

**Fix:**

- Cache encoded JSON per tile.
- Add a `dimension=` filter.
- Later, add `since=` deltas.

**Effort:** M, or L with deltas.

### M5. Saved-detail ETags are random UUIDs, and the server cache is smaller than one tab's working set

**Status:** Resolved in alpha.37 (`469119f`). Validators hash the page content, because tiles restored from disk have no stored digest.

**Confidence:** Code path read.

**Where:** `MapDetail.java:26`, `234`, `MapDetailStore.java:48`.

When a view is evicted it is rebuilt with a new ETag, so the browser re-downloads identical pages.

**Fix:**

- Build the ETag from a hash of the query plus the per-tile SHA-256 digests the store already keeps.
- Raise `MAX_VIEWS`; the byte cap already bounds memory.

**Effort:** S.

### M6. Block-state keys are rebuilt with a stream, sort and StringJoiner on the tick thread

**Status:** Resolved in alpha.37 (`116fbdb`).

**Confidence:** Checked.

**Where:** `BlockMaterials.java:67-74`, called from `MapTerrain.java:87-90`.

This runs once per distinct state per sampled tile, not once per block, but the result never changes.

**Fix:** memoize in a `ConcurrentHashMap<BlockState,String>`, and memoize `hasPreviewModel` the same way.

**Effort:** S.

### M7. The atlas observation queue overflows at default settings

**Status:** Resolved in alpha.37 (`2c3ba70`).

**Confidence:** Code path read.

**Where:** `MapAtlas.java:44`, `98`, `106-109`, `123-125`.

512 slots drained every 2 s allows about 12.8 observations per tick, but the defaults can produce 17. Dropped detail observations never reach the atlas. `contains()` ignores pending detail observations, so the overview survey re-samples chunks that were just captured.

**Fix:**

- Wake the worker when more than 256 observations are pending.
- Count pending detail keys in `contains()`.

**Effort:** S.

### M8. MapDetailStore tick-thread lookups

**Status:** Resolved in alpha.37 (`dc5ab7d`).

**Confidence:** Code path read.

**Where:** `MapDetailStore.java:126-134`, `181-190`, `402-409`, `504-508`.

- A regex runs on every call.
- The single-entry prefix cache thrashes across dimensions, recomputing SHA-256 each time.
- A lock is shared with an HTTP scan over up to 32,768 entries.

**Fix:**

- Use a `ConcurrentHashMap` prefix cache, as `MapAtlasRegions` already does.
- Validate the dimension once per sweep.

**Effort:** S.

### M9. The index endpoints rebuild completely on every revision

**Status:** Open.

**Confidence:** Code path read.

**Where:** `MapDetail.java:42-55`, `MapAtlasRegions.java:137-171`.

While the survey runs, every newly saved tile triggers about 0.5 MB of re-encoding.

**Fix:**

- Use a 64-bit occupancy mask per 8×8 page instead of coordinate pairs.
- Cache each region's encoded preview.

**Effort:** M.

### M10. The detail survey never settles when active areas exceed the cache

**Status:** Open.

**Confidence:** Likely.

**Where:** `MapCoverage.java:95-98`, `MapDetailStore.java:306-368`.

Eviction is by write age. With about 6 or more spread-out players at a 32-chunk view distance, surveys keep recapturing each other's tiles.

**Fix:** evict the tiles farthest from active players first.

**Effort:** M.

### M11. Disk writes are amplified

**Status:** Partly resolved in alpha.37 (`144b6aa`). The legacy archive is written only when the map closes. Batching region rewrites remains open.

**Confidence:** Code path read.

**Where:** `MapAtlas.java:232-240`, `339-370`.

The legacy `atlas-v1.bin` (about 0.9 MB) is rewritten every 15 s, although the browser now reads only the region files. One changed chunk rewrites its whole region file.

**Fix:** write the legacy file only on close, and batch region rewrites.

**Effort:** S.

### M12. Resource lookups are not cached

**Status:** Resolved in alpha.37 (`86421e0`). The texture-pack archive path is compiled but not unit-tested.

**Confidence:** Code path read.

**Where:** `BlockTextureResolver.java:168-170`, `196-199`, `499-508`.

- The blockstate JSON is re-parsed for every state.
- Misses are re-searched across every mod's assets.
- The texture pack zip is reopened for every cold bank.

**Fix:** keep a per-generation parse cache that also remembers misses, and keep the zip open for the session.

**Effort:** S-M.

---

## 5. Modular seams that would make the fixes above cheaper

1. **`app.js` (3,330 lines).** Nine pollers each re-implement abort, timeout, ETag, run-ID, 401 and visibility handling.
   - A single `feed.js` with `createFeed({path, interval, priority, onData})` would make B5, B10 and B11 one-place changes.
   - Split the rest into:
     - `protocol.js`: pure decoders, testable in Node and Worker-ready.
     - `camera.js`
     - `overlay.js`
     - `panels.js`
   - **Status:** Done in alpha.37 (`c659a93` to `5eef720`). `app.js` fell from 3,330 to 2,120 lines; terrain-page planning and telemetry stay there. Node tests cover `protocol.js`, `feed.js` and `camera.js`. The navigation, web-update and follow-camera code from the navigation work were ported into these modules.
2. **`ObservatoryScreen.java` (about 2,030 lines).** It holds about 40 nullable per-tab fields.
   - Use one `PanelSection` per tab.
   - Move the pure text builders (inspector, world legends, `farmTileLabel`) into testable, translatable helpers.
   - Move the widgets into `client.gui`.
   - This makes C3, C9 and C11 systematic instead of repeated.
   - **Status:** Done in alpha.37 (`3fafec9`, `4921492`, `be8e59a`). `ObservatoryScreen` fell to 282 lines.
3. **Five different lazy-encoding and ETag schemes on the server.** These are random UUID, SHA-256, random UUID, none and none.
   - One shared immutable payload type (bytes, content ETag and cached gzip) fixes M2 and M5 everywhere at once.
   - A `MapHttp` route table (handler, auth scope, executor) replaces 14 `start()` overloads and enables M1.
   - **Status:** Done in alpha.37 (`d3e492c`, `ecd183d`). `HttpPayload` and `HttpRoutes` replace the five schemes and the overloads.
4. **Scanners.** Introduce one `BudgetedTask.step()`, driven by a single time-sliced scheduler, plus a shared raster-sampler base.
   - This removes the duplicated 64 and 96 step constants and gives one exception policy (S-A).
   - It also provides the compact byte raster for S-C.
   - **Status:** Partly done in alpha.37 (`ad5271c`, `9458eb1`, `8a81e00`). A fair time-sliced queue and one failure policy (`ScanFailures`) are shared. The compact raster lives in the network codec instead of a shared sampler base, and the scanners keep their own step loops.

---

## 6. Checked and fine

**World safety (the project's hard rules):**

- No chunk loading or generation: reads go through `getChunkNow`, and POIs are read without `getOrLoad`.
- No trade rolls, no pathfinding probes and no POI tickets.
- No live world objects are read on HTTP threads; published frames are immutable.

**Server:**

- Request validation, rate limiting, invalidation on disconnect, dimension change and permission revocation, and job caps are all sound.

**Browser:**

- Rendering is request-on-invalidate, apart from B1.
- A hidden tab pauses every feed.
- ETag and 304 are used throughout.
- All caches are bounded.
- Reduced-motion is respected, and icon buttons have aria labels.

**Client:**

- Export runs off-thread.
- Preferences are written atomically.
- The lists render only visible rows.
- The private buffer doesn't flush other mods' batches.
