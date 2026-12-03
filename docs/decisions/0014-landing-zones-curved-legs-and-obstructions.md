# 0014. Landing zones, curved legs and obstructions

Date: 2026-12-03

Status: Accepted

## Context

[Approach charts](../NAVIGATION.md) are ordered gates joined by straight legs. Pilots also need:

- Circular landing zones that approaches can end at.
- Curved legs, including an arc that wraps around a landing zone.
- Drawn obstructions, with warnings before a craft reaches one.

External tools, such as a future autopilot, should be able to read the same reference geometry and hazards that the browser shows. They should not have to re-derive it from gates.

## Decision

Extend the save-scoped navigation data from [ADR 0012](0012-save-scoped-navigation.md) with three additions. Each has a revision, like approaches. Reads leave game state alone and use only published telemetry.

### Curved legs

A gate may describe its incoming leg with an optional `leg` object. Gate 0 has no incoming leg. An absent `leg` or `{"type": "straight"}` keeps today's straight leg.

An arc leg is `{"type": "arc", "turn": "left" | "right", "centerX": number, "centerZ": number}`.

- **Shape:** the centre is stored explicitly, so an arc can be concentric with a landing zone. Turns are seen from above: `right` is clockwise, meaning increasing compass heading.
- **Radius limits:** the horizontal distances from the centre to the previous gate (r₀) and to this gate (r₁) must each be between 1 and 4,096 blocks. They may differ by at most the larger of 0.5 blocks and 1% of r₀. The arc's radius is their mean.
- **Sweep:** the sweep runs from the previous gate's bearing to this gate's bearing in the turn direction. It is greater than 0° and less than 360°, so a leg can wrap more than halfway around.
- **Altitude:** varies linearly with distance travelled along the arc.
- **Projection:** guidance projects the reference point onto the arc. The projected angle is clamped to the arc's ends.
  - The desired track is the tangent heading at that point.
  - Cross-track is positive to the right of the track. For a right turn it is r − d, where d is the horizontal distance from the centre; for a left turn it is d − r.
  - Within 1 block of the centre, both the track and the cross-track are unavailable.
- **Drafts:** drafts from a flight continue to produce straight legs.

### Landing zones

A landing zone is a circle on a touchdown surface. Fields:

- `name`: 1–48 code points.
- `category`: marker category syntax.
- `dimension`.
- `x`, `y`, `z`: the centre, with `y` as the touchdown surface.
- `radius`: 0.5–1,024 blocks.
- `headingDegrees` (optional): the preferred final heading.
- `maxTouchdownSpeed` (optional): 0–1,024 blocks per second.

An approach may name one `landingZoneId`. Integrity rules:

- On write, the zone must exist in the approach's dimension.
- A zone that an approach still names can't be deleted (`409`).

Guidance for such an approach reports `landingZone`:

- `id`.
- `horizontalDistance` from the centre.
- `inside`: whether that distance is within the radius.
- `heightAboveSurface`.
- `withinTouchdownSpeed`, when a speed cap and a speed are both known.

### Obstructions

An obstruction has:

- `name` and `dimension`.
- `buffer`: a warning margin of 0–256 blocks, default 4.
- `shape`, which is one of:
  - `{"type": "cylinder", "x", "z", "radius", "minY", "maxY"}`, with a radius of 0.5–4,096 blocks.
  - `{"type": "box", "minX", "minY", "minZ", "maxX", "maxY", "maxZ"}`.

Shapes are axis-aligned, and their extents are at most 8,192 blocks on each axis.

**Conflict prediction:**

- **Inputs:** each shape is inflated by its buffer. The craft's reference point is extrapolated along its observed velocity for a lookahead of 1–120 seconds, default 15.
- **Output:** each conflict reports:
  - `obstructionId`, `name`, `inside`.
  - `secondsToEntry`: 0 when already inside.
  - `entry`: the predicted entry point.
- **Without velocity:** only `inside` is reported.
- **Limits:** results are sorted by entry time and limited to 16.

### API and storage

- **Save files:**
  - `observatory-map/zones-v1.json` and `obstructions-v1.json` hold the new data.
  - Approaches with legs or landing zones move to `approaches-v2.json`, migrated from v1 on first load. v1 is kept, so an older build never rewrites curved legs as straight ones.
- **Limits per save:** 256 zones and 512 obstructions.
- **HTTP:**
  - `GET /api/v1/zones` and `GET /api/v1/obstructions` take `dimension`. GET, PUT and DELETE on `/{id}` use the approach revision rules.
  - Writes use the management key; reads accept the map, telemetry or management key.
  - Approach bodies gain an optional `landingZoneId`, and gates gain an optional `leg`. Guidance gains:
    - `legType`, `desiredTrackDegrees`, `arc`, `alongTrackRemaining`.
    - `landingZone`.
    - `lookaheadSeconds`, `conflicts`.
- **Hazards:** `GET /api/v1/airships/{id}/hazards` returns conflicts without an approach. It accepts `lookaheadSeconds` and the guidance reference offset.
- **Reference geometry:** `GET /api/v1/approaches/{id}/geometry` returns each leg's exact parameters and a densified `path`.
  - Each path point has `x`, `y`, `z`, cumulative `distance`, `courseDegrees` and `leg`.
  - `spacing` is 0.5–64 blocks, default 4, with at most 4,096 points.
  - The browser tunnel and external tools read the same path.
- **Java SDK:** `ObservatoryNavigation` and `ApproachNavigation` expose the same records and calculations.
- **In-game:** the Radar and JourneyMap draw zone circles, obstruction footprints and curved legs. The navigation payload changes format, so the protocol version increases.

## Consequences

- **External tools:** autopilots and dashboards can follow a published path, and check hazards against one definition, without reimplementing arc math.
- **Upgrades and downgrades:** existing straight charts keep their fields and meaning. Older builds keep reading the v1 approach file.
- **Limits of the obstruction model:** obstructions are pilot-drawn reference volumes, not terrain detection. A clear prediction doesn't prove the space is empty. The lookahead is linear, so turns and accelerations aren't modelled.
- **Scope:** circling and spiral descents are not part of this decision. They can be added later as another leg type.
