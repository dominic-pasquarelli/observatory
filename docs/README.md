---
title: Documentation index
status: living
updated: 2026-12-13
---

# Documentation index

Start with [NEXT](NEXT.md) to resume work. This small index is maintained by hand; there is no generated-map or audit command implied by its presence.

| Canonical document | Owns |
| --- | --- |
| [Project README](../README.md) | Product introduction and short navigation |
| [Agent instructions](../AGENTS.md) | Working agreements and correctness constraints |
| [NEXT](NEXT.md) | Current implementation, verified state, blockers and next action |
| [Onboarding](ONBOARDING.md) | Cold-start development and testing setup |
| [Architecture](ARCHITECTURE.md) | Components, module seams, protocol and data-quality semantics |
| [Integration API](API.md) | Java SDK, server scan jobs, observer permissions, versioned JSON and examples |
| [Client controls](CLIENT_API.md) | GUI-to-Java mapping for inspection, panel navigation, overlays, recordings and exports |
| [Browser world map](WORLD_MAP.md) | Map access, coverage, moving markers, the seed explorer and HTTP schema |
| [Airship telemetry](AIRSHIP_TELEMETRY.md) | Pose, velocity, flight history, HTTP routes and Java access |
| [Waypoints and approaches](NAVIGATION.md) | Shared pins, chart editing, live airship guidance, minimaps and publisher access |
| [Ship control relay](SHIP_CONTROL.md) | Controller manifests, flight intents, command queues, acknowledgements and controller credentials |
| [Villager tools](VILLAGER_TOOLS.md) | Intended user behavior and overlay interpretation |
| [Mob terrain and enclosures](MOB_TERRAIN.md) | Fence selection, enclosure rosters and horse pairing, gate comparisons and path design |
| [Farm diagnostics](FARM_DIAGNOSTICS.md) | Species spawn overlays, Nearby spawner rows, horse comparison, and allay diagnostics |
| [Spawner check](SPAWNERS.md) | Checking a placed spawner: where attempts land and what stops them, the count box to clear, the player range, the spot that runs several spawners, and the odds |
| [Bee check](BEES.md) | Checking an apiary from a hive: reachable airspace, flowers and hazards, observed problems, and the replayed bee model with its limits |
| [Village check](VILLAGE_CHECK.md) | Checking a village from a bell or one villager: the walk area, each villager's planned routes now and through a day, where they fall short, and why |
| [Enderman teleport check](ENDERMEN.md) | Where an enderman's random and chase teleports land and how likely each try is, what makes it teleport, the stare that angers it, and the blocks it takes and places |
| [Wander odds](WANDER_ODDS.md) | Where a selected mob's random strolls are likely to go: next-pick odds, area pull and path cost, why deep ground draws more wanders, and which mobs are modelled |
| [Block color palette](PALETTE.md) | Finding blocks by color, texture tiles and preview walls, gradients, texture mixes, harmonies, effort flags, saved palettes and how block colors and patterns are read |
| [Site plans](SITES.md) | Marking a real place, keeping blocks, style guides with roles, patterns and blends, style packs, painting, ghosts and building a site, in the world or on a ship |
| [Compatibility](COMPATIBILITY.md) | Supported-environment policy and limits |
| [Testing and updates](TESTING_AND_UPDATES.md) | Validation levels, evidence and installation contract |
| [Roadmap](ROADMAP.md) | Milestone goals and acceptance criteria |
| [Improvement backlog](IMPROVEMENT_BACKLOG.md) | UX and performance review findings and their resolution status |
| [Decisions](decisions/README.md) | Numbered architectural decisions and tradeoffs |
| [Documentation practice](DOC_SPEC.md) | Placement, freshness and handoff rules |
| [Audit log](audit-log.md) | Dated checks actually performed and limitations |

Add new documents here. Module-specific implementation notes should live beside the module they explain; keep project-wide contracts here and the numbered decision log unified.
