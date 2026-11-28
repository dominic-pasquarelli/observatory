# 0008. Run Java scan jobs under viewer ownership

Date: 2026-11-28

Status: Accepted

## Context

The observation API can reuse data sampled by Observatory. NeoForge integrations also need to initiate a scan while leaving the player's panel and subscription available for ordinary use. Terrain, World, and enclosure scans can take several server ticks and use restricted data.

## Decision

Expose scan submission, status, and cancellation through an opaque job ID on the logical server. Use the connected viewer's identity, dimension, and inspection authorization for job admission, processing, and result access. Reuse the built-in scanners with the existing inspection work budget while keeping panel selections and job state separate.

Bound concurrent work with a per-viewer limit and a server-wide limit. Allow callers to cancel jobs, constrain job lifetimes, and retain terminal status temporarily within a total job cap. Return immutable typed results at completion. Use the same quality labels and coverage fields the underlying scanner provides.

## Consequences

Mods can schedule work and poll on later server ticks, then process the result on a worker thread. Core scheduling retains control of server work, and the viewer retains control of their panel. The [API guide](../API.md#start-and-manage-scan-jobs) defines the public lifecycle, and [current evidence](../NEXT.md) records verification.
