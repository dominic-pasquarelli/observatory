---
title: Block color palette
status: living
updated: 2026-12-09
---

# Block color palette

The **Palette** tab finds blocks by color. Type a hex color or a block name, take a color from a block in the world, blend a gradient, or ask for colors that go with one you have. Keep the blocks you like in saved palettes and copy them as hex colors or block IDs.

The palette is client-only. It reads your own block models and textures, including resource packs and installed mods, and needs no server permission. It doesn't change the world, your inventory or the server. [Decision](decisions/0017-client-block-color-palette.md) · [Java calls](CLIENT_API.md#find-blocks-by-color)

## Open the palette

Open the panel and choose **Palette**, or press **7** while no text box in the panel has focus. The first time you open it in a session, Observatory reads every block's colors. The header counts progress. It reads for at most 4 ms each tick, so the game keeps running. It reads again after you change resource packs.

The tab has four modes along the top:

| Mode | What it does |
| --- | --- |
| **Match** | Lists the blocks closest to a color or to another block |
| **Gradient** | Blends 2 to 6 colors and chooses a block for each step |
| **Harmony** | Suggests blocks for colors that go with the current color |
| **Palettes** | Reviews, reorders, renames and copies your saved palettes |

## Find blocks like a color or a block

In **Match**, type into **Color or block**:

- a color: `#A2834F`, `#A84`, `0xA2834F` or `A2834F`;
- or part of a block's name or ID, such as `oak pl` or `minecraft:terracotta`. Click a block in the list to use its color.

The list shows the 40 closest blocks, each with its color, its distance and notes. **ΔE** is the distance between two colors in the OKLab color space, scaled by 100. Below about 2, two colors are hard to tell apart side by side; above about 10 they are clearly different.

Click a row to highlight it. Then:

- **Add to palette**, Enter or a double-click adds the block to the active palette;
- **Use as source** searches from that block's color instead.

### Take a color from the world

Choose **Pick block**. The panel closes. Left-click a block to take its color as it looks where it stands, biome tint included; right-click cancels. The click doesn't break, use or attack anything. The panel then reopens with that block as the source.

You can also bind **Pick block color into Palette** in Minecraft's controls. It's unbound by default. Press it while aiming at a block to open the palette with that block's color. In **Gradient** it replaces the selected stop.

### Filters

The row under the list narrows what the palette suggests. Every mode except **Palettes** uses it.

| Filter | Choices |
| --- | --- |
| Faces | **All faces**, **Top faces** or **Side faces**. Logs, grass and many machines look different on top than on their sides. |
| Blocks | **Full blocks**: opaque full cubes such as stone, planks, wool and concrete. **Cubes & glass**: anything that fills its block, including glass, ice and leaves. **All placeable**: every block with an item, including slabs, stairs, plants and decorations. |
| Texture | **Any texture**, or **Even texture** to leave out busy patterns such as bricks, ores, cobblestone and log bark |
| Mods | **All mods**, or **Minecraft only** |

A grass block's **All faces** color is mostly its four dirt sides. Choose **Top faces** to match the grass itself.

Blocks without an item, such as water or a wall torch, are never suggested.

## Blend a gradient

In **Gradient**, the stops sit in a row above the input. Click a stop to edit it below: type a color or a block, or use **Pick block**. **+** adds a stop after the selected one (up to 6); **−** removes it (a gradient keeps at least 2). **Steps** sets how many blocks the gradient uses, including both ends, up to 32.

The gradient blends in OKLab, so the middle of a blend keeps its brightness. Each step shows its target color and the block chosen for it.

- **Each block once** finds the set of different blocks that fits the whole gradient best. If too few blocks pass the filters, it allows repeats.
- **Repeats allowed** takes the closest block for every step.

**Add all steps** adds every step's block to the active palette in order, skipping blocks already there.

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

## Saved palettes

The strip under the list shows the active palette in every mode. **Palettes** lists its blocks in order:

- **Remove**, or Delete, removes the highlighted block. **↑** and **↓** move it.
- **Copy hex** copies one `#RRGGBB` per line. **Copy IDs** copies one block ID per line.
- **<** and **>** switch palettes. Edit the name in the middle and press Enter. **New** starts an empty palette. **Delete** asks for a second click.

A palette holds up to 64 blocks, and you can keep up to 32 palettes. A block appears once in a palette, with the color it had when you added it: a picked grass block keeps its biome's green.

Palettes are saved after each change in `observatory/palettes.json` in your game profile, shared by every world. If saving fails, the change lasts until you quit and the **Palettes** header shows why. If Observatory can't read the file, it leaves the file in place and starts empty. Your next change moves the unreadable file aside as `palettes.json.unreadable-<time>`.

```json
{"format":1,"active":0,"palettes":[{"name":"Roofs","blocks":[{"id":"minecraft:dark_oak_planks","color":"#442C15"}]}]}
```

## How colors are read

Observatory reads each block's model as the game draws it. For each face, it averages the texture's visible pixels in linear light, weighted by face area and pixel opacity. Animated textures average all their frames. Notes in the list explain exceptions:

| Note | Meaning |
| --- | --- |
| **Biome tint** | The color depends on where the block stands. The list shows the default tint; **Pick block** takes the real one. |
| **Approximate** | The game draws this block another way, such as a chest or a sign. The color comes from its particle texture. |
| **See-through** or **Partial** | Glass, leaves or a block that doesn't fill its space |
| **Falls** | Sand, gravel, concrete powder and other blocks that fall |
| **Light** | The block gives off light |
| **No item** | Shown only when picked from the world |
| **In palette** | Already in the active palette |
| **Not installed** | A saved block that this profile doesn't have. It keeps its saved color. |

An average can't show a texture's pattern: bricks and planks can share a color but look different. **Even texture** helps when a flat look matters. Shaders, connected-texture mods and block entity renderers aren't taken into account.

## Limits

The palette was checked in an integrated singleplayer world on Minecraft 1.21.1 and NeoForge 21.1.265, with vanilla resources. Modded blocks, resource packs and the full pack still need checks. [Gate 50](TESTING_AND_UPDATES.md#validation-gates)
