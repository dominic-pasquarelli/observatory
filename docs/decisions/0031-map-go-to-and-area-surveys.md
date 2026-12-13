# 0031. Pick Go to points on the map, and survey an area through the ship's controller

Date: 2026-12-13

Status: Accepted

## Context

The owner's third sweep, of the browser map, asked for:

- clicking a spot on the map to make it the airship's navigation target;
- an **explore mode**: draw a square on the map, then have the ship, with the player aboard, fly over it so the area loads and the map gets its terrain.

[ADR 0015](0015-ship-control-relay.md) makes Observatory a relay: it validates commands and passes them to a **controller** on the craft, which carries them out. Observatory never steers. `flight.goto` already takes a point `{x, y, z}`, so a picked point needs no new command. An explore run needs a series of Go to legs, and someone has to send them.

The owner chose, when asked:

- **Controller:** Observatory's API should be open enough for any mod to use. The owner's own autopilot mod will follow the integration guide.
- **Autopilot:** Observatory still never steers. It sends standard intents, and the controller flies.
- **Who runs the explore:** the Observatory server, not the browser. It keeps going with the browser closed. It pauses when no player is aboard, telemetry goes stale or the controller goes away, and it skips parts already mapped.
- **Height:** a cruise height set in the panel, starting at the ship's current altitude.

## Decision

- **Pick on map.** The ship panel's **Go to** row gets X, Y and Z fields and **Pick on map**. A pick fills X and Z, and Y starts at the craft's altitude. **Go** sends an ordinary `flight.goto` with the point. Nothing is sent on the click itself, so a stray click can't redirect a ship. The pick is a separate, reusable map picker (`map-pick.js`), not the Navigation drawer's placement, which edits charts.
- **Area surveys are server-side.** `SurveyManager` steps one survey per craft on the server tick:
  - **Plan:** lanes back and forth along the longer side, starting from the corner nearest the craft. Lanes are spaced by the terrain-detail capture radius of the nearest player: `2 × (capture − 1) × 16` blocks, clamped to 32–512. A caller can override the spacing.
  - **Fly:** it sends `flight.goto {x, cruise Y, z}` for each leg through the relay, as any commander would. A leg is reached when telemetry puts the craft within an arrival radius of an eighth of the lane spacing, clamped to 8–32 blocks. Legs whose chunks are already mapped are skipped.
  - **Fill passes:** after the lanes, up to four passes fly to chunks still without saved detail, each assuming half the reach of the one before.
  - **Finish:** when every chunk has saved detail, or after the fourth fill pass, with the count of chunks still missing. It sends `flight.hold` on finishing, cancelling and pausing, when the controller supports it.
- **Pauses.** Some pauses resume by themselves: no player within 48 blocks across and 96 up or down of the craft, telemetry older than 5 seconds, a craft in another dimension, no controller, a controller without Go to, or the map not running. Others wait for **Resume**: a person's pause, another flight command sent to the craft (a takeover), a refused Go to, a Go to that expires unanswered three times, and a minute without getting closer.
- **Coverage is the map's saved terrain detail.** A chunk counts as mapped when the map's detail store has an observation for it. The map registers this link when it starts, so the control package doesn't depend on the map package. A survey can't start while the map is off, or when the area has more chunks than half the detail cache holds.
- **Open API.** `ObservatorySurveys.forServer(server)` for Java mods, and `GET`, `PUT` and `DELETE /api/v1/airships/{id}/survey` with `POST …/pause` and `…/resume` over HTTP. Reads take the map, telemetry or management key; changes take the management key. The routes appear in capabilities. [Ship control](../SHIP_CONTROL.md#area-surveys)
- **Limits:** sides 16 to 2,048 blocks, at most 4,096 chunks, 8 surveys per server. Surveys live in memory and end when the server stops.

## Consequences

- Any controller that supports `flight.goto` with a point can run a survey. It doesn't need to know surveys exist, and its Go to completing is not required: arrival is judged from telemetry.
- "Aboard" is approximated by distance, because telemetry has no passenger list. A player flying beside the craft counts as aboard.
- Observatory still changes no blocks, entities or flight. Chunks load only because a player is there, as when they fly by hand.
- A survey's commands appear in the craft's command history like anyone's, and a person's command stops it, so a survey never fights a pilot.
- No network protocol change: the in-game protocol stays at 15.

## Revisit when

- telemetry reports passengers, so "aboard" can be exact;
- a controller wants survey-specific hints, such as the next leg in advance for smoother turns.
