# 0019. Palette pattern similarity and effort flags

Date: 2026-12-09

Status: Accepted

## Context

Texture mixes ([0018](0018-palette-textures-walls-and-variation.md)) chose blocks by average color, tool tags and a few traits. With Chipped and Rechiseled installed, a stone mix took striped mossy cobblestone and gridded concrete: right color, wrong look. Average color cannot tell speckled stone from bricks.

Builders also asked to keep costly blocks, such as gold or diamond blocks, out of suggestions, or rank them lower, without losing them from search.

## Decision

### Texture pattern summary

- Each face's texture also gets a `TexturePattern`: seven numbers describing how it looks rather than its color. **Contrast** is the spread of OKLab lightness; **chroma** the spread of a and b; **detail** the mean lightness step between neighboring cells; **rows** and **columns** the spread of row and column mean lightness (stripes); **diagonals** the larger spread along either diagonal (square textures only); **coarse** the spread of quarter-size block means (tiles and bricks).
- The texture is downsampled to at most 16 cells along its short side before measuring, so a 16-pixel texture and its 64-pixel resource-pack version measure alike. A cell counts only when its pixels are at least half opaque. Animated textures use their first frame. Biome tints multiply the pixels first, as for color.
- A block's face pattern is the area- and coverage-weighted average of its quads' patterns, like its color.
- Distance is Euclidean over the seven numbers with the four arrangement numbers doubled. Two patterns are **alike** at distance 0.055 or less. A pattern that could not be measured (`UNKNOWN`, for example a texture whose pixels are not readable as RGBA) counts as alike to any, so measurement failures never empty a mix.
- The threshold was tuned on vanilla, Chipped and Rechiseled textures outside the game, then checked in game: stone is 0.04 from andesite, 0.10 from stone bricks and 0.11 from cobblestone. At a first threshold of 0.06, in-game stone mixes took polished tuff and Chipped's mossy stone carving, both at 0.060 and both tiled or outlined rather than speckled. Most textures between 0.055 and 0.06 of stone, white concrete, sandstone and bricks were likewise tiles, scales, carvings or bricks, so the threshold is 0.055. In vanilla, no other planks-like block lies within a mix's color spread of oak planks, so a vanilla wood mix needs **Any look**.

### Look rule for mixes

- `Variation.Rules` groups spread, material and the new `Look`. **Similar look**, the default, admits only blocks whose face pattern is alike the base's on the filter's face; **Any look** keeps the previous behavior. Match, Gradient and Harmony ignore patterns: they answer "which block has this color".
- Patterns stay out of ranking. A mix still spreads by color; the look rule only decides who may join.

### Effort flags

- `EffortFlags` maps block IDs to **avoid** or **hide**. It is part of `SwatchFilter`, with a switch (`flagsOn`) that suggests every block for the session without forgetting the flags.
- Hidden blocks fail `SwatchFilter.accepts`, so no mode suggests them. Name search does not use the filter and still lists them, so their flag can be changed.
- Avoided blocks rank as if their color were OKLab 0.10 (ΔE 10) further away in Match, Harmony and Gradient (the assignment's cost uses the same penalty). Results report the true ΔE. A mix takes an avoided block only when no unflagged block fits the rules.
- Flags are a player preference, not a fact about blocks, so they live on the client in `observatory/block-flags.json` in the game profile. A new profile has no file; a built-in starter list applies until the first change, after which the file holds every flag and later starter-list changes do not alter it. The starter list avoids vanilla blocks made from rare materials and hides vanilla blocks Survival cannot obtain. It flags no modded block: costs differ by pack.
- Saving reuses `SafeTextFile`, extracted from palette storage: whole-file replacement, a 1 MiB cap, and an unreadable file kept aside before the next write.

## Consequences

- Pattern numbers are a coarse summary. Two very different textures can share one (a fine checkerboard and fine noise), and connected textures are measured unconnected. Tiles still show the real texture.
- Strict looks can leave a mix short. The header then suggests **Any look** alongside a wider spread, **Any material** and the filters.
- The starter list is opinionated. Players change it with the same controls; it is never reapplied once a file exists.
- `ObservatoryPalette.State` replaces the separate mix spread and material with `mixRules`, and `variation(...)` takes `Variation.Rules`. Both changed within the unreleased alpha.41.
