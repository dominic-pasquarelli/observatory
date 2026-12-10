/**
 * The seed explorer's map layer: predicted biomes, structure starts, slime chunks and the world
 * spawn, plus the comparison of loaded chunks with those predictions. It fetches tiles from the
 * server's seed routes (seed-client.js), keeps them in bounded caches per dimension, draws them on
 * the 2D map and answers hit tests. The drawer is seed-panel.js; tile geometry and decoding are in
 * seed-tiles.js and colours in seed-palette.js.
 *
 * Everything drawn here is a prediction from the server's current worldgen except the comparison,
 * which reports what loaded chunks store. The two are drawn differently and never merged.
 */
import { SeedClient } from "./seed-client.js";
import {
  biomeAt, biomeLevel, biomeSamples, biomeSpacing, biomeTileBlocks, driftChunks, driftVisible, maximumBiomeLevel,
  maximumStructureLevel, readBiomeTile, readDriftTile, readSeedSummary, readSlimeTile, readStructureTile,
  slimeChunks, slimeVisible, structureLevel, structureTileBlocks, unknownBiome, visibleTiles
} from "./seed-tiles.js";
import { biomeColor, cssColor, lightBackground, structureStyle, words } from "./seed-palette.js";

export const seedPath = "/api/v1/seed";
const cacheLimits = { biomes: 480, structures: 160, slime: 96, drift: 48 };
// Requests queued or running before the layer waits for answers instead of asking for more.
const requestBudget = 8;
const structurePollMillis = 400;
const driftPollMillis = 5000;
const retryMillis = [1500, 4000, 12000, 30000, 60000];
// Up to this many structures in view draw with their glyph; beyond it, as dots.
const glyphLimit = 1500;
// Unchecked candidates draw as faint rings only while there are fewer than this many in view.
const pendingLimit = 1200;
const hitRadius = 11;
const backdrop = 0x10191f;

export const seedLayerDefaults = Object.freeze({
  enabled: false, biomes: true, y: "surface", opacity: .55, structures: true, slime: false, spawn: true, drift: false
});

/** A bounded map that forgets the least recently used entry. */
class TileCache {
  constructor(limit) {
    this.limit = limit;
    this.entries = new Map();
  }

  /** The entry for `key`, created when missing, marked as recently used. */
  use(key) {
    let entry = this.entries.get(key);
    if (entry) this.entries.delete(key);
    else entry = { key, state: "idle", data: null, retryAt: 0, pollAt: Infinity, failures: 0 };
    this.entries.set(key, entry);
    while (this.entries.size > this.limit) this.entries.delete(this.entries.keys().next().value);
    return entry;
  }

  /** The entry for `key` if it holds data, without changing its age. */
  ready(key) {
    const entry = this.entries.get(key);
    return entry?.data ? entry : null;
  }
}

class DimensionSeed {
  constructor(id) {
    this.id = id;
    this.summary = null;
    this.colors = null;
    this.status = "idle";
    this.retryAt = 0;
    this.failures = 0;
    this.biomes = new TileCache(cacheLimits.biomes);
    this.structures = new TileCache(cacheLimits.structures);
    this.slime = new TileCache(cacheLimits.slime);
    this.drift = new TileCache(cacheLimits.drift);
  }
}

export class SeedExplorer {
  /**
   * @param keys `() => ({ manage, key })`.
   * @param invalidate asks the map for a frame.
   * @param changed called when availability, the summary or the panel's figures may have changed.
   */
  constructor({ keys, invalidate, changed = () => {} }) {
    this.keys = keys;
    this.invalidate = invalidate;
    this.changed = changed;
    this.client = new SeedClient({ keys, onRun: () => this.restart() });
    this.dimensions = new Map();
    this.dimension = null;
    this.layers = { ...seedLayerDefaults };
    this.hidden = new Set();
    this.highlight = null;
    // Which links the server lets open the seed explorer ("manage", "viewers" or "none"), from its map
    // responses, and how the server last answered this link ("manager", "viewer" or "denied").
    this.offered = null;
    this.access = "unknown";
    this.wasAvailable = false;
    this.wanted = new Set();
    this.wakeAt = Infinity;
    this.wakeTimer = 0;
    this.icons = [];
    this.inView = emptyView();
    this.scene = null;
    this.selected = null;
    this.hovered = null;
  }

  /** Whether this link may ask for seed data: the server offers it to the key this tab holds. */
  get available() {
    return this.offered === "viewers" || this.offered === "manage" && !!this.keys().manage && !this.client.mapKeyOnly;
  }

  /**
   * Records which links the server offers the seed explorer to, from a map response's `X-Observatory-Seed`,
   * and starts or stops asking when that or the key this tab holds changes whether this link qualifies.
   */
  offer(value) {
    this.offered = value === "manage" || value === "viewers" ? value : "none";
    const available = this.available;
    if (available === this.wasAvailable) return;
    this.wasAvailable = available;
    this.client.clear();
    if (available && this.dimension && this.dimension.status !== "ready") this.loadSummary(this.dimension);
    this.changed();
    this.invalidate();
  }

  get summary() {
    return this.dimension?.summary ?? null;
  }

  /** Whether the layers draw: switched on, with a summary for the shown dimension. */
  get active() {
    return this.layers.enabled && this.available && !!this.summary;
  }

  setLayers(layers) {
    const before = this.layers;
    this.layers = { ...before, ...layers };
    if (before.y !== this.layers.y) this.selected = null;
    this.invalidate();
  }

  setHidden(ids) {
    this.hidden = new Set(ids);
    if (this.selected && this.hidden.has(this.summary?.structures[this.selected.structure]?.id)) this.selected = null;
    this.invalidate();
  }

  /** Dims every biome except catalog index `index`, or none when null. */
  setHighlight(index) {
    if (this.highlight === index) return;
    this.highlight = index;
    if (this.dimension) this.dimension.colors = null;
    this.invalidate();
  }

  setDimension(id) {
    if ((this.dimension?.id ?? null) === (id ?? null)) return;
    this.client.clear();
    this.selected = this.hovered = null;
    this.highlight = null;
    this.dimension = null;
    if (id) {
      if (!this.dimensions.has(id)) this.dimensions.set(id, new DimensionSeed(id));
      this.dimension = this.dimensions.get(id);
      if (this.available && this.dimension.status !== "ready") this.loadSummary(this.dimension);
    }
    this.changed();
    this.invalidate();
  }

  /** The server started a new run: worldgen, datapacks or the seed itself may differ. */
  restart() {
    this.client.clear();
    const id = this.dimension?.id ?? null;
    this.dimensions.clear();
    this.dimension = null;
    this.setDimension(id);
  }

  async loadSummary(dimension) {
    if (dimension.status === "loading" || !this.available) return;
    dimension.status = "loading";
    const reply = await this.client.get(seedPath, { dimension: dimension.id });
    if (this.dimensions.get(dimension.id) !== dimension) return;
    if (reply.skipped) {
      dimension.status = "idle";
      return;
    }
    if (reply.status === 200) {
      const summary = readSeedSummary(reply.data, dimension.id);
      if (summary) {
        dimension.summary = summary;
        dimension.colors = null;
        dimension.status = "ready";
        dimension.failures = 0;
        this.access = reply.manager ? "manager" : "viewer";
      } else this.retrySummary(dimension, "failed", 0);
    } else if (reply.status === 202 || reply.status === 503) {
      this.retrySummary(dimension, "preparing", reply.retryAfter);
    } else if (reply.status === 401 || reply.status === 403) {
      dimension.status = "denied";
      this.access = "denied";
    } else if (reply.status === 404) {
      dimension.status = "missing";
    } else this.retrySummary(dimension, "failed", reply.retryAfter);
    this.changed();
    this.invalidate();
  }

  retrySummary(dimension, status, seconds) {
    dimension.status = status;
    const delay = seconds > 0 ? seconds * 1000 : retryMillis[Math.min(dimension.failures, retryMillis.length - 1)];
    if (status === "failed") dimension.failures++;
    setTimeout(() => {
      if (this.dimension === dimension && dimension.status === status) this.loadSummary(dimension);
    }, delay);
  }

  /**
   * Draws the enabled layers for the 2D `scene` ({ camera, view }) and asks for the tiles it lacks.
   * Draws nothing while the layers are off or before the summary arrives.
   */
  draw(context, scene) {
    this.scene = scene;
    this.icons = [];
    this.wanted.clear();
    this.inView = emptyView();
    const dimension = this.dimension;
    if (!this.active || !dimension) return;
    const now = performance.now();
    const loading = { count: 0 };
    context.save();
    context.imageSmoothingEnabled = false;
    if (this.layers.biomes) this.drawBiomes(context, scene, dimension, now, loading);
    if (this.layers.slime && dimension.summary.slime.available) this.drawSlime(context, scene, dimension, now, loading);
    const drift = this.layers.drift && driftVisible(scene.camera.scale, scene.view)
      ? this.drawDrift(context, scene, dimension, now, loading) : null;
    if (this.layers.structures) this.drawStructures(context, scene, dimension, now, loading, drift);
    if (this.layers.spawn) this.drawSpawn(context, scene, dimension.summary.spawn);
    context.restore();
    this.inView.loading = loading.count;
    this.inView.drift = drift?.summary ?? null;
    this.scheduleWake(now);
    this.changed();
  }

  // Requests -------------------------------------------------------------------------------------------------

  /** Marks `entry` as wanted and requests it when it is due and the request budget allows. */
  want(kind, entry, now, request) {
    this.wanted.add(kind + "|" + entry.key);
    if (entry.state === "loading") return;
    const due = entry.state === "idle" ? now : entry.data && entry.state === "ready" ? entry.pollAt : entry.retryAt;
    if (due > now) {
      this.wakeAt = Math.min(this.wakeAt, due);
      return;
    }
    if (document.hidden || this.client.busy >= requestBudget) return;
    this.fetchTile(kind, entry, request);
  }

  async fetchTile(kind, entry, { params, read, poll }) {
    const dimension = this.dimension;
    entry.state = "loading";
    entry.pollAt = Infinity;
    const key = kind + "|" + entry.key;
    const reply = await this.client.get(seedPath + "/" + kind, { dimension: dimension.id, ...params },
      () => this.dimension === dimension && this.wanted.has(key));
    if (this.dimensions.get(dimension.id) !== dimension || !dimension.summary) return;
    const now = performance.now();
    const tile = reply.status === 200 ? read(reply.data, dimension.summary) : null;
    if (reply.skipped) {
      // The view moved on before the request started: ask again whenever it is wanted.
      entry.state = entry.data ? "ready" : "idle";
      entry.pollAt = entry.data && poll ? now + poll(entry.data) : Infinity;
    } else if (tile) {
      entry.data = tile;
      entry.state = "ready";
      entry.failures = 0;
      entry.canvas = entry.colors = null;
      entry.pollAt = poll ? now + poll(tile) : Infinity;
    } else if (reply.status === 0 || reply.status === 202 || reply.status === 503) {
      // A network failure, still preparing or busy: try again once it is wanted and due.
      entry.state = entry.data ? "ready" : "waiting";
      entry.retryAt = now + Math.max(500, (reply.retryAfter || 1) * 1000);
      if (entry.data) entry.pollAt = entry.retryAt;
    } else if (reply.status === 401 || reply.status === 403 || reply.status === 404) {
      // The link lost access or the dimension went away: start again from the summary.
      entry.state = "idle";
      dimension.summary = null;
      this.loadSummary(dimension);
    } else {
      entry.state = entry.data ? "ready" : "failed";
      entry.retryAt = now + retryMillis[Math.min(entry.failures++, retryMillis.length - 1)];
      if (entry.data) entry.pollAt = entry.retryAt;
    }
    this.invalidate();
  }

  scheduleWake(now) {
    const at = this.wakeAt;
    this.wakeAt = Infinity;
    if (!Number.isFinite(at)) return;
    if (this.wakeTimer) {
      if (this.wakeTimerAt <= at) return;
      clearTimeout(this.wakeTimer);
    }
    this.wakeTimerAt = at;
    this.wakeTimer = setTimeout(() => {
      this.wakeTimer = 0;
      this.invalidate();
    }, Math.max(16, at - now));
  }

  // Biomes ---------------------------------------------------------------------------------------------------

  drawBiomes(context, scene, dimension, now, loading) {
    const { camera, view } = scene;
    const level = biomeLevel(camera.scale);
    const blocks = biomeTileBlocks(level);
    const y = this.layers.y;
    const colors = this.biomeColors(dimension);
    // The opacity setting is for biomes only; the layers drawn after them keep their own.
    const alpha = context.globalAlpha;
    context.globalAlpha = alpha * this.layers.opacity;
    for (const tile of visibleTiles(camera, view, blocks)) {
      const entry = dimension.biomes.use(biomeKey(y, level, tile.x, tile.z));
      this.want("biomes", entry, now, {
        params: { level, x: tile.x, z: tile.z, y },
        read: (data, summary) => readBiomeTile(data, dimension.id, { level, x: tile.x, z: tile.z }, summary.biomes.length)
      });
      if (entry.state === "loading" || entry.state === "waiting" || entry.state === "idle") loading.count++;
      if (entry.data) this.drawBiomeTile(context, scene, entry, colors, null);
      else this.drawBiomeFallback(context, scene, dimension, colors, y, level, tile);
    }
    context.globalAlpha = alpha;
  }

  drawBiomeFallback(context, scene, dimension, colors, y, level, tile) {
    // A coarser tile stands in, cropped to this tile's square.
    for (let up = 1; up <= 3 && level + up <= maximumBiomeLevel; up++) {
      const parentX = Math.floor(tile.x / (1 << up));
      const parentZ = Math.floor(tile.z / (1 << up));
      const parent = dimension.biomes.ready(biomeKey(y, level + up, parentX, parentZ));
      if (!parent) continue;
      const size = biomeSamples >> up;
      this.drawBiomeTile(context, scene, parent, colors, {
        sx: (tile.x - parentX * (1 << up)) * size, sz: (tile.z - parentZ * (1 << up)) * size, size, level, tile
      });
      return;
    }
    // Otherwise the four finer tiles, if all were kept from a closer view.
    if (level === 0) return;
    for (let dz = 0; dz < 2; dz++) {
      for (let dx = 0; dx < 2; dx++) {
        const child = dimension.biomes.ready(biomeKey(y, level - 1, tile.x * 2 + dx, tile.z * 2 + dz));
        if (child) this.drawBiomeTile(context, scene, child, colors, null);
      }
    }
  }

  /** Draws `entry`, or the `crop` of it covering a finer tile. */
  drawBiomeTile(context, scene, entry, colors, crop) {
    const tile = entry.data;
    if (entry.colors !== colors) {
      entry.canvas = paintBiomes(tile.indices, colors, entry.canvas ?? undefined);
      entry.colors = colors;
    }
    const level = crop ? crop.level : tile.level;
    const x = crop ? crop.tile.x : tile.x;
    const z = crop ? crop.tile.z : tile.z;
    const blocks = biomeTileBlocks(level);
    const rect = screenRect(scene, x * blocks, z * blocks, blocks);
    if (crop) context.drawImage(entry.canvas, crop.sx, crop.sz, crop.size, crop.size, rect.x, rect.y, rect.width, rect.height);
    else context.drawImage(entry.canvas, rect.x, rect.y, rect.width, rect.height);
  }

  /** RGBA bytes per catalog index, dimmed apart from the highlighted biome. */
  biomeColors(dimension) {
    if (dimension.colors) return dimension.colors;
    const biomes = dimension.summary.biomes;
    const colors = new Uint8ClampedArray((biomes.length + 1) * 4);
    biomes.forEach((biome, index) => {
      let color = biomeColor(biome);
      if (this.highlight !== null && index !== this.highlight) color = mixColor(color, backdrop, .78);
      colors.set([(color >> 16) & 255, (color >> 8) & 255, color & 255, 255], index * 4);
    });
    // Unknown samples stay transparent.
    dimension.colors = colors;
    return colors;
  }

  /** The predicted biome nearest world `x`, `z` in the finest tile on hand, or null. */
  biomeAtPoint(x, z) {
    const dimension = this.dimension;
    if (!dimension?.summary || !this.scene) return null;
    const first = biomeLevel(this.scene.camera.scale);
    for (let level = first; level <= maximumBiomeLevel; level++) {
      const blocks = biomeTileBlocks(level);
      const entry = dimension.biomes.ready(biomeKey(this.layers.y, level, Math.floor(x / blocks), Math.floor(z / blocks)));
      if (!entry) continue;
      const index = biomeAt(entry.data, x, z);
      return index === null || index === unknownBiome ? null : index;
    }
    return null;
  }

  /** Shares of the predicted biomes in the last frame's view, largest first, from the tiles on hand. */
  biomesInView(limit = 12) {
    const scene = this.scene;
    const dimension = this.dimension;
    if (!this.active || !this.layers.biomes || !scene) return [];
    const { camera, view } = scene;
    const level = biomeLevel(camera.scale);
    const blocks = biomeTileBlocks(level);
    const spacing = biomeSpacing(level);
    const minX = camera.x - view.width / 2 / camera.scale;
    const maxX = camera.x + view.width / 2 / camera.scale;
    const minZ = camera.z - view.height / 2 / camera.scale;
    const maxZ = camera.z + view.height / 2 / camera.scale;
    const sample = value => Math.max(0, Math.min(biomeSamples - 1, Math.floor(value / spacing)));
    const counts = new Map();
    let total = 0;
    for (const tile of visibleTiles(camera, view, blocks)) {
      const entry = dimension.biomes.ready(biomeKey(this.layers.y, level, tile.x, tile.z));
      if (!entry) continue;
      const originX = tile.x * blocks;
      const originZ = tile.z * blocks;
      const lastColumn = sample(maxX - originX);
      const lastRow = sample(maxZ - originZ);
      for (let row = sample(minZ - originZ); row <= lastRow; row++) {
        for (let column = sample(minX - originX); column <= lastColumn; column++) {
          const index = entry.data.indices[row * biomeSamples + column];
          if (index === unknownBiome) continue;
          counts.set(index, (counts.get(index) ?? 0) + 1);
          total++;
        }
      }
    }
    return [...counts].sort((first, second) => second[1] - first[1]).slice(0, limit)
      .map(([index, count]) => ({ index, share: count / total }));
  }

  // Slime chunks ---------------------------------------------------------------------------------------------

  drawSlime(context, scene, dimension, now, loading) {
    const { camera, view } = scene;
    if (!slimeVisible(camera.scale)) return;
    const blocks = slimeChunks * 16;
    for (const tile of visibleTiles(camera, view, blocks)) {
      const entry = dimension.slime.use(tile.x + "|" + tile.z);
      this.want("slime", entry, now, {
        params: { x: tile.x, z: tile.z },
        read: data => readSlimeTile(data, dimension.id, tile)
      });
      if (!entry.data) {
        loading.count++;
        continue;
      }
      if (!entry.canvas) entry.canvas = paintSlime(entry.data.bits);
      const rect = screenRect(scene, tile.x * blocks, tile.z * blocks, blocks);
      context.drawImage(entry.canvas, rect.x, rect.y, rect.width, rect.height);
      if (camera.scale * 16 >= 12) this.outlineSlime(context, scene, entry.data, tile, blocks);
    }
  }

  outlineSlime(context, scene, tile, position, blocks) {
    const { camera, view } = scene;
    const size = 16 * camera.scale;
    const originX = view.width / 2 + (position.x * blocks - camera.x) * camera.scale;
    const originZ = view.height / 2 + (position.z * blocks - camera.z) * camera.scale;
    const first = Math.max(0, Math.floor(-originX / size));
    const last = Math.min(slimeChunks - 1, Math.floor((view.width - originX) / size));
    const top = Math.max(0, Math.floor(-originZ / size));
    const bottom = Math.min(slimeChunks - 1, Math.floor((view.height - originZ) / size));
    context.beginPath();
    for (let row = top; row <= bottom; row++) {
      for (let column = first; column <= last; column++) {
        const index = row * slimeChunks + column;
        if (tile.bits[index >> 3] & (1 << (index & 7))) {
          context.rect(Math.round(originX + column * size) + .5, Math.round(originZ + row * size) + .5,
            Math.round(size) - 1, Math.round(size) - 1);
        }
      }
    }
    context.strokeStyle = "rgb(124 230 110 / .8)";
    context.lineWidth = 1;
    context.stroke();
  }

  /** Whether the chunk at world `x`, `z` is a slime chunk, or null when its tile is not on hand. */
  slimeAtPoint(x, z) {
    const chunkX = Math.floor(x / 16);
    const chunkZ = Math.floor(z / 16);
    const tileX = Math.floor(chunkX / slimeChunks);
    const tileZ = Math.floor(chunkZ / slimeChunks);
    const entry = this.dimension?.slime.ready(tileX + "|" + tileZ);
    if (!entry) return null;
    const index = (chunkZ - tileZ * slimeChunks) * slimeChunks + chunkX - tileX * slimeChunks;
    return (entry.data.bits[index >> 3] & (1 << (index & 7))) !== 0;
  }

  // Loaded-chunk comparison ----------------------------------------------------------------------------------

  drawDrift(context, scene, dimension, now, loading) {
    const { camera, view } = scene;
    const blocks = driftChunks * 16;
    const summary = { loaded: 0, compared: 0, differing: 0, matched: 0, missing: 0, unexpected: 0,
      structuresCompared: true, oldest: null, errors: [] };
    const starts = new Map();
    const unexpected = [];
    const chunkSize = 16 * camera.scale;
    const differing = new Path2D();
    const agreeing = new Path2D();
    for (const tile of visibleTiles(camera, view, blocks)) {
      const entry = dimension.drift.use(tile.x + "|" + tile.z);
      this.want("drift", entry, now, {
        params: { x: tile.x, z: tile.z },
        read: (data, seedSummary) => readDriftTile(data, dimension.id, tile, seedSummary),
        poll: () => driftPollMillis
      });
      const result = entry.data;
      if (!result) {
        loading.count++;
        continue;
      }
      summary.loaded += result.loaded;
      summary.structuresCompared &&= result.structuresCompared;
      if (result.readAt !== null) summary.oldest = Math.min(summary.oldest ?? result.readAt, result.readAt);
      for (const error of result.errors) if (summary.errors.length < 4) summary.errors.push(error);
      for (const chunk of result.chunks) {
        summary.compared++;
        const x = view.width / 2 + (chunk.chunkX * 16 - camera.x) * camera.scale;
        const y = view.height / 2 + (chunk.chunkZ * 16 - camera.z) * camera.scale;
        if (x + chunkSize < 0 || y + chunkSize < 0 || x > view.width || y > view.height) continue;
        if (chunk.differing > 0) {
          summary.differing++;
          differing.rect(x, y, chunkSize, chunkSize);
        } else agreeing.rect(x, y, chunkSize, chunkSize);
      }
      for (const structure of result.structures) {
        summary[structure.status]++;
        if (structure.status === "unexpected") unexpected.push(structure);
        else starts.set(startKey(structure.structure, structure.chunkX, structure.chunkZ), structure.status);
      }
    }
    context.fillStyle = "rgb(109 229 200 / .16)";
    context.fill(agreeing);
    context.fillStyle = "rgb(255 138 36 / .55)";
    context.fill(differing);
    if (chunkSize >= 6) {
      // A dark rim under the orange edge keeps the mark readable over any biome color.
      context.strokeStyle = "rgb(24 14 4 / .55)";
      context.lineWidth = 3;
      context.stroke(differing);
      context.strokeStyle = "rgb(255 138 36)";
      context.lineWidth = 1.5;
      context.stroke(differing);
    }
    for (const structure of unexpected) this.drawUnexpected(context, scene, structure);
    return { summary, starts };
  }

  drawUnexpected(context, scene, structure) {
    const point = project(scene, structure.x, structure.z);
    if (!onScreen(point, scene.view, 12)) return;
    const size = 7;
    context.beginPath();
    context.moveTo(point.x, point.y - size);
    context.lineTo(point.x + size, point.y);
    context.lineTo(point.x, point.y + size);
    context.lineTo(point.x - size, point.y);
    context.closePath();
    context.fillStyle = "#ff8a24";
    context.fill();
    context.strokeStyle = "#10191f";
    context.lineWidth = 1.5;
    context.stroke();
    this.icons.push({ kind: "unexpected", x: point.x, y: point.y, radius: size, ...structure });
  }

  // Structures -----------------------------------------------------------------------------------------------

  drawStructures(context, scene, dimension, now, loading, drift) {
    const { camera, view } = scene;
    const summary = dimension.summary;
    const inView = this.inView;
    inView.structuresEnabled = summary.structuresEnabled;
    const level = structureLevel(camera.scale, view);
    const blocks = structureTileBlocks(level);
    const tiles = [];
    for (const tile of visibleTiles(camera, view, blocks, 24)) {
      const entry = dimension.structures.use(level + "|" + tile.x + "|" + tile.z);
      this.want("structures", entry, now, {
        params: { level, x: tile.x, z: tile.z },
        read: (data, seedSummary) => readStructureTile(data, dimension.id, { level, x: tile.x, z: tile.z }, seedSummary),
        poll: result => result.complete ? Infinity : structurePollMillis
      });
      if (!entry.data?.complete) loading.count++;
      if (entry.data) tiles.push(entry.data);
      else tiles.push(...structureFallback(dimension, level, tile));
    }
    const seen = new Set();
    const shown = [];
    const pending = [];
    const margin = 14;
    for (const tile of tiles) {
      for (const set of tile.omitted) inView.omitted.add(set);
      for (const error of tile.errors) inView.errors.add(error);
      inView.truncated ||= tile.truncated;
      for (const start of tile.starts) {
        const key = start.set + "|" + start.chunkX + "|" + start.chunkZ;
        if (seen.has(key)) continue;
        seen.add(key);
        const point = project(scene, start.x, start.z);
        if (!onScreen(point, view, margin)) continue;
        inView.structures.set(start.structure, (inView.structures.get(start.structure) ?? 0) + 1);
        if (this.hidden.has(summary.structures[start.structure].id)) continue;
        shown.push({ start, point });
      }
      for (const candidate of tile.pending) {
        const point = project(scene, candidate.chunkX * 16 + 8, candidate.chunkZ * 16 + 8);
        if (onScreen(point, view, 4)) pending.push(point);
      }
    }
    inView.pending = pending.length;
    if (pending.length && pending.length < pendingLimit) {
      context.beginPath();
      for (const point of pending) {
        context.moveTo(point.x + 4, point.y);
        context.arc(point.x, point.y, 4, 0, Math.PI * 2);
      }
      context.strokeStyle = "rgb(176 195 206 / .45)";
      context.lineWidth = 1;
      context.stroke();
    }
    const glyphs = shown.length <= glyphLimit;
    for (const { start, point } of shown) {
      const structure = summary.structures[start.structure];
      const style = structureStyle(structure);
      const status = drift?.starts.get(startKey(start.structure, start.chunkX, start.chunkZ)) ?? null;
      const selected = this.selected?.kind === "structure" && sameStart(this.selected, start);
      const radius = drawStructureIcon(context, point, style, glyphs, status, selected || this.hovered === start);
      this.icons.push({ kind: "structure", x: point.x, y: point.y, radius, start, status });
    }
  }

  // World spawn ----------------------------------------------------------------------------------------------

  drawSpawn(context, scene, spawn) {
    if (!spawn) return;
    const point = project(scene, spawn.x + .5, spawn.z + .5);
    if (!onScreen(point, scene.view, 20)) return;
    context.beginPath();
    context.arc(point.x, point.y, 7, 0, Math.PI * 2);
    context.fillStyle = "rgb(16 25 31 / .82)";
    context.fill();
    context.strokeStyle = "#f2f6f8";
    context.lineWidth = 1.5;
    context.stroke();
    context.beginPath();
    context.moveTo(point.x - 11, point.y);
    context.lineTo(point.x + 11, point.y);
    context.moveTo(point.x, point.y - 11);
    context.lineTo(point.x, point.y + 11);
    context.stroke();
    this.icons.push({ kind: "spawn", x: point.x, y: point.y, radius: 9, spawn });
  }

  // Interaction ----------------------------------------------------------------------------------------------

  /** The icon nearest viewport `point` within reach, or null. */
  hit(point) {
    if (!point || !this.active) return null;
    let best = null;
    let bestDistance = Infinity;
    for (const icon of this.icons) {
      const distance = Math.hypot(icon.x - point.x, icon.y - point.y);
      if (distance <= Math.max(hitRadius, icon.radius + 3) && distance < bestDistance) {
        best = icon;
        bestDistance = distance;
      }
    }
    return best;
  }

  /** Hovers `icon` (from hit()); returns whether the map needs a frame. */
  hover(icon) {
    const start = icon?.kind === "structure" ? icon.start : null;
    if (start === this.hovered) return false;
    this.hovered = start;
    return true;
  }

  /** Selects `icon` (from hit()), or clears the selection with null. */
  select(icon) {
    if (!icon) this.selected = null;
    else if (icon.kind === "structure") this.selected = { kind: "structure", ...icon.start, status: icon.status };
    else if (icon.kind === "unexpected") this.selected = { kind: "unexpected", ...icon };
    else if (icon.kind === "spawn") this.selected = { kind: "spawn", ...icon.spawn };
    this.changed();
    this.invalidate();
  }

  /** What the layers predict at world `x`, `z`: biome index, slime chunk and loaded-chunk biomes. */
  describe(x, z) {
    if (!this.active) return null;
    const biome = this.layers.biomes ? this.biomeAtPoint(x, z) : null;
    const slime = this.layers.slime && this.summary.slime.available && slimeVisible(this.scene?.camera.scale ?? 0)
      ? this.slimeAtPoint(x, z) : null;
    let drift = null;
    if (this.layers.drift) {
      const chunkX = Math.floor(x / 16);
      const chunkZ = Math.floor(z / 16);
      const entry = this.dimension.drift.ready(Math.floor(chunkX / driftChunks) + "|" + Math.floor(chunkZ / driftChunks));
      drift = entry?.data.chunks.find(chunk => chunk.chunkX === chunkX && chunk.chunkZ === chunkZ) ?? null;
    }
    return { biome, slime, drift };
  }

  /** The name a summary gives catalog entry `index` of `kind` ("biomes" or "structures"). */
  name(kind, index) {
    const entry = this.summary?.[kind]?.[index];
    if (!entry) return "Unknown";
    return entry.name ?? words(entry.id);
  }
}

// Helpers ----------------------------------------------------------------------------------------------------

/** What the last frame showed, for the drawer. */
function emptyView() {
  return { structures: new Map(), omitted: new Set(), truncated: false, pending: 0, errors: new Set(), loading: 0,
    drift: null, structuresEnabled: true };
}

function biomeKey(y, level, x, z) {
  return y + "|" + level + "|" + x + "|" + z;
}

function startKey(structure, chunkX, chunkZ) {
  return structure + "|" + chunkX + "|" + chunkZ;
}

function sameStart(first, second) {
  return first.set === second.set && first.chunkX === second.chunkX && first.chunkZ === second.chunkZ;
}

/** Ready structure tiles of a neighbouring level that cover `tile` while its own is on its way. */
function structureFallback(dimension, level, tile) {
  const found = [];
  for (let up = 1; up <= 2 && level + up <= maximumStructureLevel; up++) {
    const parent = dimension.structures.ready((level + up) + "|" + Math.floor(tile.x / (1 << up)) + "|" + Math.floor(tile.z / (1 << up)));
    if (parent) return [parent.data];
  }
  if (level === 0) return found;
  for (let dz = 0; dz < 2; dz++) {
    for (let dx = 0; dx < 2; dx++) {
      const child = dimension.structures.ready((level - 1) + "|" + (tile.x * 2 + dx) + "|" + (tile.z * 2 + dz));
      if (child) found.push(child.data);
    }
  }
  return found;
}

function project(scene, x, z) {
  const { camera, view } = scene;
  return { x: view.width / 2 + (x - camera.x) * camera.scale, y: view.height / 2 + (z - camera.z) * camera.scale };
}

function onScreen(point, view, margin) {
  return point.x >= -margin && point.y >= -margin && point.x <= view.width + margin && point.y <= view.height + margin;
}

/** The whole-pixel rectangle of a square of `blocks` from world `x`, `z`, so neighbouring tiles meet without seams. */
function screenRect(scene, x, z, blocks) {
  const { camera, view } = scene;
  const left = Math.round(view.width / 2 + (x - camera.x) * camera.scale);
  const top = Math.round(view.height / 2 + (z - camera.z) * camera.scale);
  const right = Math.round(view.width / 2 + (x + blocks - camera.x) * camera.scale);
  const bottom = Math.round(view.height / 2 + (z + blocks - camera.z) * camera.scale);
  return { x: left, y: top, width: right - left, height: bottom - top };
}

function createCanvas(size) {
  const canvas = document.createElement("canvas");
  canvas.width = canvas.height = size;
  return canvas;
}

function paintBiomes(indices, colors, canvas = createCanvas(biomeSamples)) {
  const context = canvas.getContext("2d");
  const image = context.createImageData(biomeSamples, biomeSamples);
  const unknown = colors.length / 4 - 1;
  for (let sample = 0; sample < indices.length; sample++) {
    const index = indices[sample] === unknownBiome ? unknown : Math.min(indices[sample], unknown);
    image.data.set(colors.subarray(index * 4, index * 4 + 4), sample * 4);
  }
  context.putImageData(image, 0, 0);
  return canvas;
}

function paintSlime(bits) {
  const canvas = createCanvas(slimeChunks);
  const context = canvas.getContext("2d");
  const image = context.createImageData(slimeChunks, slimeChunks);
  for (let index = 0; index < slimeChunks * slimeChunks; index++) {
    if (!(bits[index >> 3] & (1 << (index & 7)))) continue;
    image.data.set([96, 214, 92, 120], index * 4);
  }
  context.putImageData(image, 0, 0);
  return canvas;
}

function mixColor(color, other, amount) {
  const channel = shift => Math.round(((color >> shift) & 255) * (1 - amount) + ((other >> shift) & 255) * amount);
  return (channel(16) << 16) | (channel(8) << 8) | channel(0);
}

/** Draws one structure icon and returns its radius. `status` is the loaded-chunk comparison, if any. */
function drawStructureIcon(context, point, style, glyph, status, emphasised) {
  const radius = !glyph ? 3.5 : style.shape === "star" ? 9 : 7.5;
  const { x, y } = point;
  context.beginPath();
  if (style.shape === "star") {
    for (let corner = 0; corner < 10; corner++) {
      const angle = -Math.PI / 2 + corner * Math.PI / 5;
      const reach = corner % 2 ? radius * .48 : radius;
      context.lineTo(x + Math.cos(angle) * reach, y + Math.sin(angle) * reach);
    }
    context.closePath();
  } else if (style.shape === "square") {
    context.rect(x - radius * .85, y - radius * .85, radius * 1.7, radius * 1.7);
  } else context.arc(x, y, radius, 0, Math.PI * 2);
  context.fillStyle = cssColor(style.color);
  context.fill();
  context.strokeStyle = emphasised ? "#ffffff" : "#10191f";
  context.lineWidth = emphasised ? 2 : 1.25;
  context.stroke();
  if (glyph && style.shape !== "star") {
    context.fillStyle = lightBackground(style.color) ? "#10191f" : "#ffffff";
    context.font = "700 " + (style.glyph.length > 1 ? 7.5 : 9) + "px system-ui, sans-serif";
    context.textAlign = "center";
    context.textBaseline = "middle";
    context.fillText(style.glyph, x, y + .5);
  }
  if (status === "matched" || status === "missing") {
    // Teal ring: a loaded chunk holds this start. Red cross: the loaded chunk does not.
    context.beginPath();
    if (status === "matched") context.arc(x, y, radius + 3, 0, Math.PI * 2);
    else {
      context.moveTo(x - radius - 2, y - radius - 2);
      context.lineTo(x + radius + 2, y + radius + 2);
      context.moveTo(x + radius + 2, y - radius - 2);
      context.lineTo(x - radius - 2, y + radius + 2);
    }
    context.strokeStyle = status === "matched" ? "#6de5c8" : "#ff6b5e";
    context.lineWidth = 2;
    context.stroke();
  }
  return radius;
}

