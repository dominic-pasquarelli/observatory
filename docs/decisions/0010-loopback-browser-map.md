# 0010. Serve browser map snapshots from server loopback

Date: 2026-11-28

Status: Accepted

## Context

A browser map should work in integrated singleplayer and on a dedicated server. It exposes terrain and player positions across the current world while sharing the server's tick budget.

## Decision

Use an opt-in loopback listener with a per-save bearer key. The logical server owns its commands and lifecycle. Remember the bound port and key in `.observatory/map-access/` under the Minecraft installation, indexed by the canonical save path and a public save ID. This keeps credentials out of world exports and isolates copied saves. A world shutdown closes the listener and preserves permission to reopen it. The stop command clears the key and records that the listener should stay off. Each listener run identifies itself to authorized browsers so they can reset live subscriptions. Remote administration can use an existing authenticated tunnel. Serve versioned, immutable frames to the browser. Sample loaded terrain on the owning tick thread under a bounded budget. Obtain optional Sable poses and model geometry through isolated runtime adapters.

Publish block state palettes with those frames. Resolve only observed palette keys into a bounded texture atlas from installed resources and serve it on a separate map-authorized route. A periodic map poll can then reuse textures. The mod carries no game or pack assets, and resource lookups run without reading the world.

Keep a world-local explored terrain atlas. Populate it from nearby detail and a low-cost background survey of resident terrain at the effective player view distance. The overview survey reads one column per four-by-four block cell and fills missing coverage. Detailed observations refresh the saved surface. Persist overview regions independently and carry over the earlier archive. Serve an index of explored bounds and compact previews for fitting the map, plus conditional region requests for the current viewport. Preserve the bounded atlas response for existing clients. All atlas reads use the map key.

Retain a separate bounded per-save detail cache. Continue to refresh nearby block and relief observations in the live frame. Fill missing saved detail with a second incremental survey of resident chunks at the effective player view distance, with a separate fixed-radius override. Give the survey a tick budget and pause it when pending disk work grows. Expose a coordinate index and aligned terrain pages under the map key. The browser selects pages that intersect its projected view, retains a bounded set while the camera moves, and reuses recent live tiles during the transition to disk. The browser draws live detail first in priority, then saved detail, then the overview. Combine material banks for visible relief pages so saved modded block states can use their installed models.

Let clients request markers, terrain, and hull geometry separately at different rates, optionally for one dimension. Keep immutable responses and their validators while the relevant data is unchanged. Derive every validator from the response bytes, so a rebuilt response with the same content keeps its tag. Reuse hot overview pages and invalidate saved detail views only when an intersecting cache region changes. Negotiate gzip for larger JSON. Keep the aggregate map route available to existing clients.

Mark successful keyed responses `private, no-cache` and errors `no-store`. A browser may keep a keyed response only for its user and must revalidate it with the current key, so a revoked key cannot reuse a stored copy. Validators never derive from a credential. The browser map keeps saved terrain pages and indexes in the browser's own storage on the user's machine, keyed by world ID, dimension, request and validator, within a fixed budget. It draws them at once and revalidates each with the current key. It stores no credentials or live data, keeps one world at a time and clears everything on lost access or a different world. Keep read connections alive. Serve live snapshots and telemetry on the listener's threads and hand disk and resource builds to a separate bounded queue. Capture airship hull geometry only while a client reads it, and retry oversized hulls less often. Share the server's configured terrain budget among live detail and the two background surveys. Browser rendering quality and update cadence are local preferences.

Serve an optional surface form of each detail page for overhead maps and wide tilted views. The same saved tile supplies the surface and full relief forms. The browser draws bounded terrain batches and keeps coarse coverage while preparing finer meshes. Airship pose and hull data are shared across the overhead projection and the tilted renderer.

In Explore, blend the two renderers while their north-up projections agree, then tilt in the WebGL view. ([ADR 0022](0022-per-view-terrain-swaps.md) replaces this zoom-linked blend with a short timed hand-over at one zoom.) Ease the zoom around a pointer anchor on sampled terrain or in a followed ship's frame. Prioritize visible pages at that anchor, fetch a cold surface before its relief, and keep coarse coverage under pending replacements. Hold resolution near the transition boundaries to avoid repeated swaps. Choose the level from a block's size in device pixels, since both projections are orthographic. Budget overview pages by window area so the whole view is covered, start full relief only where its walls are visible, and blend the edge of finer coverage into the coarser level beneath it.

Retain aligned detail pages beyond the viewport, reuse complete full-detail captures in the surface view, and keep recently displayed geometry within bounded browser caches. Request missing material states through the relevant saved pages. Translate response-local texture indices into stable tab-local slots so adding a texture does not force the surrounding map to rebuild. Keep existing rasters or compatible terrain geometry visible while a replacement prepares.

Collect optional browser diagnostics on demand within a bounded view. Use the same map key. HTTP workers publish requests and encode immutable results. The server tick reads active mob paths and loaded structure metadata under the existing inspection limits without triggering chunk loads or refreshing mob navigation.

Issue a separate management bearer through the authorized map command for airship naming. Migrate older installations by preserving the read key and adding the management key to the local access record. Both keys are revoked on explicit stop. Airship naming uses immutable captures to validate UUIDs, updates an atomically replaced alias file inside the save, and leaves the external craft data alone.

## Consequences

The mod serves its own frontend on singleplayer and dedicated hosts with Java 21. A live tab can resume observation when the same save opens again. The explored atlas grows on disk as players explore. A bounded cache retains recently captured block detail for close views. Both survive map and server restarts. A publicly hosted viewer and frame-aware diagnostic geometry require their own access and data contracts. [Browser world map](../WORLD_MAP.md)
