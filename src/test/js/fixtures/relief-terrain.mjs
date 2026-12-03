// Deterministic decoded terrain for relief mesh tests: a 5 x 5 chunk area with grass, stone, caves,
// still water, waterlogged and instanced block models, void columns, surface-only chunks and a
// missing chunk, plus 4 x 4 overview samples for archive batches.
import { readArchiveTile, readTile } from "../../../main/resources/observatory-map/protocol.js";

const base64 = bytes => Buffer.from(bytes).toString("base64");
export const palette = ["", "minecraft:grass_block", "minecraft:stone", "minecraft:water[level=0]", "minecraft:torch",
  "minecraft:oak_fence[east=true]", "minecraft:kelp", "minecraft:short_grass", "create:shaft[axis=y]",
  "minecraft:oak_stairs[waterlogged=true]", "minecraft:dirt", "minecraft:vine[north=true]"];

function generator(seed) {
  return () => ((seed = (seed * 1103515245 + 12345) & 0x7fffffff) / 0x7fffffff);
}

function chunk(x, z, kind, random) {
  const rgb = Buffer.alloc(768), height = Buffer.alloc(512), materials = Buffer.alloc(512);
  const columns = [];
  for (let i = 0; i < 256; i++) {
    const top = kind === "void" && i % 7 === 0 ? -32768 : 60 + Math.floor(random() * 12) + (i % 16 > 8 ? 3 : 0);
    rgb.set([Math.floor(random() * 255), Math.floor(random() * 255), 90], i * 3);
    height.writeInt16LE(top, i * 2);
    materials.writeUInt16LE(1 + (i % 3), i * 2);
    const header = Buffer.alloc(3);
    header.writeInt16LE(top, 0);
    const runs = top === -32768 ? [] : [[1 + Math.floor(random() * 2), 1 + Math.floor(random() * (palette.length - 1))]];
    if (runs.length) {
      if (random() < .15) runs.push([2, 0]);
      runs.push([3, 10], [8 + Math.floor(random() * 8), 2]);
      if (random() < .5) runs.push([1, 1 + Math.floor(random() * (palette.length - 1))]);
    }
    header.writeUInt8(runs.length, 2);
    columns.push(header);
    for (const [length, material] of runs) {
      const run = Buffer.alloc(3);
      run.writeUInt8(length, 0);
      run.writeUInt16LE(material, 1);
      columns.push(run);
    }
  }
  const reliefRgb = Buffer.from(Array.from({ length: palette.length * 3 }, () => Math.floor(random() * 255)));
  const item = { x, z, rgb: base64(rgb), height: base64(height), palette: ["", "minecraft:grass_block", "minecraft:stone",
    "minecraft:dirt"], materials: base64(materials) };
  if (kind !== "surface") item.relief = { palette, rgb: base64(reliefRgb), columns: base64(Buffer.concat(columns)) };
  return readTile(item, null);
}

function model(random, triangles, layered) {
  const data = new Float32Array(triangles * 17);
  for (let t = 0; t < triangles; t++) {
    for (let v = 0; v < 15; v++) data[t * 17 + v] = Math.fround(random());
    data[t * 17 + 15] = layered && t % 2 ? 3 : -1;
    data[t * 17 + 16] = Math.fround(.5 + random() * .5);
  }
  return data;
}

/** Decoded chunks by "x/z", block models by state key, and per-face texture layers for `palette`. */
export function reliefTerrain() {
  const random = generator(12345);
  const tiles = new Map();
  const kinds = ["full", "full", "void", "surface", "full"];
  for (let z = 0; z < 5; z++) for (let x = 0; x < 5; x++) {
    if (x === 2 && z === 4) continue;
    tiles.set(x + "/" + z, chunk(x, z, kinds[(x + z * 2) % kinds.length], random));
  }
  const models = new Map([["minecraft:torch", model(random, 12, true)], ["minecraft:oak_fence[east=true]", model(random, 20, false)],
    ["minecraft:kelp", model(random, 8, true)], ["minecraft:short_grass", model(random, 4, true)],
    ["create:shaft[axis=y]", model(random, 30, true)], ["minecraft:oak_stairs[waterlogged=true]", model(random, 16, false)],
    ["minecraft:vine[north=true]", new Float32Array()]]);
  const layers = new Int16Array(palette.length * 6).map((_, i) => i % 7 === 0 ? -1 : i % 40);
  const archive = new Map();
  for (let z = -8; z < 8; z++) for (let x = -8; x < 8; x++) {
    const colors = Buffer.alloc(48), heights = Buffer.alloc(32);
    for (let i = 0; i < 16; i++) {
      colors.set([Math.floor(random() * 255), 120, Math.floor(random() * 255)], i * 3);
      heights.writeInt16LE(x === 3 && i === 5 ? -32768 : 60 + Math.floor(random() * 20), i * 2);
    }
    archive.set(x + "/" + z, readArchiveTile({ x, z, rgb: base64(colors), height: base64(heights) }, null));
  }
  return { tiles, models, layers, archive };
}

/** The models a palette refers to, as ReliefRenderer.modelsForPalette lists them. */
export function modelsFor(models, keys) {
  if (!keys) return [];
  const listed = keys.map(key => models.get(key));
  return listed.some(Boolean) ? listed : [];
}
