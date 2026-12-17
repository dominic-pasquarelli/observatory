---
title: Browser world map
status: living
updated: 2026-12-17
---

# Browser world map

Observatory serves a browser map from the logical Minecraft server. The map shows recent terrain, live player positions, and optional layers for mob navigation and generated structures. It also shows loaded moving sub-levels when Create Aeronautics and Sable are installed. The browser needs no Minecraft installation or separate web service.

## Open the map

In singleplayer, enter `/observatory_map` as the world owner and follow the link from chat. The command is available to the owner with cheats disabled. The link opens the map with editing, because only players who may manage the map can run the command. Don't share it: to show someone the map, click **view-only link** in the same chat message to copy a link that can only view. When switching to the browser pauses the world, resume the game or toggle **Pause on lost focus** with **F3+P** for second-screen use.

On a dedicated server, run `observatory_map start` from the server console. A level-four operator can run `/observatory_map start` in game. Use `observatory_map link` to retrieve the current link. In game, the link opens with editing, as in singleplayer. The console prints the view-only link, so the editing key stays out of the server log; run `observatory_map manage` there for the editing link.

### Keep a tab open across world restarts

Start the map once. The same save automatically restores its listener, address, and access keys when it reopens, including after Minecraft or the dedicated server exits. Keep the map tab open. While the world is closed, it shows the last map and retries. The live view resumes with the same camera and layer settings when samples return. The world must be open and ticking for live data.

Use `/observatory_map stop` to close the listener, disable the automatic restart, and revoke the current links. An explicit start issues fresh keys and reopens the explored terrain cache. The saved permission and keys stay in this Minecraft installation. A copy of the save in another folder or installation has its own map access.

With port `0`, the first start chooses an available port and remembers it. If that port is busy when the world reopens, free it and run `/observatory_map start` to restore the same link. To choose a different port, edit the installation's `config/observatory_debug-server.toml` or the save's override at `serverconfig/observatory_debug-server.toml`. After reopening the world, use `/observatory_map link` for the updated address.

### Connect to a dedicated server remotely

The listener binds to `127.0.0.1` on the machine running Minecraft. For remote use, set a fixed port in the server configuration. This example uses port `8214` and an SSH account that already has access to the server host.

```toml
[browserMap]
autoStartDedicated = false
port = 8214
```

```sh
ssh -N -L 127.0.0.1:8214:127.0.0.1:8214 user@server
```

Keep the tunnel open and use the same link in your local browser. Set `autoStartDedicated = true` to enable the map by default for a dedicated world with no saved map setting. The link grants read access to the map, including current player locations, and stays valid until revoked. Share it only with trusted viewers. A console-issued link also appears in the server console log. [OpenSSH forwarding reference](https://man.openbsd.org/ssh.1)

## Explore

- The map fills the browser window. Use the floating toolbar to change dimension or view and open **Layers** to control overlays and select tracked entities. Collapse **Layers** for an unobstructed view. In windows up to 780 pixels wide, **Layers**, **Settings** and the connection status sit above the footer.
- **Explore** starts north-up. Scroll over a place to bring it closer while the camera eases into a low-angle 3D view. Scroll back out or use **Fit** to return to the overhead map. The overhead map and 3D trade places at one zoom with a quick fade of about a quarter of a second, once the 3D terrain for the view is ready or after half a second at most, so a view at rest is always one or the other, never both blended. **2D** keeps the camera overhead, and **3D** keeps its selected angle as you zoom. The angled views use WebGL2. After a graphics reset, the map shows the overhead view until the browser restores WebGL, then returns to 3D.
- Drag to pan and scroll to zoom. A drag let go while still moving glides on briefly and slows to a stop; hold still before letting go to stop at once. There is no glide while following an airship or with the browser's reduced-motion preference. A trackpad pinch zooms the map, not the page. On a touch screen, pinch with two fingers to zoom and drag them to pan. Use the arrow keys, **+** or **−**, and **F** to fit the visible coverage. These keys work anywhere on the page except in text fields and lists. With a navigation item selected for editing, the arrow keys move the item instead. [Edit on the map](NAVIGATION.md#edit-on-the-map)
- Right-drag or Shift-drag to orbit and tilt when the 3D camera is visible. Shift-drag on the handle of a selected navigation item sets its height instead. On a touch screen, twist two fingers to turn the 3D camera. The toolbar and **Q** and **E** rotate in steps. A manual camera adjustment switches **Explore** to the fixed **3D** view. Select **Low** for a shallower view across terrain and structures. **Isometric**, **Classic**, and **Steep** provide higher angles.
- Use the dimension selector and the Players or Aeronautics layer toggles. Select a marker to see coordinates. When following an airship, zoom, drag to pan, or orbit in 3D and the camera keeps that framing as the ship moves. Click the tracked airship again to recenter. **Stop follow** and **Fit** exit follow. **Esc** first closes the drawer you are working in, then cancels a handle drag or deselects the navigation item selected on the map, then exits follow, then closes an open **Layers** or **Settings** drawer.
- The browser remembers your view choice and layer toggles. The address bar keeps the dimension, position, zoom and view, so a reload returns to the same place. Each dimension keeps its own camera when you switch away and back.
- When the world pauses or samples stop arriving for more than 12 seconds, player and airship markers and their list entries dim, and the selection shows how long ago it was last seen. Singleplayer pauses when you switch to the browser unless **Pause on lost focus** is off.
- The footer shows **Loading detail** with the number of visible areas still arriving, or **Building terrain** while 3D or overhead terrain is still being prepared or the view is waiting to change to finer terrain.
- The map refreshes nearby blocks around players and loaded sub-levels and keeps up to 384 live detailed tiles in memory. The background survey saves detail across the loaded part of each player's render distance. Ceiling dimensions such as the Nether can show markers with no terrain background. The footer then reads **No surface map for this dimension**, as it does for any dimension where a player has been present for 20 seconds without sampled terrain. [Saved terrain detail](#saved-terrain-detail)
- An Aeronautics craft uses its real altitude and full orientation in the parent world. Both views show the sampled hull. In 2D, the hull moves and turns over the terrain and can be clicked to select the craft. Distant craft and craft without a captured hull use a marker. In 3D, adjoining exterior faces form a continuous hull and keep openings in the voxel geometry. A selected craft can show its recent observed flight path. The layer also includes other loaded Sable contraptions.
- The overhead map uses one visible surface per block column. The 3D view samples up to 32 blocks down from each column's top in loaded chunks, so roofs and ledges can show the actual walls and air below. Deeper geometry is outside this preview.
- The map samples up to one eligible craft model per update and retains up to eight. Each model can include up to 8,192 combined faces from a scan of up to 131,072 candidate cells. Shapes exceeding the capture limits use an orientation-aware symbol, and the server retries them at doubling intervals. Hull capture pauses when no browser or client has read craft geometry for 30 seconds.

### Follow an airship

Select an airship from **Layers** and choose **Follow**. The camera controls appear below the selected airship.

| Camera | Behavior |
| --- | --- |
| **Fixed** | Tracks the ship at the current angle. Pan or orbit manually to adjust the framing. |
| **Chase** | Looks along the direction of travel in 3D. At low speed it uses the available ship heading. |
| **Orbit** | Slowly circles the ship in 3D. Automatic rotation pauses while you adjust the camera and respects the browser's reduced-motion preference. |
| **Trail** | Sits low behind the direction of travel with the ship in the lower third of the view, and shows the [flight aids](#flight-aids). In 2D the map stays north-up and leads along the course. |

Enable **Adaptive zoom** with any follow camera to pull back as the ship flies faster or climbs higher above sampled terrain. When the surface is unavailable, altitude is measured from where follow began. Zoom manually to change the base framing. **Explore** uses the fixed follow camera, and **2D** supports **Fixed** and **Trail**. Stop following from **Layers** or press **Esc**.

#### Trail camera

Trail looks along the ship's course once it moves faster than 1 block per second, and along its nose below that. The tilt starts at 24° and follows the flight path between 12° and 60°: climbing lowers the camera, and descending raises it to look down at the approach. The zoom widens with ground speed so that about 12 seconds of flight, plus a small margin, fit between the ship and the far edge of the view. It never zooms in closer than the framing you chose, and **Adaptive zoom** adds its height response.

Telemetry is smoothed before it moves the camera. Turns are limited to 60° per second, so a noisy course doesn't swing the view. Drag, zoom or orbit to adjust the view: a manual turn or tilt is kept as an offset from the course, and a pan eases back to the framing. With the browser's reduced-motion preference, Trail holds its tilt and re-aims only in single steps, when the course has turned by 25° or more, the zoom needs to change by half or more, or the flight steadies after a turn.

Once a parked ship has settled, the camera stops changing and the 3D scene stops re-rendering. While the ship moves, the map requests terrain for the view Trail expects about 3 seconds ahead, which reaches further than the ship's own motion.

#### Flight aids

While Trail follows an airship, the map adds:

- **Flight-path vector:** a circled marker with wings where the ship's current velocity leads in 3 seconds. A dashed line shows its predicted track for the next 10 seconds, with a dot each second. The prediction holds the observed speed, climb and turn rate, so it curves through a steady turn.
- **Approach tunnel:** with an approach and this airship selected under **Navigation → Approaches**, the route ahead of the ship is drawn as a corridor of frames. Each frame's width and height come from the gates' horizontal and vertical tolerances, interpolated along each leg. Arcs follow their curve. In 2D the tunnel is a ribbon as wide as the horizontal tolerance. The interpolation is a visual aid; only the gates define their tolerances.
- **Instruments:** a small panel on the left, below the toolbar, with the nose heading (**HDG**), ground track (**TRK**), altitude (**ALT**), vertical speed (**V/S**) and speed (**SPD**). With live approach guidance, it adds cross-track (**XTK**) and vertical path error (**VPE**). **OBS** shows the nearest predicted [obstruction conflict](NAVIGATION.md#obstructions) and the time until entry. Values come from the latest telemetry. They dim and show **Last seen** when map samples stop, as markers do. Use **−** to collapse the panel. A screen reader hears a short announcement only when the nearest conflict changes. The panel stays clear of the toolbar at every window width.

The heading uses the **Bow offset** saved for this airship. Without live guidance, the nose comes from the ship's orientation. The aids show observed motion and a straight-line conflict check against drawn obstructions; they don't detect terrain.

### Browser settings

Open **Settings** in the top toolbar to choose a preset or adjust any of its controls. The browser remembers your choices for this map address.

| Preset | Terrain detail | 3D resolution | Live updates |
| --- | --- | --- | --- |
| **Balanced** (default) | Standard | 100% | Standard |
| **Performance** | Economy | 75% | Reduced |
| **High fidelity** | Full | 100% | Standard |

**Terrain detail** controls how much saved geometry the browser requests, how finely the 3D overview draws a wide view, and at what zoom it shifts from an overview to block surfaces and full 3D relief. **Standard** shows relief once a block spans two device pixels. **Economy** uses fewer pages and simpler distant surfaces, and waits for three. **Full** shows relief from one and a half and loads more overview pages. [Saved terrain detail](#saved-terrain-detail) **3D resolution** scales the scene at 50%, 75%, or 100%. Map labels and menus stay at their normal resolution. **Reduced** live updates polls player positions, airship telemetry, terrain and hulls less often to reduce work while viewing the map. Browser choices leave Minecraft's capture and disk limits independent. [Server capture settings](#server-capture-settings)

**Terrain in this browser** appears once the map knows the world. It shows how much saved terrain the browser keeps between visits, and **Clear cached terrain** removes it. [Terrain kept in the browser](#terrain-kept-in-the-browser)

With a live map update staged on the host, the management link shows **Settings → Apply update**. The browser returns to the same running map and restores the camera and tracked airship. Viewers can refresh once the operator has switched the bundle. [Install or roll back a browser update](TESTING_AND_UPDATES.md#update-only-the-browser-map)

### Rename an airship

As the singleplayer owner or a level-four operator, open the map from the in-game link, which can edit. The dedicated console issues an editing link with `observatory_map manage`. Select a loaded airship and click the pencil beside its name in **Layers**. Enter a name and choose **Save**. **Reset** restores the default label. Observatory saves the name with the world and shows it on the map and in telemetry. The airship keeps its UUID and its name in Create Aeronautics. Use the regular read-only map link for viewers.

### Waypoints and flight charts

Use **Navigation** to show shared waypoints, approaches, airfields with their SIDs and STARs, landing zones and obstructions. The private management link can place pins, edit ordered gates and curved legs, build SIDs and STARs from saved waypoints used as fixes, draw landing zones and obstructions, and draft a route from a recent flight. On the map, select a waypoint, gate, landing zone or obstruction and drag its handles to move it, change its radius or set its height. Arrow and Page keys nudge it, each change saves when you let go, and Ctrl+Z undoes it. Points that start or end arcs slide along their circles so routes stay buildable. [Edit on the map](NAVIGATION.md#edit-on-the-map) **Chart** opens a printable chart of an approach, SID or STAR. The in-game HUD shows waypoints, approaches, landing zones and obstructions, but not SIDs and STARs yet. [Waypoints and approaches](NAVIGATION.md)

The **SIDs and STARs** layer shows departures as solid lines and arrivals as dashed lines, with direction chevrons and fix names, and constraint labels when zoomed in. The **Landing zones** and **Obstructions** layers in **Layers** show or hide those items, like the other layers, and the browser remembers them. In 2D a landing zone is a ring with its touchdown cross, plus an arrow toward its preferred heading when it has one. In 3D the ring lies on the touchdown surface. The selected approach's zone uses the route colour. An obstruction is a translucent footprint in 2D and a translucent volume between its floor and ceiling in 3D. Its warning buffer is a fainter dashed outline. An obstruction with a predicted conflict turns red, and its entry point is marked with the time until entry. Curved legs are drawn as smooth arcs from the same geometry the server uses. Select a zone or obstruction on the map to open its details. In 3D these shapes are drawn over the terrain, so terrain never hides them.

### Control an airship

Select an airship in **Layers**. **Ship controls** appears below its details. A ship can be controlled once a controller on it, such as a CC: Tweaked computer, connects to Observatory. Observatory passes each command to that controller, which carries it out and reports back. The panel shows those reports, not proof that the ship moved. Watch the map and the instruments for the result. [Ship control relay](SHIP_CONTROL.md)

- The header shows the controller, how long ago it last reported, and how many commands are pending. Without a controller, the panel says so and still lists recent commands.
- Below the header, the controller's own status line and readouts show, such as who has the helm or how much fuel is left. They are what the controller reports.
- **Flight** lists the standard flight commands this controller offers, and names the ones it doesn't in one line. One that the controller can't take right now is disabled, with its reason.
  - **All stop** sends at once, without confirmation. **Hold** holds position.
  - The **−25** to **+25** steps send a target altitude, counted from the latest target still in effect or from the airship's current altitude. A target ends the climb even if the browser loses its connection. If the controller only takes climb rates, or the altitude isn't known yet, the steps change the climb rate in blocks per second instead. **Level** stops climbing.
  - Enter a target altitude, climb rate, heading or speed and choose **Go** or **Set**. **−15°** and **+15°** turn from the heading in the field, or from the latest heading target, and send at once. The speed slider covers 0 to 64 blocks per second. Type a higher speed.
  - **Go to**, **Fly approach** and **Land at zone** list the dimension's shared waypoints, approaches with a starting gate, and landing zones from **Navigation**.
  - **Go to** also takes a point. Choose **Pick on map** and click a spot: X and Z fill in, and Y starts at the airship's altitude, as its cruise height. Check or change them, then choose **Go**. A yellow crosshair marks the point. Esc or **Cancel** stops picking.
- A **direction pad** drives the ship by hand. Press and hold an arrow, or hold **W**, **A**, **S** or **D** (**R** and **F** for up and down, where offered); two keys make a diagonal. The ship drives only while you hold, and stops when you let go, switch windows or lose the connection. The square in the middle, or **Space**, is **Neutral**. Where the controller allows it, the **Cruise** switch makes a press keep going until **Neutral**.
- **Systems** shows the controller's switches, buttons, ranges, selections, winches and pads by group, each with its reported value and when it was reported. A range or selection sends one value when you choose **Apply** or **Set**. A control that the controller marks for confirmation asks first. **Esc** cancels.
- Each command shows its status next to its control and in **Recent commands**:

  | Status | Meaning |
  | --- | --- |
  | **Sending…** | On its way to Observatory |
  | **Queued**, **Delivered** | Waiting for the controller, which has fetched a delivered command |
  | **Accepted**, **Completed** | The controller reports that it started or finished |
  | **Rejected**, **Failed** | The controller won't carry it out, or reports that it failed |
  | **Expired** | Not acknowledged within 10 seconds |
  | **Replaced** | A newer setting for the same control replaced it before delivery |
  | **Not sent**, **Refused** | Observatory didn't receive it, or refused it with the reason shown |

  **Retry** sends a command that Observatory didn't receive again as the same request, so it can't be queued twice. A reported value changes on the controller's next report.
- The regular map link shows the panel with every control disabled. Open the management link to control a ship.
- The panel refreshes every 2 seconds while it's visible, and every half second while commands are pending. It stops while **Layers** is closed or the tab is hidden. **Navigation** and **Layers** don't open together.

With the management link and a connected controller, while the panel is open, **Page Up** and **Page Down** climb or descend 5 blocks, or change the climb rate by 5 blocks per second. Each press moves one step, and the keys are ignored while you type in a field. There is no **All stop** key, so a stray key press can't stop a ship mid-approach.

### Explore an area

**Explore area**, in **Ship controls**, flies the selected airship back and forth over a rectangle until the map has saved terrain for all of it. Observatory sends each leg to the ship's controller as a **Go to**, so the controller must support Go to a point. Stay aboard: terrain loads around players, so the survey pauses while nobody is near the ship. [How surveys run](SHIP_CONTROL.md#area-surveys)

1. Choose **Draw on map**, click one corner, then the opposite corner. The panel shows the area's size in blocks and chunks, and an estimate of the lanes and distance.
2. Set **Cruise Y**. It starts at the ship's altitude; pick one clear of hills and buildings, because the controller flies straight between legs. **Lanes every** is optional; it defaults to what the server suggests from how far terrain loads around you.
3. Choose **Start**. The area and its legs draw on the map, with the leg being flown circled, and the panel shows the chunks mapped and the leg.

The survey runs on the server, so it carries on with the browser closed. It skips parts already mapped, then revisits chunks it missed, up to four times. **Pause**, **Resume** and **Cancel** control it; pausing or finishing asks the controller to hold position. It pauses by itself while nobody is aboard, telemetry is stale or the controller is away, and goes on when that clears. It waits for **Resume** after you send the ship another flight command, when the controller refuses a leg, or when the ship stops getting closer for a minute. Areas can be 16 to 2,048 blocks a side and up to 4,096 chunks. The map's link shows the survey, but only the management link can start or change one.

### Inspect mobs and structures

- Turn on **Mob paths** to see loaded mobs and the routes their navigation is following. Click a mob or choose it from **Tracked entities** to inspect its next waypoint and requested destination. **Follow** keeps it centered. An idle mob can still be selected. A route can stop short of its requested destination.
- Turn on **Structures** to see generated structure footprints in 2D and boxes in 3D. Select an outline to read its registry name and bounding coordinates. Large structures can extend past the area sampled by the browser.
- Zoom in and pan to an area of interest to sample nearby diagnostics. The server reads loaded world data within 64 blocks horizontally of the sample center. Scans cover existing structure starts and references, so unloaded starts or chunks can leave gaps. Browser layers work independently of the player's game mode and leave gameplay and chunk loading alone.

### Explore the seed

The **Seed** drawer predicts what the world seed generates, on the 2D map: biomes, structure starts (strongholds included), slime chunks and the world spawn. It works with modded worlds because the server answers from the worldgen the running world actually uses: its seed, datapacks, mods, biome sources and structure sets. Predictions reach past explored terrain and never load or generate chunks.

- **Who sees it:** the management link only, by default. The seed number shows only there. A server can share the drawer with view-only links (see the settings below); they never see the seed number, but predictions do reveal information about the seed. A view-only link that isn't allowed keeps its map and doesn't show the drawer.
- **Show seed layers** switches the predictions on. They draw on the 2D map and the overhead part of **Explore**, not in tilted 3D.
- **Biomes** colors each predicted biome. **Height** shows the surface or a fixed Y, where cave biomes appear. Vanilla biomes have chosen colors. Modded biomes take a color from their tags, climate and color overrides. Point at the map to read the predicted biome in the footer, and click a biome under **Biomes in view** to highlight it.
- **Structures** marks predicted starts with a colored glyph, with strongholds as stars; underground structures are squares. Faint rings are candidate positions still being checked. Untick a type under **Structures in view** to hide it. Click a structure for its set, placement and position; the position is where the generator would place the start, and the height is an estimate. When a set would need too many candidates at the current zoom, the notes say **Zoom in to see**.
- **Slime chunks** shows the seed's slime chunks once chunks are a few pixels wide. In vanilla, slimes spawn in them below Y 40 in biomes that allow them. The notes say when this dimension has no biome that spawns slimes, or when a mod replaced the slime spawn placement, so the vanilla chunk rule may not apply.
- **World spawn** marks the world's shared spawn point in the Overworld.

A prediction reports what this server's current worldgen would create. A placement that fails while its pieces are built, or a structure a mod adds outside structure sets, can be missing or extra. Where two biomes fit the climate equally well, Minecraft's choice depends on the order chunks were generated in, so a single 4-block cell of the biome layer can show the other biome; on a test world this was about 1 cell in 2,000.

#### Check predictions against the world

Worldgen can change during a playthrough: a mod update, a new datapack or a changed setting alters new chunks, while chunks generated earlier keep what they had. Turn on **Compare loaded chunks** to read chunks that are already loaded and compare them with the prediction. It never loads or generates a chunk. Chunks whose stored biomes differ are tinted orange, and the footer names the stored biome. Exact biome ties are asked again in the order generation used, so they don't show as differences. Structure starts read **matched** (teal ring), **missing** (red ×) or **unexpected** (orange ◆). The comparison runs for views up to 2,560 blocks across and refreshes while you watch. In worlds created without structures, starts are not compared.

### Explored terrain

While the map runs, it samples a wider overview using loaded chunks around players. Coverage fills in gradually. With the default `[browserMap] overviewDistance = 0`, singleplayer follows the in-game render distance. On a dedicated server, each player's requested view is capped by the server's `view-distance`. The map uses server view distance around spawn when there are no players in a surface dimension.

Set `overviewDistance` to a fixed radius from `1` to `32` in the server configuration to choose the overview's survey distance. Terrain still has to be loaded by Minecraft. **Fit** frames all observed terrain in the selected dimension, including areas explored in earlier sessions.

The world save stores overview colors and elevations in `observatory-map/atlas-regions-v1/`, with a file for each observed region of 32 × 32 chunks. Existing samples from `observatory-map/atlas-v1.bin` carry over. At broad zoom the browser draws a compact overview of the explored world. As you zoom in, it fetches samples for regions in view. The overview survives map and game restarts. Gaps remain where terrain is unavailable or the map has yet to sample it.

### Saved terrain detail

With the default `[browserMap] detailDistance = 0`, Observatory surveys across the effective player render distance, up to 32 chunks. Singleplayer uses the in-game render distance and a dedicated server applies its view limit. Capture starts near the player and fills in as the world ticks. It prioritizes loaded chunks with missing saved detail. The live area around players and loaded sub-levels refreshes frequently and updates its saved copies. Set `detailDistance` to a fixed radius from `1` to `32` to adjust the background survey. The map reads terrain already loaded by Minecraft.

By default, Observatory stores up to 16,384 detailed chunks or 256 MiB per save in `observatory-map/detail-v1/`. The browser requests compact block surfaces in 2D and at wider 3D zoom. It adds full sampled relief at close 3D zoom. This includes terrain in front of a tilted camera and behind a moving craft while it stays in view. Live samples take precedence. The browser holds recently drawn terrain during requests. Dragging around in the browser reads the cache and leaves Minecraft's chunk loading unchanged.

The map fills visible terrain surfaces before prefetching around the edges of the view. During a zoom it requests terrain for the view where the zoom will stop, at that view's level of detail. While the view moves, by dragging, with the arrow keys or following an airship, the map also requests the area about to come into view. Two saved detail pages load at a time. The view changes level all at once rather than page by page. It keeps the level it shows until the finer level's pages for the whole visible area, within the page budget, have arrived and their textures have been requested, then switches together and fades the new terrain in. Full 3D relief likewise waits until every visible chunk is built, then fades in over the block surfaces. If pages or geometry take longer than about 2.5 seconds, the view takes what is ready and carries on, so slow loading still shows progress. Large moves give priority to the newly visible area. Wide views use coarser samples and a bounded render budget.

The level of detail follows how large a block is on screen. The overview's samples are 4 blocks apart, so a zoomed-out view loads enough overview pages to cover the whole window, up to a budget that grows with the window's size. Beyond that budget, at the widest zoom, the explored-world preview fills in. Block surfaces replace the overview from about half a device pixel per block with **Standard** detail. Full 3D relief starts once a block spans two device pixels, because walls and overhangs smaller than that look the same as the surface but cost far more to load. Where a finer level ends and more saved terrain lies beyond it, its edge blends into the coarser level over up to two chunks, narrower up close, so the boundary is gradual. New terrain fades in over about 150 ms instead of appearing at once. The browser's reduced-motion preference turns the fade off.

The 3D overview draws a wide view as finely as its cell budget allows, set by **Terrain detail**. With **Standard**, up to 4,096 overview chunks in view draw at the overview's full 4-block spacing and up to 16,384 with samples 8 blocks apart; wider views use 16-block samples. **Economy** allows a quarter of that and **Full** half as much again. A sample is never narrower than a pixel. A zoom that changes the overview's spacing, or a change in its colors, keeps the regions on screen until every visible region has been rebuilt, then switches them together. In 2D, a zoom that changes the texture resolution of saved detail switches every visible page at once. In full 3D relief, water grows more opaque with depth: a shallow shows the floor beneath it, and deep water reads as water, as it does on block surfaces and the overview.

The browser builds 3D terrain geometry on one or two background threads, so zooming and panning stay smooth while new terrain is prepared. It fills gaps in the view before it adds finer relief, and it drops work for terrain that has scrolled away. **Building terrain…** shows while visible geometry is still being prepared. A browser that can't start a background worker builds the same geometry on the page in short slices of each frame instead. The worker is a script from the map's own address, so it needs no change to the map's Content Security Policy.

The browser keeps recently viewed terrain pages, textures, and rendered geometry in bounded caches. Panning and orbiting reuse nearby data. Zooming out can reuse a cached full-detail page as a surface, while zooming in requests missing relief. Texture downloads follow newly visible block materials. Live terrain still refreshes on its normal schedule.

Existing saved detail is reused. Revisit previously explored areas that have only an overview so the background survey can capture their block geometry.

### Terrain kept in the browser

The browser also keeps saved terrain it has shown in its own storage (IndexedDB) for the map address, so a reopened map draws terrain seen on an earlier visit straight away. It keeps overview pages, saved-detail pages and their two indexes, each with the server's validator (`ETag`). It never keeps the map key or live terrain. A kept page is shown at once and then checked with the server, which answers `304 Not Modified` while it is unchanged or sends the new terrain.

The browser keeps up to 128 MB and removes the least recently used pages first. It keeps terrain for one world at a time: opening the map for a different world, or losing access because the key was stopped or replaced, clears it. **Settings → Terrain in this browser** shows how much is kept and **Clear cached terrain** removes it. In private browsing, or when the browser blocks or fills its storage, the map works as before and keeps nothing. The kept terrain stays on the computer that runs the browser and is not uploaded anywhere.

### Server capture settings

Edit the `[browserMap]` section of `config/observatory_debug-server.toml` or the save's override in `serverconfig/observatory_debug-server.toml`. Reopen the world to apply the settings. The two cache limits are read when the map opens.

| Setting | Default | Range | Effect |
| --- | --- | --- | --- |
| `liveDetailDistance` | 4 | 0–8 chunks | Radius of recurring block samples around players and airships. Zero samples the center chunk. |
| `captureBudgetMicros` | 3,000 | 500–12,000 µs | Target total CPU time for terrain sampling each server tick. A chunk already being sampled can finish past the target. |
| `overviewChunksPerTick` | 10 | 0–32 | Upper limit on new background overview samples each tick. Zero pauses the overview survey. |
| `detailChunksPerTick` | 5 | 0–16 | Upper limit on new background detail samples each tick. Zero pauses the detail survey. |
| `liveRefreshTicks` | 100 | 20–1,200 ticks | Minimum interval between live samples of the same chunk. |
| `airshipModelRefreshTicks` | 100 | 20–1,200 ticks | Minimum interval between geometry captures for the same airship. A hull over the capture limits waits up to 32 intervals. Position and orientation still update through the live pose stream. |
| `detailCacheChunks` | 16,384 | 1,024–32,768 chunks | Maximum detailed chunks stored per save. |
| `detailCacheMiB` | 256 | 32–1,024 MiB | Maximum saved detail size per save. |
| `seedExplorer` | `MANAGE` | `OFF`, `MANAGE`, `VIEWERS` | Who may open the seed explorer. `MANAGE` allows the management link; `VIEWERS` also allows view-only links, without the seed number; `OFF` removes its routes. |
| `seedExplorerThreads` | 2 | 1–4 | Low-priority background threads for seed predictions, read when the map opens. |

Lower the capture budget or survey limits for less world-thread work and slower background fill. The separate `overviewDistance` and `detailDistance` settings control survey reach. The cache evicts the oldest detailed tiles above either storage limit, including if you lower the limits before reopening the map. The explored overview remains available.

### Block textures

Singleplayer uses the active client resources, including resource packs. A dedicated server reads assets from installed mod files. To add vanilla or resource pack textures on a dedicated server, set `OBSERVATORY_TEXTURE_PACK` to a local Minecraft 1.21.1 client JAR, resource pack ZIP, or unpacked resource pack directory before starting the server. The supplied archive or directory should contain the `assets` folder at its root.

The map uses textures from the available block states and models and falls back to map colors when a texture is unavailable. The explored overview has only map colors, so in 3D the overview and the explored-world preview take texture-matched colors the browser learns from saved detail it has shown: each map color takes the average color of the textures drawn where it appears, and colors not yet seen follow the overall difference. Until detail has loaded, they use map colors. The 2D overview keeps the map colors. Exposed faces use the material of the block they belong to, including undersides. Textures use a 16 × 16 preview. Slabs, stairs, special mod models, biome color, water, and lighting can look different from the in-game renderer.

The 3D view uses installed model geometry for lily pads, Create fluid pipes and water wheels, and Aeronautics wooden, andesite, and smart propellers. Pipe connections come from the observed block state. Wheel spokes and propeller blades use a fixed preview pose. On a moving craft, those parts follow the craft's live position and rotation.

Create: Industrialized Architecture uses its installed block models and base textures, including connected railing sides, open catwalk grates, stairs, and rust variants. The map batches repeated catwalk models to keep long platforms detailed. Standard brick and plating cubes use the regular texture batches. A dedicated server can draw the add-on's slab, stair, and wall shapes using built-in parent geometry when the vanilla client assets are unavailable. Connected texture patterns and animated doors use static previews.

Ladders and torches with installed model assets retain their thin shapes and facing. Hanging Create and Quark ladders show the same rungs as mounted ones. Fences and gates use their connection and opening states. In the 3D preview, kelp retains its plant shape beneath the water surface. Create mechanical pumps show their collars and cog in the observed direction at a fixed spin angle.

The Copycats+ ladder preview uses its rail and step states, including when the ladder stands without a backing block. It uses the default Copycats+ texture for both parts.

Vines follow their attached wall and ceiling faces. Short grass, tall grass, and ferns use crossed plant models with transparent textures. Each half of a tall plant uses its own sprite. The map also draws cave, weeping, and twisting vines, including cave vine berries when present. Dense patches reuse the same model across blocks. Without vanilla assets on a dedicated server, foliage uses simplified silhouettes and map colors.

## Read map data programmatically

`GET /api/v1/map` accepts the link's fragment key as an `Authorization: Bearer …` header. The browser uses the header and clears the fragment from its address bar. Requests before the initial sample receive `503`. Requests without a valid key receive `401`.

Authenticated map responses carry `X-Observatory-Run`. This value identifies the current listener run so consumers can refresh live subscriptions and sequence counters after a reconnect.

Live data and saved data are served by separate request queues, so markers, parts, diagnostics and telemetry stay responsive while saved detail, overview pages or materials are prepared. When the saved-data queue is full, those routes return `503` with `Retry-After: 1`.

Use the complete `GET /api/v1/map` frame or request the data you need at its own cadence. Each part uses the version-one frame shape, with unused arrays empty.

| Map query | Included data |
| --- | --- |
| `?part=markers` | Dimension centers, live markers and integrations |
| `?part=terrain` | Live terrain tiles and relief |
| `?part=models` | Captured airship geometry |

Add `dimension` to any part query, for example `?part=terrain&dimension=minecraft%3Aoverworld`, to receive only that dimension. A dimension absent from the latest sample returns an empty `dimensions` list. A filtered response keeps its `ETag` while its own dimension is unchanged, even when another dimension's data changes. An invalid dimension returns `400`, and other query fields return `404`.

Every successful map response has an `ETag` derived from its content and supports `If-None-Match`. An unchanged part keeps its `ETag` when the latest sample has the same data. Use the `X-Observatory-Sampled-At` header to read the latest sample time in Unix milliseconds on either a new response or `304 Not Modified`. Large JSON responses can use `Content-Encoding: gzip` when the client advertises gzip through `Accept-Encoding`.

Successful keyed responses use `Cache-Control: private, no-cache`. A browser can keep them only for the requesting user and must revalidate them with the key before reuse. Errors use `no-store`. The frontend's static files are compressed once at startup and revalidated by `ETag`. The listener keeps HTTP/1.1 connections open between reads, which reduces connection setup over an SSH tunnel. A request with a body closes its connection after the response.

The version-one frame contains `schemaVersion`, `sampledAt` in Unix milliseconds, `dimensions`, and `integrations`. A dimension contains its registry `id`, a world-space `center`, `tiles`, and `markers`. Each tile contains integer chunk `x` and `z`, plus `rgb` with 768 Base64-encoded RGB bytes for a 16 × 16 grid. Rows increase along Z and columns increase along X. Markers include `id`, `kind`, `label`, and world-space `x`, `y`, and `z`, with `yaw` in Minecraft degrees when available. The Aeronautics integration reports `available`, `missing`, or `unavailable`.

The `height` grid uses the same order as `rgb` and encodes 256 signed little-endian 16-bit surface heights in Base64. The signed value `-32768` marks a column with no surface sample. The `materials` grid encodes 256 unsigned little-endian 16-bit indices into the tile's `palette` of block state keys. Index zero represents an absent material.

An optional tile `relief` object contains a block state `palette` of up to 512 entries, Base64 `rgb` with three bytes per entry, and Base64 `columns` in the same 16 × 16 order. Index zero represents air or an invisible block without fluid. Each column starts with the signed little-endian 16-bit Y of its highest block and an unsigned byte run count. Each run has a one-byte length followed by an unsigned little-endian 16-bit palette index. Runs descend from that Y and cover at most 32 blocks. `-32768` with zero runs encodes an empty column. Areas below a sampled profile have unknown geometry. A tile without this field can still use its surface grids.

A dimension's `airshipModels` list contains a craft UUID in `id`, a block state `palette`, and `faces` in `[x, y, z, side, u, v, red, green, blue, materialIndex]` order. Coordinates mark the starting block's lower corner relative to the physics pivot in the local craft axes. Sides 0 through 5 are up, down, west, east, north, and south. The dimensions `u` and `v` measure a face rectangle along X/Z for up and down, Z/Y for west and east, and X/Y for north and south. The `details` array uses `[x, y, z, materialIndex]` for blocks that can use an installed model in place of their voxel faces. Use the craft's live position and quaternion from telemetry to place the model in the parent world. The legacy `blocks` array supplies complete unit cubes in `[x, y, z, red, green, blue]` order for models with at most 1,024 occupied cells.

`GET /api/v1/materials` accepts the same map authorization header. Its version-one response contains `schemaVersion`, a `materials` object whose keys match the frame palettes, and a `textures` array of Base64 16 × 16 RGBA images. Each material lists six texture indices in the same side order as the hull. An index of `-1` means to use the frame's map color. The atlas covers a bounded set of currently observed block states and can change as the map samples new areas. Resolve each frame palette against the texture response by block state key.

The `models` object maps supported state keys to Base64 little-endian 32-bit floats. Each triangle has three vertices of `[x, y, z, u, v]`, followed by a texture index and a shade multiplier. Positions use block-local units and texture coordinates start at the upper left. Use `-1` to select the fallback color. Reuse a model for each block with the same state key. An empty string represents a deliberately invisible model, such as a railing with all sides disabled.

`GET /api/v1/atlas` accepts the map key and serves a bounded recent overview for existing clients. Its version-one response contains `dimensions` with registry `id` and `tiles`. Each overview tile uses chunk `x` and `z`, Base64 `rgb` with 48 bytes and Base64 `height` with 32 bytes. The grids have 4 × 4 cells for each 16 × 16 block chunk, in the same Z-row and X-column order. Heights are signed little-endian 16-bit integers, with `-32768` marking an unsampled cell.

`GET /api/v1/atlas-index?dimension=minecraft%3Aoverworld` returns the selected dimension's explored coverage. The version-one response contains `dimension`, `regionSize` (32 chunks), `previewSize`, inclusive chunk bounds `minX`, `minZ`, `maxX` and `maxZ`, and an observed chunk `count`. Each of the `regions` entries uses the same color and height encoding as an overview tile. Its `x` and `z` give the minimum chunk coordinates of a preview square with sides of `previewSize` chunks. At very large extents a preview can cover several regions.

`GET /api/v1/atlas-region?dimension=minecraft%3Aoverworld&x=32&z=-32` returns the observed chunks within one 32 × 32 region in the same frame shape as `/api/v1/atlas`. Supply the region's minimum chunk coordinates as aligned multiples of 32. All atlas routes accept the map key and support `If-None-Match` with the response's `ETag`.

`GET /api/v1/detail?dimension=minecraft%3Aoverworld&x=12&z=-8` accepts the map key. Supply a dimension registry ID and chunk coordinates. The response contains `schemaVersion`, `dimension`, `x`, `z`, and `tiles` in the same detailed format as `/api/v1/map`. The server checks up to 16 chunks around the center and returns at most 128 cached tiles under a 4 MiB response budget, nearest first. A conditional request can use `ETag`. `/api/v1/materials` accepts the same query to include textures and models relevant to the saved tiles and live terrain.

Add `profile=surface` to request the same colors, elevations, and surface materials without the vertical relief profiles. This form also works on aligned detail pages and material requests. Surface and full detail use separate validators.

`GET /api/v1/detail-index?dimension=minecraft%3Aoverworld` lists saved chunk coordinate pairs in `tiles`. It also returns `schemaVersion` and `dimension`. Its `ETag` changes when the set of saved coordinates changes. Request an aligned 8 × 8 page from `/api/v1/detail` with `size=8` and its minimum chunk `x` and `z`, both multiples of eight. `/api/v1/materials` can combine up to eight pages in `regions` as a comma-separated list of `x:z` origins, with the same `dimension` parameter. These requests read saved samples and use the map key.

`GET /api/v1/diagnostics?dimension=minecraft%3Aoverworld&x=0&z=0&layers=mobs%2Cstructures` accepts the map key. Supply a dimension registry ID and world block coordinates for the sample center. The supported `layers` values are `mobs`, `structures` and `mobs,structures`. The route returns `400` for an invalid query or `503` with `Retry-After` while waiting for the first sample. The server processes up to four recently requested views and expires idle views after 12 seconds.

#### Seed explorer routes

The seed routes accept the management key, and the map key only when `seedExplorer = "VIEWERS"`; other keys receive `401`. With `seedExplorer = "OFF"` they don't exist (`404`). Authorized map responses carry `X-Observatory-Seed`: `manage` when only the management key opens the seed routes, `viewers` when the map key does too, and no header when they're off. Check it before asking. Each takes exactly the parameters shown, once each, and answers `400` otherwise, `404` for a dimension that isn't loaded, and `202` with `Retry-After` while the answer is being prepared; ask again then. Coordinates are tile indices. Every response has `schemaVersion` 1 and its `dimension`, and is a prediction unless stated.

| Route | Parameters | Response |
| --- | --- | --- |
| `GET /api/v1/seed` | `dimension` | `seed` as a decimal string (management key only), `generator` and `biomeSource` class names, `minY`, `maxY`, `seaLevel`, `structuresEnabled`, `spawn`, catalogs `biomes` (`id`, `name`, climate, colors, `categories`, `possible`) and `structures` (`id`, `type`, `step`), structure `sets` (`id`, `placement`, `kind` of `random_spread`, `rings` or `scanned`, `spacing`, `separation`, `structures` as `[structure, weight]`), `slime` (`available`, `limits`) |
| `GET /api/v1/seed/biomes` | `dimension`, `level` 0–10, `x`, `z`, `y` (`surface` or a block Y) | 64 × 64 samples `4 << level` blocks apart, each at the centre of its cell, as Base64 little-endian 16-bit indices into `biomes` (`65535` unknown), rows of Z then columns of X |
| `GET /api/v1/seed/structures` | `dimension`, `level` 0–10, `x`, `z` | For a tile of `32 << level` chunks: `starts` as `[set, structure, chunkX, chunkZ, x, y, z]`, `pending` candidates as `[set, chunkX, chunkZ]`, `complete`, `omitted` sets with too many candidates at this level, `truncated` and `errors`. Ask again until `complete`. |
| `GET /api/v1/seed/slime` | `dimension`, `x`, `z` | For 64 × 64 chunks: `chunks` as a Base64 bit set, rows of Z then columns of X, least significant bit first, and `available` |
| `GET /api/v1/seed/drift` | `dimension`, `x`, `z` | Observed, for 32 × 32 chunks: `loaded` chunks read, `chunks` as `[chunkX, chunkZ, samples, differing, storedBiome, predictedBiome]`, `structures` as `[status, structure, chunkX, chunkZ, x, y, z]` with status 0 matched, 1 missing or 2 unexpected, `structuresCompared`, `readAt` (epoch milliseconds) and `errors`. Only chunks already loaded are read. |

The diagnostics response contains `schemaVersion`, `sampledAt` in Unix milliseconds, the requested `dimension`, `x` and `z`, and the horizontal `radius`. Each `mobs` entry contains `id`, `name`, `type`, `position`, `path`, `pathIndex` and an optional `target`. Positions use `{x, y, z}` in world space. `pathIndex` points to the next waypoint in the returned path. `pathTruncated` marks a capped path window. `partialPath` marks a route that stops short of the target. `mobsTruncated` marks a capped mob sample.

Each `structures` entry contains a registry `kind` and inclusive world block `bounds` with minimum and maximum X, Y and Z. This endpoint publishes outer bounds. `structuresComplete` indicates when the scan has finished and `structureNote` reports coverage gaps or limits.

The map's key provides read access across dimensions. Player-scoped diagnostic jobs use the [Java SDK](API.md#start-and-manage-scan-jobs).

For airship orientation, motion and recent trajectories, use the [airship telemetry API](AIRSHIP_TELEMETRY.md). Its dedicated integration token can read telemetry while keeping the browser map's terrain and player data private.
