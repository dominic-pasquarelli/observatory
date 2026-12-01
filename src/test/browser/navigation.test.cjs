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
    approaches: [initialApproach], writes: [], guideQueries: [], listMatches: 0 };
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
    const moving = state.airshipTelemetry ? { ...ship, ...state.airshipTelemetry.position } : ship;
    return send(res, 200, { schemaVersion: 1, sampledAt: Date.now(), dimensions: [{ id: dimension,
      center: { x: 0, z: 0 }, tiles: part === "terrain" ? tiles : [], markers: part === "markers" ? [moving] : [] }] });
  }
  if (pathname === "/api/v1/airships" && state.airshipTelemetry) return send(res, 200, {
    schemaVersion: 1, availability: "available", sampledAt: Date.now(),
    airships: [{ id: shipId, dimension, ...state.airshipTelemetry }]
  });
  if (pathname === "/api/v1/markers") return send(res, 200, { ...base, markers: state.markers }, req, true);
  if (pathname === "/api/v1/approaches") return send(res, 200, { ...base, approaches: state.approaches }, req, true);
  if (pathname === "/api/v1/approaches/draft") {
    return send(res, 200, { ...base, name: "Recent arrival", gates: initialApproach.gates, inferredHeadings: true });
  }
  const match = pathname.match(/^\/api\/v1\/(markers|approaches)\/([\w-]+)(\/guidance)?$/);
  if (!match) return send(res, 404);
  const [, collection, id, guidance] = match;
  if (guidance) {
    const route = state.approaches.find(approach => approach.id === id);
    const gateIndex = Number(searchParams.get("gate"));
    state.guideQueries.push(Object.fromEntries(searchParams));
    return send(res, 200, { ...base, approachId: id, revision: route.revision, gateIndex, airshipId: shipId, status: "ready",
      crossTrack: 4, altitudeError: 3, verticalPathError: -2, headingErrorDegrees: 12, courseDegrees: 90, noseHeadingDegrees: 78,
      groundTrackDegrees: 83, currentSpeed: 3.5, distanceToGate: 14, position: { x: ship.x, y: ship.y, z: ship.z } });
  }
  const chunks = [];
  for await (const chunk of req) chunks.push(chunk);
  const body = chunks.length ? JSON.parse(Buffer.concat(chunks)) : null;
  state.writes.push({ method: req.method, collection, id, body, query: Object.fromEntries(searchParams) });
  if (req.method === "DELETE") {
    const source = searchParams.get("source") ?? "manual";
    state[collection] = state[collection].filter(item => item.id !== id || collection === "markers" && item.source !== source);
    return send(res, 204);
  }
  if (req.method !== "PUT") return send(res, 405);
  const { expectedRevision, ...fields } = body;
  const row = collection === "markers" ? { id, source: "manual", ...fields } : { id, revision: expectedRevision + 1, ...fields };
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
    assert.deepEqual(errors, []);
  } finally { await page.close(); }
});
