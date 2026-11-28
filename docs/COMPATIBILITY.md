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
| Execution modes | Integrated singleplayer, dedicated multiplayer, and client-only observation |

The exact NeoForge release is available from its official Maven repository. Pin that version during initial development rather than changing the user's pack to suit Observatory. Compatibility with later NeoForge builds requires testing.

## Runtime dependency boundary

The current mod declares only Minecraft and NeoForge as required runtime dependencies. It does not require Carpet, Fabric API, Architectury, Create, Aeronautics, Axon or a third-party GUI library. Development/build tools and test libraries are not additional mods that players must install. The packaging validator rejects bundled third-party JARs and unexpected runtime dependency declarations.

This boundary does not make the mod immune to other mods. Changed entity brains, blocks, collision behavior or moving coordinate frames can make an observation unavailable or a geometric estimate inaccurate. Compatibility is established by the actual environment tests below.

## Client and server roles

The client provides selection, the command-opened GUI and world overlays. The logical server collects authoritative state and answers bounded diagnostic requests. The integrated server in singleplayer uses the same request/response protocol as a dedicated server.

Full diagnostics require a compatible Observatory protocol on the inspecting client and server. Use the same build on both sides when testing. Alpha.9 through alpha.11 use protocol 8. The Java integration API starts with alpha.10 and requires the mod on the side calling it. Java scan jobs start with alpha.11 on the server. Alpha.7 and alpha.8 use protocol 7. Server permissions govern authoritative inspection in Survival, Creative, Adventure and Spectator. A dedicated server must start without loading client rendering classes. [Server settings](ONBOARDING.md#inspector-controls-and-server-settings)

### Session capabilities

| Panel label | When it appears | Available data and tools |
| --- | --- | --- |
| **Local world** | The integrated singleplayer server supplies Observatory data | Nearby mobs, authoritative Inspector details, World scans, Enclosures and Routes |
| **Server data** | The connected server has a matching channel and grants inspection | The same authoritative tools, within that server's settings |
| **Client view** | A compatible Observatory channel is absent, or the server denies inspection | Already-tracked mobs, synchronized position, health and Warden anger, selection and local Routes. Server-only controls are disabled. |

Client view follows the data Minecraft already sends to the client. Its nearby list can lose entities when the server stops tracking them. Matching server data is required for AI paths and targets, Warden suspects and disturbances, horse breeding attributes, enclosure rosters, and World scans. The disabled tools tell you whether to ask the server operator for access or install a compatible server copy.

## What “vanilla compatible” means

| Environment | Intended result |
| --- | --- |
| Vanilla mechanics with NeoForge and Observatory as the only mods | Full functionality, subject to testing |
| Supported modded client and matching Observatory server component | Full authorized diagnostics supported by that environment |
| Observatory client on a connection without the matching server channel | Client view on successful connection, using synchronized entity information. Check [current evidence](NEXT.md) for tested connection types. |
| Entirely unmodified client and server | Normal gameplay and vanilla debug controls |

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
