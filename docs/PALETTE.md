---
title: Block color palette
status: living
updated: 2026-12-13
---

# Block color palette

The **Palette** tab finds blocks by color. Type a hex color or a block name, take a color from a block in the world, blend a gradient, mix similar blocks for texture, or ask for colors that go with one you have. Results show as block textures, and a preview wall shows how blocks look side by side. Keep the blocks you like in saved palettes and copy them as hex colors or block IDs.

With **Build**, the palette also helps you place a mix or gradient: as you place blocks from your inventory, the block the pattern wants at each spot is moved into your hand. **Replace** refills blocks you break with the pattern's block. See [Build with a mix or gradient](#build-with-a-mix-or-gradient).

To plan the look of a whole part of a build, with trim, accents around blocks that must stay and painting by hand, use the **Site** tab, which takes its materials from this one. See [Site plans](SITES.md).

The palette is client-only. It reads your own block models and textures, including resource packs and installed mods, and needs no server permission. Finding blocks never changes the world, your inventory or the server. Only build mode does, and only when you turn it on: it uses your own items and the game's normal placement. [Decision](decisions/0018-client-block-color-palette.md) · [Build mode decision](decisions/0030-palette-build-mode-and-color-picker.md) · [Java calls](CLIENT_API.md#find-blocks-by-color)

## Open the palette

Open the panel and choose **Palette**, or press **9** while no text box in the panel has focus. The first time you open it in a session, Observatory reads every block's colors. The header counts progress. It reads for at most 4 ms each tick, so the game keeps running. It reads again after you change resource packs.

The tab has six modes along the top:

| Mode | What it does |
| --- | --- |
| **Match** | Shows the blocks closest to a color or to another block |
| **Gradient** | Blends 2 to 6 colors and chooses a block for each step |
| **Variation** | Mixes a few blocks of nearly the same color, so a surface looks weathered instead of flat |
| **Harmony** | Suggests blocks for colors that go with the current color |
| **Room** | Plans wall, floor and ceiling mixes around the blocks a room must contain |
| **Palettes** | Reviews, reorders, renames and copies your saved palettes |

### Tiles, list and preview wall

The two buttons at the right of the modes switch how results look:

- **Tiles** (the default) shows each block as its texture. Hover a tile for its name, color and notes. The line under the tiles describes the selected one. Arrow keys move the selection.
- **List** shows one row per block, with its name, color, distance and notes.

Tiles show the face the **Faces** filter compares: the block seen from above, or from the south side. With **All faces**, a tile shows the side, unless the block is mostly seen from above, like a carpet or a rail. A small mark in a tile's corner means the block is already in the active palette. In Gradient and Harmony, a bar along a tile's bottom edge shows the ideal color it stands for. A padlock marks a block you locked or chose yourself.

**Gradient** and **Variation** always show a sample wall of their blocks under the tiles. In **Harmony** and **Palettes**, **Preview** replaces the results with the wall and **Results** goes back. Choose the wall's **Pattern** at the right of the header:

| Pattern | Layout |
| --- | --- |
| **Bands** | Each block in its own band |
| **Noisy blend** | Bands whose edges mix into their neighbors |
| **Scatter** | Each block placed at random |
| **Patches** | Clumps of each block, shading from lighter blocks to darker ones |
| **Fading patches** | Patches that fade into the base block through the in-between shades |

Gradient offers Noisy blend and Bands. Variation and Room offer Patches, Fading patches and Scatter. **New layout** lays a scattered, patchy or blended wall out again with the same blocks. Click a block in a wall to select it. View, preview and pattern choices last until you quit.

## Find blocks like a color or a block

In **Match**, type into **Color or block**:

- a color: `#A2834F`, `#A84`, `0xA2834F` or `A2834F`;
- or part of a block's name or ID, such as `oak pl` or `minecraft:terracotta`. Click a block in the list to use its color.

### Pick a color

Click the color square at the left of the box to open the color picker. It works in Match, Gradient (for the selected stop), Variation and Harmony.

- Drag in the large square to set saturation (left to right) and brightness (bottom to top). Drag the bar beside it to set the hue.
- Each slider sets one of red, green, blue, hue, saturation or value. Drag it, click it, or scroll over it to change it one step at a time.
- Type a color into the hex box.
- The two halves of the small square show the color before and now, with the ΔE between them.
- The row at the bottom shows the 10 blocks closest to the color as it changes, under the current filters. Click one to use that block instead and go back.

The tab behind the picker updates while you pick. **Done** or Enter keeps the color; **Cancel** or Escape puts back the color or block you had.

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

The gradient blends in OKLab, so the middle of a blend keeps its brightness. Each step is a tile showing the block chosen for it, with its target color along the bottom edge. Under the tiles, a sample wall shows the gradient built from those blocks. **Direction** runs the wall **Across**, or **Upward** from the first step at the bottom, the way a tower or a cliff face would use it.

- **Each block once** finds the set of different blocks that fits the whole gradient best. If too few blocks pass the filters, it allows repeats.
- **Repeats allowed** takes the closest block for every step.

To change one step, select its tile or click it in the wall, then:

- **Swap** replaces it with the next closest block. Press again for more.
- **Choose** replaces the wall with every block near that step's color, closest first. Click the one you want. **Wall** goes back without choosing.
- **Auto** gives the step back to the suggestion.

A step you swapped or chose shows a padlock and keeps its block while you change stops, filters or other steps. With **Each block once**, the other steps are matched again around it, so no block repeats. Changing the number of stops or steps clears these choices, because the steps no longer mean the same colors.

**Add all steps** adds every step's block to the active palette in order, skipping blocks already there.

## Mix blocks for texture

**Variation** builds a mix for one surface instead of a blend from one color to another. Type a color or block, or use **Pick block**, like in Match. The first block, the **base**, is that block, or the block closest to that color. The others look nearly the same:

- **−** and **+** beside the block count set how many blocks the mix uses, 2 to 12, including the base. Adding a block keeps the ones already there. **−** removes the selected block, or the last unlocked one when none is selected.
- **Spread** sets how far the others may stray from the base: **Subtle** up to ΔE 5, **Medium** up to 9, **Bold** up to 15. A change of hue or saturation counts three times as much as a change of lightness, because weathered surfaces mostly get lighter and darker: a grey stone mix gets other greys, not dirt. Within the spread, each block is chosen to be as different as possible from the blocks already in the mix. Blocks with exactly the same texture average, such as a mod's copy of a vanilla texture, are never chosen together.
- **Material** keeps a mix to one material. **Same material**, the default, uses only blocks mined with the same tool as the base: pickaxe, axe, shovel, hoe, or none for blocks such as wool and glass. Stone then mixes with stone and wood with wood, not with grey wool. **Any material** allows every block whose color fits, such as gravel in a stone path. Either way, some blocks join only a mix whose base is the same kind: ores; blocks with a front, such as pistons, observers and glazed terracotta; blocks with a block entity, such as chests, furnaces, crafters and machines; and infested blocks, which hide a silverfish. Mods mark their ores and tools with the same tags and reuse the same direction property, so their blocks follow the same rules.
- **Look** keeps a mix to one kind of texture. **Similar look**, the default, uses only blocks whose texture pattern resembles the base's: about as busy, and striped, tiled or plain the same way. Stone then mixes with andesite, not stone bricks, cobblestone or polished tuff's tiles, and not Chipped's gridded concrete. **Any look** allows every pattern. Minecraft alone has few look-alikes: a vanilla stone mix stays subtle, and no planks-like block is close enough in color to oak planks, so a vanilla wood mix needs **Any look**. Decorative mods such as Chipped add many look-alikes.
- **Pattern** lays out the wall as **Patches**, **Fading patches** or **Scatter**. **New layout** lays it out again.

The mix shows as a row of tiles, a share bar and a wall that previews it.

### Shares

Each block has a share of the wall in whole percent. Shares add up to 100, and a block keeps at least 1%. The base starts twice as common as each other block.

- Drag a line in the share bar to move share between the two blocks beside it. Click a segment to select its block.
- With a tile selected, **−** and **+** in the footer change its share by 1%, or by 5% with Shift held. The other blocks keep their proportions to each other.

### Lock, shuffle, swap and choose

Select a tile, then:

- **Lock** keeps the block. A locked block shows a padlock and survives **Shuffle** and changes to the spread, material, look and filters, even when it no longer fits them. **Unlock** lets it go again.
- **Shuffle**, beside the rules, replaces every unlocked block except the base with other blocks that fit, and keeps every share. Lock what you like, shuffle the rest, and repeat.
- **Swap** replaces the selected block with another that fits the spread, never one that looks exactly like a block already passed over. Press again for more choices. A locked block must be unlocked first. The base can't be swapped; choose another color or block instead.
- **Choose** replaces the wall with every block that may join the mix, closest to the base first. Click one to put it in the selected block's place; it is locked there. **Wall** goes back without choosing.
- **Add mix** adds every block in the mix to the active palette.

If no other block fits, the header says so and names what to loosen.

### Fading patches

**Fading patches** treats the mix as a small gradient around the base. The base fills the wall. Each patch has the block most different from the base at its core, and steps back through the in-between blocks to the base. Darker blocks form one kind of patch and lighter blocks another. **Fade** sets how the shades meet:

| Fade | Edge between shades |
| --- | --- |
| **Crisp** | Clean rings, like contour lines |
| **Soft** | Neighboring shades mix over about a block |
| **Wide** | A broad band of mixed blocks |

Shares still set how much of the wall each block covers, so a larger base share gives fewer, clearer patches. The preview shows a look to aim for; it is not a block-by-block plan.

With **Any look**, Chipped or Rechiseled can add patterned variants such as striped or gridded stone. **Even texture** keeps any mix to plain textures.

The header says which color the mix reads as from a distance. If fewer blocks than asked for fit, it says so and names what to loosen: a wider spread, **Any look**, **Any material** or the filters.

## Design a room

**Room** brings the other tools together for one room. You list the blocks the room must contain, such as bookshelves, a carpet or a workstation, and set its size. Observatory suggests a mix for the walls, the floor and the ceiling that goes with them.

1. Type a block's name in the box and click a result, or use **Pick block** on one in the world. Each becomes a **required block**, up to 8. Select its tile and use **−** and **+** to say how many the room holds (Shift changes it by 10), or **Remove** to take it off the list.
2. Set **Width**, **Length** and **Height**, the room's inside size in blocks.
3. Choose a **Scheme**: **Matching** keeps the surfaces in the required blocks' hue, less saturated. **Contrast** puts the walls and ceiling in the opposite hue so the required blocks stand out. **Neutral** uses near-greys.
4. Choose how many blocks each surface mixes, 1 to 4.

The first row of tiles shows the required blocks. The second shows the walls, floor and ceiling in turn: each surface's target color as a plain swatch, then its blocks. The line under them gives the selected block's share and how many of it the surface needs at this room size. The preview draws the ceiling, one wall with the required blocks along its foot, and the floor.

How the surfaces are chosen:

- The target color starts from the average of the required blocks, weighted by their counts. With none listed it starts from a neutral grey-brown.
- The floor is darker than the walls and the ceiling lighter. Walls keep away from the required blocks' lightness, so dark shelves get paler walls and pale furniture gets darker ones.
- Walls are matched on their side faces, the floor and ceiling on their top faces. Each surface is a [Variation](#mix-blocks-for-texture) mix that starts with the default rules: Medium spread, Same material, Similar look. When too few blocks fit, it allows any look, then a bold spread, then any material. Ores, machines and blocks with a front are not chosen to cover a surface.
- No block is used on two surfaces, and required blocks are not used as a surface.

Select a surface's color or one of its blocks, then:

- **Next** suggests a different mix for that surface, built around the next closest block.
- **Refine** opens that surface's mix in **Variation** with its blocks locked and **Faces** set to the surface's side, where you can swap, choose, add blocks and change shares. The room does not read the refined mix back; add it to the palette from Variation.
- **Add room** adds the required blocks and every surface's blocks to the active palette.

This is a first version. It works from average colors, knows nothing about doors, windows, lighting or furniture placement, and counts every wall as solid.

## Build with a mix or gradient

Build mode helps you place a [Variation](#mix-blocks-for-texture) mix or a [Gradient](#blend-a-gradient) in the world from blocks in your inventory. You still place every block yourself.

1. Make the mix or gradient in the Palette tab. For a gradient, also set where it lies (see below).
2. Click **Build**, on its own row under the mix's controls in Variation and beside where the gradient lies in Gradient. The panel closes, and the HUD shows what you are building.
3. Hold any block of the mix or gradient and place as usual. Just before each block goes down, the block the pattern wants at that spot is moved into your hand from your inventory.

**Stop building** in the same place, or the **Toggle Palette build mode** key, turns it off. The key is unbound by default; set it in Minecraft's controls. Pressed again, it resumes the last mix or gradient, or starts with what the Palette tab shows. Build mode remembers what you were building when you change it in the tab. To build the new version, click **Stop building**, then **Build**.

How the pattern is laid out:

- The pattern belongs to the world, not to the order you place in. Each block's spot decides which block goes there, so you can place in any order, leave, and carry on later. A mix looks like its preview wall, with the same **Pattern**, **Fade** and layout. **New layout** gives a different arrangement, from the next time you click **Build**.
- A mix lays the same pattern on walls, floors, ceilings and slopes. Over a large build each block covers its share. One small surface can be off by up to about ten points, because patches are clumps.
- When you hold something that is not part of the mix, nothing changes. A door, a chest or a tool works normally.

Blocks move only between your own inventory slots, the way the inventory screen moves them. A block from the main inventory goes into the hotbar slot you are holding a pattern block in, so tools and food are never pushed off the hotbar.

### Running low

When the block a spot wants has run out, the closest-colored block of the mix that you still carry is placed instead, and the action bar says so.

The HUD warns when a block is running low. It judges this by how many more blocks of the whole build it lasts, from its share: fewer than 64 placements is low. A base block that covers half the wall is low at 31 blocks. An accent that covers 5% is low only at 3 blocks, so carrying a few accents doesn't warn all the time. The HUD names the three blocks that will run out first. Each gradient step counts as an equal share.

In Creative, blocks are free: build mode hands you the block each spot wants, carried or not, and nothing runs low.

### Where a gradient lies

Gradient's build row, under the color box, sets this. **Gradient lies** chooses how:

- **Start to end**: click **Mark start**, then left-click the block where the first step goes; then **Mark end** for the last step. The steps stretch to fit the distance. For example, 8 steps over 24 blocks makes each step 3 blocks thick. The line between the two blocks can run any way, even diagonally.
- **Step thickness**: **Mark start**, then choose the direction the steps run (**Up**, **Down**, **North**, **South**, **East** or **West**) and how many blocks thick each step is with **Depth**, 1 to 16.

Marking closes the panel; right-click cancels. Blocks before the start take the first step, and blocks past the end take the last. **Noisy blend** mixes the edges of neighboring steps; **Bands** keeps them clean. Until a gradient knows where it lies, the HUD says what it still needs, and placing works as normal. The marks last until you quit.

### Replace blocks you break

**Replace**, beside **Build**, or the **Toggle Palette instant replace** key, turns instant replace on while you build. When you break a block, its place is refilled at once with the block the pattern wants there, from your inventory. Breaking a plain wall one block at a time redoes it in the pattern, and the old blocks drop as usual.

- The first block you break after turning it on sets what gets replaced, such as stone. After that, only stone and the pattern's own blocks are refilled, so breaking a pattern block picks a new one for that spot. An ore, a torch or anything else broken on the way leaves a normal gap. The HUD shows what is being replaced. Turn **Replace** off and on again to choose another kind.
- You can hold the attack button and sweep across a wall: a refilled block is left alone for a moment.
- After each refill, your hand goes back to the tool you were breaking with.
- Refilling needs a hotbar slot that is empty or holds a pattern block, and a solid block beside the spot to place against.
- Plants, snow layers and other blocks you could place over don't count as breaks.

Each refill is an ordinary placement, so the server checks it as if you had clicked. If the server refuses one, for example out of reach or in a protected area, that spot stays empty.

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

Build mode and instant replace were checked in a clean Survival world by `scripts/build-smoke.sh`. They were not checked in real builds, on a dedicated server, with anti-cheat plugins, or in the owner's pack. Some servers' anti-cheat may object to fast inventory swaps or to the refill clicks. A block that vanishes in the same tick as your attack for another reason, such as a piston, may be refilled too. [Gate 60](TESTING_AND_UPDATES.md#validation-gates)

The palette was checked in integrated singleplayer worlds on Minecraft 1.21.1 and NeoForge 21.1.265, with vanilla resources and with the mods above. Resource packs and the owner's full pack still need checks. [Gate 51](TESTING_AND_UPDATES.md#validation-gates)
