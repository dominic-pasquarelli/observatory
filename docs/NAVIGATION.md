---
title: Waypoints and airship approaches
status: living
updated: 2026-12-04
---

# Waypoints and airship approaches

Observatory saves waypoints, airship approach charts, landing zones and obstructions with each Minecraft world. A chart is an ordered list of gates that describes how to reach a dock, landing pad, or other destination. Legs between gates are straight or curved. The browser shows the route in 2D and 3D. When Create Aeronautics and Sable provide a loaded craft's pose, Observatory can compare that pose with the selected gate, the approach's altitude profile, its landing zone, and nearby obstructions. [Design record](decisions/0014-landing-zones-curved-legs-and-obstructions.md)

## Use the browser chart

The link that `/observatory_map` prints in game opens the map with editing for waypoints, approaches, landing zones, obstructions, airfields, SIDs and STARs. The dedicated console prints a view-only link; run `observatory_map manage` there for an editing link. The view-only link shows the same data. Both links can see routes, zones, obstructions, airfields and waypoints in the selected dimension. [Browser map access](WORLD_MAP.md#open-the-map)

- In **Navigation → Waypoints**, choose **＋ Waypoint** and pick a point on the map, or enter its X, Y and Z directly. Name the waypoint, choose a category, and save. Select a saved entry to center the map on it. Use the category filter to find docks, landing pads, entrances, or bases.
- In **Navigation → Approaches**, choose **＋ Approach** and give the route a name. Set each gate's position and desired nose direction. Use **Pick on map** and then adjust the Y field when the gate is above the terrain surface. Add and reorder gates for the entry, lineup, final, and dock. A route needs 2 to 32 gates. Choose a **Landing zone** for a route that ends at one.
- To start with an observed arrival, select an **Airship** and choose **Draft from flight**. The draft uses two to four positions from the latest uninterrupted part of the craft's retained trajectory, which covers about a minute at 20 TPS. It uses observed orientation where available and the recorded direction of travel otherwise. Drafts always use straight legs. Review and edit the gates before saving.
- Select an approach and an airship to see **Live guidance**. Choose the active gate as the craft moves along the chart. **Inside gate** means the latest observation meets that gate's position and nose tolerances and any speed cap. The altitude profile shows gate heights along the approach, measured along curved legs.
- In **Navigation → Zones**, choose **＋ Zone** and pick the zone's centre on the map. The pick reads the sampled terrain height, which becomes the touchdown surface Y. Adjust X, Y and Z if needed, then set the radius, category, and optionally the preferred heading and a touchdown speed limit. The editor lists the approaches that use a zone.
- In **Navigation → Obstructions**, choose **＋ Obstruction**. For a **Cylinder**, pick its centre on the map and enter its radius. For a **Box**, choose **Pick corner 1** and then click the opposite corner. The first pick sets the floor from the terrain height and the ceiling 16 blocks above it. Edit the floor, ceiling and warning buffer. An empty buffer uses the default of 4 blocks.

### Edit on the map

With the management link, you can move waypoints, approach gates, landing zones and obstructions directly on the map, in 2D and 3D.

- **Select, then drag.** Click or tap an item to select it. Its details open in **Navigation**, and only the selected item shows handles: a round handle to move it, a square on the edge of a landing zone or cylinder for its radius, and a square at each corner of a box. Drag a handle to edit. A drag that starts anywhere else pans or orbits as usual, and two fingers still pinch and twist. Press **Esc** or choose **Deselect** to clear the selection. The view-only link can select and inspect items but shows no handles and saves nothing.
- **Height.** New items still start on the terrain. To set the height, Shift+drag the round handle in either view, or in 3D drag the ◆ grip above the item. An obstruction's grip moves only its ceiling, and Shift+drag moves its floor and ceiling together. The drawer and the drag readout show the absolute Y and the height above the sampled ground, or **ground unknown** where no terrain is sampled. Moving an item sideways keeps its Y, except a landing zone, whose touchdown surface follows the terrain under its centre. Where that ground is unknown, the zone keeps its Y. An obstruction keeps its floor and ceiling.
- **Snapping.** Positions and radii snap to whole blocks. Hold **Alt** while dragging for 0.1-block steps. The readout shows **Snap 1 b** or **Free (Alt)**.
- **Keys.** With an item selected, the arrow keys move it 1 block, or 10 with Shift, along the world axis that points most nearly the same way on screen, so they follow a turned 3D camera. **Page Up** and **Page Down** change its height by 1 block, or 10 with Shift. With nothing selected, the keys pan and zoom as before. There is no keyboard delete.
- **Readouts.** While a selected item can be edited, the readout beside the coordinates shows X and Z under the pointer and the ground Y there. In 3D the pointer reads the terrain point under it. During a drag the readout shows X, Y and Z, the height above ground and, for a gate or a fix with a route point before it, the course and distance from that point.
- **Saving.** A drag saves when you let go, as one request. Key presses in a row save together about half a second after the last one. Keys pressed while the last change is still saving count too, and save after it. If the server refuses, the item returns to where it was saved, any changes made on top of the refused one are dropped, and the drawer shows the reason, for example `Approach changed. Reload its current revision.`
- **Undo.** Press Ctrl+Z (⌘Z on a Mac) to undo the last map edit by saving the previous state, and Ctrl+Shift+Z or Ctrl+Y to redo it. Undo is refused, with a message, if someone else has saved the item since your edit. A waypoint has no revision, so the browser compares the waypoint as it last loaded it; a change it hasn't loaded yet isn't detected.
- **Open forms.** While the form for a new or edited item is open, its handles and keys change the form instead, and the form's **Save** keeps the change. Ctrl+Z steps back through those changes.

Routes stay buildable as their points move:

- A point that starts or ends an arc slides along that arc's circle, shown dashed, so the arc keeps matching radii. Its position is kept to 0.001 block instead of snapping. This applies to approach gates, to a landing zone where a SID's first leg is an arc, and to waypoints that SIDs, STARs or approaches use as fixes. A point on arcs around two different centres moves only up and down, and the drawer names the routes that hold it. In the approach form, an arc built **From radius** follows its gates and doesn't hold them. The server still checks every save.
- A gate that follows a fix: its round handle moves the fix's waypoint, and with it every route that uses the fix. The readout names the fix and those routes. Shift+drag or the 3D grip changes the gate's own Y.

Build airfields and routes from the map:

- While the airfield form is open, click a landing zone on the map to tick or untick it. A zone that belongs to another airfield is refused with that airfield's name. The selected or edited airfield's landing zones are drawn emphasised.
- While a SID or STAR point or an approach gate is being edited, click a saved waypoint on the map to make it that point's or gate's fix.

### Edit curved legs

Each gate after the first has an **Incoming leg**: **Straight**, **Arc left** or **Arc right**. An arc's **Centre** comes from one of three sources:

- **From radius:** enter a radius. The editor computes the centre that joins the previous gate and this gate in the chosen turn direction. It uses the shorter arc, of 180° or less. Select **Long way round** for the longer arc. The radius must be at least half the horizontal distance between the gates. The centre follows when either gate moves.
- **Landing zone:** the arc shares the approach's landing zone centre. Choosing it moves the gate along the line from the zone centre onto the circle through the previous gate, so both gates are the same distance from the centre. A gate picked on the map snaps onto the same circle. **Snap gate to zone circle** repeats the snap after you move either gate.
- **Fixed point:** an explicit centre X and Z. An arc created through the API opens this way unless it is centred on the approach's landing zone, so saving it keeps its centre exactly.

Below the fields, the editor summarizes the leg's radius, turn and length, or explains why the arc can't be built. It applies the same [radius and sweep rules](#curved-legs) as the server, marks gates with a problem in the gate list, and won't save until each leg can be built. Saving keeps every arc and the landing zone. A request the server rejects shows its reason as written, for example `The landing zone does not exist in this dimension.`

### Airfields, SIDs and STARs

An airfield groups landing zones with the departures (SIDs), arrivals (STARs) and approaches that serve them. SIDs and STARs run between fixes. A fix is a saved waypoint that routes share, so moving the waypoint moves every route that uses it. [API reference](#airfields) · [Design record](decisions/0016-airfields-sids-stars-and-charts.md)

- In **Navigation → Airfields**, choose **＋ Airfield**. Enter a name and, optionally, an ident of 2 to 8 capital letters or digits, such as `SKY1`, for chart titles. Tick the airfield's landing zones. A zone belongs to at most one airfield, so a zone that another airfield lists shows that airfield's name and can't be ticked.
- Select an airfield to see its landing zones, SIDs, STARs and the approaches that name it. Choose **＋ SID** or **＋ STAR** to add a procedure there. Select a SID or STAR to list its points with their constraints, nominal altitude and distance along the route. A STAR also shows the approaches it feeds. Choose **Chart** for a [printable chart](#print-or-save-a-chart).
- To link an approach to an airfield, edit the approach and choose its **Airfield**. Its landing zone must then be one of the airfield's zones.
- A gate can follow a fix. Select the gate, then choose its **Fix**. The gate's X and Z then come from that waypoint, now and whenever the waypoint moves. The gate keeps its own Y, nose direction and tolerances. The gate list marks it with ◇ and the fix's name.
- A STAR feeds an approach at the same airfield whose first gate follows the STAR's last fix. The approach then shows **Fed by** and the STAR's name.
- A waypoint that a route uses shows **Fix for** and the routes. It can't be deleted while they use it, and the server refuses a move that would break one, such as an arc whose radii no longer match. Renaming it and changing its category or Y are always allowed.

The **SIDs and STARs** layer draws SIDs as solid pink lines and STARs as dashed violet lines, with chevrons in the direction of flight. Fixes are triangles, named once they are far enough apart on screen. Constraint labels appear as you zoom in. Selecting an airfield dims other airfields' procedures. Selecting a SID or STAR highlights it and labels all of its fixes. Click a chevron to select its procedure, or a fix to select its waypoint. In 3D, a dotted line joins a fix to the route's nominal altitude there when the two differ.

### Edit SIDs and STARs

A SID starts at its airfield's **Departure zone**, at the zone's centre on the touchdown surface, and needs 1 to 31 points. A STAR needs 2 to 32 points. The points are fixes in flight order.

1. Enter a **Name**, choose the **Kind** and **Airfield**, and for a SID the **Departure zone**, one of the airfield's landing zones.
2. Select a point in the list to edit it. **＋ Point** adds a point at the end. Use **↑** and **↓** to reorder points and **Remove point** to delete one.
3. Choose the point's **Fix** from the saved waypoints. To add one, choose **＋ New fix**, click its position on the map or type X, Y and Z, name it, and choose **Save fix**. The new waypoint is saved at once in the Waypoint category, even if you then cancel the procedure.
4. Every SID point, and each STAR point after the first, has an **Incoming leg** with the [curved leg](#edit-curved-legs) shapes and centres. A SID's first leg starts at its zone's centre, and **Departure zone** centres an arc on that zone. The editor never moves a fix to fit an arc, because other routes may share it. Choose a radius or centre that fits both ends.
5. Set the optional constraints. The map and the point list label them as follows.

| Fields | Label | Meaning |
| --- | --- | --- |
| **Min altitude** only | `≥ 120` | At or above |
| **Max altitude** only | `≤ 150` | At or below |
| Both | `100–150` | Between |
| Both equal | `120` | At |
| **Max speed (b/s)** | `≤ 20 b/s` | At or below, from 0 to 1,024 blocks per second |

The minimum must not be above the maximum. A point's nominal altitude is its fix's Y moved into the window. The editor shows it as **Nominal Y**, and the route's altitude changes linearly between nominal altitudes. Constraints are reference data: nothing checks a craft against them in flight.

Consecutive points must be at least 1 block apart horizontally. For a SID, this includes its zone's centre and first fix. The editor applies the [server's rules](#sids-and-stars) while you edit. It marks points with a problem with ⚠, lists each problem above **Save**, and saves only when there are none. A request the server refuses shows its reason as written. If someone else saved the procedure first, the reason is `Procedure changed. Reload its current revision.` Cancel and open the procedure again.

To delete a SID or STAR, choose **Edit** and then **Delete**. An airfield can't be deleted while a SID, STAR or approach names it. The refusal names those routes.

### Live guidance and conflicts

On an arc, **Live guidance** shows the turn and radius, the **Track to hold** at the craft's projected point, and the distance and angle remaining. On a straight leg it shows the course and the distance remaining. When the approach names a landing zone, it adds whether the craft is inside the zone, its height above the touchdown surface, and whether its speed is within the zone's touchdown limit.

Predicted obstruction conflicts appear as a warning above the guidance with the time until entry, or **Inside** when the craft is already within a buffer. With an approach selected, the warning uses the conflicts in guidance. Without one, the map checks [hazards](#obstructions) for the selected airship while the dimension has obstructions. The warning and conflict marks disappear when telemetry is missing or stale, as the guidance metrics do. A screen reader hears a short announcement only when the set of conflicting obstructions changes.

**Bow offset** calibrates the nose from the craft's local positive Z axis. Headings run clockwise from north. East is 90°, south 180°, and west 270°. If Observatory shows the nose 90° counterclockwise from the actual bow, enter +90°. The browser uses the craft's physics pivot as its reference point. The API also supports a point offset from that pivot.

### Print or save a chart

Select an approach in **Navigation → Approaches**, or a SID or STAR in **Navigation → Airfields**, and choose **Chart**. Both map links can open charts. If the server can't provide a chart for a route, the viewer says so. [Design record](decisions/0016-airfields-sids-stars-and-charts.md)

A chart is one landscape page with:

- A north-up plan view with a scale bar, a north arrow and grid values in blocks. Each leg shows its course and length. Courses are degrees clockwise from north, and north is written 360°. An arc is marked **R** or **L** with its course at the start and end.
- Each fix or gate with its limits. `≥ 120` means at or above 120, `≤ 150` at or below, `100–150` between, and `120` at exactly that altitude. `≤ 20 b/s` is a speed limit.
- A SID's departure zone, or an approach's landing zone and each gate's nose heading. The airfield's other landing zones are drawn too.
- How routes join: a STAR lists the approaches it continues to. An approach names the fix each gate uses and the STARs that feed it.
- Obstructions in view, hatched, with their warning buffers dashed.
- A vertical profile of altitude against distance along the route. An approach shows each gate's altitude ± its vertical tolerance.
- A route table, notes and a legend. If the airfield, zones, obstructions, fixes or STARs can't be loaded, a note says so.

The limits on a chart are reference data. Observatory doesn't check a craft against them in flight.

Choose **Print** to print only the chart. It fits one landscape A4 or Letter page. Choose **Save SVG** to download it as a standalone file named from the airfield, route and revision, for example `sky1-sid-north-one-r3.svg`. Press Esc or **×** to return to the map.

## Read the chart in Minecraft

Open **Navigation** from the Observatory panel or enter `/observatory navigation`. **Approaches** lists charts for the current dimension. Select one and use **Previous** or **Next gate** to change the active gate. **Pins** lists up to the 128 closest shared waypoints and temporary contacts. **Zones** lists up to the 64 closest landing zones, with their centre, radius, category and preferred heading. You can also bind **Open navigation** and **Select next approach gate** in Minecraft's Controls menu.

Change **HUD off** to **Radar** for the built-in north-up view. It covers 128 blocks from your position in each direction and shows:

- Nearby pins and the active gate.
- Every leg of the selected approach, with the active gate's incoming leg brighter. Curved legs are drawn in 3° steps.
- Landing zone circles. The selected approach's zone uses the gate colour.
- Footprints of up to 128 nearby obstructions, with a fainter outline at their warning buffer.

The gate card shows its planned altitude and nose heading, along with horizontal distance from your character. The browser displays measured deviation for a selected craft.

With a JourneyMap build that includes its 2.0.0 API, choose **JourneyMap** to see these overlays on its maps. JourneyMap shows the active gate's incoming leg and the final leg, each limited to its last 512 blocks, along with landing zones and obstruction footprints. Singleplayer uses the integrated server. On a dedicated server, navigation uses Observatory's existing inspection permissions. The singleplayer owner, operators with permission level 2 or higher, and players granted access through `inspection.allowNonOperators` can view charts and pins. You can use the in-game display while the browser map is stopped. The client and server need the same navigation protocol, so install the same Observatory build on both.

## HTTP API

Use the same loopback address as the [browser map](WORLD_MAP.md#connect-to-a-dedicated-server-remotely). Send credentials in the `Authorization: Bearer …` header. Successful JSON responses include `schemaVersion: 1` and a save-local `worldId`. Use the `X-Observatory-Run` response header to distinguish listener sessions. Use `ETag` on the list and geometry endpoints for conditional polling.

| Request | Scope | Parameters or result |
| --- | --- | --- |
| `GET /api/v1/markers` | Read | Required `dimension`, resolved `markers` |
| `PUT /api/v1/markers/{id}` | Manage or publisher | Marker definition, returns saved or temporary entry |
| `DELETE /api/v1/markers/{id}` | Manage or publisher | Removes the entry owned by the credential. Management can use `?source=<id>` to remove a publisher's marker. |
| `GET /api/v1/approaches` | Read | Required `dimension`, saved `approaches` with gates |
| `GET /api/v1/approaches/{id}` | Read | A saved approach and its revision |
| `PUT /api/v1/approaches/{id}` | Manage | `name`, `dimension`, `gates`, `expectedRevision`, optional `landingZoneId` and `airfieldId` |
| `DELETE /api/v1/approaches/{id}` | Manage | Required `expectedRevision` query parameter |
| `GET /api/v1/approaches/draft` | Read | Required `airshipId`, optional `bowOffsetDegrees` |
| `GET /api/v1/approaches/{id}/guidance` | Read | Required `airshipId`, optional `gate`, `bowOffsetDegrees`, reference offset and `lookaheadSeconds` |
| `GET /api/v1/approaches/{id}/geometry` | Read | Optional `spacing`. Leg parameters and a densified `path`. |
| `GET /api/v1/zones` | Read | Required `dimension`, saved `zones` |
| `GET`, `PUT`, `DELETE /api/v1/zones/{id}` | Read for GET, Manage otherwise | One landing zone. PUT and DELETE follow the approach revision rules. |
| `GET /api/v1/obstructions` | Read | Required `dimension`, saved `obstructions` |
| `GET`, `PUT`, `DELETE /api/v1/obstructions/{id}` | Read for GET, Manage otherwise | One obstruction. PUT and DELETE follow the approach revision rules. |
| `GET /api/v1/airships/{id}/hazards` | Read | Optional `lookaheadSeconds` and reference offset. Predicted conflicts without an approach. |
| `GET /api/v1/fixes` | Read | Required `dimension`. Saved waypoints with the procedures and approaches that use them. See [Fixes](#fixes). |
| `GET /api/v1/airfields` | Read | Required `dimension`, saved `airfields` |
| `GET`, `PUT`, `DELETE /api/v1/airfields/{id}` | Read for GET, Manage otherwise | One [airfield](#airfields). PUT and DELETE follow the approach revision rules. |
| `GET /api/v1/procedures` | Read | Required `dimension`, optional `airfieldId` and `kind` (`sid` or `star`). Resolved `procedures`. |
| `GET`, `PUT`, `DELETE /api/v1/procedures/{id}` | Read for GET, Manage otherwise | One resolved [SID or STAR](#sids-and-stars). PUT and DELETE follow the approach revision rules. |
| `GET /api/v1/procedures/{id}/geometry` | Read | Optional `spacing`. Route points, leg parameters and a densified `path`. See [Procedure geometry](#procedure-geometry). |

**Read** accepts the regular map key, the [telemetry token](AIRSHIP_TELEMETRY.md#connect-a-desktop-or-web-integration), or the management key. **Manage** uses the private bearer from the `manage` fragment parameter of the management link. It can write markers under the `manual` source. **Publisher** credentials can write only their own source's markers. Configure publishers on the Minecraft host by setting `OBSERVATORY_MARKER_PUBLISHERS` to a JSON object mapping lowercase source IDs to distinct random 32–128 character Base64URL tokens. Keep these tokens separate from the map, telemetry, and management credentials. Use `Content-Type: application/json` for writes and a namespaced resource ID such as `minecraft:overworld` for `dimension`.

PUT bodies use a fixed length of up to 32 KiB. They must contain exactly the documented fields. Optional fields may be omitted or `null`. Numbers must be JSON numbers, not strings. Successful DELETE requests return `204`. The [CC: Tweaked example](../examples/computercraft/README.md) reads guidance and publishes an expiring contact with separate keys.

### Publish a marker

Send `label`, `category`, `dimension`, and numeric `x`, `y`, `z` for an absolute marker. The ID and source each allow up to 64 lowercase letters, digits, underscores, or hyphens and start with a letter or digit. Categories use the same syntax with a 32-character limit. Waypoint labels support up to 64 Unicode code points. The marker identity is `(source, id)` within the save.

Add `ttlSeconds` (1–86,400) for a temporary contact. Its response includes an `expiresAt` timestamp in Unix milliseconds. For a contact that follows an airship, send `airshipId`, `ttlSeconds` and optional craft-local `offsetX`, `offsetY`, and `offsetZ` in blocks. Use the craft UUID from telemetry and choose its parent dimension. The read feed resolves the offset from the current craft pose and omits expired contacts and attachments without a recent matching pose. Temporary contacts disappear at restart. Persistent waypoints survive in the save's `observatory-map/markers-v1.json`.

The save holds up to 512 permanent and 256 temporary markers. Each source can hold up to 128 temporary markers.

### Save an approach and request guidance

Approach IDs start with an alphanumeric character and use up to 64 alphanumerics, underscores, or hyphens. The ID `draft` is reserved. Send `expectedRevision: 0` to create, and send the returned revision to edit or delete. Repeating an identical PUT keeps the revision. A save holds up to 128 approaches.

`409` responses carry a plain-text reason. `Approach changed. Reload its current revision.` means another write came first. Landing zones and obstructions use the same wording with their own names. The remaining reasons concern [landing zone references](#landing-zones).

| Gate field | Value |
| --- | --- |
| `name` | Single-line label of 1–48 Unicode code points |
| `x`, `y`, `z` | Numeric block coordinates in the parent dimension. A fix gate may omit `x` and `z`. The fix's position replaces any values sent. |
| `headingDegrees` | Compass heading normalized to the range from 0° up to 360° |
| `horizontalTolerance`, `verticalTolerance` | X/Z radius and absolute Y tolerance in blocks, from 0.125 to 1,024 |
| `headingToleranceDegrees` | Absolute heading tolerance from 0° to 180° |
| `maxSpeed` | Optional 3D speed cap from 0 to 1,024 blocks per second |
| `leg` | Optional incoming leg from the previous gate. See [Curved legs](#curved-legs). |
| `fixId` | Optional [fix](#fixes). The gate's X and Z then come from that waypoint whenever the approach is read. The gate keeps its own Y and other fields. |

An approach may also name an optional `airfieldId`. See [Airfields](#airfields).

`gate` is the zero-based gate index and defaults to 0. To use a calibrated position on the craft, supply all three query parameters `offsetX`, `offsetY`, `offsetZ`. They describe a craft-local offset vector up to 1,024 blocks long. Guidance returns the rotated reference `position` and the original `pivotPosition`. With a reference offset, speed and ground track reflect motion of the calibrated point when both velocity observations are available.

| Guidance field | Meaning |
| --- | --- |
| `crossTrack` | Horizontal displacement from the incoming course. Positive means right of course. |
| `altitudeError` | Observed Y minus the active gate's Y. Positive means high. |
| `pathAltitude`, `verticalPathError` | Chart Y at the observed horizontal position projected onto the incoming leg, and observed Y minus that chart Y. The leg's endpoints bound the interpolation. Entry and vertical-only legs use the active gate's Y. |
| `courseDegrees` | Compass direction of the incoming leg. Entry uses the gate heading. Vertical-only legs have no horizontal course. On an arc, the course on arrival at the gate. |
| `legType` | `entry` for gate 0, which has no incoming leg. Otherwise `straight` or `arc`. |
| `desiredTrackDegrees` | The track to make good at the projected point: the course on straight legs and entry, the tangent on an arc. |
| `alongTrackRemaining` | Horizontal distance along the incoming leg from the projected point to the gate. Absent for entry. |
| `arc` | On an arc leg: `turn`, `centerX`, `centerZ`, `radius`, `startBearingDegrees`, `sweepDegrees`, and the reference point's `distanceFromCenter` and `progressDegrees` from the start. |
| `landingZone` | When the approach names a zone: `id`, `horizontalDistance` from its centre, `inside`, `heightAboveSurface`, and `withinTouchdownSpeed` when a cap and a speed are both known. |
| `lookaheadSeconds`, `conflicts`, `conflictsTruncated` | Predicted [obstruction conflicts](#obstructions) in the approach's dimension. |
| `noseHeadingDegrees`, `headingErrorDegrees` | Observed bow direction and shortest turn to the gate's desired heading. Positive correction is clockwise. |
| `groundTrackDegrees` | Direction of observed horizontal movement, available above 0.05 blocks per second. |
| `distanceToGate`, `horizontalDistance` | 3D and horizontal distances from the reference point to the gate. |
| `gateIndex`, `gateCount`, `nextGate` | Selected zero-based gate, total count, and the active gate's definition. |
| `status`, `withinGate` | `ready` means guidance has a current pose. `withinGate` also requires known observations that satisfy all configured tolerances. |

Bind a consumer to the configured origin, `X-Observatory-Run`, `worldId`, `dimension`, `approachId`, `revision`, and `airshipId`. A copy of a save retains its original `worldId`. Sample age and ordering come from `sampledAt` and `sequence`. Missing pose data returns `telemetry_unavailable`, `airship_unavailable`, or `reference_unavailable`. Older samples return `stale` after two seconds. A craft reported in another dimension returns `wrong_dimension`. Without a `ready` status, position-dependent fields, `landingZone` and `conflicts` are absent. Guidance reads leave game state, flight controls and gate selection alone.

To ask a craft's own controller to fly a chart, send the `flight.goto`, `flight.approach` or `flight.land` intent through the [ship control relay](SHIP_CONTROL.md#standard-flight-intents). Its waypoint, approach, gate and landing zone references must exist in the craft's current dimension.

### Curved legs

A gate's optional `leg` describes how the craft reaches it from the previous gate. Gate 0 has no incoming leg. An absent leg, `null`, or `{"type": "straight"}` is a straight leg. The API returns straight legs without a `leg` field.

```json
{"type": "arc", "turn": "right", "centerX": 0, "centerZ": 0}
```

- **Turn:** seen from above. `right` is clockwise, which increases the compass heading. `left` is counterclockwise.
- **Centre:** stored explicitly, so an arc can share a landing zone's centre.
- **Radius:** the previous gate and this gate must each be 1 to 4,096 blocks from the centre horizontally. Their distances may differ by at most the larger of 0.5 blocks and 1% of the previous gate's distance. The arc's radius is their mean.
- **Sweep:** from the previous gate's bearing to this gate's bearing in the turn direction. It must be more than 0° and less than 360°, so an arc can wrap more than halfway around.
- **Altitude:** changes linearly with horizontal distance along the arc.

Guidance projects the reference point onto the arc and clamps the projection to the nearer end. `desiredTrackDegrees` is the tangent there. `crossTrack` is positive right of track: radius minus distance from the centre on a right turn, and distance minus radius on a left turn. Within 1 block of the centre, `crossTrack` and `desiredTrackDegrees` are absent.

### Landing zones

A landing zone is a circle on a touchdown surface. Its ID uses the approach ID syntax, and `draft` is allowed. A save holds up to 256 zones in `observatory-map/zones-v1.json`.

| Zone field | Value |
| --- | --- |
| `name` | Single-line label of 1–48 Unicode code points |
| `category` | Lowercase identifier of up to 32 characters, as for markers |
| `dimension` | Namespaced dimension ID |
| `x`, `y`, `z` | Centre, with `y` as the touchdown surface |
| `radius` | 0.5 to 1,024 blocks |
| `headingDegrees` | Optional preferred final heading |
| `maxTouchdownSpeed` | Optional 3D speed cap from 0 to 1,024 blocks per second |

An approach's `landingZoneId` must name a zone in the approach's dimension. Otherwise the PUT returns `409` with `The landing zone does not exist in this dimension.` A zone that an approach names can't be deleted or moved to another dimension. Those requests return `409` with `An approach uses this landing zone.` Other edits to the zone are allowed, and guidance uses the current zone.

### Obstructions

An obstruction is a pilot-drawn, axis-aligned reference volume. It isn't terrain detection, and a clear prediction doesn't prove the space is empty. Its ID uses the approach ID syntax. A save holds up to 512 obstructions in `observatory-map/obstructions-v1.json`.

| Obstruction field | Value |
| --- | --- |
| `name` | Single-line label of 1–48 Unicode code points |
| `dimension` | Namespaced dimension ID |
| `buffer` | Optional warning margin of 0 to 256 blocks. Defaults to 4. |
| `shape` | `{"type": "cylinder", "x", "z", "radius", "minY", "maxY"}` with a radius of 0.5 to 4,096 blocks, or `{"type": "box", "minX", "minY", "minZ", "maxX", "maxY", "maxZ"}` |

Each axis spans at most 8,192 blocks, and each minimum must not exceed its maximum.

Conflict prediction inflates each shape by its buffer on every side. It extrapolates the reference point along its observed velocity for `lookaheadSeconds`, from 1 to 120 and 15 by default. The extrapolation is linear, so turns and accelerations aren't modelled. Each conflict reports:

- `obstructionId` and `name`.
- `inside`: whether the reference point is already within the buffered volume.
- `secondsToEntry`: time until the reference point enters that volume. It's 0 when already inside.
- `entry`: the predicted entry point. It's the current position when already inside.

Without a velocity, only obstructions the craft is already inside are reported. Conflicts are sorted by entry time, then ID. At most 16 are returned, and `conflictsTruncated` reports whether more were found.

`GET /api/v1/airships/{id}/hazards` uses the lowercase craft UUID from telemetry. It checks obstructions in the craft's current dimension without an approach. Its response has `status` with the guidance values except `wrong_dimension`, the craft's `dimension`, `sampledAt`, `sequence`, the reference `position`, `pivotPosition` and `velocity`, `lookaheadSeconds`, `conflicts` and `conflictsTruncated`.

### Reference geometry

`GET /api/v1/approaches/{id}/geometry` returns the exact shape that guidance uses, for the browser tunnel and external tools. `spacing` is the horizontal distance between path points, from 0.5 to 64 blocks and 4 by default. The path holds at most 4,096 points. For a longer route, the response's `spacing` is coarser than `requestedSpacing`. The response also carries `approachId`, `revision`, `dimension` and the route's total horizontal `length`.

Each entry in `legs` describes the leg that reaches gate `gate`:

- `type`, `start` and `end` as `x`, `y`, `z`, and its horizontal `length`.
- `startCourseDegrees` and `endCourseDegrees`, absent for a vertical-only leg.
- For an arc: `turn`, `centerX`, `centerZ`, `radius`, `startBearingDegrees` from the centre, and `sweepDegrees`.

Each `path` point has `x`, `y`, `z`, cumulative horizontal `distance` from gate 0, `courseDegrees`, and `leg`, the gate that its leg reaches. Points are evenly spaced along each leg, and each gate appears once. An arc's interior points lie on its radius, and its end points are the gates. A vertical-only leg adds only its end point.

### Fixes

A fix is a saved waypoint: a marker from the `manual` source with absolute coordinates, no `ttlSeconds` and no airship. Its ID is the marker ID and its name is the marker label. SIDs, STARs and approach gates name fixes by ID and read the fix's current X and Z, so moving the waypoint moves every route that uses it. The waypoint's Y is the fix's height. A procedure point's altitude window and an approach gate's own Y are separate from it. [Design record](decisions/0016-airfields-sids-stars-and-charts.md)

A waypoint that a route uses is protected. The marker request returns `409` with a reason that names the first route using it: SIDs first, then STARs, then approaches, each by name.

| Request | Reason |
| --- | --- |
| DELETE, or a PUT that adds `ttlSeconds` or an airship | `The SID "North One departure" uses this waypoint.` |
| PUT to another dimension | `The SID "North One departure" uses this waypoint in its current dimension.` |
| PUT that moves it so a route can't be built, for example an arc whose radii no longer match | `Moving this waypoint would break the approach "Final".` |

A move that keeps every route buildable is saved. The routes keep their revisions, and their responses and `ETag` values change. Renaming the waypoint, changing its category and changing its Y are always allowed.

`GET /api/v1/fixes?dimension=` lists the dimension's saved waypoints by name, with every route that uses each one:

```json
{"schemaVersion": 1, "worldId": "…", "dimension": "minecraft:overworld", "fixes": [
  {"id": "north", "name": "North", "category": "fix", "x": 0, "y": 100, "z": -40,
   "usedBy": [{"kind": "sid", "id": "north-one", "name": "North One departure"},
              {"kind": "approach", "id": "final", "name": "Final"}]}]}
```

`kind` is `sid`, `star` or `approach`. An unused waypoint has an empty `usedBy`.

### Airfields

An airfield groups landing zones and the procedures and approaches that serve them. Its ID uses the landing zone ID syntax. A save holds up to 64 airfields in `observatory-map/airfields-v1.json`.

| Airfield field | Value |
| --- | --- |
| `name` | Single-line label of 1–48 Unicode code points |
| `ident` | Optional chart identifier of 2–8 characters from `A`–`Z` and `0`–`9`, such as `SKY1` |
| `dimension` | Namespaced dimension ID |
| `landingZoneIds` | 0–32 landing zone IDs in the same dimension, each listed once. A zone belongs to at most one airfield. |

Responses add `id` and `revision`. Writes return `409` with these reasons:

| Change | Reason |
| --- | --- |
| A listed zone is missing or in another dimension | `The landing zone "pad" does not exist in this dimension.` |
| Another airfield lists the zone | `The landing zone "pad" belongs to the airfield "Sky harbor".` |
| Removing the zone that a SID departs from | `The SID "North One departure" departs from the landing zone "pad".` |
| Removing the zone that one of its approaches lands on | `The approach "Final" lands on the landing zone "pad".` |
| Deleting it, or changing its dimension, while a procedure or approach names it | `The SID "North One departure" uses this airfield.` |

An approach's optional `airfieldId` must name an airfield in its dimension, or the PUT returns `409` with `The airfield does not exist in this dimension.` When the approach also names a landing zone, the airfield must list it: `The landing zone does not belong to this airfield.`

A landing zone that an airfield lists, or that a SID departs from, can't be deleted or moved to another dimension. Those requests return `409` with `The airfield "Sky harbor" lists this landing zone.` or `The SID "North One departure" departs from this landing zone.` A zone that an approach names keeps its existing reason. Moving a zone must leave every SID that departs from it buildable, or the PUT returns `409` with `Moving this landing zone would break the SID "North One departure".`

### SIDs and STARs

A procedure is a standard departure (SID) or arrival (STAR) built from fixes. Its ID uses the landing zone ID syntax. A save holds up to 256 procedures in `observatory-map/procedures-v1.json`.

```json
{"name": "North One departure", "kind": "sid", "airfieldId": "field", "dimension": "minecraft:overworld",
 "zoneId": "pad", "expectedRevision": 0, "points": [
   {"fixId": "north", "minAltitude": 80, "maxAltitude": 95},
   {"fixId": "east", "leg": {"type": "arc", "turn": "right", "centerX": 0, "centerZ": 0},
    "minAltitude": 110, "maxSpeed": 20}]}
```

| Procedure field | Value |
| --- | --- |
| `name` | Single-line label of 1–64 Unicode code points |
| `kind` | `sid` or `star` |
| `airfieldId` | An airfield in the same dimension |
| `dimension` | Namespaced dimension ID |
| `zoneId` | SID only: the departure landing zone, which the airfield must list. A STAR has none. |
| `points` | Fixes in flight order: 1–31 for a SID, 2–32 for a STAR |

| Point field | Value |
| --- | --- |
| `fixId` | A [fix](#fixes) in the procedure's dimension |
| `leg` | Optional incoming leg with the [curved leg](#curved-legs) rules, measured at the fixes' horizontal positions. A SID's first leg starts at its zone's centre. A STAR's first point has no incoming leg. |
| `minAltitude`, `maxAltitude` | Optional altitude window in blocks. Only a minimum means at or above, only a maximum at or below, and both mean between. Equal values mean at that altitude. `minAltitude` must not exceed `maxAltitude`. |
| `maxSpeed` | Optional speed limit of 0–1,024 blocks per second, at or below |

Consecutive route points, counting a SID's zone centre as the first, must be at least 1 block apart horizontally. A route that can't be built returns `400`. A missing airfield, zone or fix returns `409` with a reason such as `The waypoint "east" does not exist in this dimension.` or `The landing zone does not belong to this airfield.`

Responses resolve each point and add:

- `name`, `x`, `y` and `z` from the fix.
- `nominalAltitude`: the fix's Y moved into the point's window. The chart profile and the reference path use it.
- For a STAR, `feeds`: the `id` and `name` of every approach it feeds, possibly none. A STAR feeds an approach that names the same airfield and whose first gate uses the STAR's last fix. It's computed on each read, so there's no link to keep in step.

A damaged or hand-edited save can leave a procedure naming a missing waypoint or zone. Lists then leave it out, and its GET and geometry return `409`, for example `Procedure north-one at revision 3 names a waypoint or landing zone that is missing.` The revision still lets an editor replace or delete it. An approach gate whose fix is missing keeps the position it was last saved with.

### Procedure geometry

`GET /api/v1/procedures/{id}/geometry` follows the [approach geometry](#reference-geometry) `spacing` rules. It returns `procedureId`, `kind`, `revision`, `dimension`, `airfieldId`, `points`, `requestedSpacing`, `spacing`, `length`, `legs` and `path`. A SID adds its departure `zone` with `id`, `name`, `x`, `y`, `z` and `radius`. A STAR adds `feeds`.

- **`points`** are the route points. A SID's point 0 is its zone's centre, with `zoneId`, `name`, `x`, `y`, `z`, `nominalAltitude` on the touchdown surface and `distance` 0. The fixes follow, as in the procedure response, each with its cumulative horizontal `distance` along the route.
- **`legs`** have the approach leg shape. Each `gate` is the index in `points` of the point the leg reaches. `start` and `end` carry nominal altitudes.
- **`path`** has the approach path shape, and each point's `leg` indexes `points`. Altitude varies linearly with distance between nominal altitudes.

Constraints are reference data. Nothing checks a craft against them in flight yet.

### Storage and upgrades

Approaches live in `observatory-map/approaches-v3.json`. When a save has no version 3 file, the first load copies the approaches and revisions from `approaches-v2.json`, or from `approaches-v1.json` when no version 2 file exists. Later writes go only to version 3, and the older files are left untouched. An older Observatory build therefore keeps reading its own file and never rewrites fixes, airfields or curved legs away, but it doesn't see changes made by this build. A fix gate is saved with its `fixId` and the position it had when the approach was last saved.

Airfields and procedures live in `airfields-v1.json` and `procedures-v1.json`. Procedures store only fix and zone references, not positions. Fixes stay in `markers-v1.json`. A navigation file that can't be read is left as it is. Its records are unavailable, and writes to them fail until the file is repaired or removed.

## Use the Java SDK

On the logical server, retrieve `ObservatoryNavigation.forServer(server)` after startup. The returned API can list and edit approaches, landing zones, obstructions, airfields and procedures, publish source-owned markers, derive drafts, and calculate guidance, hazards and reference geometry against the active save. `ApproachNavigation` holds the same records and calculations for use without a server. Reads use immutable data. Writes to saved waypoints, approaches, zones, obstructions, airfields and procedures include disk I/O. The Java API and in-game display work with the browser listener stopped. [Java SDK setup](API.md#use-the-java-sdk)

For airfields, procedures and fixes:

- `airfields(dimension)` and `airfield(id)` read airfields. `putAirfield` takes an `AirfieldDefinition`, and `deleteAirfield` follows the revision rules.
- `procedures(dimension, airfieldId, kind)` and `procedure(id)` return resolved `Procedure` records. `putProcedure` takes a `ProcedureDefinition` with `ProcedurePoint` entries and returns the resolved procedure. `deleteProcedure` follows the revision rules.
- `procedureGeometry(id, spacing)` returns the route points, legs and path.
- `fixes(dimension)` returns each saved waypoint with its users.
- `putApproach` has an overload with an `airfieldId`, and a `Gate` takes an optional `fixId`.
- `putMarker` and `deleteMarker` on the `manual` source apply the [fix rules](#fixes). A refused change throws `IllegalStateException` with the same reason as the HTTP API.

`ProcedureNavigation` holds these records and the calculations for use without a server: `nominalAltitude`, `resolve`, `legs`, `geometry`, `feeds`, and `placeGates` for an approach's fix gates. Like `ApproachNavigation.geometry`, its paths come from `ApproachNavigation.referencePath`.
