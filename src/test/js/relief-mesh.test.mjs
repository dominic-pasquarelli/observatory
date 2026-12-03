// Run with: node --test src/test/js/
import assert from "node:assert/strict";
import { createHash } from "node:crypto";
import test from "node:test";
import {
  ARCHIVE_GRID, NO_MATERIALS, TILE_NEIGHBORS, archiveVertices, meshData, surfaceRegionVertices, surfaceSample,
  terrainVertices
} from "../../main/resources/observatory-map/relief-mesh.js";
import { modelsFor, reliefTerrain } from "./fixtures/relief-terrain.mjs";

const terrain = reliefTerrain();

/** Page meshing for every chunk, surface batch and archive region of the fixture. */
function meshCases() {
  const cases = [];
  const { tiles, models, layers } = terrain;
  for (const tile of tiles.values()) {
    const neighbors = TILE_NEIGHBORS.map(([dx, dz]) => tiles.get(tile.x + dx + "/" + (tile.z + dz)));
    const tileModels = modelsFor(models, tile.relief?.palette);
    const neighborModels = neighbors.map(neighbor => modelsFor(models, neighbor?.relief?.palette));
    for (const mapping of [NO_MATERIALS, layers]) for (const water of [-1, 3]) {
      cases.push({ kind: "terrain", label: "chunk " + tile.x + "/" + tile.z,
        page: () => meshData(terrainVertices(tile, neighbors, mapping, tileModels, neighborModels, water)) });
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
        } });
    }
  }
  const index = archiveIndex(terrain.archive);
  const live = new Set(["0/0", "1/0", "0/1", "-1/-1", "7/7", "-8/3"]);
  for (const grid of [4, 2, 1]) for (const region of index.regions.values()) {
    const x = region.x * 128, z = region.z * 128;
    cases.push({ kind: "archive", label: "archive " + region.id + " grid " + grid,
      page: () => meshData(archiveVertices([region], index, live, grid, x, z, 1)) });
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

test("the shared builders reproduce the meshes of the page-only builders they replaced", () => {
  // Digests of the same fixture meshed by relief.js in 0.1.0-alpha.38, before the builders moved to relief-mesh.js.
  const meshes = { terrain: [], surface: [], archive: [] };
  for (const { kind, page } of meshCases()) meshes[kind].push(page());
  assert.deepEqual(Object.fromEntries(Object.entries(meshes).map(([kind, list]) => [kind, digest(list)])), {
    terrain: "c115a8523954c0a3a6d5c075f6d1835e625e4175adec00dbc7819cc1cfddb1b2",
    surface: "f4e9c08712b99a84d2bbe264ba7f5f8f8e54199d011f0e7a8b3c70a8c19ac982",
    archive: "f07bea2a2f11126df30a64a6686c255ccd5750cd4d68bd9930d35c4db980002b"
  });
});
