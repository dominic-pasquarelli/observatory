const assert = require("node:assert/strict");
const { readFile } = require("node:fs/promises");
const { readFileSync } = require("node:fs");
const { createServer } = require("node:http");
const path = require("node:path");
const { before, after, test } = require("node:test");
const { chromium, expect } = require("playwright/test");

const resources = process.env.OBSERVATORY_MAP_RESOURCES ?? path.join(__dirname, "../../main/resources/observatory-map");
// The map listener's own Content-Security-Policy, so the worker loads under the policy it ships with.
const policy = [...readFileSync(path.join(__dirname, "../../main/java/dev/observatory/map/MapHttp.java"), "utf8")
  .match(/String POLICY = ((?:"[^"]*"\s*\+?\s*)+);/)[1].matchAll(/"([^"]*)"/g)].map(match => match[1]).join("");
const dimension = "minecraft:overworld";
const viewport = { width: 640, height: 480 };
const palette = ["", "minecraft:grass_block", "minecraft:dirt", "minecraft:stone", "minecraft:water[level=0]"];
const textures = { "minecraft:grass_block": [96, 176, 72], "minecraft:dirt": [134, 96, 67], "minecraft:stone": [125, 125, 125],
  "minecraft:water[level=0]": [63, 118, 228] };

const heightAt = (x, z) => Math.round(70 + 9 * Math.sin(x / 23) + 7 * Math.cos(z / 19) + 3 * Math.sin((x + z) / 7));
const base64 = buffer => Buffer.from(buffer).toString("base64");

/** One detail chunk: a sampled top and a relief profile with grass, dirt, a cave, stone and a pond. */
function chunk(x, z, profile) {
  const rgb = Buffer.alloc(768), height = Buffer.alloc(512), materials = Buffer.alloc(512), columns = [];
  for (let i = 0; i < 256; i++) {
    const bx = x * 16 + (i % 16), bz = z * 16 + Math.floor(i / 16);
    const pond = (bx - 20) ** 2 + (bz - 12) ** 2 < 40;
    const top = pond ? 66 : heightAt(bx, bz);
    rgb.set(pond ? [63, 118, 228] : [96, 176, 72], i * 3);
    height.writeInt16LE(top, i * 2);
    materials.writeUInt16LE(pond ? 4 : 1, i * 2);
    const runs = pond ? [[2, 4], [3, 2], [27, 3]] : [[1, 1], [3, 2], [4 + (bx & 3), 3], [2, 0], [22 - (bx & 3), 3]];
    const header = Buffer.alloc(3);
    header.writeInt16LE(top, 0);
    header.writeUInt8(runs.length, 2);
    columns.push(header);
    for (const [length, material] of runs) {
      const run = Buffer.alloc(3);
      run.writeUInt8(length, 0);
      run.writeUInt16LE(material, 1);
      columns.push(run);
    }
  }
  const surface = { x, z, rgb: base64(rgb), height: base64(height), palette, materials: base64(materials) };
  if (!profile) return surface;
  const colors = Buffer.from([0, 0, 0, ...palette.slice(1).flatMap(key => textures[key])]);
  return { ...surface, relief: { palette, rgb: base64(colors), columns: base64(Buffer.concat(columns)) } };
}

function overview(x, z, grid = 4) {
  const rgb = Buffer.alloc(grid * grid * 3), height = Buffer.alloc(grid * grid * 2);
  for (let i = 0; i < grid * grid; i++) {
    rgb.set([84, 150, 70], i * 3);
    height.writeInt16LE(heightAt(x * 16 + (i % grid) * 4, z * 16 + Math.floor(i / grid) * 4), i * 2);
  }
  return { x, z, rgb: base64(rgb), height: base64(height) };
}

const chunks = [];
for (let z = -4; z < 4; z++) for (let x = -4; x < 4; x++) chunks.push([x, z]);
const materials = { schemaVersion: 1,
  textures: Object.values(textures).map(color => base64(Buffer.alloc(1024, Buffer.from([...color, 255])))),
  materials: Object.fromEntries(Object.keys(textures).map((key, layer) => [key, Array(6).fill(layer)])) };

let server, origin, browser, missingWorker = false;

function send(res, value, status = 200) {
  res.writeHead(status, { "Content-Type": "application/json", "Content-Security-Policy": policy }).end(JSON.stringify(value));
}

async function serve(req, res) {
  const { pathname, searchParams } = new URL(req.url, "http://localhost");
  if (!pathname.startsWith("/api/")) {
    const file = pathname === "/" ? "index.html" : pathname.slice(1);
    const type = { ".html": "text/html", ".js": "text/javascript", ".css": "text/css" }[path.extname(file)];
    if (!type || path.basename(file) !== file || missingWorker && file === "relief-worker.js") return res.writeHead(404).end();
    res.writeHead(200, { "Content-Type": type, "Content-Security-Policy": policy }).end(await readFile(path.join(resources, file)));
    return;
  }
  const frame = { schemaVersion: 1, dimension };
  const x = Number(searchParams.get("x")), z = Number(searchParams.get("z"));
  switch (pathname) {
    case "/api/v1/map":
      return send(res, { schemaVersion: 1, sampledAt: Date.now(), dimensions: [{ id: dimension, center: { x: 0, y: 70, z: 0 },
        tiles: [], markers: [] }] });
    case "/api/v1/atlas-index":
      return send(res, { ...frame, regionSize: 32, previewSize: 32, minX: -32, maxX: 31, minZ: -32, maxZ: 31, count: 4096,
        regions: [-32, 0].flatMap(rx => [-32, 0].map(rz => overview(rx, rz))) });
    case "/api/v1/atlas-region": {
      const tiles = [];
      for (let dz = 0; dz < 32; dz++) for (let dx = 0; dx < 32; dx++) tiles.push(overview(x + dx, z + dz));
      return send(res, { schemaVersion: 1, dimensions: [{ id: dimension, tiles }] });
    }
    case "/api/v1/detail-index":
      return send(res, { ...frame, tiles: chunks });
    case "/api/v1/detail": {
      const size = Number(searchParams.get("size")) || 8;
      const profile = searchParams.get("profile") !== "surface";
      const tiles = chunks.filter(([cx, cz]) => cx >= x && cx < x + size && cz >= z && cz < z + size)
        .map(([cx, cz]) => chunk(cx, cz, profile));
      return send(res, { ...frame, x, z, tiles });
    }
    case "/api/v1/materials":
      return send(res, materials);
    case "/api/v1/markers": return send(res, { ...frame, markers: [] });
    case "/api/v1/approaches": return send(res, { ...frame, approaches: [] });
    case "/api/v1/zones": return send(res, { ...frame, zones: [] });
    case "/api/v1/obstructions": return send(res, { ...frame, obstructions: [] });
    case "/api/v1/airfields": return send(res, { ...frame, airfields: [] });
    case "/api/v1/procedures": return send(res, { ...frame, procedures: [] });
    case "/api/v1/fixes": return send(res, { ...frame, fixes: [] });
    default: return send(res, frame, 404);
  }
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

/**
 * Opens a close 3D view, waits until terrain stops building, and returns the relief pixels, the
 * workers started, problems reported by the page, and WebGL draws while idle afterwards.
 */
async function settledRelief({ withoutWorker = false } = {}) {
  const page = await browser.newPage({ viewport, deviceScaleFactor: 1, reducedMotion: "reduce" });
  page.setDefaultTimeout(30_000);
  const problems = [];
  page.on("pageerror", error => problems.push(error.message));
  page.on("console", message => {
    if (message.type() === "error") problems.push(message.text());
  });
  const workers = [];
  page.on("worker", worker => {
    const record = { url: worker.url(), closed: false };
    workers.push(record);
    worker.on("close", () => { record.closed = true; });
  });
  await page.addInitScript(disable => {
    if (disable) delete window.Worker;
    window.__violations = [];
    document.addEventListener("securitypolicyviolation", event => window.__violations.push(event.blockedURI));
    window.__draws = 0;
    for (const name of ["drawArrays", "drawArraysInstanced"]) {
      const draw = WebGL2RenderingContext.prototype[name];
      WebGL2RenderingContext.prototype[name] = function (...args) {
        window.__draws++;
        return draw.apply(this, args);
      };
    }
  }, withoutWorker);
  try {
    const fragment = new URLSearchParams({ key: "fixture-read", dim: dimension, x: 8, y: 70, z: 6, zoom: 6, view: "3d" });
    await page.goto(origin + "/#" + fragment, { waitUntil: "domcontentloaded" });
    await expect(page.locator("#connection")).toHaveText("Live");
    await expect(page.locator("#viewport")).toHaveAttribute("data-mode", "3d");
    await page.evaluate(() => { document.getElementById("map-drawer").open = false; });
    // Settled: nothing loading or building for a full second.
    await expect.poll(async () => {
      const quiet = await page.evaluate(() => new Promise(resolve => {
        const map = document.getElementById("map");
        let busy = map.getAttribute("aria-busy") === "true";
        const watch = new MutationObserver(() => { busy ||= map.getAttribute("aria-busy") === "true"; });
        watch.observe(map, { attributes: true });
        setTimeout(() => {
          watch.disconnect();
          resolve(!busy && map.getAttribute("aria-busy") === "false");
        }, 1000);
      }));
      return quiet;
    }, { timeout: 60_000, intervals: [100] }).toBe(true);
    const drawsBefore = await page.evaluate(() => window.__draws);
    await page.waitForTimeout(1200);
    const idleDraws = await page.evaluate(() => window.__draws) - drawsBefore;
    const violations = await page.evaluate(() => window.__violations);
    // Only the relief canvas: translucent controls above it are composited with slight variations.
    await page.evaluate(() => {
      for (const element of document.body.querySelectorAll("*")) element.style.setProperty("visibility", "hidden", "important");
      document.getElementById("relief").style.setProperty("visibility", "visible", "important");
    });
    const pixels = await page.locator("#relief").screenshot();
    // Closing the page closes its workers too: report them as they are now.
    return { pixels, workers: workers.map(worker => ({ ...worker })), problems, idleDraws, violations };
  } finally {
    await page.close();
  }
}

test("relief meshed by workers under the map's CSP is pixel-identical to page meshing, and falls back when workers fail",
  { timeout: 240_000 }, async () => {
    assert.match(policy, /script-src 'self'/);
    const background = await settledRelief();
    assert.deepEqual(background.problems, []);
    assert.deepEqual(background.violations, []);
    assert.ok(background.workers.length >= 1 && background.workers.every(worker => worker.url.endsWith("/relief-worker.js")),
      JSON.stringify(background.workers));
    // A worker that failed to load or build would have been stopped and meshing moved to the page.
    assert.ok(background.workers.every(worker => !worker.closed), "the relief workers should still be running");
    assert.equal(background.idleDraws, 0, "a settled map must not redraw while waiting for nothing");

    const page = await settledRelief({ withoutWorker: true });
    assert.deepEqual(page.workers, []);
    assert.deepEqual(page.problems, []);
    assert.ok(background.pixels.equals(page.pixels), "worker and page meshing should draw the same pixels");

    // A worker script that cannot load fails after the jobs were posted: they are built on the page instead.
    missingWorker = true;
    try {
      const fallback = await settledRelief();
      assert.ok(fallback.workers.every(worker => worker.closed), JSON.stringify(fallback.workers));
      assert.ok(fallback.pixels.equals(page.pixels), "page fallback after a worker failure should draw the same pixels");
    } finally {
      missingWorker = false;
    }
  });
