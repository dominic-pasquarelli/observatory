# ADR 0002 — Observation, estimates and time preview remain distinct

Date: 2026-11-27
Status: Accepted

## Context

Heatmaps and time controls can appear more authoritative than the underlying game data. A route held by a villager, a bounded navigability estimate and a future schedule are different kinds of evidence. A diagnostic probe must not change the behavior it is trying to explain.

## Decision

Represent observed, estimated, recorded, unknown and truncated results explicitly. Ordinary inspection must not replace navigation, reserve POIs, consume food, change the clock or silently load terrain. A scan limit is not a maximum wander distance or universal village border.

The initial time slider previews scheduled activities using current assignments. Recorded-day playback and isolated world simulation are later, separate capabilities. Any world-changing control requires explicit user intent and server authorization. [Villager tools](../VILLAGER_TOOLS.md) owns the detailed interpretation contract.

## Consequences

Missing data must remain visible rather than becoming a negative answer. Navigation analysis needs side-effect checks and bounded work. Previewing a schedule cannot promise that future panic, raids, changed terrain or mod behavior will preserve that schedule.
