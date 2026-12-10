// Run with: node --test src/test/js/
import assert from "node:assert/strict";
import { createHash } from "node:crypto";
import test from "node:test";
import {
  ARCHIVE_GRID, NO_MATERIALS, TILE_NEIGHBORS, archiveCells, archiveJob, archiveSamples, archiveVertices, meshData,
  meshTransfers, runMeshJob, surfaceJob, surfaceRegionVertices, surfaceSample, terrainJob, terrainVertices, waterOpacity
} from "../../main/resources/observatory-map/relief-mesh.js";
import { archiveGrid } from "../../main/resources/observatory-map/relief.js";
import { TexturePalette } from "../../main/resources/observatory-map/terrain-detail.js";
import { modelsFor, reliefTerrain } from "./fixtures/relief-terrain.mjs";

const terrain = reliefTerrain();

/** Page meshing and the equivalent worker job for every chunk, surface batch and archive region of the fixture. */
function meshCases() {
  const cases = [];
  const { tiles, models, layers } = terrain;
  for (const tile of tiles.values()) {
    const neighbors = TILE_NEIGHBORS.map(([dx, dz]) => tiles.get(tile.x + dx + "/" + (tile.z + dz)));
    const tileModels = modelsFor(models, tile.relief?.palette);
    const neighborModels = neighbors.map(neighbor => modelsFor(models, neighbor?.relief?.palette));
    for (const mapping of [NO_MATERIALS, layers]) for (const water of [-1, 3]) {
      cases.push({ kind: "terrain", label: "chunk " + tile.x + "/" + tile.z,
        page: () => meshData(terrainVertices(tile, neighbors, mapping, tileModels, neighborModels, water)),
        job: () => terrainJob(tile, neighbors, mapping, tileModels, neighborModels, water) });
    }
  }
  const regions = new Map();
  for (const tile of tiles.values()) {
    const id = Math.floor(tile.x / 4) * 4 + "/" + Math.floor(tile.z / 4) * 4;
    if (!regions.has(id)) regions.set(id, []);
    regions.get(id).push(tile);
  }
  for (const [id, members] of regions) {
    const [x, z] = id.split("/").map(Number);
    members.sort((a, b) => a.z - b.z || a.x - b.x);
    const edges = members.flatMap(tile => TILE_NEIGHBORS.map(([dx, dz]) => tiles.get(tile.x + dx + "/" + (tile.z + dz))));
    const offsets = members.flatMap(tile => [(tile.x - x) * 16, (tile.z - z) * 16]);
    const mappings = members.map((_, index) => index % 2 ? NO_MATERIALS : new Int16Array(24).map((_, i) => i % 3 ? i : -1));
    for (const step of [1, 2, 4]) {
      const sample = tile => !tile || step === 1 ? tile : surfaceSample(tile, step);
      const samples = members.map(sample), sampledEdges = edges.map(sample);
      cases.push({ kind: "surface", label: "surface " + id + " every " + step,
        page: () => {
          const { vertices, ranges } = surfaceRegionVertices(samples, sampledEdges, mappings, step, offsets);
          return meshData(vertices, ranges);
        },
        job: () => surfaceJob(samples, sampledEdges, mappings, step, offsets) });
    }
  }
  const index = archiveIndex(terrain.archive);
  const live = new Set(["0/0", "1/0", "0/1", "-1/-1", "7/7", "-8/3"]);
  for (const grid of [4, 2, 1]) for (const region of index.regions.values()) {
    const x = region.x * 128, z = region.z * 128;
    cases.push({ kind: "archive", label: "archive " + region.id + " grid " + grid,
      page: () => meshData(archiveVertices([region], index, live, grid, x, z, 1)),
      job: () => archiveJob(archiveCells([region], index, live, grid, 1), grid, x, z, 1) });
  }
  return cases;
}

/** Archive tiles grouped into 8 x 8 chunk regions, as ReliefRenderer indexes them. */
function archiveIndex(archive) {
  const tiles = new Map(), regions = new Map();
  for (const [id, tile] of archive) {
    const entry = { tile, id, samples: new Map([[ARCHIVE_GRID, tile]]) };
    tiles.set(id, entry);
    const x = Math.floor(tile.x / 8), z = Math.floor(tile.z / 8);
    const regionId = x + "/" + z;
    if (!regions.has(regionId)) regions.set(regionId, { id: regionId, x, z, tiles: [] });
    regions.get(regionId).tiles.push(entry);
  }
  return { tiles, regions };
}

/** Posting a job and its result: the job is cloned, the result's buffers are transferred. */
function throughWorker(job) {
  const result = runMeshJob(structuredClone(job));
  return structuredClone(result, { transfer: meshTransfers(result) });
}

function sameFloats(a, b) {
  return a.length === b.length && Buffer.from(a.buffer, a.byteOffset, a.byteLength)
    .equals(Buffer.from(b.buffer, b.byteOffset, b.byteLength));
}

function assertSameMesh(actual, expected, label) {
  assert.ok(sameFloats(actual.vertices, expected.vertices), label + ": vertices differ");
  assert.equal(!!actual.water, !!expected.water, label + ": water presence differs");
  if (expected.water) assert.ok(sameFloats(actual.water, expected.water), label + ": water differs");
  assert.equal(actual.instances.length, expected.instances.length, label + ": instanced batches differ");
  actual.instances.forEach((batch, index) => {
    const other = expected.instances[index];
    assert.ok(sameFloats(batch.vertices, other.vertices) && sameFloats(batch.offsets, other.offsets)
      && batch.cullBackFaces === other.cullBackFaces, label + ": instanced batch " + index + " differs");
  });
  assert.deepEqual(actual.ranges, expected.ranges, label + ": chunk ranges differ");
}

function digest(meshes) {
  const hash = createHash("sha256");
  const add = array => hash.update(Buffer.from(array.buffer, array.byteOffset, array.byteLength));
  for (const mesh of meshes) {
    add(mesh.vertices);
    hash.update(mesh.water ? "water" : "dry");
    if (mesh.water) add(mesh.water);
    for (const batch of mesh.instances) {
      add(batch.vertices);
      add(batch.offsets);
      hash.update(batch.cullBackFaces ? "cull" : "both");
    }
    hash.update(JSON.stringify(mesh.ranges ?? null));
  }
  return hash.digest("hex");
}

test("a mesh built by a worker job is identical, float for float, to one built on the page", () => {
  const cases = meshCases();
  const kinds = { terrain: 0, surface: 0, archive: 0 };
  let water = 0, instanced = 0;
  for (const { kind, label, page, job } of cases) {
    const expected = page();
    assertSameMesh(throughWorker(job()), expected, label);
    kinds[kind]++;
    if (expected.water) water++;
    if (expected.instances.length) instanced++;
  }
  // The fixture exercises every builder path that crosses the worker boundary.
  assert.deepEqual(kinds, { terrain: 96, surface: 12, archive: 12 });
  assert.ok(water > 0 && instanced > 0, "water and instanced models should cross the worker boundary");
});

test("the shared builders reproduce the meshes of the page-only builders they replaced", () => {
  // Digests of the same fixture meshed by relief.js in 0.1.0-alpha.38, before the builders moved to relief-mesh.js.
  // Terrain changed once since: in alpha.44 water surfaces became more opaque with depth (waterOpacity);
  // with every water alpha set back to 0.62 the terrain meshes still give the alpha.38 digest.
  const meshes = { terrain: [], surface: [], archive: [] };
  for (const { kind, page } of meshCases()) meshes[kind].push(page());
  assert.deepEqual(Object.fromEntries(Object.entries(meshes).map(([kind, list]) => [kind, digest(list)])), {
    terrain: "1afb855ce8e106b744bd02cd48c9eb8f766028658e8ed34a8a0712d90443f546",
    surface: "f4e9c08712b99a84d2bbe264ba7f5f8f8e54199d011f0e7a8b3c70a8c19ac982",
    archive: "f07bea2a2f11126df30a64a6686c255ccd5750cd4d68bd9930d35c4db980002b"
  });
});

test("a job carries typed arrays and plain values only, and just the bordering strip of each neighbour", () => {
  const { tiles, models, layers } = terrain;
  const tile = tiles.get("0/0");
  const neighbors = TILE_NEIGHBORS.map(([dx, dz]) => tiles.get(dx + "/" + dz));
  const neighborModels = neighbors.map(neighbor => modelsFor(models, neighbor?.relief?.palette));
  const job = terrainJob(tile, neighbors, layers, modelsFor(models, tile.relief.palette), neighborModels, -1);
  const visit = (value, path) => {
    if (value === null || typeof value !== "object") {
      assert.ok(typeof value !== "string" || value.length <= 64, path + " should not carry encoded sources");
      assert.notEqual(typeof value, "function", path);
      return;
    }
    if (ArrayBuffer.isView(value)) return;
    for (const [key, item] of Object.entries(value)) {
      assert.ok(!Object.getOwnPropertyDescriptor(value, key).get, path + "." + key + " should not be a getter");
      visit(item, path + "." + key);
    }
  };
  visit(job, "job");
  const depth = columns => columns.reduce((total, column) => total + (column?.length ?? 0), 0);
  assert.equal(job.tile.relief.cells.length, depth(tile.relief.columns));
  // The east neighbour sends only its west column: 16 tops and heights and those columns' cells.
  const east = neighbors[1];
  assert.deepEqual([...job.neighbors[1].heights], Array.from({ length: 16 }, (_, z) => east.heights[z * 16]));
  assert.deepEqual([...job.neighbors[1].relief.tops], Array.from({ length: 16 }, (_, z) => east.relief.tops[z * 16]));
  assert.equal(job.neighbors[1].relief.cells.length, depth(Array.from({ length: 16 }, (_, z) => east.relief.columns[z * 16])));
  assert.equal(job.neighbors[0], null, "a missing neighbour stays missing");
  // A strip is packed once and shared by every job the chunk borders on that side.
  const again = terrainJob(tiles.get("2/0"), [east, null, null, null], layers, [], [[], [], [], []], -1);
  assert.equal(terrainJob(tile, neighbors, layers, [], [[], [], [], []], -1).neighbors[1], job.neighbors[1]);
  assert.notEqual(again.neighbors[0], job.neighbors[1], "the other side of the same chunk is a different strip");
  assert.equal(job.neighborModels.filter(Boolean).every(flags => flags instanceof Uint8Array), true);
});

test("mesh results transfer their buffers to the page instead of copying them", () => {
  const { tiles, models, layers } = terrain;
  const tile = tiles.get("0/0");
  const neighbors = TILE_NEIGHBORS.map(([dx, dz]) => tiles.get(dx + "/" + dz));
  const result = runMeshJob(terrainJob(tile, neighbors, layers, modelsFor(models, tile.relief.palette),
    neighbors.map(neighbor => modelsFor(models, neighbor?.relief?.palette)), 3));
  const transfers = meshTransfers(result);
  assert.equal(new Set(transfers).size, transfers.length, "a buffer listed twice cannot be transferred");
  assert.ok(result.water && result.instances.length, "the chunk should have water and instanced models");
  const received = structuredClone(result, { transfer: transfers });
  assert.equal(result.vertices.byteLength, 0, "the worker's copy is detached");
  assert.ok(received.vertices.length > 0 && received.vertices.length % 11 === 0);
  for (const array of [received.vertices, received.water, ...received.instances.map(batch => batch.vertices)]) {
    assert.equal(array.buffer.byteLength, array.byteLength, "no unused writer capacity is handed to the page");
  }
});

test("relief water shows the floor through shallows and reads as water where it is deep", () => {
  assert.ok(Math.abs(waterOpacity(1) - .62) < 1e-9, "a block of water keeps the shallow opacity");
  for (let depth = 1; depth < 20; depth++) assert.ok(waterOpacity(depth + 1) > waterOpacity(depth));
  assert.ok(waterOpacity(12) > .95 && waterOpacity(64) <= 1);
});

test("the 3D overview draws a wide view as finely as its cell budget and the screen allow", () => {
  // 12,288 overview chunks at about 8 pixels per chunk: four samples per side would be 2 pixels each.
  assert.equal(archiveGrid(12288, .52, 1, null, 16384), 1);
  assert.equal(archiveGrid(12288, .52, 1, null, 65536), 2);
  assert.equal(archiveGrid(2048, .52, 1, null, 65536), 4);
  assert.equal(archiveGrid(100, .1, 1, null, 65536), 1, "a cell is never narrower than a pixel");
  // Near a step the previous grid is kept, so a view at the edge does not rebuild back and forth.
  assert.equal(archiveGrid(17000, .52, 1, 2, 65536), 1);
  assert.equal(archiveGrid(16000, .52, 1, 1, 65536), 1);
  assert.equal(archiveGrid(15000, .52, 1, 1, 65536), 2);
});

test("overview samples take texture-matched top and side colours from a palette and keep map colours without one", () => {
  const colors = new Uint8Array(48);
  for (let index = 0; index < 16; index++) colors.set([100, 100, 200], index * 3);
  const tile = { heights: new Int16Array(16).fill(64), colors };
  const entry = { tile, samples: new Map() };
  assert.equal(archiveSamples(entry, ARCHIVE_GRID).colors, colors);
  assert.equal(archiveSamples(entry, ARCHIVE_GRID).sides ?? null, null);
  const palette = new TexturePalette(3, new Map(), new Map(), { top: [.5, 1, 1], side: [.25, .5, .5] });
  const textured = archiveSamples(entry, 2, palette);
  assert.deepEqual([...textured.colors.slice(0, 3)], [50, 100, 200]);
  assert.deepEqual([...textured.sides.slice(0, 3)], [25, 50, 100]);
  assert.equal(textured.heights[0], 64);
  // A newer palette replaces the cached samples rather than mixing two palettes.
  const newer = new TexturePalette(4, new Map(), new Map(), { top: [1, 1, 1], side: [1, 1, 1] });
  assert.deepEqual([...archiveSamples(entry, 2, newer).colors.slice(0, 3)], [100, 100, 200]);
});
