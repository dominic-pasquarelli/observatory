---
title: Enderman teleport check
status: living
updated: 2026-12-13
---

# Enderman teleport check

Endermen move by teleporting, so a walking path tells you little about where one goes next. The **teleport check** works out where an enderman's teleports can land from where it stands, and how likely each try is to work. The Inspector also says what would make it teleport now, whether your look would anger it, and which blocks it could take or set down. Use it to see why endermen pile up in one corner of a farm, why one arrow sends it nowhere, or whether a build is safe from block theft. [Decision](decisions/0034-enderman-teleport-check.md)

This is a **rules check**. It works out the exact odds the vanilla 1.21.1 rules give on the blocks and entities as they stand. It doesn't record teleports and doesn't make the enderman teleport. A mod can cancel or move a teleport through NeoForge's teleport event; the check doesn't ask mods, and says so.

## Check an enderman

1. Select an enderman: left-click it in Inspect mode, or pick it in **Nearby**. The **Inspector** shows its triggers, your stare, its chase and its blocks straight away.
2. Choose **Teleport odds** at the bottom of the **Inspector**. For an enderman this button takes the place of **Compare open gates**.
3. Wait a moment while the server follows every draw. The title shows progress.
4. Read the result at the top of the **Inspector** details. Close the panel to see the tiles in the world. They stay until you press **Clear teleport** or check another enderman.
5. In **Overlays**, **Teleport** switches between **Random landings**, **Chase landings**, **Failed landings** and **Off**. The **HUD legend** names the layer shown and one try's chance of landing.
6. A new check can start at most every three seconds per player. A result expires after five minutes, or once the enderman leaves your inspection radius.

| Layer | Drawn in the world |
| --- | --- |
| **Random landings** | Where a random teleport lands, one tile per landing block. A random teleport follows damage, daylight, water and a stare from close up. |
| **Chase landings** | Where a teleport toward the player it chases lands, with a violet outline round the square it draws in. |
| **Failed landings** | Where random teleports come down but fail: red where the body has no room, blue where it would touch water or lava. |

Landing tiles compare each block with an **even share**, the chance it would have if every landing block were equally likely. About even is faint white, likelier is magenta and less likely is blue, as in [wander odds](WANDER_ODDS.md). A white box marks where the enderman stood when checked; the odds start from there, not from where it is now.

## How a teleport lands

A **random teleport** picks a point evenly in a square 64 blocks across centred on the enderman, and a height from 32 below to 31 above its feet in whole blocks. A **chase teleport** picks a point evenly in an 8-block square whose centre is 16 blocks from the enderman toward the player, and a height 8 below to 7 above, moved up or down the same way.

The game then takes the drawn point down its block column twice:

1. It walks down from the drawn block until a block blocks movement. If there is none before the bottom of the world, the try fails. If that block holds water, such as a waterlogged slab or stairs, the try fails even when there is dry ground below.
2. It starts again at the drawn block and lowers the feet until the block under them blocks movement. The drawn height's fraction is kept, so the feet may hang in the air above the floor by part of a block until the enderman falls.

The two walks differ. A point drawn inside a solid ceiling passes the first walk, because the ceiling blocks movement, and the second carries it down through the cave to the floor below.

At the landing spot, the try fails if the enderman's 0.6 × 2.9 body would overlap a block, a boat, a shulker or another solid entity, or the world border. It also fails if any block the body touches holds water or lava. Otherwise it lands.

Leaves, glass and slabs block movement. Cobweb, bamboo shoots, carpets, plants and fluids don't.

## What the result means

- **Lands**: the chance that one try lands. The rest is split by why it fails: no floor, water on the floor, too little room, fluid at the body, and unknown.
- **An arrow fails all 64 tries**: an arrow, trident or splash potion never hurts an enderman. It tries up to 64 random teleports instead. If all of them fail it stays where it is, still unhurt. The chance is the first number to the 64th power. When some draws are unknown, it shows a range.
- **Lands in N blocks**: how many blocks a try can land in. At most 4,096 for a random teleport and 1,024 for a chase are drawn, likeliest first; the result says when it cut the rest.
- **Unknown**: draws over chunks that aren't loaded, or that drop more than 384 blocks. The game loads a chunk to look at it; the check never does, so those draws are counted as unknown rather than guessed.
- The odds are exact for full blocks, fluids and entity boxes. Beside slabs, fences and other partial shapes they are worked out at quarter-block steps across, so they are close, not exact. The result says when that applies.

## What makes it teleport

The **Inspector** reads these from the enderman as it is now:

| Trigger | What happens |
| --- | --- |
| **Water** | Water, rain or a bubble column hurts it every tick, and each hurt tries a random teleport 9 times in 10. It escapes almost at once unless no try can land. |
| **Daylight** | In daytime, under open sky, when the light at its eyes is above 0.5 and it hasn't changed target for 30 seconds, it rolls each tick. At full light that is about 4% a tick, or roughly a 56% chance each second. |
| **Damage** | Damage that doesn't come from a mob or player, such as fire, lava, a fall or a cactus, tries a random teleport 9 times in 10. Melee damage from a mob or player doesn't. |
| **Projectiles** | An arrow, trident or splash potion tries up to 64 random teleports instead of hurting it. |
| **Stare up close** | While it chases a player who looks at it from closer than 4 blocks, it teleports away at random. |
| **Chase** | While it chases a player more than 16 blocks away who isn't looking at it, it tries a chase teleport after about 1.5 seconds, then every tenth of a second until one lands. It never teleports toward a mob it targets. |

Each trigger makes one try, or 64 for a projectile, so a try that fails leaves it standing.

## Your stare

The **Inspector** shows how far you are and how close to its eyes you must look to anger it. The allowed angle narrows with distance: about 6° at 4 blocks and about 2° at 30. It also says whether it is in your line of sight, and whether you are looking at it now. A carved pumpkin, or any helmet a mod marks as an ender mask, stops your stare from angering it. Past its 64-block follow range a stare does nothing.

## Blocks it takes and places

With the **mobGriefing** rule on:

- **Empty-handed**, about once a second it tries to take a block. Each try picks one spot about 2 blocks either way across, from its feet up to 3 blocks higher. The spot must hold a block endermen can carry, such as grass, dirt, sand, flowers, pumpkins, melons or TNT. A line from the middle of the enderman's own column, at that height, must reach the block before any other. The Inspector lists those blocks with each one's chance per try.
- **Carrying a block**, about once every 100 seconds it tries to set it down within a block either way across, at its feet or one block higher. The spot must be air with no entity in it, above a full block that isn't bedrock or on the place-on blacklist tag, and the block must be able to stay there. The Inspector lists the spots.

A mod can still forbid griefing through NeoForge's event, which the Inspector doesn't ask.

## Limits

- The check reads only loaded chunks, never loads one, and changes nothing about the enderman: not its position, target, carried block, random numbers, goals or the time. It never calls the game's teleport.
- Solid entities are read once when the check starts, up to 512 of them. A boat that moves afterwards isn't followed; check again.
- Endermen with a mod's AI, or a mod that changes the teleport rules, still read as vanilla. A note says that mods can cancel or move a teleport.
- The odds are for one try. How often it tries depends on the triggers above.

## Engine methods to review on an update

`EnderMan.teleport()`, `teleport(double, double, double)`, `teleportTowards`, `hurt`, `customServerAiStep`, `isLookingAtMe`, `EndermanLookForPlayerGoal`, `EndermanTakeBlockGoal`, `EndermanLeaveBlockGoal`; `LivingEntity.randomTeleport`; `CollisionGetter.noCollision`, `BlockCollisions`, `Level.containsAnyLiquid`, `BlockStateBase.blocksMotion`. Run `TeleportScanGameTests` after any change.
