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
 * The 3D overview also takes its colours from the block textures (TextureColors, below), so a
 * coarser level looks like a downsampled copy of the finer one rather than a differently coloured map.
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

/** How long, in milliseconds, a view keeps the detail it shows while the detail it wants still loads. */
export const detailHoldMillis = 2500;

/**
 * Swaps saved detail per view rather than page by page. The view keeps drawing the detail it
 * shows, a tier with its sample of pages, until the detail it wants is ready everywhere in it, and
 * then takes it all at once; the renderers fade in what is new. A change of dimension, or a want
 * for no saved detail, takes effect at once. If the wanted detail is still not ready after `limit`
 * milliseconds, the view takes it as it is, so slow pages cannot freeze the view.
 */
export class DetailHold {
  constructor(limit = detailHoldMillis) {
    this.limit = limit;
    this.shown = null;
    this.since = null;
  }

  /** When the detail held back is taken even if not ready, or null when nothing is held. */
  get due() {
    return this.since === null ? null : this.since + this.limit;
  }

  /**
   * The detail to draw at `now`. `wanted` is `{ dimension, tier, sample }`; `ready()` says whether
   * it covers the view, and is only called while something differs from the detail shown.
   */
  update(wanted, ready, now) {
    const shown = this.shown;
    if (shown && shown.dimension === wanted.dimension && shown.tier === wanted.tier && shown.sample === wanted.sample) {
      this.since = null;
      return shown;
    }
    if (!shown || shown.dimension !== wanted.dimension || !wanted.sample || ready()
        || this.since !== null && now - this.since >= this.limit) {
      this.shown = wanted;
      this.since = null;
      return wanted;
    }
    this.since ??= now;
    return shown;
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

// ---------------------------------------------------------------------------------------------
// Overview colours that match the block textures, learned from the terrain the map has loaded.
//
// Overview and preview samples carry only a Minecraft map colour, while saved detail draws the
// block's own texture. The two can differ a lot: grass, leaves and water map colours are far more
// saturated than their textures. Detail tiles carry both a map colour and a block key per column,
// and the material table gives each key's textures, so the map learns, for each exact map colour,
// the average colour of the textures drawn for it. The 3D overview then looks like a coarser copy
// of the detail beside it instead of a differently coloured map.
//
// Map colours the detail has not shown yet use a per-channel gain fitted across the colours it
// has. With nothing learned the palette is inactive and callers keep their map colours. Learning
// works from whatever blocks, mods and resource packs the server describes; nothing here is
// specific to vanilla.
// ---------------------------------------------------------------------------------------------

// Face order of the material table (protocol.js): up, down, west, east, north, south.
const TOP = 0;
const SIDES = [2, 3, 4, 5];
// A map colour needs this many textured columns before its own average replaces the fitted gain.
const minimumColumns = 8;
// A new palette is published when a colour it draws moves by more than this in any channel (0–255),
// so meshes are not rebuilt for every page that arrives with nearly the same colours.
const publishDelta = 6;
// After the first palette, a new one is published at most this often, in milliseconds: each one
// rebuilds the 3D overview, and colours learned while pages stream in settle within a few seconds.
const publishMillis = 2500;
// Bounds on what is remembered: distinct map colours, and block keys counted for each colour.
const maximumColors = 1024;
const maximumKeysPerColor = 48;

const packColor = (r, g, b) => (r << 16) | (g << 8) | b;

/**
 * The average colour, 0–255 per channel, of a 16 × 16 RGBA texture's opaque pixels (alpha of at
 * least half, the same cut the 3D shader makes), or null when every pixel is transparent.
 */
export function textureMean(pixels) {
  if (!pixels || pixels.length < 4) return null;
  let r = 0, g = 0, b = 0, count = 0;
  for (let offset = 0; offset + 3 < pixels.length; offset += 4) {
    if (pixels[offset + 3] < 128) continue;
    r += pixels[offset];
    g += pixels[offset + 1];
    b += pixels[offset + 2];
    count++;
  }
  return count ? [r / count, g / count, b / count] : null;
}

/**
 * A learned palette: `top(r, g, b)` and `side(r, g, b)` give the texture-matched colour for a map
 * colour as [r, g, b] in 0–255. `revision` changes whenever the colours do.
 */
export class TexturePalette {
  constructor(revision, tops, sides, gain) {
    this.revision = revision;
    this.tops = tops;
    this.sides = sides;
    this.gain = gain;
  }

  top(r, g, b) {
    return this.tops.get(packColor(r, g, b)) ?? this.fitted(r, g, b, this.gain.top);
  }

  side(r, g, b) {
    return this.sides.get(packColor(r, g, b)) ?? this.fitted(r, g, b, this.gain.side);
  }

  fitted(r, g, b, gain) {
    return [Math.min(255, r * gain[0]), Math.min(255, g * gain[1]), Math.min(255, b * gain[2])];
  }

  /**
   * `colors` (RGB bytes, three per sample) mapped through the palette: the top colours and the
   * side colours as two new Uint8Arrays of the same length.
   */
  recolor(colors) {
    const tops = new Uint8Array(colors.length), sides = new Uint8Array(colors.length);
    for (let offset = 0; offset + 2 < colors.length; offset += 3) {
      const r = colors[offset], g = colors[offset + 1], b = colors[offset + 2];
      const top = this.top(r, g, b), side = this.side(r, g, b);
      tops[offset] = Math.round(top[0]);
      tops[offset + 1] = Math.round(top[1]);
      tops[offset + 2] = Math.round(top[2]);
      sides[offset] = Math.round(side[0]);
      sides[offset + 1] = Math.round(side[1]);
      sides[offset + 2] = Math.round(side[2]);
    }
    return { tops, sides };
  }
}

/**
 * Learns texture-matched colours from detail tiles. Call `observe` with decoded tiles (protocol.js
 * `readTile`) whenever new ones arrive and `resolve` with the current material table; `resolve`
 * returns the palette to draw with, or null while nothing has been learned.
 */
export class TextureColors {
  constructor() {
    // Packed map colour -> Map of block key -> textured columns seen.
    this.counts = new Map();
    this.seen = new WeakSet();
    this.changed = false;
    this.table = null;
    this.means = new WeakMap();
    this.palette = null;
    this.revision = 0;
    this.publishedAt = -Infinity;
    // When a change held back by the publishing interval may be published, or null.
    this.retryAt = null;
  }

  /** Counts the columns of `tiles` (an iterable of decoded tiles) not counted before. */
  observe(tiles) {
    for (const tile of tiles ?? []) {
      if (!tile || this.seen.has(tile)) continue;
      this.seen.add(tile);
      const { colors, materialIndices, palette } = tile;
      if (!colors || !materialIndices || !palette) continue;
      for (let index = 0; index < materialIndices.length; index++) {
        const key = palette[materialIndices[index]];
        if (!key) continue;
        const color = packColor(colors[index * 3], colors[index * 3 + 1], colors[index * 3 + 2]);
        let keys = this.counts.get(color);
        if (!keys) {
          if (this.counts.size >= maximumColors) continue;
          keys = new Map();
          this.counts.set(color, keys);
        }
        const count = keys.get(key);
        if (count !== undefined) keys.set(key, count + 1);
        else if (keys.size < maximumKeysPerColor) keys.set(key, 1);
        else continue;
        this.changed = true;
      }
    }
  }

  /** The mean colour of the texture at `layer` in `table`, cached per image. */
  mean(table, layer) {
    const pixels = layer >= 0 ? table.textures[layer] : null;
    if (!pixels) return null;
    if (!this.means.has(pixels)) this.means.set(pixels, textureMean(pixels));
    return this.means.get(pixels);
  }

  /**
   * The palette for `table` (protocol.js `readMaterialTable`) at time `now` (milliseconds), or null
   * with no textured columns learned. A palette is kept until the colours it draws move noticeably,
   * and replaced at most once per publishing interval; `retryAt` then says when to ask again.
   */
  resolve(table, now = Infinity) {
    if (!table?.materials || !table.textures?.length) return this.palette;
    if (!this.changed && table === this.table) return this.palette;
    if (this.palette && now - this.publishedAt < publishMillis) {
      this.retryAt = this.publishedAt + publishMillis;
      return this.palette;
    }
    this.retryAt = null;
    this.changed = false;
    this.table = table;
    const tops = new Map(), sides = new Map();
    const pairs = { top: [], side: [] };
    for (const [color, keys] of this.counts) {
      const top = [0, 0, 0], side = [0, 0, 0];
      let topWeight = 0, sideWeight = 0;
      for (const [key, count] of keys) {
        const faces = table.materials.get(key);
        if (!faces) continue;
        const above = this.mean(table, faces[TOP]);
        if (above) {
          for (let channel = 0; channel < 3; channel++) top[channel] += above[channel] * count;
          topWeight += count;
        }
        let around = null, found = 0;
        for (const face of SIDES) {
          const mean = this.mean(table, faces[face]);
          if (!mean) continue;
          around ??= [0, 0, 0];
          for (let channel = 0; channel < 3; channel++) around[channel] += mean[channel];
          found++;
        }
        if (around) {
          for (let channel = 0; channel < 3; channel++) side[channel] += around[channel] / found * count;
          sideWeight += count;
        }
      }
      const map = [color >> 16 & 255, color >> 8 & 255, color & 255];
      if (topWeight >= minimumColumns) {
        const learned = top.map(value => value / topWeight);
        tops.set(color, learned);
        pairs.top.push({ map, learned, weight: Math.sqrt(topWeight) });
      }
      if (sideWeight >= minimumColumns) {
        const learned = side.map(value => value / sideWeight);
        sides.set(color, learned);
        pairs.side.push({ map, learned, weight: Math.sqrt(sideWeight) });
      }
    }
    if (!tops.size) return this.palette;
    const gain = { top: channelGain(pairs.top), side: channelGain(pairs.side.length ? pairs.side : pairs.top) };
    const candidate = new TexturePalette(this.revision + 1, tops, sides, gain);
    if (this.palette && closePalettes(this.palette, candidate)) return this.palette;
    this.revision++;
    this.palette = candidate;
    if (Number.isFinite(now)) this.publishedAt = now;
    return this.palette;
  }
}

/**
 * Per-channel gains that best map the learned pairs' map colours onto their texture colours, by
 * weighted least squares through zero. Gains are kept to a plausible range.
 */
export function channelGain(pairs) {
  const gain = [];
  for (let channel = 0; channel < 3; channel++) {
    let product = 0, square = 0;
    for (const { map, learned, weight } of pairs) {
      product += weight * map[channel] * learned[channel];
      square += weight * map[channel] ** 2;
    }
    gain.push(square > 0 ? Math.max(.25, Math.min(2, product / square)) : 1);
  }
  return gain;
}

function closeColors(a, b) {
  return Math.abs(a[0] - b[0]) <= publishDelta && Math.abs(a[1] - b[1]) <= publishDelta
    && Math.abs(a[2] - b[2]) <= publishDelta;
}

/**
 * Whether `next` would draw the same as `current`: every colour either has learned draws within
 * the publishing tolerance, including one `current` drew with its fitted gain, and the gains for
 * colours neither has learned are close too.
 */
function closePalettes(current, next) {
  for (const name of ["top", "side"]) {
    if (!current.gain[name].every((value, channel) => Math.abs(value - next.gain[name][channel]) * 255 <= publishDelta)) {
      return false;
    }
  }
  for (const [learned, face] of [[[current.tops, next.tops], "top"], [[current.sides, next.sides], "side"]]) {
    for (const colors of learned) {
      for (const color of colors.keys()) {
        const r = color >> 16 & 255, g = color >> 8 & 255, b = color & 255;
        if (!closeColors(current[face](r, g, b), next[face](r, g, b))) return false;
      }
    }
  }
  return true;
}
