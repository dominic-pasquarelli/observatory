---
title: Airship telemetry API
status: living
updated: 2026-12-03
---

# Airship telemetry API

Observatory publishes the pose and recent observed flight path of loaded Sable sub-levels when Create Aeronautics and Sable are installed. Use a sub-level UUID to associate an external craft with its telemetry. The display name includes any saved Observatory alias. The browser map uses the same source and prefixes this UUID with `sable:` for its map marker IDs.

## Connect a desktop or web integration

Start `/observatory_map` in singleplayer or `observatory_map start` in the dedicated server console. HTTP uses the browser map listener and port. Clients send an `Authorization: Bearer …` header. The map link's key works for both the map and telemetry and is restored with the same save. [Browser map access](WORLD_MAP.md#open-the-map)

For an unattended integration, set a fixed listener port and supply `OBSERVATORY_TELEMETRY_TOKEN` to the Minecraft server process before it starts. Use a random 32–128 character Base64URL value. For example, `python -c 'import secrets; print(secrets.token_urlsafe(32))'` generates one. Give the consumer the same value through its secret configuration. This credential lasts across listener and server restarts and grants access to the telemetry routes below. The listener stays on loopback. Use the [port forwarding setup](WORLD_MAP.md#open-the-map) if the consumer runs on another machine.

| GET path | Response |
| --- | --- |
| `/api/v1/capabilities` | Schema version, sample interval, craft and trail limits, integration availability, and route scopes |
| `/api/v1/airships` | Latest frame with `schemaVersion`, `sampledAt`, `sequence`, `intervalTicks`, `availability`, `truncated`, and `airships` |
| `/api/v1/airships/{id}` | Version, timestamp and sequence for the frame, plus its `airship` state |
| `/api/v1/airships/{id}/trajectory` | Version, UUID, dimension, interval, and retained `samples` in oldest-first order |
| `/api/v1/airships/{id}/trajectory?since={sequence}` | The same fields plus `since` and `delta`, with only the samples a client still needs |

### Set an Observatory display name

`POST /api/v1/airships/{id}/name` accepts the private management bearer from the `manage` fragment parameter of the `/observatory_map manage` link. Map and telemetry read credentials have no write scope. Send `Content-Type: application/json` and a JSON object with one string field, for example `{"name":"Cloud Skipper"}`. Use up to 48 Unicode code points on one line. Surrounding whitespace is trimmed. An empty name restores the craft's default label. Success returns `200` with the lowercase UUID in `id` and the resolved display name in `name`. An invalid name returns `400`, a missing management key returns `401`, and an airship absent from live telemetry returns `404`. The alias is stored per save and appears in both the Java SDK and HTTP snapshots.

Telemetry responses follow the map's [HTTP caching rules](WORLD_MAP.md#read-map-data-programmatically). Each successful response has a content-derived `ETag`, answers a matching `If-None-Match` with `304 Not Modified`, and can use gzip. The server encodes each capture once and shares it across clients. Responses carry `X-Observatory-Run`, which changes when the listener restarts.

Airship IDs in paths use the canonical lowercase UUID. An unreported or unloaded UUID returns `404`. An absent or invalid bearer returns `401`. The list returns `503` while the first frame is pending. In the list, `missing` means the optional mods are absent, and `unavailable` means their runtime telemetry could not be read. A list with `available` and no craft is a valid result. Check `truncated` when using a list to reconcile all known craft.

The [Python example](../examples/telemetry/airships.py) reads the list, an individual airship, or its trajectory using only the standard library. Set its `OBSERVATORY_URL` and `OBSERVATORY_TELEMETRY_TOKEN` environment variables before running it.

The same read credentials can request [waypoints, approaches and live gate guidance](NAVIGATION.md#http-api), and a craft's [declared controls and recent commands](SHIP_CONTROL.md#read-a-crafts-controls). Telemetry stays the source of truth for position when a controller reports a command as completed.

## Interpret a frame

An airship state has `id`, `dimension`, `name`, `position`, `orientation`, `headingDegrees`, `linearVelocity`, and `angularVelocity`. Each position and velocity is an `{x, y, z}` vector in the parent Minecraft dimension. X points east, Y points up, and Z points south. Position is the physics pivot in blocks. `orientation` is a unit quaternion `{x, y, z, w}` that maps craft-local axes into parent-world axes. `headingDegrees` follows Minecraft yaw. Linear velocity is in blocks per second. Angular velocity is a world-axis vector in radians per second. The orientation, heading and velocity fields can be `null` when the runtime cannot supply a usable value.

The collector samples every four server ticks, about five times a second at 20 TPS. Polling faster can return the same `sequence`. `sampledAt` is capture time in Unix milliseconds. Sequences track captures within one game-server session. A paused world or a slow server delays new samples. A list with missing mods can keep its original sequence.

To follow a trail without resending it, pass the `sequence` of the newest sample you hold as `since`. When `delta` is `true`, `samples` lists only newer samples, possibly none, and they continue your trail. When `delta` is `false`, your sequence is outside the retained trail. This happens after the craft's trail restarted or after more than 300 newer captures. `samples` then holds the whole retained trail and replaces yours. Start a new trail when `dimension` changes. Sequences restart with each server session, so request the trail without `since` after `X-Observatory-Run` changes. An invalid `since` value returns `400`, and other queries return `404`. The `capabilities` route lists this form.

Up to 96 reported sub-levels and 300 samples per craft are retained in memory. Each trajectory sample has `sampledAt`, `sequence`, `position`, `orientation`, and `breakBefore`. Begin a new rendered line at a break. The first retained sample, a gap in capture sequence, or a displacement over 32 blocks between samples creates a break. Changing dimensions starts a new trail. A trajectory records observed poses. Removal or loss from the active frame drops the in-memory trail.

## Use the Java SDK

Mods on the same logical server can call `ObservatoryAirships.latest(server)` and `ObservatoryAirships.trajectory(server, uuid)`. Both return immutable records in `Optional`. The collector runs independently of the HTTP listener. The methods only read published snapshots and can pass results to a worker thread. See the [Java SDK setup](API.md#use-the-java-sdk).
