# 0022. Swap browser terrain levels per view, and match the 3D overview to detail

Date: 2026-12-10

Status: Accepted

## Context

The browser map drew terrain at several levels and replaced coarser terrain with finer terrain wherever it was ready. Moving and zooming therefore showed several qualities at once, and the view looked blurred and messy:

- Explore blended the overhead map into 3D by zoom ([ADR 0010](0010-loopback-browser-map.md)). Between two zoom levels a view at rest was a double exposure of both renderers, at different resolutions.
- Saved detail replaced the overview page by page as pages arrived, and full relief replaced block surfaces chunk by chunk as meshes were built. Each partial state showed seams, and relief chunks beside surface chunks exposed pale walls.
- The 3D overview used one sample spacing for the whole view, capped low enough that mid-zoom views drew 16-block cells beside 4-block cells in 2D. A region whose spacing changed was rebuilt on its own, so regions at two spacings sat side by side, and regions not yet built showed 128-block preview squares.
- The 3D overview drew map colors, while detail drew block textures. Water was the largest jump: relief water was translucent over a pale floor, the surface and overview were opaque.
- In 2D, a zoom that changed the texture resolution rebuilt pages one at a time.

## Decision

- **Explore hand-over in time.** Explore switches between the overhead map and 3D at one zoom (with a small hysteresis band) and cross-fades in about a quarter of a second (`camera.js` `ExploreSwap`). The fade waits until the incoming view has its terrain: every visible 3D overview region built at its current spacing, or the overhead rasters complete. It waits at most about half a second. A view at rest is never blended.
- **Per-view level swaps.** The page holds the saved detail it draws, a tier and its sample of pages, until every page planned in view has been answered and its materials requested, then takes the new detail at once (`terrain-detail.js` `DetailHold`). The relief renderer keeps every visible chunk on its block surface until each has its relief mesh, then fades the relief in over the surface. 2D keeps one texture resolution for all visible pages until each has a raster at the next. Each hold gives way after about 2.5 seconds, so slow pages or meshing still show progress. A change of dimension, or a zoom out to the overview, is never held.
- **3D overview by generation.** Overview region batches are built per generation, a sample spacing and a color palette. The generation on screen stays until every visible region has the new one. Regions with nothing to draw build first, then stale ones, then edge updates beside detail. Small batches build on the page within the frame's archive budget even with workers. A palette published during a swap waits until the swap completes. The cell budget comes from **Terrain detail** (16,384, 65,536 or 98,304 cells).
- **Learned overview colors.** The browser learns, from saved detail it has shown, the average top and side texture colors drawn for each map color (`TextureColors`). A map color with at least eight textured columns maps to its learned colors; other colors follow per-channel gains fitted to the learned ones. A new palette is published at most every 2.5 seconds, and only when the colors it draws move. The 3D overview and preview use it; the 2D map keeps its cartographic colors. Nothing changes on the server or in the protocol.
- **Water depth.** Relief water's opacity rises from 0.62 over one block toward fully opaque with depth, so deep water matches the surface and overview while shallows still show their floor.
- Delivered as a browser bundle change: no new browser files, so the asset allowlist and live map updates ([ADR 0013](0013-live-browser-assets.md)) are unchanged.

## Consequences

- Moving into new areas can show the coarser level for longer before the finer one appears, up to the 2.5-second hold, in exchange for a consistent view. Slow servers still step forward after each hold.
- The hold waits on the plan's pages in view. During a zoom the plan targets where the zoom will stop, so the destination's pages decide when detail swaps.
- Learned colors are averages: biome tints come from the server's pre-tinted textures, and blocks whose map color several materials share average those materials by area seen. Grass and leaves learned in the biomes seen so far are applied everywhere.
- The larger budgets raise the 3D overview's GPU memory to at most about 31 MB with **Standard** and 46 MB with **Full**, measured at 327–612 bytes per cell. During a swap the regions on screen and their replacements are both kept, so it can briefly exceed the overview's 56 MB eviction budget.
- Explore's zoom-linked blend is retired; the rest of ADR 0010's Explore decisions stand.
