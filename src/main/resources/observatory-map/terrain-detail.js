/**
 * Terrain level of detail chosen by on-screen size, and the blending between levels.
 *
 * The map draws terrain at four levels, each with its own sample spacing:
 *   preview  the atlas index's coarse squares: 4 × 4 samples per preview square (usually 32 chunks)
 *   atlas    explored overview pages of 32 × 32 chunks: 4 × 4 samples per chunk, 4 blocks apart
 *   surface  saved detail tops: one sample per block
 *   relief   saved detail with vertical profiles, for walls and overhangs in 3D
 * Both renderers are orthographic, so a level's samples have the same size anywhere in the view: a
 * level's on-screen sample ("texel") size is its spacing times the device pixels per block. That
 * size picks the tier for the view, and the page budgets decide how much of the view each level
 * can cover. A coarser level always covers the whole view under a finer one, so where a page
 * budget runs out the map shows the next level down rather than the coarsest preview.
 *
 * Everything here is pure, so it runs and tests without a DOM. app.js plans pages with it.
 */

/** Sample spacing, in blocks, of an atlas overview page. */
export const atlasSpacing = 4;
/** Side of an atlas overview page in blocks: 32 chunks. */
export const atlasPageBlocks = 512;
// The view the atlas page budgets in panels.js are sized for, in CSS pixels.
const referenceArea = 960 * 720;
// No view plans more atlas pages than this, whatever its size: each page holds up to 1,024 chunks.
const maximumAtlasPages = 112;

/** Device pixels covered by one sample `spacing` blocks wide, at `pixelsPerBlock` device pixels per block. */
export function texelPixels(spacing, pixelsPerBlock) {
  return spacing * pixelsPerBlock;
}

/**
 * The saved-detail tier for a view: "overview" (atlas and preview only), "surface" (block tops) or
 * "relief" (vertical profiles, 3D only). `pixels` is the view's device pixels per block, `quality`
 * a terrain preset from panels.js and `previous` the tier the view had, which is kept a little past
 * its threshold so a view near the boundary does not swap back and forth.
 *
 * Relief is capped by on-screen size: below `reliefScale` device pixels per block a wall or
 * overhang is a pixel or less, the top surface already looks the same, and a full view of relief
 * pages costs far more to load and build than it can show.
 */
export function terrainTier({ pixels, threeD, quality, previous = "overview" }) {
  const detail = pixels >= quality.detailScale * (previous !== "overview" ? .76 : .9);
  if (!detail) return "overview";
  if (!threeD || pixels < quality.reliefScale * (previous === "relief" ? .82 : 1)) return "surface";
  return "relief";
}

/**
 * How many atlas overview pages a view may plan: the preset's budget for a reference-sized view,
 * scaled by the view's area so a larger window is covered too, within a fixed upper bound. The
 * planner asks only for pages the view can show, so a view that fits in fewer pages asks for fewer.
 */
export function atlasPageBudget(view, quality) {
  const area = Math.max(0, view.width) * Math.max(0, view.height);
  return Math.min(maximumAtlasPages, Math.max(quality.archivePages, Math.ceil(quality.archivePages * area / referenceArea)));
}
