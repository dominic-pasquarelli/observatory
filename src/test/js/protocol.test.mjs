// Run with: node --test src/test/js/
import assert from "node:assert/strict";
import test from "node:test";
import {
  binary, indexedPages, missingHeight, readAtlasIndex, readAtlasPage, readBlockModel, readDiagnostics, readMaterialTable,
  readRelief, readTelemetry, readTiles, readTrajectory, telemetryVelocity, validDetailPage
} from "../../main/resources/observatory-map/protocol.js";

const base64 = bytes => Buffer.from(bytes).toString("base64");
const int16 = values => {
  const bytes = Buffer.alloc(values.length * 2);
  values.forEach((value, index) => bytes.writeInt16LE(value, index * 2));
  return bytes;
};
const shipId = "4b1e8f0a-1c2d-4e5f-8a9b-0c1d2e3f4a5b";

function tile(x, z, height = 64) {
  return { x, z, rgb: base64(Buffer.alloc(768, 90)), height: base64(int16(new Array(256).fill(height))) };
}

function profile(columns) {
  const parts = [];
  for (const { top, runs } of columns) {
    const header = Buffer.alloc(3);
    header.writeInt16LE(top, 0);
    header.writeUInt8(runs.length, 2);
    parts.push(header);
    for (const [length, material] of runs) {
      const run = Buffer.alloc(3);
      run.writeUInt8(length, 0);
      run.writeUInt16LE(material, 1);
      parts.push(run);
    }
  }
  return base64(Buffer.concat(parts));
}

test("binary enforces the decoded length bounds", () => {
  assert.equal(binary(base64([1, 2, 3]), 3).length, 3);
  assert.equal(binary(base64([1, 2]), 3), null);
  assert.equal(binary(base64([1, 2, 3, 4]), 3), null);
  assert.equal(binary(42, 3), null);
  assert.equal(binary("@@@@", 3), null);
});

test("readRelief decodes runs and rejects profiles deeper than 32 blocks", () => {
  const empty = { top: missingHeight, runs: [] };
  const columns = new Array(256).fill(empty);
  columns[0] = { top: 70, runs: [[2, 1], [3, 0], [1, 1]] };
  const decoded = readRelief({ palette: ["", "minecraft:stone"], rgb: base64([0, 0, 0, 1, 2, 3]), columns: profile(columns) });
  assert.deepEqual([...decoded.columns[0]], [1, 1, 0, 0, 0, 1]);
  assert.equal(decoded.highest, 71);
  assert.equal(decoded.lowest, 65);
  assert.equal(decoded.columns[1], null);

  columns[0] = { top: 70, runs: [[20, 1], [13, 1]] };
  assert.equal(readRelief({ palette: ["", "minecraft:stone"], rgb: base64([0, 0, 0, 1, 2, 3]), columns: profile(columns) }), null);
  columns[0] = { top: 70, runs: [[1, 2]] };
  assert.equal(readRelief({ palette: ["", "minecraft:stone"], rgb: base64([0, 0, 0, 1, 2, 3]), columns: profile(columns) }), null,
    "a material index outside the palette is rejected");
  assert.equal(readRelief({ palette: ["minecraft:stone"], rgb: base64([1, 2, 3]), columns: profile(columns) }), null,
    "index zero must be air");
});

test("readTiles keeps only tiles inside the requested page and reuses unchanged decodes", () => {
  const page = { x: -8, z: 0, size: 8 };
  const source = [tile(-8, 0), tile(-1, 7), tile(0, 0), tile(-9, 3), { x: 1.5, z: 0, rgb: "" }];
  const first = readTiles(source, 128, null, page);
  assert.deepEqual([...first.keys()], ["-8/0", "-1/7"]);
  assert.equal(readTiles(source, 128, first, page), first, "an identical response keeps the same map");

  const legacy = readTiles([tile(16, 0), tile(17, 0)], 128, null, { x: 0, z: 0 });
  assert.deepEqual([...legacy.keys()], ["16/0"], "the centred query keeps a 16-chunk radius");
  assert.equal(readTiles([tile(1875001, 0)], 128, null).size, 0, "coordinates beyond the world border are dropped");
});

test("readDiagnostics answers only its own scope and bounds each mob", () => {
  const scope = { dimension: "minecraft:overworld", x: 32, z: -64, key: "k" };
  const mob = {
    id: shipId, name: "Villager", type: "minecraft:villager", position: { x: 1, y: 64, z: 2 },
    path: [{ x: 2, y: 64, z: 2 }], pathIndex: 9
  };
  const response = { schemaVersion: 1, sampledAt: 5, dimension: scope.dimension, x: 32, z: -64, radius: 64,
    mobs: [mob, { ...mob, id: "not-a-uuid" }, { ...mob, path: [{ x: Infinity, y: 0, z: 0 }] }], structures: [] };
  const sample = readDiagnostics(response, scope);
  assert.equal(sample.mobs.size, 1);
  assert.equal(sample.mobs.get("mob/" + shipId).pathIndex, 1, "the next waypoint index is clamped to the path");
  assert.throws(() => readDiagnostics({ ...response, x: 0 }, scope));
  assert.throws(() => readDiagnostics({ ...response, radius: 4096 }, scope));
});

test("readTelemetry and readTrajectory reject malformed craft data", () => {
  const frame = readTelemetry({ schemaVersion: 1, sampledAt: 10, availability: "available", airships: [
    { id: shipId, dimension: "minecraft:overworld", position: { x: 1, y: 2, z: 3 }, orientation: { x: 0, y: 0, z: 0, w: 0 } },
    { id: "../../etc", dimension: "minecraft:overworld", position: { x: 1, y: 2, z: 3 } }
  ] });
  assert.deepEqual([...frame.ships.keys()], ["sable:" + shipId]);
  assert.equal(frame.ships.get("sable:" + shipId).orientation, null, "a zero quaternion is not an orientation");
  assert.equal(readTelemetry({ schemaVersion: 1, sampledAt: 10, availability: "missing", airships: [] }), null);

  const position = { x: 0, y: 0, z: 0 };
  const trail = readTrajectory({ schemaVersion: 1, id: shipId, dimension: "d", samples: [
    { sampledAt: 1, position }, { sampledAt: 2, position }, { sampledAt: 2, position }, { sampledAt: 3, position }
  ] }, shipId, "d");
  assert.deepEqual(trail.samples.map(sample => sample.breakBefore), [true, false, true]);
  assert.equal(trail.sampledAt, 3);
  assert.equal(readTrajectory({ schemaVersion: 1, id: shipId, dimension: "other", samples: [] }, shipId, "d"), null);
});

test("readAtlasIndex validates bounds and preview alignment", () => {
  const index = { schemaVersion: 1, dimension: "d", regionSize: 32, previewSize: 32, minX: -3, minZ: -3, maxX: 3, maxZ: 3,
    count: 49, regions: [{ x: -32, z: -32, rgb: base64(Buffer.alloc(48, 1)), height: base64(int16(new Array(16).fill(70))) }] };
  assert.equal(readAtlasIndex(index, "d", null, "e").previews.size, 1);
  assert.equal(readAtlasIndex({ ...index, previewSize: 48 }, "d", null, "e"), null);
  assert.equal(readAtlasIndex({ ...index, count: 50 }, "d", null, "e"), null, "more chunks than the bounds hold");
  assert.equal(readAtlasIndex(index, "other", null, "e"), null);
  assert.equal(readAtlasIndex({ ...index, count: 0 }, "d", null, "e").count, 0);
});

test("readMaterialTable drops faces that point past the texture list", () => {
  const texture = base64(Buffer.alloc(16 * 16 * 4, 255));
  const { table } = readMaterialTable(JSON.stringify({ schemaVersion: 1, textures: [texture], materials: {
    "minecraft:stone": [0, 0, 0, 0, 0, 0], "minecraft:dirt": [0, 0, 0, 0, 0, 1], "minecraft:air": [-1, -1, -1, -1, -1, -1]
  } }), null);
  assert.deepEqual([...table.materials.keys()], ["minecraft:stone"]);
  assert.equal(readMaterialTable(JSON.stringify({ schemaVersion: 1, textures: ["short"], materials: {} }), null), null);
});

test("readMaterialTable keeps one stable layer per image across banks with their own numbering", () => {
  const image = value => base64(Buffer.alloc(16 * 16 * 4, value));
  const bank = (entries, models) => JSON.stringify({ schemaVersion: 1, textures: entries.map(([, value]) => image(value)),
    materials: Object.fromEntries(entries.map(([key], layer) => [key, new Array(6).fill(layer)])), models });
  const first = readMaterialTable(bank([["minecraft:stone", 1], ["minecraft:dirt", 2]]), null);
  assert.equal(first.eviction, false);
  // The next region's bank numbers its own images from zero, including one already known.
  const triangle = new Float32Array(17);
  triangle[15] = 0;
  triangle[16] = 1;
  const model = Buffer.from(triangle.buffer).toString("base64");
  const second = readMaterialTable(bank([["minecraft:sand", 3], ["minecraft:dirt", 2]], { "minecraft:grass": model }),
    first.table);
  const { table } = second;
  assert.equal(table.materials.get("minecraft:stone"), first.table.materials.get("minecraft:stone"),
    "an unchanged entry keeps its identity");
  assert.equal(table.textures[0], first.table.textures[0], "decoded images are reused");
  assert.deepEqual(table.materials.get("minecraft:dirt"), new Array(6).fill(1));
  assert.deepEqual(table.materials.get("minecraft:sand"), new Array(6).fill(2), "a new image takes the next layer");
  assert.equal(table.models.get("minecraft:grass")[15], 2, "model layers are remapped to the cumulative table");
  assert.equal(readMaterialTable(bank([["minecraft:dirt", 2]]), table).table, table, "a known bank leaves the table as it is");

  const reset = readMaterialTable(bank([["minecraft:clay", 4]]), table, 3);
  assert.equal(reset.eviction, true, "exceeding the layer limit starts again and reports it");
  assert.deepEqual([...reset.table.materials.keys()], ["minecraft:clay"]);
  assert.ok(readBlockModel(model, 1, 1), "the model fixture is a valid triangle");
});

test("readAtlasPage keeps an unchanged page's identity with its new validator", () => {
  const scope = { dimension: "d", x: 0, z: 0, query: "?q" };
  const item = { x: 1, z: 2, rgb: base64(Buffer.alloc(48, 1)), height: base64(int16(new Array(16).fill(70))) };
  const data = { schemaVersion: 1, dimensions: [{ id: "d", tiles: [item, { ...item, x: 40 }] }] };
  const first = readAtlasPage(data, scope, null, "a");
  assert.deepEqual([...first.tiles.keys()], ["1/2"], "tiles outside the page are dropped");
  const second = readAtlasPage(data, scope, first, "b");
  assert.equal(second, first);
  assert.equal(second.etag, "b");
});

test("readTelemetry reports velocity, or derives it from the previous frame", () => {
  const ship = (position, extra = {}) => ({ id: shipId, dimension: "d", position, ...extra });
  const frame = (sampledAt, airships) => ({ schemaVersion: 1, sampledAt, availability: "available", airships });
  const first = readTelemetry(frame(1000, [ship({ x: 0, y: 64, z: 0 })]));
  assert.equal(first.ships.get("sable:" + shipId).velocity, null, "no velocity without a report or a previous frame");
  const second = readTelemetry(frame(1250, [ship({ x: 2, y: 64, z: -1 })]), first);
  assert.deepEqual(second.ships.get("sable:" + shipId).velocity, { x: 8, y: 0, z: -4 });
  const reported = readTelemetry(frame(1500, [ship({ x: 2, y: 64, z: -1 }, { linearVelocity: { x: 1, y: 2, z: 3 } })]), second);
  assert.deepEqual(reported.ships.get("sable:" + shipId).velocity, { x: 1, y: 2, z: 3 });
  assert.equal(telemetryVelocity({ x: 4096, y: 0, z: 0 }, { x: 0, y: 0, z: 0 }, null, .25), null,
    "an implausible report is ignored");
  assert.equal(telemetryVelocity(null, { x: 64, y: 0, z: 0 }, { x: 0, y: 0, z: 0 }, .25), null, "a jump is not a velocity");
  assert.equal(telemetryVelocity(null, { x: 1, y: 0, z: 0 }, { x: 0, y: 0, z: 0 }, 5), null, "a long gap is not a velocity");
});

test("indexedPages groups saved chunks into aligned pages, including negative coordinates", () => {
  const pages = indexedPages("d", [[-1, -1], [-8, 0], [7, 7], [8, 0], [1.5, 0], "x", [3, 5]]);
  assert.deepEqual(pages.map(page => [page.x, page.z, page.chunks.length]), [[-8, -8, 1], [-8, 0, 1], [0, 0, 2], [8, 0, 1]]);
  assert.deepEqual([pages[2].minX, pages[2].minZ, pages[2].maxX, pages[2].maxZ], [3, 5, 7, 7],
    "a page records the chunk bounds it holds");
  assert.ok(validDetailPage({ schemaVersion: 1, dimension: "d", x: -8, z: 0, tiles: new Array(64) }, pages[1]));
  assert.ok(!validDetailPage({ schemaVersion: 1, dimension: "d", x: -8, z: 0, tiles: new Array(65) }, pages[1]));
});
