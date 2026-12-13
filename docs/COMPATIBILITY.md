---
title: Compatibility targets and support policy
status: living
updated: 2026-12-13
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

The current mod declares only Minecraft and NeoForge as required runtime dependencies. Optional integrations activate when their compatible mods are present. The packaging validator rejects bundled third-party JARs and unexpected runtime dependency declarations.

Changed entity brains, blocks, collision behavior, and moving coordinate frames can affect an observation. Compatibility claims follow the tested environments recorded in [NEXT](NEXT.md).

## Optional integrations

`dev.observatory.api.integration.ObservatoryIntegrations` lets an add-on declare a capability and the runtime mod IDs it needs. The registry exposes capability states and runs a registered inspector when its required mods are present. [Java SDK setup](API.md#use-the-java-sdk)

| Java entry point | Purpose |
| --- | --- |
| `isModLoaded(modId)` | Query the mods loaded in this runtime. A multiplayer client sees its own mod list. |
| `capabilities()` | Discover registered capability IDs, labels, required mods and status. An integration can be `AVAILABLE`, `MISSING_MODS`, or `FAILED`. |
| `registerBlockInspector(capability, inspector)` | Register an inspector under a namespaced capability ID. Registration reports `REGISTERED`, `DUPLICATE`, or `LIMIT_REACHED`. |
| `inspectBlock(viewer, position)` | Request a stationary block inspection for a connected viewer on the logical server thread. Outcomes are `OK`, `DENIED`, `UNAVAILABLE`, `RATE_LIMITED`, and `UNSUPPORTED_COORDINATE_FRAME`. |

A `Capability` has a namespaced ID, a display label, and one to eight distinct required runtime mod IDs. Register during mod setup and keep optional class references behind the loader check. The `BlockInspector` callback runs on the server thread and receives an immutable `BlockContext` with the dimension, block position, registry ID, and the block's declared state properties. Return an empty list for an unrelated block. Inspections read nearby loaded blocks under the viewer's permissions and the server's rate limits. An `OK` result includes the observed block and any applicable reports. A provider that throws a runtime or linkage error is marked `FAILED` for the rest of the process.

```java
import dev.observatory.api.integration.ObservatoryIntegrations;
import dev.observatory.api.integration.ObservatoryIntegrations.BlockDetail;
import dev.observatory.api.integration.ObservatoryIntegrations.Capability;
import java.util.List;

ObservatoryIntegrations.registerBlockInspector(
        new Capability("my_addon:create_axis", "Create shaft axis", List.of("create")),
        block -> block.blockId().equals("create:shaft") && block.properties().containsKey("axis")
                ? List.of(new BlockDetail("axis", block.properties().get("axis")))
                : List.of());
```

The [NeoForge example mod](../examples/java/neoforge/src/main/java/dev/observatory/examples/IntegrationExample.java) demonstrates registration, inactive dependencies, and viewer-scoped inspection.

The built-in `observatory_debug:create_blocks` capability activates with Create's `create` mod ID. It classifies stationary Create blocks and reports selected declared state properties. [Create 1.21.1 source metadata](https://github.com/Creators-of-Create/Create/blob/mc1.21.1/dev/gradle.properties)

The Create Aeronautics release bundles the `aeronautics` module alongside Simulated and Offroad. Sable uses the runtime mod ID `sable`. These IDs are available for loader checks. [Aeronautics source metadata](https://github.com/Creators-of-Aeronautics/Simulated-Project/blob/main/aeronautics/gradle.properties) · [Aeronautics release build](https://github.com/Creators-of-Aeronautics/Simulated-Project/blob/main/aeronautics-bundled/build.gradle) · [Sable source metadata](https://github.com/ryanhcode/sable/blob/main/gradle.properties)

Starting in alpha.13, `inspectBlock` reports `UNSUPPORTED_COORDINATE_FRAME` for a position in Sable's reserved plot grid or when Observatory cannot resolve its coordinate classifier. To inspect the parent world, pass a nearby parent-world block position. [Sable Companion coordinate guidance](https://github.com/ryanhcode/sable-companion#compatibility-advice)

The client can mirror [navigation charts](NAVIGATION.md#read-the-chart-in-minecraft) through JourneyMap's optional 2.0.0 API for Minecraft 1.21.1. The built-in radar works independently. [JourneyMap API](https://github.com/TeamJM/journeymap-api/blob/1.21.1_2.0.0/docs/howto.md)

### ComputerCraft rope observations

With CC:Tweaked, Simulated, and Sable present, a placed computer can call
`observatory.getWinch(side)` for the Simulated winch on one of its six
local sides. The ordinary Create Avionics `rope_winch` peripheral remains
available. The Lua call schedules one server-thread snapshot of the
adjacent winch and up to two already-loaded attachment blocks.

A result includes `id` (the owned rope UUID), `tick` (server game tick),
`restLength`, and `minLength` and `maxLength` in blocks. `restLength` is
the deployed segment goal. `pathLength`, if available, is the actual
stretched path and can vary with sag and contact. `start` and `end` can
include parent-world positions and Sable craft UUIDs with pivot-relative
attachment coordinates. `payload` exists when the winch block matches
exactly one endpoint and the attachment below it belongs to a distinct,
loaded Sable craft. It gives the payload UUID, parent-world `anchorY`,
pivot-relative `anchorLocalY`, direct `span`, positive vertical `drop`,
and the payload pose as a parent-world pivot and local-to-world
quaternion. These observations carry no motion commands or chunk tickets.
A missing or incompatible read returns `nil, reason`; a rope can still
report its deployed length when it has no resolvable payload.

The checked method descriptors target CC:Tweaked 1.120.2, the Simulated
build in Create Aeronautics 1.3.2, and Sable 2.0.6. See [NEXT](NEXT.md)
for validation before using the observations to control a winch.

## Client and server roles

The client provides selection, the command-opened GUI and world overlays. The logical server collects authoritative state and answers bounded diagnostic requests. The integrated server in singleplayer uses the same request/response protocol as a dedicated server.

Full diagnostics require a compatible Observatory protocol on the inspecting client and server. Use the same build on both sides when testing. Alpha.9 through alpha.36 use protocol 8, alpha.37 uses protocol 9, alpha.38 through alpha.42 use protocol 10, alpha.43 through alpha.45 use protocol 11, alpha.46 uses protocol 12, alpha.47 uses protocol 13, alpha.48 and alpha.49 use protocol 14, alpha.50 through alpha.52 use protocol 15, alpha.53 uses protocol 16, and alpha.54 uses protocol 17. The Java integration API starts with alpha.10 and requires the mod on the side calling it. Java scan jobs start with alpha.11 on the server. Client controls and optional block inspectors start with alpha.12. Alpha.7 and alpha.8 use protocol 7. Server permissions govern authoritative inspection in Survival, Creative, Adventure and Spectator. A dedicated server must start without loading client rendering classes. [Server settings](ONBOARDING.md#inspector-controls-and-server-settings)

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

**Structure borders** uses Minecraft's stored generated-structure metadata in stationary world coordinates. It can describe a modded generated structure when the server exposes its bounds through the same metadata. The browser map can locate loaded Aeronautics sub-levels by their pose in the parent world. Moving terrain, collision and pathfinding overlays still need frame-aware sampling and rendering. [Browser world map](WORLD_MAP.md) · [Sable Companion developer guide](https://github.com/ryanhcode/sable-companion#compatibility-advice)

Each released version should publish a tested-environment matrix. “Tested with this pack” must identify its manifest/configuration snapshot, Minecraft version, and loader version, rather than claiming universal All of Create compatibility.

## Primary references

- [NeoForge 21.1.265 artifacts](https://maven.neoforged.net/releases/net/neoforged/neoforge/21.1.265/)
- [NeoForge 1.21–1.21.1 development prerequisites and testing](https://docs.neoforged.net/docs/1.21.1/gettingstarted/)
- [NeoForge logical and physical sides](https://docs.neoforged.net/docs/1.21.1/concepts/sides/)
- [NeoForge 1.21.1 networking payloads](https://docs.neoforged.net/docs/1.21.1/networking/payload/)
- [CurseForge profile types and loader compatibility](https://support.curseforge.com/support/solutions/articles/9000196904-creating-a-custom-profile-modpack)
