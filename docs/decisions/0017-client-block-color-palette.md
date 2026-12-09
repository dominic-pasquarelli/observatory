# 0017. Client-side block color palette

Date: 2026-12-09

Status: Accepted

## Context

Builders want to find blocks by color inside the game: blocks close to a hex color or to another block, a gradient across several colors, colors that go together, and a saved list of chosen blocks. The answer depends on what the player actually sees, including resource packs, installed mods and biome tint.

A server-side or precomputed color table would miss resource packs and modded blocks and would need its own distribution. A dedicated server has no textures at all.

## Decision

The palette is a **client-only** tool in the Observatory panel. It doesn't change the world, inventories or the server and sends nothing over the network. [Block color palette](../PALETTE.md)

### Reading colors

- **Source:** each block state's default baked model as currently loaded, read from its quads' atlas sprites (`SpriteContents.getOriginalImage()`), with `BlockColors` tint. The catalog uses the default tint (no level). **Pick block** uses the aimed block's level and position, so it captures biome tint.
- **Averaging:** each quad's UV rectangle is averaged in linear light, weighted by pixel alpha. Faces combine by quad area times opacity coverage into three colors: all faces, top (up) and sides (horizontal). Animated strips average all frames. Each sprite rectangle is sampled at most 1,024 times per frame and 32 frames, and the result is cached per sprite, rectangle and tint.
- **Variation:** the RMS OKLab spread of the averaged pixels. **Even texture** keeps blocks below 0.06, calibrated on vanilla textures: concrete is about 0.003, wool and stone about 0.04, planks and bricks about 0.08, and cobblestone, diorite and ores 0.1 or more.
- **Exceptions:** blocks drawn by a block entity renderer or without model quads use the particle sprite and are marked **Approximate**. Fluid blocks use the fluid's still texture and tint. Invisible blocks without a fluid are skipped. A block whose model throws is skipped and logged once.
- **Budget:** the catalog is built on the client thread in slices of at most 4 ms per tick, only after the Palette tab or the API asks for it, and paused during resource reloads. A resource reload discards it; it rebuilds when next wanted.

### Matching

- **Distance:** Euclidean distance in OKLab, reported as ΔE × 100. Ties break by block ID so results are stable.
- **Gradients:** stops interpolate in OKLab with exact endpoints. **Each block once** solves an assignment problem (Hungarian algorithm on squared distance) over each step's nearest `steps + 8` candidates. If too few blocks pass the filters, it falls back to the nearest block per step and says so.
- **Harmonies:** hue rotations in OKLCh, gamut-mapped to sRGB by reducing chroma at constant hue and lightness. **Shades** vary lightness by ±0.15 and ±0.30.
- **Pool:** only blocks with an item are suggested. Filters select faces, full blocks or cubes, even texture and namespace.

### Saving palettes

- Palettes are stored in `<game directory>/observatory/palettes.json`, shared across worlds and servers. Each entry is a block ID and the color it had when it was added, so a picked tint survives.
- **Format 1**, at most 1 MiB, 32 palettes of 64 entries each, names up to 32 characters. Invalid IDs, colors, duplicates and entries past the limits are dropped on load.
- An unreadable or newer-format file isn't overwritten silently: the first save copies it to `palettes.json.unreadable-<millis>`, then writes a temporary file and moves it into place atomically.

### Code layout

- `dev.observatory.palette` holds the pure engine (color math, sampling, index, gradients, harmonies, palette book). It has no Minecraft dependency and ships in the SDK jar for desktop tools.
- `dev.observatory.client.palette` adapts baked models, the catalog, saved palettes and panel state.
- `dev.observatory.api.ObservatoryPalette` exposes them to other mods on the client thread. [Client controls](../CLIENT_API.md#find-blocks-by-color)

## Consequences

- Results match what this client draws, including resource packs, but not shaders, connected-texture mods or block entity renderers. The documentation says so.
- An average color hides pattern. The variation filter is a coarse proxy for "looks flat".
- The catalog costs one pass over every registered block per resource load. With large modpacks this takes longer, but frame time stays bounded.
- The palette works without a server or permission. A dedicated server never loads the client classes.
- Adding a seventh panel tab leaves too little room for tab icons at the maximum panel width, so tab labels are shown without icons.
- Texture tiles, preview walls and texture mixes extend this in [0018](0018-palette-textures-walls-and-variation.md).
