---
title: Block color palette
status: living
updated: 2026-12-09
---

# Block color palette

The **Palette** tab finds blocks by color. Type a hex color or a block name, take a color from a block in the world, blend a gradient, mix similar blocks for texture, or ask for colors that go with one you have. Results show as block textures, and a preview wall shows how blocks look side by side. Keep the blocks you like in saved palettes and copy them as hex colors or block IDs.

The palette is client-only. It reads your own block models and textures, including resource packs and installed mods, and needs no server permission. It doesn't change the world, your inventory or the server. [Decision](decisions/0018-client-block-color-palette.md) · [Java calls](CLIENT_API.md#find-blocks-by-color)

## Open the palette

Open the panel and choose **Palette**, or press **7** while no text box in the panel has focus. The first time you open it in a session, Observatory reads every block's colors. The header counts progress. It reads for at most 4 ms each tick, so the game keeps running. It reads again after you change resource packs.

The tab has five modes along the top:

| Mode | What it does |
| --- | --- |
| **Match** | Shows the blocks closest to a color or to another block |
| **Gradient** | Blends 2 to 6 colors and chooses a block for each step |
| **Variation** | Mixes a few blocks of nearly the same color, so a surface looks weathered instead of flat |
| **Harmony** | Suggests blocks for colors that go with the current color |
| **Palettes** | Reviews, reorders, renames and copies your saved palettes |

### Tiles, list and preview wall

The two buttons at the right of the modes switch how results look:

- **Tiles** (the default) shows each block as its texture. Hover a tile for its name, color and notes. The line under the tiles describes the selected one. Arrow keys move the selection.
- **List** shows one row per block, with its name, color, distance and notes.

Tiles show the face the **Faces** filter compares: the block seen from above, or from the south side. With **All faces**, a tile shows the side, unless the block is mostly seen from above, like a carpet or a rail. A small mark in a tile's corner means the block is already in the active palette. In Gradient and Harmony, a bar along a tile's bottom edge shows the ideal color it stands for.

In **Gradient**, **Harmony** and **Palettes**, **Preview** replaces the results with a wall of the blocks, edge to edge. **Results** goes back. Choose the wall's **Pattern** at the right of the header:

| Pattern | Layout |
| --- | --- |
| **Bands** | Each block in its own band, left to right |
| **Noisy blend** | Bands whose edges mix into their neighbors |
| **Scatter** | Each block placed at random |
| **Patches** | Clumps of each block, shading from lighter blocks to darker ones |

Gradient offers Noisy blend and Bands. **Shuffle** lays a scattered, patchy or blended wall out again. Click a block in a wall to select it. View, preview and pattern choices last until you quit.

## Find blocks like a color or a block

In **Match**, type into **Color or block**:

- a color: `#A2834F`, `#A84`, `0xA2834F` or `A2834F`;
- or part of a block's name or ID, such as `oak pl` or `minecraft:terracotta`. Click a block in the list to use its color.

The results show the 40 closest blocks, each with its color, its distance and notes. **ΔE** is the distance between two colors in the OKLab color space, scaled by 100. Below about 2, two colors are hard to tell apart side by side; above about 10 they are clearly different.

Click a block to select it. Then:

- **Add to palette**, Enter or a double-click adds the block to the active palette;
- **Use as source** searches from that block's color instead.

### Take a color from the world

Choose **Pick block**. The panel closes. Left-click a block to take its color as it looks where it stands, biome tint included; right-click cancels. The click doesn't break, use or attack anything. The panel then reopens with that block as the source.

You can also bind **Pick block color into Palette** in Minecraft's controls. It's unbound by default. Press it while aiming at a block to open the palette with that block's color. In **Gradient** it replaces the selected stop.

### Filters

The row under the results narrows what the palette suggests. Every mode except **Palettes** uses it.

| Filter | Choices |
| --- | --- |
| Faces | **All faces**, **Top faces** or **Side faces**. Logs, grass and many machines look different on top than on their sides. |
| Blocks | **Full blocks**: opaque full cubes such as stone, planks, wool and concrete. **Cubes & glass**: anything that fills its block, including glass, ice and leaves. **All placeable**: every block with an item, including slabs, stairs, plants and decorations. |
| Texture | **Any texture**, or **Even texture** to leave out busy patterns such as bricks, ores, cobblestone and log bark |
| Mods | **All mods**, or **Minecraft only** |
| Flags | **Flags on**, or **Flags off** to suggest blocks you flagged as well. See [Flag high-effort blocks](#flag-high-effort-blocks). |

A grass block's **All faces** color is mostly its four dirt sides. Choose **Top faces** to match the grass itself.

Blocks without an item, such as water or a wall torch, and operator-only blocks, such as command blocks, are never suggested.

### Flag high-effort blocks

Some blocks cost far more to gather than their color is worth. Select a block in any mode except **Palettes**, then click **Flag** in the bottom row to cycle its flag:

- **Flag: avoid** ranks the block as if its color were ΔE 10 further away. It still appears when no unflagged block is that close, and a mix uses it only when no unflagged block fits. Results still show its real ΔE.
- **Flag: hide** never suggests the block while flags are on.
- **Flag: none** clears the flag.

A flagged block can drop out of the results, but **Flag** keeps acting on it until you select another block, so you can click again to hide it or clear the flag. Tiles of flagged blocks have a mark in the top-left corner: amber for avoided, red for hidden. Lists, tooltips and the details line say **Avoided** or **Hidden**. Finding a block by name always lists it, so you can change its flag later. **Flags off** suggests every block until you turn flags back on or quit, without forgetting the flags.

A new profile starts with Minecraft blocks made from rare materials avoided: gold, raw gold, diamond, emerald and netherite blocks, ancient debris, beacons, conduits, sponges, the dragon egg, lodestones, respawn anchors, gilded blackstone, heavy cores and shulker boxes. Blocks Survival can't obtain are hidden: bedrock, budding amethyst, reinforced deepslate, end portal frames, spawners, trial spawners, vaults and infested blocks. Modded blocks are never flagged until you flag them. Change any of these like other flags.

Flags are saved after each change in `observatory/block-flags.json` in your game profile, shared by every world. Until you change a flag there is no file and the starter list applies; after that, the file holds every flag and a later Observatory version won't change your list. If saving fails, the header says why. An unreadable file is handled like `palettes.json`: the starter list applies, and your next change moves the file aside.

```json
{"format":1,"blocks":{"minecraft:bedrock":"hide","minecraft:gold_block":"avoid"}}
```

## Blend a gradient

In **Gradient**, the stops sit in a row above the input. Click a stop to edit it below: type a color or a block, or use **Pick block**. **+** adds a stop after the selected one (up to 6); **−** removes it (a gradient keeps at least 2). **Steps** sets how many blocks the gradient uses, including both ends, up to 32.

The gradient blends in OKLab, so the middle of a blend keeps its brightness. Above the results, a thin bar shows the ideal colors and a strip shows the chosen blocks' textures edge to edge. Each step shows its target color and the block chosen for it.

- **Each block once** finds the set of different blocks that fits the whole gradient best. If too few blocks pass the filters, it allows repeats.
- **Repeats allowed** takes the closest block for every step.

**Add all steps** adds every step's block to the active palette in order, skipping blocks already there.

## Mix blocks for texture

**Variation** builds a mix for one surface instead of a blend from one color to another. Type a color or block, or use **Pick block**, like in Match. The first block, the **base**, is that block, or the block closest to that color. The others look nearly the same:

- **Blocks** sets how many blocks the mix uses, 2 to 6, including the base.
- **Spread** sets how far the others may stray from the base: **Subtle** up to ΔE 5, **Medium** up to 9, **Bold** up to 15. A change of hue or saturation counts three times as much as a change of lightness, because weathered surfaces mostly get lighter and darker: a grey stone mix gets other greys, not dirt. Within the spread, each block is chosen to be as different as possible from the blocks already in the mix. Blocks with exactly the same texture average, such as a mod's copy of a vanilla texture, are never chosen together.
- **Material** keeps a mix to one material. **Same material**, the default, uses only blocks mined with the same tool as the base: pickaxe, axe, shovel, hoe, or none for blocks such as wool and glass. Stone then mixes with stone and wood with wood, not with grey wool. **Any material** allows every block whose color fits, such as gravel in a stone path. Either way, some blocks join only a mix whose base is the same kind: ores; blocks with a front, such as pistons, observers and glazed terracotta; blocks with a block entity, such as chests, furnaces, crafters and machines; and infested blocks, which hide a silverfish. Mods mark their ores and tools with the same tags and reuse the same direction property, so their blocks follow the same rules.
- **Look** keeps a mix to one kind of texture. **Similar look**, the default, uses only blocks whose texture pattern resembles the base's: about as busy, and striped, tiled or plain the same way. Stone then mixes with andesite, not stone bricks, cobblestone or polished tuff's tiles, and not Chipped's gridded concrete. **Any look** allows every pattern. Minecraft alone has few look-alikes: a vanilla stone mix stays subtle, and no planks-like block is close enough in color to oak planks, so a vanilla wood mix needs **Any look**. Decorative mods such as Chipped add many look-alikes.
- **Pattern** lays out the wall as **Patches** or **Scatter**. **Shuffle** lays it out again.

The mix shows as a row of tiles over a wall that previews it. Each tile shows its share of the wall. Select a tile, then:

- **−** and **+** use less or more of it. The base starts twice as common as each other block.
- **Swap** replaces it with another block that fits the spread, never one that looks exactly like a block already swapped out. Press again for more choices. If no other block fits, the header says so and names what to loosen. The base can't be swapped; choose another color or block instead.
- **Add mix to palette** adds every block in the mix to the active palette.

With **Any look**, Chipped or Rechiseled can add patterned variants such as striped or gridded stone. **Even texture** keeps any mix to plain textures.

The header says which color the mix reads as from a distance. If fewer blocks than asked for fit, it says so and names what to loosen: a wider spread, **Any look**, **Any material** or the filters.

## Find colors that go together

**Harmony** starts from the same source as Match and suggests three blocks for each related color:

| Scheme | Colors |
| --- | --- |
| **Complement** | The hue opposite this color |
| **Analogous** | The hues 30 degrees either side |
| **Triadic** | Two hues a third of the way around the color wheel |
| **Split** | The two hues beside the opposite one |
| **Shades** | Darker and lighter versions of the same hue |

Turning the hue of a nearly grey color barely changes it, and the header says so. For a grey, choose **Shades**.

In tiles, each related color starts a row with a plain color tile, followed by its blocks. **Preview** shows the source block beside the closest block for each related color.

## Saved palettes

The strip at the bottom shows the active palette's textures in every mode. Click one to use it as the source, or as the selected stop in Gradient. **Palettes** shows its blocks in order:

- **Remove**, or Delete, removes the selected block. **↑** and **↓** move it.
- **Preview** shows the palette as a wall, in any of the four patterns.
- **Copy hex** copies one `#RRGGBB` per line. **Copy IDs** copies one block ID per line.
- **<** and **>** switch palettes. Edit the name in the middle and press Enter. **New** starts an empty palette. **Delete** asks for a second click.

A palette holds up to 64 blocks, and you can keep up to 32 palettes. A block appears once in a palette, with the color it had when you added it: a picked grass block keeps its biome's green.

Palettes are saved after each change in `observatory/palettes.json` in your game profile, shared by every world. If saving fails, the change lasts until you quit and the **Palettes** header shows why. If Observatory can't read the file, it leaves the file in place and starts empty. Your next change moves the unreadable file aside as `palettes.json.unreadable-<time>`.

```json
{"format":1,"active":0,"palettes":[{"name":"Roofs","blocks":[{"id":"minecraft:dark_oak_planks","color":"#442C15"}]}]}
```

## How colors are read

Observatory reads each block's model as the game draws it. For each face, it averages the texture's visible pixels in linear light, weighted by face area and pixel opacity. Animated textures average all their frames. Tiles and walls draw the same model faces flat, without lighting. Notes explain exceptions:

| Note | Meaning |
| --- | --- |
| **Biome tint** | The color depends on where the block stands. Results show the default tint; **Pick block** takes the real one, and a picked block keeps it in palette tiles and walls. |
| **Approximate** | The game draws this block another way, such as a chest or a sign. The color and tile come from its particle texture. |
| **See-through** or **Partial** | Glass, leaves or a block that doesn't fill its space |
| **Falls** | Sand, gravel, concrete powder and other blocks that fall |
| **Light** | The block gives off light |
| **Infested** | Hides a silverfish; looks exactly like the block it copies |
| **No item** | Shown only when picked from the world |
| **Avoided** or **Hidden** | You flagged the block; see [Flag high-effort blocks](#flag-high-effort-blocks) |
| **In palette** | Already in the active palette |
| **Not installed** | A saved block that this profile doesn't have. It keeps its saved color. |

A color average can't show a texture's pattern: bricks and planks can share a color but look different. Tiles show the pattern. **Similar look** keeps mixes to one kind of pattern, and **Even texture** helps when a flat look matters.

For **Similar look**, each face also gets a pattern summary: how much its brightness varies, how colorful that variation is, how sharply neighboring pixels differ, and whether it runs in rows, columns, diagonals or larger blocks such as tiles. It's measured on a grid at most 16 cells across, so a 16-pixel texture and its 64-pixel resource-pack version measure alike. Animated textures use their first frame. A face whose pattern can't be measured counts as similar to any. The summary decides only which blocks may join a mix; Match, Gradient and Harmony compare colors alone. Shaders and block entity renderers aren't taken into account. Connected-texture blocks show their unconnected texture.

When blocks tie exactly, as when a decorative mod reuses a vanilla texture, Minecraft's own block comes first. Infested blocks come after the block they copy. Results name a modded block's ID, because mods often reuse names.

## Mods

Every installed mod's blocks are read the same way as Minecraft's. The palette was checked in a test profile with Create 6.0.10, Create Aeronautics 1.3.2, Sable 2.0.6, Chipped 4.0.2 and Rechiseled 1.2.6 and their libraries: it read 12,348 blocks in about 8 to 9 seconds of play, with no block failing. See [Gate 51](TESTING_AND_UPDATES.md#validation-gates) and the [audit log](audit-log.md) for the counts by mod.

Chipped and Rechiseled add thousands of variants of vanilla textures. Use **Minecraft only** when you want vanilla blocks alone.

## Limits

The palette was checked in integrated singleplayer worlds on Minecraft 1.21.1 and NeoForge 21.1.265, with vanilla resources and with the mods above. Resource packs and the owner's full pack still need checks. [Gate 51](TESTING_AND_UPDATES.md#validation-gates)
