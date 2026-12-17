---
title: Ship control relay
status: living
updated: 2026-12-17
---

# Ship control relay

Observatory can pass commands from the management link to a **controller** that operates one airship. A controller is an integration that the player installs, such as a CC: Tweaked computer on the ship, another mod using the Java SDK, or an autopilot. It declares the craft's controls, fetches the commands queued for it, carries them out by its own means, and reports each outcome. Observatory validates and relays. It never changes blocks, entities or flight itself. [Design record](decisions/0015-ship-control-relay.md)

An acknowledgement and a reported value show what the controller says it did, not proof of a physical effect. [Telemetry](AIRSHIP_TELEMETRY.md) remains the source of truth for position. Send commands from the [browser map](#from-the-browser), the HTTP API or the Java SDK.

## From the browser

The browser map shows a **Ship controls** panel for the selected airship. [Control an airship](WORLD_MAP.md#control-an-airship)

- It reads `GET …/controls` with the management key, or with the map key for a view-only panel, only while the panel is visible.
- Each intended command gets a new `requestId`. After a lost response, `429` or `503`, **Retry** sends the same `requestId` again.
- Climb and descend steps send `flight.altitude` targets when the controller supports them, and change the `flight.vertical` rate otherwise.
- It checks values against this contract before sending, and asks first for a control with `confirm: true`.
- A [pad](#direction-pads) drives only while a key or pointer is down. The panel renews the hold while it lasts and sends `release` when it ends, when the window loses focus or when the tab is hidden.
- It shows the controller's `status` line and `readouts`, and disables a control or intent listed in `unavailable`, with the controller's reason.
- Statuses come from `history`. A `queued` command with a `fetchedAt` time shows as delivered.
- **Pick on map** fills a `flight.goto` point's X and Z from a click; **Go** sends it. **Explore area** starts an [area survey](#area-surveys).

## Roles and credentials

| Caller | Credential | Can |
| --- | --- | --- |
| Reader | Map key, [telemetry token](AIRSHIP_TELEMETRY.md#connect-a-desktop-or-web-integration) or management key | Read a craft's controls, controller state and recent commands |
| Commander | Management key from the `manage` fragment parameter of `/observatory_map manage` | Send commands |
| Controller | Its own token from `OBSERVATORY_CONTROLLERS` | Publish and release a manifest, fetch its commands and acknowledge them |
| Java code on the server | None. It is trusted. | Everything above, through `ObservatoryShipControl` |

Controller tokens can't read controls or send commands, and the map and telemetry keys can't send commands. One controller can't fetch or acknowledge another's commands.

### Configure controllers

Set `OBSERVATORY_CONTROLLERS` in the Minecraft server process environment before it starts. Use a JSON object that maps each controller ID to a random 32–128 character Base64URL token. A controller ID has up to 64 lowercase letters, digits, underscores and hyphens, and starts with a letter or digit. The table holds up to 24 controllers. For example, `python -c 'import secrets; print(secrets.token_urlsafe(32))'` generates a token.

```sh
export OBSERVATORY_CONTROLLERS='{"bridge":"<token for the bridge computer>","autopilot":"<another token>"}'
```

Each token must be distinct, and must differ from the map key, `OBSERVATORY_TELEMETRY_TOKEN`, the management key and every `OBSERVATORY_MARKER_PUBLISHERS` token. Otherwise the map listener refuses to start and logs why without printing the tokens. Give each controller only its own token, through its own secret configuration.

## Controller lifecycle

Use the browser map's loopback address, as for [telemetry](AIRSHIP_TELEMETRY.md#connect-a-desktop-or-web-integration). Paths use the craft's lowercase UUID from telemetry. Send `Authorization: Bearer <token>` and `Content-Type: application/json` with each body.

1. **Publish** the manifest with `PUT /api/v1/airships/{id}/controls`. The response's `acquired` is `true` when this request started the hold. A craft that telemetry doesn't currently report can still have a manifest.
2. **Renew** it by publishing again, with the current values, before `ttlSeconds` pass. A third of the TTL is a safe interval. A late heartbeat ends the hold, and another controller may then take the craft.
3. **Poll** with `GET /api/v1/airships/{id}/commands?after=<cursor>` about every 250 milliseconds. Start with `after=0` and pass the returned `cursor` next time. Send the last `ETag` in `If-None-Match` to get `304` while nothing is new.
4. **Act and acknowledge** each command with `POST /api/v1/airships/{id}/commands/{commandId}`. Ignore a command whose `expiresAt` has passed.
5. **Release** the craft with `DELETE /api/v1/airships/{id}/controls`, or stop renewing and let the manifest expire.

When `acquired` is `true`, reset the cursor to 0. Sequences rise across every craft while the server runs and restart with it. A cursor ahead of every issued sequence reads as 0, and the response's `after` shows it. Use `X-Observatory-Run` to notice a listener restart.

The [CC: Tweaked controller example](../examples/computercraft/README.md#run-a-ship-controller) follows these steps with redstone outputs.

## Manifest

```json
{
  "label": "Bridge computer",
  "ttlSeconds": 30,
  "flight": ["flight.vertical", "flight.hold"],
  "status": "Pilot aboard. The bridge has the helm.",
  "readouts": [
    {"id": "fuel", "label": "Fuel", "group": "Engines", "value": 62, "unit": "%", "tone": "caution"}
  ],
  "unavailable": {"cargo": "The hook is locked while under way."},
  "controls": [
    {"id": "generator", "label": "Generator", "group": "Power", "type": "toggle", "value": true},
    {"id": "cargo", "label": "Cargo winch", "group": "Winches", "type": "winch", "min": 0, "max": 32,
     "unit": "blocks", "value": 4, "motion": "stopped", "confirm": true}
  ]
}
```

| Field | Value |
| --- | --- |
| `label` | The controller's display name, 1–48 code points |
| `ttlSeconds` | Optional, 5–120 and 30 by default |
| `flight` | Optional list of the [standard flight intents](#standard-flight-intents) it supports, each at most once |
| `controls` | Optional list of at most 64 controls with distinct IDs |
| `status` | Optional single line of up to 160 code points, shown at the top of the panel. Use it for what an operator must know now, such as who has the helm. |
| `readouts` | Optional list of at most 32 display-only values with distinct IDs. See [Readouts](#readouts). |
| `unavailable` | Optional object that maps a declared control ID or a listed flight intent to the reason it can't be commanded now, up to 160 code points. See [Unavailable controls](#unavailable-controls). |

Every control has `id`, `label` and `type`, and optional `group`, `confirm` and `description`. IDs use the marker ID syntax: up to 64 lowercase letters, digits, underscores and hyphens, starting with a letter or digit. Labels, groups and option labels are single lines of 1–48 code points. A description has up to 160. `confirm: true` asks the browser to confirm before sending.

| Type | Fields | Actions |
| --- | --- | --- |
| `toggle` | `value` (boolean) | `set` with a boolean |
| `button` | — | `press` without a value |
| `range` | `min` below `max`, optional `step` and `unit`, `value` | `set` with a number from `min` to `max`, a whole number of steps from `min` when `step` is declared |
| `select` | `options`, 2–16 objects with distinct `value` IDs and a `label`, and the current `value` | `set` with one option value |
| `winch` | `min` below `max`, optional `unit`, `value` (length), optional `motion` of `extending`, `retracting` or `stopped` | `extend`, `retract` and `stop` without a value, or `set` with a length from `min` to `max` |
| `pad` | `directions`, the reported `value`, optional `holdMillis` and `latch` | `hold` with a direction, `release` without a value, and with `latch`, `set` with a direction or `neutral`. See [Direction pads](#direction-pads). |

Reported values must lie within their bounds. A `step` must be positive and no larger than the span, and a `unit` has up to 16 code points. The body may be up to 64 KiB.

### Direction pads

A `pad` is for driving by hand. It moves the craft only while someone holds it.

```json
{"id": "drive", "label": "Drive", "type": "pad", "group": "Propulsion",
 "directions": ["forward", "reverse", "left", "right", "forward-left", "forward-right"],
 "value": "neutral", "holdMillis": 1500, "latch": true}
```

| Field | Value |
| --- | --- |
| `directions` | The distinct directions offered, from `forward`, `reverse`, `left`, `right`, `forward-left`, `forward-right`, `reverse-left`, `reverse-right`, `up` and `down` |
| `value` | The direction the controller reports it is driving, or `neutral` |
| `holdMillis` | Optional, 500–5,000 and 1,500 by default. A hold that isn't renewed within this time ends. |
| `latch` | Optional, `false` by default. `true` also offers `set`, which stays until changed. The browser shows it as a **Cruise** switch. |

- **Hold:** `hold` with a direction starts a hold. The sender keeps it in force by repeating the same request, with the same `requestId`, about every third of `holdMillis`. A repeat queues nothing new.
- **End:** `release` ends the pad's hold at once and is queued for the controller like any command. A newer `hold` or `set` on the pad also ends the earlier hold. A hold that nobody renews ends by itself: `completed` with `Hold ended.` if the controller had started it, `expired` otherwise.
- **Controller's part:** acknowledge a `hold` as `accepted`, not `completed`, and drive. Every [fetch](#fetch-and-acknowledge) lists the holds still in force under `holds`. **Stop when your hold is no longer listed, when you receive `release`, or when you haven't reached the relay for `holdMillis`.** Report `failed` with a reason to end a hold yourself, for example when a pilot takes over.
- **Latch:** `set` with a direction is a lasting choice like a `select`, and `set` with `neutral` clears it. It is never a hold.

The relay can't make a controller stop. A controller that ignores `holds` would keep driving, so treat the three stop rules above as required.

### Readouts

A readout is a value shown beside the controls and never commanded: fuel, a mode, who has the helm.

| Field | Value |
| --- | --- |
| `id`, `label` | As for a control |
| `value` | A number, a boolean, or a single-line string of up to 48 code points |
| `group`, `unit` | Optional, as for a control |
| `tone` | Optional `good`, `caution` or `alert`, for the browser's color |

### Unavailable controls

`unavailable` tells the commander why a control or flight intent that the controller does offer can't be used right now, for example while someone aboard has the helm. The relay refuses commands for a listed entry with `409` and `The controller is not taking this command now.`, and the read view carries the controller's reason. **A `release` is always accepted**, so a stop is never refused. A key must be a control in `controls` or an intent in `flight`.

## Standard flight intents

The browser shows the intents that the manifest's `flight` list names, and names the rest in one line. A listed intent can still be [unavailable](#unavailable-controls) for a while.

| Intent | Action | Value |
| --- | --- | --- |
| `flight.vertical` | `set` | Climb (+) or descend (−) rate from −64 to 64 blocks per second. 0 holds the current altitude. |
| `flight.altitude` | `set` | Target Y, within ±30,000,000 |
| `flight.heading` | `set` | Target compass heading, from 0° up to but not including 360° |
| `flight.speed` | `set` | Target forward speed from 0 to 1,024 blocks per second |
| `flight.hold` | `press` | None. Hold position. |
| `flight.stop` | `press` | None. All stop. |
| `flight.goto` | `set` | A waypoint ID string, or `{"x", "y", "z"}` in parent-world blocks within ±30,000,000 |
| `flight.approach` | `set` | `{"approach": "<id>", "gate": <zero-based index>}` |
| `flight.land` | `set` | A landing zone ID string |

A waypoint ID names a shared waypoint saved from the map's editor, which uses the `manual` [marker source](NAVIGATION.md#publish-a-marker). Publisher contacts can't be targets. The waypoint, the approach and its gate, and the landing zone must exist in the craft's current dimension. The relay takes that dimension from the latest telemetry. While telemetry doesn't report the craft, a reference returns `409` with `The airship's dimension is unknown, so navigation references cannot be checked.` Coordinates need no lookup and are still accepted. The controller reads the referenced [chart](NAVIGATION.md#http-api) itself.

## Send a command

`POST /api/v1/airships/{id}/commands` needs the management key. The body may be up to 4 KiB.

```json
{"control": "cargo", "action": "set", "value": 12, "requestId": "6f1c1d1e-5a7e-4a52-9a53-0f3b8f0d2c11"}
```

`control` is a declared control ID or a flight intent. `value` is omitted or `null` for actions without one. `requestId` is a UUID that the sender chooses for each intended command. Repeating a request with the same `requestId` returns the original command and its current status. Reusing it for a different command returns `409`. A request is recognized while its command is retained.

The response is the queued command:

```json
{
  "schemaVersion": 1,
  "commandId": "0d6c1f5e-8a0e-4c57-a0a9-4f3e2f6a9b10",
  "airshipId": "8ff26128-4042-4a65-af17-7ab6b69f7b7c",
  "sequence": 7,
  "requestId": "6f1c1d1e-5a7e-4a52-9a53-0f3b8f0d2c11",
  "controller": "bridge",
  "control": "cargo",
  "action": "set",
  "value": 12.0,
  "status": "queued",
  "issuedAt": 1764763200000,
  "expiresAt": 1764763210000
}
```

Times are Unix epoch milliseconds. Absent fields have no value: `value`, `message`, `fetchedAt` (the first fetch by the controller) and `acknowledgedAt` (the latest acknowledgement).

- **Replacement:** a new `set` on a control replaces that control's queued commands that the controller hasn't fetched. They become `superseded`. Every command on a [pad](#direction-pads) does the same.
- **Limit:** each craft holds at most 64 unfinished commands, which are those `queued` or `accepted`. Another returns `429`. A replaced command frees its place first.
- **Holder:** `409` with `No controller holds this airship.` means no manifest is current.

## Fetch and acknowledge

`GET /api/v1/airships/{id}/commands?after=<sequence>` returns the controller's queued commands with a later sequence, oldest first, as `{"schemaVersion", "airshipId", "after", "cursor", "commands", "holds"}`. `holds` lists every [pad hold](#direction-pads) still in force, whatever the cursor, as `{"commandId", "control", "value", "remainingMillis"}`. The response changes while a hold lasts, so expect `200` rather than `304`. Each entry has the command fields above. The first fetch sets its `fetchedAt`. A queued command stays in the list until it is acknowledged or expires, so `after=0` fetches every unacknowledged command again.

`POST /api/v1/airships/{id}/commands/{commandId}` takes `{"status": "...", "message": "..."}` and returns the updated command. The optional message is a single line of up to 160 code points. The body may be up to 2 KiB.

| Status | Meaning | Later reports |
| --- | --- | --- |
| `queued` | Waiting for the controller | Any acknowledgement |
| `accepted` | The controller started it | `accepted` again with a progress message, `completed` or `failed` |
| `rejected` | The controller won't carry it out | None |
| `completed` | Done | None |
| `failed` | Tried and failed | None |
| `expired` | Not acknowledged within 10 seconds, or the controller's hold ended while it was unfinished | None. Controllers must ignore it. |
| `superseded` | Replaced by a newer `set` before the controller fetched it | None |

Repeating the same final report succeeds. A different report on a finished, expired or replaced command returns `409`. An accepted command has no deadline while the hold lasts. When a hold ends, by release or expiry, its queued and accepted commands become `expired`.

## Read a craft's controls

`GET /api/v1/airships/{id}/controls` accepts the map, telemetry or management key and revalidates with an `ETag`. This response, shortened to two of its nine intents, is for the management key:

```json
{
  "schemaVersion": 1,
  "airshipId": "8ff26128-4042-4a65-af17-7ab6b69f7b7c",
  "dimension": "minecraft:overworld",
  "state": "connected",
  "controller": {"id": "bridge", "label": "Bridge computer", "acquiredAt": 1764763100000,
    "publishedAt": 1764763190000, "expiresAt": 1764763220000, "ttlSeconds": 30},
  "flight": ["flight.vertical", "flight.goto", "flight.land"],
  "intents": [
    {"id": "flight.vertical", "actions": ["set"], "enabled": true},
    {"id": "flight.altitude", "actions": ["set"], "enabled": false,
     "reason": "The controller does not support this flight intent."}
  ],
  "controls": [
    {"id": "generator", "type": "toggle", "label": "Generator", "group": "Power", "confirm": false, "value": true},
    {"id": "cargo", "type": "winch", "label": "Cargo winch", "group": "Winches", "confirm": false,
     "min": 0.0, "max": 32.0, "unit": "blocks", "value": 4.0, "motion": "stopped"}
  ],
  "pendingCount": 0,
  "history": [
    {"commandId": "55ee7acc-d3cc-40f8-b85d-4b175e9177a7", "airshipId": "8ff26128-4042-4a65-af17-7ab6b69f7b7c",
     "sequence": 1, "requestId": "5758c618-42dd-4388-b838-92a7b4768657", "controller": "bridge",
     "control": "generator", "action": "set", "value": true, "status": "completed", "message": "Generator on",
     "issuedAt": 1764763191000, "expiresAt": 1764763201000, "fetchedAt": 1764763191200,
     "acknowledgedAt": 1764763191300}
  ],
  "canCommand": true
}
```

- `state` is `connected` while a manifest is current, `disconnected` after it expired or was released, and `none` when the relay holds nothing for the craft. `controller` describes the current or last holder. After a hold ends, its `expiresAt` is the time it ended.
- `dimension` is absent while telemetry doesn't report the craft.
- `intents` always lists the nine standard intents in the order of the table above. A disabled intent has a `reason`.
- `controls` and `flight` are empty unless `state` is `connected`. Each control carries its `type` and its declared fields.
- `status`, `readouts` and `unavailable` repeat the manifest's, and are absent or empty unless `state` is `connected`. An intent listed in `unavailable` has `enabled: false` with the controller's reason.
- `history` holds up to 32 of the most recent commands, oldest first, with their statuses.
- `canCommand` is `true` only for the management key. Sending also needs a connected controller.

## HTTP reference

| Request | Credential | Success |
| --- | --- | --- |
| `GET /api/v1/airships/{id}/controls` | Map, telemetry or management key | `200` with the craft's controls |
| `PUT /api/v1/airships/{id}/controls` | Controller token | `200` with the hold: `airshipId`, `controller`, `label`, `acquired`, `acquiredAt`, `publishedAt`, `expiresAt`, `ttlSeconds` |
| `DELETE /api/v1/airships/{id}/controls` | The holding controller | `204` |
| `POST /api/v1/airships/{id}/commands` | Management key | `200` with the command |
| `GET /api/v1/airships/{id}/commands?after={sequence}` | The holding controller | `200` with the queued commands, or `304` |
| `POST /api/v1/airships/{id}/commands/{commandId}` | The holding controller | `200` with the command |
| `/api/v1/airships/{id}/survey` and its `pause` and `resume` | See [survey HTTP](#survey-http) | |

The routes appear in `GET /api/v1/capabilities` with the scopes `telemetry`, `controller` and `manage`. JSON responses start with `schemaVersion: 1` and carry `X-Observatory-Run`. Errors are plain text:

| Status | Example reason |
| --- | --- |
| `400` | `Invalid manifest: Control ID must be a lowercase identifier of at most 64 characters`, `Malformed command`, an unknown query parameter |
| `401` | `Controller token required`, `Management access key required`, `Map, telemetry or management access key required` |
| `404` | `Command not found.`, or `No controller holds this airship.` for a `DELETE` |
| `405` | `Method not allowed`, with `Allow` |
| `409` | `Another controller holds this airship.`, `No controller holds this airship.`, `The controller does not declare this control.`, `The controller does not support this flight intent.`, `The controller is not taking this command now.`, `The waypoint does not exist in the airship's dimension.`, `The approach has no such gate.`, `The command expired before it was acknowledged.`, `This requestId was used for a different command.` |
| `413` | `Manifest too large`, `Command too large`, `Acknowledgement too large` |
| `415` | `Expected JSON` |
| `429` | `The command queue is full.`, with `Retry-After: 1` |
| `503` | `The control relay is tracking too many airships.` or `Navigation data is unavailable.`, with `Retry-After: 1` |

## Area surveys

An area survey flies a craft over a rectangle until the [browser map](WORLD_MAP.md#explore-an-area) has saved terrain detail for every chunk in it. Observatory plans the legs and sends each one to the craft's controller as an ordinary `flight.goto` point, through this relay. The controller flies; Observatory never steers. A player must stay aboard, because the map saves the terrain that loads around players. [Design record](decisions/0031-map-go-to-and-area-surveys.md)

### What a controller needs

Nothing survey-specific. A controller that runs surveys:

- declares `flight.goto` in its manifest and accepts a point `{"x", "y", "z"}`;
- flies to the point at its `y` and stays near it until the next command;
- acknowledges within 10 seconds. `accepted` is enough: arrival is judged from telemetry, not from `completed`;
- declares `flight.hold` if it can, so a pause or the end of a survey stops the craft;
- appears in [telemetry](AIRSHIP_TELEMETRY.md), which is how the survey sees the craft.

Survey commands appear in `history` like anyone's. A `rejected` or `failed` Go to pauses the survey with the controller's message.

### How a survey runs

The server checks each survey twice a second while the map runs, and it keeps going with every browser closed:

1. **Lanes:** back and forth along the longer side, from the corner nearest the craft. The lane spacing comes from the terrain-detail capture radius around the nearest player: `2 × (capture − 1) × 16` blocks, clamped to 32–512. A request can set its own.
2. **Legs:** a leg is reached when the craft is within an eighth of the lane spacing of it, clamped to 8–32 blocks. Legs over chunks that are already mapped are skipped.
3. **Fill passes:** up to 4 passes then fly to chunks still unmapped, nearest first.
4. **End:** `complete` when every chunk is mapped, or after the fourth pass with the number still missing. It sends `flight.hold` at the end when the controller declares it.

A survey **pauses** and sends `flight.hold` when it can:

| `reason` | Why | Resumes |
| --- | --- | --- |
| `no_player` | No player within 48 blocks across and 96 up or down of the craft | By itself |
| `no_telemetry`, `wrong_dimension` | Telemetry is older than 5 seconds, or puts the craft in another dimension | By itself |
| `no_controller`, `no_goto` | No controller holds the craft, or it doesn't declare `flight.goto` | By itself |
| `map_unavailable` | The map listener isn't running | By itself |
| `requested` | Someone paused it | With **Resume** |
| `taken_over` | Another flight command was sent to the craft | With **Resume** |
| `refused`, `no_answer` | The controller rejected Go to, or let it expire three times | With **Resume** |
| `stalled` | A minute without getting closer to the leg | With **Resume** |

Only `no_player`, `requested` and `stalled` send a hold; the others can't reach a controller or don't need to. Resuming sends the current leg again.

### Survey HTTP

| Request | Credential | Success |
| --- | --- | --- |
| `GET /api/v1/airships/{id}/survey` | Map, telemetry or management key | `200` with `survey` when the craft has one, and `suggestion` |
| `PUT /api/v1/airships/{id}/survey` | Management key | `200` with the new `survey`. It replaces a running one. |
| `DELETE /api/v1/airships/{id}/survey` | Management key | `200` with the cancelled `survey` |
| `POST /api/v1/airships/{id}/survey/pause` | Management key | `200` with the paused `survey` |
| `POST /api/v1/airships/{id}/survey/resume` | Management key | `200` with the running `survey` |

A `PUT` body has exactly these keys, with whole-block corners, minimum first:

```json
{"area": {"minX": -256, "minZ": 0, "maxX": 255, "maxZ": 383}, "altitude": 140, "laneSpacing": 96}
```

`laneSpacing` is optional. A response:

```json
{"schemaVersion": 1,
 "survey": {"airshipId": "8ff26128-4042-4a65-af17-7ab6b69f7b7c", "dimension": "minecraft:overworld",
   "area": {"minX": -256, "minZ": 0, "maxX": 255, "maxZ": 383}, "altitude": 140.0, "laneSpacing": 96,
   "state": "paused", "reason": "no_player", "message": "No player is near the airship, so no terrain loads around it.",
   "pass": 0, "legIndex": 3, "legs": [{"x": -255.5, "z": 48.0, "kind": "lane"}],
   "mappedChunks": 212, "totalChunks": 768, "startedAt": 1765600000000, "updatedAt": 1765600090000},
 "suggestion": {"laneSpacing": 224, "basis": "Terrain detail is captured 8 chunks around the nearest player.",
   "altitude": 141.2}}
```

- `state` is `running`, `paused`, `complete` or `cancelled`. `reason` is set while paused. `message` explains a pause or how it ended.
- `legs` holds the current pass, the lanes or one fill pass, and `legIndex` the leg being flown. `kind` is `lane` or `fill`; `pass` is 0 for the lanes.
- `finishedAt` appears once it ends. Times are Unix epoch milliseconds.

Errors are plain text: `400` for a malformed body or an area outside the limits; `404` `No survey for this airship.` for pause, resume or cancel; `409` when telemetry doesn't report the craft, no controller holds it, it lacks Go to, the area is larger than half the detail cache, or the survey has ended; `503` with `Retry-After: 1` when the map isn't running, the server already has 8 surveys, or ship control is off.

### Survey limits

| Limit | Value |
| --- | --- |
| Area sides | 16 to 2,048 blocks |
| Chunks per area | 4,096, and at most half of `detailCacheChunks` |
| Lane spacing | 32 to 512 blocks |
| Surveys per server | 8. A new one first replaces a finished one. |

Surveys live in memory and end when the server stops.

### From Java

```java
import dev.observatory.api.AreaSurveys;
import dev.observatory.api.ObservatorySurveys;

var surveys = ObservatorySurveys.forServer(server).orElseThrow();
var survey = surveys.start(shipId, new AreaSurveys.Request(AreaSurveys.Area.of(x1, z1, x2, z2), 140, null));
// Later: surveys.survey(shipId), pause, resume, cancel.
```

`start` throws `AreaSurveys.Refused` with a `Reason` when a survey can't start, and `IllegalArgumentException` for an area outside the limits. Any thread may call the methods.

## Limits and lifetime

| Limit | Value |
| --- | --- |
| Controllers in `OBSERVATORY_CONTROLLERS` | 24 |
| Controls per manifest | 64 |
| Unfinished commands per craft | 64 |
| Acknowledgement deadline of a queued command | 10 seconds |
| Commands kept per craft | The 32 most recent, plus every unfinished one |
| Crafts tracked | 96. A new craft first displaces the one whose hold ended longest ago. |
| History kept after a hold ends | 5 minutes |
| Bodies | 64 KiB manifest, 4 KiB command, 2 KiB acknowledgement |

Manifests, queues and history live in memory only. They disappear when the map listener or the server stops, including those that Java controllers published. Controllers then publish again on their next heartbeat. Every request is a short in-memory update, so no request waits for a controller.

## Use the Java SDK

Mods on the logical server call `ObservatoryShipControl.forServer(server)` after it starts. The records and constants are in `ShipControls`. Java callers are trusted: they name their own controller ID, which shares the namespace of the HTTP controller IDs, so use a distinct one such as the mod ID, and `send` needs no management key. Any thread may call the methods. Invalid records throw `IllegalArgumentException`, and a request that conflicts with the relay's state throws `ShipControls.Conflict` with a `Reason`. [Java SDK setup](API.md#use-the-java-sdk)

```java
import dev.observatory.api.ObservatoryShipControl;
import dev.observatory.api.ShipControls;

var relay = ObservatoryShipControl.forServer(server).orElseThrow();
var hold = relay.publish("my_autopilot", shipId, new ShipControls.Manifest("Autopilot",
        List.of(ShipControls.FLIGHT_HOLD), List.of(new ShipControls.Toggle("lights", "Lights", lightsOn))));
if (hold.acquired()) cursor = 0;
var delivery = relay.fetch("my_autopilot", shipId, cursor);
for (var command : delivery.commands()) {
    // Act on the command, then report the outcome.
    relay.acknowledge("my_autopilot", shipId, command.commandId(),
            new ShipControls.Acknowledgement(ShipControls.COMPLETED, null));
}
cursor = delivery.cursor();
```

`status(shipId)` returns the same view as the HTTP read, with `canCommand` true. `release` ends the hold, and `send` queues a `ShipControls.CommandRequest`.
