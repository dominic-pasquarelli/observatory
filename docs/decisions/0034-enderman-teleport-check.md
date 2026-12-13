# 0034. Work out enderman teleport odds exactly from the engine's own draw and landing rules

Date: 2026-12-13

Status: Accepted

## Context

The owner asked for endermen to show more about their teleports, and chose four parts: a landing map with odds for the random teleport, what triggers a teleport, the chase teleport with the stare that starts it, and block pickup and placing. In Minecraft 1.21.1 and NeoForge 21.1.265 these are mechanical:

- `EnderMan.teleport()` draws X and Z evenly within ±32 of the enderman, and Y as its own height plus `nextInt(64) - 32`. `teleportTowards` draws X and Z evenly within ±4 of a point 16 blocks toward the target's eyes, and Y plus `nextInt(16) - 8`, moved by the same direction.
- The private `teleport(x, y, z)` walks down while the block doesn't block motion, stopping at the bottom of the world. The block reached must block motion and hold no water. NeoForge then fires `EntityTeleportEvent.EnderEntity`, which a mod can cancel or redirect. `LivingEntity.randomTeleport` walks down again from the drawn block, keeping the drawn height's fraction, until the block under the feet blocks motion. The body must then pass `noCollision` (blocks under `BlockCollisions` rules, solid entities, the world border) and `!containsAnyLiquid`.
- Triggers are damage not dealt by a living entity (9 in 10), water through drown damage every tick, daylight per tick, up to 64 tries for a projectile or thrown potion, and, in `EndermanLookForPlayerGoal`, a random teleport when the chased player looks from closer than 4 blocks and a chase teleport toward a player further than 16 blocks away.
- Asking the engine is not an observer's query. Calling the teleport moves the enderman and uses its random source, and the first downward walk calls `Level.getBlockState`, which loads chunks.

## Decision

- **Exact odds, not sampling.** The pure package `dev.observatory.teleport` holds the arithmetic, with no game classes:
  - `TeleportDraw` gives both draws' squares and heights and each column's share. It reuses `AttemptSpread.strips` through a new overload that takes the share function, so spawner and enderman cutting stay one implementation.
  - `Descent` follows both downward walks over a column of classified blocks.
  - `BodyCuts` places cuts across a column wherever a body edge crosses a block boundary (`half` and `1 - half` past each block) or an entity box's edge. Between cuts the body overlaps the same full blocks, fluids and entities, so testing each piece's middle is exact. Partial shapes nearby add quarter cuts, and the result says the odds there are close, not exact.
  - `LandingTally` adds up shares by outcome and landing block, and works out the 64-try failure bounds.
- **Server scan.** `server.TeleportScan` runs on the server thread in budgeted slices over `WorldAreaScan.LoadedTerrain`, column by column. It caches each column's classes, and draws that come down to the same feet height share one body test. The body test copies `BlockCollisions`' cursor rules (outer ring only for tall shapes, edges only for moving pistons) with an `EntityCollisionContext` for the enderman standing there. Solid entities are copied as boxes when the check starts, at most 512, filtered by `canCollideWith`. A column in an unloaded chunk, a body overlapping one, or a drop deeper than 384 blocks counts as unknown, with a note that the game would load the chunk. Mod events are not fired; a note says mods can cancel or move a teleport.
- **Two layers.** The random layer is always computed. The chase layer goes toward the current target only when it is a player, since only `EndermanLookForPlayerGoal` teleports toward a target. Otherwise it goes toward the viewing player and is marked as a what-if.
- **Inspector details.** `server.EndermanInspector` fills an `EndermanView` on the selected `MobView`, as `WardenView` does: carried block, daylight state with `targetChangeTime` (opened by an access transformer), wetness, the viewer's distance, stare cone (`acos(1 - 0.025/d)`), mask and line of sight through loaded blocks, the chase target and whether it is a player, the mobGriefing rule, and the blocks a pickup try could take (with the goal's own outline clip) or the spots a placing try could use.
- **Protocol 17.** The query carries a `TeleportData.Request`; the snapshot carries a `TeleportData.View` after the wander view, reused by fingerprint like the other checks. Payload identifiers stay `query_v8` and `snapshot_v8`. Cells travel as offsets within 40 blocks across and a 16-bit height from the start, with 16-bit odds against the largest. At most 4,096 random cells and 1,024 chase cells are sent, likeliest first. The reader bounds every list, flag, share and draw size.
- **Rate and lifetime.** A viewer may start a check at most every 60 ticks. A result expires after 6,000 ticks or when the enderman leaves the viewer's inspection radius.
- **Client.** For an enderman, **Teleport odds** takes the Inspector button slot of **Compare open gates**, which has no meaning for a mob that teleports. Wording lives in `TeleportText`. Tiles reuse the wander heat colors against an even share; failed landings are red (no room) or blue (fluid). **Teleport** in Overlays picks one layer, and the HUD legend shows the layer and one try's chance of landing.
- **Tests.** Unit tests replay the engine's draw formulas and check descent and cutting cases. GameTests compare 1,500 seeded draws, one by one, with the engine teleport called by reflection in a sealed arena. They compare the integrated odds with 20,000 engine draws over loaded chunks, and they check that a check leaves the enderman, its random source, the level's random source, the time, loaded chunks and entities unchanged. Only tests call the engine teleport.

## Consequences

- The odds are exact for the vanilla rules on full blocks, fluids and entity boxes as they stand, and close beside partial shapes. They say nothing about how often a trigger fires beyond the per-tick rates shown.
- `TeleportScan` copies engine code. Each Minecraft or NeoForge update needs `TeleportScanGameTests` and a review of the methods listed in [Enderman teleport check](../ENDERMEN.md#engine-methods-to-review-on-an-update).
- Mods that change enderman AI or teleports still read as vanilla, with a note. Supporting one means a reviewed rule and a parity test.
- A Java SDK call, JSON export and a browser map layer are not part of this decision.
