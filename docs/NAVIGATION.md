---
title: Waypoints and airship approaches
status: living
updated: 2026-11-30
---

# Waypoints and airship approaches

Observatory saves waypoints and airship approach charts with each Minecraft world. A chart is an ordered list of gates that describes how to reach a dock, landing pad, or other destination. The browser shows the route in 2D and 3D. When Create Aeronautics and Sable provide a loaded craft's pose, Observatory can compare that pose with the selected gate and the approach's altitude profile.

## Use the browser chart

Open the map with `/observatory_map manage` to edit waypoints and approaches. The regular map link can view the same data. Both links can see routes and waypoints in the selected dimension. [Browser map access](WORLD_MAP.md#open-the-map)

- In **Navigation → Waypoints**, choose **＋ Waypoint** and pick a point on the map, or enter its X, Y and Z directly. Name the waypoint, choose a category, and save. Select a saved entry to center the map on it. Use the category filter to find docks, landing pads, entrances, or bases.
- In **Navigation → Approaches**, choose **＋ Approach** and give the route a name. Set each gate's position and desired nose direction. Use **Pick on map** and then adjust the Y field when the gate is above the terrain surface. Add and reorder gates for the entry, lineup, final, and dock. A route needs 2 to 32 gates.
- To start with an observed arrival, select an **Airship** and choose **Draft from flight**. The draft uses two to four positions from the latest uninterrupted part of the craft's retained trajectory, which covers about a minute at 20 TPS. It uses observed orientation where available and the recorded direction of travel otherwise. Review and edit the gates before saving.
- Select an approach and an airship to see **Live guidance**. Choose the active gate as the craft moves along the chart. **Inside gate** means the latest observation meets that gate's position and nose tolerances and any speed cap. The altitude profile shows gate heights along the approach.

**Bow offset** calibrates the nose from the craft's local positive Z axis. Headings run clockwise from north. East is 90°, south 180°, and west 270°. If Observatory shows the nose 90° counterclockwise from the actual bow, enter +90°. The browser uses the craft's physics pivot as its reference point. The API also supports a point offset from that pivot.

## Read the chart in Minecraft

Open **Navigation** from the Observatory panel or enter `/observatory navigation`. **Approaches** lists charts for the current dimension. Select one and use **Previous** or **Next gate** to change the active gate. **Pins** lists up to the 128 closest shared waypoints and temporary contacts. You can also bind **Open navigation** and **Select next approach gate** in Minecraft's Controls menu.

Change **HUD off** to **Radar** for the built-in north-up view. It shows nearby pins, the active gate and the final approach leg within 128 blocks of your position in each direction. The gate card shows its planned altitude and nose heading, along with horizontal distance from your character. The browser displays measured deviation for a selected craft.

With a JourneyMap build that includes its 2.0.0 API, choose **JourneyMap** to see these overlays on its maps. Long final legs display the last 512 blocks there. Singleplayer uses the integrated server. On a dedicated server, navigation uses Observatory's existing inspection permissions. The singleplayer owner, operators with permission level 2 or higher, and players granted access through `inspection.allowNonOperators` can view charts and pins. You can use the in-game display while the browser map is stopped.

## HTTP API

Use the same loopback address as the [browser map](WORLD_MAP.md#connect-to-a-dedicated-server-remotely). Send credentials in the `Authorization: Bearer …` header. Successful JSON responses include `schemaVersion: 1` and a save-local `worldId`. Use the `X-Observatory-Run` response header to distinguish listener sessions and `ETag` on the list endpoints for conditional polling.

| Request | Scope | Parameters or result |
| --- | --- | --- |
| `GET /api/v1/markers` | Read | Required `dimension`, resolved `markers` |
| `PUT /api/v1/markers/{id}` | Manage or publisher | Marker definition, returns saved or temporary entry |
| `DELETE /api/v1/markers/{id}` | Manage or publisher | Removes the entry owned by the credential. Management can use `?source=<id>` to remove a publisher's marker. |
| `GET /api/v1/approaches` | Read | Required `dimension`, saved `approaches` with gates |
| `GET /api/v1/approaches/{id}` | Read | A saved approach and its revision |
| `PUT /api/v1/approaches/{id}` | Manage | `name`, `dimension`, `gates`, `expectedRevision` |
| `DELETE /api/v1/approaches/{id}` | Manage | Required `expectedRevision` query parameter |
| `GET /api/v1/approaches/draft` | Read | Required `airshipId`, optional `bowOffsetDegrees` |
| `GET /api/v1/approaches/{id}/guidance` | Read | Required `airshipId`, optional `gate`, `bowOffsetDegrees`, and reference offset |

**Read** accepts the regular map key, the [telemetry token](AIRSHIP_TELEMETRY.md#connect-a-desktop-or-web-integration), or the management key. **Manage** uses the private bearer from the `manage` fragment parameter of the management link. It can write markers under the `manual` source. **Publisher** credentials can write only their own source's markers. Configure publishers on the Minecraft host by setting `OBSERVATORY_MARKER_PUBLISHERS` to a JSON object mapping lowercase source IDs to distinct random 32–128 character Base64URL tokens. Keep these tokens separate from the map, telemetry, and management credentials. Use `Content-Type: application/json` for writes and a namespaced resource ID such as `minecraft:overworld` for `dimension`.

PUT bodies use a fixed length of up to 32 KiB. Successful DELETE requests return `204`. The [CC: Tweaked example](../examples/computercraft/README.md) reads guidance and publishes an expiring contact with separate keys.

### Publish a marker

Send `label`, `category`, `dimension`, and numeric `x`, `y`, `z` for an absolute marker. The ID and source each allow up to 64 lowercase letters, digits, underscores, or hyphens and start with a letter or digit. Categories use the same syntax with a 32-character limit. Waypoint labels support up to 64 Unicode code points. The marker identity is `(source, id)` within the save.

Add `ttlSeconds` (1–86,400) for a temporary contact. Its response includes an `expiresAt` timestamp in Unix milliseconds. For a contact that follows an airship, send `airshipId`, `ttlSeconds` and optional craft-local `offsetX`, `offsetY`, and `offsetZ` in blocks. Use the craft UUID from telemetry and choose its parent dimension. The read feed resolves the offset from the current craft pose and omits expired contacts and attachments without a recent matching pose. Temporary contacts disappear at restart. Persistent waypoints survive in the save's `observatory-map/markers-v1.json`.

The save holds up to 512 permanent and 256 temporary markers. Each source can hold up to 128 temporary markers.

### Save an approach and request guidance

Approach IDs start with an alphanumeric character and use up to 64 alphanumerics, underscores, or hyphens. The ID `draft` is reserved. Send `expectedRevision: 0` to create, and send the returned revision to edit or delete. A conflicting edit receives `409`. Saved approaches and their revisions live in `observatory-map/approaches-v1.json`.

| Gate field | Value |
| --- | --- |
| `name` | Single-line label of 1–48 Unicode code points |
| `x`, `y`, `z` | Numeric block coordinates in the parent dimension |
| `headingDegrees` | Compass heading normalized to the range from 0° up to 360° |
| `horizontalTolerance`, `verticalTolerance` | X/Z radius and absolute Y tolerance in blocks, from 0.125 to 1,024 |
| `headingToleranceDegrees` | Absolute heading tolerance from 0° to 180° |
| `maxSpeed` | Optional 3D speed cap from 0 to 1,024 blocks per second |

`gate` is the zero-based gate index and defaults to 0. To use a calibrated position on the craft, supply all three query parameters `offsetX`, `offsetY`, `offsetZ`. They describe a craft-local offset vector up to 1,024 blocks long. Guidance returns the rotated reference `position` and the original `pivotPosition`. With a reference offset, speed and ground track reflect motion of the calibrated point when both velocity observations are available.

| Guidance field | Meaning |
| --- | --- |
| `crossTrack` | Horizontal displacement from the incoming course. Positive means right of course. |
| `altitudeError` | Observed Y minus the active gate's Y. Positive means high. |
| `pathAltitude`, `verticalPathError` | Chart Y at the observed horizontal position projected onto the incoming segment, and observed Y minus that chart Y. The segment endpoints bound the interpolation. Entry and vertical-only legs use the active gate's Y. |
| `courseDegrees` | Compass direction of the incoming leg. Entry uses the gate heading. Vertical-only legs have no horizontal course. |
| `noseHeadingDegrees`, `headingErrorDegrees` | Observed bow direction and shortest turn to the gate's desired heading. Positive correction is clockwise. |
| `groundTrackDegrees` | Direction of observed horizontal movement, available above 0.05 blocks per second. |
| `distanceToGate`, `horizontalDistance` | 3D and horizontal distances from the reference point to the gate. |
| `gateIndex`, `gateCount`, `nextGate` | Selected zero-based gate, total count, and the active gate's definition. |
| `status`, `withinGate` | `ready` means guidance has a current pose. `withinGate` also requires known observations that satisfy all configured tolerances. |

Bind a consumer to the configured origin, `X-Observatory-Run`, `worldId`, `dimension`, `approachId`, `revision`, and `airshipId`. A copy of a save retains its original `worldId`. Sample age and ordering come from `sampledAt` and `sequence`. Missing pose data returns `telemetry_unavailable`, `airship_unavailable`, or `reference_unavailable`. Older samples return `stale` after two seconds. A craft reported in another dimension returns `wrong_dimension`. Guidance reads leave game state, flight controls and gate selection alone.

## Use the Java SDK

On the logical server, retrieve `ObservatoryNavigation.forServer(server)` after startup. The returned API can list and edit approaches, publish source-owned markers, derive drafts, and calculate guidance against the active save. Reads use immutable data. Writes to saved waypoints and approaches include disk I/O. The Java API and in-game display work with the browser listener stopped. [Java SDK setup](API.md#use-the-java-sdk)
