const assert = require("node:assert/strict");
const { createServer } = require("node:http");
const { readFile } = require("node:fs/promises");
const path = require("node:path");
const { pathToFileURL } = require("node:url");
const { createHash } = require("node:crypto");
const { after, before, test } = require("node:test");
const { chromium, expect } = require("playwright/test");

// Direct editing on the map (map-editor.js) against a mocked API that follows the navigation
// routes' JSON contract: list responses with ETags, revisions with 409 reasons as plain text, fix
// gates and procedure points resolved through their waypoints, and a waypoint move refused when
// it would break an arc, as the server refuses it. Screen positions come from camera.js, using the
// camera the test links in the address fragment.
const resources = path.join(__dirname, "../../main/resources/observatory-map");
const dimension = "minecraft:overworld";
const degrees = Math.PI / 180;
const handleColour = [255, 210, 63];
let screenPoint;
let arcRadiusTolerance;

// Ground is Y 64 west of X 0 and Y 70 from X 0 east, so a landing zone dragged across X 0 climbs.
const tiles = [];
for (let x = -6; x <= 2; x++) {
  for (let z = -4; z <= 3; z++) {
    const rgb = Buffer.alloc(16 * 16 * 3);
    const height = Buffer.alloc(16 * 16 * 2);
    for (let cell = 0; cell < 256; cell++) {
      rgb.set([72, 98, 74], cell * 3);
      height.writeInt16LE(x < 0 ? 64 : 70, cell * 2);
    }
    tiles.push({ x, z, rgb: rgb.toString("base64"), height: height.toString("base64") });
  }
}

const markers = [
  { id: "north", source: "manual", label: "North Pier", category: "dock", dimension, x: -30, y: 80, z: -20 },
  { id: "alpha", source: "manual", label: "ALPHA", category: "waypoint", dimension, x: -40, y: 90, z: 0 },
  { id: "bravo", source: "manual", label: "BRAVO", category: "waypoint", dimension, x: -20, y: 100, z: 20 },
  { id: "charlie", source: "manual", label: "CHARLIE", category: "waypoint", dimension, x: 0, y: 85, z: 0 },
  { id: "delta", source: "manual", label: "DELTA", category: "waypoint", dimension, x: -50, y: 75, z: -10 }
];
const zones = [
  { id: "dock-zone", name: "Dock Ring", category: "dock", dimension, revision: 2, x: -45, y: 64, z: 25, radius: 4 },
  { id: "pad-zone", name: "Sky Pad", category: "landing_pad", dimension, revision: 1, x: -8, y: 64, z: -25, radius: 5 },
  { id: "far-zone", name: "Far Field", category: "landing_pad", dimension, revision: 1, x: 10, y: 70, z: 25, radius: 4 }
];
const obstructions = [
  { id: "tower", name: "Tower", dimension, revision: 1, buffer: 3, shape: { type: "cylinder", x: -55, z: -30, radius: 3, minY: 60, maxY: 100 } }
];
const airfields = [
  { id: "skyport", name: "Skyport", ident: "SKY1", dimension, landingZoneIds: ["dock-zone"], revision: 1 },
  { id: "harbor-field", name: "Harbor Field", ident: "HBR", dimension, landingZoneIds: ["far-zone"], revision: 3 }
];
// ALPHA starts and BRAVO ends North One's arc around (-20, 0); BRAVO also ends Pad Arrival's arc
// around (0, 20), so it sits on two circles.
const procedures = [
  { id: "north-one", name: "North One", kind: "sid", airfieldId: "skyport", dimension, revision: 2, zoneId: "dock-zone",
    points: [{ fixId: "alpha" }, { fixId: "bravo", leg: { type: "arc", turn: "left", centerX: -20, centerZ: 0 } }] },
  { id: "pad-arrival", name: "Pad Arrival", kind: "star", airfieldId: "skyport", dimension, revision: 1,
    points: [{ fixId: "charlie" }, { fixId: "bravo", leg: { type: "arc", turn: "right", centerX: 0, centerZ: 20 } }] }
];
const gate = (name, x, y, z, extra = {}) => ({ name, x, y, z, headingDegrees: 90, horizontalTolerance: 4, verticalTolerance: 2,
  headingToleranceDegrees: 15, ...extra });
const approaches = [
  { id: "harbor", name: "Harbor Arrival", dimension, revision: 1, gates: [gate("Entry", -30, 76, -5), gate("Dock", -12, 70, -5)] },
  { id: "pad-final", name: "Pad Final", dimension, revision: 1, landingZoneId: "pad-zone",
    gates: [gate("Join", -50, 76, -10, { fixId: "delta" }), gate("Flare", -12, 66, -20)] }
];

let browser;
let server;
let origin;
let state;

function clone(value) { return JSON.parse(JSON.stringify(value)); }

function resetFixture() {
  state = { run: "first-run", worldId: "demo-save", markers: clone(markers), zones: clone(zones), obstructions: clone(obstructions),
    airfields: clone(airfields), procedures: clone(procedures), approaches: clone(approaches), writes: [], refuseNext: null,
    listMatches: 0, writeGate: null };
}

function send(res, status, value, req, conditional = false) {
  res.setHeader("X-Observatory-Run", state.run);
  const payload = value == null ? "" : JSON.stringify(value);
  if (conditional) {
    const etag = '"' + createHash("sha256").update(payload).digest("hex") + '"';
    res.setHeader("ETag", etag);
    if (req.headers["if-none-match"] === etag) {
      state.listMatches++;
      res.writeHead(304).end();
      return;
    }
  }
  res.writeHead(status, { "Content-Type": "application/json" }).end(payload);
}

function sendText(res, status, text) {
  res.setHeader("X-Observatory-Run", state.run);
  res.writeHead(status, { "Content-Type": "text/plain; charset=utf-8" }).end(text);
}

function fixMarker(id, moved = null) {
  if (moved?.id === id) return moved;
  return state.markers.find(marker => marker.id === id && marker.source === "manual");
}

const kindOrder = { sid: 0, star: 1, approach: 2 };

function usedBy(fixId) {
  const users = state.procedures.filter(procedure => procedure.points.some(point => point.fixId === fixId))
    .map(({ kind, id, name }) => ({ kind, id, name }));
  for (const approach of state.approaches) {
    if (approach.gates.some(item => item.fixId === fixId)) users.push({ kind: "approach", id: approach.id, name: approach.name });
  }
  return users.sort((a, b) => kindOrder[a.kind] - kindOrder[b.kind]);
}

function resolvedProcedure(procedure, moved = null) {
  return { ...procedure, points: procedure.points.map(point => {
    const fix = fixMarker(point.fixId, moved);
    return { ...point, name: fix.label, x: fix.x, y: fix.y, z: fix.z, nominalAltitude: fix.y };
  }) };
}

/** An approach as the server returns it: a fix gate takes its waypoint's X and Z. */
function resolvedApproach(approach, moved = null) {
  return { ...approach, gates: approach.gates.map(item => {
    const fix = item.fixId ? fixMarker(item.fixId, moved) : null;
    return fix ? { ...item, x: fix.x, z: fix.z } : item;
  }) };
}

/** The server refuses a waypoint move that leaves an arc's ends at different distances from its centre. */
function brokenArc(moved) {
  const check = (start, end, leg) => {
    if (leg?.type !== "arc" || !start || !end) return false;
    const first = Math.hypot(start.x - leg.centerX, start.z - leg.centerZ);
    const last = Math.hypot(end.x - leg.centerX, end.z - leg.centerZ);
    return Math.abs(first - last) > arcRadiusTolerance(first);
  };
  for (const procedure of state.procedures) {
    const points = resolvedProcedure(procedure, moved).points;
    const zone = state.zones.find(candidate => candidate.id === procedure.zoneId);
    for (const [index, point] of points.entries()) {
      const start = index ? points[index - 1] : procedure.kind === "sid" ? zone : null;
      if (check(start, point, point.leg)) return `Moving this waypoint would break the ${procedure.kind.toUpperCase()} "${procedure.name}".`;
    }
  }
  for (const approach of state.approaches) {
    const gates = resolvedApproach(approach, moved).gates;
    for (const [index, item] of gates.entries()) {
      if (index && check(gates[index - 1], item, item.leg)) return `Moving this waypoint would break the approach "${approach.name}".`;
    }
  }
  return null;
}

async function readBody(req) {
  const chunks = [];
  for await (const chunk of req) chunks.push(chunk);
  return chunks.length ? JSON.parse(Buffer.concat(chunks)) : null;
}

const nouns = { approaches: "Approach", airfields: "Airfield", procedures: "Procedure", zones: "Landing zone", obstructions: "Obstruction" };

async function serve(req, res) {
  const { pathname, searchParams } = new URL(req.url, "http://localhost");
  if (!pathname.startsWith("/api/")) {
    const file = pathname === "/" ? "index.html" : path.basename(pathname);
    const contentType = { ".html": "text/html", ".js": "text/javascript", ".css": "text/css" }[path.extname(file)];
    if (!contentType) return send(res, 404);
    res.writeHead(200, { "Content-Type": contentType }).end(await readFile(path.join(resources, file)));
    return;
  }
  const write = req.method !== "GET";
  if (req.headers.authorization !== `Bearer fixture-${write ? "manage" : "read"}`) return send(res, 401);
  const base = { schemaVersion: 1, worldId: state.worldId, dimension };
  switch (pathname) {
    case "/api/v1/map": return send(res, 200, { schemaVersion: 1, sampledAt: Date.now(), dimensions: [{ id: dimension,
      center: { x: 0, z: 0 }, tiles: searchParams.get("part") === "terrain" ? tiles : [], markers: [] }] });
    case "/api/v1/markers": return send(res, 200, { ...base, markers: state.markers }, req, true);
    case "/api/v1/zones": return send(res, 200, { ...base, zones: state.zones }, req, true);
    case "/api/v1/obstructions": return send(res, 200, { ...base, obstructions: state.obstructions }, req, true);
    case "/api/v1/approaches": return send(res, 200, { ...base, approaches: state.approaches.map(item => resolvedApproach(item)) }, req, true);
    case "/api/v1/airfields": return send(res, 200, { ...base, airfields: state.airfields }, req, true);
    case "/api/v1/procedures": return send(res, 200, { ...base, procedures: state.procedures.map(item => resolvedProcedure(item)) }, req, true);
    case "/api/v1/fixes": return send(res, 200, { ...base, fixes: state.markers.filter(marker => marker.source === "manual")
      .map(marker => ({ id: marker.id, name: marker.label, category: marker.category, x: marker.x, y: marker.y, z: marker.z,
        usedBy: usedBy(marker.id) })) }, req, true);
  }
  const match = pathname.match(/^\/api\/v1\/(markers|approaches|zones|obstructions|airfields|procedures)\/([\w-]+)$/);
  if (!match || !write) return send(res, 404);
  const [, collection, id] = match;
  const body = await readBody(req);
  state.writes.push({ method: req.method, collection, id, body });
  // A slow server: the answer waits until the test opens the gate that was set when the write arrived.
  const gate = state.writeGate;
  if (gate) await gate.promise;
  if (state.refuseNext) {
    const { status, text } = state.refuseNext;
    state.refuseNext = null;
    return sendText(res, status, text);
  }
  if (req.method !== "PUT") return send(res, 405);
  if (collection === "markers") {
    const row = { id, source: "manual", ...body };
    const problem = brokenArc(row);
    if (problem) return sendText(res, 409, problem);
    state.markers = [...state.markers.filter(item => item.id !== id), row];
    return send(res, 200, row);
  }
  const existing = state[collection].find(item => item.id === id);
  const { expectedRevision, ...fields } = body;
  if ((existing?.revision ?? 0) !== expectedRevision) return sendText(res, 409, `${nouns[collection]} changed. Reload its current revision.`);
  const row = { id, ...(collection === "obstructions" ? { buffer: 4 } : {}), ...fields, revision: expectedRevision + 1 };
  state[collection] = [...state[collection].filter(item => item.id !== id), row];
  if (collection === "approaches") return send(res, 200, resolvedApproach(row));
  if (collection === "procedures") return send(res, 200, { schemaVersion: 1, worldId: state.worldId, ...resolvedProcedure(row) });
  if (collection === "airfields") return send(res, 200, { schemaVersion: 1, worldId: state.worldId, ...row });
  return send(res, 200, row);
}

before(async () => {
  ({ screenPoint } = await import(pathToFileURL(path.join(resources, "camera.js")).href));
  ({ arcRadiusTolerance } = await import(pathToFileURL(path.join(resources, "navigation-geometry.js")).href));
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

/**
 * Opens the map at a linked camera and returns `at(position)`, the page point where the map draws
 * a world position.
 */
async function openMap({ management = true, view = "2d", camera = { x: -10, y: 64, z: 0, zoom: 8 }, yaw = 30, tilt = 54,
  viewport = { width: 1280, height: 860 }, touch = false } = {}) {
  const page = await browser.newPage({ deviceScaleFactor: 1, viewport, ...(touch ? { isMobile: true, hasTouch: true } : {}) });
  const errors = [];
  page.on("pageerror", error => errors.push(error.message));
  const fragment = new URLSearchParams({ key: "fixture-read", ...(management ? { manage: "fixture-manage" } : {}), dim: dimension,
    x: camera.x, y: camera.y, z: camera.z, zoom: camera.zoom, view, ...(view === "3d" ? { yaw, tilt } : {}) });
  await page.goto(origin + "/#" + fragment.toString().replaceAll("%3A", ":"));
  await page.locator("#map-navigation summary").click();
  await expect(page.locator("#waypoints-list")).toContainText("North Pier");
  await expect(page.locator("#viewport")).toHaveAttribute("data-mode", view);
  const box = await page.locator("#map").boundingBox();
  const scene = { mode: view, view: { width: box.width, height: box.height },
    camera: { x: camera.x, y: camera.y, z: camera.z, scale: camera.zoom, azimuth: yaw * degrees, tilt: tilt * degrees } };
  const at = position => {
    const point = screenPoint(scene, position.x, position.z, position.y);
    return { x: box.x + point.x, y: box.y + point.y };
  };
  return { page, errors, at };
}

/** A point `blocks` up from `position` on screen (only in 3D, where height shows). */
function above(at, position, blocks) {
  return at({ ...position, y: position.y + blocks });
}

/** The vertical grip of a selected point or obstruction ceiling: 30 px up its screen vertical. */
function gripOf(at, position) {
  const origin = at(position), up = at({ ...position, y: position.y + 1 });
  const length = Math.hypot(up.x - origin.x, up.y - origin.y);
  return { x: origin.x + (up.x - origin.x) / length * 30, y: origin.y + (up.y - origin.y) / length * 30 };
}

function shift(point, dx, dy) {
  return { x: point.x + dx, y: point.y + dy };
}

/** Waits until the map has drawn what the last change shows, so its items can be hit. */
async function settle(page) {
  await page.evaluate(() => new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve))));
}

async function tap(page, point) {
  await settle(page);
  await page.mouse.click(point.x, point.y);
}

/**
 * A mouse drag from `from` to `to`; `during` runs before the button is released. A pan pauses
 * before the release so it doesn't glide on.
 */
async function drag(page, from, to, { modifiers = [], during } = {}) {
  await settle(page);
  for (const key of modifiers) await page.keyboard.down(key);
  await page.mouse.move(from.x, from.y);
  await page.mouse.down();
  await page.mouse.move(to.x, to.y, { steps: 6 });
  if (during) await during();
  await page.mouse.up();
  for (const key of modifiers.toReversed()) await page.keyboard.up(key);
}

async function writesAfter(count, expected = 1) {
  await expect.poll(() => state.writes.length).toBe(count + expected);
  return state.writes.slice(count);
}

async function cameraX(page) {
  return page.evaluate(() => Number(new URLSearchParams(location.hash.slice(1)).get("x")));
}

/** Counts opaque overlay pixels of one RGB colour, in the whole map or within `area` (page pixels around a point). */
async function countPixels(page, [red, green, blue], area = null) {
  return page.locator("#map").evaluate((canvas, [colour, area]) => {
    const box = canvas.getBoundingClientRect();
    const [x, y, width, height] = area ? [area.x - area.reach - box.left, area.y - area.reach - box.top, area.reach * 2, area.reach * 2]
      : [0, 0, canvas.width, canvas.height];
    const { data } = canvas.getContext("2d").getImageData(Math.round(x), Math.round(y), Math.round(width), Math.round(height));
    let count = 0;
    for (let index = 0; index < data.length; index += 4) {
      if (data[index] === colour[0] && data[index + 1] === colour[1] && data[index + 2] === colour[2] && data[index + 3] === 255) count++;
    }
    return count;
  }, [[red, green, blue], area]);
}

const status = page => page.locator("#map-edit-status .map-edit-title");
const feedback = page => page.locator("#navigation-feedback");

test("a selected waypoint drags on its handle, snaps to blocks or 0.1 with Alt, and saves once on release", { timeout: 60000 }, async () => {
  resetFixture();
  const { page, errors, at } = await openMap();
  try {
    const north = { x: -30, y: 80, z: -20 };
    await tap(page, at(north));
    await expect(status(page)).toHaveText("North Pier · Y 80 · 16 b above ground");
    await expect(page.locator("#waypoint-title")).toHaveText("North Pier");
    await expect.poll(() => countPixels(page, handleColour)).toBeGreaterThan(20);
    // The cursor readout gives X and Z under the pointer and the ground there.
    const ground = at({ x: -60, y: 64, z: 10 });
    await page.mouse.move(ground.x, ground.y);
    await expect(page.locator("#map-edit-readout")).toHaveText("X -60  Z 10 · ground Y 64");
    // 4.7 and 2.4 blocks snap to 5 and 2; the absolute Y stays.
    await drag(page, at(north), at({ x: -25.3, y: 80, z: -17.6 }), { during: async () => {
      await expect(page.locator("#map-edit-readout")).toHaveText("X -25  Y 80  Z -18 · 16 b above ground · Snap 1 b");
      assert.equal(state.writes.length, 0, "nothing saves before the release");
    } });
    let [write] = await writesAfter(0);
    assert.deepEqual(write, { method: "PUT", collection: "markers", id: "north",
      body: { label: "North Pier", category: "dock", dimension, x: -25, y: 80, z: -18 } });
    await expect(feedback(page)).toHaveText("North Pier saved");
    // With Alt, 11 px at 8 px per block moves 1.375 blocks, kept at 0.1.
    const moved = at({ x: -25, y: 80, z: -18 });
    await drag(page, moved, shift(moved, 11, 0), { modifiers: ["Alt"], during: () =>
      expect(page.locator("#map-edit-readout")).toContainText("Free (Alt)") });
    [write] = await writesAfter(1);
    assert.deepEqual([write.body.x, write.body.y, write.body.z], [-23.6, 80, -18]);
    // A drag that starts off the handle pans the map and saves nothing.
    const before = await cameraX(page);
    const empty = at({ x: -60, y: 64, z: 10 });
    await drag(page, empty, shift(empty, 120, 0), { during: () => page.waitForTimeout(250) });
    await expect.poll(() => cameraX(page)).toBeLessThan(before - 10);
    // Escape deselects; then the arrow keys pan as before.
    await page.keyboard.press("Escape");
    await expect(page.locator("#map-edit-status")).toBeHidden();
    const panned = await cameraX(page);
    await page.keyboard.press("ArrowRight");
    await expect.poll(() => cameraX(page)).toBeGreaterThan(panned);
    await page.waitForTimeout(700);
    assert.equal(state.writes.length, 2);
    assert.deepEqual(errors, []);
  } finally { await page.close(); }
});

for (const view of ["2d", "3d"]) {
  test(`in ${view}, an approach gate and a landing zone's radius drag and save with their revisions`, { timeout: 60000 }, async () => {
    resetFixture();
    const { page, errors, at } = await openMap({ view, camera: view === "3d" ? { x: -10, y: 64, z: 0, zoom: 6 } : undefined });
    try {
      await page.getByRole("tab", { name: "Approaches" }).click();
      await page.locator("#approach-select").selectOption("harbor");
      const dock = { x: -12, y: 70, z: -5 };
      await tap(page, at(dock));
      await expect(status(page)).toHaveText("Harbor Arrival · gate 2 (Dock) · Y 70 · 6 b above ground");
      await drag(page, at(dock), at({ x: -9.2, y: 70, z: -4.6 }), { during: () =>
        expect(page.locator("#map-edit-readout")).toHaveText("X -9  Y 70  Z -5 · 6 b above ground · 090° 21 b from Entry · Snap 1 b") });
      let [write] = await writesAfter(0);
      assert.equal(write.collection, "approaches");
      assert.equal(write.body.expectedRevision, 1);
      assert.deepEqual(write.body.gates.map(({ name, x, y, z }) => [name, x, y, z]), [["Entry", -30, 76, -5], ["Dock", -9, 70, -5]]);
      await expect(page.locator("#approach-title")).toHaveText("Harbor Arrival · v2");

      const pad = { x: -8, y: 64, z: -25 };
      await tap(page, at(pad));
      await expect(status(page)).toHaveText("Sky Pad · Y 64 · on the ground");
      await drag(page, at({ ...pad, x: pad.x + 5 }), at({ ...pad, x: pad.x + 8.4 }));
      [write] = await writesAfter(1);
      assert.equal(write.collection, "zones");
      assert.deepEqual(write.body, { name: "Sky Pad", category: "landing_pad", dimension, x: -8, y: 64, z: -25, radius: 8,
        expectedRevision: 1 });
      await expect(page.locator("#zone-description")).toContainText("r 8 b");
      assert.deepEqual(errors, []);
    } finally { await page.close(); }
  });
}

test("Shift+drag and the 3D grips change height, with the height above ground shown", { timeout: 60000 }, async () => {
  resetFixture();
  const north = { x: -30, y: 80, z: -20 };
  let map = await openMap();
  try {
    await tap(map.page, map.at(north));
    // In the overhead map, 32 px up at 8 px per block is 4 blocks; X and Z stay.
    await drag(map.page, map.at(north), shift(map.at(north), 0, -32), { modifiers: ["Shift"] });
    const [write] = await writesAfter(0);
    assert.deepEqual([write.body.x, write.body.y, write.body.z], [-30, 84, -20]);
    await expect(status(map.page)).toHaveText("North Pier · Y 84 · 20 b above ground");
    assert.deepEqual(map.errors, []);
  } finally { await map.page.close(); }

  resetFixture();
  map = await openMap({ view: "3d", camera: { x: -10, y: 64, z: 0, zoom: 6 } });
  const { page, errors, at } = map;
  try {
    await tap(page, at(north));
    await expect(status(page)).toHaveText("North Pier · Y 80 · 16 b above ground");
    const grip = gripOf(at, north);
    const rise = { x: above(at, north, 6).x - at(north).x, y: above(at, north, 6).y - at(north).y };
    await drag(page, grip, shift(grip, rise.x, rise.y), { during: () =>
      expect(page.locator("#map-edit-readout")).toContainText("X -30  Y 86  Z -20 · 22 b above ground") });
    let [write] = await writesAfter(0);
    assert.deepEqual([write.body.x, write.body.y, write.body.z], [-30, 86, -20]);
    await expect(status(page)).toHaveText("North Pier · Y 86 · 22 b above ground");
    // Shift+drag on the point itself works in 3D too, instead of orbiting.
    const top = { ...north, y: 86 };
    const drop = { x: above(at, top, -3).x - at(top).x, y: above(at, top, -3).y - at(top).y };
    await drag(page, at(top), shift(at(top), drop.x, drop.y), { modifiers: ["Shift"] });
    [write] = await writesAfter(1);
    assert.deepEqual([write.body.x, write.body.y, write.body.z], [-30, 83, -20]);
    // An obstruction's ceiling grip raises only its ceiling.
    const tower = { x: -55, y: 100, z: -30 };
    await tap(page, at(tower));
    await expect(status(page)).toHaveText("Tower · Floor Y 60 · Ceiling Y 100 (36 b above ground)");
    const ceiling = gripOf(at, tower);
    const raise = { x: above(at, tower, 10).x - at(tower).x, y: above(at, tower, 10).y - at(tower).y };
    await drag(page, ceiling, shift(ceiling, raise.x, raise.y));
    [write] = await writesAfter(2);
    assert.equal(write.collection, "obstructions");
    assert.deepEqual(write.body, { name: "Tower", dimension, expectedRevision: 1, buffer: 3,
      shape: { type: "cylinder", x: -55, z: -30, radius: 3, minY: 60, maxY: 110 } });
    assert.deepEqual(errors, []);
  } finally { await page.close(); }
});

test("a view-only link selects and inspects but shows no handles and sends nothing", { timeout: 45000 }, async () => {
  resetFixture();
  const { page, errors, at } = await openMap({ management: false });
  try {
    const north = { x: -30, y: 80, z: -20 };
    await tap(page, at(north));
    await expect(status(page)).toHaveText("North Pier · Y 80 · 16 b above ground");
    await expect(page.locator("#map-edit-status .map-edit-hint")).toBeHidden();
    await page.waitForTimeout(200);
    assert.equal(await countPixels(page, handleColour), 0, "no handles are drawn");
    const before = await cameraX(page);
    await drag(page, at(north), shift(at(north), 80, 0), { during: () => page.waitForTimeout(250) });
    await expect.poll(() => cameraX(page)).toBeLessThan(before - 5);
    const panned = await cameraX(page);
    await page.keyboard.press("ArrowRight");
    await expect.poll(() => cameraX(page)).toBeGreaterThan(panned);
    await page.keyboard.press("PageUp");
    await page.keyboard.press("Control+z");
    await page.waitForTimeout(800);
    assert.equal(state.writes.length, 0);
    await page.locator("#map-edit-deselect").click();
    await expect(page.locator("#map-edit-status")).toBeHidden();
    assert.deepEqual(errors, []);
  } finally { await page.close(); }
});

test("arrow keys under a turned 3D camera nudge along the screen and save once when idle", { timeout: 45000 }, async () => {
  resetFixture();
  const { page, errors, at } = await openMap({ view: "3d", camera: { x: -10, y: 64, z: 0, zoom: 6 }, yaw: 120 });
  try {
    const north = { x: -30, y: 80, z: -20 };
    await tap(page, at(north));
    await expect(status(page)).toContainText("North Pier");
    for (let press = 0; press < 3; press++) await page.keyboard.press("ArrowRight");
    await expect(page.locator("#map-edit-readout")).toContainText("Snap 1 b");
    assert.equal(state.writes.length, 0, "nudges wait for the keys to go idle");
    let [write] = await writesAfter(0);
    const moved = { x: write.body.x, y: write.body.y, z: write.body.z };
    assert.equal(Math.abs(moved.x - north.x) + Math.abs(moved.z - north.z), 3, "three one-block nudges along one axis");
    assert.equal(moved.y, 80);
    const from = at(north), to = at(moved);
    assert.ok(to.x - from.x > Math.abs(to.y - from.y), `ArrowRight moves right on screen: ${JSON.stringify([from, to])}`);
    await page.waitForTimeout(700);
    assert.equal(state.writes.length, 1, "three nudges, one save");
    // Page Up raises by 1, Shift+Page Up by 10.
    await page.keyboard.press("PageUp");
    await page.keyboard.press("PageUp");
    await page.keyboard.press("Shift+PageUp");
    [write] = await writesAfter(1);
    assert.deepEqual([write.body.x, write.body.y, write.body.z], [moved.x, 92, moved.z]);
    await page.waitForTimeout(700);
    assert.equal(state.writes.length, 2);
    assert.deepEqual(errors, []);
  } finally { await page.close(); }
});

test("a refused save puts the item back and shows the server's reason", { timeout: 45000 }, async () => {
  resetFixture();
  const { page, errors, at } = await openMap();
  try {
    const pad = { x: -8, y: 64, z: -25 };
    await tap(page, at(pad));
    await expect(status(page)).toContainText("Sky Pad");
    state.refuseNext = { status: 400, text: "radius is too large for this server" };
    await drag(page, at({ ...pad, x: pad.x + 5 }), at({ ...pad, x: pad.x + 12 }));
    await writesAfter(0);
    await expect(feedback(page)).toHaveText("The server rejected these values: radius is too large for this server. Check the fields and try again");
    await expect(page.locator("#zone-description")).toContainText("r 5 b");
    // The radius handle is back where it was: dragging it from there saves a radius from 5.
    await drag(page, at({ ...pad, x: pad.x + 5 }), at({ ...pad, x: pad.x + 7 }));
    let [write] = await writesAfter(1);
    assert.equal(write.body.radius, 7);

    await page.getByRole("tab", { name: "Approaches" }).click();
    await page.locator("#approach-select").selectOption("harbor");
    const dock = { x: -12, y: 70, z: -5 };
    await tap(page, at(dock));
    await expect(status(page)).toContainText("gate 2 (Dock)");
    state.refuseNext = { status: 409, text: "Approach changed. Reload its current revision." };
    await drag(page, at(dock), at({ ...dock, x: -4 }));
    await writesAfter(2);
    await expect(feedback(page)).toHaveText("Approach changed. Reload its current revision.");
    await expect(status(page)).toHaveText("Harbor Arrival · gate 2 (Dock) · Y 70 · 6 b above ground");
    await drag(page, at(dock), at({ ...dock, z: -2 }));
    [write] = await writesAfter(3);
    assert.deepEqual(write.body.gates[1], { ...approaches[0].gates[1], z: -2 }, "the gate moved from where it was saved");
    assert.deepEqual(errors, []);
  } finally { await page.close(); }
});

/** A gate for `state.writeGate`: writes that arrive while it's set wait for `release()`. */
function holdWrites() {
  let release;
  const promise = new Promise(resolve => { release = resolve; });
  return { promise, release };
}

test("edits made while the last save is still on its way are kept, and dropped if that save is refused", { timeout: 60000 }, async () => {
  resetFixture();
  const { page, errors, at } = await openMap();
  const handleNear = position => countPixels(page, handleColour, { ...at(position), reach: 7 });
  const position = async () => {
    const { x, y, z } = state.markers.find(marker => marker.id === "north");
    return [x, y, z];
  };
  try {
    const north = { x: -30, y: 80, z: -20 };
    await tap(page, at(north));
    await expect(status(page)).toContainText("North Pier");

    // 1. Presses straight after a drag all count, and the drag's answer doesn't move the waypoint back under them.
    let gate = state.writeGate = holdWrites();
    await drag(page, at(north), shift(at(north), 0, -16), { modifiers: ["Shift"] });
    await writesAfter(0);
    for (let press = 0; press < 3; press++) await page.keyboard.press("ArrowRight");
    await expect(page.locator("#map-edit-readout")).toContainText("X -27  Y 82  Z -20");
    // The presses' own save is held too, so only the editor can keep the handle on them.
    const next = state.writeGate = holdWrites();
    gate.release();
    await expect(feedback(page)).toHaveText("North Pier saved");
    const pressed = { x: -27, y: 82, z: -20 };
    await expect.poll(() => handleNear(pressed)).toBeGreaterThan(0);
    assert.equal(await handleNear({ x: -30, y: 82, z: -20 }), 0, "the handle stays on the presses");
    let [write] = await writesAfter(1);
    assert.deepEqual([state.writes[0].body.x, state.writes[0].body.y, state.writes[0].body.z], [-30, 82, -20]);
    assert.deepEqual([write.body.x, write.body.y, write.body.z], [-27, 82, -20], "the presses saved from the dragged height");
    state.writeGate = null;
    next.release();
    await expect.poll(position).toEqual([-27, 82, -20]);

    // 2. Presses already waiting behind a save stay shown when that save is answered, until their own save lands.
    gate = state.writeGate = holdWrites();
    await drag(page, at(pressed), shift(at(pressed), 0, -16), { modifiers: ["Shift"] });
    await writesAfter(2);
    await page.keyboard.press("Shift+ArrowRight");
    await page.waitForTimeout(900);
    const second = state.writeGate = holdWrites();
    gate.release();
    [write] = await writesAfter(3);
    assert.deepEqual([write.body.x, write.body.y, write.body.z], [-17, 84, -20]);
    const queued = { x: -17, y: 84, z: -20 };
    await expect.poll(() => handleNear(queued)).toBeGreaterThan(0);
    assert.equal(await handleNear({ x: -27, y: 84, z: -20 }), 0, "the answered save doesn't pull the handle back");
    state.writeGate = null;
    second.release();
    await expect.poll(position).toEqual([-17, 84, -20]);

    // 3. A refused drag takes back presses that hadn't gone idle yet.
    const reason = "Moving this waypoint would break the approach \"Harbor Arrival\".";
    gate = state.writeGate = holdWrites();
    state.refuseNext = { status: 409, text: reason };
    await drag(page, at(queued), shift(at(queued), 0, -16), { modifiers: ["Shift"] });
    await writesAfter(4);
    await page.keyboard.press("ArrowLeft");
    state.writeGate = null;
    gate.release();
    await expect(feedback(page)).toHaveText(reason);
    await expect(status(page)).toHaveText("North Pier · Y 84 · 20 b above ground");
    await page.waitForTimeout(900);
    assert.equal(state.writes.length, 5, "nothing is saved from the refused position");

    // 4. A refused drag also cancels presses already waiting to be saved behind it.
    gate = state.writeGate = holdWrites();
    state.refuseNext = { status: 409, text: reason };
    await drag(page, at(queued), shift(at(queued), 0, -16), { modifiers: ["Shift"] });
    await writesAfter(5);
    await page.keyboard.press("ArrowLeft");
    await page.waitForTimeout(900);
    state.writeGate = null;
    gate.release();
    await expect(feedback(page)).toHaveText(reason);
    await page.waitForTimeout(900);
    assert.equal(state.writes.length, 6, "the waiting presses are skipped");
    assert.deepEqual(await position(), [-17, 84, -20]);
    await expect.poll(() => handleNear(queued)).toBeGreaterThan(0);
    assert.deepEqual(errors, []);
  } finally { await page.close(); }
});

test("undo and redo save the previous state, and undo is refused once someone else saved the item", { timeout: 60000 }, async () => {
  resetFixture();
  const { page, errors, at } = await openMap();
  try {
    const pad = { x: -8, y: 64, z: -25 };
    await tap(page, at(pad));
    await expect(status(page)).toHaveText("Sky Pad · Y 64 · on the ground");
    // Dragged east of X 0, the zone's surface follows the ground up to Y 70.
    await drag(page, at(pad), at({ x: 2, y: 64, z: -25 }));
    let [write] = await writesAfter(0);
    assert.deepEqual([write.body.x, write.body.y, write.body.z, write.body.expectedRevision], [2, 70, -25, 1]);
    await expect(status(page)).toHaveText("Sky Pad · Y 70 · on the ground");
    await page.keyboard.press("Control+z");
    [write] = await writesAfter(1);
    assert.deepEqual([write.body.x, write.body.y, write.body.z, write.body.expectedRevision], [-8, 64, -25, 2]);
    await expect(feedback(page)).toHaveText("Undid the change to Sky Pad");
    await page.keyboard.press("Control+Shift+z");
    [write] = await writesAfter(2);
    assert.deepEqual([write.body.x, write.body.y, write.body.z, write.body.expectedRevision], [2, 70, -25, 3]);
    await page.keyboard.press("Control+z");
    [write] = await writesAfter(3);
    assert.equal(write.body.expectedRevision, 4);
    // Someone else saves the zone; once this browser has loaded it, redo is refused and nothing is sent.
    const zone = state.zones.find(item => item.id === "pad-zone");
    Object.assign(zone, { name: "Sky Pad East", revision: zone.revision + 1 });
    await expect(status(page)).toContainText("Sky Pad East", { timeout: 8000 });
    await page.keyboard.press("Control+y");
    await expect(feedback(page)).toHaveText("Sky Pad changed since this edit, probably saved by someone else. Redo was refused so their change stays");
    // A waypoint has no revision: its saved content stands in.
    const north = { x: -30, y: 80, z: -20 };
    await tap(page, at(north));
    await page.keyboard.press("PageDown");
    [write] = await writesAfter(4);
    assert.equal(write.body.y, 79);
    state.markers.find(marker => marker.id === "north").x = -31;
    await expect(page.locator("#waypoint-description")).toContainText("-31", { timeout: 8000 });
    await page.keyboard.press("Control+z");
    await expect(feedback(page)).toHaveText("North Pier changed since this edit, probably saved by someone else. Undo was refused so their change stays");
    await page.waitForTimeout(600);
    assert.equal(state.writes.length, 5);
    assert.deepEqual(errors, []);
  } finally { await page.close(); }
});

test("a fix ending one arc slides on its circle, and one between two centres moves only up and down", { timeout: 45000 }, async () => {
  resetFixture();
  const { page, errors, at } = await openMap();
  try {
    const alpha = { x: -40, y: 90, z: 0 };
    await tap(page, at(alpha));
    await expect(status(page)).toHaveText("ALPHA · Y 90 · 26 b above ground");
    await expect(page.locator("#map-edit-status .map-edit-hint")).toContainText("Fix for North One (SID)");
    await drag(page, at(alpha), at({ x: -37, y: 90, z: 6 }), { during: () =>
      expect(page.locator("#map-edit-readout")).toContainText("On the arc's circle") });
    const [write] = await writesAfter(0);
    assert.equal(write.collection, "markers");
    const { x, y, z } = write.body;
    assert.ok(Math.abs(Math.hypot(x + 20, z) - 20) <= .001, `on the circle: ${x}, ${z}`);
    assert.ok([x, z].every(value => Math.abs(value * 1000 - Math.round(value * 1000)) < 1e-6), `0.001 block: ${x}, ${z}`);
    assert.equal(y, 90);
    await expect(feedback(page)).toHaveText("ALPHA saved");

    const bravo = { x: -20, y: 100, z: 20 };
    await tap(page, at(bravo));
    await expect(page.locator("#map-edit-status .map-edit-hint")).toContainText(
      "Up and down only: it starts or ends arcs around 2 different centres (North One (SID), Pad Arrival (STAR))");
    await drag(page, at(bravo), at({ x: -10, y: 100, z: 20 }));
    await expect(feedback(page)).toContainText("Up and down only");
    await page.keyboard.press("ArrowLeft");
    await page.waitForTimeout(700);
    assert.equal(state.writes.length, 1, "sideways moves send nothing");
    await drag(page, at(bravo), shift(at(bravo), 0, -16), { modifiers: ["Shift"] });
    const [lift] = await writesAfter(1);
    assert.deepEqual([lift.body.x, lift.body.y, lift.body.z], [-20, 102, 20]);
    assert.deepEqual(errors, []);
  } finally { await page.close(); }
});

test("a fix gate's horizontal handle moves its waypoint and its vertical handle the gate's own height", { timeout: 45000 }, async () => {
  resetFixture();
  const { page, errors, at } = await openMap();
  try {
    await page.getByRole("tab", { name: "Approaches" }).click();
    await page.locator("#approach-select").selectOption("pad-final");
    const join = { x: -50, y: 76, z: -10 };
    await tap(page, at(join));
    await expect(status(page)).toHaveText("Pad Final · gate 1 (Join) · Y 76 · 12 b above ground");
    await expect(page.locator("#map-edit-status .map-edit-hint")).toContainText("Moves fix DELTA, used by Pad Final (approach)");
    await drag(page, at(join), at({ x: -46, y: 76, z: -7 }), { during: () =>
      expect(page.locator("#map-edit-readout")).toContainText("Moves fix DELTA, used by Pad Final (approach) · X -46  Y 75  Z -7") });
    let [write] = await writesAfter(0);
    assert.deepEqual(write, { method: "PUT", collection: "markers", id: "delta",
      body: { label: "DELTA", category: "waypoint", dimension, x: -46, y: 75, z: -7 } });
    const moved = { x: -46, y: 76, z: -7 };
    await drag(page, at(moved), shift(at(moved), 0, -24), { modifiers: ["Shift"] });
    [write] = await writesAfter(1);
    assert.equal(write.collection, "approaches");
    assert.equal(write.body.expectedRevision, 1);
    assert.deepEqual(write.body.gates[0], { ...approaches[1].gates[0], x: -46, y: 79, z: -7 });
    assert.deepEqual(errors, []);
  } finally { await page.close(); }
});

test("an open airfield form ticks zones from the map, and an edited gate or SID point takes a clicked waypoint as its fix",
  { timeout: 60000 }, async () => {
    resetFixture();
    const { page, errors, at } = await openMap();
    try {
      await page.getByRole("tab", { name: "Airfields" }).click();
      await page.locator("#airfield-list").getByRole("button", { name: /Skyport/ }).click();
      await page.locator("#airfield-edit").click();
      const zoneOption = name => page.locator("#airfield-zone-options label", { hasText: name }).locator("input");
      await expect(zoneOption("Dock Ring")).toBeChecked();
      await tap(page, at({ x: -8, y: 64, z: -25 }));
      await expect(zoneOption("Sky Pad")).toBeChecked();
      await expect(feedback(page)).toHaveText("Sky Pad added to the airfield");
      await tap(page, at({ x: 10, y: 70, z: 25 }));
      await expect(feedback(page)).toHaveText("Far Field belongs to Harbor Field");
      await expect(zoneOption("Far Field")).not.toBeChecked();
      await page.locator("#airfield-form").getByRole("button", { name: /Save/ }).click();
      let [write] = await writesAfter(0);
      assert.deepEqual(write.body.landingZoneIds, ["dock-zone", "pad-zone"]);

      await page.getByRole("tab", { name: "Approaches" }).click();
      await page.locator("#approach-select").selectOption("harbor");
      await page.locator("#approach-edit").click();
      const dock = { x: -12, y: 70, z: -5 };
      await tap(page, at(dock));
      await expect(page.locator("#approach-form").getByLabel("Gate name")).toHaveValue("Dock");
      const north = { x: -30, y: 80, z: -20 };
      await tap(page, at(north));
      await expect(page.locator("#gate-fix")).toHaveValue("north");
      await expect(feedback(page)).toHaveText("Gate 2 follows fix North Pier");
      await page.locator("#approach-form").getByRole("button", { name: "Save approach" }).click();
      [write] = await writesAfter(1);
      assert.deepEqual(write.body.gates[1], { ...approaches[0].gates[1], fixId: "north", x: -30, z: -20 });

      await page.getByRole("tab", { name: "Airfields" }).click();
      await page.locator("#airfield-list").getByRole("button", { name: /Skyport/ }).click();
      await page.locator("#airfield-stars").getByRole("button", { name: /Pad Arrival/ }).click();
      await page.locator("#procedure-edit").click();
      await page.locator("#procedure-point-list").getByRole("button", { name: /CHARLIE/ }).click();
      await tap(page, at({ x: -50, y: 75, z: -10 }));
      await expect(page.locator("#procedure-fix")).toHaveValue("delta");
      await expect(feedback(page)).toHaveText("Point 1 uses fix DELTA");
      assert.equal(state.writes.length, 2);
      assert.deepEqual(errors, []);
    } finally { await page.close(); }
  });

test("with a form open, handles and keys change its draft, undo steps through it, and the form's Save keeps it",
  { timeout: 60000 }, async () => {
    resetFixture();
    const { page, errors, at } = await openMap();
    try {
      const north = { x: -30, y: 80, z: -20 };
      await tap(page, at(north));
      await page.locator("#waypoint-edit").click();
      const form = page.locator("#waypoint-form");
      await expect(form.getByLabel("X", { exact: true })).toHaveValue("-30");
      await drag(page, at(north), at({ ...north, x: -28 }));
      await expect(form.getByLabel("X", { exact: true })).toHaveValue("-28");
      await expect(page.locator("#map-edit-status .map-edit-hint")).toContainText("Save it to keep the change");
      await page.keyboard.press("Control+z");
      await expect(form.getByLabel("X", { exact: true })).toHaveValue("-30");
      await page.keyboard.press("Control+Shift+z");
      await expect(form.getByLabel("X", { exact: true })).toHaveValue("-28");
      await page.keyboard.press("PageUp");
      await expect(form.getByLabel("Y", { exact: true })).toHaveValue("81");
      await page.waitForTimeout(800);
      assert.equal(state.writes.length, 0, "a draft saves only with the form");
      await form.getByRole("button", { name: "Save", exact: true }).click();
      let [write] = await writesAfter(0);
      assert.deepEqual([write.collection, write.body.x, write.body.y, write.body.z], ["markers", -28, 81, -20]);

      const pad = { x: -8, y: 64, z: -25 };
      await tap(page, at(pad));
      await page.locator("#zone-edit").click();
      const zoneForm = page.locator("#zone-form");
      await drag(page, at({ ...pad, x: pad.x + 5 }), at({ ...pad, x: pad.x + 7 }));
      await expect(zoneForm.getByLabel("Radius (b)")).toHaveValue("7");
      assert.equal(state.writes.length, 1);
      await zoneForm.getByRole("button", { name: "Save zone" }).click();
      [write] = await writesAfter(1);
      assert.deepEqual([write.collection, write.body.radius, write.body.expectedRevision], ["zones", 7, 1]);
      assert.deepEqual(errors, []);
    } finally { await page.close(); }
  });

test("the selected airfield's landing zones are drawn emphasised", { timeout: 45000 }, async () => {
  resetFixture();
  const { page, errors, at } = await openMap();
  try {
    const zoneColour = [133, 201, 255];
    const dock = { ...at({ x: -45, y: 64, z: 25 }), reach: 40 };
    const pad = { ...at({ x: -8, y: 64, z: -25 }), reach: 46 };
    await settle(page);
    const before = [await countPixels(page, zoneColour, dock), await countPixels(page, zoneColour, pad)];
    await page.getByRole("tab", { name: "Airfields" }).click();
    await page.locator("#airfield-list").getByRole("button", { name: /Skyport/ }).click();
    await settle(page);
    const after = [await countPixels(page, zoneColour, dock), await countPixels(page, zoneColour, pad)];
    assert.ok(after[0] > before[0] * 1.2, `Skyport's Dock Ring is emphasised: ${before[0]} → ${after[0]}`);
    assert.equal(after[1], before[1], "Sky Pad, at no airfield, is drawn as before");
    assert.deepEqual(errors, []);
  } finally { await page.close(); }
});

test("an idle map with a selected item requests no frames from the editor or navigation", { timeout: 45000 }, async () => {
  resetFixture();
  const { page, errors, at } = await openMap();
  try {
    const north = { x: -30, y: 80, z: -20 };
    await tap(page, at(north));
    await expect.poll(() => countPixels(page, handleColour)).toBeGreaterThan(20);
    await page.mouse.move(5, 5);
    await page.evaluate(() => {
      window.__frames = [];
      const request = window.requestAnimationFrame.bind(window);
      window.requestAnimationFrame = callback => {
        const stack = new Error().stack;
        return request(time => {
          window.__frames.push(stack);
          callback(time);
        });
      };
    });
    await page.waitForTimeout(800);
    const matches = state.listMatches;
    const frames = await page.evaluate(() => window.__frames.length);
    await page.waitForTimeout(3500);
    assert.ok(state.listMatches > matches, "the lists were revalidated while idle");
    const idle = await page.evaluate(start => window.__frames.slice(start), frames);
    const editing = /(navigation|airfields-panel|procedure-editor|procedure-draw|map-edit|map-editor)\.js/;
    assert.deepEqual(idle.filter(stack => editing.test(stack)), [], "an idle map with a selection must not redraw");
    assert.equal(state.writes.length, 0);
    assert.deepEqual(errors, []);
  } finally { await page.close(); }
});

test("on a 390×844 phone, a finger drags the handle, pans elsewhere, and a pinch on the handle zooms", { timeout: 60000 }, async () => {
  resetFixture();
  const { page, errors, at } = await openMap({ viewport: { width: 390, height: 844 }, touch: true,
    camera: { x: -30, y: 64, z: 0, zoom: 6 } });
  try {
    const touch = await page.context().newCDPSession(page);
    const fingers = async (type, points) => touch.send("Input.dispatchTouchEvent", { type,
      touchPoints: points.map((point, id) => ({ x: point.x, y: point.y, id })) });
    const swipe = async (from, to, steps = 6) => {
      await fingers("touchStart", [from]);
      for (let step = 1; step <= steps; step++) {
        await fingers("touchMove", [{ x: from.x + (to.x - from.x) * step / steps, y: from.y + (to.y - from.y) * step / steps }]);
      }
      await fingers("touchEnd", []);
    };
    const north = { x: -30, y: 80, z: -20 };
    const panel = await page.locator(".navigation-panel").boundingBox();
    assert.ok(at(north).y < panel.y, "the waypoint is above the drawer");
    await settle(page);
    await page.touchscreen.tap(at(north).x, at(north).y);
    await expect(status(page)).toHaveText("North Pier · Y 80 · 16 b above ground");
    const card = await page.locator("#map-edit-status").boundingBox();
    assert.ok(card.x >= 0 && card.x + card.width <= 390, JSON.stringify(card));
    // A finger starting 18 px from the point still takes the handle.
    await swipe(shift(at(north), 18, 0), shift(at(north), 18 + 30, 0));
    const [write] = await writesAfter(0);
    assert.deepEqual([write.body.x, write.body.y, write.body.z], [-25, 80, -20]);
    // Two fingers that start on the handle pinch the map instead of moving the waypoint.
    const zoom = () => page.evaluate(() => Number(new URLSearchParams(location.hash.slice(1)).get("zoom")));
    const scale = await zoom();
    const pivot = at({ x: -25, y: 80, z: -20 });
    await fingers("touchStart", [pivot]);
    await fingers("touchStart", [pivot, shift(pivot, 40, 40)]);
    for (let step = 1; step <= 6; step++) await fingers("touchMove", [shift(pivot, -step * 8, -step * 8), shift(pivot, 40 + step * 8, 40 + step * 8)]);
    await fingers("touchEnd", []);
    await expect.poll(zoom).toBeGreaterThan(scale * 1.2);
    // Elsewhere, away from the handle, a finger pans.
    const before = await cameraX(page);
    const empty = { x: 360, y: Math.min(panel.y - 30, pivot.y + 60) };
    await swipe(empty, shift(empty, -60, 0));
    await expect.poll(() => cameraX(page)).toBeGreaterThan(before);
    await page.waitForTimeout(700);
    assert.equal(state.writes.length, 1, "the pinch and the pan saved nothing");
    await page.locator("#map-edit-deselect").tap();
    await expect(page.locator("#map-edit-status")).toBeHidden();
    assert.deepEqual(errors, []);
  } finally { await page.close(); }
});
