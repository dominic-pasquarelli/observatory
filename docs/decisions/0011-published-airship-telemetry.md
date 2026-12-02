# 0011. Publish shared airship telemetry

Date: 2026-11-28

Status: Accepted

## Context

External dashboards and other mods need airship position, orientation, native motion and recent observed trajectories. The browser map already shows loaded sub-levels. Independent world reads could produce different positions and add work to the server tick. Automated local consumers also need a credential that can survive a game restart.

## Decision

Capture a bounded set of optional sub-levels every four ticks on the logical server and publish immutable frames. The map, Java SDK and HTTP routes use those frames. Retain a bounded trail in memory for each reported craft. Segment the trail when samples are discontinuous, and record native velocity only when the runtime supplies it. Encode each capture once for HTTP with the map's validators and compression. Let a client fetch only the trail samples after a sequence it holds, and tell it when it must replace its trail instead.

Allow an optional environment-provided bearer scoped to telemetry and discovery routes. The game issues its existing broader map session bearer independently. Both use the loopback listener.

## Consequences

Java consumers can use captured state before a browser listener is started. External consumers can correlate state and history by sub-level UUID and sample sequence. Their narrower key grants no access to terrain or player frames. The published data describes observed poses and preserves the authority of the existing flight controls. [Airship telemetry API](../AIRSHIP_TELEMETRY.md)
