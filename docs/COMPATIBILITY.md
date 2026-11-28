---
title: Compatibility targets and support policy
status: living
updated: 2026-11-28
---

# Compatibility targets and support policy

This document defines intended support and the evidence required to claim it. [NEXT](NEXT.md) records actual build/runtime verification; a target below is not a verified compatibility claim.

## First target

| Component | Initial target |
| --- | --- |
| Game | Minecraft Java Edition **1.21.1** |
| Loader | **NeoForge 21.1.265** |
| Development toolchain | **64-bit JDK 21** |
| Runtime | **64-bit Java 21** |
| Primary integration environment | The user's customized All of Create pack, including Create Aeronautics |
| Execution modes | Integrated singleplayer server and dedicated multiplayer server |

The exact NeoForge release is available from its official Maven repository. Pin that version during initial development rather than changing the user's pack to suit Observatory. Compatibility with later NeoForge builds requires testing.

## Runtime dependency boundary

The current mod declares only Minecraft and NeoForge as required runtime dependencies. It does not require Carpet, Fabric API, Architectury, Create, Aeronautics, Axon or a third-party GUI library. Development/build tools and test libraries are not additional mods that players must install. The packaging validator rejects bundled third-party JARs and unexpected runtime dependency declarations.

This boundary does not make the mod immune to other mods. Changed entity brains, blocks, collision behavior or moving coordinate frames can make an observation unavailable or a geometric estimate inaccurate. Compatibility is established by the actual environment tests below.

## Client and server roles

The client provides selection, the command-opened GUI and world overlays. The logical server collects authoritative state and answers bounded diagnostic requests. The integrated server in singleplayer uses the same request/response protocol as a dedicated server.

Full diagnostics require matching Observatory versions on the inspecting client and server. Alpha.5 uses protocol 5. Server permissions govern inspection in Survival, Creative, Adventure and Spectator. See [server settings](ONBOARDING.md#inspector-controls-and-server-settings) for the defaults. A dedicated server must start without loading client rendering classes.

The intended connection behavior is capability negotiation: the GUI identifies which features the current server actually supplies. Unknown, unavailable, or stale data must be displayed as such. Do not present a client estimate as a server observation.

## What “vanilla compatible” means

| Environment | Intended result |
| --- | --- |
| Vanilla mechanics with NeoForge and Observatory as the only mods | Full functionality, subject to testing |
| Supported modded client and matching Observatory server component | Full authorized diagnostics supported by that environment |
| Modded client connecting to an unmodified vanilla server | A possible future reduced mode using synchronized information and clearly identified estimates; not full villager brain or path visibility |
| Entirely unmodified client and server | No Observatory mod GUI or custom world rendering; a datapack or plugin alternative would be a separate, limited product |

A loader-compatible JAR is not interchangeable across all frameworks. Datapacks and resource packs do not replace the client rendering and server inspection components envisioned here.

## Other loaders and game versions

NeoForge comes first. Keep diagnostics, result models, and overlay descriptions separate from loader entrypoints, networking, permissions, and render hooks. This preserves a path to a Fabric build without making that port a first-release dependency.

Fabric is a later target. Forge and Quilt require explicit, version-specific builds or compatibility validation before they appear on a supported list. Do not assume that a Fabric artifact works on Quilt, or that a NeoForge artifact works on Forge. Future Minecraft releases require ports and tests; shared code reduces duplication but cannot guarantee binary compatibility.

## Heavily modded worlds and moving structures

Initial development should avoid adding world-generation features, blocks, items, or persistent gameplay state. Inspection should observe existing AI rather than substitute a simplified AI implementation. These design choices reduce integration impact but do not establish compatibility with every mod.

**Structure borders** uses Minecraft's stored generated-structure metadata in stationary world coordinates. It can describe a modded generated structure when the server exposes its bounds through the same metadata. Create Aeronautics moving structures still require a coordinate adapter and validation of their transforms, collision geometry, entity movement, and pathfinding. Test ground-based villages first.

Each released version should publish a tested-environment matrix. “Tested with this pack” must identify its manifest/configuration snapshot, Minecraft version, and loader version, rather than claiming universal All of Create compatibility.

## Primary references

- [NeoForge 21.1.265 artifacts](https://maven.neoforged.net/releases/net/neoforged/neoforge/21.1.265/)
- [NeoForge 1.21–1.21.1 development prerequisites and testing](https://docs.neoforged.net/docs/1.21.1/gettingstarted/)
- [NeoForge logical and physical sides](https://docs.neoforged.net/docs/1.21.1/concepts/sides/)
- [NeoForge 1.21.1 networking payloads](https://docs.neoforged.net/docs/1.21.1/networking/payload/)
- [CurseForge profile types and loader compatibility](https://support.curseforge.com/support/solutions/articles/9000196904-creating-a-custom-profile-modpack)
