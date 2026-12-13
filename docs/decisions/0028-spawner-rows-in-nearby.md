# 0028. List loaded spawners in Nearby and check the one chosen

Date: 2026-12-13

Status: Accepted

## Context

The spawner check has existed since alpha.6, but only as a layer in **World** that checked the nearest loaded spawner. The owner looked for spawners in **Nearby**, beside the mobs they produce, did not find them, and concluded the mod had no way to see what a spawner was doing. With two spawners close together there was also no way to say which one to check.

## Decision

- **Spawners are rows in Nearby.** The server adds the loaded monster spawners around the player to the snapshot it already sends: the 32 nearest, with a truncated flag when there are more. Each row gives the mob, the distance and whether the spawner is active or waiting for a player in range. A **Spawners** category filters to them, and the category that showed every mob is now **All**.
- **A row or a click chooses the spawner.** Inspecting a row, or left-clicking a spawner in Inspect mode, sends a World request that names that spawner by dimension and position. The server validates the target like any other request and never falls back to a different spawner: if the chosen one is gone, the answer says so. **Clear** returns to checking the nearest.
- **Protocol 15.** The snapshot gains the rows and the World request gains the optional target, so client and server must both run alpha.50. The JSON export adds `snapshot.spawners` within schema 1.
- **Rows read, never touch.** Rows come from block entities in chunks that are already loaded and ticking, read on the server thread. Building them reserves nothing, advances no spawn delay and loads no chunk.

## Consequences

- The row's state is the spawner's own activation test and delay at the time of the snapshot. Why a particular attempt fails is still the World check's job; the row is the way in, not a second diagnosis.
- Spawners beyond the 32 nearest are not listed. The truncated flag says so; it is not a claim that no others exist.
- Trial spawners, and modded spawners that are not the vanilla spawner block entity, are not listed.
- Checked by unit tests and server GameTests. The packet path between a separate client and server and the row list in a real farm are unchecked. [Gate 13](../TESTING_AND_UPDATES.md#validation-gates)
