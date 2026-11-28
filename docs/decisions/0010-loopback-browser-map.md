# 0010. Serve browser map snapshots from server loopback

Date: 2026-11-28

Status: Accepted

## Context

A browser map should work in integrated singleplayer and on a dedicated server. It exposes terrain and player positions across the current world while sharing the server's tick budget.

## Decision

Use an opt-in loopback listener with a per-session bearer key. The logical server owns its commands and lifecycle. Remote administration can use an existing authenticated tunnel. Serve versioned, immutable frames to the browser. Sample loaded terrain on the owning tick thread under a bounded budget. Obtain optional Sable poses through an isolated runtime adapter.

## Consequences

The mod serves its own frontend on singleplayer and dedicated hosts with Java 21. Access covers the map and lasts for the session. Terrain storage is bounded and in memory. A permanent atlas, a publicly hosted viewer and frame-aware diagnostic geometry require their own access and data contracts. [Browser world map](../WORLD_MAP.md)
