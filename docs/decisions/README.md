# Architecture decision log

Decisions record why the implementation should take a particular shape. Their acceptance does not establish that the code exists or that tests passed; see [NEXT](../NEXT.md) for that evidence.

| ADR | Status | Decision |
| --- | --- | --- |
| [0001](0001-neoforge-first-client-server.md) | Accepted | NeoForge first, with a server/client boundary and portable core |
| [0002](0002-observation-and-time-preview.md) | Accepted | Separate observations, estimates and time preview from world mutation |
| [0003](0003-resumable-documentation.md) | Accepted | Canonical docs, a short resume point and explicit evidence levels |
| [0004](0004-targeted-installation.md) | Accepted | Targeted artifact installation with rollback; privacy is independent |
| [0005](0005-seed-derived-overlays.md) | Accepted | Authorize seed-derived overlays separately from ordinary inspection |
| [0006](0006-client-view-fallback.md) | Accepted | Use synchronized mob observations when authoritative server inspection is unavailable |
| [0007](0007-read-only-integration-api.md) | Accepted | Publish a Java SDK and versioned JSON observations |
| [0008](0008-viewer-owned-scan-jobs.md) | Accepted | Share the server inspection budget with viewer-owned Java scan jobs |
| [0009](0009-shared-client-controls-and-optional-inspectors.md) | Accepted | Share panel control state with the SDK and gate optional providers on loaded mods |
| [0010](0010-loopback-browser-map.md) | Accepted | Serve bounded world map frames from an opt-in loopback listener |
| [0011](0011-published-airship-telemetry.md) | Accepted | Share bounded airship telemetry between the map, SDK and scoped HTTP routes |
| [0012](0012-save-scoped-navigation.md) | Accepted | Share saved waypoints and revisioned approaches between readers and editors |
| [0013](0013-live-browser-assets.md) | Accepted | Activate verified browser bundles on the running map listener |
| [0014](0014-landing-zones-curved-legs-and-obstructions.md) | Accepted | Add landing zones, curved legs, drawn obstructions and published reference geometry |
| [0015](0015-ship-control-relay.md) | Accepted | Relay ship control commands to external controllers; Observatory never actuates |
| [0016](0016-airfields-sids-stars-and-charts.md) | Accepted | Add airfields, SIDs and STARs built from shared fixes, and printable charts |
| [0017](0017-direct-map-editing.md) | Accepted | Open the in-game map link with editing, and edit navigation by selecting and dragging on the map |
| [0018](0018-client-block-color-palette.md) | Accepted | Read block colors on the client from loaded models and textures, match in OKLab, and save palettes per profile |
| [0019](0019-palette-textures-walls-and-variation.md) | Accepted | Show palette blocks as flat texture tiles and preview walls, add texture mixes, and list vanilla blocks first on ties |
| [0020](0020-palette-pattern-similarity-and-effort-flags.md) | Accepted | Keep texture mixes to one look with a measured pattern summary, and let players avoid or hide high-effort blocks |
| [0021](0021-walking-rule-pen-check.md) | Accepted | Judge pens with the residents' own walking rules, without touching the server's path cache |
| [0022](0022-per-view-terrain-swaps.md) | Accepted | Swap browser terrain levels per view, hand Explore over in time, and give the 3D overview texture-matched colors |
| [0023](0023-seed-explorer.md) | Accepted | Predict biomes, structures and slime chunks from the server's own worldgen, and compare them with loaded chunks |
| [0024](0024-bee-check.md) | Accepted | Check apiaries with the bees' own flight rules and a vanilla bee model replayed on a copy of the terrain |
| [0025](0025-village-check.md) | Accepted | Check villages with the villagers' own path search, from where they stand and through a day |
| [0026](0026-wander-odds.md) | Accepted | Work out exact wander odds from the engine's own random-position rules |
| [0027](0027-panel-navigation-and-readable-overlays.md) | Accepted | Group the panel's tabs in a sidebar and make overlays say what they are |
| [0028](0028-spawner-rows-in-nearby.md) | Accepted | List loaded spawners in Nearby and check the one chosen |
| [0029](0029-palette-refinement-and-room-designer.md) | Accepted | Let the player refine palette suggestions, and plan a room from required blocks |
| [0030](0030-palette-build-mode-and-color-picker.md) | Accepted | Help place palette patterns from the inventory, and pick colors with a full picker |
| [0031](0031-map-go-to-and-area-surveys.md) | Accepted | Pick Go to points on the map, and survey an area through the ship's controller |
| [0032](0032-spawner-check.md) | Accepted | Check placed spawners with exact attempt odds, the count box and player range |
| [0033](0033-site-plans.md) | Accepted | Plan the look of a real place with site plans, style guides and build mode |
| [0034](0034-enderman-teleport-check.md) | Accepted | Work out enderman teleport odds exactly from the engine's own draw and landing rules |

Number new decisions sequentially. Preserve their history when superseded and link to the replacement. Proposed decisions name a revisit trigger in [NEXT](../NEXT.md).
