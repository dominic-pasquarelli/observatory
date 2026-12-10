import { Reveals, detailHoldMillis, seamBlocks } from "./terrain-detail.js";

const chunkSide = 16;
const pageSide = 8;
const overviewGrid = 4;
const archiveRegionSide = 16 * chunkSide;
const missingHeight = -32768;
const maximumTextureScale = 8;
// Overview regions use small rasters; a zoomed-out view can show a few hundred of them.
const rasterLimit = 640;
const rasterByteLimit = 24 * 1024 * 1024;
const rasterBuildMillis = 4;
const backdrop = "#101d25";
const grid = "#1b2a32";

const keyOf = (x, z) => x + "/" + z;
const clamp = (value, low, high) => Math.max(low, Math.min(high, value));
const mapOrigin = (camera, view) => ({
  x: view.width / 2 - camera.x * camera.scale,
  y: view.height / 2 - camera.z * camera.scale
});

function canvasOf(width, height) {
  const canvas = document.createElement("canvas");
  canvas.width = width;
  canvas.height = height;
  return canvas;
}

function looksLikeWater(r, g, b) {
  // Vanilla's water map color has equal red and green and nearly four times as much blue.
  return Math.abs(g - r) <= 3 && b >= 120 && b >= r * 3.7;
}

function terrainColor(destination, offset, r, g, b, shade, water) {
  if (water) {
    const light = (b - 120) / 135;
    destination[offset] = 24 + light * 15 + shade;
    destination[offset + 1] = 67 + light * 29 + shade;
    destination[offset + 2] = 85 + light * 24 + shade;
  } else {
    const tone = r * .22 + g * .65 + b * .13;
    destination[offset] = r * .82 + tone * .16 + shade;
    destination[offset + 1] = g * .82 + tone * .16 + shade + 2;
    destination[offset + 2] = b * .82 + tone * .16 + shade + 4;
  }
  destination[offset + 3] = 255;
}

function terrainShade(heights, index, side) {
  const y = heights?.[index];
  if (y == null || y === missingHeight) return 0;
  const north = index >= side ? heights[index - side] : y;
  const west = index % side ? heights[index - 1] : y;
  const delta = (north === missingHeight ? 0 : y - north) * 2 + (west === missingHeight ? 0 : y - west);
  return clamp(delta * 1.5, -12, 12);
}

function visibleCells(cells, side, box) {
  const x0 = Math.floor(box.left / side), z0 = Math.floor(box.top / side);
  const x1 = Math.floor(box.right / side), z1 = Math.floor(box.bottom / side);
  const span = (x1 - x0 + 1) * (z1 - z0 + 1);
  if (span >= cells.size) return cells.values();
  const visible = [];
  for (let z = z0; z <= z1; z++) for (let x = x0; x <= x1; x++) {
    const entry = cells.get(keyOf(x, z));
    if (entry) visible.push(entry);
  }
  return visible;
}

function visibleRect(box, x, z, width, height) {
  return x < box.right && x + width > box.left && z < box.bottom && z + height > box.top;
}

function paintAt(ctx, raster, x, z, width, height, origin, scale) {
  const left = Math.round(origin.x + x * scale);
  const top = Math.round(origin.y + z * scale);
  const right = Math.round(origin.x + (x + width) * scale);
  const bottom = Math.round(origin.y + (z + height) * scale);
  if (right > left && bottom > top) ctx.drawImage(raster, left, top, right - left, bottom - top);
}

/** Texels per block a textured page raster can use: powers of two up to `maximumTextureScale`. */
const textureFactors = [1, 2, 4, 8];

/** The raster cache key of page `id` textured at `factor` texels per block. */
function textureKey(id, factor) {
  return "texture/" + factor + "/" + id;
}

function buildPages(tiles, previous, rasters) {
  const pages = new Map();
  for (const tile of tiles?.values() ?? []) {
    const column = Math.floor(tile.x / pageSide), row = Math.floor(tile.z / pageSide);
    const key = keyOf(column, row);
    let page = pages.get(key);
    if (!page) {
      page = { id: key, x: column * pageSide, z: row * pageSide, tiles: [] };
      pages.set(key, page);
    }
    page.tiles.push(tile);
  }
  for (const [id, page] of pages) {
    page.tiles.sort((a, b) => a.z - b.z || a.x - b.x);
    const retained = [previous.get(id), rasters.get("terrain/" + id)?.page,
      ...textureFactors.map(factor => rasters.get(textureKey(id, factor))?.page)];
    const saved = retained.find(candidate => candidate?.tiles.length === page.tiles.length
      && page.tiles.every((tile, index) => tile === candidate.tiles[index]));
    if (saved) pages.set(id, saved);
  }
  return pages;
}

function textureKeys(tiles) {
  const keys = new Set();
  for (const tile of tiles) for (const index of tile.materialIndices ?? []) {
    const key = tile.palette?.[index];
    if (key) keys.add(key);
  }
  return keys;
}

function pageTextures(page, table, revision) {
  if (page.materialRevision === revision) return page.images;
  page.materialRevision = revision;
  page.textureKeys ??= textureKeys(page.tiles);
  const images = new Map();
  for (const key of page.textureKeys) {
    const image = table.textures[table.materials.get(key)?.[0]];
    if (image) images.set(key, image);
  }
  // A material bank can grow or reorder while keeping this page's top-face images identical.
  if (page.images?.size !== images.size || [...images].some(([key, image]) => page.images.get(key) !== image)) {
    page.images = images;
  }
  return page.images;
}

function blockTexture(bytes, factor) {
  const result = new Uint8ClampedArray(factor * factor * 4);
  const step = 16 / factor;
  for (let z = 0; z < factor; z++) for (let x = 0; x < factor; x++) {
    const dest = (z * factor + x) * 4;
    let r = 0, g = 0, b = 0, opacity = 0;
    for (let j = 0; j < step; j++) for (let i = 0; i < step; i++) {
      const source = ((z * step + j) * 16 + x * step + i) * 4;
      const alpha = bytes[source + 3] / 255;
      r += bytes[source] * alpha;
      g += bytes[source + 1] * alpha;
      b += bytes[source + 2] * alpha;
      opacity += alpha;
    }
    if (opacity === 0) continue;
    result[dest] = r / opacity;
    result[dest + 1] = g / opacity;
    result[dest + 2] = b / opacity;
    result[dest + 3] = opacity * 255 / (step * step);
  }
  return result;
}

function blendBlock(rgba, offset, base, texture, texel, tinted) {
  const weight = texture ? texture[texel + 3] / 255 * .54 : 0;
  const light = texture && tinted ? (texture[texel] * .22 + texture[texel + 1] * .65
    + texture[texel + 2] * .13 - 115) * .34 : 0;
  for (let channel = 0; channel < 3; channel++) {
    const surface = tinted ? base[channel] + light : texture?.[texel + channel] ?? base[channel];
    rgba[offset + channel] = base[channel] + (surface - base[channel]) * weight;
  }
  rgba[offset + 3] = 255;
}

function tileImage(page, factor, images, sprites) {
  const width = pageSide * chunkSide * factor;
  const raster = canvasOf(width, width);
  const ctx = raster.getContext("2d");
  const image = ctx.createImageData(width, width);
  const base = new Uint8ClampedArray(4);
  for (const tile of page.tiles) {
    const originX = (tile.x - page.x) * chunkSide, originZ = (tile.z - page.z) * chunkSide;
    for (let i = 0; i < chunkSide ** 2; i++) {
      if (tile.heights?.[i] === missingHeight) continue;
      const x = originX + i % chunkSide, z = originZ + Math.floor(i / chunkSide);
      const r = tile.colors[i * 3], g = tile.colors[i * 3 + 1], b = tile.colors[i * 3 + 2];
      const material = tile.palette?.[tile.materialIndices?.[i]];
      const water = material ? material === "minecraft:water" || material.startsWith("minecraft:water[") : looksLikeWater(r, g, b);
      const shade = water ? 0 : terrainShade(tile.heights, i, chunkSide);
      if (!images) {
        terrainColor(image.data, (z * width + x) * 4, r, g, b, shade, water);
        continue;
      }
      terrainColor(base, 0, r, g, b, shade, water);
      const bytes = images.get(material);
      let texture = bytes && sprites.get(bytes);
      if (bytes && !texture) {
        texture = blockTexture(bytes, factor);
        sprites.set(bytes, texture);
      }
      const tinted = water || /(?:grass|leaves|vine)/.test(material ?? "");
      for (let j = 0; j < factor; j++) for (let k = 0; k < factor; k++) {
        const offset = ((z * factor + j) * width + x * factor + k) * 4;
        blendBlock(image.data, offset, base, texture, (j * factor + k) * 4, tinted);
      }
    }
  }
  ctx.putImageData(image, 0, 0);
  return raster;
}

function paintOverviewTile(tile, image, x, z) {
  for (let i = 0; i < tile.heights.length; i++) {
    if (tile.heights[i] === missingHeight) continue;
    const offset = ((z + Math.floor(i / overviewGrid)) * image.width + x + i % overviewGrid) * 4;
    const r = tile.colors[i * 3], g = tile.colors[i * 3 + 1], b = tile.colors[i * 3 + 2];
    const water = looksLikeWater(r, g, b);
    terrainColor(image.data, offset, r, g, b, water ? 0 : terrainShade(tile.heights, i, overviewGrid), water);
  }
}

function archiveImage(region) {
  const width = (region.maxX - region.minX + 1) * overviewGrid;
  const height = (region.maxZ - region.minZ + 1) * overviewGrid;
  const raster = canvasOf(width, height);
  const ctx = raster.getContext("2d");
  const image = ctx.createImageData(width, height);
  for (const tile of region.tiles) {
    paintOverviewTile(tile, image, (tile.x - region.minX) * overviewGrid, (tile.z - region.minZ) * overviewGrid);
  }
  ctx.putImageData(image, 0, 0);
  return raster;
}

function previewImage(previews) {
  const columns = Math.min(128, previews.size);
  const width = columns * overviewGrid;
  const height = Math.ceil(previews.size / columns) * overviewGrid;
  const raster = canvasOf(width, height);
  const ctx = raster.getContext("2d");
  const image = ctx.createImageData(width, height);
  const positions = new Map();
  for (const preview of previews.values()) {
    const x = positions.size % columns * overviewGrid;
    const z = Math.floor(positions.size / columns) * overviewGrid;
    positions.set(preview, { x, z });
    paintOverviewTile(preview, image, x, z);
  }
  ctx.putImageData(image, 0, 0);
  return { raster, positions };
}

// Sides of a raster, as bits of a seam mask: north, south, west and east.
const sides = [[0, -1], [0, 1], [-1, 0], [1, 0]];

/**
 * A copy of `source` whose sides in `mask` fade to transparent over `width` pixels, so a finer
 * level blends into the coarser one drawn under it (terrain-detail.js).
 */
function featheredImage(source, mask, width) {
  const raster = canvasOf(source.width, source.height);
  const ctx = raster.getContext("2d");
  ctx.drawImage(source, 0, 0);
  ctx.globalCompositeOperation = "destination-out";
  const { width: w, height: h } = source;
  // Per side: the gradient's start and end, then the strip it fills.
  const ramps = [[0, 0, 0, width, 0, 0, w, width], [0, h, 0, h - width, 0, h - width, w, width],
    [0, 0, width, 0, 0, 0, width, h], [w, 0, w - width, 0, w - width, 0, width, h]];
  for (let side = 0; side < sides.length; side++) {
    if (!(mask & 1 << side)) continue;
    const [x0, y0, x1, y1, left, top, across, down] = ramps[side];
    const gradient = ctx.createLinearGradient(x0, y0, x1, y1);
    gradient.addColorStop(0, "rgba(0, 0, 0, 1)");
    gradient.addColorStop(1, "rgba(0, 0, 0, 0)");
    ctx.fillStyle = gradient;
    ctx.fillRect(left, top, across, down);
  }
  return raster;
}

/** The chunk just beyond `side` of a rectangle of chunks, at the middle of that side. */
function beyond(side, minX, minZ, maxX, maxZ) {
  const [dx, dz] = sides[side];
  return [dx < 0 ? minX - 1 : dx > 0 ? maxX + 1 : Math.floor((minX + maxX) / 2),
    dz < 0 ? minZ - 1 : dz > 0 ? maxZ + 1 : Math.floor((minZ + maxZ) / 2)];
}

function drawBackdrop(ctx, view, camera, origin) {
  ctx.fillStyle = backdrop;
  ctx.fillRect(0, 0, view.width, view.height);
  // Keep the coordinate grid legible on unsampled terrain at any zoom.
  const step = 2 ** Math.ceil(Math.log2(72 / camera.scale)) * camera.scale;
  ctx.beginPath();
  for (let x = origin.x % step; x <= view.width; x += step) {
    ctx.moveTo(Math.floor(x) + .5, 0);
    ctx.lineTo(Math.floor(x) + .5, view.height);
  }
  for (let y = origin.y % step; y <= view.height; y += step) {
    ctx.moveTo(0, Math.floor(y) + .5);
    ctx.lineTo(view.width, Math.floor(y) + .5);
  }
  ctx.strokeStyle = grid;
  ctx.lineWidth = 1;
  ctx.stroke();
}

/** North-up cartography composed from retained tile batches. Dynamic overlays draw separately. */
export class OverheadTerrainRenderer {
  constructor() {
    this.viewport = canvasOf(1, 1);
    this.context = this.viewport.getContext("2d");
    this.source = null;
    this.plan = null;
    this.pages = new Map();
    this.rasters = new Map();
    this.bytes = 0;
    this.materialRevision = 0;
    this.sprites = new Map();
    this.previews = null;
    this.previewCells = new Map();
    this.previewAtlas = null;
    // When each detail page and overview region was first drawn over the level below, so it fades in.
    // `box` is the area the previous paint showed, in blocks.
    this.pageReveals = new Reveals();
    this.regionReveals = new Reveals();
    this.box = null;
  }

  rasterFor(key, images, make, work, page = null, factor = 1) {
    let entry = this.rasters.get(key);
    if (!entry || entry.images !== images || entry.page !== page || entry.factor !== factor) {
      if (work.built && performance.now() >= work.deadline) {
        work.pending = true;
        // Baked pixels can still be displayed while assets for the same geometry refresh.
        if (entry?.page !== page) return null;
      } else {
        if (entry) this.bytes -= entry.bytes;
        const canvas = make();
        work.built = true;
        entry = { page, images, factor, canvas, bytes: canvas.width * canvas.height * 4 };
        this.bytes += entry.bytes;
      }
    }
    return this.touch(key, entry).canvas;
  }

  /** Whether the raster cached under `key` was built from `images` for `page` at `factor`. */
  fresh(key, images, page, factor) {
    const entry = this.rasters.get(key);
    return !!entry && entry.images === images && entry.page === page && entry.factor === factor;
  }

  /** The raster cached under `key` for `page`, if any, without building one. */
  cachedRaster(key, page) {
    const entry = this.rasters.get(key);
    return entry?.page === page ? this.touch(key, entry).canvas : null;
  }

  /** Marks a cached raster as most recently used and trims the cache to its budgets. */
  touch(key, entry) {
    this.rasters.delete(key);
    this.rasters.set(key, entry);
    while (this.rasters.size > rasterLimit || this.bytes > rasterByteLimit) {
      const oldest = this.rasters.keys().next().value;
      this.bytes -= this.rasters.get(oldest).bytes;
      this.rasters.delete(oldest);
    }
    return entry;
  }

  /**
   * Draws the terrain for `camera`. `refine` is called while rasters are still being built, and
   * `animate` while new terrain fades in over `fadeMillis` milliseconds (0 shows it at once). Detail
   * pages blend into the overview toward neighbouring pages in `savedPages` (saved detail not drawn).
   */
  draw(context, { camera, view, tiles, archive, materials, refine, animate = null, fadeMillis = 0, savedPages = null }) {
    const table = materials?.textures.length ? materials : null;
    const previous = this.plan;
    if (!previous || previous.pending || previous.fading || previous.tiles !== tiles || previous.archive !== archive
      || previous.saved !== savedPages
      || previous.view !== view || previous.table !== table || previous.x !== camera.x || previous.z !== camera.z
      || previous.scale !== camera.scale) {
      if (previous?.table !== table) this.materialRevision++;
      const { pending, fading } = this.paint({ camera, view, tiles, archive, table, fadeMillis, savedPages });
      this.plan = { tiles, archive, saved: savedPages, view, table, x: camera.x, z: camera.z, scale: camera.scale,
        pending, fading };
      if (pending) refine?.();
      if (fading) animate?.();
    }
    // When the viewport was last shown current: Explore's hand-over waits for a complete one.
    this.plan.at = performance.now();
    context.drawImage(this.viewport, 0, 0, view.width, view.height);
  }

  /** Whether a coarser level than saved detail has terrain at chunk `x`, `z`. */
  coarseAt(archive, x, z) {
    if (archive?.tiles?.has(keyOf(x, z))) return true;
    const size = archive?.previewSize;
    return !!size && this.previewCells.has(keyOf(Math.floor(x / size), Math.floor(z / size)));
  }

  /**
   * `raster` with its open sides feathered over `width` raster pixels: each side whose neighbour
   * is missing (`has(dx, dz)` false) where a coarser level has terrain (`coarse(side)` true).
   */
  seamed(key, raster, has, coarse, width, work, owner) {
    let mask = 0;
    for (let side = 0; side < sides.length; side++) {
      if (!has(...sides[side]) && coarse(side)) mask |= 1 << side;
    }
    if (!mask || !(width >= 1)) return raster;
    return this.rasterFor("seam/" + key, raster, () => featheredImage(raster, mask, width), work, owner,
      mask + "/" + width) ?? raster;
  }

  paint({ camera, view, tiles, archive, table, fadeMillis = 0, savedPages = null }) {
    const now = performance.now();
    if (this.source !== tiles) {
      this.pages = buildPages(tiles, this.pages, this.rasters);
      this.source = tiles;
    }
    const shown = this.box;
    const wasVisible = (x, z, width, height) => () => !!shown && visibleRect(shown, x, z, width, height);
    this.pageReveals.begin();
    this.regionReveals.begin();
    if (!tiles && !archive) {
      this.rasters.clear();
      this.previewCells.clear();
      this.previews = null;
      this.previewAtlas = null;
      this.bytes = 0;
    }
    const width = Math.max(1, Math.round(view.width * view.pixelRatio));
    const height = Math.max(1, Math.round(view.height * view.pixelRatio));
    if (this.viewport.width !== width || this.viewport.height !== height) {
      this.viewport.width = width;
      this.viewport.height = height;
    }
    const ctx = this.context;
    ctx.setTransform(view.pixelRatio, 0, 0, view.pixelRatio, 0, 0);
    ctx.imageSmoothingEnabled = false;
    const origin = mapOrigin(camera, view);
    const scale = camera.scale;
    const box = { left: -origin.x / scale, top: -origin.y / scale,
      right: (view.width - origin.x) / scale, bottom: (view.height - origin.y) / scale };
    const work = { deadline: performance.now() + rasterBuildMillis, built: false, pending: false };
    drawBackdrop(ctx, view, camera, origin);
    if (archive) this.paintArchive(ctx, box, origin, scale, archive, work, now, fadeMillis, wasVisible);
    const side = pageSide * chunkSide;
    const pages = [...visibleCells(this.pages, side, box)].filter(page =>
      visibleRect(box, page.x * chunkSide, page.z * chunkSide, side, side));
    // Budget texels across the entire viewport. Oversize views use fewer texels per
    // block for every visible page, with room in the cache for nearby pan targets.
    const pageBytes = side * side * 4;
    const limit = Math.sqrt(rasterByteLimit * .75 / (pageBytes * Math.max(1, pages.length)));
    const pixels = Math.max(1, Math.min(maximumTextureScale, limit, scale * view.pixelRatio));
    // Textures follow the zoom in powers of two, 0 meaning map colours. The resolution changes for
    // every visible page at once: until each has a raster at the new one, all keep the one on screen.
    const factor = table ? 2 ** Math.floor(Math.log2(pixels)) : 0;
    if (!factor || this.textureFactor === undefined) this.textureFactor = factor;
    const shownFactor = this.textureFactor;
    let complete = true;
    let sprites = this.sprites.get(factor);
    if (factor && !sprites) this.sprites.set(factor, sprites = new WeakMap());
    for (const page of pages) {
      const x = page.x * chunkSide, z = page.z * chunkSide;
      let raster = null;
      if (factor) {
        const images = pageTextures(page, table, this.materialRevision);
        if (images.size) {
          const key = textureKey(page.id, factor);
          const next = this.rasterFor(key, images, () => tileImage(page, factor, images, sprites), work, page, factor);
          if (shownFactor === factor) raster = next;
          else {
            complete &&= this.fresh(key, images, page, factor);
            // Map colours (factor 0) come from the page's terrain raster below.
            raster = shownFactor ? this.cachedRaster(textureKey(page.id, shownFactor), page) ?? next : null;
          }
        }
      }
      raster ??= this.rasterFor("terrain/" + page.id, null, () => tileImage(page, 1, null), work, page);
      if (!raster) continue;
      // Saved detail fades into the overview where more saved detail lies beyond what is drawn.
      const column = page.x / pageSide, row = page.z / pageSide;
      raster = this.seamed(page.id, raster, (dx, dz) => this.pages.has(keyOf(column + dx, row + dz)),
        edge => !!savedPages?.has(keyOf(page.x + sides[edge][0] * pageSide, page.z + sides[edge][1] * pageSide))
          && this.coarseAt(archive, ...beyond(edge, page.x, page.z, page.x + pageSide - 1, page.z + pageSide - 1)),
        seamBlocks(scale) * raster.width / side, work, page);
      this.pageReveals.show(page.id, wasVisible(x, z, side, side), now);
      ctx.globalAlpha = this.pageReveals.alpha(page.id, now, fadeMillis);
      paintAt(ctx, raster, x, z, side, side, origin, scale);
      ctx.globalAlpha = 1;
    }
    if (shownFactor !== factor) {
      // A cache too small for both resolutions cannot hold the view back for long.
      this.textureSince ??= now;
      if (complete || now - this.textureSince >= detailHoldMillis) {
        this.textureFactor = factor;
        this.textureSince = null;
      }
      // Another frame draws with the new resolution, or builds more of it.
      work.pending = true;
    } else this.textureSince = null;
    this.pageReveals.end();
    this.regionReveals.end();
    this.box = box;
    return { pending: work.pending,
      fading: this.pageReveals.fading(now, fadeMillis) || this.regionReveals.fading(now, fadeMillis) };
  }

  paintArchive(ctx, box, origin, scale, archive, work, now = 0, fadeMillis = 0, wasVisible = () => () => false) {
    const side = archive.previewSize * chunkSide;
    if (archive.previews?.size) {
      const previewSource = archive.index?.previews ?? archive.previews;
      if (side * scale >= 2 && this.previewAtlas?.source !== previewSource) {
        this.previewAtlas = { source: previewSource, ...previewImage(previewSource) };
      }
      if (this.previews !== archive.previews) {
        this.previews = archive.previews;
        this.previewCells = new Map();
        for (const preview of archive.previews.values()) {
          this.previewCells.set(keyOf(Math.floor(preview.x / archive.previewSize), Math.floor(preview.z / archive.previewSize)), preview);
        }
      }
      for (const preview of visibleCells(this.previewCells, side, box)) {
        const x = preview.x * chunkSide, z = preview.z * chunkSide;
        if (!visibleRect(box, x, z, side, side)) continue;
        if (side * scale < 2) this.paintDistantPoint(ctx, preview, x, z, side, origin, scale);
        else {
          const { raster, positions } = this.previewAtlas;
          const source = positions.get(preview);
          const left = Math.round(origin.x + x * scale), top = Math.round(origin.y + z * scale);
          const width = Math.round(origin.x + (x + side) * scale) - left;
          const height = Math.round(origin.y + (z + side) * scale) - top;
          if (source) ctx.drawImage(raster, source.x, source.z, overviewGrid, overviewGrid, left, top, width, height);
        }
      }
    }
    if (!archive.regions?.size) return;
    const regionChunks = archiveRegionSide / chunkSide;
    const size = archive.previewSize;
    const previewAt = (x, z) => !!size && this.previewCells.has(keyOf(Math.floor(x / size), Math.floor(z / size)));
    for (const region of visibleCells(archive.regions, archiveRegionSide, box)) {
      const x = region.minX * chunkSide, z = region.minZ * chunkSide;
      const width = (region.maxX - region.minX + 1) * chunkSide;
      const height = (region.maxZ - region.minZ + 1) * chunkSide;
      if (!visibleRect(box, x, z, width, height)) continue;
      let raster = this.rasterFor(region, null, () => archiveImage(region), work);
      if (!raster) continue;
      // Overview pages fade into the coarse preview where the loaded pages end.
      const column = Math.floor(region.minX / regionChunks), row = Math.floor(region.minZ / regionChunks);
      const id = keyOf(column, row);
      raster = this.seamed("region/" + id, raster, (dx, dz) => archive.regions.has(keyOf(column + dx, row + dz)),
        edge => previewAt(...beyond(edge, region.minX, region.minZ, region.maxX, region.maxZ)),
        seamBlocks(scale) * overviewGrid / chunkSide, work, region);
      this.regionReveals.show(id, wasVisible(x, z, width, height), now);
      ctx.globalAlpha = this.regionReveals.alpha(id, now, fadeMillis);
      paintAt(ctx, raster, x, z, width, height, origin, scale);
      ctx.globalAlpha = 1;
    }
  }

  paintDistantPoint(ctx, tile, x, z, side, origin, scale) {
    const cell = tile.heights.findIndex(height => height !== missingHeight);
    if (cell < 0) return;
    const offset = cell * 3;
    const spacing = side / overviewGrid;
    const left = x + (cell % overviewGrid + .5) * spacing;
    const top = z + (Math.floor(cell / overviewGrid) + .5) * spacing;
    ctx.fillStyle = `rgb(${tile.colors[offset]}, ${tile.colors[offset + 1]}, ${tile.colors[offset + 2]})`;
    ctx.fillRect(Math.round(origin.x + left * scale) - 1, Math.round(origin.y + top * scale) - 1, 2, 2);
  }
}
