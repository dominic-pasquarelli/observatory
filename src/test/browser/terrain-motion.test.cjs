const assert = require("node:assert/strict");
const { createHash } = require("node:crypto");
const { readFile } = require("node:fs/promises");
const { createServer } = require("node:http");
const path = require("node:path");
const { before, after, test } = require("node:test");
const { chromium, expect } = require("playwright/test");

const resources = process.env.OBSERVATORY_MAP_RESOURCES ?? path.join(__dirname, "../../main/resources/observatory-map");
const dimension = "minecraft:overworld";
const material = "minecraft:stone";
const coldMaterial = "minecraft:prismarine";
const cameraSize = { width: 960, height: 720 };
const { width, height } = cameraSize;

function materialBank(entries) {
  return {
    schemaVersion: 1,
    textures: entries.map(([, rgba]) => Buffer.alloc(16 * 16 * 4, Buffer.from(rgba)).toString("base64")),
    materials: Object.fromEntries(entries.map(([key], layer) => [key, Array(6).fill(layer)]))
  };
}

const materialTable = materialBank([[material, [226, 208, 96, 255]]]);
const flat = (x, z, side, color) => {
  const rgb = Buffer.alloc(side * side * 3);
  const height = Buffer.alloc(side * side * 2);
  for (let i = 0; i < side * side; i++) {
    rgb.set(color, i * 3);
    height.writeInt16LE(64, i * 2);
  }
  return { x, z, rgb: rgb.toString("base64"), height: height.toString("base64") };
};
const detailTile = (x, z, color, key) => ({
  ...flat(x, z, 16, color),
  ...(key ? { palette: ["", key], materials: Buffer.alloc(16 * 16 * 2, Buffer.from([1, 0])).toString("base64") } : {})
});

function deferred() {
  let resolve;
  const promise = new Promise(done => { resolve = done; });
  return { promise, resolve };
}

function newFixture(detail, atlas, markers = []) {
  return {
    requests: [], detail, atlas, markers, sampledAt: Date.now(),
    detailedTiles: [...detail.values()].flat().map(({ x, z }) => [x, z]),
    regions: [...atlas.values()].map(({ preview }) => preview),
    hold: null
  };
}

let browser;
let server;
let origin;
let fixture;

function json(req, res, value, status = 200) {
  const body = JSON.stringify(value);
  const etag = '"' + createHash("sha256").update(body).digest("hex") + '"';
  res.setHeader("X-Observatory-Run", "terrain-test");
  res.setHeader("ETag", etag);
  if (status === 200 && req.headers["if-none-match"] === etag) res.writeHead(304).end();
  else res.writeHead(status, { "Content-Type": "application/json" }).end(body);
}

async function serve(req, res) {
  const { pathname, searchParams } = new URL(req.url, "http://localhost");
  if (!pathname.startsWith("/api/")) {
    const file = pathname === "/" ? "index.html" : pathname.slice(1);
    const type = { ".html": "text/html", ".js": "text/javascript", ".css": "text/css" }[path.extname(file)];
    if (!type || path.basename(file) !== file) return res.writeHead(404).end();
    res.writeHead(200, { "Content-Type": type }).end(await readFile(path.join(resources, file)));
    return;
  }

  const { detail, atlas, markers, sampledAt, regions, detailedTiles, hold, requests } = fixture;
  const part = searchParams.get("part");
  const x = +searchParams.get("x");
  const z = +searchParams.get("z");
  const page = x + "/" + z;
  const params = Object.fromEntries(searchParams);
  const entry = { pathname, query: searchParams.toString(), params, validator: req.headers["if-none-match"] };
  requests.push(entry);
  res.on("finish", () => { entry.status = res.statusCode; });
  res.on("close", () => { if (!entry.status) entry.cancelled = true; });

  const frame = { schemaVersion: 1, dimension };
  if (pathname === "/api/v1/map") {
    return json(req, res, { schemaVersion: 1, sampledAt, dimensions: [{ id: dimension, center: { x: 0, y: 64, z: 0 },
      tiles: [], markers: part === "markers" ? markers : [] }] });
  }
  if (pathname === "/api/v1/atlas-index") {
    return json(req, res, { ...frame, regionSize: 32, previewSize: 32,
      minX: Math.min(...regions.map(tile => tile.x)), maxX: Math.max(...regions.map(tile => tile.x)) + 31,
      minZ: Math.min(...regions.map(tile => tile.z)), maxZ: Math.max(...regions.map(tile => tile.z)) + 31,
      count: atlas.size * 1024, regions });
  }
  if (pathname === "/api/v1/atlas-region") {
    return json(req, res, { schemaVersion: 1, dimensions: [{ id: dimension, tiles: atlas.get(page)?.tiles ?? [] }] });
  }
  if (pathname === "/api/v1/detail-index") return json(req, res, { ...frame, tiles: detailedTiles });
  if (pathname === "/api/v1/detail") {
    if (hold?.page === page) await hold.promise;
    return json(req, res, { ...frame, x, z, tiles: detail.get(page) ?? [] });
  }
  if (pathname === "/api/v1/materials") {
    const bank = fixture.materials?.(searchParams) ?? materialTable;
    entry.materials = Object.keys(bank.materials);
    return json(req, res, bank);
  }
  if (pathname === "/api/v1/markers") return json(req, res, { ...frame, markers: [] });
  if (pathname === "/api/v1/approaches") return json(req, res, { ...frame, approaches: [] });
  return json(req, res, { ...frame }, 404);
}

before(async () => {
  server = createServer((req, res) => serve(req, res).catch(error => {
    console.error(error);
    res.writeHead(500).end();
  }));
  await new Promise(resolve => server.listen(0, "127.0.0.1", resolve));
  origin = "http://127.0.0.1:" + server.address().port;
  browser = await chromium.launch({ executablePath: process.env.OBSERVATORY_CHROMIUM,
    args: ["--no-sandbox", "--use-gl=angle", "--use-angle=swiftshader", "--enable-unsafe-swiftshader"] });
});

after(async () => {
  await browser?.close();
  await new Promise(resolve => server?.close(resolve) ?? resolve());
});

function terrainRequests() {
  return fixture.requests.filter(({ pathname }) => /\/api\/v1\/(detail|atlas-region|materials)$/.test(pathname));
}

function phaseRequests(start) {
  return terrainRequests().slice(start);
}

async function settleTerrain() {
  // Let the complete zoom easing and the scoped material request delay elapse.
  await new Promise(resolve => setTimeout(resolve, 550));
  const deadline = Date.now() + 6000;
  let count;
  do {
    count = terrainRequests().length;
    await new Promise(resolve => setTimeout(resolve, 250));
    if (terrainRequests().length === count && terrainRequests().every(request => request.status || request.cancelled)) return;
  } while (Date.now() < deadline);
  assert.fail("Terrain requests did not settle after camera input");
}

async function drag(page, dx, dy, button = "left") {
  await page.mouse.move(width / 2, height / 2);
  await page.mouse.down({ button });
  await page.mouse.move(width / 2 + dx, height / 2 + dy, { steps: 5 });
  await page.mouse.up({ button });
}

async function mapPage(mode) {
  const page = await browser.newPage({ viewport: cameraSize, deviceScaleFactor: 1 });
  page.setDefaultTimeout(5000);
  await page.addInitScript(mode => localStorage.setItem("observatory.map.view", mode), mode);
  await page.goto(origin + "/#key=fixture-read", { waitUntil: "domcontentloaded" });
  await expect(page.locator("#connection")).toHaveText("Live");
  await expect(page.locator("#viewport")).toHaveAttribute("data-mode", mode);
  await expect(page.locator("#coverage")).toContainText("explored chunks");
  return page;
}

function nearbyArchive() {
  const color = [62, 90, 118];
  return new Map([-32, 0].flatMap(x => [-32, 0].map(z => [x + "/" + z, { preview: flat(x, z, 4, color),
    tiles: Array.from({ length: 4 }, (_, ix) => Array.from({ length: 4 }, (_, iz) =>
      flat((x === 0 ? 0 : -4) + ix, (z === 0 ? 0 : -4) + iz, 4, color))).flat() }])));
}

test("panning, orbiting, and zooming reuse warm terrain material downloads", { timeout: 30_000 }, async () => {
  const detail = new Map([-24, -16, -8, 0, 8, 16].flatMap(x => [-24, -16, -8, 0, 8, 16]
    .map(z => [x + "/" + z, [detailTile(x + 4, z + 4, [196, 88, 52], material)]])));
  fixture = newFixture(detail, nearbyArchive());
  const page = await mapPage("3d");
  const errors = [];
  page.on("pageerror", error => errors.push(error.message));
  try {
    const zoomIn = page.getByRole("button", { name: "Zoom in" });
    await zoomIn.click();
    await zoomIn.click();
    await expect(page.locator("#material-key")).toHaveText("Block textures");
    await settleTerrain();

    // Show enough pages that the old closest-eight material group changes with camera motion.
    const route = async () => {
      await drag(page, 165, -28);
      await settleTerrain();
      await drag(page, 35, 0, "right");
      await settleTerrain();
      await page.mouse.move(width / 2, height / 2);
      await page.mouse.wheel(0, 245);
      await settleTerrain();
      await page.mouse.wheel(0, -245);
      await settleTerrain();
      await drag(page, -35, 0, "right");
      await drag(page, -165, 28);
      await settleTerrain();
    };
    await route();
    assert.ok(terrainRequests().some(request => request.pathname === "/api/v1/materials" && request.status === 200));
    assert.ok(terrainRequests().filter(request => request.pathname === "/api/v1/detail" && request.status === 200).length > 8);

    const start = terrainRequests().length;
    const previouslyLoaded = new Set(terrainRequests().filter(request => request.status === 200)
      .map(({ pathname, query }) => pathname + "?" + query));
    await route();
    const requests = phaseRequests(start);
    assert.ok(requests.every(request => request.pathname !== "/api/v1/materials" || request.validator),
      "camera motion fetched full material responses: " + JSON.stringify(requests.filter(request => request.pathname === "/api/v1/materials")));
    assert.deepEqual(requests.filter(({ pathname, query, validator }) => pathname !== "/api/v1/materials" && !validator
      && previouslyLoaded.has(pathname + "?" + query)), [], "warm terrain pages should be reused");
    await expect(page.locator("#material-key")).toHaveText("Block textures");
    assert.deepEqual(errors, []);
  } finally {
    await page.close();
  }
});

async function colorAt(page, point) {
  return page.locator("#map").evaluate((canvas, [x, y]) =>
    [...canvas.getContext("2d").getImageData(x, y, 1, 1).data], point);
}
const isWarmTexture = ([r, g, b]) => r > 180 && r > g + 60 && r > b + 60 && b > 100;
const isColdTexture = ([r, g, b]) => g > r + 40 && b > r + 40;

test("a previously rendered surface keeps its texture when a neighboring material bank loads", { timeout: 25_000 }, async () => {
  const red = [214, 67, 38];
  const detail = new Map([
    ["0/0", [detailTile(6, 4, red, material), detailTile(7, 4, red, material)]],
    ["16/0", [detailTile(16, 4, red, coldMaterial)]]
  ]);
  const markers = [{ id: "start", kind: "player", label: "Warm terrain", x: 113, y: 64, z: 65 }];
  const archive = nearbyArchive();
  const warm = archive.get("0/0");
  warm.tiles.push(...[6, 7, 16].map(x => flat(x, 4, 4, [50, 105, 105])));
  fixture = newFixture(detail, archive, markers);
  const banks = new Map([
    ["0:0", [material, [235, 30, 200, 255]]],
    ["16:0", [coldMaterial, [0, 250, 255, 255]]]
  ]);
  fixture.materials = query => materialBank((query.get("regions")?.split(",") ?? ["0:0"]).flatMap(region =>
    banks.has(region) ? [banks.get(region)] : []));
  fixture.hold = { page: "16/0", ...deferred() };
  const page = await mapPage("2d");
  try {
    const drawer = page.locator("#map-drawer");
    if (await drawer.getAttribute("open") === null) await drawer.locator("summary").click();
    await page.locator("#entities").getByRole("button", { name: /Warm terrain/ }).click();
    await drawer.locator("summary").click();
    for (let index = 0; index < 5; index++) await page.getByRole("button", { name: "Zoom in" }).click();
    await page.waitForTimeout(300);
    const initialWitness = [width / 2 + 12, height / 2 + 20];
    await expect.poll(async () => isWarmTexture(await colorAt(page, initialWitness))).toBe(true);
    const originalColor = await colorAt(page, initialWitness);

    // Expose the east page with the warm witness still visible near the left edge.
    await drag(page, -393, -4);
    await expect.poll(() => fixture.requests.filter(request => request.pathname === "/api/v1/detail"
      && request.params.x === "16" && !request.cancelled && !request.status).length).toBeGreaterThan(0);
    const witness = [width / 2 - 381, height / 2 + 16];
    assert.deepEqual(await colorAt(page, witness), originalColor);

    await drag(page, -12, 0);
    await expect.poll(() => colorAt(page, [witness[0] - 12, witness[1]])).toEqual(originalColor);
    fixture.hold.resolve();
    await expect.poll(() => fixture.requests.filter(request => request.pathname === "/api/v1/detail"
      && request.params.x === "16" && request.status === 200).length).toBeGreaterThan(0);
    const scale = await page.locator("#scale").evaluate(element =>
      Number.parseFloat(element.style.width) / Number.parseInt(element.textContent));
    const newTile = [Math.round(width / 2 + (258 - 113) * scale - 405), Math.round(height / 2 + (67 - 65) * scale - 4)];
    await expect.poll(async () => isColdTexture(await colorAt(page, newTile))).toBe(true);
    assert.deepEqual(await colorAt(page, [witness[0] - 12, witness[1]]), originalColor);
    assert.ok(fixture.requests.some(request => request.status === 200 && request.materials?.join() === coldMaterial),
      "new texture should arrive through a bank that independently assigns it layer zero");
    await drag(page, 405, 4);
    await expect.poll(() => colorAt(page, initialWitness)).toEqual(originalColor);
  } finally {
    fixture.hold.resolve();
    await page.close();
  }
});
