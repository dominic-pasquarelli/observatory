/**
 * Seed explorer tiles: which tiles a 2D view needs at its zoom, and validated decoding of the
 * server's seed responses. Pure functions only; seed-explorer.js fetches, caches and draws.
 *
 * Geometry matches the server (dev.observatory.seedmap.SeedTiles):
 * - a biome tile holds 64 × 64 samples, `4 << level` blocks apart, each at the centre of its cell;
 * - a structure tile covers `32 << level` chunks on a side;
 * - a slime tile covers 64 × 64 chunks; a drift tile covers 32 × 32 chunks.
 */
import { binary } from "./protocol.js";

export const biomeSamples = 64;
export const maximumBiomeLevel = 10;
export const structureChunks = 32;
export const maximumStructureLevel = 10;
export const slimeChunks = 64;
export const driftChunks = 32;
export const unknownBiome = 0xffff;
const worldLimit = 30_000_000;
const maximumCatalog = 0xffff;
// A biome sample aims at about this many CSS pixels; finer would cost more tiles for little gain.
const biomeSamplePixels = 4;
// Slime chunks show once a chunk spans this many CSS pixels.
const slimeChunkPixels = 3;
// Loaded-chunk comparisons are requested only for views up to this many blocks across.
const driftSpanBlocks = 2560;
const dimensionPattern = /^[a-z0-9_.-]{1,64}:[a-z0-9_./-]{1,190}$/;

/** The biome level whose samples are nearest `biomeSamplePixels` at `scale` CSS pixels per block. */
export function biomeLevel(scale) {
  if (!(scale > 0)) return maximumBiomeLevel;
  const level = Math.round(Math.log2(biomeSamplePixels / (4 * scale)));
  return Math.max(0, Math.min(maximumBiomeLevel, level));
}

export function biomeSpacing(level) { return 4 << level; }

export function biomeTileBlocks(level) { return biomeSpacing(level) * biomeSamples; }

/** The structure level whose tiles are at least half as wide as the view, so few tiles cover it. */
export function structureLevel(scale, view) {
  const span = Math.max(view.width, view.height) / Math.max(scale, 1e-6);
  const level = Math.ceil(Math.log2(Math.max(1, span / (structureChunks * 16 * 2))));
  return Math.max(0, Math.min(maximumStructureLevel, level));
}

export function structureTileBlocks(level) { return (structureChunks << level) * 16; }

export function slimeVisible(scale) { return scale * 16 >= slimeChunkPixels; }

export function driftVisible(scale, view) {
  return Math.max(view.width, view.height) / Math.max(scale, 1e-6) <= driftSpanBlocks;
}

/**
 * Tile indices of side `tileBlocks` covering a 2D view plus `margin` CSS pixels, nearest the
 * centre first. Tiles wholly beyond the world limit are left out.
 */
export function visibleTiles(camera, view, tileBlocks, margin = 0) {
  const halfWidth = (view.width / 2 + margin) / camera.scale;
  const halfHeight = (view.height / 2 + margin) / camera.scale;
  const minX = Math.floor((camera.x - halfWidth) / tileBlocks);
  const maxX = Math.floor((camera.x + halfWidth) / tileBlocks);
  const minZ = Math.floor((camera.z - halfHeight) / tileBlocks);
  const maxZ = Math.floor((camera.z + halfHeight) / tileBlocks);
  const tiles = [];
  for (let z = minZ; z <= maxZ; z++) {
    for (let x = minX; x <= maxX; x++) {
      if (!inWorld(x, tileBlocks) || !inWorld(z, tileBlocks)) continue;
      const centreX = (x + .5) * tileBlocks;
      const centreZ = (z + .5) * tileBlocks;
      tiles.push({ x, z, distance: (centreX - camera.x) ** 2 + (centreZ - camera.z) ** 2 });
    }
  }
  return tiles.sort((first, second) => first.distance - second.distance);
}

function inWorld(tile, side) {
  const min = tile * side;
  return min + side > -worldLimit && min < worldLimit;
}

const integer = value => Number.isInteger(value);
const text = (value, limit = 512) => typeof value === "string" && value.length <= limit;

/** Validates a summary and returns it with lookups, or null. */
export function readSeedSummary(data, dimension) {
  if (data?.schemaVersion !== 1 || data.dimension !== dimension || !dimensionPattern.test(dimension)) return null;
  if (!Array.isArray(data.biomes) || data.biomes.length > maximumCatalog) return null;
  if (!Array.isArray(data.structures) || data.structures.length > maximumCatalog) return null;
  if (!Array.isArray(data.sets) || data.sets.length > 4096) return null;
  if (![data.minY, data.maxY, data.seaLevel].every(integer) || data.minY > data.maxY) return null;
  const biomes = [];
  for (const biome of data.biomes) {
    if (!text(biome?.id, 256) || !text(biome.name, 256)) return null;
    biomes.push({
      id: biome.id, name: biome.name, temperature: Number(biome.temperature) || 0, downfall: Number(biome.downfall) || 0,
      precipitation: !!biome.precipitation, water: integer(biome.water) ? biome.water : null,
      grass: integer(biome.grass) ? biome.grass : null, foliage: integer(biome.foliage) ? biome.foliage : null,
      categories: Array.isArray(biome.categories) ? biome.categories.filter(value => text(value, 32)) : [],
      possible: biome.possible !== false
    });
  }
  const structures = [];
  for (const structure of data.structures) {
    if (!text(structure?.id, 256)) return null;
    structures.push({ id: structure.id, type: text(structure.type, 256) ? structure.type : "",
      step: text(structure.step, 64) ? structure.step : "" });
  }
  const sets = [];
  for (const set of data.sets) {
    if (!text(set?.id, 256) || !Array.isArray(set.structures)) return null;
    const entries = [];
    for (const entry of set.structures) {
      if (!Array.isArray(entry) || !integer(entry[0]) || entry[0] < 0 || entry[0] >= structures.length) return null;
      entries.push({ structure: entry[0], weight: integer(entry[1]) ? entry[1] : 1 });
    }
    sets.push({ id: set.id, placement: text(set.placement) ? set.placement : "",
      kind: ["random_spread", "rings", "scanned"].includes(set.kind) ? set.kind : "scanned",
      spacing: integer(set.spacing) ? set.spacing : 0, separation: integer(set.separation) ? set.separation : 0,
      structures: entries });
  }
  const spawn = data.spawn && [data.spawn.x, data.spawn.y, data.spawn.z].every(integer) ? { ...data.spawn } : null;
  return {
    dimension, seed: typeof data.seed === "string" && /^-?\d{1,20}$/.test(data.seed) ? data.seed : null,
    generator: text(data.generator, 128) ? data.generator : "", biomeSource: text(data.biomeSource, 128) ? data.biomeSource : "",
    minY: data.minY, maxY: data.maxY, seaLevel: data.seaLevel, structuresEnabled: data.structuresEnabled !== false,
    spawn, biomes, structures, sets,
    slime: { available: !!data.slime?.available,
      limits: Array.isArray(data.slime?.limits) ? data.slime.limits.filter(value => text(value)) : [] }
  };
}

function sameTile(data, dimension, scope) {
  return data?.schemaVersion === 1 && data.dimension === dimension && data.x === scope.x && data.z === scope.z;
}

/** A biome tile as catalog indices, or null. */
export function readBiomeTile(data, dimension, scope, catalogSize) {
  if (!sameTile(data, dimension, scope) || data.level !== scope.level || data.size !== biomeSamples) return null;
  const bytes = binary(data.biomes, biomeSamples * biomeSamples * 2);
  if (!bytes) return null;
  const indices = new Uint16Array(biomeSamples * biomeSamples);
  const view = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength);
  for (let index = 0; index < indices.length; index++) {
    const value = view.getUint16(index * 2, true);
    indices[index] = value < catalogSize ? value : unknownBiome;
  }
  return { level: scope.level, x: scope.x, z: scope.z, y: integer(data.y) ? data.y : null, surface: !!data.surface, indices };
}

/** The catalog index sampled nearest world `x`, `z` in a biome tile, or null outside it. */
export function biomeAt(tile, x, z) {
  const spacing = biomeSpacing(tile.level);
  const column = Math.floor((x - tile.x * biomeTileBlocks(tile.level)) / spacing);
  const row = Math.floor((z - tile.z * biomeTileBlocks(tile.level)) / spacing);
  if (column < 0 || row < 0 || column >= biomeSamples || row >= biomeSamples) return null;
  return tile.indices[row * biomeSamples + column];
}

/** A slime tile as a bit set, or null. */
export function readSlimeTile(data, dimension, scope) {
  if (!sameTile(data, dimension, scope) || data.size !== slimeChunks) return null;
  const bits = binary(data.chunks, slimeChunks * slimeChunks / 8);
  return bits ? { x: scope.x, z: scope.z, available: !!data.available, bits } : null;
}

export function isSlimeChunk(tile, column, row) {
  const index = row * slimeChunks + column;
  return (tile.bits[index >> 3] & (1 << (index & 7))) !== 0;
}

const startShape = entry => Array.isArray(entry) && entry.length === 7 && entry.every(integer);

/** A structure tile's checked starts and still-pending candidates, or null. */
export function readStructureTile(data, dimension, scope, summary) {
  if (!sameTile(data, dimension, scope) || data.level !== scope.level) return null;
  if (!Array.isArray(data.starts) || !Array.isArray(data.pending) || !Array.isArray(data.omitted)) return null;
  const sets = summary.sets.length;
  const structures = summary.structures.length;
  const starts = [];
  for (const entry of data.starts) {
    if (!startShape(entry) || entry[0] < 0 || entry[0] >= sets || entry[1] < 0 || entry[1] >= structures) return null;
    starts.push({ set: entry[0], structure: entry[1], chunkX: entry[2], chunkZ: entry[3], x: entry[4], y: entry[5], z: entry[6] });
  }
  const pending = [];
  for (const entry of data.pending) {
    if (!Array.isArray(entry) || entry.length !== 3 || !entry.every(integer) || entry[0] < 0 || entry[0] >= sets) return null;
    pending.push({ set: entry[0], chunkX: entry[1], chunkZ: entry[2] });
  }
  const omitted = data.omitted.filter(value => integer(value) && value >= 0 && value < sets);
  return {
    level: scope.level, x: scope.x, z: scope.z, complete: !!data.complete, starts, pending, omitted,
    truncated: !!data.truncated, structuresEnabled: data.structuresEnabled !== false,
    errors: Array.isArray(data.errors) ? data.errors.filter(value => text(value)).slice(0, 8) : []
  };
}

export const driftStatus = Object.freeze(["matched", "missing", "unexpected"]);

/** A loaded-chunk comparison, or null. */
export function readDriftTile(data, dimension, scope, summary) {
  if (!sameTile(data, dimension, scope) || !Array.isArray(data.chunks) || !Array.isArray(data.structures)) return null;
  const chunks = [];
  for (const entry of data.chunks) {
    if (!Array.isArray(entry) || entry.length !== 6 || !entry.every(integer)) return null;
    chunks.push({ chunkX: entry[0], chunkZ: entry[1], samples: entry[2], differing: entry[3],
      stored: entry[4] >= 0 && entry[4] < summary.biomes.length ? entry[4] : null,
      predicted: entry[5] >= 0 && entry[5] < summary.biomes.length ? entry[5] : null });
  }
  const structures = [];
  for (const entry of data.structures) {
    if (!startShape(entry) || entry[0] < 0 || entry[0] >= driftStatus.length) return null;
    structures.push({ status: driftStatus[entry[0]],
      structure: entry[1] >= 0 && entry[1] < summary.structures.length ? entry[1] : null,
      chunkX: entry[2], chunkZ: entry[3], x: entry[4], y: entry[5], z: entry[6] });
  }
  return {
    x: scope.x, z: scope.z, readAt: integer(data.readAt) ? data.readAt : null, loaded: integer(data.loaded) ? data.loaded : 0,
    structuresCompared: !!data.structuresCompared, chunks, structures,
    errors: Array.isArray(data.errors) ? data.errors.filter(value => text(value)).slice(0, 8) : []
  };
}
