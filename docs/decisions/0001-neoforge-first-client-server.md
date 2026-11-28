# ADR 0001 — NeoForge first with explicit client/server boundaries

Date: 2026-11-27
Status: Accepted

## Context

The immediate playthrough uses Minecraft Java 1.21.1 and NeoForge 21.1.265. The desired visual inspector also needs multiplayer support, while later playthroughs may use other loaders.

## Decision

Target 64-bit Java 21 and the exact initial NeoForge version. Put authoritative inspection and request authorization on the logical server; put selection, GUI and world rendering on the client. Singleplayer uses the same boundary as dedicated multiplayer. Keep models and pure analysis separate from loader adapters.

Implement the useful NeoForge workflow before porting. Fabric is a later target; Forge, Quilt, later game versions and moving-structure behavior require separate validation. The [compatibility policy](../COMPATIBILITY.md) owns these limits.

## Consequences

Dedicated-server loading is an initial acceptance gate. An unmodified vanilla server cannot supply all private villager state, and a fully unmodified client cannot display Observatory's custom mod GUI. Shared design reduces porting work but is not a universal binary compatibility promise.
