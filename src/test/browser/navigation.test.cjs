const assert = require("node:assert/strict");
const { createServer } = require("node:http");
const { readFile } = require("node:fs/promises");
const path = require("node:path");
const { createHash } = require("node:crypto");
const { after, before, test } = require("node:test");
const { chromium, expect } = require("playwright/test");

const resources = path.join(__dirname, "../../main/resources/observatory-map");
const dimension = "minecraft:overworld";
const shipId = "d7717063-c35d-412e-ba92-b089924f0f48";
const ship = { kind: "aeronautics", id: "sable:" + shipId, label: "Cloud Ferry", x: -12, y: 68, z: -4 };
const initialApproach = { id: "harbor", name: "Harbor Arrival", dimension, revision: 1, gates: [
  { name: "Entry", x: -10, y: 71, z: 8, headingDegrees: 90, horizontalTolerance: 4, verticalTolerance: 2, headingToleranceDegrees: 15 },
  { name: "Dock", x: 10, y: 65, z: 8, headingDegrees: 90, horizontalTolerance: 2, verticalTolerance: 1, headingToleranceDegrees: 10, maxSpeed: 1 }
] };
// An approach created through the API with an arc around its landing zone, which the editor must keep.
const hookApproach = { id: "hook", name: "Hook Arrival", dimension, revision: 4, landingZoneId: "dock-zone", gates: [
  { name: "North", x: -10, y: 70, z: -10, headingDegrees: 90, horizontalTolerance: 3, verticalTolerance: 2, headingToleranceDegrees: 15 },
  { name: "Wrap", x: 10, y: 66, z: 10, headingDegrees: 0, horizontalTolerance: 2, verticalTolerance: 1, headingToleranceDegrees: 10,
    leg: { type: "arc", turn: "left", centerX: -10, centerZ: 10 } }
] };
const dockZone = { id: "dock-zone", name: "Dock Ring", category: "dock", dimension, revision: 2, x: -10, y: 64, z: 10, radius: 4 };
const tower = { id: "tower", name: "Tower", dimension, revision: 1, buffer: 3,
  shape: { type: "cylinder", x: 6, z: -8, radius: 2, minY: 60, maxY: 100 } };
const rgb = Buffer.alloc(16 * 16 * 3);
const height = Buffer.alloc(16 * 16 * 2);
for (let cell = 0; cell < 256; cell++) {
  rgb.set([72, 98, 74], cell * 3);
  height.writeInt16LE(64, cell * 2);
}
const tiles = [-1, 0].flatMap(x => [-1, 0].map(z => ({ x, z, rgb: rgb.toString("base64"), height: height.toString("base64") })));
let browser;
let server;
let origin;
let state;

function resetFixture() {
  state = { run: "first-run", worldId: "demo-save", active: true,
    markers: [{ id: "north", source: "manual", label: "North Pier", category: "dock", dimension, x: 7, y: 65, z: -7 },
      { id: "ferry", source: "fixture", label: "Beacon", category: "contact", dimension, x: 8, y: 65, z: -6, expiresAt: Date.now() + 60_000 }],
    approaches: [initialApproach], zones: [], obstructions: [], conflicts: null, flight: null,
    writes: [], guideQueries: [], hazardQueries: 0, listMatches: 0 };
}

/**
 * A synthetic airship circling clockwise around the origin while it climbs, computed from the
 * time of each request: a right turn of `rate` radians per second at `radius` blocks. Parking
 * freezes it where it is with no velocity.
 */
function flightState(now = Date.now()) {
  const { start, radius, rate, climb, parkedAt } = state.flight;
  const t = ((parkedAt ?? now) - start) / 1000;
  const angle = rate * t;
  const position = { x: radius * Math.sin(angle), y: 70 + climb * t, z: -radius * Math.cos(angle) };
  const parked = parkedAt != null;
  const velocity = parked ? { x: 0, y: 0, z: 0 }
    : { x: radius * rate * Math.cos(angle), y: climb, z: radius * rate * Math.sin(angle) };
  // The bow points along the course; Minecraft yaw is the compass heading minus 180°.
  const heading = (angle + Math.PI / 2) * 180 / Math.PI;
  return { position, linearVelocity: velocity, headingDegrees: heading - 180 };
}

/** The fixture's predicted conflicts; a moving craft enters each one along its current velocity. */
function conflicts() {
  const telemetry = liveTelemetry();
  return (state.conflicts ?? []).map(conflict => {
    if (conflict.inside || !telemetry?.position || !telemetry.linearVelocity) return conflict;
    const { position: p, linearVelocity: v } = telemetry;
    const t = conflict.secondsToEntry;
    return { ...conflict, entry: { x: p.x + v.x * t, y: p.y + v.y * t, z: p.z + v.z * t } };
  });
}

function liveTelemetry() {
  return state.flight ? flightState() : state.airshipTelemetry;
}

function sendText(res, status, text) {
  res.setHeader("X-Observatory-Run", state.run);
  res.writeHead(status, { "Content-Type": "text/plain; charset=utf-8" }).end(text);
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

async function serve(req, res) {
  const { pathname, searchParams } = new URL(req.url, "http://localhost");
  if (!pathname.startsWith("/api/")) {
    const file = pathname === "/" ? "index.html" : path.basename(pathname);
    const contentType = { ".html": "text/html", ".js": "text/javascript", ".css": "text/css" }[path.extname(file)];
    if (!contentType) return send(res, 404);
    res.writeHead(200, { "Content-Type": contentType }).end(await readFile(path.join(resources, file)));
    return;
  }
  if (!state.active) return send(res, 503);
  const write = req.method !== "GET";
  if (req.headers.authorization !== `Bearer fixture-${write ? "manage" : "read"}`) return send(res, 401);
  const base = { schemaVersion: 1, worldId: state.worldId, dimension };
  if (pathname === "/api/v1/map") {
    const part = searchParams.get("part");
    const telemetry = liveTelemetry();
    const moving = telemetry ? { ...ship, ...telemetry.position } : ship;
    return send(res, 200, { schemaVersion: 1, sampledAt: Date.now(), dimensions: [{ id: dimension,
      center: { x: 0, z: 0 }, tiles: part === "terrain" ? tiles : [], markers: part === "markers" ? [moving] : [] }] });
  }
  if (pathname === "/api/v1/airships" && liveTelemetry()) return send(res, 200, {
    schemaVersion: 1, availability: "available", sampledAt: Date.now(),
    airships: [{ id: shipId, dimension, ...liveTelemetry() }]
  });
  const hazards = pathname.match(/^\/api\/v1\/airships\/([\w-]+)\/hazards$/);
  if (hazards) {
    state.hazardQueries++;
    return send(res, 200, { ...base, status: "ready", airshipId: hazards[1], lookaheadSeconds: 15,
      position: liveTelemetry()?.position ?? ship, conflicts: conflicts(), conflictsTruncated: false });
  }
  if (pathname === "/api/v1/zones") return send(res, 200, { ...base, zones: state.zones }, req, true);
  if (pathname === "/api/v1/obstructions") return send(res, 200, { ...base, obstructions: state.obstructions }, req, true);
  if (pathname === "/api/v1/markers") return send(res, 200, { ...base, markers: state.markers }, req, true);
  if (pathname === "/api/v1/approaches") return send(res, 200, { ...base, approaches: state.approaches }, req, true);
  if (pathname === "/api/v1/approaches/draft") {
    return send(res, 200, { ...base, name: "Recent arrival", gates: initialApproach.gates, inferredHeadings: true });
  }
  const match = pathname.match(/^\/api\/v1\/(markers|approaches|zones|obstructions)\/([\w-]+)(\/guidance)?$/);
  if (!match) return send(res, 404);
  const [, collection, id, guidance] = match;
  if (guidance) {
    const route = state.approaches.find(approach => approach.id === id);
    const gateIndex = Number(searchParams.get("gate"));
    state.guideQueries.push(Object.fromEntries(searchParams));
    const position = liveTelemetry()?.position ?? { x: ship.x, y: ship.y, z: ship.z };
    return send(res, 200, { ...base, approachId: id, revision: route.revision, gateIndex, airshipId: shipId, status: "ready",
      crossTrack: 4, altitudeError: 3, verticalPathError: -2, headingErrorDegrees: 12, courseDegrees: 90, noseHeadingDegrees: 78,
      groundTrackDegrees: 83, currentSpeed: 3.5, distanceToGate: 14, position, legType: gateIndex ? "straight" : "entry",
      desiredTrackDegrees: 90, lookaheadSeconds: 15, conflicts: conflicts(), conflictsTruncated: false });
  }
  const chunks = [];
  for await (const chunk of req) chunks.push(chunk);
  const body = chunks.length ? JSON.parse(Buffer.concat(chunks)) : null;
  state.writes.push({ method: req.method, collection, id, body, query: Object.fromEntries(searchParams) });
  if (req.method === "DELETE") {
    if (collection === "zones" && state.approaches.some(approach => approach.landingZoneId === id)) {
      return sendText(res, 409, "An approach uses this landing zone.");
    }
    const source = searchParams.get("source") ?? "manual";
    state[collection] = state[collection].filter(item => item.id !== id || collection === "markers" && item.source !== source);
    return send(res, 204);
  }
  if (req.method !== "PUT") return send(res, 405);
  const { expectedRevision, ...fields } = body;
  if (collection === "approaches" && fields.landingZoneId && !state.zones.some(zone => zone.id === fields.landingZoneId)) {
    return sendText(res, 409, "The landing zone does not exist in this dimension.");
  }
  const defaults = collection === "obstructions" ? { buffer: 4 } : {};
  const row = collection === "markers" ? { id, source: "manual", ...fields }
    : { id, revision: expectedRevision + 1, ...defaults, ...fields };
  state[collection] = [...state[collection].filter(item => item.id !== id), row];
  return send(res, 200, row);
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

async function openMap(options, management) {
  const page = await browser.newPage(options);
  const errors = [];
  page.on("pageerror", error => errors.push(error.message));
  await page.goto(origin + "/#key=fixture-read" + (management ? "&manage=fixture-manage" : ""));
  await page.locator("#map-navigation summary").click();
  await expect(page.locator("#waypoints-list")).toContainText("North Pier");
  return { page, errors };
}

async function approachTab(page) { await page.getByRole("tab", { name: "Approaches" }).click(); }

async function countRoutePixels(page) {
  return page.locator("#map").evaluate(canvas => {
    const { data } = canvas.getContext("2d").getImageData(0, 0, canvas.width, canvas.height);
    let count = 0;
    for (let index = 0; index < data.length; index += 4) {
      if (data[index] === 128 && data[index + 1] === 230 && data[index + 2] === 204 && data[index + 3] === 255) count++;
    }
    return count;
  });
}

test("read-only map shows the route and altitude profile in overhead and tilted views", async () => {
  resetFixture();
  const { page, errors } = await openMap({ viewport: { width: 1260, height: 840 } }, false);
  try {
    await expect(page.locator("#waypoint-new")).toBeDisabled();
    await page.locator("#waypoints-list").getByRole("button", { name: /North Pier/ }).click();
    await expect(page.locator("#waypoint-edit")).toBeDisabled();
    await approachTab(page);
    await page.locator("#approach-select").selectOption("harbor");
    await expect(page.locator("#approach-new")).toBeDisabled();
    await expect(page.locator("#approach-edit")).toBeHidden();
    await expect(page.locator("#profile-chart")).toHaveAttribute("aria-label", /Entry, Y 71.*Dock, Y 65/);
    await page.locator("#approach-ship").selectOption(shipId);
    await expect(page.locator("#guidance-metrics")).toContainText("4 b right");
    await expect(page.locator("#guidance-metrics")).toContainText("2 b low");
    await page.locator("#next-gate").click();
    await expect(page.locator("#active-gate")).toHaveValue("1");
    await expect.poll(() => state.guideQueries.at(-1)?.gate).toBe("1");
    await page.locator("#bow-offset").fill("90");
    await expect.poll(() => state.guideQueries.at(-1)?.bowOffsetDegrees).toBe("90");
    for (const view of ["2d", "3d"]) {
      await page.locator("#view-" + view).click();
      await expect(page.locator("#viewport")).toHaveAttribute("data-mode", view);
      await expect.poll(() => countRoutePixels(page)).toBeGreaterThan(6);
    }
    await expect.poll(() => state.listMatches).toBeGreaterThan(0);
    assert.equal(state.writes.length, 0);
    assert.deepEqual(errors, []);
  } finally { await page.close(); }
});

test("managed mobile map creates, edits, and deletes waypoints and approaches", async () => {
  resetFixture();
  const { page, errors } = await openMap({ viewport: { width: 390, height: 844 }, isMobile: true, hasTouch: true }, true);
  try {
    const panel = page.locator(".navigation-panel");
    const box = await panel.boundingBox();
    assert.ok(box.x >= 0 && box.x + box.width <= 390 && box.y >= 0 && box.y + box.height <= 844);
    await page.locator("#waypoint-new").click();
    await expect(page.locator("#navigation-placement")).toBeVisible();
    await page.touchscreen.tap(115, 260);
    await expect(page.locator("#navigation-placement")).toBeHidden();
    const waypoint = page.locator("#waypoint-form");
    await waypoint.getByLabel("Name").fill("East Landing");
    await waypoint.getByLabel("Category").selectOption("landing_pad");
    await waypoint.getByRole("button", { name: "Save", exact: true }).click();
    await expect(page.locator("#waypoint-title")).toHaveText("East Landing");
    assert.ok(Number.isFinite(state.writes[0].body.y));
    await page.locator("#waypoint-edit").click();
    await waypoint.getByLabel("Y", { exact: true }).fill("75");
    await waypoint.getByRole("button", { name: "Save", exact: true }).click();
    await expect(page.locator("#waypoint-description")).toContainText("75");
    await page.locator("#waypoint-edit").click();
    await page.locator("#waypoint-delete").click();
    await page.getByRole("dialog").getByRole("button", { name: "Delete" }).click();
    await expect(page.locator("#navigation-feedback")).toHaveText("Waypoint deleted");
    await expect(page.locator("#waypoints-list")).not.toContainText("East Landing");
    await page.locator("#waypoints-list").getByRole("button", { name: /Beacon/ }).click();
    await expect(page.locator("#waypoint-edit")).toBeHidden();
    await page.locator("#waypoint-remove-external").click();
    await page.getByRole("dialog").getByRole("button", { name: "Delete" }).click();
    await expect(page.locator("#waypoints-list")).not.toContainText("Beacon");
    assert.equal(state.writes.at(-1).query.source, "fixture");
    await approachTab(page);
    await page.locator("#approach-new").click();
    await page.touchscreen.tap(112, 228);
    const form = page.locator("#approach-form");
    await form.getByLabel("Approach name").fill("West Passage");
    await expect(form.getByRole("button", { name: "Save approach" })).toBeDisabled();
    await page.locator("#gate-add").click();
    await page.touchscreen.tap(135, 249);
    await form.getByLabel("Gate name").fill("Final");
    await form.getByLabel("Nose (°)", { exact: true }).fill("95");
    await form.getByRole("button", { name: "Save approach" }).click();
    await expect(page.locator("#approach-title")).toContainText("West Passage");
    assert.equal(state.writes.at(-1).body.gates[1].headingDegrees, 95);
    await page.locator("#approach-edit").click();
    await form.getByLabel("Approach name").fill("West Passage II");
    await form.getByRole("button", { name: "Save approach" }).click();
    await expect(page.locator("#approach-title")).toHaveText("West Passage II · v2");
    assert.equal(state.writes.at(-1).body.expectedRevision, 1);
    await page.locator("#approach-edit").click();
    await page.locator("#approach-delete").click();
    await page.getByRole("dialog").getByRole("button", { name: "Delete" }).click();
    await expect(page.locator("#navigation-feedback")).toHaveText("Approach deleted");
    assert.equal(state.writes.at(-1).query.expectedRevision, "2");
    await page.locator("#approach-ship").selectOption(shipId);
    await page.locator("#approach-draft").click();
    await expect(form.getByLabel("Approach name")).toHaveValue("Recent arrival");
    await expect(page.locator("#navigation-feedback")).toContainText("inferred nose headings");
    await form.getByRole("button", { name: "Save approach" }).click();
    await expect(page.locator("#approach-title")).toContainText("Recent arrival");
    assert.deepEqual(errors, []);
  } finally { await page.close(); }
});

test("a connected browser restores navigation only for the same save", async () => {
  resetFixture();
  const { page, errors } = await openMap({ viewport: { width: 1080, height: 720 } }, true);
  try {
    await approachTab(page);
    await page.locator("#approach-select").selectOption("harbor");
    await page.locator("#approach-ship").selectOption(shipId);
    await expect(page.locator("#guidance-metrics")).toBeVisible();
    state.active = false;
    await expect(page.locator("#connection")).toHaveText("World starting");
    await expect(page.locator("#guidance-metrics")).toBeHidden();
    state.run = "second-run";
    state.active = true;
    await expect(page.locator("#connection")).toHaveText("Live");
    await expect(page.locator("#approach-select")).toHaveValue("harbor");
    await expect(page.locator("#guidance-metrics")).toBeVisible();
    state.active = false;
    await expect(page.locator("#connection")).toHaveText("World starting");
    state.run = "third-run";
    state.worldId = "other-save";
    state.markers = [{ ...state.markers[0], label: "Other Pier" }];
    state.approaches = [];
    state.active = true;
    await expect(page.locator("#connection")).toHaveText("Live");
    await expect(page.locator("#altitude-profile")).toBeHidden();
    await expect(page.locator("#approach-select")).toHaveValue("");
    await page.getByRole("tab", { name: "Waypoints" }).click();
    await expect(page.locator("#waypoints-list")).toContainText("Other Pier");
    await expect(page.locator("#waypoints-list")).not.toContainText("North Pier");
    assert.deepEqual(errors, []);
  } finally { await page.close(); }
});

test("airship orbit and chase hold the ship in view while adaptive zoom responds to flight", { timeout: 25000 }, async () => {
  resetFixture();
  state.airshipTelemetry = { position: { x: ship.x, y: ship.y, z: ship.z },
    headingDegrees: 180, linearVelocity: { x: 0, y: 0, z: 0 } };
  const { page, errors } = await openMap({ viewport: { width: 1200, height: 800 } }, false);
  const angle = () => page.locator(".compass i").evaluate(element => Number.parseFloat(element.style.transform.slice(7)));
  const scale = () => page.locator("#scale").evaluate(element =>
    Number.parseFloat(element.style.width) / Number.parseInt(element.textContent));
  try {
    await page.locator("#map-drawer summary").click();
    await page.locator("#entities").getByRole("button", { name: /Cloud Ferry/ }).click();
    await page.getByRole("button", { name: "Follow", exact: true }).click();
    const camera = page.getByLabel("Camera", { exact: true });
    await camera.selectOption("orbit");
    await expect(page.locator("#viewport")).toHaveAttribute("data-mode", "3d");
    const initial = await angle();
    await expect.poll(async () => Math.abs(await angle() - initial)).toBeGreaterThan(.04);

    await camera.selectOption("chase");
    const base = await scale();
    await page.getByLabel("Adaptive zoom").check();
    state.airshipTelemetry.linearVelocity = { x: 48, y: 0, z: 0 };
    await expect.poll(async () => Math.abs(await angle() + Math.PI / 2)).toBeLessThan(.15);
    await expect.poll(scale).toBeLessThan(base * .65);
    state.airshipTelemetry.linearVelocity = { x: 0, y: 0, z: 0 };
    await expect.poll(scale).toBeGreaterThan(base * .93);

    state.airshipTelemetry.position = { x: 3, y: 260, z: 7 };
    await expect(page.locator("#selected-position")).toContainText("Y 260");
    await expect.poll(scale).toBeLessThan(base * .50);
    const raisedScale = await scale();
    await page.getByRole("button", { name: "Zoom in" }).click();
    await expect.poll(scale).toBeGreaterThan(raisedScale * 1.25);
    const atCenter = await page.locator("#map").evaluate(canvas => {
      const data = canvas.getContext("2d").getImageData(canvas.width / 2 - 8, canvas.height / 2 - 8, 16, 16).data;
      return data.some((value, i) => i % 4 === 0 && value === 246 && data[i + 1] === 197
        && data[i + 2] === 129 && data[i + 3] === 255);
    });
    assert.equal(atCenter, true, "the selected ship marker should remain at the camera centre");
    await page.locator("#view-2d").click();
    await expect(camera).toHaveValue("fixed");
    await expect(page.getByRole("button", { name: "Stop follow" })).toBeVisible();
    // A pan released while following adjusts the framing and stops there: the follow camera holds it.
    // Adaptive zoom is off, so its own easing (which keeps the ship in place on screen) does not move the view.
    await page.getByLabel("Adaptive zoom").uncheck();
    await page.waitForTimeout(800);
    const cameraX = () => page.evaluate(() => Number(new URLSearchParams(location.hash.slice(1)).get("x")));
    await page.mouse.move(700, 400);
    await page.mouse.down();
    for (let step = 1; step <= 6; step++) {
      await page.mouse.move(700 - step * 40, 400);
      await page.waitForTimeout(12);
    }
    await page.mouse.up();
    await page.waitForTimeout(700);
    const released = await cameraX();
    await page.waitForTimeout(1100);
    const later = await cameraX();
    assert.equal(later, released, "a followed view should not glide after release");
    await expect(page.getByRole("button", { name: "Stop follow" })).toBeVisible();
    assert.deepEqual(errors, []);
  } finally { await page.close(); }
});

/** Counts opaque overlay pixels of one RGB colour, as drawn by a navigation stroke. */
async function countPixels(page, [red, green, blue]) {
  return page.locator("#map").evaluate((canvas, colour) => {
    const { data } = canvas.getContext("2d").getImageData(0, 0, canvas.width, canvas.height);
    let count = 0;
    for (let index = 0; index < data.length; index += 4) {
      if (data[index] === colour[0] && data[index + 1] === colour[1] && data[index + 2] === colour[2] && data[index + 3] === 255) count++;
    }
    return count;
  }, [red, green, blue]);
}

const zoneBlue = [133, 201, 255];
const obstructionRed = [255, 154, 134];
const flightGreen = [169, 245, 154];

test("managed map edits zones, obstructions and an arc approach that ends at a zone", { timeout: 60000 }, async () => {
  resetFixture();
  state.zones = [dockZone];
  state.approaches = [initialApproach, hookApproach];
  const { page, errors } = await openMap({ viewport: { width: 1280, height: 860 } }, true);
  // The map fits 32 blocks around the origin at 8 pixels per block, so world X/Z map to these pixels.
  const at = (x, z) => page.mouse.click(640 + x * 8, 430 + z * 8);
  try {
    await page.locator("#view-2d").click();
    await page.getByRole("tab", { name: "Zones" }).click();
    await expect(page.locator("#zone-list")).toContainText("Dock Ring");
    await page.locator("#zone-new").click();
    await expect(page.locator("#navigation-placement-label")).toHaveText("Click the map to place the zone's centre");
    await at(0, 4);
    const zoneForm = page.locator("#zone-form");
    await zoneForm.getByLabel("Name").fill("Harbor Pad");
    await zoneForm.getByLabel("Radius (b)").fill("6");
    await zoneForm.getByLabel("Heading (°)").fill("90");
    await zoneForm.getByLabel("Touchdown ≤ (b/s)").fill("1.5");
    await zoneForm.getByRole("button", { name: "Save zone" }).click();
    await expect(page.locator("#navigation-feedback")).toHaveText("Landing zone saved");
    const zoneWrite = state.writes.at(-1);
    assert.deepEqual({ ...zoneWrite.body }, { name: "Harbor Pad", category: "landing_pad", dimension, x: 0, y: 64, z: 4, radius: 6,
      headingDegrees: 90, maxTouchdownSpeed: 1.5, expectedRevision: 0 });
    const zoneId = zoneWrite.id;

    await page.getByRole("tab", { name: "Obstructions" }).click();
    await page.locator("#obstruction-new").click();
    await at(-8, -8);
    const obstructionForm = page.locator("#obstruction-form");
    await obstructionForm.getByLabel("Name").fill("Tower");
    await obstructionForm.getByLabel("Radius (b)").fill("3");
    await obstructionForm.getByLabel("Ceiling Y").fill("96");
    await obstructionForm.getByLabel("Buffer (b)").fill("2");
    await obstructionForm.getByRole("button", { name: "Save obstruction" }).click();
    await expect(page.locator("#navigation-feedback")).toHaveText("Obstruction saved");
    assert.deepEqual(state.writes.at(-1).body, { name: "Tower", dimension, buffer: 2, expectedRevision: 0,
      shape: { type: "cylinder", x: -8, z: -8, radius: 3, minY: 64, maxY: 96 } });
    await page.locator("#obstruction-new").click();
    await obstructionForm.getByLabel("Shape").selectOption("box");
    await obstructionForm.getByRole("button", { name: "Pick corner 1" }).click();
    await at(8, -12);
    await expect(page.locator("#navigation-placement-label")).toHaveText("Click the map to place the opposite corner");
    await at(12, -6);
    await obstructionForm.getByLabel("Name").fill("Crane");
    await obstructionForm.getByRole("button", { name: "Save obstruction" }).click();
    await expect(page.locator("#obstruction-list")).toContainText("Crane");
    assert.deepEqual(state.writes.at(-1).body.shape, { type: "box", minX: 8, minY: 64, minZ: -12, maxX: 12, maxY: 80, maxZ: -6 });

    // A new approach: a gate north of the pad, an arc right concentric with the pad, then the pad itself.
    await approachTab(page);
    await page.locator("#approach-new").click();
    await at(0, -10);
    const form = page.locator("#approach-form");
    await form.getByLabel("Approach name").fill("Ring Arrival");
    await page.locator("#approach-zone").selectOption(zoneId);
    await expect(page.locator("#gate-leg-first")).toBeVisible();
    await page.locator("#gate-add").click();
    await at(14, 4);
    await form.locator("select[name=legShape]").selectOption("right");
    await form.locator("select[name=legCentre]").selectOption("zone");
    await expect(page.locator("#gate-leg-summary")).toHaveText("Arc right · radius 14 · turns 90° · 22 blocks");
    await page.locator("#gate-add").click();
    await at(0, 4);
    // A new gate starts straight rather than inheriting the previous gate's arc controls.
    await expect(form.locator("select[name=legShape]")).toHaveValue("straight");
    await expect(page.locator("#gate-leg-summary")).toHaveText("Straight · 14 blocks");
    // A radius too short to join the gates is explained and blocks the save.
    await form.locator("select[name=legShape]").selectOption("left");
    await form.locator("select[name=legCentre]").selectOption("radius");
    await form.getByLabel("Radius (b)").fill("2");
    await expect(page.locator("#gate-leg-summary")).toContainText("at least 7 blocks");
    const writes = state.writes.length;
    await form.getByRole("button", { name: "Save approach" }).click();
    await expect(page.locator("#navigation-feedback")).toContainText("Gate 3: Use a radius of at least 7 blocks");
    assert.equal(state.writes.length, writes);
    await form.locator("select[name=legShape]").selectOption("straight");
    await form.getByRole("button", { name: "Save approach" }).click();
    await expect(page.locator("#approach-title")).toHaveText("Ring Arrival · v1");
    const saved = state.writes.at(-1).body;
    assert.equal(saved.landingZoneId, zoneId);
    assert.equal(saved.gates[0].leg, undefined);
    assert.deepEqual(saved.gates[1].leg, { type: "arc", turn: "right", centerX: 0, centerZ: 4 });
    assert.ok(Math.abs(Math.hypot(saved.gates[1].x, saved.gates[1].z - 4) - 14) < .01, "the gate was snapped onto the pad's circle");
    assert.equal(saved.gates[2].leg, undefined);

    // Saving again without changes keeps the leg and the landing zone exactly.
    await page.locator("#approach-edit").click();
    await form.getByRole("button", { name: "Save approach" }).click();
    await expect(page.locator("#approach-title")).toHaveText("Ring Arrival · v2");
    const resaved = state.writes.at(-1).body;
    assert.deepEqual(resaved.gates, saved.gates);
    assert.equal(resaved.landingZoneId, zoneId);
    assert.equal(resaved.expectedRevision, 1);

    // An arc created through the API keeps its explicit centre and zone when renamed in the browser.
    await page.locator("#approach-select").selectOption("hook");
    await page.locator("#approach-edit").click();
    await form.getByLabel("Approach name").fill("Hook Arrival II");
    await form.getByRole("button", { name: "Save approach" }).click();
    await expect(page.locator("#approach-title")).toHaveText("Hook Arrival II · v5");
    const hook = state.writes.at(-1).body;
    assert.deepEqual(hook.gates[1].leg, hookApproach.gates[1].leg);
    assert.equal(hook.landingZoneId, "dock-zone");
    assert.deepEqual(hook.gates.map(({ leg, ...gate }) => gate), hookApproach.gates.map(({ leg, ...gate }) => gate));

    // The server's reasons are shown as they are.
    state.zones = state.zones.filter(zone => zone.id !== "dock-zone");
    await page.locator("#approach-edit").click();
    await form.getByRole("button", { name: "Save approach" }).click();
    await expect(page.locator("#navigation-feedback")).toHaveText("The landing zone does not exist in this dimension.");
    await page.locator("#approach-cancel").click();
    await page.getByRole("tab", { name: "Zones" }).click();
    await page.locator("#zone-list").getByRole("button", { name: /Harbor Pad/ }).click();
    await page.locator("#zone-edit").click();
    await expect(page.locator("#zone-usage")).toHaveText("Used by Ring Arrival");
    await page.locator("#zone-delete").click();
    await page.getByRole("dialog").getByRole("button", { name: "Delete" }).click();
    await expect(page.locator("#navigation-feedback")).toHaveText("An approach uses this landing zone. Used by Ring Arrival.");
    await expect(page.locator("#zone-list")).toContainText("Harbor Pad");
    await page.locator("#zone-cancel").click();

    for (const view of ["2d", "3d"]) {
      await page.locator("#view-" + view).click();
      await expect(page.locator("#viewport")).toHaveAttribute("data-mode", view);
      await expect.poll(() => countPixels(page, zoneBlue), { message: view + " zone rings" }).toBeGreaterThan(20);
      await expect.poll(() => countPixels(page, obstructionRed), { message: view + " obstructions" }).toBeGreaterThan(20);
      await expect.poll(() => countRoutePixels(page), { message: view + " curved route" }).toBeGreaterThan(20);
    }
    // Both layers hide with their toggles and stay hidden after a reload.
    await page.locator("#map-drawer summary").click();
    await page.getByRole("checkbox", { name: "Landing zones" }).uncheck();
    await page.getByRole("checkbox", { name: "Obstructions" }).uncheck();
    await expect.poll(() => countPixels(page, obstructionRed)).toBe(0);
    await page.reload();
    await expect(page.locator("#map-obstructions")).not.toBeChecked();
    await expect(page.locator("#map-zones")).not.toBeChecked();
    assert.deepEqual(errors, []);
  } finally { await page.close(); }
});

test("Trail follows a turning, climbing airship with flight aids, a conflict and an approach tunnel", { timeout: 90000 }, async () => {
  resetFixture();
  state.obstructions = [tower];
  state.flight = { start: Date.now(), radius: 10, rate: .4, climb: .6, parkedAt: null };
  state.conflicts = [{ obstructionId: "tower", name: "Tower", inside: false, secondsToEntry: 6.5 }];
  const context = await browser.newContext({ viewport: { width: 1200, height: 800 } });
  // Counts WebGL draw calls, which measure whether the 3D scene re-renders.
  await context.addInitScript(() => {
    window.drawCalls = 0;
    for (const method of ["drawArrays", "drawElements", "drawArraysInstanced", "drawElementsInstanced"]) {
      const original = WebGL2RenderingContext.prototype[method];
      WebGL2RenderingContext.prototype[method] = function (...args) {
        window.drawCalls++;
        return original.apply(this, args);
      };
    }
  });
  const page = await context.newPage();
  const errors = [];
  page.on("pageerror", error => errors.push(error.message));
  const compass = () => page.locator(".compass i").evaluate(element => Number.parseFloat(element.style.transform.slice(7)));
  const instruments = page.locator("#flight-instruments");
  try {
    await page.goto(origin + "/#key=fixture-read");
    await page.locator("#map-navigation summary").click();
    await expect(page.locator("#waypoints-list")).toContainText("North Pier");
    await page.locator("#map-drawer summary").click();
    await page.locator("#entities").getByRole("button", { name: /Cloud Ferry/ }).click();
    await page.getByRole("button", { name: "Follow", exact: true }).click();
    const camera = page.getByLabel("Camera", { exact: true });
    await camera.selectOption("trail");
    await expect(page.locator("#viewport")).toHaveAttribute("data-mode", "3d");
    await page.locator("#map-drawer summary").click();

    // The instruments read the climb and the predicted conflict.
    await expect(instruments).toBeVisible();
    await expect(instruments.getByRole("heading", { name: "Instruments" })).toBeVisible();
    await expect(instruments).toContainText("↑ 0.6 b/s");
    await expect(instruments).toContainText("4.0 b/s");
    await expect(instruments.locator("div[data-state=warning] dd")).toHaveText("Tower · 7 s");
    await expect(instruments.locator("[aria-live]")).toHaveText("Conflict ahead with Tower");
    await expect(instruments).not.toContainText("XTK");
    assert.ok(state.hazardQueries > 0, "without an approach, conflicts come from the hazards check");

    // The camera sits low behind the turning course and tilts with the climb.
    await expect(page.locator("#camera-angle")).toHaveValue("custom");
    const tilt = async () => Number((await page.locator("#custom-camera-angle").textContent()).match(/\d+/)[0]);
    await expect.poll(tilt, { message: "climbing lowers the camera below the 24° base" }).toBeLessThan(24);
    assert.ok(await tilt() >= 12);
    const before = await compass();
    await expect.poll(async () => Math.abs(await compass() - before), { message: "the view turns with the course" }).toBeGreaterThan(.3);
    await expect.poll(() => countPixels(page, flightGreen), { message: "flight-path vector and predicted track" }).toBeGreaterThan(30);
    await expect.poll(() => countPixels(page, [255, 92, 80]), { message: "the conflict entry mark" }).toBeGreaterThan(4);

    // With an approach, the instruments add path errors and the tunnel is drawn ahead.
    await page.locator("#map-navigation summary").click();
    await approachTab(page);
    await page.locator("#approach-select").selectOption("harbor");
    await expect(page.locator("#conflict-warning")).toContainText("Tower in 7 s");
    await page.locator("#map-navigation summary").click();
    await expect(instruments).toContainText("4.0 b R");
    await expect(instruments).toContainText("2.0 b low");
    const tunnel = () => page.locator("#map").evaluate(canvas => {
      const { data } = canvas.getContext("2d").getImageData(0, 0, canvas.width, canvas.height);
      let count = 0;
      for (let index = 0; index < data.length; index += 4) {
        if (data[index] > 190 && data[index + 1] > 150 && data[index + 1] < 190 && data[index + 2] > 235 && data[index + 3] > 60) count++;
      }
      return count;
    });
    await expect.poll(tunnel, { message: "the approach tunnel" }).toBeGreaterThan(30);

    // Trail also leads the craft on the overhead map.
    await page.locator("#view-2d").click();
    await expect(page.locator("#viewport")).toHaveAttribute("data-mode", "2d");
    await expect(camera).toHaveValue("trail");
    await expect.poll(() => countPixels(page, flightGreen)).toBeGreaterThan(30);
    // Overhead, the ribbon's edges are opaque strokes over the terrain.
    await expect.poll(() => countPixels(page, [215, 168, 255]), { message: "the overhead ribbon" }).toBeGreaterThan(30);

    // A parked craft settles, and then the 3D scene stops re-rendering.
    await page.locator("#view-3d").click();
    state.flight.parkedAt = Date.now();
    await expect(instruments).toContainText("Level");
    await expect.poll(async () => {
      const start = await page.evaluate(() => window.drawCalls);
      await page.waitForTimeout(1500);
      return await page.evaluate(() => window.drawCalls) - start;
    }, { timeout: 30000, intervals: [500], message: "no 3D draws once settled" }).toBe(0);
    await page.locator("#map-drawer summary").click();
    await page.getByRole("button", { name: "Stop follow" }).click();
    await expect(instruments).toBeHidden();
    assert.deepEqual(errors, []);
  } finally { await context.close(); }
});

test("flight instruments stay clear of the toolbar at the stacked and compact widths", { timeout: 40000 }, async () => {
  for (const width of [390, 760, 840]) {
    resetFixture();
    state.flight = { start: Date.now(), radius: 10, rate: .2, climb: 0, parkedAt: null };
    const { page, errors } = await openMap({ viewport: { width, height: 760 } }, false);
    try {
      await page.locator("#map-navigation summary").click();
      await page.locator("#map-drawer summary").click();
      await page.locator("#entities").getByRole("button", { name: /Cloud Ferry/ }).click();
      await page.getByRole("button", { name: "Follow", exact: true }).click();
      await page.getByLabel("Camera", { exact: true }).selectOption("trail");
      await page.locator("#map-drawer summary").click();
      await expect(page.locator("#flight-instruments")).toBeVisible();
      const panel = await page.locator("#flight-instruments").boundingBox();
      for (const selector of [".map-toolbar", ".camera-tools", ".connection", "#map-drawer > summary", "#map-settings > summary"]) {
        const box = await page.locator(selector).boundingBox();
        const overlaps = box && panel.x < box.x + box.width && box.x < panel.x + panel.width
          && panel.y < box.y + box.height && box.y < panel.y + panel.height;
        assert.ok(!overlaps, `${width} px: the instruments cover ${selector}`);
      }
      assert.ok(panel.x >= 0 && panel.x + panel.width <= width);
      await page.getByRole("button", { name: "Hide instruments" }).click();
      await expect(page.locator("#flight-instruments-values")).toBeHidden();
      await expect(page.getByRole("button", { name: "Show instruments" })).toHaveAttribute("aria-expanded", "false");
      assert.deepEqual(errors, []);
    } finally { await page.close(); }
  }
});
