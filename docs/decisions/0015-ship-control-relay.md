# 0015. Relay ship control commands to external controllers

Date: 2026-12-03

Status: Accepted

## Context

The owner wants to fly and operate airships from the browser map. Examples include climbing, descending or going to an altitude, holding position, switching generators, and running winches. Observatory is observation-only:

- Its integration API is read-only ([ADR 0007](0007-read-only-integration-api.md)).
- Navigation guidance leaves flight controls alone ([ADR 0012](0012-save-scoped-navigation.md)).
- AGENTS.md forbids inspection side effects.

Ships differ. One craft has two generators and a cargo winch; another has none of these. Their controls are Create blocks wired in ways only the builder knows.

## Decision

Observatory relays commands. It never actuates. Observatory itself still changes no blocks, entities or flight state. A **controller** is an integration that the player installs and that operates one craft:

- a CC:Tweaked computer on the ship;
- another mod using the Java SDK;
- a future autopilot.

The controller declares the craft's controls, receives queued commands, carries them out by its own means, and reports the outcome and current values. The browser renders the declared controls, queues commands, and shows each acknowledgement.

### Controllers and manifests

- **Credentials:** HTTP controllers use per-integration Bearer tokens from `OBSERVATORY_CONTROLLERS`. This is a JSON object mapping lowercase controller IDs to distinct 32–128 character Base64URL tokens, separate from the map, telemetry, management and marker publisher keys. Java SDK controllers are trusted server-side code.
- **Publishing:** a controller publishes a **manifest** for a craft with `PUT /api/v1/airships/{id}/controls`. The manifest contains:
  - `label`: the controller's display name, 1–48 code points.
  - `ttlSeconds`: 5–120, default 30.
  - `flight`: the list of supported standard flight intents.
  - `controls`: at most 64 declared controls.
- **Heartbeat:** re-publishing the manifest renews it and updates the reported values.
- **Ownership:** one controller holds a craft at a time. Another controller receives `409` until the manifest expires or its owner deletes it with `DELETE …/controls`.
- **Lifetime:** manifests, commands and acknowledgements live in memory only. They disappear when the map listener or server stops.

Each control has `id`, `label`, an optional `group` (for example `Power` or `Winches`), `type`, and optional `confirm` (the browser asks first) and `description`. Types:

| Type | Fields | Actions |
| --- | --- | --- |
| `toggle` | `value` (boolean) | `set` with a boolean |
| `button` | — | `press` |
| `range` | `min`, `max`, optional `step` and `unit`, `value` | `set` with a number within bounds |
| `select` | `options` (2–16 `{value, label}`), `value` | `set` with one of the option values |
| `winch` | `min`, `max`, optional `unit`, `value` (length), optional `motion` (`extending`, `retracting` or `stopped`) | `extend`, `retract`, `stop`, or `set` a length within bounds |

IDs follow the marker ID syntax. Labels and option labels are 1–48 code points, and descriptions up to 160.

### Standard flight intents

The browser always shows the standard flight set. Each intent is enabled only when the manifest's `flight` list names it; otherwise it is disabled with a reason.

| Intent | Value |
| --- | --- |
| `flight.vertical` | Climb (+) or descend (−) rate in blocks per second, from −64 to 64; 0 holds the current altitude |
| `flight.altitude` | Target Y |
| `flight.heading` | Target compass heading, from 0° up to 360° |
| `flight.speed` | Target forward speed, from 0 to 1,024 blocks per second |
| `flight.hold` | Hold position (`press`) |
| `flight.stop` | All stop (`press`) |
| `flight.goto` | A waypoint ID or `{x, y, z}` |
| `flight.approach` | An approach ID and starting gate |
| `flight.land` | A landing zone ID |

### Commands

- **Sending:** the management key sends `POST /api/v1/airships/{id}/commands` with:
  - `control`: a declared control ID or a flight intent;
  - `action`;
  - an optional `value`;
  - a client-chosen `requestId` UUID, which makes the request idempotent.
- **Validation:** the server checks the command against the current manifest and the value bounds. Navigation references must exist in the craft's dimension.
- **Queueing:** the response returns `commandId`, `sequence` and `status: "queued"`.
  - A new `set` on a control replaces any of its commands that no controller has fetched yet.
  - Each craft holds at most 64 pending commands.
  - `409` means no current controller holds the craft.
- **Fetching:** a controller fetches with `GET /api/v1/airships/{id}/commands?after=<sequence>`. It should poll about every 250 milliseconds; the queue answers `304` while nothing is new.
- **Acknowledging:** the controller acknowledges with `POST /api/v1/airships/{id}/commands/{commandId}`. The `status` is `accepted`, `rejected`, `completed` or `failed`, with an optional message.
- **Expiry:** a command not acknowledged within 10 seconds becomes `expired`. Controllers must ignore expired commands.
- **History:** the server keeps the 32 most recent commands per craft, with their statuses.

`GET /api/v1/airships/{id}/controls` accepts the map, telemetry or management key. It returns:

- the manifest and current values;
- the controller's label, connection state and expiry;
- the recent command history;
- whether the caller may command.

The Java SDK exposes the same operations through `ObservatoryShipControl`.

## Consequences

- **Read-only rule:** Observatory remains free of world side effects. Whatever a controller does is the controller's responsibility and is limited by the player's own build.
- **Assurance:** the UI shows an acknowledgement and a reported value, not proof of physical effect. Telemetry stays the source of truth for position.
- **Generality:** different ships expose different controls without changes to Observatory. Standard flight intents give autopilots one common vocabulary.
- **Access:** management access is required to command a ship. The regular map link remains view-only, and controller tokens can't send commands.
- **Polling cost:** short polling costs one cheap request per controller every quarter second. Long polling was rejected, because it would hold the listener's live threads.
