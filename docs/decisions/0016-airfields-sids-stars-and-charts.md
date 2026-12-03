# 0016. Airfields, SIDs, STARs and charts

Date: 2026-12-03

Status: Accepted

## Context

[Approaches](../NAVIGATION.md) carry a craft from an entry gate to a landing zone ([ADR 0014](0014-landing-zones-curved-legs-and-obstructions.md)). Pilots also want standard procedures around a busy pad:

- departures (SIDs) that leave a landing zone along a published route;
- arrivals (STARs) that bring traffic from the surrounding area to the start of an approach;
- printable charts of all three.

These procedures share named points. The same fix can be a STAR's last point and an approach's first gate. Moving that point should move every procedure that uses it. Each approach stores its own gate positions today, and saved waypoints live separately.

External tools, such as a future autopilot, should read the same procedures and reference paths the browser shows.

## Decision

Add **airfields** and **procedures** (SIDs and STARs) to the save-scoped navigation data from [ADR 0012](0012-save-scoped-navigation.md). Procedures are built from **fixes**: shared, named saved waypoints. Approaches may also use fixes. Each new record has a revision and follows the approach revision rules. Reads leave game state alone.

### Fixes

- **Definition:** a fix is a saved waypoint: a marker from the `manual` source, with absolute coordinates, no expiry and no airship attachment. Its ID is the marker ID and its name is the marker label. No new record type is added.
- **Position:** a procedure takes a fix's X and Z from the waypoint when the procedure is read, so moving a waypoint moves every procedure that uses it. The waypoint's Y is the fix's nominal height. Procedures may constrain altitude separately.
- **Integrity:**
  - A waypoint used as a fix can't be deleted. A delete returns `409` and names a procedure or approach that uses it.
  - Its dimension can't change while it's in use.
  - A move must leave every procedure and approach that uses it buildable, including the arc radius rules. Otherwise it returns `409` and names the first that would break.
  - A waypoint in use can't be turned into a temporary or airship-attached marker. Its name, category and Y can always change.
  - A move changes no procedure or approach revision. Their content and ETags change.
- **Reverse index:** `GET /api/v1/fixes?dimension=` lists the dimension's saved waypoints. Each has `usedBy`: the `kind` (`sid`, `star` or `approach`), `id` and `name` of every procedure that uses it.

### Airfields

An airfield groups landing zones and the procedures that serve them. Fields:

- `name`: 1–48 code points.
- `ident` (optional): 2–8 characters from `A`–`Z` and `0`–`9`, such as `SKY1`, for chart titles.
- `dimension`.
- `landingZoneIds`: 0–32 zones in the same dimension. A zone belongs to at most one airfield.

Integrity:

- An airfield that a procedure or approach names can't be deleted (`409`).
- A zone that an airfield lists, or that a SID departs from, can't be deleted (`409`).
- A zone that a SID departs from can move only if the SID stays buildable (`409` otherwise).
- At most 64 airfields per save.

### Procedures

A procedure is a SID or a STAR. Fields:

- `name`: 1–64 code points, for example `North One departure`.
- `kind`: `sid` or `star`.
- `airfieldId`: an airfield in the same dimension.
- `dimension`.
- `zoneId` (SIDs only): the departure landing zone, which must belong to the airfield. A STAR has no zone.
- `points`: the fixes in flight order.
  - A SID has 1–31 points. Its route starts at the zone's centre, on its touchdown surface.
  - A STAR has 2–32 points.

At most 256 procedures per save.

A damaged or hand-edited save can hold a procedure that names a missing waypoint or zone. Lists leave such a procedure out, and its GET and geometry return `409` with the reason. A PUT or DELETE at its revision still replaces or removes it.

Each point has:

- `fixId`: a fix in the procedure's dimension. Two consecutive points (counting a SID's zone as the first) must be at least 1 block apart horizontally.
- `leg` (optional): its incoming leg, straight or an arc, with the [ADR 0014](0014-landing-zones-curved-legs-and-obstructions.md#curved-legs) fields and rules. The arc radius rules use the fixes' horizontal positions. A SID's first point measures its leg from the zone's centre.
- `minAltitude` and `maxAltitude` (both optional): an altitude window in blocks, with `minAltitude` ≤ `maxAltitude`.
  - Only a minimum means at or above.
  - Only a maximum means at or below.
  - Both mean between the two.
  - Two equal values mean at that altitude.
- `maxSpeed` (optional): a speed limit of 0–1,024 blocks per second, at or below.

**Nominal altitude:** each point's nominal altitude is the fix's Y moved into the point's window. A SID's start is the zone's surface Y. Altitude varies linearly with distance along the path between points. This one rule gives the reference path and the chart profile, and the browser and server compute it the same way.

**Chaining:** a STAR **feeds** an approach when both name the same airfield and the approach's first gate uses the STAR's last fix. Every STAR response lists the approaches it feeds in `feeds`, computed when it is read. There is no stored link to keep in step.

### Approaches

- **Airfield:** an approach may name one `airfieldId` in its dimension. If it also names a landing zone, the zone must belong to that airfield.
- **Fixes:** a gate may name a `fixId`. Its X and Z then come from the fix when the approach is read. The gate keeps its own Y, heading, tolerances, speed cap and leg. A request may omit a fix gate's X and Z, or send any value; the fix's position replaces them.
- **Storage:** an approach that names an airfield or a fix moves to `approaches-v3.json`. That file is migrated from `approaches-v2.json`, or from `approaches-v1.json` where no v2 file exists, on first load. The older files are kept, so an earlier build never drops the new links when it rewrites them.
- **Guidance:** approach guidance, geometry and in-game drawing use the resolved positions, so they work unchanged.

### API and storage

- **Save files:** `observatory-map/airfields-v1.json` and `procedures-v1.json`.
- **HTTP:**
  - `GET /api/v1/airfields` and `GET /api/v1/procedures` take `dimension`. `procedures` also accepts `airfieldId` and `kind`.
  - GET, PUT and DELETE on `/{id}` use the approach revision rules (`expectedRevision`).
  - Writes need the management key; reads accept the map, telemetry or management key.
  - Procedure responses resolve each point. They add the fix's `name`, `x`, `y` and `z`, and the point's `nominalAltitude`.
- **Reference geometry:** `GET /api/v1/procedures/{id}/geometry` has the same shape and `spacing` rules as approach geometry. It adds:
  - `kind`, `airfieldId` and `feeds`;
  - a SID's departure zone;
  - `points`, with each point's resolved position, window, speed limit and nominal altitude.
- **Java SDK:** a separate `ProcedureNavigation` class holds the records and calculations. `ObservatoryNavigation` gains the airfield, procedure and fix operations.
- **In-game:** the Radar and JourneyMap do not draw SIDs and STARs yet, so the network protocol is unchanged.

### Charts

The browser map gains a chart viewer for any SID, STAR or approach. Its parts:

- **Plan view:** north-up, with a scale bar. It shows fixes with their names, each leg's course and length, arcs, constraint labels (for example `≥ 120`, `≤ 150`, `100–150`, `120` and `≤ 20 b/s`), the airfield's landing zones, and nearby obstructions.
- **Vertical profile:** altitude against distance along the route, with each point's window and the nominal path.
- **Title block:** the procedure's name, kind, airfield, dimension and revision.
- **Output:** the viewer can print the chart or save it as an SVG file. It builds the chart in the browser from the geometry response, so external tools can draw the same chart from the same data.
- **Approach charts:** these show gate altitudes with their vertical tolerance, the landing zone, the fix each gate uses, and the STARs that feed the approach.
- **STAR charts:** these name the approaches the STAR feeds.

### Not in this decision

These are left for later and can be added without changing the records above:

- named transitions (branches);
- live guidance along SIDs and STARs;
- ship-control intents to fly them;
- Radar and JourneyMap drawing.

## Consequences

- **One definition:** a fix moved once moves every SID, STAR and approach that uses it. A move that would make a procedure unbuildable is refused instead of silently breaking it.
- **External tools:** autopilots and dashboards can read airfields, procedures, chained arrivals and densified paths without re-deriving the geometry.
- **Upgrades and downgrades:** existing approaches keep their gates and meaning. Older builds keep reading `approaches-v2.json` and don't see the new procedures.
- **Charted constraints:** constraints are reference data. Until SID and STAR guidance exists, nothing checks a craft against them in flight.
- **Fix names:** fixes use waypoint labels of up to 64 characters, which can crowd a chart. Short idents can be added later as an optional waypoint field.
