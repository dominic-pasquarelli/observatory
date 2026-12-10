// Run with: node --test src/test/js/
// The seed explorer's tile geometry must agree with the server (dev.observatory.seedmap.SeedTiles),
// and its decoders must refuse answers that do not belong to the tile or catalog they were asked for.
import assert from "node:assert/strict";
import test from "node:test";
import {
  biomeAt, biomeLevel, biomeSamples, biomeSpacing, biomeTileBlocks, isSlimeChunk, maximumBiomeLevel, readBiomeTile,
  readDriftTile, readSeedSummary, readSlimeTile, readStructureTile, slimeVisible, structureLevel, structureTileBlocks,
  unknownBiome, visibleTiles
} from "../../main/resources/observatory-map/seed-tiles.js";
import { biomeColor, structureStyle, words } from "../../main/resources/observatory-map/seed-palette.js";

const dimension = "minecraft:overworld";
const base64 = bytes => Buffer.from(bytes).toString("base64");

function summary() {
  return readSeedSummary({
    schemaVersion: 1, dimension, seed: "-12", minY: -64, maxY: 319, seaLevel: 63, structuresEnabled: true,
    biomes: [{ id: "minecraft:plains", name: "Plains" }, { id: "examplemod:glade", name: "Glade", categories: ["forest"] }],
    structures: [{ id: "minecraft:village_plains", step: "surface_structures" }, { id: "examplemod:tower" }],
    sets: [{ id: "minecraft:villages", kind: "random_spread", spacing: 34, separation: 8, structures: [[0, 1]] }],
    slime: { available: true, limits: [] }
  }, dimension);
}

test("biome levels coarsen as the map zooms out and stay within the server's range", () => {
  let previous = -1;
  for (const scale of [64, 8, 1, .25, 1 / 16, 1 / 256, 1 / 4096, 1e-9]) {
    const level = biomeLevel(scale);
    assert.ok(level >= previous && level >= 0 && level <= maximumBiomeLevel, `scale ${scale} → ${level}`);
    previous = level;
  }
  assert.equal(biomeLevel(0), maximumBiomeLevel);
  assert.equal(biomeLevel(Number.NaN), maximumBiomeLevel);
  assert.equal(biomeTileBlocks(0), 256);
  assert.equal(biomeTileBlocks(3), 2048);
});

test("a biome sample is looked up where the server took it, including west and north of the origin", () => {
  for (const level of [0, 2, 7]) {
    for (const tileX of [-3, -1, 0, 2]) {
      const indices = new Uint16Array(biomeSamples * biomeSamples);
      indices.forEach((_, sample) => { indices[sample] = sample; });
      const tile = { level, x: tileX, z: -1, indices };
      const spacing = biomeSpacing(level);
      for (const column of [0, 31, 63]) {
        // The server samples the centre of each cell: tile * side + index * spacing + spacing / 2.
        const x = tileX * biomeTileBlocks(level) + column * spacing + spacing / 2;
        const z = -biomeTileBlocks(level) + 5 * spacing + spacing / 2;
        assert.equal(biomeAt(tile, x, z), 5 * biomeSamples + column);
        // Anywhere in the cell answers the same sample.
        assert.equal(biomeAt(tile, x - spacing / 2, z + spacing / 2 - .01), 5 * biomeSamples + column);
      }
      assert.equal(biomeAt(tile, tileX * biomeTileBlocks(level) - .5, 0), null);
    }
  }
});

test("visible tiles cover every corner of the view, nearest first, and stop at the world limit", () => {
  const view = { width: 1000, height: 600 };
  for (const camera of [{ x: 0, z: 0, scale: 1 }, { x: -12345.5, z: 678, scale: .03 }, { x: 99, z: -99, scale: 7 }]) {
    const side = biomeTileBlocks(biomeLevel(camera.scale));
    const tiles = visibleTiles(camera, view, side);
    for (const [dx, dy] of [[0, 0], [1, 0], [0, 1], [1, 1], [.5, .5]]) {
      const x = camera.x + (dx * view.width - view.width / 2) / camera.scale;
      const z = camera.z + (dy * view.height - view.height / 2) / camera.scale;
      assert.ok(tiles.some(tile => Math.floor(x / side) === tile.x && Math.floor(z / side) === tile.z), `corner ${dx},${dy}`);
    }
    for (let index = 1; index < tiles.length; index++) assert.ok(tiles[index - 1].distance <= tiles[index].distance);
  }
  const edge = visibleTiles({ x: 30_000_000, z: 0, scale: 1 / 4096 }, view, biomeTileBlocks(maximumBiomeLevel));
  assert.ok(edge.every(tile => tile.x * biomeTileBlocks(maximumBiomeLevel) < 30_000_000));
});

test("structure tiles stay at least half the view wide, so a view needs only a few", () => {
  const view = { width: 1600, height: 900 };
  for (const scale of [16, 2, .5, 1 / 8, 1 / 64]) {
    const level = structureLevel(scale, view);
    const tiles = visibleTiles({ x: 0, z: 0, scale }, view, structureTileBlocks(level));
    assert.ok(tiles.length <= 9 || level === 10, `scale ${scale}: ${tiles.length} tiles at level ${level}`);
  }
  assert.ok(slimeVisible(1) && !slimeVisible(1 / 16));
});

test("a biome tile is refused unless it answers the tile asked for, and unknown indices stay unknown", () => {
  const bytes = Buffer.alloc(biomeSamples * biomeSamples * 2);
  bytes.writeUInt16LE(1, 0);
  bytes.writeUInt16LE(9, 2);
  const data = { schemaVersion: 1, dimension, level: 2, x: -1, z: 3, size: 64, surface: true, biomes: base64(bytes) };
  const tile = readBiomeTile(data, dimension, { level: 2, x: -1, z: 3 }, 2);
  assert.equal(tile.indices[0], 1);
  assert.equal(tile.indices[1], unknownBiome);
  assert.equal(readBiomeTile(data, dimension, { level: 3, x: -1, z: 3 }, 2), null);
  assert.equal(readBiomeTile(data, dimension, { level: 2, x: 0, z: 3 }, 2), null);
  assert.equal(readBiomeTile(data, "minecraft:the_nether", { level: 2, x: -1, z: 3 }, 2), null);
  assert.equal(readBiomeTile({ ...data, biomes: base64(bytes.subarray(2)) }, dimension, { level: 2, x: -1, z: 3 }, 2), null);
  assert.equal(readBiomeTile({ ...data, schemaVersion: 2 }, dimension, { level: 2, x: -1, z: 3 }, 2), null);
});

test("structure and comparison tiles refuse catalog indices the summary does not have", () => {
  const seed = summary();
  const scope = { level: 0, x: 0, z: 0 };
  const frame = { schemaVersion: 1, dimension, ...scope, complete: true, omitted: [], pending: [], errors: [],
    starts: [[0, 0, 2, 2, 40, 70, 40]] };
  assert.equal(readStructureTile(frame, dimension, scope, seed).starts[0].structure, 0);
  assert.equal(readStructureTile({ ...frame, starts: [[1, 0, 2, 2, 40, 70, 40]] }, dimension, scope, seed), null);
  assert.equal(readStructureTile({ ...frame, starts: [[0, 2, 2, 2, 40, 70, 40]] }, dimension, scope, seed), null);
  assert.equal(readStructureTile({ ...frame, starts: [[0, 0, 2, 2, 40.5, 70, 40]] }, dimension, scope, seed), null);
  assert.deepEqual(readStructureTile({ ...frame, omitted: [0, 5, "x"] }, dimension, scope, seed).omitted, [0]);

  const drift = { schemaVersion: 1, dimension, x: 0, z: 0, readAt: 1, loaded: 1, structuresCompared: true, errors: [],
    chunks: [[1, 2, 16, 3, 1, 7]], structures: [[2, 0, 1, 2, 20, 64, 36]] };
  const read = readDriftTile(drift, dimension, { x: 0, z: 0 }, seed);
  assert.equal(read.chunks[0].stored, 1);
  assert.equal(read.chunks[0].predicted, null);
  assert.equal(read.structures[0].status, "unexpected");
  assert.equal(readDriftTile({ ...drift, structures: [[3, 0, 1, 2, 20, 64, 36]] }, dimension, { x: 0, z: 0 }, seed), null);
});

test("a summary keeps the seed only as a decimal number and refuses another dimension's answer", () => {
  const seed = summary();
  assert.equal(seed.seed, "-12");
  assert.equal(seed.sets[0].kind, "random_spread");
  const base = { schemaVersion: 1, dimension, minY: 0, maxY: 255, seaLevel: 32, biomes: [], structures: [], sets: [] };
  assert.equal(readSeedSummary({ ...base, seed: "12; drop" }, dimension).seed, null);
  assert.equal(readSeedSummary(base, dimension).seed, null);
  assert.equal(readSeedSummary(base, "minecraft:the_end"), null);
  assert.equal(readSeedSummary({ ...base, sets: [{ id: "a:b", structures: [[0, 1]] }] }, dimension), null);
});

test("slime bits are read row by row, least significant bit first", () => {
  const bits = Buffer.alloc(512);
  bits[0] = 0b10;
  bits[8] = 0b1;
  const tile = readSlimeTile({ schemaVersion: 1, dimension, x: -2, z: 5, size: 64, available: true, chunks: base64(bits) },
    dimension, { x: -2, z: 5 });
  assert.ok(isSlimeChunk(tile, 1, 0));
  assert.ok(isSlimeChunk(tile, 0, 1));
  assert.ok(!isSlimeChunk(tile, 0, 0));
  assert.equal(readSlimeTile({ schemaVersion: 1, dimension, x: -2, z: 5, size: 64, chunks: base64(bits.subarray(1)) },
    dimension, { x: -2, z: 5 }), null);
});

test("modded biomes and structures get stable, distinguishable styles", () => {
  const glade = { id: "examplemod:glade", categories: ["forest"], temperature: .7 };
  const grove = { id: "examplemod:grove", categories: ["forest"], temperature: .7 };
  assert.equal(biomeColor(glade), biomeColor({ ...glade }));
  assert.notEqual(biomeColor(glade), biomeColor(grove));
  assert.equal(biomeColor({ id: "minecraft:plains" }), 0x8db360);
  assert.equal(structureStyle({ id: "minecraft:stronghold", step: "strongholds" }).shape, "star");
  assert.equal(structureStyle({ id: "minecraft:village_taiga" }).glyph, "V");
  const tower = structureStyle({ id: "examplemod:wizard_tower", step: "underground_structures" });
  assert.equal(tower.glyph, "WT");
  assert.equal(tower.shape, "square");
  assert.equal(words("examplemod:structures/wizard_tower"), "Wizard tower");
});
