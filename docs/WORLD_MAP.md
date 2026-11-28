---
title: Browser world map
status: living
updated: 2026-11-28
---

# Browser world map

Observatory serves a read-only browser map from the logical Minecraft server. The map shows recent terrain, live player positions, and loaded moving sub-levels when Create Aeronautics and Sable are installed. The browser needs no Minecraft installation or separate web service.

## Open the map

In singleplayer, enter `/observatory_map` as the world owner and follow the link from chat. The command is available to the owner with cheats disabled. When switching to the browser pauses the world, resume the game or toggle **Pause on lost focus** with **F3+P** for second-screen use.

On a dedicated server, run `observatory_map start` from the server console. A level-four operator can run `/observatory_map start` in game. Use `observatory_map link` to retrieve the current link and `observatory_map stop` to close the map and revoke its key. Starting again issues a new key and clears cached terrain.

The listener binds to `127.0.0.1` on the machine running Minecraft. For remote use, set a fixed port in the loaded world's `serverconfig/observatory_debug-server.toml`. This example uses port `8214` and an SSH account that already has access to the server host.

```toml
[browserMap]
autoStartDedicated = false
port = 8214
```

```sh
ssh -N -L 127.0.0.1:8214:127.0.0.1:8214 user@server
```

Keep the tunnel open and use the same link in your local browser. Set `autoStartDedicated = true` to start the listener with the dedicated world. Port `0` selects an available port each time. The link grants access to the map, including current player locations. Share it only with trusted viewers. A console-issued link also appears in the server console log. [OpenSSH forwarding reference](https://man.openbsd.org/ssh.1)

## Explore

- Drag to pan and scroll to zoom. With the map focused, use arrow keys, **+** or **−**, and **F** to fit the visible coverage.
- Use the dimension selector and the Players or Aeronautics layer toggles. Select a marker to see coordinates. **Follow** keeps it centered.
- Terrain comes from loaded chunks near players and loaded sub-levels, with world spawn as a fallback. The map holds up to 384 recent tiles in memory and refreshes nearby terrain while the world ticks. Gaps mark areas with no surface sample. Ceiling dimensions such as the Nether can show markers with no terrain background.
- An Aeronautics marker shows a loaded Sable sub-level's physics pivot and heading in the parent world. Its label uses the Sable name when present. Other Sable contraptions can appear on that layer alongside airships. Moving ship geometry and diagnostic overlays remain [follow-on work](ROADMAP.md#7-browser-world-map).

## Read map data programmatically

`GET /api/v1/map` accepts the link's fragment key as an `Authorization: Bearer …` header. The browser uses the header and clears the fragment from its address bar. Requests before the initial sample receive `503`. Requests without a valid key receive `401`.

The version-one frame contains `schemaVersion`, `sampledAt` in Unix milliseconds, `dimensions`, and `integrations`. A dimension contains its registry `id`, a world-space `center`, `tiles`, and `markers`. Each tile contains integer chunk `x` and `z`, plus `rgb` with 768 Base64-encoded RGB bytes for a 16 × 16 grid. Rows increase along Z and columns increase along X. Markers include `id`, `kind`, `label`, and world-space `x`, `y`, and `z`, with `yaw` in Minecraft degrees when available. The Aeronautics integration reports `available`, `missing`, or `unavailable`.

The map's key provides read access across dimensions. Player-scoped diagnostic jobs use the [Java SDK](API.md#start-and-manage-scan-jobs).

For airship orientation, motion and recent trajectories, use the [airship telemetry API](AIRSHIP_TELEMETRY.md). Its dedicated integration token can read telemetry while keeping the browser map's terrain and player data private.
