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
 * budget runs out the map shows the next level down rather than the coarsest preview, and the
 * seam between levels is blended.
 *
 * Everything here is pure, so it runs and tests without a DOM. app.js plans pages with it;
 * overhead.js and relief.js use the fade and seam helpers.
 */

/** How long, in milliseconds, newly arrived detail takes to fade in over the level below it. */
export const fadeMillis = 150;
/** Sample spacing, in blocks, of an atlas overview page. */
export const atlasSpacing = 4;
/** Side of an atlas overview page in blocks: 32 chunks. */
export const atlasPageBlocks = 512;
/** Chunks over which a finer level blends into a coarser one at the edge of its coverage, at most. */
export const seamChunks = 2;
// A blend is at most about this wide on screen, in CSS pixels. Up close a chunk is tens of pixels
// wide, and blending two of them would wash out detail at the edge of the view.
const seamPixels = 32;

/**
 * How far, in blocks, a finer level blends into a coarser one at `scale` CSS pixels per block:
 * two chunks when zoomed out, halving in steps up close, and 0 (a sharp edge) once a block is
 * large. The steps let renderers reuse a blended raster while the zoom changes a little.
 */
export function seamBlocks(scale) {
  if (!(scale > 0)) return 0;
  const blocks = Math.min(seamChunks * 16, 2 ** Math.floor(Math.log2(seamPixels / scale)));
  return blocks >= 2 ? blocks : 0;
}

/** The same blend in whole chunks, for the 3D view, which blends chunk by chunk. */
export function seamWidth(scale) {
  return Math.min(seamChunks, Math.floor(seamBlocks(scale) / 16));
}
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

/**
 * Opacity, from 0 to 1, of detail that became available at `since` (milliseconds), at `now`.
 * With `duration` 0 (reduced motion) detail appears at once.
 */
export function fadeAlpha(since, now, duration = fadeMillis) {
  if (!(duration > 0) || !Number.isFinite(since)) return 1;
  const progress = Math.max(0, Math.min(1, (now - since) / duration));
  // Ease out, so the change is quick to start and settles gently.
  return 1 - (1 - progress) ** 2;
}

/**
 * Tracks when terrain at a finer level replaced a coarser level on screen, so it fades in rather
 * than popping. Meshes can be ready several frames after their data arrives, so the fade starts
 * when a finer item is first drawn. Only items whose area was on screen in the previous frame
 * fade: terrain that scrolls into view already drawn does not, and neither does a rebuilt mesh
 * that replaces one drawn in the previous frame.
 */
export class Reveals {
  constructor() {
    this.drawn = new Set();
    this.current = new Set();
    this.since = new Map();
  }

  /**
   * Records the ids drawn at the finer level this frame. `wasVisible(id)` says whether an id's area
   * was on screen in the previous frame; newly drawn ids where it was start fading at `now`.
   */
  update(drawn, wasVisible, now) {
    this.begin();
    for (const id of drawn) this.show(id, wasVisible, now);
    this.end();
  }

  /** Starts a frame drawn item by item with show(), ended by end(). */
  begin() {
    this.current = new Set();
  }

  show(id, wasVisible, now) {
    this.current.add(id);
    if (!this.drawn.has(id) && !this.since.has(id) && wasVisible(id)) this.since.set(id, now);
  }

  end() {
    for (const id of this.since.keys()) if (!this.current.has(id)) this.since.delete(id);
    this.drawn = this.current;
  }

  alpha(id, now, duration = fadeMillis) {
    const since = this.since.get(id);
    return since === undefined ? 1 : fadeAlpha(since, now, duration);
  }

  /** Whether any item is still fading at `now`. Items whose fade has ended are forgotten. */
  fading(now, duration = fadeMillis) {
    let fading = false;
    for (const [id, since] of this.since) {
      if (duration > 0 && now - since < duration) fading = true;
      else this.since.delete(id);
    }
    return fading;
  }
}

const NEIGHBORS = [[-1, -1], [0, -1], [1, -1], [-1, 0], [1, 0], [-1, 1], [0, 1], [1, 1]];
// Chunk coordinates stay within ±1,875,000, so a pair packs exactly into one number.
const PACK = 2 ** 22;
const pack = (x, z) => (x + PACK / 2) * PACK + z + PACK / 2;

/**
 * Blending weights at the edge of a finer level's coverage. `detail` holds the "x/z" chunk ids the
 * finer level covers; `coarse(x, z)` says whether a coarser level has terrain at a chunk. Chunks
 * within `width` chunks of one that only the coarser level covers get an opacity below 1, rising
 * by steps inward, so the finer level fades into the coarser one instead of ending at a hard edge.
 * Edges facing unsampled terrain stay sharp. Returns a Map of id to opacity for the blended chunks.
 */
export function seamOpacity(detail, coarse, width = seamChunks) {
  const opacity = new Map();
  if (!(width > 0)) return opacity;
  // Parse each id once; neighbour lookups then use packed numbers rather than new strings.
  const chunks = new Map();
  for (const id of detail.keys()) {
    const slash = id.indexOf("/");
    const x = Number(id.slice(0, slash)), z = Number(id.slice(slash + 1));
    if (Number.isInteger(x) && Number.isInteger(z)) chunks.set(pack(x, z), { id, x, z });
  }
  let frontier = [];
  for (const chunk of chunks.values()) {
    for (const [dx, dz] of NEIGHBORS) {
      if (chunks.has(pack(chunk.x + dx, chunk.z + dz)) || !coarse(chunk.x + dx, chunk.z + dz)) continue;
      opacity.set(chunk.id, 1 / (width + 1));
      frontier.push(chunk);
      break;
    }
  }
  for (let ring = 2; ring <= width && frontier.length; ring++) {
    const next = [];
    for (const { x, z } of frontier) {
      for (const [dx, dz] of NEIGHBORS) {
        const neighbor = chunks.get(pack(x + dx, z + dz));
        if (!neighbor || opacity.has(neighbor.id)) continue;
        opacity.set(neighbor.id, ring / (width + 1));
        next.push(neighbor);
      }
    }
    frontier = next;
  }
  return opacity;
}
