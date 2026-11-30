# 0010. Serve browser map snapshots from server loopback

Date: 2026-11-28

Status: Accepted

## Context

A browser map should work in integrated singleplayer and on a dedicated server. It exposes terrain and player positions across the current world while sharing the server's tick budget.

## Decision

Use an opt-in loopback listener with a per-save bearer key. The logical server owns its commands and lifecycle. Remember the bound port and key in `.observatory/map-access/` under the Minecraft installation, indexed by the canonical save path and a public save ID. This keeps credentials out of world exports and isolates copied saves. A world shutdown closes the listener and preserves permission to reopen it. The stop command clears the key and records that the listener should stay off. Each listener run identifies itself to authorized browsers so they can reset live subscriptions. Remote administration can use an existing authenticated tunnel. Serve versioned, immutable frames to the browser. Sample loaded terrain on the owning tick thread under a bounded budget. Obtain optional Sable poses and model geometry through isolated runtime adapters.

Publish block state palettes with those frames. Resolve only observed palette keys into a bounded texture atlas from installed resources and serve it on a separate map-authorized route. A periodic map poll can then reuse textures. The mod carries no game or pack assets, and resource lookups run without reading the world.

Keep a separate world-local explored terrain atlas. Populate it both from nearby detail and from a low-cost background survey of resident terrain at the effective player view distance. The survey reads one column per four-by-four block cell and fills missing coverage. Detailed observations refresh the saved surface. Save asynchronously and serve the atlas with the map key and an HTTP validator so the browser can keep its copy between updates. The browser draws recent detailed samples over their archived equivalents.

Retain a separate bounded per-save detail cache from the same block and relief observations. Expose a coordinate index and aligned terrain pages under the map key. The browser selects pages that intersect its projected view, retains a bounded set while the camera moves, and reuses recent live tiles during the transition to disk. The browser draws live detail first in priority, then saved detail, then the overview. Combine material banks for the visible pages so saved modded block states can use their installed assets.

Collect optional browser diagnostics on demand within a bounded view. Use the same map key. HTTP workers publish requests and encode immutable results. The server tick reads active mob paths and loaded structure metadata under the existing inspection limits without triggering chunk loads or refreshing mob navigation.

Issue a separate management bearer through the authorized map command for airship naming. Migrate older installations by preserving the read key and adding the management key to the local access record. Both keys are revoked on explicit stop. Airship naming uses immutable captures to validate UUIDs, updates an atomically replaced alias file inside the save, and leaves the external craft data alone.

## Consequences

The mod serves its own frontend on singleplayer and dedicated hosts with Java 21. A live tab can resume observation when the same save opens again. The bounded surface atlas and saved detail survive map and server restarts. A publicly hosted viewer and frame-aware diagnostic geometry require their own access and data contracts. [Browser world map](../WORLD_MAP.md)
