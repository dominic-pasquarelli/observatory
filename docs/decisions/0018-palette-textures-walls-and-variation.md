# 0018. Palette texture tiles, preview walls and texture mixes

Date: 2026-12-09

Status: Accepted

## Context

The first palette ([0017](0017-client-block-color-palette.md)) listed blocks as text rows with an item icon and a color bar. Builders judge blocks by their texture, not their average color: planks and bricks can share a color and look nothing alike. They also want to see blocks side by side before building, and to mix several near-identical blocks so a surface looks weathered instead of flat.

Large decorative mods change the problem. Chipped and Rechiseled together add over 10,000 blocks, many of them reusing a vanilla texture with the same average color, and several with the same display name.

## Decision

### Flat texture tiles

- A tile draws the block's default baked model quads **flat**, without lighting, face shading or ambient occlusion. Quads are projected straight down (the top view) or straight from the south (the side view). Only quads facing the viewer are kept, judged by the normal from their corner positions, and they are drawn furthest first. Cross-shaped plants, slabs and other partial shapes therefore show their outline.
- The side view looks at the **south** face. Blocks with a front, such as furnaces, face north by default, so the side view shows their plain side.
- **All faces** shows the side, unless the projected top is larger, as for carpets and rails.
- Tinted quads use the default tint. A palette entry saved with a picked tint scales the tinted quads by the ratio of its saved color to the catalog color, channel by channel.
- Fluids use the still texture; block-entity blocks use the particle sprite, as for colors.
- Looks are captured lazily on the render thread the first time a block is drawn, cached by block ID (at most 4,096, then cleared) and discarded on resource reload, because they hold atlas coordinates. Tiles in one wall batch into one draw call per atlas.
- Results default to tiles. A details line describes the selected tile, and the hovered tile's tooltip names it. The list view stays available. View, preview and pattern choices are session-only.

### Preview walls

- `WallPattern` lays out a wall deterministically from weights, a size, a pattern and a seed. **Shuffle** changes the seed.
- **Bands** and **Noisy blend** place entries left to right by cumulative weight; blend nudges each cell by smooth value noise plus per-cell noise, at most 0.65 of a band, so with equal weights a cell only mixes with a neighboring band.
- **Scatter** and **Patches** rank cells by noise (per-cell hash, or two octaves of value noise) and hand them out in rank order, so each entry covers exactly its share (largest remainder). Neighbors in the entry list touch most in patches; mixes are ordered from lighter to darker before layout.

### Texture mixes (Variation)

- The base is the chosen block, or the block nearest the chosen color. Each further block is the candidate within the **spread** radius of the base (OKLab 0.05, 0.09 or 0.15) whose color is furthest from every block already chosen (farthest-point selection over every block within the radius; an earlier cap of the 256 nearest never reached the edge of the spread once Chipped and Rechiseled put hundreds of blocks within ΔE 2 of stone). A candidate at distance 0 from a chosen block is never taken, so texture copies are not mixed together.
- Mixes measure with a **weighted** OKLab distance: the a and b (hue and saturation) differences count three times. Plain distance let farthest-point selection run to the spread's edge in hue, so the first in-game stone mix became stone, dirt, a stripped jungle log and a command block. Weathered surfaces vary mostly in lightness, so the weighted distance keeps a grey mix grey. Match, Gradient and Harmony keep plain ΔE.
- Average color cannot tell materials apart, so mixes use tags and block properties as a stand-in. Ores (`c:ores`), blocks with a block entity, blocks with a `facing` direction property and infested blocks join a mix only when the base has the same trait: in-game stone mixes chose diamond and iron ore, then a crafter, then a piston, whose wooden parts read as objects in a wall, and a swap offered infested mossy stone bricks. By default (**Same material**) a block must also share a `mineable/*` tool tag with the base, or neither has one; the third run's swap otherwise offered grey wool for stone. **Any material** drops the tool rule for deliberate mixes such as gravel in a stone path. Tags come from the server, so the catalog is rebuilt when a server sends them.
- Operator-only blocks (command, structure and jigsaw blocks) no longer count as having an item, so the default **Has item** filter leaves them out of every mode.
- **Swap** reruns the selection for one position, skipping blocks swapped out before; when none remain, the rotation starts again. The base is never swapped.
- Weights are whole parts from 1 to 9; the base starts at 2 and the others at 1. The header reports the mix's linear-light average.

### Ties between mods

- Equal colors and equal search ranks order **infested blocks last**, then **Minecraft's blocks first**, then by block ID (`BlockSwatch.TIE_ORDER`). Decorative mods' copies of vanilla textures, and infested copies such as `infested_mossy_stone_bricks`, would otherwise come first alphabetically.
- Rows and details show a modded block's ID, because mods reuse display names (Rechiseled's connecting and non-connecting variants share names).

## Consequences

- Tiles look like the block's texture, not like the block in the world: no lighting, no connected textures, no block entity models, no shaders.
- A wall is a preview, not a placement plan. Observatory still never places blocks.
- The vanilla-first tie order is a preference, not a measurement. It changes only exact ties.
- Tool tags are a coarse proxy for material: blocks without a tool tag, or modded blocks tagged differently from their look, can still mix oddly. Pattern similarity followed in [0019](0019-palette-pattern-similarity-and-effort-flags.md).
- The palette API gains `View`, preview, wall style, shuffle and mix controls, and `Mode.VARIATION` sits between `GRADIENT` and `HARMONY`. The enum order changed in an alpha release.
