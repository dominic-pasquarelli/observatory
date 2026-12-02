# 0012. Share authored navigation within each save

Date: 2026-11-30

Status: Accepted

## Context

Waypoint and approach authoring should work through independent readers, including the browser, the game client and controller software. Readers need a stable route revision and a clear distinction between a saved chart and an observed ship.

## Decision

Keep authored waypoints and revisioned approach routes in save-local stores. Publish independent, dimension-scoped lists. Temporary markers expire in memory, and attached coordinates come from fresh immutable snapshots. Give publishers a scoped identity distinct from the map editor and observation credentials.

Calculate guidance for the explicitly requested gate and observed craft. Expose course, nose heading and ground track separately. Keep the chart available when samples are absent. In-game overlays share the same logical server stores, independently of the loopback map listener.

## Consequences

World saves carry both kinds of authored navigation. Editor writes are explicit and revision checks protect routes that an integration is using. Chart storage, guidance calculation and optional display providers remain independent of vehicle control. The [navigation contract](../NAVIGATION.md) owns the integration details.
