const assert = require("node:assert/strict");
const { createServer } = require("node:http");
const { readFile } = require("node:fs/promises");
const path = require("node:path");
const { after, before, beforeEach, test } = require("node:test");
const { chromium, expect } = require("playwright/test");

// The seed explorer (seed-explorer.js, seed-panel.js) against a mocked API that follows the seed
// routes' JSON contract: the summary, biome tiles as little-endian catalog indices, structure tiles
// that finish over two answers, slime bit sets and a loaded-chunk comparison. The seed routes take
// the management key, and the map key only while `shareSeed` is set, as the server's SEED scope does.
const resources = path.join(__dirname, "../../main/resources/observatory-map");
const dimension = "minecraft:overworld";
const plains = [0x8d, 0xb3, 0x60];
const desert = [0xe4, 0xcb, 0x7b];

const summary = manager => ({
  schemaVersion: 1, dimension, ...(manager ? { seed: "-4172144997902289642" } : {}),
  generator: "NoiseBasedChunkGenerator", biomeSource: "MultiNoiseBiomeSource", minY: -64, maxY: 319, seaLevel: 63,
  structuresEnabled: true, spawn: { x: 8, y: 70, z: -8 },
  biomes: [
    { id: "minecraft:plains", name: "Plains", temperature: .8, downfall: .4, precipitation: true, water: 4159204, categories: ["plains"], possible: true },
    { id: "minecraft:desert", name: "Desert", temperature: 2, downfall: 0, precipitation: false, water: 4159204, categories: ["desert"], possible: true },
    { id: "examplemod:crystal_fields", name: "Crystal Fields", temperature: .5, downfall: .5, precipitation: true, water: 4159204,
      categories: ["magical"], possible: true }
  ],
  structures: [
    { id: "minecraft:village_plains", type: "minecraft:jigsaw", step: "surface_structures" },
    { id: "minecraft:stronghold", type: "minecraft:stronghold", step: "strongholds" },
    { id: "examplemod:tower", type: "examplemod:tower", step: "surface_structures" }
  ],
  sets: [
    { id: "minecraft:villages", placement: "minecraft:random_spread", kind: "random_spread", spacing: 34, separation: 8, structures: [[0, 1]] },
    { id: "minecraft:strongholds", placement: "minecraft:concentric_rings", kind: "rings", structures: [[1, 1]] },
    { id: "examplemod:towers", placement: "examplemod:custom", kind: "scanned", structures: [[2, 1]] }
  ],
  slime: { available: true, limits: [] }, tiles: {}
});
// [set, structure, chunkX, chunkZ, x, y, z]
const starts = [[0, 0, 2, 2, 40, 70, 40], [1, 1, -7, 3, -104, 30, 56], [2, 2, 12, -4, 200, 80, -56]];
const slimeChunk = (x, z) => ((x + z) % 7 + 7) % 7 === 0;

let browser;
let server;
let origin;
let state;

beforeEach(() => {
  state = { run: "first-run", seedOff: false, shareSeed: false, requests: [], structureAnswers: new Map(), preparing: 0 };
});

function send(res, status, value, retryAfter = 0) {
  res.setHeader("X-Observatory-Run", state.run);
  // As the server does, every map response says which links may open the seed explorer.
  if (!state.seedOff) res.setHeader("X-Observatory-Seed", state.shareSeed ? "viewers" : "manage");
  if (retryAfter) res.setHeader("Retry-After", String(retryAfter));
  if (typeof value === "string") res.writeHead(status, { "Content-Type": "text/plain; charset=utf-8" }).end(value);
  else res.writeHead(status, { "Content-Type": "application/json" }).end(value == null ? "" : JSON.stringify(value));
}

function seedRoute(res, pathname, query, manager) {
  const dim = query.get("dimension");
  if (dim !== dimension) return send(res, 404, "This dimension is not loaded.");
  const x = Number(query.get("x"));
  const z = Number(query.get("z"));
  switch (pathname) {
    case "/api/v1/seed":
      if (state.preparing > 0) {
        state.preparing--;
        return send(res, 202, "Preparing seed explorer data", 1);
      }
      return send(res, 200, summary(manager));
    case "/api/v1/seed/biomes": {
      const level = Number(query.get("level"));
      const spacing = 4 << level;
      const side = spacing * 64;
      const bytes = Buffer.alloc(64 * 64 * 2);
      for (let row = 0; row < 64; row++) {
        for (let column = 0; column < 64; column++) {
          const blockX = x * side + column * spacing + spacing / 2;
          bytes.writeUInt16LE(blockX < 0 ? 0 : 1, (row * 64 + column) * 2);
        }
      }
      return send(res, 200, { schemaVersion: 1, dimension, level, x, z, surface: query.get("y") === "surface", size: 64, spacing,
        biomes: bytes.toString("base64") });
    }
    case "/api/v1/seed/structures": {
      const level = Number(query.get("level"));
      const chunks = 32 << level;
      const inside = starts.filter(start => Math.floor(start[2] / chunks) === x && Math.floor(start[3] / chunks) === z);
      const key = level + "|" + x + "|" + z;
      const answers = state.structureAnswers.get(key) ?? 0;
      state.structureAnswers.set(key, answers + 1);
      // The first answer has checked nothing yet: every candidate is still pending.
      const complete = answers > 0;
      return send(res, 200, { schemaVersion: 1, dimension, level, x, z, chunks, complete, structuresEnabled: true,
        candidates: inside.length, omitted: [], truncated: false, starts: complete ? inside : [],
        pending: complete ? [] : inside.map(start => [start[0], start[2], start[3]]), errors: [] });
    }
    case "/api/v1/seed/slime": {
      const bits = Buffer.alloc(512);
      for (let row = 0; row < 64; row++) {
        for (let column = 0; column < 64; column++) {
          if (slimeChunk(x * 64 + column, z * 64 + row)) bits[(row * 64 + column) >> 3] |= 1 << ((row * 64 + column) & 7);
        }
      }
      return send(res, 200, { schemaVersion: 1, dimension, x, z, size: 64, available: true, chunks: bits.toString("base64") });
    }
    case "/api/v1/seed/drift": {
      const inTile = (chunkX, chunkZ) => Math.floor(chunkX / 32) === x && Math.floor(chunkZ / 32) === z;
      const chunks = [[2, 2, 16, 4, 2, 1], [1, 2, 16, 0, 1, 1]].filter(chunk => inTile(chunk[0], chunk[1]));
      const structures = [[0, 0, 2, 2, 40, 70, 40], [2, 2, -3, -3, -40, 64, -40]].filter(entry => inTile(entry[2], entry[3]));
      return send(res, 200, { schemaVersion: 1, dimension, x, z, readAt: Date.now(), loaded: chunks.length, structuresCompared: true,
        chunks, structures, errors: [] });
    }
  }
  return send(res, 404, "Not found");
}

async function serve(req, res) {
  const { pathname, searchParams } = new URL(req.url, "http://localhost");
  if (!pathname.startsWith("/api/")) {
    const file = pathname === "/" ? "index.html" : path.basename(pathname);
    const contentType = { ".html": "text/html", ".js": "text/javascript", ".css": "text/css" }[path.extname(file)];
    if (!contentType) return send(res, 404);
    res.writeHead(200, { "Content-Type": contentType }).end(await readFile(path.join(resources, file)));
    return;
  }
  const auth = req.headers.authorization;
  if (pathname.startsWith("/api/v1/seed")) {
    state.requests.push({ pathname, auth });
    const manager = auth === "Bearer fixture-manage";
    if (!manager && !(state.shareSeed && auth === "Bearer fixture-read")) {
      return send(res, 401, state.shareSeed ? "Map access key required" : "The seed explorer needs the management link");
    }
    return seedRoute(res, pathname, searchParams, manager);
  }
  if (auth !== "Bearer fixture-read" && auth !== "Bearer fixture-manage") return send(res, 401);
  switch (pathname) {
    case "/api/v1/map": return send(res, 200, { schemaVersion: 1, sampledAt: Date.now(),
      dimensions: [{ id: dimension, center: { x: 0, z: 0 }, tiles: [], markers: [] }] });
    case "/api/v1/markers": return send(res, 200, { schemaVersion: 1, worldId: "demo", dimension, markers: [] });
  }
  return send(res, 404);
}

before(async () => {
  server = createServer((req, res) => serve(req, res).catch(error => { console.error(error); send(res, 500); }));
  await new Promise(resolve => server.listen(0, "127.0.0.1", resolve));
  origin = `http://127.0.0.1:${server.address().port}`;
  browser = await chromium.launch({ executablePath: process.env.OBSERVATORY_CHROMIUM,
    args: ["--no-sandbox", "--use-gl=angle", "--use-angle=swiftshader", "--enable-unsafe-swiftshader"] });
});

after(async () => {
  await browser?.close();
  await new Promise(resolve => server?.close(resolve) ?? resolve());
});

/** Opens the 2D map at X 0, Z 0, two pixels per block. `at(x, z)` is where the map draws a world point. */
async function openMap({ management = true, seedLayers = null } = {}) {
  const page = await browser.newPage({ deviceScaleFactor: 1, viewport: { width: 1280, height: 860 } });
  const errors = [];
  page.on("pageerror", error => errors.push(error.message));
  // A refused or missing seed request would show here as a failed resource; the mock serves no other optional routes.
  page.on("console", message => {
    if (message.type() === "error" && message.location().url?.includes("/api/v1/seed")) errors.push(message.text());
  });
  if (seedLayers) {
    await page.addInitScript(value => localStorage.setItem("observatory.map.seed", value), JSON.stringify(seedLayers));
  }
  const fragment = new URLSearchParams({ key: "fixture-read", ...(management ? { manage: "fixture-manage" } : {}), dim: dimension,
    x: 0, y: 64, z: 0, zoom: 2, view: "2d" });
  await page.goto(origin + "/#" + fragment.toString().replaceAll("%3A", ":"));
  await expect(page.locator("#viewport")).toHaveAttribute("data-mode", "2d");
  const box = await page.locator("#map").boundingBox();
  const at = (x, z) => ({ x: box.x + box.width / 2 + x * 2, y: box.y + box.height / 2 + z * 2 });
  const pixel = async (x, z) => {
    const point = at(x, z);
    return page.evaluate(({ x, y }) => {
      const canvas = document.getElementById("map");
      const ratio = canvas.width / canvas.getBoundingClientRect().width;
      const rect = canvas.getBoundingClientRect();
      return [...canvas.getContext("2d").getImageData(Math.round((x - rect.left) * ratio), Math.round((y - rect.top) * ratio), 1, 1).data];
    }, point);
  };
  return { page, errors, at, pixel };
}

const near = (actual, expected, tolerance = 3) => expected.every((value, index) => Math.abs(actual[index] - value) <= tolerance);

test("a view-only link keeps its map and asks for nothing when the seed explorer is not shared", async () => {
  const { page, errors } = await openMap({ management: false });
  await expect(page.locator("#connection")).toHaveAttribute("data-state", "live");
  await page.waitForTimeout(500);
  await expect(page.locator("#map-seed")).toBeHidden();
  assert.deepEqual(state.requests, []);
  assert.deepEqual(errors, []);
  await page.close();
});

test("a server without the seed explorer gets no seed requests, even from the management link", async () => {
  state.seedOff = true;
  const { page, errors } = await openMap();
  await expect(page.locator("#connection")).toHaveAttribute("data-state", "live");
  await page.waitForTimeout(500);
  await expect(page.locator("#map-seed")).toBeHidden();
  assert.deepEqual(state.requests, []);
  assert.deepEqual(errors, []);
  await page.close();
});

test("a shared seed explorer opens for a view-only link without the seed number", async () => {
  state.shareSeed = true;
  const { page, errors } = await openMap({ management: false });
  await expect(page.locator("#map-seed")).toBeVisible();
  await page.locator("#map-seed summary").click();
  await expect(page.locator("#seed-status")).toContainText("Turn on Show seed layers");
  await expect(page.locator("#seed-identity")).toBeHidden();
  assert.deepEqual(errors, []);
  await page.close();
});

test("the management link shows the seed, waits out a preparing server and draws predicted biomes", async () => {
  state.preparing = 1;
  const { page, errors, pixel, at } = await openMap({ seedLayers: { enabled: false, opacity: 1 } });
  await expect(page.locator("#map-seed")).toBeVisible();
  await page.locator("#map-seed summary").click();
  await expect(page.locator("#seed-value")).toHaveText("-4172144997902289642");
  // Nothing draws until the layers are switched on.
  assert.ok(!near(await pixel(-120, -150), plains));
  await page.locator("#seed-enabled").check();
  await expect.poll(() => pixel(-120, -150)).toEqual([...plains, 255]);
  await expect.poll(() => pixel(120, -150)).toEqual([...desert, 255]);
  await expect(page.locator("#seed-biome-list")).toContainText("Plains");
  await expect(page.locator("#seed-biome-list")).toContainText("Desert");
  await expect(page.locator("#seed-status")).toHaveText("Predicted from this server's current worldgen.");
  await page.mouse.move(at(-120, -150).x, at(-120, -150).y);
  await expect(page.locator("#seed-hover")).toHaveText("Predicted: Plains");
  // The height choices come from the dimension's build height.
  await expect(page.locator("#seed-biome-y option")).toHaveCount(13);
  assert.deepEqual(errors, []);
  await page.close();
});

test("structures finish checking, filter by type and open their details", async () => {
  const { page, errors, at } = await openMap({ seedLayers: { enabled: true, biomes: false, opacity: 1 } });
  await page.locator("#map-seed summary").click();
  const list = page.locator("#seed-structure-list");
  await expect(list).toContainText("Village plains");
  await expect(list).toContainText("Stronghold");
  await expect(list).toContainText("Tower");
  // The village icon answers a hover and a click with its details.
  const village = at(40, 40);
  await page.mouse.move(village.x, village.y);
  await expect(page.locator("#map")).toHaveClass(/over-marker/);
  await page.mouse.click(village.x, village.y);
  await expect(page.locator("#seed-selection-title")).toHaveText("Village plains");
  await expect(page.locator("#seed-selection-facts")).toContainText("minecraft:villages · one attempt per 34-chunk cell");
  await expect(page.locator("#seed-selection-facts")).toContainText("Predicted; not checked against the world");
  // Hiding a type removes its icon and is remembered.
  await list.locator("label", { hasText: "Village plains" }).locator("input").uncheck();
  // Hover is recomputed when the pointer moves, so move until the redrawn frame answers.
  await expect.poll(async () => {
    await page.mouse.move(village.x + 1, village.y);
    await page.mouse.move(village.x, village.y);
    return page.locator("#map").getAttribute("class");
  }).not.toContain("over-marker");
  await expect(list).toContainText("Village plains");
  await expect(page.locator("#seed-selection")).toBeHidden();
  const saved = await page.evaluate(() => JSON.parse(localStorage.getItem("observatory.map.seed")));
  assert.deepEqual(saved.hidden, ["minecraft:village_plains"]);
  assert.deepEqual(errors, []);
  await page.close();
});

test("loaded chunks that differ from the prediction are marked and summarised", async () => {
  // Faint biomes underneath: their opacity setting must not fade the marks drawn over them.
  const { page, errors, pixel, at } = await openMap({ seedLayers: { enabled: true, biomes: true, opacity: .2, drift: true, slime: true } });
  await page.locator("#map-seed summary").click();
  const summaryText = page.locator("#seed-drift-summary");
  await expect(summaryText).toContainText("2 loaded chunks compared; 1 chunk stores biomes that differ");
  await expect(summaryText).toContainText("1 matched, 0 missing (red ×), 1 unexpected (orange ◆)");
  // The differing chunk (2, 2) is tinted orange; its neighbour (1, 2) agreed and is not.
  const differing = await pixel(2 * 16 + 3, 2 * 16 + 3);
  const agreeing = await pixel(1 * 16 + 3, 2 * 16 + 3);
  assert.ok(differing[0] > differing[2] + 40 && differing[0] > agreeing[0] + 60, `orange tint: ${differing} beside ${agreeing}`);
  const point = at(2 * 16 + 3, 2 * 16 + 3);
  await page.mouse.move(point.x, point.y);
  await expect(page.locator("#seed-hover")).toContainText("loaded chunk stores Crystal Fields");
  // Chunk (0, 0) is a slime chunk in the fixture.
  const slime = at(5, 5);
  await page.mouse.move(slime.x, slime.y);
  await expect(page.locator("#seed-hover")).toContainText("slime chunk");
  assert.deepEqual(errors, []);
  await page.close();
});
